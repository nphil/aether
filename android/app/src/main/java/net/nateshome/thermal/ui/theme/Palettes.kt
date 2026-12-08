package net.nateshome.thermal.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import kotlin.math.max
import kotlin.math.min

/**
 * 20 hand-tuned Dark + 20 hand-tuned Light Material 3 palettes (40 distinct full schemes),
 * derived consistently from 6 semantic seeds per variant so surfaces, containers, borders,
 * and accents belong harmoniously to each palette while preserving WCAG AA contrast.
 *
 * The catalog matches iOS / SwiftUI `ThemeCatalog` identically (see `docs/06-ios-porting-guide.md`).
 */
@Immutable
data class PaletteSpec(
    val primary: Color,
    val secondary: Color,
    val tertiary: Color,
    val background: Color,
    val backdropA: Color,
    val backdropB: Color
)

@Immutable
data class AppPalette(
    val id: String,
    val label: String,
    val dark: PaletteSpec,
    val light: PaletteSpec
)

private fun Color.mix(other: Color, t: Float): Color = lerp(this, other, t.coerceIn(0f, 1f))

internal fun contrastRatio(fg: Color, bg: Color): Float {
    val l1 = fg.luminance()
    val l2 = bg.luminance()
    val hi = max(l1, l2)
    val lo = min(l1, l2)
    return (hi + 0.05f) / (lo + 0.05f)
}

private fun contrastInk(surfaceColor: Color): Color {
    val darkInk = surfaceColor.mix(Color(0xFF060709), 0.90f)
    val lightInk = Color(0xFFFAFBFD)
    return if (contrastRatio(darkInk, surfaceColor) >= contrastRatio(lightInk, surfaceColor)) {
        darkInk
    } else {
        lightInk
    }
}

private fun ensureAccessibleAccent(accent: Color, bg: Color, lightTarget: Boolean, minRatio: Float = 4.6f): Color {
    var c = accent
    var step = 0
    val pullToward = if (lightTarget) Color(0xFFFDFEFF) else Color(0xFF06080B)
    while (contrastRatio(c, bg) < minRatio && step < 12) {
        c = c.mix(pullToward, 0.14f)
        step++
    }
    return c
}

internal fun PaletteSpec.toDarkScheme(): ColorScheme {
    val bg = background
    val pri = ensureAccessibleAccent(primary, bg, lightTarget = true)
    val sec = ensureAccessibleAccent(secondary, bg, lightTarget = true)
    val ter = ensureAccessibleAccent(tertiary, bg, lightTarget = true)
    val onBg = Color(0xFFF4F6FA).mix(pri, 0.05f)
    val onVariant = Color(0xFFE0E4EC).mix(bg, 0.24f)

    val priContainer = pri.mix(bg, 0.70f)
    val secContainer = sec.mix(bg, 0.72f)
    val terContainer = ter.mix(bg, 0.72f)

    return darkColorScheme(
        primary = pri,
        onPrimary = contrastInk(pri),
        primaryContainer = priContainer,
        onPrimaryContainer = ensureAccessibleAccent(pri.mix(Color(0xFFFAFAFC), 0.78f), priContainer, lightTarget = true),
        secondary = sec,
        onSecondary = contrastInk(sec),
        secondaryContainer = secContainer,
        onSecondaryContainer = ensureAccessibleAccent(sec.mix(Color(0xFFFAFAFC), 0.78f), secContainer, lightTarget = true),
        tertiary = ter,
        onTertiary = contrastInk(ter),
        tertiaryContainer = terContainer,
        onTertiaryContainer = ensureAccessibleAccent(ter.mix(Color(0xFFFAFAFC), 0.78f), terContainer, lightTarget = true),
        error = Color(0xFFFF8A80),
        onError = Color(0xFF3E0004),
        errorContainer = Color(0xFF7D1119),
        onErrorContainer = Color(0xFFFFDAD6),
        background = bg,
        onBackground = onBg,
        surface = bg,
        onSurface = onBg,
        surfaceVariant = bg.mix(Color.White, 0.10f),
        onSurfaceVariant = onVariant,
        surfaceContainerLowest = bg.mix(Color(0xFF050608), 0.35f),
        surfaceContainerLow = bg.mix(Color.White, 0.035f),
        surfaceContainer = bg.mix(Color.White, 0.058f),
        surfaceContainerHigh = bg.mix(Color.White, 0.088f),
        surfaceContainerHighest = bg.mix(Color.White, 0.122f),
        outline = Color.White.mix(bg, 0.58f),
        outlineVariant = Color.White.mix(bg, 0.80f),
        inverseSurface = onBg,
        inverseOnSurface = bg.mix(Color.White, 0.05f),
        inversePrimary = pri.mix(Color(0xFF080A0E), 0.45f),
        scrim = Color(0xFF050608)
    )
}

