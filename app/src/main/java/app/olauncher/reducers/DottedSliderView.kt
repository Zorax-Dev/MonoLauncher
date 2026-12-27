package app.olauncher.reducers

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import androidx.core.graphics.ColorUtils

/**
 * Curbox-style dotted M3 Expressive slider with a crisp vertical capsule thumb.
 * Zero allocations in onDraw; disallows parent scroll interception while dragging.
 */
class DottedSliderView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    var minValue: Int = 0
    var maxValue: Int = 100
    var stepSize: Int = 1
    var value: Int = 0
        set(v) {
            val clamped = v.coerceIn(minValue, maxValue)
            if (field != clamped) {
                field = clamped
                invalidate()
            }
        }
    var onValueChanged: ((Int) -> Unit)? = null
    var onValueFinalized: ((Int) -> Unit)? = null

    private val activePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val inactivePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dotActivePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dotInactivePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val trackRect = RectF()
    private val thumbRect = RectF()

    private val d = resources.displayMetrics.density
    private val trackH = 14f * d
    private val thumbW = 4.5f * d
    private val thumbH = 34f * d
    private val thumbGap = 7f * d
    private val dotRadius = 1.6f * d
    private val dotSpacing = 9.5f * d

    init {
        refreshTheme()
    }

    fun refreshTheme() {
        val fg = MonoUi.fg(context)
        val card = MonoUi.cardBg(context)
        val dark = MonoUi.isDark(context)
        activePaint.color = fg
        thumbPaint.color = fg
        inactivePaint.color = ColorUtils.blendARGB(card, fg, if (dark) 0.16f else 0.18f)
        dotActivePaint.color = card
        dotInactivePaint.color = ColorUtils.setAlphaComponent(fg, if (dark) 170 else 145)
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desiredH = (44f * d).toInt()
        setMeasuredDimension(
            resolveSize(suggestedMinimumWidth, widthMeasureSpec),
            resolveSize(desiredH, heightMeasureSpec),
        )
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val cy = height * 0.5f
        val padX = thumbW * 0.5f + 2f * d
        val usableW = (w - padX * 2f).coerceAtLeast(1f)
        val range = (maxValue - minValue).coerceAtLeast(1)
        val frac = (value - minValue).toFloat() / range.toFloat()
        val thumbX = padX + usableW * frac
        val top = cy - trackH * 0.5f
        val bottom = cy + trackH * 0.5f
        val r = trackH * 0.5f

        val activeRight = thumbX - thumbGap
        if (activeRight > padX + r) {
            trackRect.set(padX, top, activeRight, bottom)
            canvas.drawRoundRect(trackRect, r, r, activePaint)
            drawDots(canvas, padX + 7f * d, activeRight - 5f * d, cy, dotActivePaint)
        }

        val inactiveLeft = thumbX + thumbGap
        val rightEdge = w - padX
        if (rightEdge > inactiveLeft + r) {
            trackRect.set(inactiveLeft, top, rightEdge, bottom)
            canvas.drawRoundRect(trackRect, r, r, inactivePaint)
            drawDots(canvas, inactiveLeft + 5f * d, rightEdge - 7f * d, cy, dotInactivePaint)
        }

        thumbRect.set(
            thumbX - thumbW * 0.5f,
            cy - thumbH * 0.5f,
            thumbX + thumbW * 0.5f,
            cy + thumbH * 0.5f,
        )
        canvas.drawRoundRect(thumbRect, thumbW * 0.5f, thumbW * 0.5f, thumbPaint)
    }

    private fun drawDots(canvas: Canvas, startX: Float, endX: Float, cy: Float, paint: Paint) {
        var x = startX
        while (x <= endX) {
            canvas.drawCircle(x, cy, dotRadius, paint)
            x += dotSpacing
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val padX = thumbW * 0.5f + 2f * d
        val usableW = (width - padX * 2f).coerceAtLeast(1f)
        val frac = ((event.x - padX) / usableW).coerceIn(0f, 1f)
        val raw = minValue + Math.round(frac * (maxValue - minValue))
        val step = stepSize.coerceAtLeast(1)
        val next = (minValue + Math.round((raw - minValue).toFloat() / step) * step)
            .coerceIn(minValue, maxValue)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                if (next != value) {
                    value = next
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    onValueChanged?.invoke(next)
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (next != value) {
                    value = next
                    if (next % 5 == 0 || next == minValue || next == maxValue) {
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    }
                    onValueChanged?.invoke(next)
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                if (next != value) {
                    value = next
                    onValueChanged?.invoke(next)
                }
                onValueFinalized?.invoke(value)
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}

