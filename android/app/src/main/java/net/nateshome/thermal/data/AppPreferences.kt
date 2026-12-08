package net.nateshome.thermal.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlin.math.abs

private val Context.thermalDataStore: DataStore<Preferences> by preferencesDataStore(name = "thermal_settings")

enum class ThemeMode(val label: String) {
    DARK("Dark"),
    LIGHT("Light"),
    SYSTEM("System")
}

enum class SrMode(val label: String) {
    OFF("Native 256"),
    MFSR("Vulkan MFSR 2x"),
    HYBRID_NPU_MFSR("NPU + MFSR 2x")
}

enum class AiBackendPref(val label: String) {
    AUTO("Auto (NPU first)"),
    NPU("Hexagon NPU"),
    GPU("Adreno QNN GPU"),
    CPU("ARM64 CPU")
}

enum class TempUnit(val symbol: String, val label: String) {
    C("°C", "Celsius (°C)"),
    F("°F", "Fahrenheit (°F)"),
    K("K", "Kelvin (K)");

    fun convert(tempC: Float): Float = when (this) {
        C -> tempC
        F -> tempC * 9f / 5f + 32f
        K -> tempC + 273.15f
    }

    fun format(tempC: Float, decimals: Int = 1): String {
        val v = convert(tempC)
        if (v.isNaN() || v.isInfinite()) return "--$symbol"
        return "%.${decimals}f%s".format(v, symbol)
    }

    fun formatValueOnly(tempC: Float, decimals: Int = 1): String {
        val v = convert(tempC)
        if (v.isNaN() || v.isInfinite()) return "--"
        return "%.${decimals}f".format(v)
    }

    fun formatDelta(deltaC: Float, decimals: Int = 1): String {
        val d = when (this) {
            C, K -> deltaC
            F -> deltaC * 9f / 5f
        }
        val sign = if (d >= 0f) "+" else "-"
        return "%s%.${decimals}f%s".format(sign, abs(d), symbol)
    }
}

data class AppSettings(
    // Appearance & Theme
    val themeMode: ThemeMode = ThemeMode.DARK,
    val dynamicColor: Boolean = false,
    val paletteId: String = "obsidian",

    // Thermal Display & Super-Resolution
    val thermalPaletteIndex: Int = 0, // Ironbow
    val autoSpan: Boolean = true,
    val manualMinC: Float = 16.0f,
    val manualMaxC: Float = 40.0f,
    val srMode: SrMode = SrMode.HYBRID_NPU_MFSR,
    val srAiBlend: Float = 0.65f,
    val ddeStrength: Float = 0.90f,
    val temporalAlpha: Float = 0.24f,
    val destripe: Boolean = true,

    // MSX Visible Camera Fusion & Low-Light Assistance
    val msxMode: Int = 0, // 0=Off, 1=Edges, 2=Overlay, 3=PiP
    val msxStrength: Float = 0.65f,
    val msxParallaxX: Float = 0.0f,
    val msxParallaxY: Float = 0.0f,
    val msxZoom: Float = 1.12f,
    val msxLowLightBoost: Boolean = false,
    val msxTorchLevel: Float = 0.0f, // 0..1f stepless

    // Radiometry & Measurement
    val tempUnit: TempUnit = TempUnit.C,
    val emissivity: Float = 0.95f,
    val reflectedTempC: Float = 22.0f,
    val airTempC: Float = 22.0f,
    val humidity: Float = 0.45f,
    val distanceM: Float = 1.0f,
    val tempOffsetC: Float = 0.0f,
    val useAtmospheric: Boolean = true,
    val smartShutterGuard: Boolean = true,
    val isothermMode: Int = 0,
    val isoLowC: Float = 30.0f,
    val isoHighC: Float = 45.0f,

    // AI & Root / LSPosed Power-User Enhancements
    val aiBackendPref: AiBackendPref = AiBackendPref.AUTO,
    val rootZeroTapUsb: Boolean = true,
    val rootHighRefreshLock: Boolean = true,
    val rootRtThreadPriority: Boolean = true,
    val rootSocTelemetryHud: Boolean = true,
    val rootSoftTorchEnabled: Boolean = true,
    val xposedVirtualCameraStub: Boolean = false
)

class AppPreferences(private val context: Context) {

    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
        val PALETTE_ID = stringPreferencesKey("palette_id")

        val THERMAL_PALETTE = intPreferencesKey("thermal_palette")
        val AUTO_SPAN = booleanPreferencesKey("auto_span")
        val MANUAL_MIN_C = floatPreferencesKey("manual_min_c")
        val MANUAL_MAX_C = floatPreferencesKey("manual_max_c")
        val SR_MODE = stringPreferencesKey("sr_mode")
        val SR_AI_BLEND = floatPreferencesKey("sr_ai_blend")
        val DDE_STRENGTH = floatPreferencesKey("dde_strength")
        val TEMPORAL_ALPHA = floatPreferencesKey("temporal_alpha")
        val DESTRIPE = booleanPreferencesKey("destripe")

