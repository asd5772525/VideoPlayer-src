package com.vplayer.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.vplayer.app.ui.book.BookNav
import com.vplayer.app.ui.book.ChapterState
import com.vplayer.app.ui.book.ReaderActivity
import com.vplayer.app.ui.book.ShelfScreen
import com.vplayer.app.ui.book.SourceDebugScreen
import com.vplayer.app.ui.book.SourcesScreen
import com.vplayer.app.ui.theme.AppTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
import java.util.concurrent.TimeUnit

/**
 * v1.6 界面冒烟（Robolectric）：书架、书源列表、书源调试（真的跑一遍模拟站）、小说阅读页（翻页 / 音量键 / 进度）、漫画阅读页。
 * 只看能不能正常组合、画出来、状态对不对；不截图（截图在 V160ShotTest，-Pvp.shots=true）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class V160UiRoboTest {
    private val app get() = RuntimeEnvironment.getApplication() as App
    private val m get() = app.container.books
    private lateinit var mock: BookMockServer

    @Before fun setUp() { V15ShotTest.guardNetwork(); mock = BookMockServer() }
    @After fun tearDown() { mock.close() }

    private fun pump(frames: Int = 120) { repeat(frames) { shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS); Thread.sleep(10) } }
    private fun waitUntil(ms: Long, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!cond() && System.currentTimeMillis() < end) pump(5)
    }

    /** 画到位图上，返回不同颜色的数量（全黑 / 全一色说明什么都没画出来） */
    private fun colors(v: View): Int {
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b))
        val set = HashSet<Int>()
        for (y in 0 until b.height step 7) for (x in 0 until b.width step 7) set += b.getPixel(x, y)
        return set.size
    }

    private fun render(content: @Composable () -> Unit): Int {
        val ctl = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        ctl.get().setContent { AppTheme(1) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { content() } } }
        pump(200)
        val n = colors(ctl.get().window.decorView)
        ctl.pause().stop().destroy()
        return n
    }

    private fun seedBook(): String = runBlocking {
        val text = (1..5).joinToString("") { "第${it}章 合成$it\n" + "　　第${it}章的正文，风吹过竹林，灯火在远处。".repeat(60) + "\n" }
        m.repo.importStream("冒烟测试.txt", ByteArrayInputStream(text.toByteArray())).id
    }

    @Test fun shelfAndSourceScreens() {
        val id = seedBook()
        runBlocking { m.sources.importText(V160RuleTest.gbkSource(mock.base)) }
        assertTrue(render { ShelfScreen(onOpen = {}, onExplore = {}, onSources = {}, onSearch = {}) } > 3)
        assertTrue(render { SourcesScreen(onBack = {}, onEdit = {}, onDebug = {}, onCheck = {}, onExplore = {}) } > 3)
        // 空书架（漫画页）：给出下一步
        m.prefs.update { it.copy(shelfTab = 1) }
        assertTrue(render { ShelfScreen(onOpen = {}, onExplore = {}, onSources = {}, onSearch = {}) } > 3)
        m.prefs.update { it.copy(shelfTab = 0) }
        runBlocking { m.repo.delete(id) }
    }

    @Test fun sourceDebugRunsTheChain() {
        runBlocking { m.sources.importText(V160RuleTest.gbkSource(mock.base)) }
        BookNav.debugSource = mock.base
        val ctl = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val act = ctl.get()
        act.setContent { AppTheme(1) { Surface(Modifier.fillMaxSize()) { SourceDebugScreen(onBack = {}) } } }
        pump(100)
        val vm = com.vplayer.app.ui.book.SourceDebugVM(app.container)
        vm.run(runBlocking { m.sources.entity(mock.base)!! }, "山")
        waitUntil(20_000) { !vm.running.value && vm.entries.value.isNotEmpty() }
        val log = vm.log.asText()
        assertTrue(log, log.contains("完成"))
        assertTrue(log.contains("GET ${mock.base}/gbk/search.php?q=%C9%BD"))   // GBK 编码的「山」
        assertTrue(log.contains("chapterList"))
        assertTrue(colors(act.window.decorView) > 3)
        ctl.pause().stop().destroy()
    }

    /**
     * 阅读页：Activity 能起来、ViewModel 的章节加载 / 下一章 / 进度 / 书内搜索都对。
     * 注意：同一个 JVM 里第二个以后的 Compose 界面在 Robolectric 下异步更新会停住（v1.5 截图时发现的，截图因此每张单独跑），
     * 所以这里不靠界面上的翻页手势，翻页排版用 [Paginator] 单独测。
     */
    @Test fun novelReaderLoadsChaptersAndSavesProgress() {
        val id = seedBook()
        m.prefs.update { it.copy(pageMode = true, theme = 1) }
        val ctl = Robolectric.buildActivity(ReaderActivity::class.java, ReaderActivity.intent(app, id)).setup()
        val vm = ctl.get().vm
        waitUntil(10_000) { vm.state.value is ChapterState.Text || vm.state.value is ChapterState.Error }
        val st = vm.state.value as? ChapterState.Text ?: throw AssertionError("阅读页状态：${vm.state.value}")
        assertEquals("第1章 合成1", st.title)
        assertEquals(5, vm.chapters.value.size)
        // 音量键：发出翻页事件（ViewModel 的 turns），不拦截其它按键
        ctl.get().dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_DOWN))
        // 进度
        vm.saveProgress(0, 120, 0.5f)
        waitUntil(5000) { runBlocking { m.repo.get(id)!!.durPos } == 120 }
        assertEquals(120, runBlocking { m.repo.get(id)!!.durPos })
        // 下一章
        vm.next()
        waitUntil(5000) { (vm.state.value as? ChapterState.Text)?.idx == 1 }
        assertEquals(1, (vm.state.value as ChapterState.Text).idx)
        vm.prev(fromEnd = true)
        waitUntil(5000) { (vm.state.value as? ChapterState.Text)?.idx == 0 }
        assertEquals(Int.MAX_VALUE, (vm.state.value as ChapterState.Text).startPos)
        // 书签
        vm.toggleBookmark(0, 30, "风吹过竹林")
        waitUntil(5000) { vm.bookmarks.value.isNotEmpty() }
        assertEquals(1, vm.bookmarks.value.size)
        // 书内搜索 + 跳转
        vm.search("第3章的正文")
        waitUntil(5000) { !vm.searching.value }
        assertEquals(60, vm.hits.value.size)
        assertEquals(2, vm.hits.value.first().chapter)
        vm.jumpHit(1)
        waitUntil(5000) { (vm.state.value as? ChapterState.Text)?.idx == 2 }
        assertEquals(vm.hits.value[1].pos, (vm.state.value as ChapterState.Text).startPos)
        ctl.pause().stop().destroy()
        runBlocking { m.repo.delete(id) }
    }

    @Test fun paginatorPagesAndPositions() {
        val paint = android.text.TextPaint().apply { textSize = 40f }
        val lines = (1..40).map { "第${it}段，" + "山间的风吹过竹林。".repeat(8) } + listOf("<img src=\"http://x/1.png\">") + (41..60).map { "第${it}段。" }
        val cp = com.vplayer.app.ui.book.Paginator.paginate("第一章", lines, "竹林", 600, 900, paint, 1.6f, 0x55E8B04B)
        assertTrue(cp.pages.size > 5)
        // 页的起点单调递增，图片单独一页
        val pos = cp.pages.map { it.pos }
        assertEquals(pos.sorted(), pos)
        assertEquals(1, cp.pages.count { it is com.vplayer.app.ui.book.RPage.I })
        // 按位置找页：章首 / 章尾 / 中间
        assertEquals(0, cp.pageOf(0))
        assertEquals(cp.pages.size - 1, cp.pageOf(Int.MAX_VALUE))
        val mid = cp.pages[3].pos + 1
        assertEquals(3, cp.pageOf(mid))
        // 第 41 段（图片后）在图片页之后
        val imgPage = cp.pages.indexOfFirst { it is com.vplayer.app.ui.book.RPage.I }
        assertTrue(cp.pageOf(lines.take(40).sumOf { it.length + 1 } + 2) >= imgPage)
    }

    @Test fun comicReaderOpens() {
        val z = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(z).use { zo ->
            for (i in 1..3) {
                val b = Bitmap.createBitmap(60, 90, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.rgb(40 * i, 120, 200)) }
                zo.putNextEntry(java.util.zip.ZipEntry("漫画/第1话/$i.png")); b.compress(Bitmap.CompressFormat.PNG, 100, zo); zo.closeEntry()
            }
        }
        val id = runBlocking { m.repo.importStream("漫画.zip", ByteArrayInputStream(z.toByteArray())).id }
        val ctl = Robolectric.buildActivity(ReaderActivity::class.java, ReaderActivity.intent(app, id)).setup()
        val vm = ctl.get().vm
        waitUntil(10_000) { vm.state.value is ChapterState.Images }
        assertEquals(3, (vm.state.value as ChapterState.Images).images.size)
        vm.saveProgress(0, 2, 1f)
        waitUntil(5000) { runBlocking { m.repo.get(id)!!.durPos } == 2 }
        assertEquals(2, runBlocking { m.repo.get(id)!!.durPos })
        ctl.pause().stop().destroy()
        runBlocking { m.repo.delete(id) }
    }
}

