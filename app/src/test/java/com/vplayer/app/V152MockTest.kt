package com.vplayer.app

import com.vplayer.app.data.net.Http
import com.vplayer.app.data.net.MediaPrewarm
import com.vplayer.app.download.DownloadConcurrency
import com.vplayer.app.download.M3u8Downloader
import com.vplayer.app.update.ApkDownloader
import com.vplayer.app.update.RangeState
import com.vplayer.app.update.UpdateLogic
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/**
 * v1.5.2 对着本地模拟服务器（sim/mock/mock_maccms.py，MOCK_BASE 未设置时跳过；只有占位数据）：
 * - HLS 离线下载：按「下载并发数」同时下 2 / 3 / 4 个分片，绝不超过（服务器 /__ctl?maxconc=N 超过就回 503），分片顺序正确，
 *   暂停会打断正在下的分片，续传只补缺的
 * - 安装包：服务器支持 Range 时分 2–4 段同时下，断了只补没下完的段；不支持时退回单连接；最后都校验 md5
 * - 媒体主机预热：DNS + 连接放进播放器的连接池，播放器的第一个请求复用这条连接
 */
class V152MockTest {
    private val base = MockServerTest.base
    private lateinit var dir: File

    @Before fun setUp() {
        assumeTrue("MOCK_BASE not set", MockServerTest.reachable())
        Http.installForTest(OkHttpClient())
        MockServerTest.raw("/__reset")
        dir = Files.createTempDirectory("dl152").toFile()
    }

    @After fun tearDown() {
        if (MockServerTest.reachable()) MockServerTest.raw("/__reset")
        if (::dir.isInitialized) dir.deleteRecursively()
    }

    private fun original(i: Int) = MockServerTest.raw("/media/hls/seg$i.ts")

    private fun hls(n: Int, d: File, onProgress: (Int, Int, Long) -> Unit = { _, _, _ -> }) = runBlocking {
        M3u8Downloader(d, n, controller = DownloadConcurrency.controller(n), onProgress = onProgress).download("$base/media/hls/index.m3u8")
    }

    @Test fun hls_parallelWithinConcurrency_andOrderCorrect() {
        for (n in 2..4) {
            MockServerTest.raw("/__reset")
            // 服务器最多接受 n 个同时的请求（多了回 503）；每片延迟 300–900ms 且各不相同 → 完成顺序是乱的
            MockServerTest.ctl("maxconc=$n&segdelay=300&jitter=1")
            val d = File(dir, "n$n").apply { mkdirs() }
            val seen = mutableListOf<Int>()
            val t0 = System.currentTimeMillis()
            val idx = hls(n, d) { done, _, _ -> synchronized(seen) { seen += done } }
            val took = System.currentTimeMillis() - t0
            val st = MockServerTest.stats()
            assertNull("并发 $n：从来没有超过服务器的 $n 个连接上限（503 次数 ${st["__over"]}）", st["__over"])
            assertEquals("并发 $n：真的同时下了 $n 个", n, st["__maxconc"])
            (0 until 6).forEach { i -> assertArrayEquals("分片 $i 内容", original(i), File(d, "seg_%05d.ts".format(i)).readBytes()) }
            val listed = idx.readLines().filter { it.isNotBlank() && !it.startsWith("#") }
            assertEquals("播放列表里的分片顺序和原来一样", (0 until 6).map { "seg_%05d.ts".format(it) }, listed)
            assertEquals("进度从 0 到 6 每个都报过", (0..6).toList(), seen.toSortedSet().toList())
            // 串行：6 片延迟合计 300×(1+3+2+1+3+2)=3.6 秒；并发应明显更快
            assertTrue("并发 $n 比串行快：${took}ms", took < 3_300)
            println("v152 hls conc=$n took=${took}ms maxconc=${st["__maxconc"]}")
        }
    }

    @Test fun hls_pauseInterruptsInFlight_thenResumesMissingOnly() {
        // 约 8KB/s：每片 17KB 要 2 秒多；600ms 时「暂停」（取消协程）
        MockServerTest.ctl("rate=8")
        val t0 = System.currentTimeMillis()
        val r = runBlocking { withTimeoutOrNull(600) { M3u8Downloader(dir, 3, controller = DownloadConcurrency.controller(3)) { _, _, _ -> }.download("$base/media/hls/index.m3u8") } }
        val stopMs = System.currentTimeMillis() - t0
        assertNull("被暂停", r)
        assertTrue("正在下的分片被打断，不等它下完（${stopMs}ms）", stopMs < 1_500)
        assertTrue("暂停时没有一片下完", (0 until 6).none { File(dir, "seg_%05d.ts".format(it)).exists() })
        val before = MockServerTest.stats()
        assertTrue("暂停前 3 个分片同时在下：${before["__maxconc"]}", (before["__maxconc"] ?: 0) == 3)
        MockServerTest.raw("/__reset")
        val idx = hls(3, dir)
        (0 until 6).forEach { i -> assertArrayEquals(original(i), File(dir, "seg_%05d.ts".format(i)).readBytes()) }
        assertTrue(idx.exists())
        assertTrue("没有残留的 .tmp", dir.listFiles()!!.none { it.name.endsWith(".tmp") })
    }

