package com.vplayer.app.ui.shuzhai

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.SubcomposeAsyncImage
import coil.request.ImageRequest
import com.vplayer.app.ui.theme.Palette
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.io.File

/** 漫画 / 图集阅读：条漫（连续下拉，自动接下一话，宽屏居中）或单页（左右翻，可从右往左，双指缩放） */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SzComicReader(vm: SzReaderViewModel, onBack: () -> Unit, onImmersive: (Boolean) -> Unit) {
    val cfg by vm.prefs.state.collectAsState()
    val st by vm.state.collectAsState()
    val book by vm.book.collectAsState()
    var menu by remember { mutableStateOf(false) }
    var sheet by remember { mutableIntStateOf(0) }
    var cur by remember { mutableIntStateOf(0) }
    LaunchedEffect(menu, sheet) { onImmersive(!menu && sheet == 0) }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        when (val s = st) {
            is SzChapterState.Loading -> CircularProgressIndicator(Modifier.align(Alignment.Center).size(28.dp), color = Palette.Amber, strokeWidth = 2.dp)
            is SzChapterState.Images -> {
                if (s.files.isEmpty()) Column(Modifier.align(Alignment.Center).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(s.title, color = Color.White)
                    Text(when (s.state) { 0 -> "这一话还在下载，下完后自动显示…"; 2 -> "付费章节，已跳过"; else -> "这一话没有图片（可在任务里重试）" },
                        color = Color(0xFF9A9AA0), modifier = Modifier.padding(top = 8.dp))
                    Row(Modifier.padding(top = 12.dp)) {
                        TextButton(onClick = { vm.prev(false) }) { Text("上一话", color = Palette.Amber) }
                        TextButton(onClick = { vm.next() }) { Text("下一话", color = Palette.Amber) }
                        TextButton(onClick = { menu = true }) { Text("菜单", color = Palette.Amber) }
                    }
                }
                else if (cfg.comicStrip) Strip(vm, s, { menu = !menu }) { cur = it }
                else Paged(vm, s, cfg.comicRtl, { menu = !menu }) { cur = it }
            }
            else -> {}
        }
        AnimatedVisibility(menu, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.TopCenter)) {
            Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).statusBarsPadding().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
                Column(Modifier.weight(1f)) {
                    Text(book?.title ?: "", style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val s = st as? SzChapterState.Images
                    Text(listOfNotNull(s?.title, s?.let { "${cur + 1} / ${it.files.size}" }).joinToString(" · "), style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                }
                IconButton(onClick = { sheet = 1 }) { Icon(Icons.AutoMirrored.Outlined.List, "目录") }
                IconButton(onClick = { sheet = 2 }) { Icon(Icons.Outlined.Settings, "设置") }
            }
        }
        AnimatedVisibility(menu && vm.chapters.collectAsState().value.size > 1, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.BottomCenter)) {
            Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).navigationBarsPadding().padding(8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = { vm.prev(false) }) { Text("上一话") }
                Text("第 ${vm.current() + 1} / ${vm.chapters.value.size} 话", modifier = Modifier.align(Alignment.CenterVertically), style = MaterialTheme.typography.labelMedium)
                TextButton(onClick = { vm.next() }) { Text("下一话") }
            }
        }
    }
    if (sheet != 0) ModalBottomSheet(onDismissRequest = { sheet = 0 }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        if (sheet == 1) TocSheet(vm) { sheet = 0; menu = false } else ReaderSettingsSheet(cfg, comic = true) { f -> vm.prefs.update(f) }
    }
}

@Composable
private fun ComicImage(file: File, modifier: Modifier, fill: Boolean) {
    val ctx = LocalContext.current
    SubcomposeAsyncImage(
        model = ImageRequest.Builder(ctx).data(file).crossfade(false).build(), contentDescription = null,
        contentScale = if (fill) ContentScale.FillWidth else ContentScale.Fit, modifier = modifier,
        loading = { Box(Modifier.fillMaxWidth().aspectRatio(0.7f), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = Palette.Amber) } },
        error = { Box(Modifier.fillMaxWidth().height(160.dp), contentAlignment = Alignment.Center) { Text("图片读不出来", color = Color(0xFF9A9AA0), fontSize = 12.sp) } },
    )
}

