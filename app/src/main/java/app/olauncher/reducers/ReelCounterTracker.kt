// Adapted from curbox-android's ReelAppConfig, ReelsCountTracker, and ReelBlocker (GPL-3.0-or-later).
package app.olauncher.reducers

import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.ConcurrentHashMap

data class ReelDetection(
    val comparator: String,
    val position: Int? = null,
    val isInstagramDmInbox: Boolean = false,
    val isInstagramHomeFeed: Boolean = false,
)

/**
 * Pure JVM-testable reel session & progression tracker ported directly from curbox-android's
 * ReelsCountTracker: handles pager indices, fast-swipe passed reels, 50-item dedup history,
 * session restarts on large back jumps, and 90% word-overlap text similarity filtering.
 */
class ReelProgressionTracker {
    companion object {
        const val UNKNOWN_INDEX = -1
        const val PAGER_SETTLE_MS = 150L
        const val PAGER_SETTLE_RECHECK_MS = 250L
        private const val PAGED_REEL_HISTORY = 50
        private const val MAX_SKIPPED_REELS = 10
    }

    private class PagerPosition(val index: Int, val scrolledAt: Long)
    private class PagedReel(
        val sessionStartedAt: Long,
        val index: Int,
        val author: String,
        var text: String,
    )
    private class PagedSession(val startedAt: Long) {
        var current: PagedReel? = null
        val seenIndices = HashSet<Int>()
    }

    private val pagerPositions = ConcurrentHashMap<String, PagerPosition>()
    private val pagedSessions = mutableMapOf<String, PagedSession>()
    private val recentPagedReels = mutableMapOf<String, ArrayDeque<PagedReel>>()
    private val lastDynamicText = mutableMapOf<String, String>()
    private val seenTextHistory = mutableMapOf<String, LinkedHashSet<String>>()
    // Reused on the single worker thread to avoid per-event HashMap allocations.
    private val wordsA = HashMap<String, Int>(32)
    private val wordsB = HashMap<String, Int>(32)

    // Instagram Home For-You tab guard so opening the app doesn't block before user scrolls.
    private var homeFeedEnteredAt: Long? = null
    private var homeFeedFirstReel: String? = null

    fun recordPagerScroll(pkg: String, index: Int, uptimeMs: Long) {
        if (index >= 0) pagerPositions[pkg] = PagerPosition(index, uptimeMs)
    }

    fun lastPagerScrollAt(pkg: String): Long? = pagerPositions[pkg]?.scrolledAt

    fun onLeftViewer(pkg: String) {
        lastDynamicText.remove(pkg)
        pagedSessions.remove(pkg)
    }

    /** Returns how many newly viewed reels were recorded by this observation (0, 1, or passed count). */
    fun onPagedObservation(
        pkg: String,
        currentText: String,
        explicitPosition: Int?,
        nowUptimeMs: Long,
    ): Int {
        if (explicitPosition != null) {
            val session = pagedSessions.getOrPut(pkg) { PagedSession(nowUptimeMs) }
            return recordPagedReel(
                pkg = pkg,
                session = session,
                index = explicitPosition,
                currentText = currentText.ifBlank { "position:$explicitPosition" },
                nowUptimeMs = nowUptimeMs,
                restartOnLargeBackJump = true,
            )
        }
        val session = pagedSessions.getOrPut(pkg) { PagedSession(nowUptimeMs) }
        val position = pagerPositions[pkg]
        if (position != null && nowUptimeMs - position.scrolledAt < PAGER_SETTLE_MS) return 0
        val index = position?.takeIf { it.scrolledAt >= session.startedAt }?.index ?: UNKNOWN_INDEX
        return recordPagedReel(pkg, session, index, currentText, nowUptimeMs, restartOnLargeBackJump = false)
    }

