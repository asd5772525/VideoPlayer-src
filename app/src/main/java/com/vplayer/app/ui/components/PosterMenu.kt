package com.vplayer.app.ui.components

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vplayer.app.data.db.FavoriteEntity
import com.vplayer.app.data.model.Vod
import com.vplayer.app.data.model.vodKey
import com.vplayer.app.ui.switcher.SwitchSourceSheet
import com.vplayer.app.ui.theme.Accent
import com.vplayer.app.ui.theme.Bad
import com.vplayer.app.util.Watched
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** 长按的那张封面 */
data class PosterTarget(
    val sourceId: String, val vodId: String, val name: String, val pic: String = "", val year: String = "",
    val hint: Vod? = null,
    /** 在观看历史里（菜单多一项「从历史移除」） */
    val inHistory: Boolean = false,
)

@Stable
class PosterMenuState {
    var target by mutableStateOf<PosterTarget?>(null)
    fun show(t: PosterTarget) { target = t }
}

@Composable
fun rememberPosterMenu(): PosterMenuState = remember { PosterMenuState() }

/**
 * v1.4 封面长按快捷菜单：播放 / 收藏 / 下载 / 换源 /（历史里）从历史移除。
 * 每个用到封面的页面放一个 [PosterMenuHost]，长按时 [PosterMenuState.show]。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PosterMenuHost(state: PosterMenuState) {
    val t = state.target ?: return
    val c = container()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val key = vodKey(t.sourceId, t.vodId)
    val fav by remember(key) { c.db.favoriteDao().observeIsFav(key) }.collectAsState(initial = false)
    var step by remember(key) { mutableStateOf(0) }          // 0 菜单 1 下载加载中 2 下载选集 3 换源
    var dl by remember(key) { mutableStateOf<DlData?>(null) }

    fun close() { state.target = null }

    when (step) {
        2 -> dl?.let { d ->
            DownloadSheet(d.vod, d.line, null, d.downloaded, d.watched, onDismiss = { close() }) { eps ->
                val src = d.source
                scope.launch { if (eps.isNotEmpty()) c.downloads.enqueue(src, d.vod, d.line, eps) }
                if (eps.isNotEmpty()) Toast.makeText(ctx, "已加入下载 · ${eps.size} 集", Toast.LENGTH_SHORT).show()
                close()
            }
        }
        3 -> SwitchSourceSheet(t.name, t.year, t.sourceId, t.hint?.lines?.maxOfOrNull { it.episodes.size } ?: 0, onDismiss = { close() }) { h ->
            close()
            c.launcher.open(ctx, h.source, h.vod)
        }
        else -> ModalBottomSheet(onDismissRequest = { close() }, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
                Text(t.name, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 8.dp, bottom = 8.dp))
                MenuRow(Icons.Default.PlayArrow, "播放") { close(); c.launcher.open(ctx, t.sourceId, t.vodId, t.name, t.pic) }
                MenuRow(if (fav) Icons.Default.Favorite else Icons.Default.FavoriteBorder, if (fav) "取消收藏" else "收藏", tint = if (fav) Accent else null) {
                    scope.launch {
                        if (fav) c.db.favoriteDao().delete(key)
                        else {
                            val v = t.hint ?: c.sources.byId(t.sourceId)?.let { s -> runCatching { c.cms.detail(s, t.vodId) }.getOrNull() }
                            val n = v?.lines?.maxOfOrNull { it.episodes.size } ?: 0
                            c.db.favoriteDao().upsert(FavoriteEntity(key, t.sourceId, t.vodId, t.name, v?.pic ?: t.pic, v?.remarks ?: "", n, n, false, System.currentTimeMillis()))
                        }
                        Toast.makeText(ctx, if (fav) "已取消收藏" else "已收藏", Toast.LENGTH_SHORT).show()
                    }
                    close()
                }
                MenuRow(Icons.Default.Download, if (step == 1) "读取剧集" else "下载", busy = step == 1) {
                    if (step == 1) return@MenuRow
                    step = 1
                    scope.launch {
                        val d = loadDl(c, t)
                        if (d == null) { Toast.makeText(ctx, "读取剧集失败", Toast.LENGTH_SHORT).show(); step = 0 }
                        else { dl = d; step = 2 }
                    }
                }
                MenuRow(Icons.Default.SwapHoriz, "换源") { step = 3 }
                if (t.inHistory) MenuRow(Icons.Default.DeleteOutline, "从历史移除", tint = Bad) {
                    scope.launch { c.db.playbackDao().deleteHistory(key) }
                    close()
                }
            }
        }
    }
}

private class DlData(val source: com.vplayer.app.data.model.Source, val vod: Vod, val line: Int, val downloaded: Set<Int>, val watched: Set<Int>)

private suspend fun loadDl(c: com.vplayer.app.AppContainer, t: PosterTarget): DlData? {
    val src = c.sources.byId(t.sourceId) ?: return null
    val v = runCatching { c.cms.detail(src, t.vodId) }.getOrNull()?.takeIf { it.lines.isNotEmpty() }
        ?: t.hint?.takeIf { it.lines.isNotEmpty() } ?: return null
    val key = vodKey(t.sourceId, t.vodId)
    val h = c.db.playbackDao().history(key)
    val remembered = c.launcher.lineMemory.fastestLine(key)?.let { n -> v.lines.indexOfFirst { it.name == n } }?.takeIf { it >= 0 }
    val line = h?.lineIndex?.takeIf { it in v.lines.indices } ?: remembered ?: 0
    val done = c.db.downloadDao().byStatus(listOf(com.vplayer.app.data.db.DownloadEntity.STATUS_DONE))
        .filter { it.vodKey == key }.map { it.epIndex }.toSet()
    val watched = runCatching {
        c.db.playbackDao().observeProgress(key).first()
    }.getOrDefault(emptyList()).filter { Watched.isWatched(it.position, it.duration) }.map { it.epIndex }.toSet()
    return DlData(src, v, line, done, watched)
}

@Composable
private fun MenuRow(icon: ImageVector, text: String, tint: androidx.compose.ui.graphics.Color? = null, busy: Boolean = false, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (busy) CircularProgressIndicator(Modifier.size(20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, strokeWidth = 2.dp)
        else Icon(icon, null, tint = tint ?: MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(14.dp))
        Text(text, fontSize = 15.sp, color = tint ?: MaterialTheme.colorScheme.onSurface)
    }
}
