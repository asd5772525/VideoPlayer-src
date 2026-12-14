package com.vplayer.app.book.source

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

/**
 * v1.6.1 书源格式检查：App 不支持的写法（和 README「暂不支持」、后台「书源测试」的格式检查是同一张表，
 * 后台 JS 的 lintSource 按同样规则实现，scripts/admin.test.mjs 和 V161Test 用同一份夹具对照）。
 */
object SourceLint {
    /** code → 说明。顺序就是显示顺序 */
    val FEATURES: Map<String, String> = linkedMapOf(
        "allinone" to "AllInOne 正则（: 开头）",
        "webview" to "webView / 浏览器",
        "login" to "登录界面",
        "audio" to "音频书源",
        "file" to "文件类书源",
        "pagelist" to "复杂 <a,b> 分页",
    )

    val RULE_GROUPS = listOf("ruleSearch", "ruleExplore", "ruleBookInfo", "ruleToc", "ruleContent")
    private val URL_FIELDS = listOf("searchUrl", "exploreUrl")

    data class Issue(val code: String, val where: String)

    private fun str(o: JsonObject, k: String) = (o[k] as? JsonPrimitive)?.takeIf { it.isString || it.content != "null" }?.content.orEmpty()

    private fun rules(o: JsonObject, k: String): Map<String, String> = when (val e = o[k]) {
        is JsonObject -> e.mapNotNull { (rk, v) -> (v as? JsonPrimitive)?.content?.let { rk to it } }.toMap()
        else -> emptyMap()
    }

    fun lint(o: JsonObject): List<Issue> {
        val out = LinkedHashSet<Issue>()
        RULE_GROUPS.forEach { g ->
            rules(o, g).forEach { (k, v) ->
                val t = v.trim()
                if (t.startsWith(":")) out += Issue("allinone", "$g.$k")
                if (WEBVIEW.containsMatchIn(v)) out += Issue("webview", "$g.$k")
                if (k == "webJs" && t.isNotEmpty()) out += Issue("webview", "$g.$k")
            }
        }
        URL_FIELDS.forEach { f ->
            val v = str(o, f)
            if (WEBVIEW.containsMatchIn(v) || WEBVIEW_OPT.containsMatchIn(v)) out += Issue("webview", f)
            if (COMPLEX_PAGE.containsMatchIn(v)) out += Issue("pagelist", f)
        }
        if (str(o, "loginUrl").isNotBlank() || str(o, "loginUi").isNotBlank()) out += Issue("login", "loginUrl")
        when ((o["bookSourceType"] as? JsonPrimitive)?.intOrNull) {
            1 -> out += Issue("audio", "bookSourceType")
            3 -> out += Issue("file", "bookSourceType")
        }
        return out.toList()
    }

    /** 小说 / 漫画 / 音频 / 文件：先看 bookSourceType，再按名称 / 分组 / 正文规则猜 */
    fun kind(o: JsonObject): String {
        when ((o["bookSourceType"] as? JsonPrimitive)?.intOrNull) {
            1 -> return "audio"; 2 -> return "comic"; 3 -> return "file"
        }
        val meta = str(o, "bookSourceName") + " " + str(o, "bookSourceGroup")
        if (COMIC_WORDS.containsMatchIn(meta)) return "comic"
        val content = rules(o, "ruleContent")["content"].orEmpty()
        if (Regex("(?i)(@src|img|data-original|imgList)").containsMatchIn(content) && !Regex("(?i)@text|@html|textNodes").containsMatchIn(content)) return "comic"
        return "novel"
    }

    fun enabled(o: JsonObject): Boolean = (o["enabled"] as? JsonPrimitive)?.booleanOrNull ?: true

    /** 必填字段：bookSourceUrl、bookSourceName；能搜索要 searchUrl + ruleSearch.bookList */
    fun missing(o: JsonObject): List<String> = buildList {
        if (str(o, "bookSourceUrl").isBlank()) add("bookSourceUrl")
        if (str(o, "bookSourceName").isBlank()) add("bookSourceName")
        if (str(o, "searchUrl").isBlank()) add("searchUrl")
        if (rules(o, "ruleSearch")["bookList"].isNullOrBlank()) add("ruleSearch.bookList")
    }

    fun parseAll(e: JsonElement): List<JsonObject> = when (e) {
        is JsonArray -> e.filterIsInstance<JsonObject>()
        is JsonObject -> listOf(e)
        else -> emptyList()
    }

    private val WEBVIEW = Regex("""java\.webView|startBrowser|java\.startBrowserAwait""")
    private val WEBVIEW_OPT = Regex(""""webView"\s*:\s*(true|"true"|1)""")
    private val COMPLEX_PAGE = Regex("""<[^<>]*\{\{[^<>]*,[^<>]*>|<[^<>]*,[^<>]*\{\{[^<>]*>""")
    private val COMIC_WORDS = Regex("(?i)漫画|漫畫|comic|manga|manhua")
}
