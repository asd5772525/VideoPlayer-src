package com.vplayer.app.data.net

import com.vplayer.app.util.AppLog
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/**
 * v1.3「DNS 加速（DoH）」：默认关闭。开启后，系统 DNS 解析失败（运营商 DNS 污染 / 超时）时，
 * 改用 DNS-over-HTTPS 再解析一次。只用于域名解析，不改变任何请求的去向。
 */
enum class DohMode(val id: String, val label: String, val url: String, val bootstrap: List<String>) {
    OFF("off", "关闭", "", emptyList()),
    ALI("ali", "阿里 DoH", "https://dns.alidns.com/dns-query", listOf("223.5.5.5", "223.6.6.6")),
    TENCENT("tencent", "腾讯 DNSPod", "https://doh.pub/dns-query", listOf("1.12.12.12", "120.53.53.53"));

    companion object {
        fun of(id: String?): DohMode = entries.firstOrNull { it.id.equals(id?.trim(), true) } ?: OFF
    }
}

/**
 * 先用系统 DNS（[primary]）；失败且开启了 DoH 时用 [doh] 再试。纯逻辑，便于单元测试（两个 Dns 都可以注入假的）。
 * @param mode 每次解析时读取当前设置（设置改了立即生效，不用重启）
 */
class FallbackDns(
    private val primary: Dns,
    private val mode: () -> DohMode,
    private val doh: (DohMode) -> Dns,
) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        try {
            return primary.lookup(hostname)
        } catch (e: UnknownHostException) {
            val m = mode()
            if (m == DohMode.OFF) throw e
            // IP 地址或 DoH 服务器自身不需要（也不能）再走 DoH
            if (hostname.isIpLiteral()) throw e
            val r = try {
                doh(m).lookup(hostname)
            } catch (e2: Exception) {
                AppLog.w("dns", "系统 DNS 与 ${m.label} 都解析失败：$hostname")
                throw UnknownHostException("$hostname（系统 DNS 与 ${m.label} 均失败）").apply { initCause(e2) }
            }
            AppLog.i("dns", "系统 DNS 解析失败，已用 ${m.label} 解析 $hostname")
            return r
        }
    }

    private fun String.isIpLiteral() = matches(Regex("^[0-9.]+$")) || contains(':')
}

object DohResolvers {
    private val cache = HashMap<DohMode, Dns>()

    /** DoH 自己的客户端：不走 [FallbackDns]（避免递归），用 bootstrap IP 直连 DoH 服务器 */
    @Synchronized
    fun of(mode: DohMode): Dns = cache.getOrPut(mode) {
        val bootstrap = OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS).readTimeout(4, TimeUnit.SECONDS).callTimeout(6, TimeUnit.SECONDS)
            .build()
        DnsOverHttps.Builder().client(bootstrap)
            .url(mode.url.toHttpUrl())
            .bootstrapDnsHosts(mode.bootstrap.map { InetAddress.getByName(it) })
            .includeIPv6(false)
            .build()
    }
}
