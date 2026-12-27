// Adapted from curbox-android's UiHider, UiHiderOverlayManager, and UiHiderSamples (GPL-3.0-or-later).
package app.olauncher.reducers

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.PathInterpolator
import app.olauncher.helper.isEinkDisplay
import app.olauncher.helper.isSystemAnimationsDisabled

data class UiHiderPreset(
    val id: String,
    val packageName: String,
    val appLabel: String,
    val title: String,
    val description: String,
)

data class UiHiderRect(
    val key: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val blockTouches: Boolean = true,
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
    val isEmpty: Boolean get() = width <= 0 || height <= 0
}

/**
 * Pure Kotlin native port of all 7 built-in curbox-android UI Hider presets (zero scripting VM).
 * All node traversal runs serialized on ReducerEngine's single worker thread and recycles every
 * intermediate AccessibilityNodeInfo. Overlay updates run on the main thread via keyed diffing.
 */
class UiHiderEngine {
    companion object {
        private const val MAX_OVERLAY_COUNT = 24
        private const val MIN_RUN_INTERVAL_MS = 80L
        private const val SNAP_BACK_COOLDOWN_MS = 1_200L
        val SETTLE_RETRY_DELAYS_MS = longArrayOf(200L, 500L, 1_000L, 2_000L)

        const val ID_IG_FEED = "ig_feed"
        const val ID_IG_EXPLORE = "ig_explore"
        const val ID_YT_WATCH_LIST = "yt_video_thingies"
        const val ID_YT_HOME_FEED = "yt_video_everything_except_results"
        const val ID_X_FOR_YOU = "x_feed_but_allow_following"
        const val ID_SNAP_STORIES = "snapchat_stories"
        const val ID_PINTEREST_HOME = "pinterest_home_feed"

        val PRESETS: List<UiHiderPreset> = listOf(
            UiHiderPreset(
                id = ID_IG_FEED,
                packageName = "com.instagram.android",
                appLabel = "Instagram",
                title = "Hide Home feed (keep Following)",
                description = "Covers the main For You feed while keeping the top bar, stories row, and Following tab.",
            ),
            UiHiderPreset(
                id = ID_IG_EXPLORE,
                packageName = "com.instagram.android",
                appLabel = "Instagram",
                title = "Hide Explore grid",
                description = "Covers suggested posts on Explore while keeping the search bar usable.",
            ),
            UiHiderPreset(
                id = ID_YT_HOME_FEED,
                packageName = "com.google.android.youtube",
                appLabel = "YouTube",
                title = "Hide Home feed (allow Search)",
                description = "Covers the Home recommendations feed and cuts a hole around the mini-player.",
            ),
            UiHiderPreset(
                id = ID_YT_WATCH_LIST,
                packageName = "com.google.android.youtube",
                appLabel = "YouTube",
                title = "Hide below-video recommendations",
                description = "Covers comments and up-next suggestions under the playing video.",
            ),
            UiHiderPreset(
                id = ID_X_FOR_YOU,
                packageName = "com.twitter.android",
                appLabel = "X",
                title = "Hide 'For You' feed",
                description = "Covers the algorithmic For You timeline while leaving Following accessible.",
            ),
            UiHiderPreset(
                id = ID_SNAP_STORIES,
                packageName = "com.snapchat.android",
                appLabel = "Snapchat",
                title = "Block Stories tab",
                description = "Presses Back when opening the Stories tab.",
            ),
            UiHiderPreset(
                id = ID_PINTEREST_HOME,
                packageName = "com.pinterest",
                appLabel = "Pinterest",
                title = "Hide Home feed",
                description = "Covers the Pinterest Home discovery feed.",
            ),
        )

        val SUPPORTED_PACKAGES: Set<String> = setOf(
            "com.instagram.android",
            "com.myinsta.android",
            "com.google.android.youtube",
            "app.revanced.android.youtube",
            "app.morphe.android.youtube",
            "com.twitter.android",
            "com.snapchat.android",
            "com.pinterest",
        )

        private fun canonicalPackage(pkg: String): String = when (pkg) {
            "com.myinsta.android" -> "com.instagram.android"
            "app.revanced.android.youtube", "app.morphe.android.youtube" -> "com.google.android.youtube"
            else -> pkg
        }

        /** Pure helper cutting a rectangular hole (e.g., YouTube mini-player) out of [outer]. */
        fun buildCutoutRects(
            keyPrefix: String,
            outerLeft: Int,
            outerTop: Int,
            outerRight: Int,
            outerBottom: Int,
            holeLeft: Int,
            holeTop: Int,
            holeRight: Int,
            holeBottom: Int,
        ): List<UiHiderRect> {
            val hTop = holeTop.coerceIn(outerTop, outerBottom)
            val hBottom = holeBottom.coerceIn(outerTop, outerBottom)
            val hLeft = holeLeft.coerceIn(outerLeft, outerRight)
            val hRight = holeRight.coerceIn(outerLeft, outerRight)
            return listOf(
                UiHiderRect("$keyPrefix:top", outerLeft, outerTop, outerRight, hTop),
                UiHiderRect("$keyPrefix:left", outerLeft, hTop, hLeft, hBottom),
                UiHiderRect("$keyPrefix:right", hRight, hTop, outerRight, hBottom),
                UiHiderRect("$keyPrefix:bottom", outerLeft, hBottom, outerRight, outerBottom),
            ).filterNot { it.isEmpty }
        }
    }

