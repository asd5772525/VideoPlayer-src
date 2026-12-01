package com.vplayer.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vplayer.app.data.model.Vod
import com.vplayer.app.download.DownloadPick
import com.vplayer.app.ui.theme.Accent

/**
 * v1.4 下载选集（播放页面板和封面长按菜单共用）：
 * 「下载本集」「全季」「只下未看的」一键加入，也可以手动勾选；已下载的标 ✓、看过的标「看过」。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DownloadSheet(
    v: Vod, lineIdx: Int, currentEp: Int?, downloaded: Set<Int>, watched: Set<Int>,
    onDismiss: () -> Unit, onConfirm: (List<Int>) -> Unit,
) {
    val line = v.lines.getOrNull(lineIdx) ?: return
    val eps = line.episodes
    val selected = remember { mutableStateListOf<Int>() }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            Text("下载", style = MaterialTheme.typography.titleLarge)
            Text(line.name, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (currentEp != null && currentEp in eps.indices) OutlinedButton(onClick = { onConfirm(listOf(currentEp)) }, enabled = currentEp !in downloaded) {
                    Text(if (currentEp in downloaded) "本集已下载" else "本集", fontSize = 12.sp)
                }
                if (eps.size > 1) {
                    val season = DownloadPick.season(eps.size, downloaded)
                    OutlinedButton(onClick = { onConfirm(season) }, enabled = season.isNotEmpty()) { Text("全季（${season.size}）", fontSize = 12.sp) }
                    val unwatched = DownloadPick.unwatched(eps.size, watched, downloaded)
                    OutlinedButton(onClick = { onConfirm(unwatched) }, enabled = unwatched.isNotEmpty()) { Text("未看（${unwatched.size}）", fontSize = 12.sp) }
                }
            }
            if (eps.size > 1) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                    Text("选择剧集", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                    TextButton(onClick = {
                        if (selected.size == eps.size) selected.clear() else { selected.clear(); selected.addAll(eps.indices) }
                    }) { Text(if (selected.size == eps.size) "取消全选" else "全选", color = Accent) }
                }
                FlowRow(
                    Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()).padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    eps.forEachIndexed { i, e ->
                        val on = i in selected
                        Row(
                            Modifier.clip(RoundedCornerShape(8.dp))
                                .background(if (on) MaterialTheme.colorScheme.surfaceContainerHighest else MaterialTheme.colorScheme.surfaceContainerHigh)
                                .clickable { if (on) selected.remove(i) else selected.add(i) }
                                .padding(end = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(on, { if (on) selected.remove(i) else selected.add(i) }, colors = CheckboxDefaults.colors(checkedColor = Accent))
                            Text(e.name + (if (i in downloaded) " · 已下载" else "") + (if (i in watched) " · 看过" else ""), fontSize = 12.sp)
                        }
                    }
                }
                Button(
                    onClick = { onConfirm(selected.sorted()) }, enabled = selected.isNotEmpty(),
                    colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = MaterialTheme.colorScheme.onPrimary), shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().padding(top = 8.dp).height(48.dp),
                ) { Text("下载所选（${selected.size}）") }
            }
        }
    }
}
