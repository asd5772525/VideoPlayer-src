package com.vplayer.app.ui.book

import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vplayer.app.AppContainer
import com.vplayer.app.book.db.BookDownloadEntity
import com.vplayer.app.book.db.BookEntity
import com.vplayer.app.book.db.BookSourceEntity
import com.vplayer.app.book.repo.BookMerge
import com.vplayer.app.book.repo.BookSearchState
import com.vplayer.app.book.repo.BookSourceGroups
import com.vplayer.app.book.repo.MergedBook
import com.vplayer.app.book.repo.ShelfHit
import com.vplayer.app.book.repo.isComic
import com.vplayer.app.book.source.ExploreKind
import com.vplayer.app.book.web.BookInfo
import com.vplayer.app.book.web.SearchBook
import com.vplayer.app.book.web.TocChapter
import com.vplayer.app.ui.category.Chip
import com.vplayer.app.ui.components.EmptyBox
import com.vplayer.app.ui.components.PrimaryButton
import com.vplayer.app.ui.components.ScreenHeader
import com.vplayer.app.ui.components.SecondaryButton
import com.vplayer.app.ui.components.SkeletonBlock
import com.vplayer.app.ui.components.TextAction
import com.vplayer.app.ui.components.appViewModel
import com.vplayer.app.ui.components.container
import com.vplayer.app.ui.components.hairlineBottom
import com.vplayer.app.ui.theme.Accent
import com.vplayer.app.ui.theme.ControlShape
import com.vplayer.app.ui.theme.Ok
import com.vplayer.app.ui.theme.Space
import com.vplayer.app.ui.theme.Warn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

/** 页面之间传递搜索结果（对象太大，不放进导航参数） */
fun BookEntity.toMerged(): MergedBook {
    val sb = SearchBook(title, author, bookUrl, coverUrl, intro, "", lastChapter, sourceUrl, sourceName)
    return MergedBook(BookMerge.key(sb), title, author, listOf(sb))
}

object BookNav {
    @Volatile var searchSeg: Int = 0
    @Volatile var checkUrls: List<String>? = null
    @Volatile var detail: MergedBook? = null
    @Volatile var exploreSource: String? = null
    @Volatile var debugSource: String? = null
    @Volatile var editSource: String? = null
}

// ======================= 搜索（小说 / 漫画 / 书架） =======================

class BookSearchVM(val c: AppContainer) : ViewModel() {
    val state = MutableStateFlow(BookSearchState())
    val shelf = MutableStateFlow<Pair<List<BookEntity>, List<ShelfHit>>?>(null)
    val shelfRunning = MutableStateFlow(false)
    private var job: Job? = null
    private var lastKey = ""

    fun search(kw: String, kind: Int) {
        val k = kw.trim()
        if (k.isEmpty()) return
        val key = "$kind|$k"
        if (key == lastKey && (state.value.running || state.value.results.isNotEmpty() || shelf.value != null)) return
        lastKey = key
        job?.cancel()
        if (kind == 2) {
            shelfRunning.value = true
            job = viewModelScope.launch { shelf.value = runCatching { c.books.repo.searchShelf(k) }.getOrNull(); shelfRunning.value = false }
            return
        }
        // 粘贴的书籍地址：匹配某个书源的 bookUrlPattern → 直接打开详情
        if (k.startsWith("http://") || k.startsWith("https://")) {
            job = viewModelScope.launch {
                val src = c.books.sources.enabled().firstOrNull { e ->
                    val p = runCatching { com.vplayer.app.book.source.BookSource(com.vplayer.app.book.repo.BookSourceRepo.JsonObjectOf(e.json)).bookUrlPattern }.getOrDefault("")
                    p.isNotBlank() && runCatching { Regex(p).containsMatchIn(k) }.getOrDefault(false)
                }
                if (src != null) {
                    val res = runCatching { withContext(Dispatchers.IO) { c.books.sources.webBook(src).explore(k) } }.getOrNull().orEmpty()
                    state.value = BookSearchState(k, false, 1, 1, if (res.isEmpty()) 1 else 0, BookMerge.merge(emptyList(), res, k))
                } else state.value = BookSearchState(k, false, 0, 0, 0, emptyList())
            }
            return
        }
        job = viewModelScope.launch { c.books.search.search(k, kind == 1).collect { state.value = it } }
    }

