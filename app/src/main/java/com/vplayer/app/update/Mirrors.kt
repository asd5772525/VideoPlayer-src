package com.vplayer.app.update

/**
 * v1.3 大陆网络：update.json / 安装包的镜像顺序（纯函数，便于单元测试）。
 *
 * update.json：上次成功的地址 → 设置里手填的更新地址 → 自有加速域名（设置 / config.json 的 mirror）
 *   → jsDelivr（fastly / cdn / gcore，@main）→ raw.githubusercontent → GitHub Pages → Release latest
 *   → 「GitHub 加速前缀」+ raw 地址（用户自选的第三方代理，最后兜底）
 * 安装包：设置里的自有加速域名 → update.json 里 CI 写好的 mirrors（v1.3.1：主地址在前，自有域名 / jsDelivr @dist ×3 / GitHub）
 *   → 主地址 → 加速前缀 + GitHub 地址。
 * 每一条路线下载完都要校验 md5；没有 md5 的（手写的旧 update.json）只允许走原地址。
 */
object Mirrors {
    data class Repo(val owner: String, val repo: String, val branch: String = "main")

    private val patterns = listOf(
        Regex("^https://raw\\.githubusercontent\\.com/([^/]+)/([^/]+)/([^/]+)/update\\.json"),
        Regex("^https://(?:fastly|cdn|gcore|testingcf)\\.jsdelivr\\.net/gh/([^/@]+)/([^/@]+)@([^/]+)/update\\.json"),
        Regex("^https://github\\.com/([^/]+)/([^/]+)/releases/"),
        Regex("^https://([^./]+)\\.github\\.io/([^/]+)/update\\.json"),
    )

    /** 从 CI 注入的更新地址里认出 仓库 / 分支 */
    fun repoOf(urls: List<String>): Repo? {
        for (u in urls) for (p in patterns) {
            val m = p.find(u.trim()) ?: continue
            val g = m.groupValues
            return Repo(g[1], g[2], g.getOrNull(3)?.takeIf { it.isNotBlank() } ?: "main")
        }
        return null
    }

    /** 规范化「自有加速域名」：只接受 http(s)，去掉末尾的 / ；不合法返回空串 */
    fun normDomain(d: String?): String {
        val t = d?.trim()?.trimEnd('/') ?: return ""
        if (!Regex("^https?://[^\\s/]+(/[^\\s]*)?$", RegexOption.IGNORE_CASE).matches(t)) return ""
        return t
    }

    /** 规范化「GitHub 加速前缀」（如 https://ghproxy.example/ ）：保证以 / 结尾；不合法返回空串 */
    fun normPrefix(p: String?): String {
        val t = p?.trim() ?: return ""
        if (!Regex("^https?://[^\\s]+$", RegexOption.IGNORE_CASE).matches(t)) return ""
        return if (t.endsWith("/")) t else "$t/"
    }

    fun rawUrl(r: Repo) = "https://raw.githubusercontent.com/${r.owner}/${r.repo}/${r.branch}/update.json"

    /** GitHub 官方和免域名镜像（不含自有域名 / 加速前缀） */
    fun defaultUpdateUrls(r: Repo): List<String> = listOf(
        "https://fastly.jsdelivr.net/gh/${r.owner}/${r.repo}@${r.branch}/update.json",
        "https://cdn.jsdelivr.net/gh/${r.owner}/${r.repo}@${r.branch}/update.json",
        "https://gcore.jsdelivr.net/gh/${r.owner}/${r.repo}@${r.branch}/update.json",
        rawUrl(r),
        "https://${r.owner.lowercase()}.github.io/${r.repo}/update.json",
        "https://github.com/${r.owner}/${r.repo}/releases/latest/download/update.json",
    )

