package com.vplayer.app.book.rule

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.mozilla.javascript.ClassShutter
import org.mozilla.javascript.ConsString
import org.mozilla.javascript.Context
import org.mozilla.javascript.ContextFactory
import org.mozilla.javascript.NativeArray
import org.mozilla.javascript.NativeObject
import org.mozilla.javascript.ScriptableObject
import org.mozilla.javascript.Undefined
import org.mozilla.javascript.Wrapper
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** JS 里的 java.getString 等要回调当前规则上下文 */
interface RuleHost {
    fun hostGetString(rule: String): String
    fun hostGetStringList(rule: String): List<String>
    fun hostAjax(urlRule: String): String
    fun hostLog(msg: String)
    val vars: MutableMap<String, String>
}

class JsError(msg: String) : Exception(msg)

/**
 * v1.6 书源 JS（Mozilla Rhino，解释模式；Legado 也用 Rhino）。
 * - 只开放标准对象（initSafeStandardObjects：没有 Packages / java.* 包访问），ClassShutter 只放行下面几个辅助类
 * - 每段脚本最多运行 [timeoutMs]（指令计数检查），超时抛 JsError
 * - 返回值：脚本里给 result 重新赋了值就用 result，否则用最后一个表达式的值
 */
object JsEngine {
    var timeoutMs = 10_000L

    private val allowed = setOf(
        JsHelper::class.java.name, JsSource::class.java.name, JsBook::class.java.name,
        "java.lang.String", "java.lang.Integer", "java.lang.Long", "java.lang.Double", "java.lang.Boolean",
    )

    private class Factory : ContextFactory() {
        override fun makeContext(): Context {
            val cx = super.makeContext()
            cx.optimizationLevel = -1
            cx.languageVersion = Context.VERSION_ES6
            cx.instructionObserverThreshold = 5_000
            cx.wrapFactory.isJavaPrimitiveWrap = false
            return cx
        }

        override fun observeInstructionCount(cx: Context, instructionCount: Int) {
            val deadline = cx.getThreadLocal("deadline") as? Long ?: return
            if (System.currentTimeMillis() > deadline) throw Error("JS 运行超过 ${timeoutMs / 1000} 秒，已停止")
        }

        override fun hasFeature(cx: Context?, featureIndex: Int): Boolean =
            if (featureIndex == Context.FEATURE_ENHANCED_JAVA_ACCESS) false else super.hasFeature(cx, featureIndex)
    }

    private val factory = Factory()

    /**
     * @param bindings 变量：result / baseUrl / key / page / src / title 等（String、Number、List、JsonElement）
     */
    fun eval(code: String, bindings: Map<String, Any?>, host: RuleHost?, source: JsSource? = null, book: JsBook? = null): Any? {
        val cx = factory.enterContext()
        try {
            cx.putThreadLocal("deadline", System.currentTimeMillis() + timeoutMs)
            runCatching { cx.setClassShutter(ClassShutter { it in allowed }) }
            val scope = cx.initSafeStandardObjects()
            val helper = JsHelper(host, cx, scope)
            ScriptableObject.putProperty(scope, "java", Context.javaToJS(helper, scope))
            ScriptableObject.putProperty(scope, "source", source?.let { Context.javaToJS(it, scope) })
            ScriptableObject.putProperty(scope, "book", book?.let { Context.javaToJS(it, scope) })
            val sentinel = Any()
            var initialResult: Any? = sentinel
            for ((k, v) in bindings) {
                val jv = toJs(cx, scope, v)
                if (k == "result") initialResult = jv
                ScriptableObject.putProperty(scope, k, jv)
            }
            if ("result" !in bindings) ScriptableObject.putProperty(scope, "result", null)
            val ret = cx.evaluateString(scope, code, "rule", 1, null)
            val r = ScriptableObject.getProperty(scope, "result")
            val changed = if ("result" in bindings) r !== initialResult else r != null && r != ScriptableObject.NOT_FOUND
            val pick = if (changed || ret == null || ret is Undefined) r else ret
            return fromJs(pick)
        } catch (e: org.mozilla.javascript.RhinoException) {
            throw JsError("JS 出错：${e.details()}（第 ${e.lineNumber()} 行）")
        } catch (e: Error) {
            throw JsError(e.message ?: "JS 出错")
        } finally {
            Context.exit()
        }
    }

    private fun toJs(cx: Context, scope: org.mozilla.javascript.Scriptable, v: Any?): Any? = when (v) {
        null -> null
        is String, is Number, is Boolean -> v
        is JsonElement -> jsonToJs(cx, scope, v)
        is List<*> -> cx.newArray(scope, v.map { toJs(cx, scope, it) }.toTypedArray())
        is Map<*, *> -> cx.newObject(scope).also { o -> v.forEach { (k, x) -> ScriptableObject.putProperty(o, k.toString(), toJs(cx, scope, x)) } }
        else -> v.toString()
    }

