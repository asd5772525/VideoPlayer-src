package com.vplayer.app.book.repo

import com.vplayer.app.book.db.BookDatabase
import com.vplayer.app.book.db.BookSourceEntity
import com.vplayer.app.book.db.BookSubEntity
import com.vplayer.app.book.rule.BookHttp
import com.vplayer.app.book.rule.BookRequest
import com.vplayer.app.book.rule.TooLargeException
import com.vplayer.app.book.source.BookSource
import com.vplayer.app.book.web.DebugLog
import com.vplayer.app.book.web.WebBook
import com.vplayer.app.data.config.BookSubCfg
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

data class ImportResult(val added: Int, val updated: Int, val kept: Int = 0, val rss: Int = 0) {
    val text get() = (if (added + updated + kept > 0 || rss == 0) "书源：新增 $added 个，更新 $updated 个" + (if (kept > 0) "，保留本机修改 $kept 个" else "") else "") +
        (if (rss > 0) (if (added + updated + kept > 0) "；" else "") + "订阅源 $rss 个" else "")
}

/**
 * v1.6 书源管理：导入（文件 / 粘贴 / 地址 / 订阅）、启用、分组、编辑原始 JSON、删除、导出。App 不内置任何书源。
 */
class BookSourceRepo(private val db: BookDatabase) {
    private val dao = db.sources()
    val sources: Flow<List<BookSourceEntity>> = dao.observe()
    val subs: Flow<List<BookSubEntity>> = dao.observeSubs()

    /** 订阅 / 地址导入用的客户端（10MB 上限、20 秒超时）；测试可以换 */
    var subClient: () -> OkHttpClient = {
        runCatching { com.vplayer.app.data.net.Http.client }.getOrElse { OkHttpClient() }.newBuilder().cache(null)
            .callTimeout(20, TimeUnit.SECONDS).build()
    }
    val maxSubBytes = 10L * 1024 * 1024
    /** v1.6.1「保留本地修改过的源」（阅读设置，默认关） */
    var keepEdited: () -> Boolean = { false }
    /** v1.6.1 订阅里的订阅源（RSS）交给它处理；返回这次订阅里的订阅源地址集合。null = 没有接订阅源 */
    var rssImporter: (suspend (text: String, sub: String) -> Set<String>)? = null
    var rssPrune: (suspend (sub: String, keep: Set<String>?) -> Unit)? = null

    /**
     * v1.6.1 镜像删除：订阅 [sub] 里已经没有的书源删掉（keep = null 表示整个订阅被删了，全部删）。
     * 手动导入的（sub 为空）永远不动；本机改过的也删，除非打开了「保留本地修改过的源」（那就保留并标记 removedUpstream）。
     * 返回删掉的个数。
     */
    suspend fun pruneSub(sub: String, keep: Set<String>?): Int {
        if (sub.isBlank()) return 0
        val gone = dao.bySub(sub).filter { keep == null || it.url !in keep }
        val (kept, del) = gone.partition { it.userEdited && keepEdited() }
        kept.filter { !it.removedUpstream }.forEach { dao.upsert(it.copy(removedUpstream = true)) }
        if (del.isNotEmpty()) dao.delete(del.map { it.url })
        return del.size
    }

    fun entityOf(s: BookSource, sort: Int, sub: String = "", prev: BookSourceEntity? = null): BookSourceEntity = BookSourceEntity(
        url = s.url, name = s.name, groups = s.group, enabled = prev?.enabled ?: s.enabled, type = s.type,
        json = s.json.toString(), sort = prev?.sort ?: sort, sub = sub.ifEmpty { prev?.sub ?: "" },
        userEdited = false, removedUpstream = false, respondTime = prev?.respondTime ?: s.respondTime,
        checkStatus = prev?.checkStatus ?: "", checkAt = prev?.checkAt ?: 0, timeoutMs = prev?.timeoutMs ?: 15_000,
        hasExplore = s.exploreUrl.isNotBlank(), addedAt = prev?.addedAt ?: System.currentTimeMillis(),
    )

    suspend fun importText(text: String, sub: String = ""): ImportResult {
        // v1.6.1 自动区分书源 / 订阅源（混在一个数组里也行）
        val split = com.vplayer.app.book.source.SourceKinds.split(text) ?: throw BookSource.NotSourceJson()
        val rssN = if (split.rss.isNotEmpty() && sub.isEmpty()) rssImporter?.invoke(com.vplayer.app.book.source.SourceKinds.toArray(split.rss), "")?.size ?: 0 else 0
        if (split.books.isEmpty()) { if (rssN > 0) return ImportResult(0, 0, rss = rssN); throw BookSource.NotSourceJson() }
        val list = BookSource.parseMany(com.vplayer.app.book.source.SourceKinds.toArray(split.books))
        var added = 0; var updated = 0; var kept = 0
        var sort = dao.maxSort()
        val out = ArrayList<BookSourceEntity>()
        for (s in list) {
            val prev = dao.get(s.url)
            if (prev != null && prev.userEdited && sub.isNotEmpty()) {
                kept++
                if (prev.removedUpstream) out += prev.copy(removedUpstream = false)
                continue
            }
            if (prev == null) added++ else updated++
            out += entityOf(s, ++sort, sub, prev)
        }
        dao.upsertAll(out)
        return ImportResult(added, updated, kept)
    }

