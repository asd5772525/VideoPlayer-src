package com.vplayer.app.book.rule

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * v1.6 书源规则里的 JSONPath（常用子集，自己实现，不引入 json-path 库）：
 * $  .key  ['key']  ..key（递归）  .*  [*]  [n]  [-n]  [a,b]  [start:end]  [?(@.k == 'v')]  [?(@.k)]
 */
object JsonPath {
    val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parse(text: String): JsonElement? = runCatching { json.parseToJsonElement(text.trim()) }.getOrNull()

    fun looksLikeJson(text: String): Boolean {
        val t = text.trimStart()
        return (t.startsWith("{") || t.startsWith("[")) && parse(t) != null
    }

    sealed interface Step
    data class Key(val name: String) : Step
    data class Deep(val name: String) : Step      // ..name ，name = "*" 表示所有后代
    data object Wild : Step
    data class Index(val idx: List<Int>) : Step
    data class Slice(val start: Int?, val end: Int?) : Step
    data class Filter(val path: String, val op: String?, val value: String?) : Step

    fun compile(path: String): List<Step> {
        var p = path.trim()
        if (p.startsWith("@json:")) p = p.substring(6).trim()
        if (p.startsWith("$")) p = p.substring(1) else if (!p.startsWith(".") && !p.startsWith("[")) p = ".$p"
        val steps = ArrayList<Step>()
        var i = 0
        while (i < p.length) {
            val c = p[i]
            when {
                p.startsWith("..", i) -> {
                    i += 2
                    val (name, n) = readName(p, i); i = n
                    if (name.isEmpty() && i < p.length && p[i] == '[') {
                        steps += Deep("*")
                    } else steps += Deep(name.ifEmpty { "*" })
                }
                c == '.' -> {
                    i++
                    val (name, n) = readName(p, i); i = n
                    if (name == "*") steps += Wild else if (name.isNotEmpty()) steps += Key(name)
                }
                c == '[' -> {
                    val end = matchBracket(p, i)
                    val inner = p.substring(i + 1, end).trim()
                    i = end + 1
                    steps += bracket(inner)
                }
                else -> {
                    val (name, n) = readName(p, i); i = maxOf(n, i + 1)
                    if (name.isNotEmpty()) steps += Key(name)
                }
            }
        }
        return steps
    }

    private fun readName(p: String, from: Int): Pair<String, Int> {
        var i = from
        while (i < p.length && p[i] != '.' && p[i] != '[') i++
        return p.substring(from, i).trim() to i
    }

    private fun matchBracket(p: String, open: Int): Int {
        var depth = 0; var q: Char? = null
        for (i in open until p.length) {
            val c = p[i]
            if (q != null) { if (c == q) q = null; continue }
            when (c) { '\'', '"' -> q = c; '[' -> depth++; ']' -> { depth--; if (depth == 0) return i } }
        }
        return p.length - 1
    }

    private fun bracket(inner: String): Step {
        if (inner == "*") return Wild
        if (inner.startsWith("?")) {
            val body = inner.removePrefix("?").trim().removePrefix("(").removeSuffix(")").trim()
            val m = Regex("^@\\.?([\\w.]+)\\s*(==|!=|>=|<=|>|<|=~)?\\s*(.*)$").find(body)
                ?: return Filter(body, null, null)
            val v = m.groupValues[3].trim().takeIf { it.isNotEmpty() }?.trim('\'', '"')
            return Filter(m.groupValues[1], m.groupValues[2].ifEmpty { null }, v)
        }
        if (inner.startsWith("'") || inner.startsWith("\"")) {
            val names = inner.split(',').map { it.trim().trim('\'', '"') }
            return if (names.size == 1) Key(names[0]) else Filter("__keys__", null, names.joinToString("\u0000"))
        }
        if (inner.contains(':')) {
            val (a, b) = inner.split(':', limit = 2)
            return Slice(a.trim().toIntOrNull(), b.trim().toIntOrNull())
        }
        val idx = inner.split(',').mapNotNull { it.trim().toIntOrNull() }
        return if (idx.isNotEmpty()) Index(idx) else Key(inner)
    }

    fun read(root: JsonElement, path: String): List<JsonElement> {
        var cur: List<JsonElement> = listOf(root)
        for (s in compile(path)) {
            cur = cur.flatMap { apply(it, s) }
            if (cur.isEmpty()) break
        }
        return cur
    }

    private fun apply(e: JsonElement, s: Step): List<JsonElement> = when (s) {
        is Key -> when (e) {
            is JsonObject -> listOfNotNull(e[s.name])
            // 对数组取 key：对每一项取（宽松，和 Legado 的常见写法一致）
            is JsonArray -> e.mapNotNull { (it as? JsonObject)?.get(s.name) }
            else -> emptyList()
        }
        is Wild -> when (e) { is JsonObject -> e.values.toList(); is JsonArray -> e.toList(); else -> emptyList() }
        is Deep -> deep(e, s.name)
        is Index -> (e as? JsonArray)?.let { a -> s.idx.mapNotNull { i -> a.getOrNull(if (i < 0) a.size + i else i) } } ?: emptyList()
        is Slice -> (e as? JsonArray)?.let { a ->
            val st = (s.start ?: 0).let { if (it < 0) a.size + it else it }.coerceIn(0, a.size)
            val en = (s.end ?: a.size).let { if (it < 0) a.size + it else it }.coerceIn(0, a.size)
            if (st < en) a.subList(st, en) else emptyList()
        } ?: emptyList()
        is Filter -> filter(e, s)
    }

    private fun deep(e: JsonElement, name: String): List<JsonElement> {
        val out = ArrayList<JsonElement>()
        fun walk(x: JsonElement) {
            when (x) {
                is JsonObject -> { if (name == "*") out.addAll(x.values) else x[name]?.let { out.add(it) }; x.values.forEach { walk(it) } }
                is JsonArray -> { if (name == "*") out.addAll(x); x.forEach { walk(it) } }
                else -> {}
            }
        }
        walk(e)
        return out
    }

    private fun filter(e: JsonElement, s: Filter): List<JsonElement> {
        if (s.path == "__keys__") {
            val o = e as? JsonObject ?: return emptyList()
            return s.value!!.split('\u0000').mapNotNull { o[it] }
        }
        val items = when (e) { is JsonArray -> e.toList(); is JsonObject -> e.values.toList(); else -> return emptyList() }
        return items.filter { item ->
            val v = read(item, "$." + s.path).firstOrNull()
            val sv = v?.let { stringOf(it) }
            when (s.op) {
                null -> v != null && v !is JsonNull
                "==", "=" -> sv == s.value
                "!=" -> sv != s.value
                ">" -> (sv?.toDoubleOrNull() ?: return@filter false) > (s.value?.toDoubleOrNull() ?: 0.0)
                "<" -> (sv?.toDoubleOrNull() ?: return@filter false) < (s.value?.toDoubleOrNull() ?: 0.0)
                ">=" -> (sv?.toDoubleOrNull() ?: return@filter false) >= (s.value?.toDoubleOrNull() ?: 0.0)
                "<=" -> (sv?.toDoubleOrNull() ?: return@filter false) <= (s.value?.toDoubleOrNull() ?: 0.0)
                "=~" -> sv != null && runCatching { Regex(s.value!!.trim('/')).containsMatchIn(sv) }.getOrDefault(false)
                else -> false
            }
        }
    }

    fun stringOf(e: JsonElement): String = when (e) {
        is JsonNull -> ""
        is JsonPrimitive -> e.content
        else -> e.toString()
    }
}
