package com.vplayer.app.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import com.vplayer.app.data.net.NetStats

/**
 * v1.5.1 分片 / 播放列表加载失败时的重试（纯逻辑，便于单元测试）。
 * ExoPlayer 默认：每个分片最多重试 3 次，间隔 0 / 1 / 2 秒，404 / 403 这类永久错误也照样重试——
 * 线路已经坏了还要白等好几秒才轮到 App 自己换线。现在：
 * - 网络错误 / 超时 / 5xx / 408 / 429：指数退避 300ms → 600ms → 1.2s → 2.4s → 4s（封顶），最多 [MAX_RETRIES] 次
 * - 其它 4xx（403 / 404 / 410…）：不重试，立刻报错，交给自动换线 / 换解析
 */
object RetryBackoff {
    const val MAX_RETRIES = 5
    const val BASE_MS = 300L
    const val CAP_MS = 4000L

    fun isPermanent(httpCode: Int): Boolean = httpCode in 400..499 && httpCode != 408 && httpCode != 429

    /** @param errorCount 这是第几次失败（从 1 开始）；@return 等多久再试，-1 = 不再重试 */
    fun delayMs(errorCount: Int, httpCode: Int): Long {
        if (isPermanent(httpCode)) return -1
        if (errorCount > MAX_RETRIES) return -1
        val d = BASE_MS shl (errorCount - 1).coerceIn(0, 10)
        return minOf(d, CAP_MS)
    }
}

@OptIn(UnstableApi::class)
class MediaRetryPolicy(private val stats: () -> NetStats?) : DefaultLoadErrorHandlingPolicy(RetryBackoff.MAX_RETRIES) {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        // 解析错误等不该重试的，保持 ExoPlayer 的判断
        val base = super.getRetryDelayMsFor(loadErrorInfo)
        if (base == C.TIME_UNSET) return C.TIME_UNSET
        val code = (loadErrorInfo.exception as? HttpDataSource.InvalidResponseCodeException)?.responseCode ?: 0
        val d = RetryBackoff.delayMs(loadErrorInfo.errorCount, code)
        if (d < 0) return C.TIME_UNSET
        stats()?.onRetry()
        return d
    }

    override fun getMinimumLoadableRetryCount(dataType: Int): Int = RetryBackoff.MAX_RETRIES
}

/**
 * v1.5.1 缓冲上限按内存定：ExoPlayer 默认按「时长」缓冲（prioritizeTimeOverSizeThresholds），
 * 「流畅优先」的 120 秒遇到高码率片源可能吃掉一两百 MB，小内存手机会被系统杀掉 / 频繁 GC 卡顿。
 * 起播和卡顿恢复仍按时长（够了就播），只是「最多缓冲多少」再受字节数限制。
 * @param memoryClassMb ActivityManager.memoryClass（单个 App 的堆上限，常见 192 / 256 / 512）
 */
object BufferSizing {
    fun targetBytes(memoryClassMb: Int, lowRam: Boolean): Int {
        val mb = (memoryClassMb / 4).coerceIn(16, 96)
        return (if (lowRam) minOf(mb, 24) else mb) * 1024 * 1024
    }
}
