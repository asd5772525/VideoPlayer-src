package com.vplayer.app

import com.vplayer.app.data.net.DohMode
import com.vplayer.app.data.net.FallbackDns
import com.vplayer.app.data.net.NetFormat
import com.vplayer.app.data.net.NetSnapshot
import com.vplayer.app.data.net.NetStats
import com.vplayer.app.data.net.ThroughputMeter
import com.vplayer.app.download.DownloadBackoff
import com.vplayer.app.download.StreamCopy
import com.vplayer.app.player.BufferSizing
import com.vplayer.app.player.RetryBackoff
import com.vplayer.app.ui.downloads.DownloadSpeedText
import com.vplayer.app.ui.player.SpeedBadgeText
import com.vplayer.app.util.DiagInput
import com.vplayer.app.util.PlaybackDiag
import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InputStream
import java.net.InetAddress
import java.net.UnknownHostException

/** v1.5.1 纯逻辑：实时网速表、网速 / 诊断文字、重试退避、缓冲大小、DoH 自动、下载写盘 */
class V151Test {

    // ---------- 实时网速 ----------

    @Test fun meterIsRealtimeAndDecaysToZero() {
        var now = 10_000L
        val m = ThroughputMeter(2000) { now }
        assertEquals("没有数据 = 0（不是猜的初始值）", 0, m.bps())
        // 1 秒内每 100ms 收到 10KB → 约 100KB/s
        repeat(10) { m.add(10 * 1024); now += 100 }
        val bps = m.bps()
        assertTrue("实时速度应在 80~120 KB/s：$bps", bps in 80 * 1024L..120 * 1024L)
        assertEquals(100 * 1024L, m.totalBytes)
        // 停止接收 2.5 秒后窗口里没有数据 → 0（以前的估计值会一直停在旧值）
        now += 2500
        assertEquals(0, m.bps())
        assertTrue("平均速度保留", m.avgBps() > 0)
        assertTrue(m.idleMs() >= 2500)
        m.reset()
        assertEquals(0, m.bps()); assertEquals(0, m.totalBytes); assertEquals(-1, m.idleMs())
    }

    @Test fun meterFirstPacketIsNotInflated() {
        var now = 0L
        val m = ThroughputMeter(2000) { now }
        m.add(64 * 1024) // 刚开始就来了一个 64KB 的包
        assertTrue("至少按 300ms 算，不会算出几十 MB/s", m.bps() <= 64 * 1024 * 1000 / 300)
    }

    @Test fun netStatsSnapshotAndReset() {
        val s = NetStats()
        s.dns.add(12); s.dns.add(20); s.connect.add(40); s.ttfb.add(90)
        s.onFailure("HTTP 404 https://cdn.media.example.com/a.ts"); s.onRetry()
        val snap = s.snapshot()
        assertEquals(20, snap.dns); assertEquals(16, snap.dnsAvg); assertEquals(40, snap.connect); assertEquals(90, snap.ttfb)
        assertEquals(1, snap.failures); assertEquals(1, snap.retries)
        s.reset()
        assertEquals(-1, s.snapshot().dns); assertEquals(0, s.snapshot().failures); assertEquals("", s.snapshot().lastError)
    }

    // ---------- 文字 ----------

    @Test fun speedTextAndBadge() {
        assertEquals("—", NetFormat.speed(-1))
        assertEquals("512 B/s", NetFormat.speed(512))
        assertEquals("300 KB/s", NetFormat.speed(300 * 1024))
        assertEquals("1.2 MB/s", NetFormat.speed((1.2 * 1048576).toLong()))
        assertNull("内核拿不到速度（系统播放器）时不显示", SpeedBadgeText.of(-1))
        assertEquals("连接中…", SpeedBadgeText.of(0))
        assertEquals("1.5 MB/s", SpeedBadgeText.of(1572864))
        assertEquals("总速度 1.0 MB/s · 2 个任务下载中", DownloadSpeedText.total(listOf(512 * 1024L, 512 * 1024L)))
        assertEquals("总速度 0 B/s · 1 个任务下载中", DownloadSpeedText.total(listOf(-5L)))
    }

