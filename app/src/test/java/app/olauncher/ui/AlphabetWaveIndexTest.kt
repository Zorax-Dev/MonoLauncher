package app.olauncher.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AlphabetWaveIndexTest {

    @Test
    fun alphabetBucketGroupsDigitsAndSymbolsUnderHash() {
        assertEquals('#', alphabetBucket("1Password"))
        assertEquals('C', alphabetBucket("  camera"))
        assertNull(alphabetBucket("   "))
    }

    @Test
    fun buildAlphabetSectionsTracksHeaderPositionsAndApps() {
        val markers = listOf(
            'H' to "#",
            'A' to "1Password",
            'H' to "C",
            'A' to "Calculator",
            'A' to "Camera",
            'X' to "",
            'H' to "M",
            'A' to "Messages",
        )
        assertEquals(
            listOf(
                AlphabetSection('#', 0, listOf("1Password")),
                AlphabetSection('C', 2, listOf("Calculator", "Camera")),
                AlphabetSection('M', 6, listOf("Messages")),
            ),
            buildAlphabetSections(markers),
        )
    }

    @Test
    fun emptyMarkersProduceNoSections() {
        assertEquals(emptyList<AlphabetSection>(), buildAlphabetSections(emptyList()))
    }
}