    // ---------------- 安装包分段下载 ----------------

    private val client = OkHttpClient.Builder().connectTimeout(4, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false).build()
    private val big by lazy { MockServerTest.raw("/big/app.apk") }
    private val bigMd5 by lazy { String(MockServerTest.raw("/big/app.md5")).trim() }
    private fun verify(f: File) = UpdateLogic.md5Matches(f, bigMd5)

    @Test fun apk_multiRangeWhenServerSupportsRange() = runBlocking {
        big; MockServerTest.raw("/__reset")
        MockServerTest.ctl("rate=3000") // 每个连接约 3MB/s：9MB 单连接约 3 秒
        val dl = ApkDownloader(client, retries = 2, sleeper = {})
        val part = File(dir, "u.apk.part"); val dest = File(dir, "u.apk")
        val progress = mutableListOf<Pair<Long, Long>>()
        val t0 = System.currentTimeMillis()
        dl.download(listOf("$base/big/app.apk"), part, dest, ::verify, { r, t -> synchronized(progress) { progress += r to t } })
        val took = System.currentTimeMillis() - t0
        assertArrayEquals(big, dest.readBytes())
        assertEquals("9MB 分 4 段", 4, dl.lastRanges)
        val st = MockServerTest.stats()
        assertEquals("第一个请求（200）当第一段，其余 3 段是 Range 请求", 3, st["range:/big/app.apk"])
        assertEquals(4, st["/big/app.apk"])
        assertEquals("4 个连接同时在下", 4, st["__maxconc"])
        assertFalse(part.exists()); assertFalse("进度文件删掉了", ApkDownloader.stateFile(part).exists())
        assertEquals(big.size.toLong() to big.size.toLong(), progress.last())
        assertTrue("进度不倒退", progress.zipWithNext().all { (a, b) -> b.first >= a.first })
        println("v152 apk 4 ranges took=${took}ms")
    }

    @Test fun apk_brokenRangeResumesOnlyThatRange() = runBlocking {
        big; MockServerTest.raw("/__reset")
        // 第一个响应（200，第一段）只发 50 万字节就断开；另外 3 段正常
        MockServerTest.ctl("cut=500000&cuts=1")
        val attempts = mutableListOf<ApkDownloader.Attempt>()
        val sleeps = mutableListOf<Long>()
        val dl = ApkDownloader(client, retries = 2, sleeper = { sleeps += it })
        val part = File(dir, "u.apk.part"); val dest = File(dir, "u.apk")
        dl.download(listOf("$base/big/app.apk"), part, dest, ::verify, attempts = attempts)
        assertArrayEquals(big, dest.readBytes())
        assertEquals("断了一次", 1, attempts.size)
        assertEquals(listOf(1000L), sleeps)
        val st = MockServerTest.stats()
        assertEquals("续传只补第一段剩下的：3 段 + 1 次续传", 4, st["range:/big/app.apk"])
        assertEquals(5, st["/big/app.apk"])
    }

    @Test fun apk_stateSurvivesCancel_andNewDownloaderResumes() = runBlocking {
        big; MockServerTest.raw("/__reset")
        MockServerTest.ctl("rate=1000") // 每段 2.25MB 约 2.3 秒；800ms 时取消（例如用户点「取消」/ 进程被杀）
        val part = File(dir, "u.apk.part"); val dest = File(dir, "u.apk")
        val r = withTimeoutOrNull(800) { ApkDownloader(client, sleeper = {}).download(listOf("$base/big/app.apk"), part, dest, ::verify) }
        assertNull(r)
        val sf = ApkDownloader.stateFile(part)
        assertTrue("取消后 .part 和进度都留着", part.exists() && sf.exists())
        val st = RangeState.parse(sf.readText())!!
        assertEquals(4, st.ranges.size)
        assertTrue("每段都下了一部分：${st.ranges.map { it.done }}", st.ranges.all { it.done > 0 && !it.complete })
        val had = st.done()
        MockServerTest.raw("/__reset")
        val reads = mutableListOf<Long>()
        // 新的下载器（相当于重新打开 App）：按进度续传，换一条路线也行（同一个文件）
        ApkDownloader(client, sleeper = {}).download(listOf("$base/big/app.apk?route=b"), part, dest, ::verify, { rd, _ -> reads += rd })
        assertArrayEquals(big, dest.readBytes())
        assertTrue("从已下载的 $had 字节接着下", reads.first() >= had)
        assertEquals("4 段各续传一次，不再从头请求", 4, MockServerTest.stats()["range:/big/app.apk"])
        assertNull(MockServerTest.stats()["/big/app.apk"]?.takeIf { it > 4 })
    }

