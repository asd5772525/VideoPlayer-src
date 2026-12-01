package com.vplayer.app.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.vplayer.app.App
import com.vplayer.app.AppContainer
import com.vplayer.app.R
import com.vplayer.app.data.model.Vod
import com.vplayer.app.ui.theme.Accent
import com.vplayer.app.ui.theme.Bad
import com.vplayer.app.ui.theme.ControlShape
import com.vplayer.app.ui.theme.Ok
import com.vplayer.app.ui.theme.PosterShape
import com.vplayer.app.ui.theme.Space
import com.vplayer.app.ui.theme.Warn
import com.vplayer.app.ui.theme.posterBrush
import com.vplayer.app.util.Branding

@Composable
fun container(): AppContainer = (LocalContext.current.applicationContext as App).container

@Suppress("UNCHECKED_CAST")
@Composable
inline fun <reified VM : ViewModel> appViewModel(key: String? = null, crossinline build: (AppContainer) -> VM): VM {
    val c = container()
    return viewModel(key = key, factory = object : ViewModelProvider.Factory {
        override fun <T : ViewModel> create(modelClass: Class<T>): T = build(c) as T
    })
}

/** v1.5 应用显示名（编译时由 config.json 的 appName 决定，默认 GH影视） */
@Composable
fun appName(): String = Branding.displayName(stringResource(R.string.app_name))

/**
 * v1.5 应用图标：画的是 App 自己的启动器图标（R.mipmap.ic_launcher，自定义图标编译进去后这里自动一致）。
 * 自适应图标按启动器的方式取中间 72/108 的可见区域，再按 [shape] 裁切。
 */
@Composable
fun AppIcon(size: Dp, modifier: Modifier = Modifier, shape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(size * 0.24f)) {
    val ctx = LocalContext.current
    val px = with(androidx.compose.ui.platform.LocalDensity.current) { size.roundToPx() }.coerceAtLeast(1)
    val bmp: ImageBitmap? = remember(px) { runCatching { launcherBitmap(ctx, px).asImageBitmap() }.getOrNull() }
    if (bmp != null) Image(bmp, null, modifier.size(size).clip(shape), contentScale = ContentScale.Crop)
    else Box(modifier.size(size).clip(shape).background(MaterialTheme.colorScheme.surfaceContainerHigh))
}

