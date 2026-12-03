package com.vplayer.app.player

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import com.vplayer.app.data.net.DEFAULT_UA
import com.vplayer.app.data.net.Http
import com.vplayer.app.data.prefs.SettingsRepository
import com.vplayer.app.player.ad.AdFilterResult
import com.vplayer.app.player.ad.AdFilteringParserFactory
import com.vplayer.app.player.ad.AdRule
import com.vplayer.app.util.AppLog
import com.vplayer.app.player.engine.ExoEngine
import com.vplayer.app.player.engine.Kernel
import com.vplayer.app.player.engine.NativeEngine
import com.vplayer.app.player.engine.PlaybackProfile
import com.vplayer.app.player.engine.PlaybackProfiles
import com.vplayer.app.player.engine.PlayerEngine
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import androidx.media3.exoplayer.hls.playlist.DefaultHlsPlaylistParserFactory
import java.io.File

/**
 * 全局唯一的 ExoPlayer 持有者。
 * - 详情页打开即对续播集 [prewarm]（setMediaSource + prepare，不播放），进入播放页直接起播
 * - 缓冲参数按加载策略（极速起播 / 均衡 / 流畅优先 / 自定义），见 PlaybackProfiles
 * - OkHttp 数据源（共享连接池 / DNS 缓存）+ SimpleCache LRU 边播边缓存
 * - 硬解开关：关闭时优先选择软件解码器
 */
@OptIn(UnstableApi::class)
class PlayerManager(private val context: Context, private val settings: SettingsRepository) {

    private var player: ExoPlayer? = null
    private var configKey: String? = null

    /** 当前已 prepare 的媒体 key（vodKey|line|ep），用于播放页复用预热结果 */
    var preparedKey: String? = null
        private set
    var preparedUrl: String? = null
        private set

    /** 播放页正在使用 */
    var inUse: Boolean = false

    val bandwidthMeter: DefaultBandwidthMeter by lazy { DefaultBandwidthMeter.getSingletonInstance(context) }

    companion object {
        @Volatile
        private var simpleCache: SimpleCache? = null

        fun cache(context: Context, sizeMb: Int): SimpleCache = simpleCache ?: synchronized(this) {
            simpleCache ?: SimpleCache(
                File(context.cacheDir, "media"),
                LeastRecentlyUsedCacheEvictor(sizeMb.coerceAtLeast(64).toLong() * 1024 * 1024),
                StandaloneDatabaseProvider(context),
            ).also { simpleCache = it }
        }

        fun isHlsUrl(url: String) = url.lowercase().let { it.contains(".m3u8") || it.contains("/m3u8") }

        private val softwarePreferredSelector = MediaCodecSelector { mimeType, requiresSecure, requiresTunneling ->
            val all = MediaCodecUtil.getDecoderInfos(mimeType, requiresSecure, requiresTunneling)
            val sw = all.filter { it.softwareOnly }
            if (sw.isEmpty()) all else sw + all.filterNot { it.softwareOnly }
        }
    }

    /** 当前加载策略（极速 / 均衡 / 流畅 / 自定义） */
    fun profile(): PlaybackProfile = PlaybackProfiles.of(settings.state.value)

    // v1.5.1 播放用的 OkHttp：Http.player —— 共享全局连接池 / DNS 缓存 / HTTP/2，不写 http 磁盘缓存、不要 gzip，
    // 记录实时网速和播放诊断；超时按加载策略
    private fun mediaClient(): OkHttpClient {
        val pf = profile()
        return Http.player(pf.connectTimeoutSec, pf.readTimeoutSec)
    }

    /** v1.5.1 当前播放会话的网络统计（实时网速 / 播放诊断） */
    val netStats get() = Http.playerStats

    /** 分片失败：指数退避重试，403/404 不重试（交给自动换线） */
    private val retryPolicy by lazy { MediaRetryPolicy { Http.playerStats } }

    /** 缓冲字节上限（按内存） */
    val targetBufferBytes: Int by lazy {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
        BufferSizing.targetBytes(am?.memoryClass ?: 192, am?.isLowRamDevice == true)
    }

