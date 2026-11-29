package com.vplayer.app.ui.home

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import com.vplayer.app.data.db.HistoryEntity
import com.vplayer.app.data.model.Source
import com.vplayer.app.data.model.Vod
import com.vplayer.app.ui.components.EmptyBox
import com.vplayer.app.ui.components.ErrorPanel
import com.vplayer.app.ui.components.SkeletonBlock
import com.vplayer.app.ui.components.SkeletonCard
import com.vplayer.app.util.ContinueLabel
import com.vplayer.app.util.ErrorMapper
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import com.vplayer.app.ui.components.LatencyBadge
import com.vplayer.app.ui.components.LoadingBox
import com.vplayer.app.ui.components.Poster
import com.vplayer.app.ui.components.SectionHeader
import com.vplayer.app.ui.components.VodCard
import com.vplayer.app.ui.components.PosterMenuHost
import com.vplayer.app.ui.components.PosterTarget
import com.vplayer.app.ui.components.rememberPosterMenu
import com.vplayer.app.ui.components.SkeletonGrid
import com.vplayer.app.data.cms.PageSnapshot
import androidx.compose.runtime.produceState
import androidx.compose.foundation.combinedClickable
import com.vplayer.app.ui.components.appViewModel
import com.vplayer.app.ui.components.formatTime
import com.vplayer.app.ui.theme.Accent
import com.vplayer.app.ui.theme.HeroBrush
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    onOpen: (Source, Vod) -> Unit,
    onSearch: () -> Unit,
    onPlayHistory: (HistoryEntity) -> Unit,
    onAllHistory: () -> Unit,
    onOpenSettings: () -> Unit,
    onAddSource: () -> Unit = onOpenSettings,
    onTestSources: () -> Unit = onOpenSettings,
    onSpeedTest: () -> Unit = onOpenSettings,
) {
    val vm = appViewModel { HomeViewModel(it) }
    val source by vm.current.collectAsStateWithLifecycle()
    val sources by vm.sources.collectAsStateWithLifecycle()
    val cats by vm.categories.collectAsStateWithLifecycle()
    val feed by vm.feed.collectAsStateWithLifecycle()
    val history by vm.continueWatching.collectAsStateWithLifecycle()
    val notice by vm.notice.collectAsStateWithLifecycle()
    val refreshing by vm.healthRunning.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val uri = LocalUriHandler.current
    val autoPicked by vm.autoPicked.collectAsStateWithLifecycle()
    val revalidating by vm.revalidating.collectAsStateWithLifecycle()
    val lastSnap by vm.lastSnapshot.collectAsStateWithLifecycle()
    val settingsLoaded by vm.settingsLoaded.collectAsStateWithLifecycle()
    val posterMenu = rememberPosterMenu()
    PosterMenuHost(posterMenu)
    val longPress: (Source, Vod) -> Unit = { src, v -> vm.prefetch(src, v); posterMenu.show(PosterTarget(src.id, v.id, v.name, v.pic, v.year, v)) }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        // 顶栏：Logo + 源切换
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(buildAnnotatedString {
                append("影"); withStyle(SpanStyle(color = Accent)) { append("视") }
            }, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            var menu by remember { mutableStateOf(false) }
            Box {
                Row(Modifier.clickable { menu = true }.padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text((if (autoPicked && source != null) "⚡ " else "") + (source?.name ?: lastSnap?.sourceName?.takeIf { it.isNotBlank() } ?: if (settingsLoaded) "未配置源" else ""),
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Icon(Icons.Default.ArrowDropDown, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    // v1.4：不固定源时，每次启动按测速结果用最快的源
                    DropdownMenuItem(
                        text = { Text("⚡ 自动（用最快的源）", color = if (autoPicked) Accent else Color.Unspecified) },
                        onClick = { menu = false; vm.selectSource(""); tab = 0 },
                    )
                    sources.forEach { item ->
                        DropdownMenuItem(
                            text = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(item.source.name + if (item.source.builtIn) "" else "（本地）",
                                        color = if (item.source.id == source?.id) Accent else Color.Unspecified)
                                    Spacer(Modifier.width(8.dp))
                                    LatencyBadge(item.latencyMs, item.tested)
                                }
                            },
                            onClick = { menu = false; vm.selectSource(item.source.id); tab = 0 },
                        )
                    }
                    DropdownMenuItem(text = { Text("🚀 播放源测速（本机网络）") }, onClick = { menu = false; onSpeedTest() })
                    DropdownMenuItem(text = { Text("管理数据源…") }, onClick = { menu = false; onOpenSettings() })
                }
            }
        }
        // 搜索框
        Row(
            Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 8.dp).height(38.dp)
                .clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surfaceVariant)
                .clickable(onClick = onSearch).padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Default.Search, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(6.dp))
            Text("搜索片名、演员", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        // 分类 Tab
        val catList = cats.ifEmpty { lastSnap?.takeIf { it.sourceId == source?.id || source == null }?.categories.orEmpty() }
        val tabs = listOf("推荐") + catList.map { it.name }
        if (tab >= tabs.size) tab = 0
        ScrollableTabRow(
            selectedTabIndex = tab, edgePadding = 0.dp, containerColor = Color.Transparent,
            divider = {},
            indicator = { pos ->
                if (tab < pos.size) TabRowDefaults.SecondaryIndicator(Modifier.tabIndicatorOffset(pos[tab]), color = Accent, height = 3.dp)
            },
        ) {
            tabs.forEachIndexed { i, t ->
                Tab(selected = i == tab, onClick = { tab = i }, text = {
                    Text(t, fontSize = 14.sp, fontWeight = if (i == tab) FontWeight.Bold else FontWeight.Normal,
                        color = if (i == tab) MaterialTheme.colorScheme.onBackground else MaterialTheme.colorScheme.onSurfaceVariant)
                })
            }
        }

        val s = source
        if (s == null) {
            val snap = lastSnap
            when {
                // v1.4 秒开：还没读到设置 / 源列表时，先画上一次的首页
                snap != null && (!settingsLoaded || sources.isNotEmpty()) -> SnapshotGrid(snap.list, onOpen = { v ->
                    onOpen(Source(snap.sourceId, snap.sourceName, "", "json", false), v)
                })
                !settingsLoaded || sources.isNotEmpty() -> SkeletonGrid(rows = 4)
                else -> FirstRunGuide(onAddSource = onAddSource, onTest = onTestSources)
            }
            return@Column
        }
        // v1.4 先显示缓存 / 快照，后台刷新时顶部一条细进度条
        if (revalidating && (feed.banner.isNotEmpty() || lastSnap != null)) LinearProgressIndicator(
            color = Accent.copy(alpha = 0.7f), trackColor = Color.Transparent, modifier = Modifier.fillMaxWidth().height(2.dp),
        )
        PullToRefreshBox(isRefreshing = refreshing, onRefresh = { vm.refresh() }, modifier = Modifier.fillMaxSize()) {
            if (tab == 0) {
                val latest = vm.pager(s, null).collectAsLazyPagingItems()
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(bottom = 16.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    notice?.let { n ->
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Row(
                                Modifier.fillMaxWidth().padding(top = 4.dp).clip(RoundedCornerShape(12.dp))
                                    .background(Accent.copy(alpha = 0.12f))
                                    .clickable(enabled = n.link.isNotBlank()) { runCatching { uri.openUri(n.link) } }
                                    .padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Default.Campaign, null, tint = Accent, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("${n.title}：${n.text}", fontSize = 12.sp, modifier = Modifier.weight(1f), maxLines = 3, overflow = TextOverflow.Ellipsis)
                                Icon(Icons.Default.Close, "关闭", Modifier.size(16.dp).clickable { vm.dismissNotice(n) })
                            }
                        }
                    }
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        when {
                            feed.banner.isNotEmpty() -> Banner(feed.banner) { onOpen(s, it) }
                            lastSnap?.sourceId == s.id && lastSnap!!.list.any { it.pic.isNotBlank() } ->
                                Banner(lastSnap!!.list.filter { it.pic.isNotBlank() }.take(6)) { onOpen(s, it) }
                            feed.loading -> SkeletonBlock(Modifier.fillMaxWidth().height(170.dp), 16.dp)
                            feed.error != null -> ErrorPanel(feed.error!!, onRetry = { vm.refresh() },
                                onSwitch = if (sources.size > 1) ({ vm.switchToNextSource() }) else null, modifier = Modifier.fillMaxWidth())
                            else -> Spacer(Modifier.height(1.dp))
                        }
                    }
                    if (history.isNotEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Column {
                                SectionHeader("继续观看", "全部 ›", onAllHistory)
                                ContinueRow(history, onPlayHistory) { h ->
                                    posterMenu.show(PosterTarget(h.sourceId, h.vodId, h.name, h.pic, inHistory = true))
                                }
                            }
                        }
                    }
                    item(span = { GridItemSpan(maxLineSpan) }) { SectionHeader("最新更新") }
                    pagingItems(latest, onOpen = { onOpen(s, it) }, onVisible = { vm.prefetch(s, it) },
                        onSwitch = if (sources.size > 1) ({ vm.switchToNextSource() }) else null,
                        onLongPress = { longPress(s, it) },
                        snapshot = lastSnap?.takeIf { it.sourceId == s.id }?.list)
                }
            } else {
                val cat = cats.getOrNull(tab - 1)
                if (cat != null) {
                    val items = vm.pager(s, cat.id).collectAsLazyPagingItems()
                    val snap by produceState<PageSnapshot?>(null, s.id, cat.id) { value = vm.snapshot(s.id, cat.id) }
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(3),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(top = 8.dp, bottom = 16.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        pagingItems(items, onOpen = { onOpen(s, it) }, onVisible = { vm.prefetch(s, it) },
                            onSwitch = if (sources.size > 1) ({ vm.switchToNextSource() }) else null,
                            onLongPress = { longPress(s, it) }, snapshot = snap?.list)
                    }
                }
            }
        }
    }
}