/** 启动器图标 → 正方形位图（不带系统遮罩，由调用方裁切） */
fun launcherBitmap(ctx: android.content.Context, px: Int): android.graphics.Bitmap {
    val d = androidx.core.content.ContextCompat.getDrawable(ctx, R.mipmap.ic_launcher) ?: error("no icon")
    val out = android.graphics.Bitmap.createBitmap(px, px, android.graphics.Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(out)
    if (android.os.Build.VERSION.SDK_INT >= 26 && d is android.graphics.drawable.AdaptiveIconDrawable) {
        // 108dp 画布里只有中间 72dp 可见：把图层画大 1.5 倍、居中
        val pad = px / 4
        for (layer in listOfNotNull(d.background, d.foreground)) {
            layer.setBounds(-pad, -pad, px + pad, px + pad)
            layer.draw(canvas)
        }
    } else {
        d.setBounds(0, 0, px, px)
        d.draw(canvas)
    }
    return out
}

/**
 * 缩略尺寸加载封面：中性灰占位；没有封面或加载失败时显示片名首字（v1.3）。
 * v1.4：按实际显示尺寸解码（向上取到 64px 的倍数，同一尺寸的格子共用内存缓存）。
 */
@Composable
fun Poster(url: String, seed: String, modifier: Modifier = Modifier, widthPx: Int = 0, heightPx: Int = 0) {
    val ctx = LocalContext.current
    var failed by remember(url) { mutableStateOf(false) }
    BoxWithConstraints(modifier.background(posterBrush(seed)), contentAlignment = Alignment.Center) {
        if (url.isBlank() || failed) PosterFallback(seed)
        if (url.isNotBlank() && !failed) {
            val w = if (widthPx > 0) widthPx else PosterSize.bucket(if (constraints.hasBoundedWidth) constraints.maxWidth else 270)
            val h = if (heightPx > 0) heightPx else PosterSize.bucket(if (constraints.hasBoundedHeight) constraints.maxHeight else 380)
            val req = remember(url, w, h) {
                ImageRequest.Builder(ctx).data(url).size(w, h).precision(coil.size.Precision.INEXACT).allowRgb565(true).crossfade(180).build()
            }
            AsyncImage(
                model = req,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                onError = { failed = true },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/** 封面解码尺寸：向上取到 64px 的倍数，限制在 64..1080 */
object PosterSize {
    fun bucket(px: Int): Int = (((px.coerceIn(1, 1080) + 63) / 64) * 64).coerceIn(64, 1088)
}

@Composable
private fun PosterFallback(seed: String) {
    val ch = seed.trim().firstOrNull { it.isLetterOrDigit() }?.toString() ?: ""
    Text(ch, color = Color.White.copy(alpha = 0.28f), fontSize = 26.sp, fontWeight = FontWeight.Bold)
}

/** 封面角标：小号、半透明黑底 */
@Composable
fun Badge(text: String, modifier: Modifier = Modifier) {
    Text(
        text, fontSize = 10.sp, color = Color.White, maxLines = 1, fontWeight = FontWeight.Medium,
        modifier = modifier
            .background(Color(0x99000000), RoundedCornerShape(4.dp))
            .padding(horizontal = 5.dp, vertical = 1.dp),
    )
}

/** 长按：带触感反馈 */
@Composable
fun rememberHapticLong(onLongClick: () -> Unit): () -> Unit {
    val haptic = LocalHapticFeedback.current
    return { haptic.performHapticFeedback(HapticFeedbackType.LongPress); onLongClick() }
}

/** v1.5 海报卡片：2:3，片名一行在下方，更新状态作为第二行（不再盖在海报上） */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun VodCard(
    vod: Vod, onClick: () -> Unit, onLongClick: () -> Unit = {}, onVisible: () -> Unit = {}, badge: String? = null,
    modifier: Modifier = Modifier, subtitle: String? = null,
) {
    LaunchedEffect(vod.id) { onVisible() }
    val long = rememberHapticLong(onLongClick)
    Column(modifier.combinedClickable(onClick = onClick, onLongClick = long)) {
        Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(PosterShape)) {
            Poster(vod.pic, vod.name, Modifier.fillMaxSize())
            if (badge != null && badge.isNotBlank()) Badge(badge, Modifier.align(Alignment.TopStart).padding(6.dp))
            if (vod.score.isNotBlank() && vod.score != "0" && vod.score != "0.0") Badge(vod.score, Modifier.align(Alignment.TopEnd).padding(6.dp))
        }
        Text(
            vod.name, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = Space.xs),
        )
        val sub = subtitle ?: vod.remarks
        if (sub.isNotBlank()) Text(
            sub, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp),
        )
    }
}

/** 分区标题：粗体标题 + 右侧「全部 ›」 */
@Composable
fun SectionHeader(title: String, action: String? = null, onAction: () -> Unit = {}, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().padding(top = Space.l, bottom = Space.s),
        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onBackground)
        if (action != null) Row(
            Modifier.clip(ControlShape).clickable(onClick = onAction).padding(start = Space.xs, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(action.removeSuffix(" ›").removeSuffix("›").trim(), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
fun Modifier.combinedClickableCompat(onClick: () -> Unit): Modifier = this.combinedClickable(onClick = onClick)

/** 发丝分隔线（1 物理像素），画在顶部；[inset] 为左侧缩进 */
fun Modifier.hairlineTop(color: Color, inset: Dp = 0.dp): Modifier = drawBehind {
    val x = inset.toPx()
    drawLine(color, Offset(x, 0f), Offset(size.width, 0f), strokeWidth = 1f)
}

fun Modifier.hairlineBottom(color: Color): Modifier = drawBehind {
    drawLine(color, Offset(0f, size.height - 0.5f), Offset(size.width, size.height - 0.5f), strokeWidth = 1f)
}

/**
 * 设置分组：小号灰色组标题 + 圆角容器，行与行之间是缩进的发丝线
 * （每行在顶部画线，容器把第一行的线向上移出可见区域）。
 */
@Composable
fun Group(title: String? = null, footer: String? = null, content: @Composable () -> Unit) {
    if (title != null) Text(
        title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = Space.m, top = Space.l, bottom = Space.xs),
    ) else Spacer(Modifier.height(Space.m))
    Column(
        Modifier.fillMaxWidth().clip(ControlShape)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .layout { m, c ->
                val p = m.measure(c)
                layout(p.width, (p.height - 1).coerceAtLeast(0)) { p.place(0, -1) }
            }
    ) { content() }
    if (footer != null) Text(
        footer, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = Space.m, end = Space.m, top = Space.xs),
    )
}

@Composable
fun OptionRow(
    title: String,
    subtitle: String? = null,
    value: String? = null,
    onClick: (() -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null,
    icon: ImageVector? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val line = MaterialTheme.colorScheme.outline
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp)
            .hairlineTop(line, inset = if (icon != null || leading != null) 52.dp else Space.m)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = Space.m, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(16.dp))
        } else if (leading != null) { leading(); Spacer(Modifier.width(Space.s)) }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (!subtitle.isNullOrBlank()) Text(
                subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp),
            )
        }
        if (!value.isNullOrEmpty()) Text(
            value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = Space.xs),
        )
        if (trailing != null) { Spacer(Modifier.width(Space.xs)); trailing() }
        else if (onClick != null) Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(20.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
        )
    }
}

