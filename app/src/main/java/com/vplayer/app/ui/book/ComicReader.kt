package com.vplayer.app.ui.book

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material.icons.outlined.ViewCarousel
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vplayer.app.ui.components.container
import com.vplayer.app.ui.theme.Palette
import com.vplayer.app.ui.theme.Space
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** 双指缩放（单指不拦截，留给滚动 / 翻页）：1x–3x，放大后可以拖动 */
fun Modifier.pinchZoom(scale: () -> Float, offset: () -> Offset, onChange: (Float, Offset) -> Unit): Modifier = this.pointerInput(Unit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        do {
            val event = awaitPointerEvent()
            if (event.changes.size >= 2 || scale() > 1.01f && event.changes.any { it.positionChanged() }) {
                val zoom = if (event.changes.size >= 2) event.calculateZoom() else 1f
                val pan = event.calculatePan()
                val s = (scale() * zoom).coerceIn(1f, 3f)
                val maxX = size.width * (s - 1) / 2f
                val maxY = size.height * (s - 1) / 2f
                val o = if (s <= 1.01f) Offset.Zero else Offset((offset().x + pan.x).coerceIn(-maxX, maxX), (offset().y + pan.y).coerceIn(-maxY, maxY))
                onChange(s, o)
                if (event.changes.size >= 2 || s > 1.01f) event.changes.forEach { it.consume() }
            }
        } while (event.changes.any { it.pressed })
    }
}.graphicsLayer { scaleX = scale(); scaleY = scale(); translationX = offset().x; translationY = offset().y }

