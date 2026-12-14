package com.vplayer.app.data.config

import com.vplayer.app.data.config.ConfigLoader.builtInParses
import com.vplayer.app.data.config.ConfigLoader.builtInSources
import com.vplayer.app.data.net.await
import com.vplayer.app.update.Mirrors
import com.vplayer.app.util.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * v1.4.1 运行时同步配置（config.json）。
 *
 * 后台「仅保存」把 config.json 写进仓库（revision +1），App 在启动（后台、10 分钟节流）/ 首页下拉刷新 /
 * 设置「立即同步配置」时去仓库拉最新的，校验通过就立刻生效（源、解析、播放器默认值、公告、加速域名），不用重新编译安装。
 *
 * 优先级：刚拉到的远程配置 → 上次成功的缓存（filesDir/remote-config/config.json）→ 打包进 APK 的 config.json。
 * 缓存与内置比较 revision，谁新用谁（装了带更新配置的新版 APK 时不会被旧缓存盖住）。
 */

/** 一条读取路线。[group]：同组的地址互为备用（前一个连不上才试下一个）；[fresh] = 自有域名（Worker 30 秒内新鲜），它答复了就不再问其它路线 */
data class ConfigRoute(val url: String, val group: String, val fresh: Boolean = false)

object ConfigRoutes {
    /**
     * 路线顺序（和 update.json 一样由编译时注入的地址推出仓库 / 分支）：
     * 1. 自有加速域名 /config.json（Worker v1.4.1 新路由，max-age=30，带 ETag）
     * 2. raw.githubusercontent.com/OWNER/REPO/BRANCH/config.json（GitHub 自己约 5 分钟缓存）；设置了「GitHub 加速前缀」时同组备用
     * 3. jsDelivr gh/OWNER/REPO@BRANCH/config.json（fastly → cdn → gcore，后台保存后会 purge）
     */
    fun urls(buildUrls: List<String>, configUpdateUrl: String = "", domains: List<String> = emptyList(), prefix: String = ""): List<ConfigRoute> {
        val repo = Mirrors.repoOf(buildUrls.map { it.trim() }.filter { it.startsWith("http") } + configUpdateUrl.trim())
        val out = mutableListOf<ConfigRoute>()
        domains.map { Mirrors.normDomain(it) }.filter { it.isNotEmpty() }.distinct()
            .forEach { out += ConfigRoute("$it/config.json", "domain", fresh = true) }
        if (repo != null) {
            val raw = "https://raw.githubusercontent.com/${repo.owner}/${repo.repo}/${repo.branch}/config.json"
            out += ConfigRoute(raw, "raw")
            val pf = Mirrors.normPrefix(prefix)
            if (pf.isNotEmpty()) out += ConfigRoute(pf + raw, "raw")
            for (h in listOf("fastly", "cdn", "gcore"))
                out += ConfigRoute("https://$h.jsdelivr.net/gh/${repo.owner}/${repo.repo}@${repo.branch}/config.json", "jsdelivr")
        }
        return out.distinctBy { it.url }
    }

    fun label(url: String): String = when {
        url.contains("jsdelivr.net") -> "jsDelivr"
        url.contains("raw.githubusercontent.com") && !url.startsWith("https://raw.") -> "加速前缀"
        url.contains("raw.githubusercontent.com") -> "GitHub raw"
        url.startsWith("http") -> "自有域名"
        else -> url
    }
}

/** 校验远程 config.json（纯函数） */
object ConfigValidator {
    const val MAX_BYTES = 1_000_000

    sealed class Verdict {
        /** 比当前新（或旧格式无 revision、内容变了），可以应用 */
        data class Newer(val config: AppConfig, val text: String) : Verdict()
        object Same : Verdict()
        data class Older(val revision: Long) : Verdict()
        data class Invalid(val reason: String) : Verdict()
    }

    private val strict = Json { ignoreUnknownKeys = true; isLenient = false }

    fun isEmpty(c: AppConfig) = c.builtInSources().isEmpty() && c.builtInParses().isEmpty()