    /** Text-progression counter for apps without pager indices (TikTok, Snapchat, IG Lite). */
    fun onTextObservation(
        pkg: String,
        currentText: String,
        deduplicate: Boolean,
        initialComparator: String? = null,
    ): Int {
        if (currentText.trim().isBlank()) {
            if (!initialComparator.isNullOrBlank() && lastDynamicText[pkg].isNullOrEmpty()) {
                lastDynamicText[pkg] = initialComparator
            }
            return 0
        }
        val previousText = lastDynamicText[pkg] ?: ""
        if (currentText == previousText) return 0
        val substantial = isSubstantialTextChange(currentText, previousText)
        var counted = 0
        if (previousText.isNotEmpty() && substantial) {
            if (!deduplicate) {
                counted = 1
            } else {
                val seen = seenTextHistory.getOrPut(pkg) { LinkedHashSet() }
                if (seen.add(currentText)) {
                    counted = 1
                    while (seen.size > PAGED_REEL_HISTORY) {
                        val first = seen.firstOrNull() ?: break
                        seen.remove(first)
                    }
                }
            }
        }
        if (substantial || currentText.length > previousText.length) {
            lastDynamicText[pkg] = currentText
        }
        return counted
    }

    fun isWaitingForHomeFeedScroll(
        pkg: String,
        comparator: String,
        isInstagramHomeFeed: Boolean,
        nowUptimeMs: Long,
        sdkInt: Int,
    ): Boolean {
        if (!isInstagramHomeFeed) {
            homeFeedEnteredAt = null
            homeFeedFirstReel = null
            return false
        }
        val enteredAt = homeFeedEnteredAt ?: nowUptimeMs.also { homeFeedEnteredAt = it }
        val lastScroll = pagerPositions[pkg]?.scrolledAt
        if (lastScroll != null && lastScroll >= enteredAt) return false
        if (sdkInt < Build.VERSION_CODES.P && comparator.isNotBlank()) {
            val firstReel = homeFeedFirstReel ?: comparator.also { homeFeedFirstReel = it }
            if (comparator.lineSequence().first() != firstReel.lineSequence().first()) return false
        }
        return true
    }

    private fun recordPagedReel(
        pkg: String,
        session: PagedSession,
        index: Int,
        currentText: String,
        nowUptimeMs: Long,
        restartOnLargeBackJump: Boolean,
    ): Int {
        if (currentText.isBlank()) return 0
        val author = currentText.substringBefore('\n').trim()
        if (author.isEmpty()) return 0

        val reel = PagedReel(session.startedAt, index, author, currentText)
        val previous = session.current
        if (restartOnLargeBackJump && previous != null &&
            previous.index != UNKNOWN_INDEX && index != UNKNOWN_INDEX &&
            index < previous.index && previous.index - index > MAX_SKIPPED_REELS
        ) {
            val restarted = PagedSession(nowUptimeMs)
            pagedSessions[pkg] = restarted
            return recordPagedReel(pkg, restarted, index, currentText, nowUptimeMs, restartOnLargeBackJump = false)
        }
        if (previous != null && !isDifferentReel(previous, reel)) {
            previous.text = currentText
            return 0
        }

        var newlyCounted = 0
        session.current = reel
        val countedWhilePassing = index != UNKNOWN_INDEX && index in session.seenIndices
        if (previous != null && previous.index != UNKNOWN_INDEX && index != UNKNOWN_INDEX) {
            val passed = if (index > previous.index) previous.index + 1 until index
            else index + 1 until previous.index
            for (passedIndex in passed.take(MAX_SKIPPED_REELS)) {
                if (session.seenIndices.add(passedIndex)) newlyCounted++
            }
        }
        if (index != UNKNOWN_INDEX) session.seenIndices.add(index)

        val recent = recentPagedReels.getOrPut(pkg) { ArrayDeque() }
        val seenRecently = recent.any { !isDifferentReel(it, reel) }
        if (!seenRecently) {
            recent.addLast(reel)
            if (recent.size > PAGED_REEL_HISTORY) recent.removeFirst()
        }
        if (!seenRecently && !countedWhilePassing) {
            newlyCounted++
        }
        return newlyCounted
    }

    private fun isDifferentReel(first: PagedReel, second: PagedReel): Boolean {
        if (first.sessionStartedAt == second.sessionStartedAt &&
            first.index != UNKNOWN_INDEX && second.index != UNKNOWN_INDEX
        ) {
            return first.index != second.index || first.author != second.author
        }
        return first.author != second.author || isSubstantialTextChange(first.text, second.text)
    }

