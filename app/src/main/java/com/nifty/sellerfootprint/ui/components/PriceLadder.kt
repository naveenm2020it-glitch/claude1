package com.nifty.sellerfootprint.ui.components

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.nifty.sellerfootprint.model.FootprintZone
import com.nifty.sellerfootprint.model.ZoneRole
import com.nifty.sellerfootprint.model.ZoneStatus

/**
 * Draws the zones to scale against spot. Validated zones are solid, candidates are outlined.
 * Support sits below spot and resistance above it, so the picture reads top-down like a chart.
 */
@Composable
fun PriceLadder(spot: Double, zones: List<FootprintZone>, modifier: Modifier = Modifier) {
    val drawable = zones.filter { it.lowerBoundary != null && it.upperBoundary != null }
    if (drawable.isEmpty()) return

    val density = LocalDensity.current.density
    val spotArgb = MaterialTheme.colorScheme.primary
    val lows = drawable.mapNotNull { it.lowerBoundary } + spot
    val highs = drawable.mapNotNull { it.upperBoundary } + spot
    val minPrice = (lows.minOrNull() ?: spot) - 20.0
    val maxPrice = (highs.maxOrNull() ?: spot) + 20.0
    val span = (maxPrice - minPrice).coerceAtLeast(1.0)

    Canvas(modifier.fillMaxWidth().height(280.dp)) {
        val width = size.width
        val height = size.height
        val barRight = width * 0.56f
        val labelX = width * 0.60f

        fun yOf(price: Double): Float = ((maxPrice - price) / span * height).toFloat()

        val paint = Paint().apply {
            isAntiAlias = true
            textSize = 12f * density
        }

        drawable.forEach { zone ->
            val lower = zone.lowerBoundary ?: return@forEach
            val upper = zone.upperBoundary ?: return@forEach
            val isSupport = zone.role == ZoneRole.S1 || zone.role == ZoneRole.S2
            val base = if (isSupport) Palette.Support else Palette.Resistance
            val validated = zone.status == ZoneStatus.VALIDATED
            val top = yOf(upper)
            val bottom = yOf(lower)
            val bandHeight = maxOf(bottom - top, 8f * density)

            drawRect(
                color = base.copy(alpha = if (validated) 0.85f else 0.22f),
                topLeft = Offset(0f, top),
                size = Size(barRight, bandHeight)
            )
            if (!validated) {
                drawRect(
                    color = base,
                    topLeft = Offset(0f, top),
                    size = Size(barRight, bandHeight),
                    style = Stroke(width = 1.5f * density)
                )
            }

            paint.color = base.toArgb()
            val label = "${zone.role.code}  ${priceText(lower)} – ${priceText(upper)}"
            drawContext.canvas.nativeCanvas.drawText(
                label,
                labelX,
                top + bandHeight / 2f + paint.textSize / 3f,
                paint
            )
        }

        val spotY = yOf(spot)
        drawLine(
            color = Palette.Neutral,
            start = Offset(0f, spotY),
            end = Offset(width, spotY),
            strokeWidth = 2f * density,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f * density, 6f * density))
        )
        paint.color = spotArgb.toArgb()
        drawContext.canvas.nativeCanvas.drawText(
            "Spot ${priceText(spot)}",
            labelX,
            spotY - 6f * density,
            paint
        )
    }
}
