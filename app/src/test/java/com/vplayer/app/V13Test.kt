package com.vplayer.app

import androidx.media3.common.PlaybackException
import com.vplayer.app.data.cms.AggregateSearch
import com.vplayer.app.data.cms.SearchEvent
import com.vplayer.app.data.cms.SearchMerger
import com.vplayer.app.data.cms.SwitchPlan
import com.vplayer.app.data.cms.TitleNorm
import com.vplayer.app.data.config.ConfigLoader
import com.vplayer.app.data.model.Episode
import com.vplayer.app.data.model.PlayLine
import com.vplayer.app.data.model.Source
import com.vplayer.app.data.model.Vod
import com.vplayer.app.data.net.DohMode
import com.vplayer.app.data.net.FallbackDns
import com.vplayer.app.update.Mirrors
import com.vplayer.app.update.UpdateLogic
import com.vplayer.app.util.CategoryFilter
import com.vplayer.app.util.ContinueLabel
import com.vplayer.app.util.ErrKind
import com.vplayer.app.util.ErrStage
import com.vplayer.app.util.ErrorMapper
import com.vplayer.app.util.NextCountdown
import com.vplayer.app.util.Watched
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicInteger

/** v1.3：聚合搜索合并 / 换源 / 人话错误 / 镜像顺序与回退 / DoH 开关 / update.json mirrors 解析 / 界面小逻辑 */
class V13Test {

    private fun src(id: String) = Source("b:$id", "源$id", "https://your-api.example/$id/api.php/provide/vod", "json", true)
    private fun vod(id: String, name: String, year: String = "", eps: Int = 3) = Vod(
        id = id, name = name, year = year,
        playFrom = "m3u8", playUrl = (1..eps).joinToString("#") { "第${it}集\$https://your-api.example/v/$id/$it.m3u8" },
    )

    // ---------- 1. 归一化 + 合并 ----------

    @Test
    fun titleNormalization() {
        assertEquals(TitleNorm.normalize("流浪地球"), TitleNorm.normalize(" 流浪地球 国语版"))
        assertEquals(TitleNorm.normalize("流浪地球"), TitleNorm.normalize("流浪地球（高清）"))
        assertEquals(TitleNorm.normalize("流浪地球"), TitleNorm.normalize("流浪地球HD"))
        assertEquals(TitleNorm.normalize("ＡＢＣ　剧场"), TitleNorm.normalize("abc剧场"))      // 全角 / 大小写 / 空格
        assertEquals(TitleNorm.normalize("某某 第二季"), TitleNorm.normalize("某某第2季"))
        assertEquals(TitleNorm.normalize("某某 Season 2"), TitleNorm.normalize("某某第二季"))
        assertEquals(TitleNorm.normalize("某某"), TitleNorm.normalize("某某 第一季"))           // 第一季常常不标
        assertNotEquals(TitleNorm.normalize("某某"), TitleNorm.normalize("某某第二季"))
        assertNotEquals(TitleNorm.normalize("Cats"), TitleNorm.normalize("Ca"))                // 英文结尾的 ts 不能当成画质删掉
        assertTrue(TitleNorm.yearCompatible("2023", ""))
        assertFalse(TitleNorm.yearCompatible("2023", "2019"))
    }

    @Test
    fun mergeByTitleAndYear() {
        val m = SearchMerger("流浪地球")
        m.add(src("a"), listOf(vod("1", "流浪地球2", "2023"), vod("2", "流浪地球", "2019")), 900)
        m.add(src("b"), listOf(vod("9", "流浪地球 国语版", "2019", eps = 1), vod("8", "流浪地球2", "")), 300)
        val r = m.add(src("c"), listOf(vod("7", "流浪地球", "2000")), 100)   // 同名不同年 → 不合并
        assertEquals(3, r.size)
        assertEquals("精确匹配关键字的排最前", "流浪地球", r[0].title)
        val wanderingEarth = r.first { it.year == "2019" }
        assertEquals(listOf("b:b", "b:a"), wanderingEarth.hits.map { it.source.id })  // 快的在前
        assertEquals(1, wanderingEarth.best.epCount)
        assertEquals(listOf("b:b", "b:a"), r.first { it.title == "流浪地球2" }.hits.map { it.source.id })
        // 同一源同一条重复推送不会重复加
        val again = m.add(src("a"), listOf(vod("2", "流浪地球", "2019")), 900)
        assertEquals(2, again.first { it.year == "2019" }.hits.size)
    }

