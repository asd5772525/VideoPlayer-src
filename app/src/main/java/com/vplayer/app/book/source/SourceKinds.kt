package com.vplayer.app.book.source

import com.vplayer.app.book.rule.JsonPath
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * v1.6.1 导入时自动区分「阅读」的书源和订阅源（RSS 源）：
 * - 有 bookSourceUrl → 书源
 * - 没有 bookSourceUrl、有 sourceUrl（再加上 sourceName / ruleArticles / singleUrl / sortUrl 之一）→ 订阅源
 * 单个对象或数组都行，混在一个数组里的会分开。
 */
object SourceKinds {
    data class Split(val books: List<JsonObject>, val rss: List<JsonObject>, val unknown: Int)

    fun isBook(o: JsonObject) = (o["bookSourceUrl"] as? JsonPrimitive)?.content?.isNotBlank() == true
    fun isRss(o: JsonObject): Boolean {
        if (isBook(o)) return false
        val url = (o["sourceUrl"] as? JsonPrimitive)?.content?.trim().orEmpty()
        if (url.isEmpty()) return false
        val single = (o["singleUrl"] as? JsonPrimitive)?.booleanOrNull == true
        return single || listOf("ruleArticles", "sourceName", "sortUrl", "ruleTitle").any { o.containsKey(it) }
    }

    /** 不是 JSON（或不是对象 / 数组）返回 null */
    fun split(text: String): Split? {
        val t = text.trim().removePrefix("\uFEFF")
        if (!(t.startsWith("{") || t.startsWith("["))) return null
        val e = runCatching { JsonPath.parse(t) }.getOrNull() ?: return null
        val arr = when (e) { is JsonArray -> e.toList(); is JsonObject -> listOf(e); else -> return null }
        val objs = arr.filterIsInstance<JsonObject>()
        val books = objs.filter(::isBook)
        val rss = objs.filter(::isRss)
        return Split(books, rss, arr.size - books.size - rss.size)
    }

    fun toArray(list: List<JsonObject>): String = JsonArray(list).toString()
}
