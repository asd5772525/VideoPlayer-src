package com.vplayer.app.shuzhai

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.vplayer.app.shuzhai.data.SzBook
import com.vplayer.app.shuzhai.data.SzSettingsRepo
import com.vplayer.app.shuzhai.data.SzStore
import com.vplayer.app.shuzhai.data.SzText
import com.vplayer.app.shuzhai.engine.SzEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** v1.7 书斋入口（AppContainer 里一个）：书架数据、下载引擎、导入导出、自动追更 */
class Shuzhai(val context: Context, val scope: CoroutineScope, dbName: String? = "shuzhai.db") {
    val store = SzStore(context, dbName)
    val settings = SzSettingsRepo(store)
    val engine = SzEngine(store, settings, scope)
    private val json = Json { ignoreUnknownKeys = true }

    init {
        engine.onBookDone = { id -> if (settings.value.exportTree.isNotBlank()) exportToTree(id) }
        engine.onBusy = { if (dbName != null) runCatching { SzKeepAliveWorker.enqueue(context, settings.value.wifiOnly) } }
    }

    fun start() {
        engine.start()
        scheduleAutoUpdate()
    }

    fun scheduleAutoUpdate() {
        val h = settings.value.autoUpdateHours
        val wm = runCatching { WorkManager.getInstance(context) }.getOrNull() ?: return
        if (h <= 0) { wm.cancelUniqueWork("sz-auto-update"); return }
        val req = PeriodicWorkRequestBuilder<SzAutoUpdateWorker>(h.toLong(), TimeUnit.HOURS)
            .setInitialDelay(h.toLong(), TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
        wm.enqueueUniquePeriodicWork("sz-auto-update", ExistingPeriodicWorkPolicy.UPDATE, req)
    }

    // ---------------- 导入 ----------------
    suspend fun import(name: String, input: InputStream): SzBook = withContext(Dispatchers.IO) {
        val raw = input.use { it.readBytes() }
        val lower = name.lowercase()
        val (title, author, chs, cover) = if (lower.endsWith(".epub")) {
            val e = runCatching { SzText.readEpub(raw) }.getOrElse { throw IllegalArgumentException("EPUB 读取失败：${it.message}") }
            Quad(e.title.ifEmpty { SzText.guessMeta(name, "").first }, e.author, e.chapters, e.cover)
        } else {
            val text = SzText.decode(raw)
            val (t, a) = SzText.guessMeta(name, text)
            Quad(t, a, SzText.splitChapters(text), null)
        }
        if (chs.isEmpty()) throw IllegalArgumentException("文件是空的")
        val id = store.addBook(title.take(60), author.take(30), SzBook.KIND_NOVEL)
        store.insertChapters(id, 0, chs.map { Triple(it.first, it.second, 1) })
        store.refreshCounts(id)
        if (cover != null) { store.coverFile(id).writeBytes(cover); store.update(id, "cover" to System.currentTimeMillis()) }
        else scope.launch(Dispatchers.IO) { engine.autoCover(id, title, author) }
        store.book(id)!!
    }

    private data class Quad(val a: String, val b: String, val c: List<Pair<String, String>>, val d: ByteArray?)

    // ---------------- 删除 ----------------
    fun delete(id: String) { engine.deleteTasksOf(id); store.deleteBook(id) }

    // ---------------- 导出 ----------------
    /** 小说 → TXT / EPUB；漫画 → ZIP（每话一个文件夹）。返回导出的章数 */
    fun export(b: SzBook, out: OutputStream, format: String) {
        val rows = store.chapters(b.id)
        if (b.isComic) {
            val z = ZipOutputStream(out)
            for (c in rows) {
                if (c.state != 1) continue
                val names = runCatching { json.decodeFromString<List<String>>(store.chapter(b.id, c.idx)?.second ?: "[]") }.getOrDefault(emptyList())
                val folder = "%03d %s".format(c.idx + 1, safe(c.title))
                for (n in names) {
                    val f = File(store.comicDir(b.id, c.idx), n)
                    if (!f.exists()) continue
                    z.putNextEntry(ZipEntry("$folder/$n")); f.inputStream().use { it.copyTo(z) }; z.closeEntry()
                }
            }
            z.finish(); z.flush(); return
        }
        val s = settings.value
        val chs = rows.filter { it.state == 1 }.map { c -> c.title to SzText.clean(store.chapter(b.id, c.idx)?.second ?: "", s) }
        if (format == "epub") {
            SzText.writeEpub(out, b.title, b.author, chs, store.coverFile(b.id).takeIf { it.exists() }?.readBytes())
        } else {
            val w = out.bufferedWriter(Charsets.UTF_8)
            w.write(b.title + "\n"); if (b.author.isNotEmpty()) w.write("作者：${b.author}\n"); w.write("\n")
            for ((t, body) in chs) { w.write(t + "\n\n"); w.write(body.split("\n").joinToString("\n") { "　　$it" }); w.write("\n\n") }
            w.flush()
        }
    }

    fun exportName(b: SzBook, format: String) = safe(b.title).ifEmpty { "book" } + when { b.isComic -> ".zip"; format == "epub" -> ".epub"; else -> ".txt" }

    private fun safe(s: String) = s.replace(Regex("""[\\/:*?"<>|\r\n]"""), "_").trim().take(80)

    /** 下载完成后另存到设置的文件夹：小说存 TXT / EPUB，漫画和图集存图片文件夹 */
    suspend fun exportToTree(bookId: String) = withContext(Dispatchers.IO) {
        val s = settings.value
        val b = store.book(bookId) ?: return@withContext
        val tree = Uri.parse(s.exportTree)
        val cr = context.contentResolver
        val rootDoc = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        fun child(parent: Uri, name: String, mime: String): Uri? {
            // 同名的先删掉再建（追更后覆盖旧文件）
            runCatching {
                val kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(parent))
                cr.query(kids, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
                    while (c.moveToNext()) if (c.getString(1) == name) {
                        val u = DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0))
                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) return u
                        DocumentsContract.deleteDocument(cr, u)
                    }
                }
            }
            return DocumentsContract.createDocument(cr, parent, mime, name)
        }
        if (!b.isComic) {
            val name = exportName(b, s.exportFormat)
            val u = child(rootDoc, name, if (s.exportFormat == "epub") "application/epub+zip" else "text/plain") ?: throw IllegalStateException("没法在保存位置建文件")
            cr.openOutputStream(u, "wt")?.use { export(b, it, s.exportFormat) }
            return@withContext
        }
        val dir = child(rootDoc, safe(b.title).ifEmpty { b.id }, DocumentsContract.Document.MIME_TYPE_DIR) ?: throw IllegalStateException("没法在保存位置建文件夹")
        val rows = store.chapters(b.id).filter { it.state == 1 }
        val single = rows.size == 1
        for (c in rows) {
            val names = runCatching { json.decodeFromString<List<String>>(store.chapter(b.id, c.idx)?.second ?: "[]") }.getOrDefault(emptyList())
            val target = if (single) dir else child(dir, "%03d %s".format(c.idx + 1, safe(c.title)), DocumentsContract.Document.MIME_TYPE_DIR) ?: continue
            for (n in names) {
                val f = File(store.comicDir(b.id, c.idx), n)
                if (!f.exists()) continue
                val mime = when (n.substringAfterLast('.')) { "png" -> "image/png"; "gif" -> "image/gif"; "webp" -> "image/webp"; else -> "image/jpeg" }
                val u = child(target, n, mime) ?: continue
                cr.openOutputStream(u, "wt")?.use { o -> f.inputStream().use { it.copyTo(o) } }
            }
        }
    }
}

