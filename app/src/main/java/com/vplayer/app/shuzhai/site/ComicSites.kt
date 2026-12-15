package com.vplayer.app.shuzhai.site

import com.vplayer.app.shuzhai.core.JsDecode
import com.vplayer.app.shuzhai.core.LockedChapter
import com.vplayer.app.shuzhai.core.Txt
import com.vplayer.app.shuzhai.core.Txt.enc
import com.vplayer.app.shuzhai.core.Txt.quote
import kotlinx.serialization.json.JsonObject
import java.net.URI
import java.util.Base64

// =========================== 漫画（移植自 shuzhai crawler/sites.py） ===========================

object QQ : Site() {
    override val id = "qq"; override val name = "腾讯动漫"; override val type = TYPE_COMIC; override val base = "https://ac.qq.com/"
    override val note = "付费章节会自动跳过，仅下载免费章节"

    override fun search(q: String): List<Hit> {
        val h = get("Comic/searchList/search/" + quote(Regex("""[\s/]+""").replace(q, "")))
        return all("""/comicInfo/id/(\d+)" title="([^"]*)"""", h).map { Hit(it[0], label(it[1])) }.dedupBy { it.id }
    }

    override fun idFromUrl(u: String) = m("""ac\.qq\.com/.*?/id/(\d+)""", u).ifEmpty { null }

    override fun info(wid: String): Work {
        val h = get("Comic/comicInfo/id/$wid")
        val lst = between(h, "<ol class=\"chapter-page-all works-chapter-list\">", "</ol>")
        val chs = all("""<a target="_blank" title="[^"]*" href="(/ComicView/index/id/\d+/cid/\d+)">\s*(.*?)\s*</a>\s*<i class="([^"]+)">""", lst)
        return Work(label(between(h, "works-intro-title ui-left\">", "</h")),
            all("""works-author-name"[^>]*title="([^"]*)"""", h).map { it[0] }.distinct().joinToString("、"),
            label(m("""name="Description" content="([^"]*)""", h)), between(between(h, "works-cover ui-left\">"), "<img src=\"", "\""),
            chapters = chs.map { Ch(label(it[1]), url(it[0]), extra = if (it[2].endsWith("pay")) mapOf("maybePaid" to "1") else emptyMap()) }.dedupBy { it.url })
    }

    private fun decode(t0: String, n: String): JsonObject? {
        var t = t0
        for (it in Regex("""\d+[a-zA-Z]+""").findAll(n).map { it.value }.toList().reversed()) {
            val loc = Regex("""\d+""").find(it)!!.value.toInt() and 255
            val s = Regex("""\d+""").replace(it, "")
            if (loc <= t.length) t = t.substring(0, loc) + t.substring(minOf(t.length, loc + s.length))
        }
        return runCatching {
            val pad = t + "=".repeat((4 - t.length % 4) % 4)
            parseJson(String(Base64.getMimeDecoder().decode(pad), Charsets.UTF_8)) as? JsonObject
        }.getOrNull()
    }

    private fun nonce(expr0: String): String {
        val expr = Regex("""eval\(\s*("(?:[^"\\]|\\.)*"|'(?:[^'\\]|\\.)*')\s*\)""").replace(expr0) { mm ->
            val inner = mm.groupValues[1].let { it.substring(1, it.length - 1) }
            "(" + JsDecode.numStr(JsDecode.num(JsDecode.evaluate(JsDecode.unesc(inner)))) + ")"
        }
        val v = JsDecode.evaluate(expr)
        return if (v is String) v else JsDecode.numStr(v)
    }

    override fun images(ch: Ch, work: Work): List<String> {
        val h = get(ch.url)
        val paid = ch.extra["maybePaid"] == "1"
        val dm = Regex("""\sDATA\s*=\s*'([^']{32,})'""").find(h) ?: if (paid) throw LockedChapter("付费章节") else throw RuntimeException("找不到图片数据")
        var data: JsonObject? = null
        for (e in Regex("""window\s*(?:\.\s*nonce|\[\s*["'][nonce"'\s+]+\])\s*=\s*([^;\n]+)""").findAll(h).map { it.groupValues[1] }.toList().reversed()) {
            data = runCatching { decode(dm.groupValues[1], nonce(e)) }.getOrNull()
            if (data != null) break
        }
        val pics = data.arr("picture")
        if (data == null || pics == null || pics.isEmpty()) { if (paid) throw LockedChapter("付费章节") else throw RuntimeException("图片数据解码失败") }
        if (data.obj("chapter").bool("canRead") == false) throw LockedChapter("付费章节")
        return pics.objects().map { it.str("url") }
    }
}

abstract class DM5Base : Site() {
    override val type = TYPE_COMIC; override val note = "付费章节会自动跳过"
    abstract val pat: String
    override fun referer(ch: Ch) = ch.url

    override fun search(q: String): List<Hit> {
        val h = get("search.ashx?d=${System.currentTimeMillis()}&t=${quote(q)}&language=1")
        return all("""<a href="/($pat)/" class="new-search-list-item"[^>]*>.*?<span class="left">(.*?)<span class="new-search-list-right">""", h).map { Hit(it[0], label(it[1])) }
    }

    override fun idFromUrl(u: String) = m("""${Regex.escape(URI(base).host)}/($pat)/?$""", u).ifEmpty { null }

    override fun info(wid: String): Work {
        val h = get("$wid/")
        val f = between(h, "<div class=\"banner_detail_form\">", "<div class=\"bottom\"").ifEmpty { h }
        val parts = all("""'detail-list-select-(\d)'\);" class="block[^"]*">([^<]+)""", h).associate { it[0] to it[1] }
        val asc = Regex("""DM5_COMIC_SORT\s*=\s*1\b""").containsMatchIn(h)
        val seen = HashSet<String>()
        val chapters = ArrayList<Ch>()
        for (g in all("""<ul class="[^"]*detail-list-select[^"]*" id="detail-list-select-(\d)">(.*?)</ul>""", h)) {
            val n = g[0]
            val chs = ArrayList<Ch>()
            for (x in all("""<li>\s*<a href="(/[a-z]*\d[\d-]*/)"[^>]*?title="([^"]*)"(.*?)</li>""", g[1])) {
                if (!seen.add(x[0])) continue
                val rest = x[2]
                val tt = label(m("""<p class="title[^"]*">(.*?)<span""", rest)).ifEmpty { label(x[1]) }.ifEmpty { label(m(""">(.*?)(?:<span|</a>)""", rest)) }
                chs += Ch(tt, url(x[0]), if (n == "1") "" else parts[n].orEmpty().trim(), "detail-lock" in rest)
            }
            chapters += if (asc) chs else chs.reversed()
        }
        return Work(label(between(between(f, "<p class=\"title\">"), null, "<span")),
            Regex("^作者：").replace(label(between(f, "<p class=\"subtitle\">", "</p>")), ""),
            label(between(between(f, "<p class=\"content\""), ">", "</p>")), between(between(f, "<div class=\"cover\">"), "<img src=\"", "\""), chapters = chapters)
    }

    override fun images(ch: Ch, work: Work): List<String> {
        val u = ch.url
        val h = get(u)
        fun v(n: String) = m("""var $n\s*=\s*"?([^";\n]*)"?\s*;?""", h).trim()
        val cid = v("DM5_CID"); val count = v("DM5_IMAGE_COUNT").toIntOrNull() ?: 0
        if (cid.isEmpty() || count <= 0) throw LockedChapter("无法取得章节资料（可能需要付费或登录）")
        val imgs = ArrayList<String>()
        var page = 1
        while (page <= count && imgs.size < count) {
            val q = listOf("cid" to cid, "page" to page.toString(), "key" to "", "language" to "1", "gtk" to "6", "_cid" to cid, "_mid" to v("DM5_MID"),
                "_dt" to v("DM5_VIEWSIGN_DT"), "_sign" to v("DM5_VIEWSIGN")).joinToString("&") { (k, x) -> "$k=${enc(x)}" }
            val js = get(u + "chapterfun.ashx?" + q, referer = u)
            if (!JsDecode.packed(js)) throw RuntimeException("图片接口返回异常")
            val code = JsDecode.unpack(js)
            val pix = m("""var pix\s*=\s*["']([^"']+)""", code); val pv = m("""var pvalue\s*=\s*\[([^\]]*)\]""", code)
            if (pix.isEmpty() || pv.isEmpty()) throw RuntimeException("无法解析图片地址")
            val files = all(""""([^"]+)"""", pv).map { it[0] }
            if (files.isEmpty()) break
            val qs = "?cid=%s&key=%s".format(m("""var cid\s*=\s*(\d+)""", code).ifEmpty { cid }, m("""var key\s*=\s*'([^']*)'""", code))
            var added = 0
            for (f in files) {
                val x = if (Regex("""^(https?:)?//""").containsMatchIn(f)) Txt.absUrl(f, base) else pix + f + qs
                if (x !in imgs) { imgs += x; added++ }
            }
            page += maxOf(1, added); Thread.sleep(200)
        }
        return imgs.take(count)
    }
}

object DM5 : DM5Base() { override val id = "dm5"; override val name = "动漫屋"; override val base = "https://www.dm5.com/"; override val pat = "manhua-[a-z0-9-]+" }
object KKK : DM5Base() { override val id = "1kkk"; override val name = "极速漫画"; override val base = "https://www.1kkk.com/"; override val pat = "manhua\\d+" }

object Baozi : Site() {
    override val id = "baozimh.org"; override val name = "包子漫画"; override val type = TYPE_COMIC; override val base = "https://baozimh.org/"
    private const val API = "https://v2.apikk.top/api/"

    override fun search(q: String): List<Hit> {
        val out = LinkedHashMap<String, Hit>()
        for (x in all("""<a [^>]*href="/manga/([^"/]+)"[^>]*>(.*?)</a>""", get("s/" + quote(q)))) {
            if (label(x[1]).isNotEmpty() && x[0] !in out) out[x[0]] = Hit(x[0], label(x[1]))
        }
        return out.values.toList()
    }

    override fun idFromUrl(u: String) = m("""baozimh\.org/(?:manga|chapterlist)/([^/?#]+)""", u).ifEmpty { null }

    override fun info(wid: String): Work {
        val h = get("manga/$wid")
        val mid = m("""data-mid="(\d+)"""", h).ifEmpty { throw RuntimeException("找不到作品编号") }
        val d = json("${API}manga/get?mid=$mid&mode=all").obj("data")
        val chs = d.arr("chapters").objects().sortedBy { it.obj("attributes").num("order") }
        return Work(d.str("title").ifEmpty { label(between(h, "<h1", "<span")) }, label(between(between(h, "作者：</span>"), null, "</a>")),
            label(d.str("desc")), d.str("cover"), extra = mapOf("mid" to mid),
            chapters = chs.map { c -> Ch(c.obj("attributes").str("title"), "${base}manga/$wid/${c.obj("attributes").str("slug")}", extra = mapOf("cid" to c.str("id"))) })
    }

    private fun decode(s: String): kotlinx.serialization.json.JsonElement? {
        val a = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        val b = "_-9876543210abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"
        val head = "J7r"; val m1 = "kD"; val m2 = "W4s"; val tail = "nQ"; val blk = 7
        if (!(s.startsWith(head) && s.endsWith(tail))) throw RuntimeException("网站更新了图片加密方式")
        val bb = s.substring(head.length, s.length - tail.length)
        val n = bb.length - m1.length - m2.length; val c = n / 3; val aa = (n - c) / 2; val mid = n - c - aa
        val x = bb.substring(aa + m1.length + mid + m2.length) + bb.substring(0, aa) + bb.substring(aa + m1.length, aa + m1.length + mid)
        val y = StringBuilder()
        var k = 0; var i = 0
        while (i < x.length) { val part = x.substring(i, minOf(x.length, i + blk)); y.append(if (k % 2 == 1) part.reversed() else part); k++; i += blk }
        val z = y.map { ch -> val p = b.indexOf(ch); if (p >= 0) a[p] else ch }.joinToString("").replace('-', '+').replace('_', '/')
        return parseJson(String(Base64.getDecoder().decode(z + "=".repeat((4 - z.length % 4) % 4)), Charsets.UTF_8))
    }

    override fun images(ch: Ch, work: Work): List<String> {
        val cid = ch.extra["cid"] ?: throw RuntimeException("缺少章节编号")
        val img = json("${API}v2/chapter/getinfo?m=${work.extra["mid"]}&c=$cid").obj("data").obj("info").obj("images") ?: throw RuntimeException("取得图片失败")
        val raw = img["images"]
        val lst = if (raw is kotlinx.serialization.json.JsonPrimitive && raw.isString) (decode(raw.content) as? kotlinx.serialization.json.JsonArray).objects() else (raw as? kotlinx.serialization.json.JsonArray).objects()
        val host = if ((img.str("line").toIntOrNull() ?: 1) == 2) "https://c-nd2-1.6wm.top" else "https://c-nd3-1.6wm.top"
        return lst.sortedBy { it.num("order") }.map { val u = it.str("url"); if (u.startsWith("http")) u else host + u }
    }
}

object Dongman : Site() {
    override val id = "dongman"; override val name = "咚漫"; override val type = TYPE_COMIC; override val base = "https://www.dongmanmanhua.cn/"

    override fun search(q: String): List<Hit> =
        all("""href="/episodeList\?titleNo=(\d+)"[^>]*>.*?<p class="subj">(.*?)</p>\s*<p class="author">(.*?)</p>""", get("search?keyword=" + enc(q)))
            .map { Hit(it[0], label(it[1]), label(it[2])) }.dedupBy { it.id }

    override fun idFromUrl(u: String) = m("""dongmanmanhua\.cn/.*?title_?no=(\d+)""", u, setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)).ifEmpty { null }

    override fun info(wid: String): Work {
        val (first, final) = getFull("${base}episodeList?titleNo=$wid")
        var h = first
        val lst = Regex("&page=\\d+").replace(final, "")
        val eps = LinkedHashMap<Int, Ch>()
        for (page in 1..300) {
            if (page > 1) h = get("$lst&page=$page")
            var new = 0
            for (x in all("""<li id="episode_(\d+)"[^>]*>\s*<a [^>]*?href="([^"]+)".*?<span class="subj"><span>(.*?)</span>""", h)) {
                val n = x[0].toInt()
                if (n !in eps) { eps[n] = Ch(label(x[2]), Txt.absUrl(x[1], base)); new++ }
            }
            if (new == 0 || "page=${page + 1}" !in h) break
        }
        return Work(label(between(first, "<h1 class=\"subj\">", "</h1>")), label(between(first, "class=\"author\">", "<a")),
            label(m("""og:description" content="([^"]*)""", first)), m("""og:image" content="([^"]*)""", first),
            chapters = eps.keys.sorted().map { eps[it]!! })
    }

    override fun images(ch: Ch, work: Work): List<String> {
        val h = get(ch.url)
        val r = all("""<img [^>]*class="_images[^"]*"[^>]*data-url="([^"]+)"""", h).map { it[0] }
        if (r.isEmpty()) { if ("付费" in h || "_payInfo" in h) throw LockedChapter("付费章节") else throw RuntimeException("没有找到图片") }
        return r.map { Txt.absUrl(it, base) }
    }
}

object SF : Site() {
    override val id = "sfacg"; override val name = "SF漫画"; override val type = TYPE_COMIC; override val base = "https://manhua.sfacg.com/"; override val note = "VIP 章节会自动跳过"

    override fun search(q: String): List<Hit> =
        all("""href="https?://manhua\.sfacg\.com/mh/([A-Za-z0-9]+)/?" id="SearchResultList1___ResultList_LinkInfo_\d+"[^>]*>(.*?)</a>""",
            get("https://s.sfacg.com/?Key=${enc(q)}&S=&SS=")).map { Hit(it[0], label(it[1])) }.dedupBy { it.id }

    override fun idFromUrl(u: String) = m("""manhua\.sfacg\.com/mh/([A-Za-z0-9]+)""", u).ifEmpty { null }

    override fun info(wid: String): Work {
        val h = get("mh/$wid/")
        val lst = between(h, "漫画连载</span>", "<div class=\"content_left2\">").ifEmpty { h }
        val chs = all("""<a href="(/mh/$wid/\d+/)" target="_blank">(.*?)</a>""", lst).reversed()
            .map { Ch(label(it[1].replace("<b>VIP</b>", "")), url(it[0]), locked = "<b>VIP</b>" in it[1]) }
        return Work(label(between(h, "<h1>", "</h1>")), label(m("""作者：</span><a [^>]*>([^<]+)""", h)), "",
            between(between(h, "synopsises_font"), "<img src=\"", "\""), chapters = chs.dedupBy { it.url })
    }

    override fun images(ch: Ch, work: Work): List<String> {
        val h = get(ch.url)
        fun v(n: String) = m("""var $n\s*=\s*"?([^";]*)"?;""", h)
        val q = listOf("op" to "getPics", "cid" to v("c"), "chapId" to v("chapId"), "serial" to v("fn"), "path" to v("nv"), "_" to (System.currentTimeMillis() / 1000).toString())
            .joinToString("&") { (k, x) -> "$k=${enc(x)}" }
        val j = json("ajax/Common.ashx?$q", referer = ch.url)
        val data = j.arr("data")
        if (j.str("status") != "200" || data == null || data.isEmpty()) throw LockedChapter(j.str("msg").ifEmpty { "VIP 章节" })
        return data.map { Txt.absUrl(it.str(), base) }
    }
}

object Kanman : Site() {
    override val id = "kanman"; override val name = "看漫画"; override val type = TYPE_COMIC; override val base = "https://www.kanman.com/"; override val note = "付费章节会自动跳过"
    private const val Q = "product_id=1&productname=kmh&platformname=pc"

    override fun search(q: String): List<Hit> =
        json("api/getsortlist/?$Q&search_key=${enc(q)}").arr("data").objects().map { Hit(it.str("comic_id"), it.str("comic_name"), it.str("comic_author")) }

    override fun idFromUrl(u: String) = m("""kanman\.com/(\d+)""", u).ifEmpty { null }

    override fun info(wid: String): Work {
        val h = get("$wid/")
        fun meta(p: String) = label(m("""<meta property="og:$p" content="([^"]*)""", h))
        val lst = between(h, "id=\"j_chapter_list\"", "</ol>")
        return Work(meta("novel:book_name").ifEmpty { label(between(between(h, "<h1"), ">", "</h1>")) }.ifEmpty { m("""<title>(\S+)""", h) },
            meta("novel:author"), label(between(between(h, "<div class=\"introduce\">", "</div>"), "</h2>")).ifEmpty { meta("description") },
            Txt.absUrl(meta("image"), base),
            chapters = all("""<li class="([^"]*)"[^>]*><a title="([^"]*)" href="/$wid/([^"]+)\.html"""", lst)
                .map { Ch(label(it[1]), "$base$wid/${it[2]}.html", locked = "lock" in it[0], extra = mapOf("newid" to it[2])) })
    }

    override fun images(ch: Ch, work: Work): List<String> {
        val cid = m("""kanman\.com/(\d+)/""", ch.url)
        val j = json("api/getchapterinfov2?$Q&comic_id=$cid&chapter_newid=${enc(ch.extra["newid"].orEmpty())}&isWebp=0&quality=high", referer = ch.url)
        val list = j.obj("data").obj("current_chapter").arr("chapter_img_list")
        if (list == null || list.isEmpty()) throw LockedChapter("付费章节")
        return list.map { it.str() }
    }
}

