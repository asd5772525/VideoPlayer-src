package com.vplayer.app

import com.vplayer.app.book.rule.AnalyzeRule
import com.vplayer.app.book.rule.AnalyzeUrl
import com.vplayer.app.book.rule.HtmlText
import com.vplayer.app.book.rule.JsEngine
import com.vplayer.app.book.rule.JsError
import com.vplayer.app.book.rule.JsonPath
import com.vplayer.app.book.rule.RuleContext
import com.vplayer.app.book.source.BookSource
import com.vplayer.app.book.source.ExploreParser
import com.vplayer.app.book.web.DebugLog
import com.vplayer.app.book.web.TocChapter
import com.vplayer.app.book.web.WebBook
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.BeforeClass
import org.junit.Test

/**
 * v1.6 书源规则引擎（「阅读」Legado 子集）：每种写法一组断言 + 对本地模拟站（[BookMockServer]，127.0.0.1，占位内容）的端到端。
 * 不访问任何真实网站。
 */
class V160RuleTest {
    companion object {
        lateinit var mock: BookMockServer
        @JvmStatic @BeforeClass fun up() { mock = BookMockServer() }
        @JvmStatic @AfterClass fun down() { mock.close() }

        /** 合成书源：GBK 站（dl/dd 书单、book_info、JS 分页目录、_N 分页正文） */
        fun gbkSource(base: String) = """{
          "bookSourceUrl": "$base", "bookSourceName": "测试 GBK 站 \uD83D\uDCDA", "bookSourceGroup": "测试,小说\uD83C\uDF19",
          "bookSourceType": 0, "enabled": true, "customOrder": 7, "weight": 3, "respondTime": 1234, "lastUpdateTime": 1700000000000,
          "eventListener": false, "customButton": false, "someUnknownField": {"keep": [1, 2, 3]},
          "header": "{\"X-Test\":\"hello\",\"User-Agent\":\"GHReaderTest/1.0\"}",
          "bookUrlPattern": "/book/\\d+\\.html$",
          "searchUrl": "/gbk/search.php?q={{key}},{\"charset\":\"gbk\"}",
          "ruleSearch": {"bookList": "#list dl", "name": "dd h3 a@text", "author": "dd.author@text##作者：",
            "kind": "dd:nth-of-type(3)@text", "intro": "dd:nth-of-type(4)@text##^简介：", "lastChapter": "dd:nth-of-type(5) a@text",
            "coverUrl": "dt img@src", "bookUrl": "dd h3 a@href"},
          "ruleBookInfo": {"name": ".book_info h1@text", "author": ".book_info .options li:nth-of-type(1) a@text",
            "kind": ".book_info .options li:nth-of-type(2) a@text", "intro": ".intro@html", "coverUrl": ".cover img@src",
            "lastChapter": ".last a@text", "tocUrl": "a.read@href"},
          "ruleToc": {"chapterList": "ul#chapters > li", "chapterName": "a@text", "chapterUrl": "a@href",
            "nextTocUrl": "<js>\nvar p = parseInt(java.getString('.page@data-page'));\nvar t = parseInt(java.getString('.page@data-total'));\np < t ? baseUrl.replace(/index(_\\d+)?\\.html/, 'index_' + (p + 1) + '.html') : ''\n</js>"},
          "ruleContent": {"content": "article@html", "nextContentUrl": "a#next@href", "replaceRegex": "##请记住.*域名.*"}
        }"""

        /** 合成书源：JSON 接口（POST 搜索、{{$.id}} 模板、JS 拼章节地址、发现） */
        fun jsonSource(base: String) = """{
          "bookSourceUrl": "$base/api", "bookSourceName": "测试 JSON 站", "bookSourceGroup": "测试",
          "searchUrl": "$base/api/search,{\"method\":\"POST\",\"body\":\"kw={{key}}&page={{page}}\"}",
          "exploreUrl": "[{\"title\":\"热门\",\"url\":\"/api/explore?cat=hot&page={{page}}\",\"style\":{\"layout_flexGrow\":1}},{\"title\":\"完结\",\"url\":\"/api/explore?cat=end&page={{page}}\"}]",
          "ruleSearch": {"bookList": "$.data.list[*]", "name": "$.title", "author": "$.author.name", "coverUrl": "$.cover",
            "kind": "$.tags", "lastChapter": "$.latest", "bookUrl": "/api/book?id={{$.id}}"},
          "ruleBookInfo": {"name": "$.data.title", "author": "@json:$.data.author", "intro": "$.data.desc"},
          "ruleToc": {"chapterList": "$.data.chapters", "chapterName": "$.t",
            "chapterUrl": "<js>baseUrl.replace('/api/book', '/api/chapter') + '&cid=' + java.getString('$.cid')</js>"},
          "ruleContent": {"content": "$.data.content"}
        }"""

        /** 合成书源：图集（正文 JS 从 page_url 拼 <img>） */
        fun gallerySource(base: String) = """{
          "bookSourceUrl": "$base/gallery", "bookSourceName": "测试图集", "bookSourceType": 0,
          "header": "{\"Referer\":\"$base/\"}",
          "ruleContent": {"content": "<js>\nvar m = result.match(/page_url\\s*=\\s*(\\[[^\\]]*\\])/);\nvar arr = JSON.parse(m[1]);\nvar out = '';\nfor (var i = 0; i < arr.length; i++) { out += '<img src=\"' + arr[i] + '\">'; }\nresult = out;\n</js>"}
        }"""
    }

