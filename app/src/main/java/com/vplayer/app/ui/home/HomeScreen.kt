package com.vplayer.app.ui.home

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Campaign
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import com.vplayer.app.data.db.HistoryEntity
import com.vplayer.app.data.model.Source
import com.vplayer.app.data.model.Vod
import com.vplayer.app.ui.components.EmptyBox
import com.vplayer.app.ui.components.ErrorPanel
import com.vplayer.app.ui.components.LatencyBadge
import com.vplayer.app.ui.components.Poster
import com.vplayer.app.ui.components.PosterMenuHost
import com.vplayer.app.ui.components.PosterTarget
import com.vplayer.app.ui.components.PrimaryButton
import com.vplayer.app.ui.components.SecondaryButton
import com.vplayer.app.ui.components.SectionHeader
import com.vplayer.app.ui.components.SkeletonBlock
import com.vplayer.app.ui.components.SkeletonCard
import com.vplayer.app.ui.components.SkeletonGrid
import com.vplayer.app.ui.components.VodCard
import com.vplayer.app.ui.components.appName
import com.vplayer.app.ui.components.appViewModel
import com.vplayer.app.ui.components.rememberHapticLong
import com.vplayer.app.ui.components.rememberPosterMenu
import com.vplayer.app.ui.theme.Accent
import com.vplayer.app.ui.theme.CardShape
import com.vplayer.app.ui.theme.ControlShape
import com.vplayer.app.ui.theme.PosterShape
import com.vplayer.app.ui.theme.Space
import com.vplayer.app.ui.theme.bottomScrim
import com.vplayer.app.ui.theme.topScrim
import com.vplayer.app.util.ContinueLabel
import com.vplayer.app.util.ErrorMapper
import kotlinx.coroutines.delay

/** 首页最多显示几个分类货架（其余在「分类」页） */
private const val MAX_SHELVES = 10

