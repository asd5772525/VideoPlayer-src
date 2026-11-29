package com.vplayer.app

import com.vplayer.app.update.ApkDownloader
import com.vplayer.app.update.Mirrors
import com.vplayer.app.update.UpdateLogic
import com.vplayer.app.update.UpdatePolicy
import com.vplayer.app.update.UpdatePolicy.ArchiveInfo
import com.vplayer.app.update.UpdatePolicy.Verdict
import com.vplayer.app.update.UpdateUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** v1.3.1 在线更新：检查频率、「稍后」、安装前校验、主地址选择、版本号、缓存清理（纯逻辑） */
class V131Test {
    private val h = 3600_000L
    private val now = 1_800_000_000_000L

    // ---------------- 检查频率 ----------------
    @Test
    fun autoCheckOnlyAfter24hSinceLastSuccess() {
        assertTrue("从没成功过", UpdatePolicy.shouldAutoCheck(now, 0, 0))
        assertFalse("1 小时前刚成功", UpdatePolicy.shouldAutoCheck(now, now - h, 0))
        assertFalse("23 小时 59 分", UpdatePolicy.shouldAutoCheck(now, now - 24 * h + 60_000, 0))
        assertTrue("满 24 小时", UpdatePolicy.shouldAutoCheck(now, now - 24 * h, 0))
        assertTrue("回到前台，已经 3 天", UpdatePolicy.shouldAutoCheck(now, now - 72 * h, 0))
        // 失败不记录成功时间，但同一进程 15 分钟内不重复请求（来回切前台不会狂刷）
        assertFalse("5 分钟前刚失败过", UpdatePolicy.shouldAutoCheck(now, now - 72 * h, now - 5 * 60_000))
        assertTrue("16 分钟前失败过", UpdatePolicy.shouldAutoCheck(now, now - 72 * h, now - 16 * 60_000))
        assertTrue("系统时间被改回过去：上次成功时间在未来", UpdatePolicy.shouldAutoCheck(now, now + 5 * h, 0))
    }

    // ---------------- 「稍后」 ----------------
    @Test
    fun laterSnoozesThatVersionFor24h() {
        val until = now + UpdatePolicy.DAY_MS
        assertTrue(UpdatePolicy.isSnoozed(10058, false, 10058, until, now + h))
        assertFalse("自动检查不弹", UpdatePolicy.shouldPrompt(false, 10058, false, 10058, until, now + h))
        assertTrue("手动检查总是弹", UpdatePolicy.shouldPrompt(true, 10058, false, 10058, until, now + h))
        assertTrue("强制更新不受「稍后」影响", UpdatePolicy.shouldPrompt(false, 10058, true, 10058, until, now + h))
        assertTrue("出了更新的版本照样弹", UpdatePolicy.shouldPrompt(false, 10059, false, 10058, until, now + h))
        assertTrue("24 小时后再弹", UpdatePolicy.shouldPrompt(false, 10058, false, 10058, until, until))
        assertTrue("没点过稍后", UpdatePolicy.shouldPrompt(false, 10058, false, 0, 0, now))
        assertTrue("时间被改：snoozeUntil 离现在超过 24 小时视为无效", UpdatePolicy.shouldPrompt(false, 10058, false, 10058, now + 30 * 24 * h, now))
    }

    // ---------------- 安装前校验 ----------------
    private val rel = "02e48249aaaa0000000000000000000000000000000000000000000000fa98"
    private val dbg = "1234567890abcdef1234567890abcdef1234567890abcdef1234567890abcdef"

