package com.vplayer.app.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.vplayer.app.AppContainer
import com.vplayer.app.data.model.Source
import com.vplayer.app.data.model.Vod
import com.vplayer.app.data.model.vodKey
import com.vplayer.app.data.net.Warmup
import com.vplayer.app.player.engine.PlaybackProfiles
import com.vplayer.app.ui.player.PlayerActivity
import com.vplayer.app.util.AppLog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * v1.4 点封面直接播放（没有详情页了）。按下封面的那一刻：
 * 1. 打开播放页（播放页先显示封面 / 骨架）
 * 2. 同时在后台：用列表里带的播放数据（列表接口是 ac=detail，自带播放地址）马上算起播集并开始解析地址，
 *    完整详情并行加载；列表里没有播放数据时才等详情
 * 3. 提前创建好全局 ExoPlayer（播放页拿来就用）
 * 播放页的 [PlayerViewModel] 拿到的是同一个 [Prepared]（30 秒内有效），不会重复请求。
 */
class PlayLauncher(private val c: AppContainer, context: Context) {

    val lineMemory = LineMemory(PrefsStore(context, "line_memory"))

    /** 起播准备结果：影片（可能是列表里带的简版）、起播目标、已解析好的地址（本地文件 / 解析失败时为 null） */
    data class Prepared(val source: Source, val vod: Vod, val target: StartPick.Target, val resolved: Deferred<Resolved?>?, val local: String?)

    private class Entry(val time: Long, val job: Deferred<Prepared?>)
    private val pending = ConcurrentHashMap<String, Entry>()
    /** 同一部片的线路测速（下标 → ms），播放页面板复用 */
    private val latencyJobs = ConcurrentHashMap<String, Pair<Long, Deferred<Map<Int, Long>>>>()
    private val main = Handler(Looper.getMainLooper())

    /** 点封面：开始准备并打开播放页 */
    fun open(ctx: Context, source: Source, vod: Vod) {
        prepare(source.id, vod.id, vod)
        main.post { runCatching { c.player.obtain() } } // 提前创建播放器
        PlayerActivity.start(ctx, source.id, vod.id, -1, -1, title = vod.name, pic = vod.pic)
    }

    fun open(ctx: Context, sourceId: String, vodId: String, name: String, pic: String) {
        prepare(sourceId, vodId, null)
        main.post { runCatching { c.player.obtain() } }
        PlayerActivity.start(ctx, sourceId, vodId, -1, -1, title = name, pic = pic)
    }

    /** 30 秒内重复调用返回同一个任务 */
    fun prepare(sourceId: String, vodId: String, hint: Vod?): Deferred<Prepared?> {
        val key = vodKey(sourceId, vodId)
        val now = System.currentTimeMillis()
        pending[key]?.let { if (now - it.time < 30_000 && !(it.job.isCompleted && it.job.getCompletedOrNull() == null)) return it.job }
        val job = c.appScope.async(start = CoroutineStart.DEFAULT) { runCatching { doPrepare(sourceId, vodId, hint) }.onFailure {
            AppLog.w("launch", "起播准备失败 $key：${it.message}")
        }.getOrNull() }
        pending[key] = Entry(now, job)
        return job
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun <T> Deferred<T>.getCompletedOrNull(): T? = runCatching { getCompleted() }.getOrNull()

    private suspend fun doPrepare(sourceId: String, vodId: String, hint: Vod?): Prepared? {
        val src = c.sources.byId(sourceId) ?: return null
        val key = vodKey(sourceId, vodId)
        // 有播放数据的简版（列表 / 内存详情）立即可用；否则等详情（内存 → Room 缓存 → 网络）
        val quick = hint?.takeIf { it.hasPlayData } ?: c.cms.cachedDetail(src, vodId)
        val vod = quick ?: c.cms.detailFlow(src, vodId).catch { }.firstOrNull() ?: return null
        if (quick != null) c.cms.prefetch(src, vodId) // 完整详情并行
        if (PlaybackProfiles.of(c.settings.current()).dnsPrefetch) c.appScope.launch {
            runCatching { Warmup.warm(ParseOrder.forSource(c.sources.parses.value.map { it.parse }, src, null).take(2).map { it.url }) }
        }
        val target = target(key, vod)
        val ep = vod.lines.getOrNull(target.line)?.episodes?.getOrNull(target.ep)
        val local = c.downloads.completedFile(key, target.ep)
        val resolved = when {
            local != null -> CompletableDeferred(Resolved(local))
            ep == null -> null
            else -> c.appScope.async { runCatching { c.resolver.resolveFull(ep.url, src, vod.lines[target.line].name) }.getOrNull() }
        }
        return Prepared(src, vod, target, resolved, local)
    }

    /** 起播目标：观看记录 → 记住的最快线路 → 现测最快（最多等 1.5 秒）→ 第一条 */
    suspend fun target(key: String, vod: Vod): StartPick.Target {
        val dao = c.db.playbackDao()
        val h = dao.history(key)
        val p = h?.let { dao.progress(key, it.epIndex) }
        val remembered = lineMemory.fastestLine(key)
        var latencies = emptyMap<Int, Long>()
        val needRace = h == null && vod.lines.size > 1 && (remembered == null || vod.lines.none { it.name == remembered }) &&
            c.settings.current().autoSpeedTest
        if (needRace) latencies = raceFirst(key, vod)
        return StartPick.choose(vod.lines, h?.lineIndex, h?.epIndex, p?.position ?: h?.position ?: 0, p?.duration ?: h?.duration ?: 0,
            remembered, latencies)
    }

    /** 并发测所有线路第 1 集，返回最先成功的那一条（最多等 1.5 秒）；完整结果留给播放页 */
    private suspend fun raceFirst(key: String, vod: Vod): Map<Int, Long> {
        val first = Channel<Pair<Int, Long>>(Channel.UNLIMITED)
        val all = c.appScope.async {
            val jobs = vod.lines.mapIndexed { i, l ->
                async {
                    val ms = l.episodes.firstOrNull()?.url?.let { SpeedTester.ttfb(it, 4000) } ?: -1L
                    if (ms >= 0) first.trySend(i to ms)
                    i to ms
                }
            }
            jobs.map { it.await() }.toMap().also { first.close(); lineMemory.rememberResults(key, vod.lines, it) }
        }
        latencyJobs[key] = System.currentTimeMillis() to all
        val win = withTimeoutOrNull(1500) { first.receiveCatching().getOrNull() } ?: return emptyMap()
        return mapOf(win)
    }

    /** 播放页面板的线路测速：刚测过（60 秒内）就复用 */
    fun latencies(key: String, vod: Vod, ep: Int, force: Boolean = false): Deferred<Map<Int, Long>> {
        val now = System.currentTimeMillis()
        if (!force) latencyJobs[key]?.let { (t, d) -> if (now - t < 60_000) return d }
        val d = c.appScope.async {
            vod.lines.mapIndexed { i, l ->
                async { i to ((l.episodes.getOrNull(ep) ?: l.episodes.firstOrNull())?.url?.let { SpeedTester.ttfb(it) } ?: -1L) }
            }.map { it.await() }.toMap().also { lineMemory.rememberResults(key, vod.lines, it) }
        }
        latencyJobs[key] = now to d
        return d
    }

    fun forget(key: String) { pending.remove(key) }
}
