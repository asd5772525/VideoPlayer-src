package com.vplayer.app

import android.app.Application
import com.vplayer.app.book.db.BookDownloadEntity
import com.vplayer.app.book.repo.BookModule
import com.vplayer.app.book.repo.SourceChecker
import com.vplayer.app.book.rule.BookHttp
import com.vplayer.app.book.web.DebugLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * v1.6 联网集成测试（默认跳过；只在沙箱里手动跑：-Pvp.live=true）。
 * 只用两个公有领域图书馆（维基文库、古腾堡计划）和 test/resources/live/ 里的测试书源，不进 App、不进配置。
 * 礼貌访问：串行、每个站点按间隔限速（维基文库 robots 要求 5 秒），UA 写明是测试。
 * 结果写到 build/live/live-results.txt。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class V160LiveTest {
    private val out = StringBuilder()
    private fun rec(s: String) { println("LIVE $s"); out.append(s).append('\n') }

    private fun <T> step(name: String, f: () -> T): T {
        val t0 = System.currentTimeMillis()
        return try { f().also { rec("PASS $name ${System.currentTimeMillis() - t0}ms") } }
        catch (e: Throwable) { rec("FAIL $name ${System.currentTimeMillis() - t0}ms ${e.javaClass.simpleName}: ${e.message?.take(300)}"); throw e }
    }

    /** 沙箱出网要走 HTTPS_PROXY（带认证）；只在测试里用，App 不读这个变量。不打印代理地址 */
    private fun installSandboxProxy() {
        val p = (System.getenv("HTTPS_PROXY") ?: System.getenv("https_proxy"))?.takeIf { it.isNotBlank() }
        val b = okhttp3.OkHttpClient.Builder().connectTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
        if (p != null) {
            val u = java.net.URI(p)
            b.proxy(java.net.Proxy(java.net.Proxy.Type.HTTP, java.net.InetSocketAddress(u.host, if (u.port > 0) u.port else 80)))
            val ui = u.rawUserInfo
            if (ui != null) {
                val user = java.net.URLDecoder.decode(ui.substringBefore(':'), "UTF-8")
                val pass = java.net.URLDecoder.decode(ui.substringAfter(':', ""), "UTF-8")
                val cred = okhttp3.Credentials.basic(user, pass)
                b.proxyAuthenticator { _, resp -> resp.request.newBuilder().header("Proxy-Authorization", cred).build() }
            }
        }
        com.vplayer.app.data.net.Http.installForTest(b.build())
        rec("网络：${if (p != null) "经沙箱代理" else "直连"}")
    }

    @Test fun publicDomainLibraries() {
        assumeTrue("只在 -Pvp.live=true 时运行", System.getProperty("vp.live") == "true")
        installSandboxProxy()
        val last = HashMap<String, Long>()
        BookHttp.beforeRequest = { host ->
            val gap = if (host.endsWith("wikisource.org")) 5_000L else 2_000L
            synchronized(last) {
                val wait = (last[host] ?: 0) + gap - System.currentTimeMillis()
                if (wait > 0) Thread.sleep(wait)
                last[host] = System.currentTimeMillis()
            }
        }
        val ctx = RuntimeEnvironment.getApplication()
        val m = BookModule(ctx, CoroutineScope(SupervisorJob() + Dispatchers.IO), dbName = null) { 1 to false }
        val res = File("build/live").apply { mkdirs() }
        try {
            for ((file, key) in listOf("wikisource.json" to "西遊記", "gutenberg.json" to "Pride and Prejudice")) {
                val json = javaClass.classLoader!!.getResource("live/$file")!!.readText()
                rec("=== $file 关键字「$key」")
                runBlocking { m.sources.importText(json) }
                val e = runBlocking { m.sources.all() }.first { json.contains(it.url) }
                val log = DebugLog()
                val wb = m.sources.webBook(e, log)
                try {
                    val books = step("search") { wb.search(key) }
                    val b = books.firstOrNull { it.name.contains(key, true) } ?: books.first()
                    rec("  -> ${books.size} 本；第一本「${b.name}」作者「${b.author}」 ${b.bookUrl}")
                    assertTrue(b.name.isNotBlank() && b.bookUrl.startsWith("https://"))
                    val info = step("info") { wb.info(b) }
                    rec("  -> 「${info.name}」作者「${info.author}」 目录 ${info.tocUrl}；简介 ${info.intro.take(60).replace('\n', ' ')}")
                    assertTrue("作者", info.author.isNotBlank())
                    val toc = step("toc") { wb.toc(info) }
                    rec("  -> ${toc.size} 章：${toc.take(3).joinToString { it.title }} … ${toc.last().title}")
                    assertTrue(toc.size >= 10)
                    val c = step("content ch1") { wb.content(toc[0], toc.getOrNull(1)?.url) }
                    rec("  -> 第一章 ${c.text.length} 字：${c.text.take(80).replace('\n', ' ')}")
                    assertTrue(c.text.length > 200 && !c.text.contains("<p") && !c.text.contains("<script"))
                    // 加入书架 → 缓存 1–5 章（和 WorkManager 任务同一个下载器）→ 导出 TXT
                    val book = step("add to shelf") { runBlocking { m.repo.addOnline(b, info, toc) } }
                    runBlocking { m.db.downloads().upsert(BookDownloadEntity(book.id, book.title, 0, 4)) }
                    val (done, failed) = step("download ch1-5") { runBlocking { m.downloader.run(book.id) } }
                    rec("  -> 缓存 $done 章，失败 $failed 章")
                    assertTrue(done == 5 && failed == 0)
                    val txt = step("export txt") { ByteArrayOutputStream().also { runBlocking { m.repo.export(m.repo.get(book.id)!!, it, false) } }.toString("UTF-8") }
                    val titles = toc.take(5).map { it.title }
                    rec("  -> TXT ${txt.length} 字，包含前 5 章标题：${titles.all { txt.contains(it) }}")
                    assertTrue(titles.all { txt.contains(it) })
                    File(res, "${file.removeSuffix(".json")}.txt").writeText(txt.take(20_000))
                    // 源检测
                    val r = step("source check") { runBlocking { SourceChecker(m.sources, stepTimeoutMs = 120_000, concurrency = 1).checkOne(e, key) } }
                    rec("  -> 源检测：${r.status.label} ${r.ms}ms ${r.detail}")
                } finally {
                    File(res, "${file.removeSuffix(".json")}-debug.log").writeText(log.asText().take(200_000))
                }
            }
        } finally {
            File(res, "live-results.txt").writeText(out.toString())
            BookHttp.beforeRequest = null
        }
    }
}
