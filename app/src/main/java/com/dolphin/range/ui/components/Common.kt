package com.dolphin.range.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dolphin.range.ui.theme.DolphinPalette
import java.util.Locale

@Composable
fun SurfaceCard(
    modifier: Modifier = Modifier,
    color: Color = DolphinPalette.Surface1,
    borderColor: Color = DolphinPalette.Outline.copy(alpha = 0.75f),
    contentPadding: PaddingValues = PaddingValues(18.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = color,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Column(modifier = Modifier.padding(contentPadding), content = content)
    }
}

@Composable
fun Pill(
    text: String,
    color: Color,
    background: Color = color.copy(alpha = 0.12f),
    dot: Boolean = true,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(background)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (dot) {
            Box(
                Modifier
                    .size(6.dp)
                    .background(color, CircleShape)
            )
            Spacer(Modifier.width(6.dp))
        }
        Text(
            text = text,
            color = color,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1
        )
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier.padding(start = 4.dp, top = 6.dp, bottom = 2.dp),
        color = DolphinPalette.Muted,
        fontSize = 13.5.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 1.sp
    )
}

@Composable
fun ChoiceChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(50),
        color = if (selected) DolphinPalette.Teal.copy(alpha = 0.14f) else DolphinPalette.Surface2,
        border = BorderStroke(
            1.dp,
            if (selected) DolphinPalette.Teal.copy(alpha = 0.65f) else DolphinPalette.Outline
        )
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            color = if (selected) DolphinPalette.Teal else DolphinPalette.TextSecondary,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
fun StatTile(
    label: String,
    value: String,
    unit: String,
    accent: Color,
    modifier: Modifier = Modifier,
    sub: String? = null
) {
    Surface(
        modifier = modifier.heightIn(min = 104.dp),
        shape = RoundedCornerShape(18.dp),
        color = DolphinPalette.Surface1,
        border = BorderStroke(1.dp, DolphinPalette.Outline.copy(alpha = 0.75f))
    ) {
        Column(Modifier.padding(15.dp)) {
            Text(label, color = DolphinPalette.Muted, fontSize = 12.5.sp, maxLines = 1)
            Spacer(Modifier.height(7.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    text = value,
                    color = accent,
                    fontSize = 25.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
                if (unit.isNotEmpty()) {
                    Spacer(Modifier.width(3.dp))
                    Text(
                        text = unit,
                        color = DolphinPalette.Muted,
                        fontSize = 11.5.sp,
                        modifier = Modifier.padding(bottom = 3.dp)
                    )
                }
            }
            if (sub != null) {
                Spacer(Modifier.height(3.dp))
                Text(sub, color = DolphinPalette.Muted, fontSize = 11.5.sp, maxLines = 1)
            }
        }
    }
}

@Composable
fun LabeledSlider(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    steps: Int = 0,
    accent: Color = DolphinPalette.Teal,
    enabled: Boolean = true
) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, color = DolphinPalette.TextSecondary, fontSize = 14.5.sp)
            Text(
                text = valueText,
                color = if (enabled) accent else DolphinPalette.Muted,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.Medium
            )
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            valueRange = range,
            steps = steps,
            enabled = enabled,
            colors = SliderDefaults.colors(
                thumbColor = accent,
                activeTrackColor = accent,
                inactiveTrackColor = DolphinPalette.Outline,
                activeTickColor = Color.Transparent,
                inactiveTickColor = Color.Transparent,
                disabledThumbColor = DolphinPalette.Muted,
                disabledActiveTrackColor = DolphinPalette.Outline,
                disabledInactiveTrackColor = DolphinPalette.Outline
            )
        )
    }
}

@Composable
fun MiniStat(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        Text(label, color = DolphinPalette.Muted, fontSize = 11.5.sp)
        Spacer(Modifier.height(2.dp))
        Text(value, color = DolphinPalette.TextSecondary, fontSize = 14.5.sp, fontWeight = FontWeight.Medium)
    }
}

fun fmt(value: Float, digits: Int = 0): String =
    String.format(Locale.US, "%.${digits}f", value)

fun fmtKwhPer100(whPerKm: Float): String = fmt(whPerKm / 10f, 1)

fun fmtDuration(ms: Long): String {
    val totalMin = (ms / 60_000L).toInt().coerceAtLeast(0)
    val h = totalMin / 60
    val m = totalMin % 60
    return if (h > 0) "${h}小时${m}分" else "${m}分钟"
}

fun fmtDurationShort(ms: Long): String {
    val totalSec = (ms / 1000L).toInt().coerceAtLeast(0)
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    return when {
        h > 0 -> "${h}h ${m}m"
        m > 0 -> "${m}m"
        else -> "${totalSec}s"
    }
}

fun fmtMinutes(min: Int): String {
    val h = min / 60
    val m = min % 60
    return if (h > 0) "${h}小时${m}分" else "${m}分钟"
}
