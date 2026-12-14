package com.vplayer.app.book.rule

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.net.URLEncoder
import java.nio.charset.Charset

/**
 * v1.6 书源地址规则 → 请求。
 * - `{{key}}` `{{page}}` `{{任意 JS}}`、`<1,2,3>` 按页取值、旧写法 searchKey / searchPage
 * - 整条 `@js:` / `<js></js>`：result = 地址规则文本，返回值作为地址
 * - 结尾的 `,{"method":"POST","body":"a=b","charset":"gbk","headers":{…},"webView":true}` 选项
 * - 查询参数 / 表单按声明的字符集编码（已经是 %XX 的不再编码），相对地址按书源地址 / 当前页补全
 */
class AnalyzeUrl(
    private val ruleUrl: String,
    private val key: String? = null,
    private val page: Int = 1,
    private val baseUrl: String = "",
    private val sourceUrl: String = "",
    private val sourceHeaders: Map<String, String> = emptyMap(),
    private val rule: AnalyzeRule? = null,
) {
    var url: String = ""; private set
    var method = "GET"; private set
    var charset: String? = null; private set
    var body: String? = null; private set
    val headers = LinkedHashMap<String, String>()

    fun build(): BookRequest {
        var u = ruleUrl.trim()
        val binds = mapOf("key" to (key ?: ""), "page" to page, "baseUrl" to baseUrl)
        // 整条 JS
        if (u.startsWith("@js:", true)) u = runJs(u.substring(4), "", binds)
        else if (u.contains("<js>", true)) {
            val a = u.indexOf("<js>", ignoreCase = true)
            val b = u.indexOf("</js>", a, ignoreCase = true).let { if (it < 0) u.length else it }
            val before = u.substring(0, a)
            val after = if (b + 5 <= u.length) u.substring(minOf(b + 5, u.length)) else ""
            u = runJs(u.substring(a + 4, b), before, binds) + after
        }
        // <a,b,c> 按页取值
        u = Regex("<([^<>]*,[^<>]*)>").replace(u) { m -> m.groupValues[1].split(',').let { l -> l.getOrElse(page - 1) { l.last() }.trim() } }
        // {{…}}
        u = Regex("\\{\\{([\\s\\S]*?)\\}\\}").replace(u) { m ->
            when (val inner = m.groupValues[1].trim()) {
                "key" -> key ?: ""
                "page" -> page.toString()
                else -> runJs(inner, "", binds)
            }
        }
        // 旧写法
        if (key != null) u = u.replace("searchKey", key)
        u = Regex("searchPage([-+]1)?").replace(u) { m -> (page + (m.groupValues[1].takeIf { it.isNotEmpty() }?.toInt() ?: 0)).toString() }

        // 选项
        var opt: JsonObject? = null
        for (m in Regex("\\s*,\\s*(?=\\{)").findAll(u)) {
            val o = JsonPath.parse(u.substring(m.range.last + 1)) as? JsonObject
            if (o != null) { opt = o; u = u.substring(0, m.range.first); break }
        }
        sourceHeaders.forEach { (k, v) -> headers[k] = v }
        opt?.let { o ->
            fun s(k: String) = (o[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content
            s("method")?.let { method = it.uppercase() }
            charset = s("charset")?.takeIf { it.isNotBlank() }
            body = when (val b = o["body"]) { null, is JsonNull -> null; is JsonPrimitive -> b.content; else -> b.toString() }
            when (val h = o["headers"]) {
                is JsonObject -> h.forEach { (k, v) -> headers[k] = JsonPath.stringOf(v) }
                is JsonPrimitive -> (JsonPath.parse(h.content) as? JsonObject)?.forEach { (k, v) -> headers[k] = JsonPath.stringOf(v) }
                else -> {}
            }
            val wv = o["webView"]
            if (wv != null && wv !is JsonNull && JsonPath.stringOf(wv).let { it.isNotBlank() && it != "false" && it != "0" })
                throw RuleError("不支持 webView 选项（需要浏览器执行网页）")
            s("js")?.takeIf { it.isNotBlank() }?.let { code -> u = runJs(code, u, binds) }
        }
        u = UrlUtil.absolute(baseUrl.ifBlank { sourceUrl }, u.trim())
        if (!u.startsWith("http://", true) && !u.startsWith("https://", true)) throw RuleError("地址不完整：$u")
        val cs = charset?.let { runCatching { Charset.forName(BookHttp.normalize(it)) }.getOrElse { throw RuleError("不认识的字符集：$charset") } } ?: Charsets.UTF_8
        url = encodeQuery(u, cs)
        var bytes: ByteArray? = null
        var ct: String? = null
        if (method == "POST") {
            val b = body ?: ""
            val t = b.trimStart()
            if (t.startsWith("{") || t.startsWith("[")) { bytes = b.toByteArray(cs); ct = "application/json; charset=${cs.name()}" }
            else { bytes = encodeForm(b, cs).toByteArray(Charsets.US_ASCII); ct = "application/x-www-form-urlencoded" }
            headers.keys.firstOrNull { it.equals("Content-Type", true) }?.let { ct = headers[it] }
        }
        return BookRequest(url, method, bytes, ct, LinkedHashMap(headers), charset)
    }

    private class Optional<T>(val value: T) { companion object { fun <T> of(v: T) = Optional(v) } }

    private fun runJs(code: String, result: String, binds: Map<String, Any?>): String {
        val r = rule ?: AnalyzeRule(null, baseUrl, RuleContext())
        // v1.6 联网测试发现：以前这里用完直接 remove，把搜索时 WebBook 设好的 key / page 也删了，
        // 列表规则里的 JS 再用 key 就报「key is not defined」。现在用完恢复原值。
        val saved = binds.keys.associateWith { k -> if (r.ctx.extraBindings.containsKey(k)) Optional.of(r.ctx.extraBindings[k]) else null }
        r.ctx.extraBindings.putAll(binds)
        return try { r.js(code, result)?.toString() ?: "" } finally {
            saved.forEach { (k, v) -> if (v == null) r.ctx.extraBindings.remove(k) else r.ctx.extraBindings[k] = v.value }
        }
    }

    companion object {
        private val PCT = Regex("%[0-9A-Fa-f]{2}")

        fun encodeValue(v: String, cs: Charset): String {
            // 已经编码过（只有 ASCII 且含 %XX）或不需要编码 → 原样
            if (v.all { it.code < 128 } && (PCT.containsMatchIn(v) || Regex("^[A-Za-z0-9._~*\\-]*$").matches(v))) return v
            return URLEncoder.encode(v, cs.name())
        }

        fun encodeForm(form: String, cs: Charset): String = form.split('&').joinToString("&") { kv ->
            val i = kv.indexOf('=')
            if (i < 0) encodeValue(kv, cs) else kv.substring(0, i) + "=" + encodeValue(kv.substring(i + 1), cs)
        }

        fun encodeQuery(u: String, cs: Charset): String {
            val q = u.indexOf('?')
            val hash = u.indexOf('#').let { if (it < 0) u.length else it }
            val path = (if (q < 0) u.substring(0, hash) else u.substring(0, q)).let { p ->
                // 路径里的中文 / 空格按 UTF-8 编码（浏览器行为）
                buildString { p.forEach { c -> if (c.code >= 128 || c == ' ') append(URLEncoder.encode(c.toString(), "UTF-8").replace("+", "%20")) else append(c) } }
            }
            if (q < 0) return path + u.substring(hash)
            return path + "?" + encodeForm(u.substring(q + 1, maxOf(q + 1, hash)), cs) + u.substring(hash)
        }

        /** 书源 header 字段：JSON 字符串（也可能是 @js: / <js>，由调用方先算） */
        fun parseHeaders(text: String): Map<String, String> {
            val o = JsonPath.parse(text.trim()) as? JsonObject ?: return emptyMap()
            return o.mapValues { JsonPath.stringOf(it.value) }
        }
    }
}
