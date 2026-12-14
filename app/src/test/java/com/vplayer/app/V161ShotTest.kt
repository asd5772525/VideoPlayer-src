package com.vplayer.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.vplayer.app.ui.book.RssArticlesScreen
import com.vplayer.app.ui.book.RssNav
import com.vplayer.app.ui.book.RssSourcesScreen
import com.vplayer.app.ui.me.ErrorLogScreen
import com.vplayer.app.ui.theme.AppTheme
import com.vplayer.app.util.ErrorLog
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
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
import java.util.concurrent.TimeUnit

/**
 * v1.6.1 截图：我的 → 错误日志、订阅源列表、订阅文章列表。内容全是现编的占位文字，订阅源指向本地 MockWebServer。
 *   ./gradlew testDebugUnitTest --tests '*V161ShotTest.<名字>' -Pvp.shots=true -Pvp.shotsDir=<目录>（每张一次 Gradle）
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class V161ShotTest {
    private lateinit var out: File
    private lateinit var server: MockWebServer
    private lateinit var base: String
    private val app get() = RuntimeEnvironment.getApplication() as App

    @Before fun setUp() {
        assumeTrue("只在 -Pvp.shots=true 时运行", System.getProperty("vp.shots") == "true")
        out = File(System.getProperty("vp.shotsDir").orEmpty().ifBlank { "build/shots" }).apply { mkdirs() }
        V15ShotTest.guardNetwork()
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val p = request.path ?: ""
                return when {
                    p.startsWith("/feed/list") -> MockResponse().setBody("""<html><body><ul class="list">""" +
                        (1..6).joinToString("") { i -> """<li><a href="/feed/art/$i">${titles[i - 1]}</a><span class="t">2026-12-${10 + i}</span><p>${summaries[i % summaries.size]}</p></li>""" } +
                        """</ul><a class="next" href="/feed/list?page=2">下一页</a></body></html>""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        base = server.url("").toString().trimEnd('/')
    }

    @After fun tearDown() { if (::server.isInitialized) server.shutdown() }

    private val titles = listOf("冬季城市夜景拍摄笔记", "一周家常菜做法合集", "旧书店里的十本好书", "周末短途徒步路线", "手账排版的几个小技巧", "家庭阳台种菜入门")
    private val summaries = listOf("占位摘要：这是一段现编的示例文字，用来看排版。", "占位摘要：两行以内显示，超出部分省略。", "占位摘要：列表里每篇文章显示标题、摘要和日期。")

    private fun rss(id: String, name: String, group: String, extra: String = "") =
        """{"sourceUrl":"$base/feed/$id","sourceName":"$name","sourceGroup":"$group","sortUrl":"$base/feed/list?page={{page}}","ruleArticles":"ul.list li","ruleTitle":"a@text","ruleLink":"a@href","ruleDescription":"p@text","rulePubDate":"span.t@text","ruleNextPage":"a.next@href"$extra}"""

    private fun pump(frames: Int = 240) { repeat(frames) { shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS); Thread.sleep(12) } }

    private fun shoot(name: String, frames: Int = 300, content: @Composable () -> Unit) {
        runBlocking { app.container.settings.setTheme(1) }
        val ctl = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        ctl.get().setContent { AppTheme(1) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { content() } } }
        pump(frames)
        val v: View = ctl.get().window.decorView
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        FileOutputStream(File(out, "v161-$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        ctl.pause().stop().destroy()
    }

    private fun boom(msg: String) = IllegalStateException(msg)

    @Test fun errorLog() {
        var now = 1_781_400_000_000L
        ErrorLog.resetForTest(File(app.filesDir, "shot-logs"))
        ErrorLog.clock = { now }
        try {
            repeat(4) { i -> now += 60_000; ErrorLog.record(ErrorLog.Cat.PLAYER, "播放失败 code 4001", boom("decoder init failed"), "播放 line=1 url=https://your-api.example/v/$i.m3u8") }
            now += 60_000; ErrorLog.record(ErrorLog.Cat.BOOK, "书源目录失败：HTTP 500", boom("HTTP 500"), "目录 https://your-api.example/book/1")
            now += 60_000; ErrorLog.record(ErrorLog.Cat.DOWNLOAD, "下载失败：存储空间不足", boom("No space left on device"))
            repeat(2) { now += 60_000; ErrorLog.record(ErrorLog.Cat.CONFIG, "配置同步失败：连接超时", java.net.SocketTimeoutException("timeout")) }
            now += 60_000; ErrorLog.recordCrash(Thread.currentThread(), RuntimeException("示例崩溃"))
            shoot("error-log") { ErrorLogScreen(onBack = {}) }
        } finally {
            ErrorLog.clock = { System.currentTimeMillis() }
        }
    }

    private fun seedRss() = runBlocking {
        app.container.books.rss.importText("[" + rss("a", "示例订阅 · 生活", "生活") + "," + rss("b", "示例订阅 · 读书", "读书") + "," +
            rss("c", "示例订阅 · 单页", "生活", ""","singleUrl":true""") + "," + rss("d", "示例订阅 · 已失效", "其它") + "]")
        val rssRepo = app.container.books.rss
        rssRepo.setCheck("$base/feed/a", "ok", 412)
        rssRepo.setCheck("$base/feed/b", "ok", 980)
        rssRepo.setCheck("$base/feed/d", "list", 0)
    }

    @Test fun rssList() { seedRss(); shoot("rss-list") { RssSourcesScreen(onBack = {}, onOpen = {}, onDebug = {}) } }

    @Test fun rssArticles() {
        seedRss()
        RssNav.source = "$base/feed/a"
        shoot("rss-articles", frames = 400) { RssArticlesScreen(onBack = {}, onArticle = {}) }
    }
}
