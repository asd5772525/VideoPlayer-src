package com.vplayer.app.shuzhai.site

import com.vplayer.app.shuzhai.core.SzNet
import com.vplayer.app.shuzhai.core.Txt
import com.vplayer.app.shuzhai.core.Txt.cleanText
import com.vplayer.app.shuzhai.core.Txt.enc
import com.vplayer.app.shuzhai.core.Txt.quote
import java.util.Base64
import kotlin.random.Random

// =========================== 小说（移植自 shuzhai crawler/sites.py） ===========================

object Quanben : Site() {
    override val id = "quanben"; override val name = "全本小说网"; override val base = "https://www.quanben5.com/"
    private const val C = "PXhw7UT1B0a9kQDKZsjIASmOezxYG4CHo5Jyfg2b8FLpEvRr3WtVnlqMidu6cN"

    private fun b64(s: String): String = s.map { c ->
        val r1 = C[Random.nextInt(C.length)]; val r2 = C[Random.nextInt(C.length)]
        val mid = if (c in C) C[(C.indexOf(c) + 3) % 62] else c
        "$r1$mid$r2"
    }.joinToString("")

    override fun search(q: String): List<Hit> {
        val u = "${base}?c=book&a=search.json&callback=search&t=${System.currentTimeMillis()}&keywords=${enc(q)}&b=${enc(b64(quote(q)))}"
        val s = get(u, referer = base + "search.html")
        val j = parseJson(s.substring(s.indexOf('(') + 1, s.lastIndexOf(')').coerceAtLeast(s.indexOf('(') + 1))) as? kotlinx.serialization.json.JsonObject
        val content = j.str("content")
        return content.split("<div class=\"pic\">").drop(1).mapNotNull { t ->
            val id = m("""href="/n/([^/"]+)/"""", t).ifEmpty { return@mapNotNull null }
            Hit(id, label(between(t, "<h3>", "</h3>")), label(between(t, "class=\"author\">", "<")))
        }
    }

    override fun idFromUrl(u: String) = m("""quanben5\.com/n/([^/]+)""", u).ifEmpty { null }

    override fun info(wid: String): Work {
        val h = get("n/$wid/xiaoshuo.html")
        val lst = between(between(h, "<div class=\"box\">"), "<div class=\"box\">")
        return Work(label(between(h, "<h1>", "</h1>")), label(between(h, "class=\"author\">", "<")), label(between(h, "class=\"description\">", "</p>")),
            between(between(h, "<div class=\"pic\">", "</div>"), "src=\"", "\""),
            chapters = all("""<li class="c3"><a href="([^"]+)"><span>(.*?)</span>""", lst).map { Ch(label(it[1]), url(it[0])) })
    }

    override fun text(ch: Ch, work: Work): String {
        var t = between(get(ch.url), "<div id=\"content\">")
        t = between(Regex("<div[^>]*></div>").replace(t, ""), null, "</div>")
        return cleanText(Regex("<h1[^>]*>.*?</h1>", RegexOption.DOT_MATCHES_ALL).replace(t, ""))
    }
}

object Shuyy : Site() {
    override val id = "xshuyaya"; override val name = "丫丫电子书"; override val base = "https://www.shuyy8.com/"

    override fun search(q: String): List<Hit> {
        val h = get("search.html", data = mapOf("s" to q))
        return all("""<a href="/book/(\d+)/" title="([^"]*)">\2</a>""", h).map { Hit(it[0], label(it[1])) }.dedupBy { it.id }
    }

    override fun idFromUrl(u: String) = m("""shuyy8\.com/book/(\d+)""", u).ifEmpty { null }

    override fun info(wid: String): Work {
        val h = get("book/$wid/")
        val first = get("book/$wid/index_1.html")
        val pages = all("""<option value="(/book/$wid/index_\d+\.html)"""", first).map { it[0] }.distinct().ifEmpty { listOf("/book/$wid/index_1.html") }
        val chs = ArrayList<Ch>()
        pages.forEachIndexed { i, p ->
            val lh = if (i == 0) first else get(p)
            chs += all("""<a href="(/book/$wid/\d+\.html)" rel="chapter">\s*<dd>(.*?)</dd>""", lh).map { Ch(label(it[1]), url(it[0])) }
        }
        return Work(label(between(h, "<h1>", "</h1>")), m("""作者：<a [^>]*>([^<]+)""", h), label(m("""og:description" content="([^"]*)""", h)),
            url(m("""og:image" content="([^"]*)""", h)), chapters = chs.dedupBy { it.url })
    }

    override fun text(ch: Ch, work: Work): String {
        var u = ch.url
        val b = ch.url.removeSuffix(".html")
        val parts = ArrayList<String>()
        for (k in 0 until 20) {
            val h = get(u)
            val c = between(h, "<div id=\"booktxt\">", "<div id=\"content_2\">")
            val bs = all("""document\.writeln\([\w$]+\.[\w$]+\('([A-Za-z0-9+/=]+)'\)\)""", c).map { it[0] }
            if (bs.isNotEmpty()) bs.forEach { parts += String(Base64.getDecoder().decode(it), Charsets.UTF_8) } else parts += c
            val n = m("""<a class="next" href="([^"]+)">下一页</a>""", h)
            if (n.isEmpty() || !url(n).startsWith(b + "_")) break
            u = url(n)
        }
        return cleanText(parts.joinToString("\n"), listOf("""<p class="text-danger[^>]*>.*?</p>"""))
    }
}

object Fxnzw : Site() {
    override val id = "fxnzw"; override val name = "飞翔鸟中文"; override val base = "https://www.fxnzw.com/"

