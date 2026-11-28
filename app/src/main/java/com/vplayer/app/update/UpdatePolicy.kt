package com.vplayer.app.update

import java.util.Locale

/** v1.3.1 在线更新的纯逻辑（检查频率、「稍后」、安装包校验、缓存清理、文案），全部可单元测试 */
object UpdatePolicy {
    const val DAY_MS = 24 * 3600_000L
    /** 自动检查失败后，至少隔这么久才会在回到前台时再试（避免每次切回来都请求） */
    const val RETRY_AFTER_FAIL_MS = 15 * 60_000L

    /**
     * 自动检查（启动 / 回到前台）：距上次**成功**检查满 24 小时才检查；
     * 失败不记录成功时间（下次还会试），但同一进程里 15 分钟内不重复尝试。
     */
    fun shouldAutoCheck(now: Long, lastSuccess: Long, lastAttempt: Long): Boolean =
        (now - lastSuccess >= DAY_MS || lastSuccess > now) && now - lastAttempt >= RETRY_AFTER_FAIL_MS

    /** 「稍后」：同一个 versionCode 24 小时内不再自动弹；手动检查和强制更新不受影响 */
    fun isSnoozed(versionCode: Int, force: Boolean, snoozeCode: Int, snoozeUntil: Long, now: Long): Boolean =
        !force && snoozeCode == versionCode && now < snoozeUntil && snoozeUntil - now <= DAY_MS

    /** 自动检查发现新版本时要不要弹窗 */
    fun shouldPrompt(manual: Boolean, versionCode: Int, force: Boolean, snoozeCode: Int, snoozeUntil: Long, now: Long): Boolean =
        manual || !isSnoozed(versionCode, force, snoozeCode, snoozeUntil, now)

    // ---------------- 安装前校验 ----------------

    /** 从下载的 APK 读出来的信息（PackageManager.getPackageArchiveInfo）；certs 是签名证书的 SHA-256（十六进制） */
    data class ArchiveInfo(val packageName: String, val versionCode: Long, val certs: Set<String>)

    enum class Verdict { OK, UNREADABLE, WRONG_PACKAGE, SIGNATURE_MISMATCH, NOT_NEWER }

    const val MSG_SIGNATURE = "安装包签名与当前 App 不同（可能装的是测试版/debug 版），请卸载后重新安装正式版"

    /**
     * @param installedCerts 当前 App 的签名证书（含轮换历史）；读不到时为空，跳过签名比对（交给系统安装器把关）
     * archive.certs 为空（个别系统读不出压缩包签名）同样跳过签名比对
     */
    fun verifyApk(expectedPackage: String, currentVersionCode: Long, installedCerts: Set<String>, archive: ArchiveInfo?): Verdict {
        if (archive == null) return Verdict.UNREADABLE
        if (archive.packageName != expectedPackage) return Verdict.WRONG_PACKAGE
        val a = archive.certs.map { it.lowercase(Locale.ROOT) }.toSet()
        val i = installedCerts.map { it.lowercase(Locale.ROOT) }.toSet()
        if (a.isNotEmpty() && i.isNotEmpty() && a.intersect(i).isEmpty()) return Verdict.SIGNATURE_MISMATCH
        if (archive.versionCode <= currentVersionCode) return Verdict.NOT_NEWER
        return Verdict.OK
    }

    fun verdictMessage(v: Verdict, expectedPackage: String = "", archive: ArchiveInfo? = null, currentVersionCode: Long = 0): String = when (v) {
        Verdict.OK -> ""
        Verdict.UNREADABLE -> "安装包无法解析，可能下载不完整或已损坏，请重新下载"
        Verdict.WRONG_PACKAGE -> "安装包（${archive?.packageName}）与当前 App（$expectedPackage）不是同一个应用" +
            if (expectedPackage.endsWith(".debug")) "：当前是调试版，请直接安装正式版" else ""
        Verdict.SIGNATURE_MISMATCH -> MSG_SIGNATURE
        Verdict.NOT_NEWER -> "安装包版本（${archive?.versionCode}）不比当前版本（$currentVersionCode）新，无需安装"
    }

