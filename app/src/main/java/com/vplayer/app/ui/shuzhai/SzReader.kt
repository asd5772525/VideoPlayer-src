package com.vplayer.app.ui.shuzhai

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.vplayer.app.App
import com.vplayer.app.shuzhai.data.SzBook
import com.vplayer.app.shuzhai.data.SzChapter
import com.vplayer.app.shuzhai.data.SzMark
import com.vplayer.app.shuzhai.data.SzText
import com.vplayer.app.ui.theme.AppTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File

/** 阅读设置（单独的 SharedPreferences） */
data class SzReaderConfig(
    val fontSp: Int = 19, val lineSpacing: Float = 1.7f, val paraSpacing: Float = 0.5f, val marginDp: Int = 22,
    /** READER_THEMES 下标 */
    val theme: Int = 0,
    /** 0 默认 · 1 宋体 · 2 黑体 · 3 等宽 */
    val font: Int = 0,
    val brightness: Float = -1f,
    /** 暖光（0..0.6） */
    val warm: Float = 0f,
    val keepScreenOn: Boolean = true,
    /** 0 左右翻页（滑动）· 1 左右翻页（无动画 / 墨水屏）· 2 上下滚动 */
    val pageMode: Int = 0,
    val volumeKeys: Boolean = true,
    /** 宽屏双栏 */
    val twoColumn: Boolean = true,
    /** 页脚：0 页码 · 1 本章剩余时间 · 2 全书剩余时间 · 3 百分比 */
    val footer: Int = 0,
    /** 漫画：true 条漫（上下）· false 单页 */
    val comicStrip: Boolean = true,
    /** 漫画单页：从右往左 */
    val comicRtl: Boolean = false,
)

class SzReaderPrefs(context: Context) {
    private val sp = context.getSharedPreferences("sz_reader", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(load())
    val state: StateFlow<SzReaderConfig> = _state
    val value get() = _state.value
    private fun load() = SzReaderConfig(
        sp.getInt("fontSp", 19), sp.getFloat("lineSpacing", 1.7f), sp.getFloat("paraSpacing", 0.5f), sp.getInt("marginDp", 22),
        sp.getInt("theme", 0), sp.getInt("font", 0), sp.getFloat("brightness", -1f), sp.getFloat("warm", 0f), sp.getBoolean("keepScreenOn", true),
        sp.getInt("pageMode", 0), sp.getBoolean("volumeKeys", true), sp.getBoolean("twoColumn", true), sp.getInt("footer", 0),
        sp.getBoolean("comicStrip", true), sp.getBoolean("comicRtl", false),
    )
    fun update(f: (SzReaderConfig) -> SzReaderConfig) {
        val n = f(_state.value)
        sp.edit().putInt("fontSp", n.fontSp.coerceIn(12, 36)).putFloat("lineSpacing", n.lineSpacing.coerceIn(1f, 2.6f)).putFloat("paraSpacing", n.paraSpacing.coerceIn(0f, 2f))
            .putInt("marginDp", n.marginDp.coerceIn(8, 48)).putInt("theme", n.theme.coerceIn(0, READER_THEMES.size - 1)).putInt("font", n.font.coerceIn(0, 3))
            .putFloat("brightness", n.brightness).putFloat("warm", n.warm.coerceIn(0f, 0.6f)).putBoolean("keepScreenOn", n.keepScreenOn)
            .putInt("pageMode", n.pageMode.coerceIn(0, 2)).putBoolean("volumeKeys", n.volumeKeys).putBoolean("twoColumn", n.twoColumn)
            .putInt("footer", n.footer.coerceIn(0, 3)).putBoolean("comicStrip", n.comicStrip).putBoolean("comicRtl", n.comicRtl).apply()
        _state.value = load()
    }
}

sealed interface SzChapterState {
    data object Loading : SzChapterState
    data class Text(val idx: Int, val title: String, val lines: List<String>, val startPct: Float, val fromEnd: Boolean, val state: Int) : SzChapterState
    data class Images(val idx: Int, val title: String, val files: List<File>, val startPct: Float, val fromEnd: Boolean, val state: Int) : SzChapterState
}

data class InBookHit(val chapter: Int, val title: String, val pct: Float, val snippet: String)

class SzReaderViewModel(app: Application) : AndroidViewModel(app) {
    private val sz = (app as App).container.shuzhai
    val prefs = SzReaderPrefs(app)
    val book = MutableStateFlow<SzBook?>(null)
    val chapters = MutableStateFlow<List<SzChapter>>(emptyList())
    val state = MutableStateFlow<SzChapterState>(SzChapterState.Loading)
    val marks = MutableStateFlow<List<SzMark>>(emptyList())
    val hits = MutableStateFlow<List<InBookHit>>(emptyList())
    val query = MutableStateFlow("")
    val searching = MutableStateFlow(false)
    val turns = MutableSharedFlow<Int>(extraBufferCapacity = 4)
    /** 自己的阅读速度（字 / 分），没统计够时按 400 */
    var speed = 400
    private var loadJob: Job? = null
    private var started = false
    private var lastSave = System.currentTimeMillis()
    private var lastChars = 0
    private val json = Json { ignoreUnknownKeys = true }

