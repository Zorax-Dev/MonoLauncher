package app.olauncher.reducers

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.LeadingMarginSpan
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.widget.ImageViewCompat
import app.olauncher.R
import app.olauncher.data.WadaTheme
import app.olauncher.helper.isEinkDisplay
import app.olauncher.helper.isSystemAnimationsDisabled
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import java.util.Locale

/**
 * Shared aesthetic monochrome UI kit for MonoLauncher Settings, Usage, and Reducers.
 * Replaces ugly stock grey AlertDialogs and eliminates white BottomSheet corner artifacts.
 */
object MonoUi {
    fun isDark(context: Context): Boolean = WadaTheme.active(context).isDark

    fun surface(context: Context): Int = WadaTheme.active(context).sheetSurface

    /** Solid opaque matte-paper surface from the active Wada plate (zero ghost bleed-through). */
    fun paperSurface(context: Context): Int = WadaTheme.active(context).sheetSurface

    fun cardBg(context: Context): Int = WadaTheme.active(context).card

    fun border(context: Context): Int = WadaTheme.active(context).border

    fun fg(context: Context): Int = WadaTheme.active(context).fg
    fun fgMuted(context: Context): Int = WadaTheme.active(context).fgMuted
    fun inverse(context: Context): Int = WadaTheme.active(context).inverse
    fun dp(context: Context, v: Int): Int = (v * context.resources.displayMetrics.density).toInt()

    fun animateOk(context: Context): Boolean =
        !context.isEinkDisplay() && !context.isSystemAnimationsDisabled()

