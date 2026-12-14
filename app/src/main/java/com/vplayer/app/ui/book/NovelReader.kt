package com.vplayer.app.ui.book

import android.graphics.Bitmap
import android.graphics.Typeface
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.AbsoluteSizeSpan
import android.text.style.BackgroundColorSpan
import android.text.style.LeadingMarginSpan
import android.text.style.StyleSpan
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.outlined.Bookmark
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.vplayer.app.book.repo.ImageRef
import com.vplayer.app.book.repo.ReaderConfig
import com.vplayer.app.book.rule.HtmlText
import com.vplayer.app.ui.components.Segmented
import com.vplayer.app.ui.components.container
import com.vplayer.app.ui.theme.Palette
import com.vplayer.app.ui.theme.Space
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext

// ======================= 分页 =======================

/** 一页：文字页（某段文字排版的第 a..b 行）或图片页 */
sealed interface RPage {
    val pos: Int
    data class T(val seg: Int, val first: Int, val last: Int, override val pos: Int) : RPage
    data class I(val src: String, override val pos: Int) : RPage
}

class RSeg(val layout: StaticLayout, val plainStart: Int, val offset: Int)

class ChapterPages(val segs: List<RSeg>, val pages: List<RPage>) {
    fun pageOf(pos: Int): Int {
        if (pos == Int.MAX_VALUE) return (pages.size - 1).coerceAtLeast(0)
        var best = 0
        for ((i, p) in pages.withIndex()) if (p.pos <= pos) best = i else break
        return best
    }
}

