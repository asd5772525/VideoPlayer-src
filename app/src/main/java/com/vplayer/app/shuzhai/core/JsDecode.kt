package com.vplayer.app.shuzhai.core

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.sqrt
import kotlin.math.truncate

/**
 * 网站混淆脚本解码（移植自 shuzhai crawler/jsdecode.py）：
 * Dean Edwards P.A.C.K.E.R. 解包 + 极简 JS 表达式求值（腾讯动漫 nonce 用）。不依赖 JS 引擎。
 */
object JsDecode {
    private val PACK_RE = Regex("""\}\s*\(\s*'((?:[^'\\]|\\.)*)'\s*,\s*(\d+)\s*,\s*(\d+)\s*,\s*'((?:[^'\\]|\\.)*)'\.split\('\|'\)""", RegexOption.DOT_MATCHES_ALL)

    fun unesc(s: String): String = Regex("""\\(.)""").replace(s) { m ->
        when (val c = m.groupValues[1]) { "n" -> "\n"; "t" -> "\t"; "r" -> "\r"; else -> c }
    }

    fun packed(s: String) = Regex("""eval\s*\(\s*function\s*\(\s*p\s*,\s*a\s*,\s*c\s*,\s*k\s*,\s*e\s*,\s*[rd]\s*\)""").containsMatchIn(s)

    fun unpack(s: String): String {
        val m = PACK_RE.find(s) ?: throw RuntimeException("无法识别的加密脚本")
        val p = unesc(m.groupValues[1]); val a = m.groupValues[2].toInt(); val c = m.groupValues[3].toInt()
        val k = unesc(m.groupValues[4]).split("|")
        fun enc(n: Int): String {
            val r = n % a
            val ch = if (r > 35) (r + 29).toChar().toString() else "0123456789abcdefghijklmnopqrstuvwxyz"[r].toString()
            return (if (n < a) "" else enc(n / a)) + ch
        }
        val d = HashMap<String, String>()
        for (i in c - 1 downTo 0) { val key = enc(i); d[key] = if (i < k.size && k[i].isNotEmpty()) k[i] else key }
        return Regex("""\b\w+\b""").replace(p) { x -> d[x.value] ?: x.value }
    }

    // ---------------- 极简 JS 求值 ----------------
    class Obj(val n: String = "")
    data class Fn(val name: String)
    private val MATH = Obj("Math")
    private val TOK = Regex("""\s*(\d*\.\d+|\d+|'(?:[^'\\]|\\.)*'|"(?:[^"\\]|\\.)*"|[A-Za-z_$][\w$]*|===|!==|==|!=|<=|>=|&&|\|\||<<|>>|[!~+\-*/%&|^().,\[\]{}<>?:])""")
    private val PREC = mapOf("||" to 1, "&&" to 2, "|" to 3, "^" to 4, "&" to 5, "==" to 6, "!=" to 6, "===" to 6, "!==" to 6,
        "<" to 7, ">" to 7, "<=" to 7, ">=" to 7, "<<" to 8, ">>" to 8, "+" to 9, "-" to 9, "*" to 10, "/" to 10, "%" to 10)

    fun num(v: Any?): Double = when (v) {
        is Boolean -> if (v) 1.0 else 0.0
        is Double -> v
        is Number -> v.toDouble()
        null -> 0.0
        is String -> {
            val s = v.trim()
            if (s.isEmpty()) 0.0
            else if (s.lowercase().startsWith("0x")) s.substring(2).toLongOrNull(16)?.toDouble() ?: Double.NaN
            else s.toDoubleOrNull() ?: Double.NaN
        }
        else -> Double.NaN
    }

    fun numStr(v: Any?): String {
        val n = num(v)
        if (n.isNaN()) return "NaN"
        if (n.isInfinite()) return if (n > 0) "Infinity" else "-Infinity"
        if (n == floor(n) && abs(n) < 1e15) return n.toLong().toString()
        return n.toString()
    }

    fun truthy(v: Any?): Boolean = when (v) {
        is Obj, is List<*>, is Fn -> true
        is String -> v != ""
        is Double -> !v.isNaN() && v != 0.0
        is Boolean -> v
        null -> false
        else -> true
    }

