package com.vplayer.app.ui.shuzhai

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ViewList
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vplayer.app.shuzhai.data.SzBook
import com.vplayer.app.ui.components.ScreenHeader
import com.vplayer.app.ui.components.Segmented
import com.vplayer.app.ui.components.container
import com.vplayer.app.ui.theme.Palette
import com.vplayer.app.ui.theme.Space
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 书斋要跨页面带的状态 */
object SzNav {
    var tab = 0
}

/** v1.7 书斋：书架 / 发现 / 图集 / 任务 */
@Composable
fun ShuzhaiScreen(onOpen: (String) -> Unit, onSettings: () -> Unit) {
    var tab by rememberSaveable { mutableIntStateOf(SzNav.tab) }
    val c = container()
    val tasks by c.shuzhai.engine.tasks.collectAsState()
    val active = tasks.count { it.active }
    Column(Modifier.fillMaxSize().padding(horizontal = Space.page)) {
        ScreenHeader("书斋") {
            IconButton(onClick = onSettings) { Icon(Icons.Outlined.Settings, "书斋设置") }
        }
        Segmented(listOf(0, 1, 2, 3), tab, { listOf("书架", "发现", "图集", if (active > 0) "任务 $active" else "任务")[it] }, { tab = it; SzNav.tab = it },
            modifier = Modifier.padding(top = 4.dp, bottom = 8.dp))
        when (tab) {
            0 -> ShelfPane(onOpen, onDiscover = { tab = 1; SzNav.tab = 1 })
            1 -> DiscoverPane(onOpen, onTasks = { tab = 3; SzNav.tab = 3 })
            2 -> GalleryPane(onOpen, onTasks = { tab = 3; SzNav.tab = 3 })
            else -> SzTaskList(Modifier.fillMaxSize())
        }
    }
}

