// Portions adapted from curbox-android (GPL-3.0-or-later) for offline use in MonoLauncher.
package app.olauncher.reducers

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.telecom.TelecomManager
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import androidx.core.app.NotificationCompat
import app.olauncher.MainActivity
import app.olauncher.R
import app.olauncher.helper.appUsagePermissionGranted
import app.olauncher.helper.usageStats.EventLogWrapper
import java.util.Calendar
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

object ReducerEngine {
    private const val CHANNEL_FOCUS = "mono_focus"
    private const val CHANNEL_NUDGES = "mono_nudges"
    private const val NOTIF_FOCUS_ID = 7101
    private const val NOTIF_NUDGE_ID = 7102

    private val handler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newSingleThreadExecutor()

    private var serviceRef: AccessibilityService? = null
    private var state: ReducerState = ReducerState()
    private var compiledKeywords: CompiledKeywords = KeywordMatcher.compile(emptyList())
    private var lastKeywordsRaw: List<String> = emptyList()

    private var screenReceiverRegistered = false
    private var isScreenOn = true
    private var currentPkg: String? = null
    private var lastBlockAt = 0L
    private var lastReelCheckAt = 0L
    private var lastUrlCheckAt = 0L
    private var lastReelKey = ""
    private var lastReelCountedAt = 0L
    private var lastUsageRefreshAt = 0L
    private var cachedTodayUsageMs = ConcurrentHashMap<String, Long>()
    private var appUsageRefreshInFlight = false

    // Temporary unlocks granted by ReducerGuardActivity (key -> expiry wall-clock ms)
    private val cooldowns = ConcurrentHashMap<String, Long>()
    private val unlockTimestamps = ConcurrentHashMap<String, MutableList<Long>>()

    // Overlays
    private var grayOverlay: View? = null
    private var mindfulOverlay: TextView? = null
    private var mindfulPkg: String? = null
    private var reelCounterOverlay: TextView? = null
    private var lastCounterKey = ""

    // Sip & Stretch tracking
    private var sipUsedMs = 0L
    private var sipCountingSince = 0L
    private var sipRestingSince = 0L

    // Nudges tracking
    private var sittingStartMs = 0L
    private var sittingReels = 0
    private var lastNudgeAtMs = 0L
    private var nudgesSentToday = 0
    private var nudgesDayKey = -1
    private val recentOpens = ArrayDeque<Long>()

    private var essentialPackages: Set<String> = emptySet()
    private var ownPackage: String = ""

    private val stateListener: (ReducerState) -> Unit = { updated ->
        handler.post { applyState(updated) }
    }

    private val tickRunnable = object : Runnable {
        override fun run() {
            val svc = serviceRef ?: return
            if (!state.hasAnyAccessibilityReducer()) return
            onMinuteTick(svc)
            handler.postDelayed(this, 60_000L - (System.currentTimeMillis() % 60_000L))
        }
    }