    fun start(id: String) {
        if (started) return
        started = true
        viewModelScope.launch {
            val b = withContext(Dispatchers.IO) { sz.store.book(id) } ?: return@launch
            book.value = b
            chapters.value = withContext(Dispatchers.IO) { sz.store.chapters(id) }
            marks.value = withContext(Dispatchers.IO) { sz.store.marks(id) }
            speed = withContext(Dispatchers.IO) { sz.store.stats().speed }.takeIf { it > 50 } ?: 400
            open(b.progCh, b.progPct)
            // 下载中的书：每 5 秒刷新一次目录状态，没下载完的章节下完后自动显示
            while (isActive) {
                delay(5_000)
                val fresh = withContext(Dispatchers.IO) { sz.store.chapters(id) }
                if (fresh != chapters.value) {
                    chapters.value = fresh
                    val s = state.value
                    if (s is SzChapterState.Text && s.state == 0 && fresh.getOrNull(s.idx)?.state != 0) open(s.idx, 0f)
                    if (s is SzChapterState.Images && s.state == 0 && fresh.getOrNull(s.idx)?.state != 0) open(s.idx, 0f)
                }
            }
        }
    }

    fun open(idx: Int, pct: Float = 0f, fromEnd: Boolean = false) {
        val b = book.value ?: return
        val chs = chapters.value
        if (chs.isEmpty()) return
        val i = idx.coerceIn(0, chs.size - 1)
        loadJob?.cancel()
        state.value = SzChapterState.Loading
        loadJob = viewModelScope.launch {
            val (title, body, st) = withContext(Dispatchers.IO) { sz.store.chapter(b.id, i) } ?: Triple(chs[i].title, "", 3)
            state.value = if (b.isComic) {
                val names = runCatching { json.decodeFromString<List<String>>(body.ifEmpty { "[]" }) }.getOrDefault(emptyList())
                SzChapterState.Images(i, title, names.map { File(sz.store.comicDir(b.id, i), it) }, pct, fromEnd, st)
            } else {
                val text = withContext(Dispatchers.Default) { SzText.clean(body, sz.settings.value) }
                val lines = text.lines().filter { it.isNotBlank() }.ifEmpty {
                    listOf(when (st) { 0 -> "这一章还在下载，下完后自动显示…"; 2 -> "付费章节，已跳过（在书斋设置里填站点 Cookie 后可下载已购章节）"; 3 -> "这一章下载失败，可以在任务里点重试"; else -> "（空章节）" })
                }
                SzChapterState.Text(i, title, lines, pct, fromEnd, st)
            }
        }
    }

    fun current(): Int = when (val s = state.value) { is SzChapterState.Text -> s.idx; is SzChapterState.Images -> s.idx; else -> book.value?.progCh ?: 0 }
    fun next() { (current() + 1).let { if (it < chapters.value.size) open(it) } }
    fun prev(fromEnd: Boolean = true) { (current() - 1).let { if (it >= 0) open(it, 0f, fromEnd) } }

    /** 保存进度 + 阅读统计（两次保存之间的时间，最多算 2 分钟，防挂机） */
    fun saveProgress(idx: Int, pct: Float, charsRead: Int) {
        val b = book.value ?: return
        val now = System.currentTimeMillis()
        val secs = ((now - lastSave) / 1000).toInt().coerceIn(0, 120)
        lastSave = now
        val chars = (charsRead - lastChars).coerceAtLeast(0); lastChars = charsRead
        viewModelScope.launch(Dispatchers.IO) { sz.store.saveProgress(b.id, idx, pct.coerceIn(0f, 1f), secs, chars) }
    }

    fun resetChars(v: Int) { lastChars = v }

