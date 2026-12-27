package app.olauncher.reducers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReelCounterTrackerTest {
    @Test
    fun `counts paged reels including fast skipped indices and ignores revisits`() {
        val t = ReelProgressionTracker()
        val pkg = "com.instagram.android"
        // First reel arrives without prior scroll event
        assertEquals(1, t.onPagedObservation(pkg, "@alice\nfunny cat", null, nowUptimeMs = 1000))
        // Pager scrolls to index 1; read during settle window is ignored
        t.recordPagerScroll(pkg, 1, uptimeMs = 1200)
        assertEquals(0, t.onPagedObservation(pkg, "@bob\ncooking", null, nowUptimeMs = 1250))
        // After settle delay -> counts index 1
        assertEquals(1, t.onPagedObservation(pkg, "@bob\ncooking", null, nowUptimeMs = 1400))
        // Fast swipe jumps from index 1 -> 4 (passes 2, 3, lands on 4 => 3 newly counted)
        t.recordPagerScroll(pkg, 4, uptimeMs = 1600)
        assertEquals(3, t.onPagedObservation(pkg, "@dave\ntravel", null, nowUptimeMs = 1800))
        // Revisit index 1 -> already seen, 0 counted
        t.recordPagerScroll(pkg, 1, uptimeMs = 2000)
        assertEquals(0, t.onPagedObservation(pkg, "@bob\ncooking", null, nowUptimeMs = 2200))
    }

    @Test
    fun `youtube row index restarts session cleanly on large back jump`() {
        val t = ReelProgressionTracker()
        val pkg = "com.google.android.youtube"
        assertEquals(1, t.onPagedObservation(pkg, "ChannelA\nhello", explicitPosition = 20, nowUptimeMs = 1000))
        assertEquals(0, t.onPagedObservation(pkg, "ChannelA\nhello updated", explicitPosition = 20, nowUptimeMs = 1200))
        assertEquals(1, t.onPagedObservation(pkg, "ChannelB\nnext", explicitPosition = 21, nowUptimeMs = 1500))
        // Jump back > 10 rows starts a fresh feed session and counts row 0
        assertEquals(1, t.onPagedObservation(pkg, "ChannelZ\nfresh", explicitPosition = 0, nowUptimeMs = 2000))
    }

    @Test
    fun `word overlap ignores minor counter jitter and detects new reel text`() {
        val t = ReelProgressionTracker()
        assertFalse(
            t.isSubstantialTextChange(
                "one two three four five six seven eight nine ten eleven",
                "one two three four five six seven eight nine ten twelve",
            )
        )
        assertTrue(t.isSubstantialTextChange("completely different video caption", "first reel about pasta"))
    }

    @Test
    fun `reel counter defaults and checkpoint visibility match curbox`() {
        val defaults = ReelBlockerConfig()
        assertEquals(96, defaults.counterTextSizeSp)
        assertEquals(0, defaults.counterBgOpacity)
        assertEquals(80, defaults.counterTextOpacity)
        assertEquals(10, defaults.checkpointInterval)
        assertEquals(0.5f, defaults.counterPositionX)
        assertEquals(0.3f, defaults.counterPositionY)
        assertTrue(defaults.shouldShowCounterAt(0))
        assertTrue(defaults.shouldShowCounterAt(3))

        val cp = defaults.copy(checkpointsOnly = true, checkpointInterval = 10)
        assertFalse(cp.shouldShowCounterAt(0))
        assertFalse(cp.shouldShowCounterAt(7))
        assertTrue(cp.shouldShowCounterAt(10))
        assertTrue(cp.shouldShowCounterAt(20))

        // Out-of-range intervals clamp safely to 2..100
        assertTrue(defaults.copy(checkpointsOnly = true, checkpointInterval = 0).shouldShowCounterAt(2))
        assertFalse(defaults.copy(checkpointsOnly = true, checkpointInterval = 0).shouldShowCounterAt(1))
    }

    @Test
    fun `ui hider cutout splits feed around mini player and clamps bounds`() {
        val rects = UiHiderEngine.buildCutoutRects(
            keyPrefix = "yt_feed",
            outerLeft = 0, outerTop = 100, outerRight = 1080, outerBottom = 2000,
            holeLeft = 100, holeTop = 1500, holeRight = 980, holeBottom = 1800,
        )
        assertEquals(4, rects.size)
        assertEquals(UiHiderRect("yt_feed:top", 0, 100, 1080, 1500), rects[0])
        assertEquals(UiHiderRect("yt_feed:left", 0, 1500, 100, 1800), rects[1])
        assertEquals(UiHiderRect("yt_feed:right", 980, 1500, 1080, 1800), rects[2])
        assertEquals(UiHiderRect("yt_feed:bottom", 0, 1800, 1080, 2000), rects[3])

        // Full-width hole drops zero-width left/right strips cleanly
        val fullWidth = UiHiderEngine.buildCutoutRects("yt_feed", 0, 0, 1080, 1000, -50, 400, 1200, 600)
        assertEquals(2, fullWidth.size)
    }

    @Test
    fun `mindful message formatter renders curbox live placeholders and defaults`() {
        val cfg = MindfulMessageConfig()
        assertEquals(14, cfg.textSizeSp)
        assertEquals(37, cfg.bgOpacity)
        assertEquals(0.5f, cfg.positionX)
        assertEquals(0.05f, cfg.positionY)

        val out = MindfulMessageFormatter.format(
            template = "{app_name}|{app}|{app_usage_today}|{time_today}|{screentime_today}|{live_session_duration}|{reels_today}",
            appName = "Instagram",
            appUsageTodayMs = 24 * 60_000L,
            screenTimeTodayMs = 134 * 60_000L,
            liveSessionMs = 78_000L,
            reelsToday = 12,
        )
        assertEquals("Instagram|Instagram|24m|24m|2h 14m|1m 18s|12", out)
    }
}

