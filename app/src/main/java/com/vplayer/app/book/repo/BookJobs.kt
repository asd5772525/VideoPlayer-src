package com.vplayer.app.book.repo

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.vplayer.app.book.db.BookDownloadEntity
import com.vplayer.app.book.db.BookSourceEntity
import com.vplayer.app.book.web.DebugLog
import com.vplayer.app.book.web.SearchBook
import com.vplayer.app.book.web.TocChapter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

// ======================= 多书源搜索 =======================

data class MergedBook(val key: String, val name: String, val author: String, val hits: List<SearchBook>) {
    val best get() = hits.minByOrNull { if (it.respondMs < 0) Long.MAX_VALUE else it.respondMs } ?: hits.first()
    val cover get() = hits.firstOrNull { it.coverUrl.isNotBlank() }?.coverUrl ?: ""
    val lastChapter get() = hits.firstOrNull { it.lastChapter.isNotBlank() }?.lastChapter ?: ""
    val intro get() = hits.firstOrNull { it.intro.isNotBlank() }?.intro ?: ""
}

data class BookSearchState(
    val keyword: String = "",
    val running: Boolean = false,
    val total: Int = 0,
    val done: Int = 0,
    val failed: Int = 0,
    val results: List<MergedBook> = emptyList(),
)

object BookMerge {
    fun norm(s: String) = s.lowercase().replace(Regex("[\\s\\p{Punct}《》（）【】「」：:·]"), "")
    fun key(b: SearchBook) = norm(b.name) + "|" + norm(b.author)

    /** 合并：同书名 + 同作者算一本；和关键字完全相同的排前面，其次是来源多的 */
    fun merge(prev: List<MergedBook>, add: List<SearchBook>, keyword: String): List<MergedBook> {
        val map = LinkedHashMap<String, MergedBook>()
        prev.forEach { map[it.key] = it }
        for (b in add) {
            val k = key(b)
            val m = map[k]
            map[k] = if (m == null) MergedBook(k, b.name, b.author, listOf(b))
            else if (m.hits.any { it.sourceUrl == b.sourceUrl }) m else m.copy(hits = m.hits + b)
        }
        val kw = norm(keyword)
        return map.values.sortedWith(compareBy<MergedBook>({ if (norm(it.name) == kw) 0 else if (norm(it.name).contains(kw)) 1 else 2 }, { -it.hits.size }))
    }
}

/** 书源的小说 / 漫画归类：bookSourceType 2 = 漫画；章节自动识别为图片后也会记成 2（只改本机记录，不改原始 JSON） */
fun BookSourceEntity.isComic() = type == 2

class BookSearchRunner(private val sources: BookSourceRepo, private val prefs: ReaderPrefs) {
    /** 并发搜索所有启用的书源（隐藏分组除外），最多 [ReaderConfig.searchConcurrency] 个同时、每个限时；结果边到边合并 */
    fun search(keyword: String, comic: Boolean?, only: List<BookSourceEntity>? = null): Flow<BookSearchState> = channelFlow {
        val cfg = prefs.value
        val list = (only ?: sources.enabled()).filter { s ->
            s.type != 1 && s.type != 3 && BookSourceGroups.visible(s, cfg.hiddenGroups) && (comic == null || s.isComic() == comic)
        }
        var state = BookSearchState(keyword, running = list.isNotEmpty(), total = list.size)
        send(state)
        val sem = Semaphore(cfg.searchConcurrency.coerceIn(1, 8))
        val lock = kotlinx.coroutines.sync.Mutex()
        coroutineScope {
            list.forEach { e ->
                launch(Dispatchers.IO) {
                    sem.withPermit {
                        val res = runCatching {
                            withTimeout(cfg.searchTimeoutSec * 1000L) { runInterruptible { sources.webBook(e).search(keyword) } }
                        }
                        lock.withLock {
                            state = state.copy(
                                done = state.done + 1, failed = state.failed + if (res.isFailure) 1 else 0,
                                results = res.getOrNull()?.let { BookMerge.merge(state.results, it, keyword) } ?: state.results,
                            )
                            send(state)
                        }
                    }
                }
            }
        }
        send(state.copy(running = false))
    }.flowOn(Dispatchers.IO)

}