/** 有下载任务时保活（前台通知），直到任务都结束 */
class SzKeepAliveWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val sz = (applicationContext as com.vplayer.app.App).container.shuzhai
        sz.start()
        runCatching { setForeground(getForegroundInfo()) }
        var idle = 0
        while (idle < 3) {
            delay(5_000)
            if (sz.engine.busy) {
                idle = 0
                val running = sz.engine.tasks.value.filter { it.status == "running" }
                runCatching { setForeground(info(if (running.isEmpty()) "书斋：排队中" else "书斋：正在下载 ${running.size} 个 · ${running.first().title} ${running.first().done}/${running.first().total}")) }
            } else idle++
        }
        return Result.success()
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = info("书斋下载中")

    private fun info(text: String): ForegroundInfo {
        val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
        if (android.os.Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null)
            nm.createNotificationChannel(android.app.NotificationChannel(CHANNEL, "书斋下载", android.app.NotificationManager.IMPORTANCE_LOW))
        val n = androidx.core.app.NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(com.vplayer.app.R.drawable.ic_notify).setContentTitle("书斋").setContentText(text).setOngoing(true).setSilent(true).build()
        return if (android.os.Build.VERSION.SDK_INT >= 29) ForegroundInfo(NOTIFY_ID, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(NOTIFY_ID, n)
    }

    companion object {
        private const val CHANNEL = "shuzhai"
        private const val NOTIFY_ID = 7301
        fun enqueue(context: Context, wifiOnly: Boolean) {
            val req = OneTimeWorkRequestBuilder<SzKeepAliveWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED).build()).build()
            WorkManager.getInstance(context).enqueueUniqueWork("sz-keepalive", ExistingWorkPolicy.KEEP, req)
        }
    }
}

/** 定时追更：每隔 N 小时检查连载作品的新章节 */
class SzAutoUpdateWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val sz = (applicationContext as com.vplayer.app.App).container.shuzhai
        sz.start()
        if (sz.engine.updateAll() > 0) SzKeepAliveWorker.enqueue(applicationContext, sz.settings.value.wifiOnly)
        return Result.success()
    }
}
