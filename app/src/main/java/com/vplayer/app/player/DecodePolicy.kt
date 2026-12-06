package com.vplayer.app.player

/**
 * v1.5.2 解码方式（设置 → 播放器 → 解码方式）：
 * - 自动（默认）：硬解优先；硬解初始化 / 解码失败时，同一地址、同一进度用软解（系统软件解码器 + FFmpeg 音频）重试一次，
 *   还不行再按原来的规则换内核（自动内核：Exo → IJK → 系统）
 * - 硬解优先：硬解排在前面，MediaCodec 列表里的软件解码器和 FFmpeg 音频只作为后备，不自动整体换软解重试
 * - 软解优先：软件解码器排在前面，FFmpeg 音频解码优先于系统（兼容性最好，更耗电）
 *
 * FFmpeg 扩展（org.jellyfin.media3:media3-ffmpeg-decoder 1.5.0+1）在这个 Media3 版本里只提供音频解码
 * （AC3 / E-AC3 / DTS / TrueHD / MP3 / FLAC / ALAC / Opus / Vorbis…）；视频软解用系统自带的软件解码器
 * （c2.android.* / OMX.google.*），HEVC 等系统没有软解的格式由「自动」内核换 IJK（也是 FFmpeg 软解）。
 * 纯逻辑，便于单元测试。
 */
enum class DecodeMode(val id: String, val label: String, val hint: String) {
    AUTO("auto", "自动", "失败自动换软解"),
    HW("hw", "硬解优先", "不自动换软解"),
    SW("sw", "软解优先", "更兼容，更耗电");

    companion object {
        fun of(id: String?): DecodeMode = entries.firstOrNull { it.id.equals(id?.trim(), true) } ?: AUTO
    }
}

object DecodePolicy {
    // DefaultRenderersFactory.EXTENSION_RENDERER_MODE_*（常量值写死，JVM 测试不依赖 media3）
    const val EXT_OFF = 0
    const val EXT_ON = 1
    const val EXT_PREFER = 2

    /** 扩展解码器（FFmpeg）的位置：软解优先 = 排在系统解码器前面；其它 = 系统解码器都不行时才用 */
    fun extensionMode(mode: DecodeMode): Int = if (mode == DecodeMode.SW) EXT_PREFER else EXT_ON

    /** 解码器回退（一个解码器初始化失败换列表里的下一个）：三种方式都开 */
    fun decoderFallback(@Suppress("UNUSED_PARAMETER") mode: DecodeMode): Boolean = true

    /**
     * 解码器排序（稳定排序，同类保持系统给的顺序）：
     * 软解优先 → 纯软件解码器在前；其它 → 硬件加速的在前。
     */
    fun <T> order(all: List<T>, mode: DecodeMode, isSoftware: (T) -> Boolean, isHardware: (T) -> Boolean): List<T> =
        if (mode == DecodeMode.SW) all.filter(isSoftware) + all.filterNot(isSoftware)
        else all.filter(isHardware) + all.filterNot(isHardware)

    /** 解码类错误（PlaybackException：DECODER_INIT_FAILED … DECODING_FORMAT_UNSUPPORTED，含 AUDIO_TRACK_INIT_FAILED） */
    fun isDecoderError(code: Int): Boolean = code in 4001..4005 || code == 5001

    /** 「自动」：硬解失败时先整体换软解重试一次（同一内核、同一进度），已经是软解就不再重试 */
    fun shouldSoftRetry(mode: DecodeMode, errorCode: Int, alreadySoft: Boolean): Boolean =
        mode == DecodeMode.AUTO && !alreadySoft && isDecoderError(errorCode)

    /** 按名字判断是不是软件解码器（拿不到 MediaCodecInfo 时用） */
    fun isSoftwareName(name: String): Boolean {
        val n = name.lowercase()
        return n.startsWith("omx.google.") || n.startsWith("c2.android.") || n.startsWith("c2.google.") ||
            n.contains("ffmpeg") || n.contains(".sw.") || n.endsWith(".sw")
    }

    /** 诊断里显示的一行：「c2.qti.avc.decoder · 硬解」/「FFmpeg · 软解」；没有 = 「—」 */
    fun label(name: String?, software: Boolean?): String {
        if (name.isNullOrBlank()) return "—"
        val soft = software ?: isSoftwareName(name)
        val shown = if (name.lowercase().startsWith("ffmpeg")) "FFmpeg" else name
        return "$shown · ${if (soft) "软解" else "硬解"}"
    }
}

/**
 * v1.5.2 起播提速的参数（纯数据，便于单元测试）：
 * - 加载控制：默认「均衡」起播缓冲 1 秒、卡顿后 2 秒恢复（PlaybackProfiles.BALANCED）；缓冲上限仍按内存（BufferSizing）
 * - 自适应码率：初始带宽估计 600 kbps（以前按国家给的默认值，大陆约几 Mbps，第一片常选最高码率），先低后高；
 *   网速够时 4 秒后就允许升档（默认 10 秒）
 */
object StartupTuning {
    const val START_MS = 1_000
    const val REBUFFER_MS = 2_000
    const val INITIAL_BITRATE = 600_000L
    const val MIN_QUALITY_INCREASE_MS = 4_000
    const val MAX_QUALITY_DECREASE_MS = 20_000
    const val RETAIN_AFTER_DISCARD_MS = 20_000
    const val BANDWIDTH_FRACTION = 0.75f

    /**
     * 第一个分片选哪档（和 AdaptiveTrackSelection 起步一样的规则）：
     * 可用带宽 = 估计 × [BANDWIDTH_FRACTION]，选不超过它的最高一档；都超过就选最低档。
     * @return 下标（按 [bitrates] 原顺序）
     */
    fun initialPick(bitrates: List<Long>, estimate: Long = INITIAL_BITRATE): Int {
        if (bitrates.isEmpty()) return -1
        val budget = (estimate * BANDWIDTH_FRACTION).toLong()
        val fits = bitrates.withIndex().filter { it.value <= budget }
        return (fits.maxByOrNull { it.value } ?: bitrates.withIndex().minBy { it.value }).index
    }
}
