package com.vplayer.app.data.cms

import com.vplayer.app.data.db.HealthEntity
import com.vplayer.app.data.model.ParseApi
import com.vplayer.app.data.model.Source
import com.vplayer.app.data.model.Vod
import com.vplayer.app.data.net.await
import com.vplayer.app.player.JsonPick
import com.vplayer.app.player.UrlResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * v1.4.1 App 内「播放源测速」：在手机自己的网络上测每个源
 * 1. 接口延迟：GET ?ac=list，能解析出分类 / 影片才算通
 * 2. 播放：取一部示例影片的第一集（ac=list 没有播放地址时再请求 ac=detail），不是直链就按这个源的解析接口（JSON 类）解析，
 *    然后测首包时间（m3u8 列表 → 第一个分片 / mp4 前几百 KB）和下载速度
 * 结果带时间戳存到文件，比测速记录（health 表）新时覆盖它，参与「自动 · 最快」选源。
 */
@Serializable
data class SpeedResult(
    val id: String,
    val name: String = "",
    val api: String = "",
    /** 接口延迟 ms，-1 = 接口不通 */
    val apiMs: Long = -1,
    /** 播放地址首包时间 ms（m3u8 列表请求开始 → 第一个分片的第一个字节），-1 = 播放测试失败 */
    val ttfbMs: Long = -1,
    /** 分片 / 文件下载速度 KB/s，0 = 没测到 */
    val kbps: Long = 0,
    val viaParse: Boolean = false,
    val error: String = "",
    val testedAt: Long = 0,
) {
    val ok: Boolean get() = apiMs >= 0
    val playOk: Boolean get() = ttfbMs >= 0

    /**
     * 排序分（越小越快）：接口延迟 + 播放首包；播放测不通加 [PLAY_FAIL_PENALTY]；能播但很慢（< 300 KB/s）加 1.5 秒。
     * 接口不通 = -1（排到最后）
     */
    val score: Long get() = when {
        !ok -> -1
        !playOk -> apiMs + PLAY_FAIL_PENALTY
        kbps in 1 until SLOW_KBPS -> apiMs + ttfbMs + 1500
        else -> apiMs + ttfbMs
    }

    companion object {
        const val PLAY_FAIL_PENALTY = 8000L
        const val SLOW_KBPS = 300L
    }
}

/** 测速结果与测速记录合并（纯函数）：测速结果比 health 新、且地址没变时，用它的分数覆盖延迟 */
object SpeedMerge {
    fun merge(health: List<HealthEntity>, speed: Map<String, SpeedResult>, sources: List<Source>): List<HealthEntity> {
        if (speed.isEmpty()) return health
        val apiOf = sources.associate { it.id to it.api }
        val byId = health.associateBy { it.id }.toMutableMap()
        for ((id, r) in speed) {
            val api = apiOf[id] ?: continue
            if (r.api.isNotEmpty() && r.api != api) continue // 源地址改了，旧结果作废
            val h = byId[id]
            if (h != null && h.lastCheck >= r.testedAt) continue
            byId[id] = (h ?: HealthEntity(id = id, kind = HealthEntity.KIND_SOURCE, name = r.name, url = api, builtIn = id.startsWith("b:")))
                .copy(latencyMs = r.score, lastCheck = r.testedAt)
        }
        return byId.values.toList()
    }

    /** 测速页的排序：通的按分数，接着没测的，失败的最后 */
    fun sorted(sources: List<Source>, speed: Map<String, SpeedResult>): List<Pair<Source, SpeedResult?>> =
        sources.map { it to speed[it.id]?.takeIf { r -> r.api.isEmpty() || r.api == it.api } }
            .sortedWith(compareBy({ (_, r) -> if (r == null) 1_000_000L else if (r.ok) r.score else 10_000_000L }, { it.first.order }))
}

/** 测速策略（纯函数） */
object SpeedPolicy {
    const val BACKGROUND_INTERVAL_MS = 6 * 3600_000L
    fun shouldBackground(now: Long, lastRun: Long) = lastRun <= 0 || now < lastRun || now - lastRun >= BACKGROUND_INTERVAL_MS

    /** HLS：从列表里找第一个子列表（master）或分片地址 */
    fun firstEntry(playlist: String): String? = playlist.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
    fun isMaster(playlist: String) = playlist.contains("#EXT-X-STREAM-INF")
    fun resolveRel(base: String, ref: String): String = runCatching { java.net.URI(base).resolve(ref.replace(" ", "%20")).toString() }.getOrDefault(ref)
}

