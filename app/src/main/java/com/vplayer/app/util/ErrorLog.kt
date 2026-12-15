package com.vplayer.app.util

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * v1.6.1 报错日志。
 * - 崩溃（未捕获异常、协程异常）和非致命错误（播放 / 换内核、书源规则、下载、配置同步、书源订阅、更新）都写成一行 JSON，
 *   追加到 files/logs/errors.jsonl，超过 [MAX_FILE] 轮转成 errors.1.jsonl（只留一份旧的）。
 * - 每条：时间、App 版本 / versionCode、机型、Android SDK、ABI、分类、消息、堆栈、出错时在做什么（step）、堆栈签名（相同堆栈合并计数）。
 * - 写入前统一打码（[LogMask]）：网址只留协议和路径形状、主机名打码；Cookie / Authorization / token 之类的值一律去掉。
 * - 默认只存在手机里。「上传错误日志到后台」打开后才由 [LogUploader] 分批上传（默认关）。
 * 没有 init（纯 JVM 单元测试）时只记在内存里。
 */
object ErrorLog {
    const val MAX_FILE = 256 * 1024L
    const val MAX_STACK = 8_000
    const val MAX_MSG = 600
    const val MAX_MEMORY = 300

    object Cat {
        const val CRASH = "crash"
        const val COROUTINE = "coroutine"
        const val PLAYER = "player"
        const val KERNEL = "kernel"
        const val BOOK = "book"
        const val DOWNLOAD = "download"
        const val CONFIG = "config"
        const val SUBSCRIPTION = "subscription"
        const val UPDATE = "update"
        const val OTHER = "other"
        val ALL = listOf(CRASH, COROUTINE, PLAYER, KERNEL, BOOK, DOWNLOAD, CONFIG, SUBSCRIPTION, UPDATE, OTHER)
        fun label(c: String) = when (c) {
            CRASH -> "崩溃"; COROUTINE -> "后台任务"; PLAYER -> "播放"; KERNEL -> "内核"; BOOK -> "书斋"; DOWNLOAD -> "下载"
            CONFIG -> "配置同步"; SUBSCRIPTION -> "书源订阅"; UPDATE -> "更新"; else -> "其它"
        }
    }

    data class EnvInfo(val ver: String, val code: Int, val model: String, val sdk: Int, val abi: String)

    @Volatile var dir: File? = null
        private set

    /** 设备 / 版本信息；单元测试里可以换掉 */
    @Volatile var env: () -> EnvInfo = { defaultEnv }
    private val defaultEnv: EnvInfo by lazy {
        val ver = runCatching { com.vplayer.app.BuildConfig.VERSION_NAME }.getOrDefault("?")
        val code = runCatching { com.vplayer.app.BuildConfig.VERSION_CODE }.getOrDefault(0)
        runCatching {
            EnvInfo(ver, code, listOfNotNull(android.os.Build.MANUFACTURER, android.os.Build.MODEL).joinToString(" ").ifBlank { "?" },
                android.os.Build.VERSION.SDK_INT, android.os.Build.SUPPORTED_ABIS?.firstOrNull().orEmpty())
        }.getOrDefault(EnvInfo(ver, code, "?", 0, ""))
    }

    /** 记下一条后的回调（App 用它在开了上传时排一次上传任务） */
    @Volatile var onRecorded: (() -> Unit)? = null
    @Volatile var clock: () -> Long = { System.currentTimeMillis() }

