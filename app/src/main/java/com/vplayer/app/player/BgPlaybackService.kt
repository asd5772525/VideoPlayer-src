package com.vplayer.app.player

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionToken
import com.vplayer.app.util.AppLog

/**
 * v1.3 后台播放（只放声音）：播放页退到后台时，如果设置里开了「后台播放」，用 Media3 会话服务把当前播放器挂到
 * 媒体通知上（暂停 / 继续 / 锁屏控制），回到前台或退出播放页时撤掉。
 *
 * 限制：ExoPlayer 后台时关掉视频轨，只解码声音；IJK / 系统播放器内核没法单独关视频，后台仍会解码画面（更耗电），
 * 部分系统播放器在没有画面输出时会暂停或报错（由系统 MediaPlayer 决定，App 无法控制）。
 */
class BgPlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val p = BgPlayback.player ?: return
        val open = packageManager.getLaunchIntentForPackage(packageName)
        val pi = BgPlayback.activityIntent?.let {
            PendingIntent.getActivity(this, 1, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        } ?: open?.let { PendingIntent.getActivity(this, 1, it, PendingIntent.FLAG_IMMUTABLE) }
        session = MediaSession.Builder(this, p).apply { if (pi != null) setSessionActivity(pi) }.build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        session?.player?.pause()
        stopSelf()
    }

    override fun onDestroy() {
        session?.release()   // 只释放会话，播放器由播放页管理
        session = null
        super.onDestroy()
    }
}

@OptIn(UnstableApi::class)
object BgPlayback {
    @Volatile var player: Player? = null
    @Volatile var activityIntent: Intent? = null
    private var controller: MediaController? = null

    /** 退到后台：挂上会话（连接一个 MediaController，Media3 会把服务提升为前台并显示媒体通知） */
    fun start(context: Context, p: Player, back: Intent) {
        if (controller != null || player != null) return
        player = p
        activityIntent = back
        // ExoPlayer：关掉视频轨，只解码声音（省电）；其它内核不支持，见类注释
        runCatching {
            p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).build()
        }
        val token = SessionToken(context, ComponentName(context, BgPlaybackService::class.java))
        val f = MediaController.Builder(context, token).buildAsync()
        f.addListener({
            val c = runCatching { f.get() }.getOrNull()
            if (player == null) c?.release() else controller = c   // 连接完成前已经回到前台：直接释放
        }, { it.run() })
        AppLog.i("bg", "后台播放（只放声音）")
    }

    /** 回到前台 / 退出播放页：撤掉通知，恢复视频轨 */
    fun stop(context: Context) {
        player?.let { p ->
            runCatching {
                p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, false).build()
            }
        }
        controller?.release()
        controller = null
        player = null
        activityIntent = null
        runCatching { context.stopService(Intent(context, BgPlaybackService::class.java)) }
    }
}
