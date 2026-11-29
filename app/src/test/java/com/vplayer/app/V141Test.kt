package com.vplayer.app

import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.vplayer.app.data.cms.SourceItem
import com.vplayer.app.data.cms.SourcePick
import com.vplayer.app.data.cms.SpeedMerge
import com.vplayer.app.data.cms.SpeedPolicy
import com.vplayer.app.data.cms.SpeedResult
import com.vplayer.app.data.config.AppConfig
import com.vplayer.app.data.config.ConfigFetcher
import com.vplayer.app.data.config.ConfigLoader
import com.vplayer.app.data.config.ConfigRoute
import com.vplayer.app.data.config.ConfigRoutes
import com.vplayer.app.data.config.ConfigSyncPolicy
import com.vplayer.app.data.config.ConfigSyncUi
import com.vplayer.app.data.config.ConfigValidator
import com.vplayer.app.data.config.FetchResponse
import com.vplayer.app.data.config.PlayerDefaults
import com.vplayer.app.data.config.RemoteConfigRepository
import com.vplayer.app.data.config.SyncResult
import com.vplayer.app.data.db.HealthEntity
import com.vplayer.app.data.model.Source
import com.vplayer.app.data.prefs.settingsFrom
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

/** v1.4.1：运行时同步配置（假 fetcher，不联网）+ 测速排序 / 合并 */
class V141Test {

    /** 假的读取：每个地址一个应答函数（参数是 If-None-Match），记录每次请求 */
    class FakeFetcher : ConfigFetcher {
        val handlers = mutableMapOf<String, (String?) -> FetchResponse>()
        val calls = mutableListOf<Pair<String, String?>>()
        override suspend fun get(url: String, etag: String?): FetchResponse {
            calls += url to etag
            val h = handlers[url] ?: throw IOException("unreachable")
            return h(etag)
        }
        fun ok(url: String, body: String, etag: String? = null) {
            handlers[url] = { inm -> if (etag != null && inm == etag) FetchResponse(304, null, etag) else FetchResponse(200, body, etag) }
        }
        fun fail(url: String) { handlers.remove(url) }
    }

    private fun cfg(rev: Long, vararg names: String, buffer: Int = 30, cv: Int = 1): String {
        val revPart = if (rev > 0) "\"revision\": $rev, \"updatedAt\": \"t$rev\"," else ""
        val src = names.mapIndexed { i, n -> """{"key":"k$i","name":"$n","api":"https://your-api.example/$n/api.php/provide/vod","type":"json","order":$i}""" }
        return """{"configVersion": $cv, $revPart "sources": [${src.joinToString(",")}], "parses": [], "player": {"bufferSeconds": $buffer}}"""
    }

    private val D = "https://cfg.your-api.example"
    private val DOMAIN = "$D/config.json"
    private val RAW = "https://raw.example/config.json"
    private val JSD = "https://jsd.example/config.json"
    private val routes = listOf(ConfigRoute(DOMAIN, "domain", fresh = true), ConfigRoute(RAW, "raw"), ConfigRoute(JSD, "jsdelivr"))

    private lateinit var dir: File
    private var now = 1_000_000_000L
    private val bakedText = cfg(1, "内置源")
    private val baked = ConfigLoader.parse(bakedText)

    @Before fun setUp() { dir = Files.createTempDirectory("rc141").toFile() }
    @After fun tearDown() { dir.deleteRecursively() }

    private fun repo(f: ConfigFetcher, b: AppConfig = baked, bt: String? = bakedText, r: List<ConfigRoute> = routes) =
        RemoteConfigRepository(dir, b, bt, f, { r }, { now })