    @Test fun hostsAreMaskedToTld() {
        assertEquals("***.com", NetFormat.maskHost("cdn.video.example.com"))
        assertEquals("***.cn", NetFormat.maskHost("A.B.C.CN"))
        assertEquals("***.***", NetFormat.maskHost("10.0.0.1"))
        assertEquals("***", NetFormat.maskHost("localhost"))
        assertEquals("—", NetFormat.maskHost(""))
        val t = NetFormat.maskUrls("失败 https://m3u8.secret-cdn.example.net:8443/x/index.m3u8?t=1 和 http://1.2.3.4/a.ts")
        assertFalse(t.contains("secret-cdn")); assertFalse(t.contains("1.2.3.4"))
        assertTrue(t.contains("https://***.net:8443/x/index.m3u8")); assertTrue(t.contains("http://***.***/a.ts"))
    }

    @Test fun diagRowsTextAndLog() {
        val snap = NetSnapshot(15, 18, 60, 70, 120, 140, 1_300_000, 900_000, 5 * 1048576L, 12, 11, 1, 2, "h2",
            "seg.private-cdn.example.org", "HTTP 503 https://seg.private-cdn.example.org/1.ts")
        val d = DiagInput("ExoPlayer", true, snap, 1_300_000, 12_500, 40, "https://seg.private-cdn.example.org/v/index.m3u8",
            false, "均衡", 850, 300)
        val rows = PlaybackDiag.rows(d).toMap()
        assertEquals("***.org · h2", rows["地址"])
        assertEquals("15 ms（平均 18 ms）", rows["DNS"])
        assertEquals("60 ms（平均 70 ms）", rows["建连"])
        assertEquals("120 ms（平均 140 ms）", rows["首字节"])
        assertEquals("1.2 MB/s", rows["当前速度"])
        assertEquals("12 次 · 成功 11 · 失败 1 · 重试 2", rows["请求"])
        assertEquals("12.5 秒 · 40%", rows["缓冲"])
        assertEquals("850 ms（解析 300 ms）", rows["起播"])
        val text = PlaybackDiag.text(d, "App 1.5.1")
        assertTrue(text.startsWith("【播放诊断】App 1.5.1"))
        assertFalse("复制的诊断里不能有真实主机名", text.contains("private-cdn"))
        assertTrue(text.contains("https://***.org/1.ts"))
        assertFalse(PlaybackDiag.logLine(d).contains("private-cdn"))
        // IJK：DNS / 建连 / 首字节 App 看不到，不要显示假的 0
        val ijk = PlaybackDiag.rows(d.copy(kernel = "IJK", appNetwork = false)).toMap()
        assertTrue(ijk["DNS / 建连 / 首字节"]!!.contains("IJK 内核自己联网")); assertNull(ijk["DNS"])
        assertEquals("本地文件", PlaybackDiag.rows(d.copy(isLocal = true, url = "/data/x/index.m3u8")).toMap()["地址"]!!.substringBefore(" ·"))
    }

    // ---------- 重试 / 缓冲 ----------

    @Test fun segmentRetryBackoff() {
        assertEquals(listOf(300L, 600L, 1200L, 2400L, 4000L), (1..5).map { RetryBackoff.delayMs(it, 0) })
        assertEquals("超过次数不再重试", -1, RetryBackoff.delayMs(6, 0))
        assertEquals("403 / 404 不重试，交给自动换线", -1, RetryBackoff.delayMs(1, 404))
        assertEquals(-1, RetryBackoff.delayMs(1, 403))
        assertEquals("408 / 429 / 5xx 要重试", 300, RetryBackoff.delayMs(1, 429))
        assertEquals(600, RetryBackoff.delayMs(2, 503))
        assertEquals(300, RetryBackoff.delayMs(1, 408))
        assertEquals(listOf(500L, 1000L, 2000L, 4000L, 8000L, 8000L), (0..5).map { DownloadBackoff.delayMs(it, 0) })
        assertEquals(listOf(1500L, 3000L, 6000L, 10_000L), (0..3).map { DownloadBackoff.delayMs(it, 429) })
    }