object Paginator {
    /**
     * 文字按段落排版（首行缩进 2 字），标题放在第一页最上面；图片单独成页。
     * 位置（pos）= 正文段落用 \n 连起来后的字符偏移（不含标题），和书内搜索 / 全文搜索的偏移一致。
     */
    fun paginate(title: String, lines: List<String>, query: String, w: Int, h: Int, paint: TextPaint, spacing: Float, hl: Int): ChapterPages {
        val segs = ArrayList<RSeg>()
        val pages = ArrayList<RPage>()
        var plain = 0
        var buf = ArrayList<String>()
        var first = true
        fun flush() {
            if (buf.isEmpty() && !first) return
            val sb = SpannableStringBuilder()
            var offset = 0
            if (first) {
                sb.append(title).append("\n")
                sb.setSpan(StyleSpan(Typeface.BOLD), 0, title.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(AbsoluteSizeSpan((paint.textSize * 1.3f).toInt()), 0, title.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                offset = title.length + 1
                first = false
            }
            val indent = (paint.measureText("中") * 2).toInt()
            val segStart = plain
            buf.forEachIndexed { i, l ->
                val s = sb.length
                sb.append(l)
                sb.setSpan(LeadingMarginSpan.Standard(indent, 0), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                if (i < buf.size - 1) sb.append("\n")
            }
            if (query.isNotBlank()) {
                val body = sb.toString()
                var k = body.indexOf(query, offset, ignoreCase = true)
                while (k >= 0) { sb.setSpan(BackgroundColorSpan(hl), k, k + query.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); k = body.indexOf(query, k + query.length, ignoreCase = true) }
            }
            val layout = StaticLayout.Builder.obtain(sb, 0, sb.length, paint, w).setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(0f, spacing).setIncludePad(false).build()
            val segIdx = segs.size
            segs += RSeg(layout, segStart, offset)
            var line = 0
            while (line < layout.lineCount) {
                val top = layout.getLineTop(line)
                var last = line
                while (last + 1 < layout.lineCount && layout.getLineBottom(last + 1) - top <= h) last++
                val startChar = layout.getLineStart(line)
                pages += RPage.T(segIdx, line, last, segStart + (startChar - offset).coerceAtLeast(0))
                line = last + 1
            }
            plain += buf.sumOf { it.length + 1 }
            buf = ArrayList()
        }
        for (l in lines) {
            val img = HtmlText.imageOf(l)
            if (img != null) { flush(); pages += RPage.I(img, plain) } else buf += l
        }
        flush()
        if (pages.isEmpty()) pages += RPage.T(0, 0, 0, 0)
        return ChapterPages(segs, pages)
    }
}

// ======================= 小说阅读页 =======================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NovelReader(vm: ReaderViewModel, onBack: () -> Unit, onImmersive: (Boolean) -> Unit) {
    val cfg by vm.prefs.state.collectAsState()
    val st by vm.state.collectAsState()
    val book by vm.book.collectAsState()
    val colors = readerColors(cfg.theme)
    var menu by remember { mutableStateOf(false) }
    var sheet by remember { mutableStateOf(0) } // 0 无 · 1 目录 · 2 设置 · 3 搜索
    val query by vm.query.collectAsState()
    val hits by vm.hits.collectAsState()
    val hitIndex by vm.hitIndex.collectAsState()
    var curPos by remember { mutableIntStateOf(0) }
    var curExcerpt by remember { mutableStateOf("") }
    LaunchedEffect(menu, sheet) { onImmersive(!menu && sheet == 0) }

    Box(Modifier.fillMaxSize().background(colors.bg)) {
        when (val s = st) {
            is ChapterState.Loading -> CircularProgressIndicator(Modifier.align(Alignment.Center).size(28.dp), color = colors.accent, strokeWidth = 2.dp)
            is ChapterState.Error -> Column(Modifier.align(Alignment.Center).padding(Space.l), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(s.title, color = colors.text, style = MaterialTheme.typography.titleMedium)
                Text("加载失败：${s.msg}", color = colors.dim, modifier = Modifier.padding(top = Space.xs))
                Row(Modifier.padding(top = Space.m)) {
                    TextButton(onClick = { vm.open(s.idx, 0) }) { Text("重试", color = colors.accent) }
                    TextButton(onClick = { vm.next() }) { Text("下一章", color = colors.accent) }
                    TextButton(onClick = { menu = true }) { Text("菜单", color = colors.accent) }
                }
            }
            is ChapterState.Text -> {
                val onCenter = { menu = !menu }
                if (cfg.pageMode) PagedText(vm, s, cfg, colors, query, menu, onCenter) { pos, ex -> curPos = pos; curExcerpt = ex }
                else ScrollText(vm, s, cfg, colors, query, onCenter) { pos, ex -> curPos = pos; curExcerpt = ex }
            }
            is ChapterState.Images -> {}
        }

        // 书内搜索的上一个 / 下一个
        if (hits.isNotEmpty() && sheet == 0) Row(
            Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = if (menu) 132.dp else 16.dp)
                .clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("「$query」${hitIndex + 1} / ${hits.size}", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(start = 8.dp))
            IconButton(onClick = { vm.jumpHit(hitIndex - 1) }) { Icon(Icons.Outlined.KeyboardArrowUp, "上一个") }
            IconButton(onClick = { vm.jumpHit(hitIndex + 1) }) { Icon(Icons.Outlined.KeyboardArrowDown, "下一个") }
            IconButton(onClick = { vm.hits.value = emptyList(); vm.query.value = "" }) { Icon(Icons.Outlined.Close, "关闭") }
        }

        AnimatedVisibility(menu, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.TopCenter)) {
            val marks by vm.bookmarks.collectAsState()
            val idx = vm.current()
            val marked = marks.any { it.chapter == idx && kotlin.math.abs(it.pos - curPos) < 200 }
            Row(
                Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).statusBarsPadding().padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
                Column(Modifier.weight(1f)) {
                    Text(book?.title ?: "", style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(listOfNotNull((st as? ChapterState.Text)?.title, book?.sourceName?.takeIf { it.isNotBlank() }).joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                IconButton(onClick = { sheet = 3 }) { Icon(Icons.Outlined.Search, "书内搜索") }
                IconButton(onClick = { vm.toggleBookmark(idx, curPos, curExcerpt) }) {
                    Icon(if (marked) Icons.Outlined.Bookmark else Icons.Outlined.BookmarkBorder, "书签", tint = if (marked) Palette.Amber else MaterialTheme.colorScheme.onSurface)
                }
            }
        }
        AnimatedVisibility(menu, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.BottomCenter)) {
            val chs by vm.chapters.collectAsState()
            Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).navigationBarsPadding().padding(horizontal = Space.m, vertical = Space.xs)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { vm.prev(false) }) { Text("上一章") }
                    var slide by remember(vm.current(), chs.size) { mutableStateOf(vm.current().toFloat()) }
                    Slider(
                        value = slide, onValueChange = { slide = it }, onValueChangeFinished = { vm.open(slide.toInt(), 0) },
                        valueRange = 0f..(chs.size - 1).coerceAtLeast(1).toFloat(), modifier = Modifier.weight(1f),
                        colors = SliderDefaults.colors(thumbColor = Palette.Amber, activeTrackColor = Palette.Amber),
                    )
                    TextButton(onClick = { vm.next() }) { Text("下一章") }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround) {
                    MenuAction(Icons.AutoMirrored.Outlined.List, "目录") { sheet = 1 }
                    MenuAction(Icons.Outlined.TextFields, "设置") { sheet = 2 }
                    MenuAction(Icons.Outlined.Search, "搜索") { sheet = 3 }
                }
            }
        }
    }

    if (sheet != 0) ModalBottomSheet(
        onDismissRequest = { sheet = 0 }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = sheet != 2),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        when (sheet) {
            1 -> TocSheet(vm) { sheet = 0; menu = false }
            2 -> ReaderSettingsSheet(cfg) { f -> vm.prefs.update(f) }
            3 -> SearchSheet(vm) { sheet = 0; menu = false }
        }
    }
}

