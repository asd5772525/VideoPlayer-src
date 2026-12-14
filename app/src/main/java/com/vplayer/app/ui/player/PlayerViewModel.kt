package com.vplayer.app.ui.player

import androidx.annotation.OptIn
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.vplayer.app.AppContainer
import com.vplayer.app.data.db.HistoryEntity
import com.vplayer.app.data.db.ProgressEntity
import com.vplayer.app.data.db.ShowPrefEntity
import com.vplayer.app.data.model.Source
import com.vplayer.app.data.model.Vod
import com.vplayer.app.data.model.vodKey
import com.vplayer.app.player.AdRules
import com.vplayer.app.player.Failover
import com.vplayer.app.player.HoldSeek
import com.vplayer.app.player.StallWatchdog
import com.vplayer.app.player.EpisodeCheck
import com.vplayer.app.player.DecodeMode
import com.vplayer.app.player.DecodePolicy
import com.vplayer.app.data.net.MediaPrewarm
import com.vplayer.app.player.NextPreload
import com.vplayer.app.player.Resolved
import com.vplayer.app.player.ad.AdRule
import com.vplayer.app.util.AppLog
import com.vplayer.app.util.DiagInput
import com.vplayer.app.util.PlaybackDiag
import com.vplayer.app.player.engine.Kernel
import com.vplayer.app.player.engine.KernelPolicy
import com.vplayer.app.player.engine.MediaRequest
import com.vplayer.app.player.engine.NativeEngine
import com.vplayer.app.player.engine.PlayerEngine
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import com.vplayer.app.data.db.FavoriteEntity
import com.vplayer.app.util.Watched
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import com.vplayer.app.data.cms.SourceHit
import com.vplayer.app.data.cms.SwitchPlan
import com.vplayer.app.ui.switcher.findAlternatives
import com.vplayer.app.util.ErrKind
import com.vplayer.app.util.ErrStage
import com.vplayer.app.util.ErrorMapper
import com.vplayer.app.util.FriendlyError
import com.vplayer.app.util.NextCountdown
import com.vplayer.app.util.SleepTimer

data class PlayerUiState(
    val vod: Vod? = null,
    val line: Int = 0,
    val ep: Int = 0,
    val title: String = "",
    val epName: String = "",
    val loading: Boolean = true,
    /** v1.3 人话错误（标题 + 建议，原始信息在 detail） */
    val error: FriendlyError? = null,
    val resumeAt: Long = 0,
    val showResume: Boolean = false,
    val speed: Float = 1f,
    val resizeMode: Int = 0,
    val introSec: Int = 0,
    val outroSec: Int = 0,
    val autoNext: Boolean = true,
    val longPressSpeed: Float = 3f,
    val isLocal: Boolean = false,
    val isDirect: Boolean = true,
    val parseName: String = "",
    /** 长按提示：「快进 3x ▶▶」/「◀◀ 快退 3x」，null = 没在长按 */
    val holdLabel: String? = null,
    /** 当前播放内核 */
    val kernel: Kernel = Kernel.EXO,
    /** 本片手动指定的内核（播放器面板里切换），AUTO = 按设置 */
    val kernelPick: Kernel = Kernel.AUTO,
    // ---- v1.3 ----
    val sourceName: String = "",
    /** 片尾「N 秒后播放下一集」倒计时，null = 不显示 */
    val countdown: Int? = null,
    /** 睡眠定时：0 关 / -1 本集结束 / 分钟 */
    val sleepMode: Int = 0,
    val sleepDeadline: Long = 0,
    /** 彻底播不了时推荐的其它源（最快的） */
    val suggestion: SourceHit? = null,
    val suggesting: Boolean = false,
    /** 片头片尾是否是本剧单独设置的（否则用全局默认） */
    val skipIsCustom: Boolean = false,
    // ---- v1.4（详情页并入播放页）----
    /** 封面（加载时在画面区域当占位） */
    val pic: String = "",
    /** 首帧已经出来（之前显示封面 / 骨架） */
    val firstFrame: Boolean = false,
    /** 线路测速：原始下标 -> ms（null 测速中，-1 超时）；没测的不在表里 */
    val latency: Map<Int, Long?> = emptyMap(),
    /** 选集倒序 */
    val reverse: Boolean = false,
)

/**
 * 播放页逻辑：
 * - 复用详情页预热好的播放器（preparedKey 命中即直接起播）
 * - 每 5 秒、暂停、切集、退到后台、退出时保存每一集的进度；进入时按集恢复并提示
 * - 播放列表预加载下一集 / 自动下一集 / 跳过片头片尾
 * - v1.2：多内核（ExoPlayer / IJK / 系统），自动模式下格式不支持时换内核；记录每个内核的起播耗时
 */
