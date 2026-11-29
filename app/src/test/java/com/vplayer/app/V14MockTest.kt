package com.vplayer.app

import com.vplayer.app.download.AdaptiveThreads
import com.vplayer.app.download.M3u8Downloader
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

/**
 * v1.4 下载：分片失败时换同一集的其它线路补下、429 限流后重试成功。
 * 对着本地模拟服务器（sim/mock/mock_maccms.py 的 /mirror/…，MOCK_BASE 未设置时跳过）。
 */
class V14MockTest {
    private val base = MockServerTest.base
    private lateinit var dir: File

    @Before fun setUp() {
        assumeTrue("MOCK_BASE not set", MockServerTest.reachable())
        MockServerTest.setup()
        MockServerTest.raw("/__reset")
        dir = Files.createTempDirectory("dl14").toFile()
    }

    @After fun tearDown() {
        if (MockServerTest.reachable()) MockServerTest.raw("/__reset")
        if (::dir.isInitialized) dir.deleteRecursively()
    }

    private fun original(i: Int) = MockServerTest.raw("/media/hls/seg$i.ts")

    @Test fun brokenSegmentsComeFromAnotherLine() = runBlocking {
        MockServerTest.ctl("badseg=1,3")
        var asked = 0
        val d = M3u8Downloader(dir, 4, controller = AdaptiveThreads(4, 2, 6), mirrors = {
            asked++; listOf("$base/mirror/short/index.m3u8" to emptyMap(), "$base/mirror/ok/index.m3u8" to emptyMap())
        }) { _, _, _ -> }
        val idx = d.download("$base/mirror/broken/index.m3u8")
        assertEquals(2, d.mirroredSegments)
        assertEquals("只在真的有分片失败时才去取其它线路，且只取一次", 1, asked)
        (0 until 6).forEach { i -> assertArrayEquals("seg$i", original(i), File(dir, "seg_%05d.ts".format(i)).readBytes()) }
        assertTrue(idx.readText().contains("seg_00003.ts"))
        val st = MockServerTest.stats()
        assertEquals("短的（切片不一致的）线路不能拿来补分片", null, st["/mirror/short/seg3.ts"])
        assertEquals(1, st["/mirror/ok/seg1.ts"]); assertEquals(1, st["/mirror/ok/seg3.ts"])
        assertEquals("好的分片不从镜像下", null, st["/mirror/ok/seg0.ts"])
    }

    @Test fun noCompatibleMirror_failsLikeBefore() = runBlocking {
        MockServerTest.ctl("badseg=2")
        try {
            M3u8Downloader(dir, 3, mirrors = { listOf("$base/mirror/short/index.m3u8" to emptyMap()) }) { _, _, _ -> }
                .download("$base/mirror/broken/index.m3u8")
            fail("应该失败")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("404"))
        }
        // 没有 mirrors 时 404 不重试 5 次（4xx 直接失败）
        MockServerTest.raw("/__reset"); MockServerTest.ctl("badseg=2")
        runCatching { M3u8Downloader(dir, 2) { _, _, _ -> }.download("$base/mirror/broken/index.m3u8") }
        assertEquals(1, MockServerTest.stats()["/mirror/broken/seg2.ts"])
    }

    @Test fun throttled429_retriesAndFinishes() = runBlocking {
        MockServerTest.ctl("t429=3")
        val ctl = AdaptiveThreads(8, 4, 16)
        val idx = M3u8Downloader(dir, 8, controller = ctl) { _, _, _ -> }.download("$base/mirror/t429/index.m3u8")
        assertTrue(idx.exists())
        (0 until 6).forEach { i -> assertArrayEquals(original(i), File(dir, "seg_%05d.ts".format(i)).readBytes()) }
        assertEquals("0", Regex("\"t429\": \"(\\d+)\"").find(String(MockServerTest.raw("/__ctl")))?.groupValues?.get(1))
    }
}
