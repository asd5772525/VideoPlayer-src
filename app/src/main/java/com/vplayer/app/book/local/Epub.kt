package com.vplayer.app.book.local

import com.vplayer.app.book.rule.HtmlText
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

data class EpubChapter(val title: String, val href: String)

data class EpubBook(
    val title: String,
    val author: String,
    val description: String,
    val coverPath: String?,
    val chapters: List<EpubChapter>,
    val opfDir: String,
)

/**
 * v1.6 EPUB2 / EPUB3 解析（java.util.zip + XmlPullParser，不引入新库）：
 * container.xml → OPF（标题、作者、简介、封面、manifest、spine）→ 目录（EPUB3 nav 优先，否则 NCX）。
 * 章节 = spine 里的每个文档；标题取目录里指向这个文件的第一项，没有就取文档里的 h1/h2/title。
 */
object EpubParser {
    private fun parser(input: InputStream): XmlPullParser {
        val f = XmlPullParserFactory.newInstance()
        f.isNamespaceAware = false
        val p = f.newPullParser()
        runCatching { p.setFeature("http://xmlpull.org/v1/doc/features.html#relaxed", true) }
        p.setInput(input, null)
        return p
    }

    private fun attr(p: XmlPullParser, name: String): String? {
        for (i in 0 until p.attributeCount) {
            val n = p.getAttributeName(i)
            if (n == name || n.substringAfter(':') == name) return p.getAttributeValue(i)
        }
        return null
    }

    private fun local(n: String?) = n?.substringAfter(':')?.lowercase() ?: ""

    fun resolve(dir: String, href: String): String {
        val h = java.net.URLDecoder.decode(href.substringBefore('#').replace("+", "%2B"), "UTF-8")
        val parts = (if (h.startsWith("/")) h.substring(1) else dir + h).split('/')
        val out = ArrayList<String>()
        for (s in parts) when (s) { "", "." -> {}; ".." -> if (out.isNotEmpty()) out.removeAt(out.size - 1); else -> out += s }
        return out.joinToString("/")
    }

    fun parse(file: File): EpubBook = ZipFile(file).use { zip -> parse(zip) }

    fun parse(zip: ZipFile): EpubBook {
        val container = zip.getEntry("META-INF/container.xml") ?: throw IllegalArgumentException("不是 EPUB：缺少 META-INF/container.xml")
        var opfPath: String? = null
        zip.getInputStream(container).use { ins ->
            val p = parser(ins)
            while (p.next() != XmlPullParser.END_DOCUMENT) {
                if (p.eventType == XmlPullParser.START_TAG && local(p.name) == "rootfile") { opfPath = attr(p, "full-path"); break }
            }
        }
        val opf = opfPath ?: throw IllegalArgumentException("EPUB 里找不到 OPF")
        val opfDir = opf.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
        var title = ""; var author = ""; var desc = ""; var coverId: String? = null
        data class Item(val id: String, val href: String, val type: String, val props: String)
        val manifest = LinkedHashMap<String, Item>()
        val spine = ArrayList<String>()
        var tocId: String? = null
        zip.getInputStream(zip.getEntry(opf) ?: throw IllegalArgumentException("EPUB 缺少 $opf")).use { ins ->
            val p = parser(ins)
            while (p.next() != XmlPullParser.END_DOCUMENT) {
                if (p.eventType != XmlPullParser.START_TAG) continue
                when (local(p.name)) {
                    "title" -> if (title.isEmpty()) title = p.nextText().trim()
                    "creator" -> if (author.isEmpty()) author = p.nextText().trim()
                    "description" -> if (desc.isEmpty()) desc = HtmlText.format(p.nextText(), "")
                    "meta" -> if (attr(p, "name") == "cover") coverId = attr(p, "content")
                    "item" -> {
                        val id = attr(p, "id") ?: continue
                        manifest[id] = Item(id, attr(p, "href") ?: "", attr(p, "media-type") ?: "", attr(p, "properties") ?: "")
                    }
                    "spine" -> tocId = attr(p, "toc")
                    "itemref" -> attr(p, "idref")?.let { if (attr(p, "linear") != "no") spine += it }
                }
            }
        }
        // 目录：EPUB3 nav → NCX
        val titles = LinkedHashMap<String, String>()
        val nav = manifest.values.firstOrNull { it.props.split(' ').contains("nav") }
        if (nav != null) runCatching {
            val path = resolve(opfDir, nav.href)
            val navDir = path.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
            val html = zip.getInputStream(zip.getEntry(path)).use { it.readBytes().toString(Charsets.UTF_8) }
            val doc = org.jsoup.Jsoup.parse(html)
            val tocNav = doc.select("nav").firstOrNull { it.attr("epub:type") == "toc" } ?: doc.selectFirst("nav")
            tocNav?.select("a[href]")?.forEach { a -> titles.putIfAbsent(resolve(navDir, a.attr("href")), a.text().trim()) }
        }
        if (titles.isEmpty()) {
            val ncx = tocId?.let { manifest[it] } ?: manifest.values.firstOrNull { it.type == "application/x-dtbncx+xml" }
            if (ncx != null) runCatching {
                val path = resolve(opfDir, ncx.href)
                val ncxDir = path.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
                zip.getInputStream(zip.getEntry(path)).use { ins ->
                    val p = parser(ins)
                    var label: String? = null
                    var inLabel = false
                    while (p.next() != XmlPullParser.END_DOCUMENT) {
                        when (p.eventType) {
                            XmlPullParser.START_TAG -> when (local(p.name)) {
                                "navlabel" -> inLabel = true
                                "text" -> if (inLabel) label = p.nextText().trim()
                                "content" -> attr(p, "src")?.let { src -> titles.putIfAbsent(resolve(ncxDir, src), label ?: "") }
                            }
                            XmlPullParser.END_TAG -> if (local(p.name) == "navlabel") inLabel = false
                        }
                    }
                }
            }
        }
        val chapters = ArrayList<EpubChapter>()
        for ((i, id) in spine.withIndex()) {
            val item = manifest[id] ?: continue
            val path = resolve(opfDir, item.href)
            var t = titles[path]?.takeIf { it.isNotBlank() }
            if (t == null) t = runCatching {
                val html = zip.getInputStream(zip.getEntry(path)).use { it.readBytes().toString(Charsets.UTF_8) }
                val d = org.jsoup.Jsoup.parse(html)
                (d.selectFirst("h1,h2,h3")?.text() ?: d.title()).trim().takeIf { it.isNotEmpty() && it.length < 60 }
            }.getOrNull()
            chapters += EpubChapter(t ?: "第 ${i + 1} 节", path)
        }
        val coverItem = coverId?.let { manifest[it] } ?: manifest.values.firstOrNull { it.props.split(' ').contains("cover-image") }
            ?: manifest.values.firstOrNull { it.type.startsWith("image/") && it.id.contains("cover", true) }
        return EpubBook(title, author, desc, coverItem?.let { resolve(opfDir, it.href) }, chapters, opfDir)
    }

