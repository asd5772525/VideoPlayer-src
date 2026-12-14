package com.vplayer.app.book.web

import com.vplayer.app.book.rule.AnalyzeRule
import com.vplayer.app.book.rule.AnalyzeUrl
import com.vplayer.app.book.rule.BookFetcher
import com.vplayer.app.book.rule.BookHttp
import com.vplayer.app.book.rule.BookResponse
import com.vplayer.app.book.rule.HtmlText
import com.vplayer.app.book.rule.JsBook
import com.vplayer.app.book.rule.JsSource
import com.vplayer.app.book.rule.RuleContext
import com.vplayer.app.book.rule.RuleError
import com.vplayer.app.book.source.BookSource
import com.vplayer.app.book.source.ExploreKind
import com.vplayer.app.book.source.ExploreParser
import java.util.concurrent.CopyOnWriteArrayList

data class SearchBook(
    val name: String,
    val author: String,
    val bookUrl: String,
    val coverUrl: String = "",
    val intro: String = "",
    val kind: String = "",
    val lastChapter: String = "",
    val sourceUrl: String = "",
    val sourceName: String = "",
    val respondMs: Long = -1,
    val sourceType: Int = 0,
)

data class BookInfo(
    val name: String, val author: String, val intro: String, val kind: String, val lastChapter: String,
    val coverUrl: String, val tocUrl: String, val bookUrl: String,
)

data class TocChapter(val title: String, val url: String, val isVolume: Boolean = false)

data class ChapterContent(val text: String, val pages: Int, val isImages: Boolean)

/** 书源调试日志：每次请求的地址 / 状态 / 耗时 / 响应（截断），每条规则取到的值和错误 */
class DebugLog(val maxBody: Int = 3000) {
    enum class Kind { STEP, REQ, RESP, RULE, ERR, INFO }
    data class Entry(val t: Long, val kind: Kind, val text: String)
    val entries = CopyOnWriteArrayList<Entry>()
    @Volatile var listener: ((Entry) -> Unit)? = null
    private val t0 = System.currentTimeMillis()
    fun add(kind: Kind, text: String) { val e = Entry(System.currentTimeMillis() - t0, kind, text); entries += e; listener?.invoke(e) }
    fun asText(): String = entries.joinToString("\n") { e -> "[${e.t}ms] ${e.kind.label()} ${e.text}" }
    private fun Kind.label() = when (this) { Kind.STEP -> "==="; Kind.REQ -> ">>"; Kind.RESP -> "<<"; Kind.RULE -> "·"; Kind.ERR -> "!!"; Kind.INFO -> "--" }
}

/**
 * v1.6 用一个书源做 搜索 / 发现 / 详情 / 目录 / 正文（同步，调用方放在 IO 线程）。
 * 所有请求经过 [BookHttp]（App 的 OkHttp：DoH、DNS 缓存、连接池），每个书源单独超时。
 */
