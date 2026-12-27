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
import android.graphics.Typeface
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
import android.view.animation.PathInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import app.olauncher.MainActivity
import app.olauncher.R
import app.olauncher.helper.appUsagePermissionGranted
import app.olauncher.helper.isEinkDisplay
import app.olauncher.helper.isSystemAnimationsDisabled
import app.olauncher.helper.usageStats.EventLogWrapper
import java.util.Calendar
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

object ReducerEngine {
    private const val CHANNEL_FOCUS = "mono_focus"
    private const val CHANNEL_NUDGES = "mono_nudges"
    private const val NOTIF_FOCUS_ID = 7101
    private const val NOTIF_NUDGE_ID = 7102

    private val handler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newSingleThreadExecutor()

    @Volatile
    private var serviceRef: AccessibilityService? = null
    @Volatile
    private var state: ReducerState = ReducerState()
    @Volatile
    private var compiledKeywords: CompiledKeywords = KeywordMatcher.compile(emptyList())
    private var lastKeywordsRaw: List<String> = emptyList()

    private var screenReceiverRegistered = false
    private var isScreenOn = true
    private var currentPkg: String? = null
    private var lastBlockAt = 0L
    private var lastReelCheckAt = 0L
    private var lastUrlCheckAt = 0L
    private val reelTracker = ReelCounterTracker()

    // Conflated background scan slots keep Binder IPC off the UI thread during rapid scrolling.
    private val reelScanPending = AtomicBoolean(false)
    @Volatile private var pendingReelPkg: String? = null
    @Volatile private var pendingReelType: Int = 0
    @Volatile private var pendingReelFromIndex: Int = -1
    @Volatile private var pendingSettlePkg: String? = null
    @Volatile private var pendingSettleType: Int = 0
    @Volatile private var pendingSettleFromIndex: Int = -1
    @Volatile private var lastActiveReelPkg: String? = null
    @Volatile private var lastDispatchedReelActive = false
    @Volatile private var lastDispatchedReelCount = -1
    private val webScanPending = AtomicBoolean(false)
    @Volatile private var pendingWebPkg: String? = null

    private val reelSettleRunnable = Runnable {
        val pkg = pendingSettlePkg ?: return@Runnable
        pendingSettlePkg = null
        enqueueReelScan(pkg, pendingSettleType, pendingSettleFromIndex, force = true)
    }
    private val reelScanRunnable = Runnable {
        reelScanPending.set(false)
        val svc = serviceRef ?: return@Runnable
        val pkg = pendingReelPkg ?: return@Runnable
        if (!state.reelBlocker.enabled) return@Runnable
        runReelCheck(svc, pkg, pendingReelType, pendingReelFromIndex)
    }
    private val webScanRunnable = Runnable {
        webScanPending.set(false)
        val svc = serviceRef ?: return@Runnable
        val pkg = pendingWebPkg ?: return@Runnable
        if (!state.keywordBlocker.enabled) return@Runnable
        runWebsiteCheck(svc, pkg)
    }
    private var lastUsageRefreshAt = 0L
    private var cachedTodayUsageMs = ConcurrentHashMap<String, Long>()
    @Volatile private var cachedTodayTotalMs = 0L
    private var appUsageRefreshInFlight = false

    // UI Hider (native Kotlin port of Curbox's 7 preset rules)
    private val uiHider = UiHiderEngine()
    private val uiHiderScanPending = AtomicBoolean(false)
    @Volatile private var pendingUiHiderPkg: String? = null
    @Volatile private var pendingUiHiderForce = false
    private val uiHiderRetryRunnables = ArrayList<Runnable>(4)
    private val uiHiderScanRunnable = Runnable {
        uiHiderScanPending.set(false)
        val svc = serviceRef ?: return@Runnable
        val pkg = pendingUiHiderPkg ?: return@Runnable
        val force = pendingUiHiderForce
        pendingUiHiderForce = false
        val cfg = state.uiHider
        if (!cfg.enabled || pkg !in UiHiderEngine.SUPPORTED_PACKAGES) return@Runnable
        val (w, h) = currentScreenSize(svc)
        uiHider.evaluate(svc, pkg, cfg, w, h, force)
    }

    // Temporary unlocks granted by ReducerGuardActivity (key -> expiry wall-clock ms)
    private val cooldowns = ConcurrentHashMap<String, Long>()
    private val unlockTimestamps = ConcurrentHashMap<String, MutableList<Long>>()

    // Overlays
    private var grayOverlay: View? = null
    private var grayRemoving = false
    private var mindfulOverlay: LinearLayout? = null
    private var mindfulText: TextView? = null
    private var mindfulParams: WindowManager.LayoutParams? = null
    private var mindfulPkg: String? = null
    private var mindfulAppLabel: String = ""
    private var mindfulSessionStartMs = 0L
    private var mindfulRemoving = false
    private var lastMindfulCfg: MindfulMessageConfig? = null
    private val mindfulTickRunnable = object : Runnable {
        override fun run() {
            val svc = serviceRef ?: return
            val pkg = mindfulPkg ?: return
            if (!isScreenOn || mindfulOverlay == null || !state.mindfulMessage.enabled) return
            updateMindfulText(svc, pkg, state.mindfulMessage)
            handler.postDelayed(this, 1_000L)
        }
    }
    private var reelCounterOverlay: LinearLayout? = null
    private var reelCounterText: TextView? = null
    private var reelCounterParams: WindowManager.LayoutParams? = null
    private var reelCounterVisible = false
    private var reelCounterRemoving = false
    private var lastCounterCount = -1
    private var lastCounterCfg: ReelBlockerConfig? = null
    @Volatile private var cachedScreenW = 0
    @Volatile private var cachedScreenH = 0
    private val counterEnterInterpolator = PathInterpolator(0.05f, 0.7f, 0.1f, 1f)
    private val counterExitInterpolator = PathInterpolator(0.3f, 0f, 1f, 1f)
    private val counterTickInterpolator = PathInterpolator(0.2f, 0f, 0f, 1f)