    internal fun isSubstantialTextChange(currentText: String, previousText: String): Boolean {
        if (currentText.isEmpty() || previousText.isEmpty()) return true
        wordsA.clear()
        wordsB.clear()
        countWords(currentText, wordsA)
        countWords(previousText, wordsB)
        if (wordsA.isEmpty() || wordsB.isEmpty()) return true

        val smaller = if (wordsA.size < wordsB.size) wordsA else wordsB
        val larger = if (wordsA.size < wordsB.size) wordsB else wordsA
        var intersection = 0
        var totalSmaller = 0
        for ((word, count) in smaller) {
            totalSmaller += count
            intersection += minOf(count, larger[word] ?: 0)
        }
        if (totalSmaller == 0) return true
        return (intersection.toFloat() / totalSmaller.toFloat()) < 0.90f
    }

    private fun countWords(text: String, out: HashMap<String, Int>) {
        var start = -1
        for (i in text.indices) {
            if (text[i].isWhitespace()) {
                if (start != -1) {
                    val w = text.substring(start, i)
                    out[w] = (out[w] ?: 0) + 1
                    start = -1
                }
            } else if (start == -1) {
                start = i
            }
        }
        if (start != -1) {
            val w = text.substring(start)
            out[w] = (out[w] ?: 0) + 1
        }
    }
}

/**
 * Native Kotlin port of curbox-android's ReelAppConfig view-tree detectors (zero scripting VM).
 */
class ReelCounterTracker {
    val progression = ReelProgressionTracker()

    private val snapViewCountRegex = Regex("[0-9][0-9.,]*[KMB]?")
    // All detect* calls run serialized on ReducerEngine's single worker thread, so scratch buffers are safe.
    private val hitRect = Rect()
    private val viewerRect = Rect()
    private val pageRect = Rect()
    private val subRect = Rect()
    private val textBuf = StringBuilder(256)
    private val scratchNodes = ArrayList<AccessibilityNodeInfo>(16)

    private fun pagerClassFor(pkg: String): String? = when (pkg) {
        "com.instagram.android", "com.myinsta.android" -> "androidx.viewpager.widget.ViewPager"
        "com.facebook.katana" -> "androidx.recyclerview.widget.RecyclerView"
        else -> null
    }

    /** Records vertical reel pager scroll positions inline before any throttling. Returns true if settle recheck is needed. */
    fun onPagerEvent(event: AccessibilityEvent): Boolean {
        if (event.eventType != AccessibilityEvent.TYPE_VIEW_SCROLLED) return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
        val pkg = event.packageName?.toString() ?: return false
        val wantClass = pagerClassFor(pkg) ?: return false
        if (event.className?.toString() != wantClass || event.scrollDeltaY == 0) return false
        if (event.fromIndex < 0) return false
        progression.recordPagerScroll(pkg, event.fromIndex, SystemClock.uptimeMillis())
        return true
    }

    fun isRelevantEvent(pkg: String, eventType: Int): Boolean = when (pkg) {
        "com.snapchat.android" ->
            (eventType and (AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)) != 0
        else ->
            (eventType and (
                AccessibilityEvent.TYPE_VIEW_SCROLLED or
                    AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
                    AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
                    AccessibilityEvent.TYPE_VIEW_FOCUSED
                )) != 0
    }

    fun detect(
        pkg: String,
        eventType: Int,
        fromIndex: Int,
        root: AccessibilityNodeInfo,
        screenW: Int,
        screenH: Int,
    ): ReelDetection? = when (pkg) {
        "com.instagram.android", "com.myinsta.android" -> detectInstagram(pkg, root, screenW, screenH)
        "com.instagram.lite" -> detectInstagramLite(fromIndex, root, screenW, screenH)
        "com.google.android.youtube", "app.revanced.android.youtube", "app.morphe.android.youtube" ->
            detectYouTube(pkg, root, screenW, screenH)
        "com.facebook.katana" -> detectFacebook(root, screenW, screenH)
        "com.snapchat.android" -> detectSnapchat(root, screenW, screenH)
        "com.zhiliaoapp.musically" -> detectTikTok(root, screenW, screenH)
        else -> null
    }

