package com.vplayer.app.ui.shuzhai

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vplayer.app.shuzhai.data.SzSettings
import com.vplayer.app.shuzhai.engine.TaskSummary
import com.vplayer.app.shuzhai.site.Sites
import com.vplayer.app.ui.components.EmptyBox
import com.vplayer.app.ui.components.Group
import com.vplayer.app.ui.components.OptionRow
import com.vplayer.app.ui.components.ScreenHeader
import com.vplayer.app.ui.components.SwitchRow
import com.vplayer.app.ui.components.TextAction
import com.vplayer.app.ui.components.container
import com.vplayer.app.ui.theme.Palette
import com.vplayer.app.ui.theme.Space

private fun statusText(t: TaskSummary) = when (t.status) {
    "queued" -> "排队中"; "running" -> "下载中"; "paused" -> "已暂停"; "done" -> "完成"; "failed" -> "失败"; else -> t.status
}

/** 书斋下载任务列表（书斋「任务」页和下载页的「书斋」都用它） */
@Composable
fun SzTaskList(modifier: Modifier = Modifier) {
    val sz = container().shuzhai
    val tasks by sz.engine.tasks.collectAsState()
    var logOf by remember { mutableStateOf<String?>(null) }
    Column(modifier) {
        if (tasks.isEmpty()) { EmptyBox("没有书斋下载任务\n在「发现」或「图集」里下载", icon = Icons.Outlined.Download); return@Column }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${tasks.count { it.active }} 个进行中 · 共 ${tasks.size} 个", style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            TextAction("清除已完成") { sz.engine.clearFinished() }
        }
        LazyColumn(Modifier.fillMaxSize()) {
            items(tasks, key = { it.id }) { t ->
                Column(Modifier.fillMaxWidth().clickable { logOf = t.id }.padding(vertical = 10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text((if (t.update) "追更 · " else "") + t.title.ifEmpty { t.input }, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                            Text("${t.siteName} · ${statusText(t)} · ${t.done}/${t.total}" + (if (t.skipped > 0) " · 跳过 ${t.skipped}" else "") +
                                (if (t.failed > 0) " · 失败 ${t.failed}" else "") + (if (t.status == "running" && t.imgTotal > 0) " · 本话 ${t.imgDone}/${t.imgTotal} 张" else ""),
                                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                        }
                        when (t.status) {
                            "queued", "running" -> TextButton(onClick = { sz.engine.op(t.id, "pause") }) { Text("暂停") }
                            "paused" -> TextButton(onClick = { sz.engine.op(t.id, "resume") }) { Text("继续") }
                            "failed", "done" -> if (t.failed > 0 || t.status == "failed") TextButton(onClick = { sz.engine.op(t.id, "retry") }) { Text("重试") }
                        }
                        TextButton(onClick = { sz.engine.op(t.id, "delete") }) { Text("删除", color = MaterialTheme.colorScheme.error) }
                    }
                    if (t.total > 0) LinearProgressIndicator(progress = { t.done.toFloat() / t.total }, color = Palette.Amber, strokeCap = StrokeCap.Round,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest, modifier = Modifier.fillMaxWidth().padding(top = 4.dp).height(3.dp))
                    Text(t.error.ifEmpty { t.lastLog }, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = if (t.error.isNotEmpty()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
                }
            }
        }
    }
    logOf?.let { id ->
        val ctx = LocalContext.current
        val lines = sz.engine.log(id)
        AlertDialog(onDismissRequest = { logOf = null }, title = { Text("任务日志") },
            text = { Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) { lines.forEach { Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) } } },
            confirmButton = { TextButton(onClick = { logOf = null }) { Text("关闭") } },
            dismissButton = { TextButton(onClick = { copyText(ctx, "任务日志", lines.joinToString("\n")) }) { Text("复制") } })
    }
}

