package net.nateshome.thermal.ui.live

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FlashlightOff
import androidx.compose.material.icons.outlined.FlashlightOn
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import net.nateshome.thermal.LiveTelemetryState
import net.nateshome.thermal.RoiToolType
import net.nateshome.thermal.ThermalRoi
import net.nateshome.thermal.data.AppSettings
import net.nateshome.thermal.data.SrMode
import net.nateshome.thermal.data.TempUnit
import net.nateshome.thermal.nativebridge.ThermalPaletteCatalog
import net.nateshome.thermal.ui.theme.ThermalNumericStyle
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Interactive vertical colorbar calibrated to the active LUT with draggable min/max span grips
 * and a 48dp Auto/Manual span toggle.
 */
@Composable
fun ColorbarRail(
    settings: AppSettings,
    telemetry: LiveTelemetryState,
    onToggleAutoSpan: () -> Unit,
    onAdjustManualSpan: (Float, Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = ThermalPaletteCatalog.byId(settings.thermalPaletteIndex)
    val unit = settings.tempUnit
    val dispMax = if (settings.autoSpan) telemetry.maxC else settings.manualMaxC
    val dispMin = if (settings.autoSpan) telemetry.minC else settings.manualMinC

    Surface(
        modifier = modifier.width(84.dp),
        shape = RoundedCornerShape(16.dp),
        color = Color(0xD910141C),
        border = BorderStroke(1.dp, Color(0xFF2B3240))
    ) {
        Column(
            modifier = Modifier
                .fillMaxHeight()
                .padding(vertical = 8.dp, horizontal = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = unit.format(dispMax, 1),
                style = ThermalNumericStyle.copy(color = Color(0xFFF6F8FC)),
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Clip
            )

            Box(
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 8.dp)
                    .width(26.dp)
                    .clip(RoundedCornerShape(13.dp))
                    .background(Brush.verticalGradient(palette.stops.reversed()))
                    .pointerInput(settings.autoSpan, dispMin, dispMax) {
                        detectVerticalDragGestures { change, dragAmount ->
                            change.consume()
                            val h = size.height.toFloat().coerceAtLeast(1f)
                            val yNorm = (change.position.y / h).coerceIn(0f, 1f)
                            val deltaTemp = -(dragAmount / h) * 35f
                            if (yNorm < 0.5f) {
                                val nextMax = (dispMax + deltaTemp).coerceAtLeast(dispMin + 1.5f)
                                onAdjustManualSpan(dispMin, nextMax)
                            } else {
                                val nextMin = (dispMin + deltaTemp).coerceAtMost(dispMax - 1.5f)
                                onAdjustManualSpan(nextMin, dispMax)
                            }
                        }
                    }
            ) {
                // Visual notch grip cues top & bottom
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 5.dp)
                        .width(12.dp)
                        .height(2.dp)
                        .background(Color(0xCC07080A), RoundedCornerShape(1.dp))
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 5.dp)
                        .width(12.dp)
                        .height(2.dp)
                        .background(Color(0xCCF6F8FC), RoundedCornerShape(1.dp))
                )
            }

            Text(
                text = unit.format(dispMin, 1),
                style = ThermalNumericStyle.copy(color = Color(0xFFD5DCE8)),
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Clip
            )

            Spacer(Modifier.height(6.dp))

            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(onClick = onToggleAutoSpan),
                color = if (settings.autoSpan) Color(0xFF213042) else MaterialTheme.colorScheme.primaryContainer,
                shape = RoundedCornerShape(10.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = if (settings.autoSpan) Icons.Outlined.LockOpen else Icons.Outlined.Lock,
                        contentDescription = if (settings.autoSpan) "Auto span active" else "Manual span locked",
                        tint = if (settings.autoSpan) Color(0xFFF4F6FA) else MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(Modifier.width(3.dp))
                    Text(
                        text = if (settings.autoSpan) "Auto" else "Lock",
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = if (settings.autoSpan) Color(0xFFF4F6FA) else MaterialTheme.colorScheme.onPrimaryContainer,
                            fontWeight = FontWeight.Bold
                        ),
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Clip
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LookInspectorPanel(
    settings: AppSettings,
    hasCameraPermission: Boolean,
    npuBackendLabel: String,
    npuLatencyMs: Float,
    onUpdateSettings: ((AppSettings) -> AppSettings) -> Unit,
    onRequestCameraPermission: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        SectionLabel("Thermal Colormap")
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ThermalPaletteCatalog.palettes.chunked(3).forEach { rowItems ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    rowItems.forEach { pal ->
                        val selected = settings.thermalPaletteIndex == pal.id
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .height(54.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onUpdateSettings { it.copy(thermalPaletteIndex = pal.id) } },
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            border = BorderStroke(
                                width = if (selected) 2.dp else 1.dp,
                                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                            )
                        ) {
                            Column(
                                modifier = Modifier.padding(5.dp),
                                verticalArrangement = Arrangement.SpaceBetween
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(20.dp)
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(Brush.horizontalGradient(pal.stops))
                                )
                                Text(
                                    text = pal.name,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 2.dp)
                                )
                            }
                        }
                    }
                    repeat(3 - rowItems.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        SectionLabel("Super-Resolution & Detail")
        val srOptions = SrMode.entries
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            srOptions.forEachIndexed { idx, mode ->
                SegmentedButton(
                    selected = settings.srMode == mode,
                    onClick = { onUpdateSettings { it.copy(srMode = mode) } },
                    shape = SegmentedButtonDefaults.itemShape(index = idx, count = srOptions.size),
                    icon = {},
                    contentPadding = PaddingValues(horizontal = 6.dp),
                    label = {
                        Text(
                            text = when (mode) {
                                SrMode.OFF -> "256"
                                SrMode.MFSR -> "MFSR"
                                SrMode.HYBRID_NPU_MFSR -> "AI+MF"
                            },
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(Icons.Outlined.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                Text(
                    text = npuBackendLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (npuLatencyMs > 0f) {
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "${"%.1f".format(npuLatencyMs)} ms",
                    style = ThermalNumericStyle,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }

        if (settings.srMode == SrMode.HYBRID_NPU_MFSR) {
            LabeledSlider(
                label = "AI SR Weight",
                valueText = "${(settings.srAiBlend * 100f).roundToInt()}%",
                value = settings.srAiBlend,
                range = 0f..1f,
                onValueChange = { v -> onUpdateSettings { it.copy(srAiBlend = v) } }
            )
        }

        LabeledSlider(
            label = "DDE Detail Sharpening",
            valueText = "${"%.2f".format(settings.ddeStrength)}x",
            value = settings.ddeStrength,
            range = 0f..2f,
            onValueChange = { v -> onUpdateSettings { it.copy(ddeStrength = v) } }
        )

        LabeledSlider(
            label = "Temporal Noise Filter",
            valueText = "${(settings.temporalAlpha * 100f).roundToInt()}%",
            value = settings.temporalAlpha,
            range = 0.05f..1f,
            onValueChange = { v -> onUpdateSettings { it.copy(temporalAlpha = v) } }
        )

        RowSwitch(
            title = "Column FPN Destripe",
            subtitle = "Suppress vertical microbolometer stripes",
            checked = settings.destripe,
            onCheckedChange = { c -> onUpdateSettings { it.copy(destripe = c) } }
        )

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        SectionLabel("Visible MSX Camera & Low-Light")
        val msxLabels = listOf("Off", "Edges", "Blend", "PiP")
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            msxLabels.forEachIndexed { idx, label ->
                SegmentedButton(
                    selected = settings.msxMode == idx,
                    onClick = {
                        if (idx != 0 && !hasCameraPermission) {
                            onRequestCameraPermission()
                        }
                        onUpdateSettings { it.copy(msxMode = idx) }
                    },
                    shape = SegmentedButtonDefaults.itemShape(index = idx, count = msxLabels.size),
                    icon = {},
                    contentPadding = PaddingValues(horizontal = 4.dp),
                    label = { Text(label, maxLines = 1, softWrap = false) }
                )
            }
        }

        if (settings.msxMode != 0 && !hasCameraPermission) {
            FilledTonalButton(
                onClick = onRequestCameraPermission,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Outlined.CameraAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Grant Camera Permission")
            }
        }

        if (settings.msxMode != 0) {
            LabeledSlider(
                label = "MSX Strength",
                valueText = "${(settings.msxStrength * 100f).roundToInt()}%",
                value = settings.msxStrength,
                range = 0.1f..1f,
                onValueChange = { v -> onUpdateSettings { it.copy(msxStrength = v) } }
            )

            RowSwitch(
                title = "Low-Light MSX Boost",
                subtitle = "Raise rear Camera2 ISO & EV for dim rooms",
                checked = settings.msxLowLightBoost,
                onCheckedChange = { c -> onUpdateSettings { it.copy(msxLowLightBoost = c) } }
            )

            LabeledSlider(
                label = "Parallax X",
                valueText = "%+.2f".format(settings.msxParallaxX),
                value = settings.msxParallaxX,
                range = -0.25f..0.25f,
                onValueChange = { v -> onUpdateSettings { it.copy(msxParallaxX = v) } }
            )

            LabeledSlider(
                label = "Parallax Y",
                valueText = "%+.2f".format(settings.msxParallaxY),
                value = settings.msxParallaxY,
                range = -0.25f..0.25f,
                onValueChange = { v -> onUpdateSettings { it.copy(msxParallaxY = v) } }
            )

            LabeledSlider(
                label = "Visible FOV Zoom",
                valueText = "${"%.2f".format(settings.msxZoom)}x",
                value = settings.msxZoom,
                range = 0.80f..1.60f,
                onValueChange = { v -> onUpdateSettings { it.copy(msxZoom = v) } }
            )

            OutlinedButton(
                onClick = {
                    onUpdateSettings { it.copy(msxParallaxX = 0f, msxParallaxY = 0f, msxZoom = 1.12f) }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Outlined.RestartAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Reset MSX Alignment")
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(
                    imageVector = if (settings.msxTorchLevel > 0.01f) Icons.Outlined.FlashlightOn else Icons.Outlined.FlashlightOff,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = if (settings.msxTorchLevel > 0.01f) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text("Rear Torch Dimmer", style = MaterialTheme.typography.titleSmall)
            }
            Text(
                text = if (settings.msxTorchLevel <= 0.01f) "Off" else "${(settings.msxTorchLevel * 100f).roundToInt()}%",
                style = ThermalNumericStyle,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                softWrap = false
            )
        }
        Slider(
            value = settings.msxTorchLevel,
            onValueChange = { v -> onUpdateSettings { it.copy(msxTorchLevel = if (v < 0.02f) 0f else v) } },
            valueRange = 0f..1f
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MeasureInspectorPanel(
    settings: AppSettings,
    telemetry: LiveTelemetryState,
    rois: List<ThermalRoi>,
    activeTool: RoiToolType,
    onSelectTool: (RoiToolType) -> Unit,
    onRemoveRoi: (Int) -> Unit,
    onClearRois: () -> Unit,
    onUpdateSettings: ((AppSettings) -> AppSettings) -> Unit,
    modifier: Modifier = Modifier
) {
    val unit = settings.tempUnit
    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            SectionLabel("Placement Tools")
            if (rois.isNotEmpty()) {
                OutlinedButton(
                    onClick = onClearRois,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("Clear All", style = MaterialTheme.typography.labelMedium)
                }
            }
        }

        // Balanced 2x2 tool grid so every chip has spacious width & zero orphan rows
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(
                listOf(RoiToolType.SPOT, RoiToolType.LINE),
                listOf(RoiToolType.RECT, RoiToolType.CIRCLE)
            ).forEach { pair ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    pair.forEach { tool ->
                        FilterChip(
                            selected = activeTool == tool,
                            onClick = { onSelectTool(tool) },
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp),
                            label = {
                                Text(
                                    text = "+ ${tool.label}",
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        )
                    }
                }
            }
        }

        if (activeTool != RoiToolType.NONE) {
            Text(
                text = "Tap the thermal feed to place ${activeTool.label}. Toggle tool off or grab probes to reposition.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary
            )
        }

        if (rois.isNotEmpty()) {
            val baseAvg = rois.first().avgC
            rois.forEachIndexed { idx, roi ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            val title = "${roi.type.label} #${idx + 1}" +
                                if (idx > 0) " (${unit.formatDelta(roi.avgC - baseAvg)} vs #1)" else ""
                            Text(title, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (roi.type == RoiToolType.SPOT) {
                                Text(
                                    text = "Temp ${unit.format(roi.avgC)}",
                                    style = ThermalNumericStyle.copy(color = MaterialTheme.colorScheme.onSurfaceVariant),
                                    maxLines = 1
                                )
                            } else {
                                Text(
                                    text = "Avg ${unit.format(roi.avgC)} · Span ${unit.format(roi.minC)}..${unit.format(roi.maxC)}",
                                    style = ThermalNumericStyle.copy(color = MaterialTheme.colorScheme.onSurfaceVariant),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        IconButton(onClick = { onRemoveRoi(roi.id) }, modifier = Modifier.size(48.dp)) {
                            Icon(Icons.Outlined.DeleteOutline, contentDescription = "Delete probe")
                        }
                    }
                }
            }
        } else {
            Text(
                text = "No measurement probes placed. Choose Spot, Line, Box, or Circle above and tap the feed.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        val firstLine = rois.firstOrNull { it.type == RoiToolType.LINE }
        if (firstLine != null) {
            SectionLabel("Line Thermal Profile")
            SparklineCard(
                values = telemetry.lineProfile,
                minLabel = unit.format(firstLine.minC),
                maxLabel = unit.format(firstLine.maxC),
                accentColor = MaterialTheme.colorScheme.primary,
                gridColor = MaterialTheme.colorScheme.outlineVariant
            )
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        SectionLabel("Isotherm Highlight")
        val isoLabels = listOf("Off", "Hi", "Lo", "Band")
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            isoLabels.forEachIndexed { idx, label ->
                SegmentedButton(
                    selected = settings.isothermMode == idx,
                    onClick = { onUpdateSettings { it.copy(isothermMode = idx) } },
                    shape = SegmentedButtonDefaults.itemShape(index = idx, count = isoLabels.size),
                    icon = {},
                    contentPadding = PaddingValues(horizontal = 4.dp),
                    label = { Text(label, maxLines = 1, softWrap = false) }
                )
            }
        }
        if (settings.isothermMode != 0) {
            LabeledSlider(
                label = "Low Threshold",
                valueText = unit.format(settings.isoLowC),
                value = settings.isoLowC,
                range = -10f..120f,
                onValueChange = { v -> onUpdateSettings { it.copy(isoLowC = v.coerceAtMost(it.isoHighC - 1f)) } }
            )
            if (settings.isothermMode == 3) {
                LabeledSlider(
                    label = "High Threshold",
                    valueText = unit.format(settings.isoHighC),
                    value = settings.isoHighC,
                    range = 0f..250f,
                    onValueChange = { v -> onUpdateSettings { it.copy(isoHighC = v.coerceAtLeast(it.isoLowC + 1f)) } }
                )
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        SectionLabel("Scene Temperature Histogram")
        HistogramCard(
            bins = telemetry.histogram,
            minLabel = unit.format(telemetry.minC),
            maxLabel = unit.format(telemetry.maxC),
            barColor = MaterialTheme.colorScheme.primary,
            gridColor = MaterialTheme.colorScheme.outlineVariant
        )
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun RadiometryInspectorPanel(
    settings: AppSettings,
    onUpdateSettings: ((AppSettings) -> AppSettings) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SectionLabel("Temperature Unit")
        val units = TempUnit.entries
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            units.forEachIndexed { idx, u ->
                SegmentedButton(
                    selected = settings.tempUnit == u,
                    onClick = { onUpdateSettings { it.copy(tempUnit = u) } },
                    shape = SegmentedButtonDefaults.itemShape(index = idx, count = units.size),
                    icon = {},
                    label = { Text(u.symbol, maxLines = 1, softWrap = false) }
                )
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        SectionLabel("Material Emissivity (ε)")
        val presets = listOf(
            "Skin 0.98" to 0.98f,
            "Matte 0.95" to 0.95f,
            "PCB 0.85" to 0.85f,
            "Paint 0.90" to 0.90f,
            "Metal 0.60" to 0.60f,
            "Shiny 0.15" to 0.15f
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            presets.forEach { (label, valE) ->
                FilterChip(
                    selected = abs(settings.emissivity - valE) < 0.015f,
                    onClick = { onUpdateSettings { it.copy(emissivity = valE) } },
                    label = { Text(label) }
                )
            }
        }

        LabeledSlider(
            label = "Custom Emissivity",
            valueText = "%.2f".format(settings.emissivity),
            value = settings.emissivity,
            range = 0.10f..1.00f,
            onValueChange = { v -> onUpdateSettings { it.copy(emissivity = v) } }
        )

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        SectionLabel("Atmospheric & Environment")
        LabeledSlider(
            label = "Reflected Temp",
            valueText = settings.tempUnit.format(settings.reflectedTempC),
            value = settings.reflectedTempC,
            range = -20f..80f,
            onValueChange = { v -> onUpdateSettings { it.copy(reflectedTempC = v) } }
        )
        LabeledSlider(
            label = "Air Temp",
            valueText = settings.tempUnit.format(settings.airTempC),
            value = settings.airTempC,
            range = -20f..60f,
            onValueChange = { v -> onUpdateSettings { it.copy(airTempC = v) } }
        )
        LabeledSlider(
            label = "Humidity",
            valueText = "${(settings.humidity * 100f).roundToInt()}%",
            value = settings.humidity,
            range = 0.05f..0.98f,
            onValueChange = { v -> onUpdateSettings { it.copy(humidity = v) } }
        )
        LabeledSlider(
            label = "Distance",
            valueText = "${"%.1f".format(settings.distanceM)} m",
            value = settings.distanceM,
            range = 0.2f..20f,
            onValueChange = { v -> onUpdateSettings { it.copy(distanceM = v) } }
        )

        RowSwitch(
            title = "Atmospheric Transmittance (τ)",
            subtitle = "Compensate H₂O vapor attenuation over distance",
            checked = settings.useAtmospheric,
            onCheckedChange = { c -> onUpdateSettings { it.copy(useAtmospheric = c) } }
        )

        RowSwitch(
            title = "Smart Drift Shutter Guard",
            subtitle = "Notify or auto-NUC when FPA temp shifts >0.35°C",
            checked = settings.smartShutterGuard,
            onCheckedChange = { c -> onUpdateSettings { it.copy(smartShutterGuard = c) } }
        )
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text.uppercase(),
        style = MaterialTheme.typography.labelSmall.copy(
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.Bold
        )
    )
}

@Composable
private fun LabeledSlider(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = valueText,
                style = ThermalNumericStyle,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                softWrap = false
            )
        }
        Slider(value = value, onValueChange = onValueChange, valueRange = range)
    }
}

@Composable
private fun RowSwitch(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun HistogramCard(
    bins: FloatArray,
    minLabel: String,
    maxLabel: String,
    barColor: Color,
    gridColor: Color
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, gridColor)
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Canvas(modifier = Modifier.fillMaxWidth().height(72.dp)) {
                val peak = bins.maxOrNull()?.coerceAtLeast(0.001f) ?: 1f
                val step = size.width / bins.size.toFloat()
                for (i in bins.indices) {
                    val h = (bins[i] / peak) * size.height
                    drawLine(
                        color = barColor.copy(alpha = 0.85f),
                        start = Offset(i * step + step * 0.5f, size.height),
                        end = Offset(i * step + step * 0.5f, size.height - h),
                        strokeWidth = max(1.5f, step * 0.82f)
                    )
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(minLabel, style = ThermalNumericStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(maxLabel, style = ThermalNumericStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun SparklineCard(
    values: FloatArray,
    minLabel: String,
    maxLabel: String,
    accentColor: Color,
    gridColor: Color
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, gridColor)
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Canvas(modifier = Modifier.fillMaxWidth().height(64.dp)) {
                val mn = values.minOrNull() ?: 0f
                val mx = (values.maxOrNull() ?: 1f).coerceAtLeast(mn + 0.25f)
                val path = Path()
                values.forEachIndexed { idx, v ->
                    val x = idx / (values.size - 1).coerceAtLeast(1).toFloat() * size.width
                    val y = size.height - ((v - mn) / (mx - mn)) * size.height
                    if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                drawPath(
                    path = path,
                    color = accentColor,
                    style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                )
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Min $minLabel", style = ThermalNumericStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("Max $maxLabel", style = ThermalNumericStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
