package com.vplayer.app.ui.shuzhai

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
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.outlined.Bookmark
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.vplayer.app.ui.components.Segmented
import com.vplayer.app.ui.theme.Palette
import com.vplayer.app.ui.theme.Space
import kotlinx.coroutines.flow.distinctUntilChanged

// ======================= 分页 =======================

/** 一页：第 seg 段排版的第 first..last 行；pos = 这一页第一个字在章内正文（段落用 \n 连起来）里的偏移 */
data class SzPage(val seg: Int, val first: Int, val last: Int, val pos: Int)

class SzPages(val layouts: List<StaticLayout>, val offsets: List<Int>, val pages: List<SzPage>, val plainLen: Int) {
    fun pageOfPos(pos: Int): Int {
        var best = 0
        for ((i, p) in pages.withIndex()) if (p.pos <= pos) best = i else break
        return best
    }
}

/** 段落之间多留一点空：只加在段落的最后一行 */
class ParaGap(private val gap: Int) : android.text.style.LineHeightSpan {
    override fun chooseHeight(text: CharSequence, start: Int, end: Int, spanstartv: Int, lineHeight: Int, fm: android.graphics.Paint.FontMetricsInt) {
        val se = (text as? Spanned)?.getSpanEnd(this) ?: return
        if (end >= se) { fm.descent += gap; fm.bottom += gap }
    }
}

object SzPaginator {
    fun typeface(font: Int): Typeface = when (font) { 1 -> Typeface.SERIF; 2 -> Typeface.SANS_SERIF; 3 -> Typeface.MONOSPACE; else -> Typeface.DEFAULT }

