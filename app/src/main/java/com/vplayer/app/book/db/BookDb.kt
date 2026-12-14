package com.vplayer.app.book.db

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/**
 * v1.6 书架的数据库（单独的 books.db：和视频的 vplayer.db 分开，升级不需要迁移视频数据，删掉也不影响观看记录）
 */
@Entity(tableName = "book", indices = [Index("lastReadAt")])
data class BookEntity(
    @PrimaryKey val id: String,
    /** txt / epub / comic（本地漫画压缩包）/ online（书源） */
    val kind: String,
    val title: String,
    val author: String = "",
    val intro: String = "",
    /** 本地封面文件（EPUB 封面、漫画第一张、下载的书源封面或生成的文字封面） */
    val cover: String = "",
    val coverUrl: String = "",
    /** 漫画模式（本地漫画包、图片书源、自动识别为图片的章节） */
    val comic: Boolean = false,
    val sourceUrl: String = "",
    val sourceName: String = "",
    val bookUrl: String = "",
    val tocUrl: String = "",
    val chapterCount: Int = 0,
    val lastChapter: String = "",
    val durChapter: Int = 0,
    /** 章内位置：小说 = 字符偏移；漫画 = 第几张图 */
    val durPos: Int = 0,
    val durTitle: String = "",
    val progress: Float = 0f,
    val newChapters: Int = 0,
    val addedAt: Long = System.currentTimeMillis(),
    val lastReadAt: Long = 0,
    val updatedAt: Long = 0,
    val charset: String = "",
    val sizeBytes: Long = 0,
    /** 书源 JS 里 java.put 的变量（JSON） */
    val vars: String = "",
    val indexed: Boolean = false,
) {
    val isOnline get() = kind == KIND_ONLINE
    companion object {
        const val KIND_TXT = "txt"
        const val KIND_EPUB = "epub"
        const val KIND_COMIC = "comic"
        const val KIND_ONLINE = "online"
    }
}

@Entity(tableName = "book_chapter", primaryKeys = ["bookId", "idx"])
data class BookChapterEntity(
    val bookId: String,
    val idx: Int,
    val title: String,
    /** 书源章节地址 / EPUB 文件路径 / 漫画包里的文件夹 */
    val url: String = "",
    /** TXT：UTF-8 正文文件里的字节范围 */
    val start: Long = 0,
    val end: Long = 0,
    val isVolume: Boolean = false,
)

@Entity(tableName = "bookmark", indices = [Index("bookId")])
data class BookmarkEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val bookId: String,
    val chapter: Int,
    val pos: Int,
    val chapterTitle: String,
    val excerpt: String,
    val createdAt: Long = System.currentTimeMillis(),
)

@Entity(tableName = "book_source", indices = [Index("sort")])
data class BookSourceEntity(
    @PrimaryKey val url: String,
    val name: String,
    val groups: String = "",
    val enabled: Boolean = true,
    val type: Int = 0,
    /** 原始 JSON（不认识的字段也在这里，导出时原样还给用户） */
    val json: String,
    val sort: Int = 0,
    /** 来自哪个订阅（名字）；手动导入为空 */
    val sub: String = "",
    val userEdited: Boolean = false,
    val removedUpstream: Boolean = false,
    val respondTime: Long = 0,
    /** 源检测结果：ok / search / toc / content / timeout / info；空 = 没测过 */
    val checkStatus: String = "",
    val checkAt: Long = 0,
    val timeoutMs: Int = 15_000,
    val hasExplore: Boolean = false,
    val addedAt: Long = System.currentTimeMillis(),
)

@Entity(tableName = "book_sub")
data class BookSubEntity(
    @PrimaryKey val url: String,
    val name: String,
    val enabled: Boolean = true,
    /** novel / comic / mixed */
    val kind: String = "mixed",
    /** 后台 config.json 里的订阅（App 里只读） */
    val fromAdmin: Boolean = false,
    val lastUpdate: Long = 0,
    val count: Int = 0,
    val error: String = "",
    val etag: String = "",
    val lastModified: String = "",
    val sort: Int = 0,
)

