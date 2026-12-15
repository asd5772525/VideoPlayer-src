package com.vplayer.app

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AColor
import android.graphics.Paint
import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.vplayer.app.shuzhai.data.BookSource
import com.vplayer.app.ui.shuzhai.ShuzhaiScreen
import com.vplayer.app.ui.shuzhai.SzReaderActivity
import com.vplayer.app.ui.shuzhai.SzSettingsScreen
import com.vplayer.app.ui.theme.AppTheme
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
import java.util.concurrent.TimeUnit

/**
 * v1.7 书斋截图（离线，书和图片都是现编/现画的占位）：
 *   ./gradlew testDebugUnitTest --tests '*V170ShotTest*' -Pvp.shots=true -Pvp.shotsDir=<目录>
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class V170ShotTest {
    private lateinit var out: File
    private val app get() = RuntimeEnvironment.getApplication() as App

    @Before fun setUp() {
        assumeTrue("只在 -Pvp.shots=true 时运行", System.getProperty("vp.shots") == "true")
        out = File(System.getProperty("vp.shotsDir").orEmpty().ifBlank { "build/shots" }).apply { mkdirs() }
    }

    private fun pump(frames: Int = 200) { repeat(frames) { shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS); Thread.sleep(8) } }

    private fun save(v: View, name: String) {
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        FileOutputStream(File(out, "v170-$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun shoot(name: String, frames: Int = 260, settleMs: Long = 10_000, content: @Composable () -> Unit) {
        runBlocking { app.container.settings.setTheme(1) }
        val ctl = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        ctl.get().setContent { AppTheme(1) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { content() } } }
        pump(frames)
        val end = System.currentTimeMillis() + settleMs
        while (System.currentTimeMillis() < end) pump(10)
        save(ctl.get().window.decorView, name)
        ctl.pause().stop().destroy()
    }

    private val para = "清晨的雾气还没有散，街角那家旧书店已经开了门。老板把一摞刚收来的书搬到门口的木架上，顺手掸了掸封面上的灰。" +
        "这是一段现编的占位正文，用来看排版效果：首行缩进、行距、段距、页脚和翻页都要整齐好看。"

    private fun seed(): String {
        val st = app.container.shuzhai.store
        if (st.books().isNotEmpty()) return st.books().first { !it.isComic }.id
        val covers = listOf(0xFF3B5B7A, 0xFF7A3B4E, 0xFF3B7A5C, 0xFF6B5A2E, 0xFF4E3B7A, 0xFF2E5E6B)
        fun cover(id: String, i: Int) {
            val b = Bitmap.createBitmap(300, 420, Bitmap.Config.ARGB_8888); val c = Canvas(b)
            c.drawColor(covers[i % covers.size].toInt())
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = AColor.argb(60, 255, 255, 255) }
            c.drawCircle(220f, 120f, 90f, p); c.drawRect(0f, 300f, 300f, 420f, p)
            FileOutputStream(st.coverFile(id)).use { b.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        }
        val novels = listOf("雾港旧书店" to "林间", "北方的河流" to "周远", "长夜行舟" to "沈默", "星海拾遗" to "白川")
        var first = ""
        novels.forEachIndexed { i, (t, a) ->
            val id = st.addBook(t, a, "novel", BookSource("quanben", "x$i", "全本小说网"), intro = "占位简介")
            if (i == 0) first = id
            st.insertChapters(id, 0, (1..24).map { n -> Triple("第${n}章 占位标题$n", (1..14).joinToString("\n") { para }, if (n < 20 || i > 0) 1 else 0) })
            st.refreshCounts(id); if (i != 2) cover(id, i)
            if (i == 1) st.saveProgress(id, 9, 0.4f, 600, 3000)
        }
        val comics = listOf("示例漫画·山海" to "某工作室", "示例图集·花园" to "")
        comics.forEachIndexed { i, (t, a) ->
            val id = st.addBook(t, a, "comic", BookSource("qq", "c$i", "腾讯动漫"), gallery = i == 1)
            st.insertChapters(id, 0, (1..6).map { n -> Triple("第${n}话", "", 1) })
            st.refreshCounts(id); cover(id, i + 4)
        }
        st.touch()
        return first
    }

    @Test fun shelf() { seed(); shoot("shelf") { ShuzhaiScreen(onOpen = {}, onSettings = {}) } }

    @Test fun gallery() { shoot("gallery", 400, 25_000) { com.vplayer.app.ui.shuzhai.GalleryPane(onOpen = {}, onTasks = {}) } }

    @Test fun discover() { shoot("discover") { com.vplayer.app.ui.shuzhai.DiscoverPane(onOpen = {}, onTasks = {}) } }

    @Test fun settings() { shoot("settings") { SzSettingsScreen(onBack = {}) } }

    @Test fun reader() {
        val id = seed()
        val ctl = Robolectric.buildActivity(SzReaderActivity::class.java, Intent(app, SzReaderActivity::class.java).putExtra(SzReaderActivity.EXTRA_ID, id)).setup()
        pump(300); save(ctl.get().window.decorView, "reader")
        ctl.pause().stop().destroy()
    }
}