        val MSX_MODE = intPreferencesKey("msx_mode")
        val MSX_STRENGTH = floatPreferencesKey("msx_strength")
        val MSX_PARALLAX_X = floatPreferencesKey("msx_parallax_x")
        val MSX_PARALLAX_Y = floatPreferencesKey("msx_parallax_y")
        val MSX_ZOOM = floatPreferencesKey("msx_zoom")
        val MSX_LOW_LIGHT = booleanPreferencesKey("msx_low_light")
        val MSX_TORCH_LEVEL = floatPreferencesKey("msx_torch_level")

        val TEMP_UNIT = stringPreferencesKey("temp_unit")
        val EMISSIVITY = floatPreferencesKey("emissivity")
        val REFL_TEMP_C = floatPreferencesKey("refl_temp_c")
        val AIR_TEMP_C = floatPreferencesKey("air_temp_c")
        val HUMIDITY = floatPreferencesKey("humidity")
        val DISTANCE_M = floatPreferencesKey("distance_m")
        val TEMP_OFFSET_C = floatPreferencesKey("temp_offset_c")
        val USE_ATMOSPHERIC = booleanPreferencesKey("use_atmospheric")
        val SMART_SHUTTER = booleanPreferencesKey("smart_shutter")
        val ISOTHERM_MODE = intPreferencesKey("isotherm_mode")
        val ISO_LOW_C = floatPreferencesKey("iso_low_c")
        val ISO_HIGH_C = floatPreferencesKey("iso_high_c")