    /** Returns count delta (>= 0) after applying the detection result through Curbox's state machine. */
    fun count(pkg: String, detection: ReelDetection?): Int {
        if (detection == null) {
            progression.onLeftViewer(pkg)
            return 0
        }
        val now = SystemClock.uptimeMillis()
        return when (pkg) {
            "com.google.android.youtube", "app.revanced.android.youtube", "app.morphe.android.youtube" ->
                if (detection.position != null) {
                    progression.onPagedObservation(pkg, detection.comparator, detection.position, now)
                } else 0
            "com.instagram.android", "com.myinsta.android", "com.facebook.katana" ->
                progression.onPagedObservation(pkg, detection.comparator, null, now)
            "com.snapchat.android" ->
                progression.onPagedObservation(pkg, detection.comparator, null, now)
            "com.instagram.lite" ->
                progression.onTextObservation(pkg, detection.comparator, deduplicate = false, initialComparator = "position:0")
            else ->
                progression.onTextObservation(pkg, detection.comparator, deduplicate = true)
        }
    }

    @Suppress("DEPRECATION")
    private fun recycleNode(node: AccessibilityNodeInfo?, root: AccessibilityNodeInfo? = null, keep: AccessibilityNodeInfo? = null) {
        if (node != null && node !== root && node !== keep) node.recycle()
    }

    @Suppress("DEPRECATION")
    private fun recycleList(nodes: List<AccessibilityNodeInfo>?, root: AccessibilityNodeInfo? = null, keep: AccessibilityNodeInfo? = null) {
        if (nodes == null) return
        for (i in nodes.indices) {
            val n = nodes[i]
            if (n !== root && n !== keep) n.recycle()
        }
    }

    private fun isOnScreen(node: AccessibilityNodeInfo?, screenW: Int, screenH: Int, out: Rect): Boolean {
        if (node == null || !node.isVisibleToUser) return false
        node.getBoundsInScreen(out)
        return out.right > 0 && out.left < screenW && out.bottom > 0 && out.top < screenH
    }

    private fun findOnScreen(
        root: AccessibilityNodeInfo,
        fullId: String,
        screenW: Int,
        screenH: Int,
    ): AccessibilityNodeInfo? {
        val nodes = runCatching { root.findAccessibilityNodeInfosByViewId(fullId) }.getOrNull() ?: return null
        var hit: AccessibilityNodeInfo? = null
        for (i in nodes.indices) {
            val n = nodes[i]
            if (hit == null && isOnScreen(n, screenW, screenH, hitRect)) hit = n
            else recycleNode(n, root)
        }
        return hit
    }

    private fun hasOnScreen(
        root: AccessibilityNodeInfo,
        fullId: String,
        screenW: Int,
        screenH: Int,
    ): Boolean {
        val hit = findOnScreen(root, fullId, screenW, screenH) ?: return false
        recycleNode(hit, root)
        return true
    }

    private fun findInPage(
        page: AccessibilityNodeInfo,
        pageTop: Int,
        pageBottom: Int,
        fullId: String,
        screenW: Int,
        screenH: Int,
    ): AccessibilityNodeInfo? {
        val nodes = runCatching { page.findAccessibilityNodeInfosByViewId(fullId) }.getOrNull() ?: return null
        var hit: AccessibilityNodeInfo? = null
        for (i in nodes.indices) {
            val node = nodes[i]
            if (hit == null && isOnScreen(node, screenW, screenH, hitRect)) {
                val cy = (hitRect.top + hitRect.bottom) * 0.5f
                if (cy >= pageTop && cy <= pageBottom) {
                    hit = node
                    continue
                }
            }
            recycleNode(node, page)
        }
        return hit
    }

