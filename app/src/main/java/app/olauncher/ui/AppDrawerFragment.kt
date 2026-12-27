package app.olauncher.ui

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import androidx.core.graphics.ColorUtils
import androidx.core.widget.ImageViewCompat
import app.olauncher.data.WadaTheme
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.text.TextUtils
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.activityViewModels
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.olauncher.MainViewModel
import app.olauncher.R
import app.olauncher.data.AppModel
import app.olauncher.data.Constants
import app.olauncher.data.Prefs
import app.olauncher.databinding.FragmentAppDrawerBinding
import app.olauncher.helper.deletePinnedShortcut
import app.olauncher.helper.getColorFromAttr
import app.olauncher.helper.hideKeyboard
import app.olauncher.helper.isEinkDisplay
import app.olauncher.helper.isSystemAnimationsDisabled
import app.olauncher.helper.isSystemApp
import app.olauncher.helper.launchBounds
import app.olauncher.helper.launchOptions
import app.olauncher.helper.openAppInfo
import app.olauncher.helper.showKeyboard
import app.olauncher.helper.showToast
import app.olauncher.helper.uninstall

class AppDrawerFragment : BaseFragment() {

    private lateinit var prefs: Prefs
    private lateinit var adapter: AppDrawerAdapter
    private lateinit var linearLayoutManager: LinearLayoutManager
    private var wavePreviewHeader: TextView? = null
    private var wavePreviewTick: View? = null
    private val wavePreviewRows = ArrayList<TextView>()
    private var animateMotion = true

    private var flag = Constants.FLAG_LAUNCH_APP
    private var canRename = false
    private var currentAppList: List<AppModel>? = null
    private var privateSpaceRows: List<AppModel> = emptyList()
    private var drawerClosing = false
    private var lastAppliedThemeId: String? = null

    private val viewModel: MainViewModel by activityViewModels()
    private var _binding: FragmentAppDrawerBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentAppDrawerBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        lastAppliedThemeId = null
        prefs = Prefs(requireContext())
        animateMotion = !requireContext().isEinkDisplay() && !requireContext().isSystemAnimationsDisabled()
        arguments?.let {
            flag = it.getInt(Constants.Key.FLAG, Constants.FLAG_LAUNCH_APP)
            canRename = it.getBoolean(Constants.Key.RENAME, false)
        }

