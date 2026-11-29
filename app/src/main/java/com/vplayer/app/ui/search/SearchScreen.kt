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

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SearchScreen(onBack: () -> Unit, onOpen: (Source, Vod) -> Unit) {
    val vm = appViewModel { SearchViewModel(it) }
    val history by vm.history.collectAsStateWithLifecycle()
    val st by vm.state.collectAsStateWithLifecycle()
    var input by rememberSaveable { mutableStateOf("") }
    var keyword by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf<String?>(null) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (keyword.isEmpty()) runCatching { focus.requestFocus() } }
    LaunchedEffect(keyword) { if (keyword.isNotBlank()) { filter = null; vm.search(keyword) } }
    val posterMenu = com.vplayer.app.ui.components.rememberPosterMenu()
    com.vplayer.app.ui.components.PosterMenuHost(posterMenu)

    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
            OutlinedTextField(
                value = input, onValueChange = { input = it },
                placeholder = { Text("搜索片名、演员（所有源一起搜）", fontSize = 13.sp) },
                singleLine = true,
                shape = RoundedCornerShape(20.dp),
                leadingIcon = { Icon(Icons.Default.Search, null) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { if (input.isNotBlank()) keyword = input.trim() }),
                colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Accent),
                modifier = Modifier.weight(1f).focusRequester(focus),
            )
            TextButton(onClick = { if (input.isNotBlank()) keyword = input.trim() }) { Text("搜索", color = Accent) }
        }
        if (keyword.isBlank()) {
            if (history.isNotEmpty()) {
                Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("搜索历史", fontSize = 14.sp, modifier = Modifier.weight(1f))
                    TextButton(onClick = { vm.clearHistory() }) { Text("清空", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    history.forEach { h -> Chip(h.keyword, false) { input = h.keyword; keyword = h.keyword } }
                }
            }
            return@Column
        }
        if (st.perSource.isEmpty()) { EmptyBox("还没有可用的数据源，先在 设置 → 源与解析 里添加"); return@Column }
        val doneN = st.perSource.count { it.done }
        Text(
            if (st.running) "正在搜索 ${st.perSource.size} 个源（已完成 $doneN）…" else "共 ${st.perSource.size} 个源，找到 ${st.results.size} 部",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp),
        )
        if (st.running) LinearProgressIndicator(
            progress = { doneN.toFloat() / st.perSource.size.coerceAtLeast(1) }, color = Accent,
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).height(2.dp),
        )
        // 按源筛选：每个 chip 带速度 / 条数，失败的标红
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 6.dp)) {
            item { Chip("全部 ${st.results.size}", filter == null) { filter = null } }
            items(st.perSource.sortedWith(compareBy({ !it.done }, { it.error != null }, { it.latencyMs })), key = { it.source.id }) { ps ->
                val label = ps.source.name + " · " + when {
                    !ps.done -> "搜索中"
                    ps.error != null -> ErrorMapper.map(ps.error).title
                    else -> "${ps.count} · ${ps.latencyMs}ms"
                }
                Chip(label, filter == ps.source.id) { if (ps.done && ps.error == null) filter = if (filter == ps.source.id) null else ps.source.id }
            }
        }
        val shown = if (filter == null) st.results else st.results.filter { m -> m.hits.any { it.source.id == filter } }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
            items(shown, key = { it.key + "|" + it.year + "|" + it.order }) { m ->
                val hits = if (filter == null) m.hits else m.hits.sortedBy { if (it.source.id == filter) 0 else 1 }
                MergedRow(m, hits, onLong = { h ->
                    posterMenu.show(com.vplayer.app.ui.components.PosterTarget(h.source.id, h.vod.id, h.vod.name, h.vod.pic.ifBlank { m.pic }, m.year, h.vod))
                }) { h -> onOpen(h.source, h.vod) }
            }
            if (st.running && shown.isEmpty()) items(4) { SkeletonRow() }
            if (!st.running && shown.isEmpty()) item { EmptyBox("没有找到「${st.keyword}」，换个关键字试试") }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun MergedRow(m: MergedVod, hits: List<SourceHit>, onLong: (SourceHit) -> Unit, onOpen: (SourceHit) -> Unit) {
    Row(Modifier.fillMaxWidth().combinedClickable(onClick = { onOpen(hits.first()) }, onLongClick = { onLong(hits.first()) }).padding(vertical = 8.dp)) {
        Poster(m.pic, m.title, Modifier.width(72.dp).height(100.dp).clip(RoundedCornerShape(8.dp)))
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(m.title, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val v = hits.first().vod
            val meta = listOf(m.year, v.typeName, v.area, v.remarks).filter { it.isNotBlank() }.joinToString(" · ")
            if (meta.isNotEmpty()) Text(meta, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${hits.size} 个源有这部，点源名直接打开", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                modifier = Modifier.padding(top = 2.dp))
            FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                hits.forEachIndexed { i, h -> SourceBadge(h, best = i == 0) { onOpen(h) } }
            }
        }
    }
}

/** 源徽标：源名 · 速度 · 集数 */
@Composable
fun SourceBadge(h: SourceHit, best: Boolean, onClick: () -> Unit) {
    val ms = h.latencyMs
    val color = when { ms < 0 -> Bad; ms < 800 -> Color(0xFF3ECF8E); ms < 2000 -> Color(0xFFE5B53A); else -> Color(0xFFFF8A5A) }
    Row(
        Modifier.clip(RoundedCornerShape(6.dp)).background(if (best) Accent.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onClick).padding(horizontal = 6.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(6.dp).clip(RoundedCornerShape(3.dp)).background(color))
        Text(" ${h.source.name} · ${if (ms >= 0) "${ms}ms" else "超时"}" + if (h.epCount > 0) " · ${h.epCount}集" else "",
            fontSize = 10.sp, color = if (best) Accent else MaterialTheme.colorScheme.onSurface, maxLines = 1)
    }
}

@Composable
private fun SkeletonRow() {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        SkeletonBlock(Modifier.width(72.dp).height(100.dp))
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            SkeletonBlock(Modifier.fillMaxWidth(0.6f).height(16.dp), 4.dp)
            SkeletonBlock(Modifier.padding(top = 8.dp).fillMaxWidth(0.4f).height(11.dp), 4.dp)
            SkeletonBlock(Modifier.padding(top = 10.dp).fillMaxWidth(0.8f).height(18.dp), 6.dp)
        }
    }
}