    private val html = """<html><body>
      <div id="main" class="box list"><ul>
        <li class="item"><a href="/b/1">一</a><span>甲</span></li>
        <li class="item"><a href="/b/2">二</a><span>乙</span></li>
        <li class="item"><a href="/b/3">三</a><span>丙</span></li>
      </ul>
      <p class="info">作者：张三<b>粗体</b>尾</p>
      <a class="nav" href="/p/2">下一页</a></div>
      <div class="intro">第一行<br>第二行<img src="/i/1.jpg"></div>
    </body></html>"""

    private fun rule(content: Any?, base: String = "http://h.test/dir/page.html") = AnalyzeRule(content, base, RuleContext())

    @Test fun jsoupDefaultSyntax() {
        val r = rule(html)
        assertEquals("/b/1", r.getString("class.item.0@tag.a@href"))
        assertEquals("三", r.getString("class.item.-1@tag.a@text"))
        assertEquals(listOf("二", "三"), r.getStringList("class.item!0@tag.a@text"))
        assertEquals(listOf("一", "三"), r.getStringList("class.item[0,2]@tag.a@text"))
        assertEquals(listOf("一", "二"), r.getStringList("class.item[0:1]@tag.a@text"))
        assertEquals(listOf("二", "三"), r.getStringList("class.item[!0]@tag.a@text"))
        assertEquals("http://h.test/b/2", r.getString("tag.li.1@tag.a@href", isUrl = true))
        assertEquals("/p/2", r.getString("text.下一页@href"))
        assertEquals(3, r.getElements("id.main@tag.ul@children").size)
        assertEquals("作者：张三尾", r.getString("class.info@ownText"))
        assertEquals("作者：张三 粗体 尾".replace(" ", ""), r.getString("class.info@text").replace(" ", ""))
        assertTrue(r.getString("class.intro@html").contains("<br>"))
        assertEquals("第一行\n第二行", r.getString("class.intro@textNodes"))
        // 完整的 CSS 选择器（空格、>、伪类）+ 末段取值
        assertEquals("乙", r.getString("#main ul > li:nth-of-type(2) span@text"))
        assertEquals("/b/3", r.getString(".box.list li:last-child a@href"))
        // 单独的 @text / @href 对当前元素取值
        val li = r.getElements("li.item")[1]
        assertEquals("/b/2", r.child(r.getElements("li.item a")[1]).getString("@href"))
        assertEquals("二乙", r.child(li).getString("@text").replace(" ", ""))
        assertEquals("/b/2", r.child(r.getElements("li.item a")[1]).getString("href"))
    }

