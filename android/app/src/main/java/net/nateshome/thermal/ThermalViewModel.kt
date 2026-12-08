package net.nateshome.thermal

import android.app.Application
import android.content.Intent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import net.nateshome.thermal.ai.AiUpscalerStatus
import net.nateshome.thermal.ai.BackendBenchmarkResult
import net.nateshome.thermal.ai.NpuUpscaler
import net.nateshome.thermal.camera.MsxCameraController
import net.nateshome.thermal.captures.CaptureItem
import net.nateshome.thermal.captures.RadiometricGallery
import net.nateshome.thermal.captures.ReanalysisResult
import net.nateshome.thermal.data.AppPreferences
import net.nateshome.thermal.data.AppSettings
import net.nateshome.thermal.data.SrMode
import net.nateshome.thermal.nativebridge.NativeThermalBridge
import net.nateshome.thermal.root.RootCapabilities
import net.nateshome.thermal.root.RootController
import net.nateshome.thermal.root.SocTelemetry
import net.nateshome.thermal.usb.UsbConnectionStatus
import net.nateshome.thermal.usb.UsbThermalCoordinator
import java.io.File

enum class RoiToolType(val nativeType: Int, val label: String) {
    NONE(-1, "Pan"),
    SPOT(0, "Spot"),
    LINE(1, "Line"),
    RECT(2, "Box"),
    CIRCLE(3, "Circle")
}

data class ThermalRoi(
    val id: Int,
    val type: RoiToolType,
    val x1: Float,
    val y1: Float,
    val x2: Float = x1,
    val y2: Float = y1,
    val emissivityOverride: Float = -1f,
    val minC: Float = 0f,
    val maxC: Float = 0f,
    val avgC: Float = 0f,
    val stdDevC: Float = 0f
)

data class DeviceSummary(
    val model: String = "",
    val serial: String = "",
    val firmware: String = "",
    val gpu: String = "Adreno / Vulkan"
)

data class LiveTelemetryState(
    val hasValidFrame: Boolean = false,
    val isDemo: Boolean = true,
    val measuredFps: Float = 0f,
    val minC: Float = 18f,
    val maxC: Float = 36f,
    val avgC: Float = 24f,
    val centerC: Float = 24f,
    val minX: Float = 0.25f,
    val minY: Float = 0.5f,
    val maxX: Float = 0.72f,
    val maxY: Float = 0.48f,
    val fpaTempC: Float = 28f,
    val shutTempC: Float = 25f,
    val fpaDriftC: Float = 0f,
    val smartShutterRecommended: Boolean = false,
    val gainMode: Int = 120,
    val vulkanActive: Boolean = false,
    val renderMs: Float = 0f,
    val packetsDropped: Int = 0,
    val usbRunning: Boolean = false,
    val histogram: FloatArray = FloatArray(128),
    val lineProfile: FloatArray = FloatArray(48)
)

class ThermalViewModel(application: Application) : AndroidViewModel(application) {

    private val prefs = AppPreferences(application)
    val usbCoordinator = UsbThermalCoordinator(application, viewModelScope)
    val npuUpscaler = NpuUpscaler(application)
    val msxCamera = MsxCameraController(application, viewModelScope)
    val gallery = RadiometricGallery(application)