/**
 * v1.5 首页：头图轮播（上方渐变遮罩）→ 继续观看（带进度）→ 最新 → 各分类横向货架。
 * 加载时一律骨架闪光，不用转圈。
 */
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
    /** 打开分类页：-1 = 全部最新，其它 = 分类下标 */
    onOpenCategory: (Int) -> Unit = {},
) {
    val vm = appViewModel { HomeViewModel(it) }
    val source by vm.current.collectAsStateWithLifecycle()
    val sources by vm.sources.collectAsStateWithLifecycle()
    val cats by vm.categories.collectAsStateWithLifecycle()
    val feed by vm.feed.collectAsStateWithLifecycle()
    val history by vm.continueWatching.collectAsStateWithLifecycle()
    val notice by vm.notice.collectAsStateWithLifecycle()
    val refreshing by vm.healthRunning.collectAsStateWithLifecycle()
    val uri = LocalUriHandler.current
    val autoPicked by vm.autoPicked.collectAsStateWithLifecycle()
    val revalidating by vm.revalidating.collectAsStateWithLifecycle()
    val lastSnap by vm.lastSnapshot.collectAsStateWithLifecycle()
    val settingsLoaded by vm.settingsLoaded.collectAsStateWithLifecycle()
    val posterMenu = rememberPosterMenu()
    PosterMenuHost(posterMenu)
    val longPress: (Source, Vod) -> Unit = { src, v -> vm.prefetch(src, v); posterMenu.show(PosterTarget(src.id, v.id, v.name, v.pic, v.year, v)) }

    val sourceLabel = source?.name ?: lastSnap?.sourceName?.takeIf { it.isNotBlank() } ?: if (settingsLoaded) "未配置源" else ""
    val topBar: @Composable (Boolean) -> Unit = { overImage ->
        HomeTopBar(
            overImage = overImage, sourceLabel = sourceLabel, auto = autoPicked && source != null,
            sources = sources.map { Triple(it.source.id, it.source.name + if (it.source.builtIn) "" else " · 本地", it.latencyMs to it.tested) },
            currentId = source?.id, autoPicked = autoPicked,
            onPick = { id -> vm.selectSource(id) }, onSpeedTest = onSpeedTest, onManage = onOpenSettings, onSearch = onSearch,
        )
    }

    val s = source
    if (s == null) {
        val snap = lastSnap
        Column(Modifier.fillMaxSize().statusBarsPadding().padding(horizontal = Space.page)) {
            topBar(false)
            when {
                // v1.4 秒开：还没读到设置 / 源列表时，先画上一次的首页
                snap != null && (!settingsLoaded || sources.isNotEmpty()) -> SnapshotGrid(snap.list, onOpen = { v ->
                    onOpen(Source(snap.sourceId, snap.sourceName, "", "json", false), v)
                })
                !settingsLoaded || sources.isNotEmpty() -> {
                    SkeletonBlock(Modifier.padding(top = Space.s).fillMaxWidth().aspectRatio(1.4f), 16.dp)
                    Spacer(Modifier.height(Space.l))
                    SkeletonGrid(rows = 2)
                }
                else -> FirstRunGuide(onAddSource = onAddSource, onTest = onTestSources)
            }
        }
        return
    }

    val heroList = when {
        feed.banner.isNotEmpty() -> feed.banner
        lastSnap?.sourceId == s.id -> lastSnap!!.list.filter { it.pic.isNotBlank() }.take(6)
        else -> emptyList()
    }
    Box(Modifier.fillMaxSize()) {
        PullToRefreshBox(isRefreshing = refreshing, onRefresh = { vm.refresh() }, modifier = Modifier.fillMaxSize()) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = Space.l)) {
                item(key = "hero") {
                    when {
                        heroList.isNotEmpty() -> Hero(heroList, onPlay = { onOpen(s, it) }, onLong = { longPress(s, it) }) { topBar(true) }
                        feed.loading -> Box(Modifier.fillMaxWidth()) {
                            SkeletonBlock(Modifier.fillMaxWidth().aspectRatio(0.82f), 0.dp)
                            // 骨架在浅色主题下是浅灰，顶栏用深色字
                            Box(Modifier.statusBarsPadding().padding(horizontal = Space.page)) { topBar(MaterialTheme.colorScheme.background.luminance() < 0.5f) }
                        }
                        else -> Column(Modifier.statusBarsPadding().padding(horizontal = Space.page)) {
                            topBar(false)
                            feed.error?.let { err ->
                                ErrorPanel(err, onRetry = { vm.refresh() },
                                    onSwitch = if (sources.size > 1) ({ vm.switchToNextSource() }) else null, modifier = Modifier.fillMaxWidth())
                            }
                        }
                    }
                }
                notice?.let { n ->
                    item(key = "notice") {
                        Row(
                            Modifier.padding(horizontal = Space.page).padding(top = Space.m).fillMaxWidth().clip(ControlShape)
                                .background(MaterialTheme.colorScheme.surfaceContainer)
                                .clickable(enabled = n.link.isNotBlank()) { runCatching { uri.openUri(n.link) } }
                                .padding(horizontal = Space.m, vertical = Space.s),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Outlined.Campaign, null, tint = Accent, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(Space.s))
                            Text(if (n.title.isNotBlank()) "${n.title} · ${n.text}" else n.text, style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Icon(Icons.Outlined.Close, "关闭", Modifier.padding(start = Space.xs).size(18.dp).clickable { vm.dismissNotice(n) },
                                tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                if (history.isNotEmpty()) item(key = "continue") {
                    Column {
                        SectionHeader("继续观看", "全部", onAllHistory, Modifier.padding(horizontal = Space.page))
                        ContinueRow(history, onPlayHistory) { h ->
                            posterMenu.show(PosterTarget(h.sourceId, h.vodId, h.name, h.pic, inHistory = true))
                        }
                    }
                }
                item(key = "latest") {
                    val latest = vm.pager(s, null).collectAsLazyPagingItems()
                    PosterShelf("最新更新", latest, onAll = { onOpenCategory(-1) },
                        onOpen = { onOpen(s, it) }, onLong = { longPress(s, it) }, onVisible = { vm.prefetch(s, it) },
                        snapshot = lastSnap?.takeIf { it.sourceId == s.id }?.list, alwaysShow = true)
                }
                cats.take(MAX_SHELVES).forEachIndexed { i, cat ->
                    item(key = "cat:${cat.id}") {
                        val items = vm.pager(s, cat.id).collectAsLazyPagingItems()
                        PosterShelf(cat.name, items, onAll = { onOpenCategory(i) },
                            onOpen = { onOpen(s, it) }, onLong = { longPress(s, it) }, onVisible = { vm.prefetch(s, it) })
                    }
                }
                if (cats.size > MAX_SHELVES) item(key = "more") {
                    Box(Modifier.fillMaxWidth().padding(top = Space.l), contentAlignment = Alignment.Center) {
                        SecondaryButton("全部分类", onClick = { onOpenCategory(-1) })
                    }
                }
            }
        }
        // v1.4 先显示缓存 / 快照，后台刷新时顶部一条细线
        if (revalidating && heroList.isNotEmpty()) LinearProgressIndicator(
            color = Accent.copy(alpha = 0.8f), trackColor = Color.Transparent,
            modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().fillMaxWidth().height(1.dp),
        )
    }
}

@Composable
private fun HomeTopBar(
    overImage: Boolean, sourceLabel: String, auto: Boolean,
    sources: List<Triple<String, String, Pair<Long, Boolean>>>, currentId: String?, autoPicked: Boolean,
    onPick: (String) -> Unit, onSpeedTest: () -> Unit, onManage: () -> Unit, onSearch: () -> Unit,
) {
    val fg = if (overImage) Color.White else MaterialTheme.colorScheme.onBackground
    val fgLo = if (overImage) Color.White.copy(alpha = 0.8f) else MaterialTheme.colorScheme.onSurfaceVariant
    Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(appName(), style = MaterialTheme.typography.headlineSmall, color = fg, modifier = Modifier.weight(1f), maxLines = 1,
            overflow = TextOverflow.Ellipsis)
        var menu by remember { mutableStateOf(false) }
        Box {
            Row(
                Modifier.clip(CircleShape).background(if (overImage) Color(0x33000000) else MaterialTheme.colorScheme.surfaceContainerHigh)
                    .clickable { menu = true }.padding(start = Space.s, end = Space.xs, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (auto) Icon(Icons.Outlined.Bolt, "自动", Modifier.size(14.dp), tint = fgLo)
                Text(sourceLabel, style = MaterialTheme.typography.labelMedium, color = fgLo, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 2.dp).widthIn(max = 120.dp))
                Icon(Icons.Outlined.ExpandMore, null, Modifier.size(16.dp), tint = fgLo)
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) {
                // v1.4：不固定源时，每次启动按测速结果用最快的源
                DropdownMenuItem(
                    leadingIcon = { Icon(Icons.Outlined.Bolt, null, Modifier.size(18.dp)) },
                    text = { Text("自动 · 最快的源", color = if (autoPicked) Accent else MaterialTheme.colorScheme.onSurface) },
                    onClick = { menu = false; onPick("") },
                )
                sources.forEach { (id, name, lat) ->
                    DropdownMenuItem(
                        text = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(name, color = if (id == currentId && !autoPicked) Accent else MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.weight(1f, fill = false))
                                Spacer(Modifier.width(Space.s))
                                LatencyBadge(lat.first, lat.second)
                            }
                        },
                        onClick = { menu = false; onPick(id) },
                    )
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                DropdownMenuItem(leadingIcon = { Icon(Icons.Outlined.Speed, null, Modifier.size(18.dp)) },
                    text = { Text("测速") }, onClick = { menu = false; onSpeedTest() })
                DropdownMenuItem(leadingIcon = { Icon(Icons.Outlined.Tune, null, Modifier.size(18.dp)) },
                    text = { Text("管理源") }, onClick = { menu = false; onManage() })
            }
        }
        IconButton(onClick = onSearch) { Icon(Icons.Outlined.Search, "搜索", tint = fg) }
    }
}

