package com.vplayer.app.player

import android.content.Context
import com.vplayer.app.data.model.PlayLine

/**
 * v1.4 点封面直接播放：决定从哪条线路、哪一集、哪个位置开始（纯逻辑，便于单元测试）。
 *
 * 优先级：
 * 1. 有观看记录 → 记录里的线路 + 集数 + 进度（那条线路没有这一集时，换记住的最快线路）
 * 2. 没有记录 → 第 1 集；线路 = 记住的最快线路 → 本次测速最快 → 第一条
 */
object StartPick {
    data class Target(val line: Int, val ep: Int, val positionMs: Long)

    /** 进度距离结尾不足 10 秒或不到 5 秒，视为从头播 */
    fun resumePosition(position: Long, duration: Long): Long =
        if (duration > 0 && position in 5_000 until duration - 10_000) position else 0L

    fun choose(
        lines: List<PlayLine>,
        historyLine: Int?,
        historyEp: Int?,
        historyPos: Long = 0,
        historyDur: Long = 0,
        rememberedLineName: String? = null,
        latencies: Map<Int, Long> = emptyMap(),
    ): Target {
        if (lines.isEmpty()) return Target(0, 0, 0)
        val remembered = rememberedLineName?.let { n -> lines.indexOfFirst { it.name == n } }?.takeIf { it >= 0 }
        val fastest = latencies.filter { it.value >= 0 && it.key in lines.indices }.minByOrNull { it.value }?.key
        if (historyEp != null && historyEp >= 0) {
            // 记录里的集数在候选线路上存在才用该线路
            val candidates = listOfNotNull(historyLine?.takeIf { it in lines.indices }, remembered, fastest, 0)
            val line = candidates.firstOrNull { historyEp in lines[it].episodes.indices }
                ?: candidates.first()
            val ep = historyEp.coerceIn(0, (lines[line].episodes.size - 1).coerceAtLeast(0))
            val pos = if (ep == historyEp) resumePosition(historyPos, historyDur) else 0L
            return Target(line, ep, pos)
        }
        val line = remembered ?: fastest ?: 0
        return Target(line, 0, 0)
    }
}

/** 预加载下一集的时机（v1.4）：ExoPlayer 在本集剩余 ≤ 120 秒时才把下一集加入播放列表，前 30 秒由 PreloadConfiguration 预缓冲 */
object NextPreload {
    const val NEAR_END_MS = 120_000L
    const val PRELOAD_US = 30_000_000L

    fun shouldStart(positionMs: Long, durationMs: Long, exo: Boolean): Boolean {
        if (!exo) return true                       // 其它内核：只提前解析地址，越早越好
        if (durationMs <= 0) return false
        return durationMs - positionMs <= NEAR_END_MS
    }
}

/** 记住「这个源 + 这部片」最快的线路（按线路名记，线路顺序变了也认得）。最多 600 条，超出删最旧的 */
interface KeyValueStore {
    fun get(key: String): String?
    fun put(key: String, value: String)
    fun remove(key: String)
    fun keys(): Set<String>
}

class MapStore : KeyValueStore {
    private val m = LinkedHashMap<String, String>()
    override fun get(key: String) = m[key]
    override fun put(key: String, value: String) { m[key] = value }
    override fun remove(key: String) { m.remove(key) }
    override fun keys(): Set<String> = m.keys.toSet()
}

class PrefsStore(context: Context, name: String) : KeyValueStore {
    private val sp = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    override fun get(key: String): String? = sp.getString(key, null)
    override fun put(key: String, value: String) { sp.edit().putString(key, value).apply() }
    override fun remove(key: String) { sp.edit().remove(key).apply() }
    override fun keys(): Set<String> = sp.all.keys
}

class LineMemory(private val store: KeyValueStore, private val cap: Int = 600, private val now: () -> Long = System::currentTimeMillis) {
    /** 值格式：时间戳|耗时ms|线路名 */
    fun fastestLine(vodKey: String): String? = store.get(vodKey)?.split('|', limit = 3)?.getOrNull(2)

    fun remember(vodKey: String, lineName: String, latencyMs: Long) {
        if (lineName.isBlank() || latencyMs < 0) return
        store.put(vodKey, "${now()}|$latencyMs|$lineName")
        val keys = store.keys()
        if (keys.size > cap) {
            keys.sortedBy { store.get(it)?.substringBefore('|')?.toLongOrNull() ?: 0L }
                .take(keys.size - cap).forEach { store.remove(it) }
        }
    }

    /** 测速结果（下标 → ms）里取最快的记下来 */
    fun rememberResults(vodKey: String, lines: List<PlayLine>, results: Map<Int, Long>) {
        val best = results.filter { it.value >= 0 && it.key in lines.indices }.minByOrNull { it.value } ?: return
        remember(vodKey, lines[best.key].name, best.value)
    }
}
