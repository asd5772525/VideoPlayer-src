package com.vplayer.app.ui.components

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.animation.core.LinearEasing
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vplayer.app.ui.theme.Accent
import com.vplayer.app.util.FriendlyError

/** v1.5 骨架屏的一块：中性灰底 + 斜向扫过的高光（shimmer） */
@Composable
fun SkeletonBlock(modifier: Modifier = Modifier, corner: Dp = 8.dp) {
    val t = rememberInfiniteTransition(label = "sk")
    val x by t.animateFloat(-1f, 2f, infiniteRepeatable(tween(1300, easing = LinearEasing), RepeatMode.Restart), label = "x")
    val base = MaterialTheme.colorScheme.surfaceContainerHigh
    val hi = MaterialTheme.colorScheme.surfaceContainerHighest
    Box(
        modifier.clip(RoundedCornerShape(corner)).background(base).drawWithCache {
            val w = size.width.coerceAtLeast(1f)
            val brush = Brush.linearGradient(
                listOf(Color.Transparent, hi, Color.Transparent),
                start = Offset(w * x - w * 0.6f, 0f), end = Offset(w * x, size.height),
            )
            onDrawBehind { drawRect(brush) }
        }
    )
}

/** 一张海报卡片的骨架（海报 + 片名） */
@Composable
fun SkeletonCard() {
    Column {
        SkeletonBlock(Modifier.fillMaxWidth().aspectRatio(2f / 3f))
        SkeletonBlock(Modifier.padding(top = 8.dp).fillMaxWidth(0.7f).height(12.dp), 4.dp)
    }
}

/** 3 列海报网格骨架（不在 Lazy 里使用时） */
@Composable
fun SkeletonGrid(rows: Int = 3, cols: Int = 3, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        repeat(rows) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                repeat(cols) { Box(Modifier.weight(1f)) { SkeletonCard() } }
            }
        }
    }
}

/** 详情页骨架：头图 + 按钮 + 简介 + 选集 */
@Composable
fun SkeletonDetail() {
    Column(Modifier.fillMaxWidth().padding(16.dp)) {
        Row {
            SkeletonBlock(Modifier.width(96.dp).height(136.dp), 10.dp)
            Column(Modifier.padding(start = 14.dp).weight(1f)) {
                SkeletonBlock(Modifier.fillMaxWidth(0.8f).height(20.dp), 4.dp)
                Spacer(Modifier.height(10.dp))
                repeat(3) { SkeletonBlock(Modifier.padding(top = 6.dp).fillMaxWidth(0.5f).height(12.dp), 4.dp) }
            }
        }
        SkeletonBlock(Modifier.padding(top = 16.dp).fillMaxWidth().height(40.dp), 10.dp)
        repeat(3) { SkeletonBlock(Modifier.padding(top = 10.dp).fillMaxWidth().height(12.dp), 4.dp) }
        Row(Modifier.padding(top = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            repeat(5) { SkeletonBlock(Modifier.weight(1f).height(36.dp)) }
        }
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            repeat(5) { SkeletonBlock(Modifier.weight(1f).height(36.dp)) }
        }
    }
}

/**
 * v1.3 人话错误：标题 + 建议 + 「重试」「换个源」，原始信息折叠在「详情」里。
 * @param dark 播放器（黑底）上用浅色文字
 */
@Composable
fun ErrorPanel(
    err: FriendlyError,
    onRetry: (() -> Unit)?,
    onSwitch: (() -> Unit)?,
    modifier: Modifier = Modifier,
    dark: Boolean = false,
    switchLabel: String = "换个源",
) {
    var showDetail by remember { mutableStateOf(false) }
    val fg = if (dark) Color.White else MaterialTheme.colorScheme.onSurface
    val sub = if (dark) Color.White.copy(alpha = 0.7f) else MaterialTheme.colorScheme.onSurfaceVariant
    Column(modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(err.title, color = fg, style = MaterialTheme.typography.titleMedium)
        Text(err.hint, color = sub, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (onRetry != null) PrimaryButton("重试", onClick = onRetry)
            if (onSwitch != null) {
                if (dark) Row(
                    Modifier.height(44.dp).clip(RoundedCornerShape(12.dp)).background(Color(0x33FFFFFF)).clickable(onClick = onSwitch).padding(horizontal = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) { Text(switchLabel, style = MaterialTheme.typography.labelLarge, color = Color.White) }
                else SecondaryButton(switchLabel, onClick = onSwitch)
            }
        }
        Text(if (showDetail) "收起" else "详情", color = sub, style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(top = 6.dp).clickable { showDetail = !showDetail }.padding(4.dp))
        if (showDetail) Text(err.detail, color = sub, fontSize = 10.sp, lineHeight = 14.sp,
            modifier = Modifier.padding(top = 2.dp).background(Color(0x22000000), RoundedCornerShape(6.dp)).padding(8.dp))
    }
}