    private fun detectInstagram(
        pkg: String,
        root: AccessibilityNodeInfo,
        screenW: Int,
        screenH: Int,
    ): ReelDetection? {
        val viewer = findOnScreen(root, "$pkg:id/clips_viewer_view_pager", screenW, screenH) ?: return null
        var page: AccessibilityNodeInfo? = null
        try {
            viewer.getBoundsInScreen(viewerRect)
            val dmInbox = hasOnScreen(root, "$pkg:id/reply_bar_container_scroll_view", screenW, screenH)
            val homeFeed = isInstagramHomeFeed(viewer, root, "$pkg:id/merged_feed_view_pager")

            page = findFullOverlay(root, "$pkg:id/clips_item_overlay_component", viewerRect.height())
                ?: return ReelDetection("", isInstagramDmInbox = dmInbox, isInstagramHomeFeed = homeFeed)
            page.getBoundsInScreen(pageRect)
            val ufi = findInPage(page, pageRect.top, pageRect.bottom, "$pkg:id/clips_ufi_component", screenW, screenH)
                ?: return null
            recycleNode(ufi, page)

            val authorNode = findInPage(page, pageRect.top, pageRect.bottom, "$pkg:id/clips_author_username", screenW, screenH)
            val author = try {
                authorNode?.text?.toString()?.trim()
            } finally {
                recycleNode(authorNode, page)
            }
            if (author.isNullOrEmpty()) {
                return ReelDetection("", isInstagramDmInbox = dmInbox, isInstagramHomeFeed = homeFeed)
            }
            val sb = StringBuilder(author)
            val cap = findInPage(page, pageRect.top, pageRect.bottom, "$pkg:id/clips_caption_component", screenW, screenH)
            if (cap != null) {
                try {
                    val capText = collectSubtreeText(cap, maxDepth = 4, maxChars = 4000)
                    if (capText.isNotEmpty()) sb.append('\n').append(capText)
                } finally {
                    recycleNode(cap, page)
                }
            }
            for (countId in IG_COUNT_IDS) {
                val n = findInPage(page, pageRect.top, pageRect.bottom, "$pkg:id/$countId", screenW, screenH)
                if (n != null) {
                    val txt = try { n.text?.toString() } finally { recycleNode(n, page) }
                    if (!txt.isNullOrEmpty()) sb.append('\n').append(txt)
                }
            }
            // Refresh the single page node (1 IPC instead of a full tree search) to avoid mixing two reels mid-swipe.
            if (!page.refresh() || !page.isVisibleToUser) {
                return ReelDetection("", isInstagramDmInbox = dmInbox, isInstagramHomeFeed = homeFeed)
            }
            page.getBoundsInScreen(subRect)
            if (subRect.height() < viewerRect.height() * 0.85f) {
                return ReelDetection("", isInstagramDmInbox = dmInbox, isInstagramHomeFeed = homeFeed)
            }
            return ReelDetection(sb.toString(), isInstagramDmInbox = dmInbox, isInstagramHomeFeed = homeFeed)
        } finally {
            recycleNode(page, root)
            recycleNode(viewer, root)
        }
    }

    private fun isInstagramHomeFeed(
        viewer: AccessibilityNodeInfo,
        root: AccessibilityNodeInfo,
        feedPagerId: String,
    ): Boolean {
        var parent = viewer.parent
        var steps = 0
        while (parent != null && steps < 8) {
            if (parent.viewIdResourceName == feedPagerId) {
                recycleNode(parent, root, viewer)
                return true
            }
            val next = parent.parent
            recycleNode(parent, root, viewer)
            parent = next
            steps++
        }
        recycleNode(parent, root, viewer)
        return false
    }

    private fun findFullOverlay(
        root: AccessibilityNodeInfo,
        fullId: String,
        viewerHeight: Int,
    ): AccessibilityNodeInfo? {
        val nodes = runCatching { root.findAccessibilityNodeInfosByViewId(fullId) }.getOrNull() ?: return null
        val minH = viewerHeight * 0.85f
        var hit: AccessibilityNodeInfo? = null
        for (i in nodes.indices) {
            val n = nodes[i]
            if (hit == null && n.isVisibleToUser) {
                n.getBoundsInScreen(hitRect)
                if (hitRect.height() >= minH) {
                    hit = n
                    continue
                }
            }
            recycleNode(n, root)
        }
        return hit
    }

    private fun detectInstagramLite(
        fromIndex: Int,
        root: AccessibilityNodeInfo,
        screenW: Int,
        screenH: Int,
    ): ReelDetection? {
        var node: AccessibilityNodeInfo? = root.getChild(0) ?: return null
        try {
            for (i in 1 until IG_LITE_PATH.size) {
                val targetClass = IG_LITE_PATH[i]
                var child: AccessibilityNodeInfo? = null
                val count = node!!.childCount
                for (idx in 0 until count) {
                    val c = node.getChild(idx) ?: continue
                    if (child == null && c.className?.toString() == targetClass) child = c
                    else recycleNode(c, root)
                }
                if (child == null) return null
                recycleNode(node, root)
                node = child
            }
            if (!isOnScreen(node, screenW, screenH, hitRect) || hitRect.height() < screenH * 0.8f) return null
            return if (fromIndex >= 0) ReelDetection("position:$fromIndex") else ReelDetection("")
        } finally {
            recycleNode(node, root)
        }
    }