object BookSourceGroups {
    fun visible(s: BookSourceEntity, hidden: Set<String>): Boolean {
        if (hidden.isEmpty()) return true
        val gs = com.vplayer.app.book.source.BookSource.splitGroups(s.groups)
        return gs.none { it in hidden }
    }

    fun all(list: List<BookSourceEntity>): List<String> = list.flatMap { com.vplayer.app.book.source.BookSource.splitGroups(it.groups) }.distinct().sorted()
}

// ======================= 源检测 =======================

enum class CheckStatus(val code: String, val label: String, val rank: Int) {
    OK("ok", "可用", 0), SEARCH("search", "搜索失败", 1), INFO("info", "详情失败", 2), TOC("toc", "目录失败", 3),
    CONTENT("content", "正文失败", 4), TIMEOUT("timeout", "超时", 5), RUNNING("running", "检测中", -1), WAIT("wait", "等待", -2);
    companion object { fun of(code: String) = entries.firstOrNull { it.code == code } }
}

data class CheckResult(val url: String, val name: String, val status: CheckStatus, val ms: Long, val detail: String = "", val log: DebugLog? = null)

/**
 * v1.6 源检测：搜索（关键字可改，默认「我的」）→ 第一本的详情 → 目录 → 第一章正文。最多 4 个同时，每一步限时。
 * 结果写回书源（respondTime / 状态），失败的可以一键停用 / 删除 / 加「失效」分组。
 */
class SourceChecker(private val sources: BookSourceRepo, private val stepTimeoutMs: Long = 15_000, private val concurrency: Int = 4) {
    fun check(list: List<BookSourceEntity>, keyword: String): Flow<CheckResult> = channelFlow {
        val sem = Semaphore(concurrency)
        list.forEach { send(CheckResult(it.url, it.name, CheckStatus.WAIT, -1)) }
        coroutineScope {
            list.forEach { e ->
                launch(Dispatchers.IO) {
                    sem.withPermit {
                        send(CheckResult(e.url, e.name, CheckStatus.RUNNING, -1))
                        val r = checkOne(e, keyword)
                        runCatching { sources.setCheck(e.url, r.ms, r.status.code) }
                        // v1.6.1 检测结果（开了上传时给后台「书源测试」看；只带书源地址的哈希）
                        com.vplayer.app.util.ErrorLog.recordCheck(e.url, e.name, "check", r.status.code, r.status == CheckStatus.OK, r.status.label, r.ms, if (r.status == CheckStatus.OK) "" else r.detail)
                        send(r)
                    }
                }
            }
        }
    }.flowOn(Dispatchers.IO)