    private fun dataSourceFactory(local: Boolean, headers: Map<String, String> = emptyMap()): DataSource.Factory {
        val http = if (headers.isEmpty()) OkHttpDataSource.Factory(mediaClient()).setUserAgent(DEFAULT_UA) else {
            val ua = headers.entries.firstOrNull { it.key.equals("User-Agent", true) }?.value
            OkHttpDataSource.Factory(mediaClient())
                .setUserAgent(ua?.takeIf { it.isNotBlank() } ?: DEFAULT_UA)
                .setDefaultRequestProperties(headers.filterKeys { !it.equals("User-Agent", true) && it.isNotBlank() })
        }
        val upstream = DefaultDataSource.Factory(context, http)
        if (local) return upstream
        return CacheDataSource.Factory()
            .setCache(cache(context, profile().cacheMb))
            .setUpstreamDataSourceFactory(upstream)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    /**
     * @param headers 解析接口配置的请求头（Referer / User-Agent），播放解析出的地址时同样带上
     * @param adRule 非空时对 HLS media playlist 去插播广告
     */
    fun buildMediaSource(
        url: String,
        mediaId: String,
        forceHls: Boolean = false,
        headers: Map<String, String> = emptyMap(),
        adRule: AdRule? = null,
    ): MediaSource {
        val local = url.startsWith("/") || url.startsWith("file:")
        val uri = if (url.startsWith("/")) Uri.fromFile(File(url)) else Uri.parse(url)
        val hls = forceHls || isHlsUrl(url)
        val item = MediaItem.Builder().setUri(uri).setMediaId(mediaId)
            .apply { if (hls) setMimeType(MimeTypes.APPLICATION_M3U8) }
            .build()
        val dsf = dataSourceFactory(local, headers)
        return if (hls) HlsMediaSource.Factory(dsf).setAllowChunklessPreparation(true)
            .setLoadErrorHandlingPolicy(retryPolicy)
            .apply {
                if (adRule != null) setPlaylistParserFactory(
                    AdFilteringParserFactory(DefaultHlsPlaylistParserFactory(), adRule) { r -> onAdFiltered(mediaId, r) }
                )
            }
            .createMediaSource(item)
        else ProgressiveMediaSource.Factory(dsf).setLoadErrorHandlingPolicy(retryPolicy).createMediaSource(item)
    }

    /** 获取（或按最新设置重建）播放器，必须在主线程调用 */
    fun obtain(): ExoPlayer {
        val s = settings.state.value
        val pf = profile()
        val key = "${s.hwDecode}|${pf.minBufferMs}|${pf.maxBufferMs}|${pf.startMs}|${pf.rebufferMs}"
        player?.let { if (key == configKey) return it }
        player?.release()
        preparedKey = null
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(pf.minBufferMs, pf.maxBufferMs, pf.startMs, pf.rebufferMs)
            // 起播 / 卡顿恢复按时长；最多缓冲多少还受内存大小限制（v1.5.1）
            .setTargetBufferBytes(targetBufferBytes)
            .setPrioritizeTimeOverSizeThresholds(true)
            .setBackBuffer(10_000, true)
            .build()
        val renderers = DefaultRenderersFactory(context)
            .setEnableDecoderFallback(true)
            .setMediaCodecSelector(if (s.hwDecode) MediaCodecSelector.DEFAULT else softwarePreferredSelector)
        val p = ExoPlayer.Builder(context, renderers)
            .setLoadControl(loadControl)
            .setBandwidthMeter(bandwidthMeter)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory(false)).setLoadErrorHandlingPolicy(retryPolicy))
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .build()
        // v1.4：播放列表里的下一集（片尾前 2 分钟才加入）只预缓冲前 30 秒，不和当前集抢带宽
        if (pf.preloadNext) runCatching { p.preloadConfiguration = ExoPlayer.PreloadConfiguration(NextPreload.PRELOAD_US) }
        player = p
        configKey = key
        return p
    }

    /** 去广告结果回调（播放页订阅后弹提示）；在加载线程调用 */
    @Volatile
    var adListener: ((mediaId: String, AdFilterResult) -> Unit)? = null

    private fun onAdFiltered(mediaId: String, r: AdFilterResult) {
        AppLog.i("ad", "已去除 ${r.removedSegments} 个插播分片（${"%.1f".format(r.removedSeconds)}s / 共 ${"%.0f".format(r.totalSeconds)}s）$mediaId")
        adListener?.invoke(mediaId, r)
    }

    /** 预热：提前 prepare 但不播放，进入播放页即可秒开 */
    fun prewarm(key: String, url: String, startMs: Long, headers: Map<String, String> = emptyMap(), adRule: AdRule? = null) {
        if (inUse) return
        if (preparedKey == key && preparedUrl == url) return
        val p = obtain()
        p.playWhenReady = false
        p.setMediaSource(buildMediaSource(url, key, headers = headers, adRule = adRule), startMs.coerceAtLeast(0))
        p.prepare()
        preparedKey = key
        preparedUrl = url
    }

    fun markPrepared(key: String, url: String) {
        preparedKey = key
        preparedUrl = url
    }

    fun stop() {
        player?.let {
            it.stop()
            it.clearMediaItems()
        }
        preparedKey = null
        preparedUrl = null
    }

    /** 按内核创建播放引擎：ExoPlayer 复用全局实例；IJK / 系统播放器每个播放页单独创建 */
    fun engine(kind: Kernel): PlayerEngine = when (kind) {
        Kernel.IJK, Kernel.SYSTEM -> NativeEngine(context, kind, { profile() }, { settings.state.value.hwDecode }) { id, r -> onAdFiltered(id, r) }
        else -> ExoEngine(this)
    }

    fun releaseAll() {
        player?.release()
        player = null
        configKey = null
        preparedKey = null
    }
}
