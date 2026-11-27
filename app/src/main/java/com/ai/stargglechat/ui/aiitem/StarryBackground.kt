package com.ai.stargglechat.ui.aiitem

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import kotlin.random.Random

/**
 * 一组稳定随机光点的数据
 */
private data class StarDot(
    val xFraction: Float,
    val yFraction: Float,
    val radiusDp: Float,
    val alpha: Float,
    val hasGlow: Boolean
)

/**
 * 暗黑背景上的随机光点（模拟星空）。
 *
 * 光点位置、大小、透明度在首次组合时随机生成并保持稳定，
 * 约 20% 的光点带有柔和光晕，其余为实心小圆点。
 *
 * @param modifier  修饰符
 * @param dotCount  光点总数（默认 80）
 * @param starColor 光点颜色（默认白色）
 */
@Composable
fun StarryBackground(
    modifier: Modifier = Modifier,
    dotCount: Int = 80,
    starColor: Color = Color.White
) {
    val dots = remember {
        List(dotCount) {
            StarDot(
                xFraction = Random.nextFloat(),
                yFraction = Random.nextFloat(),
                radiusDp = Random.nextFloat() * 3f + 0.5f,
                alpha = Random.nextFloat() * 0.18f + 0.04f,
                hasGlow = Random.nextFloat() < 0.2f
            )
        }
    }

    Canvas(modifier = modifier) {
        dots.forEach { dot ->
            val center = Offset(dot.xFraction * size.width, dot.yFraction * size.height)
            val radiusPx = dot.radiusDp * density

            if (dot.hasGlow) {
                // 柔和光晕
                val glowRadius = radiusPx * 5f
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            starColor.copy(alpha = dot.alpha),
                            starColor.copy(alpha = 0f)
                        ),
                        center = center,
                        radius = glowRadius
                    ),
                    center = center,
                    radius = glowRadius
                )
            }

            // 核心亮点
            drawCircle(
                color = starColor.copy(alpha = (dot.alpha * 1.4f).coerceAtMost(0.35f)),
                center = center,
                radius = radiusPx
            )
        }
    }
}