    @Test
    fun aggregateSearchStreamsWithConcurrencyCapAndTimeout() = runBlocking {
        val sources = (1..10).map { src("s$it") }
        val running = AtomicInteger(0)
        val maxRunning = AtomicInteger(0)
        val events = AggregateSearch.run(sources, "kw", concurrency = 6, timeoutMs = 300) { s, _ ->
            val n = running.incrementAndGet(); maxRunning.accumulateAndGet(n) { a, b -> maxOf(a, b) }
            try {
                when (s.id) {
                    "b:s1" -> { delay(5_000); emptyList() }            // 超时
                    "b:s2" -> throw IOException("HTTP 503")             // 失败
                    else -> { delay(if (s.id == "b:s3") 10 else 120); listOf(vod(s.id, "同一部")) }
                }
            } finally { running.decrementAndGet() }
        }.toList()
        assertTrue("并发不超过 6：${maxRunning.get()}", maxRunning.get() in 2..6)
        val done = events.filterIsInstance<SearchEvent.Done>()
        val failed = events.filterIsInstance<SearchEvent.Failed>()
        assertEquals(8, done.size)
        assertEquals(setOf("b:s1", "b:s2"), failed.map { it.source.id }.toSet())
        assertEquals(ErrKind.TIMEOUT, ErrorMapper.map(failed.first { it.source.id == "b:s1" }.error).kind)
        assertEquals("最快的源最先到", "b:s3", done.first().source.id)
    }

    @Test
    fun alternativesAndSwitchPlan() {
        val m = SearchMerger("某剧")
        m.add(src("a"), listOf(vod("1", "某剧", "2024", eps = 12)), 500)
        m.add(src("b"), listOf(vod("2", "某剧 国语", "2024", eps = 12)), 200)
        m.add(src("c"), listOf(vod("3", "某剧", "2024", eps = 0)), 50)          // 没有播放地址的不推荐
        m.add(src("d"), listOf(vod("4", "某剧", "1999", eps = 12)), 10)         // 年份不同
        val alt = AggregateSearch.alternatives(m.result(), "某剧", "2024", excludeSourceId = "b:a")
        assertEquals(listOf("b:b"), alt.map { it.source.id })

        val target = listOf(PlayLine("线路1", (1..10).map { Episode("第${it}集", "u$it") }), PlayLine("线路2", (1..12).map { Episode("第${it}集", "v$it") }))
        assertEquals(SwitchPlan.Target(1, 4, 61_000, true), SwitchPlan.plan(12, 4, "第5集", 61_000, target))   // 集数一样 → 保留进度
        assertEquals(SwitchPlan.Target(0, 4, 0, false), SwitchPlan.plan(30, 4, "第5集", 61_000, target))       // 集数不同 → 按集名、从头
        assertEquals(SwitchPlan.Target(0, 0, 0, false), SwitchPlan.plan(30, 20, "番外", 61_000, target))
    }

    // ---------- 2. 人话错误 ----------