    suspend fun importUrl(url: String): ImportResult = importText(fetchText(url, null, null).body ?: "")

    data class Fetched(val code: Int, val body: String?, val etag: String, val lastModified: String)

    /** 拉订阅 / 地址：ETag / If-Modified-Since、10MB 上限、超时；返回 304 时 body = null */
    suspend fun fetchText(url: String, etag: String?, lastModified: String?): Fetched = withContext(Dispatchers.IO) {
        val u = url.trim()
        if (!u.startsWith("http://", true) && !u.startsWith("https://", true)) throw IllegalArgumentException("地址要以 http:// 或 https:// 开头")
        val rb = Request.Builder().url(u).header("User-Agent", BookHttp.UA).header("Accept", "application/json, text/plain, */*")
        etag?.takeIf { it.isNotBlank() }?.let { rb.header("If-None-Match", it) }
        lastModified?.takeIf { it.isNotBlank() }?.let { rb.header("If-Modified-Since", it) }
        subClient().newCall(rb.build()).execute().use { r ->
            if (r.code == 304) return@withContext Fetched(304, null, etag ?: "", lastModified ?: "")
            if (!r.isSuccessful) throw java.io.IOException("HTTP ${r.code}")
            val len = r.body?.contentLength() ?: -1
            if (len > maxSubBytes) throw TooLargeException(maxSubBytes)
            val bytes = BookHttp.readCapped(r.body?.byteStream(), maxSubBytes)
            Fetched(r.code, BookHttp.decode(bytes, null, r.body?.contentType()?.charset()?.name()), r.header("ETag") ?: "", r.header("Last-Modified") ?: "")
        }
    }

    suspend fun get(url: String): BookSource? = dao.get(url)?.let { BookSource(JsonObjectOf(it.json)) }
    suspend fun entity(url: String) = dao.get(url)
    suspend fun all() = dao.all()
    suspend fun enabled() = dao.enabled()

    fun webBook(e: BookSourceEntity, log: DebugLog? = null, vars: MutableMap<String, String> = HashMap()): WebBook =
        WebBook(BookSource(JsonObjectOf(e.json)), log = log, timeoutMs = e.timeoutMs.toLong(), vars = vars)

    /** 编辑原始 JSON：本机修改过的书源，订阅更新时不覆盖 */
    suspend fun saveJson(oldUrl: String, text: String, timeoutMs: Int? = null): BookSourceEntity {
        val s = BookSource.parseMany(text).singleOrNull() ?: throw IllegalArgumentException("这里只能放一个书源对象")
        val prev = dao.get(oldUrl)
        val e = entityOf(s, prev?.sort ?: (dao.maxSort() + 1), prev?.sub ?: "", prev).copy(userEdited = true, timeoutMs = timeoutMs ?: prev?.timeoutMs ?: 15_000, enabled = s.enabled)
        if (oldUrl.isNotBlank() && oldUrl != s.url) dao.delete(listOf(oldUrl))
        dao.upsert(e)
        return e
    }

    suspend fun setEnabled(urls: List<String>, on: Boolean) {
        dao.setEnabled(urls, on)
        // 原始 JSON 的 enabled 也跟着改，导出时一致
        urls.forEach { u -> dao.get(u)?.let { e -> dao.upsert(e.copy(json = BookSource(JsonObjectOf(e.json)).with("enabled" to on).json.toString())) } }
    }

    suspend fun delete(urls: List<String>) = dao.delete(urls)

    /** 给书源加 / 去掉一个分组（比如「失效」） */
    suspend fun tagGroup(urls: List<String>, group: String, add: Boolean = true) {
        for (u in urls) {
            val e = dao.get(u) ?: continue
            val gs = BookSource.splitGroups(e.groups).toMutableList()
            if (add && group !in gs) gs += group
            if (!add) gs.remove(group)
            val g = gs.joinToString(",")
            dao.upsert(e.copy(groups = g, json = BookSource(JsonObjectOf(e.json)).with("bookSourceGroup" to g).json.toString()))
        }
    }

    suspend fun setCheck(url: String, ms: Long, status: String) {
        dao.setCheck(url, ms, status)
        dao.get(url)?.let { e -> if (ms > 0) dao.upsert(e.copy(json = BookSource(JsonObjectOf(e.json)).with("respondTime" to ms).json.toString())) }
    }

    /** 导出：原始 JSON 数组（不认识的字段原样保留） */
    suspend fun export(urls: List<String>?): String {
        val list = dao.all().filter { urls == null || it.url in urls }
        return JsonArray(list.map { JsonObjectOf(it.json) }).toString()
    }

    // ---------------- 订阅 ----------------

