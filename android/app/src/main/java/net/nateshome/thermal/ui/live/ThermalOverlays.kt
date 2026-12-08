package net.nateshome.thermal.ui.live

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import net.nateshome.thermal.LiveTelemetryState
import net.nateshome.thermal.RoiToolType
import net.nateshome.thermal.ThermalRoi
import net.nateshome.thermal.data.TempUnit
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

private data class PendingPill(
    val text: String,
    val anchor: Offset,
    val dotColor: Color
)

@Composable
fun ThermalCanvasOverlay(
    telemetry: LiveTelemetryState,
    rois: List<ThermalRoi>,
    activeTool: RoiToolType,
    unit: TempUnit,
    accentColor: Color,
    showPeaks: Boolean = true,
    showCenterCrosshair: Boolean = true,
    onTapCanvas: (Float, Float) -> Unit,
    onDragRoi: (Int, Float, Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val textMeasurer = rememberTextMeasurer()
    var draggedRoiId by remember { mutableIntStateOf(-1) }

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(activeTool, rois.size) {
                detectTapGestures { pos ->
                    if (size.width > 0 && size.height > 0) {
                        onTapCanvas(pos.x / size.width.toFloat(), pos.y / size.height.toFloat())
                    }
                }
            }
            .pointerInput(rois) {
                detectDragGestures(
                    onDragStart = { start ->
                        if (size.width <= 0 || size.height <= 0) return@detectDragGestures
                        val nx = start.x / size.width.toFloat()
                        val ny = start.y / size.height.toFloat()
                        var bestId = -1
                        var bestDist = 0.08f
                        for (r in rois) {
                            val d = hypot(r.x1 - nx, r.y1 - ny)
                            if (d < bestDist) {
                                bestDist = d
                                bestId = r.id
                            }
                        }
                        draggedRoiId = bestId
                    },
                    onDrag = { change, _ ->
                        if (draggedRoiId >= 0 && size.width > 0 && size.height > 0) {
                            change.consume()
                            val nx = (change.position.x / size.width.toFloat()).coerceIn(0.03f, 0.97f)
                            val ny = (change.position.y / size.height.toFloat()).coerceIn(0.03f, 0.97f)
                            onDragRoi(draggedRoiId, nx, ny)
                        }
                    },
                    onDragEnd = { draggedRoiId = -1 },
                    onDragCancel = { draggedRoiId = -1 }
                )
            }
    ) {
        val w = size.width
        val h = size.height
        if (w <= 4f || h <= 4f || !telemetry.hasValidFrame) return@Canvas

        val pendingPills = mutableListOf<PendingPill>()

        // PASS 1: Draw all geometric markers, reticles, lines, and ROI shapes FIRST
        if (showCenterCrosshair) {
            val cx = w * 0.5f
            val cy = h * 0.5f
            val arm = 10.dp.toPx()
            val gap = 3.5.dp.toPx()
            val ringCol = Color(0xFFF5F7FA).copy(alpha = 0.92f)
            val shadowCol = Color(0xFF07080A).copy(alpha = 0.78f)
            for (pass in 0..1) {
                val c = if (pass == 0) shadowCol else ringCol
                val sw = if (pass == 0) 3.dp.toPx() else 1.4.dp.toPx()
                drawLine(c, Offset(cx - arm, cy), Offset(cx - gap, cy), sw)
                drawLine(c, Offset(cx + gap, cy), Offset(cx + arm, cy), sw)
                drawLine(c, Offset(cx, cy - arm), Offset(cx, cy - gap), sw)
                drawLine(c, Offset(cx, cy + gap), Offset(cx, cy + arm), sw)
            }
            // Place center pill cleanly below-left to separate naturally from upper hot markers
            pendingPills += PendingPill(
                text = unit.format(telemetry.centerC),
                anchor = Offset(cx + 12.dp.toPx(), cy + 10.dp.toPx()),
                dotColor = ringCol
            )
        }

        if (showPeaks) {
            val hotPt = Offset(telemetry.maxX.coerceIn(0.02f, 0.98f) * w, telemetry.maxY.coerceIn(0.02f, 0.98f) * h)
            drawTriangleMarker(hotPt, Color(0xFFFF5C5C), pointUp = true)
            pendingPills += PendingPill(
                text = "H ${unit.format(telemetry.maxC)}",
                anchor = Offset(hotPt.x + 10.dp.toPx(), hotPt.y - 26.dp.toPx()),
                dotColor = Color(0xFFFF5C5C)
            )

            val coldPt = Offset(telemetry.minX.coerceIn(0.02f, 0.98f) * w, telemetry.minY.coerceIn(0.02f, 0.98f) * h)
            drawTriangleMarker(coldPt, Color(0xFF5CE1FF), pointUp = false)
            pendingPills += PendingPill(
                text = "C ${unit.format(telemetry.minC)}",
                anchor = Offset(coldPt.x + 10.dp.toPx(), coldPt.y + 8.dp.toPx()),
                dotColor = Color(0xFF5CE1FF)
            )
        }

        rois.forEachIndexed { idx, roi ->
            val labelPrefix = when (roi.type) {
                RoiToolType.SPOT -> "S${idx + 1}"
                RoiToolType.LINE -> "L${idx + 1}"
                RoiToolType.RECT -> "B${idx + 1}"
                RoiToolType.CIRCLE -> "C${idx + 1}"
                RoiToolType.NONE -> "R${idx + 1}"
            }
            val p1 = Offset(roi.x1 * w, roi.y1 * h)
            val p2 = Offset(roi.x2 * w, roi.y2 * h)

            when (roi.type) {
                RoiToolType.SPOT -> {
                    drawCircle(Color(0xFF07080A).copy(alpha = 0.7f), radius = 8.dp.toPx(), center = p1, style = Stroke(3.dp.toPx()))
                    drawCircle(accentColor, radius = 8.dp.toPx(), center = p1, style = Stroke(1.6.dp.toPx()))
                    drawCircle(accentColor, radius = 2.5.dp.toPx(), center = p1)
                    pendingPills += PendingPill(
                        text = "$labelPrefix ${unit.format(roi.avgC)}",
                        anchor = Offset(p1.x + 12.dp.toPx(), p1.y - 16.dp.toPx()),
                        dotColor = accentColor
                    )
                }
                RoiToolType.LINE -> {
                    val dash = PathEffect.dashPathEffect(floatArrayOf(12f, 8f))
                    drawLine(Color(0xFF07080A).copy(alpha = 0.7f), p1, p2, strokeWidth = 3.5.dp.toPx())
                    drawLine(accentColor, p1, p2, strokeWidth = 1.8.dp.toPx(), pathEffect = dash)
                    drawCircle(accentColor, radius = 4.dp.toPx(), center = p1)
                    drawCircle(accentColor, radius = 4.dp.toPx(), center = p2)
                    val mid = Offset((p1.x + p2.x) * 0.5f, (p1.y + p2.y) * 0.5f)
                    pendingPills += PendingPill(
                        text = "$labelPrefix Avg ${unit.format(roi.avgC)} (Max ${unit.format(roi.maxC)})",
                        anchor = Offset(mid.x - 40.dp.toPx(), mid.y - 30.dp.toPx()),
                        dotColor = accentColor
                    )
                }
                RoiToolType.RECT -> {
                    val left = min(p1.x, p2.x)
                    val top = min(p1.y, p2.y)
                    val bw = max(16f, abs(p2.x - p1.x))
                    val bh = max(16f, abs(p2.y - p1.y))
                    drawRect(Color(0xFF07080A).copy(alpha = 0.65f), Offset(left, top), Size(bw, bh), style = Stroke(3.dp.toPx()))
                    drawRect(accentColor, Offset(left, top), Size(bw, bh), style = Stroke(1.6.dp.toPx()))
                    drawCircle(accentColor, radius = 4.dp.toPx(), center = p1)
                    pendingPills += PendingPill(
                        text = "$labelPrefix ${unit.format(roi.minC)}..${unit.format(roi.maxC)}",
                        anchor = Offset(left, top - 28.dp.toPx()),
                        dotColor = accentColor
                    )
                }
                RoiToolType.CIRCLE -> {
                    val rad = max(18.dp.toPx(), hypot(p2.x - p1.x, p2.y - p1.y))
                    drawCircle(Color(0xFF07080A).copy(alpha = 0.65f), radius = rad, center = p1, style = Stroke(3.dp.toPx()))
                    drawCircle(accentColor, radius = rad, center = p1, style = Stroke(1.6.dp.toPx()))
                    drawCircle(accentColor, radius = 3.5.dp.toPx(), center = p1)
                    pendingPills += PendingPill(
                        text = "$labelPrefix ${unit.format(roi.avgC)}",
                        anchor = Offset(p1.x + rad * 0.4f, p1.y - rad - 24.dp.toPx()),
                        dotColor = accentColor
                    )
                }
                RoiToolType.NONE -> Unit
            }
        }

        // PASS 2: Render all temperature pills LAST with collision de-confliction
        val placedRects = mutableListOf<Rect>()
        for (pill in pendingPills) {
            drawNonOverlappingTagPill(
                textMeasurer = textMeasurer,
                text = pill.text,
                preferredAnchor = pill.anchor,
                dotColor = pill.dotColor,
                canvasSize = size,
                placedRects = placedRects
            )
        }
    }
}

