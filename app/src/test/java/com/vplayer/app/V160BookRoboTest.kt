package com.vplayer.app

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import com.vplayer.app.book.db.BookDownloadEntity
import com.vplayer.app.book.db.BookmarkEntity
import com.vplayer.app.book.local.EpubParser
import com.vplayer.app.book.local.EpubWriter
import com.vplayer.app.book.repo.BookModule
import com.vplayer.app.book.repo.CheckStatus
import com.vplayer.app.book.repo.ImageRef
import com.vplayer.app.book.repo.SourceChecker
import com.vplayer.app.book.rule.HtmlText
import com.vplayer.app.data.config.BookSubCfg
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.Charset
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * v1.6 书架 / 书源（Robolectric + 内存数据库 + 本地模拟站 [BookMockServer]）：
 * TXT 导入 + 全文搜索摘要 + 进度、EPUB3 / EPUB2、漫画包、
 * 导入书源 → 多源搜索 → 加入书架 → 目录 → 正文 → 缓存 5 章 → 导出 TXT / EPUB，订阅（ETag / 非 JSON / 10MB / 超时 / 本机修改 / 上游删除），源检测。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class V160BookRoboTest {
    private lateinit var m: BookModule
    private lateinit var mock: BookMockServer
    private val gbk = Charset.forName("GBK")
    private val ctx get() = RuntimeEnvironment.getApplication()

    @Before fun setUp() {
        mock = BookMockServer()
        m = BookModule(ctx, CoroutineScope(SupervisorJob() + Dispatchers.IO), dbName = null) { 3 to false }
    }

    @After fun tearDown() { mock.close(); m.db.close(); m.repo.root.deleteRecursively() }

    private fun png(w: Int = 40, h: Int = 60, color: Int = Color.rgb(232, 176, 75)): ByteArray {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        b.eraseColor(color)
        return ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    @Test fun txtImportFullTextSearchProgress() = runBlocking {
        val text = "作者：林间客\n第一章 出发\n　　山间的风吹过竹林。\n　　远处有一盏琥珀灯。\n第二章 夜行\n　　他走了很久。\n第三章 归来\n　　灯还亮着，琥珀灯照着回来的路。\n"
        val b = m.repo.importStream("《竹林夜话》.txt", ByteArrayInputStream(text.toByteArray(gbk)))
        assertEquals("竹林夜话", b.title)
        assertEquals("林间客", b.author)
        assertEquals("GB18030", b.charset)
        assertEquals(3, b.chapterCount)
        assertTrue(File(b.cover).exists())
        assertTrue(m.repo.get(b.id)!!.indexed)
        assertEquals("山间的风吹过竹林。\n远处有一盏琥珀灯。", m.repo.chapterText(b, 0))
        // 全文搜索：书名 / 作者 + 正文摘要
        val (byTitle, hits) = m.repo.searchShelf("琥珀灯")
        assertTrue(byTitle.isEmpty())
        assertEquals(listOf(0, 2), hits.map { it.chapter })
        val h = hits[1]
        assertEquals("第三章 归来", h.chapterTitle)
        assertEquals("琥珀灯", h.snippet.substring(h.matchStart, h.matchStart + h.matchLen))
        val ch2 = m.repo.chapterText(b, 2)
        assertEquals("琥珀灯", ch2.substring(h.pos, h.pos + 3))
        assertEquals(listOf(b.id), m.repo.searchShelf("林间客").first.map { it.id })
        assertTrue(m.repo.searchShelf("不存在的词").second.isEmpty())
        // 进度保存 / 恢复
        m.repo.saveProgress(b, 2, 5, "第三章 归来", 0.5f)
        val r = m.repo.get(b.id)!!
        assertEquals(2, r.durChapter); assertEquals(5, r.durPos); assertEquals("第三章 归来", r.durTitle)
        assertEquals((2 + 0.5f) / 3, r.progress, 0.001f)
        assertTrue(r.lastReadAt > 0)
        // 书签、重命名、删除
        m.repo.addBookmark(BookmarkEntity(bookId = b.id, chapter = 1, pos = 0, chapterTitle = "第二章 夜行", excerpt = "他走了很久"))
        m.repo.rename(b.id, "新名字")
        assertEquals("新名字", m.repo.get(b.id)!!.title)
        m.repo.delete(b.id)
        assertEquals(null, m.repo.get(b.id))
        assertFalse(m.repo.dir(b.id).exists())
        assertTrue(m.repo.searchShelf("琥珀灯").second.isEmpty())
    }

    @Test fun epub3AndEpub2() = runBlocking {
        // EPUB3（nav + NCX + 封面），用导出用的 EpubWriter 生成
        val out = ByteArrayOutputStream()
        EpubWriter.write(out, "合成之书", "测试作者", listOf("第一节 起" to "第一段\n第二段", "第二节 承" to "第三段"), png())
        val b = m.repo.importStream("x.epub", ByteArrayInputStream(out.toByteArray()))
        assertEquals("合成之书", b.title)
        assertEquals("测试作者", b.author)
        assertEquals(listOf("第一节 起", "第二节 承"), m.repo.chapters(b.id).map { it.title })
        assertTrue(b.cover.endsWith("cover.jpg"))
        assertEquals("第一段\n第二段", m.repo.chapterText(b, 0))
        assertEquals(1, m.repo.searchShelf("第三段").second.size)

        // EPUB2：只有 NCX、meta cover、插图（相对路径）、&nbsp; 实体
        val z = ByteArrayOutputStream()
        ZipOutputStream(z).use { zo ->
            fun put(n: String, s: String) { zo.putNextEntry(ZipEntry(n)); zo.write(s.toByteArray()); zo.closeEntry() }
            put("mimetype", "application/epub+zip")
            put("META-INF/container.xml", """<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""")
            put("OEBPS/content.opf", """<?xml version="1.0"?><package version="2.0" xmlns="http://www.idpf.org/2007/opf"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>旧格式</dc:title><dc:creator>甲</dc:creator><dc:description>&lt;p&gt;简介&lt;/p&gt;</dc:description><meta name="cover" content="img1"/></metadata>
              <manifest><item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/><item id="t1" href="Text/a.xhtml" media-type="application/xhtml+xml"/><item id="t2" href="Text/b.xhtml" media-type="application/xhtml+xml"/><item id="img1" href="Images/p.png" media-type="image/png"/></manifest>
              <spine toc="ncx"><itemref idref="t1"/><itemref idref="t2"/></spine></package>""")
            put("OEBPS/toc.ncx", """<?xml version="1.0"?><ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1"><navMap><navPoint id="a" playOrder="1"><navLabel><text>卷一 开端</text></navLabel><content src="Text/a.xhtml#top"/></navPoint><navPoint id="b" playOrder="2"><navLabel><text>卷二 插图</text></navLabel><content src="Text/b.xhtml"/></navPoint></navMap></ncx>""")
            put("OEBPS/Text/a.xhtml", """<html><body><p>甲&nbsp;乙</p></body></html>""")
            put("OEBPS/Text/b.xhtml", """<html><body><p>插图如下</p><img src="../Images/p.png"/></body></html>""")
            zo.putNextEntry(ZipEntry("OEBPS/Images/p.png")); zo.write(png(20, 20)); zo.closeEntry()
        }
        val b2 = m.repo.importStream("old.epub", ByteArrayInputStream(z.toByteArray()))
        assertEquals("旧格式", b2.title)
        assertEquals("简介", b2.intro)
        assertEquals(listOf("卷一 开端", "卷二 插图"), m.repo.chapters(b2.id).map { it.title })
        val t = m.repo.chapterText(b2, 1)
        assertEquals("插图如下\n<img src=\"epub:OEBPS/Images/p.png\">", t)
        val imgs = m.repo.chapterImages(b2, 1)
        assertEquals(1, imgs.size)
        val f = m.repo.imageFile(b2.id, imgs[0])
        assertNotNull(f); assertTrue(f!!.length() > 0)
        assertEquals("甲 乙", m.repo.chapterText(b2, 0).replace('\u00a0', ' '))
        // 损坏的 epub
        try { m.repo.importStream("bad.epub", ByteArrayInputStream("not a zip".toByteArray())); throw AssertionError() } catch (e: IllegalArgumentException) { }
    }

    @Test fun comicZipImport() = runBlocking {
        val z = ByteArrayOutputStream()
        ZipOutputStream(z).use { zo ->
            for ((ch, n) in listOf("第10话" to 2, "第2话" to 3, "第1话" to 1)) for (i in 1..n) {
                zo.putNextEntry(ZipEntry("合成漫画/$ch/${if (i == 1) "10" else i.toString()}.png")); zo.write(png(30, 40 + i)); zo.closeEntry()
            }
            zo.putNextEntry(ZipEntry("__MACOSX/合成漫画/._x.png")); zo.write(byteArrayOf(1)); zo.closeEntry()
        }
        val b = m.repo.importStream("合成漫画.cbz", ByteArrayInputStream(z.toByteArray()))
        assertTrue(b.comic)
        assertEquals(listOf("第1话", "第2话", "第10话"), m.repo.chapters(b.id).map { it.title })
        val imgs = m.repo.chapterImages(b, 1)
        assertEquals(listOf("zip:合成漫画/第2话/2.png", "zip:合成漫画/第2话/3.png", "zip:合成漫画/第2话/10.png"), imgs.map { it.src })
        val f = m.repo.imageFile(b.id, imgs[0])!!
        val bmp = com.vplayer.app.book.repo.CoverMaker.decodeSampled(f, 15)!!
        assertTrue(bmp.width in 15..30)
        assertTrue(File(b.cover).exists())
    }

    @Test fun onlineEndToEndSearchShelfDownloadExport() = runBlocking {
        val r = m.sources.importText("[" + V160RuleTest.gbkSource(mock.base) + "," + V160RuleTest.jsonSource(mock.base) + "]")
        assertEquals(2, r.added)
        // 原样保留不认识的字段
        assertTrue(m.sources.export(null).contains("someUnknownField"))
        val states = m.search.search("山", comic = false).toList()
        val last = states.last()
        assertFalse(last.running)
        assertEquals(2, last.total)
        val hit = last.results.first { it.name == "青竹山记" }
        assertEquals("两个书源的同名同作者合并成一本", 2, hit.hits.size)
        val gbkHit = hit.hits.first { it.sourceUrl == mock.base }
        assertTrue(states.size >= 3) // 开始 + 每个书源一次 + 结束
        // 隐藏分组：「小说🌙」隐藏后只剩 JSON 站
        m.prefs.update { it.copy(hiddenGroups = setOf("小说\uD83C\uDF19")) }
        assertEquals(1, m.search.search("山", comic = false).last().total)
        m.prefs.update { it.copy(hiddenGroups = emptySet()) }

        val b = m.repo.addOnline(gbkHit)
        assertEquals(10, b.chapterCount)
        assertEquals("林间客", b.author)
        assertTrue(File(b.cover).exists())
        assertEquals(b.id, m.repo.addOnline(gbkHit).id) // 不重复加入
        val c0 = m.repo.chapterText(b, 0)
        assertTrue(c0, c0.contains("第1章的第3页"))
        assertFalse(c0.contains("请记住"))
        assertTrue(m.repo.isCached(b.id, 0))
        // 预取后面 2 章
        val t0 = System.currentTimeMillis()
        while (!(m.repo.isCached(b.id, 1) && m.repo.isCached(b.id, 2)) && System.currentTimeMillis() - t0 < 5000) Thread.sleep(50)
        assertTrue(m.repo.isCached(b.id, 2))

        // 缓存第 1–5 章（下载器就是 WorkManager 任务里用的那个）
        m.db.downloads().upsert(BookDownloadEntity(b.id, b.title, 0, 4))
        val (done, failed) = m.downloader.run(b.id)
        assertEquals(5, done); assertEquals(0, failed)
        assertEquals(BookDownloadEntity.STATUS_DONE, m.db.downloads().get(b.id)!!.status)
        // 导出 TXT：5 个章节标题都在
        val txt = ByteArrayOutputStream().also { m.repo.export(m.repo.get(b.id)!!, it, false) }.toString("UTF-8")
        for (i in 1..5) assertTrue(txt.contains("第${i}章 标题$i"))
        assertTrue(txt.contains("（这一章还没有缓存）"))
        // 导出 EPUB 再解析回来
        val ep = File(ctx.cacheDir, "e.epub")
        ep.outputStream().use { m.repo.export(m.repo.get(b.id)!!, it, true) }
        val parsed = EpubParser.parse(ep)
        assertEquals(10, parsed.chapters.size)
        assertTrue(ZipFile(ep).use { EpubParser.chapterText(it, parsed.chapters[0].href) }.contains("第1章的第1页"))
        // 检查更新（目录没变 → 0）
        assertEquals(0, m.repo.refreshToc(m.repo.get(b.id)!!))
    }

    @Test fun imageChapterSwitchesToComic() = runBlocking {
        m.sources.importText(V160RuleTest.gallerySource(mock.base).replace("\"bookSourceType\": 0,", "\"bookSourceType\": 0, \"searchUrl\": \"/x\","))
        val src = m.sources.entity("${mock.base}/gallery")!!
        val sb = com.vplayer.app.book.web.SearchBook("图集", "", "${mock.base}/gallery/1.html", sourceUrl = src.url, sourceName = src.name)
        val b = m.repo.addOnline(sb, com.vplayer.app.book.web.BookInfo("图集", "", "", "", "", "", "${mock.base}/gallery/1.html", sb.bookUrl),
            listOf(com.vplayer.app.book.web.TocChapter("第1话", "${mock.base}/gallery/1.html")))
        val imgs = m.repo.chapterImages(b, 0)
        assertEquals(3, imgs.size)
        assertEquals("${mock.base}/", imgs[0].headers["Referer"])
        assertTrue(m.repo.get(b.id)!!.comic)
        val f = m.repo.imageFile(b.id, imgs[0])
        assertNotNull(f)
        assertEquals("${mock.base}/", mock.lastHeaders["referer"])
        assertTrue(HtmlText.isMostlyImages(m.repo.chapterText(b, 0)))
        @Suppress("UNUSED_VARIABLE") val unused = ImageRef("x")
    }

    @Test fun subscriptions() = runBlocking {
        m.sources.syncAdminSubs(listOf(BookSubCfg("后台订阅", "${mock.base}/subs/sources.json", true, "novel"), BookSubCfg("坏地址", "ftp://x", true)))
        var sub = m.db.sources().subs().single()
        assertTrue(sub.fromAdmin)
        assertEquals("novel", sub.kind)
        sub = m.sources.updateSub(sub)
        assertEquals("", sub.error); assertEquals(2, sub.count); assertEquals("\"v1\"", sub.etag)
        assertEquals(listOf("订阅A", "订阅B"), m.sources.all().map { it.name }.sorted())
        assertTrue(m.sources.all().all { it.sub == "后台订阅" })
        // customOrder / weight / respondTime / lastUpdateTime / eventListener / customButton 原样保存
        assertTrue(m.sources.entity("${mock.base}/subA")!!.json.contains("customButton"))
        // 本机修改 subA
        val a = m.sources.entity("${mock.base}/subA")!!
        m.sources.saveJson(a.url, a.json.replace("订阅A", "我改过的A"))
        assertTrue(m.sources.entity(a.url)!!.userEdited)
        // 没变：304
        val hitsBefore = mock.hits["/subs/sources.json"]!!.get()
        sub = m.sources.updateSub(sub)
        assertEquals("", sub.error)
        assertEquals(hitsBefore + 1, mock.hits["/subs/sources.json"]!!.get())
        assertEquals("我改过的A", m.sources.entity(a.url)!!.name)
        // 上游变了：A 保留本机修改，B 被删掉（v1.6.1 起镜像删除，以前只标记），C 新增
        mock.subsVersion = 2
        sub = m.sources.updateSub(sub)
        assertEquals(2, sub.count)
        assertEquals("我改过的A", m.sources.entity(a.url)!!.name)
        assertEquals(null, m.sources.entity("${mock.base}/subB"))
        assertEquals("订阅C", m.sources.entity("${mock.base}/subC")!!.name)
        // 网页、10MB、超时
        m.sources.addLocalSub("网页", "${mock.base}/subs/page.html")
        assertEquals("不是书源 JSON", m.sources.updateSub(m.db.sources().subs().first { it.name == "网页" }).error)
        m.sources.addLocalSub("太大", "${mock.base}/subs/big.json")
        assertEquals("超过 10MB", m.sources.updateSub(m.db.sources().subs().first { it.name == "太大" }).error)
        m.sources.subClient = { OkHttpClient.Builder().callTimeout(300, TimeUnit.MILLISECONDS).build() }
        mock.slowMs = 1500
        m.sources.addLocalSub("慢", "${mock.base}/slow/s.json")
        assertTrue(m.sources.updateSub(m.db.sources().subs().first { it.name == "慢" }).error.isNotBlank())
        mock.slowMs = 0
        try { m.sources.addLocalSub("x", "ftp://a"); throw AssertionError() } catch (e: IllegalArgumentException) { }
        // 后台把订阅删了：订阅和它的书源都删掉（v1.6.1 起；以前书源保留）
        m.sources.syncAdminSubs(emptyList())
        assertTrue(m.db.sources().subs().none { it.fromAdmin })
        assertEquals(null, m.sources.entity("${mock.base}/subC"))
    }

    @Test fun sourceCheck() = runBlocking {
        m.sources.importText(V160RuleTest.gbkSource(mock.base))
        m.sources.importText("""[
          {"bookSourceUrl":"${mock.base}/none","bookSourceName":"搜不到","searchUrl":"${mock.base}/gbk/search.php?q={{key}},{\"charset\":\"gbk\"}","ruleSearch":{"bookList":"ul.nothing li","name":"a@text"}},
          {"bookSourceUrl":"${mock.base}/badtoc","bookSourceName":"目录坏","searchUrl":"${mock.base}/gbk/search.php?q={{key}},{\"charset\":\"gbk\"}",
            "ruleSearch":{"bookList":"#list dl","name":"dd h3 a@text","bookUrl":"dd h3 a@href"},"ruleBookInfo":{"tocUrl":"a.read@href"},"ruleToc":{"chapterList":"ul.wrong li"}},
          {"bookSourceUrl":"${mock.base}/slowsrc","bookSourceName":"慢","searchUrl":"${mock.base}/slow?q={{key}}","ruleSearch":{"bookList":"dl"}}
        ]""")
        mock.slowMs = 2000
        val checker = SourceChecker(m.sources, stepTimeoutMs = 800)
        val all = m.sources.all()
        val res = checker.check(all, "山").toList().filter { it.status.rank >= 0 }.associateBy { it.name }
        mock.slowMs = 0
        assertEquals(CheckStatus.OK, res.values.first { it.url == mock.base }.status)
        assertEquals(CheckStatus.SEARCH, res["搜不到"]!!.status)
        assertEquals(CheckStatus.TOC, res["目录坏"]!!.status)
        assertEquals(CheckStatus.TIMEOUT, res["慢"]!!.status)
        // 结果写回书源：状态 + respondTime
        val ok = m.sources.entity(mock.base)!!
        assertEquals("ok", ok.checkStatus)
        assertTrue(ok.respondTime > 0)
        assertTrue(ok.json.contains("\"respondTime\":${ok.respondTime}"))
        // 失败的一键停用 / 加「失效」分组
        val failed = res.values.filter { it.status != CheckStatus.OK }.map { it.url }
        m.sources.setEnabled(failed, false)
        m.sources.tagGroup(failed, "失效")
        assertTrue(m.sources.all().filter { it.url in failed }.all { !it.enabled && it.groups.contains("失效") })
        // 调试日志里有每一步
        assertTrue(res.values.first { it.url == mock.base }.log!!.asText().contains("正文"))
    }
}
