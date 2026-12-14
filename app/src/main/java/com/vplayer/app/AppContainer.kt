package com.vplayer.app

import android.content.Context
import com.vplayer.app.data.cms.CmsRepository
import com.vplayer.app.data.cms.HealthChecker
import com.vplayer.app.data.cms.SourceRepository
import com.vplayer.app.data.config.AppConfig
import com.vplayer.app.data.config.ConfigLoader
import com.vplayer.app.data.config.ConfigRoutes
import com.vplayer.app.data.config.OkHttpConfigFetcher
import com.vplayer.app.data.config.RemoteConfigRepository
import com.vplayer.app.data.cms.SourceSpeedTester
import com.vplayer.app.data.cms.SpeedStore
import com.vplayer.app.data.cms.SpeedTestRunner
import com.vplayer.app.data.net.Http
import com.vplayer.app.player.ParseOrder
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import com.vplayer.app.data.db.AppDatabase
import com.vplayer.app.data.prefs.SettingsRepository
import com.vplayer.app.download.DownloadRepository
import com.vplayer.app.player.PlayerManager
import com.vplayer.app.player.UrlResolver
import com.vplayer.app.update.UpdateManager
import com.vplayer.app.util.KernelStats
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** 简单的手动依赖注入容器 */
class AppContainer(context: Context) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default + com.vplayer.app.util.AppErrors.handler)
    /** 打包进 APK 的 config.json（离线兜底） */
    private val bakedText: String? = runCatching { context.assets.open("config.json").use { it.readBytes().decodeToString() } }.getOrNull()
    val bakedConfig: AppConfig = bakedText?.let { runCatching { ConfigLoader.parse(it) }.getOrNull() } ?: AppConfig()

    /** v1.4.1 运行时同步的配置：远程 → 缓存 → 内置 */
    val remoteConfig: RemoteConfigRepository = RemoteConfigRepository(
        dir = java.io.File(context.filesDir, "remote-config"),
        baked = bakedConfig, bakedText = bakedText,
        fetcher = OkHttpConfigFetcher(base = { Http.client }),
        routes = {
            val s = settings.state.value
            ConfigRoutes.urls(
                buildUrls = BuildConfig.UPDATE_URL.split(','),
                configUpdateUrl = config.updateUrl.ifBlank { bakedConfig.updateUrl },
                domains = listOf(s.mirrorDomain, config.mirror, bakedConfig.mirror),
                prefix = s.ghProxyPrefix,
            )
        },
    )

    /** 当前生效的配置（远程同步后会变，读的时候取最新值） */
    val config: AppConfig get() = remoteConfig.config.value
    val db: AppDatabase = AppDatabase.create(context)
    val settings: SettingsRepository = SettingsRepository(context, appScope, remoteConfig.config.map { it.player }.stateIn(appScope, SharingStarted.Eagerly, remoteConfig.config.value.player))
    val speedStore = SpeedStore(java.io.File(context.filesDir, "speedtest/results.json"))
    val sources: SourceRepository = SourceRepository(remoteConfig.config, db, settings, appScope, speedStore.results)
    val cms = CmsRepository(db, appScope)
    val health = HealthChecker(db, sources, settings) {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
        val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
        if (cm == null) null
        else caps?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    }
    val resolver = UrlResolver(context, sources, settings)
    val player = PlayerManager(context, settings)
    val downloads = DownloadRepository(context, db, settings)
    val updates = UpdateManager(context, settings) { config }
    val kernelStats = KernelStats(context)
    // ---- v1.4 ----
    val launcher = com.vplayer.app.player.PlayLauncher(this, context)
    val snapshots = com.vplayer.app.data.cms.SnapshotStore(java.io.File(context.filesDir, "snapshots"))
    // ---- v1.6 书架 / 「阅读」书源（单独的 books.db）；下载并发数、仅 Wi-Fi 和视频下载共用 ----
    val books = com.vplayer.app.book.repo.BookModule(context, appScope) { settings.state.value.downloadConc to settings.state.value.wifiOnly }
    // ---- v1.4.1 App 内播放源测速 ----
    val speedTest = SpeedTestRunner(
        tester = SourceSpeedTester(
            client = { Http.client },
            parsesFor = { src, line -> ParseOrder.forSource(sources.parses.value.map { it.parse }, src, line) },
            timeoutMs = 8000, concurrency = 4,
        ),
        store = speedStore,
        sources = { sources.sources.value.map { it.source } },
    )
}
