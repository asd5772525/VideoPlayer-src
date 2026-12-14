package com.vplayer.app.ui.book

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.RssFeed
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SortByAlpha
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vplayer.app.book.db.BookEntity
import com.vplayer.app.ui.components.Group
import com.vplayer.app.ui.components.OptionRow
import com.vplayer.app.ui.components.PrimaryButton
import com.vplayer.app.ui.components.ScreenHeader
import com.vplayer.app.ui.components.SecondaryButton
import com.vplayer.app.ui.components.Segmented
import com.vplayer.app.ui.components.container
import com.vplayer.app.ui.theme.Accent
import com.vplayer.app.ui.theme.Space
import kotlinx.coroutines.launch

/** 导入用的文件类型（部分文件管理器给 .cbz / .epub 报 octet-stream，所以也带上 octet-stream 和通配） */
val BOOK_MIME = arrayOf("text/plain", "application/epub+zip", "application/zip", "application/x-zip-compressed", "application/x-cbz",
    "application/vnd.comicbook+zip", "application/octet-stream", "*/*")

/**
 * v1.6 书架：小说 / 漫画两页；最近 / 书名排序；长按：详情、重命名、缓存、导出、删除。
 * 空书架给两个明确的下一步：导入本地、添加书源。
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun ShelfScreen(
    onOpen: (BookEntity) -> Unit,
    onExplore: () -> Unit,
    onSources: () -> Unit,
    onSearch: () -> Unit,
    onDetail: (BookEntity) -> Unit = {},
    onRss: () -> Unit = {},
) {
    val c = container()
    val m = c.books
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val cfg by m.prefs.state.collectAsState()
    val all by m.repo.shelf.collectAsState(initial = null)
    val sources by m.sources.sources.collectAsState(initial = emptyList())
    var importing by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf<BookEntity?>(null) }
    var rename by remember { mutableStateOf<BookEntity?>(null) }
    var exportTarget by remember { mutableStateOf<Pair<BookEntity, Boolean>?>(null) }
    var refreshing by remember { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            var ok = 0; val fails = ArrayList<String>()
            uris.forEachIndexed { i, u ->
                importing = "正在导入 ${i + 1} / ${uris.size}"
                runCatching { m.repo.importUri(u) }.onSuccess { ok++ }.onFailure { fails += (it.message ?: "失败") }
            }
            importing = null
            Toast.makeText(ctx, if (fails.isEmpty()) "已导入 $ok 本" else "导入 $ok 本，${fails.size} 本失败：${fails.first()}", Toast.LENGTH_LONG).show()
        }
    }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        val t = exportTarget ?: return@rememberLauncherForActivityResult
        exportTarget = null
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val r = runCatching { ctx.contentResolver.openOutputStream(uri)!!.use { m.repo.export(t.first, it, t.second) } }
            Toast.makeText(ctx, r.fold({ if (it > 0) "已导出，$it 章还没缓存" else "已导出" }, { "导出失败：${it.message}" }), Toast.LENGTH_LONG).show()
        }
    }

    val comicTab = cfg.shelfTab == 1
    val books = (all ?: emptyList()).filter { it.comic == comicTab }.let { l ->
        if (cfg.shelfSort == 1) l.sortedBy { it.title } else l
    }

    Column(Modifier.fillMaxSize().padding(horizontal = Space.page)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ScreenHeader("书架", Modifier.weight(1f))
            IconButton(onClick = onRss) { Icon(Icons.Outlined.RssFeed, "订阅") }
            IconButton(onClick = onExplore) { Icon(Icons.Outlined.Explore, "发现") }
            IconButton(onClick = { picker.launch(BOOK_MIME) }) { Icon(Icons.Outlined.Add, "导入") }
            IconButton(onClick = {
                if (!refreshing) scope.launch {
                    refreshing = true
                    val n = runCatching { m.repo.refreshAll() }.getOrDefault(0)
                    refreshing = false
                    Toast.makeText(ctx, if (n > 0) "$n 章更新" else "没有更新", Toast.LENGTH_SHORT).show()
                }
            }) {
                if (refreshing) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Accent)
                else Icon(Icons.Outlined.Refresh, "检查更新")
            }
            IconButton(onClick = { m.prefs.update { it.copy(shelfSort = if (it.shelfSort == 0) 1 else 0) } }) {
                Icon(if (cfg.shelfSort == 0) Icons.Outlined.Schedule else Icons.Outlined.SortByAlpha, if (cfg.shelfSort == 0) "按最近" else "按书名")
            }
        }
        Segmented(listOf(0, 1), cfg.shelfTab, { if (it == 0) "小说" else "漫画" }, { t -> m.prefs.update { it.copy(shelfTab = t) } },
            modifier = Modifier.padding(top = Space.xs, bottom = Space.s), trailingFor = { t -> (all ?: emptyList()).count { it.comic == (t == 1) }.takeIf { it > 0 }?.toString() })
        if (all != null && books.isEmpty()) {
            ShelfEmpty(comicTab, hasSources = sources.isNotEmpty(), onImport = { picker.launch(BOOK_MIME) }, onSources = onSources, onSearch = onSearch)
            return@Column
        }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 104.dp), modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(Space.s), verticalArrangement = Arrangement.spacedBy(Space.m),
            contentPadding = PaddingValues(top = Space.xs, bottom = Space.l),
        ) {
            items(books, key = { it.id }) { b ->
                Column(Modifier.clip(RoundedCornerShape(8.dp)).combinedClickable(onClick = { onOpen(b) }, onLongClick = { menu = b })) {
                    Box {
                        BookCover(b.cover, b.title, Modifier.fillMaxWidth())
                        if (b.newChapters > 0) Text(
                            "${b.newChapters} 新", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).clip(RoundedCornerShape(6.dp)).background(Accent).padding(horizontal = 5.dp, vertical = 1.dp),
                        )
                        // v1.6.1 书源被删掉（比如后台删了订阅）：书保留，标「源已删除」，长按 → 详情与换源
                        val gone = b.isOnline && sources.isNotEmpty() && b.sourceUrl.isNotBlank() && sources.none { it.url == b.sourceUrl }
                        if (b.isOnline) Text(
                            if (gone) "源已删除" else b.sourceName, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.align(Alignment.BottomStart).padding(4.dp).widthIn(max = 96.dp).clip(RoundedCornerShape(6.dp))
                                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.82f)).padding(horizontal = 5.dp, vertical = 1.dp),
                        )
                    }
                    Text(b.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 6.dp))
                    Text(progressLabel(b), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            item(span = { GridItemSpan(maxLineSpan) }) { Spacer(Modifier.height(Space.l)) }
        }
    }

    importing?.let { msg ->
        AlertDialog(onDismissRequest = {}, confirmButton = {}, title = { Text("导入") }, text = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = Accent)
                Text(msg, Modifier.padding(start = Space.m))
            }
        })
    }

    menu?.let { b ->
        ModalBottomSheet(onDismissRequest = { menu = null }, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.padding(horizontal = Space.page).padding(bottom = Space.l)) {
                Text(b.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(listOf(b.author, if (b.isOnline) b.sourceName else b.kind.uppercase(), "${b.chapterCount} 章").filter { it.isNotBlank() }.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Group {
                    if (b.isOnline) OptionRow("详情与换源", subtitle = if (sources.none { it.url == b.sourceUrl }) "源已删除，可以换个源继续看" else null, onClick = { menu = null; onDetail(b) })
                    OptionRow("重命名", onClick = { menu = null; rename = b })
                    if (b.isOnline) {
                        OptionRow("缓存后面 50 章", onClick = {
                            menu = null; scope.launch { m.startDownload(b.id, b.durChapter, b.durChapter + 49); Toast.makeText(ctx, "已加入下载", Toast.LENGTH_SHORT).show() }
                        })
                        OptionRow("缓存全部", onClick = {
                            menu = null; scope.launch { m.startDownload(b.id, 0, b.chapterCount - 1); Toast.makeText(ctx, "已加入下载", Toast.LENGTH_SHORT).show() }
                        })
                    }
                    if (!b.comic) {
                        OptionRow("导出 TXT", onClick = { menu = null; exportTarget = b to false; exporter.launch("${b.title}.txt") })
                        OptionRow("导出 EPUB", onClick = { menu = null; exportTarget = b to true; exporter.launch("${b.title}.epub") })
                    }
                    OptionRow("删除", onClick = { menu = null; scope.launch { m.repo.delete(b.id) } })
                }
            }
        }
    }

    rename?.let { b ->
        var t by remember(b.id) { mutableStateOf(b.title) }
        AlertDialog(
            onDismissRequest = { rename = null },
            title = { Text("重命名") },
            text = { OutlinedTextField(t, { t = it }, singleLine = true) },
            confirmButton = { TextButton(onClick = { scope.launch { m.repo.rename(b.id, t) }; rename = null }) { Text("保存") } },
            dismissButton = { TextButton(onClick = { rename = null }) { Text("取消") } },
        )
    }
}

@Composable
private fun ShelfEmpty(comic: Boolean, hasSources: Boolean, onImport: () -> Unit, onSources: () -> Unit, onSearch: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(top = 64.dp, start = Space.l, end = Space.l), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(Icons.Outlined.AutoStories, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(if (comic) "还没有漫画" else "书架是空的", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = Space.m))
        Text(
            if (hasSources) "搜索书源里的书，或者导入手机里的文件" else "导入手机里的 TXT、EPUB、漫画压缩包，\n或者添加书源后搜索",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = Space.xs),
        )
        Spacer(Modifier.height(Space.l))
        PrimaryButton("导入本地", modifier = Modifier.fillMaxWidth().widthIn(max = 320.dp), onClick = onImport)
        Spacer(Modifier.height(Space.s))
        if (hasSources) SecondaryButton("搜索书籍", modifier = Modifier.fillMaxWidth().widthIn(max = 320.dp), onClick = onSearch)
        else SecondaryButton("添加书源", modifier = Modifier.fillMaxWidth().widthIn(max = 320.dp), onClick = onSources)
    }
}
