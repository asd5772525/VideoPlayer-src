package com.vplayer.app.ui.switcher

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vplayer.app.AppContainer
import com.vplayer.app.data.cms.AggregateSearch
import com.vplayer.app.data.cms.SearchEvent
import com.vplayer.app.data.cms.SearchMerger
import com.vplayer.app.data.cms.SourceHit
import com.vplayer.app.ui.components.container
import com.vplayer.app.ui.theme.Accent
import com.vplayer.app.ui.theme.Bad
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/** 在其它源里找同名片：边搜边推送（按速度排序），最后一次推送时 done=true */
fun findAlternatives(c: AppContainer, title: String, year: String, excludeSourceId: String): Flow<Pair<List<SourceHit>, Boolean>> = flow {
    val sources = c.sources.sources.value.map { it.source }.filter { it.id != excludeSourceId }
    if (sources.isEmpty() || title.isBlank()) { emit(emptyList<SourceHit>() to true); return@flow }
    val merger = SearchMerger(title)
    var total = 0
    AggregateSearch.run(sources, title) { s, k -> c.cms.search(s, k).list }.collect { ev ->
        when (ev) {
            is SearchEvent.Done -> { merger.add(ev.source, ev.list, ev.latencyMs); total++ }
            is SearchEvent.Failed -> total++
            else -> {}
        }
        if (ev !is SearchEvent.Started) emit(AggregateSearch.alternatives(merger.result(), title, year, excludeSourceId) to (total >= sources.size))
    }
}

/** 「换源」面板：列出其它源里的同一部片，最快的在上面 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SwitchSourceSheet(title: String, year: String, currentSourceId: String, currentEpCount: Int, onDismiss: () -> Unit, onPick: (SourceHit) -> Unit) {
    val c = container()
    var hits by remember { mutableStateOf<List<SourceHit>>(emptyList()) }
    var done by remember { mutableStateOf(false) }
    LaunchedEffect(title, currentSourceId) {
        findAlternatives(c, title, year, currentSourceId).collect { (l, d) -> hits = l; done = d }
    }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("换源 · $title", fontWeight = FontWeight.Bold, fontSize = 16.sp, modifier = Modifier.weight(1f))
                if (!done) CircularProgressIndicator(Modifier.size(16.dp), color = Accent, strokeWidth = 2.dp)
            }
            Text("在其它源里找同名的片，按速度排序；集数相同时保留当前集和进度", fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp, bottom = 8.dp))
            if (done && hits.isEmpty()) Text("其它源里没有找到这部片", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 24.dp))
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                items(hits, key = { it.source.id + "|" + it.vod.id }) { h ->
                    val ms = h.latencyMs
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant).clickable { onPick(h) }.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(8.dp).clip(RoundedCornerShape(4.dp)).background(if (ms < 0) Bad else if (ms < 800) Color(0xFF3ECF8E) else Color(0xFFE5B53A)))
                        Column(Modifier.weight(1f).padding(start = 10.dp)) {
                            Text(h.source.name, fontSize = 14.sp)
                            Text(listOf(h.vod.name, h.vod.remarks, "${h.vod.lines.size} 条线路").filter { it.isNotBlank() }.joinToString(" · "),
                                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text("${ms}ms", fontSize = 12.sp, color = Accent)
                            Text("${h.epCount} 集" + if (currentEpCount > 0 && h.epCount == currentEpCount) " · 可续播" else "", fontSize = 10.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}
