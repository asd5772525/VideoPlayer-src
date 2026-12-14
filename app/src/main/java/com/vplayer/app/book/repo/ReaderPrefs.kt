package com.vplayer.app.book.repo

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** v1.6 阅读 / 书架设置（单独的 SharedPreferences，不动视频设置） */
data class ReaderConfig(
    val fontSp: Int = 19,
    val lineSpacing: Float = 1.7f,
    val marginDp: Int = 22,
    /** 0 深色 · 1 羊皮纸 · 2 浅色 */
    val theme: Int = 0,
    /** -1 跟随系统，否则 0.05..1 */
    val brightness: Float = -1f,
    val keepScreenOn: Boolean = true,
    /** true 翻页 · false 上下滚动 */
    val pageMode: Boolean = true,
    val volumeKeys: Boolean = true,
    val adFilter: Boolean = true,
    val adWords: List<String> = emptyList(),
    /** 漫画：true 条漫（上下）· false 单页 */
    val comicStrip: Boolean = true,
    val hiddenGroups: Set<String> = emptySet(),
    val checkKeyword: String = "我的",
    /** 书架排序：0 最近 · 1 书名 */
    val shelfSort: Int = 0,
    /** 书架当前页：0 小说 · 1 漫画 */
    val shelfTab: Int = 0,
    val searchConcurrency: Int = 4,
    val searchTimeoutSec: Int = 20,
    /** v1.6.1 订阅里删掉的书源：本机改过的也删（默认）；打开后保留并标「已从订阅移除」 */
    val keepEditedSubSources: Boolean = false,
)

class ReaderPrefs(context: Context) {
    private val sp = context.getSharedPreferences("book_prefs", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(load())
    val state: StateFlow<ReaderConfig> = _state
    val value get() = _state.value

    private fun load() = ReaderConfig(
        fontSp = sp.getInt("fontSp", 19),
        lineSpacing = sp.getFloat("lineSpacing", 1.7f),
        marginDp = sp.getInt("marginDp", 22),
        theme = sp.getInt("theme", 0),
        brightness = sp.getFloat("brightness", -1f),
        keepScreenOn = sp.getBoolean("keepScreenOn", true),
        pageMode = sp.getBoolean("pageMode", true),
        volumeKeys = sp.getBoolean("volumeKeys", true),
        adFilter = sp.getBoolean("adFilter", true),
        adWords = sp.getString("adWords", "")!!.split('\n').map { it.trim() }.filter { it.isNotEmpty() },
        comicStrip = sp.getBoolean("comicStrip", true),
        hiddenGroups = sp.getStringSet("hiddenGroups", emptySet())!!.toSet(),
        checkKeyword = sp.getString("checkKeyword", "我的")!!,
        shelfSort = sp.getInt("shelfSort", 0),
        shelfTab = sp.getInt("shelfTab", 0),
        searchConcurrency = sp.getInt("searchConcurrency", 4),
        searchTimeoutSec = sp.getInt("searchTimeoutSec", 20),
        keepEditedSubSources = sp.getBoolean("keepEditedSubSources", false),
    )

    fun update(f: (ReaderConfig) -> ReaderConfig) {
        val n = f(_state.value)
        sp.edit()
            .putInt("fontSp", n.fontSp.coerceIn(12, 36)).putFloat("lineSpacing", n.lineSpacing.coerceIn(1.0f, 2.6f))
            .putInt("marginDp", n.marginDp.coerceIn(8, 48)).putInt("theme", n.theme).putFloat("brightness", n.brightness)
            .putBoolean("keepScreenOn", n.keepScreenOn).putBoolean("pageMode", n.pageMode).putBoolean("volumeKeys", n.volumeKeys)
            .putBoolean("adFilter", n.adFilter).putString("adWords", n.adWords.joinToString("\n"))
            .putBoolean("comicStrip", n.comicStrip).putStringSet("hiddenGroups", n.hiddenGroups)
            .putString("checkKeyword", n.checkKeyword).putInt("shelfSort", n.shelfSort).putInt("shelfTab", n.shelfTab)
            .putInt("searchConcurrency", n.searchConcurrency.coerceIn(1, 8)).putInt("searchTimeoutSec", n.searchTimeoutSec.coerceIn(5, 60))
            .putBoolean("keepEditedSubSources", n.keepEditedSubSources)
            .apply()
        _state.value = load()
    }

    fun adFilter(): com.vplayer.app.book.local.BookAdFilter = value.let { com.vplayer.app.book.local.BookAdFilter(it.adFilter, it.adWords) }
}