        applyWindowInsets()
        initViews()
        initSearch()
        initAdapter()
        applyWadaTheme()
        initAlphabetWave()
        if (flag == Constants.FLAG_HIDDEN_APPS) {
            viewModel.getHiddenApps()
        } else {
            val includeHidden = flag in Constants.FLAG_SET_HOME_APP_1..Constants.FLAG_SET_HOME_APP_8 ||
                flag == Constants.FLAG_SET_SWIPE_LEFT_APP || flag == Constants.FLAG_SET_SWIPE_RIGHT_APP
            viewModel.getAppList(includeHidden)
            if (flag == Constants.FLAG_LAUNCH_APP) viewModel.getPrivateSpaceAppList()
        }
        initObservers()
        initClickListeners()
    }

    // Keeps edge-to-edge scrolling with zero top clip seam by padding RecyclerView (not drawerRoot),
    // anchoring topScrim from y=0 across the status bar, and floating the glass pill above nav bar/IME.
    private fun applyWindowInsets() {
        val density = resources.displayMetrics.density
        val topListExtra = (16 * density).toInt()
        val topScrimExtra = (44 * density).toInt()
        val topPreviewExtra = (28 * density).toInt()
        val bottomExtra = (12 * density).toInt()
        val pillClearance = (88 * density).toInt()
        val scrimBaseHeight = (136 * density).toInt()
        ViewCompat.setOnApplyWindowInsetsListener(binding.drawerRoot) { root, insets ->
            val sys = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            val bottomInset = maxOf(sys.bottom, ime.bottom)
            root.setPadding(0, 0, 0, 0)
            binding.topScrim.layoutParams = binding.topScrim.layoutParams.apply {
                height = sys.top + topScrimExtra
            }
            binding.recyclerView.setPadding(
                binding.recyclerView.paddingLeft,
                sys.top + topListExtra,
                binding.recyclerView.paddingRight,
                bottomInset + pillClearance,
            )
            binding.wavePreview.setPadding(
                binding.wavePreview.paddingLeft,
                sys.top + topPreviewExtra,
                binding.wavePreview.paddingRight,
                bottomInset + pillClearance,
            )
            binding.searchContainer.setPadding(
                binding.searchContainer.paddingLeft,
                binding.searchContainer.paddingTop,
                binding.searchContainer.paddingRight,
                bottomInset + bottomExtra,
            )
            binding.bottomScrim.layoutParams = binding.bottomScrim.layoutParams.apply {
                height = bottomInset + scrimBaseHeight
            }
            binding.alphabetWave.setPadding(0, sys.top + (8 * density).toInt(), 0, bottomInset + pillClearance)
            insets
        }
        ViewCompat.requestApplyInsets(binding.drawerRoot)
    }

    override fun onResume() {
        super.onResume()
        applyWadaTheme()
    }

    private fun applyWadaTheme() {
        val b = _binding ?: return
        val ctx = requireContext()
        val t = WadaTheme.active(ctx)
        if (lastAppliedThemeId == t.id) return
        lastAppliedThemeId = t.id
        adapter.updateTheme(t)
        val d = resources.displayMetrics.density
        b.drawerRoot.setBackgroundColor(t.bg)
        b.topScrim.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(t.bg, ColorUtils.setAlphaComponent(t.bg, 0)),
        )
        b.bottomScrim.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(
                ColorUtils.setAlphaComponent(t.bg, 0),
                ColorUtils.setAlphaComponent(t.bg, 220),
                t.bg,
            ),
        )
        b.searchPill.background = GradientDrawable().apply {
            cornerRadius = 26f * d
            setColor(t.card)
            setStroke((1f * d).toInt().coerceAtLeast(1), t.border)
        }
        (b.searchPill.getChildAt(0) as? android.widget.ImageView)?.let {
            ImageViewCompat.setImageTintList(it, ColorStateList.valueOf(t.fgMuted))
        }
        b.search.setTextColor(t.fg)
        b.search.setHintTextColor(t.fgMuted)
        b.appRename.setTextColor(t.fgMuted)
        ImageViewCompat.setImageTintList(b.clearSearch, ColorStateList.valueOf(t.fgMuted))
        b.emptyState.setTextColor(t.fgMuted)
        b.alphabetWave.refreshTheme()
        wavePreviewHeader?.setTextColor(t.fg)
        wavePreviewTick?.setBackgroundColor(t.accent)
        wavePreviewRows.forEach { it.setTextColor(t.fg) }
    }

    private fun initViews() {
        if (flag == Constants.FLAG_HIDDEN_APPS)
            binding.search.hint = getString(R.string.hidden_apps)
        else if (flag in Constants.FLAG_SET_HOME_APP_1..Constants.FLAG_SET_CALENDAR_APP)
            binding.search.hint = getString(R.string.search_apps)
    }

    private fun initSearch() {
        binding.search.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                if (!adapter.launchFirstInList(binding.search.text?.toString().orEmpty())) {
                    requireContext().showToast(R.string.app_not_found)
                }
                true
            } else {
                false
            }
        }
        binding.search.doAfterTextChanged { editable ->
            val query = editable?.toString().orEmpty()
            adapter.filter.filter(query)
            binding.clearSearch.isVisible = query.isNotEmpty()
            binding.appRename.isVisible = canRename && query.isNotBlank()
            if (query.isEmpty()) binding.emptyState.isVisible = false
            updateAlphabetWaveVisibility(query)
        }
        binding.clearSearch.setOnClickListener {
            binding.search.setText("")
        }
    }

    private fun initAdapter() {
        adapter = AppDrawerAdapter(
            flag,
            prefs.appLabelAlignment,
            appClickListener = { appModel, source ->
                viewModel.selectedApp(appModel, flag, source?.launchBounds(), source?.launchOptions())
                if (flag == Constants.FLAG_LAUNCH_APP || flag == Constants.FLAG_HIDDEN_APPS)
                    findNavController().popBackStack(R.id.mainFragment, false)
                else
                    closeDrawer()
            },
            appInfoListener = {
                openAppInfo(requireContext(), it.user, it.appPackage)
                findNavController().popBackStack(R.id.mainFragment, false)
            },
            appDeleteListener = { appModel ->
                when (appModel) {
                    is AppModel.PrivateSpaceHeader, is AppModel.SectionHeader -> {}
                    is AppModel.PinnedShortcut ->
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N_MR1) {
                            requireContext().deletePinnedShortcut(
                                packageName = appModel.appPackage,
                                shortcutIdToDelete = appModel.shortcutId,
                                user = appModel.user,
                            )
                        }

                    is AppModel.App -> {
                        if (appModel.user != Process.myUserHandle()) {
                            openAppInfo(requireContext(), appModel.user, appModel.appPackage)
                        } else if (requireContext().isSystemApp(appModel.appPackage, appModel.user)) {
                            requireContext().showToast(getString(R.string.system_app_cannot_delete))
                            openAppInfo(requireContext(), appModel.user, appModel.appPackage)
                        } else {
                            requireContext().uninstall(appModel.appPackage)
                        }
                    }
                }
                viewModel.reloadAppList()
            },
            appHideListener = { appModel, position ->
                if (appModel is AppModel.PinnedShortcut) {
                    requireContext().showToast("Hiding pinned shortcuts is not supported")
                    return@AppDrawerAdapter
                }
                adapter.appFilteredList.removeAt(position)
                adapter.submitList(adapter.appFilteredList.toList())
                adapter.appsList.remove(appModel)

                val newSet = mutableSetOf<String>()
                newSet.addAll(prefs.hiddenApps)
                if (flag == Constants.FLAG_HIDDEN_APPS)
                    newSet.remove(appModel.appPackage + "|" + appModel.user.toString())
                else
                    newSet.add(appModel.appPackage + "|" + appModel.user.toString())

                prefs.hiddenApps = newSet
                if (newSet.isEmpty())
                    closeDrawer()
                if (prefs.firstHide) {
                    binding.search.hideKeyboard()
                    prefs.firstHide = false
                    viewModel.showDialog.postValue(Constants.Dialog.HIDDEN)
                    findNavController().navigate(R.id.action_appListFragment_to_settingsFragment2)
                }
                viewModel.reloadAppList()
                viewModel.getHiddenApps()
            },
            appRenameListener = { appModel, renameLabel ->
                val identifier = when (appModel) {
                    is AppModel.PinnedShortcut -> appModel.identity
                    is AppModel.App -> appModel.appPackage
                    else -> return@AppDrawerAdapter
                }
                prefs.setAppRenameLabel(identifier, renameLabel)
                viewModel.reloadAppList()
            },
            privateSpaceToggleListener = {
                viewModel.togglePrivateSpaceLock()
            },
            privateSpaceSettingsListener = {
                viewModel.openPrivateSpaceSettings()
                findNavController().popBackStack(R.id.mainFragment, false)
            },
            onFilterResult = { count ->
                if (_binding != null) {
                    binding.emptyState.isVisible = count == 0 && !binding.search.text.isNullOrBlank()
                }
            },
        )

        linearLayoutManager = LinearLayoutManager(requireContext())
        binding.recyclerView.layoutManager = linearLayoutManager
        binding.recyclerView.adapter = adapter
        binding.recyclerView.setHasFixedSize(true)
        binding.recyclerView.setItemViewCacheSize(24)
        binding.recyclerView.recycledViewPool.setMaxRecycledViews(AppDrawerAdapter.VIEW_TYPE_APP, 30)
        binding.recyclerView.addOnItemTouchListener(createPullDownToCloseListener())
        binding.recyclerView.addOnScrollListener(getRecyclerViewOnScrollListener())
        binding.recyclerView.itemAnimator = null
        if (requireContext().isEinkDisplay())
            binding.recyclerView.overScrollMode = View.OVER_SCROLL_NEVER
    }

    private fun createPullDownToCloseListener(): RecyclerView.OnItemTouchListener {
        val density = resources.displayMetrics.density
        val touchSlop = ViewConfiguration.get(requireContext()).scaledTouchSlop
        val closePullThreshold = 64f * density
        val maxFadeDistance = 200f * density
        val dismissOffset = 140f * density
        return object : RecyclerView.SimpleOnItemTouchListener() {
            private var startX = 0f
            private var startY = 0f
            private var startedAtTop = false
            private var draggingDrawer = false

            // Track downward drags at top directly on the root view before Android 12+ stretch overscroll eats them.
            override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = e.x
                        startY = e.y
                        startedAtTop = !rv.canScrollVertically(-1)
                        draggingDrawer = false
                    }

                    MotionEvent.ACTION_POINTER_DOWN -> resetDrag(animateBack = draggingDrawer)

                    MotionEvent.ACTION_UP,
                    MotionEvent.ACTION_CANCEL -> {
                        if (draggingDrawer) finishDrag(e.y - startY)
                        startedAtTop = false
                        draggingDrawer = false
                    }

                    MotionEvent.ACTION_MOVE -> {
                        if (!startedAtTop || drawerClosing) return false
                        if (rv.canScrollVertically(-1)) {
                            resetDrag(animateBack = draggingDrawer)
                            return false
                        }
                        val dy = e.y - startY
                        val dx = e.x - startX
                        if (dy < -touchSlop && !draggingDrawer) {
                            startedAtTop = false
                            return false
                        }
                        if (!draggingDrawer && dy > touchSlop && dy > kotlin.math.abs(dx)) {
                            draggingDrawer = true
                            binding.search.hideKeyboard()
                            binding.root.animate().cancel()
                        }
                        if (draggingDrawer) {
                            val clamped = dy.coerceAtLeast(0f)
                            binding.root.translationY = clamped * 0.85f
                            binding.root.alpha = (1f - (clamped / maxFadeDistance).coerceIn(0f, 0.45f))
                            return true
                        }
                    }
                }
                return false
            }

            override fun onTouchEvent(rv: RecyclerView, e: MotionEvent) {
                if (!draggingDrawer || drawerClosing) return
                when (e.actionMasked) {
                    MotionEvent.ACTION_MOVE -> {
                        val clamped = (e.y - startY).coerceAtLeast(0f)
                        binding.root.translationY = clamped * 0.85f
                        binding.root.alpha = (1f - (clamped / maxFadeDistance).coerceIn(0f, 0.45f))
                    }

                    MotionEvent.ACTION_UP -> {
                        finishDrag(e.y - startY)
                        startedAtTop = false
                        draggingDrawer = false
                    }

                    MotionEvent.ACTION_CANCEL,
                    MotionEvent.ACTION_POINTER_DOWN -> resetDrag(animateBack = true)
                }
            }

            private fun resetDrag(animateBack: Boolean) {
                startedAtTop = false
                draggingDrawer = false
                if (!animateBack || _binding == null) return
                if (!animateMotion) {
                    binding.root.translationY = 0f
                    binding.root.alpha = 1f
                    return
                }
                binding.root.animate()
                    .translationY(0f)
                    .alpha(1f)
                    .setDuration(190)
                    .setInterpolator(DecelerateInterpolator(2.0f))
                    .start()
            }

            private fun finishDrag(dy: Float) {
                if (_binding == null) return
                if (dy >= closePullThreshold) {
                    drawerClosing = true
                    if (!animateMotion) {
                        if (!closeDrawer()) {
                            drawerClosing = false
                            binding.root.translationY = 0f
                            binding.root.alpha = 1f
                        }
                        return
                    }
                    binding.root.animate()
                        .translationY(dismissOffset)
                        .alpha(0f)
                        .setDuration(140)
                        .setInterpolator(DecelerateInterpolator(1.6f))
                        .withEndAction {
                            if (_binding != null && !closeDrawer()) {
                                drawerClosing = false
                                binding.root.translationY = 0f
                                binding.root.alpha = 1f
                            }
                        }
                        .start()
                } else {
                    resetDrag(animateBack = true)
                }
            }
        }
    }

    private fun initObservers() {
        if (flag == Constants.FLAG_HIDDEN_APPS) {
            viewModel.hiddenApps.observe(viewLifecycleOwner) {
                it?.let {
                    adapter.setAppList(it.toMutableList())
                }
            }
        } else {
            viewModel.appList.observe(viewLifecycleOwner) {
                currentAppList = it
                updateCombinedAppList()
            }
            if (flag == Constants.FLAG_LAUNCH_APP) {
                viewModel.privateSpaceRows.observe(viewLifecycleOwner) {
                    privateSpaceRows = it
                    updateCombinedAppList()
                }
            }
        }
    }

    private fun initAlphabetWave() {
        binding.alphabetWave.onScrubStart = {
            binding.search.hideKeyboard()
            ensureWavePreviewViews()
            binding.wavePreview.animate().cancel()
            binding.recyclerView.animate().cancel()
            binding.searchContainer.animate().cancel()
            binding.topScrim.animate().cancel()
            binding.bottomScrim.animate().cancel()
            binding.wavePreview.visibility = View.VISIBLE
            if (!animateMotion) {
                binding.wavePreview.alpha = 1f
                binding.wavePreview.translationY = 0f
                binding.recyclerView.alpha = 0f
                binding.searchContainer.alpha = 0f
                binding.topScrim.alpha = 0f
                binding.bottomScrim.alpha = 0f
            } else {
                binding.wavePreview.animate().alpha(1f).setDuration(140).start()
                binding.recyclerView.animate().alpha(0f).setDuration(110).start()
                binding.topScrim.animate().alpha(0f).setDuration(110).start()
                binding.bottomScrim.animate().alpha(0f).setDuration(110).start()
                binding.searchContainer.animate().alpha(0f).translationY(12f * resources.displayMetrics.density).setDuration(120).start()
            }
        }
        binding.alphabetWave.onSectionSelected = { section ->
            // Defer RecyclerView scroll until release so scrubbing never triggers mid-drag ViewHolder churn.
            showWaveSection(section)
        }
        binding.alphabetWave.onScrubEnd = { section ->
            section?.let { linearLayoutManager.scrollToPositionWithOffset(it.headerPosition, 0) }
            binding.wavePreview.animate().cancel()
            binding.recyclerView.animate().cancel()
            binding.searchContainer.animate().cancel()
            binding.topScrim.animate().cancel()
            binding.bottomScrim.animate().cancel()
            if (!animateMotion) {
                binding.recyclerView.alpha = 1f
                binding.searchContainer.alpha = 1f
                binding.searchContainer.translationY = 0f
                binding.topScrim.alpha = 1f
                binding.bottomScrim.alpha = 1f
                binding.wavePreview.alpha = 0f
                binding.wavePreview.visibility = View.GONE
            } else {
                binding.recyclerView.animate().alpha(1f).setDuration(180).setInterpolator(DecelerateInterpolator(2.0f)).start()
                binding.topScrim.animate().alpha(1f).setDuration(180).setInterpolator(DecelerateInterpolator(2.0f)).start()
                binding.bottomScrim.animate().alpha(1f).setDuration(180).setInterpolator(DecelerateInterpolator(2.0f)).start()
                binding.searchContainer.animate().alpha(1f).translationY(0f).setDuration(200).setInterpolator(DecelerateInterpolator(2.0f)).start()
                binding.wavePreview.animate().alpha(0f).setDuration(130).withEndAction {
                    if (_binding != null) binding.wavePreview.visibility = View.GONE
                }.start()
            }
        }
    }

    private fun ensureWavePreviewViews() {
        if (wavePreviewHeader != null) return
        val ctx = requireContext()
        val density = resources.displayMetrics.density
        val t = WadaTheme.active(ctx)
        val header = TextView(ctx).apply {
            setTextColor(t.fg)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.drawer_section_header_size))
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            letterSpacing = 0.01f
            includeFontPadding = false
            gravity = prefs.appLabelAlignment
            maxLines = 1
        }
        binding.wavePreview.addView(header)
        wavePreviewHeader = header

        val tick = View(ctx).apply {
            setBackgroundColor(t.accent)
            alpha = 0.85f
        }
        wavePreviewTick = tick
        val tickLp = LinearLayout.LayoutParams(
            (24 * density).toInt(),
            (2 * density).toInt(),
        ).apply {
            topMargin = (6 * density).toInt()
            bottomMargin = (8 * density).toInt()
            gravity = prefs.appLabelAlignment
        }
        binding.wavePreview.addView(tick, tickLp)

        val rowVertPad = (10 * density).toInt()
        val minRowHeight = (48 * density).toInt()
        val rowTextSize = resources.getDimension(R.dimen.drawer_app_text_size)
        val textColor = t.fg
        val fontFamily = try {
            val tv = TypedValue()
            ctx.theme.resolveAttribute(R.attr.mainFontFamily, tv, true)
            tv.string?.toString() ?: "sans-serif-light"
        } catch (_: Exception) {
            "sans-serif-light"
        }
        val rowTypeface = Typeface.create(fontFamily, Typeface.NORMAL)
        repeat(14) {
            val row = TextView(ctx).apply {
                setTextColor(textColor)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, rowTextSize)
                typeface = rowTypeface
                gravity = prefs.appLabelAlignment or android.view.Gravity.CENTER_VERTICAL
                setPadding(0, rowVertPad, 0, rowVertPad)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                visibility = View.GONE
            }
            binding.wavePreview.addView(
                row,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, minRowHeight),
            )
            wavePreviewRows.add(row)
        }
    }

    private fun showWaveSection(section: AlphabetSection) {
        val header = wavePreviewHeader ?: return
        header.text = section.letter.toString()
        wavePreviewRows.forEachIndexed { idx, row ->
            val label = section.appLabels.getOrNull(idx)
            if (label != null) {
                if (row.text != label) row.text = label
                if (row.visibility != View.VISIBLE) row.visibility = View.VISIBLE
            } else if (row.visibility != View.GONE) {
                row.visibility = View.GONE
            }
        }
    }

    private fun buildSectionedList(apps: List<AppModel>): Pair<MutableList<AppModel>, List<AlphabetSection>> {
        val result = ArrayList<AppModel>(apps.size + 26)
        val markers = ArrayList<Pair<Char, String>>(apps.size + 26)
        var lastBucket: Char? = null
        for (item in apps) {
            if (item is AppModel.PrivateSpaceHeader || item.appPackage.isEmpty()) {
                result.add(item)
                markers.add('X' to "")
                continue
            }
            val bucket = alphabetBucket(item.appLabel)
            if (bucket != null && bucket != lastBucket) {
                lastBucket = bucket
                result.add(AppModel.SectionHeader(bucket))
                markers.add('H' to bucket.toString())
            }
            result.add(item)
            markers.add('A' to item.appLabel)
        }
        return result to buildAlphabetSections(markers)
    }

    private fun updateAlphabetWaveVisibility(query: CharSequence?) {
        val show = flag == Constants.FLAG_LAUNCH_APP &&
            query.isNullOrBlank() &&
            binding.alphabetWave.entryCount >= 2
        binding.alphabetWave.visibility = if (show) View.VISIBLE else View.GONE
    }

    private fun updateCombinedAppList() {
        val apps = currentAppList ?: return
        val combined = apps.toMutableList()
        if (flag == Constants.FLAG_LAUNCH_APP) {
            val (sectioned, sections) = buildSectionedList(combined)
            sectioned.addAll(privateSpaceRows)
            binding.alphabetWave.setSections(sections)
            updateAlphabetWaveVisibility(binding.search.text)
            adapter.setAppList(sectioned)
        } else {
            combined.addAll(privateSpaceRows)
            binding.alphabetWave.setSections(emptyList())
            binding.alphabetWave.visibility = View.GONE
            adapter.setAppList(combined)
        }
        adapter.filter.filter(binding.search.text)
    }

    private fun initClickListeners() {
        binding.appRename.setOnClickListener {
            val name = binding.search.text?.toString()?.trim().orEmpty()
            if (name.isEmpty()) {
                requireContext().showToast(getString(R.string.type_a_new_app_name_first))
                binding.search.showKeyboard()
                return@setOnClickListener
            }

            when (flag) {
                Constants.FLAG_SET_HOME_APP_1 -> prefs.appName1 = name
                Constants.FLAG_SET_HOME_APP_2 -> prefs.appName2 = name
                Constants.FLAG_SET_HOME_APP_3 -> prefs.appName3 = name
                Constants.FLAG_SET_HOME_APP_4 -> prefs.appName4 = name
                Constants.FLAG_SET_HOME_APP_5 -> prefs.appName5 = name
                Constants.FLAG_SET_HOME_APP_6 -> prefs.appName6 = name
                Constants.FLAG_SET_HOME_APP_7 -> prefs.appName7 = name
                Constants.FLAG_SET_HOME_APP_8 -> prefs.appName8 = name
            }
            closeDrawer()
        }
    }

    private fun getRecyclerViewOnScrollListener(): RecyclerView.OnScrollListener {
        return object : RecyclerView.OnScrollListener() {
            var onTop = false

            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                super.onScrollStateChanged(recyclerView, newState)
                when (newState) {
                    RecyclerView.SCROLL_STATE_DRAGGING -> {
                        onTop = !recyclerView.canScrollVertically(-1)
                        if (onTop) binding.search.hideKeyboard()
                    }

                    RecyclerView.SCROLL_STATE_IDLE -> {
                        if (!recyclerView.canScrollVertically(1))
                            binding.search.hideKeyboard()
                        else if (!recyclerView.canScrollVertically(-1))
                            if (!onTop && !isRemoving)
                                binding.search.showKeyboard(prefs.autoShowKeyboard)
                    }
                }
            }
        }
    }

    // Pops only the drawer. A plain popBackStack() from a late frame could pop Home too (#766).
    private fun closeDrawer() = findNavController().popBackStack(R.id.appListFragment, true)

    override fun onStart() {
        super.onStart()
        drawerClosing = false
        binding.root.animate().cancel()
        binding.recyclerView.animate().cancel()
        binding.wavePreview.animate().cancel()
        binding.searchContainer.animate().cancel()
        binding.root.translationY = 0f
        binding.root.alpha = 1f
        binding.recyclerView.alpha = 1f
        binding.wavePreview.translationY = 0f
        binding.wavePreview.alpha = 0f
        binding.wavePreview.visibility = View.GONE
        binding.searchContainer.alpha = 1f
        binding.searchContainer.translationY = 0f
        binding.topScrim.alpha = 1f
        binding.bottomScrim.alpha = 1f
        // Secondary staggered entrance for the bottom glass pill (motion-design: secondary follows primary).
        if (animateMotion) {
            val pillSlide = 16f * resources.displayMetrics.density
            binding.searchPill.alpha = 0.6f
            binding.searchPill.translationY = pillSlide
            binding.searchPill.scaleX = 0.96f
            binding.searchPill.scaleY = 0.96f
            binding.searchPill.animate()
                .alpha(1f)
                .translationY(0f)
                .scaleX(1f)
                .scaleY(1f)
                .setStartDelay(40)
                .setDuration(280)
                .setInterpolator(DecelerateInterpolator(2.0f))
                .start()
        }
        // Wait one frame so the drawer enter animation starts cleanly before IME inset layout.
        binding.search.postOnAnimation {
            if (_binding != null && isAdded && isResumed) {
                binding.search.showKeyboard(prefs.autoShowKeyboard)
            }
        }
    }

    override fun onStop() {
        binding.search.hideKeyboard()
        super.onStop()
    }

    override fun onDestroyView() {
        binding.root.animate().cancel()
        binding.recyclerView.animate().cancel()
        binding.wavePreview.animate().cancel()
        binding.searchContainer.animate().cancel()
        binding.searchPill.animate().cancel()
        binding.topScrim.animate().cancel()
        binding.bottomScrim.animate().cancel()
        wavePreviewHeader = null
        wavePreviewRows.clear()
        super.onDestroyView()
        _binding = null
    }
}
