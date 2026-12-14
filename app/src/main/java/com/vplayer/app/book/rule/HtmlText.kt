package com.vplayer.app.book.rule

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode

/**
 * v1.6 正文 HTML → 干净的段落（一行一段）。图片保留为单独一行 `<img src="绝对地址">`，阅读器据此显示插图 / 漫画。
 */
object HtmlText {
    private val BLOCK = setOf(
        "p", "div", "br", "li", "ul", "ol", "h1", "h2", "h3", "h4", "h5", "h6", "tr", "table", "section", "article",
        "blockquote", "pre", "dd", "dt", "dl", "header", "footer", "hr", "figure", "figcaption",
    )
    private val SKIP = setOf("script", "style", "noscript", "head", "title", "iframe", "button", "form", "input", "select", "svg")
    val IMG_LINE = Regex("^<img src=\"([^\"]+)\">$")

    fun imgLine(url: String) = "<img src=\"${url.replace("\"", "%22")}\">"
    fun imageOf(line: String): String? = IMG_LINE.find(line.trim())?.groupValues?.get(1)

    fun format(html: String, baseUrl: String): String {
        // 纯文本（没有标签）不走 HTML 解析，免得换行被合并
        if (!html.contains('<')) return clean(html)
        val doc = Jsoup.parseBodyFragment(html, baseUrl.ifBlank { "http://localhost/" })
        val sb = StringBuilder()
        walk(doc.body(), sb, baseUrl)
        return clean(sb.toString())
    }

    private fun walk(n: Node, sb: StringBuilder, base: String) {
        when (n) {
            is TextNode -> sb.append(n.wholeText.replace('\n', ' ').replace("\r", ""))
            is Element -> {
                val tag = n.tagName().lowercase()
                if (tag in SKIP) return
                if (tag == "img") {
                    val src = listOf("data-original", "data-src", "data-lazy", "src").firstNotNullOfOrNull { a -> n.attr(a).takeIf { it.isNotBlank() && !it.startsWith("data:") } }
                    if (src != null) sb.append('\n').append(imgLine(UrlUtil.absolute(base, src.trim()))).append('\n')
                    return
                }
                val block = tag in BLOCK
                if (block) sb.append('\n')
                n.childNodes().forEach { walk(it, sb, base) }
                if (block) sb.append('\n')
            }
            else -> {}
        }
    }

    /** 逐行去掉首尾空白（含全角空格、&nbsp;），丢掉空行 */
    fun clean(text: String): String = text.replace("\r\n", "\n").replace('\r', '\n')
        .split('\n').map { it.trim(' ', '\t', '\u3000', '\u00a0', '\u200b', '\ufeff') }.filter { it.isNotEmpty() }.joinToString("\n")

    /** 图片行占多数（Legado 文字书源里的漫画章节）：至少 1 张图，非图片文字平均每张图不超过 20 个字 */
    fun isMostlyImages(content: String): Boolean {
        val lines = content.lines().filter { it.isNotBlank() }
        val imgs = lines.count { imageOf(it) != null }
        if (imgs == 0) return false
        val textLen = lines.filter { imageOf(it) == null }.sumOf { it.length }
        return textLen <= imgs * 20
    }
}

object UrlUtil {
    fun absolute(base: String, url: String): String {
        val u = url.trim()
        if (u.isEmpty()) return base
        if (u.startsWith("http://", true) || u.startsWith("https://", true) || u.startsWith("data:") ) return u
        if (base.isBlank()) return u
        return runCatching { java.net.URI(base.substringBefore(",{").trim().replace(" ", "%20")).resolve(u.replace(" ", "%20")).toString() }
            .recoverCatching { java.net.URL(java.net.URL(base), u).toString() }
            .getOrDefault(u)
    }
}
