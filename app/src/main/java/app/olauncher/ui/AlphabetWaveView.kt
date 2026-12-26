package app.olauncher.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import app.olauncher.R
import app.olauncher.helper.getColorFromAttr
import app.olauncher.helper.isEinkDisplay
import app.olauncher.helper.isSystemAnimationsDisabled
import kotlin.math.exp
import kotlin.math.max

/** Bucket for a letter header in the app drawer (`A`-`Z`, or `#` for digits/symbols). */
internal fun alphabetBucket(label: String): Char? {
    val first = label.trimStart().firstOrNull() ?: return null
    return first.uppercaseChar().let { if (it in 'A'..'Z') it else '#' }
}

data class AlphabetSection(
    val letter: Char,
    val headerPosition: Int,
    val appLabels: List<String>,
)

/**
 * Pure helper mapping an ordered list of app labels (empty string stops/skips headers or padding)
 * into grouped letter sections, matching the exact adapter positions when section headers are inserted.
 */
internal fun buildAlphabetSections(
    items: List<Pair<Char, String>>,
): List<AlphabetSection> {
    val sections = ArrayList<AlphabetSection>()
    var activeLetter: Char? = null
    var activeHeaderPos = -1
    var activeLabels = ArrayList<String>()
    items.forEachIndexed { adapterPos, (kind, text) ->
        when (kind) {
            'H' -> {
                if (activeLetter != null) {
                    sections.add(AlphabetSection(activeLetter!!, activeHeaderPos, activeLabels))
                }
                activeLetter = text.firstOrNull()
                activeHeaderPos = adapterPos
                activeLabels = ArrayList()
            }

            'A' -> if (activeLetter != null) activeLabels.add(text)
        }
    }
    if (activeLetter != null) {
        sections.add(AlphabetSection(activeLetter!!, activeHeaderPos, activeLabels))
    }
    return sections
}

/**
 * Niagara-style edge A-Z strip where letters sweep left in a wide Gaussian arc around the
 * finger with a solid monochrome active-letter bubble at the peak.
 */
