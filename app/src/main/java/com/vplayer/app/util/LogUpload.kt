package com.vplayer.app.util

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * v1.6.1 错误日志上传（设置「上传错误日志到后台」，默认关）。
 * - 地址：自有加速域名（Cloudflare Worker）的 /api/logs；没设置域名就不上传，日志留在手机里
 * - 分批：同一堆栈签名合并成一条（count = 次数），每批 ≤ [MAX_BYTES]、≤ [MAX_GROUPS] 组，堆栈截到 [MAX_STACK]；一次最多 [MAX_BATCHES] 批
 * - 只上传上次成功之后的新记录（[UploadState.upTo]）；失败按 [backoffMs] 退避（WorkManager 指数退避）
 * - Worker 没绑定 KV 时回 503「未配置日志存储」：不重试，日志留在手机里
 * - 不带 Cookie、令牌、请求头；内容在记录时已经打码（[LogMask]）
 */
object LogBatch {
    const val MAX_BYTES = 64 * 1024
    const val MAX_GROUPS = 50
    const val MAX_STACK = 4_000
    const val MAX_CHECKS = 200
    const val MAX_BATCHES = 5

    private val json = Json { encodeDefaults = true; explicitNulls = false }

    @Serializable data class App(val ver: String, val code: Int)
    @Serializable data class Device(val model: String, val sdk: Int, val abi: String)
    @Serializable data class Item(val sig: String, val cat: String, val msg: String, val stack: String, val step: String, val count: Int, val first: Long, val last: Long, val ver: String, val code: Int)
    @Serializable data class Payload(val v: Int = 1, val app: App, val device: Device, val entries: List<Item>, val checks: List<CheckReport> = emptyList())

    data class Batch(val body: String, val entriesUpTo: Long, val checksUpTo: Long, val groups: Int, val checks: Int)

    /** 同一签名合并：count = 条数，first / last = 最早 / 最近的时间，内容用最近的一条 */
    fun dedupe(entries: List<ErrorEntry>): List<Item> = entries.groupBy { it.sig }.map { (sig, es) ->
        val e = es.maxBy { it.time }
        Item(sig, e.cat, e.msg, e.stack.take(MAX_STACK), e.step, es.size, es.minOf { it.time }, e.time, e.ver, e.code)
    }.sortedBy { it.last }

    /**
     * 把 [since] 之后的记录拼成一批（按时间从旧到新装，装不下的留给下一批）。
     * 返回 null = 没有新内容。entriesUpTo / checksUpTo = 这一批装进去的最新时间，上传成功后记下来。
     */
    fun next(entries: List<ErrorEntry>, checks: List<CheckReport>, since: Long, checksSince: Long, env: ErrorLog.EnvInfo): Batch? {
        val newE = entries.filter { it.time > since }.sortedBy { it.time }
        var cks = checks.filter { it.time > checksSince }.sortedBy { it.time }.take(MAX_CHECKS)
        if (newE.isEmpty() && cks.isEmpty()) return null
        val base = Payload(app = App(env.ver, env.code), device = Device(env.model, env.sdk, env.abi), entries = emptyList())
        fun size(p: Payload) = json.encodeToString(p).toByteArray().size
        // 检测结果每条很小；万一太多先砍一半，剩下的下一批再发
        while (cks.isNotEmpty() && size(base.copy(checks = cks)) > MAX_BYTES / 2) cks = cks.take(cks.size / 2)
        var total = size(base.copy(checks = cks))
        // 按时间从旧到新装；同一签名只占一份空间（只加次数）。装不下 / 超过组数就停，剩下的留给下一批
        val picked = ArrayList<ErrorEntry>()
        val sigs = HashSet<String>()
        for (e in newE) {
            if (e.sig !in sigs) {
                if (sigs.size >= MAX_GROUPS) break
                val cost = json.encodeToString(dedupe(listOf(e)).first()).toByteArray().size + 1
                if (total + cost > MAX_BYTES && sigs.isNotEmpty()) break
                total += cost
                sigs += e.sig
            }
            picked += e
        }
        // 停在同一毫秒的中间时退回去（否则下次 time > upTo 会漏掉同一毫秒的另一条）
        if (picked.size < newE.size && picked.isNotEmpty() && newE[picked.size].time == picked.last().time) {
            val t = picked.last().time
            val keep = picked.filter { it.time != t }
            if (keep.isNotEmpty()) { picked.clear(); picked += keep }
        }
        var items = dedupe(picked)
        if (items.size == 1 && size(base.copy(entries = items, checks = cks)) > MAX_BYTES) {
            items = items.map { it.copy(stack = it.stack.take(1_000), msg = it.msg.take(300), step = it.step.take(300)) }
        }
        val entriesUpTo = picked.maxOfOrNull { it.time } ?: since
        val checksUpTo = cks.maxOfOrNull { it.time } ?: checksSince
        val body = json.encodeToString(base.copy(entries = items, checks = cks))
        return Batch(body, entriesUpTo, checksUpTo, items.size, cks.size)
    }