@Composable
private fun Strip(vm: SzReaderViewModel, s: SzChapterState.Images, onCenter: () -> Unit, onCur: (Int) -> Unit) {
    val start = if (s.fromEnd) s.files.size - 1 else (s.startPct * s.files.size).toInt().coerceIn(0, s.files.size - 1)
    val list = rememberLazyListState(initialFirstVisibleItemIndex = start)
    LaunchedEffect(s) {
        snapshotFlow { list.firstVisibleItemIndex }.distinctUntilChanged().collect { i ->
            val k = i.coerceIn(0, s.files.size - 1); onCur(k)
            vm.saveProgress(s.idx, k.toFloat() / s.files.size, 0)
        }
    }
    LaunchedEffect(s) { vm.turns.collect { d -> list.animateScrollBy(d * 900f) } }
    LazyColumn(state = list, modifier = Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { onCenter() } }, horizontalAlignment = Alignment.CenterHorizontally) {
        itemsIndexed(s.files, key = { i, f -> "$i${f.name}" }) { _, f -> ComicImage(f, Modifier.widthIn(max = 820.dp).fillMaxWidth(), true) }
        item {
            Column(Modifier.fillMaxWidth().padding(vertical = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("${s.title} 完", color = Color(0xFF9A9AA0))
                if (s.idx < vm.chapters.value.size - 1) {
                    TextButton(onClick = { vm.next() }) { Text("下一话", color = Palette.Amber) }
                    // 滑到底自动接下一话
                    LaunchedEffect(Unit) { kotlinx.coroutines.delay(900); if (!list.canScrollForward) vm.next() }
                } else Text("已经是最后一话", color = Color(0xFF6E6E74), fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
            }
        }
    }
}

@Composable
private fun Paged(vm: SzReaderViewModel, s: SzChapterState.Images, rtl: Boolean, onCenter: () -> Unit, onCur: (Int) -> Unit) {
    val start = if (s.fromEnd) s.files.size - 1 else (s.startPct * s.files.size).toInt().coerceIn(0, s.files.size - 1)
    val pager = rememberPagerState(initialPage = start) { s.files.size }
    val scope = rememberCoroutineScope()
    LaunchedEffect(s) {
        snapshotFlow { pager.currentPage }.distinctUntilChanged().collect { i -> onCur(i); vm.saveProgress(s.idx, i.toFloat() / s.files.size, 0) }
    }
    val go: (Int) -> Unit = { d ->
        val t = pager.currentPage + d
        when {
            t < 0 -> vm.prev(true)
            t >= s.files.size -> vm.next()
            else -> scope.launch { pager.animateScrollToPage(t) }
        }
    }
    LaunchedEffect(s) { vm.turns.collect { go(it) } }
    val dir = if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr
    androidx.compose.runtime.CompositionLocalProvider(LocalLayoutDirection provides dir) {
        HorizontalPager(pager, Modifier.fillMaxSize(), key = { "$it" }) { i ->
            var scale by remember { mutableFloatStateOf(1f) }
            var ox by remember { mutableFloatStateOf(0f) }
            var oy by remember { mutableFloatStateOf(0f) }
            androidx.compose.runtime.CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Box(Modifier.fillMaxSize().pointerInput(Unit) {
                    // 双指缩放；放大后单指拖动看图，未放大时把手势留给翻页
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        do {
                            val ev = awaitPointerEvent()
                            val multi = ev.changes.count { it.pressed } >= 2
                            if (multi || scale > 1f) {
                                val z = ev.calculateZoom(); val pan = ev.calculatePan()
                                scale = (scale * z).coerceIn(1f, 4f)
                                if (scale > 1f) { ox += pan.x; oy += pan.y } else { ox = 0f; oy = 0f }
                                ev.changes.forEach { if (it.positionChanged()) it.consume() }
                            }
                        } while (ev.changes.any { it.pressed })
                    }
                }.pointerInput(rtl) {
                    detectTapGestures(onDoubleTap = { scale = if (scale > 1f) 1f else 2f; ox = 0f; oy = 0f }) { o ->
                        val w = size.width
                        val left = o.x < w / 3f; val right = o.x > w * 2f / 3f
                        when { left -> go(if (rtl) 1 else -1); right -> go(if (rtl) -1 else 1); else -> onCenter() }
                    }
                }, contentAlignment = Alignment.Center) {
                    ComicImage(s.files[i], Modifier.fillMaxSize().graphicsLayer(scaleX = scale, scaleY = scale, translationX = ox, translationY = oy), false)
                }
            }
        }
    }
}
