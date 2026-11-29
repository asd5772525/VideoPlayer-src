package com.vplayer.app

import com.vplayer.app.data.cms.SnapshotStore
import com.vplayer.app.data.cms.SourceItem
import com.vplayer.app.data.cms.SourcePick
import com.vplayer.app.data.cms.Swr
import com.vplayer.app.data.model.Category
import com.vplayer.app.data.model.Episode
import com.vplayer.app.data.model.PlayLine
import com.vplayer.app.data.model.Source
import com.vplayer.app.data.model.Vod
import com.vplayer.app.download.AdaptiveThreads
import com.vplayer.app.download.DownloadPick
import com.vplayer.app.download.Mp4Merger
import com.vplayer.app.download.SegmentMirror
import com.vplayer.app.player.LineMemory
import com.vplayer.app.player.MapStore
import com.vplayer.app.player.NextPreload
import com.vplayer.app.player.StartPick
import com.vplayer.app.ui.components.PosterSize
import com.vplayer.app.util.EpName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** v1.4：点封面直接播放的起播选择、最快源、秒开首页快照、下载线程自适应、分片换线路 */
class V14Test {

    private fun line(name: String, n: Int) = PlayLine(name, (1..n).map { Episode("第${it}集", "https://x.example/$name/$it.m3u8") })
    private val lines = listOf(line("A", 10), line("B", 10), line("C", 3))

    // ---------------- 起播选择 ----------------
    @Test fun startPick_noHistory_usesRememberedThenFastestThenFirst() {
        assertEquals(StartPick.Target(1, 0, 0), StartPick.choose(lines, null, null, rememberedLineName = "B"))
        assertEquals(StartPick.Target(2, 0, 0), StartPick.choose(lines, null, null, latencies = mapOf(0 to 900L, 1 to -1L, 2 to 120L)))
        assertEquals(StartPick.Target(0, 0, 0), StartPick.choose(lines, null, null))
        // 记住的线路名已经不存在 → 现测最快
        assertEquals(StartPick.Target(2, 0, 0), StartPick.choose(lines, null, null, rememberedLineName = "Z", latencies = mapOf(2 to 50L)))
        // 全部超时 → 第一条
        assertEquals(StartPick.Target(0, 0, 0), StartPick.choose(lines, null, null, latencies = mapOf(0 to -1L, 1 to -1L)))
    }

    @Test fun startPick_history_resumesLineEpisodeAndPosition() {
        assertEquals(StartPick.Target(1, 4, 600_000), StartPick.choose(lines, 1, 4, 600_000, 2_400_000, rememberedLineName = "A"))
        // 快看完了（距离结尾 < 10 秒）→ 从头
        assertEquals(StartPick.Target(1, 4, 0), StartPick.choose(lines, 1, 4, 2_395_000, 2_400_000))
        // 记录里的线路没有这一集（C 只有 3 集）→ 换记住的 / 有这一集的线路
        assertEquals(StartPick.Target(0, 7, 90_000), StartPick.choose(lines, 2, 7, 90_000, 2_400_000, rememberedLineName = "A"))
        assertEquals(StartPick.Target(0, 7, 90_000), StartPick.choose(lines, 2, 7, 90_000, 2_400_000))
        // 记录的线路下标越界（换源后线路变少）
        assertEquals(StartPick.Target(0, 2, 0), StartPick.choose(lines, 9, 2, 1000, 0))
        assertEquals(StartPick.Target(0, 0, 0), StartPick.choose(emptyList(), 1, 1))
    }

    @Test fun nextPreload_onlyNearEndForExo() {
        assertFalse(NextPreload.shouldStart(10 * 60_000, 40 * 60_000, exo = true))
        assertTrue(NextPreload.shouldStart(38 * 60_000 + 1, 40 * 60_000, exo = true))
        assertFalse(NextPreload.shouldStart(0, 0, exo = true))
        assertTrue(NextPreload.shouldStart(0, 40 * 60_000, exo = false))
        assertEquals(30_000_000L, NextPreload.PRELOAD_US)
    }

    @Test fun lineMemory_remembersFastestAndEvictsOldest() {
        var t = 1000L
        val mem = LineMemory(MapStore(), cap = 3) { t++ }
        assertNull(mem.fastestLine("s|1"))
        mem.rememberResults("s|1", lines, mapOf(0 to 800L, 1 to 300L, 2 to -1L))
        assertEquals("B", mem.fastestLine("s|1"))
        mem.rememberResults("s|2", lines, mapOf(0 to -1L, 1 to -1L)) // 全失败：不记
        assertNull(mem.fastestLine("s|2"))
        mem.remember("s|3", "A", 10); mem.remember("s|4", "C", 10); mem.remember("s|5", "A", 10)
        assertNull("超过上限删最旧的", mem.fastestLine("s|1"))
        assertEquals("A", mem.fastestLine("s|5"))
        mem.remember("s|6", "", 5)
        assertNull(mem.fastestLine("s|6"))
        // 线路名里有 | 也能读回来
        mem.remember("s|7", "线路|1", 5)
        assertEquals("线路|1", mem.fastestLine("s|7"))
    }