    @Test fun cssXpathJsonSyntax() {
        val r = rule(html)
        assertEquals(listOf("甲", "乙", "丙"), r.getStringList("@css:li.item > span@text"))
        assertEquals("/b/2", r.getString("@css:li.item:nth-child(2) a@href"))
        assertEquals(listOf("/b/1", "/b/2", "/b/3"), r.getStringList("//li[@class='item']/a/@href"))
        assertEquals("二", r.getString("@XPath://li[2]/a/text()"))
        assertEquals("三", r.getString("//li[last()]/a/text()"))
        assertEquals("/p/2", r.getString("//a[contains(@class,'nav')]/@href"))
        assertEquals(listOf("二", "三"), r.getStringList("//ul/li[position()>1]/a/text()"))

        val j = rule("""{"data":{"list":[{"name":"A","n":1,"tag":"x"},{"name":"B","n":2,"tag":"y"},{"name":"C","n":3,"tag":"x"}],"title":"T"}}""")
        assertEquals(listOf("A", "B", "C"), j.getStringList("$.data.list[*].name"))
        assertEquals(listOf("A", "B", "C"), j.getStringList("$..name"))
        assertEquals("C", j.getString("$.data.list[-1].name"))
        assertEquals(listOf("A", "C"), j.getStringList("$.data.list[?(@.tag == 'x')].name"))
        assertEquals(listOf("B", "C"), j.getStringList("$.data.list[1:].name"))
        assertEquals("T", j.getString("@json:$.data.title"))
        assertEquals("T-A", j.getString("{$.data.title}-{$.data.list[0].name}"))
        assertEquals(3, j.getElements("$.data.list").size)
        // JSON 内容上不带前缀的规则按 JSONPath
        assertEquals("T", j.getString("data.title"))
    }

    @Test fun regexCombinatorsTemplates() {
        val r = rule(html)
        assertEquals("张三尾", r.getString("class.info@ownText##作者："))
        assertEquals("线上阅读", r.getString("class.info@text##^[\\s\\S]*$##线上阅读"))
        assertEquals("https://host/p/2", r.getString("class.nav@href##^/##https://host/"))
        assertEquals("X-b/1", r.getString("class.item.0@a@href##/##X-###"))
        assertEquals(listOf("一", "二", "三", "甲", "乙", "丙"), r.getStringList("li a@text && li span@text"))
        assertEquals(listOf("甲", "乙", "丙"), r.getStringList("li em@text || li span@text"))
        assertEquals(listOf("一", "甲", "二", "乙", "三", "丙"), r.getStringList("li a@text %% li span@text"))
        assertEquals("书：/b/1", r.getString("书：{{@css:li a@href}}").lines().first())
        assertEquals("p3", r.getString("p{{1+2}}"))
        // @put / @get
        r.getString("@put:{bid:\"class.item.1@a@href\"}class.nav@text")
        assertEquals("/b/2", r.ctx.vars["bid"])
        assertEquals("x/b/2", r.getString("x{{'@get:{bid}'}}"))
    }

    @Test fun javascriptRules() {
        val r = rule(html)
        // @js: 后处理
        assertEquals("一!", r.getString("li a@text@js:result.split('\\n')[0] + '!'"))
        // <js> 中间 + 后面继续规则
        assertEquals("/B/1", r.getString("li a@href<js>result.split('\\n')[0].toUpperCase()</js>"))
        // 整条 <js>：result = 原始响应；java.getString 对当前内容取值；result 赋值优先于最后表达式
        assertEquals("二|3", r.getString("<js>\nvar n = java.getStringList('li a@text');\nresult = n[1] + '|' + n.length;\n'ignored'\n</js>"))
        assertEquals("last", r.getString("<js>var a = 1; 'last'</js>"))
        assertTrue(r.getString("<js>result.indexOf('id=\"main\"') > 0</js>") == "true")
        // 辅助函数
        assertEquals("aGVsbG8=", r.getString("<js>java.base64Encode('hello')</js>"))
        assertEquals("hello", r.getString("<js>java.base64Decode('aGVsbG8=')</js>"))
        assertEquals("5d41402abc4b2a76b9719d911017c592", r.getString("<js>java.md5Encode('hello')</js>"))
        assertEquals("%E4%B8%AD", r.getString("<js>java.encodeURI('中')</js>"))
        assertEquals("%D6%D0", r.getString("<js>java.encodeURI('中', 'gbk')</js>"))
        r.getString("<js>java.put('k', 'v1'); ''</js>")
        assertEquals("v1", r.getString("<js>java.get('k')</js>"))
        assertEquals("http://h.test/dir/page.html", r.getString("<js>baseUrl</js>"))
        assertTrue(r.getString("<js>java.timeFormat(0)</js>").startsWith("1970"))
        // 数字不带 .0；数组 → 多个值
        assertEquals("3", r.getString("<js>1+2</js>"))
        assertEquals(listOf("a", "b"), r.getStringList("<js>['a','b']</js>"))
        // 沙箱：不能访问 Java 包 / 反射
        try { r.getString("<js>java.lang.System.exit(1)</js>"); fail("应该报错") } catch (e: Exception) { assertTrue(e.message!!, e is JsError || e.message!!.contains("JS")) }
        try { r.getString("<js>java.getClass().forName('java.lang.Runtime')</js>"); fail("应该报错") } catch (e: Exception) { }
        // 死循环被停止
        val old = JsEngine.timeoutMs
        JsEngine.timeoutMs = 400
        try { r.getString("<js>while(true){}</js>"); fail("应该超时") } catch (e: JsError) { assertTrue(e.message!!.contains("超过")) } finally { JsEngine.timeoutMs = old }
    }