    fun reset() { lastKey = ""; job?.cancel(); state.value = BookSearchState(); shelf.value = null }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun BookSearchPane(kind: Int, header: @Composable () -> Unit, onDetail: (MergedBook) -> Unit, onSources: () -> Unit, initialQuery: String = "") {
    val vm = appViewModel(key = "booksearch$kind") { BookSearchVM(it) }
    val c = container()
    val ctx = LocalContext.current
    val st by vm.state.collectAsState()
    val shelf by vm.shelf.collectAsState()
    val shelfRunning by vm.shelfRunning.collectAsState()
    val sources by c.books.sources.sources.collectAsState(initial = null)
    var input by rememberSaveable(kind) { mutableStateOf(initialQuery) }
    var keyword by rememberSaveable(kind) { mutableStateOf(initialQuery) }
    LaunchedEffect(keyword, kind) { if (keyword.isNotBlank()) vm.search(keyword, kind) }
    val submit = { if (input.isNotBlank()) keyword = input.trim() }
    Column(Modifier.fillMaxSize().padding(horizontal = Space.page)) {
        header()
        Row(
            Modifier.fillMaxWidth().padding(top = Space.xs).height(52.dp).clip(ControlShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(horizontal = Space.m),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.Search, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Box(Modifier.weight(1f).padding(horizontal = Space.s)) {
                if (input.isEmpty()) Text(when (kind) { 2 -> "书名、作者、正文"; 1 -> "漫画名、作者"; else -> "书名、作者、书籍地址" },
                    style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                BasicTextField(
                    value = input, onValueChange = { input = it }, singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(Accent), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { submit() }), modifier = Modifier.fillMaxWidth(),
                )
            }
            if (input.isNotEmpty()) Icon(Icons.Outlined.Cancel, "清除", Modifier.size(20.dp).clip(CircleShape)
                .clickable { input = ""; keyword = ""; vm.reset() }, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (kind == 2) {
            if (keyword.isBlank()) { EmptyBox("搜索书架里的书名、作者和导入小说的正文", icon = Icons.Outlined.Search); return@Column }
            if (shelfRunning) { LinearProgressIndicator(color = Accent, modifier = Modifier.fillMaxWidth().padding(top = Space.s).height(2.dp)); return@Column }
            ShelfResults(shelf, keyword)
            return@Column
        }
        if (sources != null && sources!!.isEmpty()) {
            EmptyBox("还没有书源", actionText = "添加书源", icon = Icons.Outlined.Search, onAction = onSources); return@Column
        }
        if (keyword.isBlank()) {
            val n = sources?.count { it.enabled && it.type != 1 && it.isComic() == (kind == 1) && BookSourceGroups.visible(it, c.books.prefs.value.hiddenGroups) } ?: 0
            EmptyBox(if (n > 0) "在 $n 个${if (kind == 1) "漫画" else "小说"}书源里搜索" else "没有可用的${if (kind == 1) "漫画" else "小说"}书源", icon = Icons.Outlined.Search)
            return@Column
        }
        Text(
            if (st.running) "正在搜索 ${st.done} / ${st.total} 个书源" else "${st.results.size} 本 · ${st.total} 个书源" + if (st.failed > 0) " · ${st.failed} 个失败" else "",
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Space.m),
        )
        if (st.running) LinearProgressIndicator(progress = { st.done.toFloat() / st.total.coerceAtLeast(1) }, color = Accent,
            trackColor = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth().padding(top = Space.xs).height(2.dp))
        if (kind == 1) LazyVerticalGrid(
            columns = GridCells.Adaptive(104.dp), modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(Space.s), verticalArrangement = Arrangement.spacedBy(Space.m),
            contentPadding = PaddingValues(top = Space.s, bottom = Space.l),
        ) {
            items(st.results, key = { it.key }) { m ->
                Column(Modifier.clip(RoundedCornerShape(8.dp)).clickable { onDetail(m) }) {
                    Box {
                        RemoteCover(m.cover, m.name, modifier = Modifier.fillMaxWidth())
                        if (m.hits.size > 1) Text("${m.hits.size} 源", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).clip(RoundedCornerShape(6.dp)).background(Accent).padding(horizontal = 5.dp, vertical = 1.dp))
                    }
                    Text(m.name, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                    Text(m.lastChapter.ifBlank { m.author }, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (st.running && st.results.isEmpty()) items(6) { Column { SkeletonBlock(Modifier.fillMaxWidth().height(146.dp)); SkeletonBlock(Modifier.padding(top = 6.dp).fillMaxWidth(0.7f).height(12.dp)) } }
            if (!st.running && st.results.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { EmptyBox("没有找到「${st.keyword}」") }
        } else LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = Space.xs, bottom = Space.l)) {
            items(st.results, key = { it.key }) { m -> NovelRow(m) { onDetail(m) } }
            if (st.running && st.results.isEmpty()) items(5) { NovelSkeleton() }
            if (!st.running && st.results.isEmpty()) item { EmptyBox("没有找到「${st.keyword}」") }
        }
    }
    @Suppress("UNUSED_VARIABLE") val u = ctx
}

@Composable
fun NovelRow(m: MergedBook, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).hairlineBottom(MaterialTheme.colorScheme.outline).padding(vertical = 12.dp)) {
        RemoteCover(m.cover, m.name, modifier = Modifier.width(60.dp))
        Column(Modifier.weight(1f).padding(start = Space.m)) {
            Text(m.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(listOf(m.author, m.hits.first().kind.substringBefore(',')).filter { it.isNotBlank() }.joinToString(" · ") + "  ·  ${m.hits.size} 个书源",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
            if (m.lastChapter.isNotBlank()) Text("最新：${m.lastChapter}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
            if (m.intro.isNotBlank()) Text(m.intro.replace('\n', ' '), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
        }
    }
}

@Composable
private fun NovelSkeleton() {
    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
        SkeletonBlock(Modifier.width(60.dp).height(84.dp))
        Column(Modifier.weight(1f).padding(start = Space.m)) {
            SkeletonBlock(Modifier.fillMaxWidth(0.5f).height(14.dp))
            SkeletonBlock(Modifier.padding(top = 8.dp).fillMaxWidth(0.7f).height(10.dp))
            SkeletonBlock(Modifier.padding(top = 8.dp).fillMaxWidth(0.9f).height(10.dp))
        }
    }
}

@Composable
private fun ShelfResults(res: Pair<List<BookEntity>, List<ShelfHit>>?, q: String) {
    val ctx = LocalContext.current
    val hl = Accent.copy(alpha = 0.35f)
    if (res == null || (res.first.isEmpty() && res.second.isEmpty())) { EmptyBox("书架里没有「$q」"); return }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = Space.s, bottom = Space.l)) {
        if (res.first.isNotEmpty()) {
            item { Text("书名 / 作者", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = Space.xs)) }
            items(res.first, key = { "b" + it.id }) { b ->
                Row(Modifier.fillMaxWidth().clickable { ReaderActivity.start(ctx, b.id) }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    BookCover(b.cover, b.title, Modifier.width(40.dp))
                    Column(Modifier.padding(start = Space.s)) {
                        Text(highlight(b.title, q, hl), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(highlight(b.author.ifBlank { progressLabel(b) }, q, hl), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    }
                }
            }
        }
        if (res.second.isNotEmpty()) {
            item { Text("正文 ${res.second.size} 处", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Space.m, bottom = Space.xs)) }
            itemsIndexed(res.second, key = { i, h -> "h$i" + h.book.id }) { _, h ->
                Column(Modifier.fillMaxWidth().clickable { ReaderActivity.start(ctx, h.book.id, h.chapter, h.pos, q) }.hairlineBottom(MaterialTheme.colorScheme.outline).padding(vertical = 10.dp)) {
                    Text("${h.book.title} · ${h.chapterTitle}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(highlight(h.snippet, q, hl), style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
                }
            }
        }
    }
}

// ======================= 书籍详情 =======================

class BookDetailVM(val c: AppContainer) : ViewModel() {
    val merged = MutableStateFlow<MergedBook?>(null)
    val current = MutableStateFlow<SearchBook?>(null)
    val info = MutableStateFlow<BookInfo?>(null)
    val toc = MutableStateFlow<List<TocChapter>>(emptyList())
    val loading = MutableStateFlow(false)
    val error = MutableStateFlow<String?>(null)
    val onShelf = MutableStateFlow<BookEntity?>(null)
    val findingSources = MutableStateFlow(false)
    private var job: Job? = null

    fun start(m: MergedBook) {
        if (merged.value?.key == m.key && merged.value?.hits?.size == m.hits.size) return
        merged.value = m
        load(m.best)
    }

    fun load(sb: SearchBook) {
        current.value = sb
        job?.cancel()
        loading.value = true; error.value = null; info.value = null; toc.value = emptyList()
        job = viewModelScope.launch {
            onShelf.value = c.books.db.books().byBookUrl(sb.bookUrl)
            val e = c.books.sources.entity(sb.sourceUrl)
            if (e == null) { error.value = "书源已删除"; loading.value = false; return@launch }
            val wb = c.books.sources.webBook(e)
            runCatching {
                val inf = runInterruptible(Dispatchers.IO) { wb.info(sb) }
                info.value = inf
                toc.value = runInterruptible(Dispatchers.IO) { wb.toc(inf) }
            }.onFailure { if (it !is kotlinx.coroutines.CancellationException) error.value = it.message ?: it.javaClass.simpleName }
            loading.value = false
        }
    }

    /** 换源列表只有一个来源时，用书名再搜一遍所有书源（同名同作者的才算） */
    fun findSources() {
        val m = merged.value ?: return
        if (findingSources.value) return
        findingSources.value = true
        viewModelScope.launch {
            val comic = c.books.sources.entity(m.best.sourceUrl)?.isComic()
            c.books.search.search(m.name, comic).collect { s ->
                s.results.firstOrNull { it.key == m.key }?.let { found ->
                    val all = (merged.value?.hits ?: emptyList()) + found.hits.filter { h -> merged.value?.hits?.none { it.sourceUrl == h.sourceUrl } != false }
                    merged.value = m.copy(hits = all)
                }
            }
            findingSources.value = false
        }
    }

    suspend fun addToShelf(): BookEntity? {
        onShelf.value?.let { return it }
        val sb = current.value ?: return null
        return runCatching { c.books.repo.addOnline(sb, info.value, toc.value.takeIf { it.isNotEmpty() }) }
            .onFailure { error.value = it.message }.getOrNull()?.also { onShelf.value = it }
    }

    /** 已在书架上的书：换到另一个书源 */
    suspend fun switchShelfBook(sb: SearchBook): BookEntity? {
        val b = onShelf.value ?: return null
        return runCatching { c.books.repo.switchSource(b, sb) }.onFailure { error.value = it.message }.getOrNull()?.also { onShelf.value = it }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun BookDetailScreen(onBack: () -> Unit) {
    val vm = appViewModel(key = "bookdetail") { BookDetailVM(it) }
    LaunchedEffect(Unit) { BookNav.detail?.let { vm.start(it) } }
    val m by vm.merged.collectAsState()
    val cur by vm.current.collectAsState()
    val info by vm.info.collectAsState()
    val toc by vm.toc.collectAsState()
    val loading by vm.loading.collectAsState()
    val error by vm.error.collectAsState()
    val shelfBook by vm.onShelf.collectAsState()
    val finding by vm.findingSources.collectAsState()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var switching by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(false) }
    val mm = m ?: return
    val name = info?.name ?: mm.name
    val author = info?.author ?: mm.author
    val cover = info?.coverUrl?.ifBlank { null } ?: cur?.coverUrl ?: mm.cover
    val intro = info?.intro?.ifBlank { null } ?: cur?.intro ?: mm.intro

    val openAt: (Int) -> Unit = { idx ->
        scope.launch {
            val b = vm.addToShelf() ?: run { Toast.makeText(ctx, vm.error.value ?: "加入书架失败", Toast.LENGTH_SHORT).show(); return@launch }
            ReaderActivity.start(ctx, b.id, if (idx >= 0) idx else -1, if (idx >= 0) 0 else -1)
        }
    }

    val header: @Composable () -> Unit = {
        Box(Modifier.fillMaxWidth()) {
            // 模糊的封面背景（Android 12+ 才有模糊，低版本就是暗化的封面）+ 渐变到背景色
            CoverBackdrop(cover, Modifier.matchParentSize().blur(28.dp))
            Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(MaterialTheme.colorScheme.background.copy(alpha = 0.55f), MaterialTheme.colorScheme.background))))
            Column(Modifier.statusBarsPadding()) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
                Row(Modifier.padding(horizontal = Space.page, vertical = Space.s)) {
                    RemoteCover(cover, name, modifier = Modifier.width(108.dp))
                    Column(Modifier.weight(1f).padding(start = Space.m)) {
                        Text(name, style = MaterialTheme.typography.titleLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        if (author.isNotBlank()) Text(author, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                        val kind = info?.kind?.ifBlank { null } ?: cur?.kind
                        if (!kind.isNullOrBlank()) Text(kind.split(',').take(3).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, modifier = Modifier.padding(top = 2.dp))
                        Text("${cur?.sourceName ?: ""}" + (cur?.respondMs?.takeIf { it >= 0 }?.let { " · ${it}ms" } ?: ""), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                        val last = info?.lastChapter?.ifBlank { null } ?: cur?.lastChapter
                        if (!last.isNullOrBlank()) Text("最新：$last", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
    val actions: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth().padding(horizontal = Space.page, vertical = Space.s), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            SecondaryButton(if (shelfBook != null) "已在书架" else "加入书架", modifier = Modifier.weight(1f), enabled = shelfBook == null && !loading && error == null) {
                scope.launch { if (vm.addToShelf() != null) Toast.makeText(ctx, "已加入书架", Toast.LENGTH_SHORT).show() }
            }
            PrimaryButton(if (shelfBook != null && shelfBook!!.lastReadAt > 0) "继续阅读" else "开始阅读", modifier = Modifier.weight(1f), enabled = !loading && error == null && toc.isNotEmpty()) { openAt(-1) }
        }
        Row(Modifier.fillMaxWidth().clip(ControlShape).clickable { switching = true; if (mm.hits.size <= 1) vm.findSources() }.padding(horizontal = Space.page, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.SwapHoriz, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("换源", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(start = 8.dp).weight(1f))
            Text("${mm.hits.size} 个来源", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (intro.isNotBlank()) Column(Modifier.padding(horizontal = Space.page).clickable { expanded = !expanded }) {
            Text("简介", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Space.s, bottom = 4.dp))
            Text(intro, style = MaterialTheme.typography.bodyMedium, maxLines = if (expanded) Int.MAX_VALUE else 4, overflow = TextOverflow.Ellipsis)
            if (!expanded && intro.length > 80) Row(verticalAlignment = Alignment.CenterVertically) {
                Text("展开", style = MaterialTheme.typography.labelMedium, color = Accent); Icon(Icons.Outlined.ExpandMore, null, Modifier.size(16.dp), tint = Accent)
            }
        }
        error?.let { Text("加载失败：$it", color = com.vplayer.app.ui.theme.Bad, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = Space.page, vertical = Space.s)) }
    }
    val tocItems: LazyListScope.() -> Unit = {
        item {
            Text(if (loading) "目录加载中" else "目录 · ${toc.size} 章", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = Space.page, top = Space.m, bottom = Space.xs))
        }
        if (loading) items(6) { SkeletonBlock(Modifier.padding(horizontal = Space.page, vertical = 8.dp).fillMaxWidth(0.6f).height(14.dp)) }
        itemsIndexed(toc) { i, t ->
            Text(t.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (t.isVolume) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                fontWeight = if (t.isVolume) FontWeight.SemiBold else FontWeight.Normal,
                modifier = Modifier.fillMaxWidth().clickable { openAt(i) }.padding(horizontal = Space.page, vertical = 11.dp))
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (maxWidth >= 600.dp) Row(Modifier.fillMaxSize()) {
            LazyColumn(Modifier.weight(1f).fillMaxHeight()) { item { header() }; item { actions() } }
            LazyColumn(Modifier.weight(1f).fillMaxHeight().statusBarsPadding(), content = tocItems)
        } else LazyColumn(Modifier.fillMaxSize()) {
            item { header() }
            item { actions() }
            tocItems()
            item { Spacer(Modifier.height(Space.xl)) }
        }
    }

    if (switching) ModalBottomSheet(onDismissRequest = { switching = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().heightIn(max = 520.dp).padding(horizontal = Space.page)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("换源", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                if (finding) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Accent)
                else TextAction("搜索更多") { vm.findSources() }
            }
            LazyColumn(Modifier.padding(top = Space.s)) {
                items(mm.hits.sortedBy { if (it.respondMs < 0) Long.MAX_VALUE else it.respondMs }, key = { it.sourceUrl }) { h ->
                    val on = h.sourceUrl == cur?.sourceUrl
                    Row(Modifier.fillMaxWidth().clickable {
                        switching = false
                        if (shelfBook != null && !on) scope.launch {
                            vm.switchShelfBook(h)?.let { Toast.makeText(ctx, "已换到「${h.sourceName}」", Toast.LENGTH_SHORT).show() }
                            vm.load(h)
                        } else vm.load(h)
                    }.hairlineBottom(MaterialTheme.colorScheme.outline).padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(h.sourceName, style = MaterialTheme.typography.bodyMedium, color = if (on) Accent else MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(h.lastChapter.ifBlank { "—" }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        val ms = h.respondMs
                        Box(Modifier.size(6.dp).clip(CircleShape).background(when { ms < 0 -> com.vplayer.app.ui.theme.Bad; ms < 1500 -> Ok; else -> Warn }))
                        Text(if (ms >= 0) " ${ms}ms" else " —", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            Spacer(Modifier.height(Space.l))
        }
    }
}


// ======================= 发现 / 排行 =======================

class ExploreVM(val c: AppContainer) : ViewModel() {
    val source = MutableStateFlow<BookSourceEntity?>(null)
    val kinds = MutableStateFlow<List<ExploreKind>>(emptyList())
    val kind = MutableStateFlow<ExploreKind?>(null)
    val books = MutableStateFlow<List<SearchBook>>(emptyList())
    val loading = MutableStateFlow(false)
    val error = MutableStateFlow<String?>(null)
    val end = MutableStateFlow(false)
    private var page = 1
    private var job: Job? = null

    fun pick(e: BookSourceEntity) {
        if (source.value?.url == e.url && kinds.value.isNotEmpty()) return
        source.value = e; kinds.value = emptyList(); kind.value = null; books.value = emptyList(); error.value = null
        viewModelScope.launch {
            val ks = runCatching { runInterruptible(Dispatchers.IO) { c.books.sources.webBook(e).exploreKinds() } }
                .onFailure { error.value = it.message }.getOrDefault(emptyList()).filter { it.url.isNotBlank() }
            kinds.value = ks
            if (ks.isEmpty() && error.value == null) error.value = "这个书源没有发现页（exploreUrl）"
            ks.firstOrNull()?.let { choose(it) }
        }
    }

    fun choose(k: ExploreKind) {
        kind.value = k; page = 1; books.value = emptyList(); end.value = false
        more()
    }

    fun more() {
        val e = source.value ?: return
        val k = kind.value ?: return
        if (loading.value || end.value) return
        loading.value = true; error.value = null
        job = viewModelScope.launch {
            val p = page
            runCatching { runInterruptible(Dispatchers.IO) { c.books.sources.webBook(e).explore(k.url, p) } }
                .onSuccess { list ->
                    val add = list.filter { n -> books.value.none { it.bookUrl == n.bookUrl } }
                    books.value = books.value + add
                    // 不带 {{page}} 的地址或者这一页没有新书：到底了
                    if (add.isEmpty() || !k.url.contains("page")) end.value = true
                    page = p + 1
                }
                .onFailure { error.value = it.message }
            loading.value = false
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun ExploreScreen(onBack: () -> Unit, onDetail: (MergedBook) -> Unit, onSources: () -> Unit) {
    val vm = appViewModel(key = "explore") { ExploreVM(it) }
    val c = container()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val all by c.books.sources.sources.collectAsState(initial = null)
    val cfg by c.books.prefs.state.collectAsState()
    val withExplore = (all ?: emptyList()).filter { it.enabled && it.hasExplore && BookSourceGroups.visible(it, cfg.hiddenGroups) }
    val src by vm.source.collectAsState()
    val kinds by vm.kinds.collectAsState()
    val kind by vm.kind.collectAsState()
    val books by vm.books.collectAsState()
    val loading by vm.loading.collectAsState()
    val error by vm.error.collectAsState()
    val end by vm.end.collectAsState()
    var picker by remember { mutableStateOf(false) }
    LaunchedEffect(withExplore.size) {
        val want = BookNav.exploreSource?.let { u -> withExplore.firstOrNull { it.url == u } } ?: if (src == null) withExplore.firstOrNull() else null
        BookNav.exploreSource = null
        want?.let { vm.pick(it) }
    }
    val asMerged = { b: SearchBook -> MergedBook(BookMerge.key(b), b.name, b.author, listOf(b)) }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(end = Space.page)) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
            Text("发现", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            if (withExplore.isNotEmpty()) Row(
                Modifier.clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh).clickable { picker = true }.padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(src?.name ?: "选择书源", style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.width(120.dp))
                Icon(Icons.Outlined.ExpandMore, null, Modifier.size(18.dp))
            }
        }
        if (all != null && withExplore.isEmpty()) {
            EmptyBox("没有带发现页的书源", actionText = "管理书源", onAction = onSources); return@Column
        }
        if (kinds.isNotEmpty()) FlowRow(Modifier.padding(horizontal = Space.page, vertical = Space.xs), horizontalArrangement = Arrangement.spacedBy(Space.xs), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
            kinds.forEach { k -> Chip(k.title, k == kind) { vm.choose(k) } }
        }
        error?.let { Text(it, color = com.vplayer.app.ui.theme.Bad, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = Space.page, vertical = Space.xs)) }
        val comic = src?.isComic() == true
        val onItem = { b: SearchBook -> BookNav.detail = asMerged(b); onDetail(asMerged(b)) }
        val onLong = { b: SearchBook -> scope.launch {
            runCatching { c.books.repo.addOnline(b) }.fold({ Toast.makeText(ctx, "已加入书架", Toast.LENGTH_SHORT).show() }, { Toast.makeText(ctx, "加入失败：${it.message}", Toast.LENGTH_SHORT).show() })
        }; Unit }
        if (comic) LazyVerticalGrid(GridCells.Adaptive(104.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(Space.page),
            horizontalArrangement = Arrangement.spacedBy(Space.s), verticalArrangement = Arrangement.spacedBy(Space.m)) {
            items(books, key = { it.bookUrl }) { b ->
                Column(Modifier.combinedClickable(onClick = { onItem(b) }, onLongClick = { onLong(b) })) {
                    RemoteCover(b.coverUrl, b.name, modifier = Modifier.fillMaxWidth())
                    Text(b.name, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                }
            }
            item(span = { GridItemSpan(maxLineSpan) }) { LoadMore(loading, end, books.isEmpty()) { vm.more() } }
        } else LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = Space.page)) {
            items(books, key = { it.bookUrl }) { b ->
                Box(Modifier.combinedClickable(onClick = { onItem(b) }, onLongClick = { onLong(b) })) { NovelRow(asMerged(b)) { onItem(b) } }
            }
            if (loading && books.isEmpty()) items(5) { NovelSkeleton() }
            item { LoadMore(loading, end, books.isEmpty()) { vm.more() } }
        }
    }

    if (picker) ModalBottomSheet(onDismissRequest = { picker = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 560.dp).padding(horizontal = Space.page)) {
            listOf(false to "小说", true to "漫画").forEach { (comic, label) ->
                val group = withExplore.filter { it.isComic() == comic }
                if (group.isEmpty()) return@forEach
                item { Text(label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = Space.m, bottom = Space.xs)) }
                group.groupBy { com.vplayer.app.book.source.BookSource.splitGroups(it.groups).firstOrNull() ?: "未分组" }.toSortedMap().forEach { (g, list) ->
                    item { Text(g, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Space.xs)) }
                    items(list, key = { "p" + it.url }) { e ->
                        Text(e.name, style = MaterialTheme.typography.bodyLarge, color = if (e.url == src?.url) Accent else MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth().clickable { picker = false; vm.pick(e) }.padding(vertical = 12.dp))
                    }
                }
            }
            item { Spacer(Modifier.height(Space.l)) }
        }
    }
}

@Composable
private fun LoadMore(loading: Boolean, end: Boolean, empty: Boolean, onMore: () -> Unit) {
    Box(Modifier.fillMaxWidth().padding(vertical = Space.m), contentAlignment = Alignment.Center) {
        when {
            loading -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = Accent)
            end -> Text(if (empty) "这一类没有内容" else "没有更多了", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            else -> { LaunchedEffect(Unit) { onMore() }; TextAction("加载更多") { onMore() } }
        }
    }
}

// ======================= 下载页「书籍」 =======================

@Composable
fun BookDownloadsList() {
    val c = container()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val list by c.books.downloads.collectAsState(initial = emptyList())
    val shelf by c.books.repo.shelf.collectAsState(initial = emptyList())
    if (list.isEmpty()) { EmptyBox("没有缓存的书", icon = Icons.Outlined.Search); return }
    LazyColumn(Modifier.fillMaxSize()) {
        items(list, key = { it.bookId }) { d ->
            val b = shelf.firstOrNull { it.id == d.bookId }
            Row(Modifier.fillMaxWidth().clickable { if (b != null) ReaderActivity.start(ctx, b.id) }.hairlineBottom(MaterialTheme.colorScheme.outline).padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                BookCover(b?.cover ?: "", d.title, Modifier.width(48.dp))
                Column(Modifier.weight(1f).padding(start = Space.s)) {
                    Text(d.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val label = when (d.status) {
                        BookDownloadEntity.STATUS_DONE -> "已缓存 ${d.done} 章"
                        BookDownloadEntity.STATUS_PAUSED -> "已暂停 · ${d.done} / ${d.total} 章"
                        BookDownloadEntity.STATUS_FAILED -> "${d.done} / ${d.total} 章 · ${d.error}"
                        BookDownloadEntity.STATUS_RUNNING -> "缓存中 ${d.done} / ${d.total} 章"
                        else -> "等待中 · ${d.done} / ${d.total} 章"
                    } + " · 第 ${d.start + 1}–${d.end + 1} 章"
                    Text(label, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = if (d.status == BookDownloadEntity.STATUS_FAILED) com.vplayer.app.ui.theme.Bad else MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
                    if (d.status != BookDownloadEntity.STATUS_DONE) LinearProgressIndicator(
                        progress = { d.done.toFloat() / d.total.coerceAtLeast(1) }, color = if (d.status == BookDownloadEntity.STATUS_RUNNING) Accent else MaterialTheme.colorScheme.onSurfaceVariant,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth().padding(top = 6.dp).height(3.dp).clip(CircleShape))
                }
                when (d.status) {
                    BookDownloadEntity.STATUS_RUNNING, BookDownloadEntity.STATUS_QUEUED -> IconButton(onClick = { scope.launch { c.books.pauseDownload(d.bookId) } }) { Icon(Icons.Outlined.Pause, "暂停") }
                    BookDownloadEntity.STATUS_PAUSED, BookDownloadEntity.STATUS_FAILED -> IconButton(onClick = { scope.launch { c.books.resumeDownload(d.bookId) } }) { Icon(Icons.Outlined.PlayArrow, "继续") }
                    else -> {}
                }
                IconButton(onClick = { scope.launch { c.books.deleteDownload(d.bookId) } }) { Icon(Icons.Outlined.Delete, "删除任务", Modifier.size(20.dp)) }
            }
        }
    }
}
