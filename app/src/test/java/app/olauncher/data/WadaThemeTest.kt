package app.olauncher.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WadaThemeTest {
    @Test
    fun `contains over twelve unique themes with valid 2 to 4 color hex swatches`() {
        val hexRegex = Regex("^#[0-9a-fA-F]{6}$")
        assertTrue("Expected >12 themes, got ${WadaTheme.all.size}", WadaTheme.all.size > 12)
        assertEquals(WadaTheme.all.size, WadaTheme.all.map { it.id }.toSet().size)
        WadaTheme.all.forEach { t ->
            assertTrue("Theme ${t.id} swatch count ${t.swatches.size}", t.swatches.size in 2..4)
            t.swatches.forEach { hex ->
                assertTrue("Invalid swatch $hex in ${t.id}", hexRegex.matches(hex))
            }
            assertTrue("Invalid bgHex ${t.bgHex} in ${t.id}", hexRegex.matches(t.bgHex))
            assertTrue("Invalid fgHex ${t.fgHex} in ${t.id}", hexRegex.matches(t.fgHex))
            assertTrue("Invalid accentHex ${t.accentHex} in ${t.id}", hexRegex.matches(t.accentHex))
            assertNotNull(WadaTheme.find(t.id))
        }
    }
}

