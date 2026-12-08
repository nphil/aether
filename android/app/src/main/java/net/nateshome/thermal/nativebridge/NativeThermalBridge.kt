package net.nateshome.thermal.nativebridge

import android.view.Surface
import androidx.compose.ui.graphics.Color

data class ThermalPaletteInfo(
    val id: Int,
    val name: String,
    val stops: List<Color>
)

object ThermalPaletteCatalog {
    /**
     * Exact 12-colormap index mapping matching `core/mfsr_ref.h::PaletteId`
     * and `shaders/dde_colormap_msx.comp`.
     */
    val palettes: List<ThermalPaletteInfo> = listOf(
        ThermalPaletteInfo(
            id = 0, name = "Ironbow",
            stops = listOf(Color(0xFF0A0524), Color(0xFF6B1484), Color(0xFFCE3842), Color(0xFFF69E18), Color(0xFFFFFCE0))
        ),
        ThermalPaletteInfo(
            id = 1, name = "White Hot",
            stops = listOf(Color(0xFF0C0D10), Color(0xFF565B63), Color(0xFFA9AFB8), Color(0xFFF5F7FA))
        ),
        ThermalPaletteInfo(
            id = 2, name = "Black Hot",
            stops = listOf(Color(0xFFF5F7FA), Color(0xFFA9AFB8), Color(0xFF565B63), Color(0xFF0C0D10))
        ),
        ThermalPaletteInfo(
            id = 3, name = "Inferno",
            stops = listOf(Color(0xFF060412), Color(0xFF420A68), Color(0xFF932667), Color(0xFFDD513A), Color(0xFFFCA50A), Color(0xFFFCFFA4))
        ),
        ThermalPaletteInfo(
            id = 4, name = "Magma",
            stops = listOf(Color(0xFF060412), Color(0xFF3B0F70), Color(0xFF8C2981), Color(0xFFDE4968), Color(0xFFFE9F6D), Color(0xFFFCFDBF))
        ),
        ThermalPaletteInfo(
            id = 5, name = "Plasma",
            stops = listOf(Color(0xFF0D0887), Color(0xFF7E03A8), Color(0xFFCC4778), Color(0xFFF89540), Color(0xFFF0F921))
        ),
        ThermalPaletteInfo(
            id = 6, name = "Rainbow HC",
            stops = listOf(Color(0xFF1A237E), Color(0xFF00ACC1), Color(0xFF43A047), Color(0xFFFDD835), Color(0xFFE53935), Color(0xFFFFFFFF))
        ),
        ThermalPaletteInfo(
            id = 7, name = "Lava",
            stops = listOf(Color(0xFF0D0814), Color(0xFF4A1038), Color(0xFFAD1E24), Color(0xFFEA7D1E), Color(0xFFFFEB84))
        ),
        ThermalPaletteInfo(
            id = 8, name = "Arctic",
            stops = listOf(Color(0xFF050D26), Color(0xFF0D4E8A), Color(0xFF28A4C8), Color(0xFFA8E8F5), Color(0xFFF5F9FC))
        ),
        ThermalPaletteInfo(
            id = 9, name = "Medical",
            stops = listOf(Color(0xFF0E1B2B), Color(0xFF1F7A8C), Color(0xFF5FB065), Color(0xFFF4D35E), Color(0xFFDC3545), Color(0xFFFAFAFA))
        ),
        ThermalPaletteInfo(
            id = 10, name = "Copper",
            stops = listOf(Color(0xFF0C0604), Color(0xFF5A2510), Color(0xFFA85227), Color(0xFFE0954E), Color(0xFFFFDF9B))
        ),
        ThermalPaletteInfo(
            id = 11, name = "Red Hot",
            stops = listOf(Color(0xFF0D0D10), Color(0xFF4B4E54), Color(0xFFB32028), Color(0xFFFF5938), Color(0xFFFFD8A8))
        )
    )

    fun byId(id: Int): ThermalPaletteInfo = palettes.getOrElse(id) { palettes.first() }
}

object NativeThermalBridge {
    const val SENSOR_WIDTH = 256
    const val SENSOR_HEIGHT = 192
    const val SENSOR_PIXELS = SENSOR_WIDTH * SENSOR_HEIGHT
    const val HR_WIDTH = 512
    const val HR_HEIGHT = 384
    const val HR_PIXELS = HR_WIDTH * HR_HEIGHT

    const val CMD_SHUTTER_NUC = 0x8000
    const val CMD_RANGE_HIGH_GAIN_120 = 0x8020
    const val CMD_RANGE_LOW_GAIN_400 = 0x8021
    const val CMD_READ_K_TABLE = 0x8081

    val isLoaded: Boolean = runCatching {
        System.loadLibrary("thermalcore_native")
        true
    }.getOrDefault(false)

    @JvmStatic external fun nativeInit()
    @JvmStatic external fun nativeSetSurface(surface: Surface?)
    @JvmStatic external fun nativeOnSurfaceResized(width: Int, height: Int)
    @JvmStatic external fun nativeStartUsbFd(fd: Int, claimOwnership: Boolean, preferRtPriority: Boolean): Boolean
    @JvmStatic external fun nativeStartDemoMode()
    @JvmStatic external fun nativeStopStream()
    @JvmStatic external fun nativeSendCommand(cmd: Int): Boolean
    @JvmStatic external fun nativeSetFrozen(freeze: Boolean)

    @JvmStatic external fun nativeSetRenderSettings(
        paletteId: Int,
        autoSpan: Boolean,
        manualMinC: Float,
        manualMaxC: Float,
        mfsrEnabled: Boolean,
        ddeStrength: Float,
        srAiBlend: Float,
        isothermMode: Int,
        isoLowC: Float,
        isoHighC: Float,
        msxMode: Int,
        msxStrength: Float,
        parallaxX: Float,
        parallaxY: Float,
        msxZoom: Float
    )

    @JvmStatic external fun nativeSetEnvironmentParams(
        emissivity: Float,
        reflC: Float,
        airC: Float,
        humidity: Float,
        distanceM: Float,
        corrC: Float,
        useAtm: Boolean,
        temporalAlpha: Float,
        destripe: Boolean
    )

    @JvmStatic external fun nativeSetRois(
        ids: IntArray,
        types: IntArray,
        coords: FloatArray,
        emissivities: FloatArray
    )

    @JvmStatic external fun nativeSubmitVisibleLuma(lumaBytes: ByteArray, width: Int, height: Int)
    @JvmStatic external fun nativeCopyNpuInput(dst192x256: FloatArray): Boolean
    @JvmStatic external fun nativeSubmitNpuOutput(src512x384: FloatArray?, active: Boolean)
    @JvmStatic external fun nativePollMetrics(
        scalarsOut: FloatArray,
        histOut: FloatArray,
        roiStatsOut: FloatArray,
        lineProfileOut: FloatArray
    )

    @JvmStatic external fun nativeGetDeviceSummary(): String
    @JvmStatic external fun nativeEmbedRadiometricJpeg(jpegBytes: ByteArray): ByteArray?
    @JvmStatic external fun nativeRenderSnapshotRgba(): IntArray?
    @JvmStatic external fun nativeReanalyzeRadiometricJpeg(
        fileBytes: ByteArray,
        paletteId: Int,
        autoSpan: Boolean,
        minC: Float,
        maxC: Float,
        emissivity: Float,
        spotCoords: FloatArray?,
        outStats: FloatArray
    ): IntArray?

    fun initSafe() {
        if (isLoaded) nativeInit()
    }
}
