package com.vplayer.app.shuzhai.site

import com.vplayer.app.shuzhai.core.HttpError
import com.vplayer.app.shuzhai.core.SzNet
import com.vplayer.app.shuzhai.core.Txt
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonNull

/** 搜索结果 */
@Serializable
data class Hit(val id: String, val title: String, val author: String = "", val cover: String = "")

/** 章节（extra：站点自己要的字段，例如 cid / newid / maybePaid） */
@Serializable
data class Ch(
    val title: String, val url: String, val part: String = "", val locked: Boolean = false,
    val extra: Map<String, String> = emptyMap(),
) {
    val fullTitle get() = if (part.isNotBlank()) "$part $title" else title
}

/** 作品资料 */
@Serializable
data class Work(
    val title: String, val author: String = "", val description: String = "", val cover: String = "", val status: String = "",
    val chapters: List<Ch> = emptyList(), val extra: Map<String, String> = emptyMap(),
)

/**
 * 站点适配器（移植自 shuzhai crawler/sites.py）：每个站点一个对象。
 * novel：text(ch, work) → 纯文本（一段一行）；comic（含图集）：images(ch, work) → 图片网址
 */
abstract class Site {
    abstract val id: String
    abstract val name: String
    abstract val base: String
    open val type: String = TYPE_NOVEL
    open val note: String = ""
    open val charset: String? = null
    open val imgReferer: String? = null
    /** 图集站：一套写真 = 一部作品（只有一章） */
    open val gallery: Boolean = false

    fun cookie(): String = SzNet.cookies[id].orEmpty()
    fun paid(): Boolean = Regex("付费|VIP", RegexOption.IGNORE_CASE).containsMatchIn(note)
    fun url(u: String) = Txt.absUrl(u, base)
    open fun referer(ch: Ch): String = imgReferer ?: base
    open fun idFromUrl(u: String): String? = null

    fun get(u: String, referer: String? = base, data: Any? = null, headers: Map<String, String> = emptyMap(), charset: String? = this.charset): String =
        SzNet.text(url(u), charset, data, referer, cookie(), headers).first

    fun getFull(u: String, referer: String? = base, data: Any? = null, headers: Map<String, String> = emptyMap()): Pair<String, String> =
        SzNet.text(url(u), charset, data, referer, cookie(), headers)

    fun json(u: String, referer: String? = base, headers: Map<String, String> = emptyMap()): JsonObject {
        val s = get(u, referer, headers = headers)
        return parseJson(s) as? JsonObject ?: throw HttpError("返回的不是 JSON（$u）")
    }

    abstract fun search(q: String): List<Hit>
    abstract fun info(wid: String): Work
    open fun text(ch: Ch, work: Work): String = throw UnsupportedOperationException()
    open fun images(ch: Ch, work: Work): List<String> = throw UnsupportedOperationException()

    companion object {
        const val TYPE_NOVEL = "novel"
        const val TYPE_COMIC = "comic"
    }
}

internal fun m(p: String, s: String, g: Int = 1) = Txt.m(p, s, g)
internal fun m(p: String, s: String, flags: Set<RegexOption>) = Txt.m(p, s, 1, flags)
internal fun all(p: String, s: String) = Txt.all(p, s)
internal fun between(s: String, a: String? = null, b: String? = null) = Txt.between(s, a, b)
internal fun label(h: String?) = Txt.label(h)

internal fun <T> List<T>.dedupBy(key: (T) -> String): List<T> {
    val seen = HashSet<String>(); val out = ArrayList<T>()
    for (x in this) if (seen.add(key(x))) out += x
    return out
}

internal val LooseJson = Json { ignoreUnknownKeys = true; isLenient = true }
internal fun parseJson(s: String): JsonElement? = runCatching { LooseJson.parseToJsonElement(s) }.getOrNull()
internal fun JsonElement?.str(): String = (this as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content ?: ""
internal fun JsonObject?.str(k: String): String = this?.get(k).str()
internal fun JsonObject?.obj(k: String): JsonObject? = this?.get(k) as? JsonObject
internal fun JsonObject?.arr(k: String): JsonArray? = this?.get(k) as? JsonArray
internal fun JsonObject?.num(k: String): Double = this?.get(k).str().toDoubleOrNull() ?: 0.0
internal fun JsonObject?.bool(k: String): Boolean? = this?.get(k).str().let { if (it == "true") true else if (it == "false") false else null }
internal fun JsonArray?.objects(): List<JsonObject> = this?.mapNotNull { it as? JsonObject } ?: emptyList()
