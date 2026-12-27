// Portions adapted from curbox-android (GPL-3.0-or-later) for offline use in MonoLauncher.
package app.olauncher.reducers

data class TimeWindow(
    val startMinutes: Int = 22 * 60,
    val endMinutes: Int = 7 * 60,
)

enum class UnlockMethod {
    STRICT,
    WAIT_TIMER,
    TYPE_SENTENCE,
    MATH_CHALLENGE,
    WRITE_INTENT,
}

enum class FocusBlockMode {
    BLOCK_SELECTED,
    BLOCK_ALL_EXCEPT,
}

enum class NudgeIntensity(
    val sessionMinutes: Int,
    val reelStreak: Int,
    val opensPerHour: Int,
    val dailyCap: Int,
    val gapMinutes: Int,
) {
    CHILL(30, 40, 10, 4, 30),
    BALANCED(20, 25, 7, 6, 20),
    STRICT(12, 15, 5, 10, 10),
}

data class AppBlockerConfig(
    val enabled: Boolean = false,
    val packages: Set<String> = emptySet(),
    val dailyLimitMinutes: Int = 0, // 0 = block whenever schedule is active
    val scheduleEnabled: Boolean = false,
    val schedule: TimeWindow = TimeWindow(9 * 60, 21 * 60),
    val unlockMethod: UnlockMethod = UnlockMethod.WAIT_TIMER,
    val waitSeconds: Int = 15,
    val unlockDurationMinutes: Int = 5,
    val unlockSentence: String = "I am choosing to open this app intentionally.",
    val maxUnlocksPerHour: Int = 0, // 0 = unlimited
)

data class ReelBlockerConfig(
    val enabled: Boolean = false,
    val blockReels: Boolean = true,
    val counterOverlay: Boolean = false,
    val dailyReelLimit: Int = 0, // 0 = block immediately when blockReels is true
    val allowInstagramDmReels: Boolean = true,
    val excludedPackages: Set<String> = emptySet(),
    val unlockMethod: UnlockMethod = UnlockMethod.WAIT_TIMER,
    val waitSeconds: Int = 15,
    val unlockDurationMinutes: Int = 5,
    val checkpointsOnly: Boolean = false,
    val checkpointInterval: Int = 10,
    val counterTextSizeSp: Int = 96,
    val counterTextOpacity: Int = 80,
    val counterTextColor: String = "#FFFFFF",
    val counterBgColor: String = "#000000",
    val counterBgOpacity: Int = 0,
    val counterPositionX: Float = 0.5f,
    val counterPositionY: Float = 0.3f,
) {
    fun shouldShowCounterAt(reelCount: Int): Boolean {
        if (!checkpointsOnly) return true
        val interval = checkpointInterval.coerceIn(2, 100)
        return reelCount > 0 && reelCount % interval == 0
    }
}

data class KeywordBlockerConfig(
    val enabled: Boolean = false,
    val keywords: List<String> = emptyList(),
    val unlockMethod: UnlockMethod = UnlockMethod.WAIT_TIMER,
    val waitSeconds: Int = 15,
    val unlockDurationMinutes: Int = 5,
)

data class FocusConfig(
    val active: Boolean = false,
    val blockMode: FocusBlockMode = FocusBlockMode.BLOCK_SELECTED,
    val packages: Set<String> = emptySet(),
    val durationMinutes: Int = 25,
    val pomodoroEnabled: Boolean = false,
    val breakMinutes: Int = 5,
    val totalRounds: Int = 4,
    val currentRound: Int = 1,
    val inBreak: Boolean = false,
    val autoDnd: Boolean = false,
    val endsAtMs: Long = 0L,
)

data class GrayscaleConfig(
    val enabled: Boolean = false,
    val packages: Set<String> = emptySet(),
    val scheduleEnabled: Boolean = false,
    val schedule: TimeWindow = TimeWindow(21 * 60, 7 * 60),
)

