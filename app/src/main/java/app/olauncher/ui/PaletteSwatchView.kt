package app.olauncher.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

/**
 * Rounded-square palette preview icon box divided into equal color segments:
 * 2 colors -> 2 vertical halves, 3 colors -> 3 vertical bands, 4 colors -> 2x2 grid.
 */
class PaletteSwatchView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    var colors: List<Int> = emptyList()
        set(value) {
            field = value
            invalidate()
        }
    var strokeColor: Int = Color.argb(48, 128, 128, 128)
        set(value) {
            field = value
            borderPaint.color = value
            invalidate()
        }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * resources.displayMetrics.density
        color = strokeColor
    }
    private val clipPath = Path()
    private val rect = RectF()
    private val cornerRadius = 10f * resources.displayMetrics.density

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rect.set(0f, 0f, w.toFloat(), h.toFloat())
        clipPath.reset()
        clipPath.addRoundRect(rect, cornerRadius, cornerRadius, Path.Direction.CW)
    }

    override fun onDraw(canvas: Canvas) {
        val list = colors
        if (list.isEmpty() || width <= 0 || height <= 0) return
        val w = width.toFloat()
        val h = height.toFloat()

        canvas.save()
        canvas.clipPath(clipPath)
        when (list.size) {
            1 -> {
                fillPaint.color = list[0]
                canvas.drawRect(0f, 0f, w, h, fillPaint)
            }
            2 -> {
                fillPaint.color = list[0]
                canvas.drawRect(0f, 0f, w * 0.5f, h, fillPaint)
                fillPaint.color = list[1]
                canvas.drawRect(w * 0.5f, 0f, w, h, fillPaint)
            }
            3 -> {
                val third = w / 3f
                fillPaint.color = list[0]
                canvas.drawRect(0f, 0f, third, h, fillPaint)
                fillPaint.color = list[1]
                canvas.drawRect(third, 0f, third * 2f, h, fillPaint)
                fillPaint.color = list[2]
                canvas.drawRect(third * 2f, 0f, w, h, fillPaint)
            }
            else -> {
                val hw = w * 0.5f
                val hh = h * 0.5f
                fillPaint.color = list[0]
                canvas.drawRect(0f, 0f, hw, hh, fillPaint)
                fillPaint.color = list[1]
                canvas.drawRect(hw, 0f, w, hh, fillPaint)
                fillPaint.color = list[2]
                canvas.drawRect(0f, hh, hw, h, fillPaint)
                fillPaint.color = list[3]
                canvas.drawRect(hw, hh, w, h, fillPaint)
            }
        }
        canvas.restore()

        val inset = borderPaint.strokeWidth * 0.5f
        rect.set(inset, inset, w - inset, h - inset)
        canvas.drawRoundRect(rect, cornerRadius, cornerRadius, borderPaint)
    }
}