@Composable
fun SwitchRow(title: String, checked: Boolean, subtitle: String? = null, icon: ImageVector? = null, onChange: (Boolean) -> Unit) {
    OptionRow(title, subtitle, onClick = { onChange(!checked) }, icon = icon) {
        Switch(
            checked = checked, onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedTrackColor = Accent, checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                uncheckedTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
                uncheckedBorderColor = Color.Transparent,
            ),
        )
    }
}

/**
 * v1.5 分段选择（线路、内核、倍速、主题…）：浅灰轨道里，选中段是一块更亮的底。
 * 段多时横向滚动。
 */
@Composable
fun <T> Segmented(
    options: List<T>, selected: T?, label: (T) -> String, onSelect: (T) -> Unit,
    modifier: Modifier = Modifier, scroll: Boolean = false, trailingFor: ((T) -> String?)? = null,
    /** scroll 时也铺满整行（放得下时两端对齐，放不下时横向滚动）——v1.5 设置页分组用，和下面的卡片左右对齐 */
    fillWidth: Boolean = false,
) {
    val content: @Composable RowScope.() -> Unit = {
        options.forEach { o ->
            val on = o == selected
            Row(
                (if (scroll) Modifier else Modifier.weight(1f))
                    .heightIn(min = 32.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(if (on) MaterialTheme.colorScheme.surfaceContainerHighest else Color.Transparent)
                    .clickable { onSelect(o) }
                    .padding(horizontal = Space.s, vertical = 6.dp),
                horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    label(o), style = MaterialTheme.typography.labelMedium, maxLines = 1,
                    color = if (on) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium,
                )
                trailingFor?.invoke(o)?.let { t ->
                    Text(" $t", style = MaterialTheme.typography.labelSmall, maxLines = 1,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f))
                }
            }
        }
    }
    if (scroll && fillWidth) {
        BoxWithConstraints(modifier.clip(ControlShape).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(3.dp).fillMaxWidth()) {
            Row(
                Modifier.horizontalScroll(rememberScrollState()).widthIn(min = maxWidth),
                horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically,
                content = content,
            )
        }
        return
    }
    Row(
        modifier.clip(ControlShape).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(3.dp)
            .then(if (scroll) Modifier.horizontalScroll(rememberScrollState()) else Modifier.fillMaxWidth()),
        horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/** 设置行里的小号分段（不占满宽度） */
@Composable
fun <T> InlineSegmented(options: List<T>, selected: T?, label: (T) -> String, onSelect: (T) -> Unit) {
    Segmented(options, selected, label, onSelect, scroll = true)
}

/** 加载中：骨架闪光块（不用转圈） */
@Composable
fun LoadingBox(modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().padding(vertical = Space.m), verticalArrangement = Arrangement.spacedBy(Space.s)) {
        SkeletonBlock(Modifier.fillMaxWidth().height(18.dp), 6.dp)
        SkeletonBlock(Modifier.fillMaxWidth(0.7f).height(18.dp), 6.dp)
        SkeletonBlock(Modifier.fillMaxWidth(0.5f).height(18.dp), 6.dp)
    }
}

