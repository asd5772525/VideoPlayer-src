package com.vplayer.app.update

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import android.content.Intent
import android.net.Uri
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vplayer.app.data.model.UpdateInfo
import com.vplayer.app.ui.theme.Accent

/** 远程升级弹窗（与设计稿 ⑥ 一致），强制更新时不可关闭 */
@Composable
fun UpdateDialogHost(manager: UpdateManager, onMessage: (String) -> Unit) {
    val st by manager.state.collectAsStateWithLifecycle()
    val bg by manager.background.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    when (val s = st) {
        UpdateState.Idle -> {}
        is UpdateState.Failed -> {
            if (s.info == null) LaunchedEffect(s) { onMessage(s.message); manager.dismiss() }
            else UpdateBox(s.info, null, "下载失败：${s.message}", onLater = { manager.dismiss() }, primaryText = "重试") { manager.startDownload(s.info) }
        }
        is UpdateState.Notice -> AlertDialog(
            onDismissRequest = { manager.dismiss() },
            title = { Text(s.title) },
            text = { Text(s.message, fontSize = 13.sp, lineHeight = 20.sp) },
            confirmButton = {
                if (s.releaseUrl != null) TextButton(onClick = {
                    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(s.releaseUrl))) }
                    manager.dismiss()
                }) { Text("打开发布页", color = Accent) }
                else TextButton(onClick = { manager.dismiss() }) { Text("知道了", color = Accent) }
            },
            dismissButton = if (s.releaseUrl != null) ({ TextButton(onClick = { manager.dismiss() }) { Text("关闭") } }) else null,
        )
        is UpdateState.Available -> UpdateBox(s.info, null, null, onLater = { manager.later(s.info) }) { manager.startDownload(s.info) }
        is UpdateState.Downloading -> if (!bg) UpdateBox(
            s.info, s.progress, UpdatePolicy.progressText(s.read, s.total) + (if (s.route.isNotEmpty()) " · ${s.route}" else "") + "\n完成后自动安装",
            onLater = null, downloading = true,
            onBackground = { manager.runInBackground() }, onCancel = { manager.cancelDownload() },
        ) {}
        is UpdateState.ReadyToInstall -> if (!bg) UpdateBox(s.info, 1f, s.hint ?: "下载完成", onLater = { manager.dismiss() }, primaryText = "安装") { manager.installReady() }
    }
}

@Composable
private fun UpdateBox(
    info: UpdateInfo, progress: Float?, status: String?,
    onLater: (() -> Unit)?, primaryText: String = "立即更新",
    downloading: Boolean = false, onBackground: (() -> Unit)? = null, onCancel: (() -> Unit)? = null,
    onUpdate: () -> Unit,
) {
    val dismissible = !info.force && onLater != null
    Dialog(onDismissRequest = { if (dismissible) onLater?.invoke() },
        properties = DialogProperties(dismissOnBackPress = dismissible, dismissOnClickOutside = dismissible)) {
        Column(
            Modifier.width(300.dp).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(24.dp)
        ) {
            com.vplayer.app.ui.components.AppIcon(56.dp)
            Text("新版本", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(top = 16.dp))
            val size = UpdateLogic.pickApk(info, android.os.Build.SUPPORTED_ABIS.toList()).size.ifBlank { info.size }
            Text("v${info.versionName}" + (if (size.isNotBlank()) " · $size" else "") + if (info.force) " · 必须更新" else "", color = Accent, fontSize = 13.sp)
            Column(Modifier.padding(vertical = 12.dp)) {
                info.changelog.forEach { Text("· $it", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, lineHeight = 22.sp) }
            }
            if (progress != null) {
                val pm = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape)
                // 内容长度未知（progress < 0）：不确定进度条 + 已下载 MB
                if (progress < 0f) LinearProgressIndicator(color = Accent, trackColor = MaterialTheme.colorScheme.surfaceVariant, modifier = pm)
                else LinearProgressIndicator(progress = { progress }, color = Accent, trackColor = MaterialTheme.colorScheme.surfaceVariant, modifier = pm)
            }
            if (status != null) Text(status, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, lineHeight = 16.sp, modifier = Modifier.padding(top = 6.dp, bottom = 10.dp))
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (downloading) {
                    // 强制更新：不能取消，也不放到后台
                    if (!info.force && onCancel != null) OutlinedButton(onClick = onCancel, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) { Text("取消") }
                    if (!info.force && onBackground != null) Button(
                        onClick = onBackground, modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = MaterialTheme.colorScheme.onPrimary), shape = RoundedCornerShape(12.dp),
                    ) { Text("后台下载") }
                } else {
                    if (!info.force && onLater != null) OutlinedButton(onClick = onLater, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) { Text("稍后") }
                    Button(
                        onClick = onUpdate, modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = MaterialTheme.colorScheme.onPrimary), shape = RoundedCornerShape(12.dp),
                    ) { Text(primaryText) }
                }
            }
        }
    }
}
