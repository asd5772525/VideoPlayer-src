package com.vplayer.app.book.rule

import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode

/**
 * v1.6 书源规则里的 XPath（常用子集，基于 jsoup 自己实现，不引入 JsoupXpath / antlr）：
 * / 和 // 、标签名或 * 、.. 、谓词 [n] [last()] [last()-n] [position()>n] [@a] [@a='v'] [@a!='v']
 * [contains(@a,'v')] [starts-with(@a,'v')] [text()='v'] [contains(text(),'v')]，可用 and 连接；
 * 结尾 @attr / text() / html() / string()
 */
object XPathLite {
    class XPathError(msg: String) : Exception(msg)

    /** 返回元素或字符串 */
    fun select(roots: List<Element>, rule: String): List<Any> {
        var r = rule.trim()
        if (r.startsWith("@XPath:", true)) r = r.substring(7).trim()
        val tokens = split(r)
        var cur: List<Any> = roots
        var descendant = false
        for (t in tokens) {
            if (t.isEmpty()) { descendant = true; continue }
            val els = cur.filterIsInstance<Element>()
            cur = when {
                t == "." -> els
                t == ".." -> els.mapNotNull { it.parent() }.distinct()
                t.startsWith("@") -> {
                    val a = t.substring(1)
                    val list = if (descendant) els.flatMap { it.select("[$a]") } else els
                    list.mapNotNull { e -> if (a == "*") e.attributes().joinToString(" ") { it.value } else e.attr(a).takeIf { e.hasAttr(a) } }
                }
                t == "text()" -> {
                    if (descendant) els.flatMap { e -> e.select("*").flatMap { x -> x.textNodes() }.map { it.text() } }.map { it.trim() }.filter { it.isNotEmpty() }
                    else els.map { e -> e.textNodes().joinToString("") { it.text() }.trim() }.filter { it.isNotEmpty() }
                }
                t == "string()" -> els.map { it.text() }
                t == "html()" -> els.map { it.html() }
                t == "outerHtml()" -> els.map { it.outerHtml() }
                else -> step(els, t, descendant)
            }
            descendant = false
        }
        return cur
    }

    private fun split(r: String): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var depth = 0; var q: Char? = null
        var i = 0
        // 开头的 // 或 / ：用空串表示分隔
        while (i < r.length) {
            val c = r[i]
            if (q != null) { sb.append(c); if (c == q) q = null; i++; continue }
            when (c) {
                '\'', '"' -> { q = c; sb.append(c) }
                '[', '(' -> { depth++; sb.append(c) }
                ']', ')' -> { depth--; sb.append(c) }
                '/' -> if (depth == 0) { out += sb.toString(); sb.clear() } else sb.append(c)
                else -> sb.append(c)
            }
            i++
        }
        out += sb.toString()
        // 规范化："a/b" → [a, b]；"//a" → ["", "", a]；"a//b" → [a, "", b]
        val norm = ArrayList<String>()
        for ((k, t) in out.withIndex()) {
            if (t.isEmpty()) {
                if (k == 0) continue // 开头 "/"，后面的空串表示 "//"
                norm += ""
            } else norm += t.trim()
        }
        return norm
    }

    private fun step(els: List<Element>, t: String, descendant: Boolean): List<Element> {
        val b = t.indexOf('[')
        val name = (if (b >= 0) t.substring(0, b) else t).trim()
        val preds = if (b >= 0) predicates(t.substring(b)) else emptyList()
        val out = ArrayList<Element>()
        for (e in els) {
            var cand: List<Element> = if (descendant) e.getAllElements().drop(1).filter { matchName(it, name) }
            else e.children().filter { matchName(it, name) }
            for (p in preds) cand = applyPred(cand, p)
            out += cand
        }
        return out.distinct()
    }

    private fun matchName(e: Element, n: String) = n == "*" || n == "node()" || e.tagName().equals(n, true)

    private fun predicates(s: String): List<String> {
        val out = ArrayList<String>()
        var depth = 0; var start = -1; var q: Char? = null
        for ((i, c) in s.withIndex()) {
            if (q != null) { if (c == q) q = null; continue }
            when (c) {
                '\'', '"' -> q = c
                '[' -> { if (depth == 0) start = i + 1; depth++ }
                ']' -> { depth--; if (depth == 0 && start >= 0) out += s.substring(start, i).trim() }
            }
        }
        return out
    }

    private fun applyPred(list: List<Element>, p: String): List<Element> {
        p.toIntOrNull()?.let { n -> return listOfNotNull(list.getOrNull(n - 1)) }
        if (p == "last()") return listOfNotNull(list.lastOrNull())
        Regex("^last\\(\\)\\s*-\\s*(\\d+)$").find(p)?.let { m -> return listOfNotNull(list.getOrNull(list.size - 1 - m.groupValues[1].toInt())) }
        Regex("^position\\(\\)\\s*(>=|<=|>|<|=|!=)\\s*(\\d+)$").find(p)?.let { m ->
            val n = m.groupValues[2].toInt()
            return list.filterIndexed { i, _ -> cmp(i + 1, m.groupValues[1], n) }
        }
        val parts = p.split(Regex("\\s+and\\s+"))
        return list.filter { e -> parts.all { cond(e, it.trim()) } }
    }

    private fun cmp(a: Int, op: String, b: Int) = when (op) { ">" -> a > b; "<" -> a < b; ">=" -> a >= b; "<=" -> a <= b; "!=" -> a != b; else -> a == b }

    private fun valueOf(e: Element, ref: String): String? = when {
        ref.startsWith("@") -> e.attr(ref.substring(1)).takeIf { e.hasAttr(ref.substring(1)) }
        ref == "text()" -> e.ownText()
        ref == "." || ref == "string()" -> e.text()
        else -> throw XPathError("不支持的 XPath 谓词：$ref")
    }

    private fun cond(e: Element, c: String): Boolean {
        if (c.startsWith("not(") && c.endsWith(")")) return !cond(e, c.substring(4, c.length - 1).trim())
        Regex("^(contains|starts-with)\\(\\s*([^,]+?)\\s*,\\s*['\"](.*)['\"]\\s*\\)$").find(c)?.let { m ->
            val v = valueOf(e, m.groupValues[2]) ?: return false
            return if (m.groupValues[1] == "contains") v.contains(m.groupValues[3]) else v.startsWith(m.groupValues[3])
        }
        Regex("^([@\\w().-]+)\\s*(!=|=)\\s*['\"](.*)['\"]$").find(c)?.let { m ->
            val v = valueOf(e, m.groupValues[1])
            return if (m.groupValues[2] == "=") v == m.groupValues[3] else v != m.groupValues[3]
        }
        if (c.startsWith("@")) return e.hasAttr(c.substring(1))
        // 子元素存在：[a]
        if (Regex("^[\\w-]+$").matches(c)) return e.children().any { it.tagName().equals(c, true) }
        throw XPathError("不支持的 XPath 谓词：$c")
    }

    @Suppress("unused")
    private fun textOf(n: TextNode) = n.text()
}
