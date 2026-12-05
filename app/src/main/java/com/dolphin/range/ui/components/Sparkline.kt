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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.dolphin.range.ui.theme.DolphinPalette

@Composable
fun Sparkline(
    values: List<Float>,
    modifier: Modifier = Modifier,
    color: Color = DolphinPalette.Teal
) {
    Canvas(modifier.fillMaxWidth().height(76.dp)) {
        val pad = 7.dp.toPx()
        if (values.size < 2) {
            drawLine(
                color = color.copy(alpha = 0.25f),
                start = Offset(0f, size.height / 2f),
                end = Offset(size.width, size.height / 2f),
                strokeWidth = 2.dp.toPx(),
                cap = StrokeCap.Round
            )
            return@Canvas
        }

        val minV = values.minOrNull() ?: 0f
        val maxV = values.maxOrNull() ?: 1f
        val span = (maxV - minV).coerceAtLeast(1f)
        val usableH = size.height - pad * 2f

        fun point(index: Int): Offset {
            val x = size.width * index / (values.size - 1).toFloat()
            val y = pad + usableH * (1f - (values[index] - minV) / span)
            return Offset(x, y)
        }

        val path = Path().apply {
            val first = point(0)
            moveTo(first.x, first.y)
            for (i in 1 until values.size) {
                val p = point(i)
                lineTo(p.x, p.y)
            }
        }

        val fill = Path().apply {
            addPath(path)
            lineTo(size.width, size.height)
            lineTo(0f, size.height)
            close()
        }

        drawPath(
            path = fill,
            brush = Brush.verticalGradient(
                colors = listOf(color.copy(alpha = 0.22f), Color.Transparent)
            )
        )
        drawPath(
            path = path,
            color = color,
            style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round)
        )
        val last = point(values.size - 1)
        drawCircle(color = color.copy(alpha = 0.18f), radius = 6.dp.toPx(), center = last)
        drawCircle(color = color, radius = 3.dp.toPx(), center = last)
    }
}
