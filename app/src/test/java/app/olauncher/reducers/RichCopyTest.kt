package app.olauncher.reducers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RichCopyTest {
    @Test
    fun parsesBoldChipsAndBulletsCleanly() {
        val lines = MonoUi.parseRichLines("• **Zero data** stays on `MonoLauncher`.\nPlain line")
        assertEquals(2, lines.size)
        assertTrue(lines[0].isBullet)
        assertEquals("• Zero data stays on \u00A0MonoLauncher\u00A0.", lines[0].text)
        assertEquals(2, lines[0].spans.size)
        assertFalse(lines[0].spans[0].isChip)
        assertTrue(lines[0].spans[1].isChip)
        assertEquals("Zero data", lines[0].text.substring(lines[0].spans[0].start, lines[0].spans[0].end))
        assertFalse(lines[1].isBullet)
        assertTrue(lines[1].spans.isEmpty())
    }

    @Test
    fun matchesAppQueryByLabelOrPackageIgnoringCase() {
        assertTrue(MonoUi.matchesAppQuery("com.instagram.android", "Instagram", ""))
        assertTrue(MonoUi.matchesAppQuery("com.instagram.android", "Instagram", "  INSTA "))
        assertTrue(MonoUi.matchesAppQuery("com.google.android.youtube", "YouTube", "google.android"))
        assertFalse(MonoUi.matchesAppQuery("com.whatsapp", "WhatsApp", "telegram"))
    }
}