    private fun detectYouTube(
        pkg: String,
        root: AccessibilityNodeInfo,
        screenW: Int,
        screenH: Int,
    ): ReelDetection? {
        val viewer = findOnScreen(root, "$pkg:id/reel_recycler", screenW, screenH) ?: return null
        var page: AccessibilityNodeInfo? = null
        var contentNode: AccessibilityNodeInfo? = null
        try {
            viewer.getBoundsInScreen(viewerRect)
            val minH = viewerRect.height() * 0.85f
            for (i in 0 until viewer.childCount) {
                val c = viewer.getChild(i) ?: continue
                if (page == null && isOnScreen(c, screenW, screenH, pageRect) && pageRect.height() >= minH) {
                    page = c
                } else {
                    recycleNode(c, root)
                }
            }
            if (page == null) return ReelDetection("")

            val rowIndex = page.collectionItemInfo?.rowIndex
            val author = findDescContaining(page, "Go to channel", maxDepth = 12) ?: "?"
            contentNode = findOnScreen(page, "$pkg:id/reel_player_page_content", screenW, screenH) ?: page
            val text = cleanYouTubeComparator(collectSubtreeText(contentNode, maxDepth = 18, maxChars = 12000))
            val comp = if (text.isBlank()) author else "$author\n$text"
            return ReelDetection(comparator = comp, position = rowIndex?.takeIf { it >= 0 })
        } finally {
            if (contentNode !== page) recycleNode(contentNode, root)
            recycleNode(page, root)
            recycleNode(viewer, root)
        }
    }

    private fun detectFacebook(
        root: AccessibilityNodeInfo,
        screenW: Int,
        screenH: Int,
    ): ReelDetection? {
        scratchNodes.clear()
        var viewer: AccessibilityNodeInfo? = null
        var page: AccessibilityNodeInfo? = null
        var content: AccessibilityNodeInfo? = null
        try {
            collectByClass(root, "androidx.recyclerview.widget.RecyclerView", scratchNodes, maxDepth = 10)
            for (i in scratchNodes.indices) {
                val list = scratchNodes[i]
                if (isOnScreen(list, screenW, screenH, viewerRect) &&
                    viewerRect.width() >= screenW * 0.9f &&
                    viewerRect.height() >= screenH * 0.7f
                ) {
                    val foundPage = findFacebookPage(list, screenW, screenH, viewerRect.height())
                    if (foundPage != null) {
                        viewer = list
                        page = foundPage
                        break
                    }
                }
            }
            if (viewer == null || page == null) {
                return if (findDescContaining(root, "Reels tab details", maxDepth = 8) != null) ReelDetection("") else null
            }
            content = page.getChild(0) ?: return ReelDetection("")
            val author = findFacebookAuthor(content) ?: return ReelDetection("")
            val desc = content.contentDescription?.toString()?.trim()
            return ReelDetection(if (desc.isNullOrEmpty()) author else "$author\n$desc")
        } finally {
            recycleNode(content, root)
            recycleNode(page, root)
            recycleList(scratchNodes, root)
            scratchNodes.clear()
        }
    }

    private fun findFacebookPage(
        list: AccessibilityNodeInfo,
        screenW: Int,
        screenH: Int,
        viewerHeight: Int,
    ): AccessibilityNodeInfo? {
        val minH = viewerHeight * 0.85f
        for (idx in 0 until list.childCount) {
            val p = list.getChild(idx) ?: continue
            if (isFacebookReelPage(p, screenW, screenH)) {
                p.getBoundsInScreen(pageRect)
                if (pageRect.height() >= minH) return p
            }
            recycleNode(p, list)
        }
        return null
    }

