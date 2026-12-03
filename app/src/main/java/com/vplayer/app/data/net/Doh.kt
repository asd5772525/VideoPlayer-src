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
 * DNS 加速（DoH）。只用于域名解析，不改变任何请求的去向。
 * v1.5.1：五个选项 自动 / 关闭 / Cloudflare / 阿里 / 腾讯，默认「自动」——先用系统 DNS（最快、能用运营商就近节点），
 * 系统 DNS 解析失败（污染 / 超时）时依次用 阿里 → 腾讯 → Cloudflare 的 DoH 再解析一次。
 * 选了具体的服务商时也是「系统 DNS 失败才用它」，只是不再轮换。
 */
enum class DohMode(val id: String, val label: String, val url: String, val bootstrap: List<String>) {
    AUTO("auto", "自动", "", emptyList()),
    OFF("off", "关闭", "", emptyList()),
    CLOUDFLARE("cloudflare", "Cloudflare", "https://cloudflare-dns.com/dns-query", listOf("1.1.1.1", "1.0.0.1")),
    ALI("ali", "阿里", "https://dns.alidns.com/dns-query", listOf("223.5.5.5", "223.6.6.6")),
    TENCENT("tencent", "腾讯", "https://doh.pub/dns-query", listOf("1.12.12.12", "120.53.53.53"));

    /** 系统 DNS 失败后按顺序试的 DoH 服务商 */
    val chain: List<DohMode> get() = when (this) {
        AUTO -> listOf(ALI, TENCENT, CLOUDFLARE)
        OFF -> emptyList()
        else -> listOf(this)
    }

    companion object {
        /** 没设置过 / 不认识的值 → 自动 */
        fun of(id: String?): DohMode = entries.firstOrNull { it.id.equals(id?.trim(), true) } ?: AUTO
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
            var last: Exception = e
            for (p in m.chain) {
                try {
                    val r = doh(p).lookup(hostname)
                    if (r.isNotEmpty()) {
                        AppLog.i("dns", "系统 DNS 解析失败，已用 ${p.label} DoH 解析 $hostname")
                        return r
                    }
                } catch (e2: Exception) { last = e2 }
            }
            AppLog.w("dns", "系统 DNS 与 DoH（${m.chain.joinToString("/") { it.label }}）都解析失败：$hostname")
            throw UnknownHostException("$hostname（系统 DNS 与 ${m.chain.joinToString("/") { it.label }} 均失败）").apply { initCause(last) }
        }
    }

    private fun String.isIpLiteral() = matches(Regex("^[0-9.]+$")) || contains(':')
}

object DohResolvers {
    private val cache = HashMap<DohMode, Dns>()

    /** DoH 共用一个引导客户端（不走 [FallbackDns]，避免递归），用 bootstrap IP 直连 DoH 服务器 */
    private val bootstrap by lazy {
        OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS).readTimeout(4, TimeUnit.SECONDS).callTimeout(6, TimeUnit.SECONDS)
            .build()
    }

    @Synchronized
    fun of(mode: DohMode): Dns = cache.getOrPut(mode) {
        require(mode.url.isNotEmpty()) { "${mode.label} 不是具体的 DoH 服务商" }
        DnsOverHttps.Builder().client(bootstrap)
            .url(mode.url.toHttpUrl())
            .bootstrapDnsHosts(mode.bootstrap.map { InetAddress.getByName(it) })
            .includeIPv6(false)
            .build()
    }
}