/** 头图轮播：海报铺满，上方渐变（顶栏可读）+ 下方渐变到背景色，片名 / 信息 / 播放按钮压在下方 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Hero(list: List<Vod>, onPlay: (Vod) -> Unit, onLong: (Vod) -> Unit, topBar: @Composable () -> Unit) {
    val state = rememberPagerState { list.size }
    LaunchedEffect(list.size) {
        while (list.size > 1) {
            delay(6000)
            state.animateScrollToPage((state.currentPage + 1) % list.size)
        }
    }
    val bg = MaterialTheme.colorScheme.background
    Box(Modifier.fillMaxWidth().aspectRatio(0.82f)) {
        HorizontalPager(state, Modifier.fillMaxSize()) { page ->
            val v = list[page]
            val long = rememberHapticLong { onLong(v) }
            Box(Modifier.fillMaxSize().combinedClickable(onClick = { onPlay(v) }, onLongClick = long)) {
                Poster(v.pic, v.name, Modifier.fillMaxSize())
                Box(Modifier.fillMaxWidth().fillMaxHeight(0.32f).background(topScrim()))
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(0.62f).background(bottomScrim(bg)))
                Column(Modifier.align(Alignment.BottomStart).padding(horizontal = Space.page).padding(bottom = Space.l)) {
                    if (v.remarks.isNotBlank()) Text(v.remarks, style = MaterialTheme.typography.labelMedium, color = Accent, maxLines = 1)
                    Text(v.name, style = MaterialTheme.typography.displaySmall, color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                    val meta = listOf(v.year, v.area, v.typeName).filter { it.isNotBlank() }.joinToString(" · ")
                    if (meta.isNotBlank()) Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, modifier = Modifier.padding(top = 4.dp))
                    PrimaryButton("播放", Icons.Default.PlayArrow, Modifier.padding(top = Space.m)) { onPlay(v) }
                }
            }
        }
        Box(Modifier.statusBarsPadding().padding(horizontal = Space.page)) { topBar() }
        if (list.size > 1) Row(
            Modifier.align(Alignment.BottomEnd).padding(end = Space.page, bottom = Space.l + 14.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            repeat(list.size) { i ->
                val on = i == state.currentPage
                Box(Modifier.height(2.dp).width(if (on) 16.dp else 8.dp).clip(CircleShape)
                    .background(MaterialTheme.colorScheme.onBackground.copy(alpha = if (on) 0.9f else 0.25f)))
            }
        }
    }
}

/** 横向海报货架（分页加载，横向滑到底自动加载下一页） */
@Composable
private fun PosterShelf(
    title: String, items: LazyPagingItems<Vod>, onAll: () -> Unit,
    onOpen: (Vod) -> Unit, onLong: (Vod) -> Unit, onVisible: (Vod) -> Unit,
    snapshot: List<Vod>? = null, alwaysShow: Boolean = false,
) {
    val refresh = items.loadState.refresh
    val useSnap = items.itemCount == 0 && !snapshot.isNullOrEmpty() && refresh !is LoadState.NotLoading
    if (!alwaysShow && items.itemCount == 0 && refresh is LoadState.NotLoading) return
    Column {
        SectionHeader(title, "全部", onAll, Modifier.padding(horizontal = Space.page))
        when {
            items.itemCount == 0 && !useSnap && refresh is LoadState.Error -> Row(
                Modifier.padding(horizontal = Space.page).fillMaxWidth().clip(ControlShape)
                    .background(MaterialTheme.colorScheme.surfaceContainer).clickable { items.retry() }
                    .padding(Space.m),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(ErrorMapper.map(refresh.error).title, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                Text("重试", style = MaterialTheme.typography.labelLarge, color = Accent)
            }
            items.itemCount == 0 && !useSnap && refresh is LoadState.NotLoading ->
                Text("暂无内容", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = Space.page))
            else -> LazyRow(
                contentPadding = PaddingValues(horizontal = Space.page),
                horizontalArrangement = Arrangement.spacedBy(Space.s),
            ) {
                if (useSnap) items(snapshot!!, key = { "s" + it.id }) { v ->
                    VodCard(v, onClick = { onOpen(v) }, onLongClick = { onLong(v) }, modifier = Modifier.width(112.dp))
                }
                if (items.itemCount == 0 && !useSnap) items(6) { Box(Modifier.width(112.dp)) { SkeletonCard() } }
                items(items.itemCount) { i ->
                    val v = items[i]
                    if (v != null) VodCard(v, onClick = { onOpen(v) }, onLongClick = { onLong(v) }, onVisible = { onVisible(v) },
                        modifier = Modifier.width(112.dp))
                    else Box(Modifier.width(112.dp)) { SkeletonCard() }
                }
                if (items.loadState.append is LoadState.Loading) items(2) { Box(Modifier.width(112.dp)) { SkeletonCard() } }
            }
        }
    }
}