internal fun PaletteSpec.toLightScheme(): ColorScheme {
    val bg = background
    val pri = ensureAccessibleAccent(primary, bg, lightTarget = false)
    val sec = ensureAccessibleAccent(secondary, bg, lightTarget = false)
    val ter = ensureAccessibleAccent(tertiary, bg, lightTarget = false)
    val onBg = Color(0xFF0D1016).mix(pri, 0.08f)
    val onVariant = Color(0xFF1E222B).mix(bg, 0.30f)

    val priContainer = pri.mix(Color(0xFFFAFAFC), 0.82f)
    val secContainer = sec.mix(Color(0xFFFAFAFC), 0.83f)
    val terContainer = ter.mix(Color(0xFFFAFAFC), 0.83f)

    return lightColorScheme(
        primary = pri,
        onPrimary = contrastInk(pri),
        primaryContainer = priContainer,
        onPrimaryContainer = ensureAccessibleAccent(pri.mix(Color(0xFF080A0D), 0.56f), priContainer, lightTarget = false),
        secondary = sec,
        onSecondary = contrastInk(sec),
        secondaryContainer = secContainer,
        onSecondaryContainer = ensureAccessibleAccent(sec.mix(Color(0xFF080A0D), 0.56f), secContainer, lightTarget = false),
        tertiary = ter,
        onTertiary = contrastInk(ter),
        tertiaryContainer = terContainer,
        onTertiaryContainer = ensureAccessibleAccent(ter.mix(Color(0xFF080A0D), 0.56f), terContainer, lightTarget = false),
        error = Color(0xFFB31919),
        onError = Color(0xFFFCFCFE),
        errorContainer = Color(0xFFFFDAD6),
        onErrorContainer = Color(0xFF410002),
        background = bg,
        onBackground = onBg,
        surface = bg,
        onSurface = onBg,
        surfaceVariant = bg.mix(pri, 0.08f).mix(Color(0xFF090B0E), 0.04f),
        onSurfaceVariant = onVariant,
        surfaceContainerLowest = Color(0xFFFCFCFE),
        surfaceContainerLow = Color(0xFFFDFDFE).mix(bg, 0.45f),
        surfaceContainer = bg.mix(Color(0xFF0D1016), 0.025f),
        surfaceContainerHigh = bg.mix(Color(0xFF0D1016), 0.048f).mix(pri, 0.02f),
        surfaceContainerHighest = bg.mix(Color(0xFF0D1016), 0.072f).mix(pri, 0.03f),
        outline = Color(0xFF14171E).mix(bg, 0.54f),
        outlineVariant = Color(0xFF14171E).mix(bg, 0.80f),
        inverseSurface = onBg,
        inverseOnSurface = bg,
        inversePrimary = pri.mix(Color(0xFFFAFAFC), 0.62f),
        scrim = Color(0xFF0B0D12)
    )
}

private fun spec(
    primary: Long, secondary: Long, tertiary: Long,
    background: Long, backdropA: Long, backdropB: Long
) = PaletteSpec(
    Color(primary), Color(secondary), Color(tertiary),
    Color(background), Color(backdropA), Color(backdropB)
)

const val DEFAULT_PALETTE_ID = "obsidian"

/**
 * 20 distinct color themes (each supplying full Dark & Light M3 schemes = 40 themes total).
 * Default: `obsidian` ("Obsidian Slate" — neutral matte slate `#0E1116` + precision thermal amber `#FF8C42`).
 */