    @Test fun htmlToParagraphs() {
        val t = HtmlText.format("<article><p>　　第一段</p><script>x</script><div>第二段<br/>第三段&nbsp;</div><img data-src=\"/a.jpg\"><p></p></article>", "http://h.test/x/y.html")
        assertEquals(listOf("第一段", "第二段", "第三段", "<img src=\"http://h.test/a.jpg\">"), t.lines())
        assertTrue(HtmlText.isMostlyImages("<img src=\"a\">\n<img src=\"b\">\n第1页"))
        assertFalse(HtmlText.isMostlyImages("<img src=\"a\">\n" + "很长的正文".repeat(20)))
    }

    @Test fun urlOptionsAndCharsets() {
        val gbk = AnalyzeUrl("/s.php?q={{key}}&p={{page}},{\"charset\":\"gbk\"}", "中文", 2, sourceUrl = "http://h.test/").build()
        assertEquals("http://h.test/s.php?q=%D6%D0%CE%C4&p=2", gbk.url)
        assertEquals("gbk", gbk.charset)
        val post = AnalyzeUrl("http://h.test/api,{\"method\":\"POST\",\"body\":\"kw={{key}}&t=1\",\"headers\":{\"X-A\":\"1\"}}", "书 名").build()
        assertEquals("POST", post.method)
        assertEquals("kw=%E4%B9%A6+%E5%90%8D&t=1", String(post.body!!))
        assertEquals("1", post.headers["X-A"])
        val postGbk = AnalyzeUrl("http://h.test/api,{\"method\":\"POST\",\"body\":\"kw={{key}}\",\"charset\":\"gbk\"}", "中").build()
        assertEquals("kw=%D6%D0", String(postGbk.body!!))
        val json = AnalyzeUrl("http://h.test/api,{\"method\":\"POST\",\"body\":{\"q\":\"{{key}}\"}}", "x").build()
        assertTrue(json.contentType!!.startsWith("application/json"))
        assertEquals("{\"q\":\"x\"}", String(json.body!!))
        assertEquals("http://h.test/list/3", AnalyzeUrl("/list/<1,2,3>", page = 3, sourceUrl = "http://h.test/").build().url)
        assertEquals("http://h.test/list/2", AnalyzeUrl("/list/{{page*2-4}}", page = 3, sourceUrl = "http://h.test/").build().url)
        assertEquals("http://h.test/js?k=ab", AnalyzeUrl("@js:'/js?k=' + key + 'b'", "a", sourceUrl = "http://h.test/").build().url)
        try { AnalyzeUrl("http://h.test/x,{\"webView\":true}").build(); fail() } catch (e: Exception) { assertTrue(e.message!!.contains("webView")) }
        assertEquals(listOf("热门", "完结"), ExploreParser.parse("热门::/a?p={{page}}\n完结::/b").map { it.title })
        assertEquals(2, ExploreParser.parse("[{\"title\":\"A\",\"url\":\"/a\",\"style\":{}},{\"title\":\"B\",\"url\":\"/b\"}]").size)
    }

