package com.vplayer.app.book.rule

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.jsoup.Jsoup
import org.jsoup.nodes.Element

class RuleError(msg: String) : Exception(msg)

/**
 * v1.6 书源规则解析（「阅读」Legado 规则的常用子集）。
 *
 * 一条规则可以是：
 * - 默认 JSoup 写法：`class.xx.0@tag.a@href`、`id.x@text`、`text.下一页@href`、`children`、索引 `.0` `.-1` `!0` `[0,2]` `[1:3]` `[!0]`；
 *   不以 class./tag./id./text./children 开头的段落按 CSS 选择器处理（可以有空格、> 、:nth-of-type() 等）；最后一段是取值：
 *   text / textNodes / ownText / html / all / href / src / 任意属性名
 * - `@css:选择器@取值`；`@json:` 或 `$.` 开头的 JSONPath；`@XPath:` 或 `//` 开头的 XPath
 * - `##正则##替换`（替换可以为空，`###` 结尾只替换第一个）
 * - `&&`（合并）`||`（取第一个有结果的）`%%`（交替合并）
 * - `<js>…</js>` 与 `@js:…`：result = 上一步的值（整条规则就是 JS 时 = 原始响应），java.getString(rule) 对当前内容取值
 * - `{{规则或 JS}}` 模板、`@put:{k:"规则"}`、`@get:{k}`
 */
