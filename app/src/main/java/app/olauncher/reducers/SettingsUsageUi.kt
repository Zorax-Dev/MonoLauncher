// Adapted from curbox-android's AllAppsUsageFragment (GPL-3.0-or-later) for offline use in MonoLauncher.
package app.olauncher.reducers

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.graphics.ColorUtils
import androidx.core.widget.ImageViewCompat
import androidx.fragment.app.FragmentActivity
import app.olauncher.R
import app.olauncher.helper.getColorFromAttr
import app.olauncher.helper.isEinkDisplay
import app.olauncher.helper.isSystemAnimationsDisabled
import app.olauncher.helper.openAppInfo
import app.olauncher.helper.usageStats.EventLogWrapper
import app.olauncher.reducers.dots.DotArt
import app.olauncher.reducers.dots.DotArtView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

data class RichAppUsage(
    val packageName: String,
    val label: String,
    val category: String,
    val durationMs: Long,
    val icon: Drawable?,
)

data class RichDayUsage(
    val dayOffset: Int,
    val dayLetter: String,
    val headerLabel: String,
    val totalMs: Long,
    val apps: List<RichAppUsage>,
)

/**
 * Curbox-style Usage tab with living halftone DotArtView, touch ripple physics,
 * auto-changing designs, floating pill weekly chart, week switcher, on-screen
 * Material 3 BottomSheet menu (never clipped), sleek wellbeing summary card,
 * rounded app icons + categories, and ignore-apps filter.
 */
