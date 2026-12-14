package com.vplayer.app.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.vplayer.app.data.config.PlayerDefaults
import com.vplayer.app.util.AppLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

data class AppSettings(
    val currentSourceId: String = "",
    val directFirst: Boolean = true,
    val autoSpeedTest: Boolean = true,
    val hwDecode: Boolean = true,
    val preloadNext: Boolean = true,
    val bufferSeconds: Int = 30,
    val rememberProgress: Boolean = true,
    val autoNext: Boolean = true,
    val defaultSpeed: Float = 1f,
    val longPressSpeed: Float = 3f,
    val skipIntro: Int = 0,
    val skipOutro: Int = 0,
    val downloadThreads: Int = 8,
    val maxDownloadTasks: Int = 2,
    val wifiOnly: Boolean = false,
    val cacheSizeMb: Int = 512,
    val theme: Int = 1, // 0 跟随系统 1 深色 2 浅色（v1.5 起默认深色）
    val updateUrlOverride: String = "",
    val appLock: Boolean = false,
    val appLockPin: String = "",
    val dismissedNotice: String = "",
    val lastUpdateCheck: Long = 0,
    val lastHealthCheck: Long = 0,
    val adFilter: Boolean = true,      // 去除插播广告（M3U8）
    val autoFailover: Boolean = true,  // 播放失败 / 卡顿时自动换线
    // ---- v1.2 播放内核与加载策略 ----
    val kernel: String = "auto",        // auto / exo / ijk / system
    val preset: String = "balanced",    // fast / balanced / smooth / custom
    val minBufferSeconds: Int = 15,     // 以下为「自定义」时的值（加上 bufferSeconds / preloadNext / cacheSizeMb）
    val startMs: Int = 1000,
    val rebufferMs: Int = 2000,
    val connectTimeoutSec: Int = 8,
    val readTimeoutSec: Int = 15,
    val dnsPrefetch: Boolean = true,
    val parseRace: Boolean = true,      // 解析竞速（前两个同时请求）
    // ---- v1.3 网络（大陆）----
    val dohMode: String = "auto",       // v1.5.1：auto（默认：系统 DNS 优先，失败用 DoH）/ off / cloudflare / ali / tencent
    val ghProxyPrefix: String = "",     // GitHub 加速前缀（第三方，用户自选）
    val mirrorDomain: String = "",      // 自有加速域名（Cloudflare Worker）
    val lastGoodUpdateUrl: String = "", // 上次成功读取 update.json 的地址（下次先试它）
    val updateSnoozeCode: Int = 0,      // v1.3.1「稍后」的版本号
    val updateSnoozeUntil: Long = 0,    // 这个时间之前不再自动弹这个版本
    // ---- v1.3 播放 ----
    val bgAudio: Boolean = false,       // 退到后台继续播放（只放声音）
    val netOverlay: Boolean = false,    // 播放器上显示网速 / 缓冲
    val nextCountdown: Boolean = true,  // 片尾「5 秒后播放下一集」倒计时
    // ---- v1.4 ----
    val downloadAuto: Boolean = true,   // 下载线程「自动」（4–16 之间按吞吐 / 错误 / 限流调整）
    val mergeMp4: Boolean = false,      // 下载完成后合并成一个 MP4（实验）
    // ---- v1.5.2 ----
    val decodeMode: String = "auto",    // 解码方式：auto（默认）/ hw 硬解优先 / sw 软解优先（见 player/DecodePolicy）
    val downloadConc: Int = 3,          // 下载并发数（每个任务同时下几个分片 / 分块）：2 / 3 / 4
    // ---- v1.6.1 ----
    val uploadErrorLogs: Boolean = false, // 上传错误日志到后台（自有加速域名的 Worker），默认关
)

/**
 * DataStore 设置。默认值来自 config.json 的 player 段（v1.4.1：远程配置更新后立即生效），
 * 用户在设置中修改后以用户值为准（本机选择永远优先于远程默认）。
 */
class SettingsRepository(private val context: Context, scope: CoroutineScope, defaults: StateFlow<PlayerDefaults>) {

    private val defaultsFlow: StateFlow<PlayerDefaults> = defaults

    /** 只用一个固定的默认值（旧调用方式） */
    constructor(context: Context, scope: CoroutineScope, defaults: PlayerDefaults) : this(context, scope, MutableStateFlow(defaults))

    val flow: Flow<AppSettings> = combine(context.dataStore.data, defaultsFlow) { p, d -> settingsFrom(p, d) }

    private val _loaded = MutableStateFlow(false)
    /** DataStore 是否已经读到真实值（之前 [state] 只是默认值）。应用锁要等它为 true 才决定显示什么，避免闪出首页 */
    val loaded: StateFlow<Boolean> = _loaded

