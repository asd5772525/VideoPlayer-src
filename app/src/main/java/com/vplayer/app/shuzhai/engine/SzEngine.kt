package com.vplayer.app.shuzhai.engine

import com.vplayer.app.shuzhai.core.LockedChapter
import com.vplayer.app.shuzhai.core.SzNet
import com.vplayer.app.shuzhai.core.Txt
import com.vplayer.app.shuzhai.data.BookSource
import com.vplayer.app.shuzhai.data.SzBook
import com.vplayer.app.shuzhai.data.SzSettingsRepo
import com.vplayer.app.shuzhai.data.SzStore
import com.vplayer.app.shuzhai.site.Ch
import com.vplayer.app.shuzhai.site.Hit
import com.vplayer.app.shuzhai.site.Site
import com.vplayer.app.shuzhai.site.Sites
import com.vplayer.app.shuzhai.site.Work
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** 一个下载任务（移植自 shuzhai engine.py 的 Task） */
@Serializable
class SzTask(
    val id: String,
    val site: String,
    val siteName: String,
    val type: String,
    val input: String,
    val range: String = "",
    var wid: String = "",
    var title: String = "",
    var author: String = "",
    /** queued / running / paused / done / failed */
    var status: String = "queued",
    var error: String = "",
    var book: String? = null,
    var done: Int = 0,
    var total: Int = 0,
    var skipped: Int = 0,
    var failed: Int = 0,
    val created: Long = System.currentTimeMillis(),
    var finished: Long = 0,
    var imgDone: Int = 0,
    var imgTotal: Int = 0,
    var current: String = "",
    var update: Boolean = false,
    var checked: Boolean = false,
    var log: MutableList<String> = mutableListOf(),
    var work: Work? = null,
    var chs: List<Ch> = emptyList(),
) {
    fun copySummary() = TaskSummary(id, site, siteName, type, input, title, author, status, error, book, done, total, skipped, failed, created, finished,
        imgDone, imgTotal, current, update, log.lastOrNull().orEmpty())
}

data class TaskSummary(
    val id: String, val site: String, val siteName: String, val type: String, val input: String, val title: String, val author: String,
    val status: String, val error: String, val book: String?, val done: Int, val total: Int, val skipped: Int, val failed: Int,
    val created: Long, val finished: Long, val imgDone: Int, val imgTotal: Int, val current: String, val update: Boolean, val lastLog: String,
) {
    val active get() = status == "queued" || status == "running"
}

/** 预览结果（发现页的详情弹窗） */
data class Preview(val site: Site, val wid: String, val work: Work, val results: List<Hit>, val inShelf: String?)

