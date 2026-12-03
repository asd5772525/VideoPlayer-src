package com.vplayer.app.ui.speed

import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vplayer.app.data.cms.SpeedMerge
import com.vplayer.app.data.cms.SpeedResult
import com.vplayer.app.data.config.ConfigSyncUi
import com.vplayer.app.ui.components.container
import com.vplayer.app.ui.me.BackTitle
import com.vplayer.app.ui.theme.Accent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.HourglassTop
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material3.Icon
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import com.vplayer.app.ui.components.EmptyBox
import com.vplayer.app.ui.components.PrimaryButton
import com.vplayer.app.ui.components.hairlineTop
import com.vplayer.app.ui.theme.Bad
import com.vplayer.app.ui.theme.Ok
import com.vplayer.app.ui.theme.Space
import com.vplayer.app.ui.theme.Warn
import kotlinx.coroutines.launch

/** 测速页显示用（纯函数） */
object SpeedUi {
    fun speedText(kbps: Long): String = when {
        kbps <= 0 -> ""
        kbps >= 1024 -> String.format("%.1f MB/s", kbps / 1024.0)
        else -> "$kbps KB/s"
    }

    fun summary(r: SpeedResult): String = buildString {
        append(if (r.ok) "接口 ${r.apiMs}ms" else "接口不可用")
        if (r.ok) {
            append(" · ")
            append(if (r.playOk) "首包 ${r.ttfbMs}ms" else "播放失败")
            speedText(r.kbps).takeIf { it.isNotEmpty() }?.let { append(" · $it") }
            if (r.viaParse) append(" · 经解析")
        }
    }
}

/**
 * v1.4.1「播放源测速」：在手机自己的网络上测每个源（接口延迟 + 示例影片首包 + 下载速度），按速度排序；
 * 长按某个源单独重测。结果参与首页「自动 · 最快的源」。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SpeedTestScreen(onBack: () -> Unit) {
    val c = container()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val items by c.sources.sources.collectAsStateWithLifecycle()
    val results by c.speedStore.results.collectAsStateWithLifecycle()
    val running by c.speedTest.running.collectAsStateWithLifecycle()
    val current by c.sources.current.collectAsStateWithLifecycle()
    val list = SpeedMerge.sorted(items.map { it.source }, results)
    val busy = running.isNotEmpty()

    Column(Modifier.fillMaxSize()) {
        BackTitle("测速", onBack)
        Column(Modifier.padding(horizontal = Space.page)) {
            Text("在当前网络下测试每个源", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            PrimaryButton(
                if (busy) "测速中 ${list.size - running.size} / ${list.size}" else if (results.isEmpty()) "开始测速" else "全部重测",
                Icons.Outlined.Speed, Modifier.fillMaxWidth().padding(top = Space.m), enabled = !busy && list.isNotEmpty(),
            ) {
                scope.launch {
                    val r = c.speedTest.runAll()
                    c.sources.repickAuto() // v1.5.1 自动源按这次的结果重新选最快的
                    Toast.makeText(ctx, "${r.count { it.ok }} / ${r.size} 个源可用", Toast.LENGTH_SHORT).show()
                }
            }
        }
        if (list.isEmpty()) { EmptyBox("还没有源", icon = Icons.Outlined.Speed); return@Column }
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = Space.page), contentPadding = PaddingValues(top = Space.l, bottom = Space.l)) {
            item {
                Text("长按单独重测", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = Space.m, bottom = Space.xs))
            }
            itemsIndexed(list, key = { _, it -> it.first.id }) { i, (src, r) ->
                val testing = src.id in running
                val isCur = src.id == current?.id
                val shape = when {
                    list.size == 1 -> RoundedCornerShape(12.dp)
                    i == 0 -> RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)
                    i == list.lastIndex -> RoundedCornerShape(bottomStart = 12.dp, bottomEnd = 12.dp)
                    else -> RoundedCornerShape(0.dp)
                }
                Row(
                    Modifier.fillMaxWidth().clip(shape).background(MaterialTheme.colorScheme.surfaceContainer)
                        .then(if (i > 0) Modifier.hairlineTop(MaterialTheme.colorScheme.outline, inset = 52.dp) else Modifier)
                        .combinedClickable(
                            onClick = {},
                            onLongClick = { if (!testing) { haptic.performHapticFeedback(HapticFeedbackType.LongPress); scope.launch { c.speedTest.runOne(src) } } },
                        ).padding(horizontal = Space.m, vertical = Space.s),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusIcon(testing, r)
                    Spacer(Modifier.width(Space.m))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(src.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false))
                            if (isCur) Text("当前", style = MaterialTheme.typography.labelSmall, color = Accent, modifier = Modifier.padding(start = Space.xs))
                        }
                        Text(
                            when {
                                testing -> "测速中"
                                r == null -> "未测"
                                else -> SpeedUi.summary(r) + " · " + ConfigSyncUi.ago(System.currentTimeMillis(), r.testedAt)
                            },
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2,
                        )
                        if (r != null && r.error.isNotEmpty() && !testing) Text(r.error, style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (r != null && r.ok && !testing) Text(
                        if (r.score >= 1000) String.format(java.util.Locale.US, "%.1fs", r.score / 1000.0) else "${r.score}ms",
                        style = MaterialTheme.typography.titleSmall,
                        color = when { !r.playOk -> Warn; r.score < 1500 -> MaterialTheme.colorScheme.onSurface; else -> MaterialTheme.colorScheme.onSurfaceVariant },
                    )
                }
            }
        }
    }
}

@Composable
private fun StatusIcon(testing: Boolean, r: SpeedResult?) {
    val (icon, tint) = when {
        testing -> Icons.Outlined.HourglassTop to MaterialTheme.colorScheme.onSurfaceVariant
        r == null -> Icons.Outlined.RadioButtonUnchecked to MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
        r.ok && r.playOk -> Icons.Outlined.CheckCircle to Ok
        r.ok -> Icons.Outlined.ErrorOutline to Warn
        else -> Icons.Outlined.Cancel to Bad
    }
    Icon(icon, null, Modifier.size(20.dp), tint = tint)
}
