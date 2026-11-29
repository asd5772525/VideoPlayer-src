package com.vplayer.app.util

import com.vplayer.app.data.model.Vod

/** v1.3 界面里的小逻辑（纯函数，便于单元测试） */
object ContinueLabel {
    /** 「第 N 集 · 剩 X 分钟」；单集片只显示「剩 X 分钟」 */
    fun of(epIndex: Int, epCount: Int, positionMs: Long, durationMs: Long): String {
        val ep = if (epCount > 1) "第 ${epIndex + 1} 集" else ""
        val rest = if (durationMs > 0) {
            val left = (durationMs - positionMs).coerceAtLeast(0)
            when {
                Watched.isWatched(positionMs, durationMs) -> "即将看完"
                else -> "剩 ${((left + 59_999) / 60_000).coerceAtLeast(1)} 分钟"
            }
        } else ""
        return listOf(ep, rest).filter { it.isNotEmpty() }.joinToString(" · ").ifEmpty { "继续观看" }
    }
}

object Watched {
    const val RATIO = 0.9
    fun isWatched(positionMs: Long, durationMs: Long) = durationMs > 0 && positionMs >= durationMs * RATIO
}

/** 片尾「N 秒后播放下一集」：剩余 ≤ 5 秒（有片尾跳过时以片尾开始处为准）时返回剩余秒数，否则 null */
object NextCountdown {
    const val SECONDS = 5

    fun secondsLeft(positionMs: Long, durationMs: Long, outroSec: Int): Int? {
        if (durationMs <= 0 || positionMs <= 0) return null
        val end = durationMs - outroSec.coerceAtLeast(0) * 1000L
        val left = end - positionMs
        if (left > SECONDS * 1000L || left < -500) return null
        return ((left + 999) / 1000).toInt().coerceIn(0, SECONDS)
    }
}

/** 睡眠定时：0 关闭；-1 播完本集；其它 = 分钟 */
object SleepTimer {
    const val OFF = 0
    const val END_OF_EPISODE = -1
    val OPTIONS = listOf(OFF to "关闭", END_OF_EPISODE to "播完本集", 15 to "15 分钟", 30 to "30 分钟", 60 to "60 分钟")

    fun deadline(mode: Int, now: Long): Long = if (mode > 0) now + mode * 60_000L else 0L

    fun label(mode: Int, deadline: Long, now: Long): String = when {
        mode == END_OF_EPISODE -> "本集结束后暂停"
        mode > 0 && deadline > now -> "${((deadline - now) + 59_999) / 60_000} 分钟后暂停"
        else -> ""
    }
}

/**
 * 分类页 年份 / 地区 筛选：苹果CMS 没有标准的筛选参数，只能在「已加载的页面」上本地筛选。
 * 源没有返回 vod_year / vod_area 字段时不显示筛选条。
 */
object CategoryFilter {
    fun years(list: Collection<Vod>): List<String> = list.mapNotNull { it.year.trim().take(4).takeIf { y -> y.length == 4 && y.all(Char::isDigit) } }
        .distinct().sortedDescending()

    fun areas(list: Collection<Vod>): List<String> = list.flatMap { splitArea(it.area) }
        .groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.map { it.key }.take(20)

    private fun splitArea(a: String) = a.split(',', '，', '/', ' ', '、').map { it.trim() }.filter { it.isNotEmpty() && it != "未知" }

    fun matches(v: Vod, year: String?, area: String?): Boolean =
        (year == null || v.year.trim().startsWith(year)) && (area == null || area in splitArea(v.area))
}

/** 选集格子里的短名：「第 03 集」→「03」，其它超过 6 个字截断 */
object EpName {
    fun short(name: String, i: Int): String {
        val m = Regex("第\\s*0*(\\d+)\\s*[集期话]").find(name)
        if (m != null) return m.groupValues[1].padStart(2, '0')
        return if (name.length <= 6) name else name.take(6)
    }
}
