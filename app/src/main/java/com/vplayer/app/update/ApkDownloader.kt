package com.vplayer.app.update

import com.vplayer.app.data.net.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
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
 */
class ApkDownloader(
    private val client: OkHttpClient,
    private val retries: Int = 2,
    private val backoffMs: (attempt: Int) -> Long = { 1000L shl it },
    private val sleeper: suspend (Long) -> Unit = { delay(it) },
) {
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
        var last: Exception? = null
        for ((i, route) in routes.withIndex()) {
            onRouteStart(route, i)
            var attempt = 0
            while (true) {
                val resumedFrom = if (part.exists()) part.length() else 0L
                try {
                    fetch(route, part, onProgress)
                    if (!verify(part)) {
                        part.delete()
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

    data class ContentRange(val start: Long, val end: Long, val total: Long)

    companion object {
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