@Composable
fun EmptyBox(text: String, actionText: String? = null, icon: ImageVector = Icons.Outlined.Inbox, onAction: () -> Unit = {}) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = Space.xxl, horizontal = Space.l),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, null, Modifier.size(36.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f))
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = Space.s), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        if (actionText != null) Text(
            actionText, color = Accent, style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(top = Space.s).clip(ControlShape).clickable(onClick = onAction).padding(horizontal = Space.s, vertical = 6.dp),
        )
    }
}

/** 延迟：一个小圆点 + 数字（不用彩色底） */
@Composable
fun LatencyBadge(ms: Long, tested: Boolean) {
    val (text, color) = when {
        !tested -> "未测" to MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
        ms < 0 -> "失败" to Bad
        ms < 500 -> "${ms}ms" to Ok
        ms < 1500 -> "${ms}ms" to Warn
        else -> "${ms}ms" to Bad.copy(alpha = 0.8f)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(color))
        Text(" $text", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** 主按钮：琥珀底、深色字 */
@Composable
fun PrimaryButton(text: String, icon: ImageVector? = null, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    Row(
        modifier.height(44.dp).clip(ControlShape)
            .background(if (enabled) Accent else MaterialTheme.colorScheme.surfaceContainerHighest)
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        val fg = if (enabled) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
        if (icon != null) { Icon(icon, null, Modifier.size(20.dp), tint = fg); Spacer(Modifier.width(6.dp)) }
        Text(text, style = MaterialTheme.typography.labelLarge, color = fg)
    }
}

/** 次按钮：灰底 */
@Composable
fun SecondaryButton(text: String, icon: ImageVector? = null, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    Row(
        modifier.height(44.dp).clip(ControlShape).background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 18.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        val fg = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
        if (icon != null) { Icon(icon, null, Modifier.size(18.dp), tint = fg); Spacer(Modifier.width(6.dp)) }
        Text(text, style = MaterialTheme.typography.labelLarge, color = fg)
    }
}

/** 图标按钮 + 下方小字（收藏 / 下载 / 换源） */
@Composable
fun IconAction(icon: ImageVector, label: String, modifier: Modifier = Modifier, tint: Color? = null, enabled: Boolean = true, onClick: () -> Unit) {
    Column(
        modifier.clip(ControlShape).clickable(enabled = enabled, onClick = onClick).padding(horizontal = Space.xs, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val c = if (enabled) (tint ?: MaterialTheme.colorScheme.onSurface) else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f)
        Box(Modifier.size(44.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
            Icon(icon, label, Modifier.size(22.dp), tint = c)
        }
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
    }
}

/** 大标题（底部导航的一级页面） */
@Composable
fun ScreenHeader(title: String, modifier: Modifier = Modifier, trailing: (@Composable RowScope.() -> Unit)? = null) {
    Row(
        modifier.fillMaxWidth().padding(top = Space.s, bottom = Space.xs).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.weight(1f))
        trailing?.invoke(this)
    }
}

/** 文字按钮（顶栏右侧的「编辑」「清空」等） */
@Composable
fun TextAction(text: String, enabled: Boolean = true, color: Color? = null, onClick: () -> Unit) {
    Text(
        text, style = MaterialTheme.typography.labelLarge,
        color = if (!enabled) MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f) else color ?: Accent,
        modifier = Modifier.clip(ControlShape).clickable(enabled = enabled, onClick = onClick).padding(horizontal = Space.s, vertical = Space.xs),
    )
}

fun formatTime(ms: Long): String {
    if (ms <= 0) return "00:00"
    val s = ms / 1000
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%02d:%02d".format(m, sec)
}

fun formatBytes(b: Long): String = when {
    b >= 1L shl 30 -> "%.1f GB".format(b / (1L shl 30).toFloat())
    b >= 1L shl 20 -> "%.1f MB".format(b / (1L shl 20).toFloat())
    b >= 1L shl 10 -> "%d KB".format(b / 1024)
    else -> "$b B"
}