    val settings: StateFlow<AppSettings> = prefs.settingsFlow.stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        AppSettings()
    )

    val usbStatus: StateFlow<UsbConnectionStatus> = usbCoordinator.status
    val aiStatus: StateFlow<AiUpscalerStatus> = npuUpscaler.status

    private val _telemetry = MutableStateFlow(LiveTelemetryState())
    val telemetry: StateFlow<LiveTelemetryState> = _telemetry.asStateFlow()

    private val _frozen = MutableStateFlow(false)
    val frozen: StateFlow<Boolean> = _frozen.asStateFlow()

    private val _rois = MutableStateFlow<List<ThermalRoi>>(emptyList())
    val rois: StateFlow<List<ThermalRoi>> = _rois.asStateFlow()

    private val _activeTool = MutableStateFlow(RoiToolType.NONE)
    val activeTool: StateFlow<RoiToolType> = _activeTool.asStateFlow()

    private val _captures = MutableStateFlow<List<CaptureItem>>(emptyList())
    val captures: StateFlow<List<CaptureItem>> = _captures.asStateFlow()

    private val _rootCaps = MutableStateFlow(RootCapabilities())
    val rootCaps: StateFlow<RootCapabilities> = _rootCaps.asStateFlow()

    private val _socTelemetry = MutableStateFlow(SocTelemetry())
    val socTelemetry: StateFlow<SocTelemetry> = _socTelemetry.asStateFlow()

    private val _deviceSummary = MutableStateFlow(DeviceSummary())
    val deviceSummary: StateFlow<DeviceSummary> = _deviceSummary.asStateFlow()

    private val _benchmarks = MutableStateFlow<List<BackendBenchmarkResult>>(emptyList())
    val benchmarks: StateFlow<List<BackendBenchmarkResult>> = _benchmarks.asStateFlow()

    private val _benchmarkRunning = MutableStateFlow(false)
    val benchmarkRunning: StateFlow<Boolean> = _benchmarkRunning.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private var nextRoiId = 1
    private var activeLifecycleOwner: LifecycleOwner? = null
    private var currentDisplayHz = 120

    init {
        NativeThermalBridge.initSafe()

        viewModelScope.launch {
            settings.collect { s ->
                pushRenderAndEnvToNative(s)
                npuUpscaler.initialize(s.aiBackendPref)
                usbCoordinator.updateOptions(s.rootZeroTapUsb, s.rootRtThreadPriority)
                syncMsxCamera(s)
            }
        }

        val initial = settings.value
        usbCoordinator.startMonitoring(initial.rootZeroTapUsb, initial.rootRtThreadPriority)
        npuUpscaler.startLoop(viewModelScope) { settings.value.srMode == SrMode.HYBRID_NPU_MFSR }

        refreshCaptures()
        refreshRootCapabilities()
        startMetricsLoop()
        startSocLoop()
    }

    fun attachLifecycleOwner(owner: LifecycleOwner?, displayHz: Int) {
        activeLifecycleOwner = owner
        currentDisplayHz = displayHz
        syncMsxCamera(settings.value)
    }

    private fun syncMsxCamera(s: AppSettings) {
        msxCamera.updateState(
            lifecycleOwner = activeLifecycleOwner,
            msxActive = s.msxMode != 0,
            lowLightBoost = s.msxLowLightBoost,
            torchLevel = s.msxTorchLevel,
            preferRootSoftTorch = s.rootSoftTorchEnabled && _rootCaps.value.rootGranted
        )
    }

    private fun pushRenderAndEnvToNative(s: AppSettings) {
        if (!NativeThermalBridge.isLoaded) return
        NativeThermalBridge.nativeSetRenderSettings(
            paletteId = s.thermalPaletteIndex,
            autoSpan = s.autoSpan,
            manualMinC = s.manualMinC,
            manualMaxC = s.manualMaxC,
            mfsrEnabled = s.srMode != SrMode.OFF,
            ddeStrength = s.ddeStrength,
            srAiBlend = if (s.srMode == SrMode.HYBRID_NPU_MFSR) s.srAiBlend else 0f,
            isothermMode = s.isothermMode,
            isoLowC = s.isoLowC,
            isoHighC = s.isoHighC,
            msxMode = s.msxMode,
            msxStrength = s.msxStrength,
            parallaxX = s.msxParallaxX,
            parallaxY = s.msxParallaxY,
            msxZoom = s.msxZoom
        )
        NativeThermalBridge.nativeSetEnvironmentParams(
            emissivity = s.emissivity,
            reflC = s.reflectedTempC,
            airC = s.airTempC,
            humidity = s.humidity,
            distanceM = s.distanceM,
            corrC = s.tempOffsetC,
            useAtm = s.useAtmospheric,
            temporalAlpha = s.temporalAlpha,
            destripe = s.destripe
        )
    }

    private fun startMetricsLoop() {
        viewModelScope.launch {
            val scalars = FloatArray(20)
            val hist = FloatArray(128)
            val roiStats = FloatArray(16 * 8)
            val lineProfile = FloatArray(48)
            var tick = 0

            while (isActive) {
                if (NativeThermalBridge.isLoaded) {
                    NativeThermalBridge.nativePollMetrics(scalars, hist, roiStats, lineProfile)
                    val curRois = _rois.value
                    if (curRois.isNotEmpty()) {
                        val updated = curRois.map { roi ->
                            var matchMin = roi.minC
                            var matchMax = roi.maxC
                            var matchAvg = roi.avgC
                            var matchStd = roi.stdDevC
                            for (i in 0 until 16) {
                                val id = roiStats[i * 8 + 0].toInt()
                                if (id == roi.id && id != 0) {
                                    matchMin = roiStats[i * 8 + 1]
                                    matchMax = roiStats[i * 8 + 2]
                                    matchAvg = roiStats[i * 8 + 3]
                                    matchStd = roiStats[i * 8 + 4]
                                    break
                                }
                            }
                            roi.copy(minC = matchMin, maxC = matchMax, avgC = matchAvg, stdDevC = matchStd)
                        }
                        _rois.value = updated
                    }

                    _telemetry.value = LiveTelemetryState(
                        hasValidFrame = scalars[0] > 0.5f,
                        isDemo = scalars[1] > 0.5f,
                        measuredFps = scalars[2],
                        minC = scalars[3],
                        maxC = scalars[4],
                        avgC = scalars[5],
                        centerC = scalars[6],
                        minX = scalars[7],
                        minY = scalars[8],
                        maxX = scalars[9],
                        maxY = scalars[10],
                        fpaTempC = scalars[11],
                        shutTempC = scalars[12],
                        fpaDriftC = scalars[13],
                        smartShutterRecommended = scalars[14] > 0.5f,
                        gainMode = if (scalars[15].toInt() == 400) 400 else 120,
                        vulkanActive = scalars[16] > 0.5f,
                        renderMs = scalars[17],
                        packetsDropped = scalars[18].toInt(),
                        usbRunning = scalars[19] > 0.5f,
                        histogram = hist.copyOf(),
                        lineProfile = lineProfile.copyOf()
                    )

                    if (tick % 25 == 0) {
                        val parts = NativeThermalBridge.nativeGetDeviceSummary().split("|")
                        _deviceSummary.value = DeviceSummary(
                            model = parts.getOrElse(0) { "" }.ifBlank { "R-T256" },
                            serial = parts.getOrElse(1) { "" },
                            firmware = parts.getOrElse(2) { "" },
                            gpu = parts.getOrElse(3) { "Vulkan 1.3" }.ifBlank { "Vulkan Compute / CPU" }
                        )
                    }
                    tick++
                }
                delay(40)
            }
        }
    }

    private fun startSocLoop() {
        viewModelScope.launch {
            while (isActive) {
                if (settings.value.rootSocTelemetryHud) {
                    _socTelemetry.value = RootController.readSocTelemetry(currentDisplayHz)
                }
                delay(2000)
            }
        }
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        val next = transform(settings.value)
        viewModelScope.launch { prefs.save(next) }
    }

    fun setFrozen(freeze: Boolean) {
        _frozen.value = freeze
        if (NativeThermalBridge.isLoaded) {
            NativeThermalBridge.nativeSetFrozen(freeze)
        }
    }

    fun triggerShutterNuc() {
        if (NativeThermalBridge.isLoaded) {
            NativeThermalBridge.nativeSendCommand(NativeThermalBridge.CMD_SHUTTER_NUC)
        }
    }

    fun reloadFactoryKTable() {
        if (NativeThermalBridge.isLoaded) {
            NativeThermalBridge.nativeSendCommand(NativeThermalBridge.CMD_READ_K_TABLE)
        }
    }

    fun toggleGainRange() {
        val nextHighTempRange = _telemetry.value.gainMode != 400
        if (NativeThermalBridge.isLoaded) {
            NativeThermalBridge.nativeSendCommand(
                if (nextHighTempRange) NativeThermalBridge.CMD_RANGE_LOW_GAIN_400
                else NativeThermalBridge.CMD_RANGE_HIGH_GAIN_120
            )
        }
        _statusMessage.value = if (nextHighTempRange) "Switching to 400°C High-Range gain..." else "Switching to 120°C High-Sensitivity gain..."
    }

    fun setActiveTool(tool: RoiToolType) {
        _activeTool.value = if (_activeTool.value == tool) RoiToolType.NONE else tool
    }

    fun addOrUpdateRoiAt(normX: Float, normY: Float) {
        val x = normX.coerceIn(0.03f, 0.97f)
        val y = normY.coerceIn(0.03f, 0.97f)
        val tool = _activeTool.value
        val cur = _rois.value

        if (tool == RoiToolType.NONE) {
            // Drag/tap nearest existing spot if close
            val nearest = cur.minByOrNull { r ->
                val dx = r.x1 - x
                val dy = r.y1 - y
                dx * dx + dy * dy
            }
            if (nearest != null) {
                val dx = nearest.x1 - x
                val dy = nearest.y1 - y
                if (dx * dx + dy * dy < 0.008f) {
                    val shiftX = x - nearest.x1
                    val shiftY = y - nearest.y1
                    val updated = cur.map {
                        if (it.id == nearest.id) {
                            it.copy(
                                x1 = x,
                                y1 = y,
                                x2 = (it.x2 + shiftX).coerceIn(0.03f, 0.97f),
                                y2 = (it.y2 + shiftY).coerceIn(0.03f, 0.97f)
                            )
                        } else it
                    }
                    setRoisAndSync(updated)
                }
            }
            return
        }

        val id = nextRoiId++
        val newRoi = when (tool) {
            RoiToolType.SPOT -> ThermalRoi(id, RoiToolType.SPOT, x, y, x, y)
            RoiToolType.LINE -> ThermalRoi(id, RoiToolType.LINE, (x - 0.14f).coerceIn(0.03f, 0.85f), y, (x + 0.14f).coerceIn(0.15f, 0.97f), y)
            RoiToolType.RECT -> ThermalRoi(id, RoiToolType.RECT, (x - 0.10f).coerceIn(0.03f, 0.90f), (y - 0.10f).coerceIn(0.03f, 0.90f), (x + 0.10f).coerceIn(0.10f, 0.97f), (y + 0.10f).coerceIn(0.10f, 0.97f))
            RoiToolType.CIRCLE -> ThermalRoi(id, RoiToolType.CIRCLE, x, y, (x + 0.10f).coerceIn(0.05f, 0.97f), y)
            RoiToolType.NONE -> return
        }
        setRoisAndSync(cur + newRoi)
    }

    fun moveRoi(id: Int, normX: Float, normY: Float) {
        val x = normX.coerceIn(0.03f, 0.97f)
        val y = normY.coerceIn(0.03f, 0.97f)
        val updated = _rois.value.map { r ->
            if (r.id != id) r else {
                val dx = x - r.x1
                val dy = y - r.y1
                r.copy(
                    x1 = x,
                    y1 = y,
                    x2 = (r.x2 + dx).coerceIn(0.03f, 0.97f),
                    y2 = (r.y2 + dy).coerceIn(0.03f, 0.97f)
                )
            }
        }
        setRoisAndSync(updated)
    }

    fun removeRoi(id: Int) {
        setRoisAndSync(_rois.value.filterNot { it.id == id })
    }

    fun clearAllRois() {
        setRoisAndSync(emptyList())
    }

    private fun setRoisAndSync(list: List<ThermalRoi>) {
        _rois.value = list
        if (!NativeThermalBridge.isLoaded) return
        val ids = IntArray(list.size) { list[it].id }
        val types = IntArray(list.size) { list[it].type.nativeType }
        val coords = FloatArray(list.size * 4)
        val ems = FloatArray(list.size) { list[it].emissivityOverride }
        for (i in list.indices) {
            coords[i * 4 + 0] = list[i].x1
            coords[i * 4 + 1] = list[i].y1
            coords[i * 4 + 2] = list[i].x2
            coords[i * 4 + 3] = list[i].y2
        }
        NativeThermalBridge.nativeSetRois(ids, types, coords, ems)
    }

    fun capturePhoto() {
        viewModelScope.launch {
            gallery.captureCurrentFrame()
                .onSuccess { item ->
                    refreshCaptures()
                    val kind = if (item.hasRadiometricData) "Radiometric JPEG" else "Thermal JPEG"
                    _statusMessage.value = "Saved $kind: ${item.name}"
                }
                .onFailure { err ->
                    _statusMessage.value = err.message ?: "Capture failed"
                }
        }
    }

    fun refreshCaptures() {
        viewModelScope.launch {
            _captures.value = gallery.listCaptures()
        }
    }

    suspend fun reanalyzeCapture(
        file: File,
        paletteId: Int,
        autoSpan: Boolean,
        minC: Float,
        maxC: Float,
        emissivity: Float,
        spotX: Float,
        spotY: Float
    ): ReanalysisResult = gallery.reanalyzeCapture(file, paletteId, autoSpan, minC, maxC, emissivity, spotX, spotY)

    fun deleteCapture(file: File) {
        viewModelScope.launch {
            gallery.deleteCapture(file)
            refreshCaptures()
        }
    }

    fun buildShareJpegIntent(file: File): Intent = gallery.buildShareJpegIntent(file)

    suspend fun exportPdfReportIntent(
        item: CaptureItem,
        bitmap: android.graphics.Bitmap,
        stats: net.nateshome.thermal.captures.ReanalysisStats?,
        emissivity: Float,
        notes: String
    ): Intent = gallery.exportAndBuildPdfShareIntent(item, bitmap, stats, settings.value.tempUnit, emissivity, notes)

    fun refreshRootCapabilities() {
        viewModelScope.launch {
            _rootCaps.value = RootController.probeCapabilities(getApplication())
        }
    }

    fun runAiBenchmark() {
        if (_benchmarkRunning.value) return
        viewModelScope.launch {
            _benchmarkRunning.value = true
            _benchmarks.value = npuUpscaler.runBenchmark()
            _benchmarkRunning.value = false
        }
    }

    fun hardResetUsbPort() {
        viewModelScope.launch {
            val res = RootController.hardResetRt256UsbPort()
            _statusMessage.value = res.getOrElse { it.message ?: "Reset failed" }
            delay(650)
            usbCoordinator.refreshConnection(settings.value.rootZeroTapUsb, settings.value.rootRtThreadPriority)
        }
    }

    fun applyRefreshRateLock(enabled: Boolean) {
        updateSettings { it.copy(rootHighRefreshLock = enabled) }
        viewModelScope.launch { RootController.applyHyperOsRefreshLock(enabled) }
    }

    fun clearStatusMessage() {
        _statusMessage.value = null
    }

    override fun onCleared() {
        super.onCleared()
        msxCamera.release()
        npuUpscaler.close()
        usbCoordinator.stopAll()
    }
}
