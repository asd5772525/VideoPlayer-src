package com.vplayer.app

import com.vplayer.app.util.Branding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * v1.5：应用名称 / 图标（编译时）。
 * - 名称规则与回退（App 的 Branding、CI 的 scripts/branding.py 必须一致）
 * - CI 图标生成脚本：在样例图上真跑一遍，检查每个密度的文件都在、尺寸正确
 * - 默认图标资源、界面文案里没有 emoji / 感叹号 / 「温馨提示」
 */
class V15Test {
    private val repo: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "scripts/branding.py").isFile }
    private val script = File(repo, "scripts/branding.py")

    // ---------------- 名称 ----------------

    @Test
    fun labelResolutionAndFallback() {
        assertEquals("GH影视", Branding.DEFAULT_NAME)
        assertEquals("GH影视", Branding.resolveLabel(null, null))
        assertEquals("GH影视", Branding.resolveLabel("", "   "))
        assertEquals("星河影院", Branding.resolveLabel(null, "  星河影院 "))
        // Gradle 参数优先于 config.json
        assertEquals("CI 名称", Branding.resolveLabel("CI 名称", "星河影院"))
        assertEquals("星河影院", Branding.resolveLabel("  ", "星河影院"))
        // 不合法 → 默认名（不会把坏名字编进去）
        assertEquals("GH影视", Branding.resolveLabel(null, "a".repeat(21)))
        assertEquals("GH影视", Branding.resolveLabel("bad<name>", "星河影院"))
        // 显示名：资源为空时兜底
        assertEquals("GH影视", Branding.displayName(""))
        assertEquals("GH影视", Branding.displayName(null))
        assertEquals("星河", Branding.displayName(" 星河 "))
    }

    @Test
    fun nameValidation() {
        assertNull(Branding.validateName("GH影视"))
        assertNull(Branding.validateName("a".repeat(20)))
        assertNull(Branding.validateName("影".repeat(20)))
        assertNull(Branding.validateName("Movie Box 2"))
        assertNull(Branding.validateName("  前后空白会去掉  "))
        // 1–20 个字（按码点：emoji / 生僻字算 1 个）
        assertNotNull(Branding.validateName(""))
        assertNotNull(Branding.validateName("   "))
        assertNotNull(Branding.validateName(null))
        assertNotNull(Branding.validateName("a".repeat(21)))
        assertNull(Branding.validateName("\uD83C\uDFAC".repeat(20)))         // 20 个码点，40 个 UTF-16 单元
        assertNotNull(Branding.validateName("\uD83C\uDFAC".repeat(21)))
        // 控制字符 / 换行 / 会破坏 XML 或命令行的字符 / 资源引用前缀
        for (bad in listOf("a\nb", "a\tb", "a\u0000", "a\u2028b", "<b>", "a\"b", "a\\b", "a`b", "a\$b", "a&b", "a'b", "@string/x", "?attr")) {
            assertNotNull("应拒绝：$bad", Branding.validateName(bad))
        }
        assertTrue(Branding.validateName("a".repeat(21))!!.contains("20"))
    }

    @Test
    fun configParsing() {
        assertEquals("星河", Branding.appNameFromConfig("""{"configVersion":1,"appName":"星河","sources":[]}"""))
        assertNull(Branding.appNameFromConfig("""{"configVersion":1,"sources":[]}"""))
        assertNull(Branding.appNameFromConfig("""{"appName": 12}"""))
        assertNull(Branding.appNameFromConfig("not json"))
        assertNull(Branding.appNameFromConfig(null))
        assertEquals("branding/icon.png", Branding.iconPath(" branding/icon.png "))
        assertEquals("branding/my-icon.JPG", Branding.iconPath("branding/my-icon.JPG"))
        for (bad in listOf("", "  ", "/etc/passwd", "../x.png", "https://x.example/a.png", "branding\\icon.png", "branding/icon.gif", "a b.png")) {
            assertNull("应拒绝：$bad", Branding.iconPath(bad))
        }
        // 仓库里的模板：两个字段都在且为空（= 默认）
        val tpl = File(repo, "config.json").readText()
        assertEquals("", Branding.appNameFromConfig(tpl))
        assertTrue(tpl.contains("\"appIcon\": \"\""))
    }

    /** App 与 CI 脚本的名称规则一致（同一组样例分别跑） */
    @Test
    fun ciScriptNameRulesMatchApp() {
        assumeTrue("没有 python3", python("-c", "print(1)").first == 0)
        val cases = listOf("GH影视", "a".repeat(20), "a".repeat(21), "影".repeat(20), "影".repeat(21), "a\nb", "<b>", "a&b", "a'b",
            "@x", "?x", "Movie Box", "a\$b", "\uD83C\uDFAC".repeat(20), "\uD83C\uDFAC".repeat(21), "  空白  ")
        for (c in cases) {
            val (code, out) = python(script.path, "validate-name", c)
            val appOk = Branding.validateName(c) == null
            assertEquals("「$c」：App=${Branding.validateName(c)} 脚本=$out", appOk, code == 0)
        }
    }

    // ---------------- 图标生成脚本 ----------------

    private val densities = listOf("mdpi" to (48 to 108), "hdpi" to (72 to 162), "xhdpi" to (96 to 216), "xxhdpi" to (144 to 324), "xxxhdpi" to (192 to 432))

    private fun hasPillow() = python("-c", "import PIL").first == 0

    /** 用 Pillow 画一张样例图（本地 JVM 单元测试里没有 java.awt） */
    private fun sample(dir: File, w: Int, h: Int, transparent: Boolean = false, name: String = "icon.png"): File {
        val f = File(dir, name).also { it.parentFile.mkdirs() }
        val mode = if (transparent) "RGBA" else "RGB"
        val bg = if (transparent) "(0,0,0,0)" else "(30,60,90)"
        val code = "from PIL import Image, ImageDraw\nim = Image.new('$mode', ($w, $h), $bg)\n" +
            "ImageDraw.Draw(im).ellipse(($w//4, $h//4, $w*3//4, $h*3//4), fill=(232,176,75${if (transparent) ",255" else ""}))\nim.save(r'${f.path}')\n"
        val (rc, out) = python("-c", code)
        assertEquals(out, 0, rc)
        return f
    }

    /** PNG 的宽高（IHDR，第 16–23 字节） */
    private fun pngSize(f: File): Pair<Int, Int> {
        val b = f.readBytes()
        fun u32(o: Int) = ((b[o].toInt() and 0xff) shl 24) or ((b[o + 1].toInt() and 0xff) shl 16) or ((b[o + 2].toInt() and 0xff) shl 8) or (b[o + 3].toInt() and 0xff)
        assertTrue("${f.name} 不是 PNG", b.size > 24 && b[1] == 'P'.code.toByte() && b[2] == 'N'.code.toByte())
        return u32(16) to u32(20)
    }

    /** 某个像素的透明度（Pillow） */
    private fun alphaAt(f: File, x: String, y: String): Int {
        val (rc, out) = python("-c", "from PIL import Image\nim = Image.open(r'${f.path}').convert('RGBA')\nw, h = im.size\nprint(im.getpixel(($x, $y))[3])")
        assertEquals(out, 0, rc)
        return out.trim().toInt()
    }

    @Test
    fun ciIconScriptGeneratesEveryDensity() {
        assumeTrue("没有 python3 + Pillow", hasPillow())
        val dir = File(repo, "app/build/tmp/v15-branding").apply { deleteRecursively(); mkdirs() }
        try {
            for (transparent in listOf(false, true)) {
                val src = sample(File(dir, "in"), 700, 520, transparent)       // 非正方形：脚本居中裁切
                val out = File(dir, "out-$transparent")
                val (code, msg) = python(script.path, "icon", "--src", src.path, "--out", out.path)
                assertEquals(msg, 0, code)
                for ((d, sz) in densities) {
                    val (legacy, fg) = sz
                    for ((name, px) in listOf("ic_launcher.png" to legacy, "ic_launcher_round.png" to legacy, "ic_launcher_foreground.png" to fg)) {
                        val f = File(out, "mipmap-$d/$name")
                        assertTrue("缺少 ${f.path}", f.isFile)
                        assertEquals("$d/$name 尺寸", px to px, pngSize(f))
                    }
                }
                // 圆形图标四角透明；前景四角透明（安全区外留空）、中心不透明
                assertEquals(0, alphaAt(File(out, "mipmap-xxxhdpi/ic_launcher_round.png"), "0", "0"))
                val fgFile = File(out, "mipmap-xxxhdpi/ic_launcher_foreground.png")
                assertEquals(0, alphaAt(fgFile, "0", "0"))
                assertTrue("前景中心不透明", alphaAt(fgFile, "w//2", "h//2") > 200)
                val adaptive = File(out, "mipmap-anydpi-v26/ic_launcher.xml").readText()
                assertTrue(adaptive.contains("@mipmap/ic_launcher_foreground") && adaptive.contains("@color/ic_launcher_custom_bg"))
                assertTrue(File(out, "mipmap-anydpi-v26/ic_launcher_round.xml").isFile)
                assertTrue(File(out, "drawable/ic_splash.xml").readText().contains("@mipmap/ic_launcher_foreground"))
                val color = File(out, "values/ic_launcher_custom.xml").readText()
                assertTrue(Regex("#FF[0-9A-F]{6}").containsMatchIn(color))
                if (transparent) assertTrue("透明 logo 用深色底", color.contains("#FF0B0B0C"))
            }
        } finally { dir.deleteRecursively() }
    }

    @Test
    fun ciIconScriptRejectsBadInput() {
        assumeTrue("没有 python3 + Pillow", hasPillow())
        val dir = File(repo, "app/build/tmp/v15-branding-bad").apply { deleteRecursively(); mkdirs() }
        try {
            val notImage = File(dir, "fake.png").apply { writeText("<html>not an image</html>") }
            assertEquals(2, python(script.path, "icon", "--src", notImage.path, "--out", File(dir, "o1").path).first)
            val small = sample(dir, 256, 256, name = "small.png")
            val r = python(script.path, "icon", "--src", small.path, "--out", File(dir, "o2").path)
            assertEquals(2, r.first); assertTrue(r.second, r.second.contains("太小"))
            assertFalse(File(dir, "o2").exists())
            // ci：没有设置 appIcon → 默认图标，不生成文件；名称默认
            fun ci(cfg: String, vararg files: Pair<String, File>): Pair<Int, String> {
                val rp = File(dir, "repo-${cfg.hashCode()}").apply { deleteRecursively(); mkdirs() }
                File(rp, "config.json").writeText(cfg)
                files.forEach { (rel, f) -> f.copyTo(File(rp, rel), overwrite = true) }
                return python(script.path, "ci", "--repo", rp.path, "--out", File(rp, "app/branding-res").path, env = mapOf("GITHUB_OUTPUT" to ""))
            }
            var (code, out) = ci("""{"configVersion":1,"appName":"","appIcon":""}""")
            assertEquals(out, 0, code); assertTrue(out, out.contains("app_name=GH影视") && out.contains("custom_icon=false"))
            val good = sample(dir, 600, 600, name = "good.png")
            ci("""{"appName":"星河影院","appIcon":"branding/icon.png"}""", "branding/icon.png" to good).also { (c, o) ->
                assertEquals(o, 0, c); assertTrue(o, o.contains("app_name=星河影院") && o.contains("custom_icon=true"))
            }
            // appIcon 指向不存在的文件 / 坏图片 / 名称不合法 → 失败（::error::）
            ci("""{"appIcon":"branding/icon.png"}""").also { (c, o) -> assertEquals(2, c); assertTrue(o, o.contains("::error::")) }
            ci("""{"appIcon":"branding/icon.png"}""", "branding/icon.png" to notImage).also { (c, _) -> assertEquals(2, c) }
            ci("""{"appName":"${"a".repeat(21)}"}""").also { (c, o) -> assertEquals(2, c); assertTrue(o, o.contains("appName")) }
            ci("""{"appIcon":"../x.png"}""").also { (c, _) -> assertEquals(2, c) }
        } finally { dir.deleteRecursively() }
    }

    // ---------------- 默认图标 / 文案 ----------------

    @Test
    fun defaultIconResourcesBundled() {
        val res = File(repo, "app/src/main/res")
        for ((d, sz) in densities) for (n in listOf("ic_launcher.png", "ic_launcher_round.png")) {
            assertEquals("$d/$n", sz.first to sz.first, pngSize(File(res, "mipmap-$d/$n")))
        }
        val adaptive = File(res, "mipmap-anydpi-v26/ic_launcher.xml").readText()
        assertTrue(adaptive.contains("<monochrome") && adaptive.contains("@drawable/ic_launcher_fg") && adaptive.contains("@drawable/ic_launcher_bg"))
        assertTrue(File(res, "mipmap-anydpi-v26/ic_launcher_round.xml").isFile)
        assertTrue(File(res, "drawable/ic_launcher_mono.xml").readText().contains("#FFFFFFFF"))
        assertTrue(File(res, "drawable/ic_launcher_fg.xml").readText().contains("#FFE8B04B"))
        val manifest = File(repo, "app/src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("@mipmap/ic_launcher\"") && manifest.contains("@mipmap/ic_launcher_round"))
        assertTrue(File(res, "values/themes.xml").readText().contains("@drawable/ic_splash"))
        // app_name 只由 Gradle 注入，strings.xml 里不能再有（否则重复资源）
        assertFalse(File(res, "values/strings.xml").readText().contains("name=\"app_name\""))
        for (n in listOf(512, 1024)) {
            assertEquals(n to n, pngSize(File(repo, "docs/brand/icon-$n.png")))
        }
        assertFalse("不打包用户的 branding/icon.png", File(repo, "branding/icon.png").exists())
    }

    @Test
    fun uiCopyHasNoEmojiOrExclamation() {
        val ui = File(repo, "app/src/main/java/com/vplayer/app").walkTopDown().filter { it.extension == "kt" }
            .filter { f -> listOf("/ui/", "MainActivity", "/update/UpdateDialog").any { f.path.contains(it) } }.toList()
        assertTrue(ui.size > 10)
        val bad = mutableListOf<String>()
        for (f in ui) f.readLines().forEachIndexed { i, line ->
            val code = line.trim()
            if (code.startsWith("//") || code.startsWith("*") || code.startsWith("/*")) return@forEachIndexed
            // 只看字符串字面量
            Regex("\"([^\"\\\\]|\\\\.)*\"").findAll(line).forEach { m ->
                val s = m.value
                val emoji = s.codePoints().anyMatch { cp -> cp in 0x1F300..0x1FAFF || cp in 0x2600..0x27BF || cp == 0x2B50 || cp == 0x23F3 || cp == 0x2705 || cp == 0x274C }
                if (emoji || s.contains('！') || s.contains("温馨提示") || Regex("[\\u4e00-\\u9fa5]!").containsMatchIn(s)) bad += "${f.name}:${i + 1} $s"
            }
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    private fun python(vararg args: String, env: Map<String, String> = emptyMap()): Pair<Int, String> = runCatching {
        val pb = ProcessBuilder(listOf("python3") + args).redirectErrorStream(true)
        pb.environment().putAll(env)
        if (env["GITHUB_OUTPUT"] == "") pb.environment().remove("GITHUB_OUTPUT")
        val p = pb.start()
        val out = p.inputStream.bufferedReader().readText()
        if (!p.waitFor(120, TimeUnit.SECONDS)) { p.destroyForcibly(); return@runCatching -1 to "timeout" }
        p.exitValue() to out
    }.getOrElse { -1 to (it.message ?: "") }
}
