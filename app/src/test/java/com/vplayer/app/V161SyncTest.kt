package com.vplayer.app

import android.app.Application
import com.vplayer.app.book.db.BookEntity
import com.vplayer.app.book.repo.BookModule
import com.vplayer.app.book.rss.RssEngine
import com.vplayer.app.book.rss.RssSort
import com.vplayer.app.book.source.SourceKinds
import com.vplayer.app.book.web.DebugLog
import com.vplayer.app.data.config.AppConfig
import com.vplayer.app.data.config.BookSubCfg
import com.vplayer.app.data.config.ConfigLoader
import com.vplayer.app.data.config.ConfigLoader.builtInSources
import com.vplayer.app.data.config.ConfigValidator
import com.vplayer.app.util.ErrorLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * v1.6.1 订阅镜像删除（书源 / 订阅源、保护规则、本机修改、书架上的书）+ 视频播放源配置同步删除 + 订阅源（RSS，阅读格式）导入 / 列表 / 翻页 / 正文 / 检测 / 调试。
 * 只用本地 MockWebServer 和自己写的占位数据。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class V161SyncTest {
    private lateinit var m: BookModule
    private lateinit var server: MockWebServer
    private lateinit var base: String
    @Volatile private var subBody: String = "[]"
    @Volatile private var subCode = 200

    private fun book(id: String) = """{"bookSourceUrl":"$base/b/$id","bookSourceName":"书源$id","searchUrl":"$base/s?q={{key}}","ruleSearch":{"bookList":"li","name":"a@text"}}"""
    private fun rss(id: String) = """{"sourceUrl":"$base/r/$id","sourceName":"订阅$id","sourceGroup":"测试","ruleArticles":"li","ruleTitle":"a@text","ruleLink":"a@href","customField":"keep-me"}"""

    @Before fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val p = request.path ?: ""
                return when {
                    p.startsWith("/sub.json") -> MockResponse().setResponseCode(subCode).setBody(subBody)
                    p.startsWith("/feed/list") -> {
                        val page = Regex("page=(\\d+)").find(p)?.groupValues?.get(1)?.toInt() ?: 1
                        val next = if (page < 2) "<a class=\"next\" href=\"/feed/list?cat=a&page=${page + 1}\">下一页</a>" else ""
                        MockResponse().setBody("""<html><body><ul class="list">""" +
                            (1..3).joinToString("") { i -> val n = (page - 1) * 3 + i; """<li><a href="/feed/art/$n">文章$n</a><span class="t">2026-12-0$i</span><p>摘要$n</p><img src="/img/$n.png"></li>""" } +
                            "</ul>$next</body></html>")
                    }
                    p.startsWith("/feed/cat-b") -> MockResponse().setBody("""<ul class="list"><li><a href="/feed/art/b1">B 分类文章</a></li></ul>""")
                    p.startsWith("/feed/art/") -> MockResponse().setBody("""<html><div id="content"><p>第一段 ${p.substringAfterLast('/')}</p><img src="/img/x.png"><p>第二段</p></div><div class="ad">广告</div></html>""")
                    p.startsWith("/feed/rss.xml") -> MockResponse().setHeader("Content-Type", "application/rss+xml").setBody(
                        """<?xml version="1.0"?><rss version="2.0"><channel><title>t</title>
                        |<item><title>XML 一</title><link>$base/x/1</link><pubDate>Mon, 14 Dec 2026 10:00:00 GMT</pubDate><description>&lt;p&gt;描述一&lt;/p&gt;</description><enclosure url="$base/i.png" type="image/png"/></item>
                        |<item><title>XML 二</title><link>$base/x/2</link></item></channel></rss>""".trimMargin())
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        base = server.url("").toString().trimEnd('/')
        m = BookModule(RuntimeEnvironment.getApplication(), CoroutineScope(SupervisorJob() + Dispatchers.IO), dbName = null) { 3 to false }
        ErrorLog.resetForTest(null)
    }

    @After fun tearDown() { server.shutdown() }

    private suspend fun sub(name: String = "后台订阅") = m.db.sources().subs().first { it.name == name }

    @Test fun mirrorDeletesRemovedSourcesWithGuards() = runBlocking {
        // 手动导入的书源：永远不动
        m.sources.importText("[${book("manual")}]")
        m.sources.syncAdminSubs(listOf(BookSubCfg("后台订阅", "$base/sub.json", true, "mixed")))
        subBody = "[${book("1")},${book("2")},${book("3")},${rss("1")},${rss("2")}]"
        var s = m.sources.updateSub(sub())
        assertEquals("", s.error); assertEquals(5, s.count)
        assertEquals(4, m.sources.all().size)
        assertEquals(2, m.rss.list.value.size)
        assertEquals("混合数组自动分成书源和订阅源", setOf("后台订阅"), m.rss.list.value.map { it.sub }.toSet())

        // 本机改过书源 1；书架上有一本来自书源 2 的书
        val e1 = m.sources.entity("$base/b/1")!!
        m.sources.saveJson(e1.url, e1.json.replace("书源1", "我改过的1"))
        m.db.books().upsert(BookEntity(id = "bk1", kind = "online", title = "书架上的书", sourceUrl = "$base/b/2", sourceName = "书源2"))

        // 保护：失败 / 不是 JSON / 上次有内容这次空数组 → 什么都不删，记错误日志
        subCode = 500
        assertTrue(m.sources.updateSub(sub()).error.isNotBlank())
        subCode = 200; subBody = "<html>维护中</html>"
        assertEquals("不是书源 JSON", m.sources.updateSub(sub()).error)
        subBody = "[]"
        assertTrue(m.sources.updateSub(sub()).error.contains("空列表"))
        assertEquals(4, m.sources.all().size); assertEquals(2, m.rss.list.value.size)
        assertTrue(ErrorLog.entries().count { it.cat == ErrorLog.Cat.SUBSCRIPTION } >= 3)

        // 上游删掉书源 1（本机改过）、2 和订阅源 2：默认全部删掉；手动导入的还在；书架上的书还在
        subBody = "[${book("3")},${rss("1")}]"
        s = m.sources.updateSub(sub())
        assertEquals("", s.error)
        assertNull(m.sources.entity("$base/b/1")); assertNull(m.sources.entity("$base/b/2"))
        assertNotNull(m.sources.entity("$base/b/3")); assertNotNull(m.sources.entity("$base/b/manual"))
        assertEquals(listOf("$base/r/1"), m.rss.list.value.map { it.url })
        assertNotNull("书源删了，书架上的书保留", m.db.books().get("bk1"))

        // 打开「保留本地修改过的源」：改过的保留并标记
        m.prefs.update { it.copy(keepEditedSubSources = true) }
        val e3 = m.sources.entity("$base/b/3")!!
        m.sources.saveJson(e3.url, e3.json.replace("书源3", "改3"))
        subBody = "[${rss("1")}]"
        m.sources.updateSub(sub())
        assertTrue(m.sources.entity("$base/b/3")!!.removedUpstream)

        // 后台删掉整个订阅：它的书源和订阅源都删（改过的按设置保留），手动导入的不动
        m.prefs.update { it.copy(keepEditedSubSources = false) }
        m.sources.syncAdminSubs(emptyList())
        assertNull(m.sources.entity("$base/b/3"))
        assertTrue(m.rss.list.value.isEmpty())
        assertNotNull(m.sources.entity("$base/b/manual"))
    }

    @Test fun videoSourcesRemovedInAdminAreRemovedOnSync() {
        fun cfg(rev: Int, vararg keys: String) = """{"revision":$rev,"sources":[${keys.joinToString(",") { """{"key":"$it","name":"$it","api":"https://your-api.example/$it/api.php/provide/vod"}""" }}]}"""
        val curText = cfg(3, "a", "b")
        val cur = ConfigLoader.parse(curText)
        assertEquals(2, cur.builtInSources().size)
        val v = ConfigValidator.check(cfg(4, "a"), cur, curText)
        assertTrue(v is ConfigValidator.Verdict.Newer)
        assertEquals(listOf("a"), (v as ConfigValidator.Verdict.Newer).config.builtInSources().map { it.name })
        // 后台把源全删了（revision 变了）：也同步
        assertTrue(ConfigValidator.check(cfg(5), cur, curText) is ConfigValidator.Verdict.Newer)
        // 下载坏了 / 拿到网页 / 没有 revision 的空模板：不应用，源都不丢
        assertTrue(ConfigValidator.check("<html></html>", cur, curText) is ConfigValidator.Verdict.Invalid)
        assertTrue(ConfigValidator.check("""{"sources":[]}""", cur, curText) !is ConfigValidator.Verdict.Newer)
        assertTrue(ConfigValidator.check(cfg(4, "a").take(30), cur, curText) is ConfigValidator.Verdict.Invalid)
        @Suppress("UNUSED_VARIABLE") val unused: AppConfig = cur
    }

    @Test fun rssImportKeepsUnknownFieldsAndSplits() = runBlocking {
        val r = m.sources.importText(rss("solo"))
        assertEquals(1, r.rss); assertTrue(r.text.contains("订阅源 1 个"))
        assertTrue(m.rss.export().contains("keep-me"))
        val split = SourceKinds.split("[${book("x")},${rss("y")},{\"foo\":1}]")!!
        assertEquals(1, split.books.size); assertEquals(1, split.rss.size); assertEquals(1, split.unknown)
        assertTrue(SourceKinds.isRss(kotlinx.serialization.json.Json.parseToJsonElement("""{"sourceUrl":"https://your-api.example","singleUrl":true}""") as kotlinx.serialization.json.JsonObject))
        assertNull(SourceKinds.split("not json"))
        m.rss.setEnabled(listOf("$base/r/solo"), false)
        assertFalse(m.rss.list.value.single().enabled)
        assertTrue(m.rss.export().contains("\"enabled\":false"))
    }

    @Test fun rssEngineListsPagesAndContent() = runBlocking {
        m.sources.importText("""{"sourceUrl":"$base/feed","sourceName":"占位订阅","sortUrl":"甲::$base/feed/list?cat=a&page={{page}}\n乙::$base/feed/cat-b",
            "ruleArticles":"ul.list li","ruleTitle":"a@text","ruleLink":"a@href","rulePubDate":"span.t@text","ruleDescription":"p@text","ruleImage":"img@src",
            "ruleNextPage":"a.next@href","ruleContent":"#content@html","injectJs":"alert(1)","style":"body{}"}""")
        val e = m.rss.list.value.single()
        val log = DebugLog()
        val eng = RssEngine(e.source, log)
        val sorts = eng.sorts()
        assertEquals(listOf("甲", "乙"), sorts.map { it.name })
        val p1 = eng.articles(sorts[0], 1)
        assertEquals(listOf("文章1", "文章2", "文章3"), p1.articles.map { it.title })
        assertEquals("$base/feed/art/1", p1.articles[0].link)
        assertEquals("2026-12-01", p1.articles[0].pubDate); assertEquals("摘要1", p1.articles[0].description); assertEquals("$base/img/1.png", p1.articles[0].image)
        assertEquals("$base/feed/list?cat=a&page=2", p1.nextUrl)
        val p2 = eng.articles(sorts[0], 2, p1.nextUrl)
        assertEquals("文章4", p2.articles[0].title); assertNull(p2.nextUrl)
        assertEquals("B 分类文章", eng.articles(sorts[1]).articles.single().title)
        val html = eng.content(p1.articles[0])!!
        assertTrue(html.contains("第一段 1")); assertFalse(html.contains("广告"))
        assertTrue(log.asText().contains("不支持（忽略）：injectJs"))
        // 检测（列表 + 正文）
        assertEquals("ok", m.rss.check(e).first)
        assertEquals("ok", m.rss.list.value.single().checkStatus)
        assertTrue(ErrorLog.checks().any { it.kind == "check" && it.ok })
    }

    @Test fun rssDefaultXmlReverseSingleUrl() = runBlocking {
        m.sources.importText("""[{"sourceUrl":"$base/feed/rss.xml","sourceName":"标准 RSS"},
            {"sourceUrl":"$base/feed2","sourceName":"倒序","sortUrl":"$base/feed/list?page=2","ruleArticles":"-ul.list li","ruleTitle":"a@text","ruleLink":"a@href"},
            {"sourceUrl":"$base/feed/art/1","sourceName":"单页","singleUrl":true}]""")
        val list = m.rss.list.value
        assertEquals(3, list.size)
        val xml = RssEngine(list.first { it.name == "标准 RSS" }.source)
        val arts = xml.articles(xml.sorts().single()).articles
        assertEquals(listOf("XML 一", "XML 二"), arts.map { it.title })
        assertEquals("$base/i.png", arts[0].image); assertEquals("描述一", arts[0].description)
        assertNull("没有正文规则 → 用网页打开", xml.content(arts[0]))
        val rev = RssEngine(list.first { it.name == "倒序" }.source)
        assertEquals("文章6", rev.articles(rev.sorts().single()).articles.first().title)
        val single = RssEngine(list.first { it.name == "单页" }.source)
        assertNull(single.content(com.vplayer.app.book.rss.RssArticle("单页", "$base/feed/art/1")))
        assertEquals(RssSort("", "$base/feed/art/1"), single.sorts().single())
        // 检测：列表坏了
        server.shutdown()
        assertEquals("list", m.rss.check(list.first { it.name == "倒序" }, 2_000).first)
    }
}