@OptIn(UnstableApi::class)
@kotlin.OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class PlayerViewModel(
    val c: AppContainer,
    private var sourceId: String,
    private var vodId: String,
    private val startLine: Int,
    private val startEp: Int,
    private val localPath: String?,
    private val localTitle: String?,
    private val localPic: String? = null,
) : ViewModel() {

    var key = vodKey(sourceId, vodId)
        private set
    /** v1.4：当前影片 key（换源会变），收藏 / 看过 / 已下载跟着它 */
    private val keyFlow = MutableStateFlow(key)
    val isFav: StateFlow<Boolean> = keyFlow.flatMapLatest { c.db.favoriteDao().observeIsFav(it) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)
    /** 看过 = 进度超过 90% 的集 */
    val watched: StateFlow<Set<Int>> = keyFlow.flatMapLatest { k ->
        c.db.playbackDao().observeProgress(k).map { l -> l.filter { Watched.isWatched(it.position, it.duration) }.map { it.epIndex }.toSet() }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())
    val downloaded: StateFlow<Set<Int>> = keyFlow.flatMapLatest { k ->
        c.db.downloadDao().observeCompletedFor(k).map { l -> l.map { it.epIndex }.toSet() }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())
    private var detailJob: Job? = null
    private var latencyTested = false
    /** 下载页 / 通知进来的本地文件；换源后不再使用 */
    private var localFilePath: String? = localPath
    private var countdownCancelled = false
    private var lastFailure: FriendlyError? = null
    private var suggestJob: Job? = null

    // ---- 播放内核（v1.2）：默认 ExoPlayer（复用详情页预热），按设置 / 源配置 / 出错回退切换 ----
    private val _engine = MutableStateFlow<PlayerEngine>(c.player.engine(Kernel.EXO))
    val engineFlow: StateFlow<PlayerEngine> = _engine
    val engine: PlayerEngine get() = _engine.value
    /** 当前内核的 Media3 Player 接口（所有内核通用） */
    val player: Player get() = _engine.value.player
    private val triedKernels = mutableSetOf<Kernel>()
    /** 某条线路因格式问题换过内核：这条线路后续集数继续用换过的内核 */
    private val lineKernel = mutableMapOf<Int, Kernel>()
    private var adUnsupportedNoted = false

    // ---- 起播耗时（点播放 → 首帧），按内核记录 ----
    private var ttffStart = 0L
    private var ttffResolveMs = 0L
    private var ttffPending = false
    private var ttffNote = ""
    private val _state = MutableStateFlow(PlayerUiState(title = localTitle ?: "", pic = localPic ?: ""))
    val state: StateFlow<PlayerUiState> = _state

    private var source: Source? = null
    private var forceHls = false
    private var currentUrl: String? = null
    private var currentResolved: Resolved? = null

    /** 给播放页弹 Toast 的一次性消息 */
    val toasts = MutableSharedFlow<String>(extraBufferCapacity = 8)

    // ---- 自动换线 ----
    private val triedLines = mutableSetOf<Int>()
    private val triedParses = mutableSetOf<String>()
    private var failingOver = false
    /** v1.5.2 卡顿换线按真实时间计（SystemClock，测试里可换成虚拟时钟），每次换集 / 换线 / 换解析 / 换内核都重新计时 */
    private val stall = StallWatchdog(HoldSeek.STALL_FAILOVER_MS) { android.os.SystemClock.elapsedRealtime() }
    private val adNotified = mutableSetOf<String>()

    // ---- 长按快进 / 快退 ----
    private var holdJob: Job? = null
    private var holdRewind = false
    private var holdWasPlaying = false
    private var nextPreloaded = false
    private var outroTriggered = false
    private var lastPos = 0L
    private var lastDur = 0L
    private var playJob: Job? = null

    private val listener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_READY -> {
                    _state.update { it.copy(loading = false, error = null, suggestion = null, suggesting = false) }
                    stall.reset()
                    maybePreloadNext()
                }
                Player.STATE_BUFFERING -> _state.update { it.copy(loading = true) }
                Player.STATE_ENDED -> onEnded()
                else -> {}
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (!isPlaying) saveProgress() else { markFirstFrame(); firstFrameShown() }
        }

        override fun onRenderedFirstFrame() { markFirstFrame(); firstFrameShown() }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            // 睡眠定时「播完本集」：播放器在本集末尾自动暂停后，定时结束
            if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) {
                if (_state.value.sleepMode == SleepTimer.END_OF_EPISODE) {
                    _state.update { it.copy(sleepMode = SleepTimer.OFF, sleepDeadline = 0) }
                    toasts.tryEmit("睡眠定时：本集已播完，已暂停")
                }
                _state.update { it.copy(countdown = null) }
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_AUTO && reason != Player.MEDIA_ITEM_TRANSITION_REASON_SEEK) return
            val newEp = mediaItem?.mediaId?.substringAfterLast('|')?.toIntOrNull() ?: return
            val st = _state.value
            if (newEp == st.ep) return
            // 上一集看完
            saveProgressFor(st.ep, st.epName, lastDur, lastDur)
            val name = st.vod?.lines?.getOrNull(st.line)?.episodes?.getOrNull(newEp)?.name ?: ""
            _state.update { it.copy(ep = newEp, epName = name, showResume = false) }
            nextPreloaded = false
            outroTriggered = false
            resetCountdown()
            mediaItem.mediaId.let { c.player.markPrepared(it, currentUrl ?: "") }
            engine.dropPlayed()
            val intro = st.introSec
            if (intro > 0 && player.currentPosition < intro * 1000L) player.seekTo(intro * 1000L)
        }

        override fun onPlayerError(error: PlaybackException) {
            val parsing = error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
                error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED
            val url = currentUrl
            val st = _state.value
            if (engine.kind == Kernel.EXO && parsing && !forceHls && url != null) {
                // 地址没有扩展名但实际是 HLS：改用 HLS 重试一次
                forceHls = true
                val pos = player.currentPosition
                viewModelScope.launch {
                    engine.load(MediaRequest(url, "$key|${st.line}|${st.ep}", currentResolved?.headers.orEmpty(), if (st.isLocal) null else adRule(), forceHls = true), pos)
                    player.play()
                }
                return
            }
            AppLog.e("player", "播放失败[${engine.kind.label}] ${error.errorCodeName} line=${st.line} ep=${st.ep} url=${url?.take(120)}", error)
            com.vplayer.app.util.ErrorLog.record(com.vplayer.app.util.ErrorLog.Cat.PLAYER, "播放失败[${engine.kind.label}] ${error.errorCodeName} (${error.errorCode})", error,
                "播放 line=${st.line} ep=${st.ep} url=${url?.take(160).orEmpty()}")
            // v1.5.2「自动」解码：硬解失败 → 同一内核、同一进度整体换软解（系统软件解码器 + FFmpeg 音频）重试一次
            if (engine.kind == Kernel.EXO && url != null &&
                DecodePolicy.shouldSoftRetry(DecodeMode.of(c.settings.state.value.decodeMode), error.errorCode, c.player.softRetry)) {
                c.player.softRetry = true
                val pos = player.currentPosition.takeIf { it > 0 } ?: lastPos
                AppLog.i("decode", "硬解失败（${error.errorCodeName}）→ 改用软解重试")
                toasts.tryEmit("硬解失败，已改用软解")
                viewModelScope.launch { reloadWith(Kernel.EXO, pos, rebuild = true) }
                return
            }
            // 「自动」内核：解码 / 格式类错误 → 换下一个内核（Exo → IJK → 系统），同一地址、同一进度
            val userKernel = if (st.kernelPick != Kernel.AUTO) st.kernelPick else Kernel.of(c.settings.state.value.kernel)
            val fb = if (url == null || st.isLocal) null
            else KernelPolicy.fallback(userKernel, engine.kind, error.errorCode, triedKernels, NativeEngine.ijkAvailable())
            if (fb != null) {
                triedKernels += engine.kind
                lineKernel[st.line] = fb
                val pos = player.currentPosition.takeIf { it > 0 } ?: lastPos
                AppLog.i("kernel", "${engine.kind.label} 不支持（${error.errorCodeName}）→ 换用 ${fb.label}")
                com.vplayer.app.util.ErrorLog.record(com.vplayer.app.util.ErrorLog.Cat.KERNEL, "换内核 ${engine.kind.label} → ${fb.label}（${error.errorCodeName}）", null, "播放 line=${st.line} ep=${st.ep}")
                toasts.tryEmit("${engine.kind.label} 播不了这个格式，已自动换用 ${fb.label} 内核")
                viewModelScope.launch { reloadWith(fb, pos) }
                return
            }
            lastFailure = ErrorMapper.map(error, ErrStage.PLAY)
            if (!failover("播放失败（${error.errorCodeName}）")) fatal(lastFailure!!)
        }
    }

    private fun markFirstFrame() {
        if (!_state.value.firstFrame) _state.update { it.copy(firstFrame = true) }
    }

    /** 首帧出来（或开始播放）：记录本次起播耗时 */
    private fun firstFrameShown() {
        if (!ttffPending) return
        ttffPending = false
        val ms = System.currentTimeMillis() - ttffStart
        val k = engine.kind
        AppLog.i("ttff", "${k.label} 首帧 ${ms}ms（解析 ${ttffResolveMs}ms）$ttffNote · ${c.player.profile().id}")
        if (!ttffNote.contains("预热")) c.kernelStats.record(k, ms)
        lastTtffMs = ms
        lastResolveMs = ttffResolveMs
        // v1.5.1 播放诊断同时写进日志（导出日志里能看到每次起播的 DNS / 建连 / 首字节 / 速度）
        runCatching { AppLog.i("diag", "首帧 " + PlaybackDiag.logLine(diagInput())) }
    }

    private var lastTtffMs = 0L
    private var lastResolveMs = 0L

    /** v1.5.1 播放诊断的数据（界面每秒取一次） */
    fun diagInput(): DiagInput {
        val e = engine
        val p = player
        val st = _state.value
        return DiagInput(
            kernel = e.kind.label,
            appNetwork = e.kind == Kernel.EXO,
            snap = c.player.netStats.snapshot(),
            speedBps = e.downloadSpeedBps(),
            bufferMs = (p.bufferedPosition - p.currentPosition).coerceAtLeast(0),
            bufferPct = p.bufferedPercentage,
            url = currentUrl.orEmpty(),
            isLocal = st.isLocal,
            preset = com.vplayer.app.player.engine.PlaybackProfiles.label(c.player.profile().id),
            ttffMs = if (ttffPending) 0 else lastTtffMs,
            resolveMs = if (ttffPending) ttffResolveMs else lastResolveMs,
            decodeMode = if (e.kind == Kernel.EXO) c.player.decodeMode().label + if (c.player.softRetry) "（硬解失败后）" else "" else "",
            videoDecoder = e.decoders().first,
            audioDecoder = e.decoders().second,
            prewarm = if (e.kind == Kernel.EXO && !st.isLocal) MediaPrewarm.label(currentUrl.orEmpty()) else "",
            ttffWaitMs = if (ttffPending && st.error == null) System.currentTimeMillis() - ttffStart else -1,
        )
    }

    fun diagText(): String = PlaybackDiag.text(diagInput(), "App ${com.vplayer.app.BuildConfig.VERSION_NAME}")

    private fun startTtff(note: String) {
        ttffStart = System.currentTimeMillis()
        ttffResolveMs = 0
        ttffPending = true
        ttffNote = note
    }

    /** 换内核：旧内核停掉，新内核接上监听；ExoPlayer 是全局共享的，只 stop 不释放 */
    private fun useEngine(kind: Kernel, rebuild: Boolean = false) {
        val cur = _engine.value
        if (cur.kind == kind && !rebuild) return
        cur.player.removeListener(listener)
        if (cur.kind == Kernel.EXO) c.player.stop() else cur.release()
        val e = c.player.engine(kind)
        e.player.addListener(listener)
        e.setPauseAtEnd(!willAutoNext())
        _engine.value = e
        _state.update { it.copy(kernel = kind) }
        AppLog.i("kernel", "使用 ${kind.label} 内核")
    }

    /** 用指定内核重新加载当前地址（保持进度）；[rebuild] = 同一内核也重建（v1.5.2 换软解） */
    private suspend fun reloadWith(kind: Kernel, pos: Long, rebuild: Boolean = false) {
        val st = _state.value
        val url = currentUrl ?: return
        useEngine(kind, rebuild)
        startTtff("（换内核）")
        stall.reset()
        nextPreloaded = false
        _state.update { it.copy(loading = true, error = null) }
        engine.load(MediaRequest(url, "$key|${st.line}|${st.ep}", currentResolved?.headers.orEmpty(), if (st.isLocal) null else adRule()), pos)
        player.playWhenReady = true
        player.setPlaybackSpeed(_state.value.speed)
    }

    /** 播放器面板里手动切换内核（只对这部片子生效，方便对比哪个更快） */
    fun pickKernel(k: Kernel) {
        _state.update { it.copy(kernelPick = k) }
        triedKernels.clear()
        lineKernel.clear()
        val target = wantedKernel(_state.value.line, isLocal = _state.value.isLocal)
        if (target != engine.kind && currentUrl != null) {
            val pos = player.currentPosition.takeIf { it > 0 } ?: lastPos
            viewModelScope.launch { reloadWith(target, pos) }
        }
    }

    /** 这一集该用哪个内核：本地文件一律 ExoPlayer；线路换过内核的沿用；否则按 手动选择 → 设置 → 源首选 */
    private fun wantedKernel(line: Int, isLocal: Boolean): Kernel {
        if (isLocal) return Kernel.EXO
        lineKernel[line]?.let { return it }
        val st = _state.value
        val user = if (st.kernelPick != Kernel.AUTO) st.kernelPick else Kernel.of(c.settings.state.value.kernel)
        val k = KernelPolicy.initial(user, source?.kernel, ijkOk = true)
        return KernelPolicy.available(k, k != Kernel.IJK || NativeEngine.ijkAvailable())
    }

    init {
        c.player.inUse = true
        player.addListener(listener)
        _state.update { it.copy(kernel = engine.kind) }
        c.player.adListener = { mediaId, r ->
            if (mediaId.startsWith("$key|") && adNotified.add(mediaId) && mediaId == "$key|${_state.value.line}|${_state.value.ep}") {
                toasts.tryEmit("已去除插播广告 ${r.removedSegments} 段（约 ${r.removedSeconds.toInt()} 秒）")
            }
        }
        viewModelScope.launch {
            val s = c.settings.current()
            val pref = c.db.playbackDao().showPref(key)
            _state.update {
                it.copy(
                    speed = s.defaultSpeed, autoNext = s.autoNext, longPressSpeed = s.longPressSpeed,
                    introSec = pref?.introSec ?: s.skipIntro, outroSec = pref?.outroSec ?: s.skipOutro,
                )
            }
            _state.update { it.copy(skipIsCustom = pref != null) }
            if (startLine < 0 && localPath == null) {
                // v1.4 点封面直接播放：起播集 / 线路 / 地址在按下封面时已经开始准备（PlayLauncher），这里拿同一份结果
                val prep = c.launcher.prepare(sourceId, vodId, null).await()
                source = prep?.source ?: c.sources.byId(sourceId)
                if (prep == null) {
                    val err = if (source == null) FriendlyError(ErrKind.SOURCE, "数据源不存在或已被移除：$sourceId")
                    else runCatching { c.cms.detail(source!!, vodId) }.exceptionOrNull()?.let { ErrorMapper.map(it) }
                        ?: FriendlyError(ErrKind.SOURCE, "没有找到这部影片（$sourceId / $vodId）")
                    AppLog.w("player", "加载影片信息失败 $sourceId/$vodId：${err.detail}")
                    _state.update { it.copy(sourceName = source?.name ?: "") }
                    fatal(err)
                    return@launch
                }
                applyVod(prep.vod)
                collectDetail()
                val t = prep.target
                playEpisode(t.line, t.ep, startAtMs = t.positionMs.takeIf { it > 0 }, pre = prep.resolved)
            } else {
                source = c.sources.byId(sourceId)
                var loadErr: Throwable? = null
                val vod = source?.let { src -> runCatching { c.cms.detail(src, vodId) }.onFailure { loadErr = it }.getOrNull() }
                _state.update { it.copy(sourceName = source?.name ?: "") }
                if (vod == null && localPath == null) {
                    AppLog.w("player", "加载影片信息失败 $sourceId/$vodId：${ErrorMapper.describe(loadErr)}")
                    fatal(loadErr?.let { ErrorMapper.map(it) } ?: FriendlyError(ErrKind.SOURCE, "数据源不存在或已被移除：$sourceId"))
                    return@launch
                }
                if (vod != null) { applyVod(vod); collectDetail() }
                playEpisode(startLine.coerceAtLeast(0), startEp.coerceAtLeast(0))
            }
            ticker()
        }
    }

    // ---------------- v1.4：原详情页的数据 ----------------

    /** 影片信息到了（列表里的简版或完整详情）：更新界面、同步收藏集数、测线路 */
    private fun applyVod(v: Vod) {
        _state.update { it.copy(vod = v, title = v.name.ifBlank { it.title }, pic = v.pic.ifBlank { it.pic }, sourceName = source?.name ?: it.sourceName) }
        val k = key
        viewModelScope.launch {
            c.db.favoriteDao().get(k)?.let { f ->
                val n = v.lines.maxOfOrNull { it.episodes.size } ?: 0
                if (n != f.latestEpCount) c.db.favoriteDao().upsert(f.copy(latestEpCount = n, remarks = v.remarks))
            }
        }
        if (!latencyTested && v.lines.size > 1) { latencyTested = true; testLines() }
    }

    /** 完整详情（内存 → Room 缓存 → 网络）在后台继续加载，到了就替换简版 */
    private fun collectDetail() {
        val src = source ?: return
        val id = vodId
        detailJob?.cancel()
        detailJob = viewModelScope.launch {
            c.cms.detailFlow(src, id)
                .catch { e -> AppLog.w("detail", "详情刷新失败 ${src.id}/$id：${ErrorMapper.describe(e)}") }
                .collect { v -> if (v.lines.isNotEmpty() || _state.value.vod == null) applyVod(v) }
        }
    }

    /** 并发测速所有线路（面板上显示 ms，最快的记住，下次直接用） */
    fun testLines(force: Boolean = false) {
        val v = _state.value.vod ?: return
        if (v.lines.isEmpty()) return
        val k = key
        _state.update { it.copy(latency = v.lines.indices.associateWith { null }) }
        viewModelScope.launch {
            val r = runCatching { c.launcher.latencies(k, v, _state.value.ep, force).await() }.getOrDefault(emptyMap())
            if (key == k) _state.update { it.copy(latency = r.mapValues { e -> e.value as Long? }) }
        }
    }

    fun setReverse(v: Boolean) = _state.update { it.copy(reverse = v) }

    fun toggleFav() = viewModelScope.launch {
        val v = _state.value.vod ?: return@launch
        val k = key
        if (isFav.value) c.db.favoriteDao().delete(k)
        else {
            val n = v.lines.maxOfOrNull { it.episodes.size } ?: 0
            c.db.favoriteDao().upsert(FavoriteEntity(k, sourceId, vodId, v.name, v.pic, v.remarks, n, n, false, System.currentTimeMillis()))
        }
    }

    /** 下载：指定的集；[DownloadPick] 算「全季 / 只下未看的」 */
    fun download(lineIndex: Int, eps: List<Int>) = viewModelScope.launch {
        val s = source ?: return@launch
        val v = _state.value.vod ?: return@launch
        if (eps.isNotEmpty()) c.downloads.enqueue(s, v, lineIndex, eps)
    }

    private suspend fun ticker() {
        var n = 0
        while (viewModelScope.isActive) {
            delay(500)
            val dur = player.duration
            val pos = player.currentPosition
            if (dur > 0 && dur != C.TIME_UNSET) { lastDur = dur; lastPos = pos }
            if (++n % 10 == 0 && player.isPlaying) saveProgress() // 每 5 秒保存
            if (n % 4 == 0 && !nextPreloaded && player.playbackState == Player.STATE_READY) maybePreloadNext()
            // 卡顿检测：想播但一直在缓冲超过 8 秒 → 自动换线 / 换解析
            val st0 = _state.value
            val stalled = player.playbackState == Player.STATE_BUFFERING && player.playWhenReady &&
                holdJob == null && currentUrl != null && !st0.isLocal && st0.error == null
            if (stall.update(stalled)) {
                AppLog.w("player", "卡顿超过 8 秒 line=${st0.line} ep=${st0.ep}（elapsedRealtime ${android.os.SystemClock.elapsedRealtime()}ms）")
                failover("卡顿超过 8 秒")
            }
            // 跳过片尾
            val outro = _state.value.outroSec
            if (outro > 0 && dur > 0 && player.isPlaying && !outroTriggered && pos >= dur - outro * 1000L) {
                outroTriggered = true
                if (willAutoNext()) {
                    if (player.hasNextMediaItem()) player.seekToNextMediaItem() else next()
                } else {
                    player.pause()
                    if (_state.value.sleepMode == SleepTimer.END_OF_EPISODE) {
                        _state.update { it.copy(sleepMode = SleepTimer.OFF, sleepDeadline = 0) }
                        toasts.tryEmit("睡眠定时：本集已播完，已暂停")
                    }
                }
            }
            // v1.3 片尾倒计时「N 秒后播放下一集」（可取消）
            val cd = if (willAutoNext() && c.settings.state.value.nextCountdown && player.isPlaying && dur > 0)
                NextCountdown.secondsLeft(pos, dur, outro) else null
            if (cd != _state.value.countdown) _state.update { it.copy(countdown = cd) }
            // v1.3 睡眠定时（分钟）
            val sd = _state.value.sleepDeadline
            if (_state.value.sleepMode > 0 && sd > 0 && System.currentTimeMillis() >= sd) {
                player.pause()
                _state.update { it.copy(sleepMode = SleepTimer.OFF, sleepDeadline = 0) }
                toasts.tryEmit("睡眠定时到，已暂停")
            }
        }
    }

    /** 本集结束后会不会自动播下一集（自动下一集开着、没取消倒计时、睡眠定时不是「播完本集」） */
    private fun willAutoNext(): Boolean = _state.value.autoNext && hasNext() && !countdownCancelled &&
        _state.value.sleepMode != SleepTimer.END_OF_EPISODE

    private fun resetCountdown() {
        countdownCancelled = false
        _state.update { it.copy(countdown = null) }
        engine.setPauseAtEnd(!willAutoNext())
    }

    /** 取消「N 秒后播放下一集」：本集播完停在末尾 */
    fun cancelCountdown() {
        countdownCancelled = true
        engine.setPauseAtEnd(true)
        _state.update { it.copy(countdown = null) }
    }

    fun setSleep(mode: Int) {
        _state.update { it.copy(sleepMode = mode, sleepDeadline = SleepTimer.deadline(mode, System.currentTimeMillis())) }
        engine.setPauseAtEnd(!willAutoNext())
        toasts.tryEmit(if (mode == SleepTimer.OFF) "已关闭睡眠定时" else SleepTimer.label(mode, _state.value.sleepDeadline, System.currentTimeMillis()))
    }

    /** 彻底播不了：显示人话错误，并在后台找其它源里最快的同名片作为推荐 */
    private fun fatal(err: FriendlyError) {
        AppLog.w("player", "无法播放：${err.title}\n${err.detail}")
        _state.update { it.copy(loading = false, error = err) }
        val st = _state.value
        val title = st.vod?.name ?: return
        if (st.isLocal || err.noRetry || suggestJob?.isActive == true) return
        _state.update { it.copy(suggesting = true, suggestion = null) }
        suggestJob = viewModelScope.launch {
            runCatching {
                findAlternatives(c, title, st.vod?.year ?: "", sourceId).collect { (hits, done) ->
                    if (_state.value.error == null) return@collect
                    _state.update { it.copy(suggestion = hits.firstOrNull() ?: it.suggestion, suggesting = !done) }
                }
            }
            _state.update { it.copy(suggesting = false) }
        }
    }

    /**
     * v1.3 一键换源：换到另一个源里的同一部片。集数相同 → 保留集数和进度；否则按集名对上，从头播。
     * 播放器、内核、手势、倍速都不变，只换数据源。
     */
    fun switchSource(h: SourceHit) {
        val st = _state.value
        saveProgress()
        val curCount = st.vod?.lines?.getOrNull(st.line)?.episodes?.size ?: 0
        val pos = player.currentPosition.takeIf { it > 0 } ?: lastPos
        val plan = SwitchPlan.plan(curCount, st.ep, st.epName, pos, h.vod.lines)
        suggestJob?.cancel()
        playJob?.cancel()
        c.player.stop()
        sourceId = h.source.id
        vodId = h.vod.id
        key = vodKey(sourceId, vodId)
        keyFlow.value = key
        latencyTested = false
        detailJob?.cancel()
        source = h.source
        localFilePath = null
        currentUrl = null
        currentResolved = null
        triedKernels.clear(); lineKernel.clear(); triedLines.clear(); triedParses.clear()
        _state.update { it.copy(loading = true, error = null, suggestion = null, suggesting = false, sourceName = h.source.name, isLocal = false) }
        AppLog.i("switch", "换源 → ${h.source.name}（${h.latencyMs}ms）line=${plan.line} ep=${plan.ep} 保留进度=${plan.keptPosition}")
        viewModelScope.launch {
            val vod = runCatching { c.cms.detail(h.source, h.vod.id) }.getOrNull()?.takeIf { it.lines.isNotEmpty() } ?: h.vod
            val pref = c.db.playbackDao().showPref(key)
            val s = c.settings.current()
            _state.update {
                it.copy(introSec = pref?.introSec ?: s.skipIntro, outroSec = pref?.outroSec ?: s.skipOutro,
                    skipIsCustom = pref != null, latency = emptyMap())
            }
            applyVod(vod)
            collectDetail()
            toasts.tryEmit("已换到「${h.source.name}」" + if (plan.keptPosition && plan.positionMs > 0) "，从 ${com.vplayer.app.ui.components.formatTime(plan.positionMs)} 继续" else "")
            playEpisode(plan.line, plan.ep, startAtMs = plan.positionMs.takeIf { plan.keptPosition && it > 0 })
        }
    }

    fun currentSourceId(): String = sourceId

    fun hasNext(): Boolean {
        val st = _state.value
        val eps = st.vod?.lines?.getOrNull(st.line)?.episodes ?: return false
        return st.ep + 1 < eps.size
    }

    fun next() {
        val st = _state.value
        if (hasNext()) playEpisode(st.line, st.ep + 1)
    }

    /**
     * @param startAtMs 指定起播位置（自动换线时保持进度）
     * @param auto true = 自动换线触发，不清空“已尝试”记录
     */
    fun playEpisode(line: Int, ep: Int, fromStart: Boolean = false, startAtMs: Long? = null, auto: Boolean = false,
                    pre: kotlinx.coroutines.Deferred<Resolved?>? = null) {
        if (!auto) { triedLines.clear(); triedParses.clear(); triedKernels.clear() }
        playJob?.cancel()
        startTtff("")
        playJob = viewModelScope.launch {
            val prev = _state.value
            if (prev.vod != null && currentUrl != null) saveProgress()
            val vod = prev.vod
            val episode = vod?.lines?.getOrNull(line)?.episodes?.getOrNull(ep)
            val mediaKey = "$key|$line|$ep"
            _state.update {
                it.copy(line = line, ep = ep, epName = episode?.name ?: "", loading = true, error = null, showResume = false)
            }
            nextPreloaded = false
            outroTriggered = false
            forceHls = false
            currentResolved = null
            resetCountdown()
            _state.update { it.copy(suggestion = null, suggesting = false) }
            val s = c.settings.current()
            val saved = if (!fromStart && s.rememberProgress) c.db.playbackDao().progress(key, ep) else null
            val savedPos = if (saved != null && saved.duration > 0 && saved.position in 5_000 until saved.duration - 10_000) saved.position else 0L
            var startPos = startAtMs ?: savedPos
            val intro = _state.value.introSec
            if (startPos == 0L && intro > 0) startPos = intro * 1000L
            stall.reset()

            val localFile = localFilePath?.takeIf { ep == startEp && line == startLine } ?: c.downloads.completedFile(key, ep)
            // v1.5.2 选的集不存在（越界 / 这条线路没有）：单独的「该集不存在」，不再走解析、也不当成「解析失败」
            if (localFile == null && vod != null && vod.lines.isNotEmpty()) {
                when (val other = EpisodeCheck.missing(vod.lines, line, ep)) {
                    null -> {}
                    -1 -> {
                        val total = vod.lines.getOrNull(line)?.episodes?.size ?: vod.lines.maxOf { it.episodes.size }
                        AppLog.w("player", "该集不存在 line=$line ep=$ep（共 $total 集）")
                        ttffPending = false
                        fatal(FriendlyError.noEpisode(EpisodeCheck.detail(total, ep)))
                        return@launch
                    }
                    else -> {
                        toasts.tryEmit("这条线路没有这一集，已换到「${vod.lines[other].name}」")
                        playEpisode(other, ep, fromStart, startAtMs, auto, pre)
                        return@launch
                    }
                }
            }
            // v1.5.2 起播提速：解析的同时先对这一集地址的主机做 DNS + 预连接（直链地址就是媒体主机）
            if (localFile == null && c.player.profile().dnsPrefetch) episode?.url?.let { u ->
                launch { runCatching { MediaPrewarm.warm(u, c.player.prewarmClient(), currentResolved?.headers.orEmpty()) } }
            }
            val wantKernel = wantedKernel(line, localFile != null)
            if (wantKernel != engine.kind) useEngine(wantKernel)
            engine.setPauseAtEnd(!willAutoNext())
            if (!auto && engine.kind == Kernel.EXO && c.player.preparedKey == mediaKey && player.mediaItemCount > 0) {
                // 详情页已预热：直接起播
                ttffNote = "（预热命中）"
                currentUrl = c.player.preparedUrl
                currentResolved = episode?.url?.let { c.resolver.cachedResolved(it) } ?: currentUrl?.let { Resolved(it) }
                _state.update { it.copy(isDirect = currentResolved?.parse == null, parseName = currentResolved?.parse?.name ?: "") }
                if (fromStart) player.seekTo(0)
                else if (kotlin.math.abs(player.currentPosition - startPos) > 3000) player.seekTo(startPos)
                player.playWhenReady = true
            } else {
                val local = localFile
                val lineName = vod?.lines?.getOrNull(line)?.name
                val resolved = if (local != null) Resolved(local) else try {
                    // v1.4：按下封面时已经开始解析的地址
                    pre?.await()?.takeIf { it.url.isNotBlank() }
                        ?: c.resolver.resolveFull(episode?.url ?: "", source, lineName, exclude = triedParses)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AppLog.w("parse", "解析失败 line=$line ep=$ep：${ErrorMapper.describe(e)}")
                    lastFailure = ErrorMapper.map(e, ErrStage.PARSE)
                    if (!failover("解析失败")) fatal(lastFailure!!)
                    return@launch
                }
                ttffResolveMs = System.currentTimeMillis() - ttffStart
                val url = resolved.url
                if (url.isBlank()) {
                    lastFailure = FriendlyError(ErrKind.PARSE, "没有可用的播放地址（line=$line ep=$ep）")
                    if (!failover("没有可用的播放地址")) fatal(lastFailure!!)
                    return@launch
                }
                currentUrl = url
                currentResolved = resolved
                _state.update {
                    it.copy(isLocal = local != null, isDirect = local != null || resolved.parse == null, parseName = resolved.parse?.name ?: "")
                }
                engine.load(MediaRequest(url, mediaKey, resolved.headers, if (local != null) null else adRule()), startPos)
                player.playWhenReady = true
            }
            player.setPlaybackSpeed(_state.value.speed)
            if (savedPos > 0) _state.update { it.copy(resumeAt = savedPos, showResume = true) }
            saveHistory(line, ep, savedPos, saved?.duration ?: 0)
        }
    }

    /** 预加载下一集：解析后加入播放列表，ExoPlayer 会在当前集缓冲完后提前缓冲下一集 */
    private fun maybePreloadNext() {
        if (nextPreloaded || !hasNext()) return
        if (!c.player.profile().preloadNext || !_state.value.autoNext) return
        // v1.4：ExoPlayer 等到片尾前 2 分钟再加下一集（PreloadConfiguration 只预缓冲前 30 秒）；其它内核照旧提前解析
        val dur = player.duration.takeIf { it != C.TIME_UNSET } ?: 0L
        if (!NextPreload.shouldStart(player.currentPosition, dur, engine.kind == Kernel.EXO)) return
        nextPreloaded = true
        val st = _state.value
        val nextEp = st.ep + 1
        val ep = st.vod?.lines?.getOrNull(st.line)?.episodes?.getOrNull(nextEp) ?: return
        viewModelScope.launch {
            val local = c.downloads.completedFile(key, nextEp)
            val r = if (local != null) Resolved(local)
            else runCatching { c.resolver.resolveFull(ep.url, source, st.vod.lines.getOrNull(st.line)?.name) }.getOrNull() ?: return@launch
            if (_state.value.ep != st.ep || _state.value.line != st.line) return@launch
            // ExoPlayer：加入播放列表提前缓冲；其它内核：地址已解析并缓存，切集时直接用
            engine.appendNext(MediaRequest(r.url, "$key|${st.line}|$nextEp", r.headers, if (local != null) null else adRule()))
        }
    }

    private fun onEnded() {
        saveProgressFor(_state.value.ep, _state.value.epName, lastDur, lastDur)
        _state.update { it.copy(countdown = null) }
        if (willAutoNext()) next()
        else if (_state.value.sleepMode == SleepTimer.END_OF_EPISODE) {
            _state.update { it.copy(sleepMode = SleepTimer.OFF, sleepDeadline = 0) }
            toasts.tryEmit("睡眠定时：本集已播完，已暂停")
        }
    }

    fun restartFromBeginning() {
        player.seekTo(0)
        _state.update { it.copy(showResume = false) }
    }

    fun hideResume() = _state.update { it.copy(showResume = false) }

    fun setSpeed(v: Float) {
        player.setPlaybackSpeed(v)
        _state.update { it.copy(speed = v) }
    }

    fun setResizeMode(m: Int) = _state.update { it.copy(resizeMode = m) }

    fun setAutoNext(v: Boolean) {
        _state.update { it.copy(autoNext = v) }
        engine.setPauseAtEnd(!willAutoNext())
        viewModelScope.launch { c.settings.setAutoNext(v) }
    }

    fun setLongPressSpeed(v: Float) {
        _state.update { it.copy(longPressSpeed = v) }
        viewModelScope.launch { c.settings.setLongPressSpeed(v) }
    }

    /** 本剧单独的片头片尾（按 源 + 影片 记住）；alsoDefault = 同时设为全局默认 */
    fun setSkip(intro: Int, outro: Int, alsoDefault: Boolean = false) {
        _state.update { it.copy(introSec = intro, outroSec = outro, skipIsCustom = true) }
        val k = key
        viewModelScope.launch {
            c.db.playbackDao().saveShowPref(ShowPrefEntity(k, intro, outro))
            if (alsoDefault) { c.settings.setSkipIntro(intro); c.settings.setSkipOutro(outro) }
        }
    }

    /** 本剧改回跟随全局默认 */
    fun resetSkipToDefault() {
        val s = c.settings.state.value
        _state.update { it.copy(introSec = s.skipIntro, outroSec = s.skipOutro, skipIsCustom = false) }
        val k = key
        viewModelScope.launch { c.db.playbackDao().deleteShowPref(k) }
    }

    fun retry() {
        val st = _state.value
        c.player.stop()
        st.vod?.lines?.getOrNull(st.line)?.episodes?.getOrNull(st.ep)?.url?.let { c.resolver.invalidate(it) }
        playEpisode(st.line, st.ep, startAtMs = lastPos.takeIf { it > 0 })
    }

    private fun adRule(): AdRule? {
        val r = AdRules.effective(source?.adFilter, c.settings.state.value.adFilter) ?: return null
        if (!engine.adFilterSupported) {
            if (!adUnsupportedNoted) { adUnsupportedNoted = true; AppLog.i("ad", "${engine.kind.label} 内核不支持去插播广告（只有 ExoPlayer / IJK 支持）") }
            return null
        }
        return r
    }

    /** 当前下载速度（字节 / 秒） */
    fun downloadSpeedBps(): Long = engine.downloadSpeedBps()

    /**
     * 自动换线：先换同一线路的下一个解析接口（当前地址来自解析时），再换下一条线路；保持集数与进度。
     * @return false = 没有可换的（或已关闭自动换线），由调用方显示错误
     */
    private fun failover(reason: String): Boolean {
        val st = _state.value
        val vod = st.vod ?: return false
        if (st.isLocal || failingOver || !c.settings.state.value.autoFailover) return false
        val lines = vod.lines
        val pos = player.currentPosition.takeIf { it > 0 } ?: lastPos
        val curName = lines.getOrNull(st.line)?.name ?: "线路${st.line + 1}"
        val raw = lines.getOrNull(st.line)?.episodes?.getOrNull(st.ep)?.url ?: return false
        failingOver = true
        triedLines += st.line
        currentResolved?.parse?.let { triedParses += it.id }
        viewModelScope.launch {
            try {
                // 1) 当前地址来自解析接口：换下一个解析
                if (currentResolved?.parse != null) {
                    val next = runCatching { c.resolver.resolveFull(raw, source, curName, exclude = triedParses, allowDirect = false) }.getOrNull()
                    if (next != null && next.parse != null && next.url.isNotBlank()) {
                        AppLog.i("failover", "$reason → 换解析 ${next.parse.name}")
                        toasts.tryEmit("$reason，已切换解析「${next.parse.name}」")
                        switchTo(st.line, st.ep, next, pos)
                        return@launch
                    }
                }
                // 2) 换下一条线路
                val target = Failover.nextLine(lines, st.line, st.ep, triedLines)
                if (target == null) {
                    AppLog.w("failover", "$reason，所有线路都试过了")
                    val base = lastFailure ?: FriendlyError(ErrKind.PLAYBACK, reason)
                    fatal(base.copy(detail = "$reason，所有线路 / 解析都试过了\n" + base.detail))
                    return@launch
                }
                triedParses.clear()
                val name = lines[target.first].name
                AppLog.i("failover", "$reason → 换线路 $curName → $name")
                toasts.tryEmit("$reason，已自动切换到「$name」")
                c.resolver.invalidate(raw)
                playEpisode(target.first, target.second, startAtMs = pos, auto = true)
            } finally {
                failingOver = false
            }
        }
        return true
    }

    private fun switchTo(line: Int, ep: Int, r: Resolved, pos: Long) {
        val mediaKey = "$key|$line|$ep"
        currentUrl = r.url
        currentResolved = r
        forceHls = false
        nextPreloaded = false
        stall.reset()
        _state.update { it.copy(loading = true, error = null, isDirect = r.parse == null, parseName = r.parse?.name ?: "") }
        startTtff("（换解析）")
        viewModelScope.launch {
            engine.load(MediaRequest(r.url, mediaKey, r.headers, adRule()), pos)
            player.playWhenReady = true
            player.setPlaybackSpeed(_state.value.speed)
        }
    }

    // ---- 手势 ----

    fun seekBy(deltaMs: Long) {
        val dur = player.duration.takeIf { it > 0 && it != C.TIME_UNSET } ?: Long.MAX_VALUE
        player.seekTo((player.currentPosition + deltaMs).coerceIn(0, dur))
    }

    /** 长按开始：rewind=true 左半屏连续快退，false 右半屏倍速快进 */
    fun startHold(rewind: Boolean) {
        if (holdJob != null) return
        val speed = _state.value.longPressSpeed
        holdRewind = rewind
        holdWasPlaying = player.playWhenReady
        _state.update { it.copy(holdLabel = HoldSeek.label(rewind, speed)) }
        if (!rewind) {
            player.setPlaybackSpeed(speed)
            holdJob = viewModelScope.launch { kotlinx.coroutines.awaitCancellation() }
            return
        }
        // ExoPlayer 不能倒放：暂停后每 200ms 往回跳一段（关键帧附近，seek 更快）
        player.pause()
        engine.setFastSeek(true)
        holdJob = viewModelScope.launch {
            var target = player.currentPosition
            while (isActive) {
                target = HoldSeek.nextRewindPos(target, speed)
                player.seekTo(target)
                if (target == 0L) break
                delay(HoldSeek.TICK_MS)
            }
        }
    }

    fun endHold() {
        val job = holdJob ?: return
        job.cancel()
        holdJob = null
        if (holdRewind) {
            engine.setFastSeek(false)
            if (holdWasPlaying) player.play()
        } else player.setPlaybackSpeed(_state.value.speed)
        _state.update { it.copy(holdLabel = null) }
    }

    /** 保存当前集进度（主线程读取播放器，写库放在 appScope，退出页面也能完成） */
    fun saveProgress() {
        val dur = player.duration
        val pos = player.currentPosition
        if (dur <= 0 || dur == C.TIME_UNSET || currentUrl == null) return
        val st = _state.value
        val playingEp = player.currentMediaItem?.mediaId?.substringAfterLast('|')?.toIntOrNull() ?: st.ep
        if (playingEp != st.ep) return
        saveProgressFor(st.ep, st.epName, pos, dur)
    }

    private fun saveProgressFor(ep: Int, epName: String, pos: Long, dur: Long) {
        if (dur <= 0) return
        val st = _state.value
        val now = System.currentTimeMillis()
        val epCount = st.vod?.lines?.getOrNull(st.line)?.episodes?.size ?: 1
        c.appScope.launch {
            if (!c.settings.current().rememberProgress) return@launch
            val dao = c.db.playbackDao()
            dao.saveProgress(ProgressEntity(key, ep, epName, pos, dur, now))
            dao.saveHistory(
                HistoryEntity(
                    vodKey = key, sourceId = sourceId, vodId = vodId, name = st.title, pic = st.vod?.pic ?: "",
                    lineIndex = st.line, epIndex = ep, epName = epName, epCount = epCount,
                    position = pos, duration = dur, updatedAt = now,
                )
            )
        }
    }

    private fun saveHistory(line: Int, ep: Int, pos: Long, dur: Long) {
        val st = _state.value
        val epCount = st.vod?.lines?.getOrNull(line)?.episodes?.size ?: 1
        val now = System.currentTimeMillis()
        c.appScope.launch {
            if (!c.settings.current().rememberProgress) return@launch
            c.db.playbackDao().saveHistory(
                HistoryEntity(key, sourceId, vodId, st.title, st.vod?.pic ?: "", line, ep, st.epName, epCount, pos, dur, now)
            )
        }
    }

    override fun onCleared() {
        if (currentUrl != null) runCatching { AppLog.i("diag", "退出 " + PlaybackDiag.logLine(diagInput())) }
        c.launcher.forget(key)
        holdJob?.cancel()
        c.player.adListener = null
        saveProgress()
        player.removeListener(listener)
        c.player.inUse = false
        c.player.softRetry = false
        c.player.stop()
        if (engine.kind != Kernel.EXO) engine.release()
    }
}
