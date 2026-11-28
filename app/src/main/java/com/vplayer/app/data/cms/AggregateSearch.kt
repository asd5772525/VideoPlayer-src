package com.vplayer.app.data.cms

import com.vplayer.app.data.model.PlayLine
import com.vplayer.app.data.model.Source
import com.vplayer.app.data.model.Vod
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout

/** 片名归一化：同一部片在不同源里的写法（空格 / 全角 / 标点 / 「国语版」「HD」后缀 / 第二季 vs 第2季）合并成同一个 key */
object TitleNorm {
    private val noise = Regex(
        "(国语版|粤语版|国语|粤语|普通话版|普通话|中字|中文字幕|双语|高清|超清|蓝光|完整版|未删减版?|全集|完结|连载中?|(?<![A-Za-z])(?i:hdtc|tc|ts|hd|bd|1080p|720p|4k))$",
    )
    private val bracketNoise = Regex("[\\[【(（][^\\]】)）]*(国语|粤语|中字|高清|蓝光|HD|BD|TC|1080|4K|完结|更新)[^\\]】)）]*[\\]】)）]")
    private val cnNum = mapOf('一' to 1, '二' to 2, '三' to 3, '四' to 4, '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9, '十' to 10)
    private val season = Regex("第([一二三四五六七八九十]{1,3})([季部])")
    private val seasonEn = Regex("(?i)\\s*(?:season\\s*|s)0*(\\d{1,2})$")

    private fun cnToInt(s: String): Int {
        if (s == "十") return 10
        if (s.length == 2 && s[0] == '十') return 10 + (cnNum[s[1]] ?: 0)
        if (s.length == 2 && s[1] == '十') return (cnNum[s[0]] ?: 0) * 10
        if (s.length == 3 && s[1] == '十') return (cnNum[s[0]] ?: 0) * 10 + (cnNum[s[2]] ?: 0)
        return cnNum[s[0]] ?: 0
    }

    /** 全角 → 半角 */
    private fun halfWidth(s: String): String = buildString(s.length) {
        for (c in s) append(
            when (c) {
                '\u3000' -> ' '
                in '\uFF01'..'\uFF5E' -> (c - 0xFEE0)
                else -> c
            }
        )
    }

    fun normalize(name: String): String {
        var t = halfWidth(name).trim()
        t = bracketNoise.replace(t, "")
        t = season.replace(t) { m -> "第${cnToInt(m.groupValues[1])}${m.groupValues[2]}" }
        t = seasonEn.replace(t) { m -> "第${m.groupValues[1].toInt()}季" }
        var prev: String
        do { prev = t; t = noise.replace(t.trim(), "").trim() } while (t != prev && t.isNotEmpty())
        if (t.isEmpty()) t = halfWidth(name).trim()
        t = t.lowercase().filter { it.isLetterOrDigit() }
        // 「第1季」和不写季数的视为同一部（很多源第一季不标）
        t = t.removeSuffix("第1季")
        return t
    }

    /** 年份兼容：任意一边没有年份就算兼容 */
    fun yearCompatible(a: String, b: String): Boolean {
        val x = a.trim().take(4); val y = b.trim().take(4)
        return x.isEmpty() || y.isEmpty() || x == y
    }
}

/** 某个源搜到的一条 */
data class SourceHit(val source: Source, val vod: Vod, val latencyMs: Long) {
    val epCount: Int get() = vod.lines.maxOfOrNull { it.episodes.size } ?: 0
}

/** 合并后的一部片：多个源的结果，按速度排序 */
data class MergedVod(val key: String, val title: String, val year: String, val pic: String, val hits: List<SourceHit>, val order: Int) {
    val best: SourceHit get() = hits.first()
}

/** 每个源的搜索状态（筛选 chip 用） */
data class SourceSearchState(
    val source: Source,
    val done: Boolean = false,
    val latencyMs: Long = -1,
    val count: Int = 0,
    val error: Throwable? = null,
)

/**
 * 合并器：按 归一化片名 + 年份 合并，结果按到达顺序，精确匹配关键字的排前面。纯逻辑，便于测试。
 */
class SearchMerger(private val keyword: String = "") {
    private val groups = mutableListOf<MergedVod>()
    private val kw = TitleNorm.normalize(keyword)

