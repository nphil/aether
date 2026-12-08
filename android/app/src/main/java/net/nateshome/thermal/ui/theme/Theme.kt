package net.nateshome.thermal.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import net.nateshome.thermal.data.AppSettings
import net.nateshome.thermal.data.ThemeMode

val LocalIsDarkTheme = compositionLocalOf { true }
val LocalBackdropColors = compositionLocalOf { listOf(Color(0xFF141820), Color(0xFF0E1116)) }

/** Matte dark neutral bezel around the scientific thermal video viewport regardless of Light/Dark UI theme. */
val LocalThermalBezelColor = staticCompositionLocalOf { Color(0xFF07080A) }

@Composable
fun ThermalTheme(
    settings: AppSettings,
    content: @Composable () -> Unit
) {
    val systemDark = isSystemInDarkTheme()
    val isDark = when (settings.themeMode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> systemDark
    }

    val context = LocalContext.current
    val palette = paletteById(settings.paletteId)
    val paletteSpec = if (isDark) palette.dark else palette.light

    val colorScheme = if (settings.dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        if (isDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else {
        if (isDark) palette.dark.toDarkScheme() else palette.light.toLightScheme()
    }

    val backdrop = if (settings.dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        listOf(
            colorScheme.primaryContainer.copy(alpha = if (isDark) 0.28f else 0.35f),
            colorScheme.background
        )
    } else {
        backdropColors(paletteSpec, isDark)
    }

    CompositionLocalProvider(
        LocalIsDarkTheme provides isDark,
        LocalBackdropColors provides backdrop,
        LocalThermalBezelColor provides Color(0xFF07080A)
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = ThermalTypography,
            shapes = ThermalShapes,
            content = content
        )
    }
}
