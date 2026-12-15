package com.vplayer.app.shuzhai.site

import com.vplayer.app.shuzhai.core.SzNet
import com.vplayer.app.shuzhai.core.Txt

/**
 * v1.7 图集站点：不用搜索，按分类浏览；一套写真 = 一部作品（只有一章）。
 * 只取网站免费开放的图片（蕾丝猫只有每套前几张免费，不带账号 Cookie）。
 */
abstract class GallerySite : Site() {
    override val type = TYPE_COMIC
    override val gallery = true
    /** 图片 / 封面都要带的 Referer */
    abstract val refererUrl: String
    override val imgReferer get() = refererUrl

    data class Category(val key: String, val name: String)
    data class Page(val items: List<Hit>, val hasMore: Boolean, val counts: Map<String, Int> = emptyMap())

    abstract fun categories(): List<Category>
    abstract fun browse(cat: String, page: Int): Page

    override fun search(q: String): List<Hit> = emptyList()
}

object Meirentu : GallerySite() {
    override val id = "meirentu"; override val name = "美人图"; override val base = "https://meirentu.club/"
    override val refererUrl = "https://meirentu.club/"
    override val note = "写真图集，按分类浏览"

    private val CATS = listOf("" to "最新", "xiuren" to "秀人网", "mfstar" to "模范学院", "mistar" to "魅妍社", "mygirl" to "美媛馆", "imiss" to "爱蜜社",
        "bololi" to "兔几盟", "youwu" to "尤物馆", "uxing" to "优星馆", "miitao" to "蜜桃社", "feilin" to "嗲囡囡", "wings" to "影私荟", "taste" to "顽味生活",
        "leyuan" to "星乐园", "huayan" to "花の颜", "dkgirl" to "御女郎", "mintye" to "薄荷叶", "youmi" to "尤蜜荟", "candy" to "糖果画报", "mtmeng" to "模特联盟",
        "micat" to "猫萌榜", "huayang" to "花漾", "xingyan" to "星颜社", "xiaoyu" to "画语界")

    override fun categories() = CATS.map { Category(it.first, it.second) }

    override fun browse(cat: String, page: Int): Page {
        val p = page.coerceAtLeast(1)
        val path = if (cat.isEmpty()) (if (p == 1) "" else "index/$p.html") else "group/$cat-$p.html"
        val h = get(path)
        val items = all("""<li class="i_list[^"]*"><a href="/pic/(\d+)\.html"><img[^>]*data-src="([^"]+)"[^>]*>.*?<div class="meta-title">(.*?)</div>""", h)
            .map { Hit(it[0], label(it[2]), cover = it[1]) }.dedupBy { it.id }
        val next = if (cat.isEmpty()) "/index/${p + 1}.html" else "/group/$cat-${p + 1}.html"
        return Page(items, h.contains("href=\"$next\""))
    }

    override fun idFromUrl(u: String) = m("""meirentu\.[a-z]+/pic/(\d+)""", u).ifEmpty { null }

    override fun info(wid: String): Work {
        val h = get("pic/$wid.html")
        val title = label(m("""<title>(.*?)_写真美图""", h)).ifEmpty { label(m("""<title>(.*?)</title>""", h)) }
        val pages = all("""href="/pic/$wid-(\d+)\.html"""", h).mapNotNull { it[0].toIntOrNull() }.maxOrNull() ?: 1
        val model = label(m("""模特：<a [^>]*>([^<]+)""", h))
        val count = m("""(\d+)P_写真""", h)
        val cover = all("""<img style="min-height:220px" src="([^"]+)"""", h).firstOrNull()?.get(0).orEmpty()
        return Work(title, model, "", cover, chapters = listOf(Ch(if (count.isNotEmpty()) "全套 ${count}P" else "全套", "${base}pic/$wid.html")),
            extra = mapOf("pages" to pages.toString(), "wid" to wid))
    }

    override fun images(ch: Ch, work: Work): List<String> {
        val wid = work.extra["wid"] ?: m("""/pic/(\d+)""", ch.url)
        val pages = work.extra["pages"]?.toIntOrNull() ?: 1
        val out = LinkedHashSet<String>()
        for (p in 1..pages) {
            val h = get(if (p == 1) "pic/$wid.html" else "pic/$wid-$p.html")
            all("""<img style="min-height:220px" src="([^"]+)"""", between(h, "<div class=\"content_left\">", "<div class=\"page\">").ifEmpty { h }).forEach { out += it[0] }
            if (p > 1) Thread.sleep(150)
        }
        if (out.isEmpty()) throw RuntimeException("没有找到图片")
        return out.toList()
    }
}

object Lacecat : GallerySite() {
    override val id = "lacecat"; override val name = "蕾丝猫"; override val base = "https://www.lacecat.com/"
    override val refererUrl = "https://www.lacecat.com/"
    override val note = "写真图集，只取每套免费开放的图片"
    private const val IMG = "https://img.leisimao.me/"