data class MindfulMessageConfig(
    val enabled: Boolean = false,
    val packages: Set<String> = emptySet(),
    val template: String = "Is this really important?\nApp Usage: {app_usage_today}\nScreen Time: {screentime_today}\nSession: {live_session_duration}",
    val textSizeSp: Int = 14,
    val textColor: String = "#FFFFFF",
    val textOpacity: Int = 100,
    val bgColor: String = "#000000",
    val bgOpacity: Int = 37,
    val positionX: Float = 0.5f,
    val positionY: Float = 0.05f,
)

data class UiHiderConfig(
    val enabled: Boolean = false,
    val enabledPresetIds: Set<String> = emptySet(),
)

/** Formats curbox-style live placeholders in Mindful Messages (pure JVM). */
object MindfulMessageFormatter {
    data class Token(val token: String, val label: String, val sample: String)

    val TOKENS: List<Token> = listOf(
        Token("{app_name}", "App name", "Instagram"),
        Token("{app_usage_today}", "App usage today", "24m"),
        Token("{screentime_today}", "Screen time today", "2h 14m"),
        Token("{live_session_duration}", "Live session timer", "1m 18s"),
        Token("{reels_today}", "Short videos today", "12"),
    )

    fun formatDurationLive(ms: Long): String {
        val totalSec = (ms.coerceAtLeast(0L) / 1000L)
        val hours = totalSec / 3600L
        val mins = (totalSec % 3600L) / 60L
        val secs = totalSec % 60L
        return when {
            hours > 0 -> "${hours}h ${mins}m ${secs}s"
            mins > 0 -> "${mins}m ${secs}s"
            else -> "${secs}s"
        }
    }

    fun format(
        template: String,
        appName: String,
        appUsageTodayMs: Long,
        screenTimeTodayMs: Long,
        liveSessionMs: Long,
        reelsToday: Int,
    ): String {
        val appUsage = UsageFormatter.formatDuration(appUsageTodayMs)
        val screenTime = UsageFormatter.formatDuration(screenTimeTodayMs)
        val live = formatDurationLive(liveSessionMs)
        val reels = reelsToday.toString()
        return template
            .replace("{app_name}", appName)
            .replace("{app}", appName)
            .replace("{app_usage_today}", appUsage)
            .replace("{time_today}", appUsage)
            .replace("{screentime_today}", screenTime)
            .replace("{live_session_duration}", live)
            .replace("{reels_today}", reels)
    }
}

data class AutoDndConfig(
    val enabled: Boolean = false,
    val schedule: TimeWindow = TimeWindow(22 * 60, 7 * 60),
)

data class ScheduledNotifsConfig(
    val enabled: Boolean = false,
    val deliveryMinutes: List<Int> = listOf(9 * 60, 13 * 60, 18 * 60, 21 * 60),
    val allowedPackages: Set<String> = emptySet(),
    val allowPriorityConversations: Boolean = true,
)

data class NudgesConfig(
    val enabled: Boolean = false,
    val intensity: NudgeIntensity = NudgeIntensity.BALANCED,
    val lateNightEnabled: Boolean = true,
    val bedtimeMinutes: Int = 23 * 60,
    val reason: String = "",
)

data class SipStretchConfig(
    val enabled: Boolean = false,
    val packages: Set<String> = emptySet(),
    val usageMinutes: Int = 30,
    val breakMinutes: Int = 3,
    val breakEndsAtMs: Long = 0L,
)

