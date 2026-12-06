package com.vplayer.app.update

import com.vplayer.app.data.net.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.async
import kotlinx.coroutines.isActive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * v1.3.1 安装包下载（纯 JVM + OkHttp，便于对着模拟服务器做单元测试）：
 * - 断点续传：下载写到 `.part`，断了下次带 `Range: bytes=已下载-` 接着下；服务器不支持 Range（回 200）就从头写
 * - 每条路线最多重试 [retries] 次（退避 1s、2s…），还不行换下一条路线；4xx（408 / 429 除外）不重试，直接换
 * - 所有路线是同一个文件（md5 相同），所以 `.part` 可以跨路线续传；最后整体校验 md5，不符就删掉重下
 * - 内容长度未知时 total = -1，进度回调里只有已下载字节数
 * - v1.5.2 多连接：第一次请求回 200、带 Content-Length（≥ [minMultiBytes]）和 `Accept-Ranges: bytes` 时，把文件分成 2–[maxRanges] 段，
 *   第一段继续用这个响应读，其余几段同时发 Range 请求，各自写到 `.part` 的对应位置；每段的进度写在 `.part.ranges`，
 *   断了下次只补没下完的部分（换路线也一样，要求总长度一致）。服务器不支持 Range（分段请求回 200）时删掉重来、这次下载改单连接。
 *   不管单连接还是多连接，最后都整体校验 md5（安装前还有签名 / 包名 / 版本检查，见 UpdatePolicy.verifyApk）。
 */
