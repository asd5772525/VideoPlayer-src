package com.vplayer.app.data.net

import okhttp3.Call
import okhttp3.Connection
import okhttp3.EventListener
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * v1.5.1 实时网速：按 100ms 分桶的滑动窗口（默认 2 秒）。
 * 以前播放页显示的是 ExoPlayer 的「带宽估计」（DefaultBandwidthMeter.bitrateEstimate：要攒够 2 秒 / 512KB 才更新，
 * 缓冲满了以后一直停在旧值，开播前是按网络类型猜的初始值），所以看起来「没有速度」或者不动。
 * 现在直接数从网络读到的字节。纯 JVM，可注入时钟，便于单元测试。
 */
class ThroughputMeter(
    private val windowMs: Long = 2000,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private val bucketMs = 100L
    private val n = (windowMs / bucketMs).toInt().coerceAtLeast(2)
    private val slotTime = LongArray(n) { Long.MIN_VALUE }
    private val slotBytes = LongArray(n)
    private var firstAt = -1L
    private var lastAt = -1L

    /** 总字节数（从创建 / reset 起） */
    @Volatile var totalBytes = 0L
        private set

    @Synchronized
    fun add(bytes: Long) {
        if (bytes <= 0) return
        val now = clock()
        val b = now / bucketMs
        val i = (b % n).toInt()
        if (slotTime[i] != b) { slotTime[i] = b; slotBytes[i] = 0 }
        slotBytes[i] += bytes
        totalBytes += bytes
        if (firstAt < 0) firstAt = now
        lastAt = now
    }

    /** 最近窗口里的速度（字节 / 秒）；窗口里没有数据 = 0 */
    @Synchronized
    fun bps(): Long {
        if (firstAt < 0) return 0
        val now = clock()
        val cur = now / bucketMs
        var sum = 0L
        for (i in 0 until n) if (slotTime[i] != Long.MIN_VALUE && cur - slotTime[i] < n) sum += slotBytes[i]
        if (sum == 0L) return 0
        // 刚开始不满一个窗口时按实际经过的时间算（至少 300ms，避免第一个包把速度算得极高）
        val span = minOf(windowMs, (now - firstAt + bucketMs)).coerceAtLeast(300)
        return sum * 1000 / span
    }

    /** 从第一次收到数据到最后一次收到数据的平均速度（字节 / 秒） */
    @Synchronized
    fun avgBps(): Long {
        if (firstAt < 0) return 0
        val span = (lastAt - firstAt + bucketMs).coerceAtLeast(300)
        return totalBytes * 1000 / span
    }

    /** 最近一次收到数据距现在多少毫秒；没有数据 = -1 */
    @Synchronized
    fun idleMs(): Long = if (lastAt < 0) -1 else clock() - lastAt

    @Synchronized
    fun reset() {
        slotTime.fill(Long.MIN_VALUE); slotBytes.fill(0); firstAt = -1; lastAt = -1; totalBytes = 0
    }
}

/** 一段时间内的平均值 + 最后一次（ms） */
class MsStat {
    @Volatile var last = -1L; private set
    @Volatile var count = 0; private set
    private var sum = 0L
    @Synchronized fun add(ms: Long) { if (ms < 0) return; last = ms; count++; sum += ms }
    @Synchronized fun avg(): Long = if (count == 0) -1 else sum / count
    @Synchronized fun reset() { last = -1; count = 0; sum = 0 }
}

/** 播放诊断的一次快照（界面 / 复制诊断 / 日志共用） */
data class NetSnapshot(
    val dns: Long, val dnsAvg: Long,
    val connect: Long, val connectAvg: Long,
    val ttfb: Long, val ttfbAvg: Long,
    val bps: Long, val avgBps: Long, val totalBytes: Long,
    val requests: Int, val ok: Int, val failures: Int, val retries: Int,
    val protocol: String, val host: String, val lastError: String,
)

/**
 * v1.5.1 播放网络统计（一个播放会话一份，换集 / 换线 / 换内核时 [reset]）。
 * 由 [StatsEventListener]（DNS / 连接 / 首字节 / 失败）和 [countingInterceptor]（字节数）填充。
 */
class NetStats(windowMs: Long = 2000, clock: () -> Long = { System.nanoTime() / 1_000_000 }) {
    val meter = ThroughputMeter(windowMs, clock)
    val dns = MsStat()
    val connect = MsStat()
    val ttfb = MsStat()
    @Volatile var requests = 0; private set
    @Volatile var ok = 0; private set
    @Volatile var failures = 0; private set
    @Volatile var retries = 0; private set
    @Volatile var protocol = ""; internal set
    @Volatile var host = ""; internal set
    @Volatile var lastError = ""; private set

    @Synchronized internal fun onRequest() { requests++ }
    @Synchronized internal fun onOk() { ok++ }
    @Synchronized fun onFailure(why: String) { failures++; lastError = why.take(80) }
    @Synchronized fun onRetry() { retries++ }

    @Synchronized
    fun reset() {
        meter.reset(); dns.reset(); connect.reset(); ttfb.reset()
        requests = 0; ok = 0; failures = 0; retries = 0; protocol = ""; host = ""; lastError = ""
    }