    private fun i32(x0: Any?): Int {
        val x = num(x0)
        if (x.isNaN() || x.isInfinite()) return 0
        return (truncate(x).toLong() and 0xFFFFFFFFL).toInt()
    }

    private fun parseInt(s0: Any?, base0: Int): Double {
        val s = (if (s0 is String) s0 else numStr(s0)).trim()
        val base = if (base0 == 0) 10 else base0
        val m = Regex("""^[+-]?[0-9a-zA-Z]+""").find(s) ?: return Double.NaN
        val t = m.value
        val digits = "0123456789abcdefghijklmnopqrstuvwxyz".take(base)
        val out = StringBuilder()
        for (ch in t.trimStart('+', '-').lowercase()) { if (ch !in digits) break; out.append(ch) }
        if (out.isEmpty()) return Double.NaN
        return (out.toString().toLongOrNull(base)?.toDouble() ?: Double.NaN) * (if (t.startsWith("-")) -1 else 1)
    }

    private class P(src: String) {
        val t = TOK.findAll(src).map { it.groupValues[1] }.toList()
        var p = 0
        fun peek(): String? = t.getOrNull(p)
        fun next(): String? = t.getOrNull(p).also { p++ }

        fun expr(mn: Int = 0): Any? {
            val l = binary(mn)
            if (mn == 0 && peek() == "?") {
                next(); val a = expr(); next(); val b = expr()
                return if (truthy(l)) a else b
            }
            return l
        }

        fun binary(mn: Int): Any? {
            var l = unary()
            while (true) {
                val op = peek() ?: break
                val pr = PREC[op] ?: break
                if (pr <= mn) break
                next(); val r = binary(pr)
                l = when (op) { "&&" -> if (truthy(l)) r else l; "||" -> if (truthy(l)) l else r; else -> bin(op, l, r) }
            }
            return l
        }

        fun bin(op: String, a: Any?, b: Any?): Any? {
            if (op == "+" && (a is String || b is String)) return (if (a is String) a else numStr(a)) + (if (b is String) b else numStr(b))
            if (op == "===" || op == "!==") {
                val eq = (a is String) == (b is String) && (if (a is String) a == b else num(a) == num(b))
                return if (op == "===") eq else !eq
            }
            if (op in setOf("<", ">", "<=", ">=") && a is String && b is String) {
                val c = a.compareTo(b)
                return when (op) { "<" -> c < 0; ">" -> c > 0; "<=" -> c <= 0; else -> c >= 0 }
            }
            val x = num(a); val y = num(b)
            return when (op) {
                "/" -> if (y != 0.0) x / y else if (x == 0.0 || x.isNaN()) Double.NaN else if (x > 0) Double.POSITIVE_INFINITY else Double.NEGATIVE_INFINITY
                "%" -> if (y != 0.0) x.rem(y) else Double.NaN
                "&" -> (i32(x) and i32(y)).toDouble()
                "|" -> (i32(x) or i32(y)).toDouble()
                "^" -> (i32(x) xor i32(y)).toDouble()
                "<<" -> (i32(x) shl (i32(y) and 31)).toDouble()
                ">>" -> (i32(x) shr (i32(y) and 31)).toDouble()
                "==" -> x == y; "!=" -> x != y; "<" -> x < y; ">" -> x > y; "<=" -> x <= y; ">=" -> x >= y
                "+" -> x + y; "-" -> x - y; "*" -> x * y
                else -> Double.NaN
            }
        }

        fun unary(): Any? = when (peek()) {
            "!" -> { next(); !truthy(unary()) }
            "~" -> { next(); i32(unary()).inv().toDouble() }
            "-" -> { next(); -num(unary()) }
            "+" -> { next(); num(unary()) }
            else -> postfix(primary())
        }

