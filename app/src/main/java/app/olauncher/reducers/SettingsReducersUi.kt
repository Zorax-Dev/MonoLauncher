// Adapted from curbox-android's ReducersFragment & sub-settings hierarchy (GPL-3.0-or-later).
package app.olauncher.reducers

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.text.TextUtils
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.PathInterpolator
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.ImageViewCompat
import androidx.fragment.app.FragmentActivity
import app.olauncher.R
import app.olauncher.helper.createDialog
import app.olauncher.helper.createPaperInfoDialog
import app.olauncher.helper.getColorFromAttr
import app.olauncher.helper.isEinkDisplay
import app.olauncher.helper.isSystemAnimationsDisabled
import app.olauncher.helper.usageStats.EventLogWrapper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Curbox-style Reducers hub matching reducers-tab.mp4:
 * - Individual spacious rounded cards with 48dp rounded-square icon badges & authentic vector icons
 * - Higher-emphasis icon badges for Focus Boundaries; calm tonal badges for Mindful Nudges & lower sections
 * - Smooth animated collapsible sections (Self awareness, Reducer logs)
 * - Every card slides smoothly into its own dedicated settings sub-page (including segmented Nudges UI)
 */
class SettingsReducersUi(
    private val context: Context,
    private val activity: FragmentActivity,
    private val scope: CoroutineScope,
    private val showDialog: (app.olauncher.helper.OlDialog) -> Unit,
    private val reducersContainer: LinearLayout,
    private val onPushDetail: (title: String, render: (LinearLayout) -> Unit) -> Unit,
) {
    private var awarenessExpanded = false
    private var logsExpanded = false
    private var mindfulLookExpanded = false
    private var reelWeekOffset = 0
    private var positionScrim: View? = null
    private var lastHubStateVersion = -1
    private var lastHubThemeId: String? = null

    fun dismissOverlay() {
        val scrim = positionScrim ?: return
        positionScrim = null
        scrim.animate().cancel()
        (activity.window.decorView as? FrameLayout)?.removeView(scrim)
    }

    private val theme get() = app.olauncher.data.WadaTheme.active(context)
    private val isDark get() = theme.isDark
    private val fg get() = theme.fg
    private val fgMuted get() = theme.fgMuted
    private val inverse get() = theme.inverse
    private val animate get() = !context.isEinkDisplay() && !context.isSystemAnimationsDisabled()
    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).toInt()
    private fun cardDrawable(): GradientDrawable = GradientDrawable().apply {
        cornerRadius = dp(18).toFloat()
        setColor(theme.card)
        setStroke(1, theme.border)
    }

    private fun badgeBg(highEmphasis: Boolean): Int =
        if (highEmphasis) theme.badgeStrong else theme.badgeSubtle

    private fun badgeIconTint(highEmphasis: Boolean): Int =
        if (highEmphasis) theme.badgeStrongIcon else theme.badgeSubtleIcon

    private fun requireKeys(keys: List<ReducerKey>, onAllGranted: () -> Unit) {
        val missing = ReducerPermissions.missingKeys(context, keys)
        if (missing.isEmpty()) {
            onAllGranted()
            return
        }
        val first = missing.first()
        MonoUi.showMessageSheet(
            context = context,
            title = context.getString(first.titleRes),
            body = context.getString(first.messageRes),
            eyebrow = context.getString(R.string.eyebrow_permission),
            actionLabel = context.getString(R.string.perm_grant_action),
            cancelLabel = context.getString(R.string.not_now),
            onAction = { ReducerPermissions.openPermission(activity, first) },
        )
    }

    private fun update(transform: (ReducerState) -> ReducerState) {
        ReducerStore.update(context, transform)
        ReducerEngine.applyStateFromUi(context)
    }

    private val categoryHelp: Map<String, String> = mapOf(
        "Apps and Websites" to "Blocks selected **apps**, **websites**, and **keywords** inside browsers when you hit a limit or during scheduled hours.\n\n• **How to use:** Open `App Blocker` or `Website Rules`, enable it, pick targets, and set an unlock friction.\n• **Requires:** `Accessibility` (plus `Usage access` for daily limits).",
        "App Blocker" to "Pauses distracting **apps** once you hit a daily time limit or during scheduled hours.\n\n• **How to use:** Toggle on, select apps, optionally set a daily limit (`0` blocks immediately), and pick an unlock method.\n• **Requires:** `Accessibility` (plus `Usage access` for daily limits).",
        "Website Rules" to "Watches browser address bars for blocked **domains** or **keywords** locally on this device.\n\n• **How to use:** Toggle on and add one keyword or domain per line. No URLs ever leave your phone.\n• **Requires:** `Accessibility`.",
        "Short-Form Video" to "Detects and pauses **Reels**, **Shorts**, and **Spotlight** inside Instagram, YouTube, and Snapchat while keeping normal chats usable.\n\n• **How to use:** Enable blocking, set a daily video limit (`0` blocks immediately), and optionally allow Instagram DM reels.\n• **Requires:** `Accessibility`.",
        "Focus Mode" to "Locks distracting apps for a **timed focus session** or repeating **Pomodoro** work/break rounds.\n\n• **How to use:** Choose block mode (selected apps or allow-only list), set duration and rounds, then tap **Start focus**.\n• **Requires:** `Accessibility` (optional `DND` & `Notifications`).",
        "UI Hider" to "Covers **For You feeds**, **Explore grids**, **below-video recommendations**, and **Stories** using solid local overlays.\n\n• **How to use:** Toggle any app rule on — UI Hider activates automatically and keeps search, DMs, and Following tabs usable.\n• **Requires:** `Accessibility`.",
        "Video Counter" to "Counts every **Reel**, **Short**, and **Spotlight** video you scroll past locally on your phone.\n\n• **How to use:** Enable the floating overlay, adjust size and opacity, or switch on **checkpoints only** for periodic nudges. Tap **Set counter position** to drag it where you want.\n• **Requires:** `Accessibility`.",
        "Mindful Messages" to "Floats a calm **custom reminder** over chosen apps with live stats like today's app time, screen time, and session timer.\n\n• **How to use:** Turn on, pick target apps, edit your message using **Add live info**, and drag it to your preferred spot.\n• **Requires:** `Accessibility`.",
        "Scheduled Alerts" to "Bundles non-urgent notifications into calm **scheduled digests** so your phone stops interrupting you all day.\n\n• **How to use:** Enable, pick your daily delivery times, and optionally exempt urgent apps. Notification contents are **never read or saved**.\n• **Requires:** `Notification access`.",
        "Auto DND" to "Automatically turns on Android **Do Not Disturb** during your chosen sleep, study, or quiet hours.\n\n• **How to use:** Toggle on and set your start/end window. MonoLauncher only switches DND back off if it turned it on.\n• **Requires:** `Do Not Disturb` access.",
        "Grayscale Filter" to "Applies a soft **desaturating tint overlay** over selected apps or during bedtime hours to make bright feeds less tempting.\n\n• **How to use:** Enable, choose specific apps (or leave empty with a schedule), and adjust your window.\n• **Requires:** `Accessibility`.",
        "Nudges" to "Sends gentle local alerts when you stay on a **long sitting**, **reel streak**, or **frequent app-open loop**.\n\n• **How to use:** Pick `Chill`, `Balanced`, or `Strict` intensity — nudges stay quiet once you hit your daily cap.\n• **Requires:** `Notifications`.",
        "Sip & Stretch" to "Tracks active phone time and prompts a short **screen break** so you can hydrate, blink, and stretch.\n\n• **How to use:** Enable and pick how many minutes of screen use trigger your break timer.\n• **Requires:** `Accessibility`.",
        "Intent log" to "Shows the **reasons you wrote** before unlocking a paused app.\n\n• **How to use:** Enable **Write intent** as an unlock method inside `Apps and Websites`, then review entries here anytime.",
        "Block log" to "Local timeline of every time an **app**, **site**, or **reel** was paused by your rules.\n\n• **Privacy:** Stored strictly on your device and never uploaded.",
        "Analytics" to "Summarizes **7-day trends** across blocked attempts, short videos watched, focus minutes, and urge drops.\n\n• **How to use:** Open anytime to spot peak distraction hours.",
        "Access keys" to "Shows which local **Android permissions** each Reducer needs.\n\n• **Privacy:** Every permission stays strictly on your device — MonoLauncher has **no internet permission**.",
    )

    fun hasHelpFor(title: String): Boolean = title in categoryHelp

    fun showHelpFor(title: String) {
        val body = categoryHelp[title] ?: return
        showDialog(context.createPaperInfoDialog(title = title, body = body, eyebrow = "Guide"))
    }

    // MAIN REDUCERS HUB (exact card rhythm & icons from reducers-tab.mp4)

    fun renderHubIfNeeded() {
        val curThemeId = theme.id
        if (reducersContainer.childCount > 0 &&
            lastHubStateVersion == ReducerStore.stateVersion &&
            lastHubThemeId == curThemeId
        ) return
        renderHub()
    }

    fun renderHub() {
        val s = ReducerStore.get(context)
        lastHubStateVersion = ReducerStore.stateVersion
        lastHubThemeId = theme.id
        reducersContainer.removeAllViews()

        // Top section header: Focus Boundaries + "?" help button (matches ui1/ui2/ui3 uppercase tracked rhythm)
        val topHeader = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(2), dp(0), dp(4))
        }
        topHeader.addView(TextView(context).apply {
            text = "FOCUS BOUNDARIES"
            setTextColor(fgMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            letterSpacing = 0.08f
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        topHeader.addView(helpCircleButton("About Reducers") {
            showDialog(context.createPaperInfoDialog(
                title = "Reducers",
                eyebrow = "Overview",
                body = "Optional tools that pause distractions before they pull you in.\n\n• **Focus Boundaries** block apps, sites, reels, and distracting feeds.\n• **Mindful Nudges** add gentle timers, reminders, grayscale, and DND.\n• Tap any **`?`** icon on a card to learn how it works.\n\nAll processing stays **on this device**. Nothing leaves your phone.",
            ))
        })
        reducersContainer.addView(topHeader)

        // Focus Boundaries cards (high-emphasis tonal badges like detail_1.png!)
        reducersContainer.addView(reducerCard(
            iconRes = R.drawable.ic_app_blocker_aesthetic,
            highEmphasis = true,
            title = "Apps and Websites",
            subtitle = if (s.appBlocker.enabled || s.keywordBlocker.enabled) {
                "${s.appBlocker.packages.size} apps · ${s.keywordBlocker.keywords.size} web rules"
            } else "Limit apps and websites",
            active = s.appBlocker.enabled || s.keywordBlocker.enabled,
            onClick = { onPushDetail("Apps and Websites", ::renderAppsAndWebsitesPage) }
        ))
        reducersContainer.addView(reducerCard(
            iconRes = R.drawable.ic_block_aesthetic,
            highEmphasis = true,
            title = "Short-Form Video",
            subtitle = if (s.reelBlocker.enabled && s.reelBlocker.blockReels) {
                "Blocking active · Today: ${ReducerStore.getTodayReelCount(context)}"
            } else "Hide reels and shorts",
            active = s.reelBlocker.enabled && s.reelBlocker.blockReels,
            onClick = { onPushDetail("Short-Form Video", ::renderReelBlockerPage) }
        ))
        val focusRunning = s.focus.active && s.focus.endsAtMs > System.currentTimeMillis()
        reducersContainer.addView(reducerCard(
            iconRes = R.drawable.ic_timer_aesthetic,
            highEmphasis = true,
            title = "Focus Mode",
            subtitle = if (focusRunning) {
                val left = ((s.focus.endsAtMs - System.currentTimeMillis()) / 60_000L + 1).coerceAtLeast(1)
                "Running · ${left}m left · R${s.focus.currentRound}/${s.focus.totalRounds}"
            } else "Timed deep-work & Pomodoro rounds",
            active = focusRunning,
            onClick = { onPushDetail("Focus Mode", ::renderFocusPage) }
        ))
        val hiderCount = s.uiHider.enabledPresetIds.size
        reducersContainer.addView(reducerCard(
            iconRes = R.drawable.ic_hide,
            highEmphasis = true,
            title = "UI Hider",
            subtitle = if (s.uiHider.enabled && hiderCount > 0) {
                "$hiderCount active feed & tab rules"
            } else "Hide distracting feeds, grids & tabs",
            active = s.uiHider.enabled && hiderCount > 0,
            onClick = { onPushDetail("UI Hider", ::renderUiHiderPage) }
        ))

        // Section: Mindful Nudges (calm muted tonal badges like detail_1.png & detail_2.png!)
        reducersContainer.addView(groupLabel("Mindful Nudges"))
        reducersContainer.addView(reducerCard(
            iconRes = R.drawable.ic_chart_aesthetic,
            highEmphasis = false,
            title = "Short-Form Video Counter",
            subtitle = if (s.reelBlocker.counterOverlay) {
                "Live overlay on · ${ReducerStore.getTodayReelCount(context)} today"
            } else "Count the short videos you watch",
            active = s.reelBlocker.enabled && s.reelBlocker.counterOverlay,
            onClick = { onPushDetail("Video Counter", ::renderReelCounterPage) }
        ))
        reducersContainer.addView(reducerCard(
            iconRes = R.drawable.ic_intent_aesthetic,
            highEmphasis = false,
            title = "Mindful Messages",
            subtitle = if (s.mindfulMessage.enabled) "${s.mindfulMessage.packages.size} apps with live reminder" else "Show gentle reminders on screen",
            active = s.mindfulMessage.enabled,
            onClick = { onPushDetail("Mindful Messages", ::renderMindfulMessagesPage) }
        ))
        reducersContainer.addView(reducerCard(
            iconRes = R.drawable.ic_notifications_outline,
            highEmphasis = false,
            title = "Scheduled Notifications",
            subtitle = if (s.scheduledNotifs.enabled) "${s.scheduledNotifs.deliveryMinutes.size} digests per day" else "Get notifications at set times",
            active = s.scheduledNotifs.enabled,
            onClick = { onPushDetail("Scheduled Alerts", ::renderScheduledNotifsPage) }
        ))
        reducersContainer.addView(reducerCard(
            iconRes = R.drawable.ic_timer_aesthetic,
            highEmphasis = false,
            title = "Auto DND",
            subtitle = if (s.autoDnd.enabled) "Active ${ScheduleMatcher.formatWindow(s.autoDnd.schedule)}" else "Silence your phone at set times",
            active = s.autoDnd.enabled,
            onClick = { onPushDetail("Auto DND", ::renderAutoDndPage) }
        ))
        reducersContainer.addView(reducerCard(
            iconRes = R.drawable.ic_grayscale_aesthetic,
            highEmphasis = false,
            title = "Grayscale Filter",
            subtitle = if (s.grayscale.enabled) "${s.grayscale.packages.size} apps desaturated" else "Make your screen black and white",
            active = s.grayscale.enabled,
            onClick = { onPushDetail("Grayscale Filter", ::renderGrayscalePage) }
        ))

        // Collapsible: Self awareness (smooth expand/collapse + rotating chevron!)
        val awarenessContent = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (awarenessExpanded) View.VISIBLE else View.GONE
            addView(reducerCard(
                iconRes = R.drawable.ic_notifications_outline,
                highEmphasis = false,
                title = "Nudges",
                subtitle = if (s.nudges.enabled) "${s.nudges.intensity.name.lowercase().replaceFirstChar(Char::uppercase)} autopilot pings" else "A heads up when you've been on your phone too long",
                active = s.nudges.enabled,
                onClick = { onPushDetail("Nudges", ::renderNudgesPage) }
            ))
            addView(reducerCard(
                iconRes = R.drawable.ic_water_drop,
                highEmphasis = false,
                title = "Sip & Stretch",
                subtitle = if (s.sipStretch.enabled) "${s.sipStretch.usageMinutes}m use / ${s.sipStretch.breakMinutes}m break" else "Take breaks to drink water and stretch",
                active = s.sipStretch.enabled,
                onClick = { onPushDetail("Sip & Stretch", ::renderSipStretchPage) }
            ))
            val records = ReducerStore.getCravings(context)
            val drop = UsageFormatter.averageDrop(records)
            addView(reducerCard(
                iconRes = R.drawable.ic_waves,
                highEmphasis = false,
                title = "Urge Surfing",
                subtitle = when {
                    drop != null -> "${records.size} sessions · avg −$drop pts"
                    records.isNotEmpty() -> "${records.size} session(s) logged"
                    else -> "Ride out a strong craving"
                },
                active = false,
                onClick = {
                    activity.startActivity(
                        Intent(context, ReducerGuardActivity::class.java)
                            .putExtra(ReducerGuardActivity.EXTRA_MODE, ReducerGuardActivity.MODE_URGE)
                    )
                }
            ))
        }
        reducersContainer.addView(collapsibleSection("Self awareness", awarenessExpanded) { expanded ->
            awarenessExpanded = expanded
            if (animate) TransitionManager.beginDelayedTransition(reducersContainer, AutoTransition().setDuration(220L).setInterpolator(DecelerateInterpolator(1.8f)))
            awarenessContent.visibility = if (expanded) View.VISIBLE else View.GONE
        })
        reducersContainer.addView(awarenessContent)

        // Collapsible: Reducer logs (smooth expand/collapse + rotating chevron!)
        val allEvents = ReducerStore.getBlockEvents(context)
        val intentCount = allEvents.count { it.source == ReducerConstants.SOURCE_INTENT }
        val blockCount = allEvents.size - intentCount
        val logsContent = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (logsExpanded) View.VISIBLE else View.GONE
            addView(reducerCard(
                iconRes = R.drawable.ic_intent_aesthetic,
                highEmphasis = false,
                title = "Intent log",
                subtitle = "$intentCount unlock reasons saved locally",
                active = false,
                onClick = { onPushDetail("Intent log", ::renderIntentLogPage) }
            ))
            addView(reducerCard(
                iconRes = R.drawable.ic_block_aesthetic,
                highEmphasis = false,
                title = "Block log",
                subtitle = "$blockCount blocked events recorded",
                active = false,
                onClick = { onPushDetail("Block log", ::renderBlockLogPage) }
            ))
            addView(reducerCard(
                iconRes = R.drawable.ic_chart_aesthetic,
                highEmphasis = false,
                title = "Advanced analytics",
                subtitle = "See where your time goes over 7 days",
                active = false,
                onClick = { onPushDetail("Analytics", ::renderAnalyticsPage) }
            ))
        }
        reducersContainer.addView(collapsibleSection("Reducer logs", logsExpanded) { expanded ->
            logsExpanded = expanded
            if (animate) TransitionManager.beginDelayedTransition(reducersContainer, AutoTransition().setDuration(220L).setInterpolator(DecelerateInterpolator(1.8f)))
            logsContent.visibility = if (expanded) View.VISIBLE else View.GONE
        })
        reducersContainer.addView(logsContent)

        // Compact Access Keys footer row (clean single-line nav row like Curbox's lower rows!)
        val granted = ReducerKey.entries.count { ReducerPermissions.isGranted(context, it) }
        val totalKeys = ReducerKey.entries.size
        reducersContainer.addView(flatNavRow(
            title = "Access keys",
            trailing = "$granted / $totalKeys granted",
            onClick = { onPushDetail("Access keys", ::renderAccessKeysPage) }
        ))
    }

    // Apps and Websites summary cards (matches Curbox's Videos group card + toggle!)
    private fun renderAppsAndWebsitesPage(host: LinearLayout) {
        val s = ReducerStore.get(context)
        host.removeAllViews()
        host.addView(groupToggleSummaryCard(
            title = "App Blocker",
            meta = "${s.appBlocker.packages.size} Apps · " + if (s.appBlocker.scheduleEnabled) ScheduleMatcher.formatWindow(s.appBlocker.schedule) else "All day, every day",
            status = if (s.appBlocker.enabled) {
                if (s.appBlocker.dailyLimitMinutes > 0) "${s.appBlocker.dailyLimitMinutes}m daily limit active" else "Blocking enabled"
            } else "Off · tap to configure",
            checked = s.appBlocker.enabled,
            onToggle = { want ->
                if (!want) {
                    update { it.copy(appBlocker = it.appBlocker.copy(enabled = false)) }; renderAppsAndWebsitesPage(host)
                } else {
                    val keys = buildList { add(ReducerKey.ACCESSIBILITY); if (s.appBlocker.dailyLimitMinutes > 0) add(ReducerKey.USAGE) }
                    requireKeys(keys) { update { it.copy(appBlocker = it.appBlocker.copy(enabled = true)) }; renderAppsAndWebsitesPage(host) }
                }
            },
            onClick = { onPushDetail("App Blocker", ::renderAppBlockerPage) },
        ))
        host.addView(groupToggleSummaryCard(
            title = "Website & Keyword Rules",
            meta = "${s.keywordBlocker.keywords.size} Rules · Offline browser filter",
            status = if (s.keywordBlocker.enabled) "Active · ${unlockLabel(s.keywordBlocker.unlockMethod)}" else "Off · tap to configure",
            checked = s.keywordBlocker.enabled,
            onToggle = { want ->
                if (!want) {
                    update { it.copy(keywordBlocker = it.keywordBlocker.copy(enabled = false)) }; renderAppsAndWebsitesPage(host)
                } else {
                    requireKeys(listOf(ReducerKey.ACCESSIBILITY)) {
                        update { it.copy(keywordBlocker = it.keywordBlocker.copy(enabled = true)) }; renderAppsAndWebsitesPage(host)
                    }
                }
            },
            onClick = { onPushDetail("Website Rules", ::renderKeywordBlockerPage) },
        ))
        host.addView(noteText("Tap a card to pick apps, domains, active hours, limits, and warning screen friction."))
    }

    // DEDICATED SUB-PAGES

    private fun renderAccessKeysPage(host: LinearLayout) {
        host.removeAllViews()
        host.addView(noteText("Each reducer requests only the keys it needs. Everything runs offline on this device."))
        val c = groupCard()
        ReducerKey.entries.forEachIndexed { i, key ->
            val granted = ReducerPermissions.isGranted(context, key)
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(64); setPadding(dp(20), dp(12), dp(20), dp(12))
                isClickable = true; isFocusable = true
                setOnClickListener { if (!granted) requireKeys(listOf(key)) { renderAccessKeysPage(host) } }
            }
            val textCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(12) }
            }
            textCol.addView(rowTitle(context.getString(key.labelRes)))
            textCol.addView(rowSub(context.getString(key.messageRes).substringBefore('.')))
            row.addView(textCol)
            row.addView(statusPill(if (granted) "GRANTED" else "GRANT", highlighted = !granted))
            c.addView(row)
            if (i < ReducerKey.entries.lastIndex) c.addView(divider())
        }
        host.addView(c)
    }

    // Matches Curbox's Create App Group pill layout!
    private fun renderAppBlockerPage(host: LinearLayout) {
        val s = ReducerStore.get(context).appBlocker
        host.removeAllViews()
        host.addView(masterToggleCard("App Blocker", "Needs Accessibility (+ Usage for daily limits)", s.enabled) { want ->
            if (!want) {
                update { it.copy(appBlocker = it.appBlocker.copy(enabled = false)) }; renderAppBlockerPage(host)
            } else {
                val keys = buildList { add(ReducerKey.ACCESSIBILITY); if (s.dailyLimitMinutes > 0) add(ReducerKey.USAGE) }
                requireKeys(keys) { update { it.copy(appBlocker = it.appBlocker.copy(enabled = true)) }; renderAppBlockerPage(host) }
            }
        })

        host.addView(groupLabel("Apps to block"))
        host.addView(curboxPillButton(R.drawable.ic_app_blocker_aesthetic, "Select Apps (${s.packages.size})") {
            showAppPicker("Blocked apps", s.packages) { pkgs ->
                update { it.copy(appBlocker = it.appBlocker.copy(packages = pkgs)) }; renderAppBlockerPage(host)
            }
        })
        host.addView(curboxPillButton(R.drawable.ic_terminal, "Add websites and keywords") {
            onPushDetail("Website Rules", ::renderKeywordBlockerPage)
        })

        host.addView(groupLabel("Schedule"))
        host.addView(curboxPillButton(
            R.drawable.ic_timer_aesthetic,
            if (s.scheduleEnabled) "Active Hours · ${ScheduleMatcher.formatWindow(s.schedule)}" else "Active Hours",
        ) {
            MonoUi.showChoiceSheet(
                context, "Active Hours",
                listOf("All day, every day", "Set active time window"),
                if (s.scheduleEnabled) 1 else 0,
            ) { idx ->
                if (idx == 0) {
                    update { it.copy(appBlocker = it.appBlocker.copy(scheduleEnabled = false)) }; renderAppBlockerPage(host)
                } else showWindowDialog("Active window", s.schedule) { w ->
                    update { it.copy(appBlocker = it.appBlocker.copy(scheduleEnabled = true, schedule = w)) }; renderAppBlockerPage(host)
                }
            }
        })
        host.addView(curboxPillButton(
            R.drawable.ic_chart_aesthetic,
            if (s.dailyLimitMinutes > 0) "Usage Limit · ${s.dailyLimitMinutes}m / day" else "Usage Limit during active hours",
        ) {
            showNumberDialog("Daily limit (minutes, 0 = block always)", s.dailyLimitMinutes) { v ->
                update { it.copy(appBlocker = it.appBlocker.copy(dailyLimitMinutes = v.coerceIn(0, 600))) }; renderAppBlockerPage(host)
            }
        })

        host.addView(groupLabel("When block triggered"))
        host.addView(curboxPillButton(R.drawable.ic_settings_reducers, "Configure Warning Screen") {
            MonoUi.createSheet(context, "Configure Warning Screen") { root, sheet ->
                root.addView(MonoUi.sheetRow(context, R.drawable.ic_block_aesthetic, "Challenge type", unlockLabel(s.unlockMethod)) {
                    sheet.dismiss()
                    showUnlockPicker(s.unlockMethod) { m -> update { it.copy(appBlocker = it.appBlocker.copy(unlockMethod = m)) }; renderAppBlockerPage(host) }
                })
                root.addView(MonoUi.sheetRow(context, R.drawable.ic_timer_aesthetic, "Wait timer", "${s.waitSeconds} seconds") {
                    sheet.dismiss()
                    showNumberDialog("Wait seconds (5–120)", s.waitSeconds) { v -> update { it.copy(appBlocker = it.appBlocker.copy(waitSeconds = v.coerceIn(5, 120))) }; renderAppBlockerPage(host) }
                })
                root.addView(MonoUi.sheetRow(context, R.drawable.ic_chart_aesthetic, "Unlock duration", "${s.unlockDurationMinutes} min") {
                    sheet.dismiss()
                    showNumberDialog("Unlock duration (minutes)", s.unlockDurationMinutes) { v -> update { it.copy(appBlocker = it.appBlocker.copy(unlockDurationMinutes = v.coerceIn(1, 60))) }; renderAppBlockerPage(host) }
                })
                root.addView(MonoUi.sheetRow(context, R.drawable.ic_intent_aesthetic, "Typing sentence", s.unlockSentence) {
                    sheet.dismiss()
                    showTextDialog("Exact sentence to type", s.unlockSentence, false) { text ->
                        if (text.isNotBlank()) update { it.copy(appBlocker = it.appBlocker.copy(unlockSentence = text.trim())) }; renderAppBlockerPage(host)
                    }
                })
                root.addView(MonoUi.sheetRow(context, R.drawable.ic_waves, "Hourly unlock cap", if (s.maxUnlocksPerHour > 0) "${s.maxUnlocksPerHour} / hr" else "Unlimited") {
                    sheet.dismiss()
                    showNumberDialog("Max unlocks per hour (0 = unlimited)", s.maxUnlocksPerHour) { v -> update { it.copy(appBlocker = it.appBlocker.copy(maxUnlocksPerHour = v.coerceIn(0, 20))) }; renderAppBlockerPage(host) }
                })
            }.show()
        })

        host.addView(pillButton("Done") { activity.onBackPressedDispatcher.onBackPressed() })
    }

    // Matches Curbox's Block Short Form Content screen verbatim (pill rows + inline checkbox)!
    private fun renderReelBlockerPage(host: LinearLayout) {
        val r = ReducerStore.get(context).reelBlocker
        host.removeAllViews()
        host.addView(masterToggleCard("Block Short Form Content", "Instagram, YouTube, TikTok, Facebook, Snapchat", r.enabled && r.blockReels) { want ->
            if (!want) {
                update { it.copy(reelBlocker = it.reelBlocker.copy(blockReels = false)) }; renderReelBlockerPage(host)
            } else {
                requireKeys(listOf(ReducerKey.ACCESSIBILITY)) {
                    update { it.copy(reelBlocker = it.reelBlocker.copy(enabled = true, blockReels = true)) }; renderReelBlockerPage(host)
                }
            }
        })
        host.addView(groupLabel("Blocking configuration"))
        host.addView(curboxPillButton(
            R.drawable.ic_chart_aesthetic,
            if (r.dailyReelLimit > 0) "Videos allowed · ${r.dailyReelLimit} / day" else "Videos allowed during active hours",
        ) {
            showNumberDialog("Daily reel limit (0 = immediate block)", r.dailyReelLimit) { v ->
                update { it.copy(reelBlocker = it.reelBlocker.copy(dailyReelLimit = v.coerceIn(0, 500))) }; renderReelBlockerPage(host)
            }
        })
        host.addView(curboxPillButton(R.drawable.ic_app_blocker_aesthetic, "App Exceptions (${r.excludedPackages.size})") {
            showAppPicker("Exclude apps", r.excludedPackages) { pkgs ->
                update { it.copy(reelBlocker = it.reelBlocker.copy(excludedPackages = pkgs)) }; renderReelBlockerPage(host)
            }
        })
        host.addView(CheckBox(context).apply {
            text = "Allow Instagram Reels opened from DM inbox"
            isChecked = r.allowInstagramDmReels
            setTextColor(fg)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            buttonTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(fg, fgMuted),
            )
            minHeight = dp(52)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2); bottomMargin = dp(8) }
            setOnCheckedChangeListener { _, checked ->
                update { it.copy(reelBlocker = it.reelBlocker.copy(allowInstagramDmReels = checked)) }
            }
        })
        host.addView(curboxPillButton(R.drawable.ic_settings_reducers, "Configure Warning Screen") {
            MonoUi.createSheet(context, "Configure Warning Screen") { root, sheet ->
                root.addView(MonoUi.sheetRow(context, R.drawable.ic_block_aesthetic, "Challenge type", unlockLabel(r.unlockMethod)) {
                    sheet.dismiss()
                    showUnlockPicker(r.unlockMethod) { m -> update { it.copy(reelBlocker = it.reelBlocker.copy(unlockMethod = m)) }; renderReelBlockerPage(host) }
                })
                root.addView(MonoUi.sheetRow(context, R.drawable.ic_timer_aesthetic, "Wait timer", "${r.waitSeconds} seconds") {
                    sheet.dismiss()
                    showNumberDialog("Wait seconds (5–120)", r.waitSeconds) { v -> update { it.copy(reelBlocker = it.reelBlocker.copy(waitSeconds = v.coerceIn(5, 120))) }; renderReelBlockerPage(host) }
                })
                root.addView(MonoUi.sheetRow(context, R.drawable.ic_chart_aesthetic, "Unlock duration", "${r.unlockDurationMinutes} min") {
                    sheet.dismiss()
                    showNumberDialog("Unlock duration (minutes)", r.unlockDurationMinutes) { v -> update { it.copy(reelBlocker = it.reelBlocker.copy(unlockDurationMinutes = v.coerceIn(1, 60))) }; renderReelBlockerPage(host) }
                })
            }.show()
        })
    }

    // Matches all 3 Curbox Short-Form Video Counter screenshots (hero card, chart, dotted sliders, swatches)!
    private fun renderReelCounterPage(host: LinearLayout) {
        val r = ReducerStore.get(context).reelBlocker
        host.removeAllViews()

        // 1. Hero toggle card
        val heroCard = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(24).toFloat()
                setColor(MonoUi.cardBg(context))
                setStroke(1, MonoUi.border(context))
            }
            setPadding(dp(20), dp(18), dp(14), dp(18))
            layoutParams = LinearLayout.LayoutParams(-1, -2)
        }
        val heroTextCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(10) }
        }
        val heroTitleRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        heroTitleRow.addView(TextView(context).apply {
            text = "Short-Form Video Counter"
            setTextColor(fg)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        heroTextCol.addView(heroTitleRow)
        heroTextCol.addView(TextView(context).apply {
            text = "Track the number of short videos you scroll"
            setTextColor(fgMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) }
        })
        heroCard.addView(heroTextCol)
        heroCard.addView(styledSwitch(r.enabled && r.counterOverlay) { want ->
            if (!want) {
                update { it.copy(reelBlocker = it.reelBlocker.copy(counterOverlay = false)) }; renderReelCounterPage(host)
            } else {
                requireKeys(listOf(ReducerKey.ACCESSIBILITY)) {
                    update { it.copy(reelBlocker = it.reelBlocker.copy(enabled = true, counterOverlay = true)) }; renderReelCounterPage(host)
                }
            }
        })
        host.addView(heroCard)

        // 2. Centered count + weekly bar graph + week switcher
        val dateFmtKey = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val rangeFmt = SimpleDateFormat("MMM d", Locale.getDefault())
        val weekStart = Calendar.getInstance().apply {
            firstDayOfWeek = Calendar.MONDAY
            add(Calendar.WEEK_OF_YEAR, -reelWeekOffset)
            val dow = get(Calendar.DAY_OF_WEEK)
            add(Calendar.DAY_OF_YEAR, if (dow == Calendar.SUNDAY) -6 else Calendar.MONDAY - dow)
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        val weekEnd = (weekStart.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, 6) }
        val letters = listOf("M", "T", "W", "T", "F", "S", "S")
        val counts = (0..6).map { i ->
            val cal = (weekStart.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, i) }
            ReducerStore.getReelCountForDate(context, dateFmtKey.format(cal.time))
        }
        val dowNow = Calendar.getInstance().get(Calendar.DAY_OF_WEEK)
        val todayIdx = if (dowNow == Calendar.SUNDAY) 6 else dowNow - 2
        val selIdx = if (reelWeekOffset == 0) todayIdx else 6

        val countTv = TextView(context).apply {
            text = counts[selIdx].toString()
            setTextColor(fg)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 48f)
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            fontFeatureSettings = "tnum"
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(24) }
        }
        val subTv = TextView(context).apply {
            text = if (reelWeekOffset == 0) "TOTAL TODAY" else "SELECTED DAY"
            setTextColor(fgMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            letterSpacing = 0.08f
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) }
        }
        host.addView(countTv)
        host.addView(subTv)

        val chart = UsageBarChartView(context).apply {
            layoutParams = LinearLayout.LayoutParams(-1, dp(160)).apply { topMargin = dp(18) }
        }
        chart.setData(counts.mapIndexed { i, c -> UsageBarChartView.Bar(letters[i], c.toLong()) }, selIdx, animate = animate)
        chart.setOnBarSelectedListener { picked ->
            countTv.text = counts[picked].toString()
            subTv.text = if (reelWeekOffset == 0 && picked == todayIdx) "TOTAL TODAY" else letters[picked]
        }
        host.addView(chart)

        val weekNav = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4); bottomMargin = dp(8) }
        }
        weekNav.addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_back)
            ImageViewCompat.setImageTintList(this, ColorStateList.valueOf(fgMuted))
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
            setPadding(dp(12), dp(12), dp(12), dp(12))
            contentDescription = "Previous week"
            setOnClickListener { reelWeekOffset++; renderReelCounterPage(host) }
        })
        weekNav.addView(TextView(context).apply {
            text = "${rangeFmt.format(weekStart.time)} – ${rangeFmt.format(weekEnd.time)}"
            setTextColor(fg)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        weekNav.addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_chevron_right)
            ImageViewCompat.setImageTintList(this, ColorStateList.valueOf(fgMuted))
            alpha = if (reelWeekOffset > 0) 1f else 0.28f
            isEnabled = reelWeekOffset > 0
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
            setPadding(dp(12), dp(12), dp(12), dp(12))
            contentDescription = "Next week"
            setOnClickListener { if (reelWeekOffset > 0) { reelWeekOffset--; renderReelCounterPage(host) } }
        })
        host.addView(weekNav)

        // 3. Counter display card
        host.addView(groupLabel("Counter display"))
        val dispCard = groupCard().apply { setPadding(dp(20), dp(16), dp(16), dp(16)) }
        val cpRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        cpRow.addView(TextView(context).apply {
            text = "Show counter only at checkpoints"
            setTextColor(fg)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(12) }
        })
        val cpContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            alpha = if (r.checkpointsOnly) 1f else 0f
            visibility = if (r.checkpointsOnly) View.VISIBLE else View.GONE
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }
        }
        val cpLabel = sliderLabel("Checkpoint every: ${r.checkpointInterval} videos")
        cpContainer.addView(cpLabel)
        cpContainer.addView(DottedSliderView(context).apply {
            minValue = 2; maxValue = 100; value = r.checkpointInterval.coerceIn(2, 100)
            onValueChanged = { v -> cpLabel.text = "Checkpoint every: $v videos" }
            onValueFinalized = { v -> update { it.copy(reelBlocker = it.reelBlocker.copy(checkpointInterval = v)) } }
        })
        cpRow.addView(styledSwitch(r.checkpointsOnly) { en ->
            update { it.copy(reelBlocker = it.reelBlocker.copy(checkpointsOnly = en)) }
            cpContainer.animate().cancel()
            if (en) {
                if (cpContainer.visibility != View.VISIBLE) {
                    cpContainer.alpha = 0f
                    cpContainer.translationY = -dp(6).toFloat()
                    cpContainer.visibility = View.VISIBLE
                }
                if (animate) {
                    cpContainer.animate()
                        .alpha(1f).translationY(0f)
                        .setDuration(200L)
                        .setInterpolator(PathInterpolator(0.05f, 0.7f, 0.1f, 1f))
                        .start()
                } else {
                    cpContainer.alpha = 1f
                    cpContainer.translationY = 0f
                }
            } else if (animate && cpContainer.visibility == View.VISIBLE) {
                cpContainer.animate()
                    .alpha(0f).translationY(-dp(6).toFloat())
                    .setDuration(150L)
                    .setInterpolator(PathInterpolator(0.3f, 0f, 1f, 1f))
                    .withEndAction { cpContainer.visibility = View.GONE }
                    .start()
            } else {
                cpContainer.alpha = 0f
                cpContainer.visibility = View.GONE
            }
        })
        dispCard.addView(cpRow)
        dispCard.addView(TextView(context).apply {
            text = "When off, the counter stays visible. When on, it appears after every set number of videos."
            setTextColor(fgMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setLineSpacing(dp(2).toFloat(), 1f)
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) }
        })
        dispCard.addView(cpContainer)
        host.addView(dispCard)

        // 4. Counter text card (dotted sliders + color swatch)
        val txtCard = groupCard().apply { setPadding(dp(20), dp(18), dp(20), dp(18)) }
        txtCard.addView(cardSectionHeading("Counter text"))
        val sizeLabel = sliderLabel("Text size: ${r.counterTextSizeSp}sp")
        txtCard.addView(sizeLabel)
        txtCard.addView(DottedSliderView(context).apply {
            minValue = 24; maxValue = 120; stepSize = 4; value = r.counterTextSizeSp.coerceIn(24, 120)
            onValueChanged = { v -> sizeLabel.text = "Text size: ${v}sp" }
            onValueFinalized = { v -> update { it.copy(reelBlocker = it.reelBlocker.copy(counterTextSizeSp = v)) } }
        })
        txtCard.addView(innerCardDivider())
        val txtOpLabel = sliderLabel("Text opacity: ${r.counterTextOpacity}%")
        txtCard.addView(txtOpLabel)
        txtCard.addView(DottedSliderView(context).apply {
            minValue = 0; maxValue = 100; value = r.counterTextOpacity.coerceIn(0, 100)
            onValueChanged = { v -> txtOpLabel.text = "Text opacity: $v%" }
            onValueFinalized = { v -> update { it.copy(reelBlocker = it.reelBlocker.copy(counterTextOpacity = v)) } }
        })
        txtCard.addView(innerCardDivider())
        txtCard.addView(colorSwatchRow("Counter text color", r.counterTextColor) { hex ->
            update { it.copy(reelBlocker = it.reelBlocker.copy(counterTextColor = hex)) }
            renderReelCounterPage(host)
        })
        host.addView(txtCard)

        // 5. Counter background card (swatch + dotted opacity slider)
        val bgCard = groupCard().apply { setPadding(dp(20), dp(18), dp(20), dp(18)) }
        bgCard.addView(cardSectionHeading("Counter background"))
        bgCard.addView(colorSwatchRow("Counter background color", r.counterBgColor) { hex ->
            update { it.copy(reelBlocker = it.reelBlocker.copy(counterBgColor = hex)) }
            renderReelCounterPage(host)
        })
        bgCard.addView(innerCardDivider())
        val bgOpLabel = sliderLabel("Background opacity: ${r.counterBgOpacity}%")
        bgCard.addView(bgOpLabel)
        bgCard.addView(DottedSliderView(context).apply {
            minValue = 0; maxValue = 100; value = r.counterBgOpacity.coerceIn(0, 100)
            onValueChanged = { v -> bgOpLabel.text = "Background opacity: $v%" }
            onValueFinalized = { v -> update { it.copy(reelBlocker = it.reelBlocker.copy(counterBgOpacity = v)) } }
        })
        host.addView(bgCard)

        // 6. Counter position card (Curbox live drag-to-position overlay)
        val posCard = groupCard().apply { setPadding(dp(20), dp(18), dp(20), dp(18)) }
        posCard.addView(cardSectionHeading("Counter position"))
        val posX = Math.round(r.counterPositionX * 100)
        val posY = Math.round(r.counterPositionY * 100)
        posCard.addView(TextView(context).apply {
            text = "Current placement: $posX% across, $posY% down. Drag the counter where you want it to appear."
            setTextColor(fgMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) }
        })
        posCard.addView(pillButton("Set counter position") {
            val cur = ReducerStore.get(context).reelBlocker
            showPositionDragOverlay(
                initialX = cur.counterPositionX,
                initialY = cur.counterPositionY,
                hintText = "Drag the counter to where you want it to appear.",
                buildWidget = { ReducerEngine.buildReelCounterView(context, cur, 42).first },
            ) { x, y ->
                update { it.copy(reelBlocker = it.reelBlocker.copy(counterPositionX = x, counterPositionY = y)) }
                renderReelCounterPage(host)
            }
        })
        host.addView(posCard)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showPositionDragOverlay(
        initialX: Float,
        initialY: Float,
        hintText: String,
        buildWidget: () -> View,
        onPositionSaved: (Float, Float) -> Unit,
    ) {
        if (positionScrim != null) return
        val decorView = activity.window.decorView as FrameLayout
        val (screenW, screenH) = ReducerEngine.overlayScreenSize(context)
        val insets = ViewCompat.getRootWindowInsets(decorView)
            ?.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        val topInset = insets?.top ?: 0
        val bottomInset = insets?.bottom ?: 0
        val enterEase = PathInterpolator(0.05f, 0.7f, 0.1f, 1f)
        val exitEase = PathInterpolator(0.3f, 0f, 1f, 1f)

        val scrim = FrameLayout(context).apply {
            layoutParams = ViewGroup.LayoutParams(-1, -1)
            setBackgroundColor(Color.argb(190, 0, 0, 0))
            isFocusableInTouchMode = true
            isClickable = true
            alpha = if (animate) 0f else 1f
        }
        positionScrim = scrim

        fun closeScrim() {
            if (positionScrim !== scrim) return
            positionScrim = null
            scrim.animate().cancel()
            if (animate) {
                scrim.animate().alpha(0f).setDuration(150L).setInterpolator(exitEase)
                    .withEndAction { if (scrim.parent === decorView) decorView.removeView(scrim) }.start()
            } else if (scrim.parent === decorView) {
                decorView.removeView(scrim)
            }
        }

        scrim.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                closeScrim(); true
            } else false
        }

        scrim.addView(TextView(context).apply {
            text = hintText
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER
            setPadding(dp(24), 0, dp(24), 0)
        }, FrameLayout.LayoutParams(-1, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = topInset + dp(28)
        })

        val widget = buildWidget()
        scrim.addView(widget, FrameLayout.LayoutParams(-2, -2))

        val decorLoc = IntArray(2)
        widget.post {
            decorView.getLocationOnScreen(decorLoc)
            widget.x = (screenW * initialX - widget.width / 2f - decorLoc[0])
                .coerceIn(0f, (scrim.width - widget.width).toFloat().coerceAtLeast(0f))
            widget.y = (screenH * initialY - widget.height / 2f - decorLoc[1])
                .coerceIn(0f, (scrim.height - widget.height).toFloat().coerceAtLeast(0f))
        }

        var downOffsetX = 0f
        var downOffsetY = 0f
        widget.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downOffsetX = event.rawX - v.x
                    downOffsetY = event.rawY - v.y
                    if (animate) v.animate().scaleX(1.04f).scaleY(1.04f).setDuration(80L).start()
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    v.x = (event.rawX - downOffsetX)
                        .coerceIn(0f, (scrim.width - v.width).toFloat().coerceAtLeast(0f))
                    v.y = (event.rawY - downOffsetY)
                        .coerceIn(0f, (scrim.height - v.height).toFloat().coerceAtLeast(0f))
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (animate) {
                        v.animate().scaleX(1f).scaleY(1f).setDuration(180L)
                            .setInterpolator(enterEase).start()
                    }
                    true
                }
                else -> false
            }
        }

        val actions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(24), 0, dp(24), 0)
        }
        actions.addView(TextView(context).apply {
            text = "Cancel"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER
            minHeight = dp(48)
            setPadding(dp(24), 0, dp(24), 0)
            background = GradientDrawable().apply {
                cornerRadius = dp(24).toFloat()
                setColor(Color.argb(90, 255, 255, 255))
            }
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(12) }
            setOnClickListener { closeScrim() }
        })
        actions.addView(TextView(context).apply {
            text = "OK"
            setTextColor(Color.BLACK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            gravity = Gravity.CENTER
            minHeight = dp(48)
            setPadding(dp(24), 0, dp(24), 0)
            background = GradientDrawable().apply {
                cornerRadius = dp(24).toFloat()
                setColor(Color.WHITE)
            }
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f)
            setOnClickListener {
                val loc = IntArray(2)
                widget.getLocationOnScreen(loc)
                if (screenW > 0 && screenH > 0) {
                    val x = ((loc[0] + widget.width / 2f) / screenW).coerceIn(0f, 1f)
                    val y = ((loc[1] + widget.height / 2f) / screenH).coerceIn(0f, 1f)
                    onPositionSaved(x, y)
                }
                closeScrim()
            }
        })
        scrim.addView(actions, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = bottomInset + dp(28)
        })

        decorView.addView(scrim)
        scrim.requestFocus()
        if (animate) scrim.animate().alpha(1f).setDuration(180L).setInterpolator(enterEase).start()
    }

    private fun renderKeywordBlockerPage(host: LinearLayout) {
        val k = ReducerStore.get(context).keywordBlocker
        host.removeAllViews()
        host.addView(masterToggleCard("Block websites & keywords", "Chrome, Brave, Firefox, Vivaldi, Cromite, Opera", k.enabled) { want ->
            if (!want) { update { it.copy(keywordBlocker = it.keywordBlocker.copy(enabled = false)) }; renderKeywordBlockerPage(host) }
            else requireKeys(listOf(ReducerKey.ACCESSIBILITY)) { update { it.copy(keywordBlocker = it.keywordBlocker.copy(enabled = true)) }; renderKeywordBlockerPage(host) }
        })
        host.addView(groupLabel("Rules (${k.keywords.size})"))
        host.addView(curboxPillButton(R.drawable.ic_terminal, "Edit blocked domains & keywords") {
            showTextDialog("One rule per line\nExamples: reddit.com, youtube.com/shorts, /reels, *.x.com, r:regex", k.keywords.joinToString("\n"), true) { text ->
                val list = text.lines().map { it.trim() }.filter { it.isNotEmpty() }.distinct()
                update { it.copy(keywordBlocker = it.keywordBlocker.copy(keywords = list)) }; renderKeywordBlockerPage(host)
            }
        })
        host.addView(curboxPillButton(R.drawable.ic_settings_reducers, "Configure Warning Screen") {
            showUnlockPicker(k.unlockMethod) { m -> update { it.copy(keywordBlocker = it.keywordBlocker.copy(unlockMethod = m)) }; renderKeywordBlockerPage(host) }
        })
    }

    private fun renderFocusPage(host: LinearLayout) {
        val f = ReducerStore.get(context).focus
        val running = f.active && f.endsAtMs > System.currentTimeMillis()
        host.removeAllViews()
        val hero = groupCard().apply { setPadding(dp(20), dp(22), dp(20), dp(20)) }
        hero.addView(TextView(context).apply {
            text = if (running) {
                val left = ((f.endsAtMs - System.currentTimeMillis()) / 60_000L + 1).coerceAtLeast(1)
                "${if (f.inBreak) "BREAK" else "FOCUS"} · ${left}m left · R${f.currentRound}/${f.totalRounds}"
            } else "Ready for ${f.durationMinutes}m session"
            setTextColor(fg); setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f); typeface = Typeface.create("sans-serif", Typeface.BOLD)
        })
        hero.addView(pillButton(if (running) "Stop focus session" else "Start focus session") {
            if (running) {
                update { it.copy(focus = it.focus.copy(active = false, inBreak = false, endsAtMs = 0L)) }; renderFocusPage(host)
            } else {
                val keys = buildList { add(ReducerKey.ACCESSIBILITY); if (f.autoDnd) add(ReducerKey.DND) }
                requireKeys(keys) {
                    val end = System.currentTimeMillis() + f.durationMinutes * 60_000L
                    update { it.copy(focus = it.focus.copy(active = true, inBreak = false, currentRound = 1, endsAtMs = end)) }; renderFocusPage(host)
                }
            }
        })
        host.addView(hero)
        host.addView(groupLabel("Duration"))
        host.addView(segmentedRow(listOf("15m", "25m", "45m", "60m"), listOf(15, 25, 45, 60).indexOf(f.durationMinutes).coerceAtLeast(1)) { idx ->
            val mins = listOf(15, 25, 45, 60)[idx]
            update { it.copy(focus = it.focus.copy(durationMinutes = mins)) }; renderFocusPage(host)
        })
        host.addView(groupLabel("Configuration"))
        val c = groupCard()
        c.addView(settingItem("Focus apps", "${f.packages.size} selected") {
            showAppPicker("Focus mode apps", f.packages) { pkgs -> update { it.copy(focus = it.focus.copy(packages = pkgs)) }; renderFocusPage(host) }
        })
        c.addView(divider())
        c.addView(settingItem("Block mode", if (f.blockMode == FocusBlockMode.BLOCK_SELECTED) "Block selected apps" else "Block all except selected") {
            val next = if (f.blockMode == FocusBlockMode.BLOCK_SELECTED) FocusBlockMode.BLOCK_ALL_EXCEPT else FocusBlockMode.BLOCK_SELECTED
            update { it.copy(focus = it.focus.copy(blockMode = next)) }; renderFocusPage(host)
        })
        c.addView(divider())
        c.addView(toggleItem("Pomodoro rounds", "${f.breakMinutes}m break × ${f.totalRounds} rounds", f.pomodoroEnabled) { en ->
            update { it.copy(focus = it.focus.copy(pomodoroEnabled = en)) }; renderFocusPage(host)
        })
        c.addView(divider())
        c.addView(toggleItem("Auto Do Not Disturb", "Silence interruptions during focus rounds", f.autoDnd) { en ->
            if (en) requireKeys(listOf(ReducerKey.DND)) { update { it.copy(focus = it.focus.copy(autoDnd = true)) }; renderFocusPage(host) }
            else { update { it.copy(focus = it.focus.copy(autoDnd = false)) }; renderFocusPage(host) }
        })
        host.addView(c)
    }

    private fun renderUiHiderPage(host: LinearLayout) {
        val h = ReducerStore.get(context).uiHider
        host.removeAllViews()
        host.addView(noteText("Covers distracting feeds, grids, and tabs inside supported apps using local Accessibility overlays. Nothing runs in the background for other apps."))
        host.addView(masterToggleCard(
            "UI Hider",
            if (h.enabled) "Active · ${h.enabledPresetIds.size} rule(s) enabled" else "Off · requires Accessibility",
            h.enabled,
        ) { want ->
            if (!want) {
                update { it.copy(uiHider = it.uiHider.copy(enabled = false)) }
                renderUiHiderPage(host)
            } else {
                requireKeys(listOf(ReducerKey.ACCESSIBILITY)) {
                    update { it.copy(uiHider = it.uiHider.copy(enabled = true)) }
                    renderUiHiderPage(host)
                }
            }
        })
        UiHiderEngine.PRESETS.groupBy { it.appLabel }.forEach { (appName, presets) ->
            host.addView(groupLabel(appName))
            val card = groupCard()
            presets.forEachIndexed { idx, preset ->
                if (idx > 0) card.addView(divider())
                card.addView(toggleItem(preset.title, preset.description, preset.id in h.enabledPresetIds) { on ->
                    if (on && !ReducerStore.get(context).uiHider.enabled) {
                        requireKeys(listOf(ReducerKey.ACCESSIBILITY)) {
                            update { cur ->
                                cur.copy(
                                    uiHider = cur.uiHider.copy(
                                        enabled = true,
                                        enabledPresetIds = cur.uiHider.enabledPresetIds + preset.id,
                                    )
                                )
                            }
                            renderUiHiderPage(host)
                        }
                    } else {
                        update { cur ->
                            val nextSet = cur.uiHider.enabledPresetIds.toMutableSet()
                            if (on) nextSet.add(preset.id) else nextSet.remove(preset.id)
                            cur.copy(uiHider = cur.uiHider.copy(enabledPresetIds = nextSet))
                        }
                        renderUiHiderPage(host)
                    }
                })
            }
            host.addView(card)
        }
    }

    private fun renderMindfulMessagesPage(host: LinearLayout) {
        val m = ReducerStore.get(context).mindfulMessage
        host.removeAllViews()
        host.addView(masterToggleCard("Show mindful messages", "Requires Accessibility — floats cleanly over apps", m.enabled) { want ->
            if (!want) {
                update { it.copy(mindfulMessage = it.mindfulMessage.copy(enabled = false)) }
                renderMindfulMessagesPage(host)
            } else {
                requireKeys(listOf(ReducerKey.ACCESSIBILITY)) {
                    update { it.copy(mindfulMessage = it.mindfulMessage.copy(enabled = true)) }
                    renderMindfulMessagesPage(host)
                }
            }
        })

        fun sampleText(cfg: MindfulMessageConfig): String = MindfulMessageFormatter.format(
            template = cfg.template,
            appName = "Instagram",
            appUsageTodayMs = 24 * 60_000L,
            screenTimeTodayMs = 134 * 60_000L,
            liveSessionMs = 78_000L,
            reelsToday = ReducerStore.getTodayReelCount(context),
        )

        host.addView(groupLabel("Preview"))
        val previewBox = FrameLayout(context).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(ColorUtils.blendARGB(theme.card, fg, 0.10f))
                setStroke(1, theme.border)
            }
            setPadding(dp(16), dp(20), dp(16), dp(20))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) }
        }
        val (previewContainer, previewText) = ReducerEngine.buildMindfulMessageView(context, m, sampleText(m))
        previewBox.addView(previewContainer, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        host.addView(previewBox)

        fun refreshPreview(cfg: MindfulMessageConfig) {
            ReducerEngine.applyMindfulStyle(previewContainer, previewText, cfg)
        }

        host.addView(groupLabel("Content"))
        val contentCard = groupCard()
        contentCard.addView(settingItem("Selected apps", "${m.packages.size} apps") {
            showAppPicker("Mindful message apps", m.packages) { pkgs ->
                update { it.copy(mindfulMessage = it.mindfulMessage.copy(packages = pkgs)) }
                renderMindfulMessagesPage(host)
            }
        })
        contentCard.addView(divider())
        contentCard.addView(settingItem("Message template", m.template.replace('\n', ' ')) {
            showTextDialog("Edit message template", m.template, multiline = true) { tpl ->
                if (tpl.isNotBlank()) update { it.copy(mindfulMessage = it.mindfulMessage.copy(template = tpl.trim())) }
                renderMindfulMessagesPage(host)
            }
        })
        contentCard.addView(divider())
        contentCard.addView(settingItem("Add live info", "Insert usage, screen time, session timer or reels") {
            val labels = MindfulMessageFormatter.TOKENS.map { "${it.label}  (${it.sample})" }
            MonoUi.showChoiceSheet(context, "Insert live info", labels, -1) { idx ->
                val tok = MindfulMessageFormatter.TOKENS[idx].token
                update { it.copy(mindfulMessage = it.mindfulMessage.copy(template = "${it.mindfulMessage.template} $tok".trim())) }
                renderMindfulMessagesPage(host)
            }
        })
        host.addView(contentCard)

        // Collapsible Appearance card (matches Curbox MindfulMessagesFragment look drawer)
        val lookCard = groupCard().apply { setPadding(dp(20), dp(16), dp(20), dp(16)) }
        val lookBody = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (mindfulLookExpanded) View.VISIBLE else View.GONE
            alpha = if (mindfulLookExpanded) 1f else 0f
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
        }
        val chevron = ImageView(context).apply {
            setImageResource(R.drawable.ic_chevron_right)
            ImageViewCompat.setImageTintList(this, ColorStateList.valueOf(fgMuted))
            rotation = if (mindfulLookExpanded) 90f else 0f
            layoutParams = LinearLayout.LayoutParams(dp(20), dp(20))
        }
        val lookHeader = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(40)
            isClickable = true; isFocusable = true
            setOnClickListener {
                mindfulLookExpanded = !mindfulLookExpanded
                if (animate) TransitionManager.beginDelayedTransition(host, AutoTransition().setDuration(200L))
                lookBody.visibility = if (mindfulLookExpanded) View.VISIBLE else View.GONE
                lookBody.alpha = if (mindfulLookExpanded) 1f else 0f
                chevron.animate().rotation(if (mindfulLookExpanded) 90f else 0f).setDuration(if (animate) 200L else 0L).start()
            }
            addView(TextView(context).apply {
                text = "Appearance"
                setTextColor(fg); setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            })
            addView(chevron)
        }
        lookCard.addView(lookHeader)

        val sizeLabel = sliderLabel("Text size: ${m.textSizeSp}sp")
        lookBody.addView(sizeLabel)
        lookBody.addView(DottedSliderView(context).apply {
            minValue = 8; maxValue = 28; value = m.textSizeSp.coerceIn(8, 28)
            onValueChanged = { v ->
                sizeLabel.text = "Text size: ${v}sp"
                refreshPreview(ReducerStore.get(context).mindfulMessage.copy(textSizeSp = v))
            }
            onValueFinalized = { v -> update { it.copy(mindfulMessage = it.mindfulMessage.copy(textSizeSp = v)) } }
        })
        lookBody.addView(innerCardDivider())
        val txtOpLabel = sliderLabel("Text opacity: ${m.textOpacity}%")
        lookBody.addView(txtOpLabel)
        lookBody.addView(DottedSliderView(context).apply {
            minValue = 0; maxValue = 100; value = m.textOpacity.coerceIn(0, 100)
            onValueChanged = { v ->
                txtOpLabel.text = "Text opacity: $v%"
                refreshPreview(ReducerStore.get(context).mindfulMessage.copy(textOpacity = v))
            }
            onValueFinalized = { v -> update { it.copy(mindfulMessage = it.mindfulMessage.copy(textOpacity = v)) } }
        })
        lookBody.addView(innerCardDivider())
        lookBody.addView(colorSwatchRow("Text color", m.textColor) { hex ->
            update { it.copy(mindfulMessage = it.mindfulMessage.copy(textColor = hex)) }
            renderMindfulMessagesPage(host)
        })
        lookBody.addView(innerCardDivider())
        lookBody.addView(colorSwatchRow("Background color", m.bgColor) { hex ->
            update { it.copy(mindfulMessage = it.mindfulMessage.copy(bgColor = hex)) }
            renderMindfulMessagesPage(host)
        })
        lookBody.addView(innerCardDivider())
        val bgOpLabel = sliderLabel("Background opacity: ${m.bgOpacity}%")
        lookBody.addView(bgOpLabel)
        lookBody.addView(DottedSliderView(context).apply {
            minValue = 0; maxValue = 100; value = m.bgOpacity.coerceIn(0, 100)
            onValueChanged = { v ->
                bgOpLabel.text = "Background opacity: $v%"
                refreshPreview(ReducerStore.get(context).mindfulMessage.copy(bgOpacity = v))
            }
            onValueFinalized = { v -> update { it.copy(mindfulMessage = it.mindfulMessage.copy(bgOpacity = v)) } }
        })
        lookCard.addView(lookBody)
        host.addView(lookCard)

        val posCard = groupCard().apply { setPadding(dp(20), dp(18), dp(20), dp(18)) }
        posCard.addView(cardSectionHeading("Message position"))
        val px = Math.round(m.positionX * 100)
        val py = Math.round(m.positionY * 100)
        posCard.addView(TextView(context).apply {
            text = "Current placement: $px% across, $py% down. Drag the message where you want it to appear."
            setTextColor(fgMuted); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) }
        })
        posCard.addView(pillButton("Set message position") {
            val cur = ReducerStore.get(context).mindfulMessage
            showPositionDragOverlay(
                initialX = cur.positionX,
                initialY = cur.positionY,
                hintText = "Drag the message to where you want it to appear.",
                buildWidget = { ReducerEngine.buildMindfulMessageView(context, cur, sampleText(cur)).first },
            ) { x, y ->
                update { it.copy(mindfulMessage = it.mindfulMessage.copy(positionX = x, positionY = y)) }
                renderMindfulMessagesPage(host)
            }
        })
        host.addView(posCard)
    }

    private fun renderScheduledNotifsPage(host: LinearLayout) {
        val n = ReducerStore.get(context).scheduledNotifs
        host.removeAllViews()
        host.addView(masterToggleCard("Scheduled notifications", "Needs Notification Access + Notifications", n.enabled) { want ->
            if (!want) { update { it.copy(scheduledNotifs = it.scheduledNotifs.copy(enabled = false)) }; renderScheduledNotifsPage(host) }
            else requireKeys(listOf(ReducerKey.NOTIFICATION_LISTENER, ReducerKey.NOTIFICATIONS)) { update { it.copy(scheduledNotifs = it.scheduledNotifs.copy(enabled = true)) }; renderScheduledNotifsPage(host) }
        })
        host.addView(groupLabel("Schedule"))
        val c = groupCard()
        c.addView(settingItem("Delivery times", n.deliveryMinutes.joinToString(", ") { ScheduleMatcher.formatMinutes(it) }) {
            showTextDialog("HH:mm separated by commas", n.deliveryMinutes.joinToString(", ") { ScheduleMatcher.formatMinutes(it) }, false) { raw ->
                val list = ScheduleMatcher.parseTimeList(raw)
                if (list.isNotEmpty()) update { it.copy(scheduledNotifs = it.scheduledNotifs.copy(deliveryMinutes = list)) }; renderScheduledNotifsPage(host)
            }
        })
        c.addView(divider())
        c.addView(settingItem("Always-allowed apps", "${n.allowedPackages.size} apps bypass holding") {
            showAppPicker("Always-allowed apps", n.allowedPackages) { pkgs -> update { it.copy(scheduledNotifs = it.scheduledNotifs.copy(allowedPackages = pkgs)) }; renderScheduledNotifsPage(host) }
        })
        c.addView(divider())
        c.addView(toggleItem("Allow priority conversations", "Important chats still ring immediately", n.allowPriorityConversations) { en ->
            update { it.copy(scheduledNotifs = it.scheduledNotifs.copy(allowPriorityConversations = en)) }; renderScheduledNotifsPage(host)
        })
        host.addView(c)
    }

    private fun renderAutoDndPage(host: LinearLayout) {
        val d = ReducerStore.get(context).autoDnd
        host.removeAllViews()
        host.addView(masterToggleCard("Auto DND", "Needs Do Not Disturb Access", d.enabled) { want ->
            if (!want) { update { it.copy(autoDnd = it.autoDnd.copy(enabled = false)) }; renderAutoDndPage(host) }
            else requireKeys(listOf(ReducerKey.DND)) { update { it.copy(autoDnd = it.autoDnd.copy(enabled = true)) }; renderAutoDndPage(host) }
        })
        host.addView(groupLabel("Quiet hours"))
        host.addView(groupCard().apply {
            addView(settingItem("Active schedule", ScheduleMatcher.formatWindow(d.schedule)) {
                showWindowDialog("Auto DND window", d.schedule) { w -> update { it.copy(autoDnd = it.autoDnd.copy(schedule = w)) }; renderAutoDndPage(host) }
            })
        })
        host.addView(noteText("MonoLauncher only disables Do Not Disturb if it turned it on."))
    }

    private fun renderGrayscalePage(host: LinearLayout) {
        val g = ReducerStore.get(context).grayscale
        host.removeAllViews()
        host.addView(masterToggleCard("Grayscale filter", "Offline overlay via Accessibility — no Shizuku needed", g.enabled) { want ->
            if (!want) { update { it.copy(grayscale = it.grayscale.copy(enabled = false)) }; renderGrayscalePage(host) }
            else requireKeys(listOf(ReducerKey.ACCESSIBILITY)) { update { it.copy(grayscale = it.grayscale.copy(enabled = true)) }; renderGrayscalePage(host) }
        })
        host.addView(groupLabel("Apps & schedule"))
        val c = groupCard()
        c.addView(settingItem("Selected apps", "${g.packages.size} apps") {
            showAppPicker("Grayscale apps", g.packages) { pkgs -> update { it.copy(grayscale = it.grayscale.copy(packages = pkgs)) }; renderGrayscalePage(host) }
        })
        c.addView(divider())
        c.addView(toggleItem("Only during schedule", if (g.scheduleEnabled) ScheduleMatcher.formatWindow(g.schedule) else "Always on for selected apps", g.scheduleEnabled) { en ->
            if (en) showWindowDialog("Grayscale window", g.schedule) { w -> update { it.copy(grayscale = it.grayscale.copy(scheduleEnabled = true, schedule = w)) }; renderGrayscalePage(host) }
            else { update { it.copy(grayscale = it.grayscale.copy(scheduleEnabled = false)) }; renderGrayscalePage(host) }
        })
        host.addView(c)
    }

    // Matches frame 00:07 of reducers-tab.mp4!
    private fun renderNudgesPage(host: LinearLayout) {
        val n = ReducerStore.get(context).nudges
        host.removeAllViews()
        host.addView(noteText("MonoLauncher notices when you slip into autopilot — a long scroll, lots of short videos, or reopening the same apps — and sends a friendly ping."))
        host.addView(masterToggleCard("Send me nudges", "Needs Accessibility + Notifications", n.enabled) { want ->
            if (!want) { update { it.copy(nudges = it.nudges.copy(enabled = false)) }; renderNudgesPage(host) }
            else requireKeys(listOf(ReducerKey.ACCESSIBILITY, ReducerKey.NOTIFICATIONS)) { update { it.copy(nudges = it.nudges.copy(enabled = true)) }; renderNudgesPage(host) }
        })
        host.addView(groupLabel("How often"))
        val intensityIdx = NudgeIntensity.entries.indexOf(n.intensity)
        host.addView(segmentedRow(listOf("Chill", "Balanced", "Strict"), intensityIdx) { idx ->
            update { it.copy(nudges = it.nudges.copy(intensity = NudgeIntensity.entries[idx])) }
            renderNudgesPage(host)
        })
        host.addView(noteText("A nudge after about ${n.intensity.sessionMinutes} minutes of scrolling or ${n.intensity.reelStreak} short videos. At most ${n.intensity.dailyCap} nudges a day."))

        // Tonal button matching "Apps to skip (0)"
        val skipApps = ReducerStore.get(context).usageIgnoredPackages
        host.addView(tonalButton("Apps to skip (${skipApps.size})") {
            showAppPicker("Never nudge inside these apps", skipApps) { pkgs ->
                update { it.copy(usageIgnoredPackages = pkgs) }; renderNudgesPage(host)
            }
        })
        host.addView(noteText("Never sends nudges in these apps. Good for work, study, or reading."))

        // Your why card (matches frame 00:07!)
        val whyCard = groupCard().apply {
            setPadding(dp(20), dp(18), dp(20), dp(18))
            isClickable = true; isFocusable = true
            setOnClickListener {
                showTextDialog("Your why", n.reason, true) { text ->
                    update { it.copy(nudges = it.nudges.copy(reason = text.trim())) }; renderNudgesPage(host)
                }
            }
        }
        whyCard.addView(rowTitle("Your why"))
        whyCard.addView(rowSub("When you keep scrolling, we remind you in your own words."))
        whyCard.addView(TextView(context).apply {
            text = n.reason.ifBlank { "Like: read more books" }
            setTextColor(if (n.reason.isBlank()) fgMuted else fg)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), ColorUtils.setAlphaComponent(fgMuted, 90))
            }
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }
        })
        host.addView(whyCard)

        host.addView(groupLabel("Bedtime"))
        val bc = groupCard()
        bc.addView(toggleItem("Late-night reminders", "Bedtime ${ScheduleMatcher.formatMinutes(n.bedtimeMinutes)}", n.lateNightEnabled) { en ->
            update { it.copy(nudges = it.nudges.copy(lateNightEnabled = en)) }; renderNudgesPage(host)
        })
        bc.addView(divider())
        bc.addView(settingItem("Bedtime", ScheduleMatcher.formatMinutes(n.bedtimeMinutes)) {
            showTextDialog("Bedtime (HH:mm)", ScheduleMatcher.formatMinutes(n.bedtimeMinutes), false) { raw ->
                ScheduleMatcher.parseTimeList(raw).firstOrNull()?.let { m ->
                    update { it.copy(nudges = it.nudges.copy(bedtimeMinutes = m)) }; renderNudgesPage(host)
                }
            }
        })
        host.addView(bc)
    }

    private fun renderSipStretchPage(host: LinearLayout) {
        val s = ReducerStore.get(context).sipStretch
        host.removeAllViews()
        host.addView(masterToggleCard("Enable Sip & Stretch", "Needs Accessibility", s.enabled) { want ->
            if (!want) { update { it.copy(sipStretch = it.sipStretch.copy(enabled = false, breakEndsAtMs = 0L)) }; renderSipStretchPage(host) }
            else requireKeys(listOf(ReducerKey.ACCESSIBILITY)) { update { it.copy(sipStretch = it.sipStretch.copy(enabled = true)) }; renderSipStretchPage(host) }
        })
        host.addView(groupLabel("Break rules"))
        val c = groupCard()
        c.addView(settingItem("Tracked apps", "${s.packages.size} apps") {
            showAppPicker("Sip & Stretch apps", s.packages) { pkgs -> update { it.copy(sipStretch = it.sipStretch.copy(packages = pkgs)) }; renderSipStretchPage(host) }
        })
        c.addView(divider())
        c.addView(settingItem("Continuous use limit", "${s.usageMinutes} min") {
            showNumberDialog("Minutes before break", s.usageMinutes) { v -> update { it.copy(sipStretch = it.sipStretch.copy(usageMinutes = v.coerceIn(5, 180))) }; renderSipStretchPage(host) }
        })
        c.addView(divider())
        c.addView(settingItem("Break length", "${s.breakMinutes} min") {
            showNumberDialog("Break duration (minutes)", s.breakMinutes) { v -> update { it.copy(sipStretch = it.sipStretch.copy(breakMinutes = v.coerceIn(1, 30))) }; renderSipStretchPage(host) }
        })
        host.addView(c)
        host.addView(pillButton("Preview break screen") {
            activity.startActivity(
                Intent(context, ReducerGuardActivity::class.java)
                    .putExtra(ReducerGuardActivity.EXTRA_MODE, ReducerGuardActivity.MODE_BREAK)
                    .putExtra(ReducerGuardActivity.EXTRA_BREAK_END_MS, System.currentTimeMillis() + s.breakMinutes * 60_000L)
            )
        })
    }

    private fun renderIntentLogPage(host: LinearLayout) =
        renderEventsList(host, ReducerStore.getBlockEvents(context).filter { it.source == ReducerConstants.SOURCE_INTENT }, "No mindful unlock intents saved yet.")

    private fun renderBlockLogPage(host: LinearLayout) =
        renderEventsList(host, ReducerStore.getBlockEvents(context).filter { it.source != ReducerConstants.SOURCE_INTENT }, "No blocked events recorded yet.")

    private fun renderEventsList(host: LinearLayout, events: List<BlockEvent>, emptyMsg: String) {
        host.removeAllViews()
        if (events.isEmpty()) { host.addView(noteText(emptyMsg)); return }
        val fmt = SimpleDateFormat("MMM d, HH:mm", Locale.getDefault())
        val c = groupCard()
        events.take(40).forEachIndexed { idx, ev ->
            val row = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(12), dp(20), dp(12)) }
            row.addView(rowTitle("${ev.source.uppercase(Locale.US)} · ${ev.target.substringAfterLast('.')}"))
            row.addView(rowSub(listOf(fmt.format(Date(ev.timestampMs)), ev.detail).filter { it.isNotBlank() }.joinToString(" · ")))
            c.addView(row)
            if (idx < minOf(events.size, 40) - 1) c.addView(divider())
        }
        host.addView(c)
        host.addView(pillButton("Clear log") { ReducerStore.clearBlockEvents(context); renderEventsList(host, emptyList(), emptyMsg) })
    }

    private fun renderAnalyticsPage(host: LinearLayout) {
        host.removeAllViews()
        if (!ReducerPermissions.isGranted(context, ReducerKey.USAGE)) {
            host.addView(noteText("Grant Usage Access to view 7-day analytics.")); return
        }
        host.addView(noteText("Crunching local 7-day stats…"))
        scope.launch {
            val (totalMs, topApps) = withContext(Dispatchers.IO) {
                val wrapper = EventLogWrapper(context.applicationContext)
                val totals = HashMap<String, Long>()
                var sum = 0L
                for (d in 0..6) {
                    val s = wrapper.getForegroundStatsByRelativeDay(d)
                    sum += wrapper.getTotalForegroundTime(s)
                    wrapper.aggregateForegroundStats(s).forEach { totals[it.applicationId] = (totals[it.applicationId] ?: 0L) + it.timeUsed }
                }
                val pm = context.packageManager
                sum to totals.entries.sortedByDescending { it.value }.take(8).map { (pkg, ms) ->
                    runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg.substringAfterLast('.')) to ms
                }
            }
            host.removeAllViews()
            val summary = groupCard().apply { setPadding(dp(20), dp(20), dp(20), dp(20)) }
            summary.addView(TextView(context).apply { text = "LAST 7 DAYS"; setTextColor(fgMuted); setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f); letterSpacing = 0.08f })
            summary.addView(TextView(context).apply { text = UsageFormatter.formatDuration(totalMs); setTextColor(fg); setTextSize(TypedValue.COMPLEX_UNIT_SP, 38f); typeface = Typeface.create("sans-serif", Typeface.BOLD) })
            summary.addView(rowSub("Daily avg ${UsageFormatter.formatDuration(totalMs / 7)} · Focus ${ReducerStore.getFocusMinutesTotal(context)}m · Reels today ${ReducerStore.getTodayReelCount(context)}"))
            host.addView(summary)

            if (topApps.isNotEmpty()) {
                host.addView(groupLabel("Top apps (7 days)"))
                val c = groupCard()
                val max = topApps.first().second.coerceAtLeast(1L).toFloat()
                topApps.forEachIndexed { idx, (name, ms) ->
                    val row = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(12), dp(20), dp(12)) }
                    val top = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                    top.addView(rowTitle(name).apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) })
                    top.addView(rowSub(UsageFormatter.formatDuration(ms)))
                    row.addView(top)
                    val track = LinearLayout(context).apply {
                        background = GradientDrawable().apply { cornerRadius = dp(3).toFloat(); setColor(ColorUtils.setAlphaComponent(fg, 22)) }
                        layoutParams = LinearLayout.LayoutParams(-1, dp(5)).apply { topMargin = dp(6) }
                    }
                    val pct = (ms / max).coerceIn(0.03f, 1f)
                    track.addView(View(context).apply { background = GradientDrawable().apply { cornerRadius = dp(3).toFloat(); setColor(ColorUtils.setAlphaComponent(fg, if (idx == 0) 235 else 150)) } }, LinearLayout.LayoutParams(0, -1, pct))
                    track.addView(View(context), LinearLayout.LayoutParams(0, -1, 1f - pct))
                    row.addView(track)
                    c.addView(row)
                    if (idx < topApps.lastIndex) c.addView(divider())
                }
                host.addView(c)
            }
        }
    }

    // Dialog helpers — sleek rounded MonoUi bottom sheets (zero grey stock AlertDialogs!)

    private fun showUnlockPicker(current: UnlockMethod, onPick: (UnlockMethod) -> Unit) {
        val methods = UnlockMethod.entries
        MonoUi.showChoiceSheet(context, "Unlock friction", methods.map(::unlockLabel), methods.indexOf(current)) { i ->
            onPick(methods[i])
        }
    }

    private fun showWindowDialog(title: String, current: TimeWindow, onSave: (TimeWindow) -> Unit) {
        MonoUi.showTextSheet(
            context,
            "$title (HH:mm–HH:mm)",
            "${ScheduleMatcher.formatMinutes(current.startMinutes)}-${ScheduleMatcher.formatMinutes(current.endMinutes)}",
            multiline = false,
            hint = "22:00-07:00",
        ) { raw ->
            val parts = raw.split('-', '–').map { it.trim() }
            if (parts.size == 2) {
                val s = ScheduleMatcher.parseTimeList(parts[0]).firstOrNull()
                val e = ScheduleMatcher.parseTimeList(parts[1]).firstOrNull()
                if (s != null && e != null) onSave(TimeWindow(s, e))
            }
        }
    }

    private fun showNumberDialog(title: String, initial: Int, onSave: (Int) -> Unit) {
        MonoUi.showNumberSheet(context, title, initial, onSave)
    }

    private fun showTextDialog(title: String, initial: String, multiline: Boolean, onSave: (String) -> Unit) {
        MonoUi.showTextSheet(context, title, initial, multiline, onSave = onSave)
    }

    private fun showAppPicker(title: String, selected: Set<String>, onSave: (Set<String>) -> Unit) {
        scope.launch {
            val apps = withContext(Dispatchers.IO) {
                val pm = context.packageManager
                pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                    .mapNotNull { ri ->
                        val pkg = ri.activityInfo?.packageName ?: return@mapNotNull null
                        if (pkg == context.packageName) null else pkg to ri.loadLabel(pm).toString()
                    }
                    .distinctBy { it.first }
                    .sortedBy { it.second.lowercase(Locale.ROOT) }
            }
            MonoUi.showAppPickerSheet(context, title, apps, selected, onSave)
        }
    }

    private fun unlockLabel(m: UnlockMethod) = when (m) {
        UnlockMethod.STRICT -> "Strict"
        UnlockMethod.WAIT_TIMER -> "Wait timer"
        UnlockMethod.TYPE_SENTENCE -> "Type sentence"
        UnlockMethod.MATH_CHALLENGE -> "Math challenge"
        UnlockMethod.WRITE_INTENT -> "Write intent"
    }

    // Curbox-matched Material 3 view primitives

    @SuppressLint("ClickableViewAccessibility")
    private fun applyPressScale(view: View) {
        if (!animate) return
        view.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> v.animate().scaleX(0.98f).scaleY(0.98f).setDuration(90L).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> v.animate().scaleX(1f).scaleY(1f).setDuration(180L).setInterpolator(DecelerateInterpolator(1.8f)).start()
            }
            false
        }
    }

    /** Subtle circular "?" icon matching active Wada palette with comfortable touch target. */
    private fun helpCircleButton(description: String, onClick: () -> Unit): FrameLayout =
        FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(48))
            isClickable = true
            isFocusable = true
            contentDescription = description
            val out = TypedValue()
            context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, out, true)
            setBackgroundResource(out.resourceId)
            addView(TextView(context).apply {
                text = "?"
                setTextColor(fgMuted)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = Typeface.create("sans-serif", Typeface.BOLD)
                gravity = Gravity.CENTER
                includeFontPadding = false
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(ColorUtils.setAlphaComponent(fg, if (isDark) 16 else 11))
                    setStroke(dp(1).coerceAtLeast(1), ColorUtils.setAlphaComponent(fgMuted, 95))
                }
                layoutParams = FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER)
            })
            setOnClickListener { onClick() }
        }

    private fun reducerCard(
        iconRes: Int,
        highEmphasis: Boolean,
        title: String,
        subtitle: String,
        active: Boolean,
        onClick: () -> Unit,
    ) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(76)
        background = cardDrawable()
        setPadding(dp(16), dp(14), dp(14), dp(14))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) }
        isClickable = true; isFocusable = true
        setOnClickListener { onClick() }
        applyPressScale(this)

        // 44x44dp rounded-square icon badge (keeps titles single-line and balanced across widths)
        addView(FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
            background = GradientDrawable().apply {
                cornerRadius = dp(13).toFloat()
                setColor(badgeBg(highEmphasis))
            }
            addView(ImageView(context).apply {
                setImageResource(iconRes)
                ImageViewCompat.setImageTintList(this, ColorStateList.valueOf(badgeIconTint(highEmphasis)))
                layoutParams = FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER)
            })
        })

        val textCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(14); marginEnd = dp(8) }
        }
        textCol.addView(TextView(context).apply {
            text = title
            setTextColor(fg)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
        })
        textCol.addView(TextView(context).apply {
            text = subtitle
            setTextColor(fgMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) }
        })
        addView(textCol)

        if (active) addView(View(context).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(fg) }
            layoutParams = LinearLayout.LayoutParams(dp(7), dp(7)).apply { marginEnd = dp(8) }
        })

        addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_chevron_right)
            ImageViewCompat.setImageTintList(this, ColorStateList.valueOf(ColorUtils.setAlphaComponent(fgMuted, 190)))
            layoutParams = LinearLayout.LayoutParams(dp(18), dp(18))
        })
    }

    private fun collapsibleSection(title: String, initialExpanded: Boolean, onToggle: (Boolean) -> Unit): LinearLayout {
        var expanded = initialExpanded
        val arrow = ImageView(context).apply {
            setImageResource(R.drawable.ic_chevron_right)
            ImageViewCompat.setImageTintList(this, ColorStateList.valueOf(fgMuted))
            rotation = if (expanded) 90f else 0f
            layoutParams = LinearLayout.LayoutParams(dp(20), dp(20))
        }
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(52)
            setPadding(dp(4), dp(14), dp(6), dp(8))
            isClickable = true; isFocusable = true
            addView(TextView(context).apply {
                text = title
                setTextColor(fgMuted)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                letterSpacing = 0.02f
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            })
            addView(arrow)
            setOnClickListener {
                expanded = !expanded
                arrow.animate().rotation(if (expanded) 90f else 0f).setDuration(if (animate) 200L else 0L).start()
                onToggle(expanded)
            }
        }
    }

    private fun flatNavRow(title: String, trailing: String, onClick: () -> Unit) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(52)
        setPadding(dp(4), dp(10), dp(6), dp(10))
        isClickable = true; isFocusable = true
        setOnClickListener { onClick() }
        addView(TextView(context).apply {
            text = title; setTextColor(fgMuted); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        addView(TextView(context).apply {
            text = trailing; setTextColor(fgMuted); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) }
        })
        addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_chevron_right)
            ImageViewCompat.setImageTintList(this, ColorStateList.valueOf(fgMuted))
            layoutParams = LinearLayout.LayoutParams(dp(20), dp(20))
        })
    }

    // 3-way / 4-way rounded segmented pill bar matching "Chill | Balanced | Strict" in frame 00:07!
    private fun segmentedRow(labels: List<String>, selectedIdx: Int, onPick: (Int) -> Unit): LinearLayout {
        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable().apply {
                cornerRadius = dp(24).toFloat()
                setStroke(dp(1), ColorUtils.setAlphaComponent(fgMuted, 110))
            }
            clipChildren = true
            layoutParams = LinearLayout.LayoutParams(-1, dp(46))
        }
        labels.forEachIndexed { idx, label ->
            if (idx > 0) bar.addView(View(context).apply {
                setBackgroundColor(ColorUtils.setAlphaComponent(fgMuted, 80))
                layoutParams = LinearLayout.LayoutParams(dp(1), -1)
            })
            val selected = idx == selectedIdx
            bar.addView(TextView(context).apply {
                text = label
                setTextColor(if (selected) inverse else fg)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                if (selected) background = GradientDrawable().apply {
                    val r = dp(24).toFloat()
                    cornerRadii = when (idx) {
                        0 -> floatArrayOf(r, r, 0f, 0f, 0f, 0f, r, r)
                        labels.lastIndex -> floatArrayOf(0f, 0f, r, r, r, r, 0f, 0f)
                        else -> floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)
                    }
                    setColor(fg)
                }
                layoutParams = LinearLayout.LayoutParams(0, -1, 1f)
                setOnClickListener { onPick(idx) }
            })
        }
        return bar
    }

    private fun tonalButton(text: String, onClick: () -> Unit) = TextView(context).apply {
        this.text = text; setTextColor(fg); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); gravity = Gravity.CENTER; minHeight = dp(50)
        background = cardDrawable()
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) }
        isClickable = true; isFocusable = true
        setOnClickListener { onClick() }
        applyPressScale(this)
    }

    private fun spacer(dpVal: Int) = View(context).apply { layoutParams = LinearLayout.LayoutParams(-1, dp(dpVal)) }

    private fun noteText(text: String) = TextView(context).apply {
        this.text = text; setTextColor(fgMuted); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
        setLineSpacing(dp(2).toFloat(), 1f)
        setPadding(dp(4), dp(8), dp(4), dp(14))
    }

    private fun groupLabel(text: String) = TextView(context).apply {
        this.text = text.uppercase(Locale.US)
        setTextColor(fgMuted)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        letterSpacing = 0.08f
        setPadding(dp(4), dp(18), dp(4), dp(10))
    }

    private fun groupCard() = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = cardDrawable()
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) }
    }

    private fun divider() = View(context).apply {
        setBackgroundColor(MonoUi.border(context))
        layoutParams = LinearLayout.LayoutParams(-1, 1).apply { marginStart = dp(18); marginEnd = dp(18) }
    }

    private fun rowTitle(text: String) = TextView(context).apply {
        this.text = text; setTextColor(fg); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun rowSub(text: String) = TextView(context).apply {
        this.text = text; setTextColor(fgMuted); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        maxLines = 2; ellipsize = TextUtils.TruncateAt.END
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) }
    }

    private fun statusPill(label: String, highlighted: Boolean) = TextView(context).apply {
        text = label; setTextColor(if (highlighted) inverse else fg); setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setPadding(dp(10), dp(4), dp(10), dp(4))
        background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(if (highlighted) fg else ColorUtils.setAlphaComponent(fg, 24)) }
    }

    private fun settingItem(title: String, value: String, onClick: () -> Unit) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL; minimumHeight = dp(64); gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(20), dp(14), dp(20), dp(14)); isClickable = true; isFocusable = true
        setOnClickListener { onClick() }
        addView(rowTitle(title)); addView(rowSub(value))
    }

    // Clean flat hero toggle matching ui2/ui3 (bold title on left + switch on right, zero boxy wrapper).
    private fun masterToggleCard(title: String, sub: String, checked: Boolean, onToggle: (Boolean) -> Unit) =
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(64)
            setPadding(dp(4), dp(4), dp(0), dp(14))
            val textCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(12) }
            }
            textCol.addView(TextView(context).apply {
                text = title
                setTextColor(fg)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 21f)
                typeface = Typeface.create("sans-serif", Typeface.BOLD)
            })
            textCol.addView(rowSub(sub))
            val sw = SwitchCompat(context).apply {
                isChecked = checked; minWidth = dp(48); minHeight = dp(48)
                val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
                thumbTintList = ColorStateList(states, intArrayOf(fg, ColorUtils.setAlphaComponent(fgMuted, 220)))
                trackTintList = ColorStateList(states, intArrayOf(ColorUtils.setAlphaComponent(fg, 90), ColorUtils.setAlphaComponent(fg, 28)))
                setOnClickListener {
                    val want = isChecked
                    if (want) isChecked = false
                    onToggle(want)
                }
            }
            addView(textCol); addView(sw)
        }

    private fun toggleItem(title: String, sub: String, checked: Boolean, onToggle: (Boolean) -> Unit) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(66)
        setPadding(dp(20), dp(14), dp(14), dp(14))
        val textCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(12) }
        }
        textCol.addView(rowTitle(title)); textCol.addView(rowSub(sub))
        val sw = SwitchCompat(context).apply {
            isChecked = checked; minWidth = dp(48); minHeight = dp(48)
            val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
            thumbTintList = ColorStateList(states, intArrayOf(fg, ColorUtils.setAlphaComponent(fgMuted, 220)))
            trackTintList = ColorStateList(states, intArrayOf(ColorUtils.setAlphaComponent(fg, 90), ColorUtils.setAlphaComponent(fg, 28)))
            setOnClickListener {
                val want = isChecked
                if (want) isChecked = false
                onToggle(want)
            }
        }
        addView(textCol); addView(sw)
    }

    private fun pillButton(text: String, onClick: () -> Unit) = TextView(context).apply {
        this.text = text; setTextColor(inverse); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); gravity = Gravity.CENTER; minHeight = dp(52)
        background = GradientDrawable().apply { cornerRadius = dp(26).toFloat(); setColor(fg) }
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) }
        isClickable = true; isFocusable = true
        setOnClickListener { onClick() }
        applyPressScale(this)
    }

    // Curbox-style full-width stadium pill button: leading icon + centered label
    private fun curboxPillButton(iconRes: Int, label: String, onClick: () -> Unit) = FrameLayout(context).apply {
        minimumHeight = dp(60)
        background = GradientDrawable().apply {
            cornerRadius = dp(30).toFloat()
            setColor(MonoUi.cardBg(context))
            setStroke(1, MonoUi.border(context))
        }
        setPadding(dp(20), dp(14), dp(20), dp(14))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) }
        isClickable = true; isFocusable = true
        setOnClickListener { onClick() }
        applyPressScale(this)
        addView(ImageView(context).apply {
            setImageResource(iconRes)
            ImageViewCompat.setImageTintList(this, ColorStateList.valueOf(fgMuted))
            layoutParams = FrameLayout.LayoutParams(dp(20), dp(20), Gravity.START or Gravity.CENTER_VERTICAL)
        })
        addView(TextView(context).apply {
            text = label
            setTextColor(fg)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = FrameLayout.LayoutParams(-1, -2, Gravity.CENTER).apply {
                marginStart = dp(28); marginEnd = dp(28)
            }
        })
    }

    private fun groupToggleSummaryCard(
        title: String,
        meta: String,
        status: String,
        checked: Boolean,
        onToggle: (Boolean) -> Unit,
        onClick: () -> Unit,
    ) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = cardDrawable()
        setPadding(dp(20), dp(18), dp(14), dp(18))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) }
        isClickable = true; isFocusable = true
        setOnClickListener { onClick() }
        applyPressScale(this)
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(12) }
        }
        col.addView(TextView(context).apply {
            text = title; setTextColor(fg); setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
        })
        col.addView(TextView(context).apply {
            text = meta; setTextColor(fgMuted); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) }
        })
        col.addView(TextView(context).apply {
            text = status; setTextColor(if (checked) fg else fgMuted); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) }
        })
        addView(col)
        addView(styledSwitch(checked, onToggle))
    }

    private fun styledSwitch(checked: Boolean, onToggle: (Boolean) -> Unit) = SwitchCompat(context).apply {
        isChecked = checked; minWidth = dp(48); minHeight = dp(48)
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        thumbTintList = ColorStateList(states, intArrayOf(fg, ColorUtils.setAlphaComponent(fgMuted, 220)))
        trackTintList = ColorStateList(states, intArrayOf(ColorUtils.setAlphaComponent(fg, 90), ColorUtils.setAlphaComponent(fg, 28)))
        setOnClickListener {
            val want = isChecked
            if (want) isChecked = false
            onToggle(want)
        }
    }

    private fun cardSectionHeading(text: String) = TextView(context).apply {
        this.text = text; setTextColor(fg); setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) }
    }

    private fun sliderLabel(text: String) = TextView(context).apply {
        this.text = text; setTextColor(fgMuted); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4); bottomMargin = dp(4) }
    }

    private fun innerCardDivider() = View(context).apply {
        setBackgroundColor(MonoUi.border(context))
        layoutParams = LinearLayout.LayoutParams(-1, 1).apply { topMargin = dp(10); bottomMargin = dp(12) }
    }

    private fun colorSwatchRow(label: String, hex: String, onPick: (String) -> Unit) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        isClickable = true; isFocusable = true
        setOnClickListener {
            val presets = listOf("#FFFFFF" to "Pure White", "#F6F4EF" to "Warm Paper", "#D4D2CC" to "Light Stone", "#8A8780" to "Warm Gray", "#1B1A18" to "Matte Charcoal", "#000000" to "Pure Black")
            val checked = presets.indexOfFirst { it.first.equals(hex, ignoreCase = true) }.coerceAtLeast(0)
            MonoUi.showChoiceSheet(context, label, presets.map { "${it.second} (${it.first})" }, checked) { i ->
                onPick(presets[i].first)
            }
        }
        addView(TextView(context).apply {
            text = label; setTextColor(fgMuted); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) }
        })
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(View(context).apply {
                background = GradientDrawable().apply {
                    cornerRadius = dp(10).toFloat()
                    setColor(runCatching { Color.parseColor(hex) }.getOrDefault(Color.WHITE))
                    setStroke(dp(1), ColorUtils.setAlphaComponent(fgMuted, 140))
                }
                layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
            })
            addView(TextView(context).apply {
                text = hex.uppercase(Locale.US)
                setTextColor(fg); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(14) }
            })
        })
    }
}