    val state: StateFlow<AppSettings> = flow
        .catch { e -> AppLog.e("settings", "读取设置失败，使用默认值", e); emit(AppSettings()) }
        .onEach { _loaded.value = true }
        .stateIn(scope, SharingStarted.Eagerly, defaultsFlow.value.let { d -> AppSettings(
        directFirst = d.directFirst, autoSpeedTest = d.autoSpeedTest, hwDecode = d.hwDecode,
        preloadNext = d.preloadNext, bufferSeconds = d.bufferSeconds, autoNext = d.autoNext,
        defaultSpeed = d.defaultSpeed, longPressSpeed = d.longPressSpeed, skipIntro = d.skipIntro,
        skipOutro = d.skipOutro, downloadThreads = d.downloadConcurrency, maxDownloadTasks = d.maxDownloadTasks,
        cacheSizeMb = d.cacheMb, kernel = d.kernel, preset = d.preset, minBufferSeconds = d.minBufferSeconds,
        startMs = d.startMs, rebufferMs = d.rebufferMs, connectTimeoutSec = d.connectTimeout, readTimeoutSec = d.readTimeout,
        dnsPrefetch = d.dnsPrefetch, parseRace = d.parseRace, decodeMode = if (d.hwDecode) "auto" else "sw",
    ) })

    suspend fun current(): AppSettings = flow.first()

    private suspend fun <T> set(key: Preferences.Key<T>, value: T) {
        context.dataStore.edit { it[key] = value }
    }

    suspend fun setCurrentSource(v: String) = set(K.currentSource, v)
    suspend fun setDirectFirst(v: Boolean) = set(K.directFirst, v)
    suspend fun setAutoSpeedTest(v: Boolean) = set(K.autoSpeedTest, v)
    suspend fun setHwDecode(v: Boolean) = set(K.hwDecode, v)
    suspend fun setPreloadNext(v: Boolean) = set(K.preloadNext, v)
    suspend fun setBufferSeconds(v: Int) = set(K.bufferSeconds, v)
    suspend fun setRememberProgress(v: Boolean) = set(K.rememberProgress, v)
    suspend fun setAutoNext(v: Boolean) = set(K.autoNext, v)
    suspend fun setDefaultSpeed(v: Float) = set(K.defaultSpeed, v)
    suspend fun setLongPressSpeed(v: Float) = set(K.longPressSpeed, v)
    suspend fun setSkipIntro(v: Int) = set(K.skipIntro, v)
    suspend fun setSkipOutro(v: Int) = set(K.skipOutro, v)
    suspend fun setDownloadThreads(v: Int) {
        context.dataStore.edit { it[K.downloadThreads] = v.coerceIn(1, 16); it[K.downloadAuto] = false }
    }
    suspend fun setDownloadAuto(v: Boolean) = set(K.downloadAuto, v)
    suspend fun setMergeMp4(v: Boolean) = set(K.mergeMp4, v)
    suspend fun setMaxDownloadTasks(v: Int) = set(K.maxDownloadTasks, v.coerceIn(1, 5))
    suspend fun setWifiOnly(v: Boolean) = set(K.wifiOnly, v)
    suspend fun setCacheSizeMb(v: Int) = set(K.cacheSizeMb, v)
    suspend fun setTheme(v: Int) = set(K.theme, v)
    suspend fun setUpdateUrl(v: String) = set(K.updateUrl, v.trim())
    suspend fun setAppLock(enabled: Boolean, pin: String) {
        context.dataStore.edit { it[K.appLock] = enabled; it[K.appLockPin] = pin }
    }
    suspend fun setDismissedNotice(v: String) = set(K.dismissedNotice, v)
    suspend fun setLastUpdateCheck(v: Long) = set(K.lastUpdateCheck, v)
    suspend fun setLastHealthCheck(v: Long) = set(K.lastHealthCheck, v)
    suspend fun setAdFilter(v: Boolean) = set(K.adFilter, v)
    suspend fun setAutoFailover(v: Boolean) = set(K.autoFailover, v)
    suspend fun setKernel(v: String) = set(K.kernel, v)
    suspend fun setPreset(v: String) = set(K.preset, v)
    suspend fun setMinBufferSeconds(v: Int) = set(K.minBufferSeconds, v.coerceIn(1, 120))
    suspend fun setStartMs(v: Int) = set(K.startMs, v.coerceIn(100, 10_000))
    suspend fun setRebufferMs(v: Int) = set(K.rebufferMs, v.coerceIn(100, 20_000))
    suspend fun setConnectTimeoutSec(v: Int) = set(K.connectTimeoutSec, v.coerceIn(2, 60))
    suspend fun setReadTimeoutSec(v: Int) = set(K.readTimeoutSec, v.coerceIn(3, 120))
    suspend fun setDnsPrefetch(v: Boolean) = set(K.dnsPrefetch, v)
    suspend fun setParseRace(v: Boolean) = set(K.parseRace, v)
    suspend fun setDohMode(v: String) = set(K.dohMode, v)
    suspend fun setGhProxyPrefix(v: String) = set(K.ghProxyPrefix, v.trim())
    suspend fun setMirrorDomain(v: String) = set(K.mirrorDomain, v.trim())
    suspend fun setLastGoodUpdateUrl(v: String) = set(K.lastGoodUpdateUrl, v)
    suspend fun snoozeUpdate(code: Int, until: Long) {
        context.dataStore.edit { it[K.updateSnoozeCode] = code; it[K.updateSnoozeUntil] = until }
    }
    suspend fun setBgAudio(v: Boolean) = set(K.bgAudio, v)
    suspend fun setNetOverlay(v: Boolean) = set(K.netOverlay, v)
    suspend fun setNextCountdown(v: Boolean) = set(K.nextCountdown, v)
    suspend fun setDecodeMode(v: String) = set(K.decodeMode, v)
    suspend fun setUploadErrorLogs(v: Boolean) = set(K.uploadErrorLogs, v)
    suspend fun setDownloadConc(v: Int) = set(K.downloadConc, v.coerceIn(DOWNLOAD_CONC_MIN, DOWNLOAD_CONC_MAX))
}