        fun primary(): Any? {
            val t = next() ?: throw RuntimeException("表达式不完整")
            if (t == "(") { val v = expr(); next(); return v }
            if (Regex("""\d*\.?\d+""").matches(t)) return t.toDouble()
            if (t[0] == '\'' || t[0] == '"') return unesc(t.substring(1, t.length - 1))
            if (t == "true" || t == "false") return t == "true"
            if (t == "null") return null
            if (t == "Math") return MATH
            if (t == "parseInt" || t == "Number" || t == "String") return Fn(t)
            if (t == "[") {
                val items = ArrayList<Any?>()
                while (peek() != "]" && peek() != null) { items += expr(); if (peek() == ",") next() }
                next(); return items
            }
            if (t == "{") {
                var d = 1
                while (d > 0) { val x = next() ?: break; if (x == "{") d++ else if (x == "}") d-- }
                return Obj("{}")
            }
            return Obj(t)
        }

        fun args(): List<Any?> {
            val a = ArrayList<Any?>(); next()
            while (peek() != ")" && peek() != null) { a += expr(); if (peek() == ",") next() }
            next(); return a
        }

        fun postfix(v0: Any?): Any? {
            var v = v0
            while (true) {
                val t = peek()
                when {
                    t == "." -> { next(); val name = next() ?: ""; val a = if (peek() == "(") args() else emptyList(); v = member(v, name, a) }
                    t == "(" && v is Fn -> {
                        val a = args(); val x = a.firstOrNull() ?: 0.0
                        v = when (v.name) {
                            "parseInt" -> parseInt(x, if (a.size > 1) num(a[1]).toInt() else 10)
                            "Number" -> num(x)
                            else -> if (x is String) x else numStr(x)
                        }
                    }
                    t == "(" && v is Obj -> args()
                    t == "[" -> {
                        next(); val i = expr(); next()
                        val k = num(i).let { if (it.isNaN()) -1 else it.toInt() }
                        v = when (v) {
                            is String -> if (k in v.indices) v[k].toString() else null
                            is List<*> -> v.getOrNull(k)
                            else -> null
                        }
                    }
                    else -> return v
                }
            }
        }

        fun member(v: Any?, name: String, a: List<Any?>): Any? {
            if (v === MATH) {
                val x = if (a.isNotEmpty()) num(a[0]) else 0.0
                return runCatching {
                    when (name) {
                        "round" -> floor(x + 0.5); "floor" -> floor(x); "ceil" -> ceil(x); "abs" -> abs(x)
                        "max" -> a.maxOf { num(it) }; "min" -> a.minOf { num(it) }; "pow" -> Math.pow(x, num(a[1]))
                        "sqrt" -> sqrt(x); "trunc" -> truncate(x); "PI" -> Math.PI
                        else -> Double.NaN
                    }
                }.getOrDefault(Double.NaN)
            }
            if (v is String) {
                fun g(i: Int, d: Int = 0) = if (a.size > i) num(a[i]).toInt() else d
                when (name) {
                    "length" -> return v.length.toDouble()
                    "substring" -> { var s = g(0).coerceAtLeast(0).coerceAtMost(v.length); var e = g(1, v.length).coerceAtLeast(0).coerceAtMost(v.length); if (s > e) { val t = s; s = e; e = t }; return v.substring(s, e) }
                    "substr" -> { val s = pyIdx(g(0), v.length); val r = v.substring(s); val n = g(1, r.length).coerceIn(0, r.length); return r.substring(0, n) }
                    "slice" -> { val s = pyIdx(g(0), v.length); val e = if (a.size > 1) pyIdx(g(1), v.length) else v.length; return if (s < e) v.substring(s, e) else "" }
                    "charCodeAt" -> { val i = g(0); return if (i in v.indices) v[i].code.toDouble() else Double.NaN }
                    "charAt" -> { val i = g(0); return if (i in v.indices) v[i].toString() else "" }
                    "indexOf" -> return v.indexOf((a.firstOrNull() as? String) ?: "").toDouble()
                    "toString", "trim" -> return v.trim()
                }
            }
            if (name == "toString") return if (v is String) v else numStr(v)
            if (name == "length" && v is List<*>) return v.size.toDouble()
            return Obj(name)
        }

        private fun pyIdx(i: Int, n: Int) = (if (i < 0) n + i else i).coerceIn(0, n)
    }

    fun evaluate(src: String): Any? = P(src).expr()
}
