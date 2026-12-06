package com.vplayer.app.util

import com.vplayer.app.data.net.NetFormat
import com.vplayer.app.data.net.NetSnapshot

/**
 * v1.5.1「播放诊断」：播放页信息面板里打开，每秒刷新；「复制诊断」把同样的内容（主机名打码成 ***.com）复制出来，
 * 方便发给维护者；首帧和退出播放时同样的一行写进应用日志（「我的 → 导出日志」）。纯函数，便于单元测试。
 */
data class DiagInput(
    val kernel: String,
    /** IJK / 系统播放器自己联网，App 网络层看不到 DNS / 建连 / 首字节 */
    val appNetwork: Boolean,
    val snap: NetSnapshot,
    /** 当前速度（Exo = App 网络层实测；IJK = 内核 tcpSpeed；拿不到 = -1） */
    val speedBps: Long,
    val bufferMs: Long,
    val bufferPct: Int,
    val url: String,
    val isLocal: Boolean,
    val preset: String,
    val ttffMs: Long,
    val resolveMs: Long,
    // ---- v1.5.2 ----
    /** 解码方式（自动 / 硬解优先 / 软解优先），空 = 不显示 */
    val decodeMode: String = "",
    /** 「c2.qti.avc.decoder · 硬解」，空 = 不显示 */
    val videoDecoder: String = "",
    val audioDecoder: String = "",
    /** 媒体主机预热「DNS 12 ms · 连接 48 ms」，空 = 不显示 */
    val prewarm: String = "",
    /** 首帧还没出来：已经等了多久（毫秒）；-1 = 不在等 */
    val ttffWaitMs: Long = -1,
)

object PlaybackDiag {
    fun rows(d: DiagInput): List<Pair<String, String>> {
        val s = d.snap
        val na = "—（${d.kernel} 内核自己联网）"
        val host = if (d.isLocal) "本地文件" else NetFormat.maskHost(runCatching { java.net.URI(d.url).host.orEmpty() }.getOrDefault(""))
        return buildList {
            add("内核" to d.kernel + if (d.preset.isNotBlank()) " · ${d.preset}" else "")
            if (d.decodeMode.isNotBlank()) add("解码方式" to d.decodeMode)
            if (d.videoDecoder.isNotBlank()) add("视频解码" to d.videoDecoder)
            if (d.audioDecoder.isNotBlank()) add("音频解码" to d.audioDecoder)
            add("地址" to host + if (s.protocol.isNotBlank()) " · ${s.protocol}" else "")
            if (d.appNetwork) {
                add("DNS" to "${NetFormat.ms(s.dns)}（平均 ${NetFormat.ms(s.dnsAvg)}）")
                add("建连" to "${NetFormat.ms(s.connect)}（平均 ${NetFormat.ms(s.connectAvg)}）")
                add("首字节" to "${NetFormat.ms(s.ttfb)}（平均 ${NetFormat.ms(s.ttfbAvg)}）")
                if (d.prewarm.isNotBlank()) add("预热" to d.prewarm)
            } else {
                add("DNS / 建连 / 首字节" to na)
            }
            add("当前速度" to NetFormat.speed(d.speedBps))
            add("平均速度" to if (d.appNetwork) NetFormat.speed(s.avgBps) else "—")
            if (d.appNetwork) {
                add("已下载" to formatMb(s.totalBytes))
                add("请求" to "${s.requests} 次 · 成功 ${s.ok} · 失败 ${s.failures} · 重试 ${s.retries}")
            }
            add("缓冲" to "%.1f 秒 · %d%%".format(java.util.Locale.US, d.bufferMs / 1000f, d.bufferPct))
            add("起播" to when {
                d.ttffMs > 0 -> "${d.ttffMs} ms"
                d.ttffWaitMs >= 0 -> "等待首帧 %.1f 秒".format(java.util.Locale.US, d.ttffWaitMs / 1000f)
                else -> "—"
            } + if (d.resolveMs > 0) "（解析 ${d.resolveMs} ms）" else "")
            if (s.lastError.isNotBlank()) add("最近错误" to NetFormat.maskUrls(s.lastError))
        }
    }

    /** 复制诊断：多行文本，主机名打码 */
    fun text(d: DiagInput, header: String): String = buildString {
        append("【播放诊断】").append(header).append('\n')
        rows(d).forEach { (k, v) -> append(k).append("：").append(v).append('\n') }
    }.let { NetFormat.maskUrls(it) }.trimEnd()

    /** 写进应用日志的一行 */
    fun logLine(d: DiagInput): String = rows(d).joinToString(" | ") { (k, v) -> "$k=$v" }.let { NetFormat.maskUrls(it) }

    private fun formatMb(b: Long) = if (b >= 1024 * 1024) "%.1f MB".format(java.util.Locale.US, b / 1048576f) else "${b / 1024} KB"
}
