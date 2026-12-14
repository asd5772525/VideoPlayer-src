package com.vplayer.app.book.local

import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.Reader
import java.nio.charset.Charset

/** 章节标题（只看单独成行、不太长的行） */
object ChapterRegex {
    val CHAPTER_RE = Regex(
        "^[ \\t\\u3000]*(" +
            "第[0-9０-９零〇一二两三四五六七八九十百千万壹贰叁肆伍陆柒捌玖拾佰仟]+[章节回卷集部篇幕话][^\\n]{0,40}" +
            "|(?:序章|楔子|序言|前言|引子|尾声|后记|番外|终章|完本感言)[^\\n]{0,30}" +
            "|Chapter\\s*\\d+[^\\n]{0,40}" +
            ")[ \\t\\u3000]*$",
        RegexOption.IGNORE_CASE,
    )

    fun isHeading(line: String): Boolean = line.length <= 60 && CHAPTER_RE.matches(line)
}

/**
 * v1.6 去广告（从参考的 TXT 阅读器移植的通用规则，只有通用正则，不含任何网站）。
 * 命中规则的部分删掉；删完只剩零碎（少于 6 个字）就整行丢掉；包含自定义屏蔽词的整行丢掉。
 */
class BookAdFilter(val enabled: Boolean = true, words: List<String> = emptyList(), rules: List<String> = DEFAULT_RULES) {
    private val words = words.map { it.trim() }.filter { it.isNotEmpty() }
    private val patterns = rules.mapNotNull { runCatching { Regex(it, RegexOption.IGNORE_CASE) }.getOrNull() }

    /** 返回 null = 整行丢掉 */
    fun line(l: String): String? {
        if (!enabled) return l
        if (words.any { l.contains(it) }) return null
        if (l.startsWith("<img src=")) return l
        var s = l
        var hit = false
        for (p in patterns) if (p.containsMatchIn(s)) { s = p.replace(s, ""); hit = true }
        if (hit) {
            s = s.trim(' ', '\t', '\u3000', ':', '：', ',', '，', '。', '.', '!', '！', '|', '(', ')', '（', '）', '[', ']', '【', '】')
            if (s.length < 6) return null
        }
        return s
    }

    fun apply(text: String): String = text.split('\n').mapNotNull { line(it) }.joinToString("\n")

    companion object {
        val DEFAULT_RULES = listOf(
            "(?:www|m|wap)\\.[a-z0-9\\-]+\\.(?:com|net|org|cc|la|co|info|top|me|tw|cn|vip|xyz)",
            "https?://\\S+",
            "本书由.{0,20}(?:整理|首发|提供|收集)",
            "(?:更多|最新|免费).{0,10}(?:精彩|章节|小说).{0,10}(?:请|尽在|访问|下载)",
            "(?:请记住|一秒记住|记住).{0,10}(?:本站|网址|域名)",
            "(?:手机|移动)(?:用户|阅读|版).{0,15}(?:请|访问|浏览)",
            "(?:txt|TXT|电子书).{0,8}(?:下载|全集|免费)",
            "(?:求|投).{0,4}(?:月票|推荐票|收藏|打赏)",
            "(?:天才|喜欢).{0,6}一秒记住",
            "(?:看|阅读)(?:最新|完整)章节.{0,10}(?:到|上|请)",
            "本章未完.{0,10}点击下一页",
            "[-=*]{6,}",
        )
        val OFF = BookAdFilter(false)
    }
}

/** 一章在 UTF-8 正文文件里的字节范围 */
data class TxtChapter(val title: String, val start: Long, val end: Long)

data class TxtImportResult(val charset: Charset, val chapters: List<TxtChapter>, val bytes: Long, val usedHeadings: Boolean)

/**
 * v1.6 TXT 导入：流式读（不把整本书读进内存），转成 UTF-8 写到书的目录里，记录每章的字节范围。
 * - 编码：[TextDecode]（看开头 64KB）
 * - 分章：[ChapterRegex]，至少 2 个标题才按标题分；否则按约 [chunkChars] 字一段切
 * - 一章超过 [maxChapterBytes] 时在行边界再切成几段（避免打开一章就是几十 MB）
 * - 每行去掉首尾空白，空行丢掉；超长的「行」每 [maxLineChars] 字切开
 */
