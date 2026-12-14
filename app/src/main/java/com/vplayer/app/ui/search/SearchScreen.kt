package com.vplayer.app.ui.search

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.vplayer.app.AppContainer
import com.vplayer.app.data.cms.AggregateSearch
import com.vplayer.app.data.cms.MergedVod
import com.vplayer.app.data.cms.SearchEvent
import com.vplayer.app.data.cms.SearchMerger
import com.vplayer.app.data.cms.SourceHit
import com.vplayer.app.data.cms.SourceSearchState
import com.vplayer.app.data.db.SearchHistoryEntity
import com.vplayer.app.data.model.Source
import com.vplayer.app.data.model.Vod
import com.vplayer.app.ui.category.Chip
import com.vplayer.app.ui.components.EmptyBox
import com.vplayer.app.ui.components.Poster
import com.vplayer.app.ui.components.SkeletonBlock
import com.vplayer.app.ui.components.appViewModel
import com.vplayer.app.ui.theme.Accent
import com.vplayer.app.ui.theme.Bad
import com.vplayer.app.util.AppLog
import com.vplayer.app.util.ErrorMapper
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.NorthWest
import androidx.compose.material.icons.outlined.Search
import androidx.compose.ui.graphics.SolidColor
import com.vplayer.app.ui.components.ScreenHeader
import com.vplayer.app.ui.components.SkeletonCard
import com.vplayer.app.ui.components.TextAction
import com.vplayer.app.ui.components.VodCard
import com.vplayer.app.ui.components.hairlineBottom
import com.vplayer.app.ui.theme.ControlShape
import com.vplayer.app.ui.theme.Ok
import com.vplayer.app.ui.theme.Space
import com.vplayer.app.ui.theme.Warn
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class AggState(
    val keyword: String = "",
    val running: Boolean = false,
    val results: List<MergedVod> = emptyList(),
    val perSource: List<SourceSearchState> = emptyList(),
)

/**
 * v1.3 聚合搜索：同时搜所有启用的源（最多 6 个并发、每个源 10 秒超时），结果边到边显示；
 * 按 归一化片名 + 年份 合并，每部片显示各源的速度和集数；可按源筛选。
 */
class SearchViewModel(val c: AppContainer) : ViewModel() {
    val history = c.db.searchDao().observe().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    private val _state = MutableStateFlow(AggState())
    val state: StateFlow<AggState> = _state
    private var job: Job? = null

    fun search(keyword: String) {
        val kw = keyword.trim()
        if (kw.isEmpty()) return
        if (kw == _state.value.keyword && (_state.value.running || _state.value.results.isNotEmpty())) return
        job?.cancel()
        viewModelScope.launch { c.db.searchDao().put(SearchHistoryEntity(kw, System.currentTimeMillis())) }
        val sources = c.sources.sources.value.map { it.source }
        val merger = SearchMerger(kw)
        _state.value = AggState(kw, running = sources.isNotEmpty(), perSource = sources.map { SourceSearchState(it) })
        job = viewModelScope.launch {
            AggregateSearch.run(sources, kw) { s, k -> c.cms.search(s, k).list }.collect { ev ->
                when (ev) {
                    is SearchEvent.Started -> {}
                    is SearchEvent.Done -> {
                        val merged = merger.add(ev.source, ev.list, ev.latencyMs)
                        update(ev.source) { it.copy(done = true, latencyMs = ev.latencyMs, count = ev.list.size) }
                        _state.value = _state.value.copy(results = merged)
                    }
                    is SearchEvent.Failed -> {
                        AppLog.w("search", "「${ev.source.name}」搜索失败：${ErrorMapper.describe(ev.error)}")
                        update(ev.source) { it.copy(done = true, latencyMs = -1, error = ev.error) }
                    }
                }
            }
            _state.value = _state.value.copy(running = false)
        }
    }

    private fun update(s: Source, f: (SourceSearchState) -> SourceSearchState) {
        _state.value = _state.value.copy(perSource = _state.value.perSource.map { if (it.source.id == s.id) f(it) else it })
    }

    fun clearHistory() = viewModelScope.launch { c.db.searchDao().clear() }
}

