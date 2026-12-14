package com.vplayer.app.ui.downloads

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vplayer.app.data.db.DownloadEntity
import com.vplayer.app.download.StorageInfo
import com.vplayer.app.ui.components.Badge
import com.vplayer.app.ui.components.EmptyBox
import com.vplayer.app.ui.components.Poster
import com.vplayer.app.ui.components.container
import com.vplayer.app.ui.components.formatBytes
import com.vplayer.app.ui.player.PlayerActivity
import com.vplayer.app.ui.theme.Accent
import androidx.compose.material.icons.outlined.Download
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import com.vplayer.app.ui.components.ScreenHeader
import com.vplayer.app.ui.components.Segmented
import com.vplayer.app.ui.components.TextAction
import kotlinx.coroutines.launch

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DownloadsScreen(initialTab: Int = 0) {
    val c = container()
    val all by c.downloads.all.collectAsStateWithLifecycle(initialValue = emptyList())
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val haptic = LocalHapticFeedback.current
    var tab by remember { mutableIntStateOf(initialTab) }
    var editing by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<DownloadEntity?>(null) }
    var storage by remember { mutableStateOf<StorageInfo?>(null) }
    val doneCount = all.count { it.status == DownloadEntity.STATUS_DONE }
    LaunchedEffect(doneCount) { storage = runCatching { c.downloads.storage() }.getOrNull() }

    val active = all.filter { it.status != DownloadEntity.STATUS_DONE }
    val done = all.filter { it.status == DownloadEntity.STATUS_DONE }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        ScreenHeader("下载") {
            if (all.isNotEmpty()) TextAction(if (editing) "完成" else "编辑") { editing = !editing }
        }
        val bookTasks by c.books.downloads.collectAsStateWithLifecycle(initialValue = emptyList())
        Segmented(listOf(0, 1, 2), tab, { when (it) { 0 -> "下载中 ${active.size}"; 1 -> "已完成 ${done.size}"; else -> "书籍 ${bookTasks.size}" } }, { tab = it },
            modifier = Modifier.padding(top = 4.dp, bottom = 12.dp))
        storage?.let { s ->
            Column(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
                LinearProgressIndicator(
                    progress = { if (s.total > 0) ((s.total - s.free).toFloat() / s.total) else 0f },
                    color = MaterialTheme.colorScheme.onSurfaceVariant, trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth().height(3.dp).clip(CircleShape),
                )
                Text("已用 ${formatBytes(s.usedByApp)} · 可用 ${formatBytes(s.free)}", style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
            }
        }
        // v1.5.1 总速度（下载中各任务速度之和，每秒刷新）
        val runningNow = active.filter { it.status == DownloadEntity.STATUS_RUNNING }
        if (tab == 0 && runningNow.isNotEmpty()) Text(
            DownloadSpeedText.total(runningNow.map { it.speedBps }), style = MaterialTheme.typography.labelMedium,
            color = Accent, modifier = Modifier.padding(top = 6.dp, bottom = 2.dp),
        )
        // v1.6 书籍缓存（在线书的章节）
        if (tab == 2) { com.vplayer.app.ui.book.BookDownloadsList(); return@Column }
        val list = if (tab == 0) active else done
        if (list.isEmpty()) EmptyBox(if (tab == 0) "没有下载任务" else "暂无已完成的下载", icon = Icons.Outlined.Download)
        LazyColumn(Modifier.fillMaxSize()) {
            items(list, key = { it.id }) { d ->
                Row(
                    Modifier.fillMaxWidth().combinedClickable(
                        onClick = {
                            when (d.status) {
                                DownloadEntity.STATUS_DONE -> PlayerActivity.start(ctx, d.sourceId, d.vodId, 0, d.epIndex, d.localPath, d.name)
                                DownloadEntity.STATUS_RUNNING, DownloadEntity.STATUS_QUEUED -> scope.launch { c.downloads.pause(d.id) }
                                else -> scope.launch { c.downloads.resume(d.id) }
                            }
                        },
                        onLongClick = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); confirmDelete = d },
                    ).padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.width(128.dp).height(72.dp).clip(RoundedCornerShape(8.dp))) {
                        Poster(d.pic, d.name, Modifier.fillMaxSize())
                        if (d.status == DownloadEntity.STATUS_DONE) Badge(formatBytes(d.totalBytes), Modifier.align(Alignment.BottomEnd).padding(4.dp))
                    }
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text("${d.name} · ${d.epName}", style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(subtitle(d), style = MaterialTheme.typography.bodySmall, color = if (d.status == DownloadEntity.STATUS_FAILED) com.vplayer.app.ui.theme.Bad else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (d.status != DownloadEntity.STATUS_DONE) LinearProgressIndicator(
                            progress = { d.progress.coerceIn(0f, 1f) },
                            color = if (d.status == DownloadEntity.STATUS_RUNNING) Accent else MaterialTheme.colorScheme.onSurfaceVariant,
                            trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier.fillMaxWidth().padding(top = 8.dp).height(3.dp).clip(CircleShape),
                        )
                    }
                    if (editing) IconButton(onClick = { confirmDelete = d }) { Icon(Icons.Default.Delete, "删除", Modifier.size(20.dp)) }
                }
            }
        }
    }
    confirmDelete?.let { d ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("删除下载") },
            text = { Text("「${d.name} · ${d.epName}」及已下载的文件将被删除") },
            confirmButton = { TextButton(onClick = { scope.launch { c.downloads.delete(d.id) }; confirmDelete = null }) { Text("删除", color = com.vplayer.app.ui.theme.Bad) } },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("取消") } },
        )
    }
}

private fun speed(bps: Long) = com.vplayer.app.data.net.NetFormat.speed(bps)

/** v1.5.1 下载页总速度文字（纯函数） */
object DownloadSpeedText {
    fun total(speeds: List<Long>): String =
        "总速度 ${com.vplayer.app.data.net.NetFormat.speed(speeds.sumOf { it.coerceAtLeast(0) })} · ${speeds.size} 个任务下载中"
}

private fun subtitle(d: DownloadEntity): String = when (d.status) {
    DownloadEntity.STATUS_DONE -> "离线可播 · ${d.kind.uppercase()}"
    DownloadEntity.STATUS_PAUSED -> "已暂停"
    DownloadEntity.STATUS_FAILED -> "失败 · 点击重试 · ${d.error}"
    DownloadEntity.STATUS_QUEUED -> "等待中"
    else -> {
        val kind = d.kind.uppercase().ifBlank { "解析中" }
        if (d.segTotal > 0) "$kind · ${d.segDone}/${d.segTotal} 分片 · ${speed(d.speedBps)}"
        else "$kind · ${formatBytes(d.downloadedBytes)}${if (d.totalBytes > 0) " / " + formatBytes(d.totalBytes) else ""} · ${speed(d.speedBps)}"
    }
}
