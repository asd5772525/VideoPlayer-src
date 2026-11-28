package com.vplayer.app

import com.vplayer.app.update.ApkDownloader
import com.vplayer.app.update.UpdateLogic
import com.vplayer.app.update.UpdatePolicy
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * v1.3.1 安装包下载：断点续传 / 每条路线重试 / 长度未知 / md5 不符，对着本地模拟服务器（sim/mock/mock_maccms.py，MOCK_BASE 未设置时跳过）。
 * 模拟服务器的 /__ctl?cut=N 会让下一次响应只发 N 字节就断开。
 */
class V131MockTest {
    private val base = System.getProperty("mock.base").orEmpty().trimEnd('/')
    private val client = OkHttpClient.Builder().connectTimeout(4, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false).build()
    private val sleeps = mutableListOf<Long>()
    private val dl = ApkDownloader(client, retries = 2, sleeper = { sleeps += it })
    private lateinit var dir: File
    private val apk by lazy { MockServerTest.raw("/media/app-update.apk") }
    private val md5 by lazy { MessageDigest.getInstance("MD5").digest(apk).joinToString("") { "%02x".format(it) } }

    @Before
    fun setUp() {
        assumeTrue("MOCK_BASE not set", MockServerTest.reachable())
        MockServerTest.raw("/__reset")
        dir = Files.createTempDirectory("upd131").toFile()
    }

    @After
    fun tearDown() {
        if (MockServerTest.reachable()) MockServerTest.raw("/__reset")
        if (::dir.isInitialized) dir.deleteRecursively()
    }

    private fun verify(f: File) = UpdateLogic.md5Matches(f, md5)

    @Test
    fun brokenDownloadResumesWithRange() = runBlocking {
        MockServerTest.ctl("cut=100000&cuts=1")
        val part = File(dir, "u.apk.part"); val dest = File(dir, "u.apk")
        val attempts = mutableListOf<ApkDownloader.Attempt>()
        val progress = mutableListOf<Pair<Long, Long>>()
        val used = dl.download(listOf("$base/media/app-update.apk"), part, dest, ::verify, { r, t -> progress += r to t }, attempts = attempts)
        assertEquals("$base/media/app-update.apk", used)
        assertArrayEquals(apk, dest.readBytes())
        assertFalse(".part 改名成正式文件", part.exists())
        assertEquals("第一次断开 → 记一次失败", 1, attempts.size)
        assertEquals(listOf(1000L), sleeps)        // 退避 1s 后重试同一路线
        val st = MockServerTest.stats()
        assertEquals("第二次带 Range 续传", 1, st["range:/media/app-update.apk"])
        assertEquals(1, st["__cut"])
        // 续传后的进度从 10 万字节开始，总长度来自 Content-Range
        assertTrue(progress.any { it.first == 100_000L && it.second == apk.size.toLong() })
        assertEquals(apk.size.toLong() to apk.size.toLong(), progress.last())
    }

    @Test
    fun partFileSurvivesAndResumesOnAnotherRoute() = runBlocking {
        // 第一条路线断 3 次（1 次 + 重试 2 次）都只给前面一点；.part 跨路线接着用，第二条路线只下剩下的
        MockServerTest.ctl("cut=50000&cuts=3")
        val part = File(dir, "u.apk.part"); val dest = File(dir, "u.apk")
        val attempts = mutableListOf<ApkDownloader.Attempt>()
        val used = dl.download(listOf("$base/media/app-update.apk?route=a", "$base/media/app-update.apk?route=b"), part, dest, ::verify, attempts = attempts)
        assertEquals("$base/media/app-update.apk?route=b", used)
        assertArrayEquals(apk, dest.readBytes())
        assertEquals(3, attempts.size)
        assertTrue(attempts.all { it.route.endsWith("route=a") })
        assertEquals(listOf(1000L, 2000L), sleeps)  // 每条路线最多重试 2 次，退避 1s、2s
        assertEquals("后 3 次请求都是续传", 3, MockServerTest.stats()["range:/media/app-update.apk"])
    }