    /** 章节 XHTML → 段落（图片行 `<img src="epub:路径">`） */
    fun chapterText(zip: ZipFile, href: String): String {
        val e = zip.getEntry(href) ?: return ""
        val html = zip.getInputStream(e).use { it.readBytes().toString(Charsets.UTF_8) }
        val base = "epub:///" + href
        val text = HtmlText.format(html, base)
        // 图片地址换成 epub:路径
        return text.lines().joinToString("\n") { l ->
            HtmlText.imageOf(l)?.let { src -> HtmlText.imgLine("epub:" + src.removePrefix("epub:///").removePrefix("epub:/")) } ?: l
        }
    }
}

/** v1.6 导出 / 测试用的最小 EPUB（EPUB3 + NCX，兼容 EPUB2 阅读器） */
object EpubWriter {
    fun write(out: OutputStream, title: String, author: String, chapters: List<Pair<String, String>>, cover: ByteArray? = null) {
        ZipOutputStream(out).use { z ->
            val mt = "application/epub+zip".toByteArray()
            val e = ZipEntry("mimetype").apply { method = ZipEntry.STORED; size = mt.size.toLong(); compressedSize = mt.size.toLong(); crc = CRC32().apply { update(mt) }.value }
            z.putNextEntry(e); z.write(mt); z.closeEntry()
            fun put(name: String, s: String) { z.putNextEntry(ZipEntry(name)); z.write(s.toByteArray()); z.closeEntry() }
            fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
            put("META-INF/container.xml", """<?xml version="1.0" encoding="UTF-8"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""")
            val items = StringBuilder(); val refs = StringBuilder(); val nav = StringBuilder(); val ncx = StringBuilder()
            chapters.forEachIndexed { i, (t, body) ->
                val f = "c${i + 1}.xhtml"
                val paras = body.lines().filter { it.isNotBlank() }.joinToString("\n") { l ->
                    HtmlText.imageOf(l)?.let { "<p><img src=\"${esc(it)}\" alt=\"\"/></p>" } ?: "<p>${esc(l)}</p>"
                }
                put("OEBPS/$f", """<?xml version="1.0" encoding="UTF-8"?><!DOCTYPE html><html xmlns="http://www.w3.org/1999/xhtml"><head><title>${esc(t)}</title></head><body><h2>${esc(t)}</h2>
$paras
</body></html>""")
                items.append("<item id=\"c${i + 1}\" href=\"$f\" media-type=\"application/xhtml+xml\"/>")
                refs.append("<itemref idref=\"c${i + 1}\"/>")
                nav.append("<li><a href=\"$f\">${esc(t)}</a></li>")
                ncx.append("<navPoint id=\"n${i + 1}\" playOrder=\"${i + 1}\"><navLabel><text>${esc(t)}</text></navLabel><content src=\"$f\"/></navPoint>")
            }
            if (cover != null) {
                z.putNextEntry(ZipEntry("OEBPS/cover.png")); z.write(cover); z.closeEntry()
                items.append("<item id=\"cover\" href=\"cover.png\" media-type=\"image/png\" properties=\"cover-image\"/>")
            }
            put("OEBPS/nav.xhtml", """<?xml version="1.0" encoding="UTF-8"?><!DOCTYPE html><html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>目录</title></head><body><nav epub:type="toc"><ol>$nav</ol></nav></body></html>""")
            put("OEBPS/toc.ncx", """<?xml version="1.0" encoding="UTF-8"?><ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1"><head/><docTitle><text>${esc(title)}</text></docTitle><navMap>$ncx</navMap></ncx>""")
            put("OEBPS/content.opf", """<?xml version="1.0" encoding="UTF-8"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="uid">urn:uuid:${java.util.UUID.nameUUIDFromBytes(title.toByteArray())}</dc:identifier><dc:title>${esc(title)}</dc:title><dc:creator>${esc(author)}</dc:creator><dc:language>zh</dc:language>${if (cover != null) "<meta name=\"cover\" content=\"cover\"/>" else ""}</metadata><manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/><item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>$items</manifest><spine toc="ncx">$refs</spine></package>""")
        }
    }
}