    @Test fun bufferBytesSizedToMemory() {
        assertEquals(48 shl 20, BufferSizing.targetBytes(192, false))
        assertEquals(96 shl 20, BufferSizing.targetBytes(512, false))
        assertEquals(16 shl 20, BufferSizing.targetBytes(32, false))
        assertEquals("低内存设备最多 24MB", 24 shl 20, BufferSizing.targetBytes(512, true))
        // 起播预设：均衡 = 起播 1 秒 / 卡顿恢复 2 秒（默认）；极速更短
        val b = com.vplayer.app.player.engine.PlaybackProfiles.BALANCED
        assertEquals(1000, b.startMs); assertEquals(2000, b.rebufferMs)
        assertEquals("balanced", com.vplayer.app.data.prefs.AppSettings().preset)
        assertTrue(com.vplayer.app.player.engine.PlaybackProfiles.FAST.startMs < b.startMs)
    }

    // ---------- DoH：自动 = 系统 DNS 优先，失败依次 阿里 → 腾讯 → Cloudflare ----------

    private class Fake(val ok: Boolean) : Dns {
        var calls = 0
        override fun lookup(hostname: String): List<InetAddress> {
            calls++
            if (!ok) throw UnknownHostException(hostname)
            return listOf(InetAddress.getByAddress(hostname, byteArrayOf(10, 0, 0, 2)))
        }
    }

    @Test fun dohAutoFallsBackInOrder() {
        assertEquals(listOf("auto", "off", "cloudflare", "ali", "tencent"), DohMode.entries.map { it.id })
        assertEquals(listOf("自动", "关闭", "Cloudflare", "阿里", "腾讯"), DohMode.entries.map { it.label })
        assertEquals("auto", com.vplayer.app.data.prefs.AppSettings().dohMode)
        assertEquals("https://cloudflare-dns.com/dns-query", DohMode.CLOUDFLARE.url)
        // 系统 DNS 正常：一次 DoH 都不走
        val tried = mutableListOf<DohMode>()
        FallbackDns(Fake(true), { DohMode.AUTO }, { m -> tried += m; Fake(true) }).lookup("your-api.example")
        assertTrue(tried.isEmpty())
        // 系统 DNS 失败：阿里失败 → 腾讯成功，不再试 Cloudflare
        val r = FallbackDns(Fake(false), { DohMode.AUTO }, { m -> tried += m; Fake(m == DohMode.TENCENT) }).lookup("your-api.example")
        assertEquals(1, r.size); assertEquals(listOf(DohMode.ALI, DohMode.TENCENT), tried)
        // 指定 Cloudflare：只用它
        tried.clear()
        FallbackDns(Fake(false), { DohMode.CLOUDFLARE }, { m -> tried += m; Fake(true) }).lookup("your-api.example")
        assertEquals(listOf(DohMode.CLOUDFLARE), tried)
        // 全部失败：UnknownHostException，并说明试过哪些
        try {
            FallbackDns(Fake(false), { DohMode.AUTO }, { Fake(false) }).lookup("your-api.example"); throw AssertionError("应该失败")
        } catch (e: UnknownHostException) { assertTrue(e.message!!.contains("阿里/腾讯/Cloudflare")) }
    }

    // ---------- 下载写盘：凑满 256KB 再写 ----------

    /** 模拟 OkHttp：每次 read 最多给 8KB */
    private class SmallReads(val total: Int) : InputStream() {
        var pos = 0
        override fun read(): Int = if (pos >= total) -1 else (pos++ and 0xFF)
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (pos >= total) return -1
            val n = minOf(len, 8192, total - pos)
            for (i in 0 until n) b[off + i] = ((pos + i) and 0xFF).toByte()
            pos += n
            return n
        }
    }

    @Test fun downloadWritesAreBuffered() {
        val total = 1024 * 1024 + 1000
        val writes = mutableListOf<Int>()
        val out = java.io.ByteArrayOutputStream()
        val meter = ThroughputMeter()
        var progress = 0L
        val n = StreamCopy.copy(SmallReads(total), meter, onBytes = { progress += it }) { b, len -> writes += len; out.write(b, 0, len) }
        assertEquals(total.toLong(), n); assertEquals(total.toLong(), progress); assertEquals(total.toLong(), meter.totalBytes)
        assertEquals("约 1MB / 256KB = 5 次写盘（以前是 ${total / 8192 + 1} 次）", 5, writes.size)
        assertTrue(writes.dropLast(1).all { it == StreamCopy.BUF })
        assertTrue(out.toByteArray().withIndex().all { (i, v) -> v == (i and 0xFF).toByte() })
    }
}