    @Test fun apk_serverWithoutRangeFallsBackToSingle() = runBlocking {
        big; MockServerTest.raw("/__reset")
        // 服务器声明 Accept-Ranges 但其实不按 Range 回（总是 200 + 整个文件）
        MockServerTest.ctl("ranges=off")
        val attempts = mutableListOf<ApkDownloader.Attempt>()
        val dl = ApkDownloader(client, retries = 2, sleeper = {})
        val part = File(dir, "u.apk.part"); val dest = File(dir, "u.apk")
        dl.download(listOf("$base/big/app.apk"), part, dest, ::verify, attempts = attempts)
        assertArrayEquals(big, dest.readBytes())
        assertEquals("改成单连接", 1, dl.lastRanges)
        assertTrue(attempts.single().error.contains("不支持分段"))
        assertFalse(ApkDownloader.stateFile(part).exists())
        // 长度未知（没有 Content-Length）：直接单连接
        MockServerTest.raw("/__reset"); MockServerTest.ctl("nolen=1")
        val dest2 = File(dir, "u2.apk")
        val dl2 = ApkDownloader(client, sleeper = {})
        dl2.download(listOf("$base/big/app.apk"), File(dir, "u2.apk.part"), dest2, ::verify)
        assertArrayEquals(big, dest2.readBytes())
        assertEquals(1, dl2.lastRanges)
        assertNull(MockServerTest.stats()["range:/big/app.apk"])
    }

    @Test fun apk_md5StillCheckedAfterMultiRange() = runBlocking {
        big; MockServerTest.raw("/__reset")
        val attempts = mutableListOf<ApkDownloader.Attempt>()
        val part = File(dir, "u.apk.part"); val dest = File(dir, "u.apk")
        try {
            ApkDownloader(client, sleeper = {}).download(listOf("$base/big/app.apk"), part, dest, { UpdateLogic.md5Matches(it, "0".repeat(32)) }, attempts = attempts)
            org.junit.Assert.fail("md5 不符应该失败")
        } catch (e: java.io.IOException) {
            assertTrue(e.message!!.contains("MD5"))
        }
        assertFalse("md5 不符：删掉，不安装", dest.exists() || part.exists() || ApkDownloader.stateFile(part).exists())
        assertEquals(listOf("MD5 校验失败"), attempts.map { it.error })
    }

    // ---------------- 媒体主机预热 ----------------

    @Test fun prewarm_connectionIsReusedByPlayer() = runBlocking {
        MediaPrewarm.clearForTest()
        val lbase = base.replace("127.0.0.1", "localhost")
        val player = Http.player(5, 10)
        player.connectionPool.evictAll()
        Http.playerStats.reset()
        val r = MediaPrewarm.warm("$lbase/media/hls/index.m3u8", player)
        assertNotNull(r); assertTrue(r!!.ok)
        assertEquals("localhost", r.host)
        assertEquals("预热不算进播放统计", 0, Http.playerStats.snapshot().requests)
        assertEquals("连接留在池里", 1, player.connectionPool.idleConnectionCount())
        assertNull("60 秒内不重复预热", MediaPrewarm.warm("$lbase/media/hls/seg0.ts", player))
        // 播放器的第一个分片请求：DNS 已缓存、连接复用 → 没有新建连接
        player.newCall(Request.Builder().url("$lbase/media/hls/seg0.ts").build()).execute().use { it.body!!.bytes() }
        assertEquals("复用了预热的连接", 1, player.connectionPool.connectionCount())
        assertEquals("播放统计里没有建连（-1 = 没有）", -1L, Http.playerStats.snapshot().connect)
        assertTrue(MediaPrewarm.label("$lbase/media/hls/seg1.ts").startsWith("DNS "))
        assertEquals("别的主机不显示", "—", MediaPrewarm.label("https://other.your-api.example/a.m3u8"))
    }
}
