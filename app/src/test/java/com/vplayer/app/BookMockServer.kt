package com.vplayer.app

import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import java.net.URLDecoder
import java.nio.charset.Charset
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * v1.6 书源测试用的本地模拟站（OkHttp MockWebServer，只监听 127.0.0.1，全部是现编的占位内容，不是任何真实网站）。
 * 结构模仿常见小说站：dl/dd 书单、book_info 详情块、index_N.html 分页目录、article + _N.html 分页正文、
 * 图集页（正文 JS 从 page_url JSON 拼 <img>）、GBK 搜索、POST 搜索、JSON 发现 / 排行、书源订阅（ETag）。
 */
class BookMockServer : AutoCloseable {
    private val server = MockWebServer()
    val port get() = server.port
    val base get() = "http://127.0.0.1:$port"
    val hits = ConcurrentHashMap<String, AtomicInteger>()
    val lastHeaders = ConcurrentHashMap<String, String>()
    @Volatile var lastBody: String = ""
    @Volatile var subsVersion = 1
    @Volatile var slowMs = 0L
    /** 图片内容（截图测试里换成现画的封面 / 漫画页） */
    @Volatile var image: (String) -> ByteArray = { PNG }
    private val gbk = Charset.forName("GBK")

    /** 章节正文（占位，可以按章生成） */
    fun chapterText(book: Int, ch: Int, page: Int) = "这是第${book}本书第${ch}章的第${page}页正文。山间的风吹过竹林，少年抬头看着远处的灯火。" +
        "他想起了出发那天的清晨，雾气还没有散开。"