val AppPalettes: List<AppPalette> = listOf(
    AppPalette(
        "obsidian", "Obsidian Slate",
        dark = spec(0xFFFF9852, 0xFF6EC8FF, 0xFFE5C07B, 0xFF0E1116, 0xFF3E2414, 0xFF182432),
        light = spec(0xFFC24D0E, 0xFF0E639C, 0xFF8C5A00, 0xFFF4F6F9, 0xFFFADBC6, 0xFFD6E6F2)
    ),
    AppPalette(
        "ironbow", "Ironbow Forge",
        dark = spec(0xFFFF8F40, 0xFFE6689E, 0xFFFFD166, 0xFF100C14, 0xFF6B1484, 0xFFCE3842),
        light = spec(0xFFBA4506, 0xFF9C205A, 0xFF8A5E00, 0xFFFAF5F8, 0xFFF7C9DF, 0xFFFCE2C2)
    ),
    AppPalette(
        "nord", "Nord Frost",
        dark = spec(0xFF88C0D0, 0xFF81A1C1, 0xFFA3BE8C, 0xFF0C1016, 0xFF2E4057, 0xFF4C566A),
        light = spec(0xFF286680, 0xFF3E5A82, 0xFF486D3A, 0xFFF2F6FA, 0xFFC5DCE6, 0xFFDCE5F0)
    ),
    AppPalette(
        "catppuccin", "Catppuccin",
        dark = spec(0xFFCBA6F7, 0xFFF5C2E7, 0xFF94E2D5, 0xFF11111B, 0xFF49316E, 0xFF244352),
        light = spec(0xFF7B3CE0, 0xFFA82C6A, 0xFF0E7478, 0xFFF7F5FC, 0xFFD9C5FA, 0xFFC6EAE8)
    ),
    AppPalette(
        "tokyo", "Tokyo Night",
        dark = spec(0xFF7AA2F7, 0xFFBB9AF7, 0xFF7DCFFF, 0xFF0C0E18, 0xFF24346E, 0xFF3C2B66),
        light = spec(0xFF2A52C4, 0xFF6E40C0, 0xFF0C6E9E, 0xFFF3F6FC, 0xFFBACDF7, 0xFFD9CCF5)
    ),
    AppPalette(
        "gruvbox", "Gruvbox Earth",
        dark = spec(0xFFFE8019, 0xFFFABD2F, 0xFFB8BB26, 0xFF14110E, 0xFF5C2F12, 0xFF4F4616),
        light = spec(0xFFB54A08, 0xFF8C6200, 0xFF5B6B08, 0xFFFAF6EE, 0xFFF5D5AD, 0xFFE6E6B5)
    ),
    AppPalette(
        "dracula", "Dracula Orchid",
        dark = spec(0xFFBD93F9, 0xFFFF79C6, 0xFF50FA7B, 0xFF0F0D18, 0xFF4E2A6E, 0xFF63214F),
        light = spec(0xFF6B36C9, 0xFFB02274, 0xFF0E7A42, 0xFFF8F4FC, 0xFFD7BFFB, 0xFFF7C3E0)
    ),
    AppPalette(
        "rosepine", "Rosé Pine",
        dark = spec(0xFFEBBCBA, 0xFFC4A7E7, 0xFF9CCFD8, 0xFF12101A, 0xFF5C3845, 0xFF3E345A),
        light = spec(0xFFA83E4C, 0xFF6A48A8, 0xFF1B7182, 0xFFFAF5F4, 0xFFF0CCC9, 0xFFD5E6EB)
    ),
    AppPalette(
        "solarized", "Solarized Lab",
        dark = spec(0xFF2AA198, 0xFF268BD2, 0xFFB58900, 0xFF08141A, 0xFF0F4046, 0xFF103A5C),
        light = spec(0xFF0D726B, 0xFF145E9E, 0xFF8C6200, 0xFFF9F6EB, 0xFFBAE2DF, 0xFFC6DEF2)
    ),
    AppPalette(
        "everforest", "Everforest",
        dark = spec(0xFFA7C080, 0xFF83C092, 0xFFE69875, 0xFF0F1410, 0xFF2F472D, 0xFF27453A),
        light = spec(0xFF486B26, 0xFF1C6B4C, 0xFFA84C28, 0xFFF6F8F2, 0xFFD3E3BD, 0xFFC2E3D4)
    ),
    AppPalette(
        "kanagawa", "Kanagawa",
        dark = spec(0xFF7E9CD8, 0xFF98BB6C, 0xFFE6C384, 0xFF0F1016, 0xFF2A385C, 0xFF3D4B2B),
        light = spec(0xFF35549C, 0xFF446E1E, 0xFF8F6218, 0xFFF5F6FA, 0xFFC4D1EC, 0xFFD8E6C5)
    ),
    AppPalette(
        "monokai", "Monokai Pro",
        dark = spec(0xFFFFD866, 0xFFFF6188, 0xFF78DCE8, 0xFF121114, 0xFF52441A, 0xFF5C2135),
        light = spec(0xFF8C6200, 0xFFB51C4C, 0xFF0C7484, 0xFFFAF8F4, 0xFFF5E5B5, 0xFFF5C2D0)
    ),
    AppPalette(
        "ayu", "Ayu Mirage",
        dark = spec(0xFFFFCC66, 0xFF5CCFE6, 0xFFFFAE57, 0xFF0D1118, 0xFF594216, 0xFF184452),
        light = spec(0xFFA66300, 0xFF0C6E8A, 0xFFBA5106, 0xFFFAF7F2, 0xFFF5DFB5, 0xFFC2E6EE)
    ),
    AppPalette(
        "onedark", "One Instrument",
        dark = spec(0xFF61AFEF, 0xFF98C379, 0xFFE5C07B, 0xFF101318, 0xFF1C3B59, 0xFF334926),
        light = spec(0xFF1D64A8, 0xFF3A6E24, 0xFF8A6012, 0xFFF5F7FA, 0xFFC2DDF5, 0xFFD0E3C4)
    ),
    AppPalette(
        "cobalt", "Cobalt Telemetry",
        dark = spec(0xFF5EB5FF, 0xFF5CE1E6, 0xFFFFC15E, 0xFF080E18, 0xFF143C6E, 0xFF134852),
        light = spec(0xFF125BA8, 0xFF0A6E74, 0xFF9E5A00, 0xFFF2F7FC, 0xFFBBD8F7, 0xFFBCE8EC)
    ),
    AppPalette(
        "copper", "Copper Lab",
        dark = spec(0xFFE5955C, 0xFFF0C48E, 0xFF78C2B0, 0xFF120C0A, 0xFF59311A, 0xFF214A42),
        light = spec(0xFF9E4412, 0xFF7A531E, 0xFF126E5E, 0xFFFAF6F2, 0xFFF0CCB4, 0xFFC4E5DD)
    ),
    AppPalette(
        "emerald", "Emerald Scope",
        dark = spec(0xFF4BE09A, 0xFF7CE8E0, 0xFFFFCA62, 0xFF08120E, 0xFF125236, 0xFF1C4C4E),
        light = spec(0xFF0B7844, 0xFF0C6E6E, 0xFF945E00, 0xFFF2F9F5, 0xFFB5EBD0, 0xFFC2EAE8)
    ),
    AppPalette(
        "crimson", "Night Crimson",
        dark = spec(0xFFFF7588, 0xFFFFA87D, 0xFFFFD17A, 0xFF120A0D, 0xFF5E1B28, 0xFF57331E),
        light = spec(0xFFAE1B38, 0xFFA84A1A, 0xFF8A5C00, 0xFFFAF4F5, 0xFFF2C2CC, 0xFFF5D4BE)
    ),
    AppPalette(
        "amethyst", "Amethyst Plasma",
        dark = spec(0xFFD68AFF, 0xFF76D6FF, 0xFFFF9EC4, 0xFF100B16, 0xFF4A2166, 0xFF1C4766),
        light = spec(0xFF7A26B0, 0xFF12669E, 0xFFA82062, 0xFFF8F4FC, 0xFFE2C4F7, 0xFFC0DFF5)
    ),
    AppPalette(
        "sandstone", "Desert Sandstone",
        dark = spec(0xFFE5B475, 0xFFD98B68, 0xFF8AB8A8, 0xFF13100C, 0xFF543C20, 0xFF2B453D),
        light = spec(0xFF8C5912, 0xFF9E4520, 0xFF286654, 0xFFFAF7F2, 0xFFEAD4B5, 0xFFC7E0D7)
    )
)

fun paletteById(id: String): AppPalette =
    AppPalettes.firstOrNull { it.id == id } ?: AppPalettes.first()

fun backdropColors(spec: PaletteSpec, dark: Boolean): List<Color> {
    val bg = spec.background
    return if (dark) listOf(
        bg.mix(spec.backdropA, 0.24f),
        bg.mix(spec.backdropB, 0.10f),
        bg
    ) else listOf(
        bg.mix(spec.backdropA, 0.28f),
        bg.mix(spec.backdropB, 0.12f),
        bg
    )
}
