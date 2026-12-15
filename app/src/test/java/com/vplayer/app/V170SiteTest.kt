package com.vplayer.app

import com.vplayer.app.shuzhai.core.JsDecode
import com.vplayer.app.shuzhai.core.SzNet
import com.vplayer.app.shuzhai.core.Txt
import com.vplayer.app.shuzhai.data.SzSettings
import com.vplayer.app.shuzhai.data.SzText
import com.vplayer.app.shuzhai.engine.Ranges
import com.vplayer.app.shuzhai.site.GallerySite
import com.vplayer.app.shuzhai.site.Site
import com.vplayer.app.shuzhai.site.Sites
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** v1.7 书斋：章节范围、去广告、分章、EPUB 往返、JS 解包；-Pvp.live=true 时联网测每个内置站点 */
class V170SiteTest {
    @Test fun ranges() {
        assertEquals((0 until 10).toList(), Ranges.parse("", 10))
        assertEquals(listOf(2, 3, 4), Ranges.parse("3-5", 10))
        assertEquals(listOf(7, 8, 9), Ranges.parse("last3", 10))
        assertEquals(listOf(0, 1, 8, 9), Ranges.parse("1-2，9-", 10))
        assertEquals(listOf(4), Ranges.parse("5", 10))
    }

    @Test fun adFilterAndSplit() {
        val s = SzSettings()
        val t = SzText.clean("正文第一段\n请记住本站域名 www.abc.com\n正文第二段比较长一些", s)
        assertEquals("正文第一段\n正文第二段比较长一些", t)
        val chs = SzText.splitChapters("前言很短\n第一章 开始\n内容一\n第二章 继续\n内容二")
        assertEquals(listOf("前言很短", "第一章 开始", "第二章 继续"), chs.map { it.first })
        assertEquals("内容二", chs[2].second)
        assertEquals("书名" to "某人", SzText.guessMeta("《书名》作者：某人.txt", ""))
    }

    @Test fun epubRoundTrip() {
        val bytes = SzText.epubBytes("标题", "作者", listOf("第一章" to "甲\n乙", "第二章" to "丙"), null)
        val e = SzText.readEpub(bytes)
        assertEquals("标题", e.title); assertEquals("作者", e.author)
        assertEquals(listOf("第一章", "第二章"), e.chapters.map { it.first })
        assertEquals("甲\n乙", e.chapters[0].second)
    }

    @Test fun packer() {
        val js = "eval(function(p,a,c,k,e,d){e=function(c){return c};return p}('0 1=\"2\";',3,3,'var|pix|http://x/'.split('|'),0,{}))"
        assertTrue(JsDecode.packed(js))
        assertEquals("var pix=\"http://x/\";", JsDecode.unpack(js))
        assertEquals("ab", JsDecode.evaluate("'a'+'b'"))
        assertEquals("7", JsDecode.numStr(JsDecode.evaluate("parseInt('3')+4")))
        assertEquals("全本", Txt.label("<b>全本</b>&nbsp;"))
    }

    private fun live() {
        assumeTrue("只在 -Pvp.live=true 时联网", System.getProperty("vp.live") == "true")
        SzNet.baseClient = { OkHttpClient() }
    }

    private fun check(site: Site, kw: String): String {
        val hits = site.search(kw)
        assertTrue("${site.name} 搜不到 $kw", hits.isNotEmpty())
        val w = site.info(hits.first().id)
        assertTrue("${site.name} 没有章节", w.chapters.isNotEmpty())
        val ch = w.chapters.firstOrNull { !it.locked } ?: w.chapters.first()
        return if (site.type == Site.TYPE_NOVEL) site.text(ch, w).take(40) else "${site.images(ch, w).size} 张"
    }

    @Test fun liveSites() {
        live()
        val out = StringBuilder()
        val kw = mapOf("quanben" to "斗破苍穹", "xshuyaya" to "斗破苍穹", "fxnzw" to "斗破苍穹", "piaotian" to "斗破苍穹", "51shucheng" to "围城", "luoxia" to "围城",
            "qq" to "一人之下", "dm5" to "海贼王", "1kkk" to "海贼王", "baozimh.org" to "一人之下", "dongman" to "神之塔", "sfacg" to "精灵", "kanman" to "凤逆天下")
        for (s in Sites.novel + Sites.comic) {
            if (s.id == "kanunu") continue
            val r = runCatching { check(s, kw[s.id] ?: "斗罗") }
            out.append("${s.name}: ").append(r.getOrElse { "失败 ${it.javaClass.simpleName} ${it.message}" }.replace("\n", " ")).append('\n')
        }
        runCatching { val w = Sites.get("kanunu").let { it.info(it.idFromUrl("https://www.kanunu8.com/book/3441/")!!) }; out.append("努努书坊: ${w.title} ${w.chapters.size} 章\n") }
            .onFailure { out.append("努努书坊: 失败 ${it.message}\n") }
        println(out)
    }

    @Test fun liveGallery() {
        live()
        val out = StringBuilder()
        for (g in Sites.gallery) {
            val r = runCatching {
                val p = (g as GallerySite).browse(g.categories().first().key, 1)
                val p2 = g.browse(g.categories().first().key, 2)
                val w = g.info(p.items.first().id)
                val imgs = g.images(w.chapters.first(), w)
                val bytes = SzNet.request(imgs.first(), referer = g.refererUrl, tries = 1).bytes
                "列表 ${p.items.size}（第2页 ${p2.items.size}，更多=${p.hasMore}）· 《${w.title}》${imgs.size} 张 · 首图 ${SzNet.imgExt(bytes)} ${bytes.size / 1024}KB · 封面 ${p.items.first().cover.take(60)}"
            }
            out.append("${g.name}: ").append(r.getOrElse { "失败 ${it.javaClass.simpleName} ${it.message}" }).append('\n')
        }
        println(out)
    }
}
