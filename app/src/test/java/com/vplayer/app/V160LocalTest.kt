package com.vplayer.app

import com.vplayer.app.book.local.BookAdFilter
import com.vplayer.app.book.local.ChapterRegex
import com.vplayer.app.book.local.ComicZip
import com.vplayer.app.book.local.NaturalOrder
import com.vplayer.app.book.local.TextDecode
import com.vplayer.app.book.local.TxtImporter
import com.vplayer.app.book.repo.FtsIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.charset.Charset
import java.util.concurrent.TimeUnit

/**
 * v1.6 本地书（纯 JVM）：编码识别、分章与回退、去广告、30MB 流式导入（子进程限制 48MB 堆）、漫画包分章与自然排序、全文索引分词。
 * 全部用代码现生成的合成文本，不含任何真实书籍内容。
 */
class V160LocalTest {
    private val gbk = Charset.forName("GBK")
    private val sample = "第一章 出发\n　　山间的风吹过竹林，少年抬头看着远处的灯火。他想起了出发那天的清晨，雾气还没有散开。\n" +
        "第二章 归途\n　　回来的路上，他在溪边停了很久，看水里的月亮一点点碎开又合上。\n"

    @Test fun encodingDetection() {
        assertEquals(Charsets.UTF_8, TextDecode.detect(sample.toByteArray(Charsets.UTF_8)).charset)
        assertEquals("GB18030", TextDecode.detect(sample.toByteArray(gbk)).charset.name())
        assertEquals("GB18030", TextDecode.detect(sample.repeat(20).toByteArray(gbk)).charset.name())
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + sample.toByteArray(Charsets.UTF_8)
        TextDecode.detect(bom).let { assertEquals(Charsets.UTF_8, it.charset); assertEquals(3, it.bomBytes) }
        val le = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + sample.toByteArray(Charsets.UTF_16LE)
        TextDecode.detect(le).let { assertEquals(Charsets.UTF_16LE, it.charset); assertEquals(2, it.bomBytes) }
        // 无 BOM 的 UTF-16（中文为主）
        assertEquals(Charsets.UTF_16LE, TextDecode.detect(sample.repeat(10).toByteArray(Charsets.UTF_16LE)).charset)
        // 繁体 Big5
        val trad = "第一章 歸來\n這是他們說過的話，學校門口的燈還亮著。時間過得很快，國家與個人的故事都在這裡。\n".repeat(20)
        assertEquals("Big5", TextDecode.detect(trad.toByteArray(Charset.forName("Big5"))).charset.name())
        // 样本截断在多字节字符中间也算 UTF-8
        val cut = sample.toByteArray(Charsets.UTF_8).let { it.copyOf(it.size - 2) }
        assertTrue(TextDecode.validUtf8(cut))
    }

    @Test fun chapterSplitAndFallback() {
        assertTrue(ChapterRegex.isHeading("第十二章 风雪"))
        assertTrue(ChapterRegex.isHeading("　　第3回 再会"))
        assertTrue(ChapterRegex.isHeading("楔子"))
        assertTrue(ChapterRegex.isHeading("Chapter 7 The Road"))
        assertFalse(ChapterRegex.isHeading("他说第一章写得很好，然后合上了书，转身离开了房间，留下一屋子的沉默和窗外的雨声。"))
        val dir = createTempDir("v160txt")
        try {
            val head = "书名：竹林\n作者：林间客\n这是一段放在第一章之前的序言文字，长度超过五十个字，用来测试开篇是否单独成为一章，内容是合成的占位文字。\n"
            val r = TxtImporter().import(ByteArrayInputStream((head + sample.repeat(1)).toByteArray(gbk)), File(dir, "c.txt"))
            assertTrue(r.usedHeadings)
            assertEquals(listOf("开篇", "第一章 出发", "第二章 归途"), r.chapters.map { it.title })
            val c1 = TxtImporter.readRange(File(dir, "c.txt"), r.chapters[1].start, r.chapters[1].end)
            assertTrue(c1.startsWith("山间的风"))   // 段首全角空格去掉、标题行不在正文里
            // 没有标题：按约 5000 字切
            val plain = ("没有章节标题的一段文字，用来测试按长度切分。".repeat(20) + "\n").repeat(60)
            val r2 = TxtImporter().import(ByteArrayInputStream(plain.toByteArray(Charsets.UTF_8)), File(dir, "p.txt"))
            assertFalse(r2.usedHeadings)
            assertTrue(r2.chapters.size >= 4)
            assertEquals("第 1 部分", r2.chapters.first().title)
            assertEquals(File(dir, "p.txt").length(), r2.chapters.last().end)
            // 只有一个标题也算没有分章
            val r3 = TxtImporter().import(ByteArrayInputStream(("第一章 唯一\n" + plain).toByteArray(Charsets.UTF_8)), File(dir, "q.txt"))
            assertFalse(r3.usedHeadings)
            // 一章超长 → 在行边界切开
            val big = "第一章 长\n" + ("很长的一章。".repeat(100) + "\n").repeat(800) + "第二章 短\n短。\n"
            val r4 = TxtImporter(maxChapterBytes = 64 * 1024).import(ByteArrayInputStream(big.toByteArray(Charsets.UTF_8)), File(dir, "b.txt"))
            assertTrue(r4.chapters.size > 3)
            assertTrue(r4.chapters.all { it.end - it.start <= 64 * 1024 + 2000 })
            assertEquals("第一章 长（2）", r4.chapters[1].title)
        } finally { dir.deleteRecursively() }
    }