        val AI_BACKEND = stringPreferencesKey("ai_backend")
        val ROOT_ZERO_TAP = booleanPreferencesKey("root_zero_tap")
        val ROOT_HIGH_REFRESH = booleanPreferencesKey("root_high_refresh")
        val ROOT_RT_THREAD = booleanPreferencesKey("root_rt_thread")
        val ROOT_SOC_HUD = booleanPreferencesKey("root_soc_hud")
        val ROOT_SOFT_TORCH = booleanPreferencesKey("root_soft_torch")
        val XPOSED_VCAM_STUB = booleanPreferencesKey("xposed_vcam_stub")
    }

    val settingsFlow: Flow<AppSettings> = context.thermalDataStore.data.map { p ->
        val d = AppSettings()
        AppSettings(
            themeMode = p[Keys.THEME_MODE]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() } ?: d.themeMode,
            dynamicColor = p[Keys.DYNAMIC_COLOR] ?: d.dynamicColor,
            paletteId = p[Keys.PALETTE_ID] ?: d.paletteId,
            thermalPaletteIndex = p[Keys.THERMAL_PALETTE] ?: d.thermalPaletteIndex,
            autoSpan = p[Keys.AUTO_SPAN] ?: d.autoSpan,
            manualMinC = p[Keys.MANUAL_MIN_C] ?: d.manualMinC,
            manualMaxC = p[Keys.MANUAL_MAX_C] ?: d.manualMaxC,
            srMode = p[Keys.SR_MODE]?.let { runCatching { SrMode.valueOf(it) }.getOrNull() } ?: d.srMode,
            srAiBlend = p[Keys.SR_AI_BLEND] ?: d.srAiBlend,
            ddeStrength = p[Keys.DDE_STRENGTH] ?: d.ddeStrength,
            temporalAlpha = p[Keys.TEMPORAL_ALPHA] ?: d.temporalAlpha,
            destripe = p[Keys.DESTRIPE] ?: d.destripe,
            msxMode = p[Keys.MSX_MODE] ?: d.msxMode,
            msxStrength = p[Keys.MSX_STRENGTH] ?: d.msxStrength,
            msxParallaxX = p[Keys.MSX_PARALLAX_X] ?: d.msxParallaxX,
            msxParallaxY = p[Keys.MSX_PARALLAX_Y] ?: d.msxParallaxY,
            msxZoom = p[Keys.MSX_ZOOM] ?: d.msxZoom,
            msxLowLightBoost = p[Keys.MSX_LOW_LIGHT] ?: d.msxLowLightBoost,
            msxTorchLevel = p[Keys.MSX_TORCH_LEVEL] ?: d.msxTorchLevel,
            tempUnit = p[Keys.TEMP_UNIT]?.let { runCatching { TempUnit.valueOf(it) }.getOrNull() } ?: d.tempUnit,
            emissivity = p[Keys.EMISSIVITY] ?: d.emissivity,
            reflectedTempC = p[Keys.REFL_TEMP_C] ?: d.reflectedTempC,
            airTempC = p[Keys.AIR_TEMP_C] ?: d.airTempC,
            humidity = p[Keys.HUMIDITY] ?: d.humidity,
            distanceM = p[Keys.DISTANCE_M] ?: d.distanceM,
            tempOffsetC = p[Keys.TEMP_OFFSET_C] ?: d.tempOffsetC,
            useAtmospheric = p[Keys.USE_ATMOSPHERIC] ?: d.useAtmospheric,
            smartShutterGuard = p[Keys.SMART_SHUTTER] ?: d.smartShutterGuard,
            isothermMode = p[Keys.ISOTHERM_MODE] ?: d.isothermMode,
            isoLowC = p[Keys.ISO_LOW_C] ?: d.isoLowC,
            isoHighC = p[Keys.ISO_HIGH_C] ?: d.isoHighC,
            aiBackendPref = p[Keys.AI_BACKEND]?.let { runCatching { AiBackendPref.valueOf(it) }.getOrNull() } ?: d.aiBackendPref,
            rootZeroTapUsb = p[Keys.ROOT_ZERO_TAP] ?: d.rootZeroTapUsb,
            rootHighRefreshLock = p[Keys.ROOT_HIGH_REFRESH] ?: d.rootHighRefreshLock,
            rootRtThreadPriority = p[Keys.ROOT_RT_THREAD] ?: d.rootRtThreadPriority,
            rootSocTelemetryHud = p[Keys.ROOT_SOC_HUD] ?: d.rootSocTelemetryHud,
            rootSoftTorchEnabled = p[Keys.ROOT_SOFT_TORCH] ?: d.rootSoftTorchEnabled,
            xposedVirtualCameraStub = p[Keys.XPOSED_VCAM_STUB] ?: d.xposedVirtualCameraStub
        )
    }

    suspend fun save(settings: AppSettings) {
        context.thermalDataStore.edit { p ->
            p[Keys.THEME_MODE] = settings.themeMode.name
            p[Keys.DYNAMIC_COLOR] = settings.dynamicColor
            p[Keys.PALETTE_ID] = settings.paletteId
            p[Keys.THERMAL_PALETTE] = settings.thermalPaletteIndex
            p[Keys.AUTO_SPAN] = settings.autoSpan
            p[Keys.MANUAL_MIN_C] = settings.manualMinC
            p[Keys.MANUAL_MAX_C] = settings.manualMaxC
            p[Keys.SR_MODE] = settings.srMode.name
            p[Keys.SR_AI_BLEND] = settings.srAiBlend
            p[Keys.DDE_STRENGTH] = settings.ddeStrength
            p[Keys.TEMPORAL_ALPHA] = settings.temporalAlpha
            p[Keys.DESTRIPE] = settings.destripe
            p[Keys.MSX_MODE] = settings.msxMode
            p[Keys.MSX_STRENGTH] = settings.msxStrength
            p[Keys.MSX_PARALLAX_X] = settings.msxParallaxX
            p[Keys.MSX_PARALLAX_Y] = settings.msxParallaxY
            p[Keys.MSX_ZOOM] = settings.msxZoom
            p[Keys.MSX_LOW_LIGHT] = settings.msxLowLightBoost
            p[Keys.MSX_TORCH_LEVEL] = settings.msxTorchLevel
            p[Keys.TEMP_UNIT] = settings.tempUnit.name
            p[Keys.EMISSIVITY] = settings.emissivity
            p[Keys.REFL_TEMP_C] = settings.reflectedTempC
            p[Keys.AIR_TEMP_C] = settings.airTempC
            p[Keys.HUMIDITY] = settings.humidity
            p[Keys.DISTANCE_M] = settings.distanceM
            p[Keys.TEMP_OFFSET_C] = settings.tempOffsetC
            p[Keys.USE_ATMOSPHERIC] = settings.useAtmospheric
            p[Keys.SMART_SHUTTER] = settings.smartShutterGuard
            p[Keys.ISOTHERM_MODE] = settings.isothermMode
            p[Keys.ISO_LOW_C] = settings.isoLowC
            p[Keys.ISO_HIGH_C] = settings.isoHighC
            p[Keys.AI_BACKEND] = settings.aiBackendPref.name
            p[Keys.ROOT_ZERO_TAP] = settings.rootZeroTapUsb
            p[Keys.ROOT_HIGH_REFRESH] = settings.rootHighRefreshLock
            p[Keys.ROOT_RT_THREAD] = settings.rootRtThreadPriority
            p[Keys.ROOT_SOC_HUD] = settings.rootSocTelemetryHud
            p[Keys.ROOT_SOFT_TORCH] = settings.rootSoftTorchEnabled
            p[Keys.XPOSED_VCAM_STUB] = settings.xposedVirtualCameraStub
        }
    }
}
