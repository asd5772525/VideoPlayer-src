package com.vplayer.app.shuzhai.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/** 书的来源（下载来的书才有） */
@Serializable
data class BookSource(val site: String, val wid: String, val siteName: String = "", val range: String = "")

data class SzBook(
    val id: String, val title: String, val author: String, val kind: String, val chapters: Int, val words: Long,
    val added: Long, val lastRead: Long, val progCh: Int, val progPct: Float, val cover: Long, val source: BookSource?,
    val intro: String, val status: String, val finished: Boolean, val updated: Long, val pending: Int = 0, val gallery: Boolean = false,
) {
    val isComic get() = kind == KIND_COMIC
    val downloading get() = status == "downloading"
    /** 读过的比例（0..1） */
    val readFrac get() = if (chapters <= 0) 0f else ((progCh + progPct) / chapters).coerceIn(0f, 1f)
    companion object { const val KIND_NOVEL = "novel"; const val KIND_COMIC = "comic" }
}

/** 章节状态：0 等待下载 1 正常 2 付费跳过 3 下载失败 */
data class SzChapter(val book: String, val idx: Int, val title: String, val state: Int, val src: String, val size: Int = 0)

data class SzMark(val id: Long, val book: String, val ch: Int, val pct: Float, val text: String, val created: Long)

/**
 * 书斋数据（SQLite，WAL）。表结构和 shuzhai store.py 一样：书、章节、书签、下载任务、设置、每日阅读统计。
 * 漫画图片存 files/shuzhai/comics/<书>/<章>/001.jpg，封面存 files/shuzhai/covers/<书>.img
 */
class SzStore(context: Context, name: String? = "shuzhai.db") {
    val root = File(context.filesDir, if (name == null) "shuzhai-test-${UUID.randomUUID()}" else "shuzhai").apply { mkdirs() }
    val covers = File(root, "covers").apply { mkdirs() }
    val comics = File(root, "comics").apply { mkdirs() }