    private data class OverlayEntry(val view: View, val rect: Rect, var removing: Boolean = false)

    private val mainHandler = Handler(Looper.getMainLooper())
    private val overlays = HashMap<String, OverlayEntry>(16)
    private val enterEase = PathInterpolator(0.05f, 0.7f, 0.1f, 1f)
    private val exitEase = PathInterpolator(0.3f, 0f, 1f, 1f)

    // Worker-thread scratch state
    private val rectA = Rect()
    private val rectB = Rect()
    private val rectC = Rect()
    private val rectD = Rect()
    private val commandBuf = ArrayList<UiHiderRect>(12)
    private var lastRunAt = 0L
    private var lastSnapBackAt = 0L
    private var consecutiveEmptyCount = 0
    @Volatile private var lastCommands: List<UiHiderRect> = emptyList()
    private val appStringCache = HashMap<String, String?>()

    fun hasEnabledRuleFor(pkg: String, cfg: UiHiderConfig): Boolean {
        if (!cfg.enabled || cfg.enabledPresetIds.isEmpty()) return false
        val canonical = canonicalPackage(pkg)
        return PRESETS.any { it.packageName == canonical && it.id in cfg.enabledPresetIds }
    }

    fun evaluate(
        service: AccessibilityService,
        pkg: String,
        cfg: UiHiderConfig,
        screenW: Int,
        screenH: Int,
        force: Boolean = false,
    ) {
        if (!hasEnabledRuleFor(pkg, cfg)) {
            if (lastCommands.isNotEmpty()) clearAll(service)
            return
        }
        val now = SystemClock.uptimeMillis()
        if (!force && now - lastRunAt < MIN_RUN_INTERVAL_MS) return
        lastRunAt = now

        val root = runCatching { service.rootInActiveWindow }.getOrNull() ?: return
        var pressBack = false
        try {
            if (root.packageName?.toString() != pkg) return
            commandBuf.clear()
            val enabled = cfg.enabledPresetIds
            when (pkg) {
                "com.instagram.android", "com.myinsta.android" -> {
                    if (ID_IG_FEED in enabled) evalInstagramFeed(pkg, root, screenW, screenH)
                    if (ID_IG_EXPLORE in enabled) evalInstagramExplore(pkg, root, screenW, screenH)
                }
                "com.google.android.youtube", "app.revanced.android.youtube", "app.morphe.android.youtube" -> {
                    if (ID_YT_WATCH_LIST in enabled) evalYouTubeWatchList(pkg, root)
                    if (ID_YT_HOME_FEED in enabled) evalYouTubeHomeFeed(pkg, root, screenW, screenH)
                }
                "com.twitter.android" -> {
                    if (ID_X_FOR_YOU in enabled) evalXForYou(service, root, screenW, screenH)
                }
                "com.snapchat.android" -> {
                    if (ID_SNAP_STORIES in enabled && evalSnapchatStories(service, root)) {
                        pressBack = true
                    }
                }
                "com.pinterest" -> {
                    if (ID_PINTEREST_HOME in enabled) evalPinterestHome(root, screenW, screenH)
                }
            }
            if (commandBuf.isEmpty()) {
                consecutiveEmptyCount++
                // Avoid flickering overlays off/on when a single transient frame misses a view ID.
                if (lastCommands.isNotEmpty() && (force || consecutiveEmptyCount >= 2)) {
                    lastCommands = emptyList()
                    mainHandler.post { applyOverlays(service, emptyList()) }
                }
            } else {
                consecutiveEmptyCount = 0
                val next = ArrayList(commandBuf)
                if (next != lastCommands) {
                    lastCommands = next
                    mainHandler.post { applyOverlays(service, next) }
                }
            }
        } catch (_: Exception) {
            // Keep accessibility service resilient if a target app updates its view tree.
        } finally {
            @Suppress("DEPRECATION")
            root.recycle()
        }
        if (pressBack && now - lastSnapBackAt >= SNAP_BACK_COOLDOWN_MS) {
            lastSnapBackAt = now
            mainHandler.post { service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK) }
        }
    }

    fun clearAll(service: AccessibilityService, immediate: Boolean = false) {
        consecutiveEmptyCount = 0
        lastCommands = emptyList()
        val action = {
            if (overlays.isNotEmpty()) {
                val wm = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
                val animate = !immediate && !service.isEinkDisplay() && !service.isSystemAnimationsDisabled()
                val iter = overlays.iterator()
                while (iter.hasNext()) {
                    val entry = iter.next().value
                    iter.remove()
                    removeOverlayView(wm, entry.view, animate)
                }
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) action() else mainHandler.post(action)
    }

    // Main-thread keyed overlay diffing

    private fun applyOverlays(service: AccessibilityService, commands: List<UiHiderRect>) {
        val wm = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val animate = !service.isEinkDisplay() && !service.isSystemAnimationsDisabled()
        val coverColor = coverColor(service)
        val wanted = HashSet<String>(commands.size)

        for (cmd in commands) {
            if (cmd.isEmpty) continue
            wanted.add(cmd.key)
            val existing = overlays[cmd.key]
            if (existing != null) {
                if (existing.removing) {
                    existing.removing = false
                    existing.view.animate().cancel()
                    if (animate) existing.view.animate().alpha(1f).setDuration(140L).setInterpolator(enterEase).start()
                    else existing.view.alpha = 1f
                }
                existing.view.setBackgroundColor(coverColor)
                if (existing.rect.left != cmd.left || existing.rect.top != cmd.top ||
                    existing.rect.right != cmd.right || existing.rect.bottom != cmd.bottom
                ) {
                    existing.rect.set(cmd.left, cmd.top, cmd.right, cmd.bottom)
                    runCatching { wm.updateViewLayout(existing.view, makeParams(cmd)) }
                }
                continue
            }
            if (overlays.size >= MAX_OVERLAY_COUNT) continue
            val view = View(service).apply {
                setBackgroundColor(coverColor)
                alpha = if (animate) 0f else 1f
            }
            runCatching {
                wm.addView(view, makeParams(cmd))
                overlays[cmd.key] = OverlayEntry(view, Rect(cmd.left, cmd.top, cmd.right, cmd.bottom))
                if (animate) {
                    view.animate().alpha(1f).setDuration(160L).setInterpolator(enterEase).start()
                }
            }
        }

        val iter = overlays.iterator()
        while (iter.hasNext()) {
            val (key, entry) = iter.next()
            if (key !in wanted) {
                iter.remove()
                removeOverlayView(wm, entry.view, animate)
            }
        }
    }

    private fun removeOverlayView(wm: WindowManager, view: View, animate: Boolean) {
        view.animate().cancel()
        if (!animate || view.alpha < 0.05f) {
            runCatching { if (view.parent != null) wm.removeView(view) }
            return
        }
        view.animate()
            .alpha(0f)
            .setDuration(120L)
            .setInterpolator(exitEase)
            .withEndAction { runCatching { if (view.parent != null) wm.removeView(view) } }
            .start()
    }

    private fun makeParams(cmd: UiHiderRect): WindowManager.LayoutParams {
        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        if (!cmd.blockTouches) flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        return WindowManager.LayoutParams(
            cmd.width,
            cmd.height,
            cmd.left,
            cmd.top,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) setFitInsetsTypes(0)
        }
    }

    private fun coverColor(service: AccessibilityService): Int {
        val dark = (service.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        return if (dark) Color.BLACK else Color.WHITE
    }

    // Native ports of Curbox's 7 preset scripts

    private fun evalInstagramFeed(pkg: String, root: AccessibilityNodeInfo, screenW: Int, screenH: Int) {
        val nav = findIgBottomBar(pkg, root, screenW, screenH) ?: return
        var stories: AccessibilityNodeInfo? = null
        var pager: AccessibilityNodeInfo? = null
        var topBar: AccessibilityNodeInfo? = null
        try {
            nav.getBoundsInScreen(rectB)
            stories = findIgStoriesRow(pkg, root, screenW, screenH)
            if (stories == null && !isIgHomeShowing(pkg, root, screenW, screenH)) return
            if (isIgTabTitleSelected(pkg, root, "Following", screenW, screenH)) return

            pager = findOnScreen(root, "$pkg:id/swipeable_tab_view_pager", screenW, screenH)
                ?: findOnScreen(root, "$pkg:id/merged_feed_view_pager", screenW, screenH)
                ?: return
            pager.getBoundsInScreen(rectC)
            var y = rectC.top
            topBar = findOnScreen(root, "$pkg:id/news_tab", screenW, screenH)
            if (topBar != null) {
                topBar.getBoundsInScreen(rectD)
                if (rectD.bottom > y) y = rectD.bottom
            }
            if (stories != null) {
                stories.getBoundsInScreen(rectD)
                if (rectD.bottom > y) y = rectD.bottom
            }
            val bottom = rectB.top
            if (bottom > y) commandBuf.add(UiHiderRect("ig_feed", 0, y, screenW, bottom))
        } finally {
            recycleNode(topBar, root)
            recycleNode(pager, root)
            recycleNode(stories, root)
            recycleNode(nav, root)
        }
    }

    private fun evalInstagramExplore(pkg: String, root: AccessibilityNodeInfo, screenW: Int, screenH: Int) {
        val nav = findIgBottomBar(pkg, root, screenW, screenH) ?: return
        var search: AccessibilityNodeInfo? = null
        try {
            search = findOnScreen(root, "$pkg:id/action_bar_search_edit_text", screenW, screenH) ?: return
            val hasGrid = hasOnScreen(root, "$pkg:id/grid_card_layout_container", screenW, screenH) ||
                hasOnScreen(root, "$pkg:id/image_preview", screenW, screenH)
            if (!hasGrid) return
            nav.getBoundsInScreen(rectB)
            search.getBoundsInScreen(rectC)
            if (rectB.top > rectC.bottom) {
                commandBuf.add(UiHiderRect("ig_explore", 0, rectC.bottom, screenW, rectB.top))
            }
        } finally {
            recycleNode(search, root)
            recycleNode(nav, root)
        }
    }

    private fun findIgBottomBar(pkg: String, root: AccessibilityNodeInfo, screenW: Int, screenH: Int): AccessibilityNodeInfo? {
        for (id in IG_BOTTOM_TAB_IDS) {
            val hit = findOnScreen(root, "$pkg:id/$id", screenW, screenH)
            if (hit != null) return hit
        }
        return null
    }

    private fun findIgStoriesRow(pkg: String, root: AccessibilityNodeInfo, screenW: Int, screenH: Int): AccessibilityNodeInfo? {
        findOnScreen(root, "$pkg:id/reels_tray_container", screenW, screenH)?.let { return it }
        return findOnScreenByDesc(root, "reels tray container", screenW, screenH, maxDepth = 10)
    }

    private fun isIgHomeShowing(pkg: String, root: AccessibilityNodeInfo, screenW: Int, screenH: Int): Boolean {
        if (hasOnScreen(root, "$pkg:id/merged_feed_view_pager", screenW, screenH)) return true
        for (id in IG_HOME_IDS) {
            val tab = findOnScreen(root, "$pkg:id/$id", screenW, screenH) ?: continue
            try {
                if (tab.isSelected) return true
                val icon = findOnScreen(tab, "$pkg:id/tab_icon", screenW, screenH)
                if (icon != null) {
                    val selected = icon.isSelected && icon.isVisibleToUser
                    recycleNode(icon, tab)
                    if (selected) return true
                }
            } finally {
                recycleNode(tab, root)
            }
        }
        return false
    }

    private fun isIgTabTitleSelected(pkg: String, root: AccessibilityNodeInfo, label: String, screenW: Int, screenH: Int): Boolean {
        val nodes = runCatching {
            root.findAccessibilityNodeInfosByViewId("$pkg:id/tab_title")
        }.getOrNull() ?: return false
        var hit = false
        try {
            for (i in nodes.indices) {
                val n = nodes[i]
                if (!hit && n.isSelected && isOnScreenHoriz(n, screenW, screenH, rectA) &&
                    n.text?.toString() == label
                ) hit = true
            }
            return hit
        } finally {
            recycleList(nodes, root)
        }
    }

    private fun evalYouTubeWatchList(pkg: String, root: AccessibilityNodeInfo) {
        val nodes = runCatching {
            root.findAccessibilityNodeInfosByViewId("$pkg:id/watch_list")
        }.getOrNull() ?: return
        try {
            for (i in nodes.indices) {
                val n = nodes[i]
                if (n.isVisibleToUser) {
                    n.getBoundsInScreen(rectA)
                    if (rectA.right > rectA.left && rectA.bottom > rectA.top) {
                        commandBuf.add(UiHiderRect("yt_watch_$i", rectA.left, rectA.top, rectA.right, rectA.bottom))
                    }
                }
            }
        } finally {
            recycleList(nodes, root)
        }
    }

    private fun evalYouTubeHomeFeed(pkg: String, root: AccessibilityNodeInfo, screenW: Int, screenH: Int) {
        val logo = runCatching {
            root.findAccessibilityNodeInfosByViewId("$pkg:id/youtube_logo")
        }.getOrNull()
        val hasLogo = !logo.isNullOrEmpty()
        recycleList(logo, root)
        if (!hasLogo) return

        val lists = runCatching {
            root.findAccessibilityNodeInfosByViewId("$pkg:id/results")
        }.getOrNull() ?: return
        var feed: AccessibilityNodeInfo? = null
        var mini: AccessibilityNodeInfo? = null
        try {
            for (i in lists.indices) {
                val n = lists[i]
                if (n.isVisibleToUser) {
                    recycleNode(feed, root)
                    feed = n
                } else {
                    recycleNode(n, root)
                }
            }
            if (feed == null) return
            feed.getBoundsInScreen(rectB)
            mini = findOnScreen(root, "$pkg:id/floaty_bar_controls_view", screenW, screenH)
            if (mini == null) {
                commandBuf.add(UiHiderRect("yt_feed", rectB.left, rectB.top, rectB.right, rectB.bottom))
            } else {
                mini.getBoundsInScreen(rectC)
                commandBuf.addAll(
                    buildCutoutRects(
                        "yt_feed",
                        rectB.left, rectB.top, rectB.right, rectB.bottom,
                        rectC.left, rectC.top, rectC.right, rectC.bottom,
                    )
                )
            }
        } finally {
            recycleNode(mini, root)
            recycleNode(feed, root)
        }
    }

    private fun evalXForYou(service: AccessibilityService, root: AccessibilityNodeInfo, screenW: Int, screenH: Int) {
        val forYou = resolveAppString(service, "com.twitter.android", "guide_tab_title_for_you") ?: "For you"
        if (!hasSelectedDesc(root, forYou, maxDepth = 10)) return
        val list = findOnScreen(root, "android:id/list", screenW, screenH) ?: return
        try {
            list.getBoundsInScreen(rectB)
            if (rectB.right > rectB.left && rectB.bottom > rectB.top) {
                commandBuf.add(UiHiderRect("x_for_you", rectB.left, rectB.top, rectB.right, rectB.bottom))
            }
        } finally {
            recycleNode(list, root)
        }
    }

    private fun evalSnapchatStories(service: AccessibilityService, root: AccessibilityNodeInfo): Boolean {
        val storiesLabel = resolveAppString(service, "com.snapchat.android", "plus_default_tab_stories_title")
            ?: return false
        val firstTv = findFirstByClass(root, "android.widget.TextView", maxDepth = 8) ?: return false
        return try {
            firstTv.text?.toString() == storiesLabel
        } finally {
            recycleNode(firstTv, root)
        }
    }

    private fun evalPinterestHome(root: AccessibilityNodeInfo, screenW: Int, screenH: Int) {
        val home = findOnScreen(root, "com.pinterest:id/bottom_nav_home_icon", screenW, screenH) ?: return
        var feed: AccessibilityNodeInfo? = null
        try {
            if (!home.isSelected) return
            feed = findOnScreen(root, "com.pinterest:id/home_feed_container", screenW, screenH) ?: return
            home.getBoundsInScreen(rectB)
            feed.getBoundsInScreen(rectC)
            if (rectB.top > rectC.top) {
                commandBuf.add(UiHiderRect("pin_home", 0, rectC.top, screenW, rectB.top))
            }
        } finally {
            recycleNode(feed, root)
            recycleNode(home, root)
        }
    }

    private fun resolveAppString(service: AccessibilityService, pkg: String, resName: String): String? {
        val key = "$pkg:$resName"
        if (appStringCache.containsKey(key)) return appStringCache[key]
        val value = runCatching {
            val res = service.packageManager.getResourcesForApplication(pkg)
            val id = res.getIdentifier(resName, "string", pkg)
            if (id != 0) res.getString(id) else null
        }.getOrNull()
        appStringCache[key] = value
        return value
    }

    // Node lookup & recycling helpers

    private fun isOnScreenHoriz(node: AccessibilityNodeInfo?, screenW: Int, screenH: Int, out: Rect): Boolean {
        if (node == null || !node.isVisibleToUser) return false
        node.getBoundsInScreen(out)
        return out.right > 0 && out.left < screenW && out.bottom > 0 && out.top < screenH
    }

    private fun findOnScreen(root: AccessibilityNodeInfo, fullId: String, screenW: Int, screenH: Int): AccessibilityNodeInfo? {
        val nodes = runCatching { root.findAccessibilityNodeInfosByViewId(fullId) }.getOrNull() ?: return null
        var hit: AccessibilityNodeInfo? = null
        for (i in nodes.indices) {
            val n = nodes[i]
            if (hit == null && isOnScreenHoriz(n, screenW, screenH, rectA)) hit = n
            else recycleNode(n, root)
        }
        return hit
    }

    private fun hasOnScreen(root: AccessibilityNodeInfo, fullId: String, screenW: Int, screenH: Int): Boolean {
        val hit = findOnScreen(root, fullId, screenW, screenH) ?: return false
        recycleNode(hit, root)
        return true
    }

    private fun findOnScreenByDesc(
        node: AccessibilityNodeInfo,
        needle: String,
        screenW: Int,
        screenH: Int,
        maxDepth: Int,
        depth: Int = 0,
    ): AccessibilityNodeInfo? {
        if (depth > maxDepth) return null
        if (node.contentDescription?.toString()?.equals(needle, ignoreCase = true) == true &&
            isOnScreenHoriz(node, screenW, screenH, rectA)
        ) return node
        val count = node.childCount
        for (i in 0 until count) {
            val c = node.getChild(i) ?: continue
            val hit = findOnScreenByDesc(c, needle, screenW, screenH, maxDepth, depth + 1)
            if (hit != null) {
                if (hit !== c) recycleNode(c, node)
                return hit
            }
            recycleNode(c, node)
        }
        return null
    }

    private fun hasSelectedDesc(node: AccessibilityNodeInfo, label: String, maxDepth: Int, depth: Int = 0): Boolean {
        if (depth > maxDepth) return false
        if (node.isSelected && node.contentDescription?.toString()?.equals(label, ignoreCase = true) == true) return true
        val count = node.childCount
        for (i in 0 until count) {
            val c = node.getChild(i) ?: continue
            val found = try { hasSelectedDesc(c, label, maxDepth, depth + 1) } finally { recycleNode(c, node) }
            if (found) return true
        }
        return false
    }

    private fun findFirstByClass(node: AccessibilityNodeInfo, className: String, maxDepth: Int, depth: Int = 0): AccessibilityNodeInfo? {
        if (depth > maxDepth) return null
        if (depth > 0 && node.className?.toString() == className) return node
        val count = node.childCount
        for (i in 0 until count) {
            val c = node.getChild(i) ?: continue
            val hit = findFirstByClass(c, className, maxDepth, depth + 1)
            if (hit != null) {
                if (hit !== c) recycleNode(c, node)
                return hit
            }
            recycleNode(c, node)
        }
        return null
    }

    @Suppress("DEPRECATION")
    private fun recycleNode(node: AccessibilityNodeInfo?, root: AccessibilityNodeInfo?) {
        if (node != null && node !== root) node.recycle()
    }

    @Suppress("DEPRECATION")
    private fun recycleList(nodes: List<AccessibilityNodeInfo>?, root: AccessibilityNodeInfo?) {
        if (nodes == null) return
        for (i in nodes.indices) {
            val n = nodes[i]
            if (n !== root) n.recycle()
        }
    }

    private val IG_BOTTOM_TAB_IDS = arrayOf("profile_tab", "search_tab", "direct_tab")
    private val IG_HOME_IDS = arrayOf("feed_tab", "feed_switcher")
}
