package com.vplayer.app.book.repo

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.vplayer.app.book.db.BookChapterEntity
import com.vplayer.app.book.db.BookDatabase
import com.vplayer.app.book.db.BookEntity
import com.vplayer.app.book.db.BookmarkEntity
import com.vplayer.app.book.local.ComicZip
import com.vplayer.app.book.local.EpubParser
import com.vplayer.app.book.local.EpubWriter
import com.vplayer.app.book.local.TxtImporter
import com.vplayer.app.book.rule.AnalyzeUrl
import com.vplayer.app.book.rule.BookHttp
import com.vplayer.app.book.rule.BookRequest
import com.vplayer.app.book.rule.HtmlText
import com.vplayer.app.book.rule.JsonPath
import com.vplayer.app.book.web.BookInfo
import com.vplayer.app.book.web.SearchBook
import com.vplayer.app.book.web.TocChapter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipFile

/** 阅读器里的一张图：本地压缩包里的文件（zip: / epub:）或网络地址（带书源请求头） */
data class ImageRef(val src: String, val headers: Map<String, String> = emptyMap())

data class ShelfHit(val book: BookEntity, val chapter: Int, val pos: Int, val chapterTitle: String, val snippet: String, val matchStart: Int, val matchLen: Int)

/**
 * v1.6 书架：本地导入（TXT / EPUB / 漫画包）、在线书（书源）、章节内容、进度、书签、全文搜索、导出。
 * 所有文件放在 filesDir/books/<书 id>/；在线章节缓存在 cache/ 子目录。
 */