class ApkDownloader(
    private val client: OkHttpClient,
    private val retries: Int = 2,
    private val backoffMs: (attempt: Int) -> Long = { 1000L shl it },
    private val sleeper: suspend (Long) -> Unit = { delay(it) },
    /** v1.5.2 最多几段同时下（2–4；1 = 只用单连接） */
    private val maxRanges: Int = 4,
    /** v1.5.2 小于这个大小的文件不分段（分段省不了多少时间） */
    private val minMultiBytes: Long = MIN_MULTI_BYTES,
) {
    /** 这次 download() 里服务器表现出不支持分段：剩下的尝试都用单连接 */
    @Volatile private var multiDisabled = false
    /** 最近一次下载用了几段（1 = 单连接；测试 / 日志用） */
    @Volatile var lastRanges: Int = 1
        private set
    class HttpStatus(val code: Int) : IOException("HTTP $code")
    class Md5Mismatch : IOException("MD5 校验失败")

    data class Attempt(val route: String, val attempt: Int, val error: String)

    /** 4xx（除 408 / 429）是这条路线的“永久”错误，重试没用 */
    private fun retryable(e: Exception) = when (e) {
        is HttpStatus -> e.code !in 400..499 || e.code == 408 || e.code == 429
        is Md5Mismatch -> false
        else -> true
    }

    /**
     * 依次尝试 [routes]，下载到 [part]，校验通过后改名为 [dest]。
     * @return 成功的路线；全部失败抛 IOException（消息里带最后的原因），[attempts] 记录每次失败
     */
    suspend fun download(
        routes: List<String>,
        part: File,
        dest: File,
        verify: (File) -> Boolean,
        onProgress: (read: Long, total: Long) -> Unit = { _, _ -> },
        onRouteStart: (route: String, index: Int) -> Unit = { _, _ -> },
        attempts: MutableList<Attempt> = mutableListOf(),
    ): String {
        if (routes.isEmpty()) throw IOException("没有下载地址")
        part.parentFile?.mkdirs()
        multiDisabled = false
        var last: Exception? = null
        for ((i, route) in routes.withIndex()) {
            onRouteStart(route, i)
            var attempt = 0
            while (true) {
                val resumedFrom = if (part.exists()) part.length() else 0L
                try {
                    fetchAuto(route, part, onProgress)
                    stateFile(part).delete()
                    if (!verify(part)) {
                        discard(part)
                        throw Md5Mismatch()
                    }
                    if (dest.exists()) dest.delete()
                    if (!part.renameTo(dest)) {
                        part.copyTo(dest, overwrite = true); part.delete()
                    }
                    return route
                } catch (e: CancellationException) {
                    throw e   // 取消：保留 .part，下次接着下
                } catch (e: Exception) {
                    last = e
                    attempts += Attempt(route, attempt, e.message ?: e.javaClass.simpleName)
                    // md5 不符且这次是续传的：可能是之前别的路线留下的坏数据，从头再下一次这条路线
                    val again = if (e is Md5Mismatch) resumedFrom > 0 && attempt < retries else retryable(e) && attempt < retries
                    if (!again) break
                    sleeper(backoffMs(attempt))
                    attempt++
                }
            }
        }
        val l = last
        throw IOException(if (l is Md5Mismatch) "MD5 校验失败，安装包可能已损坏" else "所有下载地址都失败（${routes.size} 条）：${l?.message}", l)
    }

    private fun discard(part: File) { part.delete(); stateFile(part).delete() }

    /** v1.5.2：有分段进度就按分段续传，否则走单连接（单连接第一次请求时判断要不要分段） */
    private suspend fun fetchAuto(url: String, part: File, onProgress: (read: Long, total: Long) -> Unit) {
        val sf = stateFile(part)
        val st = if (sf.exists()) RangeState.parse(sf.readText()) else null
        if (st != null && part.exists() && part.length() == st.total && !multiDisabled) {
            lastRanges = st.ranges.size
            fetchRanges(url, part, st, null, onProgress)
            return
        }
        if (sf.exists()) { discard(part) } // 分段进度对不上（或已改单连接）：从头来
        fetch(url, part, onProgress)
    }

    /** 下载（或续传）一次到 [part]；连接中途断开抛 IOException，已下载的部分留在 .part */
    suspend fun fetch(url: String, part: File, onProgress: (read: Long, total: Long) -> Unit = { _, _ -> }) {
        var have = if (part.exists()) part.length() else 0L
        val req = Request.Builder().url(url)
            .header("Accept-Encoding", "identity")   // 不要 gzip：Range 偏移才和文件字节一致
            .apply { if (have > 0) header("Range", "bytes=$have-") }
            .build()
        client.newCall(req).await().use { r ->
            val cr = parseContentRange(r.header("Content-Range"))
            val append: Boolean
            val total: Long
            when {
                r.code == 416 && have > 0 -> {
                    // 已经下完了（服务器说 Range 越界）：总长度等于本地大小就算完成，否则从头来
                    if (cr?.total == have) { onProgress(have, have); return }
                    part.delete()
                    throw IOException("Range 无效（本地 $have 字节）")
                }
                r.code == 206 && have > 0 -> {
                    if (cr == null || cr.start != have) { part.delete(); throw IOException("Content-Range 不匹配：${r.header("Content-Range")}") }
                    append = true
                    total = cr.total.takeIf { it > 0 } ?: r.body?.contentLength()?.takeIf { it >= 0 }?.plus(have) ?: -1
                }
                r.isSuccessful -> {
                    // 首次下载，或服务器忽略了 Range（回 200 + 整个文件）：从头写
                    append = false; have = 0
                    total = r.body?.contentLength()?.takeIf { it >= 0 } ?: -1
                }
                else -> throw HttpStatus(r.code)
            }
            val body = r.body ?: throw IOException("空响应")
            // v1.5.2 多连接：第一次请求（不是续传）、服务器声明支持 Range 且长度已知 → 分段同时下，这个响应当第一段
            val n = RangePlan.count(total, maxRanges, minMultiBytes)
            if (!append && r.code == 200 && !multiDisabled && n >= 2 && r.header("Accept-Ranges")?.contains("bytes", true) == true) {
                val st = RangePlan.split(total, n)
                java.io.RandomAccessFile(part, "rw").use { it.setLength(total) }
                stateFile(part).writeText(st.serialize())
                lastRanges = n
                fetchRanges(url, part, st, body.byteStream(), onProgress)
                return
            }
            lastRanges = 1
            var read = have
            var lastEmit = 0L
            onProgress(read, total)
            FileOutputStream(part, append).use { out ->
                val input = body.byteStream()
                val buf = ByteArray(64 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    read += n
                    val now = System.currentTimeMillis()
                    if (now - lastEmit > 200) { lastEmit = now; onProgress(read, total) }
                }
            }
            onProgress(read, total)
            if (total > 0 && read != total) throw IOException("连接中断（$read / $total 字节）")
        }
    }

    /**
     * v1.5.2 分段下载 / 续传：每段从 start + done 下到 end，写到 [part] 的对应位置；段的进度存进 `.part.ranges`。
     * @param first 第一次请求的 200 响应体（从 0 开始）：直接当第一段读，读满第一段就停
     */
    private suspend fun fetchRanges(url: String, part: File, st: RangeState, first: java.io.InputStream?, onProgress: (Long, Long) -> Unit) {
        val sf = stateFile(part)
        val lock = Any()
        var lastEmit = 0L
        fun progress(force: Boolean = false) {
            val now = System.currentTimeMillis()
            synchronized(lock) {
                if (!force && now - lastEmit <= 200) return
                lastEmit = now
            }
            onProgress(st.done(), st.total)
        }
        fun save() = synchronized(lock) { sf.writeText(st.serialize()) }
        progress(true)
        // 一段断了不影响其它段继续下完（下次只补断的那段）；用户取消 / 协程取消时全部停下
        var failure: Exception? = null
        try {
            kotlinx.coroutines.supervisorScope {
                val jobs = st.ranges.mapIndexedNotNull { i, rg ->
                    if (rg.complete) return@mapIndexedNotNull null
                    val useFirst = i == 0 && first != null && rg.done == 0L
                    async(kotlinx.coroutines.Dispatchers.IO) {
                        if (useFirst) copyRange(first!!, part, rg, ::save, ::progress)
                        else {
                            val from = rg.start + rg.done
                            val req = Request.Builder().url(url).header("Accept-Encoding", "identity")
                                .header("Range", "bytes=$from-${rg.end}").build()
                            client.newCall(req).await().use { r ->
                                val cr = parseContentRange(r.header("Content-Range"))
                                when {
                                    r.code == 206 && cr != null && cr.start == from && (cr.total < 0 || cr.total == st.total) -> {}
                                    r.code == 200 || r.code == 206 || r.code == 416 -> {
                                        // 服务器不按 Range 回（或总长度变了）：分段作废，这次下载改单连接
                                        multiDisabled = true
                                        throw IOException("服务器不支持分段下载（HTTP ${r.code}），改用单连接")
                                    }
                                    else -> throw HttpStatus(r.code)
                                }
                                val body = r.body ?: throw IOException("空响应")
                                copyRange(body.byteStream(), part, rg, ::save, ::progress)
                            }
                        }
                    }
                }
                for (j in jobs) {
                    try { j.await() } catch (e: CancellationException) {
                        if (!currentCoroutineContext().isActive) throw e
                    } catch (e: Exception) { if (failure == null) failure = e }
                }
            }
        } finally {
            save()
            if (multiDisabled) discard(part)
        }
        progress(true)
        failure?.let { throw it }
        if (!st.ranges.all { it.complete }) throw IOException("连接中断（${st.done()} / ${st.total} 字节）")
    }

    /** 把 [input] 读到这一段剩下的位置（最多读到段尾），每凑满 256KB 写一次盘并记进度 */
    private suspend fun copyRange(input: java.io.InputStream, part: File, rg: RangeState.Range, save: () -> Unit, progress: () -> Unit) {
        java.io.RandomAccessFile(part, "rw").use { raf ->
            val buf = ByteArray(BUF)
            var pos = 0
            while (!rg.complete) {
                currentCoroutineContext().ensureActive()
                if (multiDisabled) throw IOException("服务器不支持分段下载，改用单连接")
                val want = minOf((BUF - pos).toLong(), rg.remaining - pos).toInt()
                if (want <= 0) break
                val n = input.read(buf, pos, want)
                if (n < 0) break
                pos += n
                if (pos == BUF || pos.toLong() == rg.remaining) {
                    raf.seek(rg.start + rg.done); raf.write(buf, 0, pos)
                    rg.done += pos; pos = 0
                    save(); progress()
                }
            }
            if (pos > 0) { raf.seek(rg.start + rg.done); raf.write(buf, 0, pos); rg.done += pos; save() }
        }
        if (!rg.complete) throw IOException("分段连接中断（${rg.start + rg.done} / ${rg.end + 1}）")
    }

    data class ContentRange(val start: Long, val end: Long, val total: Long)

    companion object {
        const val MIN_MULTI_BYTES = 1L * 1024 * 1024
        private const val BUF = 256 * 1024

        /** 分段进度文件：`xxx.apk.part.ranges` */
        fun stateFile(part: File) = File(part.path + ".ranges")

        /** `bytes 100-199/1000`、`bytes 100-199/*`、`bytes */1000` */
        fun parseContentRange(h: String?): ContentRange? {
            val t = h?.trim() ?: return null
            Regex("^bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)$").find(t)?.let { m ->
                val g = m.groupValues
                return ContentRange(g[1].toLong(), g[2].toLong(), g[3].toLongOrNull() ?: -1)
            }
            Regex("^bytes\\s+\\*/(\\d+)$").find(t)?.let { return ContentRange(-1, -1, it.groupValues[1].toLong()) }
            return null
        }
    }
}

/** v1.5.2 安装包分段下载的进度（纯数据 + 文本序列化，便于单元测试） */
class RangeState(val total: Long, val ranges: List<Range>) {
    class Range(val start: Long, val end: Long, @Volatile var done: Long = 0) {
        val length get() = end - start + 1
        val remaining get() = length - done
        val complete get() = done >= length
    }

    fun done(): Long = ranges.sumOf { it.done }

    fun serialize(): String = buildString {
        append("total=").append(total).append('\n')
        ranges.forEach { append(it.start).append(' ').append(it.end).append(' ').append(it.done).append('\n') }
    }

    companion object {
        /** 坏的 / 对不上的进度文件 → null（调用方从头下） */
        fun parse(text: String): RangeState? = runCatching {
            val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
            val total = lines.first().removePrefix("total=").toLong()
            val rs = lines.drop(1).map { l -> l.split(' ').map { it.toLong() }.let { Range(it[0], it[1], it[2]) } }
            if (total <= 0 || rs.isEmpty() || rs.first().start != 0L || rs.last().end != total - 1) return null
            if (rs.zipWithNext().any { (a, b) -> b.start != a.end + 1 }) return null
            if (rs.any { it.done < 0 || it.done > it.length }) return null
            RangeState(total, rs)
        }.getOrNull()
    }
}

/** v1.5.2 分几段（纯函数）：每段至少约 2MB；2–[max] 段；太小或长度未知 = 1（单连接） */
object RangePlan {
    private const val PER_RANGE = 2L * 1024 * 1024

    fun count(total: Long, max: Int, minBytes: Long = ApkDownloader.MIN_MULTI_BYTES): Int {
        if (total <= 0 || total < minBytes || max < 2) return 1
        return (total / PER_RANGE).toInt().coerceIn(2, max.coerceAtMost(4))
    }

    fun split(total: Long, n: Int): RangeState {
        val size = (total + n - 1) / n
        return RangeState(total, (0 until n).map { i ->
            val s = i * size
            RangeState.Range(s, minOf(total, s + size) - 1)
        }.filter { it.start <= it.end })
    }
}
