package com.vplayer.app

import com.vplayer.app.data.net.Http
import com.vplayer.app.data.net.await
import com.vplayer.app.data.net.getString
import com.vplayer.app.update.Mirrors
import com.vplayer.app.update.UpdateLogic
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/**
 * v1.3 镜像选择与回退的端到端测试（本地模拟服务器 sim/mock/mock_maccms.py，MOCK_BASE 未设置时跳过）：
 * update.json：连不上的端口 → 503 → 成功；安装包：503 → md5 不符 → 正确的文件。
 */
class V13MockTest {
    private val base = System.getProperty("mock.base").orEmpty().trimEnd('/')
    private val client = OkHttpClient.Builder().connectTimeout(4, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).build()

    @Test
    fun updateJsonAndApkFallBackThroughMirrors() = runBlocking {
        assumeTrue("MOCK_BASE not set", MockServerTest.reachable())
        Http.installForTest(client)
        val failed = mutableListOf<Int>()
        val urls = listOf("http://127.0.0.1:9/update.json", "$base/dead/update.json", "$base/update.json")
        val t0 = System.currentTimeMillis()
        val got = Mirrors.firstWorking(urls, onFail = { _, i, _ -> failed += i }) { u -> UpdateLogic.parse(client.getString(u)) }!!
        assertEquals("$base/update.json", got.first)
        assertEquals(listOf(0, 1), failed)
        assertTrue("连不上的地址要很快放弃", System.currentTimeMillis() - t0 < 8_000)
        val info = got.second
        assertTrue(info.md5.matches(Regex("[0-9a-f]{32}")))

        val pick = UpdateLogic.pickApk(info.copy(mirrors = listOf("$base/dead/app.apk", "$base/media/sample.mp4")), listOf("arm64-v8a"))
        val routes = Mirrors.apkRoutes(pick.url, pick.md5, pick.mirrors)
        assertEquals(listOf("$base/dead/app.apk", "$base/media/sample.mp4", "$base/media/app-update.apk"), routes)
        val file = File(Files.createTempDirectory("upd").toFile(), "u.apk")
        val reasons = mutableListOf<String>()
        val ok = Mirrors.firstWorking(routes, onFail = { _, _, e -> file.delete(); reasons += e.message.orEmpty() }) { u ->
            client.newCall(Request.Builder().url(u).build()).await().use { r ->
                if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
                file.outputStream().use { out -> r.body!!.byteStream().copyTo(out) }
            }
            if (!UpdateLogic.md5Matches(file, pick.md5)) throw IOException("MD5 校验失败")
            u
        }!!
        assertEquals("$base/media/app-update.apk", ok.first)
        assertEquals(listOf("HTTP 503", "MD5 校验失败"), reasons)    // 镜像给错文件也会被 md5 拦下
        assertTrue(UpdateLogic.md5Matches(file, info.md5))
    }
}
