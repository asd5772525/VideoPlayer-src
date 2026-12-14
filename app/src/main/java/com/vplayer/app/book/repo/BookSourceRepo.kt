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

data class ImportResult(val added: Int, val updated: Int, val kept: Int = 0) {
    val text get() = "新增 $added 个，更新 $updated 个" + if (kept > 0) "，保留本机修改 $kept 个" else ""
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

    fun entityOf(s: BookSource, sort: Int, sub: String = "", prev: BookSourceEntity? = null): BookSourceEntity = BookSourceEntity(
        url = s.url, name = s.name, groups = s.group, enabled = prev?.enabled ?: s.enabled, type = s.type,
        json = s.json.toString(), sort = prev?.sort ?: sort, sub = sub.ifEmpty { prev?.sub ?: "" },
        userEdited = false, removedUpstream = false, respondTime = prev?.respondTime ?: s.respondTime,
        checkStatus = prev?.checkStatus ?: "", checkAt = prev?.checkAt ?: 0, timeoutMs = prev?.timeoutMs ?: 15_000,
        hasExplore = s.exploreUrl.isNotBlank(), addedAt = prev?.addedAt ?: System.currentTimeMillis(),
    )

    suspend fun importText(text: String, sub: String = ""): ImportResult {
        val list = BookSource.parseMany(text)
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
        existing.filter { it.fromAdmin && valid.none { c -> c.url == it.url } }.forEach { dao.deleteSub(it.url) }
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
            val list = try { BookSource.parseMany(text) } catch (e: BookSource.NotSourceJson) { throw IllegalStateException("不是书源 JSON") }
            importText(text, sub.name)
            val urls = list.map { it.url }.toSet()
            dao.bySub(sub.name).filter { it.url !in urls && !it.removedUpstream }.forEach { dao.upsert(it.copy(removedUpstream = true)) }
            sub.copy(lastUpdate = now, count = list.size, error = "", etag = f.etag, lastModified = f.lastModified)
        }.getOrElse { e ->
            val msg = when (e) {
                is TooLargeException -> "超过 10MB"
                is java.net.SocketTimeoutException, is java.io.InterruptedIOException -> "超时"
                else -> e.message ?: e.javaClass.simpleName
            }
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
