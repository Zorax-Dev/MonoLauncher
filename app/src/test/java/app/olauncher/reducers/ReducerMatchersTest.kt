package app.olauncher.reducers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.util.Calendar
import kotlin.random.Random

class ReducerMatchersTest {

    @Test
    fun scheduleMatcherHandlesSameDayAndOvernightWindows() {
        val daytime = TimeWindow(9 * 60, 17 * 60)
        assertTrue(ScheduleMatcher.isWithinWindow(9 * 60, daytime))
        assertTrue(ScheduleMatcher.isWithinWindow(12 * 60, daytime))
        assertFalse(ScheduleMatcher.isWithinWindow(17 * 60, daytime))
        assertFalse(ScheduleMatcher.isWithinWindow(8 * 60 + 59, daytime))

        val overnight = TimeWindow(22 * 60, 7 * 60)
        assertTrue(ScheduleMatcher.isWithinWindow(22 * 60, overnight))
        assertTrue(ScheduleMatcher.isWithinWindow(2 * 60, overnight))
        assertFalse(ScheduleMatcher.isWithinWindow(7 * 60, overnight))
        assertFalse(ScheduleMatcher.isWithinWindow(15 * 60, overnight))
    }

    @Test
    fun scheduleMatcherParsesAndComputesNextDelivery() {
        val parsed = ScheduleMatcher.parseTimeList("21:00, 09:00; 13:30, bad, 25:00")
        assertEquals(listOf(9 * 60, 13 * 60 + 30, 21 * 60), parsed)

        val cal = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 26, 10, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val next = ScheduleMatcher.nextDeliveryAtMs(cal.timeInMillis, parsed)
        assertNotNull(next)
        val nextCal = Calendar.getInstance().apply { timeInMillis = next!! }
        assertEquals(13, nextCal.get(Calendar.HOUR_OF_DAY))
        assertEquals(30, nextCal.get(Calendar.MINUTE))
    }

    @Test
    fun keywordMatcherMatchesDomainsPathsWildcardsAndWords() {
        val compiled = KeywordMatcher.compile(
            listOf("youtube.com/shorts", "reddit.com", "*.tiktok.com", "/reels", "r:doomscroll")
        )
        assertTrue(compiled.matches("https://www.youtube.com/shorts/abc123"))
        assertFalse(compiled.matches("https://www.youtube.com/watch?v=123"))
        assertTrue(compiled.matches("reddit.com/r/all"))
        assertTrue(compiled.matches("m.tiktok.com"))
        assertTrue(compiled.matches("instagram.com/reels/xyz"))
        assertTrue(compiled.matches("example.com/doomscroll"))
        assertFalse(compiled.matches("wikipedia.org/wiki/Kotlin"))
    }

    @Test
    fun adaptiveMathChallengeCompletesAfterRequiredCorrectAnswers() {
        val challenge = AdaptiveMathChallenge(random = Random(42), requiredAnswers = 2, startingDifficulty = 2)
        val firstWrong = challenge.submit(challenge.currentProblem.answer.add(BigDecimal.ONE))
        assertFalse(firstWrong.correct)
        assertFalse(firstWrong.complete)
        assertEquals(1, challenge.difficulty)

        val r1 = challenge.submit(challenge.currentProblem.answer)
        assertTrue(r1.correct)
        assertFalse(r1.complete)
        assertEquals(1, r1.solvedCount)

        val r2 = challenge.submit(challenge.currentProblem.answer)
        assertTrue(r2.correct)
        assertTrue(r2.complete)
        assertEquals(2, r2.solvedCount)
    }

    @Test
    fun usageFormatterFormatsDurationsAndDrops() {
        assertEquals("2h 15m", UsageFormatter.formatDuration((135 * 60_000L)))
        assertEquals("45m", UsageFormatter.formatDuration(45 * 60_000L))
        assertEquals("30s", UsageFormatter.formatDuration(30_000L))
        assertEquals(null, UsageFormatter.averageDrop(listOf(CravingRecord(1, 8, 3))))
        assertEquals(
            4,
            UsageFormatter.averageDrop(
                listOf(
                    CravingRecord(1, 8, 4),
                    CravingRecord(2, 7, 3),
                    CravingRecord(3, 9, 5),
                )
            )
        )
    }
}

