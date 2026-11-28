package com.vplayer.app.update

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.vplayer.app.MainActivity
import com.vplayer.app.R

/** v1.3.1「后台下载」的通知：下载中显示进度；完成后点通知 → 回到 App 校验并安装 */
class UpdateNotifier(private val context: Context) {
    companion object {
        const val CHANNEL = "app_update"
        const val ID = 0x5150
        const val ACTION_INSTALL = "com.vplayer.app.action.INSTALL_UPDATE"
    }

    private val nm get() = NotificationManagerCompat.from(context)

    fun enabled(): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return false
        return nm.areNotificationsEnabled()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val sys = context.getSystemService(NotificationManager::class.java)
            if (sys.getNotificationChannel(CHANNEL) == null)
                sys.createNotificationChannel(NotificationChannel(CHANNEL, "App 更新", NotificationManager.IMPORTANCE_LOW))
        }
    }

    private fun openApp(install: Boolean): PendingIntent {
        val i = Intent(context, MainActivity::class.java)
            .setAction(if (install) ACTION_INSTALL else Intent.ACTION_MAIN)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(context, if (install) 1 else 0, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    @SuppressLint("MissingPermission")   // enabled() 已检查 POST_NOTIFICATIONS
    private fun post(b: NotificationCompat.Builder) {
        if (!enabled()) return
        ensureChannel()
        runCatching { nm.notify(ID, b.build()) }
    }

    private fun base(title: String) = NotificationCompat.Builder(context, CHANNEL)
        .setSmallIcon(R.drawable.ic_notify)
        .setContentTitle(title)
        .setOnlyAlertOnce(true)
        .setPriority(NotificationCompat.PRIORITY_LOW)

    fun progress(versionName: String, read: Long, total: Long) = post(
        base("正在下载 v$versionName").setOngoing(true)
            .setContentText(UpdatePolicy.progressText(read, total))
            .setProgress(100, if (total > 0) (read * 100 / total).toInt() else 0, total <= 0)
            .setContentIntent(openApp(false))
    )

    fun done(versionName: String) = post(
        base("v$versionName 下载完成").setContentText("点击安装").setAutoCancel(true).setOngoing(false)
            .setContentIntent(openApp(true))
    )

    fun failed(versionName: String, msg: String) = post(
        base("v$versionName 下载失败").setContentText(msg).setAutoCancel(true).setOngoing(false)
            .setStyle(NotificationCompat.BigTextStyle().bigText(msg))
            .setContentIntent(openApp(false))
    )

    fun cancel() = runCatching { nm.cancel(ID) }
}