    private fun isFacebookReelPage(page: AccessibilityNodeInfo, screenW: Int, screenH: Int): Boolean {
        if (!isOnScreen(page, screenW, screenH, pageRect) || pageRect.width() < screenW * 0.9f) return false
        var node: AccessibilityNodeInfo? = page
        var matched = false
        for (step in 0 until 8) {
            val next = node?.getChild(0) ?: break
            if (node !== page) recycleNode(node, page)
            node = next
            node.getBoundsInScreen(subRect)
            if (subRect.width() < pageRect.width() * 0.5f || subRect.height() < pageRect.height() * 0.5f) break
            if (node.className?.toString() == "android.widget.FrameLayout") {
                matched = true
                break
            }
        }
        if (node !== page) recycleNode(node, page)
        return matched
    }

    private fun findFacebookAuthor(content: AccessibilityNodeInfo): String? {
        val buttons = ArrayList<AccessibilityNodeInfo>(8)
        try {
            collectByClass(content, "android.widget.Button", buttons, maxDepth = 8)
            for (i in buttons.indices) {
                val btn = buttons[i]
                val t = btn.text?.toString()?.trim()
                val d = btn.contentDescription?.toString()?.trim()
                if (!t.isNullOrEmpty() && t == d) return t
            }
            return null
        } finally {
            recycleList(buttons, content)
        }
    }

    private fun detectSnapchat(
        root: AccessibilityNodeInfo,
        screenW: Int,
        screenH: Int,
    ): ReelDetection? {
        val likes = runCatching { root.findAccessibilityNodeInfosByViewId("com.snapchat.android:id/favorite") }
            .getOrNull() ?: return if (hasOnScreen(root, "com.snapchat.android:id/spotlight_container", screenW, screenH)) ReelDetection("") else null
        var swiping = false
        try {
            for (i in likes.indices) {
                val like = likes[i]
                if (!isOnScreen(like, screenW, screenH, hitRect)) continue
                val page = like.parent ?: continue
                try {
                    page.getBoundsInScreen(pageRect)
                    if (pageRect.width() >= screenW * 0.8f && pageRect.height() >= screenH * 0.7f) {
                        textBuf.setLength(0)
                        for (cIdx in 0 until page.childCount) {
                            val c = page.getChild(cIdx) ?: continue
                            try {
                                val t = c.text?.toString()?.trim()
                                if (!t.isNullOrEmpty()) textBuf.append(t).append('\n')
                                if (c.className?.toString() == "android.widget.LinearLayout") {
                                    val sound = collectSubtreeText(c, maxDepth = 2, maxChars = 200)
                                    if (sound.isNotEmpty()) textBuf.append(sound).append('\n')
                                }
                            } finally {
                                recycleNode(c, root)
                            }
                        }
                        return ReelDetection(cleanSnapchatComparator(textBuf.toString()))
                    }
                    swiping = true
                } finally {
                    recycleNode(page, root)
                }
            }
        } finally {
            recycleList(likes, root)
        }
        return if (swiping || hasOnScreen(root, "com.snapchat.android:id/spotlight_container", screenW, screenH)) {
            ReelDetection("")
        } else null
    }

    private fun detectTikTok(
        root: AccessibilityNodeInfo,
        screenW: Int,
        screenH: Int,
    ): ReelDetection? {
        val viewer = findOnScreen(root, "com.zhiliaoapp.musically:id/view_pager_layout_wrapper", screenW, screenH)
            ?: return null
        var video: AccessibilityNodeInfo? = null
        try {
            val videos = runCatching { root.findAccessibilityNodeInfosByViewId("com.zhiliaoapp.musically:id/long_press_layout") }
                .getOrNull()
            if (videos != null) {
                if (videos.isNotEmpty()) video = videos[0]
                for (i in 1 until videos.size) recycleNode(videos[i], root)
            }
            if (video == null) return null // Presence check matching Curbox (TikTok marks video hidden while visible)
            viewer.getBoundsInScreen(viewerRect)
            if (viewerRect.width() < screenW * 0.9f || viewerRect.height() < screenH * 0.75f) return null

            scratchNodes.clear()
            collectByClass(root, "android.widget.EditText", scratchNodes, maxDepth = 8)
            var commentOpen = false
            for (i in scratchNodes.indices) {
                if (isOnScreen(scratchNodes[i], screenW, screenH, hitRect) && hitRect.top > screenH * 0.6f) {
                    commentOpen = true
                    break
                }
            }
            if (commentOpen) return null

            val sb = StringBuilder()
            findOnScreen(root, "com.zhiliaoapp.musically:id/title", screenW, screenH)?.let {
                try { sb.append(collectSubtreeText(it, maxDepth = 2, maxChars = 1000)) } finally { recycleNode(it, root) }
            }
            findOnScreen(root, "com.zhiliaoapp.musically:id/p89", screenW, screenH)?.let {
                try { sb.append('\n').append(collectSubtreeText(it, maxDepth = 4, maxChars = 2000)) } finally { recycleNode(it, root) }
            }
            return ReelDetection(sb.toString().trim())
        } finally {
            recycleList(scratchNodes, root)
            scratchNodes.clear()
            recycleNode(video, root)
            recycleNode(viewer, root)
        }
    }

