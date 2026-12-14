package com.vplayer.app.ui.book

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vplayer.app.book.repo.CoverMaker
import com.vplayer.app.book.repo.ImageRef
import com.vplayer.app.ui.theme.Palette
import com.vplayer.app.ui.theme.PosterShape
import com.vplayer.app.ui.theme.posterBrush
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** v1.6 小内存位图缓存（封面 / 漫画页），按字节数限制 */
object BitmapCache {
    private val cache = object : android.util.LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 8).toInt().coerceAtMost(96 * 1024 * 1024)) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    fun get(k: String): Bitmap? = cache.get(k)
    fun put(k: String, b: Bitmap) { cache.put(k, b) }

    suspend fun load(file: File, w: Int): Bitmap? {
        val k = file.path + "@" + w
        get(k)?.let { return it }
        return withContext(Dispatchers.IO) { CoverMaker.decodeSampled(file, w) }?.also { put(k, it) }
    }
}

/** 本地封面文件（导入时已经生成好）；读不到时显示渐变 + 书名 */
@Composable
fun BookCover(path: String, title: String, modifier: Modifier = Modifier, widthPx: Int = 300) {
    val bmp by produceState<Bitmap?>(BitmapCache.get("$path@$widthPx"), path) {
        value = if (path.isBlank()) null else BitmapCache.load(File(path), widthPx)
    }
    Box(modifier.aspectRatio(0.714f).clip(PosterShape).background(posterBrush(title))) {
        val b = bmp
        if (b != null) Image(b.asImageBitmap(), title, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Text(title, color = Palette.TextHi, fontSize = 13.sp, maxLines = 4, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.Center).padding(8.dp))
    }
}

/** 网络封面（搜索结果）：经书架仓库下载到缓存再降采样解码；失败显示渐变 + 书名 */
@Composable
fun RemoteCover(url: String, title: String, headers: Map<String, String> = emptyMap(), modifier: Modifier = Modifier) {
    val c = com.vplayer.app.ui.components.container()
    val bmp by produceState<Bitmap?>(BitmapCache.get("remote:$url"), url) {
        if (url.isBlank() || value != null) return@produceState
        val f = runCatching { c.books.repo.imageFile("_covers", ImageRef(url, headers)) }.getOrNull() ?: return@produceState
        value = BitmapCache.load(f, 240)?.also { BitmapCache.put("remote:$url", it) }
    }
    Box(modifier.aspectRatio(0.714f).clip(PosterShape).background(posterBrush(title))) {
        val b = bmp
        if (b != null) Image(b.asImageBitmap(), title, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Column(Modifier.align(Alignment.Center).padding(8.dp)) {
            Box(Modifier.fillMaxWidth(0.3f).padding(bottom = 6.dp).background(Palette.Amber).aspectRatio(12f))
            Text(title, color = Palette.TextHi, fontSize = 12.sp, maxLines = 4, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** 详情页头部的封面背景（铺满、裁切；模糊由调用方加） */
@Composable
fun CoverBackdrop(url: String, modifier: Modifier) {
    val c = com.vplayer.app.ui.components.container()
    val bmp by produceState<Bitmap?>(BitmapCache.get("remote:$url"), url) {
        if (url.isBlank() || value != null) return@produceState
        val f = runCatching { c.books.repo.imageFile("_covers", ImageRef(url)) }.getOrNull() ?: return@produceState
        value = BitmapCache.load(f, 240)?.also { BitmapCache.put("remote:$url", it) }
    }
    val b = bmp
    if (b != null) Image(b.asImageBitmap(), null, modifier, contentScale = ContentScale.Crop)
    else Box(modifier.background(MaterialTheme.colorScheme.surfaceContainer))
}

/** 阅读主题：深色 / 羊皮纸 / 浅色 */
data class ReaderColors(val bg: Color, val text: Color, val dim: Color, val accent: Color)

fun readerColors(theme: Int): ReaderColors = when (theme) {
    1 -> ReaderColors(Color(0xFFF3EAD7), Color(0xFF3A3024), Color(0xFF8A7B63), Color(0xFFA8741C))
    2 -> ReaderColors(Color(0xFFFAFAF8), Color(0xFF1C1C1E), Color(0xFF7A7A80), Color(0xFFA8741C))
    else -> ReaderColors(Color(0xFF0B0B0C), Color(0xFFD9D9DC), Color(0xFF6E6E74), Palette.Amber)
}

/** 书在书架上的进度文字 */
fun progressLabel(b: com.vplayer.app.book.db.BookEntity): String = when {
    b.lastReadAt == 0L -> if (b.newChapters > 0) "更新 ${b.newChapters} 章" else "未读"
    else -> "${(b.progress * 100).toInt()}%" + (b.durTitle.takeIf { it.isNotBlank() }?.let { " · $it" } ?: "")
}