/** 测速结果存储（JSON 文件） */
class SpeedStore(private val file: File) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val ser = ListSerializer(SpeedResult.serializer())
    private val _results = MutableStateFlow(read())
    val results: StateFlow<Map<String, SpeedResult>> = _results

    val lastRunAt: Long get() = _results.value.values.maxOfOrNull { it.testedAt } ?: 0L

    private fun read(): Map<String, SpeedResult> = try {
        if (file.isFile) json.decodeFromString(ser, file.readText()).associateBy { it.id } else emptyMap()
    } catch (e: Exception) { emptyMap() }

    @Synchronized
    fun put(list: List<SpeedResult>) {
        if (list.isEmpty()) return
        val m = _results.value.toMutableMap()
        list.forEach { m[it.id] = it }
        _results.value = m
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(json.encodeToString(ser, m.values.toList()))
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        }
    }
}

/**
 * 测速执行（纯 JVM，单元测试用模拟服务器）。
 * @param client 基础 OkHttp 客户端（复用 DoH / 连接池）
 * @param parsesFor 这个源 / 线路可用的解析接口（按优先顺序）；只用 JSON 类，测速不开 WebView 嗅探
 */
class SourceSpeedTester(
    private val client: () -> OkHttpClient,
    private val parsesFor: (Source, String) -> List<ParseApi> = { _, _ -> emptyList() },
    val timeoutMs: Long = 8000,
    val concurrency: Int = 4,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val http by lazy {
        client().newBuilder().cache(null)
            .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS).readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .callTimeout(timeoutMs, TimeUnit.MILLISECONDS).build()
    }

    private suspend fun get(url: String, headers: Map<String, String> = emptyMap(), range: Long = 0): String {
        val b = Request.Builder().url(url)
        headers.forEach { (k, v) -> if (k.isNotBlank()) b.header(k, v) }
        if (range > 0) b.header("Range", "bytes=0-${range - 1}")
        http.newCall(b.build()).await().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            return r.body?.string().orEmpty()
        }
    }

    /** 下载前 [maxBytes] 字节：返回 (首字节耗时 ms, KB/s) */
    private suspend fun sample(url: String, headers: Map<String, String>, maxBytes: Long, t0: Long): Pair<Long, Long> {
        val b = Request.Builder().url(url).header("Range", "bytes=0-${maxBytes - 1}")
        headers.forEach { (k, v) -> if (k.isNotBlank()) b.header(k, v) }
        http.newCall(b.build()).await().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            val src = r.body?.source() ?: throw IOException("空响应")
            if (!src.request(1)) throw IOException("空响应")
            val first = System.nanoTime()
            val ttfb = (first - t0) / 1_000_000
            var got = src.buffer.size
            while (got < maxBytes) {
                // 文件比 maxBytes 小时 request 返回 false，但已读到的字节也要算上（之前直接 break，小文件速度总是 0）
                val more = src.request(minOf(got + 64 * 1024, maxBytes))
                got = src.buffer.size
                if (!more) break
            }
            val ms = ((System.nanoTime() - first) / 1_000_000).coerceAtLeast(1)
            val kbps = if (got < 16 * 1024) 0 else got * 1000 / 1024 / ms
            return ttfb to kbps
        }
    }

    /** 示例影片的第一个播放地址：(线路名, 地址) */
    private suspend fun sampleEpisode(source: Source, listBody: String): Pair<String, String>? {
        val page = MacCms.parse(listBody)
        fun pick(v: Vod) = v.lines.firstOrNull { it.episodes.isNotEmpty() }?.let { l -> l.name to l.episodes.first().url }
        page.list.firstOrNull { it.hasPlayData }?.let { v -> pick(v)?.let { return it } }
        val ids = page.list.take(3).map { it.id }.filter { it.isNotBlank() }
        if (ids.isEmpty()) return null
        val detail = MacCms.parse(get(MacCms.detailUrl(source.api, ids)))
        return detail.list.firstNotNullOfOrNull { pick(it) }
    }

    /** 解析出真实播放地址：直链直接用；否则依次试 JSON 解析接口（最多 3 个） */
    private suspend fun resolve(source: Source, line: String, raw: String): Pair<String, ParseApi?> {
        if (UrlResolver.isDirect(raw)) return raw to null
        for (p in parsesFor(source, line).filter { it.type != "webview" }.take(3)) {
            val u = try {
                JsonPick.pick(get(p.url + raw, p.headers), p.jsonPath)
            } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
            if (!u.isNullOrBlank()) return u to p
        }
        throw IOException(if (parsesFor(source, line).isEmpty()) "不是直链，且没有可用的解析接口" else "解析接口都没有返回地址")
    }

    /**
     * 测一个源。
     * @param maxBytes 测下载速度时最多下载多少（后台测速用小一点）
     */
    suspend fun test(source: Source, maxBytes: Long = 1024 * 1024): SpeedResult = withContext(Dispatchers.IO) {
        val base = SpeedResult(id = source.id, name = source.name, api = source.api, testedAt = clock())
        // 整个源最多 3 个超时（接口 + 详情 / 解析 + 播放）
        withTimeoutOrNull(timeoutMs * 3) { runTest(source, base, maxBytes) } ?: base.copy(error = "超时（${timeoutMs * 3 / 1000} 秒）")
    }

    private suspend fun runTest(source: Source, base: SpeedResult, maxBytes: Long): SpeedResult {
        val t0 = System.nanoTime()
        val body = try {
            get(MacCms.listUrl(source.api))
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            return base.copy(error = "接口：${e.message ?: e.javaClass.simpleName}")
        }
        val page = runCatching { MacCms.parse(body) }.getOrNull()
        if (page == null || (page.categories.isEmpty() && page.list.isEmpty())) return base.copy(error = "接口返回的不是有效的苹果CMS 数据")
        val apiMs = (System.nanoTime() - t0) / 1_000_000
        val withApi = base.copy(apiMs = apiMs)
        return try {
            val (line, raw) = sampleEpisode(source, body) ?: return withApi.copy(error = "没有找到可播放的影片")
            val (url, parse) = resolve(source, line, raw)
            val headers = parse?.headers.orEmpty()
            val p0 = System.nanoTime()
            val (ttfb, kbps) = if (url.lowercase().contains(".m3u8")) {
                var listUrl = url
                var text = get(listUrl, headers)
                if (SpeedPolicy.isMaster(text)) {
                    listUrl = SpeedPolicy.resolveRel(listUrl, SpeedPolicy.firstEntry(text) ?: throw IOException("m3u8 里没有子列表"))
                    text = get(listUrl, headers)
                }
                val seg = SpeedPolicy.resolveRel(listUrl, SpeedPolicy.firstEntry(text) ?: throw IOException("m3u8 里没有分片"))
                sample(seg, headers, maxBytes, p0)
            } else sample(url, headers, maxBytes, p0)
            withApi.copy(ttfbMs = ttfb, kbps = kbps, viaParse = parse != null)
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            withApi.copy(error = "播放：${e.message ?: e.javaClass.simpleName}")
        }
    }

    /** 并发测所有源（默认 4 个同时），每测完一个回调一次 */
    suspend fun testAll(sources: List<Source>, maxBytes: Long = 1024 * 1024, onEach: (SpeedResult) -> Unit = {}): List<SpeedResult> = coroutineScope {
        val sem = Semaphore(concurrency.coerceAtLeast(1))
        sources.map { s -> async { sem.withPermit { test(s, maxBytes).also(onEach) } } }.awaitAll()
    }
}