/** 网格中的分页条目 + 加载状态（v1.3：首屏骨架、人话错误 + 重试 / 换个源） */
fun LazyGridScope.pagingItems(
    items: LazyPagingItems<Vod>, onOpen: (Vod) -> Unit, onVisible: (Vod) -> Unit, onSwitch: (() -> Unit)? = null,
    onLongPress: (Vod) -> Unit = onVisible,
    /** v1.4：第一页还没加载出来时先显示的快照 */
    snapshot: List<Vod>? = null,
) {
    val useSnap = items.itemCount == 0 && !snapshot.isNullOrEmpty() && items.loadState.refresh !is LoadState.NotLoading
    if (useSnap) items(snapshot!!.size) { i ->
        val v = snapshot[i]
        VodCard(v, onClick = { onOpen(v) }, onLongClick = { onLongPress(v) })
    }
    items(items.itemCount) { i ->
        val v = items[i]
        if (v != null) VodCard(v, onClick = { onOpen(v) }, onLongClick = { onLongPress(v) }, onVisible = { onVisible(v) })
    }
    when (val st = items.loadState.append) {
        is LoadState.Loading -> items(3) { SkeletonCard() }
        is LoadState.Error -> item(span = { GridItemSpan(maxLineSpan) }) {
            ErrorPanel(ErrorMapper.map(st.error), onRetry = { items.retry() }, onSwitch = onSwitch, modifier = Modifier.fillMaxWidth())
        }
        else -> {}
    }
    when (val st = items.loadState.refresh) {
        is LoadState.Loading -> if (items.itemCount == 0 && !useSnap) items(9) { SkeletonCard() }
        is LoadState.Error -> if (items.itemCount == 0) item(span = { GridItemSpan(maxLineSpan) }) {
            ErrorPanel(ErrorMapper.map(st.error), onRetry = { items.retry() }, onSwitch = onSwitch, modifier = Modifier.fillMaxWidth())
        }
        is LoadState.NotLoading -> if (items.itemCount == 0) item(span = { GridItemSpan(maxLineSpan) }) { EmptyBox("暂无内容") }
    }
}