@Composable
private fun MenuAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    Column(Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, label, Modifier.size(22.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 2.dp))
    }
}

@Composable
private fun PagedText(
    vm: ReaderViewModel, s: ChapterState.Text, cfg: ReaderConfig, colors: ReaderColors, query: String, menu: Boolean,
    onCenter: () -> Unit, onPos: (Int, String) -> Unit,
) {
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val marginPx = with(density) { cfg.marginDp.dp.roundToPx() }
        val topPx = with(density) { 40.dp.roundToPx() }
        val bottomPx = with(density) { 36.dp.roundToPx() }
        val wPx = constraints.maxWidth - marginPx * 2
        val hPx = constraints.maxHeight - topPx - bottomPx
        val fontPx = with(density) { cfg.fontSp.sp.toPx() }
        val textColor = colors.text.toArgb()
        val hl = colors.accent.copy(alpha = 0.35f).toArgb()
        // 一章最多约 192KB（导入时切过），在主线程排版几十毫秒；放后台线程的话翻章时会闪一下空白
        val cp = remember(s, wPx, hPx, fontPx, cfg.lineSpacing, textColor, query) {
            val paint = TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { textSize = fontPx; color = textColor }
            Paginator.paginate(s.title, s.lines, query, wPx.coerceAtLeast(100), hPx.coerceAtLeast(100), paint, cfg.lineSpacing, hl)
        }
        // 重新排版（改字号 / 行距 / 屏幕尺寸、系统栏显示隐藏）时按「读到的字」找回页码，不回到章首
        var anchor by remember(s) { mutableIntStateOf(s.startPos) }
        var page by remember(cp) { mutableIntStateOf(cp.pageOf(anchor).coerceIn(0, cp.pages.size - 1)) }
        val turn = rememberUpdatedState { d: Int ->
            if (d > 0) { if (page < cp.pages.size - 1) page++ else vm.next() }
            else { if (page > 0) page-- else vm.prev(true) }
        }
        LaunchedEffect(cp) { vm.turns.collect { if (!menu) turn.value(it) } }
        LaunchedEffect(cp, page) {
            val p = cp.pages[page]
            anchor = p.pos
            val ex = (p as? RPage.T)?.let { t -> cp.segs[t.seg].layout.let { l -> l.text.subSequence(l.getLineStart(t.first), l.getLineEnd(minOf(t.last, t.first + 1))).toString() } } ?: ""
            onPos(p.pos, ex)
            vm.saveProgress(s.idx, p.pos, (page + 1f) / cp.pages.size)
        }
        Box(
            Modifier.fillMaxSize()
                .pointerInput(cp) {
                    detectTapGestures { o ->
                        val w = size.width
                        when {
                            o.x < w / 3f -> turn.value(-1)
                            o.x > w * 2f / 3f -> turn.value(1)
                            else -> onCenter()
                        }
                    }
                }
                .pointerInput(cp) {
                    var acc = 0f
                    detectHorizontalDragGestures(onDragStart = { acc = 0f }, onDragEnd = { if (acc < -60) turn.value(1) else if (acc > 60) turn.value(-1) }) { _, dx -> acc += dx }
                },
        ) {
            // 页眉：章节名；页脚：页码 / 章节进度
            Text(s.title, color = colors.dim, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.statusBarsPadding().padding(horizontal = cfg.marginDp.dp).padding(top = 12.dp))
            when (val p = cp.pages[page]) {
                is RPage.T -> {
                    val seg = cp.segs.getOrNull(p.seg)
                    if (seg != null) Canvas(Modifier.padding(start = cfg.marginDp.dp, top = with(density) { topPx.toDp() }).statusBarsPadding().fillMaxSize()) {
                        val l = seg.layout
                        val top = l.getLineTop(p.first).toFloat()
                        val bottom = l.getLineBottom(p.last).toFloat()
                        drawIntoCanvas { c ->
                            val nc = c.nativeCanvas
                            nc.save()
                            nc.clipRect(0f, 0f, l.width.toFloat(), bottom - top)
                            nc.translate(0f, -top)
                            l.draw(nc)
                            nc.restore()
                        }
                    }
                }
                is RPage.I -> ReaderImage(vm.book.value?.id ?: "", ImageRef(p.src), Modifier.fillMaxSize().padding(horizontal = cfg.marginDp.dp, vertical = 48.dp), fit = true)
            }
            Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(horizontal = cfg.marginDp.dp, vertical = 10.dp)) {
                Text("${page + 1} / ${cp.pages.size}", color = colors.dim, fontSize = 12.sp, modifier = Modifier.weight(1f))
                Text("第 ${s.idx + 1} / ${vm.chapters.value.size} 章", color = colors.dim, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun ScrollText(vm: ReaderViewModel, s: ChapterState.Text, cfg: ReaderConfig, colors: ReaderColors, query: String, onCenter: () -> Unit, onPos: (Int, String) -> Unit) {
    // 每段在章内的起始位置
    val starts = remember(s) { var acc = 0; s.lines.map { l -> val st = acc; if (HtmlText.imageOf(l) == null) acc += l.length + 1; st } }
    val startItem = remember(s) {
        if (s.startPos == Int.MAX_VALUE) s.lines.size else starts.indexOfLast { it <= s.startPos }.coerceAtLeast(0) + 1
    }
    val list = rememberLazyListState(initialFirstVisibleItemIndex = startItem.coerceAtLeast(0))
    LaunchedEffect(s) {
        snapshotFlow { list.firstVisibleItemIndex }.distinctUntilChanged().collect { i ->
            val li = (i - 1).coerceIn(0, (s.lines.size - 1).coerceAtLeast(0))
            val pos = starts.getOrElse(li) { 0 }
            onPos(pos, s.lines.getOrElse(li) { "" })
            vm.saveProgress(s.idx, pos, if (s.lines.isEmpty()) 0f else (li + 1f) / s.lines.size)
        }
    }
    LaunchedEffect(s) { vm.turns.collect { d -> list.animateScrollBy(d * 600f) } }
    val hl = colors.accent.copy(alpha = 0.35f)
    LazyColumn(
        state = list,
        modifier = Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { onCenter() } },
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = cfg.marginDp.dp, vertical = 48.dp),
    ) {
        item {
            Column {
                if (s.idx > 0) TextButton(onClick = { vm.prev(true) }) { Text("上一章", color = colors.accent) }
                Text(s.title, color = colors.text, fontSize = (cfg.fontSp * 1.3f).sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(vertical = 12.dp))
            }
        }
        itemsIndexed(s.lines) { _, l ->
            val img = HtmlText.imageOf(l)
            if (img != null) ReaderImage(vm.book.value?.id ?: "", ImageRef(img), Modifier.fillMaxWidth().padding(vertical = 8.dp), fit = false)
            else Text(
                highlight(l, query, hl), color = colors.text, fontSize = cfg.fontSp.sp, lineHeight = (cfg.fontSp * cfg.lineSpacing).sp,
                style = MaterialTheme.typography.bodyLarge.copy(textIndent = TextIndent(firstLine = 2.em)),
                modifier = Modifier.padding(bottom = (cfg.fontSp * 0.5f).dp),
            )
        }
        item {
            Row(Modifier.fillMaxWidth().padding(vertical = 24.dp), horizontalArrangement = Arrangement.Center) {
                if (s.idx < vm.chapters.value.size - 1) TextButton(onClick = { vm.next() }) { Text("下一章", color = colors.accent) }
                else Text("已经是最后一章", color = colors.dim)
            }
        }
    }
}


fun highlight(text: String, q: String, bg: Color): AnnotatedString = buildAnnotatedString {
    if (q.isBlank()) { append(text); return@buildAnnotatedString }
    var i = 0
    while (true) {
        val k = text.indexOf(q, i, ignoreCase = true)
        if (k < 0) { append(text.substring(i)); break }
        append(text.substring(i, k))
        withStyle(SpanStyle(background = bg)) { append(text.substring(k, k + q.length)) }
        i = k + q.length
    }
}

/** 插图 / 漫画页：解压或下载到缓存后按宽度降采样解码 */
@Composable
fun ReaderImage(bookId: String, ref: ImageRef, modifier: Modifier, fit: Boolean, widthPx: Int = 0) {
    val c = container()
    val w = if (widthPx > 0) widthPx else with(LocalDensity.current) { 400.dp.roundToPx() }
    val bmp by produceState<Bitmap?>(BitmapCache.get(ref.src + "@" + w), ref.src, w) {
        if (value != null) return@produceState
        val f = runCatching { c.books.repo.imageFile(bookId, ref) }.getOrNull() ?: return@produceState
        value = BitmapCache.load(f, w)?.also { BitmapCache.put(ref.src + "@" + w, it) }
    }
    val b = bmp
    if (b == null) Box(modifier.then(if (fit) Modifier else Modifier.aspectRatio(0.7f)).background(Color(0x14FFFFFF)), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = Palette.Amber)
    } else Image(
        b.asImageBitmap(), null,
        modifier.then(if (fit) Modifier else Modifier.aspectRatio(b.width.toFloat() / b.height.coerceAtLeast(1))),
        contentScale = if (fit) ContentScale.Fit else ContentScale.FillWidth,
    )
}