    private fun collectSubtreeText(root: AccessibilityNodeInfo, maxDepth: Int, maxChars: Int): String {
        textBuf.setLength(0)
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            if (depth > maxDepth || textBuf.length >= maxChars) return
            n.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let {
                if (textBuf.isNotEmpty()) textBuf.append(' ')
                textBuf.append(it)
            }
            val count = n.childCount
            for (i in 0 until count) {
                if (textBuf.length >= maxChars) break
                val c = n.getChild(i) ?: continue
                try { walk(c, depth + 1) } finally { recycleNode(c, root) }
            }
        }
        walk(root, 0)
        return if (textBuf.length > maxChars) textBuf.substring(0, maxChars) else textBuf.toString()
    }

    private fun collectByClass(
        root: AccessibilityNodeInfo,
        className: String,
        out: MutableList<AccessibilityNodeInfo>,
        maxDepth: Int,
        depth: Int = 0,
    ) {
        if (depth > maxDepth || out.size >= 16) return
        val matched = root.className?.toString() == className
        if (matched && depth > 0) out.add(root)
        val count = root.childCount
        for (i in 0 until count) {
            if (out.size >= 16) break
            val c = root.getChild(i) ?: continue
            val sizeBefore = out.size
            collectByClass(c, className, out, maxDepth, depth + 1)
            val addedSelf = out.size > sizeBefore && out[sizeBefore] === c
            if (!addedSelf) recycleNode(c, root)
        }
    }

    private fun findDescContaining(root: AccessibilityNodeInfo, needle: String, maxDepth: Int, depth: Int = 0): String? {
        if (depth > maxDepth) return null
        val desc = root.contentDescription?.toString()
        if (desc != null && desc.contains(needle, ignoreCase = true) && root.isVisibleToUser) return desc
        val count = root.childCount
        for (i in 0 until count) {
            val c = root.getChild(i) ?: continue
            val hit = try { findDescContaining(c, needle, maxDepth, depth + 1) } finally { recycleNode(c, root) }
            if (hit != null) return hit
        }
        return null
    }

    private fun cleanSnapchatComparator(value: String): String = value.lines()
        .map { it.trim() }
        .filterNot { it.isEmpty() || snapViewCountRegex.matches(it) }
        .joinToString("\n") { it.take(30) }

    private fun cleanYouTubeComparator(value: String): String {
        val compact = if ('\n' in value) value.replace("\n", "") else value
        if (compact.length <= 15 || compact.contains("PostPostPostlike")) return ""
        var out = compact
        if (out.contains("Video Progress")) out = out.replace("Video Progress", "")
        if (out.contains("Tap to watch live")) out = out.replace("Tap to watch live", "")
        if (out.contains("Go to channel")) out = out.replace("Go to channel", "")
        if (out.contains("soundVideo ProgressSearchMoreHomeHomeShortsShortsCreateSubscriptions")) {
            out = out.replace("soundVideo ProgressSearchMoreHomeHomeShortsShortsCreateSubscriptions", "")
        }
        if (out.contains("soundSearchMoreHomeHomeShortsShortsCreateSubscriptions")) {
            out = out.replace("soundSearchMoreHomeHomeShortsShortsCreateSubscriptions", "")
        }
        return out
    }

    private companion object {
        val IG_COUNT_IDS = arrayOf("comment_count", "repost_count", "save_count")
        val IG_LITE_PATH = arrayOf(
            "android.widget.FrameLayout",
            "androidx.recyclerview.widget.RecyclerView",
            "android.view.ViewGroup",
            "android.view.ViewGroup",
        )
    }
}