/**
 * Robolectric 原生图形下，后台线程解码的位图画不到软件画布上（v1.5 的 Coil 封面也是这个现象），
 * 所以测试 / 截图前在测试线程上先解码放进 [com.vplayer.app.ui.book.BitmapCache]；App 本身照常在 IO 线程解码。
 */
object BookImages {
    fun prewarm(m: com.vplayer.app.book.repo.BookModule, bookId: String, chapter: Int, widthPx: Int) = runBlocking {
        val b = m.repo.get(bookId) ?: return@runBlocking
        for (r in m.repo.chapterImages(b, chapter)) {
            val f = m.repo.imageFile(bookId, r) ?: continue
            com.vplayer.app.book.repo.CoverMaker.decodeSampled(f, widthPx)?.let { com.vplayer.app.ui.book.BitmapCache.put(r.src + "@" + widthPx, it) }
        }
    }

    fun covers(m: com.vplayer.app.book.repo.BookModule, widthPx: Int = 300) = runBlocking {
        for (b in m.db.books().all()) com.vplayer.app.book.repo.CoverMaker.decodeSampled(java.io.File(b.cover), widthPx)?.let { com.vplayer.app.ui.book.BitmapCache.put(b.cover + "@" + widthPx, it) }
    }

    fun remote(m: com.vplayer.app.book.repo.BookModule, urls: List<String>) = runBlocking {
        for (u in urls.distinct()) {
            val f = m.repo.imageFile("_covers", com.vplayer.app.book.repo.ImageRef(u)) ?: continue
            com.vplayer.app.book.repo.CoverMaker.decodeSampled(f, 240)?.let { com.vplayer.app.ui.book.BitmapCache.put("remote:$u", it) }
        }
    }
}