    private val lock = Any()
    private val memory = ArrayList<ErrorEntry>()
    private val memChecks = LinkedHashMap<String, CheckReport>()
    internal val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }

    fun init(filesDir: File) {
        dir = File(filesDir, "logs").apply { mkdirs() }
    }

    /** 非致命错误 */
    fun record(cat: String, msg: String, t: Throwable? = null, step: String = ""): ErrorEntry? = runCatching {
        val e = build(cat, msg, t, step)
        write(e)
        runCatching { onRecorded?.invoke() }
        e
    }.getOrNull()

    /** 崩溃：同步写完再交给系统（进程马上就没了，不触发上传回调） */
    fun recordCrash(thread: Thread, t: Throwable, cat: String = Cat.CRASH): ErrorEntry? = runCatching {
        val e = build(cat, "${t.javaClass.name}: ${t.message.orEmpty()}", t, "线程 ${thread.name}")
        write(e)
        e
    }.getOrNull()

    fun build(cat: String, msg: String, t: Throwable?, step: String): ErrorEntry {
        val en = env()
        val stack = t?.let { stackOf(it) }.orEmpty()
        val c = if (cat in Cat.ALL) cat else Cat.OTHER
        val m = LogMask.mask(msg).take(MAX_MSG)
        val now = clock()
        return ErrorEntry(
            id = UUID.randomUUID().toString().replace("-", "").take(12), time = now,
            ver = en.ver, code = en.code, model = en.model, sdk = en.sdk, abi = en.abi,
            cat = c, msg = m, stack = LogMask.mask(stack).take(MAX_STACK), step = LogMask.mask(step).take(MAX_MSG),
            sig = signature(c, t, m),
        )
    }

    fun stackOf(t: Throwable): String = StringWriter().also { t.printStackTrace(PrintWriter(it)) }.toString()

    /**
     * 堆栈签名：分类 + 异常类型 + 前 6 个调用帧（去掉行号，换个版本行号变了也算同一个问题）。没有堆栈时用消息（去掉数字）。
     */
    fun signature(cat: String, t: Throwable?, msg: String): String {
        val base = if (t != null) {
            val root = generateSequence(t) { it.cause?.takeIf { c -> c !== it } }.take(5).last()
            val frames = (root.stackTrace.takeIf { it.isNotEmpty() } ?: t.stackTrace).take(6).joinToString("|") { "${it.className}.${it.methodName}" }
            "$cat|${root.javaClass.name}|$frames"
        } else "$cat|${msg.replace(Regex("\\d+"), "#").take(160)}"
        return sha(base).take(12)
    }

    internal fun sha(s: String): String = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun write(e: ErrorEntry) {
        synchronized(lock) {
            memory.add(e)
            if (memory.size > MAX_MEMORY) memory.removeAt(0)
            val d = dir ?: return
            runCatching {
                val f = File(d, "errors.jsonl")
                if (f.length() > MAX_FILE) { File(d, "errors.1.jsonl").delete(); f.renameTo(File(d, "errors.1.jsonl")) }
                f.appendText(json.encodeToString(e) + "\n")
            }
        }
    }

    /** 所有记录，新的在前 */
    fun entries(): List<ErrorEntry> = synchronized(lock) {
        val d = dir ?: return memory.sortedByDescending { it.time }
        listOf("errors.1.jsonl", "errors.jsonl").map { File(d, it) }.filter { it.exists() }.flatMap { f ->
            runCatching { f.readLines() }.getOrDefault(emptyList()).mapNotNull { l -> l.takeIf { it.isNotBlank() }?.let { runCatching { json.decodeFromString<ErrorEntry>(it) }.getOrNull() } }
        }.sortedByDescending { it.time }
    }

    /** 相同堆栈签名合并成一组（次数、第一次 / 最近一次），最近的在前 */
    fun groups(list: List<ErrorEntry> = entries()): List<ErrorGroup> =
        list.groupBy { it.sig }.map { (_, es) -> ErrorGroup(es.maxBy { it.time }, es.size, es.minOf { it.time }) }.sortedByDescending { it.latest.time }

    fun clear() = synchronized(lock) {
        memory.clear(); memChecks.clear()
        dir?.let { d -> listOf("errors.jsonl", "errors.1.jsonl", "checks.json", "upload.json").forEach { File(d, it).delete() } }
        Unit
    }

    // ---------- 书源检测 / 调试结果（给后台「书源测试」看） ----------

    /** 每个书源只留最新一次（按 bookSourceUrl 的哈希，后台用同样的算法对应到自己粘贴的书源，不上传地址本身） */
    fun recordCheck(sourceUrl: String, name: String, kind: String, status: String, ok: Boolean, step: String, ms: Long, error: String) {
        runCatching {
            val en = env()
            val r = CheckReport(h = sourceHash(sourceUrl), name = LogMask.mask(name).take(80), kind = kind, status = status, ok = ok,
                step = step, ms = ms, error = LogMask.mask(error).take(300), time = clock(), ver = en.ver)
            synchronized(lock) {
                val all = LinkedHashMap(checksLocked())
                all.remove(r.h); all[r.h] = r
                while (all.size > 500) all.remove(all.keys.first())
                memChecks.clear(); memChecks.putAll(all)
                dir?.let { d -> runCatching { File(d, "checks.json").writeText(json.encodeToString(all.values.toList())) } }
            }
            runCatching { onRecorded?.invoke() }
        }
    }

    fun checks(): List<CheckReport> = synchronized(lock) { checksLocked().values.sortedByDescending { it.time } }

    private fun checksLocked(): Map<String, CheckReport> {
        val d = dir ?: return memChecks
        val f = File(d, "checks.json")
        if (!f.exists()) return emptyMap()
        return runCatching { json.decodeFromString<List<CheckReport>>(f.readText()) }.getOrDefault(emptyList()).associateBy { it.h }
    }

    /** sha256(bookSourceUrl.trim()) 前 12 位（后台 JS 用同样的算法） */
    fun sourceHash(url: String): String = sha(url.trim()).take(12)

    // ---------- 文本 ----------

    private fun ts(t: Long) = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(t))

    fun format(g: ErrorGroup): String = buildString {
        val e = g.latest
        append("[").append(Cat.label(e.cat)).append("] ").append(e.msg).append('\n')
        append("时间 ").append(ts(e.time))
        if (g.count > 1) append(" · 共 ").append(g.count).append(" 次 · 第一次 ").append(ts(g.first))
        append('\n')
        append("版本 ").append(e.ver).append(" (").append(e.code).append(") · ").append(e.model).append(" · SDK ").append(e.sdk).append(" · ").append(e.abi).append('\n')
        if (e.step.isNotBlank()) append("步骤 ").append(e.step).append('\n')
        append("签名 ").append(e.sig).append('\n')
        if (e.stack.isNotBlank()) append(e.stack.trimEnd()).append('\n')
    }

    fun formatAll(groups: List<ErrorGroup> = groups()): String = buildString {
        val en = env()
        append("# 错误日志 · v").append(en.ver).append(" (").append(en.code).append(") · ").append(en.model).append(" · SDK ").append(en.sdk).append(" · ").append(en.abi).append('\n')
        append("# ").append(groups.size).append(" 种问题，共 ").append(groups.sumOf { it.count }).append(" 次\n\n")
        groups.forEach { append(format(it)).append("\n") }
    }

    /** 写成 txt（分享用），放在 cacheDir/logs */
    fun exportFile(cacheDir: File): File {
        val out = File(cacheDir, "logs").apply { mkdirs() }
        out.listFiles()?.filter { it.name.startsWith("errors-") }?.forEach { it.delete() }
        val f = File(out, "errors-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(clock())) + ".txt")
        f.writeText(formatAll())
        return f
    }

    /** 测试用：清空内存并解除目录 */
    internal fun resetForTest(d: File? = null) = synchronized(lock) { memory.clear(); memChecks.clear(); dir = d?.apply { mkdirs() } }
}

