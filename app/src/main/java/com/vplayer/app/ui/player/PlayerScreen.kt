package com.vplayer.app.ui.player

import com.vplayer.app.data.net.NetFormat
import com.vplayer.app.util.PlaybackDiag

import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.outlined.Download
import com.vplayer.app.ui.components.IconAction
import com.vplayer.app.ui.components.InlineSegmented
import com.vplayer.app.ui.components.PrimaryButton
import com.vplayer.app.ui.components.Segmented
import com.vplayer.app.ui.components.TextAction
import com.vplayer.app.ui.theme.ControlShape
import com.vplayer.app.ui.theme.Ok
import com.vplayer.app.ui.theme.Space
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.media.AudioManager
import android.provider.Settings
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import com.vplayer.app.player.HoldSeek
import com.vplayer.app.player.engine.Kernel
import androidx.media3.common.Player
import com.vplayer.app.player.TapZone
import com.vplayer.app.ui.category.Chip
import com.vplayer.app.ui.components.Group
import com.vplayer.app.ui.components.OptionRow
import com.vplayer.app.ui.components.SwitchRow
import com.vplayer.app.ui.components.formatTime
import com.vplayer.app.ui.theme.Accent
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.runtime.rememberCoroutineScope
import com.vplayer.app.ui.components.ErrorPanel
import com.vplayer.app.ui.switcher.SwitchSourceSheet
import com.vplayer.app.ui.components.DownloadSheet
import com.vplayer.app.ui.components.Poster
import com.vplayer.app.ui.components.SkeletonBlock
import com.vplayer.app.util.EpName
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.SwapHoriz
import com.vplayer.app.util.SleepTimer
import kotlin.math.abs

/** v1.5.1 加载中网速标签的文字（纯函数）：拿不到（-1）不显示，0 =「连接中…」 */
object SpeedBadgeText {
    fun of(bps: Long): String? = when {
        bps < 0 -> null
        bps == 0L -> "连接中…"
        else -> NetFormat.speed(bps)
    }
}

private val SPEEDS = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f, 3.0f)
private val RATIOS = listOf("适应", "填充", "拉伸", "16:9", "4:3")

@OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(vm: PlayerViewModel, activity: PlayerActivity, inPip: Boolean) {
    val st by vm.state.collectAsStateWithLifecycle()
    val eng by vm.engineFlow.collectAsStateWithLifecycle()
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val window = activity.window

    // 横屏沉浸式
    DisposableEffect(landscape) {
        val ctl = WindowCompat.getInsetsController(window, window.decorView)
        if (landscape) {
            ctl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            ctl.hide(WindowInsetsCompat.Type.systemBars())
        } else ctl.show(WindowInsetsCompat.Type.systemBars())
        onDispose { }
    }
    BackHandler(enabled = landscape) { activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }

    if (inPip) {
        Box(Modifier.fillMaxSize().background(Color.Black)) { VideoSurface(eng.player, st.resizeMode, Modifier.fillMaxSize()) }
        return
    }
    var showSwitch by remember { mutableStateOf(false) }
    if (showSwitch && st.title.isNotBlank()) {
        SwitchSourceSheet(st.title, st.vod?.year ?: "", vm.currentSourceId(), st.vod?.lines?.getOrNull(st.line)?.episodes?.size ?: 0,
            onDismiss = { showSwitch = false }) { h -> showSwitch = false; vm.switchSource(h) }
    }

    Column(Modifier.fillMaxSize().background(if (landscape) Color.Black else MaterialTheme.colorScheme.background)) {
        Box(
            (if (landscape) Modifier.fillMaxSize() else Modifier.statusBarsPadding().fillMaxWidth().aspectRatio(16 / 9f))
                .background(Color.Black)
        ) {
            VideoSurface(eng.player, st.resizeMode, Modifier.fillMaxSize())
            // v1.4：首帧出来前画面区域显示封面（没有封面时显示骨架），不再是一块黑屏
            if (!st.firstFrame && st.error == null && !st.isLocal) VideoPlaceholder(st.pic, st.title)
            PlayerOverlay(vm, st, activity, landscape) { showSwitch = true }
        }
        if (!landscape) InfoPanel(vm, st) { showSwitch = true }
    }
}

@Composable
private fun VideoPlaceholder(pic: String, title: String) {
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (pic.isNotBlank()) {
            Poster(pic, title, Modifier.fillMaxSize(), widthPx = 480, heightPx = 270)
            Box(Modifier.fillMaxSize().background(Color(0xB3000000)))
        } else SkeletonBlock(Modifier.fillMaxSize(), 0.dp)
        // v1.5：不再在左下角写片名——和控制条的「00:00 / 00:00」重叠；片名在顶栏和下方信息区都有
    }
}

