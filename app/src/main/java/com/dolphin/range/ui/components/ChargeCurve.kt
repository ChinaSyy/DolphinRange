package com.dolphin.range.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dolphin.range.core.ChargeSample
import com.dolphin.range.ui.theme.DolphinPalette
import kotlin.math.roundToInt

/**
 * 充电曲线：横轴 SOC，纵轴充电功率。
 *
 * 只画车机真实给出的功率采样；同一个 SOC 有多个点时取平均，
 * 采样不足 2 个就画一条基线，不编造曲线。
 */
@Composable
fun ChargeCurve(
    samples: List<ChargeSample>,
    modifier: Modifier = Modifier,
    color: Color = DolphinPalette.Green
) {
    val points = remember(samples) {
        samples
            .filter { it.powerKw > 0.05f }
            .groupBy { (it.socPct * 10f).roundToInt() / 10f }
            .map { (soc, group) ->
                soc to group.map { it.powerKw }.average().toFloat()
            }
            .sortedBy { it.first }
    }

    val minSoc = points.firstOrNull()?.first ?: 0f
    val maxSoc = points.lastOrNull()?.first ?: 0f
    val maxPower = points.maxOfOrNull { it.second } ?: 0f

    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                text = if (maxPower > 0f) "峰值 ${fmt(maxPower, 1)} kW" else "充电功率",
                color = DolphinPalette.Muted,
                fontSize = 10.5.sp
            )
            Text(
                text = if (points.size >= 2) "${points.size} 个采样点" else "等待车机功率",
                color = DolphinPalette.Muted,
                fontSize = 10.5.sp
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 5.dp),
            contentAlignment = Alignment.Center
        ) {
            Canvas(Modifier.fillMaxWidth().height(116.dp)) {
                val padX = 5.dp.toPx()
                val padTop = 8.dp.toPx()
                val padBottom = 7.dp.toPx()
                val usableW = size.width - padX * 2f
                val usableH = size.height - padTop - padBottom

                // 三条水平参考线，让曲线有比例感。
                for (i in 0..3) {
                    val y = padTop + usableH * i / 3f
                    drawLine(
                        color = DolphinPalette.Outline.copy(alpha = 0.55f),
                        start = Offset(padX, y),
                        end = Offset(size.width - padX, y),
                        strokeWidth = 1.dp.toPx()
                    )
                }

                if (points.size < 2) {
                    drawLine(
                        color = color.copy(alpha = 0.3f),
                        start = Offset(padX, size.height - padBottom),
                        end = Offset(size.width - padX, size.height - padBottom),
                        strokeWidth = 2.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                    return@Canvas
                }

                val socSpan = (maxSoc - minSoc).coerceAtLeast(1f)
                val powerSpan = (maxPower * 1.12f).coerceAtLeast(1f)

                fun point(soc: Float, power: Float): Offset {
                    val x = padX + usableW * ((soc - minSoc) / socSpan)
                    val y = padTop + usableH * (1f - power / powerSpan)
                    return Offset(x, y)
                }

                val path = Path().apply {
                    val first = point(points[0].first, points[0].second)
                    moveTo(first.x, first.y)
                    for (i in 1 until points.size) {
                        val p = point(points[i].first, points[i].second)
                        lineTo(p.x, p.y)
                    }
                }

                val fill = Path().apply {
                    addPath(path)
                    lineTo(size.width - padX, size.height - padBottom)
                    lineTo(padX, size.height - padBottom)
                    close()
                }

                drawPath(
                    path = fill,
                    brush = Brush.verticalGradient(
                        colors = listOf(color.copy(alpha = 0.26f), Color.Transparent)
                    )
                )
                drawPath(
                    path = path,
                    color = color,
                    style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round)
                )

                val last = point(points.last().first, points.last().second)
                drawCircle(color = color.copy(alpha = 0.2f), radius = 6.dp.toPx(), center = last)
                drawCircle(color = color, radius = 3.dp.toPx(), center = last)
            }

            if (points.size < 2) {
                Text(
                    text = "再充一会儿就有曲线了",
                    color = DolphinPalette.Muted,
                    fontSize = 11.5.sp,
                    textAlign = TextAlign.Center
                )
            }
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = if (points.isNotEmpty()) "SOC ${fmt(minSoc, 0)}%" else "SOC",
                color = DolphinPalette.Muted,
                fontSize = 10.5.sp
            )
            Text(
                text = if (points.isNotEmpty()) "SOC ${fmt(maxSoc, 0)}%" else "",
                color = DolphinPalette.Muted,
                fontSize = 10.5.sp
            )
        }
    }
}
