// Portions adapted from curbox-android's WarningActivity & dialog_warning_overlay (GPL-3.0-or-later).
package app.olauncher.reducers

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.text.InputType
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.util.TypedValue
import android.view.ActionMode
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.PathInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import app.olauncher.R
import app.olauncher.data.WadaTheme
import app.olauncher.helper.isEinkDisplay
import app.olauncher.helper.isSystemAnimationsDisabled
import java.util.Locale

/**
 * Curbox-styled translucent popup dialog serving:
 * - block: App / Website / Reel / Focus warning card over #52000000 scrim with breathing circle,
 *          opens-left pill, horizontal countdown bar, and no-paste friction inputs
 * - break: Sip & Stretch break countdown card
 * - urge:  Guided Urge Surfing 4-step craving flow
 */
class ReducerGuardActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_MODE = "mode"
        const val MODE_BLOCK = "block"
        const val MODE_BREAK = "break"
        const val MODE_URGE = "urge"

        const val EXTRA_COOLDOWN_KEY = "cooldown_key"
        const val EXTRA_SOURCE = "source"
        const val EXTRA_TARGET = "target"
        const val EXTRA_TITLE = "title"
        const val EXTRA_SUBTITLE = "subtitle"
        const val EXTRA_UNLOCK_METHOD = "unlock_method"
        const val EXTRA_WAIT_SECONDS = "wait_seconds"
        const val EXTRA_UNLOCK_MINUTES = "unlock_minutes"
        const val EXTRA_SENTENCE = "sentence"
        const val EXTRA_UNLOCK_CAP = "unlock_cap"
        const val EXTRA_BREAK_END_MS = "break_end_ms"

        private const val MIN_BREATHING_DELAY_MS = 4_000L
        private const val BREATH_HALF_CYCLE_MS = 4_000L
        private const val BREATH_SCALE = 1.5f
    }

    private val handler = Handler(Looper.getMainLooper())
    private var tickRunnable: Runnable? = null
    private var breathAnimator: ValueAnimator? = null
    private lateinit var scrimFrame: FrameLayout
    private lateinit var cardView: LinearLayout
    private var fg = 0
    private var fgMuted = 0
    private var cardSurface = 0
    private var innerSurface = 0
    private var border = 0
    private var inverse = 0
    private var animateMotion = true
    private var exiting = false

    private val enterEase = PathInterpolator(0.05f, 0.7f, 0.1f, 1f)
    private val exitEase = PathInterpolator(0.3f, 0f, 1f, 1f)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val t = WadaTheme.active(this)
        cardSurface = t.sheetSurface
        innerSurface = t.card
        border = t.border
        fg = t.fg
        fgMuted = t.fgMuted
        inverse = t.inverse
        animateMotion = !isEinkDisplay() && !isSystemAnimationsDisabled()

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        scrimFrame = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#52000000"))
            alpha = if (animateMotion) 0f else 1f
        }

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        val outer = FrameLayout(this).apply {
            setPadding(dp(24), dp(24), dp(24), dp(24))
        }
        cardView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(28), dp(24), dp(20))
            background = GradientDrawable().apply {
                cornerRadius = dp(28).toFloat()
                setColor(cardSurface)
                setStroke(1, border)
            }
            if (animateMotion) {
                scaleX = 0.95f
                scaleY = 0.95f
                alpha = 0f
            }
        }
        val maxCardWidth = minOf(resources.displayMetrics.widthPixels - dp(48), dp(480))
        outer.addView(cardView, FrameLayout.LayoutParams(maxCardWidth, -2, Gravity.CENTER))
        scroll.addView(outer)
        scrimFrame.addView(scroll)
        setContentView(scrimFrame)

        ViewCompat.setOnApplyWindowInsetsListener(scrimFrame) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = goHome()
        })

        when (intent.getStringExtra(EXTRA_MODE) ?: MODE_BLOCK) {
            MODE_BREAK -> renderBreak(intent.getLongExtra(EXTRA_BREAK_END_MS, System.currentTimeMillis() + 180_000L))
            MODE_URGE -> renderUrgeStepRateBefore()
            else -> renderBlock()
        }

        if (animateMotion) {
            scrimFrame.animate().alpha(1f).setDuration(180L).setInterpolator(enterEase).start()
            cardView.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(220L).setInterpolator(enterEase).start()
        }
    }

    private fun renderBlock() {
        stopBreathing()
        val cooldownKey = intent.getStringExtra(EXTRA_COOLDOWN_KEY).orEmpty()
        val target = intent.getStringExtra(EXTRA_TARGET).orEmpty()
        val title = intent.getStringExtra(EXTRA_TITLE) ?: getString(R.string.guard_app_blocked)
        val subtitle = intent.getStringExtra(EXTRA_SUBTITLE).orEmpty()
        val method = runCatching {
            UnlockMethod.valueOf(intent.getStringExtra(EXTRA_UNLOCK_METHOD) ?: UnlockMethod.STRICT.name)
        }.getOrDefault(UnlockMethod.STRICT)
        val waitSec = intent.getIntExtra(EXTRA_WAIT_SECONDS, 15).coerceAtLeast(3)
        val unlockMin = intent.getIntExtra(EXTRA_UNLOCK_MINUTES, 5).coerceAtLeast(1)
        val sentence = intent.getStringExtra(EXTRA_SENTENCE).orEmpty()
            .ifBlank { AppBlockerConfig().unlockSentence }
        val unlockCap = intent.getIntExtra(EXTRA_UNLOCK_CAP, 0)

        cardView.removeAllViews()
        // Breathing indicator slot (shown during wait timer >= 4s, exact Curbox layout)
        val breathCircle = View(this).apply {
            visibility = View.GONE
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(ColorUtils.setAlphaComponent(fg, 32))
                setStroke(dp(1), ColorUtils.setAlphaComponent(fg, 60))
            }
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply {
                topMargin = dp(4)
                bottomMargin = dp(18)
                gravity = Gravity.CENTER_HORIZONTAL
            }
        }
        val breathCaption = body("Breathe in").apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
        }
        cardView.addView(breathCircle)
        cardView.addView(heading(title))
        cardView.addView(breathCaption)
        if (subtitle.isNotBlank()) cardView.addView(body(subtitle))

        val usedUnlocks = if (unlockCap > 0) ReducerEngine.unlocksUsedLastHour(cooldownKey) else 0
        val capped = unlockCap > 0 && usedUnlocks >= unlockCap
        if (unlockCap > 0) {
            val left = (unlockCap - usedUnlocks).coerceAtLeast(0)
            cardView.addView(pillBadge("You have $left of $unlockCap opens left this hour"))
        }

        val challengeHost = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }
        }
        cardView.addView(challengeHost)

        // Exact Curbox button order: full-width primary Cancel/Go home above outlined Proceed/Unlock
        cardView.addView(primaryButton(getString(R.string.guard_go_home), topMarginDp = 22) { goHome() })

        if (method != UnlockMethod.STRICT && !capped) {
            lateinit var unlockBtn: TextView
            unlockBtn = outlinedButton(getString(R.string.guard_unlock_for, unlockMin)) {
                unlockBtn.visibility = View.GONE
                if (animateMotion) {
                    TransitionManager.beginDelayedTransition(cardView, AutoTransition().setDuration(200L))
                }
                startUnlockChallenge(
                    challengeHost, breathCircle, breathCaption,
                    method, cooldownKey, target, waitSec, unlockMin, sentence
                )
            }
            cardView.addView(unlockBtn)
        }

        cardView.addView(textLinkButton("Struggling? Ride the urge") { renderUrgeStepRateBefore() })
    }

    private fun startUnlockChallenge(
        host: LinearLayout,
        breathCircle: View,
        breathCaption: TextView,
        method: UnlockMethod,
        cooldownKey: String,
        target: String,
        waitSec: Int,
        unlockMin: Int,
        sentence: String,
    ) {
        host.removeAllViews()
        when (method) {
            UnlockMethod.WAIT_TIMER -> {
                val totalMs = waitSec * 1000L
                val endAt = SystemClock.elapsedRealtime() + totalMs
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }
                }
                val progress = roundedHorizontalProgress(waitSec * 1000).apply {
                    layoutParams = LinearLayout.LayoutParams(0, dp(4), 1f)
                }
                val secLabel = TextView(this).apply {
                    text = "${waitSec}s"
                    setTextColor(fgMuted)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    fontFeatureSettings = "tnum"
                    gravity = Gravity.END
                    minEms = 2
                    layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(12) }
                }
                row.addView(progress)
                row.addView(secLabel)

                val confirm = outlinedButton(getString(R.string.guard_continue), topMarginDp = 18) {
                    completeUnlock(cooldownKey, unlockMin)
                }.apply { isEnabled = false; alpha = 0.4f }

                host.addView(row)
                host.addView(confirm)
                if (animateMotion && totalMs >= MIN_BREATHING_DELAY_MS) {
                    startBreathing(breathCircle, breathCaption)
                }

                startTicker {
                    val left = (endAt - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
                    progress.progress = (totalMs - left).toInt()
                    if (left <= 0L) {
                        stopBreathing(breathCircle, breathCaption)
                        secLabel.text = "0s"
                        confirm.isEnabled = true
                        confirm.alpha = 1f
                        false
                    } else {
                        secLabel.text = "${((left + 999L) / 1000L)}s"
                        true
                    }
                }
            }
            UnlockMethod.TYPE_SENTENCE -> {
                host.addView(TextView(this).apply {
                    text = sentence
                    setTextColor(fg)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                    typeface = Typeface.create("sans-serif", Typeface.ITALIC)
                    gravity = Gravity.START
                    layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
                })
                val input = noPasteInput(getString(R.string.guard_type_hint), minLines = 2)
                val error = body("").apply { visibility = View.GONE }
                val confirm = outlinedButton(getString(R.string.guard_continue), topMarginDp = 14) {
                    if (input.text.toString().trim() == sentence.trim()) {
                        completeUnlock(cooldownKey, unlockMin)
                    } else {
                        error.text = getString(R.string.guard_type_mismatch)
                        error.visibility = View.VISIBLE
                    }
                }
                host.addView(input)
                host.addView(error)
                host.addView(confirm)
            }
            UnlockMethod.WRITE_INTENT -> {
                host.addView(body(getString(R.string.guard_intent_prompt)))
                val input = noPasteInput(getString(R.string.guard_intent_hint), minLines = 3)
                val error = body("").apply { visibility = View.GONE }
                val confirm = outlinedButton(getString(R.string.guard_continue), topMarginDp = 14) {
                    val note = input.text.toString().trim()
                    if (note.length >= 6) {
                        ReducerStore.recordBlockEvent(this, ReducerConstants.SOURCE_INTENT, target, note)
                        completeUnlock(cooldownKey, unlockMin)
                    } else {
                        error.text = getString(R.string.guard_intent_short)
                        error.visibility = View.VISIBLE
                    }
                }
                host.addView(input)
                host.addView(error)
                host.addView(confirm)
            }
            UnlockMethod.MATH_CHALLENGE -> {
                val math = AdaptiveMathChallenge(requiredAnswers = 3, startingDifficulty = 3)
                val progress = body("0 of ${math.requiredAnswers} solved")
                val expr = heading(math.currentProblem.expression)
                val input = styledInput(getString(R.string.guard_math_hint)).apply {
                    inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
                }
                val error = body("").apply { visibility = View.GONE }
                val submit = outlinedButton(getString(R.string.guard_check_answer), topMarginDp = 14) {
                    val value = input.text.toString().trim().toBigDecimalOrNull()
                    if (value == null) {
                        error.text = getString(R.string.guard_math_wrong)
                        error.visibility = View.VISIBLE
                        return@outlinedButton
                    }
                    val res = math.submit(value)
                    if (res.complete) {
                        completeUnlock(cooldownKey, unlockMin)
                    } else {
                        input.setText("")
                        progress.text = "${res.solvedCount} of ${math.requiredAnswers} solved"
                        expr.text = math.currentProblem.expression
                        error.visibility = if (res.correct) View.GONE else View.VISIBLE
                        if (!res.correct) error.text = getString(R.string.guard_math_wrong)
                    }
                }
                host.addView(progress)
                host.addView(expr)
                host.addView(input)
                host.addView(error)
                host.addView(submit)
            }
            UnlockMethod.STRICT -> Unit
        }
    }

    private fun startBreathing(circle: View, caption: TextView) {
        stopBreathing()
        circle.visibility = View.VISIBLE
        caption.visibility = View.VISIBLE
        caption.text = "Breathe in"
        var breathingIn = true
        breathAnimator = ValueAnimator.ofFloat(1f, BREATH_SCALE).apply {
            duration = BREATH_HALF_CYCLE_MS
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener {
                val s = it.animatedValue as Float
                circle.scaleX = s
                circle.scaleY = s
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationRepeat(animation: Animator) {
                    breathingIn = !breathingIn
                    caption.animate().alpha(0f).setDuration(180L).withEndAction {
                        caption.text = if (breathingIn) "Breathe in" else "Breathe out"
                        caption.animate().alpha(1f).setDuration(320L).start()
                    }.start()
                }
            })
            start()
        }
    }

    private fun stopBreathing(circle: View? = null, caption: TextView? = null) {
        breathAnimator?.cancel()
        breathAnimator = null
        circle?.visibility = View.GONE
        caption?.visibility = View.GONE
    }

    private fun completeUnlock(key: String, minutes: Int) {
        stopTicker()
        stopBreathing()
        ReducerEngine.grantCooldown(key, minutes)
        exitSmoothly { finish() }
    }

    // Sip & Stretch break card
    private fun renderBreak(endMs: Long) {
        stopBreathing()
        cardView.removeAllViews()
        cardView.addView(eyebrow(getString(R.string.reducer_sip_stretch)))
        cardView.addView(heading(getString(R.string.break_title)))
        val countdown = heading(formatClock(endMs - System.currentTimeMillis())).apply {
            textSize = 44f
            fontFeatureSettings = "tnum"
        }
        cardView.addView(countdown)
        cardView.addView(body(getString(R.string.break_body)))
        cardView.addView(primaryButton(getString(R.string.guard_go_home)) { goHome() })
        startTicker {
            val left = endMs - System.currentTimeMillis()
            if (left <= 0L) {
                buzz()
                exitSmoothly { finish() }
                false
            } else {
                countdown.text = formatClock(left)
                true
            }
        }
    }

    // Urge Surfing flow
    private fun renderUrgeStepRateBefore() {
        stopTicker()
        stopBreathing()
        animateSwap {
            cardView.addView(eyebrow(getString(R.string.urge_step_label, 1, 4)))
            cardView.addView(heading(getString(R.string.urge_rate_before_title)))
            cardView.addView(body(getString(R.string.urge_rate_before_body)))
            cardView.addView(ratingGrid { before -> renderUrgeStepReflect(before) })
            cardView.addView(outlinedButton(getString(R.string.guard_go_home)) { goHome() })
        }
    }

    private fun renderUrgeStepReflect(ratingBefore: Int) {
        val prompts = listOf(
            "What triggered this urge right now?",
            "Notice where you feel it in your body. It peaks and passes.",
            "Will checking right now actually give you what you need?",
        )
        animateSwap {
            cardView.addView(eyebrow(getString(R.string.urge_step_label, 2, 4)))
            cardView.addView(heading(prompts.random()))
            val endAt = SystemClock.elapsedRealtime() + 20_000L
            val nextBtn = primaryButton(getString(R.string.urge_continue_in, 20)) {
                renderUrgeStepBreathe(ratingBefore)
            }.apply { isEnabled = false; alpha = 0.45f }
            cardView.addView(nextBtn)
            startTicker {
                val left = (endAt - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
                if (left <= 0L) {
                    nextBtn.text = getString(R.string.guard_continue)
                    nextBtn.isEnabled = true
                    nextBtn.alpha = 1f
                    false
                } else {
                    nextBtn.text = getString(R.string.urge_continue_in, ((left + 999) / 1000).toInt())
                    true
                }
            }
        }
    }

    private fun renderUrgeStepBreathe(ratingBefore: Int) {
        animateSwap {
            cardView.addView(eyebrow(getString(R.string.urge_step_label, 3, 4)))
            cardView.addView(heading(getString(R.string.urge_breathe_title)))
            val countdown = heading("3:00").apply {
                textSize = 48f
                fontFeatureSettings = "tnum"
            }
            val cue = body(getString(R.string.urge_breathe_cue))
            val totalMs = 3 * 60_000L
            val endAt = SystemClock.elapsedRealtime() + totalMs
            val progress = roundedHorizontalProgress(totalMs.toInt()).apply {
                layoutParams = LinearLayout.LayoutParams(-1, dp(4)).apply {
                    topMargin = dp(20)
                    bottomMargin = dp(12)
                }
            }
            cardView.addView(countdown)
            cardView.addView(cue)
            cardView.addView(progress)
            cardView.addView(outlinedButton(getString(R.string.urge_finish_early)) {
                renderUrgeStepRateAfter(ratingBefore)
            })
            startTicker {
                val left = (endAt - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
                progress.progress = (totalMs - left).toInt()
                countdown.text = formatClock(left)
                val sec = ((totalMs - left) / 1000L) % 12L
                cue.text = when {
                    sec < 4 -> "Inhale slowly…"
                    sec < 8 -> "Hold gently…"
                    else -> "Exhale completely…"
                }
                if (left <= 0L) {
                    buzz()
                    renderUrgeStepRateAfter(ratingBefore)
                    false
                } else true
            }
        }
    }

    private fun renderUrgeStepRateAfter(ratingBefore: Int) {
        stopTicker()
        animateSwap {
            cardView.addView(eyebrow(getString(R.string.urge_step_label, 4, 4)))
            cardView.addView(heading(getString(R.string.urge_rate_after_title)))
            cardView.addView(ratingGrid { after ->
                ReducerStore.recordCraving(this, ratingBefore, after)
                renderUrgeResult(ratingBefore, after)
            })
        }
    }

    private fun renderUrgeResult(before: Int, after: Int) {
        val drop = before - after
        val avgDrop = UsageFormatter.averageDrop(ReducerStore.getCravings(this))
        animateSwap {
            cardView.addView(eyebrow(getString(R.string.urge_done_label)))
            cardView.addView(heading("$before → $after"))
            cardView.addView(
                body(
                    when {
                        drop > 0 -> "Craving dropped by $drop points."
                        drop == 0 -> "You stayed steady and let the wave pass."
                        else -> "You paused and noticed it instead of reacting."
                    }
                )
            )
            if (avgDrop != null && avgDrop > 0) {
                cardView.addView(body("Your usual drop: −$avgDrop points"))
            }
            cardView.addView(primaryButton(getString(R.string.guard_go_home)) { goHome() })
        }
    }

    // Card view helpers

    private fun animateSwap(build: () -> Unit) {
        if (!animateMotion || cardView.childCount == 0) {
            cardView.animate().cancel()
            cardView.removeAllViews()
            build()
            return
        }
        cardView.animate().alpha(0f).setDuration(120L).setInterpolator(exitEase).withEndAction {
            cardView.removeAllViews()
            build()
            cardView.translationY = dp(10).toFloat()
            cardView.animate()
                .alpha(1f).translationY(0f)
                .setDuration(220L).setInterpolator(enterEase)
                .start()
        }.start()
    }

    private fun eyebrow(text: String) = TextView(this).apply {
        this.text = text.uppercase(Locale.US)
        setTextColor(fgMuted)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        letterSpacing = 0.08f
        gravity = Gravity.CENTER
    }

    private fun heading(text: String) = TextView(this).apply {
        this.text = text
        setTextColor(fg)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        gravity = Gravity.CENTER
        setLineSpacing(0f, 1.1f)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) }
    }

    private fun body(text: String) = TextView(this).apply {
        this.text = text
        setTextColor(fgMuted)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
        gravity = Gravity.CENTER
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
    }

    private fun pillBadge(text: String) = TextView(this).apply {
        this.text = text
        setTextColor(fgMuted)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setPadding(dp(14), dp(6), dp(14), dp(6))
        background = GradientDrawable().apply {
            cornerRadius = dp(16).toFloat()
            setColor(innerSurface)
        }
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
            topMargin = dp(14)
            gravity = Gravity.CENTER_HORIZONTAL
        }
    }

    private fun roundedHorizontalProgress(maxVal: Int) =
        ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = maxVal
            val track = GradientDrawable().apply {
                cornerRadius = dp(2).toFloat()
                setColor(border)
            }
            val fill = ClipDrawable(
                GradientDrawable().apply {
                    cornerRadius = dp(2).toFloat()
                    setColor(fg)
                },
                Gravity.START,
                ClipDrawable.HORIZONTAL,
            )
            progressDrawable = LayerDrawable(arrayOf(track, fill)).apply {
                setId(0, android.R.id.background)
                setId(1, android.R.id.progress)
            }
        }

    private fun primaryButton(text: String, topMarginDp: Int = 20, onClick: () -> Unit) = TextView(this).apply {
        this.text = text
        setTextColor(inverse)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        gravity = Gravity.CENTER
        minHeight = dp(56)
        background = GradientDrawable().apply {
            cornerRadius = dp(28).toFloat()
            setColor(fg)
        }
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(topMarginDp) }
        setOnClickListener { onClick() }
    }

    private fun outlinedButton(text: String, topMarginDp: Int = 10, onClick: () -> Unit) = TextView(this).apply {
        this.text = text
        setTextColor(fg)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        gravity = Gravity.CENTER
        minHeight = dp(56)
        background = GradientDrawable().apply {
            cornerRadius = dp(28).toFloat()
            setColor(Color.TRANSPARENT)
            setStroke(dp(1), border)
        }
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(topMarginDp) }
        setOnClickListener { onClick() }
    }

    private fun textLinkButton(text: String, onClick: () -> Unit) = TextView(this).apply {
        this.text = text
        setTextColor(fgMuted)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        gravity = Gravity.CENTER
        minHeight = dp(48)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) }
        setOnClickListener { onClick() }
    }

    private fun styledInput(hint: String) = EditText(this).apply {
        this.hint = hint
        setTextColor(fg)
        setHintTextColor(fgMuted)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        setPadding(dp(16), dp(14), dp(16), dp(14))
        background = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            setColor(innerSurface)
            setStroke(dp(1), border)
        }
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) }
    }

    /** Matches Curbox's NoPasteTextInputEditText to keep typed sentences/intent genuine. */
    private fun noPasteInput(hint: String, minLines: Int) = object : androidx.appcompat.widget.AppCompatEditText(this) {
        override fun onTextContextMenuItem(id: Int): Boolean {
            if (id == android.R.id.paste || id == android.R.id.pasteAsPlainText) return false
            return super.onTextContextMenuItem(id)
        }
    }.apply {
        this.hint = hint
        this.minLines = minLines
        gravity = Gravity.TOP or Gravity.START
        isLongClickable = false
        setTextIsSelectable(false)
        customSelectionActionModeCallback = object : ActionMode.Callback {
            override fun onCreateActionMode(mode: ActionMode?, menu: Menu?) = false
            override fun onPrepareActionMode(mode: ActionMode?, menu: Menu?) = false
            override fun onActionItemClicked(mode: ActionMode?, item: MenuItem?) = false
            override fun onDestroyActionMode(mode: ActionMode?) = Unit
        }
        setTextColor(fg)
        setHintTextColor(fgMuted)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        setPadding(dp(16), dp(14), dp(16), dp(14))
        background = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            setColor(innerSurface)
            setStroke(dp(1), border)
        }
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }
    }

    private fun ratingGrid(onPick: (Int) -> Unit): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(20) }
        for (rowRange in listOf(0..5, 6..10)) {
            val row = LinearLayout(this@ReducerGuardActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
            }
            for (n in rowRange) {
                row.addView(TextView(this@ReducerGuardActivity).apply {
                    text = n.toString()
                    setTextColor(fg)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    gravity = Gravity.CENTER
                    background = GradientDrawable().apply {
                        cornerRadius = dp(14).toFloat()
                        setColor(innerSurface)
                        setStroke(dp(1), border)
                    }
                    layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f).apply {
                        marginStart = dp(3)
                        marginEnd = dp(3)
                    }
                    setOnClickListener { onPick(n) }
                })
            }
            addView(row)
        }
    }

    private fun startTicker(block: () -> Boolean) {
        stopTicker()
        val r = object : Runnable {
            override fun run() {
                if (!isFinishing && block()) handler.postDelayed(this, 200L)
            }
        }
        tickRunnable = r
        handler.post(r)
    }

    private fun stopTicker() {
        tickRunnable?.let(handler::removeCallbacks)
        tickRunnable = null
    }

    private fun buzz() {
        runCatching {
            val v = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            if (v.hasVibrator() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                v.vibrate(VibrationEffect.createOneShot(250L, VibrationEffect.DEFAULT_AMPLITUDE))
            }
        }
    }

    private fun formatClock(ms: Long): String {
        val sec = (ms.coerceAtLeast(0L) + 999L) / 1000L
        return String.format(Locale.US, "%d:%02d", sec / 60L, sec % 60L)
    }

    private fun exitSmoothly(onDone: () -> Unit) {
        if (exiting) return
        exiting = true
        if (!animateMotion) {
            onDone()
            return
        }
        scrimFrame.animate().alpha(0f).setDuration(140L).setInterpolator(exitEase).start()
        cardView.animate().alpha(0f).scaleX(0.95f).scaleY(0.95f).setDuration(140L).setInterpolator(exitEase)
            .withEndAction(onDone).start()
    }

    private fun goHome() {
        stopTicker()
        stopBreathing()
        exitSmoothly {
            runCatching {
                startActivity(Intent(this, app.olauncher.MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                })
            }
            finish()
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        stopTicker()
        stopBreathing()
        super.onDestroy()
    }
}
