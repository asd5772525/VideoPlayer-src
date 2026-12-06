package com.vplayer.app

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.vplayer.app.data.config.PlayerDefaults
import com.vplayer.app.data.model.Episode
import com.vplayer.app.data.model.PlayLine
import com.vplayer.app.data.net.MediaPrewarm
import com.vplayer.app.data.net.NetSnapshot
import com.vplayer.app.data.prefs.settingsFrom
import com.vplayer.app.download.DownloadConcurrency
import com.vplayer.app.player.DecodeMode
import com.vplayer.app.player.DecodePolicy
import com.vplayer.app.player.EpisodeCheck
import com.vplayer.app.player.Failover
import com.vplayer.app.player.HoldSeek
import com.vplayer.app.player.StallWatchdog
import com.vplayer.app.player.StartupTuning
import com.vplayer.app.player.engine.PlaybackProfiles
import com.vplayer.app.update.RangePlan
import com.vplayer.app.update.RangeState
import com.vplayer.app.util.DiagInput
import com.vplayer.app.util.ErrKind
import com.vplayer.app.util.FriendlyError
import com.vplayer.app.util.PlaybackDiag
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * v1.5.2 纯逻辑：起播提速（加载参数 / 低码率起步 / 预热 / 起播显示）、解码方式与软解兜底、
 * 换线计时（虚拟时钟）、「该集不存在」、下载并发数、安装包分段下载的进度文件。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class V152Test {
    private val repo: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "scripts/branding.py").isFile }

    // ---------------- 1. 起播提速 ----------------

    @Test fun startup_loadControlAndAbrStartLow() {
        // 默认「均衡」：缓冲约 1 秒就起播、卡顿后约 2 秒恢复
        val b = PlaybackProfiles.BALANCED
        assertEquals(StartupTuning.START_MS, b.startMs)
        assertEquals(StartupTuning.REBUFFER_MS, b.rebufferMs)
        assertEquals("默认预设是均衡", "balanced", PlaybackProfiles.of(com.vplayer.app.data.prefs.AppSettings()).id)
        assertTrue("极速更短", PlaybackProfiles.FAST.startMs <= 1000 && PlaybackProfiles.FAST.rebufferMs <= 2000)
        // 初始带宽估计保守：常见的 4 档（0.4 / 1.2 / 2.5 / 5 Mbps）第一片选最低档
        val ladder = listOf(2_500_000L, 400_000L, 5_000_000L, 1_200_000L)
        assertEquals(1, StartupTuning.initialPick(ladder))
        assertTrue(StartupTuning.INITIAL_BITRATE in 300_000L..1_000_000L)
        // 网速学到 4 Mbps 后：可用 3 Mbps → 选 2.5 Mbps
        assertEquals(0, StartupTuning.initialPick(ladder, 4_000_000L))
        // 都超过预算 → 最低档；空列表 → -1
        assertEquals(1, StartupTuning.initialPick(ladder, 100_000L))
        assertEquals(-1, StartupTuning.initialPick(emptyList()))
        assertTrue("网速够时比默认（10 秒）更早升档", StartupTuning.MIN_QUALITY_INCREASE_MS < 10_000)
        // PlayerManager 真的用了这些参数
        val pm = File(repo, "app/src/main/java/com/vplayer/app/player/PlayerManager.kt").readText()
        assertTrue(pm.contains("setInitialBitrateEstimate(StartupTuning.INITIAL_BITRATE)"))
        assertTrue(pm.contains("AdaptiveTrackSelection.Factory("))
        assertTrue("缓冲上限仍按内存", pm.contains("setTargetBufferBytes(targetBufferBytes)"))
    }

    @Test fun startup_prewarmOriginAndWindow() {
        MediaPrewarm.clearForTest()
        assertEquals("https://cdn.your-api.example:443/", MediaPrewarm.origin("https://cdn.your-api.example/v/1/index.m3u8?t=1"))
        assertEquals("http://127.0.0.1:8765/", MediaPrewarm.origin("http://127.0.0.1:8765/media/hls/index.m3u8"))
        assertNull("本地文件不预热", MediaPrewarm.origin("/data/user/0/x/index.m3u8"))
        assertNull(MediaPrewarm.origin("file:///sdcard/a.mp4"))
        val o = "https://cdn.your-api.example:443/"
        assertTrue(MediaPrewarm.due(o, 1_000))
        assertFalse("60 秒内同一主机只预热一次", MediaPrewarm.due(o, 30_000))
        assertTrue(MediaPrewarm.due(o, 62_000))
        assertEquals("没有预热记录", "—", MediaPrewarm.label("https://cdn.your-api.example/a.m3u8"))
        // 播放页：打开 / 选集时预热这一集的主机
        val vm = File(repo, "app/src/main/java/com/vplayer/app/ui/player/PlayerViewModel.kt").readText()
        assertTrue(vm.contains("MediaPrewarm.warm(u, c.player.prewarmClient()"))
    }

    private fun snap() = NetSnapshot(15, 18, 60, 70, 120, 140, 1_300_000, 900_000, 5_000_000, 12, 11, 1, 2, "h2", "seg.example", "")

    @Test fun diag_decoderPrewarmAndTtff() {
        val d = DiagInput("ExoPlayer", true, snap(), 1_300_000, 12_500, 40, "https://seg.your-api.example/v/index.m3u8",
            false, "均衡", 850, 300, decodeMode = "自动", videoDecoder = DecodePolicy.label("c2.qti.avc.decoder", false),
            audioDecoder = DecodePolicy.label("ffmpegLib", null), prewarm = "DNS 12 ms · 连接 48 ms")
        val rows = PlaybackDiag.rows(d).toMap()
        assertEquals("自动", rows["解码方式"])
        assertEquals("c2.qti.avc.decoder · 硬解", rows["视频解码"])
        assertEquals("FFmpeg · 软解", rows["音频解码"])
        assertEquals("DNS 12 ms · 连接 48 ms", rows["预热"])
        assertEquals("850 ms（解析 300 ms）", rows["起播"])
        // 首帧还没出来：显示已经等了多久（v1.5.1 截图里是「—」）
        assertEquals("等待首帧 3.2 秒（解析 300 ms）", PlaybackDiag.rows(d.copy(ttffMs = 0, ttffWaitMs = 3_240)).toMap()["起播"])
        assertEquals("—", PlaybackDiag.rows(d.copy(ttffMs = 0, resolveMs = 0)).toMap()["起播"])
        // 旧的调用方式（不传新字段）不多出空行
        val old = PlaybackDiag.rows(DiagInput("IJK", false, snap(), -1, 0, 0, "", false, "", 0, 0)).toMap()
        assertFalse(old.containsKey("视频解码") || old.containsKey("预热") || old.containsKey("解码方式"))
        assertTrue(PlaybackDiag.text(d, "App 1.5.2").contains("视频解码：c2.qti.avc.decoder · 硬解"))
    }

    @Test fun diag_requestCountNeverBelowFinished() {
        // 换集清零时还在进行的请求结束后只记了「成功」：以前显示「0 次 · 成功 1」
        val st = com.vplayer.app.data.net.NetStats()
        st.onOk(); st.onFailure("HTTP 404")
        assertEquals(2, st.snapshot().requests)
        st.reset(); st.onRequest(); st.onRequest(); st.onOk()
        assertEquals(2, st.snapshot().requests)
        // 同格式换集时 ExoPlayer 复用解码器（不再回调 Initialized）：加载新地址时不能清空解码器名字
        val eng = File(repo, "app/src/main/java/com/vplayer/app/player/engine/PlayerEngine.kt").readText()
        assertFalse(eng.contains("pm.clearDecoders()"))
    }

    // ---------------- 2. 解码方式 / 软解兜底 ----------------

    private data class Codec(val name: String, val sw: Boolean, val hw: Boolean)
    private val codecs = listOf(
        Codec("c2.android.hevc.decoder", true, false), Codec("c2.qti.hevc.decoder", false, true),
        Codec("OMX.google.hevc.decoder", true, false), Codec("c2.mtk.hevc.decoder", false, true),
    )

    @Test fun decode_modesOrderAndExtension() {
        assertEquals(listOf("auto", "hw", "sw"), DecodeMode.entries.map { it.id })
        assertEquals(listOf("自动", "硬解优先", "软解优先"), DecodeMode.entries.map { it.label })
        assertEquals(DecodeMode.AUTO, DecodeMode.of(null)); assertEquals(DecodeMode.AUTO, DecodeMode.of("?"))
        assertEquals(DecodeMode.SW, DecodeMode.of(" SW "))
        // 扩展（FFmpeg）：软解优先 = PREFER（先用），其它 = ON（系统解码器都不行才用）；三种都开解码器回退
        assertEquals(DecodePolicy.EXT_ON, DecodePolicy.extensionMode(DecodeMode.AUTO))
        assertEquals(DecodePolicy.EXT_ON, DecodePolicy.extensionMode(DecodeMode.HW))
        assertEquals(DecodePolicy.EXT_PREFER, DecodePolicy.extensionMode(DecodeMode.SW))
        assertEquals(1, DecodePolicy.EXT_ON); assertEquals(2, DecodePolicy.EXT_PREFER) // = DefaultRenderersFactory 常量
        assertTrue(DecodeMode.entries.all { DecodePolicy.decoderFallback(it) })
        // 排序：稳定，同类保持系统顺序
        fun names(m: DecodeMode) = DecodePolicy.order(codecs, m, { it.sw }, { it.hw }).map { it.name }
        assertEquals(listOf("c2.qti.hevc.decoder", "c2.mtk.hevc.decoder", "c2.android.hevc.decoder", "OMX.google.hevc.decoder"), names(DecodeMode.AUTO))
        assertEquals(names(DecodeMode.AUTO), names(DecodeMode.HW))
        assertEquals(listOf("c2.android.hevc.decoder", "OMX.google.hevc.decoder", "c2.qti.hevc.decoder", "c2.mtk.hevc.decoder"), names(DecodeMode.SW))
        // 「自动」硬解失败 → 换软解重试一次；网络错误 / 已经是软解 / 其它模式不重试
        assertTrue(DecodePolicy.shouldSoftRetry(DecodeMode.AUTO, 4001, false))   // DECODER_INIT_FAILED
        assertTrue(DecodePolicy.shouldSoftRetry(DecodeMode.AUTO, 4003, false))   // DECODING_FAILED
        assertTrue(DecodePolicy.shouldSoftRetry(DecodeMode.AUTO, 5001, false))   // AUDIO_TRACK_INIT_FAILED（例如 AC3 直通失败）
        assertFalse(DecodePolicy.shouldSoftRetry(DecodeMode.AUTO, 4001, true))
        assertFalse(DecodePolicy.shouldSoftRetry(DecodeMode.AUTO, 2001, false))
        assertFalse(DecodePolicy.shouldSoftRetry(DecodeMode.HW, 4001, false))
        assertFalse(DecodePolicy.shouldSoftRetry(DecodeMode.SW, 4001, false))
        // 诊断标签
        assertTrue(DecodePolicy.isSoftwareName("OMX.google.h264.decoder") && DecodePolicy.isSoftwareName("c2.android.avc.decoder"))
        assertTrue(DecodePolicy.isSoftwareName("ffmpegLib"))
        assertFalse(DecodePolicy.isSoftwareName("c2.exynos.h264.decoder"))
        assertEquals("—", DecodePolicy.label("", null))
        assertEquals("c2.android.avc.decoder · 软解", DecodePolicy.label("c2.android.avc.decoder", null))
        assertEquals("按 MediaCodecInfo 为准", "c2.vendor.x · 软解", DecodePolicy.label("c2.vendor.x", true))
    }

    @Test fun decode_settingMigrationAndWiring() {
        val d = PlayerDefaults()
        assertEquals("auto", settingsFrom(mutablePreferencesOf(), d).decodeMode)
        assertEquals("以前关掉硬件解码 → 软解优先", "sw", settingsFrom(mutablePreferencesOf(booleanPreferencesKey("hw_decode") to false), d).decodeMode)
        assertEquals("sw", settingsFrom(mutablePreferencesOf(), d.copy(hwDecode = false)).decodeMode)
        assertEquals("hw", settingsFrom(mutablePreferencesOf(stringPreferencesKey("decode_mode") to "hw",
            booleanPreferencesKey("hw_decode") to false), d).decodeMode)
        assertEquals("auto", settingsFrom(mutablePreferencesOf(stringPreferencesKey("decode_mode") to "bogus"), d).decodeMode)
        val pm = File(repo, "app/src/main/java/com/vplayer/app/player/PlayerManager.kt").readText()
        assertTrue(pm.contains(".setExtensionRendererMode(DecodePolicy.extensionMode(mode))"))
        assertTrue(pm.contains(".setEnableDecoderFallback(DecodePolicy.decoderFallback(mode))"))
        assertTrue(pm.contains("onVideoDecoderInitialized") && pm.contains("onAudioDecoderInitialized"))
        // 预编译的 FFmpeg 扩展：和 Media3 同一小版本；R8 保留反射创建的渲染器
        val gradle = File(repo, "app/build.gradle.kts").readText()
        val media3 = Regex("val media3 = \"(\\d+\\.\\d+)\\.\\d+\"").find(gradle)!!.groupValues[1]
        val ff = Regex("org\\.jellyfin\\.media3:media3-ffmpeg-decoder:(\\d+\\.\\d+)\\.\\d+\\+\\d+").find(gradle)!!.groupValues[1]
        assertEquals("FFmpeg 扩展和 Media3 必须同一小版本", media3, ff)
        assertTrue(File(repo, "app/proguard-rules.pro").readText().contains("androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer"))
        val readme = File(repo, "README.md").readText()
        assertTrue("README 写明 FFmpeg 扩展的许可", readme.contains("GPL") && readme.contains("media3-ffmpeg-decoder"))
        // 设置页有「解码方式」一行，「硬件解码」开关去掉了
        val ui = File(repo, "app/src/main/java/com/vplayer/app/ui/settings/SettingsScreen.kt").readText()
        assertTrue(ui.contains("OptionRow(\"解码方式\"") && !ui.contains("SwitchRow(\"硬件解码\""))
        // 文案短：每个选项 ≤ 4 个字，说明 ≤ 12 个字
        assertTrue(DecodeMode.entries.all { it.label.length <= 4 && it.hint.length <= 12 })
    }

    // ---------------- 4. 换线计时（虚拟时钟）----------------

    private fun ep(n: Int) = (1..n).map { Episode("第${it}集", "https://your-api.example/v/$it.m3u8") }
    private val lines3 = listOf(PlayLine("线路一", ep(12)), PlayLine("线路二", ep(12)), PlayLine("线路三", ep(12)))

    /**
     * 和 PlayerViewModel.ticker() 同样的循环：每 500ms 看一次，一直卡着 → StallWatchdog 满 8 秒 → 按 Failover.nextLine 换线
     * （换线后 reset，下一条线路重新等满 8 秒）；没有可换的就停在错误页，之后不再换。时间全部是虚拟的。
     */
    @Test fun lineSwitch_waitsIntervalBetweenLines_andStopsAfterLast() = runTest {
        val switches = mutableListOf<Pair<Long, Int>>()
        var gaveUpAt = -1L
        val watchdog = StallWatchdog(HoldSeek.STALL_FAILOVER_MS) { testScheduler.currentTime }
        val tried = mutableSetOf<Int>()
        var line = 0
        val job = launch {
            while (true) {
                delay(500)
                if (gaveUpAt >= 0) continue          // 错误页：不再卡顿检测（ViewModel 里 st0.error != null）
                if (watchdog.update(stalled = true)) {
                    tried += line
                    val next = Failover.nextLine(lines3, line, 2, tried)
                    if (next == null) gaveUpAt = testScheduler.currentTime
                    else { line = next.first; switches += testScheduler.currentTime to line; watchdog.reset() }
                }
            }
        }
        advanceTimeBy(7_999); runCurrent()
        assertTrue("8 秒之前不换线：$switches", switches.isEmpty())
        advanceTimeBy(120_000); runCurrent()
        job.cancel()
        // 第一次看到卡顿是 500ms，满 8 秒 → 8.5 秒换到线路二；reset 后下一次 tick 重新开始计时 → 再等 8.5 秒
        assertEquals(listOf(8_500L to 1, 17_000L to 2), switches)
        val gaps = (listOf(0L) + switches.map { it.first }).zipWithNext { a, b -> b - a }
        assertTrue("相邻两次换线至少隔 8 秒：$gaps", gaps.all { it >= HoldSeek.STALL_FAILOVER_MS })
        assertEquals("最后一条线路也等满 8 秒才放弃", 25_500L, gaveUpAt)
        assertEquals(setOf(0, 1, 2), tried)
    }

    @Test fun lineSwitch_clockNotTickCount() {
        // 主线程很忙、tick 间隔不均匀：按时钟算，不按次数算
        var now = 0L
        val w = StallWatchdog(8_000) { now }
        val ticks = listOf(500L, 2_500L, 2_000L, 1_500L, 1_400L)  // 累计 7.9 秒，只有 5 次 tick
        var fired = false
        for (t in ticks) { now += t; fired = fired || w.update(true) }
        assertFalse("从第一次看到卡顿起才 7.4 秒，不换线", fired)
        now += 700; assertTrue("满 8 秒换线", w.update(true))
        assertEquals("换线后重新计时", 0, w.stalledMs())
        // 中间恢复播放（不卡了）→ 清零；reset 同样清零
        now += 100; w.update(true); now += 7_000; w.update(false)
        now += 100; w.update(true); now += 7_900
        assertFalse(w.update(true)); now += 100; assertTrue(w.update(true))
        now += 100; w.update(true); now += 9_000; w.reset(); assertFalse("reset 后的第一次只开始计时", w.update(true))
        // ViewModel 用的是这个计时器，不再数 tick
        val vm = File(repo, "app/src/main/java/com/vplayer/app/ui/player/PlayerViewModel.kt").readText()
        assertTrue(vm.contains("if (stall.update(stalled))") && !vm.contains("stallMs + 500"))
    }

    // ---------------- 4. 「该集不存在」----------------

    @Test fun missingEpisode_hasItsOwnMessage() {
        val movie = listOf(PlayLine("线路一", ep(1)), PlayLine("线路二", ep(1)))
        assertEquals(-1, EpisodeCheck.missing(movie, 0, 2))
        assertEquals(-1, EpisodeCheck.missing(movie, 0, -1))
        assertNull(EpisodeCheck.missing(movie, 1, 0))
        // 这条线路没有第 10 集，另一条有 → 换过去
        val uneven = listOf(PlayLine("线路一", ep(8)), PlayLine("线路二", ep(12)))
        assertEquals(1, EpisodeCheck.missing(uneven, 0, 9))
        assertEquals("空线路上选集 → 换到有这一集的线路", 0, EpisodeCheck.missing(listOf(PlayLine("线路一", ep(8)), PlayLine("坏线路", emptyList())), 1, 0))
        val e = FriendlyError.noEpisode(EpisodeCheck.detail(1, 2))
        assertEquals("该集不存在", e.title)
        assertTrue("不是「解析失败」", e.title != ErrKind.PARSE.title && e.kind != ErrKind.PARSE)
        assertEquals("这部片子共 1 集，没有第 3 集", e.detail)
        assertTrue("重试没有意义", e.noRetry)
        assertTrue(e.hint.length <= 12)
        assertEquals("这部片子还没有可播放的集数", EpisodeCheck.detail(0, 0))
        // 普通错误不受影响
        assertEquals("解析失败", FriendlyError(ErrKind.PARSE, "x").title)
        assertFalse(FriendlyError(ErrKind.PARSE, "x").noRetry)
    }

    // ---------------- 5. 下载并发数 / 安装包分段 ----------------

    @Test fun download_concurrencySettingAndCap() {
        val d = PlayerDefaults()
        assertEquals(3, settingsFrom(mutablePreferencesOf(), d).downloadConc)
        assertEquals(2, settingsFrom(mutablePreferencesOf(intPreferencesKey("download_conc") to 1), d).downloadConc)
        assertEquals(4, settingsFrom(mutablePreferencesOf(intPreferencesKey("download_conc") to 9), d).downloadConc)
        for (n in 2..4) {
            val c = DownloadConcurrency.controller(n)
            assertEquals(n, c.limit); assertEquals(n, c.max); assertFalse(c.fixed)
            repeat(10) { c.onSuccess(1_000_000); assertTrue("永远不超过 $n", c.evaluate(3000) <= n) }
            c.onError(429); assertTrue("限流时减少", c.evaluate(3000) < n)
            repeat(20) { c.onSuccess(2_000_000L * (it + 1)); c.evaluate(3000) }
            assertTrue("之后最多回到 $n", c.limit in 1..n)
        }
        assertEquals(2, DownloadConcurrency.clamp(0)); assertEquals(4, DownloadConcurrency.clamp(16))
        val worker = File(repo, "app/src/main/java/com/vplayer/app/download/DownloadWorker.kt").readText()
        assertTrue(worker.contains("st.downloadConc") && worker.contains("DownloadConcurrency.controller(threads)"))
        val ui = File(repo, "app/src/main/java/com/vplayer/app/ui/settings/SettingsScreen.kt").readText()
        assertTrue(ui.contains("OptionRow(\"下载并发数\""))
    }

    @Test fun apk_rangePlanAndState() {
        assertEquals("小文件不分段", 1, RangePlan.count(300_000, 4))
        assertEquals("长度未知不分段", 1, RangePlan.count(-1, 4))
        assertEquals("关掉分段", 1, RangePlan.count(50_000_000, 1))
        assertEquals(2, RangePlan.count(3_000_000, 4))
        assertEquals(4, RangePlan.count(9_000_000, 4))
        assertEquals("最多 4 段", 4, RangePlan.count(21_000_000, 8))
        assertEquals(3, RangePlan.count(21_000_000, 3))
        val st = RangePlan.split(9_000_001, 4)
        assertEquals(4, st.ranges.size)
        assertEquals(0L, st.ranges.first().start); assertEquals(9_000_000L, st.ranges.last().end)
        assertEquals(9_000_001L, st.ranges.sumOf { it.length })
        st.ranges.zipWithNext().forEach { (a, b) -> assertEquals(a.end + 1, b.start) }
        st.ranges[1].done = 123_456; st.ranges[3].done = st.ranges[3].length
        val back = RangeState.parse(st.serialize())!!
        assertEquals(st.serialize(), back.serialize())
        assertEquals(123_456L + st.ranges[3].length, back.done())
        assertTrue(back.ranges[3].complete); assertFalse(back.ranges[1].complete)
        // 坏的进度文件 → 从头下
        assertNull(RangeState.parse(""))
        assertNull(RangeState.parse("total=100\n0 49 0\n51 99 0\n"))        // 有缺口
        assertNull(RangeState.parse("total=100\n0 49 60\n50 99 0\n"))       // done 超过段长
        assertNull(RangeState.parse("total=100\n0 49 0\n50 98 0\n"))        // 没到结尾
        assertNull(RangeState.parse("乱码"))
        // 安装前的 md5 + 签名检查还在
        val um = File(repo, "app/src/main/java/com/vplayer/app/update/UpdateManager.kt").readText()
        assertTrue(um.contains("verify = { UpdateLogic.md5Matches(it, pick.md5) }") && um.contains("UpdatePolicy.verifyApk("))
        assertTrue("分段进度文件不会被当成旧安装包删掉", um.contains("ApkDownloader.stateFile(part).name"))
    }
}
