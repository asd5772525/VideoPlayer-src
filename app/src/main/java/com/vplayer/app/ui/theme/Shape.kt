package com.vplayer.app.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

/** v1.5 圆角：封面 8dp，其它统一 12 / 16dp */
object Radius {
    val poster = 8.dp
    val control = 12.dp
    val card = 16.dp
}

val PosterShape = RoundedCornerShape(Radius.poster)
val ControlShape = RoundedCornerShape(Radius.control)
val CardShape = RoundedCornerShape(Radius.card)

val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(Radius.poster),
    medium = ControlShape,
    large = CardShape,
    extraLarge = CardShape,
)

/** v1.5 间距：8pt 网格（4 只用于极小的内部间距） */
object Space {
    val xxs = 4.dp
    val xs = 8.dp
    val s = 12.dp
    val m = 16.dp
    val l = 24.dp
    val xl = 32.dp
    val xxl = 48.dp
    /** 页面左右边距 */
    val page = 16.dp
}