    /**
     * @param current 正在用的配置（缓存或内置）
     * @param currentText 正在用的配置原文（旧格式无 revision 时用来判断内容有没有变）
     */
    fun check(text: String, current: AppConfig, currentText: String? = null): Verdict {
        if (text.length > MAX_BYTES) return Verdict.Invalid("文件太大")
        val t = text.trimStart('\uFEFF', ' ', '\n', '\r', '\t')
        if (!t.startsWith("{")) return Verdict.Invalid("不是 JSON（可能是网页 / 错误页）")
        val root = try { strict.parseToJsonElement(t) } catch (e: Exception) { return Verdict.Invalid("JSON 格式错误（文件不完整？）") }
        val obj = root as? JsonObject ?: return Verdict.Invalid("不是 JSON 对象")
        val src = obj["sources"]
        if (src == null || src is JsonNull || src !is JsonArray) return Verdict.Invalid("缺少 sources 列表")
        obj["parses"]?.let { if (it !is JsonArray && it !is JsonNull) return Verdict.Invalid("parses 不是列表") }
        obj["player"]?.let { if (it !is JsonObject && it !is JsonNull) return Verdict.Invalid("player 不是对象") }
        val cfg = try { ConfigLoader.parse(t) } catch (e: Exception) { return Verdict.Invalid("字段类型不对：${e.message?.take(60)}") }
        if (cfg.revision < 0) return Verdict.Invalid("revision 不能是负数")
        val rev = cfg.effectiveRevision
        val cur = current.effectiveRevision
        // 空模板保护：远程没有任何源 / 解析，而当前有。只有后台明确保存了空列表（写了 revision，且比当前新）才接受
        if (isEmpty(cfg) && !isEmpty(current) && !(cfg.revision > 0 && rev > cur))
            return Verdict.Invalid("远程配置是空的（没有 revision 的空模板），保留现有的源")
        return when {
            rev > cur -> Verdict.Newer(cfg, t)
            rev < cur -> Verdict.Older(rev)
            // 同一个 revision：后台保存的 → 一样；没有 revision 的手写配置 → 看内容变没变（不弹提示）
            cfg.revision == 0L && currentText != null && normalized(t) != normalized(currentText) -> Verdict.Newer(cfg, t)
            else -> Verdict.Same
        }
    }

    private fun normalized(s: String) = runCatching { strict.parseToJsonElement(s.trimStart('\uFEFF')).toString() }.getOrDefault(s)
}

/** 节流（纯函数）：自动同步距上次「有服务器答复」满 10 分钟；上次全部失败则 1 分钟后可再试 */
object ConfigSyncPolicy {
    const val AUTO_INTERVAL_MS = 10 * 60_000L
    const val FAIL_RETRY_MS = 60_000L
    fun shouldAutoSync(now: Long, lastOk: Long, lastFail: Long): Boolean =
        (lastOk <= 0 || now - lastOk >= AUTO_INTERVAL_MS || now < lastOk) && (lastFail <= 0 || now - lastFail >= FAIL_RETRY_MS || now < lastFail)
}

@Serializable
data class ConfigMeta(
    val lastOkAt: Long = 0,        // 上次有路线答复（200 / 304）的时间
    val lastFailAt: Long = 0,      // 上次全部路线失败的时间
    val lastChangeAt: Long = 0,    // 上次真正应用新配置的时间
    val from: String = "",         // 当前配置来自哪条路线
    val etags: Map<String, String> = emptyMap(),
)

data class SyncInfo(
    val revision: Long,
    val updatedAt: String,
    /** remote / cache / baked */
    val origin: String,
    val from: String,
    val lastOkAt: Long,
    val lastChangeAt: Long,
    val running: Boolean = false,
    val lastError: String = "",
)

sealed class SyncResult {
    data class Updated(val revision: Long, val from: String) : SyncResult()
    data class Unchanged(val revision: Long) : SyncResult()
    object Throttled : SyncResult()
    object NoRoutes : SyncResult()
    data class Failed(val reason: String) : SyncResult()
}

/** 一次 GET（可带 If-None-Match）。code 304 = 没变 */
data class FetchResponse(val code: Int, val body: String?, val etag: String?)

fun interface ConfigFetcher {
    suspend fun get(url: String, etag: String?): FetchResponse
}

/** OkHttp 实现：不用磁盘缓存（自己管 ETag），短超时，DoH 设置照样生效（复用全局客户端的 DNS） */
class OkHttpConfigFetcher(
    private val base: () -> OkHttpClient,
    private val connectMs: Long = 4000,
    private val readMs: Long = 6000,
    private val callMs: Long = 8000,
) : ConfigFetcher {
    private val client by lazy {
        base().newBuilder().cache(null)
            .connectTimeout(connectMs, TimeUnit.MILLISECONDS).readTimeout(readMs, TimeUnit.MILLISECONDS).callTimeout(callMs, TimeUnit.MILLISECONDS).build()
    }

    override suspend fun get(url: String, etag: String?): FetchResponse = withContext(Dispatchers.IO) {
        val b = Request.Builder().url(url).header("Cache-Control", "no-cache").header("Accept", "application/json")
        if (!etag.isNullOrBlank()) b.header("If-None-Match", etag)
        client.newCall(b.build()).await().use { r ->
            val body = if (r.code == 200) {
                val src = r.body?.source()
                src?.request(ConfigValidator.MAX_BYTES + 1L)
                val bytes = src?.buffer?.let { buf -> buf.readByteArray(minOf(buf.size, ConfigValidator.MAX_BYTES + 1L)) }
                bytes?.decodeToString()
            } else null
            FetchResponse(r.code, body, r.header("ETag"))
        }
    }
}