    // Sip & Stretch tracking
    private var sipUsedMs = 0L
    private var sipCountingSince = 0L
    private var sipRestingSince = 0L

    private val HARD_MESSAGES = listOf(
        "Already gave up? Is that all you can do?",
        "I thought you were different.",
        "Getting distracted again? Imagine yourself begging and being homeless, don't give up baka!",
        "Opening again? Wanna be useless in the future?",
        "Hope you have a better goal before opening this.",
        "Don't forget why she left you! Put the phone aside and lock in.",
        "Look at you. Folding to an app built to keep you broke and average.",
        "Everyone passing you right now isn't opening this app. Wake up.",
        "Another excuse? Keep lying to yourself — the clock doesn't care.",
        "You swore you'd lock in this week. Was that all just talk?",
        "Five years from now you'll hate the guy who tapped this icon.",
        "Zero discipline, maximum excuses. Close it and prove me wrong.",
        "You're choosing mediocrity over your own future right now, baka.",
        "Imagine explaining to your future self why you threw today away for THIS.",
        "Still running from the hard work? Nobody respects a quitter.",
        "Stop crying about being behind when you're willingly wasting your own hours.",
        "Lock in right now, or stay someone people overlook. Your call.",
        "That goal isn't going to hit itself while you rot on a screen.",
        "Weak urge won again? Stand up and take your spine back.",
        "Your competition is grinding while you beg your phone for one more hit.",
        "Don't complain when life stays the same. You picked this distraction.",
        "Put the phone down and go earn the life you keep daydreaming about.",
    )
    private var lastHardMsgIdx = -1
    private var lastBlockNotifAtMs = 0L

    private fun pickHardMessage(): String {
        val pool = HARD_MESSAGES
        if (pool.size == 1) return pool[0]
        var idx = (Math.random() * pool.size).toInt()
        if (idx == lastHardMsgIdx) idx = (idx + 1) % pool.size
        lastHardMsgIdx = idx
        return pool[idx]
    }

    // Nudges tracking
    private var sittingStartMs = 0L
    private var sittingReels = 0
    private var lastNudgeAtMs = 0L
    private var nudgesSentToday = 0
    private var nudgesDayKey = -1
    private val recentOpens = ArrayDeque<Long>()

