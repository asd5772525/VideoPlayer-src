package com.vplayer.app.data.cms

import com.vplayer.app.data.config.AppConfig
import com.vplayer.app.data.config.ConfigLoader.builtInParses
import com.vplayer.app.data.config.ConfigLoader.builtInSources
import com.vplayer.app.data.db.AppDatabase
import com.vplayer.app.data.db.HealthEntity
import com.vplayer.app.data.db.LocalParseEntity
import com.vplayer.app.data.db.LocalSourceEntity
import com.vplayer.app.data.model.ParseApi
import com.vplayer.app.data.model.Source
import com.vplayer.app.data.net.Http
import com.vplayer.app.data.net.getString
import com.vplayer.app.data.prefs.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** 列表项：源 + 测速结果 */
data class SourceItem(val source: Source, val latencyMs: Long, val failCount: Int, val lastCheck: Long) {
    val tested get() = lastCheck > 0
    val ok get() = tested && latencyMs >= 0
}

data class ParseItem(val parse: ParseApi, val latencyMs: Long, val failCount: Int, val lastCheck: Long) {
    val ok get() = lastCheck > 0 && latencyMs >= 0
}

/** 按测速排序：成功的按耗时升序 → 未测 → 失败（标红置底） */
internal fun rank(lastCheck: Long, latency: Long): Long = when {
    lastCheck > 0 && latency >= 0 -> latency
    lastCheck == 0L -> 1_000_000L
    else -> 10_000_000L
}

/** 合并内置源 + 本地源与测速结果：过滤禁用 / 已自动移除，按测速排序（纯函数，便于测试） */
fun buildSourceItems(all: List<Source>, health: List<HealthEntity>): List<SourceItem> {
    val hm = health.associateBy { it.id }
    return all
        .filter { it.enabled && hm[it.id]?.removed != true }
        .map { s -> val e = hm[s.id]; SourceItem(s, e?.latencyMs ?: -1, e?.failCount ?: 0, e?.lastCheck ?: 0) }
        .sortedWith(compareBy({ rank(it.lastCheck, it.latencyMs) }, { it.source.order }))
}

