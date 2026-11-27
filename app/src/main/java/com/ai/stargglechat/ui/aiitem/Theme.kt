package com.ai.stargglechat.ui.aiitem

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * 暗黑灰主题色板 —— 黑灰渐变 + 随机光点背景
 * 去掉了原来的紫色系，整体偏黑灰冷色调，点缀低饱和靛蓝
 */
object AppColors {
    // ── 背景渐变 ──
    val backgroundStart = Color(0xFF1C1C22)   // 深炭灰（顶部/中心）
    val backgroundEnd = Color(0xFF0A0A10)     // 近黑色（底部/边缘）

    // ── 表面 / 容器 ──
    val surface = Color(0xFF16161C)            // 深灰面板（导航栏、卡片等）
    val surfaceVariant = Color(0xFF22222C)     // 略浅面板变体

    // ── 主色调 ──
    val primary = Color(0xFF818CF8)            // 低饱和靛蓝（保留以备未来接入 M3）
    val onPrimary = Color.White

    // ── 文字 ──
    val onBackground = Color(0xFFEDEDF2)       // 主文字（近白）
    val onSurface = Color(0xFFC4C4CC)          // 次级文字（灰白，保证 AA 级对比度）

    // ── 卡片 ──
    val card = Color(0xFF1A1A22)               // 卡片底色

    // ── 标签 / 芯片 ──
    val tagDefault = Color(0x1AFFFFFF)          // 未选中标签背景（极淡白）
    val tagActive = Color.White                 // 选中标签背景
    val chipText = Color.White                  // 标签文字
    val chipTextSelected = Color(0xFFE8E8F0)    // 选中标签文字

    // ── 强调 / 功能色 ──
    val accent = Color(0xFF818CF8)              // 靛蓝强调（选中态、按钮等）
    val error = Color(0xFFEF4444)               // 错误红
    val success = Color(0xFF10B981)             // 成功绿
}

data class ThemeColors(
    val backgroundStart: Color,
    val backgroundEnd: Color,
    val surface: Color,
    val surfaceVariant: Color,
    val onBackground: Color,
    val onSurface: Color,
    val card: Color,
    val tagDefault: Color,
    val tagActive: Color,
    val chipText: Color,
    val chipTextSelected: Color,
    val accent: Color,
    val error: Color,
    val success: Color
)

@Composable
fun rememberThemeColors(): ThemeColors {
    return ThemeColors(
        backgroundStart = AppColors.backgroundStart,
        backgroundEnd = AppColors.backgroundEnd,
        surface = AppColors.surface,
        surfaceVariant = AppColors.surfaceVariant,
        onBackground = AppColors.onBackground,
        onSurface = AppColors.onSurface,
        card = AppColors.card,
        tagDefault = AppColors.tagDefault,
        tagActive = AppColors.tagActive,
        chipText = AppColors.chipText,
        chipTextSelected = AppColors.chipTextSelected,
        accent = AppColors.accent,
        error = AppColors.error,
        success = AppColors.success
    )
}
