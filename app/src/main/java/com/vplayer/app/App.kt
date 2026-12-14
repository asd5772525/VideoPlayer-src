package com.vplayer.app

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.vplayer.app.data.net.Http
import com.vplayer.app.util.AppLog
import com.vplayer.app.util.CrashLog
import com.vplayer.app.data.net.Warmup
import com.vplayer.app.player.engine.PlaybackProfiles
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class App : Application(), ImageLoaderFactory {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        // 先装崩溃日志，后续初始化里的崩溃也能记下来
        com.vplayer.app.util.ErrorLog.init(filesDir)
        CrashLog.install(this)
        AppLog.init(this)
        Http.init(this)
        container = AppContainer(this)
        // v1.3 DNS 加速（DoH）：设置改了立即生效
        container.appScope.launch {
            container.settings.state.collect { Http.dohMode = com.vplayer.app.data.net.DohMode.of(it.dohMode) }
        }
        // v1.6.1 错误日志上传（默认关）：开着时有新记录就排一次上传；启动时补传一次
        com.vplayer.app.util.ErrorLog.onRecorded = {
            if (container.settings.state.value.uploadErrorLogs) com.vplayer.app.util.LogUploadScheduler.schedule(this)
        }
        container.appScope.launch {
            if (container.settings.current().uploadErrorLogs) com.vplayer.app.util.LogUploadScheduler.schedule(this@App, 60)
        }
        // 非关键路径：恢复未完成下载、清理过期缓存
        // 连接预热（v1.2）：默认源 + 前两个通用解析，DNS + TLS 握手提前做掉，首页 / 起播少等一次握手
        container.appScope.launch {
            runCatching {
                val s = container.settings.current()
                if (PlaybackProfiles.of(s).dnsPrefetch) {
                    val src = withTimeoutOrNull(3_000) { container.sources.current.filterNotNull().first() }
                    val parses = container.sources.parses.value.map { it.parse }.filter { it.ownerId.isEmpty() }.take(2).map { it.url }
                    Warmup.warm(listOfNotNull(src?.api) + parses)
                }
            }
        }
        // v1.4.1 启动时在后台同步一次配置（10 分钟节流，不阻塞界面；有新配置时 MainActivity 弹「配置已更新」）
        container.appScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            kotlinx.coroutines.delay(800)
            runCatching { container.remoteConfig.sync(force = false) }
        }
        // v1.6 书源订阅：配置（后台 bookSourceSubs）变化时同步订阅列表并拉一遍（ETag，没变化很便宜）
        container.appScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            kotlinx.coroutines.delay(1500)
            container.remoteConfig.config.collect { cfg -> runCatching { container.books.syncSubsFromConfig(cfg.bookSourceSubs) } }
        }
        container.appScope.launch {
            runCatching { container.downloads.resumePending() }
            runCatching { container.db.cacheDao().trim(System.currentTimeMillis() - 7L * 24 * 3600_000) }
        }
    }

    /**
     * Coil：封面按显示尺寸解码（见 Poster），RGB565 省一半内存，所以内存缓存 20% 能放下更多张；
     * 磁盘缓存 256MB；忽略源站的缓存头（封面基本不变）；复用全局 OkHttp 连接池
     */
    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .okHttpClient { Http.client.newBuilder().cache(null).build() }
        .memoryCache { MemoryCache.Builder(this).maxSizePercent(0.20).strongReferencesEnabled(true).build() }
        .diskCache { DiskCache.Builder().directory(cacheDir.resolve("img")).maxSizeBytes(256L * 1024 * 1024).build() }
        .allowRgb565(true)
        .crossfade(false)
        .respectCacheHeaders(false)
        .build()
}