// ======================= 目录 / 书签 / 设置 / 搜索 =======================

@Composable
fun TocSheet(vm: ReaderViewModel, onDone: () -> Unit) {
    val chs by vm.chapters.collectAsState()
    val marks by vm.bookmarks.collectAsState()
    val book by vm.book.collectAsState()
    var tab by remember { mutableIntStateOf(0) }
    val cur = vm.current()
    Column(Modifier.fillMaxWidth().heightIn(max = 560.dp).padding(horizontal = Space.page)) {
        Segmented(listOf(0, 1), tab, { if (it == 0) "目录 ${chs.size}" else "书签 ${marks.size}" }, { tab = it }, modifier = Modifier.padding(bottom = Space.s))
        if (tab == 0) {
            val list = rememberLazyListState(initialFirstVisibleItemIndex = (cur - 3).coerceAtLeast(0))
            LazyColumn(state = list) {
                itemsIndexed(chs, key = { _, c -> c.idx }) { _, c ->
                    val on = c.idx == cur
                    Row(Modifier.fillMaxWidth().clickable { vm.open(c.idx, 0); onDone() }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(c.title, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = if (on) Palette.Amber else if (c.isVolume) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                            fontWeight = if (on || c.isVolume) FontWeight.SemiBold else FontWeight.Normal, style = MaterialTheme.typography.bodyMedium)
                        if (book?.isOnline == true && vm.isCached(c.idx)) Box(Modifier.size(6.dp).clip(CircleShape).background(MaterialTheme.colorScheme.onSurfaceVariant))
                    }
                }
            }
        } else {
            if (marks.isEmpty()) Text("还没有书签：阅读时点顶部的书签图标添加", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = Space.l))
            LazyColumn {
                itemsIndexed(marks, key = { _, m -> m.id }) { _, m ->
                    Row(Modifier.fillMaxWidth().clickable { vm.open(m.chapter, m.pos); onDone() }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(m.chapterTitle, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(m.excerpt, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        IconButton(onClick = { vm.deleteBookmark(m.id) }) { Icon(Icons.Outlined.Close, "删除书签") }
                    }
                }
            }
        }
        Spacer(Modifier.height(Space.l))
    }
}

/** 阅读设置（字号、行距、边距、主题、亮度、常亮、翻页方式、音量键） */
@Composable
fun ReaderSettingsSheet(cfg: ReaderConfig, update: ((ReaderConfig) -> ReaderConfig) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = Space.page).padding(bottom = Space.l), verticalArrangement = Arrangement.spacedBy(Space.s)) {
        SettingLine("字号") {
            TextButton(onClick = { update { it.copy(fontSp = it.fontSp - 1) } }) { Text("A-") }
            Text("${cfg.fontSp}", modifier = Modifier.width(36.dp), style = MaterialTheme.typography.bodyLarge)
            TextButton(onClick = { update { it.copy(fontSp = it.fontSp + 1) } }) { Text("A+") }
        }
        SettingLine("行距") { Segmented(listOf(1.4f, 1.7f, 2.0f), listOf(1.4f, 1.7f, 2.0f).minByOrNull { kotlin.math.abs(it - cfg.lineSpacing) }, { "%.1f".format(it) }, { v -> update { it.copy(lineSpacing = v) } }, modifier = Modifier.weight(1f)) }
        SettingLine("边距") { Segmented(listOf(14, 22, 32), listOf(14, 22, 32).minByOrNull { kotlin.math.abs(it - cfg.marginDp) }, { when (it) { 14 -> "窄"; 22 -> "中"; else -> "宽" } }, { v -> update { it.copy(marginDp = v) } }, modifier = Modifier.weight(1f)) }
        SettingLine("主题") {
            listOf(0 to "深色", 1 to "羊皮纸", 2 to "浅色").forEach { (t, n) ->
                val rc = readerColors(t)
                Box(
                    Modifier.padding(end = 10.dp).size(width = 64.dp, height = 36.dp).clip(RoundedCornerShape(10.dp)).background(rc.bg)
                        .then(if (cfg.theme == t) Modifier.background(Color.Transparent) else Modifier)
                        .clickable { update { it.copy(theme = t) } },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(n, color = rc.text, fontSize = 12.sp, fontWeight = if (cfg.theme == t) FontWeight.Bold else FontWeight.Normal)
                    if (cfg.theme == t) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 3.dp).size(width = 18.dp, height = 2.dp).background(Palette.Amber))
                }
            }
        }
        SettingLine("亮度") {
            Slider(
                value = if (cfg.brightness < 0) 0.5f else cfg.brightness, onValueChange = { v -> update { it.copy(brightness = v.coerceIn(0.05f, 1f)) } },
                enabled = cfg.brightness >= 0, modifier = Modifier.weight(1f),
                colors = SliderDefaults.colors(thumbColor = Palette.Amber, activeTrackColor = Palette.Amber),
            )
            Text("跟随系统", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(start = 8.dp))
            AmberSwitch(cfg.brightness < 0) { on -> update { it.copy(brightness = if (on) -1f else 0.5f) } }
        }
        SettingLine("翻页") { Segmented(listOf(true, false), cfg.pageMode, { if (it) "左右翻页" else "上下滚动" }, { v -> update { it.copy(pageMode = v) } }, modifier = Modifier.weight(1f)) }
        SettingLine("屏幕常亮") { Spacer(Modifier.weight(1f)); AmberSwitch(cfg.keepScreenOn) { v -> update { it.copy(keepScreenOn = v) } } }
        SettingLine("音量键翻页") { Spacer(Modifier.weight(1f)); AmberSwitch(cfg.volumeKeys) { v -> update { it.copy(volumeKeys = v) } } }
    }
}

