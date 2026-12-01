package com.vplayer.app.ui.player

import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import android.widget.Toast
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vplayer.app.App
import com.vplayer.app.player.BgPlayback
import com.vplayer.app.ui.theme.AppTheme

/**
 * 独立的播放 Activity：支持横屏全屏、画中画（PiP），配置变化不重建（manifest configChanges）。
 */
class PlayerActivity : ComponentActivity() {

    companion object {
        private const val EXTRA_SOURCE = "source"
        private const val EXTRA_VOD = "vod"
        private const val EXTRA_LINE = "line"
        private const val EXTRA_EP = "ep"
        private const val EXTRA_LOCAL = "local"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_PIC = "pic"

        /** line / ep 传 -1 = 自动（v1.4：有观看记录从记录继续，否则第 1 集 + 最快线路） */
        fun intent(context: Context, sourceId: String, vodId: String, line: Int, ep: Int, localPath: String? = null, title: String? = null, pic: String? = null): Intent =
            Intent(context, PlayerActivity::class.java)
                .putExtra(EXTRA_SOURCE, sourceId).putExtra(EXTRA_VOD, vodId)
                .putExtra(EXTRA_LINE, line).putExtra(EXTRA_EP, ep)
                .putExtra(EXTRA_LOCAL, localPath).putExtra(EXTRA_TITLE, title).putExtra(EXTRA_PIC, pic)

        fun start(context: Context, sourceId: String, vodId: String, line: Int, ep: Int, localPath: String? = null, title: String? = null, pic: String? = null) {
            val i = intent(context, sourceId, vodId, line, ep, localPath, title, pic)
            if (context !is android.app.Activity) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(i)
        }
    }

    lateinit var vm: PlayerViewModel
    var inPip by mutableStateOf(false)
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val c = (application as App).container
        val i = intent
        @Suppress("UNCHECKED_CAST")
        vm = ViewModelProvider(this, object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T = PlayerViewModel(
                c,
                i.getStringExtra(EXTRA_SOURCE) ?: "",
                i.getStringExtra(EXTRA_VOD) ?: "",
                i.getIntExtra(EXTRA_LINE, 0),
                i.getIntExtra(EXTRA_EP, 0),
                i.getStringExtra(EXTRA_LOCAL),
                i.getStringExtra(EXTRA_TITLE),
                i.getStringExtra(EXTRA_PIC),
            ) as T
        })[PlayerViewModel::class.java]

        // 自动换线 / 去广告等提示
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                vm.toasts.collect { Toast.makeText(this@PlayerActivity, it, Toast.LENGTH_SHORT).show() }
            }
        }

        setContent {
            val settings by c.settings.state.collectAsStateWithLifecycle()
            AppTheme(settings.theme) {
                // v1.5：Surface 提供正确的文字颜色（深 / 浅主题）
                androidx.compose.material3.Surface(color = androidx.compose.material3.MaterialTheme.colorScheme.background) {
                    PlayerScreen(vm, this, inPip)
                }
            }
        }
    }

    fun enterPip() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val size = vm.player.videoSize
            val ratio = if (size.width > 0 && size.height > 0) Rational(size.width, size.height) else Rational(16, 9)
            val safe = if (ratio.toFloat() > 2.39f) Rational(239, 100) else if (ratio.toFloat() < 0.42f) Rational(42, 100) else ratio
            runCatching { enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(safe).build()) }
        }
    }

    private val bgAudio get() = (application as App).container.settings.state.value.bgAudio

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // 开了「后台播放（只放声音）」时不进画中画，直接转后台听
        if (vm.player.isPlaying && !bgAudio) enterPip()
    }

    override fun onStart() {
        super.onStart()
        BgPlayback.stop(this)
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
    }

    override fun onPause() {
        super.onPause()
        vm.saveProgress()
    }

    override fun onStop() {
        super.onStop()
        vm.saveProgress()
        val pip = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode
        if (pip || isFinishing) return
        if (bgAudio && vm.player.isPlaying) {
            // v1.3 后台播放：挂媒体通知，ExoPlayer 关掉视频轨只放声音
            val back = Intent(this, PlayerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            BgPlayback.start(this, vm.player, back)
        } else vm.player.pause()
    }

    override fun onDestroy() {
        if (isFinishing) BgPlayback.stop(this)
        super.onDestroy()
    }
}