    private val CATS = listOf("" to "最新", "61" to "AIG", "1" to "秀人网", "51" to "星颜社", "44" to "尤蜜荟", "50" to "花漾show", "23" to "爱蜜社", "25" to "嗲囡囡",
        "29" to "爱尤物", "22" to "模范学院", "15" to "美媛馆", "31" to "蜜桃社", "43" to "糖果画报", "20" to "魅妍社", "32" to "尤物馆", "37" to "花の颜",
        "41" to "DK御女郎", "48" to "猫萌榜", "34" to "星乐园", "38" to "兔几盟", "21" to "优星馆", "42" to "薄荷叶", "33" to "影私荟", "30" to "顽味生活")

    override fun categories() = CATS.map { Category(it.first, it.second) }

    override fun browse(cat: String, page: Int): Page {
        val p = page.coerceAtLeast(1)
        val path = if (cat.isEmpty()) (if (p == 1) "" else "page/$p") else (if (p == 1) "categories/$cat" else "categories/$cat/$p")
        val h = get(path)
        val counts = HashMap<String, Int>()
        val items = all("""<a data-post-id="(\d+)"[^>]*href="/a/\d+">(.*?)</a>""", h).mapNotNull { (id, b) ->
            val img = Regex("""<img src="([^"]+)" alt="([^"]*)"""").find(b) ?: return@mapNotNull null
            m(""">(\d+)<!-- -->P<""", b).toIntOrNull()?.let { counts[id] = it }
            Hit(id, Txt.unescape(img.groupValues[2]), cover = img.groupValues[1])
        }.dedupBy { it.id }
        return Page(items, items.size >= 20, counts)
    }

    override fun idFromUrl(u: String) = m("""lacecat\.com/a/(\d+)""", u).ifEmpty { null }

    /** 不带 Cookie（只要免费图片） */
    private fun api(wid: String) = parseJson(SzNet.text("${base}api/posts/$wid/images", null, null, "${base}a/$wid", null,
        mapOf("x-ls-gallery" to "1", "Accept" to "application/json")).first) as? kotlinx.serialization.json.JsonObject

    override fun info(wid: String): Work {
        val h = SzNet.text("${base}a/$wid", null, null, base, null).first
        val title = Txt.unescape(m("""<title>(.*?)(?: \| 蕾丝猫)?</title>""", h)).trim()
        val j = api(wid)
        val total = j.num("total").toInt(); val free = j.arr("paths")?.size ?: 0
        val thumb = m("""\\"thumb\\":\\"([^\\"]+)\\"""", h)
        val author = m("""\\"author\\":\{\\"id\\":\d+,\\"name\\":\\"([^\\"]+)\\"""", h)
        return Work(title, author, if (total > free) "共 $total 张，免费 $free 张" else "共 $total 张",
            if (thumb.isNotEmpty()) "${IMG}500/${thumb.replace(Regex("\\.jpe?g$", RegexOption.IGNORE_CASE), ".webp")}" else "",
            chapters = listOf(Ch("免费 ${free}P", "${base}a/$wid")), extra = mapOf("wid" to wid))
    }

    override fun images(ch: Ch, work: Work): List<String> {
        val wid = work.extra["wid"] ?: m("""/a/(\d+)""", ch.url)
        val j = api(wid) ?: throw RuntimeException("图片接口返回异常")
        val paths = j.arr("paths")?.map { it.str() } ?: emptyList()
        val sigs = j.arr("sigs")?.map { it.str() } ?: emptyList()
        if (paths.isEmpty()) throw RuntimeException("这一套没有免费图片")
        return paths.mapIndexed { i, p ->
            val u = IMG + "1178/" + p.trimStart('/').replace(Regex("\\.jpe?g$", RegexOption.IGNORE_CASE), ".webp")
            sigs.getOrNull(i)?.takeIf { it.isNotEmpty() }?.let { "$u?$it" } ?: u
        }
    }
}

object Junmeitu : GallerySite() {
    override val id = "junmeitu"; override val name = "俊美图"; override val base = "https://www.junmeitu.com/"
    override val refererUrl = "https://www.junmeitu.com/"
    override val note = "写真图集，按分类浏览（每页一张，下载会慢一点）"

    override fun categories() = listOf(Category("beauty", "美女写真"), Category("street", "街拍"), Category("handsome", "帅哥写真"))

    override fun browse(cat: String, page: Int): Page {
        val c = cat.ifEmpty { "beauty" }
        val p = page.coerceAtLeast(1)
        val h = get(if (p == 1) "$c/" else "$c/index-$p.html")
        val items = all("""<li>\s*<a href="/($c/[^"/]+?)\.html">\s*<img src="([^"]+)" alt="([^"]*)"""", h)
            .filter { !it[0].contains("/hot-") }.map { Hit(it[0], Txt.unescape(it[2]), cover = it[1]) }.dedupBy { it.id }
        return Page(items, h.contains("href=\"/$c/index-${p + 1}.html\""))
    }

    override fun idFromUrl(u: String) = m("""junmeitu\.com/((?:beauty|street|handsome)/[A-Za-z0-9_]+?)(?:-\d+)?\.html""", u).ifEmpty { null }

    override fun info(wid: String): Work {
        val h = get("$wid.html")
        val title = Txt.unescape(m("""<title>(.*?)-""", h)).trim()
        val pages = all("""href="/${Regex.escape(wid)}-(\d+)\.html"""", h).mapNotNull { it[0].toIntOrNull() }.maxOrNull() ?: 1
        val cover = m("""<div class="pictures">\s*<img src="([^"]+)"""", h)
        return Work(title, "", "共 $pages 张", cover, chapters = listOf(Ch("全套 ${pages}P", "$base$wid.html")), extra = mapOf("pages" to pages.toString(), "wid" to wid))
    }

    override fun images(ch: Ch, work: Work): List<String> {
        val wid = work.extra["wid"] ?: idFromUrl(ch.url) ?: throw RuntimeException("缺少作品编号")
        val pages = work.extra["pages"]?.toIntOrNull() ?: 1
        val out = ArrayList<String>()
        for (p in 1..pages) {
            val h = get(if (p == 1) "$wid.html" else "$wid-$p.html")
            m("""<div class="pictures">\s*<img src="([^"]+)"""", h).takeIf { it.isNotEmpty() }?.let { if (it !in out) out += it }
            if (p > 1) Thread.sleep(450)
        }
        if (out.isEmpty()) throw RuntimeException("没有找到图片")
        return out
    }
}

object Emonl : GallerySite() {
    override val id = "emonl"; override val name = "柠檬皮"; override val base = "https://www.emonl.com/"
    override val refererUrl = "https://www.emonl.com/"
    override val note = "写真图集，只取不登录就能看到的图片"

    override fun categories() = listOf(Category("cosplay", "COSPLAY"), Category("model-photo", "亚洲写真"), Category("wa-zu-she-ying", "袜足摄影"),
        Category("siwa", "丝袜"), Category("streetphotography", "街拍精选"), Category("model", "Model"))

    override fun browse(cat: String, page: Int): Page {
        val c = cat.ifEmpty { "cosplay" }
        val p = page.coerceAtLeast(1)
        val h = get(if (p == 1) "$c/" else "$c/page/$p/")
        val items = all("""<figure class="custom-img-card">\s*<a href="https://www\.emonl\.com/(\d+)\.html"[^>]*>\s*<img\s+src="([^"]+)"\s+alt="([^"]*)"""", h)
            .map { Hit(it[0], Txt.unescape(it[2]), cover = it[1]) }.dedupBy { it.id }
        return Page(items, h.contains("/$c/page/${p + 1}/"))
    }

    override fun idFromUrl(u: String) = m("""emonl\.com/(\d+)\.html""", u).ifEmpty { null }

    private fun freeImages(h: String): List<String> {
        val body = between(h, "<div class=\"single-content\">").let { b -> b.substringBefore("secret-content-box").substringBefore("<div class=\"sharing-box") }
        return all("""<img[^>]*src="(https://[^"]+)"""", body).map { it[0] }.filter { "/thumbnail/" !in it }.distinct()
    }

    override fun info(wid: String): Work {
        val h = get("$wid.html")
        val title = Txt.unescape(m("""<title>(.*?)</title>""", h)).trim()
        val imgs = freeImages(h)
        val locked = h.contains("secret-content-box")
        val cover = all("""<img[^>]*src="(https://ca\.emonl\.com/thumbnail/[^"]+)"""", h).firstOrNull()?.get(0) ?: imgs.firstOrNull().orEmpty()
        return Work(title, "", if (locked) "免费 ${imgs.size} 张（其余要登录，不下载）" else "共 ${imgs.size} 张", cover,
            chapters = listOf(Ch("免费 ${imgs.size}P", "$base$wid.html")), extra = mapOf("wid" to wid))
    }

    override fun images(ch: Ch, work: Work): List<String> {
        val imgs = freeImages(get(ch.url))
        if (imgs.isEmpty()) throw RuntimeException("这一套没有免费图片")
        return imgs
    }
}