@Composable
private fun SettingLine(label: String, content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(80.dp), maxLines = 1)
        content()
    }
}

@Composable
fun AmberSwitch(checked: Boolean, onChange: (Boolean) -> Unit) = Switch(
    checked, onChange,
    colors = SwitchDefaults.colors(checkedTrackColor = Palette.Amber, checkedThumbColor = Palette.AmberInk,
        uncheckedTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest, uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
        uncheckedBorderColor = Color.Transparent),
)

@Composable
private fun SearchSheet(vm: ReaderViewModel, onDone: () -> Unit) {
    val hits by vm.hits.collectAsState()
    val searching by vm.searching.collectAsState()
    val q0 by vm.query.collectAsState()
    var q by remember { mutableStateOf(q0) }
    val book by vm.book.collectAsState()
    Column(Modifier.fillMaxWidth().heightIn(max = 560.dp).padding(horizontal = Space.page)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.material3.OutlinedTextField(q, { q = it }, singleLine = true, placeholder = { Text("书内搜索") }, modifier = Modifier.weight(1f),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { vm.search(q) }))
            TextButton(onClick = { vm.search(q) }) { Text("搜索") }
        }
        if (book?.isOnline == true) Text("在线书只搜索已缓存的章节", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
        if (searching) CircularProgressIndicator(Modifier.padding(Space.m).size(22.dp), strokeWidth = 2.dp, color = Palette.Amber)
        else if (hits.isEmpty() && q0.isNotBlank()) Text("没有找到", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = Space.m))
        else if (hits.isNotEmpty()) Text("${hits.size} 处", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Space.s))
        LazyColumn {
            itemsIndexed(hits) { i, h ->
                Column(Modifier.fillMaxWidth().clickable { vm.jumpHit(i); onDone() }.padding(vertical = 10.dp)) {
                    Text(h.title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    Text(highlight(h.snippet, q0, Palette.Amber.copy(alpha = 0.35f)), style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Spacer(Modifier.height(Space.l))
    }
}