    @Test fun sourceMetadataRoundTrip() {
        val s = BookSource.parseMany(gbkSource("http://h.test")).single()
        assertEquals(listOf("测试", "小说\uD83C\uDF19"), s.groups)
        assertTrue(s.name.contains("\uD83D\uDCDA"))           // 用户数据里的 emoji 原样保留
        assertEquals(0, s.type)
        assertTrue(s.json.toString().contains("someUnknownField"))
        assertTrue(s.json.toString().contains("customOrder"))
        val many = BookSource.parseMany("[" + gbkSource("http://a") + "," + jsonSource("http://b") + "]")
        assertEquals(2, many.size)
        try { BookSource.parseMany("<html>网页</html>"); fail() } catch (e: BookSource.NotSourceJson) { assertEquals("不是书源 JSON", e.message) }
        assertEquals(listOf("a", "b", "c"), BookSource.splitGroups("a，b;c"))
    }

    // ---------------- 对本地模拟站的端到端 ----------------

    @Test fun gbkSiteSearchInfoPagedTocPagedContent() {
        val src = BookSource.parseMany(gbkSource(mock.base)).single()
        val log = DebugLog()
        val wb = WebBook(src, log = log)
        val list = wb.search("山")
        assertEquals(log.asText(), listOf("青竹山记", "我的山居岁月"), list.map { it.name })
        val b = list.first()
        assertEquals("林间客", b.author)
        assertEquals("玄幻", b.kind)
        assertEquals("第1本占位简介。", b.intro)
        assertEquals("第三章 归途", b.lastChapter)
        assertEquals("${mock.base}/img/cover1.png", b.coverUrl)
        assertEquals("${mock.base}/book/1.html", b.bookUrl)
        // 请求头来自书源 header
        assertEquals("hello", mock.lastHeaders["x-test"])
        assertEquals("GHReaderTest/1.0", mock.lastHeaders["user-agent"])

        val info = wb.info(b)
        assertEquals("林间客", info.author)
        assertEquals("玄幻", info.kind)
        assertEquals("第1本书的简介，\n只用于测试。", info.intro)
        assertEquals("${mock.base}/book/1/index.html", info.tocUrl)

        val toc = wb.toc(info)
        assertEquals(log.asText(), 10, toc.size)
        assertEquals("第1章 标题1", toc.first().title)
        assertEquals("第10章 标题10", toc.last().title)
        assertTrue(log.asText().contains("nextTocUrl"))

        val c = wb.content(toc[0], toc[1].url)
        assertEquals(3, c.pages)
        assertTrue(c.text, c.text.contains("第1章的第1页") && c.text.contains("第1章的第3页"))
        assertFalse("replaceRegex 去掉了广告行", c.text.contains("请记住"))
        assertFalse("script 去掉了", c.text.contains("var x"))
        assertFalse(c.isImages)
        // 没有越界读下一章
        assertEquals(null, mock.hits["/book/1/c2.html"])
    }

    /** 联网测试发现的回归：searchUrl 里的 {{JS}} 模板求值后，列表规则里的 JS 仍然能用 key / page */
    @Test fun searchKeyStaysBoundAfterUrlJs() {
        val src = BookSource.parseMany("""{
          "bookSourceUrl": "${mock.base}/api2", "bookSourceName": "测试 key 绑定",
          "searchUrl": "${mock.base}/api/search,{\"method\":\"POST\",\"body\":\"kw={{String(key).trim()}}&page={{page}}\"}",
          "ruleSearch": {"bookList": "<js>JSON.parse(result).data.list.filter(function (b) { return b.title.indexOf(key) >= 0 && page == 1; })</js>",
            "name": "$.title", "bookUrl": "/api/book?id={{$.id}}"}
        }""").single()
        val list = WebBook(src).search(" 海上 ".trim())
        assertEquals("海上明月", list.single().name)
    }

    @Test fun bookUrlPatternOpensPastedUrl() {
        val src = BookSource.parseMany(gbkSource(mock.base)).single()
        val r = WebBook(src).explore("${mock.base}/book/2.html")
        assertEquals("海上明月", r.single().name)
    }