    private fun jsonToJs(cx: Context, scope: org.mozilla.javascript.Scriptable, e: JsonElement): Any? = when (e) {
        is JsonNull -> null
        is JsonPrimitive -> if (e.isString) e.content else e.content.toLongOrNull() ?: e.content.toDoubleOrNull() ?: e.content.toBooleanStrictOrNull() ?: e.content
        is JsonArray -> cx.newArray(scope, e.map { jsonToJs(cx, scope, it) }.toTypedArray())
        is JsonObject -> cx.newObject(scope).also { o -> e.forEach { (k, x) -> ScriptableObject.putProperty(o, k, jsonToJs(cx, scope, x)) } }
    }

    /** JS 值 → String / List / JsonElement / null */
    fun fromJs(v: Any?): Any? = when (v) {
        null, is Undefined -> null
        ScriptableObject.NOT_FOUND -> null
        is ConsString -> v.toString()
        is CharSequence -> v.toString()
        is Double -> if (v % 1.0 == 0.0 && !v.isInfinite() && Math.abs(v) < 1e15) v.toLong().toString() else v.toString()
        is Float -> fromJs(v.toDouble())
        is Number -> v.toString()
        is Boolean -> v.toString()
        is NativeArray -> v.toArray().map { fromJs(it) }
        is NativeObject -> toJson(v)
        is Wrapper -> fromJs(v.unwrap())
        else -> v.toString()
    }

    private fun toJson(v: Any?): JsonElement = when (v) {
        null, is Undefined -> JsonNull
        is NativeArray -> JsonArray(v.toArray().map { toJson(it) })
        is NativeObject -> JsonObject(v.ids.associate { k -> k.toString() to toJson(v.get(k.toString(), v)) })
        is Boolean -> JsonPrimitive(v)
        is Number -> fromJs(v).let { s -> JsonPrimitive((s as String).toLongOrNull() ?: v.toDouble()) }
        is Wrapper -> toJson(v.unwrap())
        else -> JsonPrimitive(v.toString())
    }
}

/** JS 里的 `java` 对象（Legado 常用函数的子集）。不支持的函数调用时 Rhino 会报「找不到函数」 */
class JsHelper internal constructor(private val host: RuleHost?, private val cx: Context, private val scope: org.mozilla.javascript.Scriptable) {
    fun ajax(url: Any?): String = host?.hostAjax(url?.toString() ?: "") ?: throw JsError("这里不能发请求")
    fun getString(rule: String?): String = host?.hostGetString(rule ?: "") ?: ""
    fun getStringList(rule: String?): Any = cx.newArray(scope, (host?.hostGetStringList(rule ?: "") ?: emptyList()).toTypedArray<Any>())
    fun put(key: String?, value: Any?): Any? { host?.vars?.put(key ?: "", JsEngine.fromJs(value)?.toString() ?: ""); return value }
    fun get(key: String?): String = host?.vars?.get(key ?: "") ?: ""
    fun base64Encode(s: String?): String = java.util.Base64.getEncoder().encodeToString((s ?: "").toByteArray())
    fun base64Decode(s: String?): String = runCatching { String(java.util.Base64.getMimeDecoder().decode((s ?: "").trim())) }.getOrDefault("")
    fun base64Decode(s: String?, charset: String?): String = runCatching {
        String(java.util.Base64.getMimeDecoder().decode((s ?: "").trim()), java.nio.charset.Charset.forName(BookHttp.normalize(charset ?: "UTF-8")))
    }.getOrDefault("")
    fun md5Encode(s: String?): String = MessageDigest.getInstance("MD5").digest((s ?: "").toByteArray()).joinToString("") { "%02x".format(it) }
    fun md5Encode16(s: String?): String = md5Encode(s).substring(8, 24)
    fun encodeURI(s: String?): String = java.net.URLEncoder.encode(s ?: "", "UTF-8")
    fun encodeURI(s: String?, enc: String?): String = java.net.URLEncoder.encode(s ?: "", BookHttp.normalize(enc ?: "UTF-8"))
    fun timeFormat(t: Any?): String {
        val ms = (JsEngine.fromJs(t)?.toString()?.toDoubleOrNull() ?: 0.0).toLong()
        return SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.CHINA).format(Date(ms))
    }
    fun htmlFormat(s: String?): String = HtmlText.format(s ?: "", "")
    fun log(msg: Any?): Any? { host?.hostLog(JsEngine.fromJs(msg)?.toString() ?: "null"); return msg }
    fun toast(msg: Any?) { log(msg) }
    fun longToast(msg: Any?) { log(msg) }
    fun startBrowser(url: String?, title: String?): Nothing = throw JsError("不支持 startBrowser（网页登录 / 验证）")
    fun webView(html: String?, url: String?, js: String?): Nothing = throw JsError("不支持 webView")
}

class JsSource(private val url: String, private val name: String) {
    fun getKey(): String = url
    fun getBookSourceUrl(): String = url
    fun getBookSourceName(): String = name
    fun getVariable(): String = ""
}

class JsBook(private val name: String, private val author: String, private val bookUrl: String, private val tocUrl: String) {
    fun getName() = name
    fun getAuthor() = author
    fun getBookUrl() = bookUrl
    fun getTocUrl() = tocUrl
}