/**
 * v1.5 搜索：大输入框 + 最近搜索 + 海报网格结果。点海报打开最快的源，长按可收藏 / 下载 / 换源。
 * 作为底部导航的一页时 [onBack] 为空。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SearchScreen(onBack: (() -> Unit)?, onOpen: (Source, Vod) -> Unit, initialQuery: String = "", headerExtra: (@Composable () -> Unit)? = null) {
    val vm = appViewModel { SearchViewModel(it) }
    val history by vm.history.collectAsStateWithLifecycle()
    val st by vm.state.collectAsStateWithLifecycle()
    var input by rememberSaveable { mutableStateOf(initialQuery) }
    var keyword by rememberSaveable { mutableStateOf(initialQuery) }
    var filter by rememberSaveable { mutableStateOf<String?>(null) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (keyword.isEmpty() && onBack != null) runCatching { focus.requestFocus() } }
    LaunchedEffect(keyword) { if (keyword.isNotBlank()) { filter = null; vm.search(keyword) } }
    val posterMenu = com.vplayer.app.ui.components.rememberPosterMenu()
    com.vplayer.app.ui.components.PosterMenuHost(posterMenu)
    val submit = { if (input.isNotBlank()) keyword = input.trim() }

    Column(Modifier.fillMaxSize().padding(horizontal = Space.page)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) IconButton(onClick = onBack, modifier = Modifier.padding(end = 4.dp)) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
            ScreenHeader("搜索", Modifier.weight(1f))
        }
        // v1.6 视频 / 小说 / 漫画 / 书架 分段（视频搜索本身不变）
        headerExtra?.invoke()
        // 大输入框：灰底、无描边
        Row(
            Modifier.fillMaxWidth().padding(top = Space.xs).height(52.dp).clip(ControlShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(horizontal = Space.m),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.Search, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Box(Modifier.weight(1f).padding(horizontal = Space.s)) {
                if (input.isEmpty()) Text("片名、演员", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                BasicTextField(
                    value = input, onValueChange = { input = it }, singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(Accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { submit() }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                )
            }
            if (input.isNotEmpty()) Icon(Icons.Outlined.Cancel, "清除", Modifier.size(20.dp).clip(CircleShape)
                .clickable { input = ""; keyword = ""; runCatching { focus.requestFocus() } }, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (keyword.isBlank()) {
            if (history.isNotEmpty()) {
                Row(Modifier.fillMaxWidth().padding(top = Space.l, bottom = Space.xs), verticalAlignment = Alignment.CenterVertically) {
                    Text("最近搜索", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    TextAction("清除", color = MaterialTheme.colorScheme.onSurfaceVariant) { vm.clearHistory() }
                }
                LazyColumn {
                    items(history.take(12), key = { it.keyword }) { h ->
                        Row(
                            Modifier.fillMaxWidth().clickable { input = h.keyword; keyword = h.keyword }
                                .hairlineBottom(MaterialTheme.colorScheme.outline).padding(vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Outlined.History, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(h.keyword, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = Space.m).weight(1f),
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Icon(Icons.Outlined.NorthWest, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f))
                        }
                    }
                }
            } else EmptyBox("搜索所有源", icon = Icons.Outlined.Search)
            return@Column
        }
        if (st.perSource.isEmpty()) { EmptyBox("还没有可用的源"); return@Column }
        val doneN = st.perSource.count { it.done }
        Text(
            if (st.running) "正在搜索 $doneN / ${st.perSource.size} 个源" else "${st.results.size} 个结果 · ${st.perSource.size} 个源",
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Space.m),
        )
        if (st.running) LinearProgressIndicator(
            progress = { doneN.toFloat() / st.perSource.size.coerceAtLeast(1) }, color = Accent, trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.fillMaxWidth().padding(top = Space.xs).height(2.dp),
        )
        // 按源筛选
        LazyRow(horizontalArrangement = Arrangement.spacedBy(Space.xs), modifier = Modifier.padding(vertical = Space.s)) {
            item { Chip("全部", filter == null) { filter = null } }
            items(st.perSource.sortedWith(compareBy({ !it.done }, { it.error != null }, { it.latencyMs })), key = { it.source.id }) { ps ->
                val label = ps.source.name + when {
                    !ps.done -> " · …"
                    ps.error != null -> " · 失败"
                    else -> " ${ps.count}"
                }
                Chip(label, filter == ps.source.id) { if (ps.done && ps.error == null) filter = if (filter == ps.source.id) null else ps.source.id }
            }
        }
        val shown = if (filter == null) st.results else st.results.filter { m -> m.hits.any { it.source.id == filter } }
        LazyVerticalGrid(
            columns = GridCells.Fixed(3), modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(Space.s), verticalArrangement = Arrangement.spacedBy(Space.m),
            contentPadding = PaddingValues(top = Space.xs, bottom = Space.l),
        ) {
            items(shown, key = { it.key + "|" + it.year + "|" + it.order }) { m ->
                val hits = if (filter == null) m.hits else m.hits.sortedBy { if (it.source.id == filter) 0 else 1 }
                val h = hits.first()
                val v = h.vod.copy(name = m.title, pic = h.vod.pic.ifBlank { m.pic })
                VodCard(
                    v, onClick = { onOpen(h.source, h.vod) },
                    onLongClick = { posterMenu.show(com.vplayer.app.ui.components.PosterTarget(h.source.id, h.vod.id, h.vod.name, v.pic, m.year, h.vod)) },
                    badge = if (hits.size > 1) "${hits.size} 源" else null,
                    subtitle = listOf(m.year, h.source.name).filter { it.isNotBlank() }.joinToString(" · "),
                )
            }
            if (st.running && shown.isEmpty()) items(6) { SkeletonCard() }
            if (!st.running && shown.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { EmptyBox("没有找到「${st.keyword}」") }
        }
    }
}

/** 源徽标：源名 · 速度 · 集数（换源面板用） */
@Composable
fun SourceBadge(h: SourceHit, best: Boolean, onClick: () -> Unit) {
    val ms = h.latencyMs
    val color = when { ms < 0 -> Bad; ms < 800 -> Ok; ms < 2000 -> Warn; else -> Bad.copy(alpha = 0.8f) }
    Row(
        Modifier.clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(color))
        Text(" ${h.source.name} · ${if (ms >= 0) "${ms}ms" else "超时"}" + if (h.epCount > 0) " · ${h.epCount}集" else "",
            style = MaterialTheme.typography.labelSmall, color = if (best) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
}
