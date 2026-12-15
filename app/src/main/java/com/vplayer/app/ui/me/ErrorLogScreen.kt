package com.vplayer.app.ui.me

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vplayer.app.ui.shuzhai.copyText
import com.vplayer.app.ui.category.Chip
import com.vplayer.app.ui.components.EmptyBox
import com.vplayer.app.ui.components.Group
import com.vplayer.app.ui.components.SwitchRow
import com.vplayer.app.ui.components.TextAction
import com.vplayer.app.ui.components.container
import com.vplayer.app.ui.theme.Accent
import com.vplayer.app.ui.theme.Bad
import com.vplayer.app.ui.theme.Space
import com.vplayer.app.util.ErrorGroup
import com.vplayer.app.util.ErrorLog
import com.vplayer.app.util.LogUploadScheduler
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 错误日志页说明文字（测试里也用） */
const val UPLOAD_LOG_HINT = "默认关。打开后，新的错误会打码后发到你自己的加速域名（Worker 的 /api/logs），在后台「日志」里查看。不含 Cookie、令牌和请求头，网址主机名已打码。没设置加速域名时只存在手机里。"

/**
 * v1.6.1 我的 → 错误日志：按堆栈签名分组（次数）、分类筛选、详情、复制一条 / 复制全部、分享 txt、清空；
 * 「上传错误日志到后台」开关（默认关）。
 */
@Composable
fun ErrorLogScreen(onBack: () -> Unit, initialSig: String? = null) {
    val c = container()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val s by c.settings.state.collectAsStateWithLifecycle()
    var version by remember { mutableIntStateOf(0) }
    val groups = remember(version) { ErrorLog.groups() }
    val uploadState = remember(version) { LogUploadScheduler.stateStore(ctx).get() }
    var cat by remember { mutableStateOf<String?>(null) }
    var openSig by remember { mutableStateOf(initialSig) }
    var confirmClear by remember { mutableStateOf(false) }
    val open = groups.firstOrNull { it.latest.sig == openSig }

    fun share(text: String) {
        runCatching {
            val f = ErrorLog.exportFile(ctx.cacheDir).also { if (open != null) it.writeText(text) }
            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", f)
            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri)
                .putExtra(Intent.EXTRA_SUBJECT, f.name).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            ctx.startActivity(Intent.createChooser(send, "分享错误日志").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        }.onFailure { Toast.makeText(ctx, "分享失败：${it.message}", Toast.LENGTH_SHORT).show() }
    }

    if (open != null) {
        BackHandler { openSig = null }
        ErrorDetail(open, onBack = { openSig = null }, onCopy = { copyText(ctx, "错误日志", ErrorLog.format(open)) }, onShare = { share(ErrorLog.format(open)) })
        return
    }

    Column(Modifier.fillMaxSize()) {
        BackTitle("错误日志", onBack) {
            Row {
                IconButton(onClick = { copyText(ctx, "错误日志", ErrorLog.formatAll(groups)) }, enabled = groups.isNotEmpty()) { Icon(Icons.Outlined.ContentCopy, "复制全部") }
                IconButton(onClick = { share(ErrorLog.formatAll(groups)) }, enabled = groups.isNotEmpty()) { Icon(Icons.Outlined.Share, "分享") }
                IconButton(onClick = { confirmClear = true }, enabled = groups.isNotEmpty()) { Icon(Icons.Outlined.DeleteOutline, "清空") }
            }
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = Space.page, end = Space.page, bottom = Space.l)) {
            item {
                Group(footer = UPLOAD_LOG_HINT) {
                    SwitchRow("上传错误日志到后台", s.uploadErrorLogs, subtitle = if (s.uploadErrorLogs) uploadState.lastMsg.ifBlank { "等待上传" } else null) { on ->
                        scope.launch {
                            c.settings.setUploadErrorLogs(on)
                            if (on) LogUploadScheduler.schedule(ctx, 1) else LogUploadScheduler.cancel(ctx)
                            version++
                        }
                    }
                }
            }
            item {
                val cats = groups.map { it.latest.cat }.distinct()
                Row(Modifier.fillMaxWidth().padding(top = Space.m, bottom = Space.xs), verticalAlignment = Alignment.CenterVertically) {
                    Text("${groups.size} 种问题 · 共 ${groups.sumOf { it.count }} 次", style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                    if (s.uploadErrorLogs) TextAction("立即上传") { LogUploadScheduler.schedule(ctx, 0); Toast.makeText(ctx, "已排队上传", Toast.LENGTH_SHORT).show() }
                }
                if (cats.size > 1) Row(Modifier.horizontalScroll(rememberScrollState()).padding(bottom = Space.xs), horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                    Chip("全部", cat == null) { cat = null }
                    cats.forEach { k -> Chip(ErrorLog.Cat.label(k), cat == k) { cat = k } }
                }
            }
            val shown = groups.filter { cat == null || it.latest.cat == cat }
            if (shown.isEmpty()) item { EmptyBox("没有错误记录") }
            items(shown, key = { it.latest.sig }) { g -> ErrorRow(g) { openSig = g.latest.sig } }
        }
    }

    if (confirmClear) AlertDialog(
        onDismissRequest = { confirmClear = false },
        title = { Text("清空错误日志") },
        text = { Text("手机里的错误记录会全部删除，已经上传到后台的不受影响。") },
        confirmButton = { TextButton(onClick = { ErrorLog.clear(); confirmClear = false; version++ }) { Text("清空", color = Bad) } },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("取消") } },
    )
}