@Entity(tableName = "book_download")
data class BookDownloadEntity(
    @PrimaryKey val bookId: String,
    val title: String,
    val start: Int,
    val end: Int,
    val done: Int = 0,
    val failed: Int = 0,
    val status: Int = STATUS_QUEUED,
    val error: String = "",
    val updatedAt: Long = System.currentTimeMillis(),
) {
    val total get() = end - start + 1
    companion object {
        const val STATUS_QUEUED = 0
        const val STATUS_RUNNING = 1
        const val STATUS_PAUSED = 2
        const val STATUS_DONE = 3
        const val STATUS_FAILED = 4
    }
}

/** 全文索引的一段：对应 UTF-8 正文文件里的一个字节范围（索引本身在每本书一张的 FTS4 表里） */
@Entity(tableName = "fts_chunk", indices = [Index("bookId")])
data class FtsChunkEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val bookId: String,
    val chapter: Int,
    /** 这一段在章内的字符偏移（打开阅读器用） */
    val charStart: Int,
    val byteStart: Long,
    val byteLen: Int,
)

@Dao
interface BookDao {
    @Query("SELECT * FROM book ORDER BY CASE WHEN lastReadAt > addedAt THEN lastReadAt ELSE addedAt END DESC")
    fun observeRecent(): Flow<List<BookEntity>>

    @Query("SELECT * FROM book")
    suspend fun all(): List<BookEntity>

    @Query("SELECT * FROM book WHERE id = :id")
    suspend fun get(id: String): BookEntity?

    @Query("SELECT * FROM book WHERE id = :id")
    fun observe(id: String): Flow<BookEntity?>

    @Query("SELECT * FROM book WHERE kind = 'online' AND bookUrl = :bookUrl LIMIT 1")
    suspend fun byBookUrl(bookUrl: String): BookEntity?

    @Query("SELECT * FROM book WHERE kind = 'online' AND title = :title AND author = :author LIMIT 1")
    suspend fun onlineByName(title: String, author: String): BookEntity?

    @Upsert suspend fun upsert(b: BookEntity)

    @Query("UPDATE book SET durChapter = :ch, durPos = :pos, durTitle = :title, progress = :progress, lastReadAt = :at, newChapters = 0 WHERE id = :id")
    suspend fun saveProgress(id: String, ch: Int, pos: Int, title: String, progress: Float, at: Long = System.currentTimeMillis())

    @Query("UPDATE book SET title = :title WHERE id = :id")
    suspend fun rename(id: String, title: String)

    @Query("DELETE FROM book WHERE id = :id")
    suspend fun delete(id: String)

    @Query("SELECT * FROM book_chapter WHERE bookId = :id ORDER BY idx")
    suspend fun chapters(id: String): List<BookChapterEntity>

    @Query("SELECT * FROM book_chapter WHERE bookId = :id ORDER BY idx")
    fun observeChapters(id: String): Flow<List<BookChapterEntity>>

    @Query("SELECT * FROM book_chapter WHERE bookId = :id AND idx = :idx")
    suspend fun chapter(id: String, idx: Int): BookChapterEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertChapters(list: List<BookChapterEntity>)

    @Query("DELETE FROM book_chapter WHERE bookId = :id")
    suspend fun deleteChapters(id: String)

    @Transaction
    suspend fun replaceChapters(id: String, list: List<BookChapterEntity>) { deleteChapters(id); list.chunked(500).forEach { insertChapters(it) } }

    // 书签
    @Query("SELECT * FROM bookmark WHERE bookId = :id ORDER BY chapter, pos")
    fun observeBookmarks(id: String): Flow<List<BookmarkEntity>>
    @Insert suspend fun addBookmark(b: BookmarkEntity): Long
    @Query("DELETE FROM bookmark WHERE id = :id") suspend fun deleteBookmark(id: Long)
    @Query("DELETE FROM bookmark WHERE bookId = :bookId") suspend fun deleteBookmarks(bookId: String)