    // ---------------- 远程 > 缓存 > 内置 ----------------
    @Test fun remoteBeatsCacheBeatsBaked() = runBlocking {
        val f = FakeFetcher()
        val r1 = repo(f)
        assertEquals("没有缓存时用内置", 1L, r1.config.value.effectiveRevision)
        assertEquals("baked", r1.info.value.origin)
        assertEquals("内置", ConfigSyncUi.originLabel(r1.info.value))

        f.ok(DOMAIN, cfg(5, "远程源"), "\"e5\"")
        val res = r1.sync(force = true)
        assertEquals(SyncResult.Updated(5, DOMAIN), res)
        assertEquals("远程源", r1.config.value.sources.single().name)
        assertEquals("remote", r1.info.value.origin)
        assertTrue(File(dir, "config.json").readText().contains("远程源"))

        // 重启 + 全部路线不通：用上次的缓存
        val f2 = FakeFetcher()
        val r2 = repo(f2)
        assertEquals("cache", r2.info.value.origin)
        assertEquals(5L, r2.config.value.effectiveRevision)
        assertTrue(r2.sync(force = true) is SyncResult.Failed)
        assertEquals("同步失败不动现有配置", 5L, r2.config.value.effectiveRevision)
        assertTrue(r2.info.value.lastError.isNotEmpty())

        // 装了 revision 更新的 APK：内置比缓存新 → 用内置，旧 ETag 作废
        val newBakedText = cfg(9, "新APK源")
        val r3 = repo(f2, ConfigLoader.parse(newBakedText), newBakedText)
        assertEquals("baked", r3.info.value.origin)
        assertEquals(9L, r3.config.value.effectiveRevision)
        val f3 = FakeFetcher().apply { ok(DOMAIN, cfg(5, "远程源"), "\"e5\"") }
        val r4 = repo(f3, ConfigLoader.parse(newBakedText), newBakedText)
        assertTrue("远程比内置旧 → 不应用", r4.sync(force = true) is SyncResult.Unchanged)
        assertEquals(null, f3.calls.first().second)
        assertEquals(9L, r4.config.value.effectiveRevision)
    }

    @Test fun truncatedCacheFallsBackToBaked() {
        dir.mkdirs(); File(dir, "config.json").writeText(cfg(5, "x").dropLast(10))
        val r = repo(FakeFetcher())
        assertEquals("baked", r.info.value.origin)
        assertEquals(1L, r.config.value.effectiveRevision)
    }

    // ---------------- 304 ----------------
    @Test fun etagAnd304() = runBlocking {
        val f = FakeFetcher().apply { ok(DOMAIN, cfg(5, "远程源"), "\"e5\"") }
        val r = repo(f)
        val changes = mutableListOf<Long>()
        val job = launch(start = CoroutineStart.UNDISPATCHED) { r.changes.collect { changes += it } }
        assertTrue(r.sync(force = true) is SyncResult.Updated)
        val res = r.sync(force = true)
        assertEquals(SyncResult.Unchanged(5), res)
        assertEquals("第二次带 If-None-Match", "\"e5\"", f.calls.last().second)
        assertEquals(2, f.calls.size)
        yield()
        assertEquals("304 不再问 raw / jsDelivr、不弹提示", listOf(5L), changes)
        assertEquals(5L, r.config.value.effectiveRevision)
        // 重启后 ETag 还在（有缓存）
        val f2 = FakeFetcher().apply { ok(DOMAIN, cfg(5, "远程源"), "\"e5\"") }
        assertEquals(SyncResult.Unchanged(5), repo(f2).sync(force = true))
        assertEquals("\"e5\"", f2.calls.single().second)
        job.cancel()
    }