class AlphabetWaveView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    var onScrubStart: (() -> Unit)? = null
    var onSectionSelected: ((section: AlphabetSection) -> Unit)? = null
    var onScrubEnd: ((section: AlphabetSection?) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val stripHitWidth = 44f * density
    private val edgePadding = 14f * density
    private val verticalPadding = 20f * density
    private val baseTextSize = 11f * density
    private val maxTextBoost = 6.5f * density
    private val maxBulge = 84f * density
    private val bubbleRadius = 23f * density
    private val bubbleGap = 36f * density
    private val bubbleTextSize = 22f * density
    private val baseAlpha = 150
    private val animateMotion = !context.isEinkDisplay() && !context.isSystemAnimationsDisabled()

    private var fgColor = app.olauncher.data.WadaTheme.active(context).fg
    private var accentColor = app.olauncher.data.WadaTheme.active(context).badgeStrong
    private var bgColor = app.olauncher.data.WadaTheme.active(context).badgeStrongIcon

    fun refreshTheme() {
        val t = app.olauncher.data.WadaTheme.active(context)
        fgColor = t.fg
        accentColor = t.badgeStrong
        bgColor = t.badgeStrongIcon
        textPaint.color = fgColor
        bubblePaint.color = accentColor
        bubbleTextPaint.color = bgColor
        invalidate()
    }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = fgColor
        textAlign = Paint.Align.CENTER
        textSize = baseTextSize
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val bubblePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accentColor
        style = Paint.Style.FILL
    }
    private val bubbleTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = bgColor
        textAlign = Paint.Align.CENTER
        textSize = bubbleTextSize
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
    }

    private var sections: List<AlphabetSection> = emptyList()
    private var slotHeight = 0f
    private var topOffset = 0f
    private var fingerY = 0f
    private var waveProgress = 0f
    private var activeIndex = -1
    private var lastSelectedIndex = -1
    private var isScrubbing = false
    private var waveAnimator: ValueAnimator? = null
    private val letterBuf = CharArray(1)

    val entryCount: Int get() = sections.size

    fun setSections(items: List<AlphabetSection>) {
        sections = items
        activeIndex = -1
        lastSelectedIndex = -1
        updateMetrics()
        invalidate()
    }

    override fun setPadding(left: Int, top: Int, right: Int, bottom: Int) {
        super.setPadding(left, top, right, bottom)
        updateMetrics()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateMetrics()
    }

    private fun updateMetrics() {
        val count = sections.size
        if (count == 0 || height <= 0) {
            slotHeight = 0f
            topOffset = 0f
            return
        }
        val availableHeight = max(0f, (height - paddingTop - paddingBottom).toFloat())
        val usableHeight = max(0f, availableHeight - verticalPadding * 2f)
        slotHeight = (usableHeight / count).coerceAtMost(24f * density)
        topOffset = paddingTop + (availableHeight - slotHeight * count) * 0.5f
    }

    override fun onDraw(canvas: Canvas) {
        val count = sections.size
        if (count == 0 || slotHeight <= 0f) return

        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        val anchorX = if (rtl) edgePadding else width - edgePadding
        val bulgeSign = if (rtl) 1f else -1f
        // Wide sigma produces Niagara's sweeping arc across neighboring letters.
        val sigma = max(slotHeight * 3.8f, 1f)
        val invTwoSigmaSq = 1f / (2f * sigma * sigma)
        val progress = waveProgress

        for (i in 0 until count) {
            val centerY = topOffset + (i + 0.5f) * slotHeight
            val influence = if (progress > 0.001f) {
                val dy = centerY - fingerY
                exp(-(dy * dy) * invTwoSigmaSq) * progress
            } else {
                0f
            }

            textPaint.color = if (influence > 0.5f) accentColor else fgColor
            textPaint.textSize = baseTextSize + maxTextBoost * influence
            textPaint.alpha = (baseAlpha + ((255 - baseAlpha) * influence).toInt()).coerceIn(0, 255)

            val drawX = anchorX + bulgeSign * maxBulge * influence
            val baselineY = centerY - (textPaint.descent() + textPaint.ascent()) * 0.5f
            letterBuf[0] = sections[i].letter
            canvas.drawText(letterBuf, 0, 1, drawX, baselineY, textPaint)
        }

        // Solid monochrome bubble rides beside the peak letter while scrubbing.
        val selected = if (isScrubbing) activeIndex else lastSelectedIndex
        if (progress > 0.02f && selected in 0 until count) {
            val r = bubbleRadius * progress
            val peakY = topOffset + (selected + 0.5f) * slotHeight
            val bubbleX = anchorX + bulgeSign * (maxBulge + bubbleGap) * progress
            bubblePaint.alpha = (255 * progress).toInt().coerceIn(0, 255)
            canvas.drawCircle(bubbleX, peakY, r, bubblePaint)

            bubbleTextPaint.textSize = bubbleTextSize * progress
            bubbleTextPaint.alpha = bubblePaint.alpha
            val baselineY = peakY - (bubbleTextPaint.descent() + bubbleTextPaint.ascent()) * 0.5f
            letterBuf[0] = sections[selected].letter
            canvas.drawText(letterBuf, 0, 1, bubbleX, baselineY, bubbleTextPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (sections.isEmpty() || slotHeight <= 0f) return false
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        val insideStrip = if (rtl) event.x <= stripHitWidth else event.x >= width - stripHitWidth

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!insideStrip) return false
                isScrubbing = true
                parent?.requestDisallowInterceptTouchEvent(true)
                onScrubStart?.invoke()
                fingerY = event.y.coerceIn(topOffset, topOffset + slotHeight * sections.size)
                animateWave(1f, 240L)
                selectLetterAt(fingerY)
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (!isScrubbing) return false
                fingerY = event.y.coerceIn(topOffset, topOffset + slotHeight * sections.size)
                selectLetterAt(fingerY)
                postInvalidateOnAnimation()
                return true
            }

            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL -> {
                if (!isScrubbing) return false
                val picked = sections.getOrNull(lastSelectedIndex)
                isScrubbing = false
                activeIndex = -1
                onScrubEnd?.invoke(picked)
                animateWave(0f, 190L)
                return true
            }
        }
        return false
    }

    private fun selectLetterAt(y: Float) {
        val raw = ((y - topOffset) / slotHeight).toInt()
        val index = raw.coerceIn(0, sections.lastIndex)
        if (index == activeIndex) return
        activeIndex = index
        lastSelectedIndex = index
        performHapticFeedback(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1)
                HapticFeedbackConstants.TEXT_HANDLE_MOVE
            else
                HapticFeedbackConstants.CLOCK_TICK
        )
        onSectionSelected?.invoke(sections[index])
    }

    private fun animateWave(target: Float, durationMs: Long) {
        waveAnimator?.cancel()
        if (!animateMotion) {
            waveProgress = target
            invalidate()
            return
        }
        waveAnimator = ValueAnimator.ofFloat(waveProgress, target).apply {
            duration = durationMs
            interpolator = DecelerateInterpolator(2.0f)
            addUpdateListener {
                waveProgress = it.animatedValue as Float
                postInvalidateOnAnimation()
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        waveAnimator?.cancel()
        waveAnimator = null
        super.onDetachedFromWindow()
    }
}
