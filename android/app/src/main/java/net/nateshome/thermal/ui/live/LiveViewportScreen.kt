package net.nateshome.thermal.ui.live

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.FlashlightOn
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Straighten
import androidx.compose.material.icons.outlined.Thermostat
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.nateshome.thermal.LiveTelemetryState
import net.nateshome.thermal.RoiToolType
import net.nateshome.thermal.ThermalRoi
import net.nateshome.thermal.ThermalViewModel
import net.nateshome.thermal.ai.ActiveAiBackend
import net.nateshome.thermal.captures.CaptureItem
import net.nateshome.thermal.data.AppSettings
import net.nateshome.thermal.data.SrMode
import net.nateshome.thermal.nativebridge.NativeThermalBridge
import net.nateshome.thermal.ui.theme.LocalThermalBezelColor
import net.nateshome.thermal.ui.theme.ThermalNumericStyle
import net.nateshome.thermal.usb.UsbConnectionMode

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun LiveViewportScreen(
    viewModel: ThermalViewModel,
    hasCameraPermission: Boolean,
    onRequestCameraPermission: () -> Unit,
    onOpenGallery: () -> Unit,
    onOpenThemes: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val settings by viewModel.settings.collectAsState()
    val telemetry by viewModel.telemetry.collectAsState()
    val usbStatus by viewModel.usbStatus.collectAsState()
    val aiStatus by viewModel.aiStatus.collectAsState()
    val frozen by viewModel.frozen.collectAsState()
    val rois by viewModel.rois.collectAsState()
    val activeTool by viewModel.activeTool.collectAsState()
    val socTelemetry by viewModel.socTelemetry.collectAsState()
    val captures by viewModel.captures.collectAsState()

    var inspectorTab by rememberSaveable { mutableIntStateOf(0) } // 0=Look, 1=Measure, 2=Radiometry
    var inspectorOpen by rememberSaveable { mutableStateOf(false) }
    var inspectorPinned by rememberSaveable { mutableStateOf(false) }

    val latestCapture = captures.firstOrNull()
    val latestThumb by produceState<Bitmap?>(initialValue = null, latestCapture?.file, latestCapture?.timestampMs) {
        value = withContext(Dispatchers.IO) {
            latestCapture?.file?.let { f -> runCatching { BitmapFactory.decodeFile(f.absolutePath) }.getOrNull() }
        }
    }

    val isHardware = usbStatus.mode == UsbConnectionMode.HARDWARE_STANDARD_USB ||
        usbStatus.mode == UsbConnectionMode.HARDWARE_ROOT_DIRECT
    val srText = when {
        settings.srMode == SrMode.OFF -> "256"
        settings.srMode == SrMode.HYBRID_NPU_MFSR && aiStatus.activeBackend == ActiveAiBackend.NPU_QNN_HTP ->
            "HTP 2x · ${"%.1f".format(aiStatus.latencyMs)}ms"
        settings.srMode == SrMode.HYBRID_NPU_MFSR && aiStatus.activeBackend != ActiveAiBackend.NONE ->
            "${aiStatus.activeBackend.badgeLabel} · ${"%.1f".format(aiStatus.latencyMs)}ms"
        else -> if (telemetry.vulkanActive) "Vulkan MFSR" else "CPU MFSR"
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(LocalThermalBezelColor.current)
            .windowInsetsPadding(WindowInsets.displayCutout)
    ) {
        val isExpanded = maxWidth >= 720.dp

        if (isExpanded) {
            Box(modifier = Modifier.fillMaxSize()) {
                Row(modifier = Modifier.fillMaxSize()) {
                    // Main Fullscreen Thermal Viewfinder Stage (~85%+ on tablet)
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .padding(start = 14.dp, end = 8.dp, top = 16.dp, bottom = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        TopTelemetryStrip(
                            isHardware = isHardware,
                            telemetry = telemetry,
                            srText = srText,
                            settings = settings,
                            socMaxTempC = socTelemetry.socMaxTempC,
                            activeHz = socTelemetry.activeRefreshHz,
                            showSocPill = settings.rootSocTelemetryHud,
                            onTriggerNuc = viewModel::triggerShutterNuc,
                            modifier = Modifier.fillMaxWidth()
                        )

                        // Middle full-height row: Aspect-locked 4:3 thermal feed + matched Colorbar
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight(),
                                contentAlignment = Alignment.Center
                            ) {
                                Box(
                                    modifier = Modifier
                                        .aspectRatio(4f / 3f, matchHeightConstraintsFirst = true)
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(Color(0xFF0A0C10))
                                ) {
                                    ThermalSurfaceViewport(modifier = Modifier.fillMaxSize())
                                    ThermalCanvasOverlay(
                                        telemetry = telemetry,
                                        rois = rois,
                                        activeTool = activeTool,
                                        unit = settings.tempUnit,
                                        accentColor = MaterialTheme.colorScheme.primary,
                                        onTapCanvas = viewModel::addOrUpdateRoiAt,
                                        onDragRoi = viewModel::moveRoi,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                }
                            }

                            Spacer(Modifier.width(10.dp))

                            ColorbarRail(
                                settings = settings,
                                telemetry = telemetry,
                                onToggleAutoSpan = { viewModel.updateSettings { it.copy(autoSpan = !it.autoSpan) } },
                                onAdjustManualSpan = { mn, mx ->
                                    viewModel.updateSettings { it.copy(autoSpan = false, manualMinC = mn, manualMaxC = mx) }
                                },
                                modifier = Modifier.fillMaxHeight()
                            )
                        }
                    }

                    // Ergonomic Right-Thumb Camera Control Strip
                    VerticalDivider(color = Color(0xFF1E2430), thickness = 1.dp)
                    RightThumbCameraStrip(
                        latestThumb = latestThumb,
                        frozen = frozen,
                        gainMode = telemetry.gainMode,
                        torchOn = settings.msxTorchLevel > 0.01f,
                        msxOn = settings.msxMode != 0,
                        inspectorOpen = inspectorOpen,
                        activeInspectorTab = inspectorTab,
                        onOpenThemes = onOpenThemes,
                        onOpenSettings = onOpenSettings,
                        onOpenGallery = onOpenGallery,
                        onCapture = viewModel::capturePhoto,
                        onToggleFreeze = { viewModel.setFrozen(!frozen) },
                        onTriggerNuc = viewModel::triggerShutterNuc,
                        onToggleGain = viewModel::toggleGainRange,
                        onToggleTorch = {
                            viewModel.updateSettings {
                                it.copy(msxTorchLevel = if (it.msxTorchLevel > 0.01f) 0f else 0.35f)
                            }
                        },
                        onToggleMsx = {
                            if (!hasCameraPermission) onRequestCameraPermission()
                            viewModel.updateSettings { it.copy(msxMode = if (it.msxMode == 0) 1 else 0) }
                        },
                        onSelectInspectorTab = { tab ->
                            if (inspectorOpen && inspectorTab == tab && !inspectorPinned) {
                                inspectorOpen = false
                            } else {
                                inspectorTab = tab
                                inspectorOpen = true
                            }
                        }
                    )

                    // Optional Pinned Side-by-Side Bench Inspector
                    AnimatedVisibility(visible = inspectorOpen && inspectorPinned) {
                        Row(modifier = Modifier.fillMaxHeight()) {
                            VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 1.dp)
                            Surface(
                                modifier = Modifier
                                    .width(348.dp)
                                    .fillMaxHeight(),
                                color = MaterialTheme.colorScheme.surfaceContainer
                            ) {
                                InspectorColumn(
                                    selectedTab = inspectorTab,
                                    onSelectTab = { inspectorTab = it },
                                    pinned = true,
                                    onTogglePin = { inspectorPinned = false },
                                    onClose = { inspectorOpen = false },
                                    settings = settings,
                                    telemetry = telemetry,
                                    rois = rois,
                                    activeTool = activeTool,
                                    hasCameraPermission = hasCameraPermission,
                                    npuBackendLabel = aiStatus.activeBackend.displayName,
                                    npuLatencyMs = aiStatus.latencyMs,
                                    onUpdateSettings = viewModel::updateSettings,
                                    onSelectTool = viewModel::setActiveTool,
                                    onRemoveRoi = viewModel::removeRoi,
                                    onClearRois = viewModel::clearAllRois,
                                    onRequestCameraPermission = onRequestCameraPermission
                                )
                            }
                        }
                    }
                }

                // Default Floating Slide-Out Inspector Drawer (tapping outside dismisses cleanly)
                if (inspectorOpen && !inspectorPinned) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color(0x66050608))
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) { inspectorOpen = false }
                    )
                }

                AnimatedVisibility(
                    visible = inspectorOpen && !inspectorPinned,
                    enter = slideInHorizontally(initialOffsetX = { it }),
                    exit = slideOutHorizontally(targetOffsetX = { it }),
                    modifier = Modifier.align(Alignment.CenterEnd)
                ) {
                    Surface(
                        modifier = Modifier
                            .padding(vertical = 12.dp, horizontal = 12.dp)
                            .width(356.dp)
                            .fillMaxHeight(),
                        shape = RoundedCornerShape(22.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        shadowElevation = 12.dp
                    ) {
                        InspectorColumn(
                            selectedTab = inspectorTab,
                            onSelectTab = { inspectorTab = it },
                            pinned = false,
                            onTogglePin = { inspectorPinned = true },
                            onClose = { inspectorOpen = false },
                            settings = settings,
                            telemetry = telemetry,
                            rois = rois,
                            activeTool = activeTool,
                            hasCameraPermission = hasCameraPermission,
                            npuBackendLabel = aiStatus.activeBackend.displayName,
                            npuLatencyMs = aiStatus.latencyMs,
                            onUpdateSettings = viewModel::updateSettings,
                            onSelectTool = viewModel::setActiveTool,
                            onRemoveRoi = viewModel::removeRoi,
                            onClearRois = viewModel::clearAllRois,
                            onRequestCameraPermission = onRequestCameraPermission
                        )
                    }
                }
            }
        } else {
            // Compact Portrait Phone Camera Layout
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 10.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TopTelemetryStrip(
                        isHardware = isHardware,
                        telemetry = telemetry,
                        srText = srText,
                        settings = settings,
                        socMaxTempC = Float.NaN,
                        activeHz = socTelemetry.activeRefreshHz,
                        showSocPill = false,
                        onTriggerNuc = viewModel::triggerShutterNuc,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(6.dp))
                    StripCircleButton(
                        icon = Icons.Outlined.Palette,
                        contentDescription = "Themes",
                        onClick = onOpenThemes,
                        active = false
                    )
                    Spacer(Modifier.width(4.dp))
                    StripCircleButton(
                        icon = Icons.Outlined.Settings,
                        contentDescription = "Settings",
                        onClick = onOpenSettings,
                        active = false
                    )
                }

                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .aspectRatio(4f / 3f, matchHeightConstraintsFirst = true)
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color(0xFF0A0C10))
                        ) {
                            ThermalSurfaceViewport(modifier = Modifier.fillMaxSize())
                            ThermalCanvasOverlay(
                                telemetry = telemetry,
                                rois = rois,
                                activeTool = activeTool,
                                unit = settings.tempUnit,
                                accentColor = MaterialTheme.colorScheme.primary,
                                onTapCanvas = viewModel::addOrUpdateRoiAt,
                                onDragRoi = viewModel::moveRoi,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    ColorbarRail(
                        settings = settings,
                        telemetry = telemetry,
                        onToggleAutoSpan = { viewModel.updateSettings { it.copy(autoSpan = !it.autoSpan) } },
                        onAdjustManualSpan = { mn, mx ->
                            viewModel.updateSettings { it.copy(autoSpan = false, manualMinC = mn, manualMaxC = mx) }
                        },
                        modifier = Modifier.fillMaxHeight()
                    )
                }

                // Bottom Camera Dock on Portrait Phone
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    color = Color(0xFF10141C),
                    border = BorderStroke(1.dp, Color(0xFF28303E))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        GalleryThumbButton(latestThumb = latestThumb, onClick = onOpenGallery)
                        StripCircleButton(
                            icon = if (frozen) Icons.Outlined.PlayArrow else Icons.Outlined.Pause,
                            contentDescription = if (frozen) "Resume" else "Freeze",
                            onClick = { viewModel.setFrozen(!frozen) },
                            active = frozen
                        )
                        FilledIconButton(
                            onClick = viewModel::capturePhoto,
                            modifier = Modifier.size(56.dp),
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary
                            )
                        ) {
                            Icon(Icons.Outlined.CameraAlt, contentDescription = "Capture Radiometric JPEG", modifier = Modifier.size(26.dp))
                        }
                        StripCircleButton(
                            icon = Icons.Outlined.AutoFixHigh,
                            contentDescription = "Shutter NUC",
                            onClick = viewModel::triggerShutterNuc,
                            active = false
                        )
                        StripCircleButton(
                            icon = Icons.Outlined.Tune,
                            contentDescription = "Inspector controls",
                            onClick = { inspectorOpen = true },
                            active = inspectorOpen
                        )
                    }
                }
            }

            if (inspectorOpen) {
                ModalBottomSheet(onDismissRequest = { inspectorOpen = false }) {
                    Box(modifier = Modifier.height(540.dp)) {
                        InspectorColumn(
                            selectedTab = inspectorTab,
                            onSelectTab = { inspectorTab = it },
                            pinned = false,
                            onTogglePin = null,
                            onClose = { inspectorOpen = false },
                            settings = settings,
                            telemetry = telemetry,
                            rois = rois,
                            activeTool = activeTool,
                            hasCameraPermission = hasCameraPermission,
                            npuBackendLabel = aiStatus.activeBackend.displayName,
                            npuLatencyMs = aiStatus.latencyMs,
                            onUpdateSettings = viewModel::updateSettings,
                            onSelectTool = viewModel::setActiveTool,
                            onRemoveRoi = viewModel::removeRoi,
                            onClearRois = viewModel::clearAllRois,
                            onRequestCameraPermission = onRequestCameraPermission
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TopTelemetryStrip(
    isHardware: Boolean,
    telemetry: LiveTelemetryState,
    srText: String,
    settings: AppSettings,
    socMaxTempC: Float,
    activeHz: Int,
    showSocPill: Boolean,
    onTriggerNuc: () -> Unit,
    modifier: Modifier = Modifier
) {
    val dotColor = if (isHardware) Color(0xFF4BE09A) else Color(0xFFFFB24A)
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TelemetryPill {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(dotColor)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = if (isHardware) "R-T256" else "DEMO",
                    style = ThermalNumericStyle.copy(color = Color(0xFFF6F8FC), fontWeight = FontWeight.Bold),
                    maxLines = 1
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "${"%.1f".format(telemetry.measuredFps.coerceAtLeast(0f))} Hz · $srText",
                    style = ThermalNumericStyle.copy(color = MaterialTheme.colorScheme.primary),
                    maxLines = 1
                )
            }

            if (showSocPill && !socMaxTempC.isNaN()) {
                TelemetryPill {
                    Text(
                        text = "SoC ${"%.0f".format(socMaxTempC)}°C · ${activeHz}Hz",
                        style = ThermalNumericStyle.copy(color = Color(0xFFD5DCE8)),
                        maxLines = 1
                    )
                }
            }
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (settings.smartShutterGuard && telemetry.smartShutterRecommended) {
                Surface(
                    modifier = Modifier
                        .height(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(onClick = onTriggerNuc),
                    shape = RoundedCornerShape(10.dp),
                    color = Color(0xD9452408),
                    border = BorderStroke(1.dp, Color(0xFFFF9852))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Drift ${"%.1f".format(telemetry.fpaDriftC)}° · NUC",
                            style = ThermalNumericStyle.copy(color = Color(0xFFFFD8B0)),
                            maxLines = 1
                        )
                    }
                }
            }

            TelemetryPill {
                val u = settings.tempUnit
                Text(
                    text = "Min ${u.format(telemetry.minC)} · Ctr ${u.format(telemetry.centerC)} · Max ${u.format(telemetry.maxC)}",
                    style = ThermalNumericStyle.copy(color = Color(0xFFF6F8FC)),
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun RightThumbCameraStrip(
    latestThumb: Bitmap?,
    frozen: Boolean,
    gainMode: Int,
    torchOn: Boolean,
    msxOn: Boolean,
    inspectorOpen: Boolean,
    activeInspectorTab: Int,
    onOpenThemes: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenGallery: () -> Unit,
    onCapture: () -> Unit,
    onToggleFreeze: () -> Unit,
    onTriggerNuc: () -> Unit,
    onToggleGain: () -> Unit,
    onToggleTorch: () -> Unit,
    onToggleMsx: () -> Unit,
    onSelectInspectorTab: (Int) -> Unit
) {
    Column(
        modifier = Modifier
            .width(120.dp)
            .fillMaxHeight()
            .background(Color(0xFF0C0F16))
            .padding(horizontal = 8.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        // Quiet corner settings & themes icons
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            StripCircleButton(
                icon = Icons.Outlined.Palette,
                contentDescription = "Appearance & Themes",
                onClick = onOpenThemes,
                active = false
            )
            StripCircleButton(
                icon = Icons.Outlined.Settings,
                contentDescription = "Hardware & System Settings",
                onClick = onOpenSettings,
                active = false
            )
        }

        // Ergonomic thumb capture & camera quick controls
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Primary Capture Shutter
            FilledIconButton(
                onClick = onCapture,
                modifier = Modifier.size(62.dp),
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                )
            ) {
                Icon(Icons.Outlined.CameraAlt, contentDescription = "Capture Radiometric JPEG", modifier = Modifier.size(28.dp))
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                GalleryThumbButton(latestThumb = latestThumb, onClick = onOpenGallery)
                StripCircleButton(
                    icon = if (frozen) Icons.Outlined.PlayArrow else Icons.Outlined.Pause,
                    contentDescription = if (frozen) "Resume live feed" else "Freeze frame",
                    onClick = onToggleFreeze,
                    active = frozen
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                StripCircleButton(
                    icon = Icons.Outlined.AutoFixHigh,
                    contentDescription = "Shutter NUC calibration",
                    onClick = onTriggerNuc,
                    active = false
                )
                Surface(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onToggleGain),
                    shape = CircleShape,
                    color = if (gainMode == 400) MaterialTheme.colorScheme.primaryContainer else Color(0xFF1B212C),
                    border = BorderStroke(1.dp, if (gainMode == 400) MaterialTheme.colorScheme.primary else Color(0xFF2E3746))
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = if (gainMode == 400) "400°" else "120°",
                            style = ThermalNumericStyle.copy(
                                color = if (gainMode == 400) MaterialTheme.colorScheme.onPrimaryContainer else Color(0xFFF4F6FA)
                            ),
                            maxLines = 1
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                StripCircleButton(
                    icon = Icons.Outlined.FlashlightOn,
                    contentDescription = "Toggle rear torch",
                    onClick = onToggleTorch,
                    active = torchOn
                )
                StripCircleButton(
                    icon = Icons.Outlined.Layers,
                    contentDescription = "Toggle MSX visible fusion",
                    onClick = onToggleMsx,
                    active = msxOn
                )
            }
        }

        // Slide-out Inspector Drawer triggers
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            DrawerTriggerPill(
                label = "Look",
                icon = Icons.Outlined.Tune,
                selected = inspectorOpen && activeInspectorTab == 0,
                onClick = { onSelectInspectorTab(0) }
            )
            DrawerTriggerPill(
                label = "Measure",
                icon = Icons.Outlined.Straighten,
                selected = inspectorOpen && activeInspectorTab == 1,
                onClick = { onSelectInspectorTab(1) }
            )
            DrawerTriggerPill(
                label = "Radiom.",
                icon = Icons.Outlined.Thermostat,
                selected = inspectorOpen && activeInspectorTab == 2,
                onClick = { onSelectInspectorTab(2) }
            )
        }
    }
}

@Composable
private fun StripCircleButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    active: Boolean
) {
    FilledTonalIconButton(
        onClick = onClick,
        modifier = Modifier.size(48.dp),
        colors = IconButtonDefaults.filledTonalIconButtonColors(
            containerColor = if (active) MaterialTheme.colorScheme.primaryContainer else Color(0xFF1B212C),
            contentColor = if (active) MaterialTheme.colorScheme.onPrimaryContainer else Color(0xFFE8ECF4)
        )
    ) {
        Icon(icon, contentDescription = contentDescription, modifier = Modifier.size(21.dp))
    }
}

@Composable
private fun GalleryThumbButton(
    latestThumb: Bitmap?,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .size(48.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        color = Color(0xFF1B212C),
        border = BorderStroke(1.dp, Color(0xFF394356))
    ) {
        if (latestThumb != null) {
            Image(
                bitmap = latestThumb.asImageBitmap(),
                contentDescription = "Open Gallery",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Outlined.PhotoLibrary,
                    contentDescription = "Open Gallery",
                    tint = Color(0xFFE8ECF4),
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

@Composable
private fun DrawerTriggerPill(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else Color(0xFF161B24),
        border = BorderStroke(1.dp, if (selected) MaterialTheme.colorScheme.primary else Color(0xFF28303E))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else Color(0xFFD5DCE8),
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(
                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else Color(0xFFF2F5FA),
                    fontWeight = FontWeight.SemiBold
                ),
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InspectorColumn(
    selectedTab: Int,
    onSelectTab: (Int) -> Unit,
    pinned: Boolean,
    onTogglePin: (() -> Unit)?,
    onClose: () -> Unit,
    settings: AppSettings,
    telemetry: LiveTelemetryState,
    rois: List<ThermalRoi>,
    activeTool: RoiToolType,
    hasCameraPermission: Boolean,
    npuBackendLabel: String,
    npuLatencyMs: Float,
    onUpdateSettings: ((AppSettings) -> AppSettings) -> Unit,
    onSelectTool: (RoiToolType) -> Unit,
    onRemoveRoi: (Int) -> Unit,
    onClearRois: () -> Unit,
    onRequestCameraPermission: () -> Unit
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            val tabs = listOf("Look", "Measure", "Radiom.")
            SingleChoiceSegmentedButtonRow(modifier = Modifier.weight(1f)) {
                tabs.forEachIndexed { idx, title ->
                    SegmentedButton(
                        selected = selectedTab == idx,
                        onClick = { onSelectTab(idx) },
                        shape = SegmentedButtonDefaults.itemShape(index = idx, count = tabs.size),
                        icon = {},
                        contentPadding = PaddingValues(horizontal = 4.dp),
                        label = {
                            Text(
                                text = title,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Clip
                            )
                        }
                    )
                }
            }
            if (onTogglePin != null) {
                IconButton(onClick = onTogglePin, modifier = Modifier.size(44.dp)) {
                    Icon(
                        imageVector = Icons.Outlined.PushPin,
                        contentDescription = if (pinned) "Unpin inspector drawer" else "Pin inspector side-by-side",
                        tint = if (pinned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            IconButton(onClick = onClose, modifier = Modifier.size(44.dp)) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = "Close inspector",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        when (selectedTab) {
            0 -> LookInspectorPanel(
                settings = settings,
                hasCameraPermission = hasCameraPermission,
                npuBackendLabel = npuBackendLabel,
                npuLatencyMs = npuLatencyMs,
                onUpdateSettings = onUpdateSettings,
                onRequestCameraPermission = onRequestCameraPermission,
                modifier = Modifier.weight(1f)
            )
            1 -> MeasureInspectorPanel(
                settings = settings,
                telemetry = telemetry,
                rois = rois,
                activeTool = activeTool,
                onSelectTool = onSelectTool,
                onRemoveRoi = onRemoveRoi,
                onClearRois = onClearRois,
                onUpdateSettings = onUpdateSettings,
                modifier = Modifier.weight(1f)
            )
            else -> RadiometryInspectorPanel(
                settings = settings,
                onUpdateSettings = onUpdateSettings,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun TelemetryPill(content: @Composable () -> Unit) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = Color(0xCC10141C),
        border = BorderStroke(1.dp, Color(0xFF2B3240))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            content()
        }
    }
}

@Composable
private fun ThermalSurfaceViewport(modifier: Modifier = Modifier) {
    val holderRef = remember { mutableStateOf<SurfaceHolder?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            if (NativeThermalBridge.isLoaded) {
                NativeThermalBridge.nativeSetSurface(null)
            }
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            SurfaceView(ctx).apply {
                holder.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(holder: SurfaceHolder) {
                        holderRef.value = holder
                        if (NativeThermalBridge.isLoaded) {
                            NativeThermalBridge.nativeSetSurface(holder.surface)
                        }
                    }

                    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                        if (NativeThermalBridge.isLoaded) {
                            NativeThermalBridge.nativeOnSurfaceResized(width, height)
                        }
                    }

                    override fun surfaceDestroyed(holder: SurfaceHolder) {
                        if (holderRef.value === holder) {
                            if (NativeThermalBridge.isLoaded) {
                                NativeThermalBridge.nativeSetSurface(null)
                            }
                            holderRef.value = null
                        }
                    }
                })
            }
        }
    )
}