    private val helper = object : SQLiteOpenHelper(context, name, null, 1) {
        override fun onConfigure(db: SQLiteDatabase) { db.enableWriteAheadLogging() }
        override fun onCreate(db: SQLiteDatabase) {
            listOf(
                """CREATE TABLE books(id TEXT PRIMARY KEY, title TEXT, author TEXT DEFAULT '', kind TEXT DEFAULT 'novel', chapters INT DEFAULT 0,
                   words INT DEFAULT 0, added INT, last_read INT DEFAULT 0, prog_ch INT DEFAULT 0, prog_pct REAL DEFAULT 0, cover INT DEFAULT 0,
                   source TEXT DEFAULT '', intro TEXT DEFAULT '', status TEXT DEFAULT '', finished INT DEFAULT 0, updated INT DEFAULT 0, gallery INT DEFAULT 0)""",
                "CREATE TABLE chapters(book TEXT, idx INT, title TEXT, body TEXT, state INT DEFAULT 1, src TEXT DEFAULT '', extra TEXT DEFAULT '', PRIMARY KEY(book, idx)) WITHOUT ROWID",
                "CREATE TABLE marks(id INTEGER PRIMARY KEY, book TEXT, ch INT, pct REAL, text TEXT, created INT)",
                "CREATE INDEX marks_book ON marks(book)",
                "CREATE TABLE tasks(id TEXT PRIMARY KEY, data TEXT)",
                "CREATE TABLE kv(k TEXT PRIMARY KEY, v TEXT)",
                "CREATE TABLE daily(day TEXT PRIMARY KEY, secs INT DEFAULT 0, chars INT DEFAULT 0)",
            ).forEach { db.execSQL(it) }
        }
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}
    }
    val db: SQLiteDatabase get() = helper.writableDatabase

    /** 书架有变化就 +1（界面据此刷新） */
    private val _changes = MutableStateFlow(0L)
    val changes: StateFlow<Long> = _changes
    fun touch() { _changes.value = _changes.value + 1 }

    private val json = Json { ignoreUnknownKeys = true }

    // ---------------- kv ----------------
    fun kvGet(k: String): String? = db.rawQuery("SELECT v FROM kv WHERE k=?", arrayOf(k)).use { if (it.moveToFirst()) it.getString(0) else null }
    fun kvSet(k: String, v: String) { db.execSQL("INSERT OR REPLACE INTO kv VALUES(?,?)", arrayOf(k, v)) }

    // ---------------- 书 ----------------
    private fun Cursor.book(pending: Int = 0): SzBook {
        fun s(c: String) = getString(getColumnIndexOrThrow(c)) ?: ""
        fun l(c: String) = getLong(getColumnIndexOrThrow(c))
        val src = s("source").takeIf { it.isNotBlank() }?.let { runCatching { json.decodeFromString<BookSource>(it) }.getOrNull() }
        return SzBook(s("id"), s("title"), s("author"), s("kind"), l("chapters").toInt(), l("words"), l("added"), l("last_read"),
            l("prog_ch").toInt(), getFloat(getColumnIndexOrThrow("prog_pct")), l("cover"), src, s("intro"), s("status"), l("finished") != 0L,
            l("updated"), pending, l("gallery") != 0L)
    }

    fun books(): List<SzBook> {
        val pend = HashMap<String, Int>()
        db.rawQuery("SELECT book, COUNT(*) FROM chapters WHERE state=0 GROUP BY book", null).use { while (it.moveToNext()) pend[it.getString(0)] = it.getInt(1) }
        return db.rawQuery("SELECT * FROM books", null).use { c -> buildList { while (c.moveToNext()) add(c.book()) } }
            .map { it.copy(pending = pend[it.id] ?: 0) }
            .sortedByDescending { maxOf(it.lastRead, it.added) }
    }

    fun book(id: String): SzBook? = db.rawQuery("SELECT * FROM books WHERE id=?", arrayOf(id)).use { if (it.moveToFirst()) it.book() else null }

    fun bookBySource(site: String, wid: String): SzBook? = books().firstOrNull { it.source?.site == site && it.source.wid == wid }

    fun newId(): String = UUID.randomUUID().toString().replace("-", "").take(10)

    fun addBook(title: String, author: String, kind: String, source: BookSource? = null, intro: String = "", status: String = "", gallery: Boolean = false): String {
        val id = newId()
        db.insert("books", null, ContentValues().apply {
            put("id", id); put("title", title); put("author", author); put("kind", kind); put("added", System.currentTimeMillis())
            put("source", source?.let { json.encodeToString(it) } ?: ""); put("intro", intro); put("status", status); put("gallery", if (gallery) 1 else 0)
        })
        touch(); return id
    }

    fun update(id: String, vararg kv: Pair<String, Any?>) {
        val cv = ContentValues()
        kv.forEach { (k, v) ->
            when (v) { null -> cv.putNull(k); is String -> cv.put(k, v); is Int -> cv.put(k, v); is Long -> cv.put(k, v); is Float -> cv.put(k, v)
                is Double -> cv.put(k, v); is Boolean -> cv.put(k, if (v) 1 else 0); else -> cv.put(k, v.toString()) }
        }
        db.update("books", cv, "id=?", arrayOf(id)); touch()
    }

    fun refreshCounts(id: String) {
        val kind = book(id)?.kind ?: return
        db.execSQL("""UPDATE books SET chapters=(SELECT COUNT(*) FROM chapters WHERE book=?),
            words=(SELECT COALESCE(SUM(LENGTH(body)),0) FROM chapters WHERE book=? AND state=1 AND ?='novel'), updated=? WHERE id=?""",
            arrayOf(id, id, kind, System.currentTimeMillis(), id))
        touch()
    }

    fun deleteBook(id: String) {
        db.beginTransaction()
        try {
            db.delete("books", "id=?", arrayOf(id)); db.delete("chapters", "book=?", arrayOf(id)); db.delete("marks", "book=?", arrayOf(id))
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        File(covers, "$id.img").delete()
        File(comics, id).deleteRecursively()
        touch()
    }

    fun coverFile(id: String) = File(covers, "$id.img")
    fun comicDir(id: String, idx: Int) = File(comics, "$id/$idx")

    // ---------------- 章节 ----------------
    /** (标题, 正文, 状态, src, extra) */
    fun insertChapters(book: String, start: Int, list: List<Triple<String, String?, Int>>, srcs: List<String> = emptyList(), extras: List<String> = emptyList()) {
        db.beginTransaction()
        try {
            val st = db.compileStatement("INSERT OR REPLACE INTO chapters(book,idx,title,body,state,src,extra) VALUES(?,?,?,?,?,?,?)")
            list.forEachIndexed { i, (t, body, state) ->
                st.clearBindings()
                st.bindString(1, book); st.bindLong(2, (start + i).toLong()); st.bindString(3, t)
                if (body == null) st.bindNull(4) else st.bindString(4, body)
                st.bindLong(5, state.toLong()); st.bindString(6, srcs.getOrElse(i) { "" }); st.bindString(7, extras.getOrElse(i) { "" })
                st.executeInsert()
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    fun chapters(book: String): List<SzChapter> =
        db.rawQuery("SELECT book, idx, title, state, src, LENGTH(body) FROM chapters WHERE book=? ORDER BY idx", arrayOf(book)).use { c ->
            buildList { while (c.moveToNext()) add(SzChapter(c.getString(0), c.getInt(1), c.getString(2) ?: "", c.getInt(3), c.getString(4) ?: "", c.getInt(5))) }
        }

    /** (标题, 正文, 状态) */
    fun chapter(book: String, idx: Int): Triple<String, String, Int>? =
        db.rawQuery("SELECT title, body, state FROM chapters WHERE book=? AND idx=?", arrayOf(book, idx.toString())).use {
            if (it.moveToFirst()) Triple(it.getString(0) ?: "", it.getString(1) ?: "", it.getInt(2)) else null
        }

    fun chapterExtra(book: String, idx: Int): String = db.rawQuery("SELECT extra FROM chapters WHERE book=? AND idx=?", arrayOf(book, idx.toString())).use {
        if (it.moveToFirst()) it.getString(0) ?: "" else ""
    }

    fun setChapter(book: String, idx: Int, body: String, state: Int) {
        db.execSQL("UPDATE chapters SET body=?, state=? WHERE book=? AND idx=?", arrayOf(body, state, book, idx))
    }

    fun pendingChapters(book: String): List<Triple<Int, String, String>> =
        db.rawQuery("SELECT idx, src, title FROM chapters WHERE book=? AND state=0 ORDER BY idx", arrayOf(book)).use { c ->
            buildList { while (c.moveToNext()) add(Triple(c.getInt(0), c.getString(1) ?: "", c.getString(2) ?: "")) }
        }

    fun chapterSrcs(book: String): Set<String> = db.rawQuery("SELECT src FROM chapters WHERE book=?", arrayOf(book)).use { c ->
        buildSet { while (c.moveToNext()) add(c.getString(0) ?: "") }
    }

    fun nextIdx(book: String): Int = db.rawQuery("SELECT COALESCE(MAX(idx),-1)+1 FROM chapters WHERE book=?", arrayOf(book)).use { it.moveToFirst(); it.getInt(0) }

    /** (成功, 付费跳过, 失败) */
    fun stateCounts(book: String): Triple<Int, Int, Int> =
        db.rawQuery("SELECT SUM(state=1), SUM(state=2), SUM(state=3) FROM chapters WHERE book=?", arrayOf(book)).use {
            it.moveToFirst(); Triple(it.getInt(0), it.getInt(1), it.getInt(2))
        }

    fun resetFailed(book: String) { db.execSQL("UPDATE chapters SET state=0 WHERE book=? AND state=3", arrayOf(book)) }

    // ---------------- 进度 / 统计 ----------------
    fun saveProgress(book: String, ch: Int, pct: Float, secs: Int, chars: Int) {
        db.execSQL("UPDATE books SET prog_ch=?, prog_pct=?, last_read=? WHERE id=?", arrayOf(ch, pct, System.currentTimeMillis(), book))
        val s = secs.coerceAtMost(600); val c = chars.coerceAtMost(50_000)   // 每次最多记 10 分钟，防挂机
        if (s > 0) db.execSQL("INSERT INTO daily(day,secs,chars) VALUES(?,?,?) ON CONFLICT(day) DO UPDATE SET secs=secs+excluded.secs, chars=chars+excluded.chars",
            arrayOf(day(System.currentTimeMillis()), s, c))
    }

    data class Stats(val today: Int, val streak: Int, val week: List<Pair<String, Int>>, val totalSecs: Long, val totalChars: Long, val speed: Int, val goal: Int)

    fun stats(): Stats {
        val rows = HashMap<String, Pair<Int, Int>>()
        db.rawQuery("SELECT day, secs, chars FROM daily ORDER BY day DESC LIMIT 400", null).use { while (it.moveToNext()) rows[it.getString(0)] = it.getInt(1) to it.getInt(2) }
        val now = System.currentTimeMillis(); val dayMs = 86_400_000L
        var t = now; var streak = 0
        if (day(now) !in rows) t -= dayMs                         // 今天还没读不算断
        while (day(t) in rows) { streak++; t -= dayMs }
        val week = (6 downTo 0).map { i -> val d = now - i * dayMs; SimpleDateFormat("MM-dd", Locale.CHINA).format(Date(d)) to (rows[day(d)]?.first ?: 0) }
        val (ts, tc) = db.rawQuery("SELECT COALESCE(SUM(secs),0), COALESCE(SUM(chars),0) FROM daily", null).use { it.moveToFirst(); it.getLong(0) to it.getLong(1) }
        return Stats(rows[day(now)]?.first ?: 0, streak, week, ts, tc, if (ts > 600) (tc * 60 / ts).toInt() else 0, kvGet("goal")?.toIntOrNull() ?: 30)
    }

    private fun day(t: Long) = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date(t))

    // ---------------- 书签 ----------------
    fun marks(book: String): List<SzMark> = db.rawQuery("SELECT id, book, ch, pct, text, created FROM marks WHERE book=? ORDER BY ch, pct", arrayOf(book)).use { c ->
        buildList { while (c.moveToNext()) add(SzMark(c.getLong(0), c.getString(1), c.getInt(2), c.getFloat(3), c.getString(4) ?: "", c.getLong(5))) }
    }
    fun addMark(book: String, ch: Int, pct: Float, text: String) {
        db.execSQL("INSERT INTO marks(book,ch,pct,text,created) VALUES(?,?,?,?,?)", arrayOf(book, ch, pct, text.take(80), System.currentTimeMillis()))
    }
    fun deleteMark(id: Long) { db.execSQL("DELETE FROM marks WHERE id=?", arrayOf(id)) }

    // ---------------- 任务 ----------------
    fun tasksRaw(): List<String> = db.rawQuery("SELECT data FROM tasks", null).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
    fun saveTask(id: String, data: String) { db.execSQL("INSERT OR REPLACE INTO tasks VALUES(?,?)", arrayOf(id, data)) }
    fun deleteTask(id: String) { db.execSQL("DELETE FROM tasks WHERE id=?", arrayOf(id)) }
}