    @SuppressLint("ClickableViewAccessibility")
    fun applyPressScale(context: Context, view: View) {
        if (!animateOk(context)) return
        view.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> v.animate().scaleX(0.98f).scaleY(0.98f).setDuration(90L).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    v.animate().scaleX(1f).scaleY(1f).setDuration(180L)
                        .setInterpolator(DecelerateInterpolator(1.8f)).start()
            }
            false
        }
    }

    /** Creates a rounded BottomSheetDialog with transparent backdrop so corners never show white triangles. */
    fun createSheet(context: Context, title: String, content: (LinearLayout, BottomSheetDialog) -> Unit): BottomSheetDialog =
        createSheet(context, title, eyebrow = "", content = content)

    fun createSheet(context: Context, title: String, eyebrow: String, content: (LinearLayout, BottomSheetDialog) -> Unit): BottomSheetDialog {
        val sheet = BottomSheetDialog(context)
        val t = WadaTheme.active(context)
        val bgColor = paperSurface(context)
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                val r = dp(context, 28).toFloat()
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
                setColor(bgColor)
                setStroke(
                    dp(context, 1).coerceAtLeast(1),
                    ColorUtils.setAlphaComponent(t.fg, if (t.isDark) 42 else 28),
                )
            }
            setPadding(0, dp(context, 10), 0, dp(context, 24))
            // Drag handle
            addView(View(context).apply {
                background = GradientDrawable().apply {
                    cornerRadius = dp(context, 2).toFloat()
                    setColor(ColorUtils.setAlphaComponent(fgMuted(context), 120))
                }
                layoutParams = LinearLayout.LayoutParams(dp(context, 36), dp(context, 4)).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    bottomMargin = dp(context, 14)
                }
            })
            if (eyebrow.isNotBlank()) {
                addView(TextView(context).apply {
                    text = eyebrow.uppercase()
                    setTextColor(ColorUtils.setAlphaComponent(t.fgMuted, 224))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    letterSpacing = 0.12f
                    includeFontPadding = false
                    setPadding(dp(context, 24), dp(context, 2), dp(context, 24), dp(context, 2))
                })
            }
            addView(TextView(context).apply {
                text = title
                setTextColor(fg(context))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                typeface = Typeface.create("sans-serif", Typeface.BOLD)
                letterSpacing = -0.02f
                setPadding(dp(context, 24), dp(context, 2), dp(context, 24), dp(context, 12))
            })
        }
        content(root, sheet)
        sheet.setContentView(root)
        sheet.setOnShowListener {
            sheet.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
                ?.setBackgroundColor(Color.TRANSPARENT)
            sheet.window?.setDimAmount(0.54f)
            @Suppress("DEPRECATION")
            sheet.window?.navigationBarColor = bgColor
        }
        sheet.window?.setBackgroundDrawableResource(android.R.color.transparent)
        return sheet
    }

    fun sheetRow(
        context: Context,
        iconRes: Int,
        title: String,
        sub: String = "",
        onClick: () -> Unit,
    ): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(context, 56)
        setPadding(dp(context, 24), dp(context, 10), dp(context, 24), dp(context, 10))
        val outValue = TypedValue()
        context.theme.resolveAttribute(android.R.attr.selectableItemBackground, outValue, true)
        setBackgroundResource(outValue.resourceId)
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
        addView(ImageView(context).apply {
            setImageResource(iconRes)
            ImageViewCompat.setImageTintList(this, ColorStateList.valueOf(fg(context)))
            layoutParams = LinearLayout.LayoutParams(dp(context, 22), dp(context, 22)).apply {
                marginEnd = dp(context, 18)
            }
        })
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            addView(TextView(context).apply {
                text = title
                setTextColor(fg(context))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            })
            if (sub.isNotBlank()) addView(TextView(context).apply {
                text = sub
                setTextColor(fgMuted(context))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
        })
    }

    fun showNumberSheet(context: Context, title: String, initial: Int, onSave: (Int) -> Unit) {
        createSheet(context, title) { root, sheet ->
            val input = styledInput(context, initial.toString(), InputType.TYPE_CLASS_NUMBER, multiline = false)
            input.setSelection(input.text.length)
            root.addView(wrapHorizontal(context, input))
            root.addView(sheetActions(context, "Cancel", "Save",
                onCancel = { sheet.dismiss() },
                onConfirm = {
                    input.text.toString().trim().toIntOrNull()?.let(onSave)
                    sheet.dismiss()
                }
            ))
        }.show()
    }

    fun showTextSheet(context: Context, title: String, initial: String, multiline: Boolean, hint: String = "", onSave: (String) -> Unit) {
        createSheet(context, title) { root, sheet ->
            val inputType = if (multiline) {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            } else {
                InputType.TYPE_CLASS_TEXT
            }
            val input = styledInput(context, initial, inputType, multiline = multiline, hint = hint)
            root.addView(wrapHorizontal(context, input))
            root.addView(sheetActions(context, "Cancel", "Save",
                onCancel = { sheet.dismiss() },
                onConfirm = {
                    onSave(input.text.toString())
                    sheet.dismiss()
                }
            ))
        }.show()
    }

    fun showChoiceSheet(context: Context, title: String, options: List<String>, selectedIdx: Int, onPick: (Int) -> Unit) {
        createSheet(context, title) { root, sheet ->
            options.forEachIndexed { idx, label ->
                val selected = idx == selectedIdx
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(context, 52)
                    setPadding(dp(context, 24), dp(context, 10), dp(context, 24), dp(context, 10))
                    val outValue = TypedValue()
                    context.theme.resolveAttribute(android.R.attr.selectableItemBackground, outValue, true)
                    setBackgroundResource(outValue.resourceId)
                    isClickable = true
                    isFocusable = true
                    setOnClickListener {
                        onPick(idx)
                        sheet.dismiss()
                    }
                    addView(TextView(context).apply {
                        text = label
                        setTextColor(fg(context))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                        typeface = Typeface.create(if (selected) "sans-serif" else "sans-serif-medium", if (selected) Typeface.BOLD else Typeface.NORMAL)
                        layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                    })
                    if (selected) addView(ImageView(context).apply {
                        setImageResource(R.drawable.ic_check)
                        ImageViewCompat.setImageTintList(this, ColorStateList.valueOf(fg(context)))
                        layoutParams = LinearLayout.LayoutParams(dp(context, 20), dp(context, 20))
                    })
                }
                root.addView(row)
            }
        }.show()
    }

    /** Pure filter matching app label or package name (case-insensitive, trimmed). */
    fun matchesAppQuery(pkg: String, label: String, query: String): Boolean {
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) return true
        return label.lowercase(Locale.ROOT).contains(q) || pkg.lowercase(Locale.ROOT).contains(q)
    }

    fun showAppPickerSheet(context: Context, title: String, apps: List<Pair<String, String>>, selected: Set<String>, onSave: (Set<String>) -> Unit) {
        val chosen = selected.toMutableSet()
        val ordered = apps.sortedBy { if (it.first in chosen) 0 else 1 }
        createSheet(context, title) { root, sheet ->
            val clearBtn = ImageView(context).apply {
                setImageResource(R.drawable.ic_close)
                ImageViewCompat.setImageTintList(this, ColorStateList.valueOf(fgMuted(context)))
                layoutParams = LinearLayout.LayoutParams(dp(context, 40), dp(context, 40))
                setPadding(dp(context, 10), dp(context, 10), dp(context, 10), dp(context, 10))
                contentDescription = "Clear search"
                visibility = View.GONE
            }
            val searchInput = EditText(context).apply {
                hint = "Search apps"
                setTextColor(fg(context))
                setHintTextColor(fgMuted(context))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                background = null
                isSingleLine = true
                maxLines = 1
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                imeOptions = EditorInfo.IME_ACTION_SEARCH
                layoutParams = LinearLayout.LayoutParams(0, dp(context, 48), 1f)
            }
            val searchRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(context, 48)
                setPadding(dp(context, 14), 0, dp(context, 6), 0)
                background = GradientDrawable().apply {
                    cornerRadius = dp(context, 24).toFloat()
                    setColor(cardBg(context))
                    setStroke(dp(context, 1).coerceAtLeast(1), border(context))
                }
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                    leftMargin = dp(context, 20)
                    rightMargin = dp(context, 20)
                    bottomMargin = dp(context, 10)
                }
                addView(ImageView(context).apply {
                    setImageResource(R.drawable.ic_search)
                    ImageViewCompat.setImageTintList(this, ColorStateList.valueOf(fgMuted(context)))
                    layoutParams = LinearLayout.LayoutParams(dp(context, 18), dp(context, 18)).apply {
                        marginEnd = dp(context, 10)
                    }
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                })
                addView(searchInput)
                addView(clearBtn)
            }
            root.addView(searchRow)

            val list = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(context, 16), 0, dp(context, 16), dp(context, 8))
            }
            val emptyTv = TextView(context).apply {
                text = "No apps match"
                setTextColor(fgMuted(context))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                gravity = Gravity.CENTER
                setPadding(0, dp(context, 28), 0, dp(context, 28))
                visibility = View.GONE
            }
            val actions = sheetActions(context, "Cancel", "Save (${chosen.size})",
                onCancel = { sheet.dismiss() },
                onConfirm = {
                    onSave(chosen.toSet())
                    sheet.dismiss()
                }
            )
            val saveBtn = actions.getChildAt(actions.childCount - 1) as TextView
            val rows = ArrayList<Triple<String, String, CheckBox>>(ordered.size)
            val selectableAttr = TypedValue().also {
                context.theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true)
            }
            ordered.forEach { (pkg, label) ->
                val cb = CheckBox(context).apply {
                    text = label
                    isChecked = pkg in chosen
                    setTextColor(fg(context))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    buttonTintList = ColorStateList(
                        arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                        intArrayOf(fg(context), fgMuted(context))
                    )
                    setBackgroundResource(selectableAttr.resourceId)
                    setPadding(dp(context, 8), 0, dp(context, 8), 0)
                    minHeight = dp(context, 48)
                    layoutParams = LinearLayout.LayoutParams(-1, -2)
                    setOnCheckedChangeListener { _, checked ->
                        if (checked) chosen.add(pkg) else chosen.remove(pkg)
                        saveBtn.text = "Save (${chosen.size})"
                    }
                }
                rows.add(Triple(pkg, label, cb))
                list.addView(cb)
            }
            list.addView(emptyTv)

            val applyFilter: (String) -> Unit = { query ->
                clearBtn.visibility = if (query.isNotEmpty()) View.VISIBLE else View.GONE
                var shown = 0
                for ((pkg, label, cb) in rows) {
                    val match = matchesAppQuery(pkg, label, query)
                    cb.visibility = if (match) View.VISIBLE else View.GONE
                    if (match) shown++
                }
                emptyTv.visibility = if (shown == 0) View.VISIBLE else View.GONE
            }
            searchInput.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) = applyFilter(s?.toString().orEmpty())
            })
            clearBtn.setOnClickListener { searchInput.setText("") }

            val scroll = ScrollView(context).apply {
                overScrollMode = View.OVER_SCROLL_NEVER
                layoutParams = LinearLayout.LayoutParams(-1, dp(context, 340))
                addView(list)
            }
            root.addView(scroll)
            root.addView(actions)

            @Suppress("DEPRECATION")
            sheet.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            sheet.behavior.skipCollapsed = true
            sheet.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        }.show()
    }

    data class RichSpan(val start: Int, val end: Int, val isChip: Boolean)
    data class RichLine(val text: String, val spans: List<RichSpan>, val isBullet: Boolean)

    private val RICH_TOKEN_REGEX = Regex("\\*\\*(.+?)\\*\\*|`([^`]+)`")

    /** Pure parser supporting **bold highlight**, `tonal chip`, and leading "• " bullets. */
    fun parseRichLines(raw: String): List<RichLine> = raw.split('\n').map { orig ->
        val isBullet = orig.startsWith("• ")
        val sb = StringBuilder(orig.length)
        val spans = ArrayList<RichSpan>(4)
        var cursor = 0
        for (m in RICH_TOKEN_REGEX.findAll(orig)) {
            if (m.range.first > cursor) sb.append(orig, cursor, m.range.first)
            val bold = m.groups[1]?.value
            val chip = m.groups[2]?.value
            val text = bold ?: chip ?: ""
            val start = sb.length
            sb.append(if (chip != null) "\u00A0$text\u00A0" else text)
            spans.add(RichSpan(start, sb.length, isChip = chip != null))
            cursor = m.range.last + 1
        }
        if (cursor < orig.length) sb.append(orig, cursor, orig.length)
        RichLine(sb.toString(), spans, isBullet)
    }

    fun formatRichCopy(context: Context, raw: String): CharSequence {
        val t = WadaTheme.active(context)
        val chipBg = ColorUtils.blendARGB(paperSurface(context), t.fg, if (t.isDark) 0.14f else 0.10f)
        val indentPx = dp(context, 14)
        val out = SpannableStringBuilder()
        val lines = parseRichLines(raw)
        lines.forEachIndexed { idx, line ->
            val lineStart = out.length
            out.append(line.text)
            for (s in line.spans) {
                val a = lineStart + s.start
                val b = lineStart + s.end
                out.setSpan(StyleSpan(Typeface.BOLD), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                out.setSpan(ForegroundColorSpan(t.fg), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                if (s.isChip) {
                    out.setSpan(BackgroundColorSpan(chipBg), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            if (line.isBullet) {
                out.setSpan(LeadingMarginSpan.Standard(0, indentPx), lineStart, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (idx < lines.lastIndex) out.append('\n')
        }
        return out
    }

    fun showMessageSheet(
        context: Context,
        title: String,
        body: String,
        actionLabel: String = "Okay",
        cancelLabel: String = "Close",
        eyebrow: String = "",
        onAction: (() -> Unit)? = null,
    ) {
        val t = WadaTheme.active(context)
        val bodyInk = ColorUtils.blendARGB(paperSurface(context), t.fg, 0.92f)
        createSheet(context, title, eyebrow = eyebrow) { root, sheet ->
            root.addView(TextView(context).apply {
                text = formatRichCopy(context, body)
                setTextColor(bodyInk)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                setLineSpacing(dp(context, 5).toFloat(), 1f)
                setPadding(dp(context, 24), dp(context, 2), dp(context, 24), dp(context, 22))
            })
            root.addView(sheetActions(context, if (onAction != null) cancelLabel else null, actionLabel,
                onCancel = { sheet.dismiss() },
                onConfirm = {
                    onAction?.invoke()
                    sheet.dismiss()
                }
            ))
        }.show()
    }

    private fun styledInput(
        context: Context,
        initial: String,
        inputType: Int,
        multiline: Boolean,
        hint: String = "",
    ) = EditText(context).apply {
        this.inputType = inputType
        this.hint = hint
        setText(initial)
        setTextColor(fg(context))
        setHintTextColor(fgMuted(context))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        setPadding(dp(context, 18), dp(context, 14), dp(context, 18), dp(context, 14))
        if (multiline) {
            minLines = 4
            gravity = Gravity.TOP or Gravity.START
        }
        background = GradientDrawable().apply {
            cornerRadius = dp(context, 16).toFloat()
            setColor(cardBg(context))
            setStroke(dp(context, 1), border(context))
        }
    }

    private fun wrapHorizontal(context: Context, child: View) = FrameLayout(context).apply {
        setPadding(dp(context, 24), dp(context, 4), dp(context, 24), dp(context, 16))
        addView(child, FrameLayout.LayoutParams(-1, -2))
    }

    private fun sheetActions(
        context: Context,
        cancelLabel: String?,
        confirmLabel: String,
        onCancel: () -> Unit,
        onConfirm: () -> Unit,
    ) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(context, 24), dp(context, 4), dp(context, 24), dp(context, 4))
        if (cancelLabel != null) {
            addView(TextView(context).apply {
                text = cancelLabel
                setTextColor(fgMuted(context))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                gravity = Gravity.CENTER
                minHeight = dp(context, 48)
                background = GradientDrawable().apply {
                    cornerRadius = dp(context, 24).toFloat()
                    setColor(cardBg(context))
                }
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(context, 10) }
                setOnClickListener { onCancel() }
            })
        }
        addView(TextView(context).apply {
            text = confirmLabel
            setTextColor(inverse(context))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER
            minHeight = dp(context, 48)
            background = GradientDrawable().apply {
                cornerRadius = dp(context, 24).toFloat()
                setColor(fg(context))
            }
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            setOnClickListener { onConfirm() }
        })
    }
}

