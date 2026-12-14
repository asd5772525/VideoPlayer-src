package com.vplayer.app

import com.vplayer.app.book.rule.JsonPath
import com.vplayer.app.book.source.SourceLint
import com.vplayer.app.data.config.PlayerDefaults
import com.vplayer.app.data.prefs.settingsFrom
import com.vplayer.app.update.UpdateLogic
import com.vplayer.app.util.ErrorLog
import com.vplayer.app.util.LogBatch
import com.vplayer.app.util.LogMask
import com.vplayer.app.util.LogUploader
import com.vplayer.app.util.UploadStateStore
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** v1.6.1 报错日志（打码、合并、分批上传、崩溃记录、默认关）、书源格式检查、单 arm64 包的在线更新兼容 */
class V161Test {
    private lateinit var dir: File
    private var now = 1_700_000_000_000L

    @Before fun setUp() {
        dir = Files.createTempDirectory("v161").toFile()
        ErrorLog.resetForTest(File(dir, "logs"))
        ErrorLog.env = { ErrorLog.EnvInfo("1.6.1", 194, "Test Phone", 34, "arm64-v8a") }
        ErrorLog.clock = { now }
        ErrorLog.onRecorded = null
    }

    @After fun tearDown() { ErrorLog.resetForTest(null); ErrorLog.clock = { System.currentTimeMillis() }; dir.deleteRecursively() }

    @Test fun maskHidesHostsTokensCookiesHeaders() {
        val raw = """播放失败 url=https://user:pw@media.your-api.example:8443/path/a.m3u8?token=abc123&ep=2&sign=zz
            |Cookie: sid=secret-cookie
            |Authorization: Bearer ghp_abcdefghijklmnopqrstuvwxyz0123456789
            |{"headers":{"Referer":"https://your-api.example/"},"name":"x"} http://10.0.0.5/x""".trimMargin()
        val m = LogMask.mask(raw)
        assertFalse(m, m.contains("your-api.example"))
        assertFalse(m.contains("user:pw"))
        assertFalse(m.contains("abc123")); assertFalse(m.contains("zz&") || m.endsWith("sign=zz"))
        assertFalse(m.contains("secret-cookie"))
        assertFalse(m.contains("ghp_"))
        assertFalse(m.contains("Referer"))
        assertFalse(m.contains("10.0.0.5"))
        assertTrue(m, m.contains("https://***.example:8443/path/a.m3u8?token=***&ep=2&sign=***"))
        assertTrue(m.contains("http://***.***/x"))
    }

    @Test fun recordWritesFileWithDeviceAndGroupsBySignature() {
        repeat(3) { i -> now += 1000; ErrorLog.record(ErrorLog.Cat.PLAYER, "播放失败 code ${4000 + i}", boom(), "播放 line=1 url=https://your-api.example/a.m3u8") }
        now += 1000; ErrorLog.record(ErrorLog.Cat.DOWNLOAD, "下载失败", IllegalStateException("disk"))
        val f = File(dir, "logs/errors.jsonl")
        assertTrue(f.exists()); assertEquals(4, f.readLines().size)
        val e = ErrorLog.entries().first()
        assertEquals("1.6.1", e.ver); assertEquals(194, e.code); assertEquals("Test Phone", e.model); assertEquals(34, e.sdk); assertEquals("arm64-v8a", e.abi)
        val groups = ErrorLog.groups()
        assertEquals(2, groups.size)
        val p = groups.first { it.latest.cat == "player" }
        assertEquals("同一堆栈（消息里数字不同）合并计数", 3, p.count)
        assertFalse(p.latest.step.contains("your-api.example"))
        assertTrue(ErrorLog.formatAll().contains("共 3 次"))
        // 清空
        ErrorLog.clear(); assertEquals(0, ErrorLog.entries().size)
    }

    @Test fun crashHandlerWritesSynchronously() {
        val t = Thread({}, "worker-7")
        ErrorLog.recordCrash(t, RuntimeException("崩了"))
        val e = ErrorLog.entries().single()
        assertEquals("crash", e.cat); assertTrue(e.stack.contains("RuntimeException")); assertEquals("线程 worker-7", e.step)
    }

