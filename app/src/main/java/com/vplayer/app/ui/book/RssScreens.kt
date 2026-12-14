package com.vplayer.app.ui.book

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.FactCheck
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import coil.compose.AsyncImage
import com.vplayer.app.book.rss.RssArticle
import com.vplayer.app.book.rss.RssEngine
import com.vplayer.app.book.rss.RssEntry
import com.vplayer.app.book.rss.RssSort
import com.vplayer.app.book.source.BookSource
import com.vplayer.app.book.web.DebugLog
import com.vplayer.app.ui.category.Chip
import com.vplayer.app.ui.components.EmptyBox
import com.vplayer.app.ui.components.Group
import com.vplayer.app.ui.components.OptionRow
import com.vplayer.app.ui.components.TextAction
import com.vplayer.app.ui.components.container
import com.vplayer.app.ui.theme.Accent
import com.vplayer.app.ui.theme.Bad
import com.vplayer.app.ui.theme.Space
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup

/** v1.6.1 订阅源页面之间传参（和 BookNav 一样，进程内） */
object RssNav {
    var source: String? = null
    var article: RssArticle? = null
}

@Composable
private fun TopBar(title: String, onBack: () -> Unit, actions: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().statusBarsPadding(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        actions()
    }
}

private fun statusLabel(s: String) = when (s) { "ok" -> "可用"; "list" -> "列表失败"; "content" -> "正文失败"; else -> "" }