/** 书斋设置：下载线程、间隔、追更、保存位置、代理、站点账号 Cookie、去广告 */
@Composable
fun SzSettingsScreen(onBack: () -> Unit) {
    val sz = container().shuzhai
    val ctx = LocalContext.current
    val s by sz.settings.state.collectAsState()
    var edit by remember { mutableStateOf<String?>(null) }
    val upd: ((SzSettings) -> SzSettings) -> Unit = { f -> sz.settings.update(f); sz.engine.applyNet() }
    val tree = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        val name = Uri.decode(uri.lastPathSegment ?: "").substringAfterLast(':').ifEmpty { "已选文件夹" }
        upd { it.copy(exportTree = uri.toString(), exportTreeName = name) }
    }
    Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = Space.page)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
            ScreenHeader("书斋设置")
        }
        Group("保存位置", footer = "下载完成（含追更）后自动另存一份：小说存成 TXT / EPUB，漫画和图集存成图片文件夹。不选就只放在书架里。") {
            OptionRow(if (s.exportTree.isBlank()) "选择文件夹" else s.exportTreeName.ifEmpty { "已选文件夹" }, subtitle = if (s.exportTree.isBlank()) "未设置" else "点这里更换",
                onClick = { tree.launch(null) })
            if (s.exportTree.isNotBlank()) {
                OptionRow("小说格式") { com.vplayer.app.ui.components.InlineSegmented(listOf("txt", "epub"), s.exportFormat, { it.uppercase() }) { v -> upd { it.copy(exportFormat = v) } } }
                OptionRow("不再自动另存", onClick = { upd { it.copy(exportTree = "", exportTreeName = "") } })
            }
        }
        Group("下载") {
            Stepper("同时下载作品数", s.taskWorkers, 1..4) { v -> upd { it.copy(taskWorkers = v) } }
            Stepper("小说章节线程", s.chapterWorkers, 1..8) { v -> upd { it.copy(chapterWorkers = v) } }
            Stepper("漫画图片线程", s.imageWorkers, 1..12) { v -> upd { it.copy(imageWorkers = v) } }
            OptionRow("请求间隔", subtitle = "${s.interval} 秒（太快可能被网站限制）", onClick = { edit = "interval" })
            SwitchRow("只在 Wi-Fi 下后台下载", s.wifiOnly) { v -> upd { it.copy(wifiOnly = v) } }
            OptionRow("代理", subtitle = s.proxy.ifEmpty { "不使用（格式 127.0.0.1:7890 或 socks5://…）" }, onClick = { edit = "proxy" })
        }
        Group("追更", footer = "只检查从站点下载、没标「读完」的书，新章节追加到末尾。") {
            OptionRow("自动检查间隔", subtitle = if (s.autoUpdateHours == 0) "不自动检查" else "每 ${s.autoUpdateHours} 小时", onClick = { edit = "hours" })
            OptionRow("现在检查全部", onClick = { val n = sz.engine.updateAll(); toast(ctx, if (n > 0) "已检查 $n 本" else "没有可追更的书") })
        }
        Group("站点账号", footer = "填浏览器里登录后的 Cookie，只用于下载你自己已购买的章节。图集站点不使用账号，只取免费图片。") {
            (Sites.novel + Sites.comic).forEach { site ->
                OptionRow(site.name, subtitle = if (s.cookies[site.id].isNullOrEmpty()) "未填写" else "已填写", onClick = { edit = "cookie:" + site.id })
            }
        }
        Group("去广告", footer = "正文里命中规则的广告语会删掉；命中屏蔽词的整行删掉。") {
            SwitchRow("开启", s.adFilter) { v -> upd { it.copy(adFilter = v) } }
            OptionRow("屏蔽词", subtitle = if (s.adWords.isEmpty()) "没有" else "${s.adWords.size} 个", onClick = { edit = "words" })
            OptionRow("正则规则", subtitle = "${s.adRules.size} 条", onClick = { edit = "rules" })
            OptionRow("恢复默认规则", onClick = { upd { it.copy(adRules = SzSettings.DEFAULT_FILTERS) } })
        }
        Spacer(Modifier.height(32.dp))
    }

    edit?.let { k ->
        val init = when {
            k == "interval" -> s.interval.toString(); k == "proxy" -> s.proxy; k == "hours" -> s.autoUpdateHours.toString()
            k == "words" -> s.adWords.joinToString("\n"); k == "rules" -> s.adRules.joinToString("\n")
            k.startsWith("cookie:") -> s.cookies[k.removePrefix("cookie:")].orEmpty(); else -> ""
        }
        var v by remember(k) { mutableStateOf(init) }
        val title = when {
            k == "interval" -> "请求间隔（秒，0–10）"; k == "proxy" -> "代理"; k == "hours" -> "自动追更间隔（小时，0 = 不自动）"
            k == "words" -> "屏蔽词（一行一个）"; k == "rules" -> "正则规则（一行一条）"
            else -> "${Sites.find(k.removePrefix("cookie:"))?.name} Cookie（留空 = 清除）"
        }
        AlertDialog(onDismissRequest = { edit = null }, title = { Text(title) },
            text = { OutlinedTextField(v, { v = it }, singleLine = k in setOf("interval", "proxy", "hours"), modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp, max = 320.dp)) },
            confirmButton = {
                TextButton(onClick = {
                    when {
                        k == "interval" -> upd { it.copy(interval = v.toFloatOrNull() ?: it.interval) }
                        k == "proxy" -> upd { it.copy(proxy = v) }
                        k == "hours" -> { upd { it.copy(autoUpdateHours = v.toIntOrNull() ?: it.autoUpdateHours) }; sz.scheduleAutoUpdate() }
                        k == "words" -> upd { it.copy(adWords = v.lines()) }
                        k == "rules" -> { val bad = v.lines().filter { it.isNotBlank() && runCatching { Regex(it) }.isFailure }
                            if (bad.isNotEmpty()) toast(ctx, "这几条写错了，已忽略：${bad.first()}"); upd { it.copy(adRules = v.lines()) } }
                        else -> { val id = k.removePrefix("cookie:"); upd { it.copy(cookies = it.cookies + (id to v)) } }
                    }
                    edit = null
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { edit = null }) { Text("取消") } })
    }
}

@Composable
private fun Stepper(label: String, value: Int, range: IntRange, onChange: (Int) -> Unit) {
    OptionRow(label) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { onChange((value - 1).coerceIn(range)) }, enabled = value > range.first) { Text("−") }
            Text("$value", modifier = Modifier.width(24.dp), style = MaterialTheme.typography.bodyLarge)
            TextButton(onClick = { onChange((value + 1).coerceIn(range)) }, enabled = value < range.last) { Text("+") }
        }
    }
}

