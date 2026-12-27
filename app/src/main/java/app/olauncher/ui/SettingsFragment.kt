package app.olauncher.ui

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.bundleOf
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.ImageViewCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import app.olauncher.BuildConfig
import app.olauncher.MainViewModel
import app.olauncher.R
import app.olauncher.data.Constants
import app.olauncher.data.PaletteTheme
import app.olauncher.data.Prefs
import app.olauncher.data.WadaTheme
import app.olauncher.databinding.DialogTextSizeBinding
import app.olauncher.databinding.FragmentSettingsBinding
import app.olauncher.helper.OlDialog
import app.olauncher.helper.appUsagePermissionGranted
import app.olauncher.helper.createDialog
import app.olauncher.helper.getColorFromAttr
import app.olauncher.helper.hideStatusBar
import app.olauncher.helper.isAccessServiceEnabled
import app.olauncher.helper.isEinkDisplay
import app.olauncher.helper.isOlauncherDefault
import app.olauncher.helper.isSystemAnimationsDisabled
import app.olauncher.helper.isTablet
import app.olauncher.helper.openAppInfo
import app.olauncher.helper.setPlainWallpaper
import app.olauncher.helper.showStatusBar
import app.olauncher.helper.showToast
import app.olauncher.listener.DeviceAdmin
import app.olauncher.reducers.MonoUi
import app.olauncher.reducers.ReducerEngine
import app.olauncher.reducers.ReducerStore
import app.olauncher.reducers.SettingsReducersUi
import app.olauncher.reducers.SettingsUsageUi

class SettingsFragment : BaseFragment(), View.OnClickListener, View.OnLongClickListener {

    private lateinit var prefs: Prefs
    private lateinit var viewModel: MainViewModel
    private lateinit var deviceManager: DevicePolicyManager
    private lateinit var componentName: ComponentName

    private var _binding: FragmentSettingsBinding? = null
    private val binding get() = _binding!!
    private var dialog: OlDialog? = null
    private var currentPage: View? = null
    private val pageScrolls = HashMap<View, ScrollView>(8)
    private var animateMotion = true
    private var subPageBackCallback: OnBackPressedCallback? = null
    private var reducersUi: SettingsReducersUi? = null
    private var usageUi: SettingsUsageUi? = null
    private var pendingCsvData: String = ""
    private val enterCurve = PathInterpolator(0.05f, 0.7f, 0.1f, 1f)
    private val exitCurve = PathInterpolator(0.3f, 0f, 1f, 1f)
    private val detailStack = ArrayDeque<Pair<String, (LinearLayout) -> Unit>>()