    /** 标题放第一页最上面，正文首行缩进 2 字；一章切成几段排版（每段约 8000 字，避免超长 StaticLayout） */
    fun paginate(title: String, lines: List<String>, query: String, w: Int, h: Int, paint: TextPaint, spacing: Float, paraGapPx: Int, hl: Int): SzPages {
        val layouts = ArrayList<StaticLayout>(); val offsets = ArrayList<Int>(); val pages = ArrayList<SzPage>()
        val indent = (paint.measureText("中") * 2).toInt()
        var plain = 0
        val chunks = ArrayList<List<String>>()
        var cur = ArrayList<String>(); var len = 0
        for (l in lines) { cur += l; len += l.length; if (len > 8000) { chunks += cur; cur = ArrayList(); len = 0 } }
        if (cur.isNotEmpty() || chunks.isEmpty()) chunks += cur
        chunks.forEachIndexed { ci, chunk ->
            val sb = SpannableStringBuilder()
            var titleLen = 0
            if (ci == 0) {
                sb.append(title).append("\n\n")
                sb.setSpan(StyleSpan(Typeface.BOLD), 0, title.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(AbsoluteSizeSpan((paint.textSize * 1.35f).toInt()), 0, title.length + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                titleLen = title.length + 2
            }
            chunk.forEachIndexed { i, l ->
                val s = sb.length
                sb.append(l)
                sb.setSpan(LeadingMarginSpan.Standard(indent, 0), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                if (paraGapPx > 0) sb.setSpan(ParaGap(paraGapPx), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                if (i < chunk.size - 1) sb.append("\n")
            }
            if (query.isNotBlank()) {
                val body = sb.toString()
                var k = body.indexOf(query, titleLen, ignoreCase = true)
                while (k >= 0) { sb.setSpan(BackgroundColorSpan(hl), k, k + query.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); k = body.indexOf(query, k + query.length, ignoreCase = true) }
            }
            val layout = StaticLayout.Builder.obtain(sb, 0, sb.length, paint, w).setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(0f, spacing).setIncludePad(false).build()
            val segIdx = layouts.size
            layouts += layout; offsets += titleLen
            var line = 0
            while (line < layout.lineCount) {
                val top = layout.getLineTop(line)
                var last = line
                while (last + 1 < layout.lineCount && layout.getLineBottom(last + 1) - top <= h) last++
                val startChar = layout.getLineStart(line)
                pages += SzPage(segIdx, line, last, plain + (startChar - titleLen).coerceAtLeast(0))
                line = last + 1
            }
            plain += chunk.sumOf { it.length + 1 }
        }
        if (pages.isEmpty()) pages += SzPage(0, 0, 0, 0)
        return SzPages(layouts, offsets, pages, plain.coerceAtLeast(1))
    }
}

// ======================= 小说阅读页 =======================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SzNovelReader(vm: SzReaderViewModel, onBack: () -> Unit, onImmersive: (Boolean) -> Unit) {
    val cfg by vm.prefs.state.collectAsState()
    val st by vm.state.collectAsState()
    val book by vm.book.collectAsState()
    val colors = readerColors(cfg.theme)
    var menu by remember { mutableStateOf(false) }
    var sheet by remember { mutableIntStateOf(0) } // 0 无 · 1 目录 · 2 设置 · 3 搜索
    val query by vm.query.collectAsState()
    var curPct by remember { mutableFloatStateOf(0f) }
    var curExcerpt by remember { mutableStateOf("") }
    LaunchedEffect(menu, sheet) { onImmersive(!menu && sheet == 0) }

    Box(Modifier.fillMaxSize().background(colors.bg)) {
        when (val s = st) {
            is SzChapterState.Loading -> CircularProgressIndicator(Modifier.align(Alignment.Center).size(28.dp), color = colors.accent, strokeWidth = 2.dp)
            is SzChapterState.Text -> {
                val onCenter = { menu = !menu }
                val onPos: (Float, String) -> Unit = { p, ex -> curPct = p; curExcerpt = ex }
                if (cfg.pageMode == 2) ScrollText(vm, s, cfg, colors, query, onCenter, onPos)
                else PagedText(vm, s, cfg, colors, query, menu, onCenter, onPos)
            }
            is SzChapterState.Images -> {}
        }

        AnimatedVisibility(menu, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.TopCenter)) {
            val marks by vm.marks.collectAsState()
            val idx = vm.current()
            val marked = marks.any { it.ch == idx && kotlin.math.abs(it.pct - curPct) < 0.02f }
            Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).statusBarsPadding().padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
                Column(Modifier.weight(1f)) {
                    Text(book?.title ?: "", style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(listOfNotNull((st as? SzChapterState.Text)?.title, book?.source?.siteName).joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                IconButton(onClick = { sheet = 3 }) { Icon(Icons.Outlined.Search, "全书搜索") }
                IconButton(onClick = { vm.toggleMark(idx, curPct, curExcerpt) }) {
                    Icon(if (marked) Icons.Outlined.Bookmark else Icons.Outlined.BookmarkBorder, "书签", tint = if (marked) Palette.Amber else MaterialTheme.colorScheme.onSurface)
                }
            }
        }
        AnimatedVisibility(menu, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.BottomCenter)) {
            val chs by vm.chapters.collectAsState()
            Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).navigationBarsPadding().padding(horizontal = Space.m, vertical = Space.xs)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { vm.prev(false) }) { Text("上一章") }
                    var slide by remember(vm.current(), chs.size) { mutableFloatStateOf(vm.current().toFloat()) }
                    Slider(slide, { slide = it }, onValueChangeFinished = { vm.open(slide.toInt()) }, valueRange = 0f..(chs.size - 1).coerceAtLeast(1).toFloat(),
                        modifier = Modifier.weight(1f), colors = SliderDefaults.colors(thumbColor = Palette.Amber, activeTrackColor = Palette.Amber))
                    TextButton(onClick = { vm.next() }) { Text("下一章") }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround) {
                    MenuAction(Icons.AutoMirrored.Outlined.List, "目录") { sheet = 1 }
                    MenuAction(Icons.Outlined.TextFields, "设置") { sheet = 2 }
                    MenuAction(Icons.Outlined.DarkMode, if (cfg.theme == 0) "日间" else "夜间") { vm.prefs.update { it.copy(theme = if (it.theme == 0) 1 else 0) } }
                    MenuAction(Icons.Outlined.Search, "搜索") { sheet = 3 }
                }
            }
        }
    }

    if (sheet != 0) ModalBottomSheet(onDismissRequest = { sheet = 0 }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = sheet != 2),
        containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        when (sheet) {
            1 -> TocSheet(vm) { sheet = 0; menu = false }
            2 -> ReaderSettingsSheet(cfg, comic = false) { f -> vm.prefs.update(f) }
            3 -> SearchSheet(vm) { sheet = 0; menu = false }
        }
    }
}

