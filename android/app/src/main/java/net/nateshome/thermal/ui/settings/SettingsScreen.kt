package net.nateshome.thermal.ui.settings

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.AdminPanelSettings
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Usb
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import net.nateshome.thermal.AppBranding
import net.nateshome.thermal.ThermalViewModel
import net.nateshome.thermal.data.AiBackendPref
import net.nateshome.thermal.ui.theme.LocalBackdropColors
import net.nateshome.thermal.ui.theme.ThermalNumericStyle

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    viewModel: ThermalViewModel,
    onBackToLive: () -> Unit,
    modifier: Modifier = Modifier
) {
    val settings by viewModel.settings.collectAsState()
    val aiStatus by viewModel.aiStatus.collectAsState()
    val benchmarks by viewModel.benchmarks.collectAsState()
    val benchmarkRunning by viewModel.benchmarkRunning.collectAsState()
    val rootCaps by viewModel.rootCaps.collectAsState()
    val telemetry by viewModel.telemetry.collectAsState()
    val deviceSummary by viewModel.deviceSummary.collectAsState()
    val socTelemetry by viewModel.socTelemetry.collectAsState()
    val context = LocalContext.current

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(LocalBackdropColors.current))
            .windowInsetsPadding(WindowInsets.displayCutout)
    ) {
        val wide = maxWidth >= 860.dp

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                FilledTonalIconButton(onClick = onBackToLive, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back to Live Viewfinder")
                }
                Column {
                    Text("Hardware, AI & System", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        text = "Qualcomm Hexagon NPU acceleration, USB-C R-T256 hardware control, and optional Root / LSPosed integrations",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (wide) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        NpuSectionCard(
                            settings = settings,
                            aiStatus = aiStatus,
                            benchmarks = benchmarks,
                            benchmarkRunning = benchmarkRunning,
                            onSelectPref = { pref -> viewModel.updateSettings { it.copy(aiBackendPref = pref) } },
                            onRunBenchmark = viewModel::runAiBenchmark
                        )
                        SensorDiagnosticsCard(
                            telemetry = telemetry,
                            deviceSummary = deviceSummary,
                            unit = settings.tempUnit,
                            onTriggerNuc = viewModel::triggerShutterNuc,
                            onReloadK = viewModel::reloadFactoryKTable
                        )
                    }
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        RootXposedCard(
                            settings = settings,
                            rootCaps = rootCaps,
                            socTelemetry = socTelemetry,
                            onUpdateSettings = viewModel::updateSettings,
                            onToggleRefreshLock = viewModel::applyRefreshRateLock,
                            onHardResetUsb = viewModel::hardResetUsbPort,
                            onRefreshCaps = viewModel::refreshRootCapabilities
                        )
                        AboutBrandingCard(
                            onOpenGitHub = {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(AppBranding.githubReleasesUrl)))
                            }
                        )
                    }
                }
            } else {
                NpuSectionCard(
                    settings = settings,
                    aiStatus = aiStatus,
                    benchmarks = benchmarks,
                    benchmarkRunning = benchmarkRunning,
                    onSelectPref = { pref -> viewModel.updateSettings { it.copy(aiBackendPref = pref) } },
                    onRunBenchmark = viewModel::runAiBenchmark
                )
                RootXposedCard(
                    settings = settings,
                    rootCaps = rootCaps,
                    socTelemetry = socTelemetry,
                    onUpdateSettings = viewModel::updateSettings,
                    onToggleRefreshLock = viewModel::applyRefreshRateLock,
                    onHardResetUsb = viewModel::hardResetUsbPort,
                    onRefreshCaps = viewModel::refreshRootCapabilities
                )
                SensorDiagnosticsCard(
                    telemetry = telemetry,
                    deviceSummary = deviceSummary,
                    unit = settings.tempUnit,
                    onTriggerNuc = viewModel::triggerShutterNuc,
                    onReloadK = viewModel::reloadFactoryKTable
                )
                AboutBrandingCard(
                    onOpenGitHub = {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(AppBranding.githubReleasesUrl)))
                    }
                )
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NpuSectionCard(
    settings: net.nateshome.thermal.data.AppSettings,
    aiStatus: net.nateshome.thermal.ai.AiUpscalerStatus,
    benchmarks: List<net.nateshome.thermal.ai.BackendBenchmarkResult>,
    benchmarkRunning: Boolean,
    onSelectPref: (AiBackendPref) -> Unit,
    onRunBenchmark: () -> Unit
) {
    SettingsCard(title = "Hexagon NPU & AI Upscaling", icon = Icons.Outlined.AutoAwesome) {
        KeyValueRow("Active Backend", aiStatus.activeBackend.displayName)
        KeyValueRow("Live Inference Latency", if (aiStatus.latencyMs > 0f) "${"%.2f".format(aiStatus.latencyMs)} ms" else "--")
        KeyValueRow("SoC Hardware", aiStatus.socInfo)
        KeyValueRow("Model & Precision", "QDQ INT8 / UINT8 (256×192 → 512×384)")

        Text("Backend Priority", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            AiBackendPref.entries.forEach { pref ->
                FilterChip(
                    selected = settings.aiBackendPref == pref,
                    onClick = { onSelectPref(pref) },
                    label = { Text(pref.label) }
                )
            }
        }

        Button(onClick = onRunBenchmark, enabled = !benchmarkRunning, modifier = Modifier.fillMaxWidth()) {
            if (benchmarkRunning) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                Spacer(Modifier.width(8.dp))
                Text("Benchmarking NPU / GPU / CPU...")
            } else {
                Icon(Icons.Outlined.Speed, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Run Hardware AI Benchmark")
            }
        }

        if (benchmarks.isNotEmpty()) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            benchmarks.forEach { res ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = res.backend.badgeLabel,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = if (res.sanityPassed) "${"%.2f".format(res.avgMs)} ms avg (p95 ${"%.2f".format(res.p95Ms)} ms)" else res.note,
                        style = ThermalNumericStyle.copy(
                            color = if (res.sanityPassed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        ),
                        textAlign = TextAlign.End,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun SensorDiagnosticsCard(
    telemetry: net.nateshome.thermal.LiveTelemetryState,
    deviceSummary: net.nateshome.thermal.DeviceSummary,
    unit: net.nateshome.thermal.data.TempUnit,
    onTriggerNuc: () -> Unit,
    onReloadK: () -> Unit
) {
    SettingsCard(title = "R-T256 Sensor & Vulkan GPU", icon = Icons.Outlined.Memory) {
        KeyValueRow("Model / Serial", listOf(deviceSummary.model, deviceSummary.serial).filter { it.isNotBlank() }.joinToString(" · ").ifEmpty { "Demo / Waiting for USB" })
        KeyValueRow("Firmware", deviceSummary.firmware.ifBlank { "1.10 (Bulk UVC-free)" })
        KeyValueRow("Vulkan Renderer", if (telemetry.vulkanActive) "${deviceSummary.gpu} (1.3 Compute)" else "${deviceSummary.gpu} (CPU fallback)")
        KeyValueRow("FPA / Shutter Temp", "${unit.format(telemetry.fpaTempC)} / ${unit.format(telemetry.shutTempC)}")
        KeyValueRow("FPA Drift & Drops", "${"%.2f".format(telemetry.fpaDriftC)}°C · ${telemetry.packetsDropped} drops")

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = onTriggerNuc, modifier = Modifier.weight(1f)) {
                Text("Shutter NUC")
            }
            OutlinedButton(onClick = onReloadK, modifier = Modifier.weight(1f)) {
                Text("Reload K-Table")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RootXposedCard(
    settings: net.nateshome.thermal.data.AppSettings,
    rootCaps: net.nateshome.thermal.root.RootCapabilities,
    socTelemetry: net.nateshome.thermal.root.SocTelemetry,
    onUpdateSettings: ((net.nateshome.thermal.data.AppSettings) -> net.nateshome.thermal.data.AppSettings) -> Unit,
    onToggleRefreshLock: (Boolean) -> Unit,
    onHardResetUsb: () -> Unit,
    onRefreshCaps: () -> Unit
) {
    SettingsCard(title = "Root & LSPosed Power Controls", icon = Icons.Outlined.AdminPanelSettings) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            StatusChip("Root: ${if (rootCaps.rootGranted) "Granted" else "Standard"}", rootCaps.rootGranted)
            StatusChip("LSPosed 102: ${if (rootCaps.xposedActive) "Active" else "Off"}", rootCaps.xposedActive)
            StatusChip("SELinux: ${rootCaps.selinuxMode}", true)
            if (rootCaps.helperBinaryPresent) StatusChip("SCM_RIGHTS Helper Ready", true)
        }

        if (!socTelemetry.socMaxTempC.isNaN()) {
            KeyValueRow(
                "SoC / Battery Telemetry",
                "${"%.1f".format(socTelemetry.socMaxTempC)}°C SoC · ${"%.1f".format(socTelemetry.batteryTempC)}°C Bat · ${socTelemetry.activeRefreshHz} Hz"
            )
        }

        SettingSwitchRow(
            title = "Zero-Tap USB Auto-Attach",
            subtitle = "Root SCM_RIGHTS fd pass + LSPosed SystemUI bypass",
            checked = settings.rootZeroTapUsb,
            onCheckedChange = { c -> onUpdateSettings { it.copy(rootZeroTapUsb = c) } }
        )
        SettingSwitchRow(
            title = "HyperOS 120 / 144 Hz Lock",
            subtitle = "Exempt app from powerkeeper 60 Hz capping",
            checked = settings.rootHighRefreshLock,
            onCheckedChange = onToggleRefreshLock
        )
        SettingSwitchRow(
            title = "Real-Time USB Reader (SCHED_FIFO)",
            subtitle = "Prevents 25 Hz micro-stutter under heavy UI load",
            checked = settings.rootRtThreadPriority,
            onCheckedChange = { c -> onUpdateSettings { it.copy(rootRtThreadPriority = c) } }
        )
        SettingSwitchRow(
            title = "Live SoC & Refresh HUD Pill",
            subtitle = "Show SoC thermal and display Hz pill in live viewfinder",
            checked = settings.rootSocTelemetryHud,
            onCheckedChange = { c -> onUpdateSettings { it.copy(rootSocTelemetryHud = c) } }
        )
        SettingSwitchRow(
            title = "Root Soft-Torch Dimming (PM8550)",
            subtitle = "Fine 0..400 hardware torch control for close-up MSX",
            checked = settings.rootSoftTorchEnabled,
            onCheckedChange = { c -> onUpdateSettings { it.copy(rootSoftTorchEnabled = c) } }
        )

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(
                onClick = onHardResetUsb,
                enabled = rootCaps.rootGranted,
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Outlined.Usb, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Hard-Reset USB Port")
            }
            OutlinedButton(onClick = onRefreshCaps) {
                Icon(Icons.Outlined.Refresh, contentDescription = "Re-probe root/LSPosed", modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun AboutBrandingCard(onOpenGitHub: () -> Unit) {
    SettingsCard(title = "About ${AppBranding.displayName}", icon = Icons.Outlined.Info) {
        KeyValueRow("Application", "${AppBranding.displayName} v${AppBranding.versionName} (${AppBranding.versionCode})")
        KeyValueRow("Package ID", AppBranding.applicationId)
        KeyValueRow("Repository", AppBranding.repo)
        OutlinedButton(onClick = onOpenGitHub, modifier = Modifier.fillMaxWidth()) {
            Text("Open GitHub Repository & Releases")
        }
    }
}

@Composable
private fun SettingsCard(
    title: String,
    icon: ImageVector,
    content: @Composable () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text(title, style = MaterialTheme.typography.titleMedium)
            }
            content()
        }
    }
}

@Composable
private fun KeyValueRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(12.dp))
        Text(value, style = ThermalNumericStyle, color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun StatusChip(label: String, active: Boolean) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, if (active) MaterialTheme.colorScheme.primary.copy(alpha = 0.5f) else MaterialTheme.colorScheme.outlineVariant)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                color = if (active) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.SemiBold
            ),
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}
