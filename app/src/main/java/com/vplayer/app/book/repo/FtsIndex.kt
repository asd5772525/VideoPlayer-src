package com.vplayer.app.book.repo

import androidx.room.withTransaction
import com.vplayer.app.book.db.BookDatabase
import com.vplayer.app.book.db.FtsChunkEntity
import java.io.File

data class FtsHit(val bookId: String, val chapter: Int, val pos: Int, val snippet: String, val matchStart: Int, val matchLen: Int)

/**
 * v1.6 全文索引（SQLite FTS4，每本书一张表，删书时整张表删掉）。
 * FTS4 自带的分词不会切中文，所以写进索引前把中文逐字用空格隔开（英文 / 数字按词、转小写），
 * 查询时用同样的方式变成「短语查询」——相邻字必须连在一起，相当于子串搜索。
 * 索引表是 contentless（content=""），不再存一份正文；摘要从书的正文文件按字节范围读出来。
 */
class FtsIndex(private val db: BookDatabase) {
    private fun table(bookId: String) = "fts_" + bookId.replace(Regex("[^A-Za-z0-9]"), "_")

    companion object {
        fun tokens(s: String): String {
            val sb = StringBuilder(s.length * 2)
            var inWord = false
            for (ch in s) {
                val c = ch.lowercaseChar()
                when {
                    c.code < 128 && c.isLetterOrDigit() -> { sb.append(c); inWord = true }
                    c.code >= 128 && (Character.isLetterOrDigit(c) || Character.isIdeographic(c.code)) -> {
                        if (inWord || (sb.isNotEmpty() && sb.last() != ' ')) sb.append(' ')
                        sb.append(c).append(' '); inWord = false
                    }
                    else -> { if (sb.isNotEmpty() && sb.last() != ' ') sb.append(' '); inWord = false }
                }
            }
            return sb.toString().trim()
        }

        fun phrase(query: String): String? {
            val t = tokens(query)
            if (t.isEmpty()) return null
            return "\"" + t.replace("\"", "") + "\""
        }
    }

    /** 把一本书的正文写进索引：按章、每段约 [chunkChars] 字（在行边界切），记下字节范围和章内字符偏移 */
    suspend fun index(bookId: String, content: File, chapters: List<Triple<Int, Long, Long>>, chunkChars: Int = 600) {
        val sdb = db.openHelper.writableDatabase
        val t = table(bookId)
        sdb.execSQL("DROP TABLE IF EXISTS $t")
        sdb.execSQL("CREATE VIRTUAL TABLE $t USING fts4(content=\"\", body)")
        db.books().deleteChunks(bookId)
        java.io.RandomAccessFile(content, "r").use { raf ->
            var batch = 0
            sdb.beginTransaction()
            try {
                for ((idx, start, end) in chapters) {
                    if (end <= start) continue
                    raf.seek(start)
                    var pos = start
                    var charPos = 0
                    val sb = StringBuilder()
                    var chunkByte = start
                    var chunkChar = 0
                    val reader = java.io.BufferedReader(java.io.InputStreamReader(object : java.io.InputStream() {
                        override fun read(): Int = if (pos >= end) -1 else { pos++; raf.read() }
                        override fun read(b: ByteArray, off: Int, len: Int): Int {
                            if (pos >= end) return -1
                            val n = raf.read(b, off, minOf(len.toLong(), end - pos).toInt())
                            if (n > 0) pos += n
                            return n
                        }
                    }, Charsets.UTF_8), 32 * 1024)
                    var byteAcc = start
                    fun flush() {
                        if (sb.isEmpty()) return
                        val len = (byteAcc - chunkByte).toInt()
                        val id = db.openHelper.writableDatabase.let {
                            val cv = android.content.ContentValues().apply {
                                put("bookId", bookId); put("chapter", idx); put("charStart", chunkChar); put("byteStart", chunkByte); put("byteLen", len)
                            }
                            it.insert("fts_chunk", android.database.sqlite.SQLiteDatabase.CONFLICT_NONE, cv)
                        }
                        sdb.execSQL("INSERT INTO $t(docid, body) VALUES(?, ?)", arrayOf<Any>(id, tokens(sb.toString())))
                        sb.setLength(0)
                        chunkByte = byteAcc
                        chunkChar = charPos
                        if (++batch % 500 == 0) { sdb.setTransactionSuccessful(); sdb.endTransaction(); sdb.beginTransaction() }
                    }
                    while (true) {
                        val line = reader.readLine() ?: break
                        sb.append(line).append('\n')
                        charPos += line.length + 1
                        byteAcc += line.toByteArray(Charsets.UTF_8).size + 1
                        if (sb.length >= chunkChars) flush()
                    }
                    flush()
                }
                sdb.setTransactionSuccessful()
            } finally {
                sdb.endTransaction()
            }
        }
        db.books().setIndexed(bookId, true)
    }

    fun drop(bookId: String) {
        runCatching { db.openHelper.writableDatabase.execSQL("DROP TABLE IF EXISTS ${table(bookId)}") }
    }

    /** 在这些书里搜，按书 / 章顺序返回，最多 [limit] 条；摘要前后各约 [around] 字 */
    suspend fun search(books: List<Pair<String, File>>, query: String, limit: Int = 200, around: Int = 18): List<FtsHit> {
        val ph = phrase(query) ?: return emptyList()
        val sdb = db.openHelper.readableDatabase
        val out = ArrayList<FtsHit>()
        val q = query.trim()
        for ((bookId, file) in books) {
            if (out.size >= limit) break
            val ids = ArrayList<Long>()
            runCatching {
                sdb.query("SELECT docid FROM ${table(bookId)} WHERE body MATCH ? LIMIT ${limit - out.size}", arrayOf<Any>(ph)).use { c ->
                    while (c.moveToNext()) ids += c.getLong(0)
                }
            }
            if (ids.isEmpty()) continue
            val chunks = ids.chunked(500).flatMap { db.books().chunks(it) }.sortedWith(compareBy({ it.chapter }, { it.charStart }))
            for (ch in chunks) {
                val text = runCatching { com.vplayer.app.book.local.TxtImporter.readRange(file, ch.byteStart, ch.byteStart + ch.byteLen) }.getOrNull() ?: continue
                val i = indexOfLoose(text, q)
                if (i < 0) continue
                val s = maxOf(0, i - around)
                val e = minOf(text.length, i + q.length + around)
                val snip = text.substring(s, e).replace('\n', ' ')
                out += FtsHit(bookId, ch.chapter, ch.charStart + i, (if (s > 0) "…" else "") + snip + (if (e < text.length) "…" else ""), i - s + (if (s > 0) 1 else 0), q.length)
            }
        }
        return out
    }

    /** 忽略大小写的子串位置（索引是逐字的，所以跨行的匹配也算：先原样找，找不到去掉换行再找） */
    private fun indexOfLoose(text: String, q: String): Int {
        val i = text.indexOf(q, ignoreCase = true)
        if (i >= 0) return i
        val flat = text.replace('\n', ' ')
        return flat.indexOf(q, ignoreCase = true)
    }

    @Suppress("unused")
    private suspend fun <T> tx(f: suspend () -> T): T = db.withTransaction { f() }
    @Suppress("unused")
    private fun unused(c: FtsChunkEntity) = c
}
