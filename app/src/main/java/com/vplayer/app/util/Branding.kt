package com.vplayer.app.util

/**
 * v1.5 应用名称 / 图标（编译时决定，见 app/build.gradle.kts 与 scripts/branding.py）。
 *
 * 规则（三处一致：后台页面、CI 脚本、Gradle）：
 * - 名称去掉首尾空白后 1–20 个字符（按 Unicode 码点算，中文一个字算 1 个）；
 * - 不能有换行 / 控制字符，不能有 < > " \ ` $ & ' 这类会破坏 XML / 命令行的字符，不能以 @ ? 开头（资源引用）；
 * - 留空 = 默认「GH影视」；不合法时编译报错（CI 里给出原因），App 内兜底仍用默认名。
 */
object Branding {
    const val DEFAULT_NAME = "GH影视"
    const val MAX_NAME = 20
    private val FORBIDDEN = setOf('<', '>', '"', '\\', '`', '$', '&', '\'')

    /** 校验名称：合法返回 null，否则返回原因（中文） */
    fun validateName(raw: String?): String? {
        val s = raw?.trim() ?: return "名称为空"
        if (s.isEmpty()) return "名称为空"
        val n = s.codePointCount(0, s.length)
        if (n > MAX_NAME) return "名称最多 $MAX_NAME 个字，现在 $n 个"
        if (s.any { it.isISOControl() || it == '\u2028' || it == '\u2029' }) return "名称不能包含换行或控制字符"
        if (s.any { it in FORBIDDEN }) return "名称不能包含 < > \" \\ ` $ & '"
        if (s[0] == '@' || s[0] == '?') return "名称不能以 @ 或 ? 开头"
        return null
    }

    /**
     * 最终的应用名称：Gradle 参数（-PappName）> config.json 的 appName > 默认。
     * 空白视为没填；不合法的值不会被采用（返回默认名，调用方另行报错）。
     */
    fun resolveLabel(gradleProp: String?, configAppName: String?): String {
        for (v in listOf(gradleProp, configAppName)) {
            val t = v?.trim().orEmpty()
            if (t.isEmpty()) continue
            return if (validateName(t) == null) t else DEFAULT_NAME
        }
        return DEFAULT_NAME
    }

    /** 从 config.json 文本里读 appName（读不出来 = null） */
    fun appNameFromConfig(json: String?): String? = runCatching {
        val el = kotlinx.serialization.json.Json.parseToJsonElement(json ?: return null)
        val v = (el as? kotlinx.serialization.json.JsonObject)?.get("appName") as? kotlinx.serialization.json.JsonPrimitive
        if (v == null || !v.isString) null else v.content
    }.getOrNull()

    /** config.json 的 appIcon：只接受仓库内的相对路径（png / jpg），否则当作没设置 */
    fun iconPath(raw: String?): String? {
        val s = raw?.trim().orEmpty()
        if (s.isEmpty()) return null
        if (s.startsWith("/") || s.contains("..") || s.contains("://") || s.contains('\\')) return null
        if (!Regex("^[A-Za-z0-9._/-]+\\.(png|jpg|jpeg)$", RegexOption.IGNORE_CASE).matches(s)) return null
        return s
    }

    /** 运行时显示名：资源里的 app_name（编译时注入）为空时用默认名 */
    fun displayName(label: String?): String = label?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_NAME
}