@Serializable
data class ErrorEntry(
    val id: String,
    val time: Long,
    val ver: String,
    val code: Int,
    val model: String,
    val sdk: Int,
    val abi: String,
    val cat: String,
    val msg: String,
    val stack: String = "",
    val step: String = "",
    val sig: String,
)

data class ErrorGroup(val latest: ErrorEntry, val count: Int, val first: Long)

@Serializable
data class CheckReport(
    val h: String,
    val name: String,
    val kind: String,      // check（源检测）/ debug（书源调试）
    val status: String,    // ok / search / info / toc / content / timeout
    val ok: Boolean,
    val step: String,
    val ms: Long,
    val error: String = "",
    val time: Long,
    val ver: String = "",
)

/**
 * 日志打码（和播放诊断同一套主机规则 NetFormat.maskHost）：
 * - 网址：去掉 user:pass@，主机名打码（***.com / ***.***），协议、端口、路径形状保留，敏感参数值换成 ***
 * - Cookie / Set-Cookie / Authorization / X-Api-Key 这些请求头整行去掉；Bearer 令牌去掉；JSON 里的 "headers" / "cookie" 对象去掉
 */
object LogMask {
    private val URL = Regex("""(https?|wss?|ftp)://(?:[^\s/@'"<>]*@)?([^\s/:?#'"<>]+)""", RegexOption.IGNORE_CASE)
    private val HEADER_LINE = Regex("""(?im)^[ \t]*(cookie|set-cookie|authorization|proxy-authorization|x-api-key|x-auth-token|x-token)[ \t]*:.*$""")
    private val INLINE_HEADER = Regex("""(?i)\b(cookie|set-cookie|authorization|proxy-authorization)\s*[:=]\s*[^\n,;}\]]*(;[^\n,}\]]*)*""")
    private val BEARER = Regex("""(?i)\b(bearer|basic|token)\s+[A-Za-z0-9._~+/=-]{8,}""")
    private val QUERY = Regex("""(?i)([?&;](?:token|access_token|refresh_token|auth|authorization|key|apikey|api_key|sign|signature|password|passwd|pwd|secret|session|sessionid|sid|cookie|ticket|code)=)[^&\s#"'<>]*""")
    private val JSON_SECRET = Regex("""(?i)"(headers?|cookies?|cookie|authorization|token|password|header)"\s*:\s*(\{[^{}]*\}|"(?:[^"\\]|\\.)*")""")
    private val GH_TOKEN = Regex("""\b(gh[pousr]_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,})\b""")

