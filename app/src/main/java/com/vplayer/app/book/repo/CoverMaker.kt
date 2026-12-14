package com.vplayer.app.book.repo

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import java.io.File
import java.io.FileOutputStream

/** v1.6 封面：从图片字节缩小保存，或者生成文字封面（不联网） */
object CoverMaker {
    const val W = 300
    const val H = 420

    /** 缩小到 300×420 以内保存为 JPEG；解码失败返回 false */
    fun saveScaled(bytes: ByteArray, out: File): Boolean = runCatching {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        if (o.outWidth <= 0 || o.outHeight <= 0) return false
        var s = 1
        while (o.outWidth / (s * 2) >= W && o.outHeight / (s * 2) >= H) s *= 2
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = s }) ?: return false
        val scale = minOf(1f, W.toFloat() / bmp.width, (H * 1.5f) / bmp.height)
        val b2 = if (scale < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt().coerceAtLeast(1), (bmp.height * scale).toInt().coerceAtLeast(1), true) else bmp
        out.parentFile?.mkdirs()
        FileOutputStream(out).use { b2.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        true
    }.getOrDefault(false)

    /** 深色底 + 琥珀色细线 + 书名 / 作者（v1.5 设计：#0B0B0C / #E8B04B） */
    fun textCover(title: String, author: String, out: File, comic: Boolean = false): Boolean = runCatching {
        val bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val seed = (title.hashCode() and 0x7fffffff) % 4
        val tones = listOf(0xFF1C1C1F to 0xFF0B0B0C, 0xFF211E1A to 0xFF0E0D0B, 0xFF1A1D1F to 0xFF0B0C0D, 0xFF1F1C1F to 0xFF0D0B0D)[seed]
        val bg = Paint().apply { shader = LinearGradient(0f, 0f, W.toFloat(), H.toFloat(), tones.first.toInt(), tones.second.toInt(), Shader.TileMode.CLAMP) }
        c.drawRect(0f, 0f, W.toFloat(), H.toFloat(), bg)
        val amber = 0xFFE8B04B.toInt()
        c.drawRect(28f, 52f, 64f, 56f, Paint().apply { color = amber })
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF2F2F3.toInt(); textSize = 34f; isFakeBoldText = true }
        val t = title.take(40)
        val layout = StaticLayout.Builder.obtain(t, 0, t.length, tp, W - 56).setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(6f, 1f).setMaxLines(5).setEllipsize(android.text.TextUtils.TruncateAt.END).build()
        c.save(); c.translate(28f, 76f); layout.draw(c); c.restore()
        val ap = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF8E8E93.toInt(); textSize = 20f }
        if (author.isNotBlank()) c.drawText(author.take(16), 28f, H - 56f, ap)
        val tag = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = amber; textSize = 16f }
        c.drawText(if (comic) "漫画" else "小说", 28f, H - 28f, tag)
        out.parentFile?.mkdirs()
        FileOutputStream(out).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        true
    }.getOrDefault(false)

    /** 按目标宽度降采样解码（阅读器 / 封面都用它，大图不会 OOM） */
    fun decodeSampled(file: File, reqW: Int): Bitmap? = runCatching {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, o)
        if (o.outWidth <= 0) return null
        var s = 1
        while (o.outWidth / (s * 2) >= reqW) s *= 2
        // 超长条漫：高度也限制一下（单边最多 4096 像素，避免一张图占满内存）
        while (o.outHeight / s > 8192) s *= 2
        BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = s })
    }.getOrNull()
}
