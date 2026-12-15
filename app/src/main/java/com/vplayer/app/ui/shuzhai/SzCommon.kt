package com.vplayer.app.ui.shuzhai

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.vplayer.app.shuzhai.core.SzNet
import com.vplayer.app.ui.theme.Palette
import com.vplayer.app.ui.theme.PosterShape
import com.vplayer.app.ui.theme.posterBrush
import java.io.File

fun copyText(ctx: Context, label: String, text: String) {
    (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(label, text))
    Toast.makeText(ctx, "已复制", Toast.LENGTH_SHORT).show()
}

fun toast(ctx: Context, msg: String) = Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()

/** 网络图片（带 Referer，很多站点禁止外链） */
fun remoteRequest(ctx: Context, url: String, referer: String?): ImageRequest =
    ImageRequest.Builder(ctx).data(if (url.startsWith("//")) "https:$url" else url)
        .addHeader("User-Agent", SzNet.UA).apply { if (!referer.isNullOrEmpty()) addHeader("Referer", referer) }
        .crossfade(false).build()

/** 封面：本地文件（书架）或网络地址（搜索 / 浏览）；读不到时显示渐变 + 书名 */
@Composable
fun SzCover(title: String, modifier: Modifier = Modifier, file: File? = null, url: String? = null, referer: String? = null, version: Long = 0, ratio: Float = 0.714f) {
    val ctx = LocalContext.current
    var failed by remember(file, url, version) { mutableStateOf(false) }
    Box(modifier.aspectRatio(ratio).clip(PosterShape).background(posterBrush(title))) {
        val model: Any? = when {
            file != null && file.exists() -> ImageRequest.Builder(ctx).data(file).memoryCacheKey(file.path + "@" + version).diskCacheKey(file.path + "@" + version).build()
            !url.isNullOrBlank() -> remoteRequest(ctx, url, referer)
            else -> null
        }
        if (model != null && !failed) AsyncImage(model, title, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, onError = { failed = true })
        if (model == null || failed) Column(Modifier.align(Alignment.Center).padding(8.dp)) {
            Box(Modifier.fillMaxWidth(0.3f).padding(bottom = 6.dp).background(Palette.Amber).aspectRatio(12f))
            Text(title, color = Palette.TextHi, fontSize = 12.sp, maxLines = 4, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** 阅读主题：6 种（深色 / 羊皮纸 / 浅色 / 护眼绿 / 墨水屏 Kindle / 夜间蓝） */
data class ReaderColors(val bg: Color, val text: Color, val dim: Color, val accent: Color, val name: String)

val READER_THEMES = listOf(
    ReaderColors(Color(0xFF0B0B0C), Color(0xFFD9D9DC), Color(0xFF6E6E74), Palette.Amber, "深色"),
    ReaderColors(Color(0xFFF4ECD8), Color(0xFF3A3024), Color(0xFF8A7B63), Color(0xFFA8741C), "羊皮纸"),
    ReaderColors(Color(0xFFFAFAF8), Color(0xFF1C1C1E), Color(0xFF7A7A80), Color(0xFFA8741C), "浅色"),
    ReaderColors(Color(0xFFCCE8CF), Color(0xFF233025), Color(0xFF5E7561), Color(0xFF3E7A47), "护眼"),
    ReaderColors(Color(0xFFEDEDE8), Color(0xFF111111), Color(0xFF6A6A66), Color(0xFF333333), "Kindle"),
    ReaderColors(Color(0xFF16202B), Color(0xFFB9C6D3), Color(0xFF61707F), Color(0xFF7FB0E0), "夜蓝"),
)

fun readerColors(theme: Int) = READER_THEMES.getOrElse(theme) { READER_THEMES[0] }

fun minutesText(secs: Long): String = when {
    secs < 60 -> "不到 1 分钟"
    secs < 3600 -> "${secs / 60} 分钟"
    else -> "${secs / 3600} 小时 ${secs % 3600 / 60} 分"
}