    @Test fun rotationKeepsOneOldFile() {
        val big = "x".repeat(7000)
        repeat(80) { now += 1; ErrorLog.record(ErrorLog.Cat.OTHER, "m$it", RuntimeException(big)) }
        assertTrue(File(dir, "logs/errors.1.jsonl").exists())
        assertTrue(File(dir, "logs/errors.jsonl").length() <= ErrorLog.MAX_FILE + 10_000)
    }

    @Test fun batchDedupesAndCaps() {
        repeat(5) { now += 10; ErrorLog.record(ErrorLog.Cat.PLAYER, "same", boom()) }
        // 消息里的数字会被签名忽略，所以用不同长度的字母区分
        repeat(120) { i -> now += 10; ErrorLog.record(ErrorLog.Cat.BOOK, "uniq " + "x".repeat(i + 1), null) }
        val env = ErrorLog.env()
        val b = LogBatch.next(ErrorLog.entries(), emptyList(), 0, 0, env)!!
        val p = Json.parseToJsonElement(b.body).jsonObject
        val items = p["entries"]!!.jsonArray
        assertTrue(items.size <= LogBatch.MAX_GROUPS)
        assertTrue(b.body.toByteArray().size <= LogBatch.MAX_BYTES)
        assertEquals(5, items.first { it.jsonObject["msg"]!!.jsonPrimitive.content == "same" }.jsonObject["count"]!!.jsonPrimitive.int)
        // 下一批从上一批结束处继续，最后没有新内容
        var since = b.entriesUpTo; var n = items.size; var guard = 0
        while (true) { val nb = LogBatch.next(ErrorLog.entries(), emptyList(), since, 0, env) ?: break; n += nb.groups; since = nb.entriesUpTo; if (++guard > 10) break }
        assertEquals(121, n)
        assertEquals(30_000L, LogBatch.backoffMs(0)); assertEquals(60_000L, LogBatch.backoffMs(1)); assertEquals(6 * 3600_000L, LogBatch.backoffMs(20))
    }

