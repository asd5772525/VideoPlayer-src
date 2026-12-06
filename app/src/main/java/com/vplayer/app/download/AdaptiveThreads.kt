package com.vplayer.app.download

/**
 * v1.4 下载线程自适应（纯逻辑，便于单元测试）：
 * - 从 [start] 开始，在 [min]..[max] 之间调整
 * - 每个窗口（约 3 秒）看一次：收到 HTTP 429 / 503 → 线程减半（服务器在限流）；
 *   失败率 > 20% → 减 2；吞吐比上个窗口高 10% 以上 → 继续往上加 2；加了没变快 → 退回去并保持一段时间
 * - [fixed] = 用户指定了线程数，不调整
 */
class AdaptiveThreads(
    val start: Int = 8,
    val min: Int = 4,
    val max: Int = 16,
    val fixed: Boolean = false,
) {
    @Volatile var limit: Int = start.coerceIn(if (fixed) 1 else min, max)
        private set

    private var bytes = 0L
    private var ok = 0
    private var errors = 0
    private var throttled = 0
    private var lastThroughput = -1.0
    private var lastChange = 0          // +1 刚加过，-1 刚减过，0 没动
    private var holdWindows = 0

    /** 最近一次调整的原因（日志用） */
    var lastReason: String = ""
        private set

    @Synchronized fun onSuccess(n: Long) { bytes += n; ok++ }

    /** @param httpCode 失败时的 HTTP 状态码，网络错误传 0 */
    @Synchronized fun onError(httpCode: Int) {
        errors++
        if (httpCode == 429 || httpCode == 503) throttled++
    }

    /** 窗口结束，返回新的线程数 */
    @Synchronized fun evaluate(windowMs: Long): Int {
        if (fixed) { reset(); return limit }
        val total = ok + errors
        val tp = if (windowMs > 0) bytes * 1000.0 / windowMs else 0.0
        val old = limit
        when {
            throttled > 0 -> { limit = (limit / 2).coerceAtLeast(min); lastChange = -1; holdWindows = 3; lastReason = "限流（429/503）" }
            total >= 4 && errors * 5 > total -> { limit = (limit - 2).coerceAtLeast(min); lastChange = -1; holdWindows = 2; lastReason = "失败率高" }
            total == 0 -> lastReason = "无数据"
            holdWindows > 0 -> { holdWindows--; lastReason = "保持" }
            lastChange == 1 && lastThroughput > 0 && tp < lastThroughput * 1.1 -> {
                // 加线程没有变快：退回去，保持几个窗口
                limit = (limit - 2).coerceAtLeast(min); lastChange = 0; holdWindows = 4; lastReason = "加线程没变快"
            }
            lastThroughput < 0 || tp >= lastThroughput * 0.9 -> {
                if (limit < max) { limit = (limit + 2).coerceAtMost(max); lastChange = 1; lastReason = "试着加线程" } else { lastChange = 0; lastReason = "已到上限" }
            }
            else -> { lastChange = 0; lastReason = "吞吐下降" }
        }
        if (total > 0) lastThroughput = tp
        if (old == limit && lastChange == 1) lastChange = 0
        reset()
        return limit
    }

    private fun reset() { bytes = 0; ok = 0; errors = 0; throttled = 0 }

    companion object {
        /** 设置里的「自动」= 0 */
        const val AUTO = 0
        fun fromSetting(threads: Int, auto: Boolean): AdaptiveThreads =
            if (auto || threads <= AUTO) AdaptiveThreads(8, 4, 16, fixed = false)
            else AdaptiveThreads(threads.coerceIn(1, 16), 1, 16, fixed = true)
    }
}

/**
 * v1.4 分片换线路：同一集在其它线路上的 m3u8 如果是同一份切片（分片数相同、每片时长基本一致、
 * 加密 key 相同），失败的分片可以从那条线路下载同一序号的分片，不用整集失败。
 */
object SegmentMirror {
    /** 每个分片时长都在 ±0.15 秒（或 2%）内才算同一份切片 */
    fun compatible(primary: List<Double>, mirror: List<Double>): Boolean {
        if (primary.isEmpty() || primary.size != mirror.size) return false
        return primary.indices.all { i ->
            val a = primary[i]; val b = mirror[i]
            kotlin.math.abs(a - b) <= maxOf(0.15, a * 0.02)
        }
    }

    /** 从 media playlist 读出每个分片的时长（#EXTINF） */
    fun durations(playlist: String): List<Double> {
        val out = mutableListOf<Double>()
        var pending: Double? = null
        for (raw in playlist.lines()) {
            val l = raw.trim()
            if (l.startsWith("#EXTINF:")) pending = l.removePrefix("#EXTINF:").substringBefore(',').trim().toDoubleOrNull() ?: 0.0
            else if (l.isNotEmpty() && !l.startsWith("#")) { out += pending ?: 0.0; pending = null }
        }
        return out
    }
}

/** v1.4 下载选集（纯逻辑）：全季 / 只下未看的，已下载的不重复下 */
object DownloadPick {
    fun season(epCount: Int, downloaded: Set<Int>): List<Int> = (0 until epCount).filter { it !in downloaded }
    fun unwatched(epCount: Int, watched: Set<Int>, downloaded: Set<Int>): List<Int> =
        (0 until epCount).filter { it !in watched && it !in downloaded }
}

/**
 * v1.5.2 下载并发数（设置 → 下载 → 下载并发数：2 / 3 / 4，默认 3）。
 * 以前默认「自动」4–16 个线程，很多源的 CDN 对同一个 IP 的并发连接有限制（超过就 429 / 断开），所以改成少量固定并发：
 * 同时最多 [n] 个分片在下；遇到 429 / 503 时 [AdaptiveThreads] 照样减半，之后再慢慢加回 [n]，不会超过 [n]。
 */
object DownloadConcurrency {
    fun clamp(n: Int): Int = n.coerceIn(com.vplayer.app.data.prefs.DOWNLOAD_CONC_MIN, com.vplayer.app.data.prefs.DOWNLOAD_CONC_MAX)
    fun controller(n: Int): AdaptiveThreads = clamp(n).let { AdaptiveThreads(start = it, min = 1, max = it, fixed = false) }
}