class BookRepository(
    private val context: Context,
    val db: BookDatabase,
    val prefs: ReaderPrefs,
    val sources: BookSourceRepo,
    private val scope: CoroutineScope,
) {
    val root = File(context.filesDir, "books").apply { mkdirs() }
    val fts = FtsIndex(db)
    private val dao = db.books()
    val shelf = dao.observeRecent()

    fun dir(id: String) = File(root, id)
    private fun contentFile(id: String) = File(dir(id), "content.txt")
    private fun cacheFile(id: String, idx: Int) = File(dir(id), "cache/$idx.txt")
    private val imgCache get() = File(context.cacheDir, "bookimg")

    // ---------------- 本地导入 ----------------

    suspend fun importUri(uri: Uri): BookEntity = withContext(Dispatchers.IO) {
        val cr = context.contentResolver
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: "未命名"
        runCatching {
            cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0)?.let { name = it } }
        }
        val input = cr.openInputStream(uri) ?: throw java.io.IOException("打不开这个文件")
        input.use { importStream(name, it) }
    }

    /** 先完整拷进 App 目录，再按格式解析（失败时删掉，不留半本书） */
    suspend fun importStream(fileName: String, input: InputStream, onProgress: ((String) -> Unit)? = null): BookEntity = withContext(Dispatchers.IO) {
        val id = UUID.randomUUID().toString().replace("-", "").take(16)
        val d = dir(id).apply { mkdirs() }
        val raw = File(d, "import.tmp")
        try {
            raw.outputStream().use { input.copyTo(it, 64 * 1024) }
            val ext = fileName.substringAfterLast('.', "").lowercase()
            val isZip = raw.inputStream().use { val b = ByteArray(4); it.read(b) == 4 && b[0] == 'P'.code.toByte() && b[1] == 'K'.code.toByte() }
            val baseName = fileName.substringBeforeLast('.').trim().ifBlank { "未命名" }
            val book = when {
                isZip && (ext == "epub" || ZipFile(raw).use { it.getEntry("META-INF/container.xml") != null }) -> importEpub(id, raw, baseName)
                isZip -> importComic(id, raw, baseName)
                ext == "epub" || ext == "cbz" -> throw IllegalArgumentException("文件损坏或不是 $ext")
                else -> importTxt(id, raw, baseName, onProgress)
            }
            raw.delete()
            book
        } catch (e: Throwable) {
            d.deleteRecursively()
            throw e
        }
    }

    private suspend fun importTxt(id: String, raw: File, baseName: String, onProgress: ((String) -> Unit)?): BookEntity {
        val content = contentFile(id)
        val res = FileInputStream(raw).use { TxtImporter().import(it, content) { b -> onProgress?.invoke("已读 ${b / 1024 / 1024} MB") } }
        val (title, author) = guessMeta(baseName, content)
        val chapters = res.chapters.mapIndexed { i, c -> BookChapterEntity(id, i, c.title, start = c.start, end = c.end) }
        val cover = File(dir(id), "cover.png")
        CoverMaker.textCover(title, author, cover)
        val b = BookEntity(id, BookEntity.KIND_TXT, title, author, cover = cover.path, chapterCount = chapters.size,
            lastChapter = chapters.lastOrNull()?.title ?: "", charset = res.charset.name(), sizeBytes = res.bytes, durTitle = chapters.firstOrNull()?.title ?: "")
        dao.upsert(b)
        dao.replaceChapters(id, chapters)
        onProgress?.invoke("正在建立全文索引")
        runCatching { fts.index(id, content, chapters.map { Triple(it.idx, it.start, it.end) }) }
        return dao.get(id)!!
    }

    /** 《书名》、作者：xxx（文件名或开头 30 行里） */
    private fun guessMeta(baseName: String, content: File): Pair<String, String> {
        var title = Regex("《([^》]{1,40})》").find(baseName)?.groupValues?.get(1) ?: baseName
        var author = Regex("作者[:：]\\s*([^\\s，,]{1,20})").find(baseName)?.groupValues?.get(1) ?: ""
        if (author.isEmpty()) runCatching {
            content.bufferedReader().useLines { seq ->
                for (l in seq.take(30)) {
                    Regex("作\\s*者\\s*[:：]\\s*([^\\s，,]{1,20})").find(l)?.let { author = it.groupValues[1]; return@useLines }
                }
            }
        }
        title = title.replace(Regex("\\s*作者[:：].*$"), "").trim().ifBlank { baseName }
        return title to author
    }

    private suspend fun importEpub(id: String, raw: File, baseName: String): BookEntity {
        val f = File(dir(id), "book.epub")
        raw.renameTo(f) || run { raw.copyTo(f, true); true }
        val ep = EpubParser.parse(f)
        val content = contentFile(id)
        val chapters = ArrayList<BookChapterEntity>()
        var cover = File(dir(id), "cover.jpg")
        ZipFile(f).use { zip ->
            content.outputStream().buffered().use { os ->
                var pos = 0L
                ep.chapters.forEachIndexed { i, c ->
                    val text = EpubParser.chapterText(zip, c.href).lines().filter { HtmlText.imageOf(it) == null }.joinToString("") { it + "\n" }
                    val bytes = text.toByteArray(Charsets.UTF_8)
                    os.write(bytes)
                    chapters += BookChapterEntity(id, i, c.title, url = c.href, start = pos, end = pos + bytes.size)
                    pos += bytes.size
                }
            }
            val bytes = ep.coverPath?.let { p -> zip.getEntry(p)?.let { e -> zip.getInputStream(e).use { it.readBytes() } } }
            if (bytes == null || !CoverMaker.saveScaled(bytes, cover)) { cover = File(dir(id), "cover.png"); CoverMaker.textCover(ep.title.ifBlank { baseName }, ep.author, cover) }
        }
        val b = BookEntity(id, BookEntity.KIND_EPUB, ep.title.ifBlank { baseName }, ep.author, ep.description, cover = cover.path,
            chapterCount = chapters.size, lastChapter = chapters.lastOrNull()?.title ?: "", sizeBytes = f.length(), durTitle = chapters.firstOrNull()?.title ?: "")
        dao.upsert(b)
        dao.replaceChapters(id, chapters)
        runCatching { fts.index(id, content, chapters.map { Triple(it.idx, it.start, it.end) }) }
        return dao.get(id)!!
    }

    private suspend fun importComic(id: String, raw: File, baseName: String): BookEntity {
        val f = File(dir(id), "comic.zip")
        raw.renameTo(f) || run { raw.copyTo(f, true); true }
        val chs = ComicZip.chapters(f)
        if (chs.isEmpty()) throw IllegalArgumentException("压缩包里没有图片")
        var cover = File(dir(id), "cover.jpg")
        ZipFile(f).use { zip ->
            val first = chs.first().images.first()
            val bytes = zip.getInputStream(zip.getEntry(first)).use { it.readBytes() }
            if (!CoverMaker.saveScaled(bytes, cover)) { cover = File(dir(id), "cover.png"); CoverMaker.textCover(baseName, "", cover, comic = true) }
        }
        val chapters = chs.mapIndexed { i, c -> BookChapterEntity(id, i, c.title, url = c.prefix, start = 0, end = c.images.size.toLong()) }
        val b = BookEntity(id, BookEntity.KIND_COMIC, baseName, cover = cover.path, comic = true, chapterCount = chapters.size,
            lastChapter = chapters.last().title, sizeBytes = f.length(), durTitle = chapters.first().title)
        dao.upsert(b)
        dao.replaceChapters(id, chapters)
        return b
    }

    // ---------------- 书架操作 ----------------

    suspend fun get(id: String) = dao.get(id)
    fun observe(id: String) = dao.observe(id)
    suspend fun chapters(id: String) = dao.chapters(id)
    fun observeChapters(id: String) = dao.observeChapters(id)

    suspend fun delete(id: String) = withContext(Dispatchers.IO) {
        fts.drop(id)
        dao.deleteChunks(id)
        dao.deleteChapters(id)
        dao.deleteBookmarks(id)
        db.downloads().delete(id)
        dao.delete(id)
        dir(id).deleteRecursively()
        File(imgCache, id).deleteRecursively()
    }

    suspend fun rename(id: String, title: String) { if (title.isNotBlank()) dao.rename(id, title.trim()) }

    suspend fun saveProgress(b: BookEntity, chapter: Int, pos: Int, title: String, chapterProgress: Float) {
        val total = b.chapterCount.coerceAtLeast(1)
        val p = ((chapter + chapterProgress.coerceIn(0f, 1f)) / total).coerceIn(0f, 1f)
        dao.saveProgress(b.id, chapter, pos, title, p)
    }

    fun bookmarks(id: String) = dao.observeBookmarks(id)
    suspend fun addBookmark(b: BookmarkEntity) = dao.addBookmark(b)
    suspend fun deleteBookmark(id: Long) = dao.deleteBookmark(id)

    // ---------------- 章节内容 ----------------

    /** 一章的文字（一行一段；图片是 `<img src="…">` 行），去广告在这里做 */
    suspend fun chapterText(b: BookEntity, idx: Int): String = withContext(Dispatchers.IO) {
        val ch = dao.chapter(b.id, idx) ?: return@withContext ""
        val raw = when (b.kind) {
            BookEntity.KIND_TXT -> TxtImporter.readRange(contentFile(b.id), ch.start, ch.end)
            BookEntity.KIND_EPUB -> ZipFile(File(dir(b.id), "book.epub")).use { EpubParser.chapterText(it, ch.url) }
            BookEntity.KIND_COMIC -> comicEntries(b, ch).joinToString("\n") { HtmlText.imgLine("zip:$it") }
            else -> onlineContent(b, idx)
        }
        val filtered = if (b.kind == BookEntity.KIND_COMIC) raw else prefs.adFilter().apply(raw)
        // 只在第一行是章节标题时去掉（阅读器自己画标题）
        val lines = filtered.trimEnd().lines()
        if (lines.isNotEmpty() && lines[0].trim() == ch.title.trim()) lines.drop(1).joinToString("\n") else lines.joinToString("\n")
    }

    private fun comicEntries(b: BookEntity, ch: BookChapterEntity): List<String> =
        ZipFile(File(dir(b.id), "comic.zip")).use { zip -> ComicZip.chapters(ComicZip.entries(zip)).firstOrNull { it.prefix == ch.url }?.images ?: emptyList() }

    /** 章节里的图片（漫画 / 插图） */
    suspend fun chapterImages(b: BookEntity, idx: Int): List<ImageRef> {
        val text = chapterText(b, idx)
        val headers = if (b.isOnline) imageHeaders(b, idx) else emptyMap()
        return text.lines().mapNotNull { HtmlText.imageOf(it) }.map { ImageRef(it, headers) }
    }

    private suspend fun imageHeaders(b: BookEntity, idx: Int): Map<String, String> {
        val e = sources.entity(b.sourceUrl) ?: return emptyMap()
        val ref = dao.chapter(b.id, idx)?.url
        return runCatching { sources.webBook(e).imageHeaders(ref) }.getOrDefault(emptyMap())
    }

    /** 图片文件（压缩包里的解压到缓存，网络图片带书源请求头下载到缓存） */
    suspend fun imageFile(bookId: String, ref: ImageRef): File? = withContext(Dispatchers.IO) {
        val key = MessageDigest.getInstance("MD5").digest(ref.src.toByteArray()).joinToString("") { "%02x".format(it) }
        val f = File(imgCache, "$bookId/$key")
        if (f.exists() && f.length() > 0) return@withContext f
        f.parentFile?.mkdirs()
        val tmp = File(f.path + ".tmp")
        val ok = runCatching {
            when {
                ref.src.startsWith("zip:") -> ZipFile(File(dir(bookId), "comic.zip")).use { z -> z.getInputStream(z.getEntry(ref.src.removePrefix("zip:"))).use { i -> tmp.outputStream().use { i.copyTo(it) } } }
                ref.src.startsWith("epub:") -> ZipFile(File(dir(bookId), "book.epub")).use { z -> z.getInputStream(z.getEntry(ref.src.removePrefix("epub:"))).use { i -> tmp.outputStream().use { i.copyTo(it) } } }
                else -> {
                    // 图片地址也可能带 ,{"headers":…} 选项
                    val req = runCatching { AnalyzeUrl(ref.src, sourceHeaders = ref.headers).build() }.getOrElse { BookRequest(ref.src, headers = ref.headers) }
                    val client = runCatching { com.vplayer.app.data.net.Http.client }.getOrElse { okhttp3.OkHttpClient() }
                    val rb = okhttp3.Request.Builder().url(req.url)
                    req.headers.forEach { (k, v) -> runCatching { rb.header(k, v) } }
                    if (req.headers.keys.none { it.equals("User-Agent", true) }) rb.header("User-Agent", BookHttp.UA)
                    client.newCall(rb.build()).execute().use { r ->
                        if (!r.isSuccessful) throw java.io.IOException("HTTP ${r.code}")
                        r.body!!.byteStream().use { i -> tmp.outputStream().use { i.copyTo(it) } }
                    }
                }
            }
            tmp.renameTo(f)
        }.isSuccess
        if (ok && f.exists()) f else { tmp.delete(); null }
    }

    // ---------------- 在线书 ----------------

    private val contentLocks = ConcurrentHashMap<String, Mutex>()

    private suspend fun webBookFor(b: BookEntity) = sources.entity(b.sourceUrl)?.let { e ->
        val vars = HashMap<String, String>()
        (JsonPath.parse(b.vars.ifBlank { "{}" }) as? JsonObject)?.forEach { (k, v) -> vars[k] = JsonPath.stringOf(v) }
        sources.webBook(e, vars = vars)
    } ?: throw IllegalStateException("书源已删除：${b.sourceName}")

    fun isCached(id: String, idx: Int) = cacheFile(id, idx).exists()

    /** 在线章节：先读缓存，没有就按书源规则取，存进缓存；顺便预取后面 2 章 */
    suspend fun onlineContent(b: BookEntity, idx: Int, prefetch: Boolean = true): String = withContext(Dispatchers.IO) {
        val text = fetchChapter(b, idx)
        if (prefetch) for (k in 1..2) if (idx + k < b.chapterCount && !isCached(b.id, idx + k)) scope.launch(Dispatchers.IO) { runCatching { fetchChapter(b, idx + k) } }
        text
    }

    suspend fun fetchChapter(b: BookEntity, idx: Int): String {
        val f = cacheFile(b.id, idx)
        if (f.exists()) return f.readText()
        val lock = contentLocks.getOrPut("${b.id}/$idx") { Mutex() }
        return lock.withLock {
            if (f.exists()) return@withLock f.readText()
            val ch = dao.chapter(b.id, idx) ?: throw IllegalStateException("没有这一章")
            val next = dao.chapter(b.id, idx + 1)?.url
            val wb = webBookFor(b)
            val c = try { wb.content(TocChapter(ch.title, ch.url, ch.isVolume), next) } catch (e: Exception) {
                if (e !is kotlinx.coroutines.CancellationException && e !is java.io.InterruptedIOException)
                    com.vplayer.app.util.ErrorLog.record(com.vplayer.app.util.ErrorLog.Cat.BOOK, "正文获取失败：${e.message ?: e.javaClass.simpleName}", e, "正文 书源=${b.sourceName} 第 ${idx + 1} 章 ${ch.url}")
                throw e
            }
            if (c.isImages && !b.comic && idx == b.durChapter) dao.upsert((dao.get(b.id) ?: b).copy(comic = true))
            f.parentFile?.mkdirs()
            val tmp = File(f.path + ".tmp")
            tmp.writeText(c.text)
            tmp.renameTo(f)
            c.text
        }
    }

    /** 把搜索结果加入书架：取详情 + 目录（已经在书架上的返回原来那本） */
    suspend fun addOnline(sb: SearchBook, info: BookInfo? = null, toc: List<TocChapter>? = null): BookEntity = withContext(Dispatchers.IO) {
        dao.byBookUrl(sb.bookUrl)?.let { return@withContext it }
        val e = sources.entity(sb.sourceUrl) ?: throw IllegalStateException("书源不存在")
        val vars = HashMap<String, String>()
        val wb = sources.webBook(e, vars = vars)
        val inf = info ?: wb.info(sb)
        val chapters = toc ?: wb.toc(inf)
        val id = UUID.randomUUID().toString().replace("-", "").take(16)
        dir(id).mkdirs()
        var cover = File(dir(id), "cover.jpg")
        val coverOk = inf.coverUrl.isNotBlank() && runCatching {
            imageFile(id, ImageRef(inf.coverUrl, wb.imageHeaders(inf.bookUrl)))?.let { CoverMaker.saveScaled(it.readBytes(), cover) } ?: false
        }.getOrDefault(false)
        val comic = e.type == 2
        if (!coverOk) { cover = File(dir(id), "cover.png"); CoverMaker.textCover(inf.name, inf.author, cover, comic) }
        val b = BookEntity(
            id, BookEntity.KIND_ONLINE, inf.name, inf.author, inf.intro, cover = cover.path, coverUrl = inf.coverUrl, comic = comic,
            sourceUrl = e.url, sourceName = e.name, bookUrl = inf.bookUrl, tocUrl = inf.tocUrl, chapterCount = chapters.size,
            lastChapter = chapters.lastOrNull()?.title ?: inf.lastChapter, updatedAt = System.currentTimeMillis(),
            vars = JsonObject(vars.mapValues { JsonPrimitive(it.value) }).toString(), durTitle = chapters.firstOrNull()?.title ?: "",
        )
        dao.upsert(b)
        dao.replaceChapters(id, chapters.mapIndexed { i, c -> BookChapterEntity(id, i, c.title, c.url, isVolume = c.isVolume) })
        b
    }

    /** 刷新目录（检查更新）：返回新增章节数 */
    suspend fun refreshToc(b: BookEntity): Int = withContext(Dispatchers.IO) {
        val wb = webBookFor(b)
        val toc = wb.toc(BookInfo(b.title, b.author, b.intro, "", b.lastChapter, b.coverUrl, b.tocUrl.ifBlank { b.bookUrl }, b.bookUrl))
        if (toc.isEmpty()) return@withContext 0
        val added = (toc.size - b.chapterCount).coerceAtLeast(0)
        dao.replaceChapters(b.id, toc.mapIndexed { i, c -> BookChapterEntity(b.id, i, c.title, c.url, isVolume = c.isVolume) })
        val cur = dao.get(b.id) ?: b
        dao.upsert(cur.copy(chapterCount = toc.size, lastChapter = toc.last().title, newChapters = cur.newChapters + added, updatedAt = System.currentTimeMillis()))
        added
    }

    /** 书架下拉刷新：所有在线书检查更新（并发 3） */
    suspend fun refreshAll(): Int {
        val list = dao.all().filter { it.isOnline }
        val sem = kotlinx.coroutines.sync.Semaphore(3)
        var total = 0
        kotlinx.coroutines.coroutineScope {
            list.map { b -> launch { sem.acquire(); try { total += runCatching { refreshToc(b) }.getOrDefault(0) } finally { sem.release() } } }.forEach { it.join() }
        }
        return total
    }

    /** 换源：同一本书换到另一个书源的同名书（保留阅读进度：按章节名找，找不到按序号） */
    suspend fun switchSource(b: BookEntity, sb: SearchBook): BookEntity = withContext(Dispatchers.IO) {
        val e = sources.entity(sb.sourceUrl) ?: throw IllegalStateException("书源不存在")
        val wb = sources.webBook(e)
        val inf = wb.info(sb)
        val toc = wb.toc(inf)
        if (toc.isEmpty()) throw IllegalStateException("新书源的目录是空的")
        val idx = toc.indexOfFirst { it.title == b.durTitle }.takeIf { it >= 0 } ?: b.durChapter.coerceAtMost(toc.size - 1)
        dir(b.id).resolve("cache").deleteRecursively()
        dao.replaceChapters(b.id, toc.mapIndexed { i, c -> BookChapterEntity(b.id, i, c.title, c.url, isVolume = c.isVolume) })
        val nb = b.copy(sourceUrl = e.url, sourceName = e.name, bookUrl = inf.bookUrl, tocUrl = inf.tocUrl, chapterCount = toc.size,
            lastChapter = toc.last().title, durChapter = idx, durPos = if (idx == b.durChapter) b.durPos else 0, durTitle = toc[idx].title, comic = e.type == 2 || b.comic)
        dao.upsert(nb)
        nb
    }

    // ---------------- 书架搜索 ----------------

    /** 书名 / 作者 + 全文（导入的小说） */
    suspend fun searchShelf(q: String): Pair<List<BookEntity>, List<ShelfHit>> = withContext(Dispatchers.IO) {
        val key = q.trim()
        if (key.isEmpty()) return@withContext emptyList<BookEntity>() to emptyList()
        val books = dao.all()
        val byTitle = books.filter { it.title.contains(key, true) || it.author.contains(key, true) }
        val indexed = books.filter { it.indexed && contentFile(it.id).exists() }
        val hits = fts.search(indexed.map { it.id to contentFile(it.id) }, key)
        val chapterTitles = HashMap<String, List<BookChapterEntity>>()
        byTitle to hits.mapNotNull { h ->
            val b = indexed.firstOrNull { it.id == h.bookId } ?: return@mapNotNull null
            val chs = chapterTitles.getOrPut(b.id) { dao.chapters(b.id) }
            // 章内位置：TXT 章节的标题行不在正文里，偏移直接用；EPUB 正文里第一行可能是标题（阅读器去掉了），减掉
            val title = chs.getOrNull(h.chapter)?.title ?: ""
            ShelfHit(b, h.chapter, h.pos, title, h.snippet, h.matchStart, h.matchLen)
        }
    }

    // ---------------- 导出 ----------------

    /** 导出 TXT / EPUB：在线书只导出已缓存的章节（没缓存的写一行提示） */
    suspend fun export(b: BookEntity, out: OutputStream, epub: Boolean): Int = withContext(Dispatchers.IO) {
        val chs = dao.chapters(b.id)
        var missing = 0
        val parts = chs.map { c ->
            val text = if (b.isOnline && !isCached(b.id, c.idx)) { missing++; "（这一章还没有缓存）" } else runCatching { chapterText(b, c.idx) }.getOrElse { missing++; "（读取失败）" }
            c.title to text
        }
        if (epub) EpubWriter.write(out, b.title, b.author, parts, File(b.cover).takeIf { it.exists() && b.cover.endsWith(".png") }?.readBytes())
        else out.bufferedWriter(Charsets.UTF_8).let { w ->
            w.write(b.title + "\n"); if (b.author.isNotBlank()) w.write("作者：${b.author}\n"); w.write("\n")
            parts.forEach { (t, body) -> w.write(t + "\n\n"); body.lines().forEach { l -> if (HtmlText.imageOf(l) == null) w.write("\u3000\u3000$l\n") }; w.write("\n") }
            w.flush()
        }
        missing
    }

    @Suppress("unused") private val jobs = ConcurrentHashMap<String, Job>()
}