    // 全文索引
    @Insert suspend fun insertChunk(c: FtsChunkEntity): Long
    @Query("SELECT * FROM fts_chunk WHERE id IN (:ids)") suspend fun chunks(ids: List<Long>): List<FtsChunkEntity>
    @Query("DELETE FROM fts_chunk WHERE bookId = :bookId") suspend fun deleteChunks(bookId: String)
    @Query("UPDATE book SET indexed = :v WHERE id = :id") suspend fun setIndexed(id: String, v: Boolean)
}

@Dao
interface BookSourceDao {
    @Query("SELECT * FROM book_source ORDER BY sort, name")
    fun observe(): Flow<List<BookSourceEntity>>
    @Query("SELECT * FROM book_source ORDER BY sort, name") suspend fun all(): List<BookSourceEntity>
    @Query("SELECT * FROM book_source WHERE enabled = 1 ORDER BY sort, name") suspend fun enabled(): List<BookSourceEntity>
    @Query("SELECT * FROM book_source WHERE url = :url") suspend fun get(url: String): BookSourceEntity?
    @Upsert suspend fun upsert(e: BookSourceEntity)
    @Upsert suspend fun upsertAll(e: List<BookSourceEntity>)
    @Query("DELETE FROM book_source WHERE url IN (:urls)") suspend fun delete(urls: List<String>)
    @Query("UPDATE book_source SET enabled = :on WHERE url IN (:urls)") suspend fun setEnabled(urls: List<String>, on: Boolean)
    @Query("UPDATE book_source SET respondTime = :ms, checkStatus = :status, checkAt = :at WHERE url = :url")
    suspend fun setCheck(url: String, ms: Long, status: String, at: Long = System.currentTimeMillis())
    @Query("SELECT COALESCE(MAX(sort), 0) FROM book_source") suspend fun maxSort(): Int
    @Query("SELECT * FROM book_source WHERE sub = :sub") suspend fun bySub(sub: String): List<BookSourceEntity>

    @Query("SELECT * FROM book_sub ORDER BY fromAdmin DESC, sort, name") fun observeSubs(): Flow<List<BookSubEntity>>
    @Query("SELECT * FROM book_sub ORDER BY fromAdmin DESC, sort, name") suspend fun subs(): List<BookSubEntity>
    @Upsert suspend fun upsertSub(s: BookSubEntity)
    @Query("DELETE FROM book_sub WHERE url = :url") suspend fun deleteSub(url: String)
}

@Dao
interface BookDownloadDao {
    @Query("SELECT * FROM book_download ORDER BY updatedAt DESC") fun observe(): Flow<List<BookDownloadEntity>>
    @Query("SELECT * FROM book_download WHERE bookId = :id") suspend fun get(id: String): BookDownloadEntity?
    @Query("SELECT * FROM book_download WHERE status IN (0, 1)") suspend fun pending(): List<BookDownloadEntity>
    @Upsert suspend fun upsert(e: BookDownloadEntity)
    @Query("UPDATE book_download SET done = :done, failed = :failed, updatedAt = :at WHERE bookId = :id")
    suspend fun progress(id: String, done: Int, failed: Int, at: Long = System.currentTimeMillis())
    @Query("UPDATE book_download SET status = :status, error = :error, updatedAt = :at WHERE bookId = :id")
    suspend fun status(id: String, status: Int, error: String = "", at: Long = System.currentTimeMillis())
    @Query("DELETE FROM book_download WHERE bookId = :id") suspend fun delete(id: String)
}

@Database(
    entities = [BookEntity::class, BookChapterEntity::class, BookmarkEntity::class, BookSourceEntity::class,
        BookSubEntity::class, BookDownloadEntity::class, FtsChunkEntity::class],
    version = 1,
    exportSchema = false,
)
abstract class BookDatabase : RoomDatabase() {
    abstract fun books(): BookDao
    abstract fun sources(): BookSourceDao
    abstract fun downloads(): BookDownloadDao

    companion object {
        fun create(context: Context, name: String? = "books.db"): BookDatabase {
            val b = if (name == null) Room.inMemoryDatabaseBuilder(context, BookDatabase::class.java)
            else Room.databaseBuilder(context, BookDatabase::class.java, name).setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
            return b.build()
        }
    }
}
