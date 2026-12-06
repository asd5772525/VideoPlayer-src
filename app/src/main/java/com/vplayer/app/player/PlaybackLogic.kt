package com.vplayer.app.player

import com.vplayer.app.data.model.PlayLine

/** 双击区域：左 35% 后退、右 35% 前进、中间暂停 / 播放 */
enum class TapZone {
    LEFT, CENTER, RIGHT;

    companion object {
        fun of(x: Float, width: Float): TapZone = when {
            width <= 0f -> CENTER
            x < width * 0.35f -> LEFT
            x > width * 0.65f -> RIGHT
            else -> CENTER
        }
    }
}

/**
 * 长按：右半屏 = 按设置倍速快进；左半屏 = 连续快退。
 * ExoPlayer 不能倒放，所以快退是每 [TICK_MS] 毫秒往回 seek 一次，步长随倍速缩放（3x ≈ 1.5 秒）。
 */
object HoldSeek {
    const val TICK_MS = 200L
    const val STALL_FAILOVER_MS = 8_000L

    fun isRewind(x: Float, width: Float) = width > 0f && x < width / 2f

    fun rewindStepMs(speed: Float): Long = (1500f * speed / 3f).toLong().coerceIn(400L, 5000L)

    fun nextRewindPos(pos: Long, speed: Float): Long = (pos - rewindStepMs(speed)).coerceAtLeast(0L)

    fun speedLabel(speed: Float): String =
        if (speed % 1f == 0f) "${speed.toInt()}x" else "${String.format(java.util.Locale.US, "%.2f", speed).trimEnd('0').trimEnd('.')}x"

    fun label(rewind: Boolean, speed: Float): String =
        if (rewind) "◀◀ 快退 ${speedLabel(speed)}" else "快进 ${speedLabel(speed)} ▶▶"
}

/** 自动换线：从当前线路往后找下一条没试过、且有内容的线路；集数按同名优先，否则同序号 */
object Failover {
    fun nextLine(lines: List<PlayLine>, current: Int, ep: Int, tried: Set<Int>): Pair<Int, Int>? {
        if (lines.size < 2) return null
        val epName = lines.getOrNull(current)?.episodes?.getOrNull(ep)?.name
        for (k in 1 until lines.size) {
            val i = (current + k) % lines.size
            if (i in tried) continue
            val eps = lines[i].episodes
            if (eps.isEmpty()) continue
            val byName = epName?.let { n -> eps.indexOfFirst { it.name == n } }?.takeIf { it >= 0 }
            val target = byName ?: ep.takeIf { it in eps.indices } ?: continue
            return i to target
        }
        return null
    }
}

/**
 * v1.5.2 卡顿换线计时：按时钟算「连续卡了多久」，不再数 ticker 的次数（以前每次 +500ms，主线程忙时实际等得更久）。
 * [clock] 可注入：App 里是 SystemClock.elapsedRealtime，测试里是虚拟时钟。
 * - 想播但一直在缓冲：第一次看到卡顿时开始计时，满 [thresholdMs] 返回 true（调用方换线），并重新计时
 * - 不卡了 / [reset]（换集、换线、换解析、换内核）→ 清零，下一条线路重新等满 [thresholdMs]
 */
class StallWatchdog(val thresholdMs: Long = HoldSeek.STALL_FAILOVER_MS, private val clock: () -> Long) {
    private var since = -1L

    fun reset() { since = -1L }

    /** 已经连续卡了多少毫秒（没在卡 = 0） */
    fun stalledMs(): Long = if (since < 0) 0 else clock() - since

    fun update(stalled: Boolean): Boolean {
        if (!stalled) { since = -1L; return false }
        val now = clock()
        if (since < 0) { since = now; return false }
        if (now - since >= thresholdMs) { since = -1L; return true }
        return false
    }
}

/** v1.5.2 选集检查：这一集在不在（越界 / 线路里没有这一集 → 「该集不存在」，不再归成「解析失败」） */
object EpisodeCheck {
    /**
     * @return null = 这条线路有这一集；否则返回有这一集的另一条线路（按同名 → 同序号），都没有 = -1
     */
    fun missing(lines: List<PlayLine>, line: Int, ep: Int): Int? {
        if (lines.getOrNull(line)?.episodes?.getOrNull(ep) != null) return null
        if (ep < 0) return -1
        return lines.indices.firstOrNull { it != line && ep in lines[it].episodes.indices } ?: -1
    }

    const val TITLE = "该集不存在"
    fun detail(total: Int, ep: Int): String =
        if (total > 0) "这部片子共 $total 集，没有第 ${ep + 1} 集" else "这部片子还没有可播放的集数"
}