private val FILTERS = listOf("全部", "在读", "未读", "读完", "小说", "漫画", "图集", "下载中")

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ShelfPane(onOpen: (String) -> Unit, onDiscover: () -> Unit) {
    val c = container()
    val sz = c.shuzhai
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val changes by sz.store.changes.collectAsState()
    val tasks by sz.engine.tasks.collectAsState()
    var books by remember { mutableStateOf(emptyList<SzBook>()) }
    var stats by remember { mutableStateOf<com.vplayer.app.shuzhai.data.SzStore.Stats?>(null) }
    val doneSum = tasks.sumOf { it.done }
    LaunchedEffect(changes, doneSum) {
        val (b, st) = withContext(Dispatchers.IO) { sz.store.books() to sz.store.stats() }
        books = b; stats = st
    }
    var filter by rememberSaveable { mutableStateOf("全部") }
    var sort by rememberSaveable { mutableIntStateOf(0) }
    var grid by rememberSaveable { mutableStateOf(true) }
    var q by rememberSaveable { mutableStateOf("") }
    var selecting by remember { mutableStateOf(false) }
    val selected = remember { androidx.compose.runtime.mutableStateListOf<String>() }
    var menuFor by remember { mutableStateOf<SzBook?>(null) }
    var renaming by remember { mutableStateOf<SzBook?>(null) }
    var exporting by remember { mutableStateOf<Pair<SzBook, String>?>(null) }
    var goalDialog by remember { mutableStateOf(false) }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            var ok = 0; val fails = ArrayList<String>()
            for (u in uris) runCatching {
                val name = queryName(ctx, u)
                ctx.contentResolver.openInputStream(u)?.let { sz.import(name, it) } ?: error("打不开文件")
                ok++
            }.onFailure { fails += it.message ?: "失败" }
            toast(ctx, if (fails.isEmpty()) "已导入 $ok 本" else "导入 $ok 本，${fails.size} 本失败：${fails.first()}")
        }
    }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val (b, fmt) = exporting ?: return@rememberLauncherForActivityResult
        exporting = null
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { ctx.contentResolver.openOutputStream(uri, "wt")?.use { sz.export(b, it, fmt) } } }
                .onSuccess { toast(ctx, "已导出") }.onFailure { toast(ctx, "导出失败：${it.message}") }
        }
    }

    val shown = books.filter { b ->
        when (filter) {
            "在读" -> b.lastRead > 0 && !b.finished; "未读" -> b.lastRead == 0L; "读完" -> b.finished
            "小说" -> !b.isComic; "漫画" -> b.isComic && !b.gallery; "图集" -> b.gallery; "下载中" -> b.downloading || b.pending > 0
            else -> true
        } && (q.isBlank() || b.title.contains(q, true) || b.author.contains(q, true))
    }.let { l -> when (sort) { 1 -> l.sortedBy { it.title }; 2 -> l.sortedByDescending { it.added }; else -> l } }

    Column(Modifier.fillMaxSize()) {
        stats?.let { s -> StatsCard(s) { goalDialog = true } }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(q, { q = it }, singleLine = true, placeholder = { Text("书架里找书名 / 作者") }, modifier = Modifier.weight(1f).height(52.dp),
                textStyle = MaterialTheme.typography.bodyMedium)
            IconButton(onClick = { grid = !grid }) { Icon(if (grid) Icons.AutoMirrored.Outlined.ViewList else Icons.Outlined.GridView, "切换显示") }
            IconButton(onClick = { importer.launch(arrayOf("text/plain", "application/epub+zip", "application/octet-stream")) }) { Icon(Icons.Outlined.FileOpen, "导入 TXT / EPUB") }
            IconButton(onClick = { val n = sz.engine.updateAll(); toast(ctx, if (n > 0) "已检查 $n 本连载" else "没有可追更的书") }) { Icon(Icons.Outlined.Sync, "全部追更") }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FILTERS.forEach { f -> Chip(f, filter == f) { filter = f } }
            Spacer(Modifier.width(8.dp))
            listOf("最近", "书名", "添加").forEachIndexed { i, s -> Chip(s, sort == i) { sort = i } }
        }
        if (selecting) Row(verticalAlignment = Alignment.CenterVertically) {
            Text("已选 ${selected.size} 本", modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
            TextButton(onClick = { selected.clear(); selected.addAll(shown.map { it.id }) }) { Text("全选") }
            TextButton(onClick = { scope.launch(Dispatchers.IO) { selected.toList().forEach { sz.delete(it) } }; selecting = false; selected.clear() }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            TextButton(onClick = { selecting = false; selected.clear() }) { Text("取消") }
        }
        if (shown.isEmpty()) {
            com.vplayer.app.ui.components.EmptyBox(if (books.isEmpty()) "书架是空的\n去「发现」搜书下载，或导入手机里的 TXT、EPUB" else "这一类没有书",
                actionText = if (books.isEmpty()) "去发现" else null, onAction = onDiscover)
            return@Column
        }
        val click: (SzBook) -> Unit = { b -> if (selecting) { if (b.id in selected) selected.remove(b.id) else selected.add(b.id) } else onOpen(b.id) }
        val long: (SzBook) -> Unit = { b -> menuFor = b }
        if (grid) LazyVerticalGrid(GridCells.Adaptive(104.dp), Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            items(shown, key = { it.id }) { b ->
                Column(Modifier.combinedClickable(onClick = { click(b) }, onLongClick = { long(b) })) {
                    Box {
                        SzCover(b.title, Modifier.fillMaxWidth(), file = sz.store.coverFile(b.id), version = b.cover)
                        if (selecting) Icon(Icons.Outlined.CheckCircle, null, Modifier.align(Alignment.TopEnd).padding(4.dp),
                            tint = if (b.id in selected) Palette.Amber else Palette.TextHi.copy(alpha = 0.6f))
                        Badges(b, Modifier.align(Alignment.TopStart))
                    }
                    Text(b.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
                    Text(progressLabel(b), maxLines = 1, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            item(span = { GridItemSpan(maxLineSpan) }) { Spacer(Modifier.height(24.dp)) }
        } else LazyColumn(Modifier.fillMaxSize()) {
            items(shown, key = { it.id }) { b ->
                Row(Modifier.fillMaxWidth().combinedClickable(onClick = { click(b) }, onLongClick = { long(b) }).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    SzCover(b.title, Modifier.width(52.dp), file = sz.store.coverFile(b.id), version = b.cover)
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(b.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                        Text(listOfNotNull(b.author.ifEmpty { null }, b.source?.siteName, "${b.chapters} ${if (b.isComic) "话" else "章"}").joinToString(" · "),
                            maxLines = 1, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(progressLabel(b), maxLines = 1, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (b.downloading || b.pending > 0) LinearProgressIndicator(
                            progress = { if (b.chapters > 0) (b.chapters - b.pending).toFloat() / b.chapters else 0f }, color = Palette.Amber,
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp).height(2.dp), strokeCap = StrokeCap.Round)
                    }
                    if (selecting) Icon(Icons.Outlined.CheckCircle, null, tint = if (b.id in selected) Palette.Amber else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }

    menuFor?.let { b ->
        AlertDialog(onDismissRequest = { menuFor = null }, confirmButton = {}, dismissButton = { TextButton(onClick = { menuFor = null }) { Text("关闭") } },
            title = { Text(b.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = {
                Column {
                    if (b.intro.isNotBlank()) Text(b.intro, maxLines = 4, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 8.dp))
                    MenuItem("开始阅读") { menuFor = null; onOpen(b.id) }
                    if (b.source != null && !b.gallery) MenuItem("检查更新") { menuFor = null; runCatching { sz.engine.updateBook(b.id) }.onSuccess { toast(ctx, "已加入追更") }.onFailure { toast(ctx, it.message ?: "") } }
                    MenuItem(if (b.finished) "标记为未读完" else "标记为读完") { menuFor = null; sz.store.update(b.id, "finished" to !b.finished) }
                    MenuItem("重命名") { menuFor = null; renaming = b }
                    if (b.isComic) MenuItem("导出图片 ZIP") { menuFor = null; exporting = b to "zip"; exporter.launch(sz.exportName(b, "zip")) }
                    else {
                        MenuItem("导出 EPUB") { menuFor = null; exporting = b to "epub"; exporter.launch(sz.exportName(b, "epub")) }
                        MenuItem("导出 TXT") { menuFor = null; exporting = b to "txt"; exporter.launch(sz.exportName(b, "txt")) }
                    }
                    if (sz.settings.value.exportTree.isNotBlank()) MenuItem("另存到「${sz.settings.value.exportTreeName.ifEmpty { "保存位置" }}」") {
                        menuFor = null; scope.launch { runCatching { sz.exportToTree(b.id) }.onSuccess { toast(ctx, "已另存") }.onFailure { toast(ctx, "另存失败：${it.message}") } }
                    }
                    if (b.source != null && !b.gallery) MenuItem("封面重新获取") { menuFor = null; scope.launch(Dispatchers.IO) {
                        val p = runCatching { sz.engine.workInfo(com.vplayer.app.shuzhai.site.Sites.get(b.source.site), b.source.wid, true) }.getOrNull()
                        sz.engine.fetchCover(b.id, p?.cover, com.vplayer.app.shuzhai.site.Sites.find(b.source.site))
                    } }
                    MenuItem("多选") { menuFor = null; selecting = true; selected.clear(); selected.add(b.id) }
                    MenuItem("删除", danger = true) { menuFor = null; scope.launch(Dispatchers.IO) { sz.delete(b.id) } }
                }
            })
    }
    renaming?.let { b ->
        var t by remember { mutableStateOf(b.title) }
        var a by remember { mutableStateOf(b.author) }
        AlertDialog(onDismissRequest = { renaming = null }, title = { Text("重命名") },
            text = { Column { OutlinedTextField(t, { t = it }, label = { Text("书名") }, singleLine = true); OutlinedTextField(a, { a = it }, label = { Text("作者") }, singleLine = true) } },
            confirmButton = { TextButton(onClick = { sz.store.update(b.id, "title" to t.trim().take(60).ifEmpty { b.title }, "author" to a.trim().take(30)); renaming = null }) { Text("保存") } },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("取消") } })
    }
    if (goalDialog) {
        var g by remember { mutableStateOf((stats?.goal ?: 30).toString()) }
        AlertDialog(onDismissRequest = { goalDialog = false }, title = { Text("每日阅读目标（分钟）") },
            text = { OutlinedTextField(g, { g = it.filter(Char::isDigit).take(3) }, singleLine = true) },
            confirmButton = { TextButton(onClick = { sz.store.kvSet("goal", (g.toIntOrNull() ?: 30).coerceIn(5, 600).toString()); sz.store.touch(); goalDialog = false }) { Text("保存") } },
            dismissButton = { TextButton(onClick = { goalDialog = false }) { Text("取消") } })
    }
}

@Composable
private fun StatsCard(s: com.vplayer.app.shuzhai.data.SzStore.Stats, onGoal: () -> Unit) {
    val todayMin = s.today / 60
    Row(Modifier.fillMaxWidth().padding(bottom = 8.dp).clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceContainer)
        .clickable(onClick = onGoal).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(contentAlignment = Alignment.Center) {
            androidx.compose.material3.CircularProgressIndicator(progress = { (todayMin.toFloat() / s.goal).coerceIn(0f, 1f) }, modifier = Modifier.size(46.dp),
                color = Palette.Amber, trackColor = MaterialTheme.colorScheme.surfaceContainerHighest, strokeWidth = 4.dp, strokeCap = StrokeCap.Round)
            Text("$todayMin", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
        }
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text("今日 $todayMin / ${s.goal} 分钟", style = MaterialTheme.typography.bodyMedium)
            Text("连续 ${s.streak} 天 · 累计 ${minutesText(s.totalSecs)}" + if (s.speed > 0) " · ${s.speed} 字/分" else "",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val max = (s.week.maxOfOrNull { it.second } ?: 0).coerceAtLeast(60)
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(3.dp), modifier = Modifier.height(34.dp)) {
            s.week.forEach { (_, secs) ->
                Box(Modifier.width(6.dp).height((4 + 30f * secs / max).dp).clip(RoundedCornerShape(3.dp))
                    .background(if (secs > 0) Palette.Amber else MaterialTheme.colorScheme.surfaceContainerHighest))
            }
        }
    }
}

@Composable
private fun Badges(b: SzBook, modifier: Modifier) {
    val t = when { b.downloading || b.pending > 0 -> "下载中"; b.gallery -> "图集"; b.isComic -> "漫画"; else -> null } ?: return
    Text(t, style = MaterialTheme.typography.labelSmall, color = Palette.AmberInk,
        modifier = modifier.padding(4.dp).clip(RoundedCornerShape(4.dp)).background(Palette.Amber).padding(horizontal = 4.dp, vertical = 1.dp))
}

fun progressLabel(b: SzBook): String = when {
    b.finished -> "已读完"
    b.lastRead == 0L -> if (b.pending > 0) "未读 · 还有 ${b.pending} ${if (b.isComic) "话" else "章"}在下载" else "未读"
    else -> "${(b.readFrac * 100).toInt()}% · 第 ${b.progCh + 1}/${b.chapters} ${if (b.isComic) "话" else "章"}"
}

@Composable
fun Chip(text: String, on: Boolean, onClick: () -> Unit) {
    Text(text, style = MaterialTheme.typography.labelMedium, maxLines = 1,
        color = if (on) Palette.AmberInk else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.clip(CircleShape).background(if (on) Palette.Amber else MaterialTheme.colorScheme.surfaceContainerHigh)
            .border(0.dp, Palette.Amber, CircleShape).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 6.dp))
}

@Composable
fun MenuItem(text: String, danger: Boolean = false, onClick: () -> Unit) {
    Text(text, style = MaterialTheme.typography.bodyLarge, color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick).padding(vertical = 11.dp, horizontal = 4.dp))
}

fun queryName(ctx: android.content.Context, u: android.net.Uri): String =
    runCatching {
        ctx.contentResolver.query(u, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull() ?: u.lastPathSegment ?: "book.txt"