/** 网格中的分页条目 + 加载状态（分类页用；v1.3：首屏骨架、人话错误 + 重试 / 换个源） */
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

/** v1.3 首次使用：还没有任何源 */
@Composable
fun FirstRunGuide(onAddSource: () -> Unit, onTest: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = Space.xl)) {
        Text("开始使用", style = MaterialTheme.typography.headlineSmall)
        Text("内容来自你添加的苹果CMS 源。", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = Space.xs))
        val steps = listOf(
            "添加源" to "在本机添加，或由管理员在后台添加",
            "测速" to "选出当前网络下最快的源",
        )
        Column(Modifier.padding(top = Space.l).fillMaxWidth().clip(CardShape).background(MaterialTheme.colorScheme.surfaceContainer)) {
            steps.forEachIndexed { i, (t, d) ->
                Row(Modifier.fillMaxWidth().padding(Space.m), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(28.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHighest),
                        contentAlignment = Alignment.Center) { Text("${i + 1}", style = MaterialTheme.typography.labelMedium) }
                    Column(Modifier.padding(start = Space.m).weight(1f)) {
                        Text(t, style = MaterialTheme.typography.titleMedium)
                        Text(d, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = Space.l), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            PrimaryButton("添加源", modifier = Modifier.weight(1f), onClick = onAddSource)
            SecondaryButton("测速", modifier = Modifier.weight(1f), onClick = onTest)
        }
    }
}