    override fun search(q: String): List<Hit> {
        val h = get("fxnlist/${quote(q)}.html")
        return all("""<a href="/fxnbook/(\d+)\.html" title="([^"]*)" class="fonttext"[^>]*>[^<]*</a>\s*<a href="/fxnlist/[^"]*"[^>]*>([^<]*)</a>""", h)
            .map { Hit(it[0], label(it[1]), label(it[2])) }.dedupBy { it.id }
    }

    override fun idFromUrl(u: String) = m("""fxnzw\.com/fxn(?:book|chapter)/(\d+)""", u).ifEmpty { null }

    override fun info(wid: String): Work {
        val h = get("fxnbook/$wid.html")
        var c = get("fxnchapter/$wid.html")
        c = between(c, "最新章节：").ifEmpty { c }
        c = between(c, "</div>").ifEmpty { c }
        return Work(label(m("""<title>(.*?)-""", h)), label(m("""<title>[^<]*?-([^<-]+)-飞翔鸟""", h)), label(m("""og:description" content="([^"]*)""", h)),
            "${base}images/fxnid/$wid.jpg",
            chapters = all("""<a href="(/fxnread/${wid}_\d+\.html)">(.*?)</a>""", c).map { Ch(label(it[1]), url(it[0])) }.dedupBy { it.url })
    }

    override fun text(ch: Ch, work: Work): String {
        var t = all("""<p id="fxnzwtxt_\d+">(.*?)</p>""", get(ch.url)).joinToString("\n") { it[0] }
        t = Regex("""^.*?(&larr;|←).*?\n""", RegexOption.DOT_MATCHES_ALL).replaceFirst(t, "")
        return cleanText(t, listOf("请记住[^\\n]*fxnzw[^\\n]*", "[：:]\\s*mayiwsk"))
    }
}

object Piaotian : Site() {
    override val id = "piaotian"; override val name = "飘天文学"; override val base = "https://www.piaotia.com/"; override val charset = "gbk"

    override fun search(q: String): List<Hit> {
        val (h, final) = SzNet.text(base + "modules/article/search.php", "gbk", "searchtype=articlename&searchkey=${enc(q, "GB18030")}", base, cookie(),
            mapOf("Content-Type" to "application/x-www-form-urlencoded"))
        Regex("""/bookinfo/(\d+/\d+)\.html""").find(final)?.let { return listOf(Hit(it.groupValues[1], label(between(h, "<h1>", "</h1>")))) }
        return between(h, "<div id=\"content\">").split("<tr>").mapNotNull { row ->
            val mm = Regex("""<td class="odd"><a href="[^"]*/bookinfo/(\d+/\d+)\.html">([^<]*)</a>""").find(row) ?: return@mapNotNull null
            val tds = all("""<td class="odd">(.*?)</td>""", row).map { it[0] }
            Hit(mm.groupValues[1], label(mm.groupValues[2]), if (tds.size > 2) label(tds[2]) else "")
        }
    }

    override fun idFromUrl(u: String) = m("""piaotia\.com/(?:bookinfo|html)/(\d+/\d+)""", u).ifEmpty { null }

    override fun info(wid: String): Work {
        val h = get("bookinfo/$wid.html")
        val l = get("html/$wid/")
        return Work(label(between(h, "<h1>", "</h1>")), label(m("""作&nbsp;&nbsp;&nbsp; 者：([^<]+)""", h)),
            label(between(between(h, "内容简介：</span>"), null, "</div>")), "${base}files/article/image/$wid/${wid.substringAfterLast('/')}s.jpg",
            chapters = all("""<li><a href="(\d+\.html)">(.*?)</a>""", l).map { Ch(label(it[1]), "${base}html/$wid/${it[0]}") })
    }

    override fun text(ch: Ch, work: Work): String {
        val h = get(ch.url)
        val t = between(between(h, "</H1>").ifEmpty { h }, null, "<!-- 翻页上AD")
        val p = t.lastIndexOf("</table>")
        return cleanText(if (p >= 0) t.substring(p + 8) else t, listOf("<a [^>]*>[^<]*</a>"))
    }
}

object Shucheng51 : Site() {
    override val id = "51shucheng"; override val name = "无忧书城"; override val base = "https://www.51shucheng.net/"; override val note = "以名著、现当代文学为主"

