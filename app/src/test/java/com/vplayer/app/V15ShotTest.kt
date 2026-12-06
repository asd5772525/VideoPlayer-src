package com.vplayer.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vplayer.app.data.cms.SpeedResult
import com.vplayer.app.data.db.HistoryEntity
import com.vplayer.app.data.model.vodKey
import com.vplayer.app.ui.components.AppIcon
import com.vplayer.app.ui.components.appName
import com.vplayer.app.ui.me.MeScreen
import com.vplayer.app.ui.nav.AppBottomBar
import com.vplayer.app.ui.player.PlayerActivity
import com.vplayer.app.ui.search.SearchScreen
import com.vplayer.app.ui.settings.SettingsScreen
import com.vplayer.app.ui.speed.SpeedTestScreen
import com.vplayer.app.ui.theme.AppTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import java.io.File
import java.io.FileOutputStream
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.util.concurrent.TimeUnit

/**
 * v1.5 JVM 界面截图（Robolectric 原生图形，没有模拟器）。
 * 只用本地模拟源 sim/shots_mock.py（127.0.0.1:8766，占位片名 + 自己画的中性海报），其它地址一律拦下。
 *   python3 sim/shots_mock.py 8766 &
 *   ./gradlew testDebugUnitTest --tests '*V15ShotTest*' -Pvp.shots=true -Pvp.shotsDir=<目录>
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class V15ShotTest {
    private val base = "http://127.0.0.1:8766"
    private lateinit var out: File
    private val app get() = RuntimeEnvironment.getApplication() as App
    private val c get() = app.container

    companion object {
        /** 除了本机，所有请求都转到一个不存在的代理（= 连不上），保证不会碰到任何外网。要在 App（OkHttp）创建之前装上 */
        @JvmStatic @org.junit.BeforeClass
        fun guardNetwork() {
            ProxySelector.setDefault(object : ProxySelector() {
                override fun select(uri: URI): List<Proxy> =
                    if (uri.host == "127.0.0.1" || uri.host == "localhost") listOf(Proxy.NO_PROXY)
                    else listOf(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", 9)))
                override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: java.io.IOException?) {}
            })
        }
    }

    @Before
    fun setUp() {
        assumeTrue("只在 -Pvp.shots=true 时运行", System.getProperty("vp.shots") == "true")
        out = File(System.getProperty("vp.shotsDir").orEmpty().ifBlank { "build/shots" }).apply { mkdirs() }
        guardNetwork()
        runCatching { java.net.URL("$base/__ctl?slow=0&real=0").readText() } // v1.5.1 慢速 / v1.5.2 真实画面模式只给对应用例用
    }

    private fun seed(theme: Int = 1) = runBlocking {
        c.settings.setTheme(theme)
        if (c.sources.sources.value.none { it.source.api.startsWith(base) }) {
            c.sources.addLocalSource("主线路", "$base/a/api.php/provide/vod")
            c.sources.addLocalSource("备用线路", "$base/b/api.php/provide/vod")
            c.sources.addLocalSource("海外线路", "$base/c/api.php/provide/vod")
        }
        waitUntil(5000) { c.sources.sources.value.size >= 3 }
        val first = c.sources.sources.value.first { it.source.api.contains("/a/") }.source
        c.sources.select(first.id)
        val now = System.currentTimeMillis()
        listOf(Triple("3", "北方以北", 0.62), Triple("7", "雾中城", 0.25), Triple("10", "低空飞行", 0.85)).forEachIndexed { i, (id, n, p) ->
            c.db.playbackDao().saveHistory(HistoryEntity(vodKey(first.id, id), first.id, id, n, "$base/poster/$id.png", 0, 2 + i, "第0${3 + i}集",
                18, (2_400_000 * p).toLong(), 2_400_000, now - i * 60_000))
        }
        val all = c.sources.sources.value.map { it.source }
        c.speedStore.put(all.mapIndexed { i, s ->
            when (i) {
                0 -> SpeedResult(s.id, s.name, s.api, apiMs = 86, ttfbMs = 210, kbps = 6200, testedAt = now - 120_000)
                1 -> SpeedResult(s.id, s.name, s.api, apiMs = 240, ttfbMs = 980, kbps = 1800, testedAt = now - 120_000)
                else -> SpeedResult(s.id, s.name, s.api, apiMs = -1, error = "连接超时", testedAt = now - 120_000)
            }
        })
    }

    /** 模拟源的 24 张占位海报，预先从 127.0.0.1:8766 取回并解码 */
    private val posters: Map<String, Bitmap> by lazy {
        (1..24).mapNotNull { n ->
            runCatching {
                val url = "$base/poster/$n.png"
                val bytes = java.net.URL(url).openStream().use { it.readBytes() }
                url to android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            }.getOrNull()
        }.toMap()
    }

    /** 预热：先走一遍网络 / 数据库（Robolectric 里第一次请求很慢），图片换成软件位图（截图是软件画布，硬件位图画不上去） */
    private fun warmUp() {
        coil.Coil.setImageLoader(app.newImageLoader().newBuilder().allowHardware(false).eventListener(imageTracker)
            // 封面单独一个 OkHttp（不和 App 的接口 / 测速请求抢同一个 127.0.0.1 的连接名额）
            .okHttpClient { okhttp3.OkHttpClient.Builder().dispatcher(okhttp3.Dispatcher().apply { maxRequests = 64; maxRequestsPerHost = 64 }).build() }
            .diskCache(null)
            // Robolectric 的软件画布画不出 RGB_565 / 淡入中的封面：截图时改成 ARGB_8888、不淡入（不影响 App 本身）
            // 封面直接用预先解码好的位图返回（不走网络 / 解码线程）：Robolectric 里后组合的封面请求经常被取消或卡住，截图里只剩灰底
            .components { add(coil.intercept.Interceptor { chain ->
                val bmp = posters[chain.request.data.toString()]
                if (bmp != null) coil.request.SuccessResult(android.graphics.drawable.BitmapDrawable(app.resources, bmp), chain.request, coil.decode.DataSource.MEMORY)
                else chain.proceed(chain.request.newBuilder().allowRgb565(false).crossfade(false).build())
            }) }
            .build())
        println("posters preloaded: ${posters.size}")
        val src = c.sources.current.value ?: return
        runCatching { runBlocking { kotlinx.coroutines.withTimeout(10_000) { c.cms.search(src, "海"); c.cms.detail(src, "4") } } }
            .onFailure { println("warm-up failed: $it") }
        runCatching { runBlocking { kotlinx.coroutines.withTimeout(10_000) { c.cms.categories(src).first() } } }
    }

    /** 图片请求计数：Robolectric 里解码很慢，截图前等所有封面都加载完（成功 / 失败 / 取消） */
    private val inFlight = java.util.concurrent.atomic.AtomicInteger(0)
    @Volatile private var lastImageEvent = 0L
    private val imageTracker = object : coil.EventListener {
        override fun onStart(request: coil.request.ImageRequest) { inFlight.incrementAndGet(); lastImageEvent = System.currentTimeMillis() }
        private fun done() { inFlight.decrementAndGet(); lastImageEvent = System.currentTimeMillis() }
        override fun onSuccess(request: coil.request.ImageRequest, result: coil.request.SuccessResult) = done()
        override fun onError(request: coil.request.ImageRequest, result: coil.request.ErrorResult) = done()
        override fun onCancel(request: coil.request.ImageRequest) = done()
    }

    /**
     * 等图片全部落地：至少 [minMs]，之后要求没有进行中的请求且 [quietMs] 内没有新事件；最多 [maxMs]。
     * 封面已由上面的拦截器同步返回，这里主要等列表 / 分页落地。
     */
    private fun settleImages(minMs: Long = 8_000, quietMs: Long = 4_000, maxMs: Long = 60_000) {
        val start = System.currentTimeMillis()
        val end = start + maxMs
        while (System.currentTimeMillis() < end) {
            pump(10)
            val now = System.currentTimeMillis()
            if (now - start > minMs && inFlight.get() <= 0 && now - lastImageEvent > quietMs) break
        }
        if (inFlight.get() > 0) println("settleImages: still ${inFlight.get()} in flight")
        pump(40)
    }

    private fun waitUntil(ms: Long, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!cond() && System.currentTimeMillis() < end) { shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS); Thread.sleep(20) }
    }

    /** 主线程走 [frames] 帧（每帧 16ms 假时间），中间真的睡一会儿让 IO 线程（网络 / 数据库 / 图片）跑完 */
    private fun pump(frames: Int = 240) {
        repeat(frames) { shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS); Thread.sleep(15) }
    }

    private fun capture(v: View, name: String, prefix: String = "v15") {
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        FileOutputStream(File(out, "$prefix-$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun shoot(name: String, theme: Int = 1, frames: Int = 300, prefix: String = "v15", content: @Composable () -> Unit) {
        seed(theme)
        warmUp()
        val ctl = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val act = ctl.get()
        act.setContent { AppTheme(theme) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { content() } } }
        pump(frames)
        settleImages()
        capture(act.window.decorView, name, prefix)
        ctl.pause().stop().destroy()
    }

    /**
     * 首页：和 AppNav 里一样的 HomeScreen + 底部导航。不直接用 AppNav：Robolectric 里套在 NavHost 中时首页一直是骨架、底栏也不出来
     * （直接放 HomeScreen 数据正常；推测是 NavHost 转场 / 返回栈条目生命周期在 Robolectric 里走不完）。
     */
    @Composable private fun HomeWithBar() {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f)) {
                com.vplayer.app.ui.home.HomeScreen(onOpen = { _, _ -> }, onSearch = {}, onPlayHistory = {}, onAllHistory = {}, onOpenSettings = {})
            }
            AppBottomBar("home") {}
        }
    }

    @Test fun homeDark() = shoot("home-dark", 1, 600) { HomeWithBar() }

    @Test fun homeLight() = shoot("home-light", 2, 600) { HomeWithBar() }

    @Test fun search() = shoot("search") {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).statusBarsPadding()) { SearchScreen(onBack = null, onOpen = { _, _ -> }, initialQuery = "海") }
            AppBottomBar("search") {}
        }
    }

    @Test fun settings() = shoot("settings") { SettingsScreen(onBack = {}, initialSection = 0) }

    @Test fun settingsSources() = shoot("settings-sources") { SettingsScreen(onBack = {}, initialSection = 1) }

    @Test fun me() = shoot("me") {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).statusBarsPadding()) { MeScreen(onHistory = {}, onFavorites = {}, onSettings = {}) }
            AppBottomBar("me") {}
        }
    }

    @Test fun speedTest() = shoot("speedtest") { SpeedTestScreen(onBack = {}) }

    /** 桌面（启动器）模拟：中性壁纸 + 一排图标，看圆形 / 圆角 / 方形遮罩下的效果 */
    @Test fun launcher() = shoot("launcher") {
        val others = listOf("相机", "图库", "设置", "日历", "天气", "音乐", "文件")
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF3A4048), Color(0xFF1B1E22), Color(0xFF0E0F11))))) {
            Column(Modifier.fillMaxSize().statusBarsPadding().padding(horizontal = 24.dp, vertical = 48.dp)) {
                Text("10:24", color = Color.White, fontSize = 56.sp, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
                Text("12月1日 星期二", color = Color.White.copy(alpha = 0.8f), fontSize = 14.sp, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
                Spacer(Modifier.height(64.dp))
                val shapes = listOf("圆形" to CircleShape, "圆角" to RoundedCornerShape(28), "方形" to RoundedCornerShape(10))
                shapes.forEach { (label, shape) ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 14.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(72.dp)) {
                            AppIcon(56.dp, shape = shape)
                            Text(appName(), color = Color.White, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp), maxLines = 1)
                        }
                        others.shuffled(java.util.Random(label.hashCode().toLong())).take(3).forEach { n ->
                            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(72.dp)) {
                                Box(Modifier.size(56.dp).clip(shape).background(Color(0xFF5A6068)))
                                Text(n, color = Color.White.copy(alpha = 0.9f), fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                            }
                        }
                    }
                    Text(label, color = Color.White.copy(alpha = 0.5f), fontSize = 11.sp)
                }
            }
        }
    }

    /** 播放页（竖屏）：上面是画面区域（没有解码器，会停在封面 / 错误），下面是 InfoPanel */
    @Test fun player() {
        seed(1)
        warmUp()
        val src = c.sources.sources.value.first { it.source.api.contains("/a/") }.source
        val intent = PlayerActivity.intent(app, src.id, "4", 0, 2, title = "北方以北", pic = "$base/poster/4.png")
        val ctl = Robolectric.buildActivity(PlayerActivity::class.java, intent).setup()
        pump(420)
        settleImages()
        capture(ctl.get().window.decorView, "player")
        ctl.pause().stop().destroy()
    }

    // ---------- v1.5.1 ----------

    /** 播放页（竖屏），sim/shots_mock.py 的慢速模式：分片很大、慢慢发，播放器一直在加载 → 中间的实时网速标签有真实数值 */
    private fun openSlowPlayer(): org.robolectric.android.controller.ActivityController<PlayerActivity> {
        seed(1)
        warmUp()
        java.net.URL("$base/__ctl?slow=1").readText()
        val src = c.sources.sources.value.first { it.source.api.contains("/a/") }.source
        // 3 = 模拟源里的剧集（12 集）；4 是电影（只有 1 集），传 ep=2 会停在「没有可用的播放地址」
        val intent = PlayerActivity.intent(app, src.id, "3", 0, 2, title = "北方以北", pic = "$base/poster/3.png")
        val ctl = Robolectric.buildActivity(PlayerActivity::class.java, intent).setup()
        pump(300)
        waitUntil(30_000) { ctl.get().vm.downloadSpeedBps() > 0 }
        println("v151 speed bps = ${ctl.get().vm.downloadSpeedBps()}")
        return ctl
    }

    @Test fun playerSpeed() {
        val ctl = openSlowPlayer()
        // 慢速分片里没有画面、一直在缓冲：8 秒后「自动换线」会把所有线路试一遍并停在错误页，所以收到数据后马上截图
        pump(30)
        println(com.vplayer.app.util.AppLog.recent().takeLast(10).joinToString("\n"))
        capture(ctl.get().window.decorView, "player-speed", "v151")
        java.net.URL("$base/__ctl?slow=0").readText()
        ctl.pause().stop().destroy()
    }

    /** 播放诊断弹窗：和信息面板里点「播放诊断」打开的是同一个 PlaybackDiagDialog（弹窗是单独的窗口，截图时叠在播放页上面） */
    @Test fun playerDiag() {
        val ctl = openSlowPlayer()
        val act = ctl.get()
        act.setContent {
            AppTheme(1) {
                Surface(color = MaterialTheme.colorScheme.background) { com.vplayer.app.ui.player.PlayerScreen(act.vm, act, false) }
                com.vplayer.app.ui.player.PlaybackDiagDialog(act.vm) {}
            }
        }
        pump(160)
        val v = act.window.decorView
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)
        v.draw(cv)
        cv.drawColor(0x99000000.toInt())
        val dv = org.robolectric.shadows.ShadowDialog.getLatestDialog()?.window?.decorView
        println("v151 dialog view: ${dv?.width}x${dv?.height}")
        if (dv != null && dv.width > 0 && dv.height > 0) {
            cv.save(); cv.translate((v.width - dv.width) / 2f, (v.height - dv.height) / 2f); dv.draw(cv); cv.restore()
        }
        FileOutputStream(File(out, "v151-player-diag.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        java.net.URL("$base/__ctl?slow=0").readText()
        ctl.pause().stop().destroy()
    }

    /** 设置 → 网络：DNS 加速一行（五个选项，默认「自动」） */
    @Test fun settingsNetwork() = shoot("settings-network", prefix = "v151") { SettingsScreen(onBack = {}, initialSection = 3) }

    // ---------- v1.5.2 ----------

    /** 设置 → 播放：「解码方式」一行（自动 / 硬解优先 / 软解优先） */
    @Test fun settingsDecode() = shoot("settings-decode", prefix = "v152") { SettingsScreen(onBack = {}, initialSection = 0) }

    /** 设置 → 下载：「下载并发数」一行（2 / 3 / 4） */
    @Test fun settingsDownload() = shoot("settings-download", prefix = "v152") { SettingsScreen(onBack = {}, initialSection = 2) }

    /** 电影只有 1 集却选第 3 集：「该集不存在」（v1.5.1 是「解析失败」） */
    @Test fun noEpisode() {
        seed(1)
        warmUp()
        val src = c.sources.sources.value.first { it.source.api.contains("/a/") }.source
        val intent = PlayerActivity.intent(app, src.id, "4", 0, 2, title = "北方以北", pic = "$base/poster/4.png")
        val ctl = Robolectric.buildActivity(PlayerActivity::class.java, intent).setup()
        pump(420)
        settleImages()
        println("v152 noEpisode error=${ctl.get().vm.state.value.error}")
        capture(ctl.get().window.decorView, "no-episode", "v152")
        ctl.pause().stop().destroy()
    }

    /**
     * 播放诊断（真的起播）：shots_mock 的 real=1 给 ffmpeg 生成的 6 秒测试画面（H.264 / AAC），
     * Robolectric 里用 media3 测试库的假解码器（ShadowMediaCodecConfig），ExoPlayer 能走到播放 → 「起播」有数值、解码器有名字。
     */
    @Test fun playerDiagStarted() {
        val rule = androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig.forAllSupportedMimeTypes()
        rule.apply(object : org.junit.runners.model.Statement() {
            override fun evaluate() {
                seed(1)
                warmUp()
                java.net.URL("$base/__ctl?real=1").readText()
                val src = c.sources.sources.value.first { it.source.api.contains("/a/") }.source
                val intent = PlayerActivity.intent(app, src.id, "3", 0, 2, title = "北方以北", pic = "$base/poster/3.png")
                val ctl = Robolectric.buildActivity(PlayerActivity::class.java, intent).setup()
                val act = ctl.get()
                pump(200)
                waitUntil(40_000) { act.vm.diagInput().ttffMs > 0 }
                val d = act.vm.diagInput()
                println("v152 diag ttff=${d.ttffMs} video=${d.videoDecoder} audio=${d.audioDecoder} mode=${d.decodeMode} prewarm=${d.prewarm}")
                println(com.vplayer.app.util.AppLog.recent().takeLast(25).joinToString("\n"))
                act.setContent {
                    AppTheme(1) {
                        Surface(color = MaterialTheme.colorScheme.background) { com.vplayer.app.ui.player.PlayerScreen(act.vm, act, false) }
                        com.vplayer.app.ui.player.PlaybackDiagDialog(act.vm) {}
                    }
                }
                pump(160)
                val v = act.window.decorView
                val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
                val cv = Canvas(bmp)
                v.draw(cv)
                cv.drawColor(0x99000000.toInt())
                val dv = org.robolectric.shadows.ShadowDialog.getLatestDialog()?.window?.decorView
                if (dv != null && dv.width > 0 && dv.height > 0) {
                    cv.save(); cv.translate((v.width - dv.width) / 2f, (v.height - dv.height) / 2f); dv.draw(cv); cv.restore()
                }
                FileOutputStream(File(out, "v152-player-diag.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                java.net.URL("$base/__ctl?real=0").readText()
                ctl.pause().stop().destroy()
            }
        }, org.junit.runner.Description.EMPTY).evaluate()
    }

    /** v1.5.1 观察到「3 条线路不到 1 秒试完」：重跑慢速场景，打印换线原因（卡顿 / 播放失败）看是不是计时问题 */
    @Test fun lineSwitchObserve() {
        val t0 = System.currentTimeMillis()
        val f0 = android.os.SystemClock.elapsedRealtime()
        val ctl = openSlowPlayer()
        waitUntil(60_000) { ctl.get().vm.state.value.error != null }
        println("v152 observe real=${System.currentTimeMillis() - t0}ms fake=${android.os.SystemClock.elapsedRealtime() - f0}ms error=${ctl.get().vm.state.value.error?.title}")
        println(com.vplayer.app.util.AppLog.recent().filter { it.contains("failover") || it.contains("卡顿") || it.contains("kernel") || it.contains("播放失败") }.takeLast(20).joinToString("\n"))
        java.net.URL("$base/__ctl?slow=0").readText()
        ctl.pause().stop().destroy()
    }
}