    // ---------------- 拒绝坏配置 ----------------
    @Test fun brokenHtmlAndEmptyTemplateRejected() = runBlocking {
        val cur = baked
        assertTrue(ConfigValidator.check("<html><body>502 Bad Gateway</body></html>", cur) is ConfigValidator.Verdict.Invalid)
        assertTrue(ConfigValidator.check(cfg(5, "a").dropLast(12), cur) is ConfigValidator.Verdict.Invalid)
        assertTrue(ConfigValidator.check("[]", cur) is ConfigValidator.Verdict.Invalid)
        assertTrue(ConfigValidator.check("{\"configVersion\":3}", cur) is ConfigValidator.Verdict.Invalid)
        assertTrue(ConfigValidator.check("{\"sources\": {}}", cur) is ConfigValidator.Verdict.Invalid)
        assertTrue(ConfigValidator.check("{\"sources\": [], \"parses\": 3}", cur) is ConfigValidator.Verdict.Invalid)
        assertTrue(ConfigValidator.check("{\"sources\": [], \"revision\": -2}", AppConfig()) is ConfigValidator.Verdict.Invalid)
        assertTrue(ConfigValidator.check("x".repeat(ConfigValidator.MAX_BYTES + 1), cur) is ConfigValidator.Verdict.Invalid)
        // 仓库里的空模板（没有 revision，configVersion 很大也不行）
        val template = """{"configVersion": 50, "sources": [], "parses": []}"""
        assertTrue(ConfigValidator.check(template, cur) is ConfigValidator.Verdict.Invalid)
        // 当前也是空的（没有源的安装包）：空模板不算坏，只是没变化 / 更新
        assertFalse(ConfigValidator.check(template, AppConfig()) is ConfigValidator.Verdict.Invalid)
        // BOM + 空白可以
        assertTrue(ConfigValidator.check("\uFEFF\n " + cfg(5, "a"), cur) is ConfigValidator.Verdict.Newer)

        // 仓库层面：自有域名给了坏的 → 算失败、换下一组；三组都坏 → Failed，配置不变
        val f = FakeFetcher().apply {
            ok(DOMAIN, "<html>error</html>"); ok(RAW, cfg(5, "a").dropLast(5)); ok(JSD, template)
        }
        val r = repo(f)
        val res = r.sync(force = true)
        assertTrue(res is SyncResult.Failed)
        assertEquals(listOf(DOMAIN, RAW, JSD), f.calls.map { it.first })
        assertEquals("内置源", r.config.value.sources.single().name)
        assertFalse(File(dir, "config.json").exists())
        // 坏的自有域名 + 好的 raw → 用 raw 的
        f.ok(RAW, cfg(6, "raw源"))
        assertEquals(SyncResult.Updated(6, RAW), r.sync(force = true))
    }

    @Test fun emptyConfigWithNewerExplicitRevisionAccepted() = runBlocking {
        val f = FakeFetcher().apply { ok(DOMAIN, """{"configVersion": 2, "revision": 3, "sources": [], "parses": []}""") }
        val r = repo(f)
        assertEquals(SyncResult.Updated(3, DOMAIN), r.sync(force = true))
        assertTrue("后台明确保存了空列表 → 清空", r.config.value.sources.isEmpty())
        // 但 revision 不比当前新的空列表不接受
        val f2 = FakeFetcher().apply { ok(DOMAIN, """{"revision": 1, "sources": []}""") }
        val text5 = cfg(5, "a")
        val r2 = RemoteConfigRepository(File(dir, "b"), ConfigLoader.parse(text5), text5, f2, { routes }, { now })
        assertTrue(r2.sync(force = true) is SyncResult.Failed)
        assertEquals(1, r2.config.value.sources.size)
    }