    fun toggleMark(idx: Int, pct: Float, excerpt: String) {
        val b = book.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val near = marks.value.firstOrNull { it.ch == idx && kotlin.math.abs(it.pct - pct) < 0.02f }
            if (near != null) sz.store.deleteMark(near.id) else sz.store.addMark(b.id, idx, pct, "${chapters.value.getOrNull(idx)?.title ?: ""}｜$excerpt")
            marks.value = sz.store.marks(b.id)
        }
    }

    fun deleteMark(id: Long) { val b = book.value ?: return; viewModelScope.launch(Dispatchers.IO) { sz.store.deleteMark(id); marks.value = sz.store.marks(b.id) } }

    /** 全书搜索 */
    fun search(q0: String) {
        val b = book.value ?: return
        val q = q0.trim()
        query.value = q; hits.value = emptyList()
        if (q.isEmpty() || b.isComic) return
        searching.value = true
        viewModelScope.launch {
            val out = ArrayList<InBookHit>()
            withContext(Dispatchers.IO) {
                for (c in chapters.value) {
                    if (out.size >= 300) break
                    if (c.state != 1) continue
                    val text = sz.store.chapter(b.id, c.idx)?.second ?: continue
                    var i = text.indexOf(q, ignoreCase = true)
                    while (i >= 0 && out.size < 300) {
                        val s = maxOf(0, i - 14); val e = minOf(text.length, i + q.length + 14)
                        out += InBookHit(c.idx, c.title, i.toFloat() / text.length.coerceAtLeast(1), text.substring(s, e).replace('\n', ' '))
                        i = text.indexOf(q, i + q.length, ignoreCase = true)
                    }
                }
            }
            hits.value = out; searching.value = false
        }
    }

    /** 本章之后还有多少字（全书剩余时间用） */
    fun charsAfter(idx: Int): Long = chapters.value.filter { it.idx > idx && it.state == 1 }.sumOf { it.size.toLong() }
}

/** v1.7 书斋阅读页（小说 / 漫画共用）：音量键翻页、屏幕常亮、亮度、暖光、全屏沉浸 */
class SzReaderActivity : ComponentActivity() {
    val vm: SzReaderViewModel by viewModels(factoryProducer = {
        object : androidx.lifecycle.ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T = SzReaderViewModel(application) as T
        }
    })

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        vm.start(intent.getStringExtra(EXTRA_ID) ?: "")
        setContent {
            val cfg by vm.prefs.state.collectAsState()
            LaunchedEffect(cfg.keepScreenOn, cfg.brightness) { applyWindow(cfg.keepScreenOn, cfg.brightness) }
            val colors = readerColors(cfg.theme)
            AppTheme(if (colors.bg.luminance() < 0.3f) 1 else 2) {
                Box(Modifier.fillMaxSize().background(colors.bg)) {
                    val book by vm.book.collectAsState()
                    if (book?.isComic == true) SzComicReader(vm, onBack = { finish() }, onImmersive = ::immersive)
                    else SzNovelReader(vm, onBack = { finish() }, onImmersive = ::immersive)
                    if (cfg.warm > 0f) Box(Modifier.fillMaxSize().background(Color(0xFFFF9A3C).copy(alpha = cfg.warm * 0.45f)))
                }
            }
        }
    }

    private fun Color.luminance() = 0.299f * red + 0.587f * green + 0.114f * blue

    fun immersive(on: Boolean) {
        val c = WindowInsetsControllerCompat(window, window.decorView)
        c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (on) c.hide(WindowInsetsCompat.Type.systemBars()) else c.show(WindowInsetsCompat.Type.systemBars())
    }

    private fun applyWindow(keepOn: Boolean, brightness: Float) {
        if (keepOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val lp = window.attributes
        lp.screenBrightness = if (brightness < 0) WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE else brightness.coerceIn(0.02f, 1f)
        window.attributes = lp
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (vm.prefs.value.volumeKeys && (event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || event.keyCode == KeyEvent.KEYCODE_VOLUME_UP)) {
            if (event.action == KeyEvent.ACTION_DOWN) vm.turns.tryEmit(if (event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) 1 else -1)
            return true
        }
        if (event.action == KeyEvent.ACTION_DOWN) when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_PAGE_DOWN -> { vm.turns.tryEmit(1); return true }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_PAGE_UP -> { vm.turns.tryEmit(-1); return true }
        }
        return super.dispatchKeyEvent(event)
    }

    companion object {
        const val EXTRA_ID = "bookId"
        fun start(ctx: Context, bookId: String) = ctx.startActivity(Intent(ctx, SzReaderActivity::class.java).putExtra(EXTRA_ID, bookId))
    }
}