/**
 * 远程配置仓库。纯 JVM（文件 + 注入的 fetcher），单元测试可以直接用。
 * @param dir 缓存目录（config.json + meta.json）
 * @param baked 打包进 APK 的配置；[bakedText] 是它的原文
 */
class RemoteConfigRepository(
    private val dir: File,
    private val baked: AppConfig,
    private val bakedText: String?,
    private val fetcher: ConfigFetcher,
    private val routes: () -> List<ConfigRoute>,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val cacheFile = File(dir, "config.json")
    private val metaFile = File(dir, "meta.json")
    private val mutex = Mutex()

    @Volatile private var meta: ConfigMeta = readMeta()
    @Volatile private var currentText: String? = bakedText
    private var origin = "baked"

    private val _config: MutableStateFlow<AppConfig>
    val config: StateFlow<AppConfig>

    private val _info: MutableStateFlow<SyncInfo>
    val info: StateFlow<SyncInfo>

    /** revision 变了（应用了新配置）时发出新 revision：界面弹「配置已更新」 */
    private val _changes = MutableSharedFlow<Long>(extraBufferCapacity = 4)
    val changes: SharedFlow<Long> = _changes

    init {
        var start = baked
        val cached = readCache()
        if (cached != null && cached.first.effectiveRevision >= baked.effectiveRevision) {
            start = cached.first; currentText = cached.second; origin = "cache"
        } else {
            // 没有缓存（或缓存比内置旧）：之前记的 ETag 对应的内容已经不在手上了，丢掉，下次完整下载
            if (meta.etags.isNotEmpty()) { meta = meta.copy(etags = emptyMap(), from = ""); writeMeta() }
        }
        _config = MutableStateFlow(start)
        config = _config
        _info = MutableStateFlow(infoOf(start, running = false, err = ""))
        info = _info
    }

    private fun infoOf(c: AppConfig, running: Boolean, err: String) = SyncInfo(
        revision = c.effectiveRevision, updatedAt = c.updatedAt, origin = origin, from = meta.from,
        lastOkAt = meta.lastOkAt, lastChangeAt = meta.lastChangeAt, running = running, lastError = err,
    )

    private fun readCache(): Pair<AppConfig, String>? = try {
        if (!cacheFile.isFile) null else {
            val t = cacheFile.readText()
            // 缓存也要校验（文件可能被截断）：和一个空配置比，只要格式对就行
            when (val v = ConfigValidator.check(t, AppConfig())) {
                is ConfigValidator.Verdict.Newer -> v.config to t
                is ConfigValidator.Verdict.Same -> ConfigLoader.parse(t) to t
                else -> null
            }
        }
    } catch (e: Exception) { null }

    private fun readMeta(): ConfigMeta = try {
        if (metaFile.isFile) json.decodeFromString(ConfigMeta.serializer(), metaFile.readText()) else ConfigMeta()
    } catch (e: Exception) { ConfigMeta() }

    private fun writeMeta() = runCatching { dir.mkdirs(); atomicWrite(metaFile, json.encodeToString(ConfigMeta.serializer(), meta)) }

    private fun atomicWrite(f: File, text: String) {
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
    }

    fun shouldAutoSync(): Boolean = ConfigSyncPolicy.shouldAutoSync(clock(), meta.lastOkAt, meta.lastFailAt)

    /**
     * 同步一次。
     * @param force 首页下拉刷新 / 设置里的按钮：不受 10 分钟节流限制
     */
    suspend fun sync(force: Boolean = false): SyncResult = mutex.withLock {
        if (!force && !shouldAutoSync()) return SyncResult.Throttled
        val list = routes()
        if (list.isEmpty()) return SyncResult.NoRoutes
        _info.value = _info.value.copy(running = true)
        try {
            doSync(list)
        } finally {
            _info.value = _info.value.copy(running = false)
        }
    }

    private suspend fun doSync(list: List<ConfigRoute>): SyncResult {
        val cur = _config.value
        var best: Pair<ConfigValidator.Verdict.Newer, String>? = null
        var responded = false
        val errors = mutableListOf<String>()
        val etags = meta.etags.toMutableMap()
        for ((_, urls) in list.groupBy { it.group }.entries) {
            // groupAnswered：这一组有路线给了能用的答复（304 或校验通过的 200）；校验不通过的答复算失败，换同组下一个
            var groupAnswered = false
            for (r in urls) {
                val resp = try {
                    fetcher.get(r.url, etags[r.url])
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    errors += "${ConfigRoutes.label(r.url)}：${e.message ?: e.javaClass.simpleName}"
                    continue
                }
                when (resp.code) {
                    304 -> { groupAnswered = true }
                    200 -> {
                        val body = resp.body.orEmpty()
                        val v = ConfigValidator.check(body, cur, currentText)
                        groupAnswered = v !is ConfigValidator.Verdict.Invalid
                        when (v) {
                            is ConfigValidator.Verdict.Newer -> {
                                if (best == null || v.config.effectiveRevision > best!!.first.config.effectiveRevision) best = v to r.url
                            }
                            is ConfigValidator.Verdict.Invalid -> { errors += "${ConfigRoutes.label(r.url)}：${v.reason}"; AppLog.w("config", "拒绝远程配置 ${r.url.take(80)}：${v.reason}") }
                            is ConfigValidator.Verdict.Older -> AppLog.i("config", "${ConfigRoutes.label(r.url)} 还是旧版本 r${v.revision}（CDN 缓存）")
                            ConfigValidator.Verdict.Same -> {}
                        }
                        if (groupAnswered && !resp.etag.isNullOrBlank()) etags[r.url] = resp.etag else etags.remove(r.url)
                    }
                    else -> { errors += "${ConfigRoutes.label(r.url)}：HTTP ${resp.code}"; continue }
                }
                if (groupAnswered) break
            }
            if (groupAnswered) responded = true
            // 自有域名（Worker 30 秒内新鲜）答复了就够了，不再问 raw / jsDelivr
            if (groupAnswered && urls.first().fresh) break
        }
        val now = clock()
        if (!responded) {
            meta = meta.copy(lastFailAt = now, etags = etags)
            writeMeta()
            val reason = errors.firstOrNull() ?: "所有路线都失败"
            com.vplayer.app.util.ErrorLog.record(com.vplayer.app.util.ErrorLog.Cat.CONFIG, "配置同步失败：$reason", null, "同步 " + errors.take(4).joinToString("；"))
            _info.value = infoOf(cur, running = true, err = reason)
            return SyncResult.Failed(reason)
        }
        val b = best
        if (b == null) {
            meta = meta.copy(lastOkAt = now, lastFailAt = 0, etags = etags)
            writeMeta()
            _info.value = infoOf(cur, running = true, err = "")
            return SyncResult.Unchanged(cur.effectiveRevision)
        }
        val (v, url) = b
        runCatching { dir.mkdirs(); atomicWrite(cacheFile, v.text) }.onFailure { AppLog.w("config", "写缓存失败：${it.message}") }
        meta = meta.copy(lastOkAt = now, lastFailAt = 0, lastChangeAt = now, from = url, etags = etags)
        writeMeta()
        currentText = v.text
        origin = "remote"
        val revChanged = v.config.effectiveRevision != cur.effectiveRevision
        _config.value = v.config
        _info.value = infoOf(v.config, running = true, err = "")
        AppLog.i("config", "已应用远程配置 r${v.config.effectiveRevision}（${ConfigRoutes.label(url)}），源 ${v.config.sources.size} 个")
        if (revChanged) _changes.tryEmit(v.config.effectiveRevision)
        return SyncResult.Updated(v.config.effectiveRevision, url)
    }
}