/** 订阅源列表：分组筛选、启用 / 停用、检测、调试、删除 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun RssSourcesScreen(onBack: () -> Unit, onOpen: (String) -> Unit, onDebug: (String) -> Unit) {
    val c = container()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val list by c.books.rss.list.collectAsState()
    var group by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf<RssEntry?>(null) }
    val checking = remember { mutableStateListOf<String>() }
    val groups = list.flatMap { BookSource.splitGroups(it.group) }.distinct().sorted()
    val shown = list.filter { group == null || group in BookSource.splitGroups(it.group) }
    Column(Modifier.fillMaxSize()) {
        TopBar("订阅", onBack) {
            IconButton(onClick = {
                scope.launch {
                    val target = shown.filter { it.enabled }
                    checking.addAll(target.map { it.url })
                    target.forEach { e -> runCatching { c.books.rss.check(e) }; checking.remove(e.url) }
                    Toast.makeText(ctx, "检测完成", Toast.LENGTH_SHORT).show()
                }
            }, enabled = shown.isNotEmpty() && checking.isEmpty()) { Icon(Icons.Outlined.FactCheck, "检测") }
            IconButton(onClick = { copyText(ctx, "订阅源", c.books.rss.export(shown.map { it.url })) }, enabled = shown.isNotEmpty()) { Icon(Icons.Outlined.ContentCopy, "导出") }
        }
        if (groups.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = Space.page, vertical = Space.xs), horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
            Chip("全部", group == null) { group = null }
            groups.forEach { g -> Chip(g, group == g) { group = g } }
        }
        if (list.isEmpty()) {
            EmptyBox("还没有订阅源\n在「我的 → 书源 → 导入」里导入订阅源 JSON（自动识别），或在后台书源订阅里添加")
            return@Column
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = Space.page, vertical = Space.xs)) {
            items(shown, key = { it.url }) { e ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainer)
                    .combinedClickable(onClick = { RssNav.source = e.url; onOpen(e.url) }, onLongClick = { menu = e }).padding(horizontal = Space.m, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    val icon = e.source.icon
                    if (icon.isNotBlank()) AsyncImage(icon, null, Modifier.size(36.dp).clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Crop)
                    else Box(Modifier.size(36.dp).clip(RoundedCornerShape(8.dp)).background(Accent.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
                        Text(e.name.take(1), color = Accent, style = MaterialTheme.typography.titleMedium)
                    }
                    Column(Modifier.weight(1f).padding(horizontal = Space.s)) {
                        Text(e.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val tags = listOfNotNull(e.group.takeIf { it.isNotBlank() }, if (e.source.singleUrl) "网页" else null,
                            if (e.removedUpstream) "已从订阅移除" else null, statusLabel(e.checkStatus).takeIf { it.isNotEmpty() }?.let { s -> if (e.checkMs > 0) "$s ${e.checkMs}ms" else s },
                            if (e.url in checking) "检测中" else null)
                        Text(tags.joinToString(" · ").ifBlank { e.url }, style = MaterialTheme.typography.bodySmall,
                            color = if (e.checkStatus == "list" || e.checkStatus == "content") Bad else MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Switch(e.enabled, { on -> scope.launch { c.books.rss.setEnabled(listOf(e.url), on) } }, colors = SwitchDefaults.colors(checkedTrackColor = Accent))
                }
            }
        }
    }
    menu?.let { e ->
        ModalBottomSheet(onDismissRequest = { menu = null }, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.padding(horizontal = Space.page).padding(bottom = Space.l)) {
                Text(e.name, style = MaterialTheme.typography.titleMedium)
                if (e.source.comment.isNotBlank()) Text(e.source.comment, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                e.source.unsupported().takeIf { it.isNotEmpty() }?.let { Text("不支持（忽略）：" + it.joinToString("、"), style = MaterialTheme.typography.bodySmall, color = Bad) }
                Group {
                    OptionRow("调试", onClick = { menu = null; RssNav.source = e.url; onDebug(e.url) })
                    OptionRow("复制 JSON", onClick = { menu = null; copyText(ctx, "订阅源", c.books.rss.export(listOf(e.url))) })
                    OptionRow("删除", onClick = { menu = null; scope.launch { c.books.rss.delete(listOf(e.url)) } })
                }
            }
        }
    }
}

/** 分类标签 + 文章列表（下一页） */
@Composable
fun RssArticlesScreen(onBack: () -> Unit, onArticle: () -> Unit) {
    val c = container()
    val ctx = LocalContext.current
    val e = RssNav.source?.let { c.books.rss.get(it) }
    if (e == null) { Column { TopBar("订阅", onBack); EmptyBox("订阅源不存在") }; return }
    val engine = remember(e.url) { RssEngine(e.source) }
    var sorts by remember { mutableStateOf<List<RssSort>>(emptyList()) }
    var sel by remember { mutableStateOf(0) }
    val items = remember { mutableStateListOf<RssArticle>() }
    var next by remember { mutableStateOf<String?>(null) }
    var page by remember { mutableStateOf(1) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    suspend fun load(reset: Boolean) {
        val s = sorts.getOrNull(sel) ?: return
        loading = true; error = null
        val p = if (reset) 1 else page + 1
        runCatching { runInterruptible(Dispatchers.IO) { engine.articles(s, p, if (reset) null else next) } }
            .onSuccess { r -> if (reset) items.clear(); items.addAll(r.articles.filter { a -> items.none { it.link == a.link && it.title == a.title } }); next = r.nextUrl; page = p }
            .onFailure { t -> error = t.message ?: t.javaClass.simpleName; com.vplayer.app.util.ErrorLog.record(com.vplayer.app.util.ErrorLog.Cat.BOOK, "订阅源列表失败：$error", t, "订阅 ${e.name} ${s.url}") }
        loading = false
    }
    LaunchedEffect(e.url) { sorts = runCatching { withContext(Dispatchers.IO) { engine.sorts() } }.getOrElse { listOf(RssSort("", e.url)) }; load(true) }
    Column(Modifier.fillMaxSize()) {
        TopBar(e.name, onBack)
        if (e.source.singleUrl) {
            Column(Modifier.padding(Space.page)) {
                Text("这是单页订阅源（singleUrl），内容是一个网页。", style = MaterialTheme.typography.bodyMedium)
                Row(Modifier.padding(top = Space.s), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                    TextAction("在 App 内打开") { RssNav.article = RssArticle(e.name, sorts.firstOrNull()?.url ?: e.url); onArticle() }
                    TextAction("用浏览器打开") { openBrowser(ctx, sorts.firstOrNull()?.url ?: e.url) }
                }
            }
            return@Column
        }
        if (sorts.size > 1) Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = Space.page, vertical = Space.xs), horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
            sorts.forEachIndexed { i, s -> Chip(s.name.ifBlank { "默认" }, sel == i) { if (sel != i) { sel = i; scope.launch { load(true) } } } }
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = Space.page, vertical = Space.xs)) {
            items(items, key = { it.link + "|" + it.title }) { a ->
                Row(Modifier.fillMaxWidth().clickable { RssNav.article = a; onArticle() }.padding(vertical = 10.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(a.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (a.description.isNotBlank()) Text(Jsoup.parse(a.description).text(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
                        if (a.pubDate.isNotBlank()) Text(a.pubDate, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
                    }
                    if (a.image.isNotBlank()) AsyncImage(a.image, null, Modifier.padding(start = Space.s).width(96.dp).height(64.dp).clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Crop)
                }
            }
            item {
                Box(Modifier.fillMaxWidth().padding(vertical = Space.m), contentAlignment = Alignment.Center) {
                    when {
                        loading -> CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = Accent)
                        error != null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("加载失败：$error", color = Bad, style = MaterialTheme.typography.bodySmall)
                            TextAction("重试") { scope.launch { load(items.isEmpty()) } }
                        }
                        next != null -> TextAction("加载更多") { scope.launch { load(false) } }
                        items.isEmpty() -> Text("没有文章", style = MaterialTheme.typography.bodySmall)
                        else -> Text("没有更多了", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

fun openBrowser(ctx: android.content.Context, url: String) {
    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        .onFailure { Toast.makeText(ctx, "没有可以打开网页的应用", Toast.LENGTH_SHORT).show() }
}

/** 文章正文：ruleContent 的 HTML 用阅读器风格显示（文字 + 图片）；没有正文规则时用网页打开 */
@Composable
fun RssArticleScreen(onBack: () -> Unit) {
    val c = container()
    val ctx = LocalContext.current
    val e = RssNav.source?.let { c.books.rss.get(it) }
    val a = RssNav.article
    if (e == null || a == null) { Column { TopBar("文章", onBack); EmptyBox("文章不存在") }; return }
    var html by remember { mutableStateOf<String?>(null) }
    var needWeb by remember { mutableStateOf(false) }
    var web by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(a) {
        runCatching { runInterruptible(Dispatchers.IO) { RssEngine(e.source).content(a) } }
            .onSuccess { if (it == null) needWeb = true else html = it }
            .onFailure { t -> error = t.message ?: t.javaClass.simpleName; com.vplayer.app.util.ErrorLog.record(com.vplayer.app.util.ErrorLog.Cat.BOOK, "订阅源正文失败：$error", t, "订阅正文 ${e.name} ${a.link}") }
    }
    if (web) { BackHandler { web = false }; Column(Modifier.fillMaxSize()) { TopBar(a.title, { web = false }); InAppWeb(a.link.ifBlank { e.url }, e.source.enableJs) }; return }
    Column(Modifier.fillMaxSize()) {
        TopBar("", onBack) { if (a.link.isNotBlank()) TextAction("浏览器") { openBrowser(ctx, a.link) }; Box(Modifier.width(Space.m)) }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp)) {
            Text(a.title, style = MaterialTheme.typography.headlineSmall)
            if (a.pubDate.isNotBlank()) Text(a.pubDate, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
            when {
                error != null -> Text("正文加载失败：$error", color = Bad, modifier = Modifier.padding(top = Space.l))
                needWeb -> Column(Modifier.padding(top = Space.l)) {
                    if (a.description.isNotBlank()) Text(Jsoup.parse(a.description).text(), style = MaterialTheme.typography.bodyLarge, lineHeight = 30.sp)
                    Text("这个订阅源没有正文规则，正文需要打开网页查看。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Space.m))
                    Row(Modifier.padding(top = Space.s), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                        TextAction("在 App 内打开") { web = true }
                        TextAction("用浏览器打开") { openBrowser(ctx, a.link.ifBlank { e.url }) }
                    }
                }
                html == null -> Box(Modifier.fillMaxWidth().padding(top = Space.xl), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Accent) }
                else -> HtmlBlocks(html!!, a.link.ifBlank { e.url })
            }
            Box(Modifier.height(Space.xxl))
        }
    }
}

/** HTML → 段落和图片（按原顺序），阅读器风格的字号行距 */
@Composable
fun HtmlBlocks(html: String, base: String) {
    val blocks = remember(html) {
        com.vplayer.app.book.rule.HtmlText.format(html, base).split('\n').map { it.trim() }.filter { it.isNotEmpty() }
    }
    blocks.forEach { line ->
        val img = com.vplayer.app.book.rule.HtmlText.imageOf(line)
        if (img != null) AsyncImage(img, null, Modifier.fillMaxWidth().padding(vertical = Space.s).clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.FillWidth)
        else Text(line, style = MaterialTheme.typography.bodyLarge, fontSize = 18.sp, lineHeight = 31.sp, modifier = Modifier.padding(top = Space.s))
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun InAppWeb(url: String, js: Boolean) {
    AndroidView(factory = { ctx ->
        WebView(ctx).apply {
            settings.javaScriptEnabled = js
            settings.domStorageEnabled = js
            webViewClient = WebViewClient()
            loadUrl(url)
        }
    }, modifier = Modifier.fillMaxSize())
}

/** 订阅源调试：列表 → 第一篇 → 正文，每一步的请求、响应、规则取值 */
@Composable
fun RssDebugScreen(onBack: () -> Unit) {
    val c = container()
    val ctx = LocalContext.current
    val e = RssNav.source?.let { c.books.rss.get(it) }
    val entries = remember { mutableStateListOf<DebugLog.Entry>() }
    var running by remember { mutableStateOf(false) }
    var log by remember { mutableStateOf(DebugLog()) }
    val scope = rememberCoroutineScope()
    fun run() {
        if (e == null) return
        val l = DebugLog(); log = l; entries.clear(); running = true
        l.listener = { scope.launch(Dispatchers.Main) { entries.clear(); entries.addAll(l.entries.toList()) } }
        scope.launch {
            runCatching {
                runInterruptible(Dispatchers.IO) {
                    val eng = RssEngine(e.source, l)
                    val sorts = eng.sorts()
                    l.add(DebugLog.Kind.INFO, "分类 ${sorts.size} 个：" + sorts.take(8).joinToString("、") { it.name.ifBlank { "默认" } })
                    val page = eng.articles(sorts.first())
                    val first = page.articles.firstOrNull() ?: throw IllegalStateException("列表是空的，停止")
                    l.add(DebugLog.Kind.INFO, "用第一篇「${first.title}」继续")
                    val html = eng.content(first)
                    l.add(DebugLog.Kind.INFO, if (html == null) "正文需要打开网页" else "正文 ${html.length} 字")
                    l.add(DebugLog.Kind.STEP, "完成")
                }
            }.onSuccess { com.vplayer.app.util.ErrorLog.recordCheck(e.url, e.name, "debug", "ok", true, "完成", l.entries.lastOrNull()?.t ?: 0, "") }
                .onFailure { t ->
                    l.add(DebugLog.Kind.ERR, "停止：${t.message ?: t.javaClass.simpleName}")
                    com.vplayer.app.util.ErrorLog.recordCheck(e.url, e.name, "debug", "fail", false, "调试", l.entries.lastOrNull()?.t ?: 0, t.message ?: "")
                }
            entries.clear(); entries.addAll(l.entries.toList()); running = false
        }
    }
    LaunchedEffect(e?.url) { run() }
    Column(Modifier.fillMaxSize()) {
        TopBar("订阅源调试", onBack) {
            IconButton(onClick = { copyText(ctx, "调试日志", log.asText()) }, enabled = entries.isNotEmpty()) { Icon(Icons.Outlined.ContentCopy, "复制日志") }
            IconButton(onClick = { run() }, enabled = !running) { Icon(Icons.Outlined.BugReport, "重新调试") }
        }
        if (e == null) { EmptyBox("订阅源不存在"); return@Column }
        Text(e.name + if (running) " · 调试中" else "", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = Space.page))
        SelectionContainer {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(Space.page)) {
                items(entries) { en ->
                    Text("[${en.t}ms] " + en.text, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp,
                        color = when (en.kind) { DebugLog.Kind.ERR -> Bad; DebugLog.Kind.STEP -> Accent; else -> MaterialTheme.colorScheme.onSurface }, modifier = Modifier.padding(vertical = 2.dp))
                }
            }
        }
    }
}
