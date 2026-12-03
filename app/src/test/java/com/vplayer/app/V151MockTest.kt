package com.vplayer.app

import com.vplayer.app.data.net.Http
import com.vplayer.app.data.net.ThroughputMeter
import com.vplayer.app.data.net.await
import com.vplayer.app.download.AdaptiveThreads
import com.vplayer.app.download.M3u8Downloader
import com.vplayer.app.download.Mp4Downloader
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * v1.5.1 对着本地模拟服务器（MOCK_BASE 未设置时跳过）：
 * - 播放客户端的实时网速不为 0、DNS / 建连 / 首字节有记录、媒体请求不 gzip、不写 http 磁盘缓存、和 API 共用连接池
 * - 下载：分片真的并发、下载中实时速度不为 0、断点续传（M3U8 只补缺的分片；MP4 只补没完成的分块）
 * 模拟服务器的 /__ctl?rate=KB 限速、segdelay=MS 加延迟，/__stats 的 __maxconc 是同时在下的请求数峰值。
 */
class V151MockTest {
    private val base = MockServerTest.base
    /** 用 localhost（不是 127.0.0.1），这样 OkHttp 会真的做一次 DNS 解析，DNS 耗时才有值 */
    private val lbase get() = base.replace("127.0.0.1", "localhost")
    private lateinit var dir: File

    @Before fun setUp() {
        assumeTrue("MOCK_BASE not set", MockServerTest.reachable())
        Http.installForTest(OkHttpClient())
        MockServerTest.raw("/__reset")
        dir = Files.createTempDirectory("dl151").toFile()
    }

    @After fun tearDown() {
        if (MockServerTest.reachable()) MockServerTest.raw("/__reset")
        if (::dir.isInitialized) dir.deleteRecursively()
    }

    private fun original(i: Int) = MockServerTest.raw("/media/hls/seg$i.ts")

    /** 在后台线程跑 [work]，每 50ms 采样一次网速，返回见过的最大值 */
    private fun sampleWhile(meter: () -> Long, work: () -> Unit): Long {
        val max = AtomicLong(0)
        var done = false
        val t = thread { try { work() } finally { done = true } }
        while (!done) { max.set(maxOf(max.get(), meter())); Thread.sleep(50) }
        t.join()
        return max.get()
    }

    @Test fun playerClient_realtimeSpeedAndTimings() {
        MockServerTest.ctl("rate=300") // 约 300 KB/s，6 个分片约 0.35 秒
        val stats = Http.playerStats
        stats.reset()
        val player = Http.player(5, 10)
        assertNull("播放不写 OkHttp 的磁盘缓存（ExoPlayer 有自己的 SimpleCache）", player.cache)
        assertSame("和 API / 解析共用一个连接池（HTTP/2、keep-alive）", Http.client.connectionPool, player.connectionPool)
        assertSame("同一组超时复用同一个客户端，不按请求新建", player, Http.player(5, 10))
        var enc = ""
        val total = AtomicLong(0)
        val maxSeen = sampleWhile({ stats.meter.bps() }) {
            for (i in 0 until 6) player.newCall(Request.Builder().url("$lbase/media/hls/seg$i.ts").build()).execute().use { r ->
                enc = r.networkResponse?.request?.header("Accept-Encoding").orEmpty()
                total.addAndGet(r.body!!.bytes().size.toLong())
            }
        }
        assertTrue("播放中实时网速应 > 0（以前读的是带宽估计值）：$maxSeen", maxSeen > 0)
        assertTrue("限速 300KB/s，测到的不应离谱：$maxSeen", maxSeen < 3L * 1024 * 1024)
        assertEquals("媒体请求不 gzip", "identity", enc)
        val s = stats.snapshot()
        assertEquals(total.get(), s.totalBytes)
        assertEquals(6, s.requests); assertEquals(6, s.ok); assertEquals(0, s.failures)
        assertTrue("首字节有记录：${s.ttfb}", s.ttfb >= 0 && s.ttfbAvg >= 0)
        assertTrue("建连有记录（第一次连接）：${s.connect}", s.connect >= 0)
        assertTrue("DNS 有记录（localhost）：${s.dns}", s.dns >= 0)
        assertEquals("http/1.1", s.protocol)
        assertEquals("localhost", s.host)
        assertTrue(s.avgBps > 0)

        // 404 记为失败
        player.newCall(Request.Builder().url("$lbase/media/nope.ts").build()).execute().close()
        assertEquals(1, stats.snapshot().failures)

        // API 请求照常 gzip（只有媒体不要）
        val apiEnc = Http.client.newCall(Request.Builder().url("$lbase/good/api.php/provide/vod?ac=list").build()).execute().use {
            it.networkResponse?.request?.header("Accept-Encoding")
        }
        assertEquals("gzip", apiEnc)
        stats.reset()
        assertEquals(0, stats.meter.bps())
    }