/** 继续观看：16:9 卡片 + 细进度条 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ContinueRow(list: List<HistoryEntity>, onClick: (HistoryEntity) -> Unit, onLongClick: (HistoryEntity) -> Unit) {
    LazyRow(contentPadding = PaddingValues(horizontal = Space.page), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        items(list, key = { it.vodKey }) { h ->
            val long = rememberHapticLong { onLongClick(h) }
            Column(Modifier.width(200.dp).combinedClickable(onClick = { onClick(h) }, onLongClick = long)) {
                Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(PosterShape)) {
                    Poster(h.pic, h.name, Modifier.fillMaxSize())
                    Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(36.dp)
                        .background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color.Transparent, Color(0x99000000)))))
                    if (h.duration > 0) Box(
                        Modifier.align(Alignment.BottomCenter).padding(horizontal = Space.s, vertical = Space.s).fillMaxWidth().height(3.dp)
                            .clip(CircleShape).background(Color(0x40FFFFFF))
                    ) {
                        Box(Modifier.fillMaxWidth((h.position.toFloat() / h.duration).coerceIn(0.02f, 1f)).height(3.dp).background(Accent))
                    }
                }
                Text(h.name, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = Space.xs))
                Text(
                    ContinueLabel.of(h.epIndex, h.epCount, h.position, h.duration),
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                    modifier = Modifier.padding(top = 2.dp),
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
        horizontalArrangement = Arrangement.spacedBy(Space.s),
        verticalArrangement = Arrangement.spacedBy(Space.m),
        contentPadding = PaddingValues(top = Space.s, bottom = Space.m),
        modifier = Modifier.fillMaxSize(),
    ) {
        items(list.size) { i -> val v = list[i]; VodCard(v, onClick = { onOpen(v) }) }
    }
}