    @Test
    fun serverIgnoringRangeRestartsFromZero() = runBlocking {
        MockServerTest.ctl("ranges=off")
        val part = File(dir, "u.apk.part").apply { writeBytes(apk.copyOf(70_000)) }
        val dest = File(dir, "u.apk")
        dl.download(listOf("$base/media/app-update.apk"), part, dest, ::verify)
        assertArrayEquals("回 200 时覆盖重写，不能把整个文件接在半截后面", apk, dest.readBytes())
    }

    @Test
    fun completePartGets416AndIsAccepted() = runBlocking {
        val part = File(dir, "u.apk.part").apply { writeBytes(apk) }
        val dest = File(dir, "u.apk")
        dl.download(listOf("$base/media/app-update.apk"), part, dest, ::verify)
        assertArrayEquals(apk, dest.readBytes())
        assertEquals(1, MockServerTest.stats()["range:/media/app-update.apk"])
    }

    @Test
    fun corruptPartIsRedownloadedAfterMd5Mismatch() = runBlocking {
        // 半截文件内容是坏的（例如上次某个镜像给了别的东西）：续传后 md5 不符 → 删掉，这条路线从头再下一次
        val part = File(dir, "u.apk.part").apply { writeBytes(ByteArray(80_000) { 7 }) }
        val dest = File(dir, "u.apk")
        val attempts = mutableListOf<ApkDownloader.Attempt>()
        dl.download(listOf("$base/media/app-update.apk"), part, dest, ::verify, attempts = attempts)
        assertArrayEquals(apk, dest.readBytes())
        assertEquals(listOf("MD5 校验失败"), attempts.map { it.error })
    }

    @Test
    fun unknownLengthShowsMegabytes() = runBlocking {
        MockServerTest.ctl("nolen=1")
        val totals = mutableSetOf<Long>()
        var lastRead = 0L
        val dest = File(dir, "u.apk")
        dl.download(listOf("$base/media/app-update.apk"), File(dir, "u.apk.part"), dest, ::verify, { r, t -> totals += t; lastRead = r })
        assertArrayEquals(apk, dest.readBytes())
        assertEquals(setOf(-1L), totals)
        assertEquals(apk.size.toLong(), lastRead)
        assertEquals("下载中 已下载 0.3 MB", UpdatePolicy.progressText(lastRead, -1))
    }

    @Test
    fun retriesThenMovesOnAnd4xxIsNotRetried() = runBlocking {
        val attempts = mutableListOf<ApkDownloader.Attempt>()
        val dest = File(dir, "u.apk")
        val routes = listOf("$base/dead/app.apk", "$base/media/missing.apk", "$base/media/sample.mp4", "$base/media/app-update.apk")
        val used = dl.download(routes, File(dir, "u.apk.part"), dest, ::verify, attempts = attempts)
        assertEquals("$base/media/app-update.apk", used)
        assertEquals(listOf("HTTP 503", "HTTP 503", "HTTP 503", "HTTP 404", "MD5 校验失败"), attempts.map { it.error })
        assertEquals(listOf(0, 1, 2, 0, 0), attempts.map { it.attempt })
        assertEquals(listOf(1000L, 2000L), sleeps)
        assertArrayEquals(apk, dest.readBytes())
    }

    @Test
    fun allRoutesFailingReportsReason() = runBlocking {
        try {
            dl.download(listOf("$base/dead/a.apk", "http://127.0.0.1:9/b.apk"), File(dir, "u.apk.part"), File(dir, "u.apk"), ::verify)
            fail("应该失败")
        } catch (e: IOException) {
            assertTrue(e.message!!, e.message!!.startsWith("所有下载地址都失败（2 条）"))
        }
        Unit
    }
}