    @Test
    fun errorMapper() {
        assertEquals(ErrKind.TIMEOUT, ErrorMapper.map(SocketTimeoutException("timeout")).kind)
        assertEquals(ErrKind.CONNECT, ErrorMapper.map(UnknownHostException("your-api.example")).kind)
        assertEquals(ErrKind.CONNECT, ErrorMapper.map(IOException("wrap", java.net.ConnectException("refused"))).kind)
        assertEquals(ErrKind.SOURCE, ErrorMapper.map(IOException("HTTP 503")).kind)
        assertEquals(ErrKind.SOURCE, ErrorMapper.map(kotlinx.serialization.SerializationException("bad json")).kind)
        assertEquals(ErrKind.PARSE, ErrorMapper.map(IOException("HTTP 500"), ErrStage.PARSE).kind)
        assertEquals(ErrKind.PARSE, ErrorMapper.map(IOException("没有更多可用的解析接口"), ErrStage.PARSE).kind)
        assertEquals(ErrKind.PLAYBACK, ErrorMapper.fromPlaybackCode(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS))
        assertEquals(ErrKind.PLAYBACK, ErrorMapper.fromPlaybackCode(PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED))
        assertEquals(ErrKind.TIMEOUT, ErrorMapper.fromPlaybackCode(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT))
        assertEquals(ErrKind.CONNECT, ErrorMapper.fromPlaybackCode(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
        // PlaybackException 的构造函数会调 SystemClock（本地 JVM 测试里不可用），这里直接测错误码映射
        val e = ErrorMapper.map(IOException("HTTP 404"))
        assertEquals("源返回异常", e.title)
        assertTrue(e.detail.contains("HTTP 404"))                              // 原始信息进「详情」
        assertEquals(setOf("网络超时", "无法连接", "源返回异常", "地址无法播放", "解析失败"), ErrKind.entries.map { it.title }.toSet())
    }

    // ---------- 3. 镜像顺序 / 回退 ----------

    private val ciUrls = listOf(
        "https://fastly.jsdelivr.net/gh/demo/VideoPlayer@main/update.json",
        "https://cdn.jsdelivr.net/gh/demo/VideoPlayer@main/update.json",
        "https://gcore.jsdelivr.net/gh/demo/VideoPlayer@main/update.json",
        "https://raw.githubusercontent.com/demo/VideoPlayer/main/update.json",
        "https://demo.github.io/VideoPlayer/update.json",
        "https://github.com/demo/VideoPlayer/releases/latest/download/update.json",
    )

    @Test
    fun updateJsonMirrorOrder() {
        // v1.2 CI 注入的顺序是 raw 在前：v1.3 App 自己按 jsDelivr → raw → Pages 重排
        val v12 = listOf("https://raw.githubusercontent.com/demo/VideoPlayer/main/update.json", "https://cdn.jsdelivr.net/gh/demo/VideoPlayer@main/update.json")
        assertEquals(ciUrls, Mirrors.updateJsonUrls(v12))
        assertEquals(ciUrls, Mirrors.updateJsonUrls(ciUrls))
        // 自有域名排最前（设置值在前，config.json 的 mirror 在后），加速前缀排最后
        val full = Mirrors.updateJsonUrls(ciUrls, domains = listOf("https://gh.example.com/", "https://cfg.example.com"), prefix = "https://ghproxy.example")
        assertEquals("https://gh.example.com/update.json", full[0])
        assertEquals("https://cfg.example.com/update.json", full[1])
        assertEquals(ciUrls, full.subList(2, 8))
        assertEquals("https://ghproxy.example/https://raw.githubusercontent.com/demo/VideoPlayer/main/update.json", full.last())
        // 上次成功的地址提到最前；不在列表里的不理
        assertEquals(ciUrls[3], Mirrors.updateJsonUrls(ciUrls, remembered = ciUrls[3])[0])
        assertEquals(ciUrls[0], Mirrors.updateJsonUrls(ciUrls, remembered = "https://evil.example/u.json")[0])
        // 手填的更新地址最优先；非法域名被忽略
        assertEquals("https://my.example/u.json", Mirrors.updateJsonUrls(ciUrls, override = "https://my.example/u.json", domains = listOf("ftp://x", "  "))[0])
        assertEquals(ciUrls, Mirrors.updateJsonUrls(ciUrls, domains = listOf("not a url")))
        // 没有 CI 地址（本地调试包）：只有手填 / config 里的地址
        assertEquals(listOf("https://gh.example.com/update.json"), Mirrors.updateJsonUrls(listOf(""), domains = listOf("https://gh.example.com")))
    }

    @Test
    fun apkRoutesAlwaysNeedMd5() {
        val rel = "https://github.com/demo/VideoPlayer/releases/download/v1.3.0/VideoPlayer-v1.3.0-arm64-v8a.apk"
        val cdn = listOf("https://fastly.jsdelivr.net/gh/demo/VideoPlayer@dist/VideoPlayer-v1.3.0-arm64-v8a.apk",
            "https://cdn.jsdelivr.net/gh/demo/VideoPlayer@dist/VideoPlayer-v1.3.0-arm64-v8a.apk")
        val r = Mirrors.apkRoutes(rel, "0123456789abcdef0123456789abcdef", cdn, listOf("https://gh.example.com"), "https://ghproxy.example/")
        assertEquals(listOf("https://gh.example.com/releases/download/v1.3.0/VideoPlayer-v1.3.0-arm64-v8a.apk") + cdn +
            listOf(rel, "https://ghproxy.example/$rel"), r)
        // CI 已经把自有域名写进 mirrors：不重复
        val withDomain = listOf("https://gh.example.com/releases/download/v1.3.0/VideoPlayer-v1.3.0-arm64-v8a.apk") + cdn
        assertEquals(r.distinct(), Mirrors.apkRoutes(rel, "0123456789abcdef0123456789abcdef", withDomain, listOf("https://gh.example.com"), "https://ghproxy.example/"))
        // 没有 md5（手写的旧 update.json）：不走任何镜像 / 代理，只走原地址
        assertEquals(listOf(rel), Mirrors.apkRoutes(rel, "", cdn, listOf("https://gh.example.com"), "https://ghproxy.example/"))
    }

    @Test
    fun firstWorkingFallsBackInOrder() = runBlocking {
        val tried = mutableListOf<String>()
        val r = Mirrors.firstWorking(listOf("a", "b", "c"), onFail = { u, _, _ -> tried += u }) { u ->
            if (u != "c") throw IOException("down $u"); "ok-$u"
        }
        assertEquals("c" to "ok-c", r)
        assertEquals(listOf("a", "b"), tried)
        assertNull(Mirrors.firstWorking(listOf("x")) { throw IOException("no") })
    }

    @Test
    fun updateJsonMirrorsParsingIsBackwardCompatible() {
        val v13 = """
            {"versionCode":170,"versionName":"1.3.0","apkUrl":"https://github.com/demo/VideoPlayer/releases/download/v1.3.0/u.apk","md5":"aa",
             "mirrors":["https://fastly.jsdelivr.net/gh/demo/VideoPlayer@dist/u.apk"],
             "apks":{"arm64-v8a":{"url":"https://github.com/demo/VideoPlayer/releases/download/v1.3.0/a.apk","md5":"bb","size":"8.4 MB",
                                  "mirrors":["https://gh.example.com/releases/download/v1.3.0/a.apk","https://cdn.jsdelivr.net/gh/demo/VideoPlayer@dist/a.apk"]},
                     "universal":{"url":"https://github.com/demo/VideoPlayer/releases/download/v1.3.0/u.apk","md5":"aa","size":"19.5 MB"}},
             "future":{"x":1}}
        """.trimIndent()
        val i = UpdateLogic.parse(v13)
        val arm = UpdateLogic.pickApk(i, listOf("arm64-v8a"))
        assertEquals(2, arm.mirrors.size)
        assertEquals("https://gh.example.com/releases/download/v1.3.0/a.apk", arm.mirrors[0])
        val uni = UpdateLogic.pickApk(i, listOf("x86"))
        assertEquals("universal", uni.abi)
        assertEquals(listOf("https://fastly.jsdelivr.net/gh/demo/VideoPlayer@dist/u.apk"), uni.mirrors)
        // v1.0 / v1.2 的 update.json（没有 mirrors）照样能读
        val v10 = UpdateLogic.parse("""{"versionCode":101,"versionName":"1.0.1","apkUrl":"https://github.com/demo/VideoPlayer/releases/download/v1/a.apk","md5":""}""")
        assertTrue(UpdateLogic.pickApk(v10, listOf("arm64-v8a")).mirrors.isEmpty())
        val v12 = UpdateLogic.parse("""{"versionCode":160,"apkUrl":"u","md5":"m","apks":{"arm64-v8a":{"url":"a","md5":"b","size":"8 MB"}}}""")
        assertEquals("a", UpdateLogic.pickApk(v12, listOf("arm64-v8a")).url)
    }

    @Test
    fun configMirrorFieldIsOptional() {
        assertEquals("", ConfigLoader.parse("""{"configVersion":3,"sources":[],"parses":[]}""").mirror)
        assertEquals("https://gh.example.com", ConfigLoader.parse("""{"sources":[],"mirror":"https://gh.example.com"}""").mirror)
    }

    // ---------- 4. DoH 开关 ----------

    private class FakeDns(val ok: Boolean) : Dns {
        var calls = 0
        override fun lookup(hostname: String): List<InetAddress> {
            calls++
            if (!ok) throw UnknownHostException(hostname)
            return listOf(InetAddress.getByAddress(hostname, byteArrayOf(10, 0, 0, 1)))
        }
    }

    @Test
    fun dohOnlyWhenEnabledAndSystemDnsFails() {
        val sysOk = FakeDns(true); val doh = FakeDns(true)
        var mode = DohMode.ALI
        FallbackDns(sysOk, { mode }, { doh }).lookup("your-api.example")
        assertEquals(0, doh.calls)                                  // 系统 DNS 成功：不走 DoH

        val sysBad = FakeDns(false)
        var usedMode: DohMode? = null
        val r = FallbackDns(sysBad, { mode }, { m -> usedMode = m; doh }).lookup("your-api.example")
        assertEquals(1, r.size); assertEquals(DohMode.ALI, usedMode)

        mode = DohMode.OFF                                          // 关闭：直接抛出原错误
        val off = FakeDns(true)
        try { FallbackDns(FakeDns(false), { mode }, { off }).lookup("your-api.example"); throw AssertionError("应该失败") } catch (e: UnknownHostException) {}
        assertEquals(0, off.calls)

        mode = DohMode.TENCENT                                      // 两个都失败：抛 UnknownHostException
        try { FallbackDns(FakeDns(false), { mode }, { FakeDns(false) }).lookup("your-api.example"); throw AssertionError("应该失败") } catch (e: UnknownHostException) {
            assertTrue(e.message!!.contains("腾讯"))
        }
        // v1.5.1：没设置过 / 不认识的值 = 自动（系统 DNS 优先，失败才用 DoH）
        assertEquals(DohMode.AUTO, DohMode.of(null)); assertEquals(DohMode.AUTO, DohMode.of("bogus")); assertEquals(DohMode.OFF, DohMode.of("off"))
        assertEquals("https://dns.alidns.com/dns-query", DohMode.of("ali").url)
        assertEquals("https://doh.pub/dns-query", DohMode.of("TENCENT").url)
        assertEquals("auto", com.vplayer.app.data.prefs.AppSettings().dohMode)
    }

    // ---------- 5. 界面小逻辑 ----------

    @Test
    fun uiLogic() {
        assertEquals("第 3 集 · 剩 15 分钟", ContinueLabel.of(2, 24, 30 * 60_000L, 45 * 60_000L - 30_000))
        assertEquals("剩 1 分钟", ContinueLabel.of(0, 1, 0, 20_000))
        assertEquals("第 1 集 · 即将看完", ContinueLabel.of(0, 12, 95_000, 100_000))
        assertTrue(Watched.isWatched(91, 100)); assertFalse(Watched.isWatched(89, 100)); assertFalse(Watched.isWatched(5, 0))
        assertNull(NextCountdown.secondsLeft(10_000, 60_000, 0))
        assertEquals(5, NextCountdown.secondsLeft(55_000, 60_000, 0))
        assertEquals(1, NextCountdown.secondsLeft(59_200, 60_000, 0))
        assertEquals(3, NextCountdown.secondsLeft(27_000, 60_000, 30))        // 片尾 30 秒：以片尾开始处为准
        val list = listOf(Vod("1", "a", year = "2023", area = "大陆,香港"), Vod("2", "b", year = "2021", area = "美国"), Vod("3", "c", area = "大陆"))
        assertEquals(listOf("2023", "2021"), CategoryFilter.years(list))
        assertEquals("大陆", CategoryFilter.areas(list)[0])
        assertEquals(listOf("1"), list.filter { CategoryFilter.matches(it, "2023", "大陆") }.map { it.id })
        assertEquals(listOf("1", "3"), list.filter { CategoryFilter.matches(it, null, "大陆") }.map { it.id })
        assertTrue(CategoryFilter.years(listOf(Vod("1", "x"))).isEmpty())    // 源不返回年份：不显示筛选
    }
}
