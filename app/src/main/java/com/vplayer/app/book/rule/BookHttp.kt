package com.vplayer.app.book.rule

import com.vplayer.app.data.net.Http
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class BookRequest(
    val url: String,
    val method: String = "GET",
    val body: ByteArray? = null,
    val contentType: String? = null,
    val headers: Map<String, String> = emptyMap(),
    /** 声明的字符集（书源 URL 选项里的 charset），用来解码响应；为空时看响应头 / meta */
    val charset: String? = null,
)

data class BookResponse(
    val url: String,
    val code: Int,
    val body: String,
    val headers: Map<String, String> = emptyMap(),
    val timeMs: Long = 0,
    val bytes: Long = 0,
)

/** 书源请求（同步，调用方在 IO 线程）。测试里可以换成假的 */
fun interface BookFetcher {
    fun fetch(req: BookRequest, timeoutMs: Long, cookieKey: String?): BookResponse
}

class TooLargeException(limit: Long) : IOException("响应超过 ${limit / 1024 / 1024}MB")

/**
 * 走 App 的全局 OkHttp（DoH / DNS 缓存 / 连接池同一套），每个书源单独超时；
 * enabledCookieJar 的书源按书源分开保存 Cookie（内存里，App 重启后清空）。
 */
object BookHttp : BookFetcher {
    const val UA = "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"
    var maxBytes: Long = 20L * 1024 * 1024
    @Volatile var override: BookFetcher? = null

    /** 书源请求的网络统计（和播放的 [Http.playerStats] 分开），源检测 / 调试页可以读 */
    val stats = com.vplayer.app.data.net.NetStats()
    private val jars = ConcurrentHashMap<String, MemoryJar>()
    private val clients = ConcurrentHashMap<String, OkHttpClient>()

    private fun base(): OkHttpClient = runCatching { Http.client }.getOrNull() ?: fallback
    private val fallback by lazy { OkHttpClient() }

    class MemoryJar : CookieJar {
        private val store = ConcurrentHashMap<String, Cookie>()
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) { cookies.forEach { store[it.domain + "|" + it.path + "|" + it.name] = it } }
        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            val now = System.currentTimeMillis()
            store.values.removeAll { it.expiresAt < now }
            return store.values.filter { it.matches(url) }
        }
        fun clear() = store.clear()
    }

    fun clearCookies(key: String) { jars[key]?.clear() }

    private fun client(timeoutMs: Long, cookieKey: String?): OkHttpClient {
        val b = base()
        val k = "$timeoutMs|${cookieKey ?: ""}|${System.identityHashCode(b)}"
        return clients.getOrPut(k) {
            val nb = b.newBuilder().cache(null)
                .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .connectTimeout(minOf(timeoutMs, 10_000), TimeUnit.MILLISECONDS)
                .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .eventListenerFactory(com.vplayer.app.data.net.StatsEventListener.factory { stats })
            if (cookieKey != null) nb.cookieJar(jars.getOrPut(cookieKey) { MemoryJar() })
            nb.build()
        }
    }

    /** 每次请求前调用（参数是主机名）：测试里用来限速（比如遵守 robots 的 Crawl-delay） */
    @Volatile var beforeRequest: ((String) -> Unit)? = null

    override fun fetch(req: BookRequest, timeoutMs: Long, cookieKey: String?): BookResponse {
        override?.let { return it.fetch(req, timeoutMs, cookieKey) }
        beforeRequest?.invoke(runCatching { java.net.URI(req.url).host }.getOrNull() ?: "")
        val t0 = System.nanoTime()
        val rb = Request.Builder().url(req.url)
        var hasUa = false
        req.headers.forEach { (k, v) -> if (k.equals("User-Agent", true)) hasUa = true; runCatching { rb.header(k, v) } }
        if (!hasUa) rb.header("User-Agent", UA)
        if (req.method.equals("POST", true)) {
            rb.post((req.body ?: ByteArray(0)).toRequestBody((req.contentType ?: "application/x-www-form-urlencoded").toMediaTypeOrNull()))
        } else rb.get()
        client(timeoutMs, cookieKey).newCall(rb.build()).execute().use { resp ->
            val body = resp.body
            val bytes = readCapped(body?.byteStream(), maxBytes)
            stats.meter.add(bytes.size.toLong())
            val ctCharset = body?.contentType()?.charset()?.name()
            val text = decode(bytes, req.charset, ctCharset)
            val headers = resp.headers.toMultimap().mapValues { it.value.joinToString(", ") }
            val r = BookResponse(resp.request.url.toString(), resp.code, text, headers, (System.nanoTime() - t0) / 1_000_000, bytes.size.toLong())
            if (!resp.isSuccessful) throw HttpStatusError(r)
            return r
        }
    }

    class HttpStatusError(val response: BookResponse) : IOException("HTTP ${response.code}")

    fun readCapped(input: java.io.InputStream?, limit: Long): ByteArray {
        if (input == null) return ByteArray(0)
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > limit) throw TooLargeException(limit)
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    /** 解码顺序：书源声明的 charset → 响应头 → HTML meta → 严格 UTF-8 → GB18030 */
    fun decode(bytes: ByteArray, declared: String?, header: String?): String {
        fun cs(n: String?) = n?.takeIf { it.isNotBlank() }?.let { runCatching { Charset.forName(normalize(it)) }.getOrNull() }
        cs(declared)?.let { return String(bytes, it) }
        cs(header)?.let { return String(bytes, it) }
        val head = String(bytes, 0, minOf(bytes.size, 2048), Charsets.ISO_8859_1)
        Regex("<meta[^>]+charset\\s*=\\s*[\"']?([\\w-]+)", RegexOption.IGNORE_CASE).find(head)?.let { m -> cs(m.groupValues[1])?.let { return String(bytes, it) } }
        return strictUtf8(bytes) ?: String(bytes, Charset.forName("GB18030"))
    }

    fun normalize(n: String): String = when (n.lowercase().trim()) { "gbk", "gb2312", "gb_2312-80" -> "GBK"; "utf8" -> "UTF-8"; else -> n.trim() }

    fun strictUtf8(bytes: ByteArray): String? = runCatching {
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString()
    }.getOrNull()
}