    /** 失败退避：30 秒起翻倍，最多 6 小时 */
    fun backoffMs(fails: Int): Long = (30_000L shl fails.coerceIn(0, 10)).coerceAtMost(6 * 3600_000L)
}

@Serializable
data class UploadState(
    val upTo: Long = 0,
    val checksUpTo: Long = 0,
    val lastAt: Long = 0,
    val lastOk: Long = 0,
    val fails: Int = 0,
    val lastMsg: String = "",
)

/** 上传状态存在 files/logs/upload.json（清空日志时一起删） */
class UploadStateStore(private val file: File?) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    @Volatile private var mem = UploadState()
    fun get(): UploadState = file?.takeIf { it.exists() }?.let { runCatching { json.decodeFromString<UploadState>(it.readText()) }.getOrNull() } ?: mem
    fun set(s: UploadState) { mem = s; file?.let { runCatching { it.parentFile?.mkdirs(); it.writeText(json.encodeToString(s)) } } }
}

class LogUploader(
    private val client: () -> OkHttpClient,
    private val domain: () -> String,
    private val store: UploadStateStore,
    private val source: () -> Pair<List<ErrorEntry>, List<CheckReport>> = { ErrorLog.entries() to ErrorLog.checks() },
    private val env: () -> ErrorLog.EnvInfo = { ErrorLog.env() },
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    sealed class Result {
        data class Ok(val groups: Int, val checks: Int) : Result()
        data object Nothing : Result()
        /** 不会自己好的：没设置域名 / Worker 没绑定日志存储 / 被拒绝 */
        data class Stop(val msg: String) : Result()
        /** 网络 / 5xx / 429：稍后重试 */
        data class Retry(val msg: String) : Result()
    }

    companion object {
        /** https://域名[:端口] + /api/logs；不合法返回 null */
        fun endpoint(domain: String): String? {
            val d = com.vplayer.app.update.Mirrors.normDomain(domain).ifEmpty { return null }
            return runCatching {
                val u = java.net.URI(d)
                if (u.scheme !in setOf("http", "https") || u.host.isNullOrBlank()) null
                else u.scheme + "://" + u.host + (if (u.port > 0) ":" + u.port else "") + "/api/logs"
            }.getOrNull()
        }
    }

    suspend fun uploadOnce(): Result = withContext(Dispatchers.IO) {
        val url = endpoint(domain()) ?: return@withContext Result.Stop("没有设置自有加速域名，日志只保存在手机里").also { note(it, false) }
        var st = store.get()
        var sentG = 0; var sentC = 0
        val (entries, checks) = source()
        repeat(LogBatch.MAX_BATCHES) {
            val b = LogBatch.next(entries, checks, st.upTo, st.checksUpTo, env()) ?: return@withContext (if (sentG + sentC == 0) Result.Nothing else Result.Ok(sentG, sentC)).also { note(it, true) }
            val req = Request.Builder().url(url).post(b.body.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .header("X-VP-Client", "app").build()
            val r: Result? = try {
                client().newCall(req).execute().use { resp ->
                    val text = runCatching { resp.body?.string().orEmpty().take(2000) }.getOrDefault("")
                    when {
                        resp.isSuccessful -> null
                        resp.code == 503 && (text.contains("no_kv") || text.contains("未配置日志存储")) -> Result.Stop("未配置日志存储（Worker 没有绑定 LOGS）")
                        resp.code == 429 || resp.code >= 500 -> Result.Retry("HTTP ${resp.code}")
                        resp.code == 404 -> Result.Stop("Worker 版本太旧，没有 /api/logs（重新部署 worker.js）")
                        else -> Result.Stop("HTTP ${resp.code} ${msgOf(text)}".trim())
                    }
                }
            } catch (e: java.io.IOException) {
                Result.Retry(e.javaClass.simpleName + (e.message?.let { ": $it" } ?: ""))
            }
            if (r != null) return@withContext r.also { note(it, false) }
            sentG += b.groups; sentC += b.checks
            st = st.copy(upTo = b.entriesUpTo, checksUpTo = b.checksUpTo)
            store.set(st.copy(lastAt = clock(), lastOk = clock(), fails = 0, lastMsg = "已上传"))
            st = store.get()
        }
        Result.Ok(sentG, sentC).also { note(it, true) }
    }

    private fun msgOf(t: String) = runCatching { Json.parseToJsonElement(t).jsonObject["message"]?.jsonPrimitive?.content }.getOrNull() ?: t.take(80)

    private fun note(r: Result, ok: Boolean) {
        val st = store.get()
        val msg = when (r) {
            is Result.Ok -> "已上传 ${r.groups} 组错误" + if (r.checks > 0) "、${r.checks} 条检测结果" else ""
            Result.Nothing -> "没有新的日志"
            is Result.Stop -> r.msg
            is Result.Retry -> "上传失败：${r.msg}，稍后重试"
        }
        store.set(st.copy(lastAt = clock(), lastOk = if (ok) clock() else st.lastOk, fails = if (r is Result.Retry) st.fails + 1 else if (ok) 0 else st.fails, lastMsg = msg))
    }
}

/** WorkManager：有网时上传；Retry → 指数退避（30 秒起） */
class LogUploadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? com.vplayer.app.App ?: return Result.success()
        val c = app.container
        if (!c.settings.current().uploadErrorLogs) return Result.success()
        return when (LogUploadScheduler.uploader(applicationContext, c).uploadOnce()) {
            is LogUploader.Result.Retry -> if (runAttemptCount < 8) Result.retry() else Result.success()
            else -> Result.success()
        }
    }
}

object LogUploadScheduler {
    const val WORK = "error-log-upload"

    fun stateStore(context: Context) = UploadStateStore(File(File(context.filesDir, "logs"), "upload.json"))

    fun uploader(context: Context, c: com.vplayer.app.AppContainer) = LogUploader(
        client = { com.vplayer.app.data.net.Http.client },
        domain = { c.settings.state.value.mirrorDomain.ifBlank { c.config.mirror } },
        store = stateStore(context),
    )

    /** 排一次上传（同一时间只排一个；30 秒后、有网时执行，攒一攒再发） */
    fun schedule(context: Context, delaySec: Long = 30) {
        runCatching {
            val req = OneTimeWorkRequestBuilder<LogUploadWorker>()
                .setInitialDelay(delaySec, TimeUnit.SECONDS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.KEEP, req)
        }
    }

    fun cancel(context: Context) { runCatching { WorkManager.getInstance(context).cancelUniqueWork(WORK) } }

    @Suppress("unused") private fun unused(o: JsonObject) = o
}