class SourceRepository(
    config: StateFlow<AppConfig>,
    private val db: AppDatabase,
    private val settings: SettingsRepository,
    scope: CoroutineScope,
    /** v1.4.1 App 内测速结果（比测速记录新时覆盖它） */
    speed: StateFlow<Map<String, SpeedResult>> = MutableStateFlow(emptyMap()),
) {
    /** 固定配置（旧调用方式 / 测试） */
    constructor(config: AppConfig, db: AppDatabase, settings: SettingsRepository, scope: CoroutineScope) :
        this(MutableStateFlow(config), db, settings, scope)

    /** v1.4.1：内置源 / 解析跟着远程配置实时变化 */
    private val builtInSourcesFlow: StateFlow<List<Source>> = config.map { it.builtInSources() }
        .stateIn(scope, SharingStarted.Eagerly, config.value.builtInSources())
    private val builtInParsesFlow: StateFlow<List<ParseApi>> = config.map { it.builtInParses() }
        .stateIn(scope, SharingStarted.Eagerly, config.value.builtInParses())
    val builtInSources: List<Source> get() = builtInSourcesFlow.value
    val builtInParses: List<ParseApi> get() = builtInParsesFlow.value

    private val localSources: Flow<List<Source>> = db.sourceDao().observeSources().map { list ->
        list.map { Source("l:${it.rowId}", it.name, it.api, it.type, false, it.enabled, false, it.sort) }
    }
    private val localParses: Flow<List<ParseApi>> = db.sourceDao().observeParses().map { list ->
        list.map { ParseApi("l:${it.rowId}", it.name, it.url, it.type, false, it.enabled, it.sort) }
    }
    private val health = db.healthDao().observeAll()

    /** 可用的源（排除已自动移除 / 禁用），按测速排序（App 内测速结果更新时用它） */
    val sources: StateFlow<List<SourceItem>> = combine(builtInSourcesFlow, localSources, health, speed) { built, local, h, sp ->
        val all = built + local
        buildSourceItems(all, SpeedMerge.merge(h, sp, all))
    }.stateIn(scope, SharingStarted.Eagerly, builtInSources.filter { it.enabled }.map { SourceItem(it, -1, 0, 0) })

    val parses: StateFlow<List<ParseItem>> = combine(builtInParsesFlow, localParses, health) { built, local, h ->
        val hm = h.associateBy { it.id }
        (built + local)
            .filter { it.enabled && hm[it.id]?.removed != true }
            .map { p -> val e = hm[p.id]; ParseItem(p, e?.latencyMs ?: -1, e?.failCount ?: 0, e?.lastCheck ?: 0) }
            .sortedWith(compareBy({ rank(it.lastCheck, it.latencyMs) }, { it.parse.order }))
    }.stateIn(scope, SharingStarted.Eagerly, builtInParses.filter { it.enabled }.map { ParseItem(it, -1, 0, 0) })

    /** 已自动移除的源 / 解析（可在设置中恢复） */
    val removed: Flow<List<HealthEntity>> = health.map { l -> l.filter { it.removed } }

    /** Room 里的源 / 测速结果是否已经读到（之前 [sources] 只是没有测速信息的内置源） */
    private val itemsLoaded = MutableStateFlow(false)
    @Volatile private var stickyAuto: String? = null

    /**
     * v1.4 当前源：用户固定的源 → 本次启动选定的自动源 → 测速最快 → 配置的默认源 → 第一个。
     * 自动源在设置和测速记录都读到之后才定下来，同一次运行里不会因为后台测速而来回跳。
     */
    private val repick = MutableStateFlow(0)

    /**
     * v1.5.1：用户在「测速」页手动测完一轮后调用——放开本次运行锁定的自动源，按最新的测速结果重新选最快的
     * （以前自动源在启动时选定后整个运行期间不变，手动测速的新结果要等下次打开 App 才用上）。
     */
    fun repickAuto() { stickyAuto = null; repick.value++ }

    val current: StateFlow<Source?> = combine(sources, settings.state, settings.loaded, itemsLoaded, repick) { list, s, sLoaded, iLoaded, _ ->
        if (!sLoaded) return@combine null
        val pick = SourcePick.choose(list, s.currentSourceId, stickyAuto)
        if (iLoaded && pick != null && !SourcePick.isPinned(s.currentSourceId, list)) stickyAuto = pick.id
        pick
    }.stateIn(scope, SharingStarted.Eagerly, null)

    /** 用户没有固定源（首页显示「自动 · 最快」） */
    val autoPicked: StateFlow<Boolean> = combine(sources, settings.state) { list, s -> !SourcePick.isPinned(s.currentSourceId, list) }
        .stateIn(scope, SharingStarted.Eagerly, true)

    init {
        scope.launch { combine(localSources, health) { _, _ -> true }.first(); itemsLoaded.value = true }
    }

    /** 按 id 查找（包括已移除的，便于历史 / 收藏继续使用） */
    suspend fun byId(id: String): Source? {
        sources.value.firstOrNull { it.source.id == id }?.let { return it.source }
        builtInSources.firstOrNull { it.id == id }?.let { return it }
        if (id.startsWith("l:")) {
            val h = db.healthDao().get(id)
            if (h != null) return Source(id, h.name, h.url, h.type, false)
        }
        return null
    }

    /** 固定一个源；传空字符串 = 改回「自动（最快的源）」 */
    suspend fun select(id: String) {
        if (id.isEmpty()) stickyAuto = null
        settings.setCurrentSource(id)
    }

    // ---- 本地源管理 ----
    suspend fun addLocalSource(name: String, api: String, type: String = detectType(api)): Boolean {
        if (api.isBlank() || db.sourceDao().countSourceByApi(api.trim()) > 0) return false
        if (builtInSources.any { it.api == api.trim() }) return false
        db.sourceDao().insertSource(LocalSourceEntity(name = name.ifBlank { hostOf(api) }, api = api.trim(), type = type))
        return true
    }

    suspend fun updateLocalSource(id: String, name: String, api: String, type: String, enabled: Boolean = true) {
        val rowId = id.removePrefix("l:").toLongOrNull() ?: return
        db.sourceDao().updateSource(LocalSourceEntity(rowId, name, api.trim(), type, enabled))
    }

    suspend fun deleteLocalSource(id: String) {
        id.removePrefix("l:").toLongOrNull()?.let { db.sourceDao().deleteSource(it) }
        db.healthDao().delete(id)
    }

    suspend fun addLocalParse(name: String, url: String, type: String = "json"): Boolean {
        if (url.isBlank() || db.sourceDao().countParseByUrl(url.trim()) > 0) return false
        db.sourceDao().insertParse(LocalParseEntity(name = name.ifBlank { hostOf(url) }, url = url.trim(), type = type))
        return true
    }

    suspend fun updateLocalParse(id: String, name: String, url: String, type: String) {
        val rowId = id.removePrefix("l:").toLongOrNull() ?: return
        db.sourceDao().updateParse(LocalParseEntity(rowId, name, url.trim(), type))
    }

    suspend fun deleteLocalParse(id: String) {
        id.removePrefix("l:").toLongOrNull()?.let { db.sourceDao().deleteParse(it) }
        db.healthDao().delete(id)
    }

    /** 恢复被自动移除的条目：内置的取消隐藏；本地的重新插入 */
    suspend fun restore(h: HealthEntity) {
        db.healthDao().delete(h.id)
        if (!h.builtIn) {
            if (h.kind == HealthEntity.KIND_SOURCE) addLocalSource(h.name, h.url, h.type)
            else addLocalParse(h.name, h.url, h.type)
        }
    }

    /**
     * 订阅导入：支持
     *  [{"name","api","type"}] 或 {"sources":[...],"parses":[...]} 或 TVBox 风格 {"sites":[{"name","api","type":1}],"parses":[{"name","url"}]}
     */
    suspend fun importSubscription(url: String): Pair<Int, Int> {
        val body = Http.client.getString(url)
        val root = MacCms.json.parseToJsonElement(body)
        var s = 0
        var p = 0
        fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull ?: ""
        val srcArr: JsonArray? = when (root) {
            is JsonArray -> root
            is JsonObject -> (root["sources"] ?: root["sites"]) as? JsonArray
            else -> null
        }
        srcArr?.forEach { el ->
            val o = el as? JsonObject ?: return@forEach
            val api = o.str("api").ifBlank { o.str("url") }
            if (!api.startsWith("http")) return@forEach
            val t = when (o.str("type")) { "0", "xml" -> "xml"; else -> detectType(api) }
            if (addLocalSource(o.str("name"), api, t)) s++
        }
        ((root as? JsonObject)?.get("parses") as? JsonArray)?.forEach { el ->
            val o = el as? JsonObject ?: return@forEach
            val u = o.str("url")
            if (!u.startsWith("http")) return@forEach
            val t = if (o.str("type") == "webview" || o.str("type") == "0") "webview" else "json"
            if (addLocalParse(o.str("name"), u, t)) p++
        }
        return s to p
    }

    companion object {
        fun detectType(api: String) = if (api.contains("/at/xml") || api.endsWith(".xml")) "xml" else "json"
        fun hostOf(url: String) = runCatching { java.net.URI(url.trim()).host }.getOrNull() ?: url.take(24)
    }
}