/** v1.5.2 下载并发数的可选值 */
const val DOWNLOAD_CONC_MIN = 2
const val DOWNLOAD_CONC_MAX = 4
const val DOWNLOAD_CONC_DEFAULT = 3

private object K {
    val currentSource = stringPreferencesKey("current_source")
    val directFirst = booleanPreferencesKey("direct_first")
    val autoSpeedTest = booleanPreferencesKey("auto_speed_test")
    val hwDecode = booleanPreferencesKey("hw_decode")
    val preloadNext = booleanPreferencesKey("preload_next")
    val bufferSeconds = intPreferencesKey("buffer_seconds")
    val rememberProgress = booleanPreferencesKey("remember_progress")
    val autoNext = booleanPreferencesKey("auto_next")
    val defaultSpeed = floatPreferencesKey("default_speed")
    val longPressSpeed = floatPreferencesKey("long_press_speed")
    val skipIntro = intPreferencesKey("skip_intro")
    val skipOutro = intPreferencesKey("skip_outro")
    val downloadThreads = intPreferencesKey("download_threads")
    val maxDownloadTasks = intPreferencesKey("max_download_tasks")
    val wifiOnly = booleanPreferencesKey("wifi_only")
    val cacheSizeMb = intPreferencesKey("cache_size_mb")
    val theme = intPreferencesKey("theme")
    val updateUrl = stringPreferencesKey("update_url")
    val appLock = booleanPreferencesKey("app_lock")
    val appLockPin = stringPreferencesKey("app_lock_pin")
    val dismissedNotice = stringPreferencesKey("dismissed_notice")
    val lastUpdateCheck = longPreferencesKey("last_update_check")
    val lastHealthCheck = longPreferencesKey("last_health_check")
    val adFilter = booleanPreferencesKey("ad_filter")
    val autoFailover = booleanPreferencesKey("auto_failover")
    val kernel = stringPreferencesKey("kernel")
    val preset = stringPreferencesKey("preset")
    val minBufferSeconds = intPreferencesKey("min_buffer_seconds")
    val startMs = intPreferencesKey("start_ms")
    val rebufferMs = intPreferencesKey("rebuffer_ms")
    val connectTimeoutSec = intPreferencesKey("connect_timeout_sec")
    val readTimeoutSec = intPreferencesKey("read_timeout_sec")
    val dnsPrefetch = booleanPreferencesKey("dns_prefetch")
    val parseRace = booleanPreferencesKey("parse_race")
    val dohMode = stringPreferencesKey("doh_mode")
    val ghProxyPrefix = stringPreferencesKey("gh_proxy_prefix")
    val mirrorDomain = stringPreferencesKey("mirror_domain")
    val lastGoodUpdateUrl = stringPreferencesKey("last_good_update_url")
    val updateSnoozeCode = intPreferencesKey("update_snooze_code")
    val updateSnoozeUntil = longPreferencesKey("update_snooze_until")
    val bgAudio = booleanPreferencesKey("bg_audio")
    val netOverlay = booleanPreferencesKey("net_overlay")
    val nextCountdown = booleanPreferencesKey("next_countdown")
    val downloadAuto = booleanPreferencesKey("download_auto")
    val mergeMp4 = booleanPreferencesKey("merge_mp4")
    val decodeMode = stringPreferencesKey("decode_mode")
    val downloadConc = intPreferencesKey("download_conc")
    val uploadErrorLogs = booleanPreferencesKey("upload_error_logs")
}

