package com.vplayer.app.ui.book

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.FactCheck
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vplayer.app.AppContainer
import com.vplayer.app.book.db.BookSourceEntity
import com.vplayer.app.book.db.BookSubEntity
import com.vplayer.app.book.repo.BookSourceGroups
import com.vplayer.app.book.repo.CheckResult
import com.vplayer.app.book.repo.CheckStatus
import com.vplayer.app.book.repo.isComic
import com.vplayer.app.book.source.BookSource
import com.vplayer.app.book.web.DebugLog
import com.vplayer.app.book.web.TocChapter
import com.vplayer.app.ui.category.Chip
import com.vplayer.app.ui.components.EmptyBox
import com.vplayer.app.ui.components.Group
import com.vplayer.app.ui.components.OptionRow
import com.vplayer.app.ui.components.PrimaryButton
import com.vplayer.app.ui.components.ScreenHeader
import com.vplayer.app.ui.components.SecondaryButton
import com.vplayer.app.ui.components.Segmented
import com.vplayer.app.ui.components.SwitchRow
import com.vplayer.app.ui.components.TextAction
import com.vplayer.app.ui.components.appViewModel
import com.vplayer.app.ui.components.container
import com.vplayer.app.ui.components.hairlineBottom
import com.vplayer.app.ui.theme.Accent
import com.vplayer.app.ui.theme.Bad
import com.vplayer.app.ui.theme.Ok
import com.vplayer.app.ui.theme.Palette
import com.vplayer.app.ui.theme.Space
import com.vplayer.app.ui.theme.Warn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

fun copyText(ctx: Context, label: String, text: String) {
    (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(label, text))
    Toast.makeText(ctx, "已复制", Toast.LENGTH_SHORT).show()
}

private fun typeLabel(e: BookSourceEntity) = when (e.type) { 1 -> "音频（不支持）"; 2 -> "漫画"; 3 -> "文件（不支持）"; else -> "小说" }

@Composable
fun StatusBadge(code: String, ms: Long) {
    val st = CheckStatus.of(code) ?: return
    val color = when (st) { CheckStatus.OK -> Ok; CheckStatus.RUNNING, CheckStatus.WAIT -> MaterialTheme.colorScheme.onSurfaceVariant; CheckStatus.TIMEOUT -> Warn; else -> Bad }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(color))
        Text(" " + st.label + if (ms > 0 && st != CheckStatus.RUNNING && st != CheckStatus.WAIT) " ${ms}ms" else "", style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
}