/** v1.3 横屏右侧抽屉：选集 / 线路 / 换源，不用退出全屏 */
@kotlin.OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SideDrawer(vm: PlayerViewModel, st: PlayerUiState, onClose: () -> Unit, onSwitch: () -> Unit) {
    var tab by remember { mutableStateOf(0) }
    Box(Modifier.fillMaxSize().background(Color(0x66000000)).clickable(onClick = onClose)) {
        Column(
            Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(320.dp).background(Color(0xEE15171E))
                .clickable(enabled = false) {}.padding(14.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                listOf("选集", "线路", "诊断").forEachIndexed { i, t ->
                    Text(t, color = if (tab == i) Accent else Color.White, fontSize = 15.sp, fontWeight = if (tab == i) FontWeight.Bold else FontWeight.Normal,
                        modifier = Modifier.clickable { tab = i }.padding(end = 18.dp, top = 4.dp, bottom = 4.dp))
                }
                Spacer(Modifier.weight(1f))
                Text("换源", color = Color.White, fontSize = 13.sp, modifier = Modifier.clickable { onClose(); onSwitch() }.padding(4.dp))
            }
            Column(Modifier.padding(top = 10.dp).verticalScroll(rememberScrollState())) {
                val lines = st.vod?.lines.orEmpty()
                if (tab == 0) {
                    val eps = lines.getOrNull(st.line)?.episodes.orEmpty()
                    if (eps.isEmpty()) Text("没有选集", color = Color.Gray, fontSize = 12.sp)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        eps.forEachIndexed { i, e -> Chip(e.name, i == st.ep) { vm.playEpisode(st.line, i); onClose() } }
                    }
                } else if (tab == 2) {
                    // v1.5.1 横屏侧栏里的播放诊断
                    var rows by remember { mutableStateOf(emptyList<Pair<String, String>>()) }
                    val ctx = androidx.compose.ui.platform.LocalContext.current
                    LaunchedEffect(Unit) { while (true) { rows = runCatching { PlaybackDiag.rows(vm.diagInput()) }.getOrDefault(emptyList()); delay(1000) } }
                    DiagRows(rows, Color(0xFFAAAAAA), Color.White)
                    Text("复制诊断", color = Accent, fontSize = 14.sp, modifier = Modifier.padding(top = 10.dp).clickable {
                        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("播放诊断", vm.diagText()))
                        android.widget.Toast.makeText(ctx, "已复制诊断（网址已打码）", android.widget.Toast.LENGTH_SHORT).show()
                    }.padding(vertical = 6.dp))
                } else {
                    lines.forEachIndexed { i, l ->
                        Text("${l.name} · ${l.episodes.size} 集", color = if (i == st.line) Accent else Color.White, fontSize = 14.sp,
                            modifier = Modifier.fillMaxWidth().clickable { vm.playEpisode(i, st.ep.coerceAtMost(l.episodes.size - 1)); onClose() }.padding(vertical = 10.dp))
                    }
                }
            }
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun VideoSurface(player: Player, resizeMode: Int, modifier: Modifier) {
    val ratio: Float? = when (resizeMode) { 3 -> 16 / 9f; 4 -> 4 / 3f; else -> null }
    Box(modifier, contentAlignment = Alignment.Center) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    setShutterBackgroundColor(android.graphics.Color.BLACK)
                    keepScreenOn = true
                    this.player = player
                }
            },
            update = { v ->
                if (v.player !== player) v.player = player
                v.resizeMode = when (resizeMode) {
                    1 -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                    2, 3, 4 -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                    else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                }
            },
            modifier = if (ratio != null) Modifier.aspectRatio(ratio) else Modifier.fillMaxSize(),
        )
    }
}