    private val exportCsvLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
            uri ?: return@registerForActivityResult
            runCatching {
                requireContext().contentResolver.openOutputStream(uri)?.use { it.write(pendingCsvData.toByteArray()) }
                requireContext().showToast("CSV exported offline")
            }.onFailure {
                requireContext().showToast("Export failed")
            }
        }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentSettingsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        prefs = Prefs(requireContext())
        animateMotion = !requireContext().isEinkDisplay() && !requireContext().isSystemAnimationsDisabled()
        viewModel = activity?.run {
            ViewModelProvider(this)[MainViewModel::class.java]
        } ?: throw Exception("Invalid Activity")
        viewModel.isOlauncherDefault()

        deviceManager = requireContext().getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        componentName = ComponentName(requireContext(), DeviceAdmin::class.java)
        checkAdminPermission()

        wrapPagesInScrollViews()
        currentPage = pageScrolls[binding.pageHub]
        applyWindowInsets()
        setupSubPageBack()
        reducersUi = SettingsReducersUi(
            context = requireContext(),
            activity = requireActivity(),
            scope = viewLifecycleOwner.lifecycleScope,
            showDialog = ::showDialog,
            reducersContainer = binding.reducersContent,
            onPushDetail = ::openDetailPage,
        )
        usageUi = SettingsUsageUi(
            context = requireContext(),
            activity = requireActivity(),
            scope = viewLifecycleOwner.lifecycleScope,
            container = binding.usageContent,
            onExportCsv = { csv ->
                pendingCsvData = csv
                exportCsvLauncher.launch("monolauncher-usage.csv")
            },
            onOpenDetail = ::openDetailPage,
            onAddBlockedApps = { pkgs ->
                ReducerStore.update(requireContext()) {
                    it.copy(appBlocker = it.appBlocker.copy(packages = it.appBlocker.packages + pkgs))
                }
                ReducerEngine.applyStateFromUi(requireContext())
            },
        )

        binding.homeAppsNum.text = prefs.homeAppsNum.toString()
        populateKeyboardText()
        populateScreenTimeOnOff()
        populateLockSettings()
        populateAppThemeText()
        populateTextSize()
        populateBoldFont()
        populateAlignment()
        populateStatusBar()
        populateDateTime()
        populateSwipeApps()
        initClickListeners()
        initObservers()
        applyWadaTheme()
    }

    override fun onResume() {
        super.onResume()
        populateLockSettings()
        populateScreenTimeOnOff()
        when (currentPage) {
            pageScrolls[binding.pageReducers] -> reducersUi?.renderHubIfNeeded()
            pageScrolls[binding.pageUsage] -> usageUi?.onShown()
            pageScrolls[binding.pageDetail] -> detailStack.lastOrNull()?.second?.invoke(binding.detailContent)
        }
    }

    override fun onClick(view: View) {
        when (view.id) {
            R.id.catUsage -> {
                usageUi?.onShown()
                showPage(binding.pageUsage)
            }
            R.id.catReducers -> {
                reducersUi?.renderHubIfNeeded()
                showPage(binding.pageReducers)
            }
            R.id.catHome -> showPage(binding.pageHome)
            R.id.catAppearance -> showPage(binding.pageAppearance)
            R.id.catGestures -> showPage(binding.pageGestures)
            R.id.catHidden -> showHiddenApps()
            R.id.catAdvanced -> showPage(binding.pageAdvanced)

            R.id.olauncherHiddenApps -> showHiddenApps()
            R.id.screenTimeOnOff -> viewModel.showDialog.postValue(Constants.Dialog.DIGITAL_WELLBEING)
            R.id.appInfo -> openAppInfo(requireContext(), Process.myUserHandle(), BuildConfig.APPLICATION_ID)
            R.id.setLauncher -> viewModel.resetLauncherLiveData.call()
            R.id.toggleLock -> toggleLockMode()
            R.id.autoShowKeyboard -> toggleKeyboardText()
            R.id.homeAppsNum -> showHomeAppsNumMenu(view)
            R.id.alignment -> showAlignmentMenu(view)
            R.id.statusBar -> toggleStatusBar()
            R.id.dateTime -> showDateTimeMenu(view)
            R.id.appThemeText -> showAppThemeMenu(view, showSystem = false)
            R.id.textSizeValue -> showTextSizeDialog()
            R.id.boldFont -> toggleBoldFont()

            R.id.swipeLeftApp -> showAppListIfEnabled(Constants.FLAG_SET_SWIPE_LEFT_APP)
            R.id.swipeRightApp -> showAppListIfEnabled(Constants.FLAG_SET_SWIPE_RIGHT_APP)

            R.id.aboutOlauncher -> showDialog(requireContext().createDialog(
                R.string.about_olauncher, R.string.okay,
                message = R.string.swipe_up_for_apps,
                eyebrow = R.string.eyebrow_about,
            ))
            R.id.privacy -> showDialog(requireContext().createDialog(
                R.string.privacy, R.string.okay,
                message = R.string.offline_privacy,
                eyebrow = R.string.eyebrow_privacy,
            ))
            R.id.wallpaper -> showThemeWallpaperDialog(prefs.appTheme)
        }
    }

    override fun onLongClick(view: View): Boolean {
        when (view.id) {
            R.id.alignment -> {
                prefs.appLabelAlignment = prefs.homeAlignment
                findNavController().navigate(R.id.action_settingsFragment_to_appListFragment)
                requireContext().showToast(getString(R.string.alignment_changed))
            }

            R.id.wallpaper -> {
                val light = requireContext().isEinkDisplay()
                setPlainWallpaper(requireContext(), if (light) android.R.color.white else android.R.color.black)
                applyTheme(if (light) AppCompatDelegate.MODE_NIGHT_NO else AppCompatDelegate.MODE_NIGHT_YES)
            }
            R.id.appThemeText -> showAppThemeMenu(view, showSystem = true)
            R.id.swipeLeftApp -> toggleSwipeLeft()
            R.id.swipeRightApp -> toggleSwipeRight()
            R.id.toggleLock -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                // Turning the service off needs no disclosure, turning it on does
                if (isAccessServiceEnabled(requireContext()))
                    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                else
                    showAccessibilityDialog()
            }
        }
        return true
    }

    // Give every category page its own ScrollView so transitions never teleport scroll or snap height.
    private fun wrapPagesInScrollViews() {
        val pages = listOf(
            binding.pageHub, binding.pageUsage, binding.pageReducers, binding.pageDetail,
            binding.pageHome, binding.pageAppearance, binding.pageGestures, binding.pageAdvanced,
        )
        pageScrolls.clear()
        val bg = WadaTheme.active(requireContext()).bg
        pages.forEach { page ->
            val wasVisible = page.visibility == View.VISIBLE
            binding.pageHost.removeView(page)
            page.visibility = View.VISIBLE
            val sv = ScrollView(requireContext()).apply {
                setBackgroundColor(bg)
                clipToPadding = false
                overScrollMode = View.OVER_SCROLL_NEVER
                isVerticalScrollBarEnabled = false
                isFillViewport = false
                visibility = if (wasVisible) View.VISIBLE else View.GONE
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                )
                addView(
                    page,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                    ),
                )
            }
            binding.pageHost.addView(sv)
            pageScrolls[page] = sv
        }
    }

    private fun applyWindowInsets() {
        val bottomExtra = (24 * resources.displayMetrics.density).toInt()
        ViewCompat.setOnApplyWindowInsetsListener(binding.mainActivityLayout) { _, insets ->
            val sys = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            pageScrolls.values.forEach { sv -> sv.setPadding(0, sys.top, 0, sys.bottom + bottomExtra) }
            insets
        }
        ViewCompat.requestApplyInsets(binding.mainActivityLayout)
    }

    private fun updateDetailHeader(title: String) {
        binding.detailHeaderTitle.text = title
        binding.detailHelpBtn.visibility =
            if (reducersUi?.hasHelpFor(title) == true) View.VISIBLE else View.GONE
    }

    private fun swapDetailContent(title: String, render: (LinearLayout) -> Unit, forward: Boolean) {
        val content = binding.detailContent
        content.animate().cancel()
        if (!animateMotion || currentPage !== pageScrolls[binding.pageDetail]) {
            updateDetailHeader(title)
            render(content)
            pageScrolls[binding.pageDetail]?.scrollTo(0, 0)
            content.alpha = 1f
            content.translationX = 0f
            return
        }
        val d = resources.displayMetrics.density
        val outShift = (if (forward) -18f else 18f) * d
        val inStart = (if (forward) 22f else -22f) * d
        content.animate()
            .alpha(0f)
            .translationX(outShift)
            .setDuration(85L)
            .setInterpolator(exitCurve)
            .withLayer()
            .withEndAction {
                if (_binding == null) return@withEndAction
                updateDetailHeader(title)
                render(content)
                pageScrolls[binding.pageDetail]?.scrollTo(0, 0)
                content.translationX = inStart
                content.animate()
                    .alpha(1f)
                    .translationX(0f)
                    .setDuration(190L)
                    .setInterpolator(enterCurve)
                    .withLayer()
                    .start()
            }
            .start()
    }

    private fun openDetailPage(title: String, render: (LinearLayout) -> Unit) {
        detailStack.addLast(title to render)
        val detailScroll = pageScrolls[binding.pageDetail]
        if (currentPage === detailScroll) {
            swapDetailContent(title, render, forward = true)
        } else {
            updateDetailHeader(title)
            render(binding.detailContent)
            detailScroll?.scrollTo(0, 0)
            showPage(binding.pageDetail, forward = true)
        }
    }

    private fun navigateUpOneLevel() {
        if (currentPage === pageScrolls[binding.pageDetail]) {
            if (detailStack.isNotEmpty()) detailStack.removeLast()
            val prev = detailStack.lastOrNull()
            if (prev != null) {
                swapDetailContent(prev.first, prev.second, forward = false)
            } else {
                reducersUi?.renderHubIfNeeded()
                showPage(binding.pageReducers, forward = false)
            }
        } else {
            usageUi?.onHidden()
            showPage(binding.pageHub, forward = false)
        }
    }

    private fun setupSubPageBack() {
        val callback = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() = navigateUpOneLevel()
        }
        subPageBackCallback = callback
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, callback)
    }

    // Opaque GPU-layered push/pop slide: zero ghost text overlap and steady 60/120fps.
    private fun showPage(targetPage: View, forward: Boolean = true) {
        val target = pageScrolls[targetPage] ?: return
        val outgoing = currentPage ?: pageScrolls[binding.pageHub] ?: return
        if (outgoing === target) return
        currentPage = target
        subPageBackCallback?.isEnabled = targetPage !== binding.pageHub

        // Hide any stale 3rd page from rapid double-taps immediately.
        pageScrolls.values.forEach { sv ->
            if (sv !== outgoing && sv !== target) {
                sv.animate().cancel()
                sv.visibility = View.GONE
                sv.alpha = 1f
                sv.translationX = 0f
                sv.isEnabled = true
            }
        }

        val targetWasHidden = target.visibility != View.VISIBLE
        outgoing.animate().cancel()
        target.animate().cancel()
        outgoing.isEnabled = false
        target.isEnabled = true

        if (!animateMotion) {
            outgoing.visibility = View.GONE
            outgoing.alpha = 1f
            outgoing.translationX = 0f
            outgoing.isEnabled = true
            target.visibility = View.VISIBLE
            target.alpha = 1f
            target.translationX = 0f
            target.bringToFront()
            return
        }

        val w = (binding.pageHost.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels).toFloat()
        val parallax = -0.24f * w

        if (forward) {
            if (targetWasHidden) target.translationX = w
            target.alpha = 1f
            target.visibility = View.VISIBLE
            target.bringToFront()

            outgoing.animate()
                .translationX(parallax)
                .alpha(0.58f)
                .setDuration(260L)
                .setInterpolator(enterCurve)
                .withLayer()
                .withEndAction {
                    if (_binding != null && currentPage !== outgoing) {
                        outgoing.visibility = View.GONE
                        outgoing.translationX = 0f
                        outgoing.alpha = 1f
                        outgoing.isEnabled = true
                    }
                }
                .start()

            target.animate()
                .translationX(0f)
                .setDuration(260L)
                .setInterpolator(enterCurve)
                .withLayer()
                .start()
        } else {
            if (targetWasHidden) {
                target.translationX = parallax
                target.alpha = 0.58f
                target.visibility = View.VISIBLE
            }
            outgoing.alpha = 1f
            outgoing.bringToFront()

            outgoing.animate()
                .translationX(w)
                .setDuration(220L)
                .setInterpolator(exitCurve)
                .withLayer()
                .withEndAction {
                    if (_binding != null && currentPage !== outgoing) {
                        outgoing.visibility = View.GONE
                        outgoing.translationX = 0f
                        outgoing.alpha = 1f
                        outgoing.isEnabled = true
                    }
                }
                .start()

            target.animate()
                .translationX(0f)
                .alpha(1f)
                .setDuration(240L)
                .setInterpolator(enterCurve)
                .withLayer()
                .start()
        }
    }

    private fun initClickListeners() {
        listOf(
            binding.catUsage, binding.catReducers, binding.catHome,
            binding.catAppearance, binding.catGestures, binding.catHidden,
            binding.catAdvanced,
        ).forEach { MonoUi.applyPressScale(requireContext(), it) }
        binding.catUsage.setOnClickListener(this)
        binding.catReducers.setOnClickListener(this)
        binding.catHome.setOnClickListener(this)
        binding.catAppearance.setOnClickListener(this)
        binding.catGestures.setOnClickListener(this)
        binding.catHidden.setOnClickListener(this)
        binding.catAdvanced.setOnClickListener(this)

        binding.olauncherHiddenApps.setOnClickListener(this)
        binding.appInfo.setOnClickListener(this)
        binding.setLauncher.setOnClickListener(this)
        binding.aboutOlauncher.setOnClickListener(this)
        binding.autoShowKeyboard.setOnClickListener(this)
        binding.toggleLock.setOnClickListener(this)
        binding.homeAppsNum.setOnClickListener(this)
        binding.screenTimeOnOff.setOnClickListener(this)
        binding.wallpaper.setOnClickListener(this)
        binding.alignment.setOnClickListener(this)
        binding.statusBar.setOnClickListener(this)
        binding.dateTime.setOnClickListener(this)
        binding.swipeLeftApp.setOnClickListener(this)
        binding.swipeRightApp.setOnClickListener(this)
        binding.appThemeText.setOnClickListener(this)
        binding.textSizeValue.setOnClickListener(this)
        binding.boldFont.setOnClickListener(this)

        binding.privacy.setOnClickListener(this)
        binding.detailHelpBtn.setOnClickListener {
            detailStack.lastOrNull()?.first?.let { reducersUi?.showHelpFor(it) }
        }

        binding.wallpaper.setOnLongClickListener(this)
        binding.alignment.setOnLongClickListener(this)
        binding.appThemeText.setOnLongClickListener(this)
        binding.swipeLeftApp.setOnLongClickListener(this)
        binding.swipeRightApp.setOnLongClickListener(this)
        binding.toggleLock.setOnLongClickListener(this)
    }

    private fun initObservers() {
        prefs.firstSettingsOpen = false
        viewModel.isOlauncherDefault.observe(viewLifecycleOwner) {
            if (it) {
                binding.setLauncherLabel.text = getString(R.string.change_default_launcher)
            }
        }
        viewModel.homeAppAlignment.observe(viewLifecycleOwner) {
            populateAlignment()
        }
        viewModel.updateSwipeApps.observe(viewLifecycleOwner) {
            populateSwipeApps()
        }
    }

    // High-contrast Wada matte-paper option sheets (replaces translucent stock PopupMenu).

    private fun showHomeAppsNumMenu(anchor: View) {
        val options = (0..8).map(Int::toString)
        MonoUi.showChoiceSheet(
            context = requireContext(),
            title = getString(R.string.apps_on_home_screen),
            options = options,
            selectedIdx = prefs.homeAppsNum.coerceIn(0, 8),
        ) { idx -> updateHomeAppsNum(idx) }
    }

    private fun showDateTimeMenu(anchor: View) {
        val options = listOf(
            getString(R.string.on),
            getString(R.string.off),
            getString(R.string.date_only),
        )
        val selected = when (prefs.dateTimeVisibility) {
            Constants.DateTime.ON -> 0
            Constants.DateTime.OFF -> 1
            else -> 2
        }
        MonoUi.showChoiceSheet(
            context = requireContext(),
            title = getString(R.string.date),
            options = options,
            selectedIdx = selected,
        ) { idx ->
            when (idx) {
                0 -> toggleDateTime(Constants.DateTime.ON)
                1 -> toggleDateTime(Constants.DateTime.OFF)
                else -> toggleDateTime(Constants.DateTime.DATE_ONLY)
            }
        }
    }

    private fun showAlignmentMenu(anchor: View) {
        val options = listOf(
            getString(R.string.left),
            getString(R.string.center),
            getString(R.string.right),
            getString(if (prefs.homeBottomAlignment) R.string.bottom_on else R.string.bottom_off),
        )
        val selected = when (prefs.homeAlignment) {
            Gravity.START -> 0
            Gravity.CENTER -> 1
            Gravity.END -> 2
            else -> -1
        }
        MonoUi.showChoiceSheet(
            context = requireContext(),
            title = getString(R.string.home_layout_alignment),
            options = options,
            selectedIdx = selected,
        ) { idx ->
            when (idx) {
                0 -> viewModel.updateHomeAlignment(Gravity.START)
                1 -> viewModel.updateHomeAlignment(Gravity.CENTER)
                2 -> viewModel.updateHomeAlignment(Gravity.END)
                3 -> updateHomeBottomAlignment()
            }
        }
    }

    // Scrollable Wada Colors theme picker with 2/3/4-part color swatch icon boxes.
    private fun showAppThemeMenu(anchor: View, showSystem: Boolean) {
        val ctx = requireContext()
        val active = WadaTheme.active(ctx)
        val themes = WadaTheme.all
        MonoUi.createSheet(ctx, "Theme (${themes.size})") { root, sheet ->
            val list = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, 0, 0, MonoUi.dp(ctx, 8))
            }
            if (showSystem) {
                list.addView(MonoUi.sheetRow(ctx, R.drawable.ic_settings_appearance, getString(R.string.system_default), "Follow Android light/dark") {
                    sheet.dismiss()
                    prefs.wadaThemeId = ""
                    updateTheme(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
                })
            }
            themes.forEach { t ->
                val selected = t.id == active.id
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = MonoUi.dp(ctx, 60)
                    setPadding(MonoUi.dp(ctx, 22), MonoUi.dp(ctx, 8), MonoUi.dp(ctx, 22), MonoUi.dp(ctx, 8))
                    val out = TypedValue()
                    ctx.theme.resolveAttribute(android.R.attr.selectableItemBackground, out, true)
                    setBackgroundResource(out.resourceId)
                    isClickable = true
                    isFocusable = true
                    setOnClickListener {
                        sheet.dismiss()
                        selectWadaTheme(t)
                    }
                }
                row.addView(PaletteSwatchView(ctx).apply {
                    colors = t.swatches.map(Color::parseColor)
                    strokeColor = active.border
                    layoutParams = LinearLayout.LayoutParams(MonoUi.dp(ctx, 36), MonoUi.dp(ctx, 36)).apply {
                        marginEnd = MonoUi.dp(ctx, 16)
                    }
                })
                row.addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                    addView(TextView(ctx).apply {
                        text = t.name
                        setTextColor(active.fg)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                        typeface = Typeface.create(
                            if (selected) "sans-serif" else "sans-serif-medium",
                            if (selected) Typeface.BOLD else Typeface.NORMAL,
                        )
                    })
                    addView(TextView(ctx).apply {
                        val modeLabel = if (t.isDark) "Dark" else "Light"
                        text = "${t.swatches.size} colors · $modeLabel"
                        setTextColor(active.fgMuted)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    })
                })
                if (selected) row.addView(ImageView(ctx).apply {
                    setImageResource(R.drawable.ic_check)
                    ImageViewCompat.setImageTintList(this, ColorStateList.valueOf(active.fg))
                    layoutParams = LinearLayout.LayoutParams(MonoUi.dp(ctx, 20), MonoUi.dp(ctx, 20))
                })
                list.addView(row)
            }
            val scroll = ScrollView(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(-1, MonoUi.dp(ctx, 440))
                addView(list)
            }
            root.addView(scroll)
        }.show()
    }

    private fun selectWadaTheme(theme: PaletteTheme) {
        val targetMode = if (theme.isDark) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO
        val modeChanged = AppCompatDelegate.getDefaultNightMode() != targetMode
        prefs.wadaThemeId = theme.id
        prefs.appTheme = targetMode
        populateAppThemeText()
        if (modeChanged) {
            AppCompatDelegate.setDefaultNightMode(targetMode)
            requireActivity().recreate()
        } else {
            applyWadaTheme()
            reducersUi?.renderHub()
            if (currentPage === pageScrolls[binding.pageUsage]) usageUi?.onShown()
        }
    }

    private fun applyWadaTheme() {
        val ctx = requireContext()
        val t = WadaTheme.active(ctx)
        val defaultMuted = ctx.getColorFromAttr(R.attr.sectionHeaderColor)
        binding.mainActivityLayout.setBackgroundColor(t.bg)
        pageScrolls.values.forEach { it.setBackgroundColor(t.bg) }
        binding.detailHeaderTitle.setTextColor(t.fg)
        binding.detailHelpGlyph.setTextColor(t.fgMuted)
        binding.detailHelpGlyph.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(androidx.core.graphics.ColorUtils.setAlphaComponent(t.fg, if (t.isDark) 18 else 12))
            setStroke(
                resources.displayMetrics.density.toInt().coerceAtLeast(1),
                androidx.core.graphics.ColorUtils.setAlphaComponent(t.fgMuted, 130),
            )
        }
        val staticPages = listOf(
            binding.pageHub, binding.pageHome, binding.pageAppearance,
            binding.pageGestures, binding.pageAdvanced,
        )
        staticPages.forEach { tintStaticTree(it, t, defaultMuted) }
        // Keep Reducers and Usage header titles matched to the active Wada palette.
        (binding.pageReducers.getChildAt(0) as? TextView)?.setTextColor(t.fg)
        populateAppThemeText()
    }

    private fun tintStaticTree(view: View, t: PaletteTheme, defaultMuted: Int) {
        val d = resources.displayMetrics.density
        when (view) {
            is FrameLayout -> {
                if ((view.background != null && view.layoutParams.width in 1..(60 * d).toInt())
                    || view.tag == "badge_strong" || view.tag == "badge_subtle"
                ) {
                    val strong = view.tag == "badge_strong" ||
                        (view.tag == null && (view.parent as? View)?.let { it.id == R.id.catUsage || it.id == R.id.catReducers } == true)
                    view.tag = if (strong) "badge_strong" else "badge_subtle"
                    view.background = GradientDrawable().apply {
                        cornerRadius = 13f * d
                        setColor(if (strong) t.badgeStrong else t.badgeSubtle)
                    }
                    val iconTint = if (strong) t.badgeStrongIcon else t.badgeSubtleIcon
                    for (i in 0 until view.childCount) {
                        (view.getChildAt(i) as? ImageView)?.let {
                            ImageViewCompat.setImageTintList(it, ColorStateList.valueOf(iconTint))
                        }
                    }
                    return
                }
            }
            is LinearLayout -> {
                if (view.background != null && (view.tag == "card" || view.tag == null)) {
                    view.tag = "card"
                    view.background = GradientDrawable().apply {
                        cornerRadius = 18f * d
                        setColor(t.card)
                        setStroke(1, t.border)
                    }
                }
            }
            is TextView -> {
                if (view.tag == "card" || (view.background != null && view.tag == null && (view.id == R.id.wallpaper || view.id == R.id.aboutOlauncher || view.id == R.id.privacy))) {
                    view.tag = "card"
                    view.background = GradientDrawable().apply {
                        cornerRadius = 18f * d
                        setColor(t.card)
                        setStroke(1, t.border)
                    }
                }
                val isMuted = when (view.getTag(R.id.tag_text_role)) {
                    "muted" -> true
                    "fg" -> false
                    else -> {
                        val guessed = view.currentTextColor == defaultMuted
                        view.setTag(R.id.tag_text_role, if (guessed) "muted" else "fg")
                        guessed
                    }
                }
                view.setTextColor(if (isMuted) t.fgMuted else t.fg)
            }
            is ImageView -> {
                val isHeroLogo = view.layoutParams.width >= (48 * d).toInt()
                ImageViewCompat.setImageTintList(view, ColorStateList.valueOf(if (isHeroLogo) t.fg else t.fgMuted))
            }
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                tintStaticTree(view.getChildAt(i), t, defaultMuted)
            }
        }
    }

    // Dialogs

    private fun showDialog(newDialog: OlDialog) {
        dialog?.dismiss()
        dialog = newDialog
        newDialog.showRespectingStatusBar()
    }

    private fun showTextSizeDialog() {
        var stepper: DialogTextSizeBinding? = null
        val fg = WadaTheme.active(requireContext()).fg
        val dialog = requireContext().createDialog(
            title = R.string.text_size,
            action = R.string.okay,
            eyebrow = R.string.eyebrow_appearance,
        ) { container ->
            DialogTextSizeBinding.inflate(layoutInflater, container, false).also { stepper = it }.root
        }
        stepper?.apply {
            textSizeMinus.setTextColor(fg)
            textSizeCurrent.setTextColor(fg)
            textSizePlus.setTextColor(fg)
            textSizeCurrent.text = formatScale(pendingOrCurrentTextSizeScale())
            textSizeMinus.setOnClickListener { adjustTextSizePreview(-0.1f, this) }
            textSizePlus.setOnClickListener { adjustTextSizePreview(0.1f, this) }
        }
        dialog.setOnDismissListener { applyTextSizeScale() }
        showDialog(dialog)
    }

    // Play policy: prominent disclosure and an explicit Accept before sending the user to
    // accessibility settings. Not now, the close icon, back or tapping outside never count as consent.
    private fun showAccessibilityDialog() {
        showDialog(
            requireContext().createDialog(
                title = R.string.accessibility_permission,
                action = R.string.accept,
                message = R.string.accessibility_disclosure,
                neutral = R.string.not_now,
                eyebrow = R.string.eyebrow_permission,
                onAction = { openAccessibilityService() },
            )
        )
    }

    private fun toggleSwipeLeft() {
        prefs.swipeLeftEnabled = !prefs.swipeLeftEnabled
        if (prefs.swipeLeftEnabled) {
            binding.swipeLeftApp.setTextColor(requireContext().getColorFromAttr(R.attr.primaryColor))
            requireContext().showToast(getString(R.string.swipe_left_app_enabled))
        } else {
            binding.swipeLeftApp.setTextColor(requireContext().getColorFromAttr(R.attr.primaryColorTrans50))
            requireContext().showToast(getString(R.string.swipe_left_app_disabled))
        }
    }

    private fun toggleSwipeRight() {
        prefs.swipeRightEnabled = !prefs.swipeRightEnabled
        if (prefs.swipeRightEnabled) {
            binding.swipeRightApp.setTextColor(requireContext().getColorFromAttr(R.attr.primaryColor))
            requireContext().showToast(getString(R.string.swipe_right_app_enabled))
        } else {
            binding.swipeRightApp.setTextColor(requireContext().getColorFromAttr(R.attr.primaryColorTrans50))
            requireContext().showToast(getString(R.string.swipe_right_app_disabled))
        }
    }

    private fun toggleStatusBar() {
        prefs.showStatusBar = !prefs.showStatusBar
        populateStatusBar()
    }

    private fun populateStatusBar() {
        if (prefs.showStatusBar) {
            requireActivity().window.showStatusBar()
            binding.statusBar.text = getString(R.string.on)
        } else {
            requireActivity().window.hideStatusBar()
            binding.statusBar.text = getString(R.string.off)
        }
    }

    private fun toggleDateTime(selected: Int) {
        prefs.dateTimeVisibility = selected
        populateDateTime()
        viewModel.toggleDateTime()
    }

    private fun populateDateTime() {
        binding.dateTime.text = getString(
            when (prefs.dateTimeVisibility) {
                Constants.DateTime.DATE_ONLY -> R.string.date
                Constants.DateTime.ON -> R.string.on
                else -> R.string.off
            }
        )
    }

    private fun showHiddenApps() {
        if (prefs.hiddenApps.isEmpty()) {
            requireContext().showToast(getString(R.string.no_hidden_apps))
            return
        }
        findNavController().navigate(
            R.id.action_settingsFragment_to_appListFragment,
            bundleOf(Constants.Key.FLAG to Constants.FLAG_HIDDEN_APPS)
        )
    }

    private fun checkAdminPermission() {
        val isAdmin: Boolean = deviceManager.isAdminActive(componentName)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P)
            prefs.lockModeOn = isAdmin
    }

    private fun openAccessibilityService() {
        populateLockSettings()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    private fun toggleLockMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            if (!prefs.lockModeOn && !isAccessServiceEnabled(requireContext())) {
                showAccessibilityDialog()
                return
            }
            prefs.lockModeOn = !prefs.lockModeOn
        } else {
            val isAdmin: Boolean = deviceManager.isAdminActive(componentName)
            if (isAdmin) {
                removeActiveAdmin("Admin permission removed.")
                prefs.lockModeOn = false
            } else {
                val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                intent.putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, componentName)
                intent.putExtra(
                    DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                    getString(R.string.admin_permission_message)
                )
                requireActivity().startActivityForResult(intent, Constants.REQUEST_CODE_ENABLE_ADMIN)
            }
        }
        populateLockSettings()
    }

    private fun removeActiveAdmin(toastMessage: String? = null) {
        try {
            deviceManager.removeActiveAdmin(componentName) // for backward compatibility
            requireContext().showToast(toastMessage)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun updateHomeAppsNum(num: Int) {
        binding.homeAppsNum.text = num.toString()
        prefs.homeAppsNum = num
        viewModel.refreshHome()
    }

    private var pendingTextSizeScale: Float = -1f

    private fun pendingOrCurrentTextSizeScale(): Float =
        if (pendingTextSizeScale > 0) pendingTextSizeScale else prefs.textSizeScale

    private fun formatScale(scale: Float): String = String.format("%.1f", scale)

    private fun adjustTextSizePreview(delta: Float, dialogBinding: DialogTextSizeBinding) {
        val maxScale = if (isTablet(requireContext())) 2.0f else 1.5f
        val current = pendingOrCurrentTextSizeScale()
        val newScale = Math.round((current + delta) * 10f) / 10f
        val clamped = newScale.coerceIn(0.5f, maxScale)
        if (clamped == current) return
        pendingTextSizeScale = clamped
        val formatted = formatScale(clamped)
        binding.textSizeValue.text = formatted
        dialogBinding.textSizeCurrent.text = formatted
    }

    private fun applyTextSizeScale() {
        if (pendingTextSizeScale < 0 || prefs.textSizeScale == pendingTextSizeScale) {
            pendingTextSizeScale = -1f
            return
        }
        prefs.textSizeScale = pendingTextSizeScale
        pendingTextSizeScale = -1f
        val activity = activity ?: return
        if (activity.isChangingConfigurations.not())
            activity.recreate()
    }

    private fun toggleKeyboardText() {
        prefs.autoShowKeyboard = !prefs.autoShowKeyboard
        populateKeyboardText()
    }

    private fun updateTheme(appTheme: Int) {
        if (AppCompatDelegate.getDefaultNightMode() == appTheme) return
        showThemeWallpaperDialog(appTheme)
    }

    private fun applyTheme(appTheme: Int) {
        prefs.appTheme = appTheme
        populateAppThemeText(appTheme)
        if (AppCompatDelegate.getDefaultNightMode() != appTheme) requireActivity().recreate()
    }

    // Keep the user's own wallpaper, or switch to a plain one matching the theme.
    // Closing the dialog (X or back) cancels the theme change.
    private fun showThemeWallpaperDialog(appTheme: Int) {
        val dark = when (appTheme) {
            AppCompatDelegate.MODE_NIGHT_YES -> true
            AppCompatDelegate.MODE_NIGHT_NO -> false
            else -> Resources.getSystem().configuration.uiMode and
                    Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        }
        val color = if (dark) android.R.color.black else android.R.color.white
        showDialog(
            requireContext().createDialog(
                title = R.string.wallpaper,
                action = if (dark) R.string.black else R.string.white,
                message = R.string.theme_wallpaper_message,
                neutral = R.string.keep_current,
                eyebrow = R.string.eyebrow_appearance,
                onNeutral = { applyTheme(appTheme) },
                onAction = {
                    setPlainWallpaper(requireContext(), color)
                    applyTheme(appTheme)
                },
            )
        )
    }

    private fun populateAppThemeText(appTheme: Int = prefs.appTheme) {
        val active = WadaTheme.find(prefs.wadaThemeId)
        binding.appThemeText.text = active?.name ?: when (appTheme) {
            AppCompatDelegate.MODE_NIGHT_YES -> getString(R.string.dark)
            AppCompatDelegate.MODE_NIGHT_NO -> getString(R.string.light)
            else -> getString(R.string.system_default)
        }
    }

    private fun populateTextSize() {
        binding.textSizeValue.text = formatScale(prefs.textSizeScale)
    }

    private fun toggleBoldFont() {
        prefs.boldFont = !prefs.boldFont
        populateBoldFont()
        requireActivity().recreate()
    }

    private fun populateBoldFont() {
        binding.boldFont.text = getString(if (prefs.boldFont) R.string.on else R.string.off)
    }

    private fun populateScreenTimeOnOff() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (requireContext().appUsagePermissionGranted()) binding.screenTimeOnOff.text = getString(R.string.on)
            else binding.screenTimeOnOff.text = getString(R.string.off)
        } else binding.screenTimeLayout.visibility = View.GONE
    }

    private fun populateKeyboardText() {
        if (prefs.autoShowKeyboard) binding.autoShowKeyboard.text = getString(R.string.on)
        else binding.autoShowKeyboard.text = getString(R.string.off)
    }

    private fun updateHomeBottomAlignment() {
        if (viewModel.isOlauncherDefault.value != true) {
            requireContext().showToast(getString(R.string.please_set_olauncher_as_default_first), Toast.LENGTH_LONG)
            return
        }
        prefs.homeBottomAlignment = !prefs.homeBottomAlignment
        populateAlignment()
        viewModel.updateHomeAlignment(prefs.homeAlignment)
    }

    private fun populateAlignment() {
        when (prefs.homeAlignment) {
            Gravity.START -> binding.alignment.text = getString(R.string.left)
            Gravity.CENTER -> binding.alignment.text = getString(R.string.center)
            Gravity.END -> binding.alignment.text = getString(R.string.right)
        }
    }

    private fun populateLockSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            binding.toggleLock.text = getString(
                if (prefs.lockModeOn && isAccessServiceEnabled(requireContext())) R.string.on
                else R.string.off
            )
        } else {
            binding.toggleLock.text = getString(
                if (prefs.lockModeOn) R.string.on
                else R.string.off
            )
        }
    }

    private fun populateSwipeApps() {
        binding.swipeLeftApp.text = prefs.appNameSwipeLeft
        binding.swipeRightApp.text = prefs.appNameSwipeRight
        if (!prefs.swipeLeftEnabled)
            binding.swipeLeftApp.setTextColor(requireContext().getColorFromAttr(R.attr.primaryColorTrans50))
        if (!prefs.swipeRightEnabled)
            binding.swipeRightApp.setTextColor(requireContext().getColorFromAttr(R.attr.primaryColorTrans50))
    }

    private fun showAppListIfEnabled(flag: Int) {
        if ((flag == Constants.FLAG_SET_SWIPE_LEFT_APP) and !prefs.swipeLeftEnabled) {
            requireContext().showToast(getString(R.string.long_press_to_enable))
            return
        }
        if ((flag == Constants.FLAG_SET_SWIPE_RIGHT_APP) and !prefs.swipeRightEnabled) {
            requireContext().showToast(getString(R.string.long_press_to_enable))
            return
        }
        findNavController().navigate(
            R.id.action_settingsFragment_to_appListFragment,
            bundleOf(Constants.Key.FLAG to flag)
        )
    }

    override fun onDestroyView() {
        // Dismissing the text size dialog applies any pending scale via its dismiss listener
        dialog?.dismiss()
        dialog = null
        applyTextSizeScale()
        pageScrolls.values.forEach { it.animate().cancel() }
        pageScrolls.clear()
        binding.detailContent.animate().cancel()
        usageUi?.onHidden()
        usageUi = null
        detailStack.clear()
        subPageBackCallback?.remove()
        subPageBackCallback = null
        reducersUi?.dismissOverlay()
        reducersUi = null
        currentPage = null
        super.onDestroyView()
        _binding = null
    }

}