    fun snapshot() = NetSnapshot(
        dns.last, dns.avg(), connect.last, connect.avg(), ttfb.last, ttfb.avg(),
        // v1.5.2：换集清零时还在进行的请求，结束后只记了「成功 / 失败」—— 请求次数至少等于两者之和（以前会显示「0 次 · 成功 1」）
        meter.bps(), meter.avgBps(), meter.totalBytes, maxOf(requests, ok + failures), ok, failures, retries, protocol, host, lastError,
    )
}

/** OkHttp 事件 → [NetStats]：DNS 耗时、建连（TCP + TLS）耗时、首字节（发请求到收到响应头）、成功 / 失败 */
class StatsEventListener(private val stats: () -> NetStats?) : EventListener() {
    private var callStart = 0L
    private var dnsStart = 0L
    private var connectStart = 0L
    private var reqStart = 0L
    private var code = 0

    private fun now() = System.nanoTime() / 1_000_000

    override fun callStart(call: Call) { callStart = now(); stats()?.apply { onRequest(); host = call.request().url.host } }
    override fun dnsStart(call: Call, domainName: String) { dnsStart = now() }
    override fun dnsEnd(call: Call, domainName: String, inetAddressList: List<InetAddress>) { stats()?.dns?.add(now() - dnsStart) }
    override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) { connectStart = now() }
    override fun connectEnd(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: Protocol?) {
        stats()?.connect?.add(now() - connectStart)
    }
    override fun connectionAcquired(call: Call, connection: Connection) { stats()?.protocol = connection.protocol().toString() }
    override fun requestHeadersStart(call: Call) { reqStart = now() }
    override fun responseHeadersStart(call: Call) { if (reqStart > 0) stats()?.ttfb?.add(now() - reqStart) }
    override fun responseHeadersEnd(call: Call, response: Response) { code = response.code }
    override fun callEnd(call: Call) {
        val s = stats() ?: return
        if (code in 200..399) s.onOk() else s.onFailure("HTTP $code")
    }
    override fun callFailed(call: Call, ioe: IOException) {
        if (!call.isCanceled()) stats()?.onFailure(ioe.javaClass.simpleName + (ioe.message?.let { ": $it" } ?: ""))
    }

    companion object {
        fun factory(stats: () -> NetStats?) = Factory { StatsEventListener(stats) }
    }
}

/** 网络拦截器：边读边把字节数记进 [meter]（不改变内容；只数真正从网络来的字节） */
fun countingInterceptor(meter: () -> ThroughputMeter?): Interceptor = Interceptor { chain ->
    val resp = chain.proceed(chain.request())
    val m = meter() ?: return@Interceptor resp
    val body = resp.body ?: return@Interceptor resp
    val counted = object : ForwardingSource(body.source()) {
        override fun read(sink: Buffer, byteCount: Long): Long {
            val r = super.read(sink, byteCount)
            if (r > 0) m.add(r)
            return r
        }
    }.buffer()
    resp.newBuilder().body(counted.asResponseBody(body.contentType(), body.contentLength())).build()
}

/** 媒体请求不要 gzip（视频本身已压缩；gzip 还会让 Range / Content-Length 失效、多占 CPU）；API 请求照旧由 OkHttp 自动 gzip */
val identityEncoding: Interceptor = Interceptor { chain ->
    val r = chain.request()
    if (r.header("Accept-Encoding") != null) chain.proceed(r)
    else chain.proceed(r.newBuilder().header("Accept-Encoding", "identity").build())
}

/** 每个下载任务一个网速表（下载页显示单个任务速度和总速度） */
object DownloadMeters {
    private val map = ConcurrentHashMap<String, ThroughputMeter>()
    fun of(id: String): ThroughputMeter = map.getOrPut(id) { ThroughputMeter(3000) }
    fun remove(id: String) { map.remove(id) }
    fun totalBps(): Long = map.values.sumOf { it.bps() }
}

/** 网速 / 诊断文字（纯函数） */
object NetFormat {
    fun speed(bps: Long): String = when {
        bps < 0 -> "—"
        bps >= 1024L * 1024 -> String.format(Locale.US, "%.1f MB/s", bps / 1048576f)
        bps >= 1024 -> "${bps / 1024} KB/s"
        else -> "$bps B/s"
    }

    fun ms(v: Long) = if (v < 0) "—" else "${v} ms"

    /** 只保留顶级域名：cdn.video.example.com → ***.com；IP → ***.***；空 → — */
    fun maskHost(host: String): String {
        val h = host.trim().lowercase()
        if (h.isEmpty()) return "—"
        if (h.matches(Regex("^[0-9.]+$")) || h.contains(':')) return "***.***"
        val tld = h.substringAfterLast('.', "")
        return if (tld.isEmpty() || tld == h) "***" else "***.$tld"
    }

    /** 把一段文字里出现的所有网址的主机名都打码 */
    fun maskUrls(text: String): String = Regex("""(https?://)([^/\s:?#]+)""").replace(text) { m -> m.groupValues[1] + maskHost(m.groupValues[2]) }
}
