package com.vplayer.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.vplayer.app.book.db.BookDownloadEntity
import com.vplayer.app.book.repo.MergedBook
import com.vplayer.app.data.config.BookSubCfg
import com.vplayer.app.ui.book.BookDetailScreen
import com.vplayer.app.ui.book.BookNav
import com.vplayer.app.ui.book.BookSearchPane
import com.vplayer.app.ui.book.ChapterState
import com.vplayer.app.ui.book.ExploreScreen
import com.vplayer.app.ui.book.NovelReader
import com.vplayer.app.ui.book.ReaderActivity
import com.vplayer.app.ui.book.ReaderSettingsSheet
import com.vplayer.app.ui.book.ShelfScreen
import com.vplayer.app.ui.book.SourceCheckScreen
import com.vplayer.app.ui.book.SourceDebugScreen
import com.vplayer.app.ui.book.SourcesScreen
import com.vplayer.app.ui.components.ScreenHeader
import com.vplayer.app.ui.downloads.DownloadsScreen
import com.vplayer.app.ui.nav.AppBottomBar
import com.vplayer.app.ui.nav.SearchSegments
import com.vplayer.app.ui.theme.AppTheme
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.runBlocking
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
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * v1.6 书架 / 阅读 / 书源截图（Robolectric 原生图形）。内容全部是现编的占位文字和现画的图片，书源指向测试里的本地模拟站。
 *   sim/shots_run.sh "$PWD/shots" <测试名…>   或   ./gradlew testDebugUnitTest --tests '*V160ShotTest*' -Pvp.shots=true -Pvp.shotsDir=<目录>
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class V160ShotTest {
    private lateinit var out: File
    private lateinit var mock: BookMockServer
    private val app get() = RuntimeEnvironment.getApplication() as App
    private val m get() = app.container.books

    @Before fun setUp() {
        assumeTrue("只在 -Pvp.shots=true 时运行", System.getProperty("vp.shots") == "true")
        out = File(System.getProperty("vp.shotsDir").orEmpty().ifBlank { "build/shots" }).apply { mkdirs() }
        V15ShotTest.guardNetwork()
        mock = BookMockServer()
        mock.image = { path -> art(path) }
    }

    @After fun tearDown() { if (::mock.isInitialized) mock.close() }

    // ---------------- 现画的图片：封面 / 漫画页 ----------------

    private val palette = listOf(0xFF2B3A4A.toInt() to 0xFF0F1419.toInt(), 0xFF4A3426.toInt() to 0xFF160F0B.toInt(), 0xFF2E4436.toInt() to 0xFF0E1611.toInt(), 0xFF43304A.toInt() to 0xFF130E16.toInt())

    private fun art(path: String): ByteArray {
        val seed = path.hashCode() and 0x7fffffff
        val page = path.contains("/p")
        val (w, h) = if (page) 720 to 1040 else 300 to 420
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val (top, bottom) = palette[seed % palette.size]
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), Paint().apply { shader = LinearGradient(0f, 0f, 0f, h.toFloat(), top, bottom, Shader.TileMode.CLAMP) })
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        if (page) {
            // 漫画格子：几块分格 + 圆 + 线条
            p.color = 0xFFF2EEE6.toInt(); c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
            p.style = Paint.Style.STROKE; p.strokeWidth = 6f; p.color = 0xFF1A1A1A.toInt()
            c.drawRect(24f, 24f, w - 24f, h * 0.45f, p); c.drawRect(24f, h * 0.48f, w * 0.48f, h - 24f, p); c.drawRect(w * 0.52f, h * 0.48f, w - 24f, h - 24f, p)
            p.style = Paint.Style.FILL; p.color = 0xFFE8B04B.toInt(); c.drawCircle(w * 0.3f, h * 0.22f, 70f + seed % 40, p)
            p.color = 0xFF2B3A4A.toInt(); c.drawRect(w * 0.55f, h * 0.12f, w * 0.85f, h * 0.38f, p)
            p.color = 0xFF4A3426.toInt(); c.drawCircle(w * 0.25f, h * 0.72f, 60f, p); c.drawRect(w * 0.6f, h * 0.6f, w * 0.9f, h * 0.9f, p)
        } else {
            p.color = 0x33E8B04B; c.drawCircle(w * 0.7f, h * 0.35f, 90f, p)
            p.color = 0xFFE8B04B.toInt(); c.drawRect(24f, h - 60f, 80f, h - 56f, p)
        }
        return ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    // ---------------- 数据 ----------------

    private fun novel(title: String, chapters: Int, para: String) = (1..chapters).joinToString("") { i ->
        "第${i}章 ${listOf("出发", "夜行", "山雨", "归途", "灯火", "旧信", "远方", "晨雾")[i % 8]}\n" +
            (1..14).joinToString("") { k -> "　　$para${if (k % 3 == 0) "他停下来，看见远处琥珀色的灯一点点亮起来。" else ""}\n" }
    }

    private fun seedShelf(online: Boolean = true) = runBlocking {
        val texts = listOf(
            "《竹林夜话》作者：林间客" to novel("竹林夜话", 24, "山间的风吹过竹林，少年抬头看着远处的灯火，他想起了出发那天的清晨，雾气还没有散开。"),
            "《海上明月》作者：南风" to novel("海上明月", 18, "船在夜里慢慢靠岸，码头上只有一盏灯，潮水一遍遍拍打着石阶，像是在数着时间。"),
            "《北方以北》作者：白桦" to novel("北方以北", 30, "雪从早上一直下到傍晚，镇上的人都早早关了门，只有车站的钟还在不紧不慢地走着。"),
            "《雾中城》作者：周遥" to novel("雾中城", 12, "城里的雾一年里有大半年不散，人们习惯了在灰色里辨认彼此，靠的是声音和脚步。"),
        )
        val ids = texts.map { (n, t) -> m.repo.importStream("$n.txt", ByteArrayInputStream(t.toByteArray())).id }
        m.repo.get(ids[0])?.let { m.repo.saveProgress(it, 6, 120, "第7章 远方", 0.4f) }
        m.repo.get(ids[2])?.let { m.repo.saveProgress(it, 20, 0, "第21章 归途", 0.1f) }
        seedComic()
        if (online) {
            m.sources.importText("[" + V160RuleTest.gbkSource(mock.base) + "," + V160RuleTest.jsonSource(mock.base) + "]")
            val hit = m.search.search("山", false).last().results.first { it.name == "青竹山记" }.hits.first { it.sourceUrl == mock.base }
            val b = m.repo.addOnline(hit)
            m.db.books().upsert(m.repo.get(b.id)!!.copy(newChapters = 3))
        }
        ids
    }

    private fun seedComic(): String = runBlocking {
        val z = ByteArrayOutputStream()
        ZipOutputStream(z).use { zo ->
            for (ch in 1..4) for (i in 1..4) { zo.putNextEntry(ZipEntry("合成漫画/第${ch}话/$i.png")); zo.write(art("/img/p$ch-$i.png")); zo.closeEntry() }
        }
        m.repo.importStream("山海小记.cbz", ByteArrayInputStream(z.toByteArray())).id
    }

    // ---------------- 截图工具（和 V15ShotTest 一样） ----------------

    private fun pump(frames: Int = 240) { repeat(frames) { shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS); Thread.sleep(12) } }
    private fun waitUntil(ms: Long, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!cond() && System.currentTimeMillis() < end) pump(5)
    }

    private fun capture(v: View, name: String) {
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        FileOutputStream(File(out, "v160-$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun prewarm() {
        BookImages.covers(m)
        BookImages.remote(m, (1..3).map { "${mock.base}/img/cover$it.png" })
    }

    private fun shoot(name: String, theme: Int = 1, frames: Int = 300, content: @Composable () -> Unit) {
        runBlocking { app.container.settings.setTheme(theme) }
        prewarm()
        val ctl = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        ctl.get().setContent { AppTheme(theme) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { content() } } }
        pump(frames)
        capture(ctl.get().window.decorView, name)
        ctl.pause().stop().destroy()
    }

    @Composable private fun ShelfWithBar() {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).statusBarsPadding()) { ShelfScreen(onOpen = {}, onExplore = {}, onSources = {}, onSearch = {}) }
            AppBottomBar("shelf") {}
        }
    }

    // ---------------- 书架 ----------------

    /** 360dp 宽：五个页签的底栏放得下 */
    @Config(qualifiers = "w360dp-h780dp-xhdpi")
    @Test fun shelf() { seedShelf(); shoot("shelf", frames = 400) { ShelfWithBar() } }

    @Test fun shelfLight() { seedShelf(); shoot("shelf-light", theme = 2, frames = 400) { ShelfWithBar() } }

    @Test fun shelfEmpty() = shoot("shelf-empty") { ShelfWithBar() }

    @Test fun shelfComic() { seedShelf(online = false); m.prefs.update { it.copy(shelfTab = 1) }; shoot("shelf-comic", frames = 400) { ShelfWithBar() }; m.prefs.update { it.copy(shelfTab = 0) } }

    @Test fun shelfFont130() {
        seedShelf()
        RuntimeEnvironment.setFontScale(1.3f)
        try { shoot("shelf-font130", frames = 400) { ShelfWithBar() } } finally { RuntimeEnvironment.setFontScale(1f) }
    }

    @Config(qualifiers = "w840dp-h1200dp-xhdpi")
    @Test fun tabletShelf() { seedShelf(); shoot("tablet-shelf", frames = 400) { ShelfWithBar() } }

    // ---------------- 阅读页 ----------------

    private fun openReader(id: String, chapter: Int = 0): org.robolectric.android.controller.ActivityController<ReaderActivity> {
        prewarm()
        runCatching { BookImages.prewarm(m, id, chapter, 780) }
        val ctl = Robolectric.buildActivity(ReaderActivity::class.java, ReaderActivity.intent(app, id, chapter, 0)).setup()
        waitUntil(15_000) { ctl.get().vm.state.value.let { it is ChapterState.Text || it is ChapterState.Images || it is ChapterState.Error } }
        pump(200)
        return ctl
    }

    @Test fun readerDark() {
        val ids = seedShelf(online = false)
        m.prefs.update { it.copy(theme = 0, pageMode = true) }
        val ctl = openReader(ids[0], 2)
        capture(ctl.get().window.decorView, "reader-dark")
        ctl.pause().stop().destroy()
    }

    @Test fun readerSepia() {
        val ids = seedShelf(online = false)
        m.prefs.update { it.copy(theme = 1, pageMode = true, fontSp = 20) }
        val ctl = openReader(ids[1], 0)
        capture(ctl.get().window.decorView, "reader-sepia")
        ctl.pause().stop().destroy()
        m.prefs.update { it.copy(theme = 0, fontSp = 19) }
    }

    /** 阅读设置：设置面板是底部弹窗（单独的窗口），截图时叠在阅读页上 */
    @Test fun readerSettings() {
        val ids = seedShelf(online = false)
        m.prefs.update { it.copy(theme = 0, pageMode = true) }
        val ctl = openReader(ids[0], 2)
        val act = ctl.get()
        act.setContent {
            AppTheme(1) {
                Box(Modifier.fillMaxSize()) {
                    NovelReader(act.vm, onBack = {}, onImmersive = {})
                    Box(Modifier.fillMaxSize().background(Color(0x99000000)))
                    Surface(Modifier.align(Alignment.BottomCenter).fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)) {
                        Column(Modifier.fillMaxWidth().padding(top = 20.dp)) { ReaderSettingsSheet(m.prefs.value) { f -> m.prefs.update(f) } }
                    }
                }
            }
        }
        pump(200)
        capture(act.window.decorView, "reader-settings")
        ctl.pause().stop().destroy()
    }

    @Test fun comicReader() {
        val id = seedComic()
        m.prefs.update { it.copy(comicStrip = true) }
        val ctl = openReader(id, 1)
        pump(500)
        capture(ctl.get().window.decorView, "comic-reader")
        ctl.pause().stop().destroy()
    }

    // ---------------- 搜索 ----------------

    @Test fun shelfSearch() {
        seedShelf(online = false)
        shoot("shelf-search", frames = 400) {
            BookSearchPane(2, header = { ScreenHeader("搜索"); SearchSegments(3) {} }, onDetail = {}, onSources = {}, initialQuery = "琥珀色的灯")
        }
    }

    @Test fun bookSearch() {
        runBlocking { m.sources.importText("[" + V160RuleTest.gbkSource(mock.base) + "," + V160RuleTest.jsonSource(mock.base) + "]") }
        shoot("book-search", frames = 500) {
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).statusBarsPadding()) {
                    BookSearchPane(0, header = { ScreenHeader("搜索"); SearchSegments(1) {} }, onDetail = {}, onSources = {}, initialQuery = "山")
                }
                AppBottomBar("search") {}
            }
        }
    }

    private fun detailSeed(): MergedBook = runBlocking {
        m.sources.importText("[" + V160RuleTest.gbkSource(mock.base) + "," + V160RuleTest.jsonSource(mock.base) + "]")
        m.search.search("山", false).last().results.first { it.name == "青竹山记" }.let { mb ->
            mb.copy(hits = mb.hits.sortedBy { if (it.sourceUrl == mock.base) 0 else 1 }.mapIndexed { i, h -> h.copy(respondMs = if (i == 0) 86 else 420) })
        }
    }

    @Test fun bookDetail() {
        BookNav.detail = detailSeed()
        shoot("book-detail", frames = 500) { BookDetailScreen(onBack = {}) }
    }

    @Config(qualifiers = "w840dp-h1200dp-xhdpi")
    @Test fun tabletDetail() {
        BookNav.detail = detailSeed()
        shoot("tablet-detail", frames = 500) { BookDetailScreen(onBack = {}) }
    }

    // ---------------- 发现 / 书源 ----------------

    @Test fun explore() {
        runBlocking { m.sources.importText(V160RuleTest.jsonSource(mock.base)) }
        BookNav.exploreSource = "${mock.base}/api"
        shoot("explore", frames = 500) { ExploreScreen(onBack = {}, onDetail = {}, onSources = {}) }
    }

    private fun seedSources() = runBlocking {
        m.sources.importText("[" + V160RuleTest.gbkSource(mock.base) + "," + V160RuleTest.jsonSource(mock.base) + "," + V160RuleTest.gallerySource(mock.base) + "]")
        m.sources.importText("""[{"bookSourceUrl":"${mock.base}/comic","bookSourceName":"漫画示例站","bookSourceGroup":"漫画","bookSourceType":2,"searchUrl":"/x?q={{key}}"},
            {"bookSourceUrl":"${mock.base}/audio","bookSourceName":"有声示例","bookSourceGroup":"其它","bookSourceType":1,"searchUrl":"/x"}]""")
        m.sources.setCheck(mock.base, 412, "ok")
        m.sources.setCheck("${mock.base}/api", 1830, "ok")
        m.sources.setCheck("${mock.base}/comic", 0, "search")
    }

    @Test fun sources() { seedSources(); shoot("sources") { SourcesScreen(onBack = {}, onEdit = {}, onDebug = {}, onCheck = {}, onExplore = {}) } }

    @Test fun subscriptions() {
        runBlocking {
            m.sources.syncAdminSubs(listOf(BookSubCfg("后台：小说合集", "${mock.base}/subs/sources.json", true, "novel"), BookSubCfg("后台：网页地址（填错了）", "${mock.base}/subs/page.html", true, "comic")))
            m.sources.addLocalSub("我自己的订阅", "${mock.base}/subs/sources.json?mine=1&a-very-long-query-string-to-check-truncation=1234567890", "mixed")
            m.sources.updateAllSubs()
        }
        shoot("subscriptions") { SourcesScreen(onBack = {}, onEdit = {}, onDebug = {}, onCheck = {}, onExplore = {}, initialTab = 1) }
    }

    @Test fun sourceDebug() {
        seedSources()
        BookNav.debugSource = mock.base
        val ctl = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val act = ctl.get()
        prewarm()
        act.setContent { AppTheme(1) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { SourceDebugScreen(onBack = {}) } } }
        pump(60)
        // 和点「运行」一样：拿到同一个 ViewModel 跑一遍
        val vm = androidx.lifecycle.ViewModelProvider(act, object : androidx.lifecycle.ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST") override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T = com.vplayer.app.ui.book.SourceDebugVM(app.container) as T
        })["srcdebug", com.vplayer.app.ui.book.SourceDebugVM::class.java]
        vm.run(runBlocking { m.sources.entity(mock.base)!! }, "山")
        waitUntil(20_000) { !vm.running.value && vm.entries.value.isNotEmpty() }
        pump(200)
        capture(act.window.decorView, "source-debug")
        ctl.pause().stop().destroy()
    }

    @Test fun sourceCheck() {
        seedSources()
        runBlocking {
            m.sources.importText("""[{"bookSourceUrl":"${mock.base}/badtoc","bookSourceName":"目录规则坏了","searchUrl":"${mock.base}/gbk/search.php?q={{key}},{\"charset\":\"gbk\"}",
              "ruleSearch":{"bookList":"#list dl","name":"dd h3 a@text","bookUrl":"dd h3 a@href"},"ruleBookInfo":{"tocUrl":"a.read@href"},"ruleToc":{"chapterList":"ul.wrong li"}}]""")
        }
        m.prefs.update { it.copy(checkKeyword = "山") }
        val ctl = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val act = ctl.get()
        act.setContent { AppTheme(1) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { SourceCheckScreen(onBack = {}, scopeUrls = null, onDebug = {}) } } }
        pump(60)
        val vm = androidx.lifecycle.ViewModelProvider(act, object : androidx.lifecycle.ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST") override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T = com.vplayer.app.ui.book.SourceCheckVM(app.container) as T
        })["srccheck", com.vplayer.app.ui.book.SourceCheckVM::class.java]
        vm.start(runBlocking { m.sources.all() }, "山")
        waitUntil(30_000) { !vm.running.value }
        pump(200)
        capture(act.window.decorView, "source-check")
        ctl.pause().stop().destroy()
    }

    // ---------------- 下载页「书籍」 ----------------

    @Test fun downloadBooks() {
        seedShelf()
        runBlocking {
            // shelf 是 Room 的观察流，永远不会结束：不能 .last()（之前在这里一直卡住）
            val online = m.db.books().all().first { it.isOnline }
            m.db.downloads().upsert(BookDownloadEntity(online.id, online.title, 0, 9))
            m.downloader.run(online.id)
            val b2 = m.db.books().all().first { !it.isOnline }
            m.db.downloads().upsert(BookDownloadEntity("x-paused", "海上明月（示例任务）", 0, 49, done = 18, status = BookDownloadEntity.STATUS_PAUSED))
            m.db.downloads().upsert(BookDownloadEntity("x-running", "北方以北（示例任务）", 10, 39, done = 7, status = BookDownloadEntity.STATUS_RUNNING))
            @Suppress("UNUSED_VARIABLE") val u = b2
        }
        shoot("download-books", frames = 400) {
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).statusBarsPadding()) { DownloadsScreen(initialTab = 2) }
                AppBottomBar("downloads") {}
            }
        }
    }
}

