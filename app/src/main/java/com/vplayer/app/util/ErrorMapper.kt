package com.vplayer.app.util

import androidx.media3.common.PlaybackException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * v1.3 人话错误：把异常归成 5 类，界面只显示标题 + 一句建议，原始信息放在「详情」里并写进日志。
 */
enum class ErrKind(val title: String, val hint: String) {
    TIMEOUT("网络超时", "网络较慢或源服务器响应慢，可以重试，或换个更快的源"),
    CONNECT("无法连接", "连不上这个源（域名解析失败 / 被拦截 / 服务器关闭），换个源或网络试试"),
    SOURCE("源返回异常", "源接口返回的内容不对（可能维护中或已失效），换个源试试"),
    PLAYBACK("地址无法播放", "视频地址失效或格式不支持，可以换线路 / 内核，或换个源"),
    PARSE("解析失败", "解析接口没有返回可播放地址，可以重试，或换个源"),
}

/** 阶段：同一个 IOException，在解析阶段归为「解析失败」，在加载列表阶段归为「源返回异常」 */
enum class ErrStage { LOAD, PARSE, PLAY }

data class FriendlyError(
    val kind: ErrKind,
    val detail: String,
    /** v1.5.2 不属于五类网络 / 源错误的情况（例如「该集不存在」）用自己的标题和建议 */
    val customTitle: String? = null,
    val customHint: String? = null,
    /** 重试没有意义（例如没有这一集）：不显示「重试」 */
    val noRetry: Boolean = false,
) {
    val title get() = customTitle ?: kind.title
    val hint get() = customHint ?: kind.hint

    companion object {
        /** v1.5.2 选的集数不存在（越界 / 这部片子没有这一集） */
        fun noEpisode(detail: String) = FriendlyError(ErrKind.SOURCE, detail, com.vplayer.app.player.EpisodeCheck.TITLE, "在选集里换一集，或换个源", noRetry = true)
    }
}

object ErrorMapper {
    private val httpCode = Regex("HTTP\\s*(\\d{3})")

    fun map(t: Throwable?, stage: ErrStage = ErrStage.LOAD): FriendlyError {
        val detail = describe(t)
        return FriendlyError(kindOf(t, stage), detail)
    }

    fun kindOf(t: Throwable?, stage: ErrStage): ErrKind {
        var e: Throwable? = t
        var depth = 0
        while (e != null && depth++ < 6) {
            // 协程超时（withTimeout）也是 IllegalStateException 的子类，要先判断
            if (e.javaClass.name.contains("TimeoutCancellationException")) return ErrKind.TIMEOUT
            if (e.javaClass.name.contains("XmlPullParserException")) return ErrKind.SOURCE
            when (e) {
                is PlaybackException -> return fromPlaybackCode(e.errorCode)
                is SocketTimeoutException -> return ErrKind.TIMEOUT
                is UnknownHostException, is ConnectException, is NoRouteToHostException, is SSLException -> return ErrKind.CONNECT
                is InterruptedIOException -> if (e.message?.contains("timeout", true) == true) return ErrKind.TIMEOUT
                is kotlinx.serialization.SerializationException, is IllegalArgumentException, is IllegalStateException ->
                    return if (stage == ErrStage.PARSE) ErrKind.PARSE else ErrKind.SOURCE
            }
            if (e is IOException && httpCode.containsMatchIn(e.message.orEmpty()))
                return when (stage) { ErrStage.PARSE -> ErrKind.PARSE; ErrStage.PLAY -> ErrKind.PLAYBACK; else -> ErrKind.SOURCE }
            e = e.cause
        }
        return when (stage) { ErrStage.PARSE -> ErrKind.PARSE; ErrStage.PLAY -> ErrKind.PLAYBACK; else -> ErrKind.SOURCE }
    }

    /** Media3 错误码 → 分类（IJK / 系统内核的错误也会被映射成这些码，见 KernelPolicy.nativeErrorCode） */
    fun fromPlaybackCode(code: Int): ErrKind = when (code) {
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT, PlaybackException.ERROR_CODE_TIMEOUT -> ErrKind.TIMEOUT
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED -> ErrKind.CONNECT
        else -> ErrKind.PLAYBACK
    }

    fun describe(t: Throwable?): String {
        if (t == null) return "未知错误"
        val parts = mutableListOf<String>()
        var e: Throwable? = t
        var depth = 0
        while (e != null && depth++ < 4) {
            val name = if (e is PlaybackException) "PlaybackException(${e.errorCodeName})" else e.javaClass.simpleName
            parts += name + (e.message?.takeIf { it.isNotBlank() }?.let { ": ${it.take(200)}" } ?: "")
            e = e.cause
        }
        return parts.joinToString("\n← ")
    }
}