    // ---------------- revision 变化 ----------------
    @Test fun revisionChangeApplied_andStaleCdnIgnored() = runBlocking {
        val f = FakeFetcher().apply { ok(DOMAIN, cfg(5, "r5", buffer = 45), "\"e5\"") }
        val r = repo(f)
        val changes = mutableListOf<Long>()
        val job = launch(start = CoroutineStart.UNDISPATCHED) { r.changes.collect { changes += it } }
        r.sync(force = true)
        f.ok(DOMAIN, cfg(6, "r6", buffer = 50), "\"e6\"")
        assertEquals(SyncResult.Updated(6, DOMAIN), r.sync(force = true))
        assertEquals("r6", r.config.value.sources.single().name)
        assertEquals(50, r.config.value.player.bufferSeconds)
        yield()
        assertEquals(listOf(5L, 6L), changes)
        assertEquals("配置已更新（r6）", ConfigSyncUi.resultText(SyncResult.Updated(6, DOMAIN)))

        // 自有域名挂了，raw 还是旧的（GitHub 缓存）→ 不回退；jsDelivr 有新的 → 用新的（raw 组答复了也继续问 jsDelivr）
        f.fail(DOMAIN); f.ok(RAW, cfg(5, "r5")); f.ok(JSD, cfg(7, "r7"))
        assertEquals(SyncResult.Updated(7, JSD), r.sync(force = true))
        yield()
        assertEquals(listOf(5L, 6L, 7L), changes)
        f.ok(JSD, cfg(6, "r6"))
        assertEquals(SyncResult.Unchanged(7), r.sync(force = true))
        assertEquals("r7", r.config.value.sources.single().name)

        // 旧格式没有 revision：内容变了也应用（不弹提示）
        val oldText = """{"configVersion": 4, "sources": [{"key":"a","name":"旧","api":"https://your-api.example/a"}]}"""
        val r2 = RemoteConfigRepository(File(dir, "c"), ConfigLoader.parse(oldText), oldText,
            FakeFetcher().apply { ok(DOMAIN, oldText.replace("旧", "改")) }, { routes }, { now })
        assertTrue(r2.sync(force = true) is SyncResult.Updated)
        assertEquals("改", r2.config.value.sources.single().name)
        job.cancel()
    }

    // ---------------- 本机设置优先 ----------------
    @Test fun localPinWinsOverRemoteDefaults() {
        val remote1 = PlayerDefaults(bufferSeconds = 45, kernel = "ijk")
        val remote2 = PlayerDefaults(bufferSeconds = 60, kernel = "exo")
        val none = mutablePreferencesOf()
        assertEquals(45, settingsFrom(none, remote1).bufferSeconds)
        assertEquals("远程默认值变了，没改过的设置跟着变", 60, settingsFrom(none, remote2).bufferSeconds)
        val mine = mutablePreferencesOf(intPreferencesKey("buffer_seconds") to 90, stringPreferencesKey("kernel") to "system")
        assertEquals(90, settingsFrom(mine, remote2).bufferSeconds)
        assertEquals("system", settingsFrom(mine, remote2).kernel)

        // 首页固定的源比远程配置的默认源 / 最快源优先
        val a = Source("b:a", "A", "https://your-api.example/a", "json", true, isDefault = true)
        val b = Source("b:b", "B", "https://your-api.example/b", "json", true)
        val items = listOf(SourceItem(a, 900, 0, 1), SourceItem(b, 100, 0, 1))
        assertEquals("b:b", SourcePick.choose(items, "", null)!!.id)
        assertEquals("b:a", SourcePick.choose(items, "b:a", null)!!.id)
        assertEquals("b:b", SourcePick.choose(items, "b:gone", null)!!.id)
    }

    // ---------------- 节流 ----------------
    @Test fun throttle() = runBlocking {
        assertTrue(ConfigSyncPolicy.shouldAutoSync(now, 0, 0))
        assertFalse(ConfigSyncPolicy.shouldAutoSync(now, now - 9 * 60_000, 0))
        assertTrue(ConfigSyncPolicy.shouldAutoSync(now, now - 10 * 60_000, 0))
        assertFalse(ConfigSyncPolicy.shouldAutoSync(now, 0, now - 30_000))
        assertTrue(ConfigSyncPolicy.shouldAutoSync(now, 0, now - 60_000))
        assertTrue("时钟回拨不卡死", ConfigSyncPolicy.shouldAutoSync(now, now + 3600_000, 0))

        val f = FakeFetcher().apply { ok(DOMAIN, cfg(5, "a"), "\"e5\"") }
        val r = repo(f)
        assertTrue(r.sync() is SyncResult.Updated)
        now += 5 * 60_000
        assertEquals(SyncResult.Throttled, r.sync())
        assertEquals(1, f.calls.size)
        assertEquals("下拉刷新 / 按钮不受节流", SyncResult.Unchanged(5), r.sync(force = true))
        now += 10 * 60_000
        assertEquals(SyncResult.Unchanged(5), r.sync())
        // 全部失败：1 分钟后才自动重试
        f.fail(DOMAIN)
        now += 10 * 60_000
        assertTrue(r.sync() is SyncResult.Failed)
        now += 30_000
        assertEquals(SyncResult.Throttled, r.sync())
        now += 31_000
        assertTrue(r.sync() is SyncResult.Failed)
        // 没有路线（不是 Actions 编译的包）
        assertEquals(SyncResult.NoRoutes, repo(f, r = emptyList()).sync(force = true))
    }