@Composable
fun MenuAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    Column(Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, label, Modifier.size(22.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 2.dp))
    }
}

/** 页脚文字：页码 / 本章剩余 / 全书剩余 / 百分比（按自己的阅读速度估算） */
private fun footerText(vm: SzReaderViewModel, mode: Int, idx: Int, page: Int, pages: Int, pct: Float, chapterChars: Int): String {
    val total = vm.chapters.value.size.coerceAtLeast(1)
    return when (mode) {
        1 -> "本章还剩 " + minutesText(((1 - pct) * chapterChars / vm.speed * 60).toLong())
        2 -> "全书还剩 " + minutesText((((1 - pct) * chapterChars + vm.charsAfter(idx)) / vm.speed * 60).toLong())
        3 -> "%.1f%%".format((idx + pct) / total * 100)
        else -> "${page + 1} / $pages"
    }
}

@Composable
private fun PagedText(vm: SzReaderViewModel, s: SzChapterState.Text, cfg: SzReaderConfig, colors: ReaderColors, query: String, menu: Boolean,
                      onCenter: () -> Unit, onPos: (Float, String) -> Unit) {
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = cfg.twoColumn && maxWidth >= 600.dp
        val marginPx = with(density) { cfg.marginDp.dp.roundToPx() }
        val gapPx = with(density) { 36.dp.roundToPx() }
        val topPx = with(density) { 44.dp.roundToPx() }
        val bottomPx = with(density) { 40.dp.roundToPx() }
        val fullW = constraints.maxWidth - marginPx * 2
        val wPx = if (wide) (fullW - gapPx) / 2 else fullW
        val hPx = constraints.maxHeight - topPx - bottomPx
        val fontPx = with(density) { cfg.fontSp.sp.toPx() }
        val textColor = colors.text.toArgb()
        val hl = colors.accent.copy(alpha = 0.35f).toArgb()
        val paraPx = with(density) { (cfg.fontSp * cfg.paraSpacing).dp.roundToPx() }
        val cp = remember(s, wPx, hPx, fontPx, cfg.lineSpacing, cfg.paraSpacing, cfg.font, textColor, query) {
            val paint = TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { textSize = fontPx; color = textColor; typeface = SzPaginator.typeface(cfg.font) }
            SzPaginator.paginate(s.title, s.lines, query, wPx.coerceAtLeast(100), hPx.coerceAtLeast(100), paint, cfg.lineSpacing, paraPx, hl)
        }
        val step = if (wide) 2 else 1
        // 重新排版时按「读到的字」找回页码，不回到章首
        var anchor by remember(s) { mutableIntStateOf(-1) }
        var page by remember(cp) {
            val p0 = when {
                anchor >= 0 -> cp.pageOfPos(anchor)
                s.fromEnd -> cp.pages.size - 1
                else -> cp.pageOfPos((s.startPct * cp.plainLen).toInt())
            }
            mutableIntStateOf((p0 - p0 % step).coerceIn(0, cp.pages.size - 1))
        }
        var dir by remember { mutableIntStateOf(1) }
        val turn = rememberUpdatedState { d: Int ->
            dir = d
            if (d > 0) { if (page + step < cp.pages.size) page += step else vm.next() }
            else { if (page > 0) page = (page - step).coerceAtLeast(0) else vm.prev(true) }
        }
        LaunchedEffect(cp) { vm.turns.collect { if (!menu) turn.value(it) } }
        LaunchedEffect(cp, page) {
            val p = cp.pages[page]
            anchor = p.pos
            val l = cp.layouts[p.seg]
            val ex = l.text.subSequence(l.getLineStart(p.first), l.getLineEnd(minOf(p.last, p.first + 1))).toString().trim()
            val pct = p.pos.toFloat() / cp.plainLen
            onPos(pct, ex)
            vm.saveProgress(s.idx, pct, p.pos)
        }
        var footer by remember { mutableIntStateOf(cfg.footer) }
        Box(Modifier.fillMaxSize()
            .pointerInput(cp, step) {
                detectTapGestures { o ->
                    val w = size.width
                    when { o.x < w / 3f -> turn.value(-1); o.x > w * 2f / 3f -> turn.value(1); else -> onCenter() }
                }
            }
            .pointerInput(cp, step) {
                var dx = 0f; var dy = 0f
                // 左右划翻页；上下划也能翻页（上划下一页）
                detectDragGestures(onDragStart = { dx = 0f; dy = 0f }, onDragEnd = {
                    if (kotlin.math.abs(dx) > kotlin.math.abs(dy)) { if (dx < -60) turn.value(1) else if (dx > 60) turn.value(-1) }
                    else { if (dy < -80) turn.value(1) else if (dy > 80) turn.value(-1) }
                }) { _, d -> dx += d.x; dy += d.y }
            }) {
            val content: @Composable (Int) -> Unit = { pg ->
                Row(Modifier.fillMaxSize().statusBarsPadding().padding(start = cfg.marginDp.dp, end = cfg.marginDp.dp, top = with(density) { topPx.toDp() })) {
                    for (k in 0 until step) {
                        val p = cp.pages.getOrNull(pg + k)
                        Box(Modifier.width(with(density) { wPx.toDp() }).fillMaxHeight()) {
                            if (p != null) {
                                val l = cp.layouts[p.seg]
                                Canvas(Modifier.fillMaxSize()) {
                                    val top = l.getLineTop(p.first).toFloat(); val bottom = l.getLineBottom(p.last).toFloat()
                                    drawIntoCanvas { c ->
                                        val nc = c.nativeCanvas
                                        nc.save(); nc.clipRect(0f, 0f, l.width.toFloat(), bottom - top); nc.translate(0f, -top); l.draw(nc); nc.restore()
                                    }
                                }
                            }
                        }
                        if (k == 0 && step == 2) Spacer(Modifier.width(with(density) { gapPx.toDp() }))
                    }
                }
            }
            if (cfg.pageMode == 0) AnimatedContent(page, transitionSpec = {
                (slideInHorizontally(tween(220)) { w -> if (dir > 0) w else -w }) togetherWith (slideOutHorizontally(tween(220)) { w -> if (dir > 0) -w / 3 else w / 3 } + fadeOut(tween(220)))
            }, label = "page") { pg -> Box(Modifier.fillMaxSize().background(colors.bg)) { content(pg) } }
            else content(page)
            // 页眉：章名（第一页正文里已有大标题，不重复）
            if (page > 0) Text(s.title, color = colors.dim, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.statusBarsPadding().padding(horizontal = cfg.marginDp.dp).padding(top = 14.dp))
            val p = cp.pages[page]
            Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(horizontal = cfg.marginDp.dp, vertical = 12.dp)) {
                Text(footerText(vm, footer, s.idx, page, cp.pages.size, p.pos.toFloat() / cp.plainLen, cp.plainLen), color = colors.dim, fontSize = 12.sp,
                    modifier = Modifier.weight(1f).clickable { footer = (footer + 1) % 4; vm.prefs.update { it.copy(footer = footer) } })
                Text("第 ${s.idx + 1} / ${vm.chapters.value.size} 章", color = colors.dim, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun ScrollText(vm: SzReaderViewModel, s: SzChapterState.Text, cfg: SzReaderConfig, colors: ReaderColors, query: String, onCenter: () -> Unit, onPos: (Float, String) -> Unit) {
    val starts = remember(s) { var acc = 0; s.lines.map { l -> val st = acc; acc += l.length + 1; st } }
    val total = remember(s) { s.lines.sumOf { it.length + 1 }.coerceAtLeast(1) }
    val startItem = remember(s) { if (s.fromEnd) s.lines.size else (starts.indexOfLast { it <= s.startPct * total }.coerceAtLeast(0) + 1).let { if (s.startPct <= 0f) 0 else it } }
    val list = rememberLazyListState(initialFirstVisibleItemIndex = startItem.coerceAtLeast(0))
    val family = when (cfg.font) { 1 -> FontFamily.Serif; 2 -> FontFamily.SansSerif; 3 -> FontFamily.Monospace; else -> FontFamily.Default }
    LaunchedEffect(s) {
        snapshotFlow { list.firstVisibleItemIndex }.distinctUntilChanged().collect { i ->
            val li = (i - 1).coerceIn(0, (s.lines.size - 1).coerceAtLeast(0))
            val pos = starts.getOrElse(li) { 0 }
            onPos(pos.toFloat() / total, s.lines.getOrElse(li) { "" })
            vm.saveProgress(s.idx, pos.toFloat() / total, pos)
        }
    }
    // 滚到章末自动接下一章
    LaunchedEffect(s) {
        snapshotFlow { list.layoutInfo.visibleItemsInfo.lastOrNull()?.index == list.layoutInfo.totalItemsCount - 1 && !list.canScrollForward }
            .distinctUntilChanged().collect { atEnd -> if (atEnd && list.firstVisibleItemIndex > 0) vm.next() }
    }
    LaunchedEffect(s) { vm.turns.collect { d -> list.animateScrollBy(d * 600f) } }
    val hl = colors.accent.copy(alpha = 0.35f)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val side = if (maxWidth > 720.dp) (maxWidth - 680.dp) / 2 else cfg.marginDp.dp
        LazyColumn(state = list, modifier = Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { onCenter() } },
            contentPadding = PaddingValues(start = side, end = side, top = 56.dp, bottom = 64.dp)) {
            item {
                Column {
                    if (s.idx > 0) TextButton(onClick = { vm.prev(true) }) { Text("上一章", color = colors.accent) }
                    Text(s.title, color = colors.text, fontSize = (cfg.fontSp * 1.35f).sp, fontWeight = FontWeight.Bold, fontFamily = family, modifier = Modifier.padding(vertical = 14.dp))
                }
            }
            itemsIndexed(s.lines) { _, l ->
                Text(highlight(l, query, hl), color = colors.text, fontSize = cfg.fontSp.sp, lineHeight = (cfg.fontSp * cfg.lineSpacing).sp, fontFamily = family,
                    style = MaterialTheme.typography.bodyLarge.copy(textIndent = TextIndent(firstLine = 2.em)),
                    modifier = Modifier.padding(bottom = (cfg.fontSp * cfg.paraSpacing).dp))
            }
            item {
                Row(Modifier.fillMaxWidth().padding(vertical = 28.dp), horizontalArrangement = Arrangement.Center) {
                    if (s.idx < vm.chapters.value.size - 1) TextButton(onClick = { vm.next() }) { Text("下一章", color = colors.accent) }
                    else Text("已经是最后一章", color = colors.dim)
                }
            }
        }
    }
}

fun highlight(text: String, q: String, bg: Color) = buildAnnotatedString {
    if (q.isBlank()) { append(text); return@buildAnnotatedString }
    var i = 0
    while (true) {
        val k = text.indexOf(q, i, ignoreCase = true)
        if (k < 0) { append(text.substring(i)); break }
        append(text.substring(i, k)); withStyle(SpanStyle(background = bg)) { append(text.substring(k, k + q.length)) }; i = k + q.length
    }
}

// ======================= 目录 / 书签 / 设置 / 搜索 =======================

@Composable
fun TocSheet(vm: SzReaderViewModel, onDone: () -> Unit) {
    val chs by vm.chapters.collectAsState()
    val marks by vm.marks.collectAsState()
    var tab by remember { mutableIntStateOf(0) }
    val cur = vm.current()
    Column(Modifier.fillMaxWidth().heightIn(max = 560.dp).padding(horizontal = Space.page)) {
        Segmented(listOf(0, 1), tab, { if (it == 0) "目录 ${chs.size}" else "书签 ${marks.size}" }, { tab = it }, modifier = Modifier.padding(bottom = Space.s))
        if (tab == 0) {
            val list = rememberLazyListState(initialFirstVisibleItemIndex = (cur - 3).coerceAtLeast(0))
            LazyColumn(state = list) {
                itemsIndexed(chs, key = { _, c -> c.idx }) { _, c ->
                    val on = c.idx == cur
                    Row(Modifier.fillMaxWidth().clickable { vm.open(c.idx); onDone() }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(c.title, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = if (on) Palette.Amber else if (c.state == 1) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                            fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal, style = MaterialTheme.typography.bodyMedium)
                        when (c.state) {
                            0 -> Text("下载中", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            2 -> Text("付费", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            3 -> Text("失败", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        } else {
            if (marks.isEmpty()) Text("还没有书签：阅读时点顶部的书签图标添加", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = Space.l))
            LazyColumn {
                itemsIndexed(marks, key = { _, m -> m.id }) { _, m ->
                    Row(Modifier.fillMaxWidth().clickable { vm.open(m.ch, m.pct); onDone() }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(m.text, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        IconButton(onClick = { vm.deleteMark(m.id) }) { Icon(Icons.Outlined.Close, "删除书签") }
                    }
                }
            }
        }
        Spacer(Modifier.height(Space.l))
    }
}

@Composable
fun ReaderSettingsSheet(cfg: SzReaderConfig, comic: Boolean, update: ((SzReaderConfig) -> SzReaderConfig) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = Space.page).padding(bottom = Space.l), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        if (!comic) {
            SettingLine("字号") {
                TextButton(onClick = { update { it.copy(fontSp = it.fontSp - 1) } }) { Text("A-") }
                Text("${cfg.fontSp}", modifier = Modifier.width(36.dp), style = MaterialTheme.typography.bodyLarge)
                TextButton(onClick = { update { it.copy(fontSp = it.fontSp + 1) } }) { Text("A+") }
            }
            SettingLine("字体") { Segmented(listOf(0, 1, 2, 3), cfg.font, { listOf("默认", "宋体", "黑体", "等宽")[it] }, { v -> update { it.copy(font = v) } }, modifier = Modifier.weight(1f)) }
            SettingLine("行距") { Segmented(listOf(1.4f, 1.7f, 2.0f, 2.3f), listOf(1.4f, 1.7f, 2.0f, 2.3f).minByOrNull { kotlin.math.abs(it - cfg.lineSpacing) }, { "%.1f".format(it) }, { v -> update { it.copy(lineSpacing = v) } }, modifier = Modifier.weight(1f)) }
            SettingLine("段距") { Segmented(listOf(0f, 0.5f, 1f), listOf(0f, 0.5f, 1f).minByOrNull { kotlin.math.abs(it - cfg.paraSpacing) }, { listOf("紧", "中", "松")[(it * 2).toInt()] }, { v -> update { it.copy(paraSpacing = v) } }, modifier = Modifier.weight(1f)) }
            SettingLine("边距") { Segmented(listOf(14, 22, 32), listOf(14, 22, 32).minByOrNull { kotlin.math.abs(it - cfg.marginDp) }, { when (it) { 14 -> "窄"; 22 -> "中"; else -> "宽" } }, { v -> update { it.copy(marginDp = v) } }, modifier = Modifier.weight(1f)) }
            SettingLine("主题") {
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
                    READER_THEMES.forEachIndexed { t, rc ->
                        Box(Modifier.padding(end = 8.dp).size(width = 56.dp, height = 36.dp).clip(RoundedCornerShape(10.dp)).background(rc.bg).clickable { update { it.copy(theme = t) } },
                            contentAlignment = Alignment.Center) {
                            Text(rc.name, color = rc.text, fontSize = 11.sp, fontWeight = if (cfg.theme == t) FontWeight.Bold else FontWeight.Normal)
                            if (cfg.theme == t) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 3.dp).size(width = 18.dp, height = 2.dp).background(Palette.Amber))
                        }
                    }
                }
            }
            SettingLine("翻页") { Segmented(listOf(0, 1, 2), cfg.pageMode, { listOf("滑动", "无动画", "上下滚动")[it] }, { v -> update { it.copy(pageMode = v) } }, modifier = Modifier.weight(1f)) }
            SettingLine("页脚") { Segmented(listOf(0, 1, 2, 3), cfg.footer, { listOf("页码", "本章", "全书", "%")[it] }, { v -> update { it.copy(footer = v) } }, modifier = Modifier.weight(1f)) }
            SettingLine("宽屏双栏") { Spacer(Modifier.weight(1f)); AmberSwitch(cfg.twoColumn) { v -> update { it.copy(twoColumn = v) } } }
        } else {
            SettingLine("模式") { Segmented(listOf(true, false), cfg.comicStrip, { if (it) "条漫（上下）" else "单页" }, { v -> update { it.copy(comicStrip = v) } }, modifier = Modifier.weight(1f)) }
            if (!cfg.comicStrip) SettingLine("从右往左") { Spacer(Modifier.weight(1f)); AmberSwitch(cfg.comicRtl) { v -> update { it.copy(comicRtl = v) } } }
        }
        SettingLine("亮度") {
            Slider(if (cfg.brightness < 0) 0.5f else cfg.brightness, { v -> update { it.copy(brightness = v.coerceIn(0.05f, 1f)) } }, enabled = cfg.brightness >= 0,
                modifier = Modifier.weight(1f), colors = SliderDefaults.colors(thumbColor = Palette.Amber, activeTrackColor = Palette.Amber))
            Text("系统", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(start = 8.dp))
            AmberSwitch(cfg.brightness < 0) { on -> update { it.copy(brightness = if (on) -1f else 0.5f) } }
        }
        SettingLine("暖光") {
            Slider(cfg.warm, { v -> update { it.copy(warm = v) } }, valueRange = 0f..0.6f, modifier = Modifier.weight(1f),
                colors = SliderDefaults.colors(thumbColor = Palette.Amber, activeTrackColor = Palette.Amber))
        }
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
fun AmberSwitch(checked: Boolean, onChange: (Boolean) -> Unit) = Switch(checked, onChange,
    colors = SwitchDefaults.colors(checkedTrackColor = Palette.Amber, checkedThumbColor = Palette.AmberInk,
        uncheckedTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest, uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
        uncheckedBorderColor = Color.Transparent))

@Composable
private fun SearchSheet(vm: SzReaderViewModel, onDone: () -> Unit) {
    val hits by vm.hits.collectAsState()
    val searching by vm.searching.collectAsState()
    val q0 by vm.query.collectAsState()
    var q by remember { mutableStateOf(q0) }
    Column(Modifier.fillMaxWidth().heightIn(max = 560.dp).padding(horizontal = Space.page)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(q, { q = it }, singleLine = true, placeholder = { Text("全书搜索") }, modifier = Modifier.weight(1f),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { vm.search(q) }))
            TextButton(onClick = { vm.search(q) }) { Text("搜索") }
        }
        if (searching) CircularProgressIndicator(Modifier.padding(Space.m).size(22.dp), strokeWidth = 2.dp, color = Palette.Amber)
        else if (hits.isEmpty() && q0.isNotBlank()) Text("没有找到", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = Space.m))
        else if (hits.isNotEmpty()) Text("${hits.size} 处", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Space.s))
        LazyColumn {
            itemsIndexed(hits) { _, h ->
                Column(Modifier.fillMaxWidth().clickable { vm.open(h.chapter, h.pct); onDone() }.padding(vertical = 10.dp)) {
                    Text(h.title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    Text(highlight(h.snippet, q0, Palette.Amber.copy(alpha = 0.35f)), style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Spacer(Modifier.height(Space.l))
    }
}

