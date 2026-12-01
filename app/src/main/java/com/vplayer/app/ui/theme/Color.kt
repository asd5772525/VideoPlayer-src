package com.vplayer.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

/**
 * v1.5 色彩令牌：近黑底 + 分级的表面色 + 一个克制的琥珀色强调色。
 * 强调色只用在：主按钮、当前选中、进度条、开关。其它一律用中性色。
 */
object Palette {
    // 深色（默认）
    val Ink = Color(0xFF0B0B0C)            // 背景
    val Ink1 = Color(0xFF111113)           // 底栏 / 最低一级
    val Ink2 = Color(0xFF161618)           // 分组容器
    val Ink3 = Color(0xFF1C1C1F)           // 卡片 / 输入框
    val Ink4 = Color(0xFF242428)           // 选中段 / 按压
    val InkLine = Color(0xFF26262A)        // 发丝分隔线
    val InkLineSoft = Color(0xFF1D1D20)
    val TextHi = Color(0xFFF2F2F3)
    val TextLo = Color(0xFF8E8E93)
    val TextFaint = Color(0xFF5C5C61)

    // 浅色
    val Paper = Color(0xFFF7F7F5)
    val Paper1 = Color(0xFFFFFFFF)
    val Paper2 = Color(0xFFFFFFFF)
    val Paper3 = Color(0xFFEFEFEC)
    val Paper4 = Color(0xFFE6E6E2)
    val PaperLine = Color(0xFFDDDDD9)
    val PaperLineSoft = Color(0xFFE9E9E6)
    val TextDark = Color(0xFF111113)
    val TextMid = Color(0xFF6B6B70)

    // 强调色：琥珀金
    val Amber = Color(0xFFE8B04B)
    val AmberDeep = Color(0xFFA8741C)      // 浅色主题下文字可读
    val AmberInk = Color(0xFF1A1305)

    val Positive = Color(0xFF4CB782)
    val Warning = Color(0xFFD9A441)
    val Negative = Color(0xFFE5484D)
}

/** 当前主题的强调色（深色 = 琥珀，浅色 = 深琥珀） */
val Accent: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.primary

val Ok = Palette.Positive
val Bad = Palette.Negative
val Warn = Palette.Warning

/** 封面占位：中性的深灰渐变（只在明度上有一点差别，没有彩虹色） */
private val PosterTones = listOf(
    listOf(Color(0xFF26262A), Color(0xFF151517)),
    listOf(Color(0xFF2A2724), Color(0xFF161513)),
    listOf(Color(0xFF232628), Color(0xFF131516)),
    listOf(Color(0xFF282628), Color(0xFF151415)),
)

fun posterBrush(seed: String): Brush =
    Brush.linearGradient(PosterTones[(seed.hashCode() and 0x7fffffff) % PosterTones.size])

/** 渐变遮罩：首页头图上方（状态栏 / 顶栏可读）和下方（与背景衔接） */
fun topScrim(): Brush = Brush.verticalGradient(0f to Color(0xB3000000), 1f to Color.Transparent)
// v1.5：文字所在的下半段更快过渡到背景色——浅色主题 + 深色海报时，片名 / 「更新至 N 集」原来压在半透明灰上，对比度不够
fun bottomScrim(bg: Color): Brush = Brush.verticalGradient(0f to Color.Transparent, 0.3f to bg.copy(alpha = 0.6f), 0.55f to bg.copy(alpha = 0.92f), 1f to bg)
