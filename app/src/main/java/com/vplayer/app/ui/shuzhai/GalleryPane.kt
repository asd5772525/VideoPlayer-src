package com.vplayer.app.ui.shuzhai

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.SubcomposeAsyncImage
import com.vplayer.app.shuzhai.site.GallerySite
import com.vplayer.app.shuzhai.site.Hit
import com.vplayer.app.shuzhai.site.Sites
import com.vplayer.app.shuzhai.site.Work
import com.vplayer.app.ui.components.PrimaryButton
import com.vplayer.app.ui.components.container
import com.vplayer.app.ui.theme.Palette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 图集：不用搜索，按站点 / 分类浏览；点开在线看（只显示免费图片），可下载到书架 */
@Composable
fun GalleryPane(onOpen: (String) -> Unit, onTasks: () -> Unit) {
    val sz = container().shuzhai
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var sid by rememberSaveable { mutableStateOf(Sites.gallery.first().id) }
    val site = Sites.gallery.first { it.id == sid }
    var cat by rememberSaveable(sid) { mutableStateOf(site.categories().first().key) }
    val items = remember(sid, cat) { mutableStateListOf<Hit>() }
    val counts = remember(sid, cat) { HashMap<String, Int>() }
    var page by remember(sid, cat) { mutableIntStateOf(0) }
    var more by remember(sid, cat) { mutableStateOf(true) }
    var loading by remember(sid, cat) { mutableStateOf(false) }
    var error by remember(sid, cat) { mutableStateOf<String?>(null) }
    var open by remember { mutableStateOf<Pair<GallerySite, Hit>?>(null) }
    val grid = rememberLazyGridState()

    fun loadMore() {
        if (loading || !more) return
        loading = true; error = null
        scope.launch {
            sz.engine.applyNet()
            runCatching { withContext(Dispatchers.IO) { site.browse(cat, page + 1) } }
                .onSuccess { p ->
                    val have = items.map { it.id }.toHashSet()
                    items.addAll(p.items.filter { it.id !in have }); counts.putAll(p.counts)
                    page += 1; more = p.hasMore && p.items.isNotEmpty()
                }.onFailure { error = it.message ?: "加载失败" }
            loading = false
        }
    }
    LaunchedEffect(sid, cat) { if (items.isEmpty()) loadMore() }
    val nearEnd by remember { derivedStateOf { grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.let { it >= grid.layoutInfo.totalItemsCount - 6 } ?: false } }
    LaunchedEffect(nearEnd, sid, cat) { if (nearEnd) loadMore() }

    Column(Modifier.fillMaxSize()) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { Sites.gallery.forEach { s -> Chip(s.name, s.id == sid) { sid = s.id } } }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            site.categories().forEach { c -> Chip(c.name, c.key == cat) { cat = c.key } }
        }
        Text(site.note, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 4.dp))
        LazyVerticalGrid(GridCells.Adaptive(150.dp), Modifier.fillMaxSize(), state = grid,
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            itemsIndexed(items, key = { _, h -> h.id }) { _, h ->
                Column(Modifier.clip(RoundedCornerShape(10.dp)).clickable { open = site to h }) {
                    Box {
                        SzCover(h.title, Modifier.fillMaxWidth(), url = h.cover, referer = site.refererUrl, ratio = 0.75f)
                        counts[h.id]?.let { n ->
                            Text("${n}P", style = MaterialTheme.typography.labelSmall, color = Color.White,
                                modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp).clip(RoundedCornerShape(4.dp)).background(Color(0x99000000)).padding(horizontal = 4.dp))
                        }
                    }
                    Text(h.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
                }
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                    when {
                        loading -> CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = Palette.Amber)
                        error != null -> TextButton(onClick = { loadMore() }) { Text("加载失败：$error，点这里重试") }
                        !more && items.isNotEmpty() -> Text("没有更多了", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        else -> {}
                    }
                }
            }
        }
    }

    open?.let { (s, h) ->
        GalleryViewer(s, h, onClose = { open = null }, onOpenBook = { id -> open = null; onOpen(id) }, onDownloaded = { open = null; onTasks() })
    }
}

/** 一套图集：在线浏览（只显示免费图片）+ 下载到书架 */
@Composable
fun GalleryViewer(site: GallerySite, hit: Hit, onClose: () -> Unit, onOpenBook: (String) -> Unit, onDownloaded: () -> Unit) {
    val sz = container().shuzhai
    val ctx = LocalContext.current
    var work by remember { mutableStateOf<Work?>(null) }
    var images by remember { mutableStateOf<List<String>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var inShelf by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(hit.id) {
        runCatching {
            withContext(Dispatchers.IO) {
                val w = sz.engine.workInfo(site, hit.id)
                w to site.images(w.chapters.first(), w)
            }
        }.onSuccess { (w, imgs) -> work = w; images = imgs; inShelf = sz.store.bookBySource(site.id, hit.id)?.id }
            .onFailure { error = it.message ?: "加载失败" }
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Column(Modifier.fillMaxSize().background(Color(0xFF0B0B0C))) {
            Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回", tint = Color.White) }
                Column(Modifier.weight(1f)) {
                    Text(work?.title ?: hit.title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                    Text(listOfNotNull(site.name, work?.author?.ifEmpty { null }, work?.description?.ifEmpty { null }, images?.let { "免费 ${it.size} 张" }).joinToString(" · "),
                        color = Color(0xFF9A9AA0), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall)
                }
                val shelf = inShelf
                if (shelf != null) TextButton(onClick = { onOpenBook(shelf) }) { Text("已下载 · 打开", color = Palette.Amber) }
                else if (work != null) PrimaryButton("下载") {
                    runCatching { sz.engine.add(site.id, work!!.title, "", hit.id, work!!.title) }
                        .onSuccess { toast(ctx, "已加入下载"); onDownloaded() }.onFailure { toast(ctx, it.message ?: "加入失败") }
                }
            }
            val imgs = images
            when {
                error != null -> Text("加载失败：$error", color = Color.White, modifier = Modifier.padding(24.dp))
                imgs == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Palette.Amber) }
                else -> LazyColumn(Modifier.fillMaxSize()) {
                    itemsIndexed(imgs, key = { i, u -> "$i$u" }) { _, u ->
                        SubcomposeAsyncImage(
                            model = remoteRequest(ctx, u, site.refererUrl), contentDescription = null, contentScale = ContentScale.FillWidth,
                            modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp),
                            loading = { Box(Modifier.fillMaxWidth().aspectRatio(0.7f), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = Palette.Amber) } },
                            error = { Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) { Text("图片加载失败", color = Color(0xFF9A9AA0)) } },
                        )
                    }
                }
            }
        }
    }
}