private fun fmt(t: Long) = SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(t))

@Composable
private fun ErrorRow(g: ErrorGroup, onClick: () -> Unit) {
    val e = g.latest
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainer)
        .clickable(onClick = onClick).padding(horizontal = Space.m, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CatTag(e.cat)
            Text(fmt(e.time), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = Space.xs).weight(1f))
            if (g.count > 1) Text("${g.count} 次", style = MaterialTheme.typography.labelMedium, color = Accent)
        }
        Text(e.msg, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
        Text("v${e.ver} · ${e.step.ifBlank { e.sig }}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun CatTag(cat: String) {
    val bad = cat == ErrorLog.Cat.CRASH || cat == ErrorLog.Cat.COROUTINE
    Text(ErrorLog.Cat.label(cat), style = MaterialTheme.typography.labelSmall, color = if (bad) Bad else Accent,
        modifier = Modifier.clip(RoundedCornerShape(6.dp)).background((if (bad) Bad else Accent).copy(alpha = 0.14f)).padding(horizontal = 6.dp, vertical = 1.dp))
}

@Composable
private fun ErrorDetail(g: ErrorGroup, onBack: () -> Unit, onCopy: () -> Unit, onShare: () -> Unit) {
    val e = g.latest
    Column(Modifier.fillMaxSize()) {
        BackTitle("错误详情", onBack) {
            Row {
                IconButton(onClick = onCopy) { Icon(Icons.Outlined.ContentCopy, "复制") }
                IconButton(onClick = onShare) { Icon(Icons.Outlined.Share, "分享") }
            }
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = Space.page)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CatTag(e.cat)
                Text(if (g.count > 1) "共 ${g.count} 次 · 第一次 ${fmt(g.first)} · 最近 ${fmt(e.time)}" else fmt(e.time),
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = Space.xs))
            }
            Text(e.msg, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = Space.s))
            val rows = listOf("版本" to "${e.ver} (${e.code})", "设备" to e.model, "系统" to "SDK ${e.sdk} · ${e.abi}", "步骤" to e.step, "签名" to e.sig).filter { it.second.isNotBlank() }
            Column(Modifier.padding(top = Space.s).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainer).padding(Space.m)) {
                rows.forEach { (k, v) ->
                    Row(Modifier.padding(vertical = 2.dp)) {
                        Text(k, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(end = Space.s))
                        Text(v, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            if (e.stack.isNotBlank()) {
                Text("堆栈", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Space.m, bottom = 4.dp))
                SelectionContainer {
                    Text(e.stack.trimEnd(), fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp,
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainer).padding(Space.s))
                }
            }
            Text("复制或分享后发给开发者，就能按堆栈定位问题。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = Space.l))
        }
    }
}
