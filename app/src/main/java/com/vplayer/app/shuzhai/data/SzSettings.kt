package com.vplayer.app.shuzhai.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** 下载 / 追更 / 保存位置 / 去广告设置（存 kv 表） */
@Serializable
data class SzSettings(
    val taskWorkers: Int = 2,
    val chapterWorkers: Int = 3,
    val imageWorkers: Int = 6,
    /** 每章 / 每话之间的间隔（秒） */
    val interval: Float = 0.3f,
    val proxy: String = "",
    /** 站点 id → Cookie（只用于下载你自己已购买的章节） */
    val cookies: Map<String, String> = emptyMap(),
    /** 每隔几小时自动检查连载作品的新章节；0 = 不自动 */
    val autoUpdateHours: Int = 12,
    val keepLog: Int = 200,
    /** 下载完成后自动另存到这个文件夹（SAF 树地址）；空 = 只放在书架 */
    val exportTree: String = "",
    val exportTreeName: String = "",
    /** 小说另存格式：txt / epub；漫画和图集固定存图片文件夹 */
    val exportFormat: String = "txt",
    val wifiOnly: Boolean = false,
    val adFilter: Boolean = true,
    val adRules: List<String> = DEFAULT_FILTERS,
    val adWords: List<String> = emptyList(),
) {
    fun clamp() = copy(
        taskWorkers = taskWorkers.coerceIn(1, 4), chapterWorkers = chapterWorkers.coerceIn(1, 8), imageWorkers = imageWorkers.coerceIn(1, 12),
        interval = interval.coerceIn(0f, 10f), autoUpdateHours = autoUpdateHours.coerceIn(0, 168), keepLog = keepLog.coerceIn(50, 1000),
        proxy = proxy.trim(), cookies = cookies.mapValues { (_, v) -> v.replace(Regex("[\r\n]+"), " ").trim().removePrefix("Cookie:").removePrefix("cookie:").trim().take(8000) }
            .filterValues { it.isNotEmpty() },
        exportFormat = if (exportFormat == "epub") "epub" else "txt",
        adRules = adRules.map { it.take(300) }.filter { r -> r.isNotBlank() && runCatching { Regex(r) }.isSuccess }.take(200),
        adWords = adWords.map { it.trim().take(100) }.filter { it.isNotEmpty() }.take(500),
    )

    companion object {
        val DEFAULT_FILTERS = listOf(
            """(?:www|m|wap)\.[a-z0-9\-]+\.(?:com|net|org|cc|la|co|info|top|me|tw|cn|vip|xyz)""", """https?://\S+""",
            "本书由.{0,20}(?:整理|首发|提供|收集)", "(?:更多|最新|免费).{0,10}(?:精彩|章节|小说).{0,10}(?:请|尽在|访问|下载)",
            "(?:请记住|一秒记住|记住).{0,10}(?:本站|网址|域名)", "(?:手机|移动)(?:用户|阅读|版).{0,15}(?:请|访问|浏览)",
            "(?:txt|TXT|电子书).{0,8}(?:下载|全集|免费)", "(?:求|投).{0,4}(?:月票|推荐票|收藏|打赏)", "(?:天才|喜欢).{0,6}一秒记住",
            "(?:看|阅读)(?:最新|完整)章节.{0,10}(?:到|上|请)", "本章未完.{0,10}点击下一页", "[-=*]{6,}")
    }
}

class SzSettingsRepo(private val store: SzStore) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val _state = MutableStateFlow(load())
    val state: StateFlow<SzSettings> = _state
    val value get() = _state.value

    private fun load(): SzSettings = store.kvGet("settings")?.let { runCatching { json.decodeFromString<SzSettings>(it) }.getOrNull() } ?: SzSettings()

    fun update(f: (SzSettings) -> SzSettings): SzSettings {
        val n = f(_state.value).clamp()
        store.kvSet("settings", json.encodeToString(n))
        _state.value = n
        return n
    }
}
