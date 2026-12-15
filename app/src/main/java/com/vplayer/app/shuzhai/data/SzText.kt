package com.vplayer.app.shuzhai.data

import com.vplayer.app.shuzhai.core.Txt
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** 文本处理（移植自 shuzhai main.py）：去广告、编码识别、分章、EPUB 读写、书名作者识别 */
object SzText {
    private val CHAPTER_RE = Regex(
        "^[ \\t\\u3000]*(第[0-9零〇一二两三四五六七八九十百千万壹贰叁肆伍陆柒捌玖拾佰仟]+[章节回卷集部篇幕话][^\\n]{0,40}" +
            "|(?:序章|楔子|序言|前言|引子|尾声|后记|番外|终章|完本感言)[^\\n]{0,30}|Chapter\\s*\\d+[^\\n]{0,40})[ \\t\\u3000]*$",
        setOf(RegexOption.MULTILINE, RegexOption.IGNORE_CASE))

    // ---------------- 去广告 ----------------
    @Volatile private var cache: Pair<SzSettings, Pair<List<Regex>, List<String>>>? = null

    private fun compiled(s: SzSettings): Pair<List<Regex>, List<String>> {
        cache?.let { if (it.first.adRules == s.adRules && it.first.adWords == s.adWords) return it.second }
        val pats = s.adRules.mapNotNull { runCatching { Regex(it, RegexOption.IGNORE_CASE) }.getOrNull() }
        val r = pats to s.adWords.filter { it.isNotEmpty() }
        cache = s to r
        return r
    }

    fun clean(text: String, s: SzSettings): String {
        if (!s.adFilter) return text
        val (pats, words) = compiled(s)
        val out = ArrayList<String>()
        for (line0 in text.split("\n")) {
            var line = line0
            if (words.any { line.contains(it) }) continue
            val hit = pats.filter { it.containsMatchIn(line) }
            if (hit.isNotEmpty()) {
                for (p in hit) line = p.replace(line, "")
                line = line.trim(' ', '\t', '\u3000', ':', '：', ',', '，', '。', '.', '!', '！', '|', '(', ')', '（', '）', '[', ']', '【', '】')
                if (line.length < 6) continue
            }
            out += line
        }
        return out.joinToString("\n")
    }

