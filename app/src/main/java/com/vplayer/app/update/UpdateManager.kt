package com.vplayer.app.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.vplayer.app.BuildConfig
import com.vplayer.app.data.config.AppConfig
import com.vplayer.app.data.model.UpdateInfo
import com.vplayer.app.data.net.Http
import com.vplayer.app.data.net.getString
import com.vplayer.app.data.prefs.SettingsRepository
import com.vplayer.app.util.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

sealed interface UpdateState {
    data object Idle : UpdateState
    data class Available(val info: UpdateInfo) : UpdateState
    /** total = -1：服务器没给长度，只显示已下载 MB */
    data class Downloading(val info: UpdateInfo, val read: Long = 0, val total: Long = -1, val route: String = "") : UpdateState {
        val progress: Float get() = UpdatePolicy.fraction(read, total)
    }
    data class ReadyToInstall(val info: UpdateInfo, val file: File, val hint: String? = null) : UpdateState
    /** info == null：只弹一个 Toast（例如「已是最新」）；info != null：下载失败，弹窗里可重试 */
    data class Failed(val info: UpdateInfo?, val message: String) : UpdateState
    /** v1.3.1：需要用户看清楚的结果（检查失败的原因与路线、签名不符等），可带「打开发布页」 */
    data class Notice(val title: String, val message: String, val releaseUrl: String? = null) : UpdateState
}

/** v1.3.1 检查结果（手动检查用来显示，单元测试也用） */
sealed interface CheckResult {
    data object Skipped : CheckResult
    data class UpToDate(val versionName: String) : CheckResult
    data class Found(val info: UpdateInfo, val prompted: Boolean) : CheckResult
    data class Failed(val reason: String, val tried: List<String>) : CheckResult
}

/** 纯逻辑（便于单元测试）：解析 update.json、比较版本、校验 MD5 */
object UpdateLogic {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true }

    fun parse(body: String): UpdateInfo = json.decodeFromString(UpdateInfo.serializer(), body.trimStart('\uFEFF'))

    /** 只有 versionCode 更大且有下载地址才算新版本 */
    fun isNewer(info: UpdateInfo, currentCode: Int): Boolean =
        info.versionCode > currentCode && (info.apkUrl.isNotBlank() || info.apks.values.any { it.url.isNotBlank() })

    /** 选中的安装包 */
    data class Pick(val abi: String, val url: String, val md5: String, val size: String, val mirrors: List<String> = emptyList())

    /**
     * 按设备支持的 ABI（Build.SUPPORTED_ABIS，按优先级）挑最合适的分包；都没有就用 universal（顶层 apkUrl）。
     * 旧格式（没有 apks）直接返回顶层字段。
     */
    fun pickApk(info: UpdateInfo, supportedAbis: List<String>): Pick {
        for (abi in supportedAbis) {
            val v = info.apks[abi] ?: continue
            if (v.url.isNotBlank()) return Pick(abi, v.url, v.md5, v.size, v.mirrors)
        }
        val u = info.apks["universal"]
        if (info.apkUrl.isNotBlank()) return Pick("universal", info.apkUrl, info.md5, info.size,
            info.mirrors.ifEmpty { u?.takeIf { it.url == info.apkUrl }?.mirrors.orEmpty() })
        if (u != null && u.url.isNotBlank()) return Pick("universal", u.url, u.md5, u.size, u.mirrors)
        return Pick("universal", "", info.md5, info.size)
    }

    fun md5(f: File): String {
        val md = MessageDigest.getInstance("MD5")
        f.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** md5 为空时不校验（兼容手写的 update.json） */
    fun md5Matches(f: File, expected: String): Boolean = expected.isBlank() || md5(f).equals(expected.trim(), true)
}

/**
 * OTA 更新：读取 update.json（依次尝试：上次成功的地址 → 设置中的覆盖地址 → 自有域名 → jsDelivr → raw → Pages → Release，
 * 见 [Mirrors.updateJsonUrls]），带防缓存参数。
 * 永远不在启动关键路径：MainActivity 在首帧后 2 秒、以及回到前台时调用 [check]，距上次**成功**检查满 24 小时才真正请求。
 * v1.3.1：断点续传 + 每条路线重试、后台下载（通知）、安装前校验包名 / 版本 / 签名、从「允许安装未知应用」返回后自动继续。
 */