    override fun search(q: String): List<Hit> {
        val h = get("search?q=" + enc(q))
        // 2026-12 新版：<article class="search-book"><h3><a href="…/分类/书">书名</a></h3><p class="search-book-author">作者：<a>…</a>
        val new = all("""<h3><a href="https://www\.51shucheng\.net/([a-z0-9_-]+/[a-z0-9_-]+)">(.*?)</a></h3>\s*(?:<p class="search-book-author">作者：<a [^>]*>([^<]*))?""", h)
            .map { Hit(it[0], label(it[1]), author = label(it.getOrElse(2) { "" })) }
        if (new.isNotEmpty()) return new.dedupBy { it.id }
        return all("""<a href="https://www\.51shucheng\.net/([a-z0-9_-]+/[a-z0-9_-]+)" title="[^"]*">\s*<h3>(.*?)</h3>""", between(h, "<div class=\"search_result\">")).map { Hit(it[0], label(it[1])) }
    }

    override fun idFromUrl(u: String) = m("""51shucheng\.net/([a-z0-9_-]+/[a-z0-9_-]+)""", u).ifEmpty { null }

    override fun info(wid: String): Work {
        val h = get(wid)
        val toc = between(h, "<ul id=\"toc-list\"", "</ul>")
        return Work(label(between(h, "<h1 class=\"book-title\">", "</h1>")), label(m("""作者：<a [^>]*>([^<]+)""", h)), label(m(""""description": "([^"]*)""", h)),
            m(""""image": "([^"]+)""", h), chapters = all("""<a href="([^"]+/\d+\.html)" title="[^"]*">(.*?)</a>""", toc).map { Ch(label(it[1]), url(it[0])) })
    }

    override fun text(ch: Ch, work: Work) = cleanText(between(get(ch.url), "id=\"neirong\">", "</div>"))
}

object Luoxia : Site() {
    override val id = "luoxia"; override val name = "落霞读书"; override val base = "https://luoxiadushu.com/"; override val note = "以中外名著、经典文学为主"

    override fun search(q: String): List<Hit> =
        all("""<li class="cat-search-item">\s*<a [^>]*href="https://luoxiadushu\.com/([a-z0-9_-]+)/"[^>]*>(.*?)</a>""", get("?s=" + enc(q))).map { Hit(it[0], label(it[1])) }

    override fun idFromUrl(u: String) = m("""(?:luoxiadushu|kunnu8|luoxia)\.com/([a-z0-9_-]+)/?$""", u).ifEmpty { null }

    override fun info(wid: String): Work {
        val h = get("$wid/")
        val d = between(h, "<div class=\"book-describe\">", "<div class=\"book-list").ifEmpty { h }
        val lst = between(h, "id=\"tithook\"").ifEmpty { between(h, "<div class=\"book-list") }.ifEmpty { h }
        return Work(label(between(d, "<h1>", "</h1>")), label(m("""作者：<a [^>]*>([^<]+)""", d)), label(between(d, "<div class=\"describe-html\">", "</div>")),
            between(between(h, "<div class=\"book-img\">", "</div>"), "src=\"", "\""),
            chapters = all("""<a target="_blank" title="([^"]*)" href="(https://luoxiadushu\.com/${Regex.escape(wid)}/\d+\.htm)"""", lst).map { Ch(label(it[0]), it[1]) }.dedupBy { it.url })
    }

    override fun text(ch: Ch, work: Work) = cleanText(between(get(ch.url), "<div id=\"nr1\">", "<div id=\"anchor\""))
}

object Kanunu : Site() {
    override val id = "kanunu"; override val name = "努努书坊"; override val base = "https://www.kanunu8.com/"; override val charset = "gbk"
    override val note = "没有搜索功能，请粘贴作品目录页网址，如 https://www.kanunu8.com/book/3441/"

    override fun search(q: String): List<Hit> = throw RuntimeException("努努书坊不支持按书名搜索，请粘贴作品目录页网址")

    override fun idFromUrl(u: String): String? =
        Regex("""kanunu8\.com/((?:[a-z0-9]+/)+?)(?:index\.html|\d+\.html)?$""").find(u)?.groupValues?.get(1)?.trimEnd('/')

    override fun info(wid: String): Work {
        val h = get("$wid/")
        val lst = between(h, "<div class=\"mulu-list\">").ifEmpty { h }
        return Work(label(between(h, "<h1>", "</h1>")).ifEmpty { m("""<title>(.*?) by""", h) }, label(m("""<title>.*? by (.*?) -""", h)),
            label(between(h, "<div class=\"intro\">", "</div>")), "",
            chapters = all("""<a href="(\d+\.html)">(.*?)</a>""", lst).map { Ch(label(it[1]), "$base$wid/${it[0]}") }.dedupBy { it.url })
    }

    override fun text(ch: Ch, work: Work): String {
        val h = get(ch.url)
        val t = between(h, "id=\"neirong\">", "</div>").ifEmpty { between(h, "<div class=\"text\"", "</div>") }
        return cleanText(t, listOf("""<p align="center">.*?</p>""", "^[^>]*>"))
    }
}