/**
 * 设置值 = 用户在本机改过的值（DataStore）优先，没改过的用 config.json 的 player 默认值（v1.4.1 起远程配置可以实时更新这些默认值）。
 * 纯函数，便于单元测试「本机选择优先于远程默认」。
 */
internal fun settingsFrom(p: Preferences, d: PlayerDefaults): AppSettings = AppSettings(
        currentSourceId = p[K.currentSource] ?: "",
        directFirst = p[K.directFirst] ?: d.directFirst,
        autoSpeedTest = p[K.autoSpeedTest] ?: d.autoSpeedTest,
        hwDecode = p[K.hwDecode] ?: d.hwDecode,
        preloadNext = p[K.preloadNext] ?: d.preloadNext,
        bufferSeconds = p[K.bufferSeconds] ?: d.bufferSeconds,
        rememberProgress = p[K.rememberProgress] ?: true,
        autoNext = p[K.autoNext] ?: d.autoNext,
        defaultSpeed = p[K.defaultSpeed] ?: d.defaultSpeed,
        longPressSpeed = p[K.longPressSpeed] ?: d.longPressSpeed,
        skipIntro = p[K.skipIntro] ?: d.skipIntro,
        skipOutro = p[K.skipOutro] ?: d.skipOutro,
        downloadThreads = (p[K.downloadThreads] ?: d.downloadConcurrency).coerceIn(1, 16),
        maxDownloadTasks = (p[K.maxDownloadTasks] ?: d.maxDownloadTasks).coerceIn(1, 5),
        wifiOnly = p[K.wifiOnly] ?: false,
        cacheSizeMb = p[K.cacheSizeMb] ?: d.cacheMb,
        theme = p[K.theme] ?: 1,
        updateUrlOverride = p[K.updateUrl] ?: "",
        appLock = p[K.appLock] ?: false,
        appLockPin = p[K.appLockPin] ?: "",
        dismissedNotice = p[K.dismissedNotice] ?: "",
        lastUpdateCheck = p[K.lastUpdateCheck] ?: 0L,
        lastHealthCheck = p[K.lastHealthCheck] ?: 0L,
        adFilter = p[K.adFilter] ?: true,
        autoFailover = p[K.autoFailover] ?: true,
        kernel = p[K.kernel] ?: d.kernel,
        // v1.1 升级上来、改过缓冲 / 预加载 / 缓存的用户：默认进入「自定义」，保留他们原来的值
        preset = p[K.preset] ?: if (p[K.bufferSeconds] != null || p[K.preloadNext] != null || p[K.cacheSizeMb] != null) "custom" else d.preset,
        minBufferSeconds = p[K.minBufferSeconds] ?: d.minBufferSeconds,
        startMs = p[K.startMs] ?: d.startMs,
        rebufferMs = p[K.rebufferMs] ?: d.rebufferMs,
        connectTimeoutSec = p[K.connectTimeoutSec] ?: d.connectTimeout,
        readTimeoutSec = p[K.readTimeoutSec] ?: d.readTimeout,
        dnsPrefetch = p[K.dnsPrefetch] ?: d.dnsPrefetch,
        parseRace = p[K.parseRace] ?: d.parseRace,
        dohMode = p[K.dohMode] ?: "auto",
        ghProxyPrefix = p[K.ghProxyPrefix] ?: "",
        mirrorDomain = p[K.mirrorDomain] ?: "",
        lastGoodUpdateUrl = p[K.lastGoodUpdateUrl] ?: "",
        updateSnoozeCode = p[K.updateSnoozeCode] ?: 0,
        updateSnoozeUntil = p[K.updateSnoozeUntil] ?: 0L,
        bgAudio = p[K.bgAudio] ?: false,
        netOverlay = p[K.netOverlay] ?: false,
        nextCountdown = p[K.nextCountdown] ?: true,
        // 以前手动设过线程数的用户保留手动值；其他人默认「自动」
        downloadAuto = p[K.downloadAuto] ?: (p[K.downloadThreads] == null),
        mergeMp4 = p[K.mergeMp4] ?: false,
        // v1.5.2：以前关掉「硬件解码」的用户升级后是「软解优先」；其他人默认「自动」
        decodeMode = com.vplayer.app.player.DecodeMode.of(p[K.decodeMode] ?: if ((p[K.hwDecode] ?: d.hwDecode) == false) "sw" else "auto").id,
        downloadConc = (p[K.downloadConc] ?: DOWNLOAD_CONC_DEFAULT).coerceIn(DOWNLOAD_CONC_MIN, DOWNLOAD_CONC_MAX),
        uploadErrorLogs = p[K.uploadErrorLogs] ?: false,
    )
