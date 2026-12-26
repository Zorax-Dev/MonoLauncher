// Portions adapted from curbox-android (GPL-3.0-or-later) for offline use in MonoLauncher.
package app.olauncher.reducers

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import app.olauncher.R
import app.olauncher.helper.isEinkDisplay
import app.olauncher.helper.isSystemAnimationsDisabled
import java.math.BigDecimal
import java.util.Locale

/**
 * Calm minimal Material 3 monochrome activity serving:
 * - block: App / Website / Reel / Focus warning screen with optional unlock friction
 * - break: Sip & Stretch break countdown
 * - urge:  Guided Urge Surfing craving flow (0-10 -> 20s pause -> 3m timer -> rate -> drop stat)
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
    }

    private val handler = Handler(Looper.getMainLooper())
    private var tickRunnable: Runnable? = null
    private lateinit var rootFrame: FrameLayout
    private lateinit var contentHost: LinearLayout
    private var isDark = true
    private var fg = 0
    private var fgMuted = 0
    private var bg = 0
    private var surface = 0
    private var border = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        isDark = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        bg = if (isDark) Color.parseColor("#0A0A0D") else Color.parseColor("#FAFAFC")
        surface = if (isDark) Color.parseColor("#16181D") else Color.parseColor("#FFFFFF")
        border = if (isDark) Color.parseColor("#2A2E38") else Color.parseColor("#E1E4EA")
        fg = if (isDark) Color.parseColor("#F5F5F7") else Color.parseColor("#111318")
        fgMuted = if (isDark) Color.parseColor("#C4CDD9") else Color.parseColor("#3E4C5E")

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        rootFrame = FrameLayout(this).apply { setBackgroundColor(bg) }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        contentHost = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            val p = dp(28)
            setPadding(p, dp(48), p, dp(48))
        }
        scroll.addView(contentHost)
        rootFrame.addView(scroll)
        setContentView(rootFrame)

        ViewCompat.setOnApplyWindowInsetsListener(rootFrame) { v, insets ->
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
    }

    private fun renderBlock() {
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

        contentHost.removeAllViews()
        contentHost.addView(eyebrow(getString(R.string.guard_paused_label)))
        contentHost.addView(heading(title))
        if (subtitle.isNotBlank()) contentHost.addView(body(subtitle))

        val homeBtn = primaryButton(getString(R.string.guard_go_home)) { goHome() }
        contentHost.addView(homeBtn)

        val urgeBtn = secondaryButton(getString(R.string.reducer_urge_surf)) { renderUrgeStepRateBefore() }
        contentHost.addView(urgeBtn)

        val capped = unlockCap > 0 && ReducerEngine.unlocksUsedLastHour(cooldownKey) >= unlockCap
        if (method == UnlockMethod.STRICT || capped) {
            if (capped) contentHost.addView(body(getString(R.string.guard_unlock_cap_reached, unlockCap)))
            return
        }

        val challengeHost = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(20) }
        }
        contentHost.addView(challengeHost)

        val unlockBtn = secondaryButton(getString(R.string.guard_unlock_for, unlockMin)) {
            startUnlockChallenge(challengeHost, method, cooldownKey, target, waitSec, unlockMin, sentence)
        }
        contentHost.addView(unlockBtn)
    }

    private fun startUnlockChallenge(
        host: LinearLayout,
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
                val endAt = SystemClock.elapsedRealtime() + waitSec * 1000L
                val status = body(getString(R.string.guard_wait_seconds, waitSec))
                val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                    max = waitSec * 1000
                    progressTintList = ColorStateList.valueOf(fg)
                    progressBackgroundTintList = ColorStateList.valueOf(border)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, dp(6)
                    ).apply { topMargin = dp(12) }
                }
                val confirm = primaryButton(getString(R.string.guard_continue)) {
                    completeUnlock(cooldownKey, unlockMin)
                }.apply { isEnabled = false; alpha = 0.45f }
                host.addView(status)
                host.addView(progress)
                host.addView(confirm)
                startTicker {
                    val left = (endAt - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
                    progress.progress = ((waitSec * 1000L) - left).toInt()
                    if (left <= 0L) {
                        status.text = getString(R.string.guard_ready)
                        confirm.isEnabled = true
                        confirm.alpha = 1f
                        false
                    } else {
                        status.text = getString(R.string.guard_wait_seconds, ((left + 999) / 1000).toInt())
                        true
                    }
                }
            }
            UnlockMethod.TYPE_SENTENCE -> {
                host.addView(body(getString(R.string.guard_type_prompt, sentence)))
                val input = styledInput(getString(R.string.guard_type_hint))
                val error = body("").apply { visibility = View.GONE }
                val confirm = primaryButton(getString(R.string.guard_continue)) {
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
                val input = styledInput(getString(R.string.guard_intent_hint))
                val error = body("").apply { visibility = View.GONE }
                val confirm = primaryButton(getString(R.string.guard_continue)) {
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
                val progress = body("0 / ${math.requiredAnswers}")
                val expr = heading(math.currentProblem.expression)
                val input = styledInput(getString(R.string.guard_math_hint)).apply {
                    inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
                }
                val error = body("").apply { visibility = View.GONE }
                val submit = primaryButton(getString(R.string.guard_check_answer)) {
                    val value = input.text.toString().trim().toBigDecimalOrNull()
                    if (value == null) {
                        error.text = getString(R.string.guard_math_wrong)
                        error.visibility = View.VISIBLE
                        return@primaryButton
                    }
                    val res = math.submit(value)
                    if (res.complete) {
                        completeUnlock(cooldownKey, unlockMin)
                    } else {
                        input.setText("")
                        progress.text = "${res.solvedCount} / ${math.requiredAnswers}"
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

    private fun completeUnlock(key: String, minutes: Int) {
        stopTicker()
        ReducerEngine.grantCooldown(key, minutes)
        finish()
    }

    // Sip & Stretch break screen
    private fun renderBreak(endMs: Long) {
        contentHost.removeAllViews()
        contentHost.addView(eyebrow(getString(R.string.reducer_sip_stretch)))
        contentHost.addView(heading(getString(R.string.break_title)))
        val countdown = heading(formatClock(endMs - System.currentTimeMillis())).apply { textSize = 44f }
        contentHost.addView(countdown)
        contentHost.addView(body(getString(R.string.break_body)))
        contentHost.addView(primaryButton(getString(R.string.guard_go_home)) { goHome() })
        startTicker {
            val left = endMs - System.currentTimeMillis()
            if (left <= 0L) {
                buzz()
                finish()
                false
            } else {
                countdown.text = formatClock(left)
                true
            }
        }
    }

    // Urge Surfing flow (adapted from Curbox UrgeSurfActivity)
    private fun renderUrgeStepRateBefore() {
        stopTicker()
        animateSwap {
            contentHost.addView(eyebrow(getString(R.string.urge_step_label, 1, 4)))
            contentHost.addView(heading(getString(R.string.urge_rate_before_title)))
            contentHost.addView(body(getString(R.string.urge_rate_before_body)))
            contentHost.addView(ratingGrid { before -> renderUrgeStepReflect(before) })
            contentHost.addView(secondaryButton(getString(R.string.guard_go_home)) { goHome() })
        }
    }

    private fun renderUrgeStepReflect(ratingBefore: Int) {
        val prompts = listOf(
            "What triggered this urge right now?",
            "Notice where you feel it in your body. It peaks and passes.",
            "Will checking right now actually give you what you need?",
        )
        animateSwap {
            contentHost.addView(eyebrow(getString(R.string.urge_step_label, 2, 4)))
            contentHost.addView(heading(prompts.random()))
            val endAt = SystemClock.elapsedRealtime() + 20_000L
            val nextBtn = primaryButton(getString(R.string.urge_continue_in, 20)) {
                renderUrgeStepBreathe(ratingBefore)
            }.apply { isEnabled = false; alpha = 0.45f }
            contentHost.addView(nextBtn)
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
            contentHost.addView(eyebrow(getString(R.string.urge_step_label, 3, 4)))
            contentHost.addView(heading(getString(R.string.urge_breathe_title)))
            val countdown = heading("3:00").apply { textSize = 48f }
            val cue = body(getString(R.string.urge_breathe_cue))
            val totalMs = 3 * 60_000L
            val endAt = SystemClock.elapsedRealtime() + totalMs
            val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = totalMs.toInt()
                progressTintList = ColorStateList.valueOf(fg)
                progressBackgroundTintList = ColorStateList.valueOf(border)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(6)
                ).apply { topMargin = dp(20); bottomMargin = dp(12) }
            }
            contentHost.addView(countdown)
            contentHost.addView(cue)
            contentHost.addView(progress)
            contentHost.addView(secondaryButton(getString(R.string.urge_finish_early)) {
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
            contentHost.addView(eyebrow(getString(R.string.urge_step_label, 4, 4)))
            contentHost.addView(heading(getString(R.string.urge_rate_after_title)))
            contentHost.addView(ratingGrid { after ->
                ReducerStore.recordCraving(this, ratingBefore, after)
                renderUrgeResult(ratingBefore, after)
            })
        }
    }

    private fun renderUrgeResult(before: Int, after: Int) {
        val drop = before - after
        val avgDrop = UsageFormatter.averageDrop(ReducerStore.getCravings(this))
        animateSwap {
            contentHost.addView(eyebrow(getString(R.string.urge_done_label)))
            contentHost.addView(heading("$before → $after"))
            contentHost.addView(
                body(
                    when {
                        drop > 0 -> "Craving dropped by $drop points."
                        drop == 0 -> "You stayed steady and let the wave pass."
                        else -> "You paused and noticed it instead of reacting."
                    }
                )
            )
            if (avgDrop != null && avgDrop > 0) {
                contentHost.addView(body("Your usual drop: −$avgDrop points"))
            }
            contentHost.addView(primaryButton(getString(R.string.guard_go_home)) { goHome() })
        }
    }

    // Minimal Material 3 view builders

    private fun animateSwap(build: () -> Unit) {
        val animate = !isEinkDisplay() && !isSystemAnimationsDisabled()
        if (!animate) {
            contentHost.removeAllViews()
            build()
            return
        }
        contentHost.animate().alpha(0f).setDuration(120L).withEndAction {
            contentHost.removeAllViews()
            build()
            contentHost.translationY = dp(12).toFloat()
            contentHost.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(240L)
                .setInterpolator(DecelerateInterpolator(2.0f))
                .start()
        }.start()
    }

    private fun eyebrow(text: String) = TextView(this).apply {
        this.text = text.uppercase(Locale.US)
        setTextColor(fgMuted)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        letterSpacing = 0.08f
        gravity = Gravity.CENTER
    }

    private fun heading(text: String) = TextView(this).apply {
        this.text = text
        setTextColor(fg)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        gravity = Gravity.CENTER
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(12) }
    }

    private fun body(text: String) = TextView(this).apply {
        this.text = text
        setTextColor(fgMuted)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        gravity = Gravity.CENTER
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(10) }
    }

    private fun primaryButton(text: String, onClick: () -> Unit) = TextView(this).apply {
        this.text = text
        setTextColor(bg)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        gravity = Gravity.CENTER
        minHeight = dp(52)
        background = GradientDrawable().apply {
            cornerRadius = dp(26).toFloat()
            setColor(fg)
        }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(24) }
        setOnClickListener { onClick() }
    }

    private fun secondaryButton(text: String, onClick: () -> Unit) = TextView(this).apply {
        this.text = text
        setTextColor(fg)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        gravity = Gravity.CENTER
        minHeight = dp(48)
        background = GradientDrawable().apply {
            cornerRadius = dp(24).toFloat()
            setColor(surface)
            setStroke(dp(1), border)
        }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(12) }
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
            setColor(surface)
            setStroke(dp(1), border)
        }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(16) }
    }

    private fun ratingGrid(onPick: (Int) -> Unit): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(24) }
        for (rowRange in listOf(0..5, 6..10)) {
            val row = LinearLayout(this@ReducerGuardActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(8) }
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
                        setColor(surface)
                        setStroke(dp(1), border)
                    }
                    layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f).apply {
                        marginStart = dp(4)
                        marginEnd = dp(4)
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

    private fun goHome() {
        stopTicker()
        runCatching {
            startActivity(Intent(this, app.olauncher.MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            })
        }
        finish()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        stopTicker()
        super.onDestroy()
    }
}