    // ---------------- 路线 ----------------
    @Test fun routesOrderAndFreshDomainShortCircuits() = runBlocking {
        val upd = "https://raw.githubusercontent.com/own/repo/main/update.json"
        val list = ConfigRoutes.urls(listOf(upd, " "), domains = listOf("https://dl.your-api.example/", "", "dl.your-api.example"), prefix = "https://ghproxy.your-api.example/")
        val urls = list.map { it.url }
        assertEquals("https://dl.your-api.example/config.json", urls.first())
        assertTrue(list.first().fresh)
        assertEquals("https://raw.githubusercontent.com/own/repo/main/config.json", urls[1])
        assertEquals("raw", list[2].group); assertTrue(urls[2].endsWith("raw.githubusercontent.com/own/repo/main/config.json"))
        assertEquals("https://fastly.jsdelivr.net/gh/own/repo@main/config.json", urls[3])
        assertEquals(listOf("domain", "raw", "raw", "jsdelivr", "jsdelivr", "jsdelivr"), list.map { it.group })
        assertEquals(urls.distinct(), urls)
        assertTrue("没有仓库地址也没有域名 → 没有路线", ConfigRoutes.urls(emptyList()).isEmpty())
        assertEquals("自有域名", ConfigRoutes.label(urls[0])); assertEquals("GitHub raw", ConfigRoutes.label(urls[1]))
        assertEquals("加速前缀", ConfigRoutes.label(urls[2])); assertEquals("jsDelivr", ConfigRoutes.label(urls[3]))

        // 自有域名答复了就不问其它；同组：第一个不通才问第二个
        val f = FakeFetcher().apply { ok(urls[0], cfg(5, "a")); ok(urls[1], cfg(6, "b")) }
        val r = repo(f, r = list)
        assertEquals(SyncResult.Updated(5, urls[0]), r.sync(force = true))
        assertEquals(1, f.calls.size)
        f.fail(urls[0]); f.calls.clear()
        f.ok(urls[2], cfg(6, "b")); f.fail(urls[1])
        assertEquals(SyncResult.Updated(6, urls[2]), r.sync(force = true))
        assertEquals(listOf(urls[0], urls[1], urls[2], urls[3], urls[4], urls[5]), f.calls.map { it.first })
    }

    // ---------------- 测速排序 / 合并 ----------------
    private fun src(id: String, order: Int) = Source(id, id, "https://your-api.example/$id", "json", true, order = order)

    @Test fun speedResultScoreAndOrdering() {
        val fast = SpeedResult("b:fast", api = "https://your-api.example/b:fast", apiMs = 100, ttfbMs = 200, kbps = 2000, testedAt = 5)
        val slowDl = SpeedResult("b:slowdl", api = "https://your-api.example/b:slowdl", apiMs = 100, ttfbMs = 100, kbps = 100, testedAt = 5)
        val noPlay = SpeedResult("b:noplay", api = "https://your-api.example/b:noplay", apiMs = 50, testedAt = 5)
        val dead = SpeedResult("b:dead", api = "https://your-api.example/b:dead", testedAt = 5, error = "接口：HTTP 503")
        assertEquals(300, fast.score)
        assertEquals("下载太慢加 1.5 秒", 1700, slowDl.score)
        assertEquals(50 + SpeedResult.PLAY_FAIL_PENALTY, noPlay.score)
        assertEquals(-1, dead.score); assertFalse(dead.ok); assertTrue(noPlay.ok); assertFalse(noPlay.playOk)

        val sources = listOf(src("b:dead", 0), src("b:untested", 1), src("b:noplay", 2), src("b:slowdl", 3), src("b:fast", 4))
        val map = listOf(fast, slowDl, noPlay, dead).associateBy { it.id }
        assertEquals(listOf("b:fast", "b:slowdl", "b:noplay", "b:untested", "b:dead"), SpeedMerge.sorted(sources, map).map { it.first.id })
        // 源地址改了：旧结果不算
        val moved = sources.map { if (it.id == "b:fast") it.copy(api = "https://your-api.example/new") else it }
        val sorted = SpeedMerge.sorted(moved, map)
        assertEquals(null, sorted.first { it.first.id == "b:fast" }.second)
    }