    /**
     * @param buildUrls BuildConfig.UPDATE_URL（CI 注入，逗号分隔）
     * @param override 设置里手填的 update.json 地址（v1.0 起就有）
     * @param configUrl config.json 的 updateUrl
     * @param domains 自有加速域名（设置值在前，config.json 的 mirror 在后）
     * @param prefix GitHub 加速前缀
     * @param remembered 上次成功的地址（必须仍在列表里才会被提到最前）
     */
    fun updateJsonUrls(
        buildUrls: List<String>,
        override: String = "",
        configUrl: String = "",
        domains: List<String> = emptyList(),
        prefix: String = "",
        remembered: String = "",
    ): List<String> {
        val build = buildUrls.map { it.trim() }.filter { it.startsWith("http") }
        val repo = repoOf(build + configUrl)
        val list = mutableListOf<String>()
        list += override.trim()
        list += domains.map { normDomain(it) }.filter { it.isNotEmpty() }.map { "$it/update.json" }
        list += configUrl.trim()
        if (repo != null) list += defaultUpdateUrls(repo)
        list += build
        val pf = normPrefix(prefix)
        if (pf.isNotEmpty() && repo != null) list += pf + rawUrl(repo)
        val out = list.filter { it.startsWith("http") }.distinct().toMutableList()
        if (remembered.isNotBlank() && remembered in out) { out.remove(remembered); out.add(0, remembered) }
        return out
    }

    private val releaseRe = Regex("^https://github\\.com/([^/]+)/([^/]+)/releases/download/(.+)$")

    /** 把 GitHub Release 地址换成自有加速域名上的同一个文件（Worker 的 /releases/download/ 路由） */
    fun viaDomain(releaseUrl: String, domain: String): String? {
        val d = normDomain(domain).ifEmpty { return null }
        val m = releaseRe.find(releaseUrl.trim()) ?: return null
        return "$d/releases/download/${m.groupValues[3]}"
    }

    /**
     * 安装包下载路线（按顺序尝试，任何一条失败或 md5 不符就换下一条）。
     * v1.3.1：CI 会把「runner 上检查可用的最快路线」写进 url（可能是自有域名 / jsDelivr / GitHub），
     * mirrors 是完整的有序列表（主地址在前，含 GitHub）。设置里的自有域名要从列表里找出 GitHub Release 地址再换域名。
     * @param url update.json 里该安装包的主地址
     * @param mirrors update.json 里 CI 写的镜像列表
     */
    fun apkRoutes(url: String, md5: String, mirrors: List<String>, domains: List<String> = emptyList(), prefix: String = ""): List<String> {
        val u = url.trim()
        // 没有 md5 就没法验证镜像给的文件，只走原地址（兼容手写的旧 update.json）
        if (md5.isBlank()) return listOf(u).filter { it.startsWith("http") }
        val gh = (listOf(u) + mirrors.map { it.trim() }).firstOrNull { releaseRe.matches(it) }
        val list = mutableListOf<String>()
        if (gh != null) list += domains.mapNotNull { viaDomain(gh, it) }
        list += mirrors.map { it.trim() }
        list += u
        val pf = normPrefix(prefix)
        if (pf.isNotEmpty() && gh != null) list += pf + gh
        return list.filter { it.startsWith("http") }.distinct()
    }

    /** 发布页（签名不符时引导用户去下载正式版）：update.json 的 releaseUrl → 从更新地址推出来的 Release 页 */
    fun releasePage(releaseUrl: String, buildUrls: List<String>): String? {
        val r = releaseUrl.trim()
        if (r.startsWith("https://")) return r
        val repo = repoOf(buildUrls.map { it.trim() }) ?: return null
        return "https://github.com/${repo.owner}/${repo.repo}/releases/latest"
    }

    /**
     * 按顺序尝试，返回第一条成功的（地址, 结果）；都失败返回 null。[block] 抛异常 = 这条失败，换下一条。
     * 取消（协程被取消）不会被当成失败吞掉。
     */
    suspend fun <T> firstWorking(
        urls: List<String>,
        onFail: (url: String, index: Int, e: Exception) -> Unit = { _, _, _ -> },
        block: suspend (String) -> T,
    ): Pair<String, T>? {
        for ((i, u) in urls.withIndex()) {
            try {
                return u to block(u)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                onFail(u, i, e)
            }
        }
        return null
    }
}
