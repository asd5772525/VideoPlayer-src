package com.vplayer.app.book.rss

import com.vplayer.app.book.rule.AnalyzeRule
import com.vplayer.app.book.rule.JsonPath
import com.vplayer.app.book.source.BookSource
import com.vplayer.app.book.source.ExploreParser
import com.vplayer.app.book.web.DebugLog
import com.vplayer.app.book.web.WebBook
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.io.File

/**
 * v1.6.1「阅读」(Legado) 订阅源（RssSource）。字段和 Legado 的 RssSource 一样是扁平的（规则不是嵌套对象）；
 * 原始 JSON 原样保存，不认识的字段导出时还给用户。App 不内置任何订阅源。
 */
class RssSource(val json: JsonObject) {
    private fun str(k: String): String = (json[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content ?: ""
    private fun bool(k: String, def: Boolean) = (json[k] as? JsonPrimitive)?.booleanOrNull ?: def

    val url: String get() = str("sourceUrl").trim()
    val name: String get() = str("sourceName").ifBlank { url }
    val icon: String get() = str("sourceIcon")
    val group: String get() = str("sourceGroup")
    val comment: String get() = str("sourceComment")
    val enabled: Boolean get() = bool("enabled", true)
    val enableJs: Boolean get() = bool("enableJs", true)
    val loadWithBaseUrl: Boolean get() = bool("loadWithBaseUrl", true)
    val singleUrl: Boolean get() = bool("singleUrl", false)
    val sortUrl: String get() = str("sortUrl")
    val articleStyle: Int get() = (json["articleStyle"] as? JsonPrimitive)?.intOrNull ?: 0
    val customOrder: Int get() = (json["customOrder"] as? JsonPrimitive)?.intOrNull ?: 0
    val ruleArticles: String get() = str("ruleArticles")
    val ruleNextPage: String get() = str("ruleNextPage")
    val ruleTitle: String get() = str("ruleTitle")
    val rulePubDate: String get() = str("rulePubDate")
    val ruleDescription: String get() = str("ruleDescription")
    val ruleImage: String get() = str("ruleImage")
    val ruleLink: String get() = str("ruleLink")
    val ruleContent: String get() = str("ruleContent")
    val style: String get() = str("style")
    val injectJs: String get() = str("injectJs")
    val header: String get() = str("header")
    val loginUrl: String get() = str("loginUrl")

    /** 这些字段 App 用不上（需要浏览器 / WebView 注入），调试和导入时提示 */
    fun unsupported(): List<String> = buildList {
        if (injectJs.isNotBlank()) add("injectJs（网页注入 JS）")
        if (style.isNotBlank()) add("style（网页样式）")
        if (str("preloadJs").isNotBlank()) add("preloadJs")
        if (str("startHtml").isNotBlank() || str("startJs").isNotBlank()) add("startHtml / startJs")
        if (str("shouldOverrideUrlLoading").isNotBlank()) add("shouldOverrideUrlLoading")
        if (loginUrl.isNotBlank() || str("loginUi").isNotBlank()) add("登录（loginUrl / loginUi）")
        if (str("contentWhitelist").isNotBlank() || str("contentBlacklist").isNotBlank()) add("正文网址黑白名单")
    }

    /** 当成书源用（共用请求 / 规则 / Cookie / header / JS 的实现） */
    fun asBookSource(): BookSource = BookSource(buildJsonObject {
        put("bookSourceUrl", JsonPrimitive(url)); put("bookSourceName", JsonPrimitive(name))
        if (header.isNotBlank()) put("header", JsonPrimitive(header))
        json["enabledCookieJar"]?.let { put("enabledCookieJar", it) }
    })

    fun with(vararg kv: Pair<String, Any?>): RssSource = RssSource(buildJsonObject {
        json.forEach { (k, v) -> put(k, v) }
        kv.forEach { (k, v) -> put(k, when (v) { null -> JsonNull; is Boolean -> JsonPrimitive(v); is Number -> JsonPrimitive(v); is JsonElement -> v; else -> JsonPrimitive(v.toString()) }) }
    })

    companion object {
        fun parseMany(text: String): List<RssSource> {
            val e = JsonPath.parse(text.trim().removePrefix("\uFEFF")) ?: return emptyList()
            val arr = when (e) { is JsonArray -> e.toList(); is JsonObject -> listOf(e); else -> emptyList() }
            return arr.filterIsInstance<JsonObject>().filter { com.vplayer.app.book.source.SourceKinds.isRss(it) }.map(::RssSource)
        }
    }
}

data class RssSort(val name: String, val url: String)
data class RssArticle(val title: String, val link: String, val pubDate: String = "", val description: String = "", val image: String = "", val sort: String = "")
data class RssPage(val articles: List<RssArticle>, val nextUrl: String?)

/**
 * 订阅源的规则执行：分类（sortUrl）→ 文章列表（ruleArticles，前面带 - 倒序；为空时按标准 RSS / Atom XML 解析）→ 下一页（ruleNextPage，PAGE = 同一地址翻页）
 * → 正文（ruleContent，在文章链接的网页上取）。请求、CSS / JSON / XPath / 正则 / JS 规则全部复用书源引擎。
 */
class RssEngine(val source: RssSource, val log: DebugLog? = null, timeoutMs: Long = 15_000, fetcher: com.vplayer.app.book.rule.BookFetcher = com.vplayer.app.book.rule.BookHttp) {
    private val wb = WebBook(source.asBookSource(), fetcher, log, timeoutMs)

    fun sorts(): List<RssSort> {
        val s = source.sortUrl.trim()
        if (s.isEmpty()) return listOf(RssSort("", source.url))
        val text = if (s.startsWith("@js:", true) || s.startsWith("<js>", true)) {
            val code = if (s.startsWith("@js:", true)) s.substring(4) else s.removePrefix("<js>").substringBeforeLast("</js>")
            AnalyzeRule(null, source.url, wb.ctx).js(code, null)?.let { if (it is List<*>) it.joinToString("\n") else it.toString() } ?: ""
        } else s
        val list = ExploreParser.parse(text).map { RssSort(it.title, it.url) }.filter { it.url.isNotBlank() }
        // sortUrl 只写了一个地址（没有「名称::」）
        if (list.isEmpty() && !text.contains("::") && !text.trimStart().startsWith("[")) text.trim().takeIf { it.isNotEmpty() }?.let { return listOf(RssSort("", it)) }
        return list.ifEmpty { listOf(RssSort("", source.url)) }
    }

    fun articles(sort: RssSort, page: Int = 1, url: String? = null): RssPage {
        log?.add(DebugLog.Kind.STEP, "列表「${sort.name.ifBlank { "默认" }}」第 $page 页")
        source.unsupported().takeIf { it.isNotEmpty() }?.let { log?.add(DebugLog.Kind.INFO, "不支持（忽略）：${it.joinToString("、")}") }
        wb.ctx.extraBindings["page"] = page
        val resp = wb.fetch(url ?: sort.url, null, page, source.url)
        var rule = source.ruleArticles.trim()
        if (rule.isEmpty()) {
            log?.add(DebugLog.Kind.INFO, "列表规则为空，按标准 RSS / Atom 解析")
            return RssPage(defaultXml(resp.body, sort.name), null).also { log?.add(DebugLog.Kind.INFO, "共 ${it.articles.size} 篇") }
        }
        val reverse = rule.startsWith("-")
        if (reverse) rule = rule.substring(1)
        val r = AnalyzeRule(resp.body, resp.url, wb.ctx)
        val items = r.getElements(rule)
        log?.add(DebugLog.Kind.RULE, "ruleArticles「$rule」→ ${items.size} 项")
        val next = source.ruleNextPage.trim().let { np ->
            when {
                np.isEmpty() -> null
                np.equals("PAGE", true) -> sort.url
                else -> runCatching { r.getString(np, true) }.getOrNull()?.takeIf { it.isNotBlank() && it != resp.url }
            }
        }
        val out = items.mapIndexedNotNull { i, item ->
            val c = r.child(item)
            fun v(field: String, rl: String, isUrl: Boolean = false) = if (rl.isBlank()) "" else runCatching { c.getString(rl, isUrl) }
                .onFailure { log?.add(DebugLog.Kind.ERR, "$field「$rl」出错：${it.message}") }.getOrDefault("")
                .also { if (i == 0) log?.add(DebugLog.Kind.RULE, "$field「$rl」→ ${it.take(200).ifEmpty { "（空）" }}") }
            val title = v("ruleTitle", source.ruleTitle).trim()
            if (title.isEmpty()) null
            else RssArticle(title, v("ruleLink", source.ruleLink, true), v("rulePubDate", source.rulePubDate).trim(),
                v("ruleDescription", source.ruleDescription).trim(), v("ruleImage", source.ruleImage, true), sort.name)
        }.let { if (reverse) it.reversed() else it }
        log?.add(DebugLog.Kind.INFO, "共 ${out.size} 篇" + (next?.let { "，下一页 $it" } ?: ""))
        return RssPage(out, next)
    }

    /** 正文 HTML。没有 ruleContent 时返回 null（交给网页打开）；单页源（singleUrl）也返回 null */
    fun content(a: RssArticle): String? {
        if (source.singleUrl || source.ruleContent.isBlank()) { log?.add(DebugLog.Kind.INFO, "没有正文规则，需要打开网页"); return null }
        if (a.link.isBlank()) return a.description.ifBlank { null }
        log?.add(DebugLog.Kind.STEP, "正文 ${a.link}")
        val resp = wb.fetch(a.link, null, 1, source.url)
        val html = AnalyzeRule(resp.body, resp.url, wb.ctx).getString(source.ruleContent)
        log?.add(DebugLog.Kind.RULE, "ruleContent → ${html.length} 字")
        return html
    }

    companion object {
        /** 标准 RSS 2.0 / Atom（Legado 的 RssParserDefault 同样的字段） */
        fun defaultXml(xml: String, sort: String = ""): List<RssArticle> {
            val doc = Jsoup.parse(xml, "", Parser.xmlParser())
            val items = doc.select("item").ifEmpty { doc.select("entry") }
            return items.mapNotNull { it ->
                val title = it.selectFirst("title")?.text()?.trim().orEmpty()
                if (title.isEmpty()) return@mapNotNull null
                val link = it.selectFirst("link")?.let { l -> l.attr("href").ifBlank { l.text() } }.orEmpty().trim()
                val desc = (it.selectFirst("description") ?: it.selectFirst("summary") ?: it.selectFirst("content"))?.text().orEmpty()
                val img = it.selectFirst("enclosure[type^=image]")?.attr("url") ?: it.select("media|content, media|thumbnail").firstOrNull()?.attr("url")
                    ?: Regex("""<img[^>]+src=["']([^"']+)""").find(desc)?.groupValues?.get(1) ?: ""
                RssArticle(title, link, (it.selectFirst("pubDate") ?: it.selectFirst("published") ?: it.selectFirst("updated"))?.text().orEmpty().trim(),
                    Jsoup.parse(desc).text().take(300), img, sort)
            }
        }
    }
}

@Serializable
data class RssEntry(
    val url: String,
    val name: String,
    val group: String = "",
    val enabled: Boolean = true,
    val json: String,
    val sort: Int = 0,
    val sub: String = "",
    val userEdited: Boolean = false,
    val removedUpstream: Boolean = false,
    val checkStatus: String = "",
    val checkMs: Long = 0,
) { val source: RssSource get() = RssSource(JsonPath.parse(json) as? JsonObject ?: JsonObject(emptyMap())) }

/**
 * 订阅源列表：存在 files/rss/sources.json（不动 books.db 的结构，零迁移风险）。
 * 导入 / 订阅合并规则和书源一样；订阅里删掉的同样镜像删除（见 [prune]）。
 */
class RssRepo(private val file: File?) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val mutex = Mutex()
    private val _list = MutableStateFlow(load())
    val list: StateFlow<List<RssEntry>> = _list
    var keepEdited: () -> Boolean = { false }

    private fun load(): List<RssEntry> = file?.takeIf { it.exists() }?.let { runCatching { json.decodeFromString<List<RssEntry>>(it.readText()) }.getOrNull() }.orEmpty()
    private fun save(l: List<RssEntry>) {
        val s = l.sortedWith(compareBy({ it.sort }, { it.name }))
        _list.value = s
        file?.let { f -> runCatching { f.parentFile?.mkdirs(); val tmp = File(f.path + ".tmp"); tmp.writeText(json.encodeToString(s)); tmp.renameTo(f) } }
    }

    /** 导入（手动 sub = "" 或订阅名）；返回这次的订阅源地址 */
    suspend fun importText(text: String, sub: String = ""): Set<String> = mutex.withLock {
        val items = RssSource.parseMany(text).filter { it.url.isNotBlank() }
        val cur = _list.value.associateBy { it.url }.toMutableMap()
        var sort = (cur.values.maxOfOrNull { it.sort } ?: 0)
        for (s in items) {
            val prev = cur[s.url]
            if (prev != null && prev.userEdited && sub.isNotEmpty()) { if (prev.removedUpstream) cur[s.url] = prev.copy(removedUpstream = false); continue }
            cur[s.url] = RssEntry(s.url, s.name, s.group, prev?.enabled ?: s.enabled, s.json.toString(), prev?.sort ?: ++sort,
                sub.ifEmpty { prev?.sub ?: "" }, checkStatus = prev?.checkStatus ?: "", checkMs = prev?.checkMs ?: 0)
        }
        save(cur.values.toList())
        items.map { it.url }.toSet()
    }

    /** 订阅 [sub] 里已经没有的订阅源删掉（keep = null：整个订阅被删）。手动导入的不动；本机改过的看「保留本地修改过的源」 */
    suspend fun prune(sub: String, keep: Set<String>?): Int = mutex.withLock {
        if (sub.isBlank()) return@withLock 0
        val cur = _list.value
        val gone = cur.filter { it.sub == sub && (keep == null || it.url !in keep) }
        val (kept, del) = gone.partition { it.userEdited && keepEdited() }
        val delSet = del.map { it.url }.toSet(); val keptSet = kept.map { it.url }.toSet()
        save(cur.filter { it.url !in delSet }.map { if (it.url in keptSet) it.copy(removedUpstream = true) else it })
        del.size
    }

    suspend fun setEnabled(urls: Collection<String>, on: Boolean) = mutex.withLock {
        save(_list.value.map { if (it.url in urls) it.copy(enabled = on, json = it.source.with("enabled" to on).json.toString()) else it })
    }
    suspend fun delete(urls: Collection<String>) = mutex.withLock { save(_list.value.filter { it.url !in urls }) }
    suspend fun setCheck(url: String, status: String, ms: Long) = mutex.withLock { save(_list.value.map { if (it.url == url) it.copy(checkStatus = status, checkMs = ms) else it }) }
    fun get(url: String) = _list.value.firstOrNull { it.url == url }
    fun export(urls: Collection<String>? = null): String = JsonArray(_list.value.filter { urls == null || it.url in urls }.map { it.source.json }).toString()
    fun groups(): List<String> = _list.value.flatMap { BookSource.splitGroups(it.group) }.distinct().sorted()

    /** 检测：列表 → 第一篇正文（有正文规则时）。返回 状态码 to 说明 */
    suspend fun check(e: RssEntry, timeoutMs: Long = 15_000, fetcher: com.vplayer.app.book.rule.BookFetcher = com.vplayer.app.book.rule.BookHttp): Pair<String, String> = withContext(Dispatchers.IO) {
        val t0 = System.currentTimeMillis()
        val eng = RssEngine(e.source, null, timeoutMs, fetcher)
        val r = try {
            val sort = eng.sorts().first()
            val page = eng.articles(sort)
            val first = page.articles.firstOrNull()
            if (first == null) "list" to "列表是空的"
            else try {
                val c = eng.content(first)
                if (c != null && c.isBlank()) "content" to "正文是空的" else "ok" to "${page.articles.size} 篇" + if (c == null) "（正文用网页打开）" else ""
            } catch (t: Throwable) { "content" to (t.message ?: t.javaClass.simpleName) }
        } catch (t: Throwable) { "list" to (t.message ?: t.javaClass.simpleName) }
        setCheck(e.url, r.first, System.currentTimeMillis() - t0)
        com.vplayer.app.util.ErrorLog.recordCheck(e.url, e.name, "check", r.first, r.first == "ok", if (r.first == "ok") "可用" else if (r.first == "list") "列表失败" else "正文失败",
            System.currentTimeMillis() - t0, if (r.first == "ok") "" else r.second)
        r
    }
}
