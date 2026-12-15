package com.vplayer.app.shuzhai.core

import com.vplayer.app.data.net.Http
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.InetSocketAddress
import java.net.Proxy
import java.nio.charset.Charset
import java.util.concurrent.TimeUnit

/** 书斋抓取用的 HTTP（移植自 shuzhai crawler/core.py）：每次请求可带 Referer / Cookie / 编码，失败重试一次 */
class HttpError(msg: String) : RuntimeException(msg)

/** 付费 / 锁定章节：跳过但不算失败 */
class LockedChapter(msg: String) : RuntimeException(msg)

object SzNet {
    const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36"

    /** 由设置注入：代理（host:port，空 = 不用）、各站 Cookie */
    @Volatile var proxy: String = ""
    @Volatile var cookies: Map<String, String> = emptyMap()

    @Volatile private var cached: Pair<String, OkHttpClient>? = null

    /** 测试可替换 */
    @Volatile var baseClient: () -> OkHttpClient = { Http.client }

    fun client(): OkHttpClient {
        val p = proxy.trim()
        cached?.let { if (it.first == p) return it.second }
        val b = baseClient().newBuilder().cache(null)
            .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).callTimeout(90, TimeUnit.SECONDS)
            .followRedirects(true).followSslRedirects(true)
        if (p.isNotEmpty()) {
            val m = Regex("""^(?:(?:https?|socks5?)://)?([^:/]+):(\d+)""", RegexOption.IGNORE_CASE).find(p)
            if (m != null) {
                val type = if (p.startsWith("socks", true)) Proxy.Type.SOCKS else Proxy.Type.HTTP
                b.proxy(Proxy(type, InetSocketAddress.createUnresolved(m.groupValues[1], m.groupValues[2].toInt())))
            }
        }
        val c = b.build()
        cached = p to c
        return c
    }

    class Resp(val bytes: ByteArray, val finalUrl: String, val contentType: String)

    /**
     * data 不为 null 时发 POST：Map = 表单，String = 原样（配合 headers 里的 Content-Type）。
     * 403 / 404 / 410 不重试；网络错误重试（共 tries 次）。
     */
    fun request(
        url: String, data: Any? = null, referer: String? = null, cookie: String? = null, timeoutSec: Int = 30,
        tries: Int = 2, headers: Map<String, String> = emptyMap(),
    ): Resp {
        var last: Exception? = null
        repeat(tries) { i ->
            try {
                val rb = Request.Builder().url(url).header("User-Agent", UA).header("Accept-Language", "zh-CN,zh;q=0.9")
                if (!referer.isNullOrEmpty()) rb.header("Referer", referer)
                if (!cookie.isNullOrEmpty()) rb.header("Cookie", cookie)
                headers.forEach { (k, v) -> rb.header(k, v) }
                when (data) {
                    null -> rb.get()
                    is Map<*, *> -> rb.post(FormBody.Builder().apply { data.forEach { (k, v) -> add(k.toString(), v.toString()) } }.build())
                    else -> rb.post(data.toString().toByteArray().toRequestBody((headers["Content-Type"] ?: "application/x-www-form-urlencoded").toMediaTypeOrNull()))
                }
                val call = client().newBuilder().readTimeout(timeoutSec.toLong(), TimeUnit.SECONDS).build().newCall(rb.build())
                call.execute().use { r ->
                    if (r.code >= 400) throw HttpError("HTTP ${r.code}（$url）")
                    return Resp(r.body?.bytes() ?: ByteArray(0), r.request.url.toString(), r.header("Content-Type") ?: "")
                }
            } catch (e: HttpError) {
                last = e
                if (Regex("HTTP (403|404|410)").containsMatchIn(e.message ?: "")) throw e
            } catch (e: java.io.IOException) {
                last = HttpError("网络错误：${e.javaClass.simpleName}（$url）")
            } catch (e: IllegalArgumentException) {
                throw HttpError("网址不对：$url")
            }
            // 429 = 请求太快，多等一会再试
            if (i < tries - 1) Thread.sleep(if ((last?.message ?: "").contains("HTTP 429")) 2500L * (i + 1) else 800L)
        }
        throw last ?: HttpError("请求失败（$url）")
    }

    /** 返回 (文本, 最终网址) */
    fun text(url: String, charset: String? = null, data: Any? = null, referer: String? = null, cookie: String? = null,
             headers: Map<String, String> = emptyMap(), timeoutSec: Int = 30): Pair<String, String> {
        val r = request(url, data, referer, cookie, timeoutSec, headers = headers)
        return toText(r.bytes, charset, r.contentType) to r.finalUrl
    }

    fun toText(raw: ByteArray, charset: String?, ctype: String = ""): String {
        var cs = charset
        if (cs.isNullOrEmpty()) {
            cs = Regex("""charset=([\w-]+)""", RegexOption.IGNORE_CASE).find(ctype)?.groupValues?.get(1)
                ?: Regex("""<meta[^>]+charset=["']?([\w-]+)""", RegexOption.IGNORE_CASE).find(String(raw, 0, minOf(2048, raw.size), Charsets.ISO_8859_1))?.groupValues?.get(1)
                ?: "utf-8"
        }
        val l = cs.lowercase()
        val name = when (l) { "gbk", "gb2312", "gb18030" -> "GB18030"; "big5" -> "Big5"; else -> "UTF-8" }
        return String(raw, Charset.forName(name))
    }

    private val IMG_SIG = listOf(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()) to "jpg", "\u0089PNG".toByteArray(Charsets.ISO_8859_1) to "png",
        "GIF8".toByteArray() to "gif", "RIFF".toByteArray() to "webp", "BM".toByteArray() to "bmp")

    /** 是图片就返回扩展名，否则 null */
    fun imgExt(b: ByteArray?): String? {
        if (b == null || b.size < 64) return null
        for ((sig, ext) in IMG_SIG) {
            if (b.size >= sig.size && sig.indices.all { b[it] == sig[it] }) {
                if (ext != "webp" || String(b, 8, 4, Charsets.ISO_8859_1) == "WEBP") return ext
            }
        }
        val ft = String(b, 4, 8, Charsets.ISO_8859_1)
        if (ft == "ftypavif" || ft == "ftypavis") return "avif"
        return null
    }
}