    // ---------------- 默认用最快的源 ----------------
    private fun src(id: String, def: Boolean = false) = Source(id, id, "https://$id.example/api", "json", true, isDefault = def)
    private fun item(id: String, ms: Long, checked: Boolean = true, def: Boolean = false) = SourceItem(src(id, def), ms, 0, if (checked) 1L else 0L)

    @Test fun sourcePick_pinnedThenStickyThenFastest() {
        val items = listOf(item("a", 900, def = true), item("b", 200), item("c", -1), item("d", 0, checked = false))
        assertEquals("c", SourcePick.choose(items, "c", null)?.id) // 用户固定的源，哪怕测速失败也用
        assertEquals("b", SourcePick.choose(items, "", null)?.id)  // 没固定：最快能用的
        assertEquals("a", SourcePick.choose(items, "", "a")?.id)   // 本次运行已选定：不来回跳
        assertEquals("b", SourcePick.choose(items, "", "c")?.id)   // 已选定的后来失败了：重选
        assertEquals("b", SourcePick.choose(items, "gone", null)?.id) // 固定的源被删了
        assertTrue(SourcePick.isPinned("a", items)); assertFalse(SourcePick.isPinned("", items)); assertFalse(SourcePick.isPinned("gone", items))
    }

    @Test fun sourcePick_noSpeedData_fallsBackToDefaultThenFirst() {
        assertEquals("y", SourcePick.choose(listOf(item("x", 0, false), item("y", 0, false, def = true)), "", null)?.id)
        assertEquals("x", SourcePick.choose(listOf(item("x", 0, false), item("y", 0, false)), "", null)?.id)
        assertEquals("y", SourcePick.choose(listOf(item("x", -1), item("y", 0, false)), "", null)?.id)
        assertEquals("x", SourcePick.choose(listOf(item("x", -1)), "", null)?.id) // 全挂了也给一个
        assertNull(SourcePick.choose(emptyList(), "", null))
    }

    // ---------------- 秒开首页：快照 + SWR ----------------
    @Test fun swr_decide() {
        assertEquals(Swr.Action.FETCH, Swr.decide(null, 1000, 300))
        assertEquals(Swr.Action.SHOW_ONLY, Swr.decide(900, 1000, 300))
        assertEquals(Swr.Action.SHOW_AND_REFRESH, Swr.decide(600, 1000, 300))
        assertEquals(Swr.Action.SHOW_AND_REFRESH, Swr.decide(2000, 1000, 300)) // 时钟回拨也刷新
    }

    @Test fun snapshotStore_roundTripLastAndCap() {
        val dir = Files.createTempDirectory("snap").toFile()
        try {
            var now = 5000L
            val store = SnapshotStore(dir, maxItems = 5) { now }
            assertNull(store.readLast())
            val vods = (1..8).map { Vod("$it", "影片$it", pic = "https://img.example/$it.jpg", playFrom = "m3u8", playUrl = "第1集\$https://v.example/$it.m3u8") }
            assertNull("空列表不写", store.write("b:a", "源A", "", emptyList()))
            store.write("b:a", "源A", "", vods, listOf(Category("1", "电影")))
            now = 6000
            store.write("b:a", "源A", "2", vods.take(2))
            val home = store.readLast()!!
            assertEquals("b:a", home.sourceId); assertEquals("源A", home.sourceName); assertEquals(5000L, home.savedAt)
            assertEquals(5, home.list.size)
            assertEquals("影片1", home.list[0].name)
            assertEquals(1, home.list[0].lines.size) // 播放数据也在（点封面能直接起播）
            assertEquals(listOf(Category("1", "电影")), home.categories)
            assertEquals(2, store.read("b:a", "2")!!.list.size)
            assertNull(store.read("b:other"))
            // 文件坏了 → 当没有
            dir.listFiles()!!.filter { it.name.endsWith(".json") }.forEach { it.writeText("{broken") }
            assertNull(store.read("b:a"))
            assertNull(store.readLast())
            // 源 id 里有奇怪字符也不会写到目录外面
            store.write("../../x", "x", "/y", vods)
            assertTrue(dir.listFiles()!!.all { it.parentFile == dir })
            assertEquals(5, store.read("../../x", "/y")!!.list.size)
            store.clear(); assertNull(store.readLast())
        } finally { dir.deleteRecursively() }
    }