data class ReducerState(
    val appBlocker: AppBlockerConfig = AppBlockerConfig(),
    val reelBlocker: ReelBlockerConfig = ReelBlockerConfig(),
    val keywordBlocker: KeywordBlockerConfig = KeywordBlockerConfig(),
    val focus: FocusConfig = FocusConfig(),
    val grayscale: GrayscaleConfig = GrayscaleConfig(),
    val mindfulMessage: MindfulMessageConfig = MindfulMessageConfig(),
    val uiHider: UiHiderConfig = UiHiderConfig(),
    val autoDnd: AutoDndConfig = AutoDndConfig(),
    val scheduledNotifs: ScheduledNotifsConfig = ScheduledNotifsConfig(),
    val nudges: NudgesConfig = NudgesConfig(),
    val sipStretch: SipStretchConfig = SipStretchConfig(),
    val usageArtId: String = "", // "" = Auto (changes design automatically)
    val usageArtMotion: String = "auto", // auto, on, off
    val usageIgnoredPackages: Set<String> = emptySet(),
) {
    fun hasAnyAccessibilityReducer(nowMs: Long = System.currentTimeMillis()): Boolean =
        appBlocker.enabled ||
            (reelBlocker.enabled && (reelBlocker.blockReels || reelBlocker.counterOverlay)) ||
            keywordBlocker.enabled ||
            (focus.active && focus.endsAtMs > nowMs) ||
            grayscale.enabled ||
            mindfulMessage.enabled ||
            (uiHider.enabled && uiHider.enabledPresetIds.isNotEmpty()) ||
            autoDnd.enabled ||
            nudges.enabled ||
            sipStretch.enabled
}

data class BlockEvent(
    val timestampMs: Long,
    val source: String, // app, reel, website, focus, intent
    val target: String,
    val detail: String = "",
)

data class CravingRecord(
    val timestampMs: Long,
    val ratingBefore: Int,
    val ratingAfter: Int,
)

data class AppUsageRow(
    val packageName: String,
    val label: String,
    val durationMs: Long,
)

data class DayUsageBucket(
    val dayOffset: Int, // 0 = today, 6 = 6 days ago
    val label: String,
    val totalMs: Long,
    val apps: List<AppUsageRow>,
)

object ReducerConstants {
    const val SOURCE_APP = "app"
    const val SOURCE_REEL = "reel"
    const val SOURCE_WEBSITE = "website"
    const val SOURCE_FOCUS = "focus"
    const val SOURCE_INTENT = "intent"

    val URL_BAR_ID_MAP: Map<String, String> = mapOf(
        "app.vanadium.browser" to "app.vanadium.browser:id/url_bar",
        "com.android.chrome" to "com.android.chrome:id/url_bar",
        "com.brave.browser" to "com.brave.browser:id/url_bar",
        "com.opera.browser" to "com.opera.browser:id/url_field",
        "com.vivaldi.browser" to "com.vivaldi.browser:id/url_bar",
        "foundation.e.browser" to "foundation.e.browser:id/url_bar",
        "io.github.jqssun.helium" to "io.github.jqssun.helium:id/url_bar",
        "org.barebrowser" to "org.barebrowser:id/url_bar",
        "org.calyxos.chromium" to "org.calyxos.chromium:id/url_bar",
        "org.cromite.cromite" to "org.cromite.cromite:id/url_bar",
        "io.dioide.aerium" to "io.dioide.aerium:id/url_bar",
        "io.github.forkmaintainers.iceraven" to "ADDRESSBAR_URL_BOX",
        "net.waterfox.android.release" to "ADDRESSBAR_URL_BOX",
        "org.ironfoxoss.ironfox" to "ADDRESSBAR_URL_BOX",
        "org.mozilla.fennec_fdroid" to "ADDRESSBAR_URL_BOX",
        "org.mozilla.firefox" to "ADDRESSBAR_URL_BOX",
        "org.mozilla.focus" to "org.mozilla.focus:id/mozac_browser_toolbar_url_view",
    )

    val REEL_PACKAGES: Set<String> = setOf(
        "com.instagram.android",
        "com.instagram.lite",
        "com.myinsta.android",
        "com.google.android.youtube",
        "app.revanced.android.youtube",
        "app.morphe.android.youtube",
        "com.facebook.katana",
        "com.snapchat.android",
        "com.zhiliaoapp.musically",
    )
}