/** HTML / 文本小工具（between / label / absUrl / cleanText…） */
object Txt {
    fun between(s: String, a: String? = null, b: String? = null): String {
        var r = s
        if (!a.isNullOrEmpty()) { val p = r.indexOf(a); if (p < 0) return ""; r = r.substring(p + a.length) }
        if (!b.isNullOrEmpty()) { val p = r.indexOf(b); if (p < 0) return ""; r = r.substring(0, p) }
        return r
    }

    fun unescape(s: String): String {
        if (!s.contains('&')) return s
        return Regex("""&(#x[0-9a-fA-F]+|#\d+|[a-zA-Z]+);""").replace(s) { m ->
            val k = m.groupValues[1]
            when {
                k.startsWith("#x") || k.startsWith("#X") -> k.substring(2).toIntOrNull(16)?.let { String(Character.toChars(it)) } ?: m.value
                k.startsWith("#") -> k.substring(1).toIntOrNull()?.let { String(Character.toChars(it)) } ?: m.value
                else -> ENT[k] ?: m.value
            }
        }
    }

    private val ENT = mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to "\u00a0", "ldquo" to "“", "rdquo" to "”",
        "lsquo" to "‘", "rsquo" to "’", "hellip" to "…", "mdash" to "—", "ndash" to "–", "middot" to "·", "larr" to "←", "rarr" to "→", "times" to "×", "emsp" to "\u2003", "ensp" to "\u2002")

    fun label(h: String?): String {
        val s = unescape(Regex("<[^>]*>").replace(h ?: "", ""))
        return Regex("[\\s\u3000\u00a0]+").replace(s, " ").trim()
    }

    fun absUrl(u: String?, base: String): String {
        val x = unescape((u ?: "").trim())
        if (x.isEmpty()) return base
        return runCatching { java.net.URI(base).resolve(x.replace(" ", "%20")).toString() }.getOrElse {
            if (x.startsWith("//")) "https:$x" else x
        }
    }

    fun normTitle(s: String?): String = Regex("[\\s\\p{P}\\p{S}_]+").replace(s ?: "", "").lowercase()

    private val AD_LINE = Regex("^[：:]?\\w*\\s*新书推荐[：:]?$|本章未完.{0,6}(点击|请)|(请记住|最新网址|手机用户请|一秒记住|天才一秒).{0,40}(www|com|网址)|^[\\s*;；]+$", RegexOption.IGNORE_CASE)

    /** HTML → 纯文本，一段一行 */
    fun cleanText(html: String, remove: List<String> = emptyList()): String {
        var h = html
        for (p in remove) h = Regex(p, setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)).replace(h, "")
        h = Regex("<(script|style|iframe|noscript)[^>]*>.*?</\\1>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)).replace(h, "")
        h = Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL).replace(h, "")
        h = Regex("<br\\s*/?>|</p>|</div>|<p[^>]*>|<div[^>]*>", RegexOption.IGNORE_CASE).replace(h, "\n")
        h = unescape(Regex("<[^>]+>").replace(h, ""))
        return h.split("\n").map { it.trim(' ', '\t', '\r', '\u3000', '\u00a0') }.filter { it.isNotEmpty() && !AD_LINE.containsMatchIn(it) }.joinToString("\n")
    }

    fun m(p: String, s: String, g: Int = 1, flags: Set<RegexOption> = setOf(RegexOption.DOT_MATCHES_ALL)): String =
        Regex(p, flags).find(s)?.groupValues?.getOrNull(g) ?: ""

    fun all(p: String, s: String, flags: Set<RegexOption> = setOf(RegexOption.DOT_MATCHES_ALL)): List<List<String>> =
        Regex(p, flags).findAll(s).map { it.groupValues.drop(1) }.toList()

    fun enc(s: String, cs: String = "UTF-8"): String = java.net.URLEncoder.encode(s, cs)
    /** quote()：空格为 %20 */
    fun quote(s: String): String = enc(s).replace("+", "%20")
}