    @Test fun download_segmentsRunConcurrently_andSpeedIsLive() = runBlocking {
        MockServerTest.ctl("segdelay=400&rate=150")
        val meter = ThroughputMeter(3000)
        var maxSeen = 0L
        val t0 = System.currentTimeMillis()
        val sampler = thread { while (!Thread.currentThread().isInterrupted) { maxSeen = maxOf(maxSeen, meter.bps()); try { Thread.sleep(50) } catch (e: InterruptedException) { break } } }
        val idx = M3u8Downloader(dir, 6, meter = meter) { _, _, _ -> }.download("$base/media/hls/index.m3u8")
        val took = System.currentTimeMillis() - t0
        sampler.interrupt(); sampler.join()
        assertTrue(idx.exists())
        (0 until 6).forEach { i -> assertArrayEquals(original(i), File(dir, "seg_%05d.ts".format(i)).readBytes()) }
        val st = MockServerTest.stats()
        // 每片 400ms 延迟 + 约 120ms 传输，串行要 3 秒多
        assertTrue("6 个分片应同时下载：峰值并发 ${st["__maxconc"]}", (st["__maxconc"] ?: 0) >= 4)
        assertTrue("并发下载应明显快于串行：${took}ms", took < 2200)
        assertTrue("下载中实时速度 > 0（以前要等整个分片下完）：$maxSeen", maxSeen > 0)
        assertEquals((0 until 6).sumOf { original(it).size.toLong() }, meter.totalBytes)
        // 自适应模式下同样并发（4–16，起步 8）
        MockServerTest.raw("/__reset"); MockServerTest.ctl("segdelay=300")
        val dir2 = Files.createTempDirectory("dl151b").toFile()
        try {
            M3u8Downloader(dir2, 8, controller = AdaptiveThreads.fromSetting(8, auto = true)) { _, _, _ -> }.download("$base/media/hls/index.m3u8")
            assertTrue("自适应线程也并发：${MockServerTest.stats()["__maxconc"]}", (MockServerTest.stats()["__maxconc"] ?: 0) >= 4)
        } finally { dir2.deleteRecursively() }
    }

    @Test fun download_m3u8ResumesOnlyMissingSegments() = runBlocking {
        M3u8Downloader(dir, 4) { _, _, _ -> }.download("$base/media/hls/index.m3u8")
        File(dir, "seg_00002.ts").delete(); File(dir, "seg_00004.ts").delete()
        File(dir, "seg_00005.ts.tmp").writeText("半个分片") // 上次中断留下的临时文件
        MockServerTest.raw("/__reset")
        var first = -1
        M3u8Downloader(dir, 4) { d, _, _ -> if (first < 0) first = d }.download("$base/media/hls/index.m3u8")
        val st = MockServerTest.stats()
        assertEquals("已下好的 4 个分片直接算完成", 4, first)
        assertEquals(1, st["/media/hls/seg2.ts"]); assertEquals(1, st["/media/hls/seg4.ts"])
        listOf(0, 1, 3, 5).forEach { assertNull("seg$it 不重下", st["/media/hls/seg$it.ts"]) }
        (0 until 6).forEach { i -> assertArrayEquals(original(i), File(dir, "seg_%05d.ts".format(i)).readBytes()) }
    }

    @Test fun download_mp4ResumesUnfinishedChunks() = runBlocking {
        val orig = MockServerTest.raw("/media/sample.mp4")
        val chunk = 16L * 1024
        val chunks = ((orig.size + chunk - 1) / chunk).toInt()
        MockServerTest.ctl("rate=40") // 每个 16KB 分块约 0.4 秒
        val meter = ThroughputMeter()
        withTimeoutOrNull(1000) { Mp4Downloader(dir, 2, chunk, meter = meter) { _, _ -> }.download("$base/media/sample.mp4") }
        val state = File(dir, "chunks.state")
        val doneBefore = state.readLines().filter { it.isNotBlank() }.size
        assertTrue("中断时应已完成部分分块：$doneBefore / $chunks", doneBefore in 1 until chunks)
        assertTrue("中断前速度已经记录", meter.totalBytes > 0)
        MockServerTest.raw("/__reset")
        val out = Mp4Downloader(dir, 2, chunk) { _, _ -> }.download("$base/media/sample.mp4")
        assertArrayEquals(orig, out.readBytes())
        val ranged = MockServerTest.stats()["range:/media/sample.mp4"] ?: 0
        assertEquals("续传只请求没完成的分块（+1 次探测）", chunks - doneBefore + 1, ranged)
        assertTrue(!state.exists())
    }

    @Test fun download_mp4SendsParseHeaders() = runBlocking {
        // /parse2/ 的源要求 Referer；MP4 下载以前不带解析接口的请求头
        val got = mutableListOf<String?>()
        val probe = OkHttpClient.Builder().addNetworkInterceptor { ch -> got += ch.request().header("Referer"); ch.proceed(ch.request()) }.build()
        Http.installForTest(probe)
        Mp4Downloader(dir, 2, 32L * 1024, headers = mapOf("Referer" to "https://ref.example/")) { _, _ -> }.download("$base/media/sample.mp4")
        assertTrue(got.isNotEmpty() && got.all { it == "https://ref.example/" })
        // Http.download 的请求也不 gzip
        val enc = Http.download.newCall(Request.Builder().url("$base/media/hls/seg0.ts").build()).await().use { it.networkResponse?.request?.header("Accept-Encoding") }
        assertEquals("identity", enc)
    }
}
