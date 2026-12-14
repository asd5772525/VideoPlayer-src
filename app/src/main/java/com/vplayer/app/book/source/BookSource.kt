package com.vplayer.app.book.source

import com.vplayer.app.book.rule.JsonPath
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * v1.6 「阅读」(Legado) 书源。原始 JSON 原样保存（不认识的字段也保留，导出时还给用户），
 * 这里只提供引擎要用的字段。App 不内置任何书源。
 */
class BookSource(val json: JsonObject) {
    private fun str(k: String): String = (json[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content ?: ""
    private fun obj(k: String): Rules {
        val e = json[k]
        val o = when (e) {
            is JsonObject -> e
            // 有的导出把规则对象写成字符串
            is JsonPrimitive -> if (e.isString) (JsonPath.parse(e.content) as? JsonObject) else null
            else -> null
        }
        return Rules(o ?: JsonObject(emptyMap()))
    }

    val url: String get() = str("bookSourceUrl").trim()
    val name: String get() = str("bookSourceName").ifBlank { url }
    val group: String get() = str("bookSourceGroup")
    /** 分组可以用英文 / 中文逗号、分号分隔多个 */
    val groups: List<String> get() = splitGroups(group)
    /** 0 文字（图片章节自动识别）· 1 音频（不支持）· 2 图片（漫画）· 3 文件（不支持） */
    val type: Int get() = (json["bookSourceType"] as? JsonPrimitive)?.intOrNull ?: 0
    val enabled: Boolean get() = (json["enabled"] as? JsonPrimitive)?.booleanOrNull ?: true
    val header: String get() = str("header")
    val searchUrl: String get() = str("searchUrl")
    val exploreUrl: String get() = str("exploreUrl")
    val enabledExplore: Boolean get() = (json["enabledExplore"] as? JsonPrimitive)?.booleanOrNull ?: true
    val bookUrlPattern: String get() = str("bookUrlPattern")
    val enabledCookieJar: Boolean get() = (json["enabledCookieJar"] as? JsonPrimitive)?.booleanOrNull ?: false
    val loginUrl: String get() = str("loginUrl")
    val respondTime: Long get() = (json["respondTime"] as? JsonPrimitive)?.longOrNull ?: 0
    val comment: String get() = str("bookSourceComment")
    val ruleSearch get() = obj("ruleSearch")
    val ruleExplore get() = obj("ruleExplore").takeIf { !it.isEmpty() } ?: ruleSearch
    val ruleBookInfo get() = obj("ruleBookInfo")
    val ruleToc get() = obj("ruleToc")
    val ruleContent get() = obj("ruleContent")

    fun with(vararg kv: Pair<String, Any?>): BookSource = BookSource(buildJsonObject {
        json.forEach { (k, v) -> put(k, v) }
        kv.forEach { (k, v) ->
            put(k, when (v) { null -> JsonNull; is Boolean -> JsonPrimitive(v); is Number -> JsonPrimitive(v); is JsonElement -> v; else -> JsonPrimitive(v.toString()) })
        }
    })

    class Rules(val o: JsonObject) {
        fun isEmpty() = o.isEmpty()
        operator fun get(k: String): String = (o[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content ?: ""
    }

    companion object {
        fun splitGroups(g: String): List<String> = g.split(',', '，', ';', '；').map { it.trim() }.filter { it.isNotEmpty() }

        /** 解析粘贴的文本 / 文件 / 订阅：单个对象或数组；没有 bookSourceUrl 的项跳过 */
        fun parseMany(text: String): List<BookSource> {
            val t = text.trim().removePrefix("\uFEFF")
            if (!(t.startsWith("{") || t.startsWith("["))) throw NotSourceJson()
            val e = JsonPath.parse(t) ?: throw NotSourceJson()
            val arr = when (e) { is JsonArray -> e.toList(); is JsonObject -> listOf(e); else -> throw NotSourceJson() }
            val out = arr.mapNotNull { (it as? JsonObject)?.let(::BookSource) }.filter { it.url.isNotBlank() }
            if (out.isEmpty() && arr.isNotEmpty()) throw NotSourceJson()
            return out
        }
    }

    class NotSourceJson : Exception("不是书源 JSON")
}

/** exploreUrl 的一项（发现 / 排行） */
data class ExploreKind(val title: String, val url: String)

object ExploreParser {
    /** JSON 数组 [{title,url,style}] 或旧的「标题::地址」多行（&& 或换行分隔）。以 @js: / <js> 开头的由调用方先算出结果再传进来 */
    fun parse(text: String): List<ExploreKind> {
        val t = text.trim()
        if (t.isEmpty()) return emptyList()
        if (t.startsWith("[")) {
            val arr = JsonPath.parse(t) as? JsonArray ?: return emptyList()
            return arr.mapNotNull { e ->
                val o = e as? JsonObject ?: return@mapNotNull null
                val title = (o["title"] as? JsonPrimitive)?.content ?: return@mapNotNull null
                val url = (o["url"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content ?: ""
                ExploreKind(title, url)
            }
        }
        return t.split("&&", "\n").map { it.trim() }.filter { it.isNotEmpty() }.map { line ->
            val i = line.indexOf("::")
            if (i < 0) ExploreKind(line, "") else ExploreKind(line.substring(0, i).trim(), line.substring(i + 2).trim())
        }
    }
}
