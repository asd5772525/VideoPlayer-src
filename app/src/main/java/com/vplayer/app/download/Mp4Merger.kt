package com.vplayer.app.download

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import com.vplayer.app.util.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume

/**
 * v1.4（实验）：把下载好的 HLS（TS / fMP4 分片 + 本地 index.m3u8）用 Media3 Transformer 合并成一个 MP4。
 * 不加任何效果时 Transformer 只转封装（不重新编码画面）；音频编码 MP4 不支持时会转成 AAC。
 * 失败（格式不支持、设备编码器问题、时长对不上）就保留原来的分片，返回 null，离线播放不受影响。
 */
@OptIn(UnstableApi::class)
object Mp4Merger {

    /** 合并结果时长和播放列表时长差多少以内才算成功（毫秒） */
    fun durationOk(expectedMs: Long, actualMs: Long): Boolean =
        expectedMs <= 0 || (actualMs > 0 && kotlin.math.abs(expectedMs - actualMs) <= maxOf(3_000L, expectedMs / 50))

    suspend fun merge(context: Context, index: File, expectedMs: Long): File? {
        val out = File(index.parentFile, "merged.mp4")
        val tmp = File(index.parentFile, "merged.part.mp4")
        tmp.delete()
        val result = withContext(Dispatchers.Main) {
            suspendCancellableCoroutine<Pair<Boolean, Long>> { cont ->
                val item = MediaItem.Builder().setUri(Uri.fromFile(index)).setMimeType(MimeTypes.APPLICATION_M3U8).build()
                val t = Transformer.Builder(context)
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                            if (cont.isActive) cont.resume(true to exportResult.durationMs)
                        }
                        override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                            AppLog.w("merge", "合并 MP4 失败：${exportException.errorCodeName} ${exportException.message}")
                            if (cont.isActive) cont.resume(false to 0L)
                        }
                    })
                    .build()
                runCatching { t.start(EditedMediaItem.Builder(item).build(), tmp.absolutePath) }
                    .onFailure { AppLog.w("merge", "无法开始合并：${it.message}"); if (cont.isActive) cont.resume(false to 0L) }
                cont.invokeOnCancellation { runCatching { t.cancel() } }
            }
        }
        val (ok, dur) = result
        if (!ok || !tmp.exists() || tmp.length() == 0L || !durationOk(expectedMs, dur)) {
            if (ok) AppLog.w("merge", "合并结果时长不对：期望 ${expectedMs}ms 实际 ${dur}ms，保留分片")
            tmp.delete()
            return null
        }
        out.delete()
        if (!tmp.renameTo(out)) { tmp.delete(); return null }
        // 合并成功：删掉分片、key、init 段和本地播放列表
        index.parentFile?.listFiles()?.forEach { f ->
            if (f.name != out.name && f.name != tmp.name && (f.name.startsWith("seg_") || f.name.startsWith("key_") || f.name.startsWith("init_") || f.name == "index.m3u8")) f.delete()
        }
        AppLog.i("merge", "已合并为 MP4：${out.length() / 1024} KB，时长 ${dur}ms")
        return out
    }

    /** 播放列表总时长（毫秒） */
    fun playlistDurationMs(playlist: String): Long = (SegmentMirror.durations(playlist).sum() * 1000).toLong()
}