/** v1.3 首次使用引导：还没有任何源时显示 3 步 */
@Composable
fun FirstRunGuide(onAddSource: () -> Unit, onTest: () -> Unit) {
    var step by rememberSaveable { mutableIntStateOf(0) }
    val steps = listOf(
        "什么是「源」" to "源就是苹果CMS（v10）的采集接口地址，形如 https://your-api.example/api.php/provide/vod 。App 本身不带任何内容，影片列表、详情和播放地址都来自你添加的源。",
        "添加一个源" to "两种方式：① 在本机添加（设置 → 源与解析 → 添加数据源），只对这台手机生效；② 管理员在网页后台添加，点「编译发布」后所有人更新 App 即可用。",
        "测一下速" to "添加后点「一键测速」，能连上的源会显示延迟并按速度排序，连不上的标红。大陆网络下源本身必须能直连，App 只负责播放。",
    )
    Column(Modifier.fillMaxWidth().padding(top = 16.dp).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceContainer).padding(16.dp)) {
        Text("👋 欢迎使用，3 步开始", fontSize = 17.sp, fontWeight = FontWeight.Bold)
        steps.forEachIndexed { i, (t, d) ->
            val on = i == step
            Row(Modifier.fillMaxWidth().padding(top = 12.dp).clickable { step = i }, verticalAlignment = Alignment.Top) {
                Box(Modifier.size(22.dp).clip(CircleShape).background(if (i <= step) Accent else MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center) { Text("${i + 1}", fontSize = 12.sp, color = Color.White) }
                Column(Modifier.padding(start = 10.dp).weight(1f)) {
                    Text(t, fontSize = 14.sp, fontWeight = if (on) FontWeight.Bold else FontWeight.Normal)
                    if (on) Text(d, fontSize = 12.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            when (step) {
                0 -> Button(onClick = { step = 1 }, colors = ButtonDefaults.buttonColors(containerColor = Accent)) { Text("明白了，下一步") }
                1 -> {
                    Button(onClick = { step = 2; onAddSource() }, colors = ButtonDefaults.buttonColors(containerColor = Accent)) { Text("在本机添加源") }
                    OutlinedButton(onClick = { step = 2 }) { Text("已在后台添加") }
                }
                else -> Button(onClick = onTest, colors = ButtonDefaults.buttonColors(containerColor = Accent)) { Text("去测速") }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Banner(list: List<Vod>, onClick: (Vod) -> Unit) {
    val state = rememberPagerState { list.size }
    LaunchedEffect(list.size) {
        while (list.size > 1) {
            delay(4000)
            state.animateScrollToPage((state.currentPage + 1) % list.size)
        }
    }
    Box(Modifier.fillMaxWidth().height(170.dp).clip(RoundedCornerShape(16.dp)).background(HeroBrush)) {
        HorizontalPager(state, Modifier.fillMaxSize()) { page ->
            val v = list[page]
            Box(Modifier.fillMaxSize().clickable { onClick(v) }) {
                Poster(v.pic, v.name, Modifier.fillMaxSize())
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC000000)))))
                Column(Modifier.align(Alignment.BottomStart).padding(16.dp)) {
                    Text(v.name, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1)
                    Text(listOf(v.remarks, v.score.takeIf { it.isNotBlank() }?.let { "$it 分" }).filterNotNull().filter { it.isNotBlank() }.joinToString(" · "),
                        fontSize = 12.sp, color = Color.White.copy(alpha = 0.85f))
                }
            }
        }
        Row(Modifier.align(Alignment.BottomEnd).padding(14.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            repeat(list.size) { i ->
                Box(Modifier.height(6.dp).width(if (i == state.currentPage) 16.dp else 6.dp).clip(CircleShape)
                    .background(if (i == state.currentPage) Color.White else Color.White.copy(alpha = 0.5f)))
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ContinueRow(list: List<HistoryEntity>, onClick: (HistoryEntity) -> Unit, onLongClick: (HistoryEntity) -> Unit) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        items(list, key = { it.vodKey }) { h ->
            Column(Modifier.width(110.dp).combinedClickable(onClick = { onClick(h) }, onLongClick = { onLongClick(h) })) {
                Box(Modifier.fillMaxWidth().height(70.dp).clip(RoundedCornerShape(10.dp))) {
                    Poster(h.pic, h.name, Modifier.fillMaxSize())
                    if (h.duration > 0) LinearProgressIndicator(
                        progress = { (h.position.toFloat() / h.duration).coerceIn(0f, 1f) },
                        color = Accent, trackColor = Color(0x552A2D36),
                        modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(6.dp).height(4.dp).clip(CircleShape),
                    )
                }
                Text(h.name, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                Text(
                    ContinueLabel.of(h.epIndex, h.epCount, h.position, h.duration),
                    fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                )
            }
        }
    }
}

/** v1.4 秒开：还没确定当前源时，用上一次的首页快照画一个网格 */
@Composable
private fun SnapshotGrid(list: List<Vod>, onOpen: (Vod) -> Unit) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(3),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(top = 8.dp, bottom = 16.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        items(list.size) { i -> val v = list[i]; VodCard(v, onClick = { onOpen(v) }) }
    }
}
