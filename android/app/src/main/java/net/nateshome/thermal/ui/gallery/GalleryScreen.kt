package net.nateshome.thermal.ui.gallery

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Thermostat
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.nateshome.thermal.ThermalViewModel
import net.nateshome.thermal.captures.CaptureItem
import net.nateshome.thermal.captures.ReanalysisStats
import net.nateshome.thermal.nativebridge.ThermalPaletteCatalog
import net.nateshome.thermal.ui.live.drawNonOverlappingTagPill
import net.nateshome.thermal.ui.theme.LocalBackdropColors
import net.nateshome.thermal.ui.theme.LocalThermalBezelColor
import net.nateshome.thermal.ui.theme.ThermalNumericStyle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun GalleryScreen(
    viewModel: ThermalViewModel,
    onBackToLive: () -> Unit,
    modifier: Modifier = Modifier
) {
    val captures by viewModel.captures.collectAsState()
    var selectedItem by remember { mutableStateOf<CaptureItem?>(null) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(LocalBackdropColors.current))
            .windowInsetsPadding(WindowInsets.displayCutout)
    ) {
        val current = selectedItem
        if (current != null && captures.any { it.file == current.file }) {
            RadiometricReanalysisView(
                item = current,
                viewModel = viewModel,
                onBack = { selectedItem = null },
                onDelete = {
                    viewModel.deleteCapture(current.file)
                    selectedItem = null
                }
            )
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 20.dp, vertical = 16.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        FilledTonalIconButton(onClick = onBackToLive, modifier = Modifier.size(48.dp)) {
                            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back to Live Viewfinder")
                        }
                        Column {
                            Text("Radiometric Captures", style = MaterialTheme.typography.headlineSmall)
                            val noun = if (captures.size == 1) "file" else "files"
                            Text(
                                text = "${captures.size} saved JPEG $noun with embedded 14-bit NUC & calibration tables",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    FilledTonalButton(onClick = onBackToLive) {
                        Icon(Icons.Outlined.CameraAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Live Viewfinder")
                    }
                }

                Spacer(Modifier.height(16.dp))

                if (captures.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                            shape = RoundedCornerShape(20.dp)
                        ) {
                            Column(
                                modifier = Modifier.padding(28.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    Icons.Outlined.Thermostat,
                                    contentDescription = null,
                                    modifier = Modifier.size(40.dp),
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Text("No thermal captures yet", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    text = "Tap the shutter button on the Live viewfinder to record lossless 14-bit radiometric JPEGs.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(Modifier.height(4.dp))
                                Button(onClick = onBackToLive) { Text("Back to Live Camera") }
                            }
                        }
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 230.dp),
                        contentPadding = PaddingValues(bottom = 24.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        items(captures, key = { it.file.absolutePath }) { item ->
                            CaptureGridTile(item = item, onClick = { selectedItem = item })
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CaptureGridTile(
    item: CaptureItem,
    onClick: () -> Unit
) {
    val thumb by produceState<Bitmap?>(initialValue = null, item.file) {
        value = withContext(Dispatchers.IO) {
            runCatching { BitmapFactory.decodeFile(item.file.absolutePath) }.getOrNull()
        }
    }
    val dateStr = remember(item.timestampMs) {
        SimpleDateFormat("MMM dd, HH:mm:ss", Locale.US).format(Date(item.timestampMs))
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(4f / 3f)
                    .background(LocalThermalBezelColor.current),
                contentAlignment = Alignment.Center
            ) {
                thumb?.let {
                    Image(
                        bitmap = it.asImageBitmap(),
                        contentDescription = item.name,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                }
                if (item.hasRadiometricData) {
                    Surface(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(8.dp),
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.primaryContainer
                    ) {
                        Text(
                            text = "RADIOMETRIC",
                            style = MaterialTheme.typography.labelSmall.copy(
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                fontWeight = FontWeight.Bold
                            ),
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            }
            Column(modifier = Modifier.padding(12.dp)) {
                Text(item.name, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    text = "$dateStr · ${item.sizeBytes / 1024} KB",
                    style = ThermalNumericStyle.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
                )
            }
        }
    }
}

@Composable
private fun RadiometricReanalysisView(
    item: CaptureItem,
    viewModel: ThermalViewModel,
    onBack: () -> Unit,
    onDelete: () -> Unit
) {
    val settings by viewModel.settings.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var paletteId by remember { mutableIntStateOf(settings.thermalPaletteIndex) }
    var autoSpan by remember { mutableStateOf(true) }
    var emissivity by remember { mutableFloatStateOf(settings.emissivity) }
    var spotX by remember { mutableFloatStateOf(0.5f) }
    var spotY by remember { mutableFloatStateOf(0.5f) }
    var notes by remember { mutableStateOf("") }

    var renderedBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var stats by remember { mutableStateOf<ReanalysisStats?>(null) }

    BackHandler(onBack = onBack)

    LaunchedEffect(item.file, paletteId, autoSpan, emissivity, spotX, spotY) {
        val res = viewModel.reanalyzeCapture(
            file = item.file,
            paletteId = paletteId,
            autoSpan = autoSpan,
            minC = settings.manualMinC,
            maxC = settings.manualMaxC,
            emissivity = emissivity,
            spotX = spotX,
            spotY = spotY
        )
        renderedBitmap = res.bitmap
        stats = res.stats
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        val wide = maxWidth >= 780.dp

        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FilledTonalIconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back to gallery")
                    }
                    Column {
                        Text(item.name, style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = if (item.hasRadiometricData) "Tap thermal image to move post-capture probe" else "Visual JPEG",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onDelete) {
                        Icon(Icons.Outlined.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Delete")
                    }
                    FilledTonalButton(
                        onClick = {
                            context.startActivity(Intent.createChooser(viewModel.buildShareJpegIntent(item.file), "Share Radiometric JPEG"))
                        }
                    ) {
                        Icon(Icons.Outlined.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Share")
                    }
                    Button(
                        enabled = renderedBitmap != null,
                        onClick = {
                            val bmp = renderedBitmap ?: return@Button
                            scope.launch {
                                val intent = viewModel.exportPdfReportIntent(item, bmp, stats, emissivity, notes)
                                context.startActivity(Intent.createChooser(intent, "Share Inspection Report PDF"))
                            }
                        }
                    ) {
                        Icon(Icons.Outlined.PictureAsPdf, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Export PDF")
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            if (wide) {
                Row(modifier = Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    ReanalysisImagePane(
                        bitmap = renderedBitmap,
                        spotX = spotX,
                        spotY = spotY,
                        spotLabel = stats?.let { settings.tempUnit.format(it.spotC) },
                        onMoveSpot = { x, y -> spotX = x; spotY = y },
                        modifier = Modifier.weight(1f).fillMaxHeight()
                    )
                    ReanalysisInspector(
                        stats = stats,
                        unit = settings.tempUnit,
                        paletteId = paletteId,
                        autoSpan = autoSpan,
                        emissivity = emissivity,
                        notes = notes,
                        onPaletteChange = { paletteId = it },
                        onAutoSpanChange = { autoSpan = it },
                        onEmissivityChange = { emissivity = it },
                        onNotesChange = { notes = it },
                        modifier = Modifier.width(348.dp).fillMaxHeight()
                    )
                }
            } else {
                Column(
                    modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    ReanalysisImagePane(
                        bitmap = renderedBitmap,
                        spotX = spotX,
                        spotY = spotY,
                        spotLabel = stats?.let { settings.tempUnit.format(it.spotC) },
                        onMoveSpot = { x, y -> spotX = x; spotY = y },
                        modifier = Modifier.fillMaxWidth().aspectRatio(4f / 3f)
                    )
                    ReanalysisInspector(
                        stats = stats,
                        unit = settings.tempUnit,
                        paletteId = paletteId,
                        autoSpan = autoSpan,
                        emissivity = emissivity,
                        notes = notes,
                        onPaletteChange = { paletteId = it },
                        onAutoSpanChange = { autoSpan = it },
                        onEmissivityChange = { emissivity = it },
                        onNotesChange = { notes = it },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}

@Composable
private fun ReanalysisImagePane(
    bitmap: Bitmap?,
    spotX: Float,
    spotY: Float,
    spotLabel: String?,
    onMoveSpot: (Float, Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val accent = MaterialTheme.colorScheme.primary
    val textMeasurer = rememberTextMeasurer()

    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .aspectRatio(4f / 3f, matchHeightConstraintsFirst = true)
                .clip(RoundedCornerShape(16.dp))
                .background(LocalThermalBezelColor.current)
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        if (size.width > 0 && size.height > 0) {
                            onMoveSpot(
                                (offset.x / size.width.toFloat()).coerceIn(0.03f, 0.97f),
                                (offset.y / size.height.toFloat()).coerceIn(0.03f, 0.97f)
                            )
                        }
                    }
                }
        ) {
            bitmap?.let {
                Image(
                    bitmap = it.asImageBitmap(),
                    contentDescription = "Radiometric thermal capture",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.FillBounds
                )
            }
            Canvas(modifier = Modifier.fillMaxSize()) {
                val pt = Offset(spotX * size.width, spotY * size.height)
                drawCircle(Color(0xFF07080A).copy(alpha = 0.7f), radius = 10.dp.toPx(), center = pt, style = Stroke(3.5.dp.toPx()))
                drawCircle(accent, radius = 10.dp.toPx(), center = pt, style = Stroke(2.dp.toPx()))
                drawCircle(accent, radius = 3.dp.toPx(), center = pt)
                if (!spotLabel.isNullOrBlank()) {
                    val placed = mutableListOf<Rect>()
                    drawNonOverlappingTagPill(
                        textMeasurer = textMeasurer,
                        text = spotLabel,
                        preferredAnchor = Offset(pt.x + 14.dp.toPx(), pt.y - 16.dp.toPx()),
                        dotColor = accent,
                        canvasSize = size,
                        placedRects = placed
                    )
                }
            }
        }
    }
}

@Composable
private fun ReanalysisInspector(
    stats: ReanalysisStats?,
    unit: net.nateshome.thermal.data.TempUnit,
    paletteId: Int,
    autoSpan: Boolean,
    emissivity: Float,
    notes: String,
    onPaletteChange: (Int) -> Unit,
    onAutoSpanChange: (Boolean) -> Unit,
    onEmissivityChange: (Float) -> Unit,
    onNotesChange: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier
                .padding(14.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("RADIOMETRIC PROBE READOUT", style = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold))

            if (stats != null) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Tap Spot Temp", style = MaterialTheme.typography.bodyMedium)
                    Text(unit.format(stats.spotC), style = ThermalNumericStyle.copy(color = MaterialTheme.colorScheme.primary))
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Scene Min / Avg / Max", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("${unit.format(stats.minC)} / ${unit.format(stats.avgC)} / ${unit.format(stats.maxC)}", style = ThermalNumericStyle)
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Emissivity (ε)", style = MaterialTheme.typography.bodySmall)
                Text("%.2f".format(emissivity), style = ThermalNumericStyle.copy(color = MaterialTheme.colorScheme.primary))
            }
            Slider(value = emissivity, onValueChange = onEmissivityChange, valueRange = 0.10f..1.00f)

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Auto Span", style = MaterialTheme.typography.bodyMedium)
                Switch(checked = autoSpan, onCheckedChange = onAutoSpanChange)
            }

            Text("RE-MAP COLORMAP", style = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ThermalPaletteCatalog.palettes.chunked(3).forEach { row ->
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { pal ->
                            val sel = pal.id == paletteId
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(52.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { onPaletteChange(pal.id) },
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceContainer,
                                border = BorderStroke(if (sel) 2.dp else 1.dp, if (sel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant)
                            ) {
                                Column(modifier = Modifier.padding(5.dp), verticalArrangement = Arrangement.SpaceBetween) {
                                    Box(modifier = Modifier.fillMaxWidth().height(18.dp).clip(RoundedCornerShape(5.dp)).background(Brush.horizontalGradient(pal.stops)))
                                    Text(
                                        text = pal.name,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (sel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(horizontal = 2.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            OutlinedTextField(
                value = notes,
                onValueChange = onNotesChange,
                label = { Text("Inspection Notes (included in PDF)") },
                modifier = Modifier.fillMaxWidth(),
                minLines = 2,
                maxLines = 4
            )
        }
    }
}