    // ---------------- 下载线程自适应 ----------------
    private fun window(a: AdaptiveThreads, okBytes: Long, oks: Int = 10, errors: Int = 0, code: Int = 0): Int {
        repeat(oks) { a.onSuccess(okBytes / oks.coerceAtLeast(1)) }
        repeat(errors) { a.onError(code) }
        return a.evaluate(3000)
    }

    @Test fun adaptive_growsWhileFaster_revertsWhenNot() {
        val a = AdaptiveThreads(8, 4, 16)
        assertEquals(8, a.limit)
        assertEquals(10, window(a, 3_000_000))       // 第一个窗口：试着加
        assertEquals(12, window(a, 4_000_000))       // 变快了：继续加
        assertEquals(10, window(a, 4_050_000))       // 没明显变快：退回去
        repeat(4) { assertEquals(10, window(a, 4_000_000)) } // 保持几个窗口
        assertEquals(12, window(a, 4_000_000))       // 保持期过了再试
        repeat(5) { window(a, 100_000_000L * (it + 2)) }
        assertEquals("不超过上限", 16, a.limit)
    }

    @Test fun adaptive_throttleHalves_errorsDecrease_bounds() {
        val a = AdaptiveThreads(16, 4, 16)
        assertEquals(8, window(a, 1_000_000, oks = 5, errors = 1, code = 429))
        assertEquals(4, window(a, 1_000_000, oks = 5, errors = 1, code = 503))
        assertEquals("不低于下限", 4, window(a, 1_000_000, oks = 5, errors = 2, code = 429))
        val b = AdaptiveThreads(10, 4, 16)
        assertEquals(8, window(b, 1_000_000, oks = 6, errors = 4, code = 0)) // 失败率 40%
        assertEquals("有失败后先保持", 8, window(b, 1_000_000))
        assertEquals(8, window(b, 0, oks = 0))       // 空窗口（全在等）：不动
        val f = AdaptiveThreads.fromSetting(6, auto = false)
        assertTrue(f.fixed); assertEquals(6, f.limit)
        assertEquals(6, window(f, 9_000_000, errors = 5, code = 429))
        val auto = AdaptiveThreads.fromSetting(3, auto = true)
        assertFalse(auto.fixed); assertEquals(8, auto.limit); assertEquals(4, auto.min); assertEquals(16, auto.max)
        assertEquals(8, AdaptiveThreads.fromSetting(0, auto = false).limit) // 0 = 自动
    }

    // ---------------- 分片换线路 ----------------
    @Test fun segmentMirror_compatibility() {
        val p = "#EXTM3U\n#EXTINF:4.000,\na.ts\n#EXTINF:4.004,\nb.ts\n#EXT-X-DISCONTINUITY\n#EXTINF:2.5,title\nc.ts\n#EXT-X-ENDLIST\n"
        val d = SegmentMirror.durations(p)
        assertEquals(listOf(4.0, 4.004, 2.5), d)
        assertTrue(SegmentMirror.compatible(d, listOf(4.04, 3.95, 2.6)))
        assertFalse(SegmentMirror.compatible(d, listOf(4.0, 4.0)))
        assertFalse(SegmentMirror.compatible(d, listOf(4.0, 4.0, 3.0)))
        assertFalse(SegmentMirror.compatible(emptyList(), emptyList()))
        assertEquals(10_504L, Mp4Merger.playlistDurationMs(p))
        assertTrue(Mp4Merger.durationOk(10_504, 10_300)); assertFalse(Mp4Merger.durationOk(600_000, 500_000)); assertTrue(Mp4Merger.durationOk(0, 1))
    }

    @Test fun downloadPick_seasonAndUnwatched() {
        assertEquals(listOf(0, 2, 3), DownloadPick.season(4, setOf(1)))
        assertEquals(listOf(3), DownloadPick.unwatched(4, setOf(0, 2), setOf(1)))
        assertEquals(emptyList<Int>(), DownloadPick.season(0, emptySet()))
    }

    @Test fun smallHelpers() {
        assertEquals(320, PosterSize.bucket(300)); assertEquals(64, PosterSize.bucket(1)); assertEquals(1088, PosterSize.bucket(5000))
        assertEquals("03", EpName.short("第 03 集", 2)); assertEquals("特别篇", EpName.short("特别篇", 0)); assertEquals("HD国语中字", EpName.short("HD国语中字版本", 0).take(6))
    }

    @Test fun detailScreenIsGone() {
        // v1.4 删掉了详情页：源码里不应再有 detail 包和 detail 路由
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "src/main").isDirectory || File(it, "app/src/main").isDirectory }
        val main = if (File(root, "src/main").isDirectory) File(root, "src/main") else File(root, "app/src/main")
        assertFalse(File(main, "java/com/vplayer/app/ui/detail").exists())
        val nav = File(main, "java/com/vplayer/app/ui/nav/AppNav.kt").readText()
        assertFalse(nav.contains("detail/{"))
        assertTrue(nav.contains("launcher.open"))
    }
}