    fun add(source: Source, list: List<Vod>, latencyMs: Long): List<MergedVod> {
        for (v in list) {
            val n = TitleNorm.normalize(v.name)
            val hit = SourceHit(source, v, latencyMs)
            val i = groups.indexOfFirst { g -> g.key == n && TitleNorm.yearCompatible(g.year, v.year) }
            if (i < 0) {
                groups += MergedVod(n, v.name, v.year.take(4), v.pic, listOf(hit), groups.size)
            } else {
                val g = groups[i]
                if (g.hits.any { it.source.id == source.id && it.vod.id == v.id }) continue
                val hits = (g.hits + hit).sortedWith(compareBy({ it.latencyMs < 0 }, { it.latencyMs }))
                groups[i] = g.copy(year = g.year.ifEmpty { v.year.take(4) }, pic = g.pic.ifEmpty { v.pic }, hits = hits)
            }
        }
        return result()
    }

    fun result(): List<MergedVod> = groups.sortedWith(compareBy({ if (kw.isNotEmpty() && it.key == kw) 0 else 1 }, { it.order }))
}

sealed interface SearchEvent {
    data class Started(val source: Source) : SearchEvent
    data class Done(val source: Source, val list: List<Vod>, val latencyMs: Long) : SearchEvent
    data class Failed(val source: Source, val error: Throwable, val latencyMs: Long) : SearchEvent
}

object AggregateSearch {
    const val CONCURRENCY = 6
    const val TIMEOUT_MS = 10_000L

    /**
     * 并发搜索所有源（最多 [concurrency] 个同时进行，每个源最多 [timeoutMs]），谁先返回先推送谁。
     * @param search 实际的单源搜索（App 里是 CmsRepository.search，测试里是假的）
     */
    fun run(
        sources: List<Source>,
        keyword: String,
        concurrency: Int = CONCURRENCY,
        timeoutMs: Long = TIMEOUT_MS,
        now: () -> Long = System::currentTimeMillis,
        search: suspend (Source, String) -> List<Vod>,
    ): Flow<SearchEvent> = channelFlow {
        val sem = Semaphore(concurrency.coerceAtLeast(1))
        sources.forEach { s ->
            launch {
                sem.withPermit {
                    send(SearchEvent.Started(s))
                    val t0 = now()
                    try {
                        val list = withTimeout(timeoutMs) { search(s, keyword) }
                        send(SearchEvent.Done(s, list, now() - t0))
                    } catch (e: TimeoutCancellationException) {
                        send(SearchEvent.Failed(s, e, now() - t0))
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        send(SearchEvent.Failed(s, e, now() - t0))
                    }
                }
            }
        }
    }

    /** 「换源」：在其它源里找同名（归一化后相同、年份兼容）的片，按速度排序 */
    fun alternatives(merged: List<MergedVod>, title: String, year: String, excludeSourceId: String): List<SourceHit> {
        val n = TitleNorm.normalize(title)
        return merged.filter { it.key == n && TitleNorm.yearCompatible(it.year, year) }
            .flatMap { it.hits }
            .filter { it.source.id != excludeSourceId && it.epCount > 0 }
            .distinctBy { it.source.id }
            .sortedWith(compareBy({ it.latencyMs < 0 }, { it.latencyMs }))
    }
}

/**
 * 换源时保留集数 / 进度：
 * - 找集数和当前线路一样多的线路 → 同一集、同一进度
 * - 否则按集名找（「第5集」）→ 同名集从头播
 * - 都没有 → 第一条线路，集号在范围内就用同一集，否则第 1 集
 */
object SwitchPlan {
    data class Target(val line: Int, val ep: Int, val positionMs: Long, val keptPosition: Boolean)

    fun plan(curEpCount: Int, curEp: Int, curEpName: String, positionMs: Long, target: List<PlayLine>): Target {
        if (target.isEmpty()) return Target(0, 0, 0, false)
        val same = target.indexOfFirst { it.episodes.size == curEpCount }
        if (same >= 0 && curEp in target[same].episodes.indices) return Target(same, curEp, positionMs, true)
        if (curEpName.isNotBlank()) target.forEachIndexed { li, l ->
            val ei = l.episodes.indexOfFirst { it.name == curEpName }
            if (ei >= 0) return Target(li, ei, 0, false)
        }
        val ep = if (curEp in target[0].episodes.indices) curEp else 0
        return Target(0, ep, 0, false)
    }
}
