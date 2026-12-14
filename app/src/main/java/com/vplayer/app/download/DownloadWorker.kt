package com.vplayer.app.download

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import com.vplayer.app.ui.player.PlayerActivity
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.vplayer.app.App
import com.vplayer.app.R
import com.vplayer.app.data.db.DownloadEntity
import com.vplayer.app.data.net.DownloadMeters
import com.vplayer.app.data.net.Http
import com.vplayer.app.data.net.await
import com.vplayer.app.player.AdRules
import com.vplayer.app.player.PlayerManager
import com.vplayer.app.player.Resolved
import com.vplayer.app.util.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.Request
import java.util.concurrent.ConcurrentHashMap

/**
 * 长时间运行的下载协调 Worker（前台通知，切到后台 / 锁屏继续下载）：
 * 轮询下载队列，按“最大同时任务数”启动任务；任务被暂停 / 删除时取消对应协程。
 * App 重启后由 [DownloadRepository.resumePending] 重新拉起，已下载分片 / 分块自动跳过。
 */
class DownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    companion object {
        const val NAME = "offline-downloads"
        private const val CHANNEL = "downloads"
        private const val NOTIFY_ID = 1001
        private const val CHANNEL_DONE = "downloads_done"
        private const val DONE_BASE = 20000
    }

    private val container = (context.applicationContext as App).container
    private val dao = container.db.downloadDao()

    private class Live(@Volatile var bytes: Long = 0, @Volatile var total: Long = 0,
                       @Volatile var segDone: Int = 0, @Volatile var segTotal: Int = 0)

    private val live = ConcurrentHashMap<String, Live>()

    override suspend fun doWork(): Result {
        runCatching { setForeground(foregroundInfo("准备下载…", 0)) }
        coroutineScope {
            val running = mutableMapOf<String, Job>()
            var idleRounds = 0
            while (isActive) {
                val active = dao.byStatus(listOf(DownloadEntity.STATUS_QUEUED, DownloadEntity.STATUS_RUNNING))
                val activeIds = active.map { it.id }.toSet()
                // 取消被暂停 / 删除的任务，清理已结束的
                val it = running.entries.iterator()
                while (it.hasNext()) {
                    val (id, job) = it.next()
                    if (id !in activeIds) { job.cancel(); it.remove(); live.remove(id); DownloadMeters.remove(id) }
                    else if (!job.isActive) { it.remove(); live.remove(id); DownloadMeters.remove(id) }
                }
                val max = container.settings.current().maxDownloadTasks
                for (t in active) {
                    if (running.size >= max) break
                    if (t.id in running) continue
                    running[t.id] = launch { runTask(t) }
                }
                // 每秒把进度与速度写入数据库。v1.5.1：速度来自边下边记的网速表（最近 3 秒），
                // 以前用「已完成分片的字节数」每秒的差值——分片没下完的那几秒速度都是 0，看起来「没有速度」
                var totalSpeed = 0L
                for ((id, l) in live) {
                    val speed = DownloadMeters.of(id).bps()
                    totalSpeed += speed
                    dao.setProgress(id, l.bytes, l.total, l.segDone, l.segTotal, speed)
                }
                if (running.isEmpty() && active.isEmpty()) {
                    if (++idleRounds > 2) break
                } else idleRounds = 0
                runCatching {
                    setForeground(foregroundInfo("正在下载 ${running.size} 个任务 · ${formatSpeed(totalSpeed)}", running.size))
                }
                delay(1000)
            }
        }
        return Result.success()
    }

    private suspend fun runTask(t: DownloadEntity) {
        val l = Live()
        live[t.id] = l
        try {
            dao.setStatus(t.id, DownloadEntity.STATUS_RUNNING)
            val src = container.sources.byId(t.sourceId)
            val resolved = if (t.resolvedUrl.isNotBlank()) container.resolver.cachedResolved(t.originUrl)?.takeIf { it.url == t.resolvedUrl }
                ?: Resolved(t.resolvedUrl)
            else container.resolver.resolveFull(t.originUrl, src, null)
            val url = resolved.url
            val adRule = AdRules.effective(src?.adFilter, container.settings.current().adFilter)
            val kind = t.kind.ifBlank { detectKind(url, resolved.headers) }
            dao.get(t.id)?.let { dao.update(it.copy(resolvedUrl = url, kind = kind, status = DownloadEntity.STATUS_RUNNING)) }
            val dir = container.downloads.dirFor(t.id)
            val st = container.settings.current()
            // v1.5.2 下载并发数（设置 2 / 3 / 4，默认 3）：每个任务最多同时这么多个连接；限流时自动减少，恢复后再加回去
            val threads = st.downloadConc
            var file = if (kind == "m3u8") {
                val ctl = DownloadConcurrency.controller(threads)
                val dl = M3u8Downloader(dir, threads, resolved.headers, adRule, ctl, mirrors = { mirrorUrls(t, src) }, meter = DownloadMeters.of(t.id)) { d, total, b ->
                    l.segDone = d; l.segTotal = total; l.bytes = b
                }
                dl.download(url).also {
                    if (dl.mirroredSegments > 0) AppLog.i("download", "${t.name} ${t.epName}：${dl.mirroredSegments} 个分片从其它线路补下")
                }
            } else {
                // v1.5.1：MP4 也带上解析接口的请求头（以前没带，要 Referer 的源 MP4 下载会 403）
                Mp4Downloader(dir, threads, meter = DownloadMeters.of(t.id), headers = resolved.headers) { b, total -> l.bytes = b; l.total = total }.download(url)
            }
            // v1.4（实验）合并成一个 MP4，失败保留分片
            if (kind == "m3u8" && st.mergeMp4) {
                val expected = runCatching { Mp4Merger.playlistDurationMs(file.readText()) }.getOrDefault(0L)
                Mp4Merger.merge(applicationContext, file, expected)?.let { file = it }
            }
            val size = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
            dao.get(t.id)?.let {
                dao.update(
                    it.copy(
                        status = DownloadEntity.STATUS_DONE, localPath = file.absolutePath,
                        downloadedBytes = size, totalBytes = size, segDone = l.segTotal, segTotal = l.segTotal,
                        speedBps = 0, error = "",
                    )
                )
            }
            notifyDone(t, file.absolutePath)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLog.e("download", "下载失败 ${t.name} ${t.epName}", e)
            com.vplayer.app.util.ErrorLog.record(com.vplayer.app.util.ErrorLog.Cat.DOWNLOAD, "下载失败：${e.message ?: e.javaClass.simpleName}", e, "下载 ${t.epName}")
            dao.setStatus(t.id, DownloadEntity.STATUS_FAILED, e.message ?: "下载失败")
        } finally {
            live.remove(t.id)
            DownloadMeters.remove(t.id)
        }
    }

    /**
     * v1.4 同一集在其它线路上的地址（已解析），给分片失败时换线路用。
     * 按集名对上，对不上按序号；只在真有分片失败时才调用（会请求详情和解析）。
     */
    private suspend fun mirrorUrls(t: DownloadEntity, src: com.vplayer.app.data.model.Source?): List<Pair<String, Map<String, String>>> {
        val s = src ?: return emptyList()
        val vod = runCatching { container.cms.detail(s, t.vodId) }.getOrNull() ?: return emptyList()
        val own = vod.lines.indexOfFirst { l -> l.episodes.any { it.url == t.originUrl } }
        return vod.lines.withIndex().filter { it.index != own }.mapNotNull { (_, line) ->
            val ep = line.episodes.firstOrNull { it.name == t.epName } ?: line.episodes.getOrNull(t.epIndex) ?: return@mapNotNull null
            if (ep.url == t.originUrl) return@mapNotNull null
            runCatching { container.resolver.resolveFull(ep.url, s, line.name) }.getOrNull()
                ?.takeIf { PlayerManager.isHlsUrl(it.url) }?.let { it.url to it.headers }
        }.take(3)
    }

    /** v1.3：下载完成通知，点一下直接离线播放 */
    private fun notifyDone(t: DownloadEntity, path: String) = runCatching {
        val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL_DONE) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL_DONE, "下载完成", NotificationManager.IMPORTANCE_DEFAULT))
        }
        val intent = PlayerActivity.intent(applicationContext, t.sourceId, t.vodId, 0, t.epIndex, path, t.name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pi = PendingIntent.getActivity(applicationContext, t.id.hashCode(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(applicationContext, CHANNEL_DONE)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle("下载完成")
            .setContentText("${t.name} · ${t.epName}，点击离线播放")
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        nm.notify(DONE_BASE + (t.id.hashCode() and 0xFFFF), n)
    }

    private suspend fun detectKind(url: String, headers: Map<String, String>): String {
        if (PlayerManager.isHlsUrl(url)) return "m3u8"
        if (url.lowercase().contains(".mp4")) return "mp4"
        return try {
            Http.download.newCall(Request.Builder().url(url).apply { headers.forEach { (k, v) -> if (k.isNotBlank()) header(k, v) } }
                .header("Range", "bytes=0-511").build()).await().use { r ->
                val ct = r.header("Content-Type").orEmpty().lowercase()
                val head = r.body?.source()?.let { s -> s.request(7); s.buffer.snapshot(minOf(7L, s.buffer.size).toInt()).utf8() } ?: ""
                if (ct.contains("mpegurl") || head.startsWith("#EXTM3U")) "m3u8" else "mp4"
            }
        } catch (e: Exception) {
            "mp4"
        }
    }

    private fun formatSpeed(bps: Long): String = com.vplayer.app.data.net.NetFormat.speed(bps)

    private fun foregroundInfo(text: String, count: Int): ForegroundInfo {
        val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "离线下载", NotificationManager.IMPORTANCE_LOW))
        }
        val n = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle("离线下载")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(0, 0, count > 0)
            .build()
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(NOTIFY_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(NOTIFY_ID, n)
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = foregroundInfo("离线下载中", 1)
}
