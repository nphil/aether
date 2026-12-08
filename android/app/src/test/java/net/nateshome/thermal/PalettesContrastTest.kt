package net.nateshome.thermal

import net.nateshome.thermal.ui.theme.AppPalettes
import net.nateshome.thermal.ui.theme.DEFAULT_PALETTE_ID
import net.nateshome.thermal.ui.theme.contrastRatio
import net.nateshome.thermal.ui.theme.paletteById
import net.nateshome.thermal.ui.theme.toDarkScheme
import net.nateshome.thermal.ui.theme.toLightScheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PalettesContrastTest {

    @Test
    fun hasTwentyDistinctPalettesAndFortySchemesWithWcagContrast() {
        assertEquals(20, AppPalettes.size)
        assertEquals(20, AppPalettes.map { it.id }.toSet().size)
        assertEquals(DEFAULT_PALETTE_ID, paletteById("unknown").id)

        for (palette in AppPalettes) {
            val dark = palette.dark.toDarkScheme()
            val light = palette.light.toLightScheme()

            for ((variant, scheme) in listOf("dark" to dark, "light" to light)) {
                val rSurface = contrastRatio(scheme.onSurface, scheme.surface)
                assertTrue("${palette.id} ($variant) onSurface/surface contrast $rSurface < 4.5", rSurface >= 4.5f)

                val rPrimary = contrastRatio(scheme.onPrimary, scheme.primary)
                assertTrue("${palette.id} ($variant) onPrimary/primary contrast $rPrimary < 4.5", rPrimary >= 4.5f)

                val rPrimarySurface = contrastRatio(scheme.primary, scheme.surface)
                assertTrue("${palette.id} ($variant) primary/surface contrast $rPrimarySurface < 4.5", rPrimarySurface >= 4.5f)

                val rVariant = contrastRatio(scheme.onSurfaceVariant, scheme.surfaceContainerHigh)
                assertTrue("${palette.id} ($variant) onSurfaceVariant/surfaceContainerHigh contrast $rVariant < 4.5", rVariant >= 4.5f)

                val rContainer = contrastRatio(scheme.onPrimaryContainer, scheme.primaryContainer)
                assertTrue("${palette.id} ($variant) onPrimaryContainer/primaryContainer contrast $rContainer < 4.5", rContainer >= 4.5f)
            }
        }
    }
}