class AnalyzeRule(
    var content: Any?,
    var baseUrl: String,
    val ctx: RuleContext,
) : RuleHost {
    private var docCache: Pair<String, Element>? = null
    private var jsonCache: Pair<String, JsonElement?>? = null

    override val vars: MutableMap<String, String> get() = ctx.vars
    override fun hostGetString(rule: String): String = getString(rule)
    override fun hostGetStringList(rule: String): List<String> = getStringList(rule)
    override fun hostAjax(urlRule: String): String = ctx.ajax(urlRule, baseUrl)
    override fun hostLog(msg: String) = ctx.log("JS 日志：$msg")

    fun child(c: Any?): AnalyzeRule = AnalyzeRule(c, baseUrl, ctx)

    // ---------------- 公开接口 ----------------

    fun getString(rule: String, isUrl: Boolean = false): String {
        if (rule.isBlank()) return ""
        val v = runSteps(rule, list = false)
        val s = when (v) {
            null -> ""
            is List<*> -> v.mapNotNull { stringOf(it) }.joinToString("\n")
            else -> stringOf(v) ?: ""
        }
        return if (isUrl) UrlUtil.absolute(baseUrl, s.lineSequence().firstOrNull { it.isNotBlank() }?.trim() ?: "").takeIf { s.isNotBlank() } ?: "" else s
    }

    fun getStringList(rule: String, isUrl: Boolean = false): List<String> {
        if (rule.isBlank()) return emptyList()
        val v = runSteps(rule, list = true)
        val out = when (v) {
            null -> emptyList()
            is List<*> -> v.mapNotNull { stringOf(it) }
            else -> (stringOf(v) ?: "").split('\n')
        }.map { it.trim() }.filter { it.isNotEmpty() }
        return if (isUrl) out.map { UrlUtil.absolute(baseUrl, it) }.distinct() else out
    }

    /** 列表规则（bookList / chapterList）：返回元素 / JSON 节点 / 字符串；前缀 `-` 倒序 */
    fun getElements(ruleIn: String): List<Any> {
        var rule = ruleIn.trim()
        var reverse = false
        if (rule.startsWith("-")) { reverse = true; rule = rule.substring(1) } else if (rule.startsWith("+")) rule = rule.substring(1)
        if (rule.isBlank()) return emptyList()
        val steps = splitJs(prepare(rule))
        var cur: Any? = content
        var curList: List<Any>? = null
        for ((i, st) in steps.withIndex()) {
            if (st.js) {
                val input = if (curList != null) curList.map { rawOf(it) } else rawOf(cur)
                val r = js(st.text, input)
                curList = null; cur = r
            } else {
                val holder = if (i == 0) this else child(cur)
                curList = holder.elementsOf(st.text)
            }
        }
        val res: List<Any> = curList ?: when (val c = cur) {
            null -> emptyList()
            is List<*> -> c.filterNotNull().map { if (it is String && JsonPath.looksLikeJson(it)) JsonPath.parse(it)!! else it }
            is JsonArray -> c.toList()
            is JsonElement -> listOf(c)
            is String -> JsonPath.parse(c.trim())?.let { if (it is JsonArray) it.toList() else listOf(it) } ?: listOf(c)
            else -> listOf(c)
        }
        return if (reverse) res.reversed() else res
    }

    /** 取一个元素（ruleBookInfo.init） */
    fun getElement(rule: String): Any? = getElements(rule).firstOrNull()

    // ---------------- 步骤：规则 / JS ----------------

    private data class Step(val text: String, val js: Boolean)

    private fun splitJs(rule: String): List<Step> {
        val out = ArrayList<Step>()
        var rest = rule
        while (rest.isNotEmpty()) {
            val a = rest.indexOf("<js>", ignoreCase = true)
            val b = rest.indexOf("@js:", ignoreCase = true)
            if (a < 0 && b < 0) { if (rest.isNotBlank()) out += Step(rest.trim(), false); break }
            if (b >= 0 && (a < 0 || b < a)) {
                if (rest.substring(0, b).isNotBlank()) out += Step(rest.substring(0, b).trim(), false)
                out += Step(rest.substring(b + 4), true)
                break
            }
            if (rest.substring(0, a).isNotBlank()) out += Step(rest.substring(0, a).trim(), false)
            val end = rest.indexOf("</js>", a + 4, ignoreCase = true)
            if (end < 0) { out += Step(rest.substring(a + 4), true); break }
            out += Step(rest.substring(a + 4, end), true)
            rest = rest.substring(end + 5)
        }
        return out
    }

    private fun runSteps(rule: String, list: Boolean): Any? {
        val steps = splitJs(prepare(rule))
        var cur: Any? = content
        for ((i, st) in steps.withIndex()) {
            cur = if (st.js) js(st.text, if (i == 0) rawOf(cur) else cur)
            else {
                val h = if (i == 0) this else child(cur)
                if (list) h.stringList(st.text) else h.stringList(st.text).let { l -> if (l.size == 1) l[0] else l.joinToString("\n") }
            }
        }
        return cur
    }

    /** @put / @get */
    private fun prepare(r: String): String {
        var rule = r
        Regex("@put:\\{([^}]*)\\}", RegexOption.IGNORE_CASE).findAll(rule).toList().forEach { m ->
            val obj = JsonPath.parse("{" + m.groupValues[1] + "}") as? kotlinx.serialization.json.JsonObject
            obj?.forEach { (k, v) -> ctx.vars[k] = getString(JsonPath.stringOf(v)) }
            rule = rule.replace(m.value, "")
        }
        rule = Regex("@get:\\{([^}]*)\\}", RegexOption.IGNORE_CASE).replace(rule) { m -> ctx.vars[m.groupValues[1].trim()] ?: "" }
        return rule
    }

    fun js(code: String, result: Any?): Any? {
        val bindings = HashMap<String, Any?>()
        bindings["result"] = when (result) { is Element -> result.outerHtml(); else -> result }
        bindings["baseUrl"] = baseUrl
        bindings["src"] = rawOf(content)
        ctx.extraBindings.forEach { (k, v) -> bindings[k] = v }
        return JsEngine.eval(code, bindings, this, ctx.jsSource, ctx.jsBook)
    }

    // ---------------- 单条规则（不含 JS） ----------------

    private enum class Mode { DEFAULT, CSS, JSON, XPATH, REGEX }

    private fun modeOf(rule: String): Pair<Mode, String> {
        val r = rule.trim()
        return when {
            r.startsWith("@css:", true) -> Mode.CSS to r.substring(5)
            r.startsWith("@@") -> Mode.DEFAULT to r.substring(2)
            r.startsWith("@json:", true) -> Mode.JSON to r.substring(6)
            r.startsWith("$.") || r.startsWith("$[") -> Mode.JSON to r
            r.startsWith("@XPath:", true) -> Mode.XPATH to r.substring(7)
            r.startsWith("//") || (r.startsWith("/") && !r.startsWith("/>")) -> Mode.XPATH to r
            r.startsWith(":") -> Mode.REGEX to r.substring(1)
            jsonContent() != null -> Mode.JSON to r
            else -> Mode.DEFAULT to r
        }
    }

    private fun jsonContent(): JsonElement? {
        val c = content
        if (c is JsonElement) return c
        if (c is String) {
            jsonCache?.let { if (it.first === c) return it.second }
            val t = c.trimStart()
            val j = if (t.startsWith("{") || t.startsWith("[")) JsonPath.parse(t) else null
            jsonCache = c to j
            return j
        }
        return null
    }

    private fun element(): Element {
        return when (val c = content) {
            is Element -> c
            is String -> {
                docCache?.let { if (it.first === c) return it.second }
                Jsoup.parse(c, baseUrl.ifBlank { "http://localhost/" }).also { docCache = c to it }
            }
            is JsonElement -> throw RuleError("当前内容是 JSON，不能用 HTML 规则")
            null -> Jsoup.parse("")
            else -> Jsoup.parse(c.toString(), baseUrl)
        }
    }

    /** 字符串规则：模板 / 正则替换 / 组合 */
    private fun stringList(ruleIn: String): List<String> {
        val rule = ruleIn.trim()
        if (rule.contains("{{") && rule.contains("}}")) return listOf(template(rule))
        val (main, regex, repl, first) = splitRegex(rule)
        val values: List<String> = if (main.isBlank()) listOf(when (val c = content) { is Element -> c.text(); else -> rawOf(c) ?: "" })
        else combine(main) { stringsSingle(it) }
        if (regex == null) return values
        val re = runCatching { Regex(regex) }.getOrElse { throw RuleError("正则写错了：$regex") }
        return values.map { v -> replaceRegex(re, v, repl, first) }
    }

        private data class RegexPart(val main: String, val regex: String?, val repl: String, val first: Boolean)

    private fun splitRegex(rule: String): RegexPart {
        val i = rule.indexOf("##")
        if (i < 0) return RegexPart(rule, null, "", false)
        val main = rule.substring(0, i)
        var rest = rule.substring(i + 2)
        var first = false
        if (rest.endsWith("###")) { first = true; rest = rest.dropLast(3) }
        val j = rest.indexOf("##")
        return if (j < 0) RegexPart(main, rest, "", first) else RegexPart(main, rest.substring(0, j), rest.substring(j + 2), first)
    }

    /** && / || / %% （只在顶层拆，不拆括号 / 引号里的） */
    private fun <T> combine(rule: String, single: (String) -> List<T>): List<T> {
        val (parts, op) = splitTop(rule)
        if (parts.size == 1) return single(parts[0])
        return when (op) {
            "||" -> { for (p in parts) { val r = single(p); if (r.isNotEmpty()) return r }; emptyList() }
            "%%" -> {
                val lists = parts.map(single)
                val out = ArrayList<T>()
                val max = lists.maxOf { it.size }
                for (k in 0 until max) lists.forEach { l -> l.getOrNull(k)?.let { out += it } }
                out
            }
            else -> parts.flatMap(single)
        }
    }

    private fun splitTop(rule: String): Pair<List<String>, String> {
        for (op in listOf("&&", "||", "%%")) {
            val parts = ArrayList<String>()
            var depth = 0; var q: Char? = null; var start = 0; var i = 0
            while (i < rule.length) {
                val c = rule[i]
                if (q != null) { if (c == q) q = null; i++; continue }
                when {
                    c == '\'' || c == '"' -> q = c
                    c == '[' || c == '(' || c == '{' -> depth++
                    c == ']' || c == ')' || c == '}' -> depth--
                    depth == 0 && rule.startsWith(op, i) -> { parts += rule.substring(start, i); i += 2; start = i; continue }
                }
                i++
            }
            if (parts.isNotEmpty()) { parts += rule.substring(start); return parts.map { it.trim() }.filter { it.isNotEmpty() } to op }
        }
        return listOf(rule) to ""
    }

    private fun template(rule: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < rule.length) {
            val a = rule.indexOf("{{", i)
            if (a < 0) { sb.append(rule.substring(i)); break }
            val b = rule.indexOf("}}", a + 2)
            if (b < 0) { sb.append(rule.substring(i)); break }
            sb.append(rule, i, a)
            val inner = rule.substring(a + 2, b).trim()
            sb.append(if (looksLikeRule(inner)) getString(inner) else stringOf(js(inner, rawOf(content))) ?: "")
            i = b + 2
        }
        return sb.toString()
    }

    private fun looksLikeRule(s: String): Boolean = s.startsWith("@@") || s.startsWith("@css:", true) || s.startsWith("@json:", true) ||
        s.startsWith("$.") || s.startsWith("$[") || s.startsWith("@XPath:", true) || s.startsWith("//") ||
        Regex("^(class|tag|id|text)\\.").containsMatchIn(s)

    private fun stringsSingle(rule: String): List<String> {
        val (mode, r) = modeOf(rule)
        return when (mode) {
            Mode.JSON -> jsonStrings(r)
            Mode.CSS -> {
                val at = r.lastIndexOf('@')
                val (sel, ex) = if (at > 0) r.substring(0, at).trim() to r.substring(at + 1).trim() else r to "text"
                extract(if (sel.isEmpty()) listOf(element()) else safeSelect(element(), sel), ex)
            }
            Mode.XPATH -> XPathLite.select(listOf(element()), r).map { if (it is Element) it.text() else it.toString() }
            Mode.REGEX -> throw RuleError("不支持以 : 开头的 AllInOne 正则规则")
            Mode.DEFAULT -> defaultStrings(r)
        }
    }

    private fun jsonStrings(r: String): List<String> {
        val root = jsonContent() ?: run {
            // 内容不是 JSON：尝试把字符串整体当 JSON
            throw RuleError("当前内容不是 JSON：${rawOf(content)?.take(60)}")
        }
        if (r.contains("{$.")) {
            return listOf(Regex("\\{(\\$\\.[^}]+)\\}").replace(r) { m -> JsonPath.read(root, m.groupValues[1]).joinToString("\n") { JsonPath.stringOf(it) } })
        }
        val res = JsonPath.read(root, r)
        val flat = if (res.size == 1 && res[0] is JsonArray && (res[0] as JsonArray).all { it is JsonPrimitive }) (res[0] as JsonArray).toList() else res
        return flat.map { JsonPath.stringOf(it) }
    }

    private val EXTRACTORS = setOf("text", "textnodes", "owntext", "html", "all", "href", "src", "content", "value", "title", "alt")

    private fun defaultStrings(rule: String): List<String> {
        val segs = splitAt(rule)
        if (segs.size == 1) {
            val s = segs[0].trim()
            // 单独一段：取值关键字或属性名 → 对当前元素取值；否则当选择器 + text
            return if (s.lowercase() in EXTRACTORS || Regex("^[A-Za-z][\\w-]*$").matches(s) && content is Element) extract(listOf(element()), s)
            else extract(selectChain(listOf(element()), segs), "text")
        }
        val ex = segs.last().trim()
        val els = selectChain(listOf(element()), segs.dropLast(1))
        return extract(els, ex)
    }

    /** 按 @ 拆段（不拆 [] 和引号里的） */
    private fun splitAt(rule: String): List<String> {
        val out = ArrayList<String>()
        var depth = 0; var q: Char? = null; var start = 0
        for ((i, c) in rule.withIndex()) {
            if (q != null) { if (c == q) q = null; continue }
            when (c) {
                '\'', '"' -> q = c
                '[', '(' -> depth++
                ']', ')' -> depth--
                '@' -> if (depth == 0) { out += rule.substring(start, i); start = i + 1 }
            }
        }
        out += rule.substring(start)
        return out
    }

    fun elementsOf(rule: String): List<Any> = combine(rule) { single ->
        val (mode, r) = modeOf(single)
        when (mode) {
            Mode.JSON -> {
                val root = jsonContent() ?: throw RuleError("当前内容不是 JSON")
                val res = JsonPath.read(root, r)
                if (res.size == 1 && res[0] is JsonArray) (res[0] as JsonArray).toList() else res
            }
            Mode.CSS -> safeSelect(element(), r.trim().removeSuffix("@"))
            Mode.XPATH -> XPathLite.select(listOf(element()), r)
            Mode.REGEX -> throw RuleError("不支持以 : 开头的 AllInOne 正则规则")
            Mode.DEFAULT -> selectChain(listOf(element()), splitAt(r).filter { it.isNotBlank() })
        }
    }

    private fun safeSelect(e: Element, css: String): List<Element> =
        runCatching { e.select(css).toList() }.getOrElse { throw RuleError("选择器写错了：$css（${it.message?.take(80)}）") }

    private fun selectChain(roots: List<Element>, segs: List<String>): List<Element> {
        var cur = roots
        for (s in segs) {
            val seg = s.trim()
            if (seg.isEmpty()) continue
            cur = cur.flatMap { selectSegment(it, seg) }
        }
        return cur
    }

    private val IDX_BRACKET = Regex("^(.*?)\\[(!?-?\\d+(?:\\s*[,:]\\s*-?\\d+)*)]$")
    private val IDX_DOT = Regex("^(.*?)\\.(-?\\d+)$")
    private val IDX_EXCL = Regex("^(.*?)!(-?\\d+(?::-?\\d+)*)$")

    private fun selectSegment(e: Element, seg: String): List<Element> {
        var body = seg
        var index: String? = null
        var exclude = false
        IDX_BRACKET.find(body)?.let { m -> body = m.groupValues[1]; index = m.groupValues[2].trim(); if (index!!.startsWith("!")) { exclude = true; index = index!!.substring(1) } }
            ?: IDX_EXCL.find(body)?.let { m -> body = m.groupValues[1]; index = m.groupValues[2]; exclude = true }
            ?: IDX_DOT.find(body)?.takeIf { Regex("^(class|tag|id|text|children)").containsMatchIn(it.groupValues[1]) || !it.groupValues[1].contains(' ') }
                ?.let { m -> body = m.groupValues[1]; index = m.groupValues[2] }
        val type = body.substringBefore('.')
        val name = body.substringAfter('.', "")
        val list: List<Element> = when (type) {
            "class" -> safeSelect(e, name.trim().split(Regex("\\s+")).joinToString("") { ".$it" })
            "tag" -> e.getElementsByTag(name).toList().filter { it !== e }
            "id" -> listOfNotNull(e.getElementById(name)?.takeIf { it !== e } ?: e.ownerDocument()?.getElementById(name))
            "text" -> e.getElementsContainingOwnText(name).toList()
            "children" -> e.children().toList()
            else -> if (body.isEmpty()) listOf(e) else safeSelect(e, body)
        }
        val idx = index ?: return list
        return pick(list, idx, exclude)
    }

    private fun pick(list: List<Element>, spec: String, exclude: Boolean): List<Element> {
        val n = list.size
        fun norm(i: Int) = if (i < 0) n + i else i
        val chosen = LinkedHashSet<Int>()
        for (part in spec.split(',')) {
            val p = part.trim()
            if (p.contains(':')) {
                val (a, b) = p.split(':', limit = 2).map { it.trim().toIntOrNull() }
                val s = norm(a ?: 0); val en = norm(b ?: (n - 1))
                if (s <= en) for (k in s..en) chosen += k else for (k in s downTo en) chosen += k
            } else p.toIntOrNull()?.let { chosen += norm(it) }
        }
        return if (exclude) list.filterIndexed { i, _ -> i !in chosen } else chosen.mapNotNull { list.getOrNull(it) }
    }

    private fun extract(els: List<Element>, exIn: String): List<String> {
        val ex = exIn.trim()
        return when (ex.lowercase()) {
            "text" -> els.map { it.text() }
            "textnodes" -> els.map { e -> e.textNodes().map { it.text().trim() }.filter { it.isNotEmpty() }.joinToString("\n") }
            "owntext" -> els.map { it.ownText() }
            "html" -> els.map { e -> e.clone().also { c -> c.select("script,style").remove() }.outerHtml() }
            "all" -> els.map { it.outerHtml() }
            "" -> els.map { it.text() }
            else -> els.mapNotNull { e -> e.attr(ex).takeIf { e.hasAttr(ex) } }
        }.filter { it.isNotEmpty() }
    }

    // ---------------- 工具 ----------------

    companion object {
        /** 正则替换：替换串按 Java 语法（$1 引用分组）；写法不合法时按字面替换 */
        fun replaceRegex(re: Regex, v: String, repl: String, first: Boolean = false): String = runCatching {
            if (first) re.replaceFirst(v, repl) else re.replace(v, repl)
        }.getOrElse {
            val lit = Regex.escapeReplacement(repl)
            if (first) re.replaceFirst(v, lit) else re.replace(v, lit)
        }

        /** ruleContent.replaceRegex：一条或多条 `##正则##替换`（也可以不写开头的 ##） */
        fun applyReplaceRegex(text: String, rule: String): String {
            var r = rule.trim()
            if (r.isEmpty()) return text
            if (r.startsWith("##")) r = r.substring(2)
            val parts = r.split("##")
            var out = text
            var i = 0
            while (i < parts.size) {
                var pat = parts[i]
                var first = false
                var rep = parts.getOrNull(i + 1) ?: ""
                if (rep.endsWith("#")) { first = true; rep = rep.dropLast(1) }
                if (pat.isNotEmpty()) runCatching { Regex(pat, RegexOption.MULTILINE) }.getOrNull()?.let { out = replaceRegex(it, out, rep, first) }
                i += 2
                pat = ""
            }
            return out
        }
    }

    private fun rawOf(c: Any?): String? = when (c) {
        null -> null
        is String -> c
        is Element -> c.outerHtml()
        is JsonElement -> JsonPath.stringOf(c)
        is List<*> -> c.mapNotNull { rawOf(it) }.joinToString("\n")
        else -> c.toString()
    }

    private fun stringOf(v: Any?): String? = when (v) {
        null -> null
        is String -> v
        is Element -> v.text()
        is JsonElement -> JsonPath.stringOf(v)
        is List<*> -> v.mapNotNull { stringOf(it) }.joinToString("\n")
        else -> v.toString()
    }
}

/** 一次书源操作的上下文：书源、变量、请求、日志 */
class RuleContext(
    val vars: MutableMap<String, String> = HashMap(),
    val logger: ((String) -> Unit)? = null,
    val ajaxImpl: ((String, String) -> String)? = null,
    val jsSource: JsSource? = null,
    var jsBook: JsBook? = null,
    val extraBindings: MutableMap<String, Any?> = HashMap(),
) {
    fun log(msg: String) { logger?.invoke(msg) }
    fun ajax(url: String, base: String): String = ajaxImpl?.invoke(url, base) ?: throw RuleError("这里不能发请求")
}