    @Test fun speedMergeFreshness() {
        val s = listOf(src("b:a", 0), src("b:b", 1), src("b:c", 2))
        val health = listOf(
            HealthEntity("b:a", HealthEntity.KIND_SOURCE, "a", "https://your-api.example/b:a", builtIn = true, latencyMs = 50, lastCheck = 2000),
            HealthEntity("b:b", HealthEntity.KIND_SOURCE, "b", "https://your-api.example/b:b", builtIn = true, latencyMs = 50, lastCheck = 1000, failCount = 1),
        )
        val speed = mapOf(
            "b:a" to SpeedResult("b:a", api = "https://your-api.example/b:a", apiMs = 900, ttfbMs = 900, testedAt = 1500), // 比 health 旧
            "b:b" to SpeedResult("b:b", api = "https://your-api.example/b:b", apiMs = 30, ttfbMs = 70, testedAt = 3000),  // 比 health 新
            "b:c" to SpeedResult("b:c", api = "https://your-api.example/b:c", testedAt = 3000),                            // 没有 health，测不通
            "b:x" to SpeedResult("b:x", apiMs = 1, ttfbMs = 1, testedAt = 3000),                                           // 源已经不在了
        )
        val m = SpeedMerge.merge(health, speed, s).associateBy { it.id }
        assertEquals("旧测速结果不覆盖新的测速记录", 50L, m["b:a"]!!.latencyMs)
        assertEquals(100L, m["b:b"]!!.latencyMs); assertEquals(3000L, m["b:b"]!!.lastCheck); assertEquals("失败计数保留", 1, m["b:b"]!!.failCount)
        assertEquals(-1L, m["b:c"]!!.latencyMs); assertEquals(3000L, m["b:c"]!!.lastCheck); assertTrue(m["b:c"]!!.builtIn)
        assertFalse(m.containsKey("b:x"))
        assertEquals("没有测速结果 → 原样", health, SpeedMerge.merge(health, emptyMap(), s))
        // 地址改了：结果作废
        val moved = s.map { if (it.id == "b:b") it.copy(api = "https://your-api.example/other") else it }
        assertEquals(50L, SpeedMerge.merge(health, speed, moved).first { it.id == "b:b" }.latencyMs)
    }

    @Test fun speedPolicy() {
        val h = 3600_000L
        assertTrue(SpeedPolicy.shouldBackground(10 * h, 0))
        assertFalse(SpeedPolicy.shouldBackground(10 * h, 5 * h))
        assertTrue(SpeedPolicy.shouldBackground(10 * h, 4 * h))
        assertTrue(SpeedPolicy.shouldBackground(1 * h, 4 * h))
        assertEquals("v/720.m3u8", SpeedPolicy.firstEntry("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\n v/720.m3u8 \n"))
        assertTrue(SpeedPolicy.isMaster("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\nx.m3u8"))
        assertEquals("https://a.example/p/v/seg0.ts", SpeedPolicy.resolveRel("https://a.example/p/index.m3u8", "v/seg0.ts"))
        assertEquals("https://b.example/s.ts", SpeedPolicy.resolveRel("https://a.example/p/index.m3u8", "https://b.example/s.ts"))
    }
}