    // ---------------- 编码 / 分章 ----------------
    fun decode(raw: ByteArray): String {
        if (raw.size >= 3 && raw[0] == 0xEF.toByte() && raw[1] == 0xBB.toByte() && raw[2] == 0xBF.toByte()) return String(raw, 3, raw.size - 3, Charsets.UTF_8)
        if (raw.size >= 2 && ((raw[0] == 0xFF.toByte() && raw[1] == 0xFE.toByte()) || (raw[0] == 0xFE.toByte() && raw[1] == 0xFF.toByte()))) return String(raw, Charsets.UTF_16)
        for (cs in listOf("UTF-8", "GB18030", "Big5")) {
            val dec = java.nio.charset.Charset.forName(cs).newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT).onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
            runCatching { return dec.decode(java.nio.ByteBuffer.wrap(raw)).toString() }
        }
        return String(raw, java.nio.charset.Charset.forName("GB18030"))
    }

    fun tidy(t: String) = t.split("\n").map { it.trim(' ', '\t', '\u3000', '\r') }.filter { it.isNotEmpty() }.joinToString("\n")

    fun splitChapters(text0: String): List<Pair<String, String>> {
        val text = text0.replace("\r\n", "\n").replace("\r", "\n")
        val marks = CHAPTER_RE.findAll(text).toList()
        val chs = ArrayList<Pair<String, String>>()
        if (marks.size >= 2) {
            val head = text.substring(0, marks[0].range.first).trim()
            if (head.length > 50) chs += "开篇" to head
            marks.forEachIndexed { i, m ->
                val end = if (i + 1 < marks.size) marks[i + 1].range.first else text.length
                chs += m.groupValues[1].trim() to text.substring(minOf(end, m.range.last + 1), end)
            }
        } else {                              // 没有章节标记：按约 5000 字切分
            val buf = ArrayList<String>(); var n = 1; var len = 0
            for (p in text.split("\n")) {
                buf += p; len += p.length
                if (len > 5000) { chs += "第 $n 部分" to buf.joinToString("\n"); buf.clear(); len = 0; n++ }
            }
            if (buf.isNotEmpty()) chs += "第 $n 部分" to buf.joinToString("\n")
        }
        return chs.map { (t, b) -> t to tidy(b) }.filter { it.first.isNotEmpty() || it.second.isNotBlank() }
    }

    fun guessMeta(filename: String, text: String): Pair<String, String> {
        var name = filename.substringAfterLast('/').substringBeforeLast('.')
        name = Regex("[\\[【(（].*?[\\]】)）]").replace(name, "").trim().ifEmpty { name }
        var title = name; var author = ""
        Regex("《(.+?)》").find(name)?.let { title = it.groupValues[1] }
        val am = Regex("作者[:：]\\s*([^\\s\\n]{1,20})").find(text.take(2000))
        if (am != null) author = am.groupValues[1]
        else if ("作者" in name) {
            val parts = name.split(Regex("作者[:：]?"))
            title = parts[0].trim(' ', '_', '-', '《', '》').ifEmpty { title }; author = parts.last().trim(' ', '_', '-')
        }
        return title.take(60) to author.take(30)
    }

    // ---------------- EPUB ----------------
    class Epub(val title: String, val author: String, val chapters: List<Pair<String, String>>, val cover: ByteArray?)

    fun readEpub(raw: ByteArray): Epub {
        val files = HashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(raw)).use { z ->
            while (true) { val e = z.nextEntry ?: break; if (!e.isDirectory) files[e.name] = z.readBytes() }
        }
        fun read(p: String) = files[p] ?: files[p.removePrefix("/")]
        val container = String(read("META-INF/container.xml") ?: throw IllegalArgumentException("不是 EPUB"), Charsets.UTF_8)
        val opfPath = Regex("""full-path="([^"]+)"""").find(container)?.groupValues?.get(1) ?: throw IllegalArgumentException("EPUB 缺少 OPF")
        val opf = String(read(opfPath)!!, Charsets.UTF_8)
        val root = opfPath.substringBeforeLast('/', "")
        fun meta(tag: String) = Txt.unescape(Regex("<[^>]+>").replace(Regex("<dc:$tag[^>]*>(.*?)</dc:$tag>", RegexOption.DOT_MATCHES_ALL).find(opf)?.groupValues?.get(1) ?: "", "")).trim()
        val items = HashMap<String, String>()
        Regex("""<item\b[^>]*?id="([^"]+)"[^>]*?href="([^"]+)"""").findAll(opf).forEach { items[it.groupValues[1]] = it.groupValues[2] }
        Regex("""<item\b[^>]*?href="([^"]+)"[^>]*?id="([^"]+)"""").findAll(opf).forEach { items[it.groupValues[2]] = it.groupValues[1] }
        fun norm(href: String): String {
            val parts = ArrayList<String>()
            for (seg in ((if (root.isEmpty()) "" else "$root/") + java.net.URLDecoder.decode(Txt.unescape(href), "UTF-8")).split('/')) {
                when (seg) { "", "." -> {}; ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1); else -> parts += seg }
            }
            return parts.joinToString("/")
        }
        val chs = ArrayList<Pair<String, String>>()
        for (ref in Regex("""<itemref[^>]*idref="([^"]+)"""").findAll(opf).map { it.groupValues[1] }) {
            val href = items[ref] ?: continue
            var h = read(norm(href))?.let { String(it, Charsets.UTF_8) } ?: continue
            h = Regex("<(script|style|head)[^>]*>.*?</\\1>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)).replace(h, "")
            val tm = Regex("<h[1-3][^>]*>(.*?)</h[1-3]>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)).find(h)
            val title = tm?.let { Txt.unescape(Regex("<[^>]+>").replace(it.groupValues[1], "")).trim() } ?: ""
            if (title.isNotEmpty()) h = h.replaceFirst(tm!!.value, "")
            val t = tidy(Txt.unescape(Regex("<[^>]+>").replace(Regex("<br\\s*/?>|</p>|</div>|</h\\d>", RegexOption.IGNORE_CASE).replace(h, "\n"), "")))
            if (t.length > 30 || title.isNotEmpty()) chs += title.ifEmpty { "第 ${chs.size + 1} 节" } to t
        }
        val cm = Regex("""<meta[^>]*name="cover"[^>]*content="([^"]+)"""").find(opf) ?: Regex("""<meta[^>]*content="([^"]+)"[^>]*name="cover"""").find(opf)
        val cHref = cm?.let { items[it.groupValues[1]] } ?: Regex("""<item[^>]*properties="cover-image"[^>]*href="([^"]+)"""").find(opf)?.groupValues?.get(1)
        return Epub(meta("title"), meta("creator"), chs, cHref?.let { read(norm(it)) })
    }

    private fun x(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    /** 导出 EPUB 3（可发到 Kindle / 多看）。chapters：(标题, 正文) */
    fun writeEpub(out: OutputStream, title: String, author: String, chapters: List<Pair<String, String>>, cover: ByteArray?) {
        val uid = "urn:uuid:" + UUID.randomUUID()
        val z = ZipOutputStream(out)
        val mime = "application/epub+zip".toByteArray()
        z.putNextEntry(ZipEntry("mimetype").apply { method = ZipEntry.STORED; size = mime.size.toLong(); compressedSize = mime.size.toLong(); crc = CRC32().apply { update(mime) }.value })
        z.write(mime); z.closeEntry()
        fun put(n: String, s: String) { z.putNextEntry(ZipEntry(n)); z.write(s.toByteArray()); z.closeEntry() }
        put("META-INF/container.xml", """<?xml version="1.0" encoding="UTF-8"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""")
        put("OEBPS/style.css", "body{line-height:1.7;margin:0 4%} h2{text-align:center;margin:1.2em 0} p{text-indent:2em;margin:.4em 0}")
        val man = StringBuilder(); val spine = StringBuilder(); val nav = StringBuilder(); val ncx = StringBuilder()
        if (cover != null) {
            z.putNextEntry(ZipEntry("OEBPS/cover.jpg")); z.write(cover); z.closeEntry()
            man.append("""<item id="cover-img" href="cover.jpg" media-type="image/jpeg" properties="cover-image"/>""")
        }
        chapters.forEachIndexed { i, (t, b) ->
            val body = b.split("\n").filter { it.isNotBlank() }.joinToString("") { "<p>${x(it)}</p>" }
            put("OEBPS/c$i.xhtml", """<?xml version="1.0" encoding="UTF-8"?><!DOCTYPE html><html xmlns="http://www.w3.org/1999/xhtml" xml:lang="zh-CN"><head><title>${x(t)}</title><link rel="stylesheet" href="style.css"/></head><body><h2>${x(t)}</h2>$body</body></html>""")
            man.append("""<item id="c$i" href="c$i.xhtml" media-type="application/xhtml+xml"/>"""); spine.append("""<itemref idref="c$i"/>""")
            nav.append("""<li><a href="c$i.xhtml">${x(t)}</a></li>""")
            ncx.append("""<navPoint id="n$i" playOrder="${i + 1}"><navLabel><text>${x(t)}</text></navLabel><content src="c$i.xhtml"/></navPoint>""")
        }
        put("OEBPS/nav.xhtml", """<?xml version="1.0" encoding="UTF-8"?><!DOCTYPE html><html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>目录</title></head><body><nav epub:type="toc"><h1>目录</h1><ol>$nav</ol></nav></body></html>""")
        put("OEBPS/toc.ncx", """<?xml version="1.0" encoding="UTF-8"?><ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1"><head><meta name="dtb:uid" content="$uid"/></head><docTitle><text>${x(title)}</text></docTitle><navMap>$ncx</navMap></ncx>""")
        val now = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date())
        put("OEBPS/content.opf", """<?xml version="1.0" encoding="UTF-8"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="uid">$uid</dc:identifier><dc:title>${x(title)}</dc:title><dc:language>zh-CN</dc:language><dc:creator>${x(author)}</dc:creator><meta property="dcterms:modified">$now</meta>${if (cover != null) "<meta name=\"cover\" content=\"cover-img\"/>" else ""}</metadata><manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/><item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/><item id="css" href="style.css" media-type="text/css"/>$man</manifest><spine toc="ncx">$spine</spine></package>""")
        z.finish(); z.flush()
    }

    fun epubBytes(title: String, author: String, chapters: List<Pair<String, String>>, cover: ByteArray?): ByteArray =
        ByteArrayOutputStream().also { writeEpub(it, title, author, chapters, cover) }.toByteArray()
}
