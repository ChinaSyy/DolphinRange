package com.dolphin.range.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.dolphin.range.core.ChargeSample
import com.dolphin.range.ui.theme.DolphinPalette

/**
 * 充电曲线：横轴 SOC，纵轴充电功率。
 *
 * 只画车机真实提供的功率采样；采样点不足 2 个时画一条基线，不编造曲线。
 */
@Composable
fun ChargeCurve(
    samples: List<ChargeSample>,
    modifier: Modifier = Modifier,
    color: Color = DolphinPalette.Green
) {
    Canvas(modifier.fillMaxWidth().height(112.dp)) {
        val padTop = 10.dp.toPx()
        val padBottom = 12.dp.toPx()
        val usableH = size.height - padTop - padBottom
        val baselineY = size.height - padBottom

        // 横轴按采样点的 SOC 范围展开；只有一个点时给一点宽度。
        val minSoc = samples.minOfOrNull { it.socPct } ?: 0f
        val maxSoc = samples.maxOfOrNull { it.socPct } ?: 100f
        val socSpan = (maxSoc - minSoc).coerceAtLeast(1f)
        val maxPower = (samples.maxOfOrNull { it.powerKw } ?: 1f).coerceAtLeast(1f)

        // 三条横向参考线：0、一半、峰值。
        val grid = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 8.dp.toPx()))
        listOf(0f, 0.5f, 1f).forEach { f ->
            val y = baselineY - usableH * f
            drawLine(
                color = DolphinPalette.Outline.copy(alpha = 0.55f),
                start = Offset(0f, y),
                end = Offset(size.width, y),
                strokeWidth = 1.dp.toPx(),
                pathEffect = grid
            )
        }

        if (samples.size < 2) {
            drawLine(
                color = color.copy(alpha = 0.3f),
                start = Offset(0f, baselineY - usableH / 2f),
                end = Offset(size.width, baselineY - usableH / 2f),
                strokeWidth = 2.dp.toPx(),
                cap = StrokeCap.Round
            )
            return@Canvas
        }

        fun point(sample: ChargeSample): Offset {
            val x = size.width * (sample.socPct - minSoc) / socSpan
            val y = baselineY - usableH * (sample.powerKw / maxPower).coerceIn(0f, 1f)
            return Offset(x, y)
        }

        val path = Path().apply {
            val first = point(samples.first())
            moveTo(first.x, first.y)
            for (i in 1 until samples.size) {
                val p = point(samples[i])
                lineTo(p.x, p.y)
            }
        }
        val fill = Path().apply {
            addPath(path)
            lineTo(size.width, baselineY)
            lineTo(0f, baselineY)
            close()
        }

        drawPath(
            path = fill,
            brush = Brush.verticalGradient(
                colors = listOf(color.copy(alpha = 0.24f), Color.Transparent)
            )
        )
        drawPath(
            path = path,
            color = color,
            style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round)
        )
        val last = point(samples.last())
        drawCircle(color = color.copy(alpha = 0.2f), radius = 5.dp.toPx(), center = last)
        drawCircle(color = color, radius = 2.6.dp.toPx(), center = last)
    }
}
