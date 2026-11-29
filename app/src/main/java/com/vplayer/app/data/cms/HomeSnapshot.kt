package com.vplayer.app.data.cms

import com.vplayer.app.data.model.Category
import com.vplayer.app.data.model.Vod
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * v1.4 秒开首页：把上一次首页 / 分类第一页的数据存成一个小文件，下次打开先画它，再后台刷新
 * （stale-while-revalidate）。和 Room 里的接口缓存不同：这里不需要先读设置、源列表和数据库，
 * App 一启动就能画出来。
 */
@Serializable
data class PageSnapshot(
    val sourceId: String,
    val sourceName: String = "",
    val typeId: String = "",          // "" = 推荐 / 最新
    val savedAt: Long,
    val list: List<Vod> = emptyList(),
    val categories: List<Category> = emptyList(),
)

/** SWR 判定（纯逻辑） */
object Swr {
    enum class Action { FETCH, SHOW_AND_REFRESH, SHOW_ONLY }

    /** 没有缓存 → 只能等网络；缓存过期 → 先显示再刷新；缓存新鲜 → 直接显示 */
    fun decide(savedAt: Long?, now: Long, freshMs: Long): Action = when {
        savedAt == null -> Action.FETCH
        now - savedAt >= freshMs || savedAt > now -> Action.SHOW_AND_REFRESH
        else -> Action.SHOW_ONLY
    }
}

class SnapshotStore(private val dir: File, private val maxItems: Int = 60, private val now: () -> Long = System::currentTimeMillis) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

    private fun file(sourceId: String, typeId: String) =
        File(dir, "snap_" + (sourceId + "_" + typeId).replace(Regex("[^A-Za-z0-9_.-]"), "_") + ".json")
    private val lastFile get() = File(dir, "snap_last.txt")

    fun read(sourceId: String, typeId: String = ""): PageSnapshot? = runCatching {
        val f = file(sourceId, typeId)
        if (!f.exists()) null else json.decodeFromString(PageSnapshot.serializer(), f.readText())
    }.getOrNull()

    /** 上一次显示过的首页（还不知道当前源时用它） */
    fun readLast(): PageSnapshot? = runCatching {
        val id = lastFile.takeIf { it.exists() }?.readText()?.trim().orEmpty()
        if (id.isEmpty()) null else read(id, "")
    }.getOrNull()

    fun write(sourceId: String, sourceName: String, typeId: String, list: List<Vod>, categories: List<Category> = emptyList()): PageSnapshot? {
        if (list.isEmpty()) return null
        val snap = PageSnapshot(sourceId, sourceName, typeId, now(), list.take(maxItems), categories)
        return runCatching {
            dir.mkdirs()
            val f = file(sourceId, typeId)
            val tmp = File(f.path + ".tmp")
            tmp.writeText(json.encodeToString(PageSnapshot.serializer(), snap))
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
            if (typeId.isEmpty()) lastFile.writeText(sourceId)
            snap
        }.getOrNull()
    }

    fun clear() { dir.listFiles()?.filter { it.name.startsWith("snap_") }?.forEach { it.delete() } }
}