    @Test
    fun verifyApkPackageVersionSignature() {
        val pkg = "com.vplayer.app"
        val ok = ArchiveInfo(pkg, 10058, setOf(rel))
        assertEquals(Verdict.OK, UpdatePolicy.verifyApk(pkg, 108, setOf(rel), ok))
        assertEquals(Verdict.OK, UpdatePolicy.verifyApk(pkg, 171, setOf(rel.uppercase()), ok))   // 大小写无关
        assertEquals(Verdict.UNREADABLE, UpdatePolicy.verifyApk(pkg, 108, setOf(rel), null))
        assertEquals(Verdict.WRONG_PACKAGE, UpdatePolicy.verifyApk("$pkg.debug", 170, setOf(dbg), ok))
        // 本机装的是 debug 签名的同包名测试版 → 签名不符（不要让系统安装器报看不懂的错）
        assertEquals(Verdict.SIGNATURE_MISMATCH, UpdatePolicy.verifyApk(pkg, 170, setOf(dbg), ok))
        assertEquals(Verdict.NOT_NEWER, UpdatePolicy.verifyApk(pkg, 10058, setOf(rel), ok))
        assertEquals(Verdict.NOT_NEWER, UpdatePolicy.verifyApk(pkg, 10060, setOf(rel), ok))
        // 签名轮换：新包的证书历史里包含当前证书 → 通过
        assertEquals(Verdict.OK, UpdatePolicy.verifyApk(pkg, 108, setOf(rel), ok.copy(certs = setOf("ffee", rel))))
        // 个别系统读不出压缩包签名 / 本机签名：跳过比对，交给系统安装器
        assertEquals(Verdict.OK, UpdatePolicy.verifyApk(pkg, 108, setOf(rel), ok.copy(certs = emptySet())))
        assertEquals(Verdict.OK, UpdatePolicy.verifyApk(pkg, 108, emptySet(), ok))
        // 签名检查先于版本检查：debug 版 + 旧版本号也提示签名问题
        assertEquals(Verdict.SIGNATURE_MISMATCH, UpdatePolicy.verifyApk(pkg, 20000, setOf(dbg), ok))
    }

    @Test
    fun verdictMessagesInChinese() {
        assertEquals("安装包签名与当前 App 不同（可能装的是测试版/debug 版），请卸载后重新安装正式版",
            UpdatePolicy.verdictMessage(Verdict.SIGNATURE_MISMATCH))
        val a = ArchiveInfo("com.vplayer.app", 10058, emptySet())
        assertTrue(UpdatePolicy.verdictMessage(Verdict.WRONG_PACKAGE, "com.vplayer.app.debug", a).contains("调试版"))
        assertTrue(UpdatePolicy.verdictMessage(Verdict.NOT_NEWER, "com.vplayer.app", a, 10060).contains("10058"))
        assertEquals("", UpdatePolicy.verdictMessage(Verdict.OK))
    }

    @Test
    fun releasePageFallsBackToRepoLatest() {
        val build = listOf("https://fastly.jsdelivr.net/gh/demo/VideoPlayer@main/update.json")
        assertEquals("https://github.com/demo/VideoPlayer/releases/tag/v1.3.1.58",
            Mirrors.releasePage("https://github.com/demo/VideoPlayer/releases/tag/v1.3.1.58", build))
        assertEquals("https://github.com/demo/VideoPlayer/releases/latest", Mirrors.releasePage("", build))
        assertNull(Mirrors.releasePage("", listOf("")))
    }

    // ---------------- 主地址选择（v1.3.1 update.json） ----------------
    private val sample = """{
      "versionCode": 10058, "versionName": "1.3.1.58",
      "apkUrl": "https://fastly.jsdelivr.net/gh/demo/VideoPlayer@dist/VideoPlayer-v1.3.1.58-universal.apk",
      "md5": "0123456789abcdef0123456789abcdef", "size": "3.0 MB", "changelog": ["x"], "force": false,
      "apks": {
        "arm64-v8a": {"url": "https://fastly.jsdelivr.net/gh/demo/VideoPlayer@dist/VideoPlayer-v1.3.1.58-arm64-v8a.apk",
          "md5": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", "size": "8.8 MB", "route": "jsdelivr",
          "mirrors": ["https://fastly.jsdelivr.net/gh/demo/VideoPlayer@dist/VideoPlayer-v1.3.1.58-arm64-v8a.apk",
                      "https://cdn.jsdelivr.net/gh/demo/VideoPlayer@dist/VideoPlayer-v1.3.1.58-arm64-v8a.apk",
                      "https://gcore.jsdelivr.net/gh/demo/VideoPlayer@dist/VideoPlayer-v1.3.1.58-arm64-v8a.apk",
                      "https://github.com/demo/VideoPlayer/releases/download/v1.3.1.58/VideoPlayer-v1.3.1.58-arm64-v8a.apk"]},
        "universal": {"url": "https://github.com/demo/VideoPlayer/releases/download/v1.3.1.58/VideoPlayer-v1.3.1.58-universal.apk",
          "md5": "0123456789abcdef0123456789abcdef", "size": "20.9 MB", "route": "github",
          "mirrors": ["https://github.com/demo/VideoPlayer/releases/download/v1.3.1.58/VideoPlayer-v1.3.1.58-universal.apk"]}
      },
      "mirrors": [], "releaseUrl": "https://github.com/demo/VideoPlayer/releases/tag/v1.3.1.58"
    }"""