    /** 后台 config.json 的 bookSourceSubs → 只读订阅（不在配置里的后台订阅删掉，书源保留） */
    suspend fun syncAdminSubs(cfg: List<BookSubCfg>) {
        val valid = cfg.filter { it.url.startsWith("http://", true) || it.url.startsWith("https://", true) }
        val existing = dao.subs()
        // v1.6.1：后台删掉的订阅连同它的书源 / 订阅源一起删（同名的其它订阅还在时不删）
        existing.filter { it.fromAdmin && valid.none { c -> c.url == it.url } }.forEach { gone ->
            dao.deleteSub(gone.url)
            val stillUsed = valid.any { (it.name.ifBlank { it.url.substringAfter("://").substringBefore('/') }) == gone.name } ||
                existing.any { it.url != gone.url && it.name == gone.name && (!it.fromAdmin || valid.any { c -> c.url == it.url }) }
            if (!stillUsed) {
                val n = pruneSub(gone.name, null)
                rssPrune?.invoke(gone.name, null)
                com.vplayer.app.util.AppLog.i("booksub", "后台删除了订阅「${gone.name}」，删掉 $n 个书源")
            }
        }
        valid.forEachIndexed { i, c ->
            val prev = existing.firstOrNull { it.url == c.url }
            dao.upsertSub((prev ?: BookSubEntity(c.url, c.name)).copy(
                name = c.name.ifBlank { c.url.substringAfter("://").substringBefore('/') }, enabled = c.enabled,
                kind = c.type.ifBlank { "mixed" }, fromAdmin = true, sort = i,
            ))
        }
    }

    suspend fun addLocalSub(name: String, url: String, kind: String = "mixed") {
        val u = url.trim()
        require(u.startsWith("http://", true) || u.startsWith("https://", true)) { "地址要以 http:// 或 https:// 开头" }
        dao.upsertSub(BookSubEntity(u, name.ifBlank { u.substringAfter("://").substringBefore('/') }, kind = kind, sort = dao.subs().size))
    }

    suspend fun deleteSub(url: String) = dao.deleteSub(url)
    suspend fun setSubEnabled(s: BookSubEntity, on: Boolean) = dao.upsertSub(s.copy(enabled = on))

    /** 拉一个订阅：书源按 bookSourceUrl 更新；本机改过的保留；上游删掉的标记，不删除 */
    suspend fun updateSub(sub: BookSubEntity): BookSubEntity {
        val now = System.currentTimeMillis()
        val res = runCatching {
            val f = fetchText(sub.url, sub.etag, sub.lastModified)
            if (f.code == 304) return@runCatching sub.copy(lastUpdate = now, error = "")
            val text = f.body ?: ""
            // v1.6.1 一个订阅里可以同时有书源和订阅源（RSS）：按字段自动分开
            val split = com.vplayer.app.book.source.SourceKinds.split(text) ?: throw IllegalStateException("不是书源 JSON")
            val total = split.books.size + split.rss.size
            // 保护：上次有内容、这次是空数组 → 当成异常，什么都不删
            if (total == 0 && sub.count > 0) throw IllegalStateException("订阅返回了空列表（上次有 ${sub.count} 个），已忽略，没有删除任何源")
            if (total == 0 && split.unknown > 0) throw IllegalStateException("不是书源 JSON")
            if (split.books.isNotEmpty()) importText(com.vplayer.app.book.source.SourceKinds.toArray(split.books), sub.name)
            val rssUrls = if (split.rss.isNotEmpty()) rssImporter?.invoke(com.vplayer.app.book.source.SourceKinds.toArray(split.rss), sub.name).orEmpty() else emptySet()
            val urls = split.books.mapNotNull { (it["bookSourceUrl"] as? JsonPrimitive)?.content?.trim() }.toSet()
            val n = pruneSub(sub.name, urls)
            rssPrune?.invoke(sub.name, rssUrls)
            if (n > 0) com.vplayer.app.util.AppLog.i("booksub", "订阅「${sub.name}」删掉了 $n 个上游已删除的书源")
            sub.copy(lastUpdate = now, count = total, error = "", etag = f.etag, lastModified = f.lastModified)
        }.getOrElse { e ->
            val msg = when (e) {
                is TooLargeException -> "超过 10MB"
                is java.net.SocketTimeoutException, is java.io.InterruptedIOException -> "超时"
                else -> e.message ?: e.javaClass.simpleName
            }
            com.vplayer.app.util.ErrorLog.record(com.vplayer.app.util.ErrorLog.Cat.SUBSCRIPTION, "书源订阅更新失败：$msg", e.takeIf { it !is TooLargeException }, "订阅 ${sub.url}")
            sub.copy(lastUpdate = now, error = msg)
        }
        dao.upsertSub(res)
        return res
    }

    suspend fun updateAllSubs(): List<BookSubEntity> = dao.subs().filter { it.enabled }.map { updateSub(it) }

    companion object {
        @Suppress("FunctionName")
        fun JsonObjectOf(text: String): JsonObject = (com.vplayer.app.book.rule.JsonPath.parse(text) as? JsonObject) ?: JsonObject(mapOf("bookSourceUrl" to JsonPrimitive("")))
    }
}
