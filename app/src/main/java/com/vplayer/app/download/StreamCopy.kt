package com.vplayer.app.download

import com.vplayer.app.data.net.ThroughputMeter
import java.io.InputStream

/**
 * v1.5.1 下载写盘：OkHttp 的流每次只给 ≤ 8KB（一个 okio 段），以前读一块写一块，
 * 每个分片 / 分块就是几百次小的同步写。现在先在内存里凑满 [BUF]（256KB）再写一次；
 * 每读到一块就记进网速表（下载页的实时速度不用等整个分片下完）。
 */
object StreamCopy {
    const val BUF = 256 * 1024

    /**
     * @param write 写一块（数据, 长度）；调用次数 ≈ 总大小 / [BUF]
     * @param onBytes 每读到一块回调一次（给进度用，可空）
     * @return 总字节数
     */
    fun copy(
        input: InputStream, meter: ThroughputMeter?, onBytes: ((Long) -> Unit)? = null,
        /** 任务被暂停 / 删除时返回 true：读完当前这一小块就停（以前要等整个分片下完才停） */
        cancelled: () -> Boolean = { false },
        write: (ByteArray, Int) -> Unit,
    ): Long {
        val buf = ByteArray(BUF)
        var pos = 0
        var total = 0L
        while (true) {
            if (cancelled()) throw kotlinx.coroutines.CancellationException("下载已暂停")
            val n = input.read(buf, pos, BUF - pos)
            if (n < 0) break
            if (n == 0) continue
            pos += n
            total += n
            meter?.add(n.toLong())
            onBytes?.invoke(n.toLong())
            if (pos == BUF) { write(buf, pos); pos = 0 }
        }
        if (pos > 0) write(buf, pos)
        return total
    }
}

/** v1.5.1 下载重试的等待时间（纯函数）：指数退避，限流（429 / 503）等得更久 */
object DownloadBackoff {
    fun delayMs(attempt: Int, httpCode: Int): Long {
        val a = attempt.coerceIn(0, 6)
        return if (httpCode == 429 || httpCode == 503) minOf(1500L shl a, 10_000L) else minOf(500L shl a, 8_000L)
    }
}
