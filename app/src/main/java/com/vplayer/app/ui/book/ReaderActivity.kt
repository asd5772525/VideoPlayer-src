package com.vplayer.app.ui.book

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
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.vplayer.app.App
import com.vplayer.app.book.db.BookChapterEntity
import com.vplayer.app.book.db.BookEntity
import com.vplayer.app.book.db.BookmarkEntity
import com.vplayer.app.book.repo.ImageRef
import com.vplayer.app.ui.theme.AppTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface ChapterState {
    data object Loading : ChapterState
    /** 小说：段落（图片行是 `<img src="…">`） */
    data class Text(val idx: Int, val title: String, val lines: List<String>, val startPos: Int, val atEnd: Boolean) : ChapterState
    /** 漫画：图片 */
    data class Images(val idx: Int, val title: String, val images: List<ImageRef>, val startPos: Int, val atEnd: Boolean) : ChapterState
    data class Error(val idx: Int, val title: String, val msg: String) : ChapterState
}

data class InBookHit(val chapter: Int, val title: String, val pos: Int, val snippet: String)

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ReaderViewModel(app: Application) : AndroidViewModel(app) {
    private val m = (app as App).container.books
    val prefs = m.prefs
    val book = MutableStateFlow<BookEntity?>(null)
    val chapters = MutableStateFlow<List<BookChapterEntity>>(emptyList())
    val state = MutableStateFlow<ChapterState>(ChapterState.Loading)
    val query = MutableStateFlow("")
    val hits = MutableStateFlow<List<InBookHit>>(emptyList())
    val hitIndex = MutableStateFlow(-1)
    val searching = MutableStateFlow(false)
    /** 音量键翻页：-1 上一页，+1 下一页 */
    val turns = MutableSharedFlow<Int>(extraBufferCapacity = 4)
    private val bookId = MutableStateFlow("")
    val bookmarks: StateFlow<List<BookmarkEntity>> = bookId.flatMapLatest { if (it.isEmpty()) emptyFlow() else m.repo.bookmarks(it) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    private var loadJob: Job? = null
    var started = false

    fun start(id: String, chapter: Int, pos: Int, q: String) {
        if (started) return
        started = true
        bookId.value = id
        query.value = q
        viewModelScope.launch {
            val b = m.repo.get(id) ?: run { state.value = ChapterState.Error(0, "", "这本书已经删除"); return@launch }
            book.value = b
            chapters.value = m.repo.chapters(id)
            open(if (chapter >= 0) chapter else b.durChapter, if (pos >= 0) pos else b.durPos)
        }
    }

    /** 打开一章：pos = 章内位置（小说字符偏移 / 漫画第几张），Int.MAX_VALUE = 从末尾（向前翻进上一章） */
    fun open(idx: Int, pos: Int = 0) {
        val b = book.value ?: return
        val chs = chapters.value
        if (chs.isEmpty()) { state.value = ChapterState.Error(0, "", "没有章节"); return }
        val i = idx.coerceIn(0, chs.size - 1)
        loadJob?.cancel()
        state.value = ChapterState.Loading
        loadJob = viewModelScope.launch {
            val title = chs[i].title
            runCatching {
                val cur = m.repo.get(b.id) ?: b
                if (cur.comic || b.kind == BookEntity.KIND_COMIC) {
                    val imgs = m.repo.chapterImages(cur, i)
                    ChapterState.Images(i, title, imgs, if (pos == Int.MAX_VALUE) (imgs.size - 1).coerceAtLeast(0) else pos.coerceIn(0, (imgs.size - 1).coerceAtLeast(0)), pos == Int.MAX_VALUE)
                } else {
                    val text = m.repo.chapterText(cur, i)
                    // 在线书：识别出这一章大多是图片 → 换漫画模式
                    val nb = m.repo.get(b.id)
                    if (nb != null && nb.comic && !cur.comic) {
                        book.value = nb
                        return@runCatching ChapterState.Images(i, title, m.repo.chapterImages(nb, i), 0, false)
                    }
                    val lines = text.lines().filter { it.isNotBlank() }
                    ChapterState.Text(i, title, lines, if (pos == Int.MAX_VALUE) Int.MAX_VALUE else pos, pos == Int.MAX_VALUE)
                }
            }.onSuccess { state.value = it }.onFailure { e ->
                if (e is kotlinx.coroutines.CancellationException) throw e
                state.value = ChapterState.Error(i, title, e.message ?: e.javaClass.simpleName)
            }
        }
    }

    fun next() { (current() + 1).let { if (it < chapters.value.size) open(it, 0) } }
    fun prev(fromEnd: Boolean = true) { (current() - 1).let { if (it >= 0) open(it, if (fromEnd) Int.MAX_VALUE else 0) } }
    fun current(): Int = when (val s = state.value) { is ChapterState.Text -> s.idx; is ChapterState.Images -> s.idx; is ChapterState.Error -> s.idx; else -> book.value?.durChapter ?: 0 }

    fun saveProgress(idx: Int, pos: Int, frac: Float) {
        val b = book.value ?: return
        val title = chapters.value.getOrNull(idx)?.title ?: ""
        viewModelScope.launch(Dispatchers.IO) { m.repo.saveProgress(b, idx, pos, title, frac) }
    }

    fun toggleBookmark(idx: Int, pos: Int, excerpt: String) {
        val b = book.value ?: return
        viewModelScope.launch {
            val near = bookmarks.value.firstOrNull { it.chapter == idx && kotlin.math.abs(it.pos - pos) < 200 }
            if (near != null) m.repo.deleteBookmark(near.id)
            else m.repo.addBookmark(BookmarkEntity(bookId = b.id, chapter = idx, pos = pos, chapterTitle = chapters.value.getOrNull(idx)?.title ?: "", excerpt = excerpt.take(60)))
        }
    }

    fun isCached(i: Int): Boolean = book.value?.let { m.repo.isCached(it.id, i) } ?: false

    fun deleteBookmark(id: Long) = viewModelScope.launch { m.repo.deleteBookmark(id) }

    /** 书内搜索：本地书搜全部章节；在线书只搜已缓存的章节 */
    fun search(q: String) {
        val b = book.value ?: return
        query.value = q.trim()
        hits.value = emptyList(); hitIndex.value = -1
        if (q.isBlank()) return
        searching.value = true
        viewModelScope.launch {
            val out = ArrayList<InBookHit>()
            withContext(Dispatchers.IO) {
                for (c in chapters.value) {
                    if (out.size >= 300) break
                    if (b.isOnline && !m.repo.isCached(b.id, c.idx)) continue
                    if (b.comic) break
                    val text = runCatching { m.repo.chapterText(b, c.idx) }.getOrNull() ?: continue
                    val plain = text.lines().filter { it.isNotBlank() }.joinToString("\n")
                    var i = plain.indexOf(q, ignoreCase = true)
                    while (i >= 0 && out.size < 300) {
                        val s = maxOf(0, i - 14); val e = minOf(plain.length, i + q.length + 14)
                        out += InBookHit(c.idx, c.title, i, plain.substring(s, e).replace('\n', ' '))
                        i = plain.indexOf(q, i + q.length, ignoreCase = true)
                    }
                }
            }
            hits.value = out
            searching.value = false
        }
    }

    fun jumpHit(k: Int) {
        val list = hits.value
        if (list.isEmpty()) return
        val i = ((k % list.size) + list.size) % list.size
        hitIndex.value = i
        open(list[i].chapter, list[i].pos)
    }
}

/**
 * v1.6 阅读页（小说 / 漫画共用一个 Activity）：音量键翻页、屏幕常亮、亮度、全屏沉浸。
 */
class ReaderActivity : ComponentActivity() {
    // 显式工厂：用这个 Activity 的 application（不用 AndroidViewModelFactory 的进程级单例）
    val vm: ReaderViewModel by viewModels(factoryProducer = {
        object : androidx.lifecycle.ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T = ReaderViewModel(application) as T
        }
    })

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        vm.start(intent.getStringExtra(EXTRA_ID) ?: "", intent.getIntExtra(EXTRA_CHAPTER, -1), intent.getIntExtra(EXTRA_POS, -1), intent.getStringExtra(EXTRA_QUERY) ?: "")
        setContent {
            val cfg by vm.prefs.state.collectAsState()
            LaunchedEffect(cfg.keepScreenOn, cfg.brightness) { applyWindow(cfg.keepScreenOn, cfg.brightness) }
            AppTheme(if (cfg.theme == 0) 1 else 2) {
                Box(Modifier.fillMaxSize().background(readerColors(cfg.theme).bg)) {
                    val book by vm.book.collectAsState()
                    val st by vm.state.collectAsState()
                    if (book?.comic == true || st is ChapterState.Images) ComicReader(vm, onBack = { finish() }, onImmersive = ::immersive)
                    else NovelReader(vm, onBack = { finish() }, onImmersive = ::immersive)
                }
            }
        }
    }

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
        return super.dispatchKeyEvent(event)
    }

    companion object {
        const val EXTRA_ID = "bookId"
        const val EXTRA_CHAPTER = "chapter"
        const val EXTRA_POS = "pos"
        const val EXTRA_QUERY = "query"

        fun intent(ctx: Context, bookId: String, chapter: Int = -1, pos: Int = -1, query: String = ""): Intent =
            Intent(ctx, ReaderActivity::class.java).putExtra(EXTRA_ID, bookId).putExtra(EXTRA_CHAPTER, chapter).putExtra(EXTRA_POS, pos).putExtra(EXTRA_QUERY, query)

        fun start(ctx: Context, bookId: String, chapter: Int = -1, pos: Int = -1, query: String = "") = ctx.startActivity(intent(ctx, bookId, chapter, pos, query))
    }
}