    suspend fun checkOne(e: BookSourceEntity, keyword: String): CheckResult {
        val log = DebugLog()
        val wb = sources.webBook(e, log)
        val t0 = System.currentTimeMillis()
        fun res(s: CheckStatus, d: String = "") = CheckResult(e.url, e.name, s, System.currentTimeMillis() - t0, d, log)
        // 超时会打断请求线程，OkHttp 抛的是 InterruptedIOException（不是 InterruptedException），统一换成超时
        suspend fun <T> step(f: () -> T): T = try { withTimeout(stepTimeoutMs) { runInterruptible(Dispatchers.IO) { f() } } } catch (e: java.io.InterruptedIOException) {
            throw TimeoutCancellationExceptionCompat()
        } catch (e: Exception) {
            if (System.currentTimeMillis() - t0 >= stepTimeoutMs && (e is kotlinx.coroutines.CancellationException || e.cause is java.io.InterruptedIOException)) throw TimeoutCancellationExceptionCompat() else throw e
        }
        return try {
            val books = try { step { wb.search(keyword) } } catch (t: TimeoutCancellationExceptionCompat) { return res(CheckStatus.TIMEOUT, "搜索超时") } catch (t: TimeoutCancellationException) { return res(CheckStatus.TIMEOUT, "搜索超时") } catch (t: Throwable) { return res(CheckStatus.SEARCH, t.message ?: "") }
            val first = books.firstOrNull() ?: return res(CheckStatus.SEARCH, "没有搜到结果")
            val info = try { step { wb.info(first) } } catch (t: TimeoutCancellationExceptionCompat) { return res(CheckStatus.TIMEOUT, "详情超时") } catch (t: TimeoutCancellationException) { return res(CheckStatus.TIMEOUT, "详情超时") } catch (t: Throwable) { return res(CheckStatus.INFO, t.message ?: "") }
            val toc = try { step { wb.toc(info) } } catch (t: TimeoutCancellationExceptionCompat) { return res(CheckStatus.TIMEOUT, "目录超时") } catch (t: TimeoutCancellationException) { return res(CheckStatus.TIMEOUT, "目录超时") } catch (t: Throwable) { return res(CheckStatus.TOC, t.message ?: "") }
            val ch = toc.firstOrNull { !it.isVolume } ?: return res(CheckStatus.TOC, "目录是空的")
            val c = try { step { wb.content(ch, toc.getOrNull(toc.indexOf(ch) + 1)?.url) } } catch (t: TimeoutCancellationExceptionCompat) { return res(CheckStatus.TIMEOUT, "正文超时") } catch (t: TimeoutCancellationException) { return res(CheckStatus.TIMEOUT, "正文超时") } catch (t: Throwable) { return res(CheckStatus.CONTENT, t.message ?: "") }
            if (c.text.isBlank()) return res(CheckStatus.CONTENT, "正文是空的")
            res(CheckStatus.OK, "${books.size} 本 · ${toc.size} 章")
        } catch (t: Throwable) {
            res(CheckStatus.SEARCH, t.message ?: "")
        }
    }
}

/** 一步超时（和协程的 TimeoutCancellationException 区分开，不会被当成取消） */
class TimeoutCancellationExceptionCompat : Exception("超时")

// ======================= 下载（缓存） =======================

/**
 * v1.6 在线书缓存：下载一段章节。并发数和视频下载共用「下载并发数」设置（2 / 3 / 4，默认 3），
 * 每章失败重试 3 次（1s / 2s / 4s 退避），暂停时停在当前章，再开始从没缓存的章继续。
 */
class BookDownloader(private val books: BookRepository, private val concurrency: () -> Int) {
    suspend fun run(bookId: String, onProgress: suspend (done: Int, failed: Int) -> Unit = { _, _ -> }): Pair<Int, Int> {
        val dl = books.db.downloads().get(bookId) ?: return 0 to 0
        val b = books.get(bookId) ?: return 0 to 0
        val all = (dl.start..dl.end.coerceAtMost(b.chapterCount - 1)).toList()
        val done = AtomicInteger(all.count { books.isCached(bookId, it) })
        val failed = AtomicInteger(0)
        val todo = all.filter { !books.isCached(bookId, it) }
        books.db.downloads().status(bookId, BookDownloadEntity.STATUS_RUNNING)
        onProgress(done.get(), 0)
        val sem = Semaphore(concurrency().coerceIn(1, 4))
        coroutineScope {
            todo.map { idx ->
                async(Dispatchers.IO) {
                    sem.withPermit {
                        if (books.db.downloads().get(bookId)?.status == BookDownloadEntity.STATUS_PAUSED) return@withPermit
                        var ok = false
                        for (attempt in 0 until 4) {
                            ok = runCatching { books.fetchChapter(b, idx) }.isSuccess
                            if (ok) break
                            if (attempt < 3) delay(1000L shl attempt)
                        }
                        if (ok) done.incrementAndGet() else failed.incrementAndGet()
                        books.db.downloads().progress(bookId, done.get(), failed.get())
                        onProgress(done.get(), failed.get())
                    }
                }
            }.awaitAll()
        }
        val paused = books.db.downloads().get(bookId)?.status == BookDownloadEntity.STATUS_PAUSED
        if (!paused) books.db.downloads().status(bookId,
            if (failed.get() == 0) BookDownloadEntity.STATUS_DONE else BookDownloadEntity.STATUS_FAILED,
            if (failed.get() == 0) "" else "${failed.get()} 章失败")
        return done.get() to failed.get()
    }
}

class BookDownloadWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val id = inputData.getString("bookId") ?: return Result.failure()
        val c = (applicationContext as com.vplayer.app.App).container
        val (_, failed) = c.books.downloader.run(id)
        return if (failed > 0 && runAttemptCount < 2) Result.retry() else Result.success()
    }

    companion object {
        fun enqueue(context: Context, bookId: String, wifiOnly: Boolean) {
            val req = OneTimeWorkRequestBuilder<BookDownloadWorker>()
                .setInputData(workDataOf("bookId" to bookId))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .addTag("book-dl")
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork("book-dl-$bookId", ExistingWorkPolicy.REPLACE, req)
        }

        fun cancel(context: Context, bookId: String) { WorkManager.getInstance(context).cancelUniqueWork("book-dl-$bookId") }
    }
}

/** 书架 + 书源 + 下载的入口（AppContainer 里一个） */
class BookModule(val context: Context, val scope: kotlinx.coroutines.CoroutineScope, dbName: String? = "books.db", private val settings: () -> Pair<Int, Boolean>) {
    val db = com.vplayer.app.book.db.BookDatabase.create(context, dbName)
    val prefs = ReaderPrefs(context)
    val sources = BookSourceRepo(db)
    /** v1.6.1 订阅源（RSS），存在 files/rss/sources.json */
    val rss = com.vplayer.app.book.rss.RssRepo(if (dbName == null) null else java.io.File(context.filesDir, "rss/sources.json")).also { r ->
        r.keepEdited = { prefs.value.keepEditedSubSources }
        sources.keepEdited = { prefs.value.keepEditedSubSources }
        sources.rssImporter = { text, sub -> r.importText(text, sub) }
        sources.rssPrune = { sub, keep -> r.prune(sub, keep) }
    }
    val repo = BookRepository(context, db, prefs, sources, scope)
    val search = BookSearchRunner(sources, prefs)
    val checker = SourceChecker(sources)
    val downloader = BookDownloader(repo) { settings().first }
    val downloads = db.downloads().observe()

    suspend fun startDownload(bookId: String, start: Int, end: Int) {
        val b = repo.get(bookId) ?: return
        val s = start.coerceIn(0, (b.chapterCount - 1).coerceAtLeast(0))
        val e = end.coerceIn(s, (b.chapterCount - 1).coerceAtLeast(0))
        db.downloads().upsert(BookDownloadEntity(bookId, b.title, s, e))
        BookDownloadWorker.enqueue(context, bookId, settings().second)
    }

    suspend fun pauseDownload(bookId: String) {
        db.downloads().status(bookId, BookDownloadEntity.STATUS_PAUSED)
        BookDownloadWorker.cancel(context, bookId)
    }

    suspend fun resumeDownload(bookId: String) {
        db.downloads().status(bookId, BookDownloadEntity.STATUS_QUEUED)
        BookDownloadWorker.enqueue(context, bookId, settings().second)
    }

    suspend fun deleteDownload(bookId: String) {
        BookDownloadWorker.cancel(context, bookId)
        db.downloads().delete(bookId)
    }

    /** 后台配置里的订阅 → 本机订阅列表，然后拉所有启用的订阅 */
    suspend fun syncSubsFromConfig(cfg: List<com.vplayer.app.data.config.BookSubCfg>) {
        sources.syncAdminSubs(cfg)
        sources.updateAllSubs()
    }

    @Suppress("unused") private fun tocOf(t: TocChapter) = t
}