class WebBook(
    val source: BookSource,
    private val fetcher: BookFetcher = BookHttp,
    val log: DebugLog? = null,
    private val timeoutMs: Long = 15_000,
    val vars: MutableMap<String, String> = HashMap(),
) {
    val ctx = RuleContext(
        vars = vars,
        logger = { log?.add(DebugLog.Kind.INFO, it) },
        ajaxImpl = { u, base -> fetch(u, null, 1, base, quiet = true).body },
        jsSource = JsSource(source.url, source.name),
    )

    val headers: Map<String, String> by lazy {
        val h = source.header.trim()
        if (h.isEmpty()) emptyMap()
        else {
            val text = if (h.startsWith("@js:", true) || h.startsWith("<js>", true)) {
                val code = if (h.startsWith("@js:", true)) h.substring(4) else h.removePrefix("<js>").removeSuffix("</js>")
                AnalyzeRule(null, source.url, ctx).js(code, null)?.toString() ?: ""
            } else h
            AnalyzeUrl.parseHeaders(text).also { if (it.isEmpty()) log?.add(DebugLog.Kind.ERR, "header 不是 JSON 对象，已忽略") }
        }
    }

    private fun checkType() {
        if (source.type == 1) throw RuleError("不支持音频书源（bookSourceType = 1）")
        if (source.type == 3) throw RuleError("不支持文件类书源（bookSourceType = 3）")
    }

    fun fetch(urlRule: String, key: String?, page: Int, base: String, quiet: Boolean = false): BookResponse {
        val req = AnalyzeUrl(urlRule, key, page, base, source.url, headers, AnalyzeRule(null, base, ctx)).build()
        log?.add(DebugLog.Kind.REQ, "${req.method} ${req.url}" + (req.body?.let { " body=" + String(it, Charsets.ISO_8859_1).take(200) } ?: "") +
            (req.charset?.let { " charset=$it" } ?: ""))
        try {
            val r = fetcher.fetch(req, timeoutMs, if (source.enabledCookieJar) source.url else null)
            if (!quiet || log != null) log?.add(DebugLog.Kind.RESP, "${r.code} · ${r.timeMs}ms · ${r.bytes} 字节 · ${r.url}\n" + r.body.take(log?.maxBody ?: 3000) + if (r.body.length > (log?.maxBody ?: 3000)) "\n…（已截断，共 ${r.body.length} 字）" else "")
            return r
        } catch (e: BookHttp.HttpStatusError) {
            log?.add(DebugLog.Kind.RESP, "${e.response.code} · ${e.response.timeMs}ms · ${e.response.url}\n" + e.response.body.take(500))
            throw e
        } catch (e: Exception) {
            log?.add(DebugLog.Kind.ERR, "请求失败：${e.javaClass.simpleName} ${e.message ?: ""}")
            throw e
        }
    }

    private fun rv(r: AnalyzeRule, field: String, rule: String, isUrl: Boolean = false, show: Boolean): String {
        if (rule.isBlank()) return ""
        return try {
            r.getString(rule, isUrl).also { if (show) log?.add(DebugLog.Kind.RULE, "$field「$rule」→ ${it.take(300).ifEmpty { "（空）" }}") }
        } catch (e: Exception) {
            log?.add(DebugLog.Kind.ERR, "$field「$rule」出错：${e.message}")
            ""
        }
    }

    // ---------------- 搜索 / 发现 ----------------

    fun search(key: String, page: Int = 1): List<SearchBook> {
        checkType()
        log?.add(DebugLog.Kind.STEP, "搜索「$key」第 $page 页")
        if (source.searchUrl.isBlank()) throw RuleError("这个书源没有搜索地址（searchUrl）")
        val t0 = System.currentTimeMillis()
        // 列表规则里的 JS 也能用 key / page（Legado 一样）
        ctx.extraBindings["key"] = key
        ctx.extraBindings["page"] = page
        val resp = fetch(source.searchUrl, key, page, source.url)
        return parseList(resp, source.ruleSearch, System.currentTimeMillis() - t0)
    }

    fun exploreKinds(): List<ExploreKind> {
        val e = source.exploreUrl.trim()
        if (e.isEmpty()) return emptyList()
        val text = if (e.startsWith("@js:", true) || e.startsWith("<js>", true)) {
            val code = if (e.startsWith("@js:", true)) e.substring(4) else e.removePrefix("<js>").substringBeforeLast("</js>")
            AnalyzeRule(null, source.url, ctx).js(code, null)?.let { if (it is List<*>) it.joinToString("\n") else it.toString() } ?: ""
        } else e
        return ExploreParser.parse(text)
    }

    fun explore(url: String, page: Int = 1): List<SearchBook> {
        checkType()
        log?.add(DebugLog.Kind.STEP, "发现 $url 第 $page 页")
        val t0 = System.currentTimeMillis()
        ctx.extraBindings["page"] = page
        val resp = fetch(url, null, page, source.url)
        return parseList(resp, source.ruleExplore, System.currentTimeMillis() - t0)
    }

    private fun parseList(resp: BookResponse, rules: BookSource.Rules, ms: Long): List<SearchBook> {
        val r = AnalyzeRule(resp.body, resp.url, ctx)
        val pattern = source.bookUrlPattern.takeIf { it.isNotBlank() }?.let { runCatching { Regex(it) }.getOrNull() }
        if (pattern != null && pattern.containsMatchIn(resp.url)) {
            log?.add(DebugLog.Kind.INFO, "地址符合 bookUrlPattern，按详情页解析")
            return listOfNotNull(infoFrom(r, SearchBook("", "", resp.url, sourceUrl = source.url, sourceName = source.name))?.toSearch(ms))
        }
        val listRule = rules["bookList"]
        val items = try { r.getElements(listRule) } catch (e: Exception) {
            log?.add(DebugLog.Kind.ERR, "bookList「$listRule」出错：${e.message}"); throw e
        }
        log?.add(DebugLog.Kind.RULE, "bookList「$listRule」→ ${items.size} 项")
        if (items.isEmpty() && source.ruleBookInfo["name"].isNotBlank()) {
            // 搜索直接跳到了详情页
            val one = infoFrom(r, SearchBook("", "", resp.url, sourceUrl = source.url, sourceName = source.name))
            if (one != null && one.name.isNotBlank()) { log?.add(DebugLog.Kind.INFO, "列表为空，按详情页解析到「${one.name}」"); return listOf(one.toSearch(ms)) }
        }
        return items.mapIndexedNotNull { i, item ->
            val c = r.child(item)
            val show = i == 0
            val name = rv(c, "name", rules["name"], show = show).trim()
            if (name.isEmpty()) return@mapIndexedNotNull null
            SearchBook(
                name = name,
                author = cleanAuthor(rv(c, "author", rules["author"], show = show)),
                bookUrl = rv(c, "bookUrl", rules["bookUrl"], true, show).ifBlank { resp.url },
                coverUrl = rv(c, "coverUrl", rules["coverUrl"], true, show),
                intro = rv(c, "intro", rules["intro"], show = show),
                kind = rv(c, "kind", rules["kind"], show = show).replace('\n', ','),
                lastChapter = rv(c, "lastChapter", rules["lastChapter"], show = show),
                sourceUrl = source.url, sourceName = source.name, respondMs = ms, sourceType = source.type,
            )
        }.also { log?.add(DebugLog.Kind.INFO, "共 ${it.size} 本") }
    }

    private fun BookInfo.toSearch(ms: Long) = SearchBook(name, author, bookUrl, coverUrl, intro, kind, lastChapter, source.url, source.name, ms, source.type)

    private fun cleanAuthor(a: String) = a.replace(Regex("^\\s*(作\\s*者|author)\\s*[:：]\\s*", RegexOption.IGNORE_CASE), "").trim()

    // ---------------- 详情 ----------------

    /** 详情页的响应（目录地址就是详情页时，目录直接复用，不再请求） */
    private var infoPage: BookResponse? = null

    fun info(book: SearchBook): BookInfo {
        checkType()
        log?.add(DebugLog.Kind.STEP, "详情 ${book.bookUrl}")
        ctx.jsBook = JsBook(book.name, book.author, book.bookUrl, "")
        val resp = fetch(book.bookUrl, null, 1, source.url)
        infoPage = resp
        val r = AnalyzeRule(resp.body, resp.url, ctx)
        return infoFrom(r, book) ?: throw RuleError("详情页解析失败")
    }

    private fun infoFrom(rIn: AnalyzeRule, book: SearchBook): BookInfo? {
        val rules = source.ruleBookInfo
        var r = rIn
        val init = rules["init"]
        if (init.isNotBlank()) {
            val e = runCatching { r.getElement(init) }.onFailure { log?.add(DebugLog.Kind.ERR, "init「$init」出错：${it.message}") }.getOrNull()
            log?.add(DebugLog.Kind.RULE, "init「$init」→ ${if (e == null) "（空，按整页解析）" else "已定位"}")
            if (e != null) r = r.child(e)
        }
        val tocUrl = rv(r, "tocUrl", rules["tocUrl"], true, true).ifBlank { rIn.baseUrl }
        return BookInfo(
            name = rv(r, "name", rules["name"], show = true).trim().ifBlank { book.name },
            author = cleanAuthor(rv(r, "author", rules["author"], show = true)).ifBlank { book.author },
            intro = rv(r, "intro", rules["intro"], show = true).let { HtmlText.format(it, rIn.baseUrl) }.ifBlank { book.intro },
            kind = rv(r, "kind", rules["kind"], show = true).replace('\n', ',').ifBlank { book.kind },
            lastChapter = rv(r, "lastChapter", rules["lastChapter"], show = true).ifBlank { book.lastChapter },
            coverUrl = rv(r, "coverUrl", rules["coverUrl"], true, true).ifBlank { book.coverUrl },
            tocUrl = tocUrl,
            bookUrl = book.bookUrl.ifBlank { rIn.baseUrl },
        )
    }

    // ---------------- 目录 ----------------

    fun toc(info: BookInfo, maxPages: Int = 50): List<TocChapter> {
        checkType()
        log?.add(DebugLog.Kind.STEP, "目录 ${info.tocUrl}")
        ctx.jsBook = JsBook(info.name, info.author, info.bookUrl, info.tocUrl)
        val rules = source.ruleToc
        val out = ArrayList<TocChapter>()
        val visited = HashSet<String>()
        val queue = ArrayDeque<String>()
        queue += info.tocUrl
        var pages = 0
        while (queue.isNotEmpty() && pages < maxPages) {
            val url = queue.removeFirst()
            if (!visited.add(url)) continue
            pages++
            val resp = infoPage?.takeIf { pages == 1 && (it.url == url || url == info.bookUrl) }?.also { log?.add(DebugLog.Kind.INFO, "目录就在详情页，复用") }
                ?: fetch(url, null, 1, url)
            infoPage = null
            val r = AnalyzeRule(resp.body, resp.url, ctx)
            val list = try { r.getElements(rules["chapterList"]) } catch (e: Exception) {
                log?.add(DebugLog.Kind.ERR, "chapterList「${rules["chapterList"]}」出错：${e.message}"); throw e
            }
            log?.add(DebugLog.Kind.RULE, "chapterList「${rules["chapterList"]}」→ ${list.size} 项（第 $pages 页）")
            list.forEachIndexed { i, item ->
                val c = r.child(item)
                val show = pages == 1 && i == 0
                val title = rv(c, "chapterName", rules["chapterName"], show = show).trim()
                if (title.isEmpty()) return@forEachIndexed
                val curl = rv(c, "chapterUrl", rules["chapterUrl"], true, show).ifBlank { resp.url }
                val vol = rules["isVolume"].takeIf { it.isNotBlank() }?.let { rv(c, "isVolume", it, show = show) }?.let { it.isNotBlank() && it != "false" && it != "0" } ?: false
                out += TocChapter(title, curl, vol)
            }
            val nextRule = rules["nextTocUrl"]
            if (nextRule.isNotBlank()) {
                val next = runCatching { r.getStringList(nextRule, true) }.onFailure { log?.add(DebugLog.Kind.ERR, "nextTocUrl 出错：${it.message}") }.getOrDefault(emptyList())
                    .filter { it.isNotBlank() && it !in visited }
                log?.add(DebugLog.Kind.RULE, "nextTocUrl「$nextRule」→ ${next.joinToString(" ").ifEmpty { "（空，目录结束）" }}")
                queue.addAll(next)
            }
        }
        if (pages >= maxPages && queue.isNotEmpty()) log?.add(DebugLog.Kind.ERR, "目录超过 $maxPages 页，停止翻页")
        if (out.isNotEmpty()) log?.add(DebugLog.Kind.INFO, "共 ${out.size} 章：${out.first().title} … ${out.last().title}")
        return out
    }

    // ---------------- 正文 ----------------

    fun content(chapter: TocChapter, nextChapterUrl: String? = null, maxPages: Int = 50): ChapterContent {
        checkType()
        log?.add(DebugLog.Kind.STEP, "正文「${chapter.title}」${chapter.url}")
        val rules = source.ruleContent
        if (rules["content"].isBlank()) throw RuleError("没有正文规则（ruleContent.content）")
        val parts = ArrayList<String>()
        val visited = HashSet<String>()
        var url: String? = chapter.url
        var pages = 0
        ctx.extraBindings["title"] = chapter.title
        while (url != null && pages < maxPages) {
            if (!visited.add(url)) { log?.add(DebugLog.Kind.ERR, "正文翻页回到了访问过的地址，停止"); break }
            pages++
            val resp = fetch(url, null, 1, url)
            val r = AnalyzeRule(resp.body, resp.url, ctx)
            val text = try { r.getString(rules["content"]) } catch (e: Exception) {
                log?.add(DebugLog.Kind.ERR, "content「${rules["content"]}」出错：${e.message}"); throw e
            }
            log?.add(DebugLog.Kind.RULE, "content（第 $pages 页）→ ${text.length} 字：${text.take(200)}")
            parts += HtmlText.format(text, resp.url)
            val nextRule = rules["nextContentUrl"]
            url = if (nextRule.isBlank()) null else {
                val list = runCatching { r.getStringList(nextRule, true) }.onFailure { log?.add(DebugLog.Kind.ERR, "nextContentUrl 出错：${it.message}") }.getOrDefault(emptyList())
                val n = list.firstOrNull { it.isNotBlank() && it !in visited && it != nextChapterUrl }
                log?.add(DebugLog.Kind.RULE, "nextContentUrl「$nextRule」→ ${n ?: "（空 / 已是下一章，结束）"}")
                n
            }
        }
        if (pages >= maxPages && url != null) log?.add(DebugLog.Kind.ERR, "正文超过 $maxPages 页，停止翻页")
        var all = parts.filter { it.isNotBlank() }.joinToString("\n")
        val rr = rules["replaceRegex"]
        if (rr.isNotBlank()) {
            all = if (rr.contains("<js>", true) || rr.startsWith("@js:", true)) AnalyzeRule(all, chapter.url, ctx).getString(rr)
            else AnalyzeRule.applyReplaceRegex(all, rr)
            all = HtmlText.clean(all)
            log?.add(DebugLog.Kind.RULE, "replaceRegex「$rr」→ ${all.length} 字")
        }
        val images = source.type == 2 || HtmlText.isMostlyImages(all)
        return ChapterContent(all, pages, images)
    }

    /** 图片请求头：书源 header + Referer（没写时用章节地址） */
    fun imageHeaders(referer: String?): Map<String, String> {
        val h = LinkedHashMap(headers)
        if (referer != null && h.keys.none { it.equals("Referer", true) }) h["Referer"] = referer
        return h
    }
}