@SuppressLint("SourceLockedOrientationActivity")
@Composable
private fun PlayerOverlay(vm: PlayerViewModel, st: PlayerUiState, activity: PlayerActivity, landscape: Boolean, onSwitch: () -> Unit) {
    val settings by vm.c.settings.state.collectAsStateWithLifecycle()
    var drawer by remember { mutableStateOf(false) }
    val eng by vm.engineFlow.collectAsStateWithLifecycle()
    val player = eng.player
    var showControls by remember { mutableStateOf(true) }
    var locked by remember { mutableStateOf(false) }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var buffered by remember { mutableLongStateOf(0L) }
    var playing by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf<Float?>(null) }
    var gestureText by remember { mutableStateOf<String?>(null) }
    var tapHint by remember { mutableStateOf<Pair<String, Long>?>(null) }
    val haptic = LocalHapticFeedback.current
    var interaction by remember { mutableLongStateOf(0L) }
    val audio = remember { activity.getSystemService(Context.AUDIO_SERVICE) as AudioManager }

    LaunchedEffect(player) {
        while (true) {
            position = player.currentPosition
            duration = player.duration.coerceAtLeast(0)
            buffered = player.bufferedPosition
            playing = player.isPlaying
            delay(300)
        }
    }
    // 4 秒无操作自动隐藏
    LaunchedEffect(showControls, interaction, playing) {
        if (showControls && playing) { delay(4000); showControls = false }
    }
    LaunchedEffect(st.showResume) { if (st.showResume) { delay(6000); vm.hideResume() } }
    LaunchedEffect(tapHint) { if (tapHint != null) { delay(700); tapHint = null } }

    Box(
        Modifier.fillMaxSize()
            .pointerInput(locked, player) {
                detectTapGestures(
                    onTap = { showControls = !showControls; interaction = System.currentTimeMillis() },
                    onDoubleTap = { o ->
                        if (!locked) when (TapZone.of(o.x, size.width.toFloat())) {
                            TapZone.LEFT -> { vm.seekBy(-10_000); tapHint = "« 10 秒" to System.currentTimeMillis() }
                            TapZone.RIGHT -> { vm.seekBy(10_000); tapHint = "10 秒 »" to System.currentTimeMillis() }
                            TapZone.CENTER -> if (player.isPlaying) player.pause() else player.play()
                        }
                    },
                    onLongPress = { o ->
                        if (!locked) {
                            val rewind = HoldSeek.isRewind(o.x, size.width.toFloat())
                            // 快进只在播放中生效；快退暂停时也可以用
                            if (rewind || player.isPlaying) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                vm.startHold(rewind)
                            }
                        }
                    },
                    onPress = {
                        tryAwaitRelease()
                        vm.endHold()
                    },
                )
            }
            .pointerInput(locked, player) {
                if (locked) return@pointerInput
                var mode = 0 // 1 进度 2 亮度 3 音量
                var totalX = 0f
                var totalY = 0f
                var startX = 0f
                var startPos = 0L
                var target = 0L
                var startBright = 0.5f
                var startVol = 0
                val maxVol = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                detectDragGestures(
                    onDragStart = { o ->
                        mode = 0; totalX = 0f; totalY = 0f; startX = o.x
                        startPos = player.currentPosition
                        val b = activity.window.attributes.screenBrightness
                        startBright = if (b >= 0) b else runCatching {
                            Settings.System.getInt(activity.contentResolver, Settings.System.SCREEN_BRIGHTNESS) / 255f
                        }.getOrDefault(0.5f)
                        startVol = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                    },
                    onDragEnd = {
                        if (mode == 1) player.seekTo(target)
                        mode = 0; gestureText = null
                    },
                    onDragCancel = { mode = 0; gestureText = null },
                    onDrag = { change, d ->
                        change.consume()
                        totalX += d.x; totalY += d.y
                        if (mode == 0 && (abs(totalX) > 16 || abs(totalY) > 16)) {
                            mode = if (abs(totalX) > abs(totalY)) 1 else if (startX < size.width / 2) 2 else 3
                        }
                        when (mode) {
                            1 -> {
                                val dur = player.duration.coerceAtLeast(0)
                                target = (startPos + (totalX / size.width * 120_000).toLong()).coerceIn(0, dur)
                                gestureText = "${formatTime(target)} / ${formatTime(dur)}"
                            }
                            2 -> {
                                val v = (startBright - totalY / size.height).coerceIn(0.01f, 1f)
                                val attrs = activity.window.attributes
                                attrs.screenBrightness = v
                                activity.window.attributes = attrs
                                gestureText = "亮度 ${(v * 100).toInt()}%"
                            }
                            3 -> {
                                val v = (startVol - totalY / size.height * maxVol).toInt().coerceIn(0, maxVol)
                                audio.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0)
                                gestureText = "音量 ${v * 100 / maxVol.coerceAtLeast(1)}%"
                            }
                        }
                    },
                )
            }
    ) {
        if (st.loading && st.error == null) CircularProgressIndicator(color = Accent, modifier = Modifier.align(Alignment.Center).size(40.dp), strokeWidth = 3.dp)
        // v1.5.1 加载 / 缓冲时一直显示实时网速（不受「显示网速」开关影响）
        if (st.loading && st.error == null) SpeedBadge(vm, Modifier.align(Alignment.Center).padding(top = 76.dp))
        st.error?.let { err ->
            // v1.3 人话错误 + 重试 / 换个源；彻底播不了时自动推荐其它源里最快的
            val sug = st.suggestion
            ErrorPanel(
                err, onRetry = if (err.noRetry) null else ({ vm.retry() }),
                onSwitch = { if (sug != null) vm.switchSource(sug) else onSwitch() },
                switchLabel = when {
                    sug != null -> "换到「${sug.source.name}」${sug.latencyMs}ms"
                    st.suggesting -> "正在找其它源…"
                    else -> "换个源"
                },
                dark = true,
                modifier = Modifier.align(Alignment.Center).background(Color(0x99000000), RoundedCornerShape(12.dp)),
            )
        }
        // v1.3 网速 / 缓冲浮层
        if (settings.netOverlay && st.error == null) NetOverlay(vm, Modifier.align(Alignment.TopEnd).padding(top = if (showControls) 44.dp else 8.dp, end = 10.dp))
        // v1.3「5 秒后播放下一集」，可取消
        st.countdown?.let { sec ->
            Row(
                Modifier.align(Alignment.BottomEnd).padding(end = 12.dp, bottom = if (showControls) 72.dp else 16.dp)
                    .background(Color(0xCC000000), RoundedCornerShape(18.dp)).padding(start = 14.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("$sec 秒后播放下一集", color = Color.White, fontSize = 12.sp)
                TextButton(onClick = { vm.cancelCountdown() }) { Text("取消", color = Accent, fontSize = 12.sp) }
            }
        }
        gestureText?.let {
            Text(it, color = Color.White, fontSize = 16.sp, modifier = Modifier.align(Alignment.Center)
                .background(Color(0xAA000000), RoundedCornerShape(8.dp)).padding(horizontal = 14.dp, vertical = 8.dp))
        }
        st.holdLabel?.let { label ->
            Text(label, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 20.dp).background(Color(0xCC000000), RoundedCornerShape(18.dp))
                    .padding(horizontal = 16.dp, vertical = 6.dp))
        }
        tapHint?.let { (t, _) ->
            Text(t, color = Color.White, fontSize = 15.sp,
                modifier = Modifier.align(if (t.startsWith("«")) Alignment.CenterStart else Alignment.CenterEnd)
                    .padding(horizontal = 56.dp).background(Color(0xAA000000), RoundedCornerShape(18.dp)).padding(horizontal = 14.dp, vertical = 6.dp))
        }
        if (st.showResume) Row(
            Modifier.align(Alignment.TopStart).padding(12.dp).padding(top = if (showControls) 36.dp else 0.dp)
                .background(Color(0xAA000000), RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 6.dp)
        ) {
            Text("从 ${formatTime(st.resumeAt)} 继续 · ", color = Color.White, fontSize = 11.sp)
            Text("从头播放", color = Accent, fontSize = 11.sp, modifier = Modifier.clickable { vm.restartFromBeginning() })
        }

        // 锁屏按钮（出错时不显示：错误面板在画面中间，竖屏 16:9 区域放不下两层）
        if ((showControls || locked) && st.error == null) IconButton(
            onClick = { locked = !locked; showControls = true; interaction = System.currentTimeMillis() },
            modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp),
        ) { Icon(if (locked) Icons.Default.Lock else Icons.Default.LockOpen, "锁定", tint = Color.White) }

        if (showControls && !locked) {
            // 顶栏
            Row(
                Modifier.align(Alignment.TopStart).fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color(0xAA000000), Color.Transparent))),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = {
                    if (landscape) activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT else activity.finish()
                }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回", tint = Color.White) }
                Text(
                    st.title + if (st.epName.isNotBlank()) " · ${st.epName}" else "", color = Color.White, fontSize = 14.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                )
                Text("换源", color = Color.White, fontSize = 13.sp, modifier = Modifier.clickable(onClick = onSwitch).padding(horizontal = 8.dp, vertical = 6.dp))
                if (landscape) Text("选集", color = Color.White, fontSize = 13.sp,
                    modifier = Modifier.clickable { drawer = true }.padding(horizontal = 8.dp, vertical = 6.dp))
                IconButton(onClick = { activity.enterPip() }) { Icon(Icons.Default.PictureInPictureAlt, "画中画", tint = Color.White) }
            }
            // 中间播放按钮 + 底栏：出错时隐藏，避免压在错误面板上（v1.5）
            if (st.error == null) Box(
                Modifier.align(Alignment.Center).size(54.dp).clip(CircleShape).background(Color(0x26FFFFFF))
                    .clickable { if (player.isPlaying) player.pause() else player.play(); interaction = System.currentTimeMillis() },
                contentAlignment = Alignment.Center,
            ) {
                if (!st.loading) Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, "播放/暂停", tint = Color.White, modifier = Modifier.size(30.dp))
            }
            // 底栏
            if (st.error == null) Column(
                Modifier.align(Alignment.BottomStart).fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC000000))))
                    .padding(horizontal = 12.dp, vertical = 4.dp)
            ) {
                val dur = duration.coerceAtLeast(1)
                Box(Modifier.fillMaxWidth().height(24.dp), contentAlignment = Alignment.Center) {
                    // 缓冲进度
                    Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(Color(0x30FFFFFF))) {
                        Box(Modifier.fillMaxWidth((buffered.toFloat() / dur).coerceIn(0f, 1f)).height(4.dp).background(Color(0x55FFFFFF)))
                    }
                    Slider(
                        value = dragging ?: (position.toFloat() / dur).coerceIn(0f, 1f),
                        onValueChange = { dragging = it; interaction = System.currentTimeMillis() },
                        onValueChangeFinished = { dragging?.let { player.seekTo((it * dur).toLong()) }; dragging = null },
                        colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Accent, inactiveTrackColor = Color.Transparent),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${formatTime(dragging?.let { (it * dur).toLong() } ?: position)} / ${formatTime(duration)}",
                        color = Color.White, fontSize = 11.sp, modifier = Modifier.weight(1f),
                    )
                    if (vm.hasNext()) IconButton(onClick = { vm.next() }, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.SkipNext, "下一集", tint = Color.White)
                    }
                    var speedMenu by remember { mutableStateOf(false) }
                    Text("${st.speed}x", color = Color.White, fontSize = 12.sp,
                        modifier = Modifier.clickable { speedMenu = true }.padding(horizontal = 8.dp))
                    if (speedMenu) SpeedDialog(st.speed, { vm.setSpeed(it); speedMenu = false }) { speedMenu = false }
                    Text(RATIOS[st.resizeMode], color = Color.White, fontSize = 12.sp,
                        modifier = Modifier.clickable { vm.setResizeMode((st.resizeMode + 1) % RATIOS.size) }.padding(horizontal = 8.dp))
                    IconButton(onClick = {
                        activity.requestedOrientation = if (landscape) ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                        else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    }, modifier = Modifier.size(32.dp)) {
                        Icon(if (landscape) Icons.Default.FullscreenExit else Icons.Default.Fullscreen, "全屏", tint = Color.White)
                    }
                }
            }
        }
        if (landscape && drawer) SideDrawer(vm, st, onClose = { drawer = false }, onSwitch = onSwitch)
    }
}

