package com.vplayer.app.download

import com.vplayer.app.data.net.Http
import com.vplayer.app.data.net.ThroughputMeter
import com.vplayer.app.data.net.await
import com.vplayer.app.data.net.getString
import com.vplayer.app.player.ad.AdFilter
import com.vplayer.app.player.ad.AdFilterResult
import com.vplayer.app.player.ad.AdRule
import com.vplayer.app.util.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.net.URI
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * 多线程 M3U8 下载：
 * 1. 解析 master playlist，选择最高码率；解析 media playlist
 * 2. 并发下载 TS / fMP4 分片（失败重试），已完成的分片跳过（断点续传）
 * 3. 下载 AES-128 key 与 EXT-X-MAP，改写为本地相对路径，生成 index.m3u8 供离线播放
 * 4. [adRule] 非空时先用 [AdFilter] 去掉插播广告分片（与在线播放同一套规则），广告分片不会被下载
 */
class M3u8Downloader(
    private val dir: File,
    private val threads: Int,
    private val headers: Map<String, String> = emptyMap(),
    private val adRule: AdRule? = null,
    /** v1.4 自适应线程；null = 固定 [threads] 个 */
    private val controller: AdaptiveThreads? = null,
    /** v1.4 同一集其它线路的播放地址（已解析），分片失败时按需取用 */
    private val mirrors: (suspend () -> List<Pair<String, Map<String, String>>>)? = null,
    /** v1.5.1 实时网速：边下边记（以前只在整个分片下完时才更新字节数，慢的时候速度大多是 0） */
    private val meter: ThroughputMeter? = null,
    private val onProgress: (segDone: Int, segTotal: Int, bytes: Long) -> Unit,
) {
    /** 从其它线路补下的分片数 */
    var mirroredSegments = 0
        private set
    private class HttpCodeException(val code: Int) : IOException("HTTP $code")
    /** 本次去广告结果（未过滤为 null） */
    var adResult: AdFilterResult? = null
        private set

    private data class Segment(val index: Int, val url: String, val ext: String = "ts")

    private fun resolve(base: String, ref: String): String =
        if (ref.startsWith("http://") || ref.startsWith("https://")) ref else URI(base).resolve(ref.trim()).toString()

    private val uriAttr = Regex("""URI="([^"]+)"""")

    suspend fun download(url: String): File = withContext(Dispatchers.IO) {
        dir.mkdirs()
        var playlistUrl = url
        var text = Http.client.getString(playlistUrl, headers)
        if (!text.contains("#EXTM3U")) throw IOException("不是有效的 M3U8")

        if (text.contains("#EXT-X-STREAM-INF")) {
            val (u, t) = loadMedia(playlistUrl, text, headers)
            playlistUrl = u; text = t
        }
        if (adRule != null) {
            val r = AdFilter.filter(text, playlistUrl, adRule)
            if (r.changed) {
                adResult = r
                text = r.text
                AppLog.i("ad", "下载去除 ${r.removedSegments} 个插播分片（${r.removedSeconds}s）")
            }
        }

        // 解析分片 / key / map，同时生成本地 playlist
        val segments = mutableListOf<Segment>()
        val keys = mutableMapOf<String, String>()   // 远程 key url -> 本地文件名
        val maps = mutableMapOf<String, String>()
        val out = StringBuilder()
        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            when {
                line.startsWith("#EXT-X-KEY") && line.contains("URI=") -> {
                    val remote = resolve(playlistUrl, uriAttr.find(line)!!.groupValues[1])
                    val local = keys.getOrPut(remote) { "key_${keys.size}.key" }
                    out.append(line.replace(uriAttr, "URI=\"$local\"")).append('\n')
                }
                line.startsWith("#EXT-X-MAP") && line.contains("URI=") -> {
                    val remote = resolve(playlistUrl, uriAttr.find(line)!!.groupValues[1])
                    val local = maps.getOrPut(remote) { "init_${maps.size}.mp4" }
                    out.append(line.replace(uriAttr, "URI=\"$local\"")).append('\n')
                }
                line.startsWith("#") -> out.append(line).append('\n')
                else -> {
                    val idx = segments.size
                    val remote = resolve(playlistUrl, line)
                    // fMP4（有 EXT-X-MAP 或 .m4s/.mp4 分片）保留原扩展名，否则播放器按 .ts 解析会失败
                    val ext = segExt(remote, maps.isNotEmpty())
                    segments += Segment(idx, remote, ext)
                    out.append(segName(idx, ext)).append('\n')
                }
            }
        }
        if (segments.isEmpty()) throw IOException("播放列表没有分片")

        // key 与 init 段
        (keys + maps).forEach { (remote, local) ->
            val f = File(dir, local)
            if (!f.exists() || f.length() == 0L) fetchToFile(remote, f)
        }

        val total = segments.size
        val done = AtomicInteger(0)
        val bytes = AtomicLong(0)
        val queue = Channel<Segment>(Channel.UNLIMITED)
        segments.forEach { s ->
            val f = File(dir, segName(s.index, s.ext))
            if (f.exists() && f.length() > 0) { done.incrementAndGet(); bytes.addAndGet(f.length()) }
            else queue.trySend(s)
        }
        queue.close()
        val pending = AtomicInteger(total - done.get())
        onProgress(done.get(), total, bytes.get())

        val ctl = controller ?: AdaptiveThreads(threads.coerceIn(1, 16), 1, 16, fixed = true)
        val primaryDur = SegmentMirror.durations(text)
        val mirrorState = MirrorState(primaryDur, keys.keys.toList())
        coroutineScope {
            val workers = if (controller == null) ctl.limit else ctl.max
            val tick = if (controller != null && !controller.fixed) launch {
                while (true) {
                    delay(WINDOW_MS)
                    val before = ctl.limit
                    val now = ctl.evaluate(WINDOW_MS)
                    if (now != before) AppLog.i("download", "下载线程 $before → $now（${ctl.lastReason}）")
                }
            } else null
            val jobs = (0 until workers).map { w ->
                launch {
                    while (true) {
                        // 超出当前线程上限的工作协程先等着（自适应调低时自然让出）；队列空了就直接结束
                        while (w >= ctl.limit && pending.get() > 0) delay(150)
                        val seg = queue.receiveCatching().getOrNull() ?: break
                        pending.decrementAndGet()
                        ensureActive()
                        val f = File(dir, segName(seg.index, seg.ext))
                        val n = try {
                            fetchToFile(seg.url, f, ctl, attempts = if (mirrors != null) 3 else 5)
                        } catch (e: IOException) {
                            fetchFromMirror(seg, f, ctl, mirrorState) ?: throw e
                        }
                        bytes.addAndGet(n)
                        onProgress(done.incrementAndGet(), total, bytes.get())
                    }
                }
            }
            jobs.forEach { it.join() }
            tick?.cancel()
        }

        val index = File(dir, "index.m3u8")
        index.writeText(out.toString())
        index
    }

    private fun segName(i: Int, ext: String) = "seg_%05d.%s".format(i, ext)

    private fun segExt(url: String, hasMap: Boolean): String {
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        return when {
            path.endsWith(".m4s") -> "m4s"
            path.endsWith(".mp4") || path.endsWith(".m4v") -> "mp4"
            hasMap -> "m4s"
            else -> "ts"
        }
    }

    /** 下载到 .tmp 后重命名，保证已存在的文件都是完整的；失败重试 [attempts] 次（4xx 除 429 外不重试） */
    private suspend fun fetchToFile(url: String, f: File, ctl: AdaptiveThreads? = null, attempts: Int = 5, hdrs: Map<String, String> = headers): Long {
        var lastErr: Exception? = null
        repeat(attempts) { attempt ->
            try {
                val tmp = File(f.path + ".tmp")
                // v1.5.1：Http.download（共用连接池 / HTTP/2，不写 http 磁盘缓存、不 gzip）；凑满 256KB 再写盘；边下边记网速
                val resp = Http.download.newCall(
                    Request.Builder().url(url).apply { hdrs.forEach { (k, v) -> if (k.isNotBlank()) header(k, v) } }.build()
                ).await()
                resp.use {
                    if (!it.isSuccessful) throw HttpCodeException(it.code)
                    val body = it.body ?: throw IOException("空响应")
                    val expected = body.contentLength()
                    val job = kotlin.coroutines.coroutineContext[kotlinx.coroutines.Job]
                    val n = tmp.outputStream().use { o ->
                        StreamCopy.copy(body.byteStream(), meter, cancelled = { job?.isActive == false }) { b, len -> o.write(b, 0, len) }
                    }
                    if (expected > 0 && n != expected) throw IOException("分片不完整（$n / $expected）")
                }
                if (!tmp.renameTo(f)) throw IOException("重命名失败")
                ctl?.onSuccess(f.length())
                return f.length()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                lastErr = e
                val code = (e as? HttpCodeException)?.code ?: 0
                ctl?.onError(code)
                if (code in 400..499 && code != 429 && code != 408) throw IOException("分片下载失败：HTTP $code")
                if (attempt < attempts - 1) delay(DownloadBackoff.delayMs(attempt, code))
            }
        }
        throw IOException("分片下载失败：${lastErr?.message}")
    }

    // ---------------- v1.4 分片换线路 ----------------

    private inner class MirrorState(val primaryDur: List<Double>, val primaryKeys: List<String>) {
        val lock = Mutex()
        var loaded = false
        /** 每条可用镜像：分片地址列表 + 请求头 */
        var list: List<Pair<List<String>, Map<String, String>>> = emptyList()
    }

    private suspend fun fetchFromMirror(seg: Segment, f: File, ctl: AdaptiveThreads, st: MirrorState): Long? {
        val provider = mirrors ?: return null
        val usable = st.lock.withLock {
            if (!st.loaded) {
                st.loaded = true
                st.list = runCatching { provider() }.getOrDefault(emptyList()).mapNotNull { (u, h) ->
                    runCatching { mirrorSegments(u, h, st) }.getOrNull()?.let { it to h }
                }
                AppLog.i("download", "分片失败，可换用的同源线路 ${st.list.size} 条")
            }
            st.list
        }
        for ((segs, h) in usable) {
            val u = segs.getOrNull(seg.index) ?: continue
            try {
                val n = fetchToFile(u, f, ctl, attempts = 2, hdrs = h)
                synchronized(this) { mirroredSegments++ }
                return n
            } catch (e: IOException) { /* 试下一条 */ }
        }
        return null
    }

    /** 读其它线路的 media playlist；切片一致（时长 + 加密 key）才返回它的分片地址 */
    private suspend fun mirrorSegments(url: String, h: Map<String, String>, st: MirrorState): List<String>? {
        var text = Http.client.getString(url, h)
        if (!text.contains("#EXTM3U")) return null
        var pu = url
        if (text.contains("#EXT-X-STREAM-INF")) { val (u, t) = loadMedia(url, text, h); pu = u; text = t }
        if (adRule != null) AdFilter.filter(text, pu, adRule).let { if (it.changed) text = it.text }
        if (!SegmentMirror.compatible(st.primaryDur, SegmentMirror.durations(text))) return null
        val keyUris = text.lines().filter { it.trim().startsWith("#EXT-X-KEY") && it.contains("URI=") }
            .map { resolve(pu, uriAttr.find(it)!!.groupValues[1]) }.distinct()
        if (keyUris.size != st.primaryKeys.size) return null
        // 加密的：两边 key 内容必须一样
        for ((i, k) in keyUris.withIndex()) {
            val local = File(dir, "key_$i.key")
            val remote = Http.client.newCall(Request.Builder().url(k).apply { h.forEach { (a, b) -> if (a.isNotBlank()) header(a, b) } }.build())
                .await().use { it.body?.bytes() } ?: return null
            if (!local.exists() || !local.readBytes().contentEquals(remote)) return null
        }
        return text.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.map { resolve(pu, it) }
    }

    /** master playlist：选最高带宽的子播放列表 */
    private suspend fun loadMedia(masterUrl: String, master: String, h: Map<String, String>): Pair<String, String> {
        val lines = master.lines()
        var best: String? = null
        var bestBw = -1L
        for (i in lines.indices) {
            val l = lines[i].trim()
            if (l.startsWith("#EXT-X-STREAM-INF")) {
                val bw = Regex("BANDWIDTH=(\\d+)").find(l)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                val next = lines.drop(i + 1).firstOrNull { it.isNotBlank() && !it.startsWith("#") }?.trim()
                if (next != null && bw >= bestBw) { bestBw = bw; best = next }
            }
        }
        val u = resolve(masterUrl, best ?: throw IOException("未找到子播放列表"))
        return u to Http.client.getString(u, h)
    }

    companion object { const val WINDOW_MS = 3000L }
}