class SzEngine(private val store: SzStore, private val settings: SzSettingsRepo, private val scope: CoroutineScope) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val all = ConcurrentHashMap<String, SzTask>()
    private val running = ConcurrentHashMap<String, Job>()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val lock = Any()
    private val _list = MutableStateFlow<List<TaskSummary>>(emptyList())
    val tasks: StateFlow<List<TaskSummary>> = _list
    /** 一个任务完成（书 id）：另存到设置的文件夹 */
    var onBookDone: (suspend (String) -> Unit)? = null
    /** 有任务排队 / 运行时回调（排保活的前台任务） */
    var onBusy: (() -> Unit)? = null
    private var started = false

    private val infoCache = ConcurrentHashMap<String, Pair<Long, Work>>()

    fun applyNet() { val s = settings.value; SzNet.proxy = s.proxy; SzNet.cookies = s.cookies }

    fun start() {
        synchronized(lock) { if (started) return; started = true }
        applyNet()
        for (raw in store.tasksRaw()) {
            val t = runCatching { json.decodeFromString<SzTask>(raw) }.getOrNull() ?: continue
            if (t.status == "running") t.status = "queued"          // 重启后继续
            all[t.id] = t
        }
        publish()
        scope.launch(Dispatchers.Default) {
            while (isActive) {
                schedule()
                withTimeoutOrNull(5_000) { wake.receive() }
            }
        }
        if (all.values.any { it.status == "queued" }) onBusy?.invoke()
    }

    val busy: Boolean get() = all.values.any { it.status == "queued" || it.status == "running" }

    private fun publish() { _list.value = all.values.sortedByDescending { it.created }.map { it.copySummary() } }

    fun task(id: String): SzTask? = all[id]
    fun log(id: String): List<String> = all[id]?.log?.toList() ?: emptyList()

    private fun SzTask.say(msg: String) {
        synchronized(log) {
            log.add(SimpleDateFormat("HH:mm:ss ", Locale.CHINA).format(Date()) + msg)
            val keep = settings.value.keepLog
            while (log.size > keep) log.removeAt(0)
        }
    }

    private fun save(t: SzTask) {
        if (all[t.id] == null) return
        val data = synchronized(t.log) { json.encodeToString(t) }
        store.saveTask(t.id, data)
        publish()
    }

    private fun schedule() {
        synchronized(lock) {
            val limit = settings.value.taskWorkers
            while (running.size < limit) {
                val t = all.values.filter { it.status == "queued" && !running.containsKey(it.id) }.minByOrNull { it.created } ?: break
                running[t.id] = scope.launch(Dispatchers.IO) {
                    try { run(t) } catch (e: Throwable) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        t.status = "failed"; t.error = e.message ?: e.javaClass.simpleName; t.say("任务失败：${t.error}")
                        com.vplayer.app.util.ErrorLog.record(com.vplayer.app.util.ErrorLog.Cat.BOOK, "书斋下载失败：${t.error}", e, "${t.siteName} ${t.title}")
                    } finally {
                        running.remove(t.id)
                        t.book?.let { b -> if (t.status != "running") store.update(b, "status" to "") }
                        save(t)
                        wake.trySend(Unit)
                    }
                }
            }
        }
    }

    // ---------------- 搜索 / 预览 ----------------
    fun workInfo(site: Site, wid: String, fresh: Boolean = false): Work {
        val k = site.id + "|" + wid
        val hit = infoCache[k]
        if (hit != null && !fresh && System.currentTimeMillis() - hit.first < 30 * 60_000) return hit.second
        val info = site.info(wid)
        infoCache[k] = System.currentTimeMillis() to info
        infoCache.entries.removeIf { System.currentTimeMillis() - it.value.first > 3600_000 }
        return info
    }

    fun search(site: Site, kw0: String): List<Hit> {
        applyNet()
        val kw = kw0.trim()
        if (kw.isEmpty()) throw IllegalArgumentException("请填写作品名称")
        val n = Txt.normTitle(kw)
        fun score(h: Hit) = Txt.normTitle(h.title).let { t -> if (t == n) 3 else if (t.startsWith(n)) 2 else if (n in t) 1 else 0 }
        return site.search(kw).take(12).sortedByDescending { score(it) }
            .map { Hit(it.id, Txt.label(it.title), Txt.label(it.author), it.cover) }
    }

    /** 作品名 / 网址 → (站点, 作品 id, 搜索结果) */
    fun resolveInput(sid: String, text0: String): Triple<Site, String, List<Hit>> {
        val text = text0.trim()
        if (Regex("^https?://", RegexOption.IGNORE_CASE).containsMatchIn(text)) {
            val s0 = Sites.find(sid)
            val site = if (s0 != null && s0.idFromUrl(text) != null) s0 else Sites.forUrl(text)
            site ?: throw IllegalArgumentException("没认出这是哪个站点的作品网址")
            return Triple(site, site.idFromUrl(text)!!, emptyList())
        }
        val site = Sites.get(sid)
        val res = search(site, text)
        if (res.isEmpty()) throw IllegalArgumentException("在${site.name}没有搜到「$text」")
        val best = res.firstOrNull { Txt.normTitle(it.title) == Txt.normTitle(text) } ?: res[0]
        return Triple(site, best.id, res)
    }

    fun preview(sid: String, text: String = "", wid: String? = null): Preview {
        applyNet()
        val (site, id, results) = if (wid != null) Triple(Sites.get(sid), wid, emptyList()) else resolveInput(sid, text)
        val info = workInfo(site, id)
        if (info.chapters.isEmpty()) throw IllegalArgumentException("这部作品没有找到任何章节")
        return Preview(site, id, info, results, store.bookBySource(site.id, id)?.id)
    }

    // ---------------- 任务操作 ----------------
    fun add(sid: String, text: String, range: String = "", wid: String = "", title: String = "", updateBook: String? = null): TaskSummary {
        val site = Sites.get(sid)
        if (range.isNotBlank()) Ranges.parse(range, 99_999)
        val t = SzTask(SimpleDateFormat("yyMMdd", Locale.CHINA).format(Date()) + UUID.randomUUID().toString().take(6), sid, site.name, site.type,
            text.take(300), range, wid, title.ifEmpty { text.take(200) }, book = updateBook, update = updateBook != null)
        t.say("已加入队列：${site.name} / ${t.title}" + if (range.isNotBlank()) "，章节 $range" else "")
        all[t.id] = t
        save(t)
        wake.trySend(Unit); onBusy?.invoke()
        return t.copySummary()
    }

    /**
     * 粘贴的一段文字（多行）→ 多个任务：每行一个作品网址（自动识别站点）或作品名（用 sid 指定的站点搜）。
     * 返回 (成功加入的任务, 失败的行和原因)
     */
    fun addLines(sid: String, text: String, range: String = ""): Pair<List<TaskSummary>, List<String>> {
        val ok = ArrayList<TaskSummary>(); val bad = ArrayList<String>()
        for (line in text.lines().map { it.trim() }.filter { it.isNotEmpty() }.take(50)) {
            runCatching {
                if (Regex("^https?://", RegexOption.IGNORE_CASE).containsMatchIn(line)) {
                    val site = Sites.forUrl(line) ?: throw IllegalArgumentException("没认出站点")
                    ok += add(site.id, line, range, site.idFromUrl(line).orEmpty())
                } else {
                    if (sid.isEmpty() || sid == "all") throw IllegalArgumentException("按书名下载要先选一个站点")
                    ok += add(sid, line, range)
                }
            }.onFailure { bad += "$line：${it.message}" }
        }
        return ok to bad
    }

    fun op(id: String, op: String) {
        val t = all[id] ?: throw IllegalArgumentException("任务不存在")
        when {
            op == "pause" && t.status in setOf("queued", "running") -> { t.status = "paused"; t.say("已暂停") }
            op == "resume" && t.status == "paused" -> { t.status = "queued"; t.say("继续"); onBusy?.invoke() }
            op == "retry" && t.status in setOf("failed", "done") -> {
                t.status = "queued"; t.error = ""; t.say("重试失败的章节")
                t.book?.let { store.resetFailed(it) }; onBusy?.invoke()
            }
            op == "delete" -> {
                t.status = "deleted"; all.remove(id); running[id]?.cancel(); store.deleteTask(id); publish(); return
            }
        }
        save(t); wake.trySend(Unit)
    }

    fun clearFinished(): Int {
        val ids = all.values.filter { it.status == "done" || it.status == "failed" }.map { it.id }
        ids.forEach { op(it, "delete") }
        return ids.size
    }

    fun deleteTasksOf(bookId: String) { all.values.filter { it.book == bookId }.forEach { op(it.id, "delete") } }

    fun updateBook(bookId: String): TaskSummary {
        val b = store.book(bookId) ?: throw IllegalArgumentException("书不存在")
        val s = b.source ?: throw IllegalArgumentException("这本书不是下载来的，无法追更")
        all.values.firstOrNull { it.book == bookId && it.active() }?.let { return it.copySummary() }
        return add(s.site, b.title, wid = s.wid, title = b.title, updateBook = bookId)
    }

    private fun SzTask.active() = status == "queued" || status == "running"

    /** 追更：所有没标「读完 / 完结」的下载书 */
    fun updateAll(): Int {
        var n = 0
        for (b in store.books()) if (b.source != null && !b.finished && !b.gallery) runCatching { updateBook(b.id); n++ }
        store.kvSet("lastAutoUpdate", System.currentTimeMillis().toString())
        return n
    }

    // ---------------- 执行一个任务 ----------------
    private fun alive(t: SzTask) = t.status == "running" && all.containsKey(t.id)

    private suspend fun run(t: SzTask) {
        applyNet()
        val site = Sites.get(t.site)
        t.status = "running"; save(t)
        val existing = t.book?.let { store.book(it) }
        if (existing == null) prepare(t, site)
        else if (t.update && !t.checked) checkNew(t, site, null)
        val bid = t.book ?: return
        val pending = store.pendingChapters(bid)
        t.total = store.chapters(bid).size
        if (pending.isNotEmpty()) {
            store.update(bid, "status" to "downloading")
            val work = t.work ?: Work(t.title)
            val bySrc = t.chs.associateBy { it.url }
            val jobs = pending.map { (idx, src, title) -> idx to (bySrc[src] ?: Ch(title, src)) }
            if (site.type == Site.TYPE_NOVEL) novel(t, site, work, jobs) else comic(t, site, work, jobs)
        }
        if (t.status != "running") { store.update(bid, "status" to ""); return }
        val (ok, lk, bad) = store.stateCounts(bid)
        t.done = ok; t.skipped = lk; t.failed = bad; t.status = "done"; t.finished = System.currentTimeMillis()
        store.refreshCounts(bid); store.update(bid, "status" to "")
        t.say("完成：成功 ${t.done} 章" + (if (t.skipped > 0) "，付费跳过 ${t.skipped} 章" else "") + (if (t.failed > 0) "，失败 ${t.failed} 章（可点重试）" else ""))
        t.chs = emptyList()
        save(t)
        if (pending.isNotEmpty()) runCatching { onBookDone?.invoke(bid) }.onFailure { t.say("另存失败：${it.message}") }
    }

    /** 找作品 → 建书（先写好完整目录，正文边下边填） */
    private suspend fun prepare(t: SzTask, site0: Site) {
        var site = site0
        var wid = t.wid
        if (wid.isEmpty()) {
            t.say("在${site.name}查找「${t.input}」…")
            val r = runInterruptible { resolveInput(site.id, t.input) }
            site = r.first; wid = r.second
        }
        val info = runInterruptible { workInfo(site, wid) }
        val allc = info.chapters
        if (allc.isEmpty()) throw RuntimeException("没有找到任何章节")
        val pick = Ranges.parse(t.range, allc.size)
        if (pick.isEmpty()) throw RuntimeException("章节范围内没有章节（本作共 ${allc.size} 章）")
        val chs = pick.map { allc[it] }
        t.wid = wid; t.title = info.title.ifEmpty { t.input }; t.author = info.author
        t.work = info.copy(chapters = emptyList(), description = ""); t.chs = chs
        store.bookBySource(site.id, wid)?.let { own ->                // 已在书架：只补新章节
            t.book = own.id; t.update = true; checkNew(t, site, info); return
        }
        val bid = store.addBook(t.title, t.author, if (site.type == Site.TYPE_NOVEL) SzBook.KIND_NOVEL else SzBook.KIND_COMIC,
            BookSource(site.id, wid, site.name, t.range), Txt.label(info.description).take(2000), "downloading", site.gallery)
        store.insertChapters(bid, 0, chs.map { Triple(it.fullTitle, null, 0) }, chs.map { it.url }, chs.map { json.encodeToString(it) })
        store.refreshCounts(bid); t.book = bid
        val locked = chs.count { it.locked }
        t.say("找到《${t.title}》${if (t.author.isNotEmpty()) "（${t.author}）" else ""}，共 ${allc.size} 章，本次下载 ${chs.size} 章" +
            (if (locked > 0) "（$locked 章付费，${if (site.cookie().isNotEmpty()) "用你的账号尝试" else "将跳过"}）" else "") + "，已加入书架")
        scope.launch(Dispatchers.IO) { fetchCover(bid, info.cover, site) }
        save(t)
    }

    /** 追更：把作品目录里书中还没有的章节追加到末尾 */
    private suspend fun checkNew(t: SzTask, site: Site, info0: Work?) {
        val bid = t.book!!
        val b = store.book(bid)!!
        val wid = b.source?.wid ?: t.wid
        val info = info0 ?: runInterruptible { workInfo(site, wid, fresh = true) }
        val have = store.chapterSrcs(bid)
        val allc = info.chapters
        val last = allc.indices.lastOrNull { allc[it].url in have } ?: -1      // 只追加书里最后一章之后的
        val new = allc.drop(last + 1).filter { it.url !in have }
        val start = store.nextIdx(bid)
        if (new.isNotEmpty()) {
            store.insertChapters(bid, start, new.map { Triple(it.fullTitle, null, 0) }, new.map { it.url }, new.map { json.encodeToString(it) })
            store.refreshCounts(bid)
        }
        t.wid = wid; t.title = b.title; t.author = b.author; t.checked = true; t.chs = new
        t.work = info.copy(chapters = emptyList(), description = "")
        t.say(if (new.isNotEmpty()) "《${b.title}》有 ${new.size} 个新章节" else "《${b.title}》暂无新章节")
    }

    private fun chOf(t: SzTask, idx: Int, ch: Ch): Ch =
        if (ch.extra.isNotEmpty() || ch.locked) ch
        else t.book?.let { b -> store.chapterExtra(b, idx).takeIf { it.isNotBlank() }?.let { runCatching { json.decodeFromString<Ch>(it) }.getOrNull() } } ?: ch

    private suspend fun novel(t: SzTask, site: Site, work: Work, jobs: List<Pair<Int, Ch>>) {
        val bid = t.book!!
        val total = jobs.size; val done = AtomicInteger(0)
        val cfg = settings.value
        val sem = Semaphore(cfg.chapterWorkers)
        t.total = total
        coroutineScope {
            jobs.map { (idx, ch0) ->
                async(Dispatchers.IO) {
                    sem.withPermit {
                        if (!alive(t)) return@withPermit
                        val ch = chOf(t, idx, ch0)
                        if (ch.locked && site.cookie().isEmpty()) {
                            store.setChapter(bid, idx, "", 2); t.say("「${ch.title}」付费章节，跳过")
                        } else {
                            for (attempt in 0 until 3) {
                                try {
                                    var text = runInterruptible { site.text(ch, work) }
                                    if (text.length < 20) throw RuntimeException("正文为空")
                                    val first = text.substringBefore("\n"); val rest = text.substringAfter("\n", "")
                                    val a = Txt.normTitle(first); val b = Txt.normTitle(ch.title)          // 去掉正文开头重复的章节标题
                                    if (a.isNotEmpty() && (a == b || (a.length < 40 && b.isNotEmpty() && (b in a || a in b)))) text = rest
                                    store.setChapter(bid, idx, text, 1); break
                                } catch (e: LockedChapter) {
                                    store.setChapter(bid, idx, "", 2); t.say("「${ch.title}」跳过：${e.message}"); break
                                } catch (e: kotlinx.coroutines.CancellationException) { throw e
                                } catch (e: Exception) {
                                    if (attempt == 2) { store.setChapter(bid, idx, "", 3); t.say("「${ch.title}」失败：${e.message}") }
                                    else delay((1500L * (attempt + 1)))
                                }
                            }
                        }
                        val d = done.incrementAndGet()
                        t.done = d; t.current = ch.title
                        if (d % 20 == 0 || d == total) { t.say("进度 $d/$total"); save(t); store.refreshCounts(bid) } else publish()
                        if (cfg.interval > 0) delay((cfg.interval * 1000).toLong())
                    }
                }
            }.awaitAll()
        }
    }

    private suspend fun comic(t: SzTask, site: Site, work: Work, jobs: List<Pair<Int, Ch>>) {
        val bid = t.book!!
        val cfg = settings.value
        for ((n, pair) in jobs.withIndex()) {
            val (idx, ch0) = pair
            if (!alive(t)) return
            val ch = chOf(t, idx, ch0)
            t.current = ch.title; t.imgDone = 0; t.imgTotal = 0
            if (ch.locked && site.cookie().isEmpty()) { store.setChapter(bid, idx, "[]", 2); t.say("「${ch.title}」付费章节，跳过"); continue }
            try {
                val urls = runInterruptible { site.images(ch, work) }.map { Txt.absUrl(it, site.base) }
                if (urls.isEmpty()) throw RuntimeException("本章没有图片")
                val dir = store.comicDir(bid, idx).apply { mkdirs() }
                val names = arrayOfNulls<String>(urls.size)
                val ref = site.referer(ch)
                t.imgTotal = urls.size
                var todo = urls.indices.toList()
                for (rnd in 0 until 3) {                     // 失败的图片再试两次
                    if (todo.isEmpty() || !alive(t)) break
                    if (rnd > 0) delay(1500L * rnd)
                    val sem = Semaphore(cfg.imageWorkers)
                    coroutineScope {
                        todo.map { i ->
                            async(Dispatchers.IO) {
                                sem.withPermit {
                                    if (!alive(t)) return@withPermit
                                    val data = runCatching { runInterruptible { SzNet.request(urls[i], referer = ref, cookie = site.cookie().ifEmpty { null }, timeoutSec = 60, tries = 1).bytes } }.getOrNull()
                                    val ext = SzNet.imgExt(data)
                                    if (ext != null) {
                                        val nm = "%03d.%s".format(i + 1, ext)
                                        File(dir, nm).writeBytes(data!!)
                                        names[i] = nm
                                        t.imgDone = names.count { it != null }; publish()
                                    }
                                }
                            }
                        }.awaitAll()
                    }
                    todo = todo.filter { names[it] == null }
                }
                val got = names.filterNotNull()
                if (!alive(t) && got.size < urls.size) return
                if (got.isEmpty()) throw RuntimeException("图片全部下载失败")
                store.setChapter(bid, idx, json.encodeToString(got), 1)
                t.say("第 ${n + 1}/${jobs.size} 话「${ch.title}」${got.size}/${urls.size} 张")
                if (idx == 0 && !store.coverFile(bid).exists()) runCatching { File(dir, got[0]).copyTo(store.coverFile(bid), true); store.update(bid, "cover" to System.currentTimeMillis()) }
            } catch (e: LockedChapter) {
                store.setChapter(bid, idx, "[]", 2); t.say("「${ch.title}」跳过：${e.message}")
            } catch (e: kotlinx.coroutines.CancellationException) { throw e
            } catch (e: Exception) {
                store.setChapter(bid, idx, "[]", 3); t.say("「${ch.title}」失败：${e.message}")
            }
            t.done = n + 1
            if ((n + 1) % 3 == 0) { save(t); store.refreshCounts(bid) } else publish()
            if (cfg.interval > 0) delay((cfg.interval * 1000).toLong())
        }
    }

    fun fetchCover(bid: String, url: String?, site: Site?): Boolean {
        if (url.isNullOrBlank()) return false
        return runCatching {
            val u = if (site != null) Txt.absUrl(url, site.base) else url
            val data = SzNet.request(u, referer = site?.referer(Ch("", "")) ?: site?.base, timeoutSec = 20, tries = 1).bytes
            if (SzNet.imgExt(data) == null) return false
            store.coverFile(bid).writeBytes(data)
            store.update(bid, "cover" to System.currentTimeMillis()); true
        }.getOrDefault(false)
    }

    /** 本地导入的书：按书名去起点找封面 */
    fun autoCover(bid: String, title: String, author: String) {
        runCatching {
            val (t, _) = SzNet.text("https://m.qidian.com/soushu/${Txt.quote(title)}.html", null, timeoutSec = 12)
            val names = Regex(""""bName":"([^"]*)"""").findAll(t).map { it.groupValues[1] }.toList()
            val auths = Regex(""""bAuth":"([^"]*)"""").findAll(t).map { it.groupValues[1] }.toList()
            val bids = Regex(""""bid":(\d+)""").findAll(t).map { it.groupValues[1] }.toList()
            var best: String? = null; var score = 0
            names.zip(bids).forEachIndexed { i, (n, b) ->
                var sc = if (Txt.normTitle(n) == Txt.normTitle(title)) 10 else if (Txt.normTitle(title) in Txt.normTitle(n) || Txt.normTitle(n) in Txt.normTitle(title)) 4 else 0
                if (author.isNotEmpty() && i < auths.size && Txt.normTitle(auths[i]) == Txt.normTitle(author)) sc += 6
                if (sc > score) { best = b; score = sc }
            }
            if (best != null && score >= 4) fetchCover(bid, "https://bookcover.yuewen.com/qdbimg/349573/$best/300", null)
        }
    }
}

/** 章节范围："" 全部；"10"；"10-20"；"10-"；"-20"；"last5"；可用逗号组合。返回 0 起的下标 */
object Ranges {
    fun parse(r0: String?, total: Int): List<Int> {
        val r = Regex("\\s").replace((r0 ?: "").replace("，", ",").replace("～", "-").replace("~", "-").replace("至", "-"), "")
        if (r.isEmpty()) return (0 until total).toList()
        val idx = sortedSetOf<Int>()
        val lastRe = Regex("(?:last|最后|后)(\\d+)章?", RegexOption.IGNORE_CASE)
        for (p in r.split(",").filter { it.isNotEmpty() }) {
            val lm = lastRe.matchEntire(p)
            if (lm != null) { idx.addAll(maxOf(0, total - lm.groupValues[1].toInt()) until total); continue }
            val m = Regex("(\\d*)-(\\d*)").matchEntire(p)
            val (a, b) = when {
                m != null -> (m.groupValues[1].toIntOrNull() ?: 1) to (m.groupValues[2].toIntOrNull() ?: total)
                p.all { it.isDigit() } -> p.toInt() to p.toInt()
                else -> throw IllegalArgumentException("看不懂的章节范围：$p")
            }
            idx.addAll((maxOf(1, a) - 1) until minOf(total, b))
        }
        return idx.toList()
    }
}