/**
 * v1.6 漫画阅读：全屏沉浸；条漫（上下）/ 单页（左右）切换；点左右三分之一翻页、中间呼出菜单；
 * 底部进度条拖动跳页；章节列表；预取后面 3 张；图片按屏幕宽度降采样解码。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ComicReader(vm: ReaderViewModel, onBack: () -> Unit, onImmersive: (Boolean) -> Unit) {
    val cfg by vm.prefs.state.collectAsState()
    val st by vm.state.collectAsState()
    val book by vm.book.collectAsState()
    val c = container()
    val scope = rememberCoroutineScope()
    var menu by remember { mutableStateOf(false) }
    var toc by remember { mutableStateOf(false) }
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    LaunchedEffect(menu, toc) { onImmersive(!menu && !toc) }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        when (val s = st) {
            is ChapterState.Loading -> CircularProgressIndicator(Modifier.align(Alignment.Center).size(28.dp), color = Palette.Amber, strokeWidth = 2.dp)
            is ChapterState.Error -> Column(Modifier.align(Alignment.Center).padding(Space.l), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("加载失败：${s.msg}", color = Color.White)
                Row { TextButton(onClick = { vm.open(s.idx, 0) }) { Text("重试", color = Palette.Amber) }; TextButton(onClick = { menu = true }) { Text("菜单", color = Palette.Amber) } }
            }
            is ChapterState.Text -> {}
            is ChapterState.Images -> BoxWithConstraints(Modifier.fillMaxSize()) {
                val wPx = constraints.maxWidth
                val bookId = book?.id ?: ""
                var index by remember(s) { mutableStateOf(s.startPos) }
                // 预取：当前位置后面 3 张先下载 / 解压到缓存
                LaunchedEffect(s, index) {
                    for (k in 1..3) s.images.getOrNull(index + k)?.let { r -> launch { runCatching { c.books.repo.imageFile(bookId, r) } } }
                    vm.saveProgress(s.idx, index, if (s.images.isEmpty()) 0f else (index + 1f) / s.images.size)
                }
                if (cfg.comicStrip) {
                    val list = rememberLazyListState(initialFirstVisibleItemIndex = s.startPos.coerceAtLeast(0))
                    LaunchedEffect(s) { snapshotFlow { list.firstVisibleItemIndex }.distinctUntilChanged().collect { index = it.coerceAtMost((s.images.size - 1).coerceAtLeast(0)) } }
                    LaunchedEffect(s) { vm.turns.collect { d -> list.scrollToItem((list.firstVisibleItemIndex + d).coerceIn(0, s.images.size)) } }
                    LaunchedEffect(s, index) { }
                    val jump = remember(s) { mutableStateOf(-1) }
                    LaunchedEffect(jump.value) { if (jump.value >= 0) list.scrollToItem(jump.value) }
                    LazyColumn(
                        state = list,
                        modifier = Modifier.fillMaxSize()
                            .pinchZoom({ scale }, { offset }) { sc, o -> scale = sc; offset = o }
                            .pointerInput(s) { detectTapGestures { menu = !menu } },
                    ) {
                        itemsIndexed(s.images, key = { i, r -> "$i|${r.src}" }) { _, r ->
                            ReaderImage(bookId, r, Modifier.fillMaxWidth(), fit = false, widthPx = wPx)
                        }
                        item { ChapterEnd(vm, s) }
                    }
                    ComicMenu(menu, vm, s, index, onBack, { jump.value = it }, { toc = true })
                } else {
                    val pager = rememberPagerState(initialPage = s.startPos.coerceIn(0, (s.images.size - 1).coerceAtLeast(0))) { s.images.size + 1 }
                    LaunchedEffect(s) { snapshotFlow { pager.currentPage }.collect { p -> index = p.coerceAtMost((s.images.size - 1).coerceAtLeast(0)); scale = 1f; offset = Offset.Zero } }
                    val turn: (Int) -> Unit = { d ->
                        val t = pager.currentPage + d
                        when {
                            t < 0 -> vm.prev(true)
                            t > s.images.size -> vm.next()
                            else -> scope.launch { pager.animateScrollToPage(t) }
                        }
                    }
                    LaunchedEffect(s) { vm.turns.collect { turn(it) } }
                    HorizontalPager(pager, Modifier.fillMaxSize(), userScrollEnabled = scale <= 1.01f) { p ->
                        Box(
                            Modifier.fillMaxSize().pointerInput(s) {
                                detectTapGestures { o ->
                                    when {
                                        o.x < size.width / 3f -> turn(-1)
                                        o.x > size.width * 2f / 3f -> turn(1)
                                        else -> menu = !menu
                                    }
                                }
                            },
                            contentAlignment = Alignment.Center,
                        ) {
                            if (p < s.images.size) ReaderImage(bookId, s.images[p], Modifier.fillMaxSize()
                                .then(if (p == pager.currentPage) Modifier.pinchZoom({ scale }, { offset }) { sc, o -> scale = sc; offset = o } else Modifier), fit = true, widthPx = wPx)
                            else ChapterEnd(vm, s)
                        }
                    }
                    ComicMenu(menu, vm, s, index, onBack, { scope.launch { pager.scrollToPage(it) } }, { toc = true })
                }
            }
        }
    }
    if (toc) ModalBottomSheet(onDismissRequest = { toc = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        TocSheet(vm) { toc = false; menu = false }
    }
    @Suppress("UNUSED_VARIABLE") val unused = LocalContext.current
}

@Composable
private fun ChapterEnd(vm: ReaderViewModel, s: ChapterState.Images) {
    Column(Modifier.fillMaxWidth().padding(vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("${s.title} 完", color = Color.White.copy(alpha = 0.7f))
        if (s.idx < vm.chapters.value.size - 1) TextButton(onClick = { vm.next() }) { Text("下一话", color = Palette.Amber) }
        else Text("已经是最后一话", color = Color.White.copy(alpha = 0.5f), modifier = Modifier.padding(top = 8.dp))
    }
}

@Composable
private fun ComicMenu(show: Boolean, vm: ReaderViewModel, s: ChapterState.Images, index: Int, onBack: () -> Unit, onJump: (Int) -> Unit, onToc: () -> Unit) {
    val book by vm.book.collectAsState()
    val cfg by vm.prefs.state.collectAsState()
    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(show, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.TopCenter)) {
            Row(Modifier.fillMaxWidth().background(Color(0xE60B0B0C)).statusBarsPadding().padding(horizontal = 4.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回", tint = Color.White) }
                Column(Modifier.weight(1f)) {
                    Text(book?.title ?: "", color = Color.White, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(s.title, color = Palette.TextLo, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        AnimatedVisibility(show, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.BottomCenter)) {
            Column(Modifier.fillMaxWidth().background(Color(0xE60B0B0C)).navigationBarsPadding().padding(horizontal = Space.m, vertical = Space.xs)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { vm.prev(false) }) { Text("上一话", color = Color.White) }
                    var v by remember(s, index) { mutableFloatStateOf(index.toFloat()) }
                    Slider(v, { v = it }, onValueChangeFinished = { onJump(v.toInt()) }, valueRange = 0f..(s.images.size - 1).coerceAtLeast(1).toFloat(),
                        modifier = Modifier.weight(1f), colors = SliderDefaults.colors(thumbColor = Palette.Amber, activeTrackColor = Palette.Amber))
                    TextButton(onClick = { vm.next() }) { Text("下一话", color = Color.White) }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround, verticalAlignment = Alignment.CenterVertically) {
                    Text("${(index + 1).coerceAtMost(s.images.size)} / ${s.images.size}", color = Palette.TextLo, style = MaterialTheme.typography.labelMedium)
                    TextButton(onClick = onToc) { Icon(Icons.AutoMirrored.Outlined.List, null, tint = Color.White); Text(" 章节", color = Color.White) }
                    TextButton(onClick = { vm.prefs.update { it.copy(comicStrip = !it.comicStrip) } }) {
                        Icon(if (cfg.comicStrip) Icons.Outlined.ViewCarousel else Icons.Outlined.SwapVert, null, tint = Color.White)
                        Text(if (cfg.comicStrip) " 单页" else " 条漫", color = Color.White)
                    }
                }
            }
        }
    }
    @Suppress("UNUSED_VARIABLE") val d = LocalDensity.current
}
