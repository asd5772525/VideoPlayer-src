package com.vplayer.app.ui.shuzhai

import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vplayer.app.shuzhai.engine.Preview
import com.vplayer.app.shuzhai.site.Hit
import com.vplayer.app.shuzhai.site.Site
import com.vplayer.app.shuzhai.site.Sites
import com.vplayer.app.ui.components.PrimaryButton
import com.vplayer.app.ui.components.SecondaryButton
import com.vplayer.app.ui.components.container
import com.vplayer.app.ui.theme.Palette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private data class SiteHits(val site: Site, val hits: List<Hit>, val error: String?)

/** 发现：选站点（或全部站点）→ 输入书名搜索，或粘贴作品网址（可多行，一行一个）直接下载 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiscoverPane(onOpen: (String) -> Unit, onTasks: () -> Unit) {
    val sz = container().shuzhai
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var kind by rememberSaveable { mutableStateOf("novel") }
    var sid by rememberSaveable { mutableStateOf("all") }
    var input by rememberSaveable { mutableStateOf("") }
    var range by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val results = remember { mutableStateListOf<SiteHits>() }
    var preview by remember { mutableStateOf<Preview?>(null) }
    var loadingPreview by remember { mutableStateOf(false) }
    val sites = if (kind == "novel") Sites.novel else Sites.comic
    val isUrl = input.lines().any { Regex("^\\s*https?://", RegexOption.IGNORE_CASE).containsMatchIn(it) }

    fun openPreview(site: Site, wid: String?, text: String) {
        loadingPreview = true
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { sz.engine.preview(site.id, text, wid) } }
                .onSuccess { preview = it }.onFailure { toast(ctx, it.message ?: "加载失败") }
            loadingPreview = false
        }
    }

    fun go() {
        val text = input.trim()
        if (text.isEmpty()) return
        if (isUrl) {
            val lines = text.lines().filter { it.isNotBlank() }
            if (lines.size == 1) {
                val s = Sites.forUrl(lines[0].trim()) ?: run { toast(ctx, "没认出这是哪个站点的作品网址"); return }
                openPreview(s, s.idFromUrl(lines[0].trim()), lines[0].trim()); return
            }
            val (ok, bad) = sz.engine.addLines(sid, text, range)
            toast(ctx, "已加入 ${ok.size} 个下载" + if (bad.isNotEmpty()) "，${bad.size} 个失败：${bad.first()}" else "")
            if (ok.isNotEmpty()) { input = ""; onTasks() }
            return
        }
        busy = true; results.clear()
        val targets = if (sid == "all") sites.filter { it.id != "kanunu" } else listOf(Sites.get(sid))
        scope.launch {
            val out = targets.map { s ->
                async(Dispatchers.IO) {
                    val r = withTimeoutOrNull(25_000) { runCatching { sz.engine.search(s, text) } }
                    when {
                        r == null -> SiteHits(s, emptyList(), "超时")
                        r.isSuccess -> SiteHits(s, r.getOrThrow(), null)
                        else -> SiteHits(s, emptyList(), r.exceptionOrNull()?.message)
                    }
                }
            }
            out.forEach { d -> d.await().let { if (it.hits.isNotEmpty() || targets.size == 1) results.add(it) } }
            out.awaitAll()
            busy = false
            if (results.isEmpty()) toast(ctx, "没有搜到「$text」")
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Chip("小说", kind == "novel") { kind = "novel"; sid = "all"; results.clear() }
            Spacer(Modifier.width(6.dp))
            Chip("漫画", kind == "comic") { kind = "comic"; sid = "all"; results.clear() }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Chip("全部站点", sid == "all") { sid = "all" }
            sites.forEach { s -> Chip(s.name + if (s.cookie().isNotEmpty()) " ·已登录" else "", sid == s.id) { sid = s.id } }
        }
        Sites.find(sid)?.note?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        OutlinedTextField(input, { input = it }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp), maxLines = 5,
            placeholder = { Text("书名 / 作者，或粘贴作品网址（多个网址一行一个，直接下载）") },
            keyboardOptions = KeyboardOptions(imeAction = if (input.contains('\n')) ImeAction.Default else ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { go() }))
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
            OutlinedTextField(range, { range = it }, singleLine = true, modifier = Modifier.weight(1f), label = { Text("章节范围（可空）") },
                placeholder = { Text("1-50、100-、last10") })
            Spacer(Modifier.width(8.dp))
            PrimaryButton(if (isUrl) (if (input.lines().count { it.isNotBlank() } > 1) "全部下载" else "打开") else "搜索", enabled = !busy && input.isNotBlank()) { go() }
        }
        if (busy || loadingPreview) Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Palette.Amber)
            Text(if (busy) "  正在搜索…" else "  正在读取目录…", style = MaterialTheme.typography.labelMedium)
        }
        LazyColumn(Modifier.fillMaxSize().padding(top = 6.dp)) {
            // 还没搜：列出这一类的内置站点，点一下只搜这个站；也提示能直接粘网址
            if (results.isEmpty() && !busy) {
                item(key = "tip") {
                    Text("内置站点 · 点选只搜这一个；也可以直接粘贴这些站的作品网址", style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 10.dp, bottom = 6.dp))
                }
                items(sites, key = { "s-" + it.id }) { s ->
                    val on = sid == s.id
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(14.dp))
                        .background(if (on) Palette.Amber.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceContainer)
                        .clickable { sid = if (on) "all" else s.id }.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(Palette.Amber.copy(alpha = 0.18f)), contentAlignment = Alignment.Center) {
                            Text(s.name.take(1), color = Palette.Amber, style = MaterialTheme.typography.titleSmall)
                        }
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Text(s.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
                            Text(s.note.ifBlank { s.base.removePrefix("https://").removePrefix("http://").trimEnd('/') }, style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (s.id == "kanunu") Text("只认网址", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        else if (on) Text("只搜这个", style = MaterialTheme.typography.labelSmall, color = Palette.Amber)
                    }
                }
            }
            results.forEach { r ->
                item(key = "h-" + r.site.id) {
                    Text(r.site.name + (r.error?.let { " · $it" } ?: " · ${r.hits.size} 个"), style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
                }
                items(r.hits, key = { r.site.id + "/" + it.id }) { h ->
                    Row(Modifier.fillMaxWidth().clickable { openPreview(r.site, h.id, h.title) }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        SzCover(h.title, Modifier.width(44.dp), url = h.cover, referer = r.site.base)
                        Column(Modifier.weight(1f).padding(start = 10.dp)) {
                            Text(h.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                            if (h.author.isNotBlank()) Text(h.author, maxLines = 1, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }

    preview?.let { p ->
        ModalBottomSheet(onDismissRequest = { preview = null }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MaterialTheme.colorScheme.surfaceContainer) {
            PreviewSheet(p, range, onOpen = { id -> preview = null; onOpen(id) }, onDownload = { rng ->
                runCatching { sz.engine.add(p.site.id, p.work.title, rng, p.wid, p.work.title) }
                    .onSuccess { toast(ctx, "已加入下载，正文边下边进书架"); preview = null; onTasks() }
                    .onFailure { toast(ctx, it.message ?: "加入失败") }
            })
        }
    }
}

@Composable
fun PreviewSheet(p: Preview, range0: String, onOpen: (String) -> Unit, onDownload: (String) -> Unit) {
    var range by remember { mutableStateOf(range0) }
    var showAll by remember { mutableStateOf(false) }
    val w = p.work
    Column(Modifier.fillMaxWidth().heightIn(max = 640.dp).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
        Row {
            SzCover(w.title, Modifier.width(96.dp), url = w.cover, referer = p.site.imgReferer ?: p.site.base)
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(w.title, style = MaterialTheme.typography.titleMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                if (w.author.isNotBlank()) Text(w.author, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("${p.site.name} · 共 ${w.chapters.size} ${if (p.site.type == Site.TYPE_NOVEL) "章" else "话"}" +
                    w.chapters.count { it.locked }.let { if (it > 0) " · $it 付费" else "" }, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp))
                if (p.inShelf != null) Text("已在书架，下载只会补新章节", style = MaterialTheme.typography.labelSmall, color = Palette.Amber, modifier = Modifier.padding(top = 4.dp))
            }
        }
        if (w.description.isNotBlank()) Text(w.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 10.dp), maxLines = 6, overflow = TextOverflow.Ellipsis)
        OutlinedTextField(range, { range = it }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 10.dp), label = { Text("章节范围（空 = 全部）") },
            placeholder = { Text("1-50、100-、last10、1-5,20-30") })
        Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PrimaryButton("下载到书架", modifier = Modifier.weight(1f)) { onDownload(range) }
            if (p.inShelf != null) SecondaryButton("继续阅读", modifier = Modifier.weight(1f)) { onOpen(p.inShelf) }
        }
        Text("目录", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 14.dp, bottom = 4.dp))
        val list = if (showAll) w.chapters else w.chapters.take(30)
        list.forEachIndexed { i, ch ->
            Text("${i + 1}. ${ch.fullTitle}" + if (ch.locked) "  🔒" else "", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(vertical = 3.dp))
        }
        if (!showAll && w.chapters.size > 30) TextButton(onClick = { showAll = true }) { Text("展开全部 ${w.chapters.size} 章") }
        Spacer(Modifier.height(8.dp))
    }
}