    private val sipCheckRunnable = Runnable {
        val svc = serviceRef ?: return@Runnable
        stopSipCounting()
        val cfg = state.sipStretch
        if (cfg.enabled && sipUsedMs >= cfg.usageMinutes * 60_000L) {
            startSipBreak(svc, cfg)
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val svc = serviceRef ?: return
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    isScreenOn = false
                    stopSipCounting()
                    hideMindfulOverlay(svc)
                    hideReelCounter(svc)
                    sittingStartMs = 0L
                    sittingReels = 0
                }
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                    isScreenOn = true
                    val pkg = currentForegroundPkg(svc)
                    if (pkg != null) onForegroundChanged(svc, pkg)
                }
            }
        }
    }

    fun attach(service: AccessibilityService) {
        serviceRef = service
        ownPackage = service.packageName
        isScreenOn = (service.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive
        val dialer = runCatching {
            (service.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager)?.defaultDialerPackage
        }.getOrNull()
        val ime = runCatching {
            Settings.Secure.getString(service.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
                ?.substringBefore('/')
        }.getOrNull()
        essentialPackages = setOfNotNull(
            ownPackage,
            "com.android.systemui",
            "com.android.settings",
            dialer,
            ime,
        )
        createChannels(service)
        ReducerStore.addListener(stateListener)
        if (!screenReceiverRegistered) {
            runCatching {
                val filter = IntentFilter().apply {
                    addAction(Intent.ACTION_SCREEN_OFF)
                    addAction(Intent.ACTION_SCREEN_ON)
                    addAction(Intent.ACTION_USER_PRESENT)
                }
                service.registerReceiver(screenReceiver, filter)
                screenReceiverRegistered = true
            }
        }
        applyState(ReducerStore.get(service))
    }

    fun detach(service: AccessibilityService) {
        ReducerStore.removeListener(stateListener)
        handler.removeCallbacksAndMessages(null)
        if (screenReceiverRegistered) {
            runCatching { service.unregisterReceiver(screenReceiver) }
            screenReceiverRegistered = false
        }
        hideGrayOverlay(service)
        hideMindfulOverlay(service)
        hideReelCounter(service)
        serviceRef = null
    }

    fun grantCooldown(key: String, durationMinutes: Int) {
        val now = System.currentTimeMillis()
        val durMs = durationMinutes.coerceAtLeast(1) * 60_000L
        cooldowns[key] = now + durMs
        val list = unlockTimestamps.getOrPut(key) { mutableListOf() }
        synchronized(list) {
            list.removeAll { now - it > 60 * 60_000L }
            list.add(now)
        }
    }

    fun unlocksUsedLastHour(key: String): Int {
        val now = System.currentTimeMillis()
        val list = unlockTimestamps[key] ?: return 0
        return synchronized(list) {
            list.removeAll { now - it > 60 * 60_000L }
            list.size
        }
    }

    fun hasActiveAccessibilityReducer(): Boolean = state.hasAnyAccessibilityReducer()

    fun applyStateFromUi(context: Context) {
        val updated = ReducerStore.get(context)
        if (serviceRef != null) {
            handler.post { applyState(updated) }
        } else {
            // Keep DND synced even if AccessibilityService is off (Auto DND only needs DND access).
            syncDnd(context, updated)
        }
    }

    private fun applyState(updated: ReducerState) {
        state = updated
        if (updated.keywordBlocker.keywords != lastKeywordsRaw) {
            lastKeywordsRaw = updated.keywordBlocker.keywords
            compiledKeywords = KeywordMatcher.compile(lastKeywordsRaw)
        }
        val svc = serviceRef ?: return
        syncDnd(svc, updated)
        syncFocusNotification(svc, updated)
        if (!updated.grayscale.enabled) hideGrayOverlay(svc)
        if (!updated.mindfulMessage.enabled) hideMindfulOverlay(svc)
        if (!(updated.reelBlocker.enabled && updated.reelBlocker.counterOverlay)) hideReelCounter(svc)
        if (!updated.sipStretch.enabled) {
            stopSipCounting()
            sipUsedMs = 0L
        }
        handler.removeCallbacks(tickRunnable)
        if (updated.hasAnyAccessibilityReducer()) {
            handler.postDelayed(tickRunnable, 2_000L)
            currentForegroundPkg(svc)?.let { updateOverlays(svc, it) }
        } else {
            hideGrayOverlay(svc)
            hideMindfulOverlay(svc)
            hideReelCounter(svc)
        }
    }

    fun onAccessibilityEvent(service: AccessibilityService, event: AccessibilityEvent) {
        if (!state.hasAnyAccessibilityReducer()) return
        val type = event.eventType
        val pkg = event.packageName?.toString() ?: return
        if (pkg == ownPackage && type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        if (pkg == ownPackage && grayOverlay != null &&
            service.rootInActiveWindow?.packageName?.toString() != ownPackage
        ) return

        when (type) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                if (pkg == "com.android.systemui") return
                if (pkg != currentPkg) onForegroundChanged(service, pkg)
                checkAppAndFocusBlock(service, pkg)
                if (state.keywordBlocker.enabled) checkWebsiteBlock(service, pkg)
                if (state.reelBlocker.enabled) checkReels(service, pkg, isScroll = false)
            }
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> {
                if (state.reelBlocker.enabled) checkReels(service, pkg, isScroll = true)
            }
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                if (state.keywordBlocker.enabled) checkWebsiteBlock(service, pkg)
                if (state.reelBlocker.enabled) checkReels(service, pkg, isScroll = false)
            }
        }
    }

    private fun onForegroundChanged(service: AccessibilityService, pkg: String) {
        currentPkg = pkg
        if (pkg == ownPackage) {
            hideGrayOverlay(service)
            hideMindfulOverlay(service)
            hideReelCounter(service)
            stopSipCounting()
            sittingStartMs = 0L
            sittingReels = 0
            return
        }

        // Refresh usage cache lazily (max once per 60s when needed)
        val needsUsage = (state.appBlocker.enabled && state.appBlocker.dailyLimitMinutes > 0) ||
            state.mindfulMessage.enabled
        if (needsUsage) refreshTodayUsageIfStale(service)

        // Sip & Stretch
        val sip = state.sipStretch
        if (sip.enabled) {
            if (sip.breakEndsAtMs > System.currentTimeMillis()) {
                if (pkg !in essentialPackages) launchBreakScreen(service, sip.breakEndsAtMs)
            } else {
                stopSipCounting()
                if (pkg in sip.packages) startSipCounting(sip)
            }
        }

        // Nudges sitting tracking
        if (state.nudges.enabled && isDistractingForNudge(pkg)) {
            val now = System.currentTimeMillis()
            if (sittingStartMs == 0L) sittingStartMs = now
            recentOpens.addLast(now)
            while (recentOpens.isNotEmpty() && now - recentOpens.first() > 60 * 60_000L) {
                recentOpens.removeFirst()
            }
            if (recentOpens.size >= state.nudges.intensity.opensPerHour) {
                maybePostNudge(service, "You opened distracting apps ${recentOpens.size} times this hour.")
                recentOpens.clear()
            }
        } else {
            sittingStartMs = 0L
            sittingReels = 0
        }

        updateOverlays(service, pkg)
    }

    private fun updateOverlays(service: AccessibilityService, pkg: String) {
        val nowMin = currentMinutesOfDay()

        // Grayscale overlay (uses TYPE_ACCESSIBILITY_OVERLAY, no SYSTEM_ALERT_WINDOW needed)
        val gray = state.grayscale
        val shouldGray = gray.enabled &&
            pkg != ownPackage &&
            pkg !in essentialPackages &&
            pkg in gray.packages &&
            (!gray.scheduleEnabled || ScheduleMatcher.isWithinWindow(nowMin, gray.schedule))
        if (shouldGray) showGrayOverlay(service) else hideGrayOverlay(service)

        // Mindful message overlay
        val mindful = state.mindfulMessage
        val shouldMindful = mindful.enabled &&
            isScreenOn &&
            !isKeyguardLocked(service) &&
            pkg in mindful.packages
        if (shouldMindful) {
            showMindfulOverlay(service, pkg, mindful)
        } else {
            hideMindfulOverlay(service)
        }

        // Reel counter hides when leaving supported apps
        if (pkg !in ReducerConstants.REEL_PACKAGES || pkg in state.reelBlocker.excludedPackages) {
            hideReelCounter(service)
        }
    }

    private fun checkAppAndFocusBlock(service: AccessibilityService, pkg: String) {
        if (pkg in essentialPackages) return
        val now = System.currentTimeMillis()

        // 1. Focus mode
        val focus = state.focus
        if (focus.active) {
            if (focus.endsAtMs <= now) {
                advanceFocusPhase(service, focus)
            } else if (!focus.inBreak) {
                val blockedByFocus = when (focus.blockMode) {
                    FocusBlockMode.BLOCK_SELECTED -> pkg in focus.packages
                    FocusBlockMode.BLOCK_ALL_EXCEPT -> pkg !in focus.packages
                }
                if (blockedByFocus && canTriggerBlock(now)) {
                    ReducerStore.recordBlockEvent(service, ReducerConstants.SOURCE_FOCUS, pkg)
                    service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
                    launchBlockScreen(
                        service = service,
                        cooldownKey = "focus:$pkg",
                        source = ReducerConstants.SOURCE_FOCUS,
                        target = pkg,
                        title = service.getString(R.string.guard_focus_title),
                        subtitle = service.getString(R.string.guard_focus_sub),
                        unlockMethod = UnlockMethod.STRICT,
                        waitSeconds = 0,
                        unlockMinutes = 0,
                        sentence = "",
                        unlockCap = 0,
                    )
                    return
                }
            }
        }

        // 2. App blocker
        val app = state.appBlocker
        if (!app.enabled || pkg !in app.packages) return
        if (app.scheduleEnabled && !ScheduleMatcher.isWithinWindow(currentMinutesOfDay(), app.schedule)) return
        val key = "app:$pkg"
        if (isCooldownActive(key, now)) return

        if (app.dailyLimitMinutes > 0 && ReducerPermissions.isGranted(service, ReducerKey.USAGE)) {
            val used = cachedTodayUsageMs[pkg] ?: 0L
            if (used < app.dailyLimitMinutes * 60_000L) {
                refreshTodayUsageIfStale(service)
                return
            }
        }

        if (canTriggerBlock(now)) {
            ReducerStore.recordBlockEvent(service, ReducerConstants.SOURCE_APP, pkg)
            service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
            launchBlockScreen(
                service = service,
                cooldownKey = key,
                source = ReducerConstants.SOURCE_APP,
                target = pkg,
                title = appLabel(service, pkg),
                subtitle = if (app.dailyLimitMinutes > 0) {
                    service.getString(R.string.guard_limit_reached, app.dailyLimitMinutes)
                } else {
                    service.getString(R.string.guard_app_blocked)
                },
                unlockMethod = app.unlockMethod,
                waitSeconds = app.waitSeconds,
                unlockMinutes = app.unlockDurationMinutes,
                sentence = app.unlockSentence,
                unlockCap = app.maxUnlocksPerHour,
            )
        }
    }

    private fun checkWebsiteBlock(service: AccessibilityService, pkg: String) {
        if (compiledKeywords.isEmpty) return
        val urlBarId = ReducerConstants.URL_BAR_ID_MAP[pkg] ?: return
        val now = SystemClock.uptimeMillis()
        if (now - lastUrlCheckAt < 380L) return
        lastUrlCheckAt = now

        val root = service.rootInActiveWindow ?: return
        val urlText = try {
            findTextById(root, urlBarId)
        } finally {
            @Suppress("DEPRECATION")
            root.recycle()
        } ?: return

        if (urlText.startsWith("about:") || urlText.startsWith("chrome://")) return
        if (!compiledKeywords.matches(urlText)) return

        val key = "web:${urlText.substringBefore('/').lowercase()}"
        val wallNow = System.currentTimeMillis()
        if (isCooldownActive(key, wallNow)) return
        if (!canTriggerBlock(wallNow)) return

        ReducerStore.recordBlockEvent(service, ReducerConstants.SOURCE_WEBSITE, pkg, urlText.take(80))
        if (!replaceUrlBarWithBlank(service, pkg, urlBarId)) {
            service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        }
        val kw = state.keywordBlocker
        launchBlockScreen(
            service = service,
            cooldownKey = key,
            source = ReducerConstants.SOURCE_WEBSITE,
            target = urlText.take(64),
            title = service.getString(R.string.guard_site_title),
            subtitle = urlText.take(64),
            unlockMethod = kw.unlockMethod,
            waitSeconds = kw.waitSeconds,
            unlockMinutes = kw.unlockDurationMinutes,
            sentence = state.appBlocker.unlockSentence,
            unlockCap = 0,
        )
    }

    private fun replaceUrlBarWithBlank(
        service: AccessibilityService,
        pkg: String,
        urlBarId: String,
    ): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        return runCatching {
            val root = service.rootInActiveWindow ?: return false
            if (root.packageName?.toString() != pkg) return false
            val nodes = root.findAccessibilityNodeInfosByViewId(urlBarId)
            val bar = nodes?.firstOrNull() ?: return false
            if (!bar.isEditable) return false
            bar.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            bar.refresh()
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "about:blank")
            }
            bar.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) &&
                bar.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }.getOrDefault(false)
    }

    // Native reel detection adapted from curbox-android's ReelAppConfig view IDs (zero scripting VM bloat).
    private fun checkReels(service: AccessibilityService, pkg: String, isScroll: Boolean) {
        val reel = state.reelBlocker
        if (pkg !in ReducerConstants.REEL_PACKAGES || pkg in reel.excludedPackages) return
        val nowUptime = SystemClock.uptimeMillis()
        if (!isScroll && nowUptime - lastReelCheckAt < 500L) return
        lastReelCheckAt = nowUptime

        val root = service.rootInActiveWindow ?: return
        val signature: String? = try {
            detectReelSignature(pkg, root, reel.allowInstagramDmReels)
        } finally {
            @Suppress("DEPRECATION")
            root.recycle()
        }

        if (signature == null) {
            hideReelCounter(service)
            return
        }

        // Count unique reel transitions
        var countToday = ReducerStore.getTodayReelCount(service)
        if (signature.isNotBlank() && signature != lastReelKey && nowUptime - lastReelCountedAt > 800L) {
            lastReelKey = signature
            lastReelCountedAt = nowUptime
            countToday = ReducerStore.incrementReelCount(service)
            sittingReels++
            if (mindfulOverlay != null && mindfulPkg == pkg) {
                showMindfulOverlay(service, pkg, state.mindfulMessage)
            }
            val nudgeCfg = state.nudges
            if (nudgeCfg.enabled && sittingReels >= nudgeCfg.intensity.reelStreak) {
                maybePostNudge(service, "You scrolled $sittingReels short videos in a row.")
                sittingReels = 0
            }
        }

        if (reel.counterOverlay) {
            showReelCounter(service, countToday)
        } else {
            hideReelCounter(service)
        }

        if (!reel.blockReels) return
        val wallNow = System.currentTimeMillis()
        val key = "reel:$pkg"
        if (isCooldownActive(key, wallNow)) return
        if (reel.dailyReelLimit > 0 && countToday < reel.dailyReelLimit) return

        if (canTriggerBlock(wallNow)) {
            ReducerStore.recordBlockEvent(service, ReducerConstants.SOURCE_REEL, pkg, "$countToday reels")
            service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            launchBlockScreen(
                service = service,
                cooldownKey = key,
                source = ReducerConstants.SOURCE_REEL,
                target = appLabel(service, pkg),
                title = service.getString(R.string.guard_reel_title),
                subtitle = if (reel.dailyReelLimit > 0) {
                    service.getString(R.string.guard_reel_limit_sub, countToday)
                } else {
                    service.getString(R.string.guard_reel_blocked_sub)
                },
                unlockMethod = reel.unlockMethod,
                waitSeconds = reel.waitSeconds,
                unlockMinutes = reel.unlockDurationMinutes,
                sentence = state.appBlocker.unlockSentence,
                unlockCap = 0,
            )
        }
    }

    private fun detectReelSignature(
        pkg: String,
        root: AccessibilityNodeInfo,
        allowInstagramDm: Boolean,
    ): String? {
        fun hasVisible(viewId: String): Boolean {
            val nodes = root.findAccessibilityNodeInfosByViewId(viewId) ?: return false
            val rect = Rect()
            return nodes.any { n ->
                if (!n.isVisibleToUser) return@any false
                n.getBoundsInScreen(rect)
                rect.height() > 100 && rect.width() > 100
            }
        }

        return when (pkg) {
            "com.instagram.android", "com.myinsta.android" -> {
                if (!hasVisible("$pkg:id/clips_viewer_view_pager")) return null
                if (allowInstagramDm && hasVisible("$pkg:id/reply_bar_container_scroll_view")) return null
                findTextById(root, "$pkg:id/clips_author_username")
                    ?: findTextById(root, "$pkg:id/clips_caption_component")
                    ?: "ig"
            }
            "com.google.android.youtube", "app.revanced.android.youtube", "app.morphe.android.youtube" -> {
                if (!hasVisible("$pkg:id/reel_recycler")) return null
                findTextById(root, "$pkg:id/reel_player_page_content")
                    ?: findDescContaining(root, "Go to channel")
                    ?: "yt"
            }
            "com.snapchat.android" -> {
                if (!hasVisible("com.snapchat.android:id/spotlight_container")) return null
                findTextById(root, "com.snapchat.android:id/chrome_title") ?: "snap"
            }
            "com.zhiliaoapp.musically" -> {
                if (!hasVisible("com.zhiliaoapp.musically:id/view_pager_layout_wrapper")) return null
                findTextById(root, "com.zhiliaoapp.musically:id/title") ?: "tt"
            }
            "com.facebook.katana" -> {
                if (findDescContaining(root, "Reels tab details") != null) return "fb_reel"
                null
            }
            else -> null
        }
    }

    private fun findTextById(root: AccessibilityNodeInfo, id: String): String? {
        val nodes = runCatching { root.findAccessibilityNodeInfosByViewId(id) }.getOrNull() ?: return null
        for (n in nodes) {
            val t = n.text?.toString()?.trim()
            if (!t.isNullOrEmpty() && n.isVisibleToUser) return t
            val cd = n.contentDescription?.toString()?.trim()
            if (!cd.isNullOrEmpty() && n.isVisibleToUser) return cd
        }
        return null
    }

    private fun findDescContaining(root: AccessibilityNodeInfo, needle: String, depth: Int = 0): String? {
        if (depth > 8) return null
        val desc = root.contentDescription?.toString()
        if (desc != null && desc.contains(needle, ignoreCase = true) && root.isVisibleToUser) return desc
        for (i in 0 until root.childCount) {
            val child = root.getChild(i) ?: continue
            val hit = findDescContaining(child, needle, depth + 1)
            if (hit != null) return hit
        }
        return null
    }

    // Overlays

    private fun showGrayOverlay(service: AccessibilityService) {
        if (grayOverlay != null) return
        val view = View(service).apply {
            setBackgroundColor(Color.argb(148, 128, 128, 128))
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) setFitInsetsTypes(0)
        }
        runCatching {
            val wm = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            wm.addView(view, params)
            grayOverlay = view
        }
    }

    private fun hideGrayOverlay(service: AccessibilityService) {
        val view = grayOverlay ?: return
        grayOverlay = null
        runCatching {
            (service.getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(view)
        }
    }

    private fun showMindfulOverlay(
        service: AccessibilityService,
        pkg: String,
        config: MindfulMessageConfig,
    ) {
        val text = config.template
            .replace("{app}", appLabel(service, pkg))
            .replace("{time_today}", UsageFormatter.formatDuration(cachedTodayUsageMs[pkg] ?: 0L))
            .replace("{reels_today}", ReducerStore.getTodayReelCount(service).toString())

        val existing = mindfulOverlay
        if (existing != null) {
            mindfulPkg = pkg
            existing.text = text
            return
        }

        val overlayType = if (Settings.canDrawOverlays(service) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        }
        val d = service.resources.displayMetrics.density
        val pill = TextView(service).apply {
            this.text = text
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding((14 * d).toInt(), (8 * d).toInt(), (14 * d).toInt(), (8 * d).toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 20 * d
                setColor(Color.argb(215, 18, 20, 24))
                setStroke((1 * d).toInt(), Color.argb(55, 255, 255, 255))
            }
            setOnClickListener { hideMindfulOverlay(service) }
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = (48 * d).toInt()
        }
        runCatching {
            val wm = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            wm.addView(pill, params)
            mindfulOverlay = pill
            mindfulPkg = pkg
        }
    }

    private fun hideMindfulOverlay(service: AccessibilityService) {
        val v = mindfulOverlay ?: return
        mindfulOverlay = null
        mindfulPkg = null
        runCatching {
            (service.getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(v)
        }
    }

    private fun showReelCounter(service: AccessibilityService, count: Int) {
        val cfg = ReducerStore.get(service).reelBlocker
        if (cfg.checkpointsOnly && (count <= 0 || count % cfg.checkpointInterval.coerceAtLeast(1) != 0)) {
            hideReelCounter(service)
            return
        }
        val label = if (cfg.counterTextSizeSp >= 48) "$count" else "$count reels"
        val styleKey = "$label|${cfg.counterTextSizeSp}|${cfg.counterTextOpacity}|${cfg.counterTextColor}|${cfg.counterBgColor}|${cfg.counterBgOpacity}|${cfg.counterPosition}"
        if (styleKey == lastCounterKey && reelCounterOverlay != null) return
        val d = service.resources.displayMetrics.density
        val textColorBase = runCatching { Color.parseColor(cfg.counterTextColor) }.getOrDefault(Color.WHITE)
        val bgColorBase = runCatching { Color.parseColor(cfg.counterBgColor) }.getOrDefault(Color.BLACK)
        val textAlpha = (cfg.counterTextOpacity.coerceIn(10, 100) * 255) / 100
        val bgAlpha = (cfg.counterBgOpacity.coerceIn(0, 100) * 255) / 100
        val textColor = (textColorBase and 0x00FFFFFF) or (textAlpha shl 24)
        val bgColor = (bgColorBase and 0x00FFFFFF) or (bgAlpha shl 24)
        val grav = when (cfg.counterPosition) {
            "top_left" -> Gravity.TOP or Gravity.START
            "top_center" -> Gravity.TOP or Gravity.CENTER_HORIZONTAL
            "center" -> Gravity.CENTER
            "bottom_center" -> Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            else -> Gravity.TOP or Gravity.END
        }
        val yOff = if (cfg.counterPosition == "center") 0 else (88 * d).toInt()
        val xOff = if (cfg.counterPosition == "top_left" || cfg.counterPosition == "top_right") (16 * d).toInt() else 0

        val prevKey = lastCounterKey
        lastCounterKey = styleKey
        val existing = reelCounterOverlay
        if (existing != null && prevKey.substringAfter('|') == styleKey.substringAfter('|')) {
            existing.text = label
            return
        }
        if (existing != null) hideReelCounter(service)
        lastCounterKey = styleKey

        val badge = TextView(service).apply {
            text = label
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, cfg.counterTextSizeSp.toFloat())
            fontFeatureSettings = "tnum"
            setPadding((14 * d).toInt(), (8 * d).toInt(), (14 * d).toInt(), (8 * d).toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 18 * d
                setColor(bgColor)
                if (bgAlpha > 0) setStroke((1 * d).toInt(), Color.argb(40, 255, 255, 255))
            }
        }
        val overlayType = if (Settings.canDrawOverlays(service) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = grav
            x = xOff
            y = yOff
        }
        runCatching {
            (service.getSystemService(Context.WINDOW_SERVICE) as WindowManager).addView(badge, params)
            reelCounterOverlay = badge
        }
    }

    private fun hideReelCounter(service: AccessibilityService) {
        val v = reelCounterOverlay ?: return
        reelCounterOverlay = null
        lastCounterKey = ""
        runCatching {
            (service.getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(v)
        }
    }

    // Periodic tick: Auto DND, Focus expiration, Nudges

    private fun onMinuteTick(service: AccessibilityService) {
        syncDnd(service, state)
        val focus = state.focus
        if (focus.active && focus.endsAtMs <= System.currentTimeMillis()) {
            advanceFocusPhase(service, focus)
        }
        val sip = state.sipStretch
        if (sip.enabled && sip.breakEndsAtMs in 1..System.currentTimeMillis()) {
            ReducerStore.update(service) { it.copy(sipStretch = it.sipStretch.copy(breakEndsAtMs = 0L)) }
        }
        val nudge = state.nudges
        val pkg = currentPkg
        if (nudge.enabled && isScreenOn && pkg != null && isDistractingForNudge(pkg) && sittingStartMs > 0L) {
            val satMin = (System.currentTimeMillis() - sittingStartMs) / 60_000L
            if (satMin >= nudge.intensity.sessionMinutes) {
                val reason = nudge.reason.takeIf { it.isNotBlank() }?.let { " — $it" } ?: ""
                maybePostNudge(service, "You've been in ${appLabel(service, pkg)} for ${satMin}m$reason.")
                sittingStartMs = System.currentTimeMillis()
            } else if (nudge.lateNightEnabled && isPastBedtime(nudge.bedtimeMinutes)) {
                maybePostNudge(service, "Past your bedtime (${ScheduleMatcher.formatMinutes(nudge.bedtimeMinutes)}). Time to wind down?")
            }
        }
    }

    private fun isPastBedtime(bedtimeMinutes: Int): Boolean {
        val now = currentMinutesOfDay()
        val window = TimeWindow(bedtimeMinutes, (bedtimeMinutes + 300) % 1440)
        return ScheduleMatcher.isWithinWindow(now, window)
    }

    private fun advanceFocusPhase(service: AccessibilityService, focus: FocusConfig) {
        if (!focus.inBreak) ReducerStore.addFocusMinutes(service, focus.durationMinutes)
        if (!focus.pomodoroEnabled) {
            ReducerStore.update(service) { it.copy(focus = it.focus.copy(active = false, inBreak = false, endsAtMs = 0L)) }
            return
        }
        val now = System.currentTimeMillis()
        if (!focus.inBreak) {
            if (focus.currentRound >= focus.totalRounds) {
                ReducerStore.update(service) { it.copy(focus = it.focus.copy(active = false, inBreak = false, currentRound = 1, endsAtMs = 0L)) }
            } else {
                ReducerStore.update(service) {
                    it.copy(focus = it.focus.copy(inBreak = true, endsAtMs = now + it.focus.breakMinutes * 60_000L))
                }
            }
        } else {
            ReducerStore.update(service) {
                it.copy(focus = it.focus.copy(inBreak = false, currentRound = it.focus.currentRound + 1, endsAtMs = now + it.focus.durationMinutes * 60_000L))
            }
        }
    }

    private fun syncDnd(context: Context, s: ReducerState) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (!nm.isNotificationPolicyAccessGranted) return
        val autoWant = s.autoDnd.enabled && ScheduleMatcher.isWithinWindow(currentMinutesOfDay(), s.autoDnd.schedule)
        val focusWant = s.focus.active && !s.focus.inBreak && s.focus.autoDnd && s.focus.endsAtMs > System.currentTimeMillis()
        val wantDnd = autoWant || focusWant
        val byUs = ReducerStore.isDndTurnedOnByUs(context)
        if (wantDnd && nm.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALL) {
            nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
            ReducerStore.setDndTurnedOnByUs(context, true)
        } else if (!wantDnd && byUs && nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL) {
            nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
            ReducerStore.setDndTurnedOnByUs(context, false)
        }
    }

    private fun startSipCounting(cfg: SipStretchConfig) {
        if (sipCountingSince != 0L) return
        val now = SystemClock.elapsedRealtime()
        if (sipRestingSince != 0L && now - sipRestingSince >= cfg.breakMinutes * 60_000L) sipUsedMs = 0L
        sipRestingSince = 0L
        sipCountingSince = now
        val remaining = (cfg.usageMinutes * 60_000L - sipUsedMs).coerceAtLeast(1_000L)
        handler.removeCallbacks(sipCheckRunnable)
        handler.postDelayed(sipCheckRunnable, remaining)
    }

    private fun stopSipCounting() {
        handler.removeCallbacks(sipCheckRunnable)
        if (sipCountingSince == 0L) return
        val now = SystemClock.elapsedRealtime()
        sipUsedMs += now - sipCountingSince
        sipCountingSince = 0L
        sipRestingSince = now
    }

    private fun startSipBreak(service: AccessibilityService, cfg: SipStretchConfig) {
        sipUsedMs = 0L
        val endMs = System.currentTimeMillis() + cfg.breakMinutes * 60_000L
        ReducerStore.update(service) { it.copy(sipStretch = it.sipStretch.copy(breakEndsAtMs = endMs)) }
        launchBreakScreen(service, endMs)
    }

    private fun isDistractingForNudge(pkg: String): Boolean =
        pkg in state.appBlocker.packages || pkg in ReducerConstants.REEL_PACKAGES

    private fun maybePostNudge(service: AccessibilityService, message: String) {
        val nm = service.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL) return
        val audio = service.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (audio.mode == AudioManager.MODE_IN_CALL || audio.mode == AudioManager.MODE_IN_COMMUNICATION) return
        if (!ReducerPermissions.isGranted(service, ReducerKey.NOTIFICATIONS)) return

        val day = Calendar.getInstance().get(Calendar.DAY_OF_YEAR)
        if (day != nudgesDayKey) {
            nudgesDayKey = day
            nudgesSentToday = 0
        }
        val intensity = state.nudges.intensity
        val now = System.currentTimeMillis()
        if (nudgesSentToday >= intensity.dailyCap) return
        if (lastNudgeAtMs != 0L && now - lastNudgeAtMs < intensity.gapMinutes * 60_000L) return
        lastNudgeAtMs = now
        nudgesSentToday++

        val openIntent = PendingIntent.getActivity(
            service, 0,
            Intent(service, ReducerGuardActivity::class.java).putExtra(ReducerGuardActivity.EXTRA_MODE, ReducerGuardActivity.MODE_URGE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notif = NotificationCompat.Builder(service, CHANNEL_NUDGES)
            .setSmallIcon(R.drawable.ic_settings_home)
            .setContentTitle(service.getString(R.string.nudge_notif_title))
            .setContentText(message)
            .setContentIntent(openIntent)
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(NOTIF_NUDGE_ID, notif) }
    }

    private fun syncFocusNotification(service: Context, s: ReducerState) {
        val nm = service.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val f = s.focus
        if (!f.active || f.endsAtMs <= System.currentTimeMillis() || !ReducerPermissions.isGranted(service, ReducerKey.NOTIFICATIONS)) {
            nm.cancel(NOTIF_FOCUS_ID)
            return
        }
        val title = if (f.inBreak) service.getString(R.string.focus_break_active) else service.getString(R.string.focus_mode_active)
        val minLeft = ((f.endsAtMs - System.currentTimeMillis()) / 60_000L + 1).coerceAtLeast(1)
        val openIntent = PendingIntent.getActivity(
            service, 1,
            Intent(service, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notif = NotificationCompat.Builder(service, CHANNEL_FOCUS)
            .setSmallIcon(R.drawable.ic_settings_home)
            .setContentTitle(title)
            .setContentText("${minLeft}m left · Round ${f.currentRound}/${f.totalRounds}")
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        runCatching { nm.notify(NOTIF_FOCUS_ID, notif) }
    }

    private fun createChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_FOCUS, "Focus timer", NotificationManager.IMPORTANCE_LOW)
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_NUDGES, "Mindful nudges", NotificationManager.IMPORTANCE_DEFAULT)
        )
    }

    private fun launchBlockScreen(
        service: AccessibilityService,
        cooldownKey: String,
        source: String,
        target: String,
        title: String,
        subtitle: String,
        unlockMethod: UnlockMethod,
        waitSeconds: Int,
        unlockMinutes: Int,
        sentence: String,
        unlockCap: Int,
    ) {
        val intent = Intent(service, ReducerGuardActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NO_ANIMATION
            putExtra(ReducerGuardActivity.EXTRA_MODE, ReducerGuardActivity.MODE_BLOCK)
            putExtra(ReducerGuardActivity.EXTRA_COOLDOWN_KEY, cooldownKey)
            putExtra(ReducerGuardActivity.EXTRA_SOURCE, source)
            putExtra(ReducerGuardActivity.EXTRA_TARGET, target)
            putExtra(ReducerGuardActivity.EXTRA_TITLE, title)
            putExtra(ReducerGuardActivity.EXTRA_SUBTITLE, subtitle)
            putExtra(ReducerGuardActivity.EXTRA_UNLOCK_METHOD, unlockMethod.name)
            putExtra(ReducerGuardActivity.EXTRA_WAIT_SECONDS, waitSeconds)
            putExtra(ReducerGuardActivity.EXTRA_UNLOCK_MINUTES, unlockMinutes)
            putExtra(ReducerGuardActivity.EXTRA_SENTENCE, sentence)
            putExtra(ReducerGuardActivity.EXTRA_UNLOCK_CAP, unlockCap)
        }
        runCatching { service.startActivity(intent) }
    }

    private fun launchBreakScreen(service: AccessibilityService, breakEndsAtMs: Long) {
        service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
        val intent = Intent(service, ReducerGuardActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(ReducerGuardActivity.EXTRA_MODE, ReducerGuardActivity.MODE_BREAK)
            putExtra(ReducerGuardActivity.EXTRA_BREAK_END_MS, breakEndsAtMs)
        }
        runCatching { service.startActivity(intent) }
    }

    private fun refreshTodayUsageIfStale(context: Context) {
        val now = System.currentTimeMillis()
        if (appUsageRefreshInFlight || now - lastUsageRefreshAt < 60_000L) return
        if (!ReducerPermissions.isGranted(context, ReducerKey.USAGE)) return
        appUsageRefreshInFlight = true
        ioExecutor.execute {
            runCatching {
                val wrapper = EventLogWrapper(context.applicationContext)
                val cal = Calendar.getInstance().apply {
                    set(Calendar.HOUR_OF_DAY, 0)
                    set(Calendar.MINUTE, 0)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }
                val stats = wrapper.aggregateForegroundStats(
                    wrapper.getForegroundStatsByTimestamps(cal.timeInMillis, System.currentTimeMillis())
                )
                val next = ConcurrentHashMap<String, Long>()
                stats.forEach { next[it.applicationId] = it.timeUsed }
                cachedTodayUsageMs = next
                lastUsageRefreshAt = System.currentTimeMillis()
            }
            appUsageRefreshInFlight = false
        }
    }

    private fun currentForegroundPkg(service: AccessibilityService): String? =
        runCatching { service.rootInActiveWindow?.packageName?.toString() }.getOrNull()

    private fun isKeyguardLocked(context: Context): Boolean =
        (context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager).isKeyguardLocked

    private fun isCooldownActive(key: String, now: Long): Boolean {
        val end = cooldowns[key] ?: return false
        if (now >= end) {
            cooldowns.remove(key)
            return false
        }
        return true
    }

    private fun canTriggerBlock(now: Long): Boolean {
        if (now - lastBlockAt < 1200L) return false
        lastBlockAt = now
        return true
    }

    private fun currentMinutesOfDay(): Int {
        val cal = Calendar.getInstance()
        return cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
    }

    private fun appLabel(context: Context, pkg: String): String =
        runCatching {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        }.getOrDefault(pkg.substringAfterLast('.'))
}