// ======================= 书源管理 =======================

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SourcesScreen(onBack: () -> Unit, onEdit: (String) -> Unit, onDebug: (String) -> Unit, onCheck: (List<String>?) -> Unit, onExplore: (String?) -> Unit, initialTab: Int = 0) {
    val c = container()
    val m = c.books
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val all by m.sources.sources.collectAsState(initial = null)
    val subs by m.sources.subs.collectAsState(initial = emptyList())
    val cfg by m.prefs.state.collectAsState()
    var tab by remember { mutableStateOf(initialTab) }
    var group by remember { mutableStateOf<String?>(null) }
    val selected = remember { mutableStateListOf<String>() }
    var importMenu by remember { mutableStateOf(false) }
    var pasteDialog by remember { mutableStateOf(false) }
    var urlDialog by remember { mutableStateOf(false) }
    var groupsSheet by remember { mutableStateOf(false) }
    var subDialog by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var exportUrls by remember { mutableStateOf<List<String>?>(null) }

    fun toast(s: String) = Toast.makeText(ctx, s, Toast.LENGTH_LONG).show()
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        scope.launch {
            for (u in uris) {
                val r = runCatching {
                    val text = ctx.contentResolver.openInputStream(u)!!.use { com.vplayer.app.book.rule.BookHttp.readCapped(it, 10L * 1024 * 1024) }
                        .let { com.vplayer.app.book.rule.BookHttp.decode(it, null, null) }
                    m.sources.importText(text)
                }
                toast(r.fold({ it.text }, { "导入失败：${it.message}" }))
            }
        }
    }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val urls = exportUrls; exportUrls = null
        if (uri != null) scope.launch {
            runCatching { val t = m.sources.export(urls); ctx.contentResolver.openOutputStream(uri)!!.use { it.write(t.toByteArray()) } }
                .fold({ toast("已导出") }, { toast("导出失败：${it.message}") })
        }
    }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
            Text("书源", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            IconButton(onClick = { onExplore(null) }) { Icon(Icons.Outlined.Explore, "发现") }
            IconButton(onClick = { onCheck(if (selected.isNotEmpty()) selected.toList() else null) }) { Icon(Icons.Outlined.FactCheck, "检测") }
            IconButton(onClick = { groupsSheet = true }) { Icon(Icons.Outlined.Tune, "分组") }
            IconButton(onClick = { if (tab == 0) importMenu = true else subDialog = true }) { Icon(Icons.Outlined.Add, "添加") }
        }
        Segmented(listOf(0, 1), tab, { if (it == 0) "书源 ${all?.size ?: 0}" else "订阅 ${subs.size}" }, { tab = it }, modifier = Modifier.padding(horizontal = Space.page, vertical = Space.xs))
        if (tab == 1) { SubsTab(subs, busy, onUpdate = {
            scope.launch { busy = true; val r = m.sources.updateAllSubs(); busy = false; toast(if (r.isEmpty()) "没有启用的订阅" else r.joinToString("\n") { s -> "${s.name}：" + (s.error.ifBlank { "${s.count} 个" }) }) }
        }, onAdd = { subDialog = true }); SubDialog(subDialog) { subDialog = false }; return@Column }

        val list = all ?: emptyList()
        if (all != null && list.isEmpty()) {
            Column(Modifier.fillMaxWidth().padding(Space.l), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("还没有书源", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = Space.xl))
                Text("App 不带任何书源。导入「阅读」格式的书源 JSON（单个或数组），或者在「订阅」里填返回书源 JSON 的地址。",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Space.xs))
                Spacer(Modifier.height(Space.l))
                PrimaryButton("从文件导入", modifier = Modifier.fillMaxWidth()) { filePicker.launch(arrayOf("application/json", "text/plain", "*/*")) }
                Spacer(Modifier.height(Space.s))
                SecondaryButton("粘贴 JSON", modifier = Modifier.fillMaxWidth()) { pasteDialog = true }
                Spacer(Modifier.height(Space.s))
                SecondaryButton("网络地址导入", modifier = Modifier.fillMaxWidth()) { urlDialog = true }
            }
        } else {
            val groups = BookSourceGroups.all(list)
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = Space.page, vertical = Space.xs), horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                Chip("全部", group == null) { group = null }
                groups.forEach { g -> Chip(if (g in cfg.hiddenGroups) "$g（已隐藏）" else g, group == g) { group = if (group == g) null else g } }
            }
            val shown = list.filter { group == null || group in BookSource.splitGroups(it.groups) }
            if (selected.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(horizontal = Space.page).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                Text("已选 ${selected.size}", style = MaterialTheme.typography.labelMedium)
                TextAction("全选") { selected.clear(); selected.addAll(shown.map { it.url }) }
                TextAction("启用") { scope.launch { m.sources.setEnabled(selected.toList(), true); selected.clear() } }
                TextAction("停用") { scope.launch { m.sources.setEnabled(selected.toList(), false); selected.clear() } }
                TextAction("检测") { onCheck(selected.toList()) }
                TextAction("导出") { exportUrls = selected.toList(); exporter.launch("书源.json") }
                TextAction("删除", color = Bad) { scope.launch { m.sources.delete(selected.toList()); selected.clear() } }
                TextAction("取消") { selected.clear() }
            }
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = Space.page, vertical = Space.xs)) {
                items(shown, key = { it.url }) { e ->
                    val sel = e.url in selected
                    Row(Modifier.fillMaxWidth().clickable { if (selected.isNotEmpty()) { if (sel) selected.remove(e.url) else selected.add(e.url) } else { BookNav.editSource = e.url; onEdit(e.url) } }
                        .hairlineBottom(MaterialTheme.colorScheme.outline).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(sel, { on -> if (on) selected.add(e.url) else selected.remove(e.url) }, colors = CheckboxDefaults.colors(checkedColor = Accent))
                        Column(Modifier.weight(1f)) {
                            Text(e.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                color = if (e.enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(listOf(typeLabel(e), e.groups.replace(",", " · "), e.sub.takeIf { it.isNotBlank() }?.let { "订阅：$it" } ?: "",
                                if (e.userEdited) "本机修改" else "", if (e.removedUpstream) "已从订阅移除" else "").filter { it.isNotBlank() }.joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (e.checkStatus.isNotBlank()) StatusBadge(e.checkStatus, e.respondTime)
                        }
                        IconButton(onClick = { BookNav.debugSource = e.url; onDebug(e.url) }) { Icon(Icons.Outlined.BugReport, "调试", Modifier.size(20.dp)) }
                        AmberSwitch(e.enabled) { on -> scope.launch { m.sources.setEnabled(listOf(e.url), on) } }
                    }
                }
                item { Spacer(Modifier.height(Space.xl)) }
            }
        }
    }

    if (importMenu) ModalBottomSheet(onDismissRequest = { importMenu = false }, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(horizontal = Space.page).padding(bottom = Space.l)) {
            Text("导入书源", style = MaterialTheme.typography.titleMedium)
            Text("「阅读」格式的书源 JSON，单个对象或数组", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Group {
                OptionRow("从文件导入", onClick = { importMenu = false; filePicker.launch(arrayOf("application/json", "text/plain", "*/*")) })
                OptionRow("粘贴 JSON", onClick = { importMenu = false; pasteDialog = true })
                OptionRow("网络地址导入", onClick = { importMenu = false; urlDialog = true })
                OptionRow("导出全部", onClick = { importMenu = false; exportUrls = null; exporter.launch("书源.json") })
            }
        }
    }
    if (pasteDialog) TextDialog("粘贴书源 JSON", "", multi = true, onDismiss = { pasteDialog = false }) { t ->
        pasteDialog = false
        scope.launch { toast(runCatching { m.sources.importText(t) }.fold({ it.text }, { "导入失败：${it.message}" })) }
    }
    if (urlDialog) TextDialog("书源地址", "https://", hint = "返回书源 JSON 的地址（单个或数组），不是网页地址", onDismiss = { urlDialog = false }) { t ->
        urlDialog = false
        scope.launch { toast(runCatching { m.sources.importUrl(t) }.fold({ it.text }, { "导入失败：" + (if (it is BookSource.NotSourceJson) "不是书源 JSON" else it.message) })) }
    }
    if (groupsSheet) ModalBottomSheet(onDismissRequest = { groupsSheet = false }, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        val groups = BookSourceGroups.all(all ?: emptyList())
        Column(Modifier.padding(horizontal = Space.page).padding(bottom = Space.l).heightIn(max = 520.dp).verticalScroll(rememberScrollState())) {
            Text("隐藏分组", style = MaterialTheme.typography.titleMedium)
            Text("隐藏的分组不参与搜索和发现，书源本身不删除", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (groups.isEmpty()) Text("书源还没有分组", modifier = Modifier.padding(vertical = Space.m), color = MaterialTheme.colorScheme.onSurfaceVariant)
            else Group {
                groups.forEach { g ->
                    SwitchRow(g, g in cfg.hiddenGroups, subtitle = "${(all ?: emptyList()).count { g in BookSource.splitGroups(it.groups) }} 个书源") { on ->
                        m.prefs.update { it.copy(hiddenGroups = if (on) it.hiddenGroups + g else it.hiddenGroups - g) }
                    }
                }
            }
        }
    }
}

@Composable
private fun SubsTab(subs: List<BookSubEntity>, busy: Boolean, onUpdate: () -> Unit, onAdd: () -> Unit) {
    val c = container()
    val scope = rememberCoroutineScope()
    val fmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.CHINA) }
    Column(Modifier.fillMaxSize().padding(horizontal = Space.page)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = Space.xs)) {
            Text("订阅返回书源 JSON 的地址；后台设置的订阅只读", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Accent) else TextAction("更新订阅", onClick = onUpdate)
        }
        if (subs.isEmpty()) { EmptyBox("还没有订阅", actionText = "添加订阅", onAction = onAdd); return@Column }
        LazyColumn(Modifier.fillMaxSize()) {
            items(subs, key = { it.url }) { s ->
                Row(Modifier.fillMaxWidth().hairlineBottom(MaterialTheme.colorScheme.outline).padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(s.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                            Tag(when (s.kind) { "novel" -> "小说"; "comic" -> "漫画"; else -> "混合" })
                            if (s.fromAdmin) Tag("后台")
                        }
                        Text(s.url, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            (if (s.lastUpdate > 0) "更新于 ${fmt.format(Date(s.lastUpdate))} · ${s.count} 个书源" else "还没有更新") + (if (s.error.isNotBlank()) " · ${s.error}" else ""),
                            style = MaterialTheme.typography.labelSmall, color = if (s.error.isNotBlank()) Bad else MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2,
                        )
                    }
                    if (!s.fromAdmin) {
                        AmberSwitch(s.enabled) { on -> scope.launch { c.books.sources.setSubEnabled(s, on) } }
                        TextAction("删除", color = Bad) { scope.launch { c.books.sources.deleteSub(s.url) } }
                    } else Text(if (s.enabled) "启用" else "停用", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
fun Tag(t: String) {
    Text(t, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
        modifier = Modifier.padding(start = 6.dp).clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(horizontal = 6.dp, vertical = 1.dp))
}

@Composable
private fun SubDialog(show: Boolean, onDismiss: () -> Unit) {
    if (!show) return
    val c = container()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf("mixed") }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text("添加订阅") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                OutlinedTextField(name, { name = it }, label = { Text("名称") }, singleLine = true)
                OutlinedTextField(url, { url = it }, label = { Text("地址") }, singleLine = true, placeholder = { Text("https://your-api.example/sources.json") })
                Text("填写返回书源 JSON 的地址（单个或数组），不是网页地址", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Segmented(listOf("novel", "comic", "mixed"), kind, { when (it) { "novel" -> "小说"; "comic" -> "漫画"; else -> "混合" } }, { kind = it })
            }
        },
        confirmButton = {
            TextButton(onClick = {
                scope.launch {
                    runCatching { c.books.sources.addLocalSub(name, url, kind) }
                        .onSuccess { onDismiss(); c.books.sources.subs; launch { c.books.sources.updateAllSubs() } }
                        .onFailure { Toast.makeText(ctx, it.message, Toast.LENGTH_SHORT).show() }
                }
            }) { Text("添加") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
fun TextDialog(title: String, init: String, multi: Boolean = false, hint: String? = null, onDismiss: () -> Unit, onOk: (String) -> Unit) {
    var t by remember { mutableStateOf(init) }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(title) },
        text = {
            Column {
                OutlinedTextField(t, { t = it }, singleLine = !multi, modifier = Modifier.fillMaxWidth().then(if (multi) Modifier.heightIn(min = 160.dp, max = 320.dp) else Modifier),
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = if (multi) FontFamily.Monospace else FontFamily.Default))
                if (hint != null) Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
            }
        },
        confirmButton = { TextButton(onClick = { onOk(t.trim()) }, enabled = t.isNotBlank()) { Text("确定") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

// ======================= 编辑书源（原始 JSON） =======================

@Composable
fun SourceEditScreen(onBack: () -> Unit, onDebug: (String) -> Unit) {
    val c = container()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val url = remember { BookNav.editSource ?: "" }
    var text by remember { mutableStateOf("") }
    var timeout by remember { mutableStateOf(15) }
    var loaded by remember { mutableStateOf(false) }
    LaunchedEffect(url) {
        val e = c.books.sources.entity(url)
        if (e != null) {
            text = runCatching { kotlinx.serialization.json.Json { prettyPrint = true }.encodeToString(kotlinx.serialization.json.JsonElement.serializer(), com.vplayer.app.book.repo.BookSourceRepo.JsonObjectOf(e.json)) }.getOrDefault(e.json)
            timeout = e.timeoutMs / 1000
        }
        loaded = true
    }
    Column(Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
            Text("编辑书源", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            IconButton(onClick = { copyText(ctx, "书源", text) }) { Icon(Icons.Outlined.ContentCopy, "复制") }
            IconButton(onClick = { BookNav.debugSource = url; onDebug(url) }) { Icon(Icons.Outlined.BugReport, "调试") }
        }
        Row(Modifier.padding(horizontal = Space.page), verticalAlignment = Alignment.CenterVertically) {
            Text("请求超时", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(end = Space.s))
            Segmented(listOf(8, 15, 30), timeout, { "${it} 秒" }, { timeout = it }, modifier = Modifier.weight(1f))
        }
        if (loaded) OutlinedTextField(
            text, { text = it }, modifier = Modifier.fillMaxWidth().weight(1f).padding(Space.page),
            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
        )
        Row(Modifier.fillMaxWidth().padding(horizontal = Space.page, vertical = Space.s), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            SecondaryButton("删除", modifier = Modifier.weight(1f)) { scope.launch { c.books.sources.delete(listOf(url)); onBack() } }
            PrimaryButton("保存", modifier = Modifier.weight(1f)) {
                scope.launch {
                    runCatching { c.books.sources.saveJson(url, text, timeout * 1000) }
                        .onSuccess { BookNav.editSource = it.url; Toast.makeText(ctx, "已保存（订阅更新不会覆盖本机修改）", Toast.LENGTH_SHORT).show(); onBack() }
                        .onFailure { Toast.makeText(ctx, "保存失败：${it.message}", Toast.LENGTH_LONG).show() }
                }
            }
        }
    }
}

// ======================= 书源调试 =======================

class SourceDebugVM(val c: AppContainer) : ViewModel() {
    val entries = MutableStateFlow<List<DebugLog.Entry>>(emptyList())
    val running = MutableStateFlow(false)
    var log = DebugLog()
    private var job: Job? = null

    fun run(e: BookSourceEntity, key: String) {
        job?.cancel()
        log = DebugLog()
        entries.value = emptyList()
        log.listener = { entries.value = log.entries.toList() }
        running.value = true
        job = viewModelScope.launch {
            val wb = c.books.sources.webBook(e, log)
            runCatching {
                runInterruptible(Dispatchers.IO) {
                    val first = if (key.startsWith("http://") || key.startsWith("https://")) {
                        log.add(DebugLog.Kind.INFO, "输入的是地址：直接打开详情")
                        com.vplayer.app.book.web.SearchBook("", "", key, sourceUrl = e.url, sourceName = e.name)
                    } else {
                        val books = wb.search(key)
                        books.firstOrNull() ?: throw IllegalStateException("没有搜到结果，停止")
                    }
                    if (first.name.isNotBlank()) log.add(DebugLog.Kind.INFO, "用第一本「${first.name}」继续")
                    val info = wb.info(first)
                    val toc = wb.toc(info)
                    val ch = toc.firstOrNull { !it.isVolume } ?: throw IllegalStateException("目录是空的，停止")
                    val content = wb.content(ch, toc.getOrNull(toc.indexOf(ch) + 1)?.url)
                    log.add(DebugLog.Kind.INFO, "正文 ${content.text.length} 字，${content.pages} 页" + if (content.isImages) "，识别为图片章节（漫画）" else "")
                    log.add(DebugLog.Kind.STEP, "完成")
                }
            }.onSuccess {
                com.vplayer.app.util.ErrorLog.recordCheck(e.url, e.name, "debug", "ok", true, "完成", log.entries.lastOrNull()?.t ?: 0, "")
            }.onFailure { t ->
                if (t !is kotlinx.coroutines.CancellationException) {
                    log.add(DebugLog.Kind.ERR, "停止：${t.message ?: t.javaClass.simpleName}")
                    val step = log.entries.lastOrNull { it.kind == DebugLog.Kind.STEP }?.text ?: "调试"
                    com.vplayer.app.util.ErrorLog.recordCheck(e.url, e.name, "debug", "fail", false, step, log.entries.lastOrNull()?.t ?: 0, t.message ?: t.javaClass.simpleName)
                    com.vplayer.app.util.ErrorLog.record(com.vplayer.app.util.ErrorLog.Cat.BOOK, "书源调试失败：${t.message ?: t.javaClass.simpleName}", t, "调试 $step")
                }
            }
            entries.value = log.entries.toList()
            running.value = false
        }
    }

    @Suppress("unused") private fun unused(t: TocChapter) = t
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SourceDebugScreen(onBack: () -> Unit) {
    val vm = appViewModel(key = "srcdebug") { SourceDebugVM(it) }
    val c = container()
    val ctx = LocalContext.current
    val all by c.books.sources.sources.collectAsState(initial = emptyList())
    val entries by vm.entries.collectAsState()
    val running by vm.running.collectAsState()
    var srcUrl by remember { mutableStateOf(BookNav.debugSource ?: "") }
    var key by remember { mutableStateOf(c.books.prefs.value.checkKeyword) }
    var picker by remember { mutableStateOf(false) }
    val src = all.firstOrNull { it.url == srcUrl } ?: all.firstOrNull()?.also { srcUrl = it.url }
    val list = rememberLazyListState()
    LaunchedEffect(entries.size) { if (entries.isNotEmpty()) list.animateScrollToItem(entries.size - 1) }
    Column(Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
            Text("书源调试", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            IconButton(onClick = { copyText(ctx, "调试日志", vm.log.asText()) }, enabled = entries.isNotEmpty()) { Icon(Icons.Outlined.ContentCopy, "复制日志") }
        }
        if (src == null) { EmptyBox("还没有书源"); return@Column }
        Row(Modifier.fillMaxWidth().padding(horizontal = Space.page).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable { picker = true }.padding(horizontal = Space.m, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(src.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(src.url, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text("切换", style = MaterialTheme.typography.labelMedium, color = Accent)
        }
        Row(Modifier.padding(horizontal = Space.page, vertical = Space.xs), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(key, { key = it }, singleLine = true, modifier = Modifier.weight(1f), placeholder = { Text("关键字或书籍地址") })
            Spacer(Modifier.width(Space.s))
            PrimaryButton(if (running) "运行中" else "运行", enabled = !running && key.isNotBlank()) { vm.run(src, key.trim()) }
        }
        Text("搜索 → 详情 → 目录 → 第一章正文；每一步的请求、响应和规则取值都在下面", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = Space.page))
        SelectionContainer(Modifier.weight(1f)) {
            LazyColumn(state = list, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(Space.page)) {
                items(entries.size) { i -> DebugEntryRow(entries[i]) }
            }
        }
    }
    if (picker) ModalBottomSheet(onDismissRequest = { picker = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        LazyColumn(Modifier.heightIn(max = 520.dp).padding(horizontal = Space.page)) {
            items(all, key = { it.url }) { e ->
                Text(e.name, maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (e.url == srcUrl) Accent else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.fillMaxWidth().clickable { srcUrl = e.url; picker = false }.padding(vertical = 12.dp))
            }
        }
    }
}

@Composable
fun DebugEntryRow(e: DebugLog.Entry) {
    var open by remember { mutableStateOf(false) }
    val color = when (e.kind) {
        DebugLog.Kind.STEP -> Accent
        DebugLog.Kind.ERR -> Bad
        DebugLog.Kind.REQ -> MaterialTheme.colorScheme.onSurface
        DebugLog.Kind.RESP -> MaterialTheme.colorScheme.onSurfaceVariant
        else -> MaterialTheme.colorScheme.onSurface
    }
    val lines = e.text.lines()
    val long = e.kind == DebugLog.Kind.RESP && lines.size > 1
    Column(Modifier.fillMaxWidth().padding(vertical = 3.dp).then(if (long) Modifier.clickable { open = !open } else Modifier)) {
        Row {
            Text("${e.t}ms", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(56.dp))
            Text(
                (if (e.kind == DebugLog.Kind.REQ) "请求 " else if (e.kind == DebugLog.Kind.RESP) "响应 " else "") + lines.first(),
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                color = color, fontWeight = if (e.kind == DebugLog.Kind.STEP) FontWeight.SemiBold else FontWeight.Normal,
            )
        }
        if (long) Text(
            lines.drop(1).joinToString("\n"), maxLines = if (open) Int.MAX_VALUE else 6, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, fontSize = 11.sp), color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 56.dp, top = 2.dp).fillMaxWidth().clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.surfaceContainer).padding(6.dp),
        )
    }
}

// ======================= 源检测 =======================

class SourceCheckVM(val c: AppContainer) : ViewModel() {
    val results = MutableStateFlow<List<CheckResult>>(emptyList())
    val running = MutableStateFlow(false)
    private var job: Job? = null

    fun start(list: List<BookSourceEntity>, keyword: String) {
        job?.cancel()
        running.value = true
        results.value = list.map { CheckResult(it.url, it.name, CheckStatus.WAIT, -1) }
        job = viewModelScope.launch {
            c.books.checker.check(list, keyword).collect { r -> results.value = results.value.map { if (it.url == r.url) r else it } }
            running.value = false
        }
    }

    fun stop() { job?.cancel(); running.value = false }
}

@Composable
fun SourceCheckScreen(onBack: () -> Unit, scopeUrls: List<String>?, onDebug: (String) -> Unit) {
    val vm = appViewModel(key = "srccheck") { SourceCheckVM(it) }
    val c = container()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val all by c.books.sources.sources.collectAsState(initial = emptyList())
    val results by vm.results.collectAsState()
    val running by vm.running.collectAsState()
    var key by remember { mutableStateOf(c.books.prefs.value.checkKeyword) }
    var range by remember { mutableStateOf(if (scopeUrls != null) "sel" else "all") }
    var group by remember { mutableStateOf<String?>(null) }
    var sort by remember { mutableStateOf(0) }
    val groups = BookSourceGroups.all(all)
    val target = when (range) {
        "sel" -> all.filter { scopeUrls?.contains(it.url) == true }
        "group" -> all.filter { group != null && group in BookSource.splitGroups(it.groups) }
        else -> all.filter { it.enabled }
    }
    val failed = results.filter { it.status.rank > 0 }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
            Text("源检测", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        }
        Column(Modifier.padding(horizontal = Space.page)) {
            Segmented(listOfNotNull(if (scopeUrls != null) "sel" else null, "all", "group"), range,
                { when (it) { "sel" -> "已选 ${scopeUrls?.size ?: 0}"; "all" -> "全部启用"; else -> "按分组" } }, { range = it })
            if (range == "group") Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = Space.xs), horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                groups.forEach { g -> Chip(g, group == g) { group = g } }
            }
            Row(Modifier.padding(top = Space.xs), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(key, { key = it }, singleLine = true, label = { Text("检测关键字") }, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(Space.s))
                if (running) SecondaryButton("停止") { vm.stop() }
                else PrimaryButton("检测 ${target.size}", enabled = target.isNotEmpty() && key.isNotBlank()) {
                    c.books.prefs.update { it.copy(checkKeyword = key.trim()) }
                    vm.start(target, key.trim())
                }
            }
            Text("每个书源：搜索 → 第一本的详情 → 目录 → 第一章正文。最多 4 个同时，每一步 15 秒超时", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
            if (results.isNotEmpty()) {
                val done = results.count { it.status.rank >= 0 }
                Row(Modifier.fillMaxWidth().padding(top = Space.s), verticalAlignment = Alignment.CenterVertically) {
                    Text("$done / ${results.size} · 可用 ${results.count { it.status == CheckStatus.OK }} · 失败 ${failed.size}", style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
                    Segmented(listOf(0, 1), sort, { if (it == 0) "按状态" else "按速度" }, { sort = it }, scroll = true)
                }
                if (!running && failed.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = Space.xs), horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                    TextAction("停用失败的 ${failed.size} 个") { scope.launch { c.books.sources.setEnabled(failed.map { it.url }, false); Toast.makeText(ctx, "已停用", Toast.LENGTH_SHORT).show() } }
                    TextAction("加「失效」分组") { scope.launch { c.books.sources.tagGroup(failed.map { it.url }, "失效"); Toast.makeText(ctx, "已加分组", Toast.LENGTH_SHORT).show() } }
                    TextAction("删除失败的", color = Bad) { scope.launch { c.books.sources.delete(failed.map { it.url }); Toast.makeText(ctx, "已删除", Toast.LENGTH_SHORT).show() } }
                }
            }
        }
        val shown = if (sort == 0) results.sortedWith(compareBy({ if (it.status.rank < 0) 99 + it.status.rank else it.status.rank }, { if (it.ms < 0) Long.MAX_VALUE else it.ms }))
        else results.sortedBy { if (it.status != CheckStatus.OK || it.ms < 0) Long.MAX_VALUE else it.ms }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = Space.page, vertical = Space.xs)) {
            items(shown, key = { it.url }) { r ->
                Row(Modifier.fillMaxWidth().clickable { BookNav.debugSource = r.url; onDebug(r.url) }.hairlineBottom(MaterialTheme.colorScheme.outline).padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(r.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (r.detail.isNotBlank()) Text(r.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (r.status == CheckStatus.RUNNING) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = Accent)
                    StatusBadge(r.status.code, r.ms)
                }
            }
        }
    }
}

// ======================= 书籍设置（去广告、搜索） =======================

@Composable
fun BookSettingsScreen(onBack: () -> Unit) {
    val c = container()
    val cfg by c.books.prefs.state.collectAsState()
    var words by remember { mutableStateOf(cfg.adWords.joinToString("\n")) }
    Column(Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
            Text("阅读设置", style = MaterialTheme.typography.titleLarge)
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = Space.page)) {
            Group("去广告", footer = "通用规则：去掉网址、「本书由…整理」「请记住本站」「求月票」之类的行。屏蔽词：一行一个，包含它的整行去掉") {
                SwitchRow("过滤广告行", cfg.adFilter) { v -> c.books.prefs.update { it.copy(adFilter = v) } }
            }
            OutlinedTextField(words, { words = it; c.books.prefs.update { p -> p.copy(adWords = it.lines().map { l -> l.trim() }.filter { l -> l.isNotEmpty() }) } },
                label = { Text("自定义屏蔽词") }, modifier = Modifier.fillMaxWidth().padding(top = Space.s).heightIn(min = 120.dp))
            Group("书源订阅", footer = "后台或订阅地址里删掉的书源 / 订阅源，手机同步时也会删掉（手动导入的不动）。打开后，你在手机上改过的会保留，标「已从订阅移除」") {
                SwitchRow("保留本地修改过的源", cfg.keepEditedSubSources) { v -> c.books.prefs.update { it.copy(keepEditedSubSources = v) } }
            }
            Group("书籍搜索", footer = "同时搜索的书源数和每个书源的等待时间") {
                OptionRow("同时搜索") { Segmented(listOf(2, 4, 6), cfg.searchConcurrency, { "$it 个" }, { v -> c.books.prefs.update { it.copy(searchConcurrency = v) } }, scroll = true) }
                OptionRow("单个书源超时") { Segmented(listOf(10, 20, 30), cfg.searchTimeoutSec, { "$it 秒" }, { v -> c.books.prefs.update { it.copy(searchTimeoutSec = v) } }, scroll = true) }
            }
            Group("阅读") {}
            ReaderSettingsSheet(cfg) { f -> c.books.prefs.update(f) }
            Spacer(Modifier.height(Space.xl))
        }
    }
    @Suppress("UNUSED_VARIABLE") val u = Palette.Amber to Color.Transparent
}

@Suppress("unused") private fun unusedIsComic(e: BookSourceEntity) = e.isComic()