/** 设置页显示用（纯函数） */
object ConfigSyncUi {
    fun originLabel(i: SyncInfo) = when (i.origin) {
        "remote", "cache" -> if (i.from.isNotEmpty()) ConfigRoutes.label(i.from) else "缓存"
        else -> "内置"
    }

    fun ago(now: Long, t: Long): String {
        if (t <= 0) return "从未"
        val d = (now - t).coerceAtLeast(0) / 1000
        return when {
            d < 60 -> "刚刚"
            d < 3600 -> "${d / 60} 分钟前"
            d < 86400 -> "${d / 3600} 小时前"
            else -> "${d / 86400} 天前"
        }
    }

    fun line(i: SyncInfo, now: Long): String =
        "配置版本 r${i.revision}（${originLabel(i)}）· 上次同步 ${ago(now, i.lastOkAt)}" +
            (if (i.lastError.isNotEmpty()) "\n上次失败：${i.lastError}" else "")

    fun resultText(r: SyncResult): String = when (r) {
        is SyncResult.Updated -> "配置已更新（r${r.revision}）"
        is SyncResult.Unchanged -> "已是最新配置（r${r.revision}）"
        SyncResult.Throttled -> "刚同步过"
        SyncResult.NoRoutes -> "这个安装包没有配置仓库地址（不是 GitHub Actions 编译的）"
        is SyncResult.Failed -> "同步失败：${r.reason}"
    }
}