    /** 一次请求（把 MockWebServer 的请求包装成和处理函数无关的形式） */
    class Ex(val req: RecordedRequest) {
        val path: String = req.path!!.substringBefore('?')
        val rawQuery: String? = req.path!!.substringAfter('?', "").ifEmpty { null }
        var resp = MockResponse()
    }

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val ex = Ex(request)
                runCatching { handle(ex) }.onFailure { send(ex, 500, "err: $it") }
                return ex.resp
            }
        }
        server.start(java.net.InetAddress.getByName("127.0.0.1"), 0)
    }

    override fun close() { runCatching { server.shutdown() } }

    private fun send(ex: Ex, code: Int, body: String, type: String = "text/html; charset=utf-8", cs: Charset = Charsets.UTF_8, headers: Map<String, String> = emptyMap()) {
        val r = MockResponse().setResponseCode(code).setHeader("Content-Type", type)
        headers.forEach { (k, v) -> r.addHeader(k, v) }
        if (code != 304) r.setBody(Buffer().write(body.toByteArray(cs)))
        ex.resp = r
    }

    private fun sendBytes(ex: Ex, b: ByteArray, type: String) {
        ex.resp = MockResponse().setResponseCode(200).setHeader("Content-Type", type).setBody(Buffer().write(b))
    }

    private fun query(ex: Ex, cs: Charset = Charsets.UTF_8): Map<String, String> =
        (ex.rawQuery ?: "").split('&').filter { it.contains('=') }.associate { kv ->
            val (k, v) = kv.split('=', limit = 2); k to URLDecoder.decode(v, cs.name())
        }

    private fun page(title: String, body: String, charset: String = "utf-8") =
        "<!DOCTYPE html><html><head><meta charset=\"$charset\"><title>$title</title></head><body>$body</body></html>"

    val books = listOf(
        Triple(1, "青竹山记", "林间客"),
        Triple(2, "海上明月", "南风"),
        Triple(3, "我的山居岁月", "林间客"),
    )

    private fun handle(ex: Ex) {
        val path = ex.path
        hits.getOrPut(path) { AtomicInteger() }.incrementAndGet()
        ex.req.headers.forEach { (k, v) -> lastHeaders[k.lowercase()] = v }
        if (ex.req.method == "POST") lastBody = ex.req.body.readByteArray().toString(Charsets.ISO_8859_1)
        if (slowMs > 0 && path.startsWith("/slow")) Thread.sleep(slowMs)
        when {
            // ---- GBK 站：搜索（查询参数按 GBK 编码）、dl/dd 书单 ----
            path == "/gbk/search.php" -> {
                val q = query(ex, gbk)["q"] ?: ""
                val list = books.filter { it.second.contains(q) || it.third.contains(q) }
                val dl = list.joinToString("") { (id, n, a) ->
                    "<dl><dt><a href=\"/book/$id.html\"><img src=\"/img/cover$id.png\"></a></dt>" +
                        "<dd><h3><a href=\"/book/$id.html\">$n</a></h3></dd><dd class=\"author\">作者：$a</dd><dd>玄幻</dd><dd>简介：第${id}本占位简介。</dd>" +
                        "<dd><a href=\"/book/$id/c3.html\">第三章 归途</a></dd></dl>"
                }
                send(ex, 200, page("搜索", "<div id=\"list\">$dl</div>", "gbk"), "text/html", gbk)
            }
            // ---- 详情：book_info 块 ----
            Regex("^/book/(\\d+)\\.html$").matches(path) -> {
                val id = Regex("\\d+").find(path)!!.value.toInt()
                val (_, n, a) = books.first { it.first == id }
                send(ex, 200, page(n, """<div class="book_info"><div class="cover"><img src="/img/cover$id.png"></div>
                    <h1>$n</h1><div class="options"><ul><li><a href="/author/$id">$a</a></li><li><a href="/sort/1">玄幻</a></li><li>连载中</li></ul></div>
                    <div class="intro">  第${id}本书的简介，<br>只用于测试。</div><div class="last"><a href="/book/$id/c3.html">第三章 归途</a></div>
                    <a class="read" href="/book/$id/index.html">开始阅读</a></div>"""))
            }
            // ---- 分页目录：index.html → index_2.html → index_3.html（下一页由 JS 计算）----
            Regex("^/book/(\\d+)/index(_\\d+)?\\.html$").matches(path) -> {
                val m = Regex("^/book/(\\d+)/index(?:_(\\d+))?\\.html$").find(path)!!
                val id = m.groupValues[1].toInt()
                val p = m.groupValues[2].ifEmpty { "1" }.toInt()
                val per = 4
                val chs = (1..per).map { (p - 1) * per + it }.filter { it <= 10 }
                val lis = chs.joinToString("") { c -> "<li><a href=\"/book/$id/c$c.html\">第${c}章 标题$c</a></li>" }
                send(ex, 200, page("目录", "<ul id=\"chapters\">$lis</ul><div class=\"page\" data-page=\"$p\" data-total=\"3\">第 $p / 3 页</div>"))
            }
            // ---- 正文：article + c1.html → c1_2.html → c1_3.html ----
            Regex("^/book/(\\d+)/c(\\d+)(_\\d+)?\\.html$").matches(path) -> {
                val m = Regex("^/book/(\\d+)/c(\\d+)(?:_(\\d+))?\\.html$").find(path)!!
                val id = m.groupValues[1].toInt(); val c = m.groupValues[2].toInt(); val p = m.groupValues[3].ifEmpty { "1" }.toInt()
                val pages = if (c == 1) 3 else 1
                val next = if (p < pages) "<a id=\"next\" href=\"/book/$id/c${c}_${p + 1}.html\">下一页</a>" else "<a id=\"next\" href=\"/book/$id/c${c + 1}.html\">下一章</a>"
                send(ex, 200, page("第${c}章", """<h1>第${c}章 标题$c</h1><article><p>${chapterText(id, c, p)}</p><p>请记住本站域名 www.example-ad.com</p><script>var x=1;</script><p>第二段&nbsp;内容。</p></article>$next"""))
            }
            // ---- 图集（文字书源里的漫画章节）：正文 JS 从 page_url 拼 <img> ----
            Regex("^/gallery/(\\d+)\\.html$").matches(path) -> {
                val id = Regex("\\d+").find(path)!!.value
                send(ex, 200, page("图集", "<div class=\"g\">图集 $id</div><script>var page_url = [\"/img/p1.png\",\"/img/p2.png\",\"/img/p3.png\"];</script>"))
            }
            path.startsWith("/img/") -> sendBytes(ex, image(path), "image/png")
            // ---- JSON 站：POST 搜索、目录、正文、发现 ----
            path == "/api/search" -> {
                val form = lastBody.split('&').associate { val (k, v) = it.split('=', limit = 2); k to URLDecoder.decode(v, "UTF-8") }
                val q = form["kw"] ?: ""
                val list = books.filter { it.second.contains(q) }.joinToString(",") { (id, n, a) ->
                    """{"id":$id,"title":"$n","author":{"name":"$a"},"cover":"/img/cover$id.png","latest":"第十章","tags":["都市","日常"]}"""
                }
                send(ex, 200, """{"code":0,"data":{"list":[$list]}}""", "application/json")
            }
            path == "/api/book" -> {
                val id = query(ex)["id"]!!.toInt()
                val (_, n, a) = books.first { it.first == id }
                send(ex, 200, """{"data":{"title":"$n","author":"$a","desc":"JSON 简介 $id","chapters":[${(1..12).joinToString(",") { """{"t":"第${it}章 J$it","cid":$it}""" }}]}}""", "application/json")
            }
            path == "/api/chapter" -> {
                val q = query(ex)
                send(ex, 200, """{"data":{"content":"<p>${chapterText(q["id"]!!.toInt(), q["cid"]!!.toInt(), 1)}</p><p>第二段</p>"}}""", "application/json")
            }
            path == "/api/explore" -> {
                val q = query(ex)
                val p = q["page"]?.toInt() ?: 1
                val cat = q["cat"] ?: ""
                val list = (1..5).joinToString(",") { i -> val n = (p - 1) * 5 + i; """{"id":${(n % 3) + 1},"title":"$cat 榜第${n}名","author":{"name":"作者$n"},"cover":"/img/cover1.png"}""" }
                send(ex, 200, """{"data":{"list":[$list]}}""", "application/json")
            }
            // ---- 请求头 / Cookie ----
            path == "/hdr" -> send(ex, 200, """{"ua":"${ex.req.getHeader("User-Agent") ?: ""}","x":"${ex.req.getHeader("X-Test") ?: ""}","ref":"${ex.req.getHeader("Referer") ?: ""}"}""", "application/json")
            path == "/cookie/set" -> send(ex, 200, "ok", "text/plain", headers = mapOf("Set-Cookie" to "sid=abc123; Path=/"))
            path == "/cookie/check" -> send(ex, 200, ex.req.getHeader("Cookie") ?: "none", "text/plain")
            path.startsWith("/slow") -> send(ex, 200, "slow", "text/plain")
            // ---- 书源订阅 ----
            path == "/subs/sources.json" -> {
                val etag = "\"v$subsVersion\""
                if (ex.req.getHeader("If-None-Match") == etag) { send(ex, 304, "", headers = mapOf("ETag" to etag)); return }
                send(ex, 200, subsJson(), "application/json", headers = mapOf("ETag" to etag))
            }
            path == "/subs/page.html" -> send(ex, 200, page("首页", "<p>这是一个网页，不是书源</p>"))
            path == "/subs/big.json" -> sendBytes(ex, ByteArray(12 * 1024 * 1024) { ' '.code.toByte() }, "application/json")
            else -> send(ex, 404, "not found")
        }
    }

    /** 订阅里的书源（版本 1：A、B；版本 2：A、C —— B 在上游被删掉） */
    fun subsJson(): String {
        fun s(k: String, name: String) = """{"bookSourceUrl":"$base/$k","bookSourceName":"$name","bookSourceGroup":"订阅","searchUrl":"/gbk/search.php?q={{key}}","customOrder":3,"weight":0,"respondTime":180000,"lastUpdateTime":0,"eventListener":false,"customButton":false,"ruleSearch":{"bookList":"dl","name":"dd h3 a@text"}}"""
        return if (subsVersion == 1) "[${s("subA", "订阅A")},${s("subB", "订阅B")}]" else "[${s("subA", "订阅A 新")},${s("subC", "订阅C")}]"
    }

    companion object {
        /** 1×1 PNG（测试用图片） */
        val PNG: ByteArray = java.util.Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==")
    }
}