    @Test fun adFilter() {
        val f = BookAdFilter(true, listOf("屏蔽词"))
        assertNull(f.line("请记住本站域名 www.abc-novel.com"))
        assertNull(f.line("最新章节请访问 http://example.org/x"))
        // 和参考实现一样：删掉广告后去掉两端的标点
        assertEquals("他推开门走了出去", f.line("他推开门走了出去。https://ad.example.com/abc"))
        assertNull(f.line("这一行带屏蔽词所以整行去掉"))
        assertNull(f.line("求月票"))
        assertNull(f.line("------------"))
        assertEquals("正常的一段话，没有广告。", f.line("正常的一段话，没有广告。"))
        assertEquals("<img src=\"http://x/1.png\">", f.line("<img src=\"http://x/1.png\">"))
        assertEquals("请记住本站", BookAdFilter(false).line("请记住本站"))
        assertEquals("a\nc", BookAdFilter(true, listOf("b")).apply("a\nb\nc"))
    }

    /**
     * 约 30MB 的 GBK 文本在另一个只有 48MB 堆的 JVM 里导入：整本读进内存需要 > 90MB（字节 + UTF-16 字符），所以能导入成功就说明是流式的。
     */
    @Test fun largeFileStreamingImport() {
        val dir = createTempDir("v160big")
        try {
            val src = File(dir, "big.txt")
            src.outputStream().buffered(1 shl 16).use { o ->
                val para = "　　山间的风吹过竹林，少年抬头看着远处的灯火，他想起了出发那天的清晨，雾气还没有散开，溪水在石头间流过。\n".toByteArray(gbk)
                var ch = 0
                var written = 0L
                while (written < 30L * 1024 * 1024) {
                    if (written / (200 * 1024) >= ch) { ch++; val h = "第${ch}章 合成章节$ch\n".toByteArray(gbk); o.write(h); written += h.size }
                    o.write(para); written += para.size
                }
            }
            assertTrue(src.length() >= 30L * 1024 * 1024)
            val java = File(System.getProperty("java.home"), "bin/java").path
            val out = File(dir, "content.txt")
            // 子进程只需要 TxtImporter、这个测试类和 Kotlin 标准库
            val cp = listOf(TxtImporter::class.java, TxtImportMain::class.java, Unit::class.java)
                .map { File(it.protectionDomain.codeSource.location.toURI()).path }.distinct().joinToString(File.pathSeparator)
            val p = ProcessBuilder(java, "-Xmx48m", "-cp", cp, "com.vplayer.app.TxtImportMain", src.path, out.path)
                .redirectErrorStream(true).start()
            val log = p.inputStream.bufferedReader().readText()
            assertTrue("超时", p.waitFor(180, TimeUnit.SECONDS))
            assertEquals(log, 0, p.exitValue())
            val (charset, chapters) = log.trim().lines().last().split(' ')
            assertEquals("GB18030", charset)
            assertTrue(log, chapters.toInt() > 140)
            assertTrue(out.length() > 40L * 1024 * 1024)  // UTF-8 比 GBK 大
            val text = TxtImporter.readRange(out, 0, 200)
            assertTrue(text, text.contains("第1章 合成章节1"))
        } finally { dir.deleteRecursively() }
    }

    @Test fun comicGroupingAndNaturalSort() {
        assertTrue(NaturalOrder.compare("第2话", "第10话") < 0)
        assertTrue(NaturalOrder.compare("img9.jpg", "img10.jpg") < 0)
        assertTrue(NaturalOrder.compare("a", "B") < 0)
        assertEquals(listOf("1.jpg", "2.jpg", "10.jpg"), listOf("10.jpg", "2.jpg", "1.jpg").sortedWith(NaturalOrder))
        // 下载器格式：书名/章节/图片
        val chs = ComicZip.chapters(listOf("书名/第10话/002.jpg", "书名/第2话/010.png", "书名/第2话/2.png", "书名/第10话/001.jpg", "书名/第1话/1.webp"))
        assertEquals(listOf("第1话", "第2话", "第10话"), chs.map { it.title })
        assertEquals(listOf("书名/第2话/2.png", "书名/第2话/010.png"), chs[1].images)
        // 平铺：一章，按自然顺序
        val flat = ComicZip.chapters(listOf("p10.jpg", "p2.jpg", "p1.jpg"))
        assertEquals(1, flat.size)
        assertEquals("全部", flat[0].title)
        assertEquals(listOf("p1.jpg", "p2.jpg", "p10.jpg"), flat[0].images)
        // 一个文件夹
        assertEquals("卷一", ComicZip.chapters(listOf("卷一/3.jpg", "卷一/1.jpg")).single().title)
        // 忽略 __MACOSX、隐藏文件、非图片
        val zipNames = listOf("__MACOSX/a/1.jpg", "a/.DS_Store", "a/readme.txt", "a/1.jpg")
        assertEquals(listOf("a/1.jpg"), zipNames.filter { n -> ComicZip.isImage(n) && !n.startsWith("__MACOSX/") && n.split('/').none { it.startsWith(".") } })
    }

    @Test fun ftsTokens() {
        assertEquals("山 间 的 风 hello world 2", FtsIndex.tokens("山间的风 Hello, World 2"))
        assertEquals("\"竹 林\"", FtsIndex.phrase("竹林"))
        assertNull(FtsIndex.phrase("  ，。 "))
    }
}

/** largeFileStreamingImport 的子进程入口：只用 TxtImporter（不依赖 Android） */
object TxtImportMain {
    @JvmStatic fun main(args: Array<String>) {
        val r = File(args[0]).inputStream().use { TxtImporter().import(it, File(args[1])) }
        val rt = Runtime.getRuntime()
        System.err.println("max heap ${rt.maxMemory() / 1024 / 1024}MB")
        println("${r.charset.name()} ${r.chapters.size}")
    }
}