    @Test fun jsonSitePostSearchTemplatesJsToc() {
        val src = BookSource.parseMany(jsonSource(mock.base)).single()
        val wb = WebBook(src)
        val list = wb.search("海上")
        assertEquals("kw=%E6%B5%B7%E4%B8%8A&page=1", mock.lastBody)
        assertEquals("海上明月", list.single().name)
        assertEquals("南风", list.single().author)
        assertEquals("都市,日常", list.single().kind)
        assertEquals("${mock.base}/api/book?id=2", list.single().bookUrl)
        val info = wb.info(list.single())
        assertEquals("JSON 简介 2", info.intro)
        val toc = wb.toc(info)
        assertEquals(12, toc.size)
        assertEquals("${mock.base}/api/chapter?id=2&cid=3", toc[2].url)
        assertEquals(1, mock.hits["/api/book"]!!.get()) // 目录就在详情页，没有再请求
        val c = wb.content(toc[2])
        assertTrue(c.text.contains("第2本书第3章"))
        // 发现：JSON 数组 + {{page}}
        val kinds = wb.exploreKinds()
        assertEquals(listOf("热门", "完结"), kinds.map { it.title })
        val p2 = wb.explore(kinds[0].url, 2)
        assertEquals("hot 榜第6名", p2.first().name)
    }

    @Test fun galleryJsBuildsImages() {
        val src = BookSource.parseMany(gallerySource(mock.base)).single()
        val wb = WebBook(src)
        val c = wb.content(TocChapter("图集", "${mock.base}/gallery/1.html"))
        assertTrue(c.isImages)
        assertEquals(listOf("${mock.base}/img/p1.png", "${mock.base}/img/p2.png", "${mock.base}/img/p3.png"), c.text.lines().mapNotNull { HtmlText.imageOf(it) })
        assertEquals("${mock.base}/", wb.imageHeaders("x")["Referer"])
    }

    @Test fun cookieJarPerSourceAndUnsupported() {
        val on = BookSource.parseMany("""{"bookSourceUrl":"${mock.base}/c1","bookSourceName":"c","enabledCookieJar":true}""").single()
        val off = BookSource.parseMany("""{"bookSourceUrl":"${mock.base}/c2","bookSourceName":"c"}""").single()
        WebBook(on).fetch("${mock.base}/cookie/set", null, 1, mock.base)
        assertEquals("sid=abc123", WebBook(on).fetch("${mock.base}/cookie/check", null, 1, mock.base).body)
        WebBook(off).fetch("${mock.base}/cookie/set", null, 1, mock.base)
        assertEquals("none", WebBook(off).fetch("${mock.base}/cookie/check", null, 1, mock.base).body)
        // 音频书源：明确报不支持
        val audio = BookSource.parseMany("""{"bookSourceUrl":"${mock.base}/au","bookSourceName":"a","bookSourceType":1,"searchUrl":"/x"}""").single()
        try { WebBook(audio).search("a"); fail() } catch (e: Exception) { assertTrue(e.message!!.contains("音频")) }
        // 不支持的 AllInOne 正则：报错写进调试日志，不崩
        val bad = BookSource.parseMany("""{"bookSourceUrl":"${mock.base}","bookSourceName":"b","searchUrl":"/gbk/search.php?q={{key}},{\"charset\":\"gbk\"}","ruleSearch":{"bookList":":<dl>(.*?)</dl>","name":"$1"}}""").single()
        val log = DebugLog()
        try { WebBook(bad, log = log).search("山"); fail() } catch (e: Exception) { assertTrue(log.asText().contains("AllInOne")) }
    }

    @Test fun perSourceTimeout() {
        mock.slowMs = 1500
        try {
            val s = BookSource.parseMany("""{"bookSourceUrl":"${mock.base}","bookSourceName":"慢","searchUrl":"/slow?q={{key}}","ruleSearch":{"bookList":"dl"}}""").single()
            val t0 = System.currentTimeMillis()
            try { WebBook(s, timeoutMs = 500).search("a"); fail() } catch (e: Exception) { }
            assertTrue(System.currentTimeMillis() - t0 < 1400)
        } finally { mock.slowMs = 0 }
    }

    @Test fun jsonPathEdgeCases() {
        val e = JsonPath.parse("""{"a":[{"b":{"c":1}},{"b":{"c":2}}],"k-x":"v"}""")!!
        assertEquals(listOf("1", "2"), JsonPath.read(e, "$.a[*].b.c").map { JsonPath.stringOf(it) })
        assertEquals("v", JsonPath.stringOf(JsonPath.read(e, "$['k-x']").single()))
        assertEquals(listOf("1", "2"), JsonPath.read(e, "$..c").map { JsonPath.stringOf(it) })
    }
}