class TxtImporter(
    private val chunkChars: Int = 5000,
    private val maxChapterBytes: Long = 192 * 1024,
    private val maxLineChars: Int = 8192,
) {
    fun import(input: InputStream, out: File, onProgress: ((Long) -> Unit)? = null): TxtImportResult {
        val bin = BufferedInputStream(input, 64 * 1024)
        bin.mark(64 * 1024 + 16)
        val sample = ByteArray(64 * 1024)
        var n = 0
        while (n < sample.size) { val r = bin.read(sample, n, sample.size - n); if (r < 0) break; n += r }
        bin.reset()
        val det = TextDecode.detect(sample, n)
        if (det.bomBytes > 0) bin.skip(det.bomBytes.toLong())
        val reader = InputStreamReader(bin, det.charset).buffered(64 * 1024)
        val headings = ArrayList<Pair<String, Long>>()   // 标题 → 正文开始（标题行之后）
        val headingStarts = ArrayList<Long>()           // 标题行开始
        val chunks = ArrayList<Long>()                   // 不按标题时的切分点
        val soft = ArrayList<Long>()                     // 超长章节的切分候选（行首）
        var lastSoft = 0L
        var charsSinceChunk = 0
        var firstContent = -1L
        FileOutputStream(out).use { fos ->
            val os = CountingStream(fos.buffered(64 * 1024))
            chunks += 0L
            readLines(reader) { raw ->
                val line = raw.trim(' ', '\t', '\u3000', '\u00a0', '\ufeff', '\r')
                if (line.isEmpty()) return@readLines
                val lineStart = os.count
                if (os.count - lastSoft >= maxChapterBytes / 2) { soft += lineStart; lastSoft = lineStart }
                if (charsSinceChunk >= chunkChars) { chunks += lineStart; charsSinceChunk = 0 }
                val bytes = (line + "\n").toByteArray(Charsets.UTF_8)
                os.write(bytes)
                if (ChapterRegex.isHeading(line)) {
                    headings += line to os.count
                    headingStarts += lineStart
                } else if (firstContent < 0) firstContent = lineStart
                charsSinceChunk += line.length
                if (onProgress != null && (os.count and 0xFFFFF) < bytes.size) onProgress(os.count)
            }
            os.flush()
            val total = os.count
            val result = ArrayList<TxtChapter>()
            val useHeadings = headings.size >= 2
            if (useHeadings) {
                val headEnd = headingStarts[0]
                if (headEnd > 0) {
                    // 第一个标题之前的内容：多于 50 个字（约 150 字节）单独作为「开篇」
                    if (headEnd > 150) result += TxtChapter("开篇", 0, headEnd)
                }
                for (i in headings.indices) {
                    val end = if (i + 1 < headings.size) headingStarts[i + 1] else total
                    result += TxtChapter(headings[i].first, headings[i].second, end)
                }
            } else {
                for (i in chunks.indices) {
                    val s = chunks[i]
                    val e = if (i + 1 < chunks.size) chunks[i + 1] else total
                    if (e > s) result += TxtChapter("第 ${i + 1} 部分", s, e)
                }
            }
            val split = splitLong(result, soft)
            return TxtImportResult(det.charset, split.ifEmpty { listOf(TxtChapter("正文", 0, total)) }, total, useHeadings)
        }
    }

    private fun splitLong(list: List<TxtChapter>, soft: List<Long>): List<TxtChapter> {
        val out = ArrayList<TxtChapter>()
        for (c in list) {
            if (c.end - c.start <= maxChapterBytes) { out += c; continue }
            val cuts = soft.filter { it > c.start && it < c.end }
            var s = c.start
            var part = 1
            for (cut in cuts) {
                if (cut - s >= maxChapterBytes / 2) { out += TxtChapter(if (part == 1) c.title else "${c.title}（$part）", s, cut); s = cut; part++ }
            }
            out += TxtChapter(if (part == 1) c.title else "${c.title}（$part）", s, c.end)
        }
        return out
    }

    /** 逐行读，超长行按 [maxLineChars] 切开（一行几十 MB 的文件也不会把内存撑爆） */
    private fun readLines(r: Reader, f: (String) -> Unit) {
        val sb = StringBuilder()
        val buf = CharArray(16 * 1024)
        while (true) {
            val n = r.read(buf)
            if (n < 0) break
            for (i in 0 until n) {
                val c = buf[i]
                if (c == '\n') { f(sb.toString()); sb.setLength(0) }
                else {
                    sb.append(c)
                    if (sb.length >= maxLineChars) { f(sb.toString()); sb.setLength(0) }
                }
            }
        }
        if (sb.isNotEmpty()) f(sb.toString())
    }

    private class CountingStream(private val o: OutputStream) : OutputStream() {
        var count = 0L; private set
        override fun write(b: Int) { o.write(b); count++ }
        override fun write(b: ByteArray, off: Int, len: Int) { o.write(b, off, len); count += len }
        override fun flush() = o.flush()
        override fun close() = o.close()
    }

    companion object {
        /** 读一章（UTF-8 字节范围） */
        fun readRange(file: File, start: Long, end: Long): String {
            java.io.RandomAccessFile(file, "r").use { raf ->
                val len = (end - start).coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
                val b = ByteArray(len)
                raf.seek(start)
                raf.readFully(b)
                return String(b, Charsets.UTF_8)
            }
        }
    }
}