    fun mask(text: String): String {
        if (text.isEmpty()) return text
        var s = HEADER_LINE.replace(text) { m -> m.groupValues[1] + ": ***" }
        s = JSON_SECRET.replace(s) { m -> "\"${m.groupValues[1]}\":\"***\"" }
        s = INLINE_HEADER.replace(s) { m -> m.groupValues[1] + ": ***" }
        s = BEARER.replace(s) { m -> m.groupValues[1] + " ***" }
        s = GH_TOKEN.replace(s, "***")
        s = QUERY.replace(s) { m -> m.groupValues[1] + "***" }
        s = URL.replace(s) { m -> m.groupValues[1] + "://" + com.vplayer.app.data.net.NetFormat.maskHost(m.groupValues[2]) }
        return s
    }
}

/**
 * 协程里没被接住的异常：记成「后台任务」错误（不让整个 App 崩掉）。用在 AppContainer.appScope；
 * 其它没有 handler 的协程照常走线程的未捕获异常处理（CrashLog → 崩溃）。
 */
object AppErrors {
    val handler = kotlinx.coroutines.CoroutineExceptionHandler { ctx, t ->
        if (t is kotlinx.coroutines.CancellationException) return@CoroutineExceptionHandler
        val name = ctx[kotlinx.coroutines.CoroutineName]?.name ?: "appScope"
        AppLog.e("coroutine", "后台任务异常（$name）", t)
        ErrorLog.record(ErrorLog.Cat.COROUTINE, "${t.javaClass.name}: ${t.message.orEmpty()}", t, "协程 $name")
    }
}
