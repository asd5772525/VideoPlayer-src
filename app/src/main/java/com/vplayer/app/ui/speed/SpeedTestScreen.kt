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
import kotlinx.coroutines.launch

/** 测速页显示用（纯函数） */
object SpeedUi {
    fun speedText(kbps: Long): String = when {
        kbps <= 0 -> ""
        kbps >= 1024 -> String.format("%.1f MB/s", kbps / 1024.0)
        else -> "$kbps KB/s"
    }

    fun summary(r: SpeedResult): String = buildString {
        append(if (r.ok) "接口 ${r.apiMs}ms" else "接口 ❌")
        if (r.ok) {
            append(" · ")
            append(if (r.playOk) "首包 ${r.ttfbMs}ms" else "播放 ❌")
            speedText(r.kbps).takeIf { it.isNotEmpty() }?.let { append(" · $it") }
            if (r.viaParse) append(" · 经解析")
        }
    }
}

/**
 * v1.4.1「播放源测速」：在手机自己的网络上测每个源（接口延迟 + 示例影片首包 + 下载速度），按速度排序；
 * 长按某个源单独重测。结果参与首页「⚡ 自动（用最快的源）」。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SpeedTestScreen(onBack: () -> Unit) {
    val c = container()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val items by c.sources.sources.collectAsStateWithLifecycle()
    val results by c.speedStore.results.collectAsStateWithLifecycle()
    val running by c.speedTest.running.collectAsStateWithLifecycle()
    val current by c.sources.current.collectAsStateWithLifecycle()
    val list = SpeedMerge.sorted(items.map { it.source }, results)
    val busy = running.isNotEmpty()

    Column(Modifier.fillMaxSize()) {
        BackTitle("播放源测速", onBack) {
            if (busy) CircularProgressIndicator(Modifier.size(18.dp).padding(end = 4.dp), color = Accent, strokeWidth = 2.dp)
            TextButton(enabled = !busy && list.isNotEmpty(), onClick = {
                scope.launch {
                    val r = c.speedTest.runAll()
                    val ok = r.count { it.ok }
                    Toast.makeText(ctx, "测完了：${ok}/${r.size} 个源可用", Toast.LENGTH_SHORT).show()
                }
            }) { Text(if (busy) "测速中" else if (results.isEmpty()) "开始测速" else "全部重测", color = Accent) }
        }
        Text(
            "在你手机当前的网络上测：接口延迟（ac=list）+ 一部示例影片的首包时间和下载速度（不是直链时先用这个源的解析接口解析）。" +
                "按速度排序，4 个源同时测，每一步 8 秒超时。长按某个源可以单独重测。首页「⚡ 自动」会用这里测出的最快源。",
            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
        if (list.isEmpty()) {
            Text("还没有播放源", Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            return@Column
        }
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(list, key = { it.first.id }) { (src, r) ->
                val testing = src.id in running
                Surface(
                    shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.fillMaxWidth().combinedClickable(
                        onClick = { Toast.makeText(ctx, "长按可以单独重测「${src.name}」", Toast.LENGTH_SHORT).show() },
                        onLongClick = { if (!testing) scope.launch { c.speedTest.runOne(src) } },
                    ),
                ) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            when { testing -> "⏳"; r == null -> "·"; r.ok && r.playOk -> "✅"; r.ok -> "⚠️"; else -> "❌" },
                            fontSize = 16.sp,
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(src.name + if (src.id == current?.id) "（当前）" else "", fontSize = 14.sp,
                                color = if (src.id == current?.id) Accent else MaterialTheme.colorScheme.onSurface)
                            Text(
                                when {
                                    testing -> "测速中…"
                                    r == null -> "未测"
                                    else -> SpeedUi.summary(r) + (if (r.error.isNotEmpty()) "\n${r.error}" else "") +
                                        "\n测于 ${ConfigSyncUi.ago(System.currentTimeMillis(), r.testedAt)}"
                                },
                                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (r != null && r.ok && !testing) Text(
                            "${r.score}ms", fontSize = 12.sp,
                            color = when { !r.playOk -> Color(0xFFFF8A5A); r.score < 1500 -> Color(0xFF3ECF8E); r.score < 4000 -> Color(0xFFE5B53A); else -> Color(0xFFFF8A5A) },
                        )
                    }
                }
            }
            item { Spacer(Modifier.size(24.dp)) }
        }
    }
}