    @Test fun uploadAgainstMockServer() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            repeat(3) { now += 10; ErrorLog.record(ErrorLog.Cat.PLAYER, "p", boom()) }
            ErrorLog.recordCheck("https://your-api.example/a", "测试源", "check", "toc", false, "目录失败", 1200, "HTTP 500")
            val store = UploadStateStore(File(dir, "logs/upload.json"))
            val domain = server.url("/").toString().trimEnd('/')
            val up = LogUploader({ OkHttpClient() }, { domain }, store, clock = { now })
            // 1) 5xx → 重试，不推进
            server.enqueue(MockResponse().setResponseCode(502))
            assertTrue(up.uploadOnce() is LogUploader.Result.Retry)
            assertEquals(0L, store.get().upTo); assertEquals(1, store.get().fails)
            // 2) 成功：合并成 1 组 count=3，检测结果带书源哈希，不带地址
            server.enqueue(MockResponse().setBody("""{"ok":true}"""))
            val ok = up.uploadOnce()
            assertTrue(ok.toString(), ok is LogUploader.Result.Ok)
            server.takeRequest(); val req = server.takeRequest()
            assertEquals("/api/logs", req.path)
            assertEquals(null, req.getHeader("Cookie")); assertEquals(null, req.getHeader("Authorization"))
            val body = req.body.readUtf8()
            val p = Json.parseToJsonElement(body).jsonObject
            assertEquals(1, p["entries"]!!.jsonArray.size)
            assertEquals(3, p["entries"]!!.jsonArray[0].jsonObject["count"]!!.jsonPrimitive.int)
            assertEquals(ErrorLog.sourceHash("https://your-api.example/a"), p["checks"]!!.jsonArray[0].jsonObject["h"]!!.jsonPrimitive.content)
            assertEquals("9ed8d6540ce7", ErrorLog.sourceHash(" https://your-api.example/a "))
            assertFalse(body.contains("your-api.example"))
            // 3) 没有新内容 → 不发请求
            assertEquals(LogUploader.Result.Nothing, up.uploadOnce())
            assertEquals(2, server.requestCount)
            // 4) Worker 没绑 KV → 停止，不重试
            now += 10; ErrorLog.record(ErrorLog.Cat.CONFIG, "c", null)
            server.enqueue(MockResponse().setResponseCode(503).setBody("""{"code":"no_kv","message":"未配置日志存储"}"""))
            val r = up.uploadOnce()
            assertTrue(r is LogUploader.Result.Stop && r.msg.contains("未配置日志存储"))
            // 5) 没有加速域名 → 不上传
            assertTrue(LogUploader({ OkHttpClient() }, { "" }, store).uploadOnce() is LogUploader.Result.Stop)
            assertEquals("https://gh.example.com/api/logs", LogUploader.endpoint("https://gh.example.com/"))
        } finally { server.shutdown() }
    }

    @Test fun uploadSettingDefaultsOff() {
        val s = settingsFrom(androidx.datastore.preferences.core.emptyPreferences(), PlayerDefaults())
        assertFalse(s.uploadErrorLogs)
        assertFalse(com.vplayer.app.data.prefs.AppSettings().uploadErrorLogs)
    }

    @Test fun sourceLintMatchesSharedFixture() {
        val text = javaClass.classLoader!!.getResource("v161/lint-sources.json")!!.readText()
        val cases = (JsonPath.parse(text) as JsonObject)["cases"]!!.jsonArray
        assertEquals(listOf("allinone", "webview", "login", "audio", "file", "pagelist"), SourceLint.FEATURES.keys.toList())
        cases.forEach { c ->
            val src = c.jsonObject["source"]!!.jsonObject
            val ex = c.jsonObject["expect"]!!.jsonObject
            val name = src["bookSourceName"]?.jsonPrimitive?.content ?: "?"
            assertEquals(name, ex["issues"]!!.jsonArray.map { it.jsonPrimitive.content }.sorted(), SourceLint.lint(src).map { it.code }.distinct().sorted())
            assertEquals(name, ex["kind"]!!.jsonPrimitive.content, SourceLint.kind(src))
            assertEquals(name, ex["missing"]!!.jsonArray.map { it.jsonPrimitive.content }, SourceLint.missing(src))
        }
    }

    /** v1.6.1 只发一个 arm64-v8a 包：CI 把所有 ABI 键和 universal 都指向它，旧版（v1.3.1 起 pickApk 没变过）和新版都能找到 */
    @Test fun singleArm64UpdateJsonServesOldAndNewInstalls() {
        val url = "https://github.com/o/r/releases/download/v1.6.1.30/VideoPlayer-v1.6.1.30-arm64-v8a.apk"
        val v = """{"url":"$url","md5":"abc","size":"10.3 MB","mirrors":["$url"],"route":"github"}"""
        val body = """{"versionCode":10030,"versionName":"1.6.1.30","apkUrl":"$url","size":"10.3 MB","md5":"abc","changelog":["x"],"force":false,
            |"apks":{"arm64-v8a":$v,"armeabi-v7a":$v,"x86_64":$v,"universal":$v},"mirrors":["$url"],"releaseUrl":"https://github.com/o/r/releases/tag/v1.6.1.30"}""".trimMargin()
        val info = UpdateLogic.parse(body)
        for (abis in listOf(listOf("arm64-v8a", "armeabi-v7a", "armeabi"), listOf("armeabi-v7a", "armeabi"), listOf("x86_64", "x86"), emptyList())) {
            val pick = UpdateLogic.pickApk(info, abis)
            assertEquals(abis.toString(), url, pick.url); assertEquals("abc", pick.md5)
        }
        // 旧格式（r8 时代只认顶层 apkUrl）
        assertEquals(url, UpdateLogic.parse("""{"versionCode":10030,"apkUrl":"$url","md5":"abc"}""").let { UpdateLogic.pickApk(it, listOf("arm64-v8a")).url })
        assertNotNull(UpdateLogic.pickApk(UpdateLogic.parse("""{"versionCode":1,"apks":{"universal":$v}}"""), listOf("arm64-v8a")).url.takeIf { it == url })
    }

    private fun boom(): Throwable = try { throw IllegalStateException("boom ${System.nanoTime()}") } catch (e: Throwable) { e }
}
