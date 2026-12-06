package com.vplayer.app.data.net

import com.vplayer.app.util.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.EventListener
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.ConcurrentHashMap

/** v1.5.2 一次媒体主机预热的结果（播放诊断「预热」一行） */
data class PrewarmResult(val host: String, val dnsMs: Long, val connectMs: Long, val ok: Boolean, val at: Long)

/**
 * v1.5.2 起播提速：打开播放页 / 选集时，先对这一集地址的主机
 * 1. 解析 DNS（走 Http.client 的 DNS：系统 DNS + v1.5.1 的 DoH 兜底 + 10 分钟缓存），
 * 2. 用和播放器同一个连接池的客户端发一个 HEAD，把 TCP + TLS（HTTP/2）连接放进池里，然后立刻关掉响应（连接归还给池）。
 * ExoPlayer 真正请求分片时直接复用这条连接，省掉 DNS + 握手（通常 100–400ms，未在真机上测量）。
 * 预热请求不记进播放统计（不影响「当前速度 / 请求次数」），结果单独放在 [last]。同一主机 60 秒内只预热一次。
 */
object MediaPrewarm {
    private const val WINDOW_MS = 60_000L
    private val recent = ConcurrentHashMap<String, Long>()

    @Volatile var last: PrewarmResult? = null
        private set

    /** 「协议://主机:端口/」；本地文件 / 不是 http(s) → null（纯函数） */
    fun origin(url: String): String? {
        val u = url.trim().takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }?.toHttpUrlOrNull() ?: return null
        return "${u.scheme}://${u.host}:${u.port}/"
    }

    /** 这个主机该不该预热（60 秒窗口去重）；会记下时间（纯逻辑，时钟可注入） */
    fun due(origin: String, now: Long): Boolean {
        val prev = recent[origin]
        if (prev != null && now - prev < WINDOW_MS) return false
        recent[origin] = now
        return true
    }

    fun clearForTest() { recent.clear(); last = null }

    /**
     * @param base 播放用客户端（Http.player(...)），预热用它的连接池 / DNS / 协议设置，所以连接能被播放器复用
     * @param headers 解析接口要求的 Referer / User-Agent（有的 CDN 不带会直接断开）
     */
    suspend fun warm(url: String, base: OkHttpClient, headers: Map<String, String> = emptyMap(), now: Long = System.currentTimeMillis()): PrewarmResult? =
        withContext(Dispatchers.IO) {
            val o = origin(url) ?: return@withContext null
            if (!due(o, now)) return@withContext null
            val host = o.toHttpUrlOrNull()!!.host
            val t0 = System.nanoTime()
            val dnsOk = runCatching { base.dns.lookup(host) }.isSuccess
            val dnsMs = (System.nanoTime() - t0) / 1_000_000
            val t1 = System.nanoTime()
            // 不挂播放统计的监听器：预热不算进「请求次数 / 网速」
            val c = base.newBuilder().eventListener(EventListener.NONE).build()
            val ok = dnsOk && runCatching {
                c.newCall(Request.Builder().url(o).head().apply {
                    headers.forEach { (k, v) -> if (k.isNotBlank() && v.isNotBlank()) header(k, v) }
                }.build()).await().close() // 关掉响应 = 连接归还给池（keep-alive），播放器接着用
            }.isSuccess
            val connMs = (System.nanoTime() - t1) / 1_000_000
            PrewarmResult(host, dnsMs, connMs, ok, now).also {
                last = it
                AppLog.i("prewarm", "预热 ${NetFormat.maskHost(host)} DNS ${dnsMs}ms 连接 ${connMs}ms${if (ok) "" else "（失败，不影响播放）"}")
            }
        }

    /** 诊断里的一行：只显示和当前地址同一主机的预热 */
    fun label(url: String): String {
        val r = last ?: return "—"
        val host = runCatching { java.net.URI(url).host }.getOrNull() ?: return "—"
        if (!host.equals(r.host, true)) return "—"
        return if (r.ok) "DNS ${r.dnsMs} ms · 连接 ${r.connectMs} ms" else "失败（DNS ${r.dnsMs} ms）"
    }
}