/** 网速 + 已缓冲秒数（设置里打开） */
@Composable
private fun NetOverlay(vm: PlayerViewModel, modifier: Modifier) {
    var text by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        while (true) {
            val bps = vm.downloadSpeedBps()
            val buf = ((vm.player.bufferedPosition - vm.player.currentPosition).coerceAtLeast(0) / 1000)
            text = "${NetFormat.speed(bps)} · 缓冲 ${buf}s"
            delay(1000)
        }
    }
    Text(text, color = Color.White, fontSize = 11.sp, modifier = modifier.background(Color(0x88000000), RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 3.dp))
}

/** v1.5.1 加载 / 缓冲中的网速小标签：「1.2 MB/s」；还没收到数据时「连接中…」；内核拿不到速度时不显示 */
@Composable
fun SpeedBadge(vm: PlayerViewModel, modifier: Modifier) {
    var text by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        while (true) {
            text = SpeedBadgeText.of(vm.downloadSpeedBps())
            delay(500)
        }
    }
    text?.let {
        Text(it, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium,
            modifier = modifier.background(Color(0x99000000), RoundedCornerShape(10.dp)).padding(horizontal = 10.dp, vertical = 4.dp))
    }
}

/** v1.5.1 播放诊断（信息面板 / 横屏侧栏里打开），每秒刷新；「复制诊断」主机名打码 */
@Composable
fun PlaybackDiagDialog(vm: PlayerViewModel, onDismiss: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var rows by remember { mutableStateOf(emptyList<Pair<String, String>>()) }
    LaunchedEffect(Unit) {
        while (true) {
            rows = runCatching { PlaybackDiag.rows(vm.diagInput()) }.getOrDefault(emptyList())
            delay(1000)
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("播放诊断") },
        text = { DiagRows(rows, MaterialTheme.colorScheme.onSurfaceVariant, MaterialTheme.colorScheme.onSurface) },
        confirmButton = {
            TextButton(onClick = {
                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("播放诊断", vm.diagText()))
                android.widget.Toast.makeText(ctx, "已复制诊断（网址已打码）", android.widget.Toast.LENGTH_SHORT).show()
            }) { Text("复制诊断") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )
}

@Composable
private fun DiagRows(rows: List<Pair<String, String>>, keyColor: Color, valueColor: Color) {
    Column(Modifier.verticalScroll(rememberScrollState())) {
        rows.forEach { (k, v) ->
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                Text(k, style = MaterialTheme.typography.bodySmall, color = keyColor, modifier = Modifier.width(76.dp))
                Text(v, style = MaterialTheme.typography.bodySmall, color = valueColor, modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun SpeedDialog(current: Float, onPick: (Float) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
        title = { Text("倍速") },
        text = {
            Column {
                SPEEDS.forEach { s ->
                    Text("${s}x", color = if (s == current) Accent else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.fillMaxWidth().clickable { onPick(s) }.padding(vertical = 10.dp))
                }
            }
        },
    )
}

@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InfoPanel(vm: PlayerViewModel, st: PlayerUiState, onSwitch: () -> Unit) {
    val settings by vm.c.settings.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var showSleep by remember { mutableStateOf(false) }
    var bufferPct by remember { mutableFloatStateOf(0f) }
    var speedText by remember { mutableStateOf("") }
    var playing by remember { mutableStateOf(false) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var showSkip by remember { mutableStateOf(false) }
    var showDiag by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        var n = 0
        while (true) {
            playing = vm.player.isPlaying
            positionMs = vm.player.currentPosition
            if (n++ % 2 == 0) {
                bufferPct = vm.player.bufferedPercentage.toFloat()
                val bps = vm.downloadSpeedBps()
                // v1.5.1：实时速度；空闲（缓冲已满、没在下载）时不显示 0
                speedText = if (bps > 0) NetFormat.speed(bps) else ""
            }
            delay(500)
        }
    }
    val fav by vm.isFav.collectAsStateWithLifecycle()
    val watched by vm.watched.collectAsStateWithLifecycle()
    val downloaded by vm.downloaded.collectAsStateWithLifecycle()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var showDownload by remember { mutableStateOf(false) }
    var descOpen by remember { mutableStateOf(false) }
    val v = st.vod
    val bg = MaterialTheme.colorScheme.background
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        // ---- v1.5 头部：模糊（Android 12+）/ 压暗的封面做背景，上面是片名 + 信息 + 操作 ----
        Box(Modifier.fillMaxWidth()) {
            if (st.pic.isNotBlank()) {
                Poster(
                    st.pic, st.title,
                    Modifier.matchParentSize().then(if (android.os.Build.VERSION.SDK_INT >= 31) Modifier.blur(36.dp) else Modifier)
                        .graphicsLayer { alpha = if (android.os.Build.VERSION.SDK_INT >= 31) 0.45f else 0.22f },
                    widthPx = 192, heightPx = 288,
                )
                Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(bg.copy(alpha = 0.35f), bg))))
            }
            Column(Modifier.fillMaxWidth().padding(horizontal = Space.page).padding(top = Space.m, bottom = Space.s)) {
                Text(st.title, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onBackground, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (v != null) {
                    val total = v.lines.maxOfOrNull { it.episodes.size } ?: 0
                    val meta = listOf(v.year, v.area, v.typeName, if (total > 1) "$total 集" else "").filter { it.isNotBlank() }.joinToString(" · ")
                    if (meta.isNotBlank()) Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (st.epName.isNotBlank() && (v?.lines?.getOrNull(st.line)?.episodes?.size ?: 0) > 1) Text(
                    "正在播放 · ${st.epName}", style = MaterialTheme.typography.labelMedium, color = Accent, modifier = Modifier.padding(top = Space.xs),
                )
                // 主按钮 + 收藏 / 下载 / 换源
                Row(Modifier.fillMaxWidth().padding(top = Space.m), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                    PrimaryButton(
                        when { playing -> "暂停"; positionMs > 3000 || st.resumeAt > 0 -> "继续"; else -> "播放" },
                        if (playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                        Modifier.weight(1f), enabled = st.title.isNotBlank(),
                    ) { if (vm.player.isPlaying) vm.player.pause() else if (st.error != null) vm.retry() else vm.player.play() }
                    IconAction(if (fav) Icons.Default.Favorite else Icons.Default.FavoriteBorder, if (fav) "已收藏" else "收藏",
                        tint = if (fav) Accent else null, enabled = v != null) { vm.toggleFav() }
                    IconAction(Icons.Outlined.Download, "下载", enabled = v != null && v.lines.isNotEmpty()) { showDownload = true }
                    IconAction(Icons.Default.SwapHoriz, "换源", enabled = st.title.isNotBlank()) { onSwitch() }
                }
            }
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = Space.page)) {
            val lineName = (if (st.sourceName.isNotBlank()) st.sourceName + " · " else "") + (st.vod?.lines?.getOrNull(st.line)?.name ?: "本地")
            Text(
                "$lineName · ${if (st.isLocal) "离线" else if (st.isDirect) "直链" else "解析" + st.parseName.takeIf { it.isNotBlank() }?.let { " $it" }.orEmpty()} · ${st.kernel.label} · 缓冲 ${bufferPct.toInt()}%" + if (speedText.isNotEmpty()) " · $speedText" else "",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (v != null && (v.content.isNotBlank() || v.actor.isNotBlank() || v.director.isNotBlank())) {
                Column(Modifier.fillMaxWidth().padding(top = Space.m).clip(ControlShape).clickable { descOpen = !descOpen }) {
                    if (v.content.isNotBlank()) Text(v.content.trim(), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.82f),
                        maxLines = if (descOpen) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis)
                    if (descOpen && v.actor.isNotBlank()) Text("主演  ${v.actor}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Space.xs))
                    if (descOpen && v.director.isNotBlank()) Text("导演  ${v.director}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
                    Text(if (descOpen) "收起" else "更多", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp))
                }
            }

            val lines = st.vod?.lines.orEmpty()
            if (lines.size > 1) {
                Row(Modifier.fillMaxWidth().padding(top = Space.l, bottom = Space.s), verticalAlignment = Alignment.CenterVertically) {
                    Text("线路", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.weight(1f))
                    TextAction(if (st.latency.values.any { it == null } && st.latency.isNotEmpty()) "测速中" else "测速",
                        color = MaterialTheme.colorScheme.onSurfaceVariant) { vm.testLines(force = true) }
                }
                // 按测速排序：最快在前，超时置底（分段选择，多了横向滑动）
                val sorted = lines.indices.sortedBy { i -> when (val ms = st.latency[i]) { null -> 500_000L + i; -1L -> 1_000_000L + i; else -> ms } }
                Segmented(sorted, st.line, { i -> lines[i].name }, { i -> vm.playEpisode(i, st.ep.coerceAtMost(lines[i].episodes.size - 1)) },
                    scroll = true, trailingFor = { i ->
                        val ms = st.latency[i]
                        when { !st.latency.containsKey(i) -> null; ms == null -> "…"; ms < 0 -> "超时"; else -> "${ms}ms" }
                    })
            }
            val eps = st.vod?.lines?.getOrNull(st.line)?.episodes.orEmpty()
            if (eps.size > 1) {
                Row(Modifier.fillMaxWidth().padding(top = Space.l, bottom = Space.s), verticalAlignment = Alignment.CenterVertically) {
                    val seen = watched.count { it in eps.indices }
                    Text("选集", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onBackground)
                    Text("  ${eps.size} 集" + if (seen > 0) " · 看过 $seen" else "", style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                    Row(Modifier.clip(ControlShape).clickable { vm.setReverse(!st.reverse) }.padding(horizontal = Space.xs, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.SwapVert, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(if (st.reverse) "倒序" else "正序", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                val order = eps.indices.toList().let { if (st.reverse) it.reversed() else it }
                order.chunked(6).forEach { row ->
                    Row(Modifier.fillMaxWidth().padding(bottom = Space.xs), horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                        row.forEach { i -> EpCell(Modifier.weight(1f), eps[i].name, i, i == st.ep, i in watched, i in downloaded) { vm.playEpisode(st.line, i) } }
                        repeat(6 - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }

            Group("播放设置") {
                OptionRow("倍速") {
                    InlineSegmented(listOf(0.5f, 1.0f, 1.5f, 2.0f, 3.0f), st.speed, { "${it}x" }) { vm.setSpeed(it) }
                }
                OptionRow("跳过片头片尾", if (st.skipIsCustom) "本剧单独设置" else null,
                    value = "${st.introSec}s / ${st.outroSec}s", onClick = { showSkip = true })
                OptionRow("睡眠定时", value = SleepTimer.label(st.sleepMode, st.sleepDeadline, System.currentTimeMillis()).ifEmpty { "关闭" },
                    onClick = { showSleep = true })
                SwitchRow("自动下一集", st.autoNext) { vm.setAutoNext(it) }
                SwitchRow("片尾倒计时", settings.nextCountdown) { v -> scope.launch { vm.c.settings.setNextCountdown(v) } }
                SwitchRow("显示网速", settings.netOverlay) { v -> scope.launch { vm.c.settings.setNetOverlay(v) } }
                OptionRow("播放诊断", "DNS / 建连 / 首字节 / 速度 / 缓冲，可复制发给维护者", onClick = { showDiag = true })
                SwitchRow("后台播放", settings.bgAudio, "切到后台只播放声音") { v -> scope.launch { vm.c.settings.setBgAudio(v) } }
            }
            Group("画面与内核", footer = "内核仅对本片生效") {
                OptionRow("内核") {
                    InlineSegmented(listOf(Kernel.AUTO, Kernel.EXO, Kernel.IJK, Kernel.SYSTEM), st.kernelPick,
                        { k -> if (k == Kernel.SYSTEM) "系统" else if (k == Kernel.EXO) "Exo" else k.label }) { vm.pickKernel(it) }
                }
                OptionRow("画面比例") {
                    InlineSegmented(RATIOS.indices.toList(), st.resizeMode, { RATIOS[it] }) { vm.setResizeMode(it) }
                }
                OptionRow("长按倍速") {
                    InlineSegmented(listOf(2f, 3f), st.longPressSpeed, { "${it.toInt()}x" }) { vm.setLongPressSpeed(it) }
                }
            }
            Text("双击快进或暂停 · 长按倍速 · 左右滑动调亮度与音量",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                modifier = Modifier.padding(horizontal = Space.m, vertical = Space.m))
            Spacer(Modifier.height(Space.l))
        }
    }
    if (showDownload && v != null) DownloadSheet(v, st.line, st.ep, downloaded, watched, onDismiss = { showDownload = false }) { list ->
        showDownload = false
        if (list.isNotEmpty()) {
            vm.download(st.line, list)
            android.widget.Toast.makeText(ctx, "已加入下载 · ${list.size} 集", android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    if (showDiag) PlaybackDiagDialog(vm) { showDiag = false }
    if (showSkip) SkipDialog(st.introSec, st.outroSec, st.skipIsCustom, onDismiss = { showSkip = false },
        onReset = { vm.resetSkipToDefault(); showSkip = false }) { a, b, def -> vm.setSkip(a, b, def); showSkip = false }
    if (showSleep) AlertDialog(
        onDismissRequest = { showSleep = false },
        title = { Text("睡眠定时") },
        text = {
            Column {
                SleepTimer.OPTIONS.forEach { (m, label) ->
                    Text(label, color = if (m == st.sleepMode) Accent else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.fillMaxWidth().clickable { vm.setSleep(m); showSleep = false }.padding(vertical = 10.dp))
                }
            }
        },
        confirmButton = { TextButton(onClick = { showSleep = false }) { Text("关闭") } },
    )
}

/** 选集：紧凑的格子。当前集琥珀底；看过的字变淡；已下载右上角一个小图标 */
@Composable
private fun EpCell(modifier: Modifier, name: String, i: Int, on: Boolean, seen: Boolean, saved: Boolean, onClick: () -> Unit) {
    Box(
        modifier.height(36.dp).clip(RoundedCornerShape(8.dp))
            .background(if (on) Accent else MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(EpName.short(name, i), style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = when { on -> MaterialTheme.colorScheme.onPrimary; seen -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f); else -> MaterialTheme.colorScheme.onSurface })
        if (saved) Icon(Icons.Default.DownloadDone, "已下载", Modifier.align(Alignment.TopEnd).padding(2.dp).size(10.dp),
            tint = if (on) MaterialTheme.colorScheme.onPrimary else Ok)
    }
}

@Composable
private fun SkipDialog(intro: Int, outro: Int, custom: Boolean, onDismiss: () -> Unit, onReset: () -> Unit, onSave: (Int, Int, Boolean) -> Unit) {
    var a by remember { mutableFloatStateOf(intro.toFloat()) }
    var b by remember { mutableFloatStateOf(outro.toFloat()) }
    var asDefault by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("跳过片头 / 片尾") },
        text = {
            Column {
                Text("片头 ${a.toInt()} 秒")
                Slider(a, { a = it }, valueRange = 0f..300f, steps = 59, colors = SliderDefaults.colors(thumbColor = Accent, activeTrackColor = Accent))
                Text("片尾 ${b.toInt()} 秒")
                Slider(b, { b = it }, valueRange = 0f..300f, steps = 59, colors = SliderDefaults.colors(thumbColor = Accent, activeTrackColor = Accent))
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { asDefault = !asDefault }) {
                    Checkbox(asDefault, { asDefault = it }, colors = CheckboxDefaults.colors(checkedColor = Accent))
                    Text("同时设为默认", fontSize = 13.sp)
                }
                if (custom) TextButton(onClick = onReset) { Text("恢复默认", fontSize = 13.sp) }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(a.toInt(), b.toInt(), asDefault) }) { Text("保存", color = Accent) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