private fun DrawScope.drawTriangleMarker(center: Offset, color: Color, pointUp: Boolean) {
    val r = 5.5.dp.toPx()
    val p = Path().apply {
        if (pointUp) {
            moveTo(center.x, center.y - r)
            lineTo(center.x + r * 0.85f, center.y + r * 0.7f)
            lineTo(center.x - r * 0.85f, center.y + r * 0.7f)
        } else {
            moveTo(center.x, center.y + r)
            lineTo(center.x + r * 0.85f, center.y - r * 0.7f)
            lineTo(center.x - r * 0.85f, center.y - r * 0.7f)
        }
        close()
    }
    drawPath(p, Color(0xFF07080A).copy(alpha = 0.75f), style = Stroke(2.5.dp.toPx()))
    drawPath(p, color)
}

internal fun DrawScope.drawNonOverlappingTagPill(
    textMeasurer: TextMeasurer,
    text: String,
    preferredAnchor: Offset,
    dotColor: Color,
    canvasSize: Size,
    placedRects: MutableList<Rect>
) {
    val style = TextStyle(
        color = Color(0xFFF6F8FC),
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        fontFeatureSettings = "tnum"
    )
    val measured = textMeasurer.measure(text, style = style)
    val padH = 6.dp.toPx()
    val padV = 3.dp.toPx()
    val pw = measured.size.width + padH * 2f
    val ph = measured.size.height + padV * 2f
    val gap = 4.dp.toPx()

    val maxLeft = max(4f, canvasSize.width - pw - 4f)
    val maxTop = max(4f, canvasSize.height - ph - 4f)

    val baseLeft = preferredAnchor.x.coerceIn(4f, maxLeft)
    val baseTop = preferredAnchor.y.coerceIn(4f, maxTop)

    val offsets = listOf(
        0f to 0f,
        0f to -(ph + gap),
        0f to (ph + gap),
        -(pw + gap) to 0f,
        (pw + gap) to 0f,
        0f to -2f * (ph + gap),
        0f to 2f * (ph + gap)
    )

    var chosen = Rect(baseLeft, baseTop, baseLeft + pw, baseTop + ph)
    for ((ox, oy) in offsets) {
        val l = (baseLeft + ox).coerceIn(4f, maxLeft)
        val t = (baseTop + oy).coerceIn(4f, maxTop)
        val candidate = Rect(l, t, l + pw, t + ph)
        if (placedRects.none { it.overlaps(candidate) }) {
            chosen = candidate
            break
        }
    }
    placedRects += chosen

    drawRoundRect(
        color = Color(0xD90D1016),
        topLeft = Offset(chosen.left, chosen.top),
        size = Size(pw, ph),
        cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx())
    )
    drawRoundRect(
        color = dotColor.copy(alpha = 0.80f),
        topLeft = Offset(chosen.left, chosen.top),
        size = Size(pw, ph),
        cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx()),
        style = Stroke(1.dp.toPx())
    )
    drawText(
        textLayoutResult = measured,
        topLeft = Offset(chosen.left + padH, chosen.top + padV)
    )
}