    @Test
    fun primaryUrlFromCiIsTriedFirstAndGithubStaysAsFallback() {
        val info = UpdateLogic.parse(sample)
        assertEquals("https://github.com/demo/VideoPlayer/releases/tag/v1.3.1.58", info.releaseUrl)
        // 旧版 r8 App 只读 apks[abi].url：拿到的就是 jsDelivr 主地址
        val p = UpdateLogic.pickApk(info, listOf("arm64-v8a", "armeabi-v7a"))
        assertEquals("arm64-v8a", p.abi)
        assertTrue(p.url.startsWith("https://fastly.jsdelivr.net/"))
        val routes = Mirrors.apkRoutes(p.url, p.md5, p.mirrors)
        assertEquals(4, routes.size)
        assertEquals(p.url, routes.first())
        assertTrue(routes.last().startsWith("https://github.com/"))
        // 设置里的自有域名：从列表里找出 GitHub Release 地址再换域名，排最前；加速前缀接在 GitHub 地址前，排最后
        val r2 = Mirrors.apkRoutes(p.url, p.md5, p.mirrors, listOf("https://gh.example.com"), "https://ghproxy.example/")
        assertEquals("https://gh.example.com/releases/download/v1.3.1.58/VideoPlayer-v1.3.1.58-arm64-v8a.apk", r2.first())
        assertEquals("https://ghproxy.example/https://github.com/demo/VideoPlayer/releases/download/v1.3.1.58/VideoPlayer-v1.3.1.58-arm64-v8a.apk", r2.last())
        assertEquals(6, r2.size)
        assertEquals(r2.distinct(), r2)
        // CI 已经把自有域名写进 mirrors 时，设置里填同一个域名不会重复
        val withDom = listOf("https://gh.example.com/releases/download/v1.3.1.58/VideoPlayer-v1.3.1.58-arm64-v8a.apk") + p.mirrors
        assertEquals(5, Mirrors.apkRoutes(withDom.first(), p.md5, withDom, listOf("https://gh.example.com")).size)
        // x86（没有分包）→ 通用包，主地址 GitHub
        val u = UpdateLogic.pickApk(info, listOf("x86"))
        assertEquals("universal", u.abi)
        assertEquals(info.apkUrl, u.url)
        // 没有 md5：只走主地址
        assertEquals(listOf(p.url), Mirrors.apkRoutes(p.url, "", p.mirrors, listOf("https://gh.example.com")))
    }

    // ---------------- 版本号 ----------------
    @Test
    fun versionCodeIsMonotonicAndAboveOldBuilds() {
        val ci = { run: Int -> 10000 + run }   // build.yml：VCODE = 10000 + github.run_number
        assertTrue("CI 第 1 次运行也大于 r8(108) 和本地调试包 160 / 170", ci(1) > maxOf(108, 160, 170, 180, BuildConfig.VERSION_CODE))
        assertTrue(ci(58) > ci(57))
        assertTrue("本地默认 versionCode 小于任何 CI 版本", BuildConfig.VERSION_CODE < ci(1))
        // 基础版本号只在 gradle.properties 里写一次，gradle 默认 versionName 就是它
        val props = File("../gradle.properties").takeIf { it.exists() } ?: File("gradle.properties")
        val base = Regex("(?m)^appVersionName=(\\d+\\.\\d+\\.\\d+)\\s*$").find(props.readText())?.groupValues?.get(1)
        assertTrue("基础版本号是 x.y.z 且 ≥ 1.3.1", base != null && base >= "1.3.1")
        assertTrue(BuildConfig.VERSION_NAME == base || BuildConfig.VERSION_NAME.startsWith("$base."))
        val vname = "$base.57"   // CI：appVersionName.run_number
        assertTrue(vname.matches(Regex("\\d+\\.\\d+\\.\\d+\\.\\d+")))
    }

