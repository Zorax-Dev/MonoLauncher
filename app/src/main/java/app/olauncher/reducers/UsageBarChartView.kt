// Adapted from curbox-android's WeeklyBarGraphView (GPL-3.0-or-later).
package app.olauncher.reducers

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.core.graphics.ColorUtils
import app.olauncher.R
import app.olauncher.helper.getColorFromAttr
import app.olauncher.helper.isEinkDisplay
import app.olauncher.helper.isSystemAnimationsDisabled

/**
 * Curbox-style floating monochrome pill bars overlaid directly above DotArtView.
 */
class UsageBarChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    data class Bar(val label: String, val valueMs: Long)

    private var bars: List<Bar> = emptyList()
    private var selectedIndex: Int = -1
    private var onSelect: ((Int) -> Unit)? = null
    private var animProgress: Float = 1f
    private var animator: ValueAnimator? = null

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val selectedBarPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val selectedLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
    }
    private val rect = RectF()

    init {
        isClickable = true
        isFocusable = true
        resolveColors()
    }

    fun setData(data: List<Bar>, selected: Int, animate: Boolean = true) {
        bars = data
        selectedIndex = selected.coerceIn(0, (data.size - 1).coerceAtLeast(0))
        resolveColors()
        animator?.cancel()
        if (animate && !context.isEinkDisplay() && !context.isSystemAnimationsDisabled()) {
            animProgress = 0f
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 320L
                interpolator = DecelerateInterpolator(2.0f)
                addUpdateListener {
                    animProgress = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        } else {
            animProgress = 1f
            invalidate()
        }
    }

    fun setOnBarSelectedListener(listener: (Int) -> Unit) {
        onSelect = listener
    }

    private fun resolveColors() {
        val primary = MonoUi.fg(context)
        val muted = MonoUi.fgMuted(context)
        selectedBarPaint.color = primary
        barPaint.color = ColorUtils.setAlphaComponent(primary, 185)
        val d = resources.displayMetrics.density
        labelPaint.color = muted
        labelPaint.textSize = 11.5f * d
        selectedLabelPaint.color = primary
        selectedLabelPaint.textSize = 11.5f * d
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desired = (156 * resources.displayMetrics.density).toInt()
        setMeasuredDimension(
            resolveSize(suggestedMinimumWidth, widthMeasureSpec),
            resolveSize(desired, heightMeasureSpec)
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (bars.isEmpty()) return
        val d = resources.displayMetrics.density
        val labelH = 26f * d
        val topPad = 14f * d
        val bottom = height - labelH
        val maxH = (bottom - topPad).coerceAtLeast(1f)
        val maxVal = bars.maxOf { it.valueMs }.coerceAtLeast(1L).toFloat()

        val availW = (width - paddingLeft - paddingRight).toFloat()
        val areaW = availW * 0.90f
        val leftOff = paddingLeft + (availW - areaW) / 2f
        val slotW = areaW / bars.size
        val barW = (slotW * 0.34f).coerceAtMost(18f * d)
        val radius = barW / 2f
        val minBarH = 6f * d

        for (i in bars.indices) {
            val cx = leftOff + slotW * i + slotW / 2f
            val left = cx - barW / 2f
            val right = cx + barW / 2f
            val value = bars[i].valueMs
            val targetH = if (value > 0L) (maxH * (value / maxVal)).coerceAtLeast(minBarH) else minBarH
            val h = (targetH * animProgress).coerceAtLeast(minBarH * 0.5f)
            rect.set(left, bottom - h, right, bottom)
            val paint = if (i == selectedIndex) selectedBarPaint else barPaint
            canvas.drawRoundRect(rect, radius, radius, paint)
            canvas.drawText(
                bars[i].label,
                cx,
                height - 6f * d,
                if (i == selectedIndex) selectedLabelPaint else labelPaint
            )
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_UP && bars.isNotEmpty()) {
            val availW = (width - paddingLeft - paddingRight).toFloat().coerceAtLeast(1f)
            val areaW = availW * 0.90f
            val leftOff = paddingLeft + (availW - areaW) / 2f
            val idx = ((event.x - leftOff) / (areaW / bars.size)).toInt().coerceIn(0, bars.lastIndex)
            if (idx != selectedIndex) {
                selectedIndex = idx
                invalidate()
                onSelect?.invoke(idx)
            }
            performClick()
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    override fun onDetachedFromWindow() {
        animator?.cancel()
        super.onDetachedFromWindow()
    }
}
