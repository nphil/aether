package net.nateshome.thermal

import net.nateshome.thermal.data.TempUnit
import org.junit.Assert.assertEquals
import org.junit.Test

class TempUnitTest {

    @Test
    fun convertsAndFormatsTemperaturesAccurately() {
        assertEquals(25.0f, TempUnit.C.convert(25.0f), 0.001f)
        assertEquals(77.0f, TempUnit.F.convert(25.0f), 0.001f)
        assertEquals(298.15f, TempUnit.K.convert(25.0f), 0.01f)

        assertEquals("25.0°C", TempUnit.C.format(25.0f, 1))
        assertEquals("77.0°F", TempUnit.F.format(25.0f, 1))
        assertEquals("298.15K", TempUnit.K.format(25.0f, 2))
        assertEquals("+9.0°F", TempUnit.F.formatDelta(5.0f, 1))
        assertEquals("-2.5°C", TempUnit.C.formatDelta(-2.5f, 1))
    }
}