    // ---------------- 缓存清理 ----------------
    @Test
    fun staleApksAreDeleted() {
        val names = listOf(
            "update-158-arm64-v8a.apk", "update-170-universal.apk", "update-10057-arm64-v8a-aaaaaaaa.apk",
            "update-10058-arm64-v8a-bbbbbbbb.apk", "update-10058-arm64-v8a-bbbbbbbb.apk.part", "junk.tmp",
        )
        // 启动时（没有下载目标）：只删已安装 / 更旧的版本
        assertEquals(listOf("update-158-arm64-v8a.apk", "update-170-universal.apk"), UpdatePolicy.staleFiles(names, 171))
        // 下载 10058：其它版本、认不出的文件都删，保留本次的 .apk / .part
        val keep = setOf("update-10058-arm64-v8a-bbbbbbbb.apk", "update-10058-arm64-v8a-bbbbbbbb.apk.part")
        assertEquals(listOf("update-158-arm64-v8a.apk", "update-170-universal.apk", "update-10057-arm64-v8a-aaaaaaaa.apk", "junk.tmp"),
            UpdatePolicy.staleFiles(names, 171, 10058, keep))
        // 装上 10058 之后：它也成了旧包
        assertTrue("update-10058-arm64-v8a-bbbbbbbb.apk" in UpdatePolicy.staleFiles(names, 10058))
        assertEquals("update-10058-arm64-v8a-bbbbbbbb.apk", UpdatePolicy.apkFileName(10058, "arm64-v8a", "bbbbbbbbcccc"))
        assertEquals("update-10058-universal.apk", UpdatePolicy.apkFileName(10058, "universal", ""))
    }

    // ---------------- 文案 / 解析 ----------------
    @Test
    fun progressTextAndContentRange() {
        assertEquals("下载中 50%（1.0 MB / 2.0 MB）", UpdatePolicy.progressText(1048576, 2097152))
        assertEquals("下载中 已下载 3.5 MB", UpdatePolicy.progressText(3670016, -1))
        assertEquals(-1f, UpdatePolicy.fraction(10, -1))
        assertEquals(0.25f, UpdatePolicy.fraction(1, 4))
        assertEquals(ApkDownloader.ContentRange(100, 199, 1000), ApkDownloader.parseContentRange("bytes 100-199/1000"))
        assertEquals(ApkDownloader.ContentRange(100, 199, -1), ApkDownloader.parseContentRange("bytes 100-199/*"))
        assertEquals(ApkDownloader.ContentRange(-1, -1, 1000), ApkDownloader.parseContentRange("bytes */1000"))
        assertNull(ApkDownloader.parseContentRange("items 1-2/3"))
        assertEquals("jsDelivr（fastly）", UpdatePolicy.routeLabel("https://fastly.jsdelivr.net/gh/a/b@main/update.json"))
        assertEquals("GitHub", UpdatePolicy.routeLabel("https://github.com/a/b/releases/latest/download/update.json"))
        assertEquals("gh.example.com", UpdatePolicy.routeLabel("https://gh.example.com/update.json"))
        assertTrue(UpdateUi.lastCheckLine(0, "").contains("还没有成功检查过"))
        val line = UpdateUi.lastCheckLine(now - 2 * h, "https://raw.githubusercontent.com/a/b/main/update.json", now)
        assertTrue(line, line.contains("2 小时前") && line.contains("来源 GitHub raw"))
    }
}