    // ---------------- 缓存文件 ----------------

    /** 下载缓存文件名：update-<versionCode>-<abi>-<md5 前 8 位>.apk（.part 是未下完的） */
    fun apkFileName(versionCode: Int, abi: String, md5: String): String =
        "update-$versionCode-${abi.replace(Regex("[^A-Za-z0-9_.-]"), "_")}" + (md5.take(8).takeIf { it.isNotEmpty() }?.let { "-$it" } ?: "") + ".apk"

    private val nameRe = Regex("^update-(\\d+)-.*\\.apk(\\.part)?$")

    /**
     * 要删除的旧安装包：
     * - 不是本次要下载 / 已下载的文件（[keep]），且
     * - 版本号 ≤ 当前已安装版本（已经装上了或更旧），或者不是 [targetCode] 的（下载新版本时，其它版本的包都没用了）
     * 认不出的文件（不是 update-*.apk）在下载新版本时也删掉。
     */
    fun staleFiles(names: List<String>, currentVersionCode: Int, targetCode: Int? = null, keep: Set<String> = emptySet()): List<String> =
        names.filter { n ->
            if (n in keep) return@filter false
            val code = nameRe.find(n)?.groupValues?.get(1)?.toIntOrNull()
            when {
                code == null -> targetCode != null
                code <= currentVersionCode -> true
                targetCode != null -> code != targetCode
                else -> false
            }
        }

    // ---------------- 文案 ----------------

    fun mb(bytes: Long): String = String.format(Locale.ROOT, "%.1f MB", bytes / 1048576.0)

    /** 进度文字：总长度已知显示百分比，未知显示已下载 MB */
    fun progressText(read: Long, total: Long): String =
        if (total > 0) "下载中 ${(read * 100 / total).coerceIn(0, 100)}%（${mb(read)} / ${mb(total)}）" else "下载中 已下载 ${mb(read)}"

    /** 进度（0..1），总长度未知返回 -1 */
    fun fraction(read: Long, total: Long): Float = if (total > 0) (read.toFloat() / total).coerceIn(0f, 1f) else -1f

    /** 路线的简短名字（给用户看）：jsDelivr / GitHub / 自有域名主机名 */
    fun routeLabel(url: String): String {
        val host = Regex("^https?://([^/:]+)").find(url.trim())?.groupValues?.get(1)?.lowercase(Locale.ROOT) ?: return url.take(40)
        return when {
            host.endsWith("jsdelivr.net") -> "jsDelivr（${host.substringBefore('.')}）"
            host == "raw.githubusercontent.com" -> "GitHub raw"
            host == "github.com" -> "GitHub"
            host.endsWith(".github.io") -> "GitHub Pages"
            else -> host
        }
    }
}

/** 「我的 → 检查更新」副标题：上次成功检查时间 + 成功的来源 */
object UpdateUi {
    fun lastCheckLine(lastSuccess: Long, sourceUrl: String, now: Long = System.currentTimeMillis()): String {
        if (lastSuccess <= 0) return "还没有成功检查过 · 每天自动检查一次"
        val t = java.text.SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(java.util.Date(lastSuccess))
        val ago = when (val m = (now - lastSuccess) / 60_000) {
            in Long.MIN_VALUE..0 -> "刚刚"
            in 1..59 -> "${m} 分钟前"
            in 60..(24 * 60 - 1) -> "${m / 60} 小时前"
            else -> "${m / (24 * 60)} 天前"
        }
        val src = if (sourceUrl.isNotBlank()) " · 来源 ${UpdatePolicy.routeLabel(sourceUrl)}" else ""
        return "上次检查 $t（$ago）$src"
    }
}