/** 把测速器、存储和源列表接起来：手动测速 / 单个重测 / 后台测速（6 小时最多一次） */
class SpeedTestRunner(
    private val tester: SourceSpeedTester,
    val store: SpeedStore,
    private val sources: () -> List<Source>,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val mutex = Mutex()
    private val _running = MutableStateFlow<Set<String>>(emptySet())
    /** 正在测的源 id */
    val running: StateFlow<Set<String>> = _running

    suspend fun runAll(maxBytes: Long = 1024 * 1024): List<SpeedResult> = mutex.withLock {
        val list = sources()
        _running.value = list.map { it.id }.toSet()
        try {
            tester.testAll(list, maxBytes) { r -> store.put(listOf(r)); _running.value = _running.value - r.id }
        } finally { _running.value = emptySet() }
    }

    suspend fun runOne(s: Source): SpeedResult {
        _running.value = _running.value + s.id
        try {
            return tester.test(s).also { store.put(listOf(it)) }
        } finally { _running.value = _running.value - s.id }
    }

    /** 打开 App 时的轻量后台测速：距上次满 6 小时才测；每个源只下 256KB */
    suspend fun maybeBackground(): Boolean {
        if (!SpeedPolicy.shouldBackground(clock(), store.lastRunAt) || mutex.isLocked) return false
        if (sources().isEmpty()) return false
        runAll(maxBytes = 256 * 1024)
        return true
    }
}