class UpdateManager(
    private val context: Context,
    private val settings: SettingsRepository,
    /** v1.4.1：当前生效的配置（远程同步后会变） */
    private val configOf: () -> AppConfig,
) {
    private val config: AppConfig get() = configOf()
    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state

    /** 「后台下载」：下载中不显示弹窗，进度在通知里 */
    private val _background = MutableStateFlow(false)
    val background: StateFlow<Boolean> = _background

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    @Volatile private var lastAttempt = 0L
    /** 已经跳去「允许安装未知应用」设置页，回来（onResume）时自动继续安装 */
    @Volatile private var pendingPermission = false
    private val notifier by lazy { UpdateNotifier(context) }

    /** 自有加速域名：设置里填的在前，打包进 config.json 的 mirror 在后 */
    fun domains(): List<String> = listOf(settings.state.value.mirrorDomain, config.mirror)
        .map { Mirrors.normDomain(it) }.filter { it.isNotEmpty() }.distinct()

    fun urls(): List<String> {
        val s = settings.state.value
        return Mirrors.updateJsonUrls(
            buildUrls = BuildConfig.UPDATE_URL.split(','),
            override = s.updateUrlOverride,
            configUrl = config.updateUrl,
            domains = domains(),
            prefix = s.ghProxyPrefix,
            remembered = s.lastGoodUpdateUrl,
        )
    }

    /** 读 update.json：连接超时 4 秒，单个地址最多 10 秒，失败马上换下一个（GitHub 连不上也不会卡住） */
    private val updClient by lazy {
        Http.client.newBuilder().cache(null)
            .connectTimeout(4, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).callTimeout(10, TimeUnit.SECONDS).build()
    }
    /** 安装包：读超时 30 秒（大陆网络慢但没断时不要轻易放弃），断了靠 Range 续传 */
    private val apkClient by lazy {
        Http.client.newBuilder().cache(null).connectTimeout(8, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
    }
    private val downloader by lazy { ApkDownloader(apkClient) }

    private fun busy() = _state.value.let { it is UpdateState.Downloading || it is UpdateState.ReadyToInstall }

    /**
     * @param manual 用户点「检查更新」：不受 24 小时 / 「稍后」限制，并且一定给出结果（已是最新 / 新版本弹窗 / 失败原因）
     */
    suspend fun check(manual: Boolean = false): CheckResult = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        if (!manual) {
            if (busy()) return@withContext CheckResult.Skipped
            val last = settings.current().lastUpdateCheck
            if (!UpdatePolicy.shouldAutoCheck(now, last, lastAttempt)) return@withContext CheckResult.Skipped
        }
        lastAttempt = now
        runCatching { cleanStale(null, emptySet()) }
        val list = urls()
        if (list.isEmpty()) {
            if (manual) _state.value = UpdateState.Notice("检查更新失败", "未配置更新地址（这个安装包不是 GitHub Actions 编译的，或者 update.json 地址为空）。")
            return@withContext CheckResult.Failed("未配置更新地址", emptyList())
        }
        val tried = mutableListOf<String>()
        var err = "网络错误"
        val t0 = System.currentTimeMillis()
        val got = Mirrors.firstWorking(list, onFail = { u, _, e ->
            err = e.message ?: e.javaClass.simpleName
            tried += "${UpdatePolicy.routeLabel(u)}：$err"
            AppLog.w("update", "读取失败 ${u.take(80)}：$err")
        }) { u ->
            val bust = (if (u.contains('?')) "&" else "?") + "t=" + System.currentTimeMillis() / 60_000
            val info = UpdateLogic.parse(updClient.getString(u + bust))
            if (info.versionCode <= 0) throw IOException("update.json 缺少 versionCode")
            info
        }
        if (got == null) {
            // 失败不记录检查时间：下次启动 / 回到前台还会再试，而不是等 24 小时
            if (manual) _state.value = UpdateState.Notice("检查更新失败",
                "原因：$err\n\n已尝试 ${tried.size} 条路线：\n" + tried.mapIndexed { i, t -> "${i + 1}. $t" }.joinToString("\n") +
                    "\n\n大陆网络可在「设置 → 网络」填自有加速域名或 GitHub 加速前缀后重试。")
            return@withContext CheckResult.Failed(err, tried)
        }
        AppLog.i("update", "update.json 来自 ${got.first.substringBefore("/update.json")}（${System.currentTimeMillis() - t0}ms）")
        // 只有成功读取到 update.json 才记录检查时间和成功的地址（下次先试它）
        settings.setLastUpdateCheck(now)
        if (got.first != settings.state.value.lastGoodUpdateUrl) settings.setLastGoodUpdateUrl(got.first)
        val info = got.second
        if (!UpdateLogic.isNewer(info, BuildConfig.VERSION_CODE)) {
            if (manual) _state.value = UpdateState.Failed(null, "已是最新 v${BuildConfig.VERSION_NAME}")
            return@withContext CheckResult.UpToDate(BuildConfig.VERSION_NAME)
        }
        val s = settings.current()
        val prompt = UpdatePolicy.shouldPrompt(manual, info.versionCode, info.force, s.updateSnoozeCode, s.updateSnoozeUntil, now)
        when {
            // 正在下载 / 已下载好：手动检查时把弹窗叫回来，不打断下载
            busy() -> if (manual) _background.value = false
            prompt -> _state.value = UpdateState.Available(info)
            else -> AppLog.i("update", "v${info.versionName} 已选「稍后」，24 小时内不自动提示")
        }
        CheckResult.Found(info, prompt)
    }

    /** 关闭结果提示（Notice / Toast / 下载失败） */
    fun dismiss() {
        if (!busy()) _state.value = UpdateState.Idle
    }

    /** 「稍后」：这个版本 24 小时内不再自动弹（强制更新不受影响） */
    fun later(info: UpdateInfo) {
        _state.value = UpdateState.Idle
        scope.launch { settings.snoozeUpdate(info.versionCode, System.currentTimeMillis() + UpdatePolicy.DAY_MS) }
    }

    fun startDownload(info: UpdateInfo) {
        if (job?.isActive == true) return
        _background.value = false
        job = scope.launch { download(info) }
    }

    /** 「后台下载」：关掉弹窗，进度放到通知里；完成后点通知安装 */
    fun runInBackground() {
        _background.value = true
        (_state.value as? UpdateState.Downloading)?.let { if (notifier.enabled()) notifier.progress(it.info.versionName, it.read, it.total) }
    }

    /** 「取消」：停止下载（已下载的部分保留，下次接着下） */
    fun cancelDownload() {
        job?.cancel()
        job = null
        notifier.cancel()
        _background.value = false
        _state.value = UpdateState.Idle
    }

    private fun updateDir() = File(context.cacheDir, "update").apply { mkdirs() }

    /** 删除旧版本的安装包（含 .part）：已安装或更旧的版本，或者不是这次要下载的版本 */
    private fun cleanStale(targetCode: Int?, keep: Set<String>) {
        val dir = updateDir()
        val names = dir.list()?.toList().orEmpty()
        UpdatePolicy.staleFiles(names, BuildConfig.VERSION_CODE, targetCode, keep).forEach {
            if (File(dir, it).delete()) AppLog.i("update", "删除旧安装包 $it")
        }
    }

    private suspend fun download(info: UpdateInfo) {
        try {
            _state.value = UpdateState.Downloading(info)
            val pick = UpdateLogic.pickApk(info, Build.SUPPORTED_ABIS.toList())
            val dir = updateDir()
            val name = UpdatePolicy.apkFileName(info.versionCode, pick.abi, pick.md5)
            val file = File(dir, name)
            val part = File(dir, "$name.part")
            cleanStale(info.versionCode, setOf(name, part.name, ApkDownloader.stateFile(part).name))
            AppLog.i("update", "下载 v${info.versionName} 安装包：${pick.abi}" + if (part.exists()) "（续传，已有 ${part.length()} 字节）" else "")
            if (!(file.exists() && pick.md5.isNotBlank() && UpdateLogic.md5Matches(file, pick.md5))) {
                file.delete()
                val routes = Mirrors.apkRoutes(pick.url, pick.md5, pick.mirrors, domains(), settings.state.value.ghProxyPrefix)
                if (routes.isEmpty()) throw IOException("update.json 里没有下载地址")
                val attempts = mutableListOf<ApkDownloader.Attempt>()
                var route = ""
                var lastNotify = 0L
                val used = try {
                    downloader.download(routes, part, file,
                        // 每条路线都必须校验 md5（镜像 / 代理给的文件同样要和 Release 里的一致）
                        verify = { UpdateLogic.md5Matches(it, pick.md5) },
                        onProgress = { r, t ->
                            _state.value = UpdateState.Downloading(info, r, t, route)
                            val now = System.currentTimeMillis()
                            if (_background.value && now - lastNotify > 1000) { lastNotify = now; notifier.progress(info.versionName, r, t) }
                        },
                        onRouteStart = { u, i ->
                            route = UpdatePolicy.routeLabel(u)
                            AppLog.i("update", "下载路线 ${i + 1}/${routes.size}：${u.take(100)}")
                        },
                        attempts = attempts,
                    )
                } finally {
                    attempts.forEach { AppLog.w("update", "路线 ${UpdatePolicy.routeLabel(it.route)} 第 ${it.attempt + 1} 次失败：${it.error}") }
                }
                AppLog.i("update", "安装包下载完成：${used.take(100)}")
            }
            _state.value = UpdateState.ReadyToInstall(info, file)
            if (_background.value && notifier.enabled()) {
                notifier.done(info.versionName)   // 点通知 → MainActivity → installReady()
            } else {
                _background.value = false
                notifier.cancel()
                withContext(Dispatchers.Main) { install(info, file) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLog.e("update", "更新下载失败", e)
            com.vplayer.app.util.ErrorLog.record(com.vplayer.app.util.ErrorLog.Cat.UPDATE, "更新下载失败：${e.message ?: e.javaClass.simpleName}", e, "下载 v${info.versionName}")
            val msg = e.message ?: "下载失败"
            if (_background.value) notifier.failed(info.versionName, msg)
            _background.value = false
            _state.value = UpdateState.Failed(info, msg)
        }
    }

    /** 点「下载完成」通知 / 弹窗里的「安装」 */
    fun installReady() {
        val s = _state.value as? UpdateState.ReadyToInstall ?: run {
            // 进程被系统回收过（状态丢了）：重新检查一次，已下载好的包 md5 对得上会直接进入安装
            notifier.cancel()
            scope.launch { check(manual = true) }
            return
        }
        _background.value = false
        notifier.cancel()
        install(s.info, s.file)
    }

    /** MainActivity.onResume：从「允许安装未知应用」设置页回来，已允许就自动继续安装 */
    fun onResume() {
        val s = _state.value as? UpdateState.ReadyToInstall ?: return
        if (!pendingPermission) return
        pendingPermission = false
        if (Build.VERSION.SDK_INT < 26 || context.packageManager.canRequestPackageInstalls()) install(s.info, s.file)
        else _state.value = s.copy(hint = "还没有允许「安装未知应用」，点「安装」重新设置")
    }

    /** 安装前校验（包名 / 版本 / 签名），通过后再拉起系统安装器 */
    fun install(info: UpdateInfo, file: File) {
        if (!file.exists()) { _state.value = UpdateState.Failed(info, "安装包不见了（可能被清理），请重新下载"); return }
        val archive = readArchive(file)
        val v = UpdatePolicy.verifyApk(context.packageName, BuildConfig.VERSION_CODE.toLong(), installedCerts(), archive)
        if (v != UpdatePolicy.Verdict.OK) {
            AppLog.w("update", "安装包校验未通过：$v（${archive?.packageName} / ${archive?.versionCode}）")
            if (v == UpdatePolicy.Verdict.UNREADABLE || v == UpdatePolicy.Verdict.NOT_NEWER) file.delete()
            val page = if (v == UpdatePolicy.Verdict.SIGNATURE_MISMATCH || v == UpdatePolicy.Verdict.WRONG_PACKAGE)
                Mirrors.releasePage(info.releaseUrl, BuildConfig.UPDATE_URL.split(',')) else null
            _state.value = UpdateState.Notice("无法安装 v${info.versionName}",
                UpdatePolicy.verdictMessage(v, context.packageName, archive, BuildConfig.VERSION_CODE.toLong()), page)
            return
        }
        if (Build.VERSION.SDK_INT >= 26 && !context.packageManager.canRequestPackageInstalls()) {
            pendingPermission = true
            _state.value = UpdateState.ReadyToInstall(info, file, "请允许「安装未知应用」，返回后会自动继续安装")
            val i = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(i) }.onFailure { pendingPermission = false }
            return
        }
        _state.value = UpdateState.ReadyToInstall(info, file)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val i = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(i) }.onFailure { _state.value = UpdateState.Failed(info, "无法打开系统安装器：${it.message}") }
    }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Suppress("DEPRECATION")
    private fun certsOf(pi: PackageInfo): Set<String> {
        val sigs = if (Build.VERSION.SDK_INT >= 28) {
            pi.signingInfo?.let { si -> si.signingCertificateHistory.orEmpty().toList() + si.apkContentsSigners.orEmpty().toList() }
                ?: pi.signatures?.toList()
        } else pi.signatures?.toList()
        return sigs.orEmpty().map { sha256(it.toByteArray()) }.toSet()
    }

    @Suppress("DEPRECATION")
    private val sigFlags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES
    else PackageManager.GET_SIGNATURES

    @Suppress("DEPRECATION")
    private fun readArchive(file: File): UpdatePolicy.ArchiveInfo? = runCatching {
        val pi = context.packageManager.getPackageArchiveInfo(file.absolutePath, sigFlags) ?: return null
        val code = if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else pi.versionCode.toLong()
        UpdatePolicy.ArchiveInfo(pi.packageName, code, certsOf(pi))
    }.getOrNull()

    @Suppress("DEPRECATION")
    private fun installedCerts(): Set<String> = runCatching {
        certsOf(context.packageManager.getPackageInfo(context.packageName, sigFlags))
    }.getOrDefault(emptySet())
}