class SettingsUsageUi(
    private val context: Context,
    private val activity: FragmentActivity,
    private val scope: CoroutineScope,
    private val container: LinearLayout,
    private val onExportCsv: (String) -> Unit,
    private val onOpenDetail: (String, (LinearLayout) -> Unit) -> Unit,
    private val onAddBlockedApps: (Set<String>) -> Unit,
) {
    private var weekOffset = 0
    private var selectedDayInWeek = -1
    private var currentArt: DotArt? = null
    private var artView: DotArtView? = null
    private var artJob: Job? = null
    private var loadJob: Job? = null
    private var autoCycleRunnable: Runnable? = null
    private var cachedWeekDays: List<RichDayUsage> = emptyList()
    private val iconCache = HashMap<String, Drawable>()
    private lateinit var bodyContainer: LinearLayout
    private var lastRenderedThemeId: String? = null
    private var lastRenderedGranted: Boolean? = null
    private var cachedHeroRefs: HeroRefs? = null

    private class HeroRefs(
        val dateLabelView: TextView,
        val totalView: TextView,
        val chartView: UsageBarChartView,
        val weekRangeTv: TextView,
        val nextBtn: View,
    )

    private val theme get() = app.olauncher.data.WadaTheme.active(context)
    private val isDark get() = theme.isDark
    private val fg get() = theme.fg
    private val fgMuted get() = theme.fgMuted
    private val inverse get() = theme.inverse
    private val sheetBg get() = theme.sheetSurface
    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).toInt()
    private val hPad get() = context.resources.getDimensionPixelSize(R.dimen.settings_horizontal_padding)

    fun onShown() {
        val state = ReducerStore.get(context)
        val granted = ReducerPermissions.isGranted(context, ReducerKey.USAGE)
        val curThemeId = theme.id
        if (container.childCount > 0 &&
            lastRenderedThemeId == curThemeId &&
            lastRenderedGranted == granted
        ) {
            val refs = cachedHeroRefs
            if (granted && refs != null) {
                artView?.setMotion(parseMotion(state.usageArtMotion))
                loadWeek(refs.dateLabelView, refs.totalView, refs.chartView, refs.weekRangeTv, refs.nextBtn, bodyContainer)
                scheduleAutoCycleIfAutoMode()
            }
            return
        }
        val picked = DotArt.find(state.usageArtId)
        currentArt = picked ?: DotArt.entries.filter { it != currentArt }.random()
        render()
    }

    fun onHidden() {
        stopAutoCycle()
        artJob?.cancel()
        loadJob?.cancel()
    }

    fun render() {
        container.removeAllViews()
        val granted = ReducerPermissions.isGranted(context, ReducerKey.USAGE)
        lastRenderedThemeId = theme.id
        lastRenderedGranted = granted
        cachedHeroRefs = null
        if (!granted) {
            val wrap = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(hPad, dp(24), hPad, dp(24))
            }
            val gate = card().apply { setPadding(dp(22), dp(24), dp(22), dp(22)) }
            gate.addView(TextView(context).apply {
                text = context.getString(R.string.usage_grant_title)
                setTextColor(fg)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
                typeface = Typeface.create("sans-serif", Typeface.BOLD)
            })
            gate.addView(TextView(context).apply {
                text = context.getString(R.string.usage_grant_body)
                setTextColor(fgMuted)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
            })
            gate.addView(pillButton(context.getString(R.string.perm_grant_action)) {
                ReducerPermissions.openPermission(activity, ReducerKey.USAGE)
            })
            wrap.addView(gate)
            container.addView(wrap)
            return
        }

        val state = ReducerStore.get(context)
        val chosenArt = currentArt ?: DotArt.TULIPS.also { currentArt = it }

        // Hero Frame: full-bleed DotArtView + overlaid TOTAL TODAY, vector icons & pill bars
        val hero = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2)
        }
        val dotView = DotArtView(context).apply {
            // Match overlay height exactly so no dead vertical gap appears below the week bar
            layoutParams = FrameLayout.LayoutParams(-1, -1)
            setMotion(parseMotion(state.usageArtMotion))
        }
        artView = dotView
        hero.addView(dotView)

        val overlay = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(-1, -2)
            setPadding(hPad, dp(16), hPad, dp(8))
        }
        dotView.alsoFollowTouchesOn(overlay)

        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val heroText = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        val dateLabelView = TextView(context).apply {
            text = "TOTAL TODAY"
            setTextColor(fgMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            letterSpacing = 0.08f
        }
        val totalView = TextView(context).apply {
            val cached = cachedWeekDays.getOrNull(selectedDayInWeek)
            text = if (cached != null) UsageFormatter.formatDuration(cached.totalMs) else "0m"
            alpha = if (cached != null) 1f else 0.3f
            setTextColor(fg)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 52f)
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            fontFeatureSettings = "tnum"
            includeFontPadding = false
        }
        heroText.addView(dateLabelView)
        heroText.addView(totalView)
        topRow.addView(heroText)

        // Share summary card button (Curbox vector icon)
        topRow.addView(iconAction(R.drawable.ic_share_24, "Share daily summary") {
            showSummaryDialog()
        })

        // Overflow 3-dots menu -> sleek rounded BottomSheetDialog (never clips off-screen!)
        topRow.addView(iconAction(R.drawable.outline_more_vert_24, "Usage options") {
            showOptionsSheet()
        })
        overlay.addView(topRow)

        val chartView = UsageBarChartView(context).apply {
            layoutParams = LinearLayout.LayoutParams(-1, dp(164)).apply { topMargin = dp(16) }
        }
        overlay.addView(chartView)

        // Week navigation bar (< Dec 21 to Dec 27 >)
        val weekBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
        }
        val weekRangeTv = TextView(context).apply {
            text = ""
            setTextColor(fg)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        lateinit var nextBtn: ImageView
        val prevBtn = ImageView(context).apply {
            setImageResource(R.drawable.ic_back)
            ImageViewCompat.setImageTintList(this, ColorStateList.valueOf(fgMuted))
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
            setPadding(dp(12), dp(12), dp(12), dp(12))
            contentDescription = "Previous week"
            setOnClickListener {
                weekOffset++
                selectedDayInWeek = 6
                loadWeek(dateLabelView, totalView, chartView, weekRangeTv, nextBtn, bodyContainer)
            }
        }
        nextBtn = ImageView(context).apply {
            setImageResource(R.drawable.ic_chevron_right)
            ImageViewCompat.setImageTintList(this, ColorStateList.valueOf(fgMuted))
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
            setPadding(dp(12), dp(12), dp(12), dp(12))
            contentDescription = "Next week"
            setOnClickListener {
                if (weekOffset > 0) {
                    weekOffset--
                    selectedDayInWeek = if (weekOffset == 0) todayWeekdayIndex() else 0
                    loadWeek(dateLabelView, totalView, chartView, weekRangeTv, this, bodyContainer)
                }
            }
        }
        weekBar.addView(prevBtn)
        weekBar.addView(weekRangeTv)
        weekBar.addView(nextBtn)
        overlay.addView(weekBar)

        hero.addView(overlay)
        container.addView(hero)

        val bodyHost = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(hPad, dp(8), hPad, dp(32))
        }
        bodyContainer = bodyHost
        container.addView(bodyHost)

        loadAndShowArt(chosenArt, dotView)
        scheduleAutoCycleIfAutoMode()

        if (selectedDayInWeek < 0) selectedDayInWeek = todayWeekdayIndex()
        cachedHeroRefs = HeroRefs(dateLabelView, totalView, chartView, weekRangeTv, nextBtn)
        loadWeek(dateLabelView, totalView, chartView, weekRangeTv, nextBtn, bodyHost)
    }

    private fun iconAction(resId: Int, desc: String, onClick: () -> Unit) = ImageView(context).apply {
        setImageResource(resId)
        ImageViewCompat.setImageTintList(this, ColorStateList.valueOf(fg))
        layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
        setPadding(dp(12), dp(12), dp(12), dp(12))
        contentDescription = desc
        val outValue = TypedValue()
        context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, outValue, true)
        setBackgroundResource(outValue.resourceId)
        setOnClickListener { onClick() }
    }

    private fun loadAndShowArt(art: DotArt, view: DotArtView) {
        artJob?.cancel()
        artJob = scope.launch {
            val loaded = withContext(Dispatchers.IO) { view.load(art) }
            if (artView === view) view.show(loaded)
        }
    }

    private fun cycleNextArt(showToast: Boolean = false) {
        val list = DotArt.entries
        currentArt = list[(list.indexOf(currentArt) + 1) % list.size]
        artView?.let { loadAndShowArt(currentArt!!, it) }
        if (showToast) Toast.makeText(context, currentArt!!.label, Toast.LENGTH_SHORT).show()
    }

    private fun scheduleAutoCycleIfAutoMode() {
        stopAutoCycle()
        val view = artView ?: return
        if (ReducerStore.get(context).usageArtId.isNotEmpty()) return
        val r = object : Runnable {
            override fun run() {
                if (artView !== view || !view.isShown) return
                cycleNextArt(showToast = false)
                view.postDelayed(this, 22_000L)
            }
        }
        autoCycleRunnable = r
        view.postDelayed(r, 22_000L)
    }

    private fun stopAutoCycle() {
        autoCycleRunnable?.let { artView?.removeCallbacks(it) }
        autoCycleRunnable = null
    }

    private fun loadWeek(
        dateLabelView: TextView,
        totalView: TextView,
        chartView: UsageBarChartView,
        weekRangeTv: TextView,
        nextBtn: View,
        bodyHost: LinearLayout,
    ) {
        nextBtn.alpha = if (weekOffset > 0) 1f else 0.28f
        nextBtn.isEnabled = weekOffset > 0
        weekRangeTv.text = weekRangeLabel(weekOffset)

        loadJob?.cancel()
        loadJob = scope.launch {
            val days = withContext(Dispatchers.IO) { queryMonToSunWeek(weekOffset) }
            cachedWeekDays = days
            val idx = selectedDayInWeek.coerceIn(0, days.lastIndex)
            selectedDayInWeek = idx
            bindSelectedDay(days, idx, dateLabelView, totalView, bodyHost)
            chartView.setData(days.map { UsageBarChartView.Bar(it.dayLetter, it.totalMs) }, idx, animate = true)
            chartView.setOnBarSelectedListener { picked ->
                selectedDayInWeek = picked
                bindSelectedDay(days, picked, dateLabelView, totalView, bodyHost)
            }
        }
    }

    private fun bindSelectedDay(
        days: List<RichDayUsage>,
        idx: Int,
        dateLabelView: TextView,
        totalView: TextView,
        bodyHost: LinearLayout,
    ) {
        val day = days[idx]
        dateLabelView.text = if (day.dayOffset == 0) "TOTAL TODAY" else day.headerLabel.uppercase(Locale.US)
        totalView.text = UsageFormatter.formatDuration(day.totalMs)
        if (totalView.alpha < 1f) {
            totalView.animate().alpha(1f).setDuration(180L).setInterpolator(DecelerateInterpolator()).start()
        }
        bodyHost.removeAllViews()

        // Transparent framed summary strip with ultra-thin hairline border matching the calm aesthetic
        val drop = UsageFormatter.averageDrop(ReducerStore.getCravings(context))
        val metrics = listOf(
            "Blocks" to ReducerStore.getTodayBlockCount(context).toString(),
            "Reels" to ReducerStore.getTodayReelCount(context).toString(),
            "Focus" to "${ReducerStore.getFocusMinutesTotal(context)}m",
            "Drop" to (drop?.let { "−$it" } ?: "—"),
        )
        val strokeColor = ColorUtils.setAlphaComponent(fg, if (isDark) 46 else 36)
        val dividerColor = ColorUtils.setAlphaComponent(fg, if (isDark) 30 else 26)
        val summaryCard = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(Color.TRANSPARENT)
                setStroke(1, strokeColor)
            }
            setPadding(dp(8), dp(14), dp(8), dp(14))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16) }
        }
        metrics.forEachIndexed { i, (label, value) ->
            if (i > 0) {
                summaryCard.addView(View(context).apply {
                    setBackgroundColor(dividerColor)
                    layoutParams = LinearLayout.LayoutParams(1, dp(26))
                })
            }
            summaryCard.addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                addView(TextView(context).apply {
                    text = value
                    setTextColor(fg)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 17.5f)
                    typeface = Typeface.create("sans-serif", Typeface.BOLD)
                    fontFeatureSettings = "tnum"
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(-2, -2)
                })
                addView(TextView(context).apply {
                    text = label
                    setTextColor(fgMuted)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                    letterSpacing = 0.03f
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(2) }
                })
            })
        }
        bodyHost.addView(summaryCard)

        // Curbox-style app usage rows (rounded 40dp icon + name + uppercase category + right duration)
        if (day.apps.isEmpty()) {
            bodyHost.addView(TextView(context).apply {
                text = if (day.dayOffset < 0) "No data for future days." else context.getString(R.string.usage_no_data)
                setTextColor(fgMuted)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                gravity = Gravity.CENTER
                setPadding(0, dp(24), 0, dp(24))
            })
        } else {
            val anim = !context.isEinkDisplay() && !context.isSystemAnimationsDisabled()
            day.apps.forEachIndexed { i, app ->
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(64)
                    setPadding(dp(2), dp(10), dp(2), dp(10))
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { showAppActionsSheet(app) }
                    if (anim && i < 8) {
                        alpha = 0f
                        translationY = dp(8).toFloat()
                        animate().alpha(1f).translationY(0f)
                            .setStartDelay((i * 22).toLong())
                            .setDuration(220L)
                            .setInterpolator(DecelerateInterpolator(2.0f))
                            .start()
                    }
                }
                val iconView = ImageView(context).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    clipToOutline = true
                    outlineProvider = object : ViewOutlineProvider() {
                        override fun getOutline(view: View, outline: Outline) {
                            outline.setRoundRect(0, 0, view.width, view.height, dp(10).toFloat())
                        }
                    }
                    app.icon?.let(::setImageDrawable)
                }
                row.addView(iconView)

                val textCol = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                        marginStart = dp(14)
                        marginEnd = dp(12)
                    }
                }
                textCol.addView(TextView(context).apply {
                    text = app.label
                    setTextColor(fg)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                textCol.addView(TextView(context).apply {
                    text = app.category
                    setTextColor(fgMuted)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    letterSpacing = 0.05f
                    maxLines = 1
                    layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) }
                })
                row.addView(textCol)

                row.addView(TextView(context).apply {
                    text = if (app.durationMs < 60_000L) "<1m" else UsageFormatter.formatDuration(app.durationMs)
                    setTextColor(fgMuted)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    fontFeatureSettings = "tnum"
                })
                bodyHost.addView(row)
                if (i < day.apps.lastIndex) {
                    bodyHost.addView(View(context).apply {
                        setBackgroundColor(dividerColor)
                        layoutParams = LinearLayout.LayoutParams(-1, 1).apply { marginStart = dp(56) }
                    })
                }
            }
        }
    }

    // Sleek on-screen BottomSheet menu (NEVER clips off-screen, zero white corners!)
    private fun showOptionsSheet() {
        MonoUi.createSheet(context, "Usage options") { root, sheet ->
            val artLabel = DotArt.find(ReducerStore.get(context).usageArtId)?.label ?: "Auto (cycling)"
            root.addView(MonoUi.sheetRow(context, R.drawable.ic_auto_awesome_24, "ASCII art design", artLabel) {
                sheet.dismiss(); showArtPicker()
            })
            root.addView(MonoUi.sheetRow(context, R.drawable.ic_waves, "Art motion & ripples", ReducerStore.get(context).usageArtMotion.replaceFirstChar(Char::uppercase)) {
                sheet.dismiss(); showMotionPicker()
            })
            root.addView(MonoUi.sheetRow(context, R.drawable.ic_intent_aesthetic, "Next ASCII art now", currentArt?.label ?: "") {
                sheet.dismiss(); cycleNextArt(showToast = true)
            })
            root.addView(MonoUi.sheetRow(context, R.drawable.ic_grayscale_aesthetic, "Ignore apps", "${ReducerStore.get(context).usageIgnoredPackages.size} hidden from stats") {
                sheet.dismiss(); showIgnoreAppsPicker()
            })
            root.addView(MonoUi.sheetRow(context, R.drawable.ic_share_24, "Export CSV (offline)", "Save this week locally") {
                sheet.dismiss(); onExportCsv(buildCsv())
            })
            root.addView(MonoUi.sheetRow(context, R.drawable.ic_chart_aesthetic, "Refresh usage stats", "Re-scan UsageStats events") {
                sheet.dismiss(); render()
            })
            root.addView(MonoUi.sheetRow(context, R.drawable.ic_settings_reducers, "Usage access settings", "Open Android permission screen") {
                sheet.dismiss(); ReducerPermissions.openPermission(activity, ReducerKey.USAGE)
            })
        }.show()
    }

    private fun showAppActionsSheet(app: RichAppUsage) {
        MonoUi.createSheet(context, app.label) { root, sheet ->
            root.addView(MonoUi.sheetRow(context, R.drawable.ic_app_blocker_aesthetic, "Block this app", "Add to App blocker") {
                sheet.dismiss()
                onAddBlockedApps(setOf(app.packageName))
                Toast.makeText(context, "Added ${app.label} to App blocker", Toast.LENGTH_SHORT).show()
            })
            root.addView(MonoUi.sheetRow(context, R.drawable.ic_grayscale_aesthetic, "Add to Grayscale", "Remove color when open") {
                sheet.dismiss()
                ReducerStore.update(context) { it.copy(grayscale = it.grayscale.copy(packages = it.grayscale.packages + app.packageName)) }
                ReducerEngine.applyStateFromUi(context)
                Toast.makeText(context, "Added ${app.label} to Grayscale", Toast.LENGTH_SHORT).show()
            })
            root.addView(MonoUi.sheetRow(context, R.drawable.ic_intent_aesthetic, "Add to Mindful messages", "Show floating reminder") {
                sheet.dismiss()
                ReducerStore.update(context) { it.copy(mindfulMessage = it.mindfulMessage.copy(packages = it.mindfulMessage.packages + app.packageName)) }
                ReducerEngine.applyStateFromUi(context)
                Toast.makeText(context, "Added ${app.label} to Mindful messages", Toast.LENGTH_SHORT).show()
            })
            root.addView(MonoUi.sheetRow(context, R.drawable.ic_block_aesthetic, "Ignore in Usage", "Hide from screen time totals") {
                sheet.dismiss()
                ReducerStore.update(context) { it.copy(usageIgnoredPackages = it.usageIgnoredPackages + app.packageName) }
                render()
            })
            root.addView(MonoUi.sheetRow(context, R.drawable.ic_info, "Open app info", app.packageName) {
                sheet.dismiss()
                openAppInfo(context, android.os.Process.myUserHandle(), app.packageName)
            })
        }.show()
    }

    private fun showSummaryDialog() {
        val day = cachedWeekDays.getOrNull(selectedDayInWeek) ?: return
        val top3 = day.apps.take(3).joinToString("\n") { "• ${it.label}: ${UsageFormatter.formatDuration(it.durationMs)}" }
        val summary = buildString {
            append("${day.headerLabel} — ${UsageFormatter.formatDuration(day.totalMs)}\n")
            if (top3.isNotBlank()) append("\n$top3\n")
            append("\nBlocks: ${ReducerStore.getTodayBlockCount(context)} · Reels: ${ReducerStore.getTodayReelCount(context)} · Focus: ${ReducerStore.getFocusMinutesTotal(context)}m")
        }
        MonoUi.showMessageSheet(context, "Daily usage summary", summary, "Share text") {
            val share = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, summary)
            }
            runCatching { activity.startActivity(Intent.createChooser(share, "Share summary")) }
        }
    }

    private fun showIgnoreAppsPicker() {
        val selected = ReducerStore.get(context).usageIgnoredPackages
        scope.launch {
            val apps = withContext(Dispatchers.IO) {
                val pm = context.packageManager
                pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                    .mapNotNull { ri ->
                        val pkg = ri.activityInfo?.packageName ?: return@mapNotNull null
                        pkg to ri.loadLabel(pm).toString()
                    }
                    .distinctBy { it.first }
                    .sortedBy { it.second.lowercase(Locale.ROOT) }
            }
            MonoUi.showAppPickerSheet(context, "Ignore apps in Usage", apps, selected) { chosen ->
                ReducerStore.update(context) { it.copy(usageIgnoredPackages = chosen) }
                render()
            }
        }
    }

    private fun showArtPicker() {
        val currentId = ReducerStore.get(context).usageArtId
        val options = listOf("" to "Auto (change automatically)") + DotArt.entries.map { it.id to it.label }
        val checked = options.indexOfFirst { it.first == currentId }.coerceAtLeast(0)
        MonoUi.showChoiceSheet(context, "Usage ASCII art", options.map { it.second }, checked) { i ->
            val id = options[i].first
            ReducerStore.update(context) { it.copy(usageArtId = id) }
            val next = DotArt.find(id) ?: DotArt.entries.filter { it != currentArt }.random()
            currentArt = next
            artView?.let { loadAndShowArt(next, it) }
            if (id.isEmpty()) scheduleAutoCycleIfAutoMode() else stopAutoCycle()
        }
    }

    private fun showMotionPicker() {
        val cur = ReducerStore.get(context).usageArtMotion
        val items = listOf("auto" to "Auto (adaptive)", "on" to "Always animate", "off" to "Still (no motion)")
        val checked = items.indexOfFirst { it.first == cur }.coerceAtLeast(0)
        MonoUi.showChoiceSheet(context, "Art motion & touch ripples", items.map { it.second }, checked) { i ->
            val mode = items[i].first
            ReducerStore.update(context) { it.copy(usageArtMotion = mode) }
            artView?.setMotion(parseMotion(mode))
        }
    }

    private fun buildCsv(): String = buildString {
        append("Day,App,Package,Category,Minutes\n")
        cachedWeekDays.forEach { d ->
            d.apps.forEach { a ->
                append("${d.headerLabel},${a.label.replace(",", " ")},${a.packageName},${a.category},${a.durationMs / 60_000L}\n")
            }
        }
    }

    private fun parseMotion(mode: String): Boolean? = when (mode) {
        "on" -> true; "off" -> false; else -> null
    }

    private fun todayWeekdayIndex(): Int {
        val dow = Calendar.getInstance().get(Calendar.DAY_OF_WEEK)
        return if (dow == Calendar.SUNDAY) 6 else dow - 2
    }

    private fun weekStartCal(weekOffset: Int): Calendar = Calendar.getInstance().apply {
        firstDayOfWeek = Calendar.MONDAY
        add(Calendar.WEEK_OF_YEAR, -weekOffset)
        val dow = get(Calendar.DAY_OF_WEEK)
        add(Calendar.DAY_OF_YEAR, if (dow == Calendar.SUNDAY) -6 else Calendar.MONDAY - dow)
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }

    private fun weekRangeLabel(offset: Int): String {
        val fmt = SimpleDateFormat("MMM d", Locale.getDefault())
        val start = weekStartCal(offset)
        val end = (start.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, 6) }
        return "${fmt.format(start.time)} to ${fmt.format(end.time)}"
    }

    private fun queryMonToSunWeek(offset: Int): List<RichDayUsage> {
        val wrapper = EventLogWrapper(context.applicationContext)
        val pm = context.packageManager
        val ignored = ReducerStore.get(context).usageIgnoredPackages
        val letters = listOf("M", "T", "W", "T", "F", "S", "S")
        val hdrFmt = SimpleDateFormat("EEE, MMM d", Locale.getDefault())
        val todayCal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        val monday = weekStartCal(offset)
        return (0..6).map { i ->
            val dayCal = (monday.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, i) }
            val diffDays = ((todayCal.timeInMillis - dayCal.timeInMillis) / 86_400_000L).toInt()
            if (diffDays < 0) {
                RichDayUsage(diffDays, letters[i], hdrFmt.format(dayCal.time), 0L, emptyList())
            } else {
                val stats = wrapper.getForegroundStatsByRelativeDay(diffDays)
                    .filter { it.packageName !in ignored }
                val total = wrapper.getTotalForegroundTime(stats)
                val apps = wrapper.aggregateForegroundStats(stats)
                    .filter { it.timeUsed >= 10_000L && it.applicationId !in ignored }
                    .sortedByDescending { it.timeUsed }
                    .take(25)
                    .map { s ->
                        val info = runCatching { pm.getApplicationInfo(s.applicationId, 0) }.getOrNull()
                        val label = info?.let { runCatching { pm.getApplicationLabel(it).toString() }.getOrNull() }
                            ?: s.applicationId.substringAfterLast('.')
                        val icon = iconCache.getOrPut(s.applicationId) {
                            runCatching { pm.getApplicationIcon(s.applicationId) }.getOrNull()
                                ?: context.getDrawable(R.drawable.ic_settings_home)!!
                        }
                        RichAppUsage(s.applicationId, label, categoryLabel(info), s.timeUsed, icon)
                    }
                RichDayUsage(diffDays, letters[i], hdrFmt.format(dayCal.time), total, apps)
            }
        }
    }

    private fun categoryLabel(info: ApplicationInfo?): String {
        if (info == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return "OTHER"
        return when (info.category) {
            ApplicationInfo.CATEGORY_SOCIAL -> "SOCIAL NETWORKING"
            ApplicationInfo.CATEGORY_VIDEO -> "VIDEO"
            ApplicationInfo.CATEGORY_GAME -> "GAMES"
            ApplicationInfo.CATEGORY_AUDIO -> "AUDIO"
            ApplicationInfo.CATEGORY_NEWS -> "NEWS"
            ApplicationInfo.CATEGORY_MAPS -> "MAPS"
            ApplicationInfo.CATEGORY_PRODUCTIVITY -> "PRODUCTIVITY"
            ApplicationInfo.CATEGORY_IMAGE -> "PHOTO & IMAGE"
            else -> "OTHER"
        }
    }

    private fun card() = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            cornerRadius = dp(18).toFloat()
            setColor(theme.card)
            setStroke(1, theme.border)
        }
        layoutParams = LinearLayout.LayoutParams(-1, -2)
    }

    private fun pillButton(text: String, onClick: () -> Unit) = TextView(context).apply {
        this.text = text; setTextColor(inverse); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); gravity = Gravity.CENTER; minHeight = dp(48)
        background = GradientDrawable().apply { cornerRadius = dp(24).toFloat(); setColor(fg) }
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) }
        setOnClickListener { onClick() }
    }
}
