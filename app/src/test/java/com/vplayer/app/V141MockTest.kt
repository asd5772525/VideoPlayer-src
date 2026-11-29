package com.vplayer.app

import com.vplayer.app.data.cms.SourceSpeedTester
import com.vplayer.app.data.cms.SpeedMerge
import com.vplayer.app.data.cms.SpeedStore
import com.vplayer.app.data.cms.SpeedTestRunner
import com.vplayer.app.data.config.ConfigLoader
import com.vplayer.app.data.config.ConfigRoute
import com.vplayer.app.data.config.OkHttpConfigFetcher
import com.vplayer.app.data.config.RemoteConfigRepository
import com.vplayer.app.data.config.SyncResult
import com.vplayer.app.data.model.ParseApi
import com.vplayer.app.data.model.Source
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * v1.4.1 对着本地模拟服务器（sim/mock/mock_maccms.py 的 /cfg/… 与 /good /slow /dead /pagesrc /badplay；MOCK_BASE 未设置时跳过）：
 * 真实 OkHttp 读取远程配置（ETag / 304 / 坏配置 / 慢路线换下一组），App 内测速排序与存储。
 */
class V141MockTest {
    private val base = MockServerTest.base
    private lateinit var dir: File
    private val bakedText = """{"configVersion": 1, "revision": 1, "sources": [{"key":"b","name":"内置源","api":"https://your-api.example/b"}]}"""
    private val client = OkHttpClient()

    @Before fun setUp() {
        assumeTrue("MOCK_BASE not set", MockServerTest.reachable())
        MockServerTest.setup()
        MockServerTest.raw("/__reset")
        dir = Files.createTempDirectory("rc141m").toFile()
    }

    @After fun tearDown() {
        if (MockServerTest.reachable()) MockServerTest.raw("/__reset")
        if (::dir.isInitialized) dir.deleteRecursively()
    }

    private fun repo(vararg routes: ConfigRoute, fetcher: OkHttpConfigFetcher = OkHttpConfigFetcher(base = { client })) =
        RemoteConfigRepository(dir, ConfigLoader.parse(bakedText), bakedText, fetcher, { routes.toList() })

    private fun route(kind: String, group: String = "domain", fresh: Boolean = true) = ConfigRoute("$base/cfg/$kind/config.json", group, fresh)

    @Test fun configSync_etag304_revisionChange_rejectsBroken() = runBlocking {
        val r = repo(route("good"))
        val changes = mutableListOf<Long>()
        val job = launch(start = CoroutineStart.UNDISPATCHED) { r.changes.collect { changes += it } }
        assertEquals(SyncResult.Updated(5, "$base/cfg/good/config.json"), r.sync(force = true))
        assertEquals("远程源r5", r.config.value.sources.first().name)
        assertEquals(45, r.config.value.player.bufferSeconds)
        // 同一个 ETag → 304
        assertEquals(SyncResult.Unchanged(5), r.sync(force = true))
        // 后台保存了新 revision
        MockServerTest.ctl("cfgrev=6")
        assertEquals(SyncResult.Updated(6, "$base/cfg/good/config.json"), r.sync(force = true))
        assertEquals("远程源r6", r.config.value.sources.first().name)
        yield()
        assertEquals(listOf(5L, 6L), changes)
        assertEquals(3, MockServerTest.stats()["/cfg/good/config.json"])

        // 坏的：HTML 错误页 / 截断的 JSON / 仓库空模板 —— 都拒绝，配置不变
        for (k in listOf("html", "broken", "empty")) {
            val res = repo(route(k)).let { rr -> rr.sync(force = true).also { assertEquals(k, 6L, rr.config.value.effectiveRevision) } }
            assertTrue("$k → $res", res is SyncResult.Failed)
        }
        // 后台明确保存的空列表（revision 更新）→ 接受
        MockServerTest.ctl("cfgrev=7")
        val e = repo(route("emptyrev"))
        assertEquals(SyncResult.Updated(7, "$base/cfg/emptyrev/config.json"), e.sync(force = true))
        assertTrue(e.config.value.sources.isEmpty())
        job.cancel()
    }

    @Test fun slowRouteTimesOut_nextGroupUsed() = runBlocking {
        val quick = OkHttpConfigFetcher(base = { client }, connectMs = 1000, readMs = 1000, callMs = 1500)
        val r = repo(route("slow"), route("html", "raw", false), route("good", "jsdelivr", false), fetcher = quick)
        val t0 = System.currentTimeMillis()
        val res = r.sync(force = true)
        assertEquals(SyncResult.Updated(5, "$base/cfg/good/config.json"), res)
        assertTrue("不等慢路线 5 秒", System.currentTimeMillis() - t0 < 4500)
    }

    // ---------------- App 内测速 ----------------
    private fun src(name: String, order: Int) = Source("b:$name", name, "$base/$name/api.php/provide/vod", "json", true, order = order)

    @Test fun speedTest_orderingParseAndStore() = runBlocking {
        val parse = ParseApi("b:p", "解析", "$base/parse/?url=", "json", true, jsonPath = "url")
        val sources = listOf(src("dead", 0), src("badplay", 1), src("slow", 2), src("pagesrc", 3), src("good", 4))
        val tester = SourceSpeedTester(client = { client }, parsesFor = { s, _ -> if (s.id == "b:pagesrc") listOf(parse) else emptyList() },
            timeoutMs = 8000, concurrency = 4)
        val store = SpeedStore(File(dir, "speed/results.json"))
        val runner = SpeedTestRunner(tester, store, { sources })
        val seen = mutableListOf<String>()
        val results = tester.testAll(sources) { seen += it.id }.associateBy { it.id }
        assertEquals(5, seen.size)

        val good = results.getValue("b:good")
        assertTrue(good.ok && good.playOk); assertFalse(good.viaParse); assertTrue("kbps=${good.kbps}", good.kbps > 0)
        val pg = results.getValue("b:pagesrc")
        assertTrue("网页地址经解析接口 → 能播：${pg.error}", pg.playOk); assertTrue(pg.viaParse)
        val bp = results.getValue("b:badplay")
        assertTrue(bp.ok); assertFalse(bp.playOk); assertTrue(bp.error.startsWith("播放"))
        val dead = results.getValue("b:dead")
        assertFalse(dead.ok); assertTrue(dead.error.contains("503"))
        val slow = results.getValue("b:slow")
        assertTrue(slow.ok); assertTrue("slow ${slow.apiMs} vs good ${good.apiMs}", slow.apiMs > good.apiMs + 500)

        val order = SpeedMerge.sorted(sources, results).map { it.first.id }
        assertEquals("b:dead", order.last())
        assertEquals("b:badplay", order[order.size - 2])
        assertTrue(order.indexOf("b:good") < order.indexOf("b:slow"))

        // 存储 + 后台测速 6 小时节流
        val all = runner.runAll()
        assertEquals(5, all.size)
        assertEquals(5, store.results.value.size)
        assertTrue(runner.running.value.isEmpty())
        assertFalse("刚测过，不再后台测", runner.maybeBackground())
        val reread = SpeedStore(File(dir, "speed/results.json"))
        assertEquals(store.results.value, reread.results.value)
        // 页面上的解析：没有解析接口时报原因
        val noParse = SourceSpeedTester(client = { client }).test(src("pagesrc", 0))
        assertTrue(noParse.ok); assertFalse(noParse.playOk); assertTrue(noParse.error, noParse.error.contains("解析"))
    }
}
