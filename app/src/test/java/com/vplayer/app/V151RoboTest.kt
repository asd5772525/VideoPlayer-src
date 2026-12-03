package com.vplayer.app

import android.app.Application
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import org.robolectric.RuntimeEnvironment
import com.vplayer.app.data.net.Http
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * v1.5.1 播放页「没有速度」的根因和修复（Robolectric，media3 的 OkHttpDataSource 原样跑，对着本地模拟服务器）：
 * 把 HLS 的 6 个分片按 ExoPlayer 的方式（OkHttpDataSource + 带宽表作为 TransferListener）读一遍：
 * - 旧读数 DefaultBandwidthMeter.bitrateEstimate：传输不满 2 秒 / 512KB 时一直是初始估计值，和真实网速无关
 * - 新读数 Http.playerStats.meter：读的过程中就有真实速度，结束后字节数对得上
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class V151RoboTest {
    private val base = MockServerTest.base

    @Before fun setUp() {
        assumeTrue("MOCK_BASE not set", MockServerTest.reachable())
        Http.installForTest(OkHttpClient())
        MockServerTest.raw("/__reset")
    }

    @After fun tearDown() { if (MockServerTest.reachable()) MockServerTest.raw("/__reset") }

    @Test fun exoDataSource_speedIsRealtime_oldEstimateWasStale() {
        MockServerTest.ctl("rate=250")
        val ctx = RuntimeEnvironment.getApplication()
        val initial = 1_000_000L
        val bw = DefaultBandwidthMeter.Builder(ctx).setInitialBitrateEstimate(initial).build()
        val stats = Http.playerStats
        stats.reset()
        // 和 PlayerManager 一样：Http.player 客户端上的 OkHttpDataSource
        val ds = OkHttpDataSource.Factory(Http.player(5, 10)).createDataSource()
        ds.addTransferListener(bw)
        val total = AtomicLong(0)
        val maxSeen = AtomicLong(0)
        var done = false
        val t = thread {
            try {
                val buf = ByteArray(8192)
                for (i in 0 until 6) {
                    ds.open(DataSpec(Uri.parse("$base/media/hls/seg$i.ts")))
                    while (true) { val n = ds.read(buf, 0, buf.size); if (n < 0) break; total.addAndGet(n.toLong()) }
                    ds.close()
                }
            } finally { done = true }
        }
        while (!done) { maxSeen.set(maxOf(maxSeen.get(), stats.meter.bps())); Thread.sleep(40) }
        t.join()
        assertTrue("读了全部分片", total.get() > 100_000)
        assertEquals("旧读数：短传输后带宽估计仍是初始值（所以「没有速度」/ 不动）", initial, bw.bitrateEstimate)
        assertTrue("新读数：读的过程中就有真实速度 ${maxSeen.get()}", maxSeen.get() > 0)
        assertEquals(total.get(), stats.meter.totalBytes)
        assertEquals(6, stats.snapshot().ok)
        assertTrue(stats.snapshot().ttfb >= 0)
    }
}
