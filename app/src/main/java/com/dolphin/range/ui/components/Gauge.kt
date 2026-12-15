package com.dolphin.range.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dolphin.range.ui.theme.DolphinPalette
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

@Composable
fun RangeGauge(
    rangeKm: Float,
    socPct: Float,
    modifier: Modifier = Modifier,
    connected: Boolean = true,
    compact: Boolean = false,
    title: String = "剩余续航",
    subtitle: String? = null
) {
    // 数据每 250ms 刷一次，如果直接拿浮点数当动画目标，表盘就永远在追一个动来动去的数，
    // 整页会一直 50fps 重绘（车机上很费电，旧机型还会卡）。显示的字本来就是整数，
    // 取整后再动画：数值不变时动画能停下来，只有真正跳 1 km / 1% 才动一下。
    val range by animateFloatAsState(
        targetValue = rangeKm.roundToInt().toFloat(),
        animationSpec = tween(900, easing = FastOutSlowInEasing),
        label = "range"
    )
    val soc by animateFloatAsState(
        targetValue = socPct.roundToInt().toFloat(),
        animationSpec = tween(900, easing = FastOutSlowInEasing),
        label = "soc"
    )

    val shownSoc = if (connected) soc else 0f
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        // 表盘是按短边裁圆的，文字块必须限制在圆内的弦宽里，否则会压到刻度弧。
        val ringDp = androidx.compose.ui.unit.min(maxWidth, maxHeight)
        // 圆环直径 = 短边 - 两侧 27dp 内缩；文字再留一点余量，避免压到刻度。
        val textWidth = (ringDp - 54.dp) * 0.9f
        Canvas(Modifier.fillMaxSize()) {
            val stroke = 14.dp.toPx()
            val inset = 27.dp.toPx()
            val diameter = min(size.width, size.height) - inset * 2f
            val topLeft = Offset((size.width - diameter) / 2f, (size.height - diameter) / 2f)
            val arcSize = Size(diameter, diameter)
            val startAngle = 135f
            val fullSweep = 270f
            val center = Offset(size.width / 2f, size.height / 2f)
            val radius = diameter / 2f

            drawArc(
                color = Color.White.copy(alpha = 0.055f),
                startAngle = startAngle,
                sweepAngle = fullSweep,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = stroke, cap = StrokeCap.Round)
            )

            val brush = Brush.linearGradient(
                colors = listOf(DolphinPalette.Teal, DolphinPalette.Blue),
                start = Offset(topLeft.x, topLeft.y),
                end = Offset(topLeft.x + diameter, topLeft.y + diameter)
            )
            val sweep = fullSweep * (shownSoc / 100f).coerceIn(0f, 1f)

            if (sweep > 0.4f) {
                drawArc(
                    brush = brush,
                    startAngle = startAngle,
                    sweepAngle = sweep,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    alpha = 0.16f,
                    style = Stroke(width = stroke * 2.6f, cap = StrokeCap.Round)
                )
                drawArc(
                    brush = brush,
                    startAngle = startAngle,
                    sweepAngle = sweep,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = stroke, cap = StrokeCap.Round)
                )
            }

            for (i in 0..20) {
                val angle = Math.toRadians((startAngle + fullSweep * i / 20f).toDouble())
                val dir = Offset(cos(angle).toFloat(), sin(angle).toFloat())
                val active = connected && i <= (shownSoc / 5f)
                val inner = radius + stroke * 0.85f
                val outer = radius + stroke * 1.55f
                drawLine(
                    color = if (active) DolphinPalette.Teal.copy(alpha = 0.8f)
                    else Color.White.copy(alpha = 0.09f),
                    start = center + dir * inner,
                    end = center + dir * outer,
                    strokeWidth = 1.6.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }

            if (sweep > 0.4f) {
                val angle = Math.toRadians((startAngle + sweep).toDouble())
                val endpoint = center + Offset(cos(angle).toFloat(), sin(angle).toFloat()) * radius
                drawCircle(Color.White.copy(alpha = 0.95f), 5.dp.toPx(), endpoint)
                drawCircle(DolphinPalette.Teal, 2.6.dp.toPx(), endpoint)
            }
        }

        Column(
            modifier = Modifier.width(textWidth),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = title,
                color = DolphinPalette.Muted,
                fontSize = 12.5.sp,
                letterSpacing = 1.sp,
                maxLines = 1
            )
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    text = if (connected) range.roundToInt().toString() else "待连接",
                    color = if (connected) DolphinPalette.Text else DolphinPalette.Muted,
                    fontSize = if (!connected) 26.sp else if (compact) 40.sp else 56.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = if (connected) FontFamily.Monospace else FontFamily.Default,
                    lineHeight = if (compact) 42.sp else 58.sp,
                    maxLines = 1
                )
                if (connected) {
                    Text(
                        text = "km",
                        color = DolphinPalette.Muted,
                        fontSize = 17.5.sp,
                        modifier = Modifier.padding(bottom = 8.dp, start = 4.dp)
                    )
                }
            }
            if (!connected) {
                Text(
                    text = "连接数据源后显示续航",
                    color = DolphinPalette.TextSecondary,
                    fontSize = 12.5.sp,
                    lineHeight = 14.sp,
                    maxLines = 2,
                    textAlign = TextAlign.Center
                )
            } else if (subtitle != null) {
                Text(
                    text = subtitle,
                    color = DolphinPalette.TextSecondary,
                    fontSize = 12.5.sp,
                    lineHeight = 14.sp,
                    maxLines = 2,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}