    private var essentialPackages: Set<String> = emptySet()
    private var transientPackages: Set<String> = emptySet()
    private var ownPackage: String = ""
    private val reelHideDebounceRunnable = Runnable {
        serviceRef?.let { hideReelCounter(it) }
    }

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
                    hideMindfulOverlay(svc, immediate = true)
                    hideReelCounter(svc, immediate = true)
                    cancelUiHiderRetries()
                    uiHider.clearAll(svc, immediate = true)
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
        transientPackages = setOfNotNull(
            "com.android.systemui",
            "android",
            "com.coloros.smartsidebar",
            "com.oplus.exserviceui",
            ime,
        )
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
        pendingSettlePkg = null
        pendingReelPkg = null
        pendingWebPkg = null
        pendingUiHiderPkg = null
        reelScanPending.set(false)
        webScanPending.set(false)
        uiHiderScanPending.set(false)
        cancelUiHiderRetries()
        lastDispatchedReelActive = false
        lastDispatchedReelCount = -1
        if (screenReceiverRegistered) {
            runCatching { service.unregisterReceiver(screenReceiver) }
            screenReceiverRegistered = false
        }
        hideGrayOverlay(service, immediate = true)
        hideMindfulOverlay(service, immediate = true)
        hideReelCounter(service, immediate = true)
        uiHider.clearAll(service, immediate = true)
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
        if (!updated.grayscale.enabled) hideGrayOverlay(svc, immediate = true)
        if (!updated.mindfulMessage.enabled) {
            hideMindfulOverlay(svc, immediate = true)
        } else if (mindfulOverlay != null) {
            mindfulPkg?.let { showMindfulOverlay(svc, it, updated.mindfulMessage) }
        }
        if (!updated.uiHider.enabled || updated.uiHider.enabledPresetIds.isEmpty()) {
            cancelUiHiderRetries()
            uiHider.clearAll(svc, immediate = true)
        } else {
            currentForegroundPkg(svc)?.let { fgPkg ->
                if (uiHider.hasEnabledRuleFor(fgPkg, updated.uiHider)) {
                    enqueueUiHiderScan(fgPkg, force = true)
                    scheduleUiHiderRetries(fgPkg)
                }
            }
        }
        if (!(updated.reelBlocker.enabled && updated.reelBlocker.counterOverlay)) {
            hideReelCounter(svc, immediate = true)
        } else if (reelCounterOverlay != null) {
            showReelCounter(svc, ReducerStore.getTodayReelCount(svc))
        }
        if (!updated.sipStretch.enabled) {
            stopSipCounting()
            sipUsedMs = 0L
        }
        handler.removeCallbacks(tickRunnable)
        if (updated.hasAnyAccessibilityReducer()) {
            handler.postDelayed(tickRunnable, 2_000L)
            currentForegroundPkg(svc)?.let { updateOverlays(svc, it) }
        } else {
            hideGrayOverlay(svc, immediate = true)
            hideMindfulOverlay(svc, immediate = true)
            hideReelCounter(svc, immediate = true)
            uiHider.clearAll(svc, immediate = true)
        }
    }

    fun onAccessibilityEvent(service: AccessibilityService, event: AccessibilityEvent) {
        val s = state
        if (!s.hasAnyAccessibilityReducer()) return
        val type = event.eventType
        val pkg = event.packageName?.toString() ?: return
        if (pkg == ownPackage && type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        if (pkg == ownPackage && grayOverlay != null && currentForegroundPkg(service) != ownPackage) return

        when (type) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                // Ignore transient IME/system popups so keyboards and sidebars never flicker overlays off/on.
                if (pkg in transientPackages) return
                if (pkg != currentPkg) onForegroundChanged(service, pkg)
                checkAppAndFocusBlock(service, pkg)
                if (s.keywordBlocker.enabled && pkg in ReducerConstants.URL_BAR_ID_MAP && !compiledKeywords.isEmpty) {
                    enqueueWebScan(pkg)
                }
                if (s.reelBlocker.enabled && pkg in ReducerConstants.REEL_PACKAGES && pkg !in s.reelBlocker.excludedPackages) {
                    enqueueReelScan(pkg, type, event.fromIndex, force = true)
                }
                if (uiHider.hasEnabledRuleFor(pkg, s.uiHider)) {
                    enqueueUiHiderScan(pkg, force = true)
                    scheduleUiHiderRetries(pkg)
                }
            }
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> {
                if (s.reelBlocker.enabled && pkg in ReducerConstants.REEL_PACKAGES && pkg !in s.reelBlocker.excludedPackages) {
                    if (reelTracker.onPagerEvent(event)) scheduleReelSettleRecheck(pkg, type, event.fromIndex)
                    enqueueReelScan(pkg, type, event.fromIndex)
                }
                if (uiHider.hasEnabledRuleFor(pkg, s.uiHider)) enqueueUiHiderScan(pkg)
            }
            AccessibilityEvent.TYPE_VIEW_CLICKED -> {
                if (uiHider.hasEnabledRuleFor(pkg, s.uiHider)) {
                    enqueueUiHiderScan(pkg, force = true)
                    scheduleUiHiderRetries(pkg)
                }
            }
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            AccessibilityEvent.TYPE_VIEW_FOCUSED -> {
                if (s.keywordBlocker.enabled && type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
                    pkg in ReducerConstants.URL_BAR_ID_MAP && !compiledKeywords.isEmpty
                ) {
                    enqueueWebScan(pkg)
                }
                if (s.reelBlocker.enabled && pkg in ReducerConstants.REEL_PACKAGES && pkg !in s.reelBlocker.excludedPackages) {
                    enqueueReelScan(pkg, type, event.fromIndex)
                }
                if (uiHider.hasEnabledRuleFor(pkg, s.uiHider)) enqueueUiHiderScan(pkg)
            }
        }
    }

    private fun enqueueUiHiderScan(pkg: String, force: Boolean = false) {
        pendingUiHiderPkg = pkg
        if (force) pendingUiHiderForce = true
        if (uiHiderScanPending.compareAndSet(false, true)) {
            ioExecutor.execute(uiHiderScanRunnable)
        }
    }

    private fun scheduleUiHiderRetries(pkg: String) {
        cancelUiHiderRetries()
        for (delayMs in UiHiderEngine.SETTLE_RETRY_DELAYS_MS) {
            val r = Runnable {
                if (currentPkg == pkg && uiHider.hasEnabledRuleFor(pkg, state.uiHider)) {
                    enqueueUiHiderScan(pkg, force = true)
                }
            }
            uiHiderRetryRunnables.add(r)
            handler.postDelayed(r, delayMs)
        }
    }

    private fun cancelUiHiderRetries() {
        for (i in uiHiderRetryRunnables.indices) handler.removeCallbacks(uiHiderRetryRunnables[i])
        uiHiderRetryRunnables.clear()
    }

    private fun scheduleReelSettleRecheck(pkg: String, eventType: Int, fromIndex: Int) {
        handler.removeCallbacks(reelSettleRunnable)
        pendingSettlePkg = pkg
        pendingSettleType = eventType
        pendingSettleFromIndex = fromIndex
        handler.postDelayed(reelSettleRunnable, ReelProgressionTracker.PAGER_SETTLE_RECHECK_MS)
    }

    private fun enqueueReelScan(pkg: String, eventType: Int, fromIndex: Int, force: Boolean = false) {
        pendingReelPkg = pkg
        pendingReelType = eventType
        pendingReelFromIndex = fromIndex
        if (force) lastReelCheckAt = 0L
        if (reelScanPending.compareAndSet(false, true)) {
            ioExecutor.execute(reelScanRunnable)
        }
    }

    private fun enqueueWebScan(pkg: String) {
        pendingWebPkg = pkg
        if (webScanPending.compareAndSet(false, true)) {
            ioExecutor.execute(webScanRunnable)
        }
    }

    private fun onForegroundChanged(service: AccessibilityService, pkg: String) {
        currentPkg = pkg
        if (pkg == ownPackage) {
            hideGrayOverlay(service)
            hideMindfulOverlay(service)
            hideReelCounter(service)
            cancelUiHiderRetries()
            uiHider.clearAll(service)
            resetReelSession()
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
                maybePostNudge(service, "${recentOpens.size} distracting opens this hour. ${pickHardMessage()}")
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

        // Reel counter and UI Hider clear cleanly only when switching to a different real app.
        if (pkg !in ReducerConstants.REEL_PACKAGES || pkg in state.reelBlocker.excludedPackages) {
            handler.removeCallbacks(reelHideDebounceRunnable)
            hideReelCounter(service)
            resetReelSession()
        }
        if (!uiHider.hasEnabledRuleFor(pkg, state.uiHider)) {
            cancelUiHiderRetries()
            uiHider.clearAll(service)
        }
    }

    private fun resetReelSession() {
        val prev = lastActiveReelPkg ?: return
        lastActiveReelPkg = null
        lastDispatchedReelActive = false
        ioExecutor.execute { reelTracker.count(prev, null) }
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

    private fun runWebsiteCheck(service: AccessibilityService, pkg: String) {
        val kwCompiled = compiledKeywords
        if (kwCompiled.isEmpty) return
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
        if (!kwCompiled.matches(urlText)) return

        val key = "web:${urlText.substringBefore('/').lowercase()}"
        val wallNow = System.currentTimeMillis()
        if (isCooldownActive(key, wallNow)) return
        if (!canTriggerBlock(wallNow)) return

        ReducerStore.recordBlockEvent(service, ReducerConstants.SOURCE_WEBSITE, pkg, urlText.take(80))
        val kw = state.keywordBlocker
        val sentence = state.appBlocker.unlockSentence
        handler.post {
            val svc = serviceRef ?: return@post
            if (!replaceUrlBarWithBlank(svc, pkg, urlBarId)) {
                svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            }
            launchBlockScreen(
                service = svc,
                cooldownKey = key,
                source = ReducerConstants.SOURCE_WEBSITE,
                target = urlText.take(64),
                title = svc.getString(R.string.guard_site_title),
                subtitle = urlText.take(64),
                unlockMethod = kw.unlockMethod,
                waitSeconds = kw.waitSeconds,
                unlockMinutes = kw.unlockDurationMinutes,
                sentence = sentence,
                unlockCap = 0,
            )
        }
    }

    private fun replaceUrlBarWithBlank(
        service: AccessibilityService,
        pkg: String,
        urlBarId: String,
    ): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        var root: AccessibilityNodeInfo? = null
        var nodes: List<AccessibilityNodeInfo>? = null
        return try {
            root = service.rootInActiveWindow ?: return false
            if (root.packageName?.toString() != pkg) return false
            nodes = root.findAccessibilityNodeInfosByViewId(urlBarId)
            val bar = nodes?.firstOrNull() ?: return false
            if (!bar.isEditable) return false
            bar.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            bar.refresh()
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "about:blank")
            }
            bar.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) &&
                bar.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        } catch (_: Exception) {
            false
        } finally {
            @Suppress("DEPRECATION")
            nodes?.forEach { if (it !== root) it.recycle() }
            @Suppress("DEPRECATION")
            root?.recycle()
        }
    }

    // Runs exclusively on ioExecutor so Binder IPC tree reads never stall UI or overlay animations.
    private fun runReelCheck(service: AccessibilityService, pkg: String, eventType: Int, fromIndex: Int) {
        val reel = state.reelBlocker
        if (pkg !in ReducerConstants.REEL_PACKAGES || pkg in reel.excludedPackages) return
        if (!reelTracker.isRelevantEvent(pkg, eventType)) return
        val nowUptime = SystemClock.uptimeMillis()
        if (eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED && nowUptime - lastReelCheckAt < 180L) return
        lastReelCheckAt = nowUptime

        val prevPkg = lastActiveReelPkg
        if (prevPkg != null && prevPkg != pkg) {
            reelTracker.count(prevPkg, null)
        }
        lastActiveReelPkg = pkg

        val root = service.rootInActiveWindow ?: return
        val (screenW, screenH) = if (cachedScreenW > 0 && cachedScreenH > 0) {
            cachedScreenW to cachedScreenH
        } else {
            overlayScreenSize(service).also { cachedScreenW = it.first; cachedScreenH = it.second }
        }
        val detection = try {
            reelTracker.detect(pkg, eventType, fromIndex, root, screenW, screenH)
        } finally {
            @Suppress("DEPRECATION")
            root.recycle()
        }

        if (detection == null) {
            reelTracker.count(pkg, null)
            if (lastDispatchedReelActive) {
                lastDispatchedReelActive = false
                handler.post {
                    handler.removeCallbacks(reelHideDebounceRunnable)
                    handler.postDelayed(reelHideDebounceRunnable, 350L)
                }
            }
            return
        }

        if (pkg == "com.instagram.android" && detection.isInstagramDmInbox && reel.allowInstagramDmReels) {
            if (lastDispatchedReelActive) {
                lastDispatchedReelActive = false
                handler.post {
                    handler.removeCallbacks(reelHideDebounceRunnable)
                    serviceRef?.let { hideReelCounter(it) }
                }
            }
            return
        }

        val delta = reelTracker.count(pkg, detection)
        var countToday = ReducerStore.getTodayReelCount(service)
        if (delta > 0) {
            repeat(delta) {
                countToday = ReducerStore.incrementReelCount(service)
                sittingReels++
            }
            val nudgeCfg = state.nudges
            val nudgeMsg = if (nudgeCfg.enabled && sittingReels >= nudgeCfg.intensity.reelStreak) {
                val msg = "$sittingReels short videos in a row. ${pickHardMessage()}"
                sittingReels = 0
                msg
            } else null
            val finalCount = countToday
            handler.post {
                val svc = serviceRef ?: return@post
                if (mindfulOverlay != null && mindfulPkg == pkg) {
                    showMindfulOverlay(svc, pkg, state.mindfulMessage)
                }
                if (nudgeMsg != null) maybePostNudge(svc, nudgeMsg)
                if (state.reelBlocker.counterOverlay) {
                    lastDispatchedReelActive = true
                    lastDispatchedReelCount = finalCount
                    showReelCounter(svc, finalCount)
                }
            }
        } else if (reel.counterOverlay) {
            if (!lastDispatchedReelActive || lastDispatchedReelCount != countToday) {
                val finalCount = countToday
                lastDispatchedReelActive = true
                lastDispatchedReelCount = finalCount
                handler.post {
                    serviceRef?.let { if (state.reelBlocker.counterOverlay) showReelCounter(it, finalCount) }
                }
            }
        } else if (lastDispatchedReelActive) {
            lastDispatchedReelActive = false
            handler.post { serviceRef?.let { hideReelCounter(it) } }
        }

        if (!reel.blockReels) return
        if (reelTracker.progression.isWaitingForHomeFeedScroll(
                pkg = pkg,
                comparator = detection.comparator,
                isInstagramHomeFeed = detection.isInstagramHomeFeed,
                nowUptimeMs = nowUptime,
                sdkInt = Build.VERSION.SDK_INT,
            )
        ) return

        val wallNow = System.currentTimeMillis()
        val key = "reel:$pkg"
        if (isCooldownActive(key, wallNow)) return
        if (reel.dailyReelLimit > 0 && countToday < reel.dailyReelLimit) return

        if (canTriggerBlock(wallNow)) {
            val blockCount = countToday
            val sentence = state.appBlocker.unlockSentence
            ReducerStore.recordBlockEvent(service, ReducerConstants.SOURCE_REEL, pkg, "$blockCount reels")
            handler.post {
                val svc = serviceRef ?: return@post
                svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                launchBlockScreen(
                    service = svc,
                    cooldownKey = key,
                    source = ReducerConstants.SOURCE_REEL,
                    target = appLabel(svc, pkg),
                    title = svc.getString(R.string.guard_reel_title),
                    subtitle = if (reel.dailyReelLimit > 0) {
                        svc.getString(R.string.guard_reel_limit_sub, blockCount)
                    } else {
                        svc.getString(R.string.guard_reel_blocked_sub)
                    },
                    unlockMethod = reel.unlockMethod,
                    waitSeconds = reel.waitSeconds,
                    unlockMinutes = reel.unlockDurationMinutes,
                    sentence = sentence,
                    unlockCap = 0,
                )
            }
        }
    }

    private fun findTextById(root: AccessibilityNodeInfo, id: String): String? {
        val nodes = runCatching { root.findAccessibilityNodeInfosByViewId(id) }.getOrNull() ?: return null
        var result: String? = null
        try {
            for (i in nodes.indices) {
                val n = nodes[i]
                if (!n.isVisibleToUser) continue
                val t = n.text?.toString()?.trim()
                if (!t.isNullOrEmpty()) { result = t; break }
                val cd = n.contentDescription?.toString()?.trim()
                if (!cd.isNullOrEmpty()) { result = cd; break }
            }
            return result
        } finally {
            @Suppress("DEPRECATION")
            for (i in nodes.indices) {
                val n = nodes[i]
                if (n !== root) n.recycle()
            }
        }
    }

    // Overlays

    private fun currentScreenSize(context: Context): Pair<Int, Int> {
        val w = cachedScreenW
        val h = cachedScreenH
        if (w > 0 && h > 0) return w to h
        return overlayScreenSize(context).also { cachedScreenW = it.first; cachedScreenH = it.second }
    }

    private fun showGrayOverlay(service: AccessibilityService) {
        val existing = grayOverlay
        val animate = !service.isEinkDisplay() && !service.isSystemAnimationsDisabled()
        if (existing != null) {
            if (grayRemoving) {
                grayRemoving = false
                existing.animate().cancel()
                if (animate) existing.animate().alpha(1f).setDuration(180L).setInterpolator(counterEnterInterpolator).start()
                else existing.alpha = 1f
            }
            return
        }
        val view = View(service).apply {
            // Exact Curbox GrayscaleOverlayManager middle-gray tint.
            setBackgroundColor(Color.argb(150, 128, 128, 128))
            alpha = if (animate) 0f else 1f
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
            grayRemoving = false
            if (animate) view.animate().alpha(1f).setDuration(180L).setInterpolator(counterEnterInterpolator).start()
        }
    }

    private fun hideGrayOverlay(service: AccessibilityService, immediate: Boolean = false) {
        val view = grayOverlay ?: return
        val animate = !immediate && !service.isEinkDisplay() && !service.isSystemAnimationsDisabled()
        if (!animate || view.alpha < 0.05f) {
            grayOverlay = null
            grayRemoving = false
            view.animate().cancel()
            runCatching { if (view.isAttachedToWindow) (service.getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(view) }
            return
        }
        if (grayRemoving) return
        grayRemoving = true
        view.animate().cancel()
        view.animate().alpha(0f).setDuration(140L).setInterpolator(counterExitInterpolator).withEndAction {
            if (grayRemoving && grayOverlay === view) {
                grayOverlay = null
                grayRemoving = false
                runCatching { if (view.isAttachedToWindow) (service.getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(view) }
            }
        }.start()
    }

    internal fun buildMindfulMessageView(
        context: Context,
        config: MindfulMessageConfig,
        text: CharSequence,
    ): Pair<LinearLayout, TextView> {
        val pad = (12f * context.resources.displayMetrics.density).toInt()
        val textView = TextView(context).apply {
            this.text = text
            fontFeatureSettings = "tnum"
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        }
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(pad, pad, pad, pad)
            addView(textView, LinearLayout.LayoutParams(-2, -2))
        }
        applyMindfulStyle(container, textView, config)
        return container to textView
    }

    internal fun applyMindfulStyle(
        container: LinearLayout,
        textView: TextView,
        config: MindfulMessageConfig,
    ) {
        val bgBase = runCatching { Color.parseColor(config.bgColor) }.getOrDefault(Color.BLACK)
        val bgAlpha = (config.bgOpacity.coerceIn(0, 100) * 255) / 100
        container.setBackgroundColor(Color.argb(bgAlpha, Color.red(bgBase), Color.green(bgBase), Color.blue(bgBase)))
        val txtBase = runCatching { Color.parseColor(config.textColor) }.getOrDefault(Color.WHITE)
        val txtAlpha = (config.textOpacity.coerceIn(0, 100) * 255) / 100
        textView.setTextSize(TypedValue.COMPLEX_UNIT_SP, config.textSizeSp.coerceIn(8, 28).toFloat())
        textView.setTextColor(Color.argb(txtAlpha, Color.red(txtBase), Color.green(txtBase), Color.blue(txtBase)))
    }

    private fun sameMindfulStyle(a: MindfulMessageConfig?, b: MindfulMessageConfig): Boolean =
        a != null &&
            a.textSizeSp == b.textSizeSp &&
            a.textColor == b.textColor &&
            a.textOpacity == b.textOpacity &&
            a.bgColor == b.bgColor &&
            a.bgOpacity == b.bgOpacity &&
            a.positionX == b.positionX &&
            a.positionY == b.positionY

    private fun updateMindfulText(
        service: AccessibilityService,
        pkg: String,
        config: MindfulMessageConfig,
    ) {
        val tv = mindfulText ?: return
        val formatted = MindfulMessageFormatter.format(
            template = config.template,
            appName = mindfulAppLabel.ifEmpty { appLabel(service, pkg) },
            appUsageTodayMs = cachedTodayUsageMs[pkg] ?: 0L,
            screenTimeTodayMs = cachedTodayTotalMs,
            liveSessionMs = System.currentTimeMillis() - mindfulSessionStartMs,
            reelsToday = ReducerStore.getTodayReelCount(service),
        )
        if (tv.text.toString() != formatted) tv.text = formatted
    }

    private fun showMindfulOverlay(
        service: AccessibilityService,
        pkg: String,
        config: MindfulMessageConfig,
    ) {
        val animate = !service.isEinkDisplay() && !service.isSystemAnimationsDisabled()
        val pkgChanged = mindfulPkg != pkg
        if (pkgChanged || mindfulSessionStartMs == 0L) {
            mindfulPkg = pkg
            mindfulAppLabel = appLabel(service, pkg)
            mindfulSessionStartMs = System.currentTimeMillis()
        }
        val formatted = MindfulMessageFormatter.format(
            template = config.template,
            appName = mindfulAppLabel,
            appUsageTodayMs = cachedTodayUsageMs[pkg] ?: 0L,
            screenTimeTodayMs = cachedTodayTotalMs,
            liveSessionMs = System.currentTimeMillis() - mindfulSessionStartMs,
            reelsToday = ReducerStore.getTodayReelCount(service),
        )

        val existing = mindfulOverlay
        val existingText = mindfulText
        if (existing != null && existingText != null) {
            if (mindfulRemoving) {
                mindfulRemoving = false
                existing.animate().cancel()
                if (animate) existing.animate().alpha(1f).setDuration(180L).setInterpolator(counterEnterInterpolator).start()
                else existing.alpha = 1f
            }
            if (!sameMindfulStyle(lastMindfulCfg, config)) {
                lastMindfulCfg = config
                overlayScreenSize(service).let { cachedScreenW = it.first; cachedScreenH = it.second }
                applyMindfulStyle(existing, existingText, config)
                recenterMindfulOverlay(service, existing, config)
            }
            if (existingText.text.toString() != formatted) existingText.text = formatted
            handler.removeCallbacks(mindfulTickRunnable)
            handler.postDelayed(mindfulTickRunnable, 1_000L)
            return
        }

        lastMindfulCfg = config
        mindfulRemoving = false
        val (container, textView) = buildMindfulMessageView(service, config, formatted)
        container.alpha = if (animate) 0f else 1f

        val (screenW, screenH) = overlayScreenSize(service).also {
            cachedScreenW = it.first; cachedScreenH = it.second
        }
        // Pre-measure so frame 0 opens centered at (positionX, positionY) with zero top-left jump.
        val spec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        container.measure(spec, spec)
        val mw = container.measuredWidth
        val mh = container.measuredHeight
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (screenW * config.positionX - mw / 2f).toInt().coerceIn(0, (screenW - mw).coerceAtLeast(0))
            y = (screenH * config.positionY - mh / 2f).toInt().coerceIn(0, (screenH - mh).coerceAtLeast(0))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) setFitInsetsTypes(0)
        }

        container.addOnLayoutChangeListener { v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (v !== mindfulOverlay) return@addOnLayoutChangeListener
            val w = right - left
            val h = bottom - top
            if (w != oldRight - oldLeft || h != oldBottom - oldTop) {
                v.post { recenterMindfulOverlay(service, v, state.mindfulMessage, w, h) }
            }
        }

        runCatching {
            (service.getSystemService(Context.WINDOW_SERVICE) as WindowManager).addView(container, params)
            mindfulOverlay = container
            mindfulText = textView
            mindfulParams = params
            if (animate) {
                container.animate().alpha(1f).setDuration(180L).setInterpolator(counterEnterInterpolator).start()
            }
            handler.removeCallbacks(mindfulTickRunnable)
            handler.postDelayed(mindfulTickRunnable, 1_000L)
        }
    }

    private fun recenterMindfulOverlay(
        service: AccessibilityService,
        view: View,
        cfg: MindfulMessageConfig,
        vw: Int = view.width,
        vh: Int = view.height,
    ) {
        val params = mindfulParams ?: return
        if (vw <= 0 || vh <= 0 || view !== mindfulOverlay) return
        val (screenW, screenH) = currentScreenSize(service)
        val nx = (screenW * cfg.positionX - vw / 2f).toInt().coerceIn(0, (screenW - vw).coerceAtLeast(0))
        val ny = (screenH * cfg.positionY - vh / 2f).toInt().coerceIn(0, (screenH - vh).coerceAtLeast(0))
        if (kotlin.math.abs(params.x - nx) < 2 && kotlin.math.abs(params.y - ny) < 2) return
        params.x = nx
        params.y = ny
        runCatching {
            (service.getSystemService(Context.WINDOW_SERVICE) as WindowManager).updateViewLayout(view, params)
        }
    }

    private fun hideMindfulOverlay(service: AccessibilityService, immediate: Boolean = false) {
        handler.removeCallbacks(mindfulTickRunnable)
        val v = mindfulOverlay ?: run {
            mindfulPkg = null
            mindfulSessionStartMs = 0L
            return
        }
        val animate = !immediate && !service.isEinkDisplay() && !service.isSystemAnimationsDisabled()
        if (!animate || v.alpha < 0.05f) {
            removeMindfulNow(service, v)
            return
        }
        if (mindfulRemoving) return
        mindfulRemoving = true
        v.animate().cancel()
        v.animate().alpha(0f).setDuration(140L).setInterpolator(counterExitInterpolator)
            .withEndAction {
                if (mindfulRemoving && mindfulOverlay === v) removeMindfulNow(service, v)
            }.start()
    }

    private fun removeMindfulNow(service: AccessibilityService, v: View) {
        v.animate().cancel()
        mindfulOverlay = null
        mindfulText = null
        mindfulParams = null
        mindfulPkg = null
        mindfulAppLabel = ""
        mindfulSessionStartMs = 0L
        mindfulRemoving = false
        lastMindfulCfg = null
        runCatching {
            if (v.isAttachedToWindow) (service.getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(v)
        }
    }

    internal fun overlayScreenSize(context: Context): Pair<Int, Int> {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            bounds.width() to bounds.height()
        } else {
            val dm = context.resources.displayMetrics
            dm.widthPixels to dm.heightPixels
        }
    }

    internal fun buildReelCounterView(
        context: Context,
        cfg: ReelBlockerConfig,
        count: Int,
    ): Pair<LinearLayout, TextView> {
        val d = context.resources.displayMetrics.density
        val pad = (16f * d).toInt()
        val textView = TextView(context).apply {
            text = count.toString()
            fontFeatureSettings = "tnum"
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            gravity = Gravity.CENTER
            contentDescription = "$count short videos today"
        }
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(pad, pad, pad, pad)
            addView(
                textView,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        applyReelCounterStyle(container, textView, cfg)
        return container to textView
    }

    private fun applyReelCounterStyle(
        container: LinearLayout,
        textView: TextView,
        cfg: ReelBlockerConfig,
    ) {
        val bgBase = runCatching { Color.parseColor(cfg.counterBgColor) }.getOrDefault(Color.BLACK)
        val bgAlpha = (cfg.counterBgOpacity.coerceIn(0, 100) * 255) / 100
        container.setBackgroundColor(
            Color.argb(bgAlpha, Color.red(bgBase), Color.green(bgBase), Color.blue(bgBase))
        )
        val txtBase = runCatching { Color.parseColor(cfg.counterTextColor) }.getOrDefault(Color.WHITE)
        textView.setTextSize(TypedValue.COMPLEX_UNIT_SP, cfg.counterTextSizeSp.coerceIn(24, 120).toFloat())
        textView.setTextColor(Color.rgb(Color.red(txtBase), Color.green(txtBase), Color.blue(txtBase)))
        textView.alpha = cfg.counterTextOpacity.coerceIn(0, 100) / 100f
    }

    private fun sameCounterStyle(a: ReelBlockerConfig?, b: ReelBlockerConfig): Boolean =
        a != null &&
            a.counterTextSizeSp == b.counterTextSizeSp &&
            a.counterTextOpacity == b.counterTextOpacity &&
            a.counterTextColor == b.counterTextColor &&
            a.counterBgColor == b.counterBgColor &&
            a.counterBgOpacity == b.counterBgOpacity &&
            a.counterPositionX == b.counterPositionX &&
            a.counterPositionY == b.counterPositionY

    private fun showReelCounter(service: AccessibilityService, count: Int) {
        handler.removeCallbacks(reelHideDebounceRunnable)
        val cfg = state.reelBlocker
        val shouldShow = cfg.shouldShowCounterAt(count)
        val animate = !service.isEinkDisplay() && !service.isSystemAnimationsDisabled()
        val existing = reelCounterOverlay
        val existingText = reelCounterText

        if (existing != null && existingText != null) {
            if (reelCounterRemoving) {
                reelCounterRemoving = false
                existing.animate().cancel()
                if (!shouldShow) existing.alpha = 0f
            }
            if (!sameCounterStyle(lastCounterCfg, cfg)) {
                lastCounterCfg = cfg
                overlayScreenSize(service).let { cachedScreenW = it.first; cachedScreenH = it.second }
                applyReelCounterStyle(existing, existingText, cfg)
                recenterReelCounter(service, existing, cfg)
            }
            val incremented = count > lastCounterCount && lastCounterCount >= 0
            if (count != lastCounterCount) {
                lastCounterCount = count
                existingText.text = count.toString()
                existingText.contentDescription = "$count short videos today"
                if (animate && incremented && shouldShow && reelCounterVisible) {
                    // Pure alpha pulse never clips beyond the WRAP_CONTENT WindowManager surface.
                    existingText.animate().cancel()
                    val baseAlpha = cfg.counterTextOpacity.coerceIn(0, 100) / 100f
                    existingText.animate()
                        .alpha((baseAlpha * 0.62f).coerceAtLeast(0.15f))
                        .setDuration(60L)
                        .setInterpolator(counterTickInterpolator)
                        .withEndAction {
                            existingText.animate()
                                .alpha(baseAlpha)
                                .setDuration(140L)
                                .setInterpolator(counterEnterInterpolator)
                                .start()
                        }.start()
                }
            }
            animateReelCounterVisibility(existing, shouldShow, animate)
            return
        }

        lastCounterCfg = cfg
        lastCounterCount = count
        reelCounterVisible = shouldShow
        reelCounterRemoving = false

        val (container, textView) = buildReelCounterView(service, cfg, count)
        container.alpha = if (shouldShow && !animate) 1f else 0f

        val (screenW, screenH) = overlayScreenSize(service).also {
            cachedScreenW = it.first
            cachedScreenH = it.second
        }
        // Pre-measure before addView so frame 0 renders centered with zero top-left jump.
        val spec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        container.measure(spec, spec)
        val mw = container.measuredWidth
        val mh = container.measuredHeight
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (screenW * cfg.counterPositionX - mw / 2f).toInt().coerceIn(0, (screenW - mw).coerceAtLeast(0))
            y = (screenH * cfg.counterPositionY - mh / 2f).toInt().coerceIn(0, (screenH - mh).coerceAtLeast(0))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) setFitInsetsTypes(0)
        }

        // Re-center whenever the numeral width/height changes (9 -> 10, font size change).
        container.addOnLayoutChangeListener { v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (v !== reelCounterOverlay) return@addOnLayoutChangeListener
            val w = right - left
            val h = bottom - top
            if (w != oldRight - oldLeft || h != oldBottom - oldTop) {
                v.post { recenterReelCounter(service, v, state.reelBlocker, w, h) }
            }
        }

        runCatching {
            (service.getSystemService(Context.WINDOW_SERVICE) as WindowManager).addView(container, params)
            reelCounterOverlay = container
            reelCounterText = textView
            reelCounterParams = params
            if (shouldShow && animate) {
                container.animate()
                    .alpha(1f)
                    .setDuration(180L)
                    .setInterpolator(counterEnterInterpolator)
                    .start()
            }
        }
    }

    private fun animateReelCounterVisibility(view: View, show: Boolean, animate: Boolean) {
        if (reelCounterVisible == show) return
        reelCounterVisible = show
        view.animate().cancel()
        if (!animate) {
            view.alpha = if (show) 1f else 0f
            return
        }
        view.animate()
            .alpha(if (show) 1f else 0f)
            .setDuration(if (show) 180L else 140L)
            .setInterpolator(if (show) counterEnterInterpolator else counterExitInterpolator)
            .start()
    }

    private fun recenterReelCounter(
        service: AccessibilityService,
        view: View,
        cfg: ReelBlockerConfig,
        vw: Int = view.width,
        vh: Int = view.height,
    ) {
        val params = reelCounterParams ?: return
        if (vw <= 0 || vh <= 0 || view !== reelCounterOverlay) return
        val screenW = if (cachedScreenW > 0) cachedScreenW else overlayScreenSize(service).first.also { cachedScreenW = it }
        val screenH = if (cachedScreenH > 0) cachedScreenH else overlayScreenSize(service).second.also { cachedScreenH = it }
        val nx = (screenW * cfg.counterPositionX - vw / 2f)
            .toInt().coerceIn(0, (screenW - vw).coerceAtLeast(0))
        val ny = (screenH * cfg.counterPositionY - vh / 2f)
            .toInt().coerceIn(0, (screenH - vh).coerceAtLeast(0))
        if (kotlin.math.abs(params.x - nx) < 2 && kotlin.math.abs(params.y - ny) < 2) return
        params.x = nx
        params.y = ny
        runCatching {
            (service.getSystemService(Context.WINDOW_SERVICE) as WindowManager).updateViewLayout(view, params)
        }
    }

    private fun hideReelCounter(service: AccessibilityService, immediate: Boolean = false) {
        handler.removeCallbacks(reelHideDebounceRunnable)
        val v = reelCounterOverlay ?: return
        val animate = !immediate && !service.isEinkDisplay() && !service.isSystemAnimationsDisabled()
        if (!animate || v.alpha < 0.05f) {
            removeReelCounterNow(service, v)
            return
        }
        if (reelCounterRemoving) return
        reelCounterRemoving = true
        reelCounterVisible = false
        v.animate().cancel()
        v.animate()
            .alpha(0f)
            .setDuration(140L)
            .setInterpolator(counterExitInterpolator)
            .withEndAction {
                if (reelCounterRemoving && reelCounterOverlay === v) {
                    removeReelCounterNow(service, v)
                }
            }.start()
    }

    private fun removeReelCounterNow(service: AccessibilityService, v: View) {
        v.animate().cancel()
        reelCounterText?.animate()?.cancel()
        reelCounterOverlay = null
        reelCounterText = null
        reelCounterParams = null
        reelCounterVisible = false
        reelCounterRemoving = false
        lastCounterCfg = null
        lastCounterCount = -1
        lastDispatchedReelActive = false
        lastDispatchedReelCount = -1
        cachedScreenW = 0
        cachedScreenH = 0
        runCatching {
            if (v.isAttachedToWindow) {
                (service.getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(v)
            }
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
                val reason = nudge.reason.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: ""
                maybePostNudge(service, "${satMin}m in ${appLabel(service, pkg)}$reason. ${pickHardMessage()}")
                sittingStartMs = System.currentTimeMillis()
            } else if (nudge.lateNightEnabled && isPastBedtime(nudge.bedtimeMinutes)) {
                maybePostNudge(service, "Past bedtime (${ScheduleMatcher.formatMinutes(nudge.bedtimeMinutes)}). ${pickHardMessage()}")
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

    private fun postNudgeNotification(service: AccessibilityService, title: String, message: String) {
        val nm = service.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL) return
        val audio = service.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (audio.mode == AudioManager.MODE_IN_CALL || audio.mode == AudioManager.MODE_IN_COMMUNICATION) return
        if (!ReducerPermissions.isGranted(service, ReducerKey.NOTIFICATIONS)) return

        val openIntent = PendingIntent.getActivity(
            service, 0,
            Intent(service, ReducerGuardActivity::class.java).putExtra(ReducerGuardActivity.EXTRA_MODE, ReducerGuardActivity.MODE_URGE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notif = NotificationCompat.Builder(service, CHANNEL_NUDGES)
            .setSmallIcon(R.drawable.ic_settings_home)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setContentIntent(openIntent)
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(NOTIF_NUDGE_ID, notif) }
    }

    private fun maybePostNudge(service: AccessibilityService, message: String) {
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
        postNudgeNotification(service, service.getString(R.string.nudge_notif_title), message)
    }

    private fun maybePostBlockedRoast(service: AccessibilityService, source: String, target: String) {
        val now = System.currentTimeMillis()
        if (now - lastBlockNotifAtMs < 15_000L) return
        lastBlockNotifAtMs = now
        val label = when {
            target.isBlank() -> "Distraction"
            source == ReducerConstants.SOURCE_APP || source == ReducerConstants.SOURCE_FOCUS -> appLabel(service, target)
            else -> target
        }
        postNudgeNotification(service, "Blocked · $label", pickHardMessage())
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
        maybePostBlockedRoast(service, source, target)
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
                var total = 0L
                stats.forEach {
                    next[it.applicationId] = it.timeUsed
                    total += it.timeUsed
                }
                cachedTodayUsageMs = next
                cachedTodayTotalMs = total
                lastUsageRefreshAt = System.currentTimeMillis()
            }
            appUsageRefreshInFlight = false
        }
    }

    private fun currentForegroundPkg(service: AccessibilityService): String? {
        val root = runCatching { service.rootInActiveWindow }.getOrNull() ?: return null
        return try {
            root.packageName?.toString()
        } finally {
            @Suppress("DEPRECATION")
            root.recycle()
        }
    }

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

    @Synchronized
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
