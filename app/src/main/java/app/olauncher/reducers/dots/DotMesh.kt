// Adapted from curbox-android (GPL-3.0-or-later) for offline use in MonoLauncher.
package app.olauncher.reducers.dots

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Shader
import android.os.Build

/**
 * Batched renderer for thousands of animated halftone dots.
 * Uses drawVertices squares on Qualcomm (API 29+) and safe round points elsewhere.
 */
internal class DotMesh(count: Int, largestDot: Float) {

    private interface Way {
        fun draw(canvas: Canvas, points: FloatArray, colors: IntArray, visible: Int, dotSize: Float)
    }

    private val points = FloatArray(count * 2)
    private val colors = IntArray(count)
    private val way: Way = if (canDrawSquares) Squares(count, largestDot) else Circles(count)
    private var visible = 0
    private var dotSize = 0f

    init {
        require(count <= MAX_DOTS) { "Too many dots: $count" }
    }

    fun start(dotSize: Float) {
        this.dotSize = dotSize
        visible = 0
    }

    fun add(x: Float, y: Float, color: Int) {
        points[visible * 2] = x
        points[visible * 2 + 1] = y
        colors[visible] = color
        visible++
    }

    fun draw(canvas: Canvas) {
        if (visible > 0) way.draw(canvas, points, colors, visible, dotSize)
    }

    private class Squares(count: Int, largestDot: Float) : Way {
        private val circle = createCircle((largestDot * 1.2f).toInt().coerceAtLeast(6))
        private val corners = FloatArray(count * 12)
        private val circleCorners = FloatArray(count * 12)
        private val cornerColors = IntArray(count * 6)
        private val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
            shader = BitmapShader(circle, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        }

        init {
            val size = circle.width.toFloat()
            for (i in 0 until count) {
                for (corner in 0 until 6) {
                    circleCorners[i * 12 + corner * 2] = CORNER_X[corner] * size
                    circleCorners[i * 12 + corner * 2 + 1] = CORNER_Y[corner] * size
                }
            }
        }

        private fun createCircle(size: Int): Bitmap {
            val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
            Canvas(bitmap).drawCircle(size / 2f, size / 2f, size / 2f - 1f, paint)
            return bitmap
        }

        override fun draw(canvas: Canvas, points: FloatArray, colors: IntArray, visible: Int, dotSize: Float) {
            val half = dotSize / 2f * circle.width / (circle.width - 2f)
            for (i in 0 until visible) {
                val left = points[i * 2] - half
                val top = points[i * 2 + 1] - half
                for (corner in 0 until 6) {
                    corners[i * 12 + corner * 2] = left + CORNER_X[corner] * 2f * half
                    corners[i * 12 + corner * 2 + 1] = top + CORNER_Y[corner] * 2f * half
                }
                cornerColors.fill(colors[i], i * 6, i * 6 + 6)
            }
            canvas.drawVertices(
                Canvas.VertexMode.TRIANGLES, visible * 12, corners, 0, circleCorners, 0,
                cornerColors, 0, null, 0, 0, paint
            )
        }
    }

    private class Circles(count: Int) : Way {
        private val keys = LongArray(count)
        private val sorted = FloatArray(count * 2)
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }

        override fun draw(canvas: Canvas, points: FloatArray, colors: IntArray, visible: Int, dotSize: Float) {
            var shown = 0
            for (i in 0 until visible) {
                val alpha = ((colors[i] ushr 24) + ALPHA_STEP / 2) / ALPHA_STEP * ALPHA_STEP
                if (alpha == 0) continue
                val color = (colors[i] and 0xFFFFFF) or (alpha shl 24)
                keys[shown++] = (color.toLong() shl 32) or i.toLong()
            }
            keys.sort(0, shown)
            paint.strokeWidth = dotSize
            var start = 0
            while (start < shown) {
                val color = (keys[start] ushr 32).toInt()
                var end = start
                while (end < shown && (keys[end] ushr 32).toInt() == color) {
                    val dot = keys[end].toInt()
                    sorted[end * 2] = points[dot * 2]
                    sorted[end * 2 + 1] = points[dot * 2 + 1]
                    end++
                }
                paint.color = color
                canvas.drawPoints(sorted, start * 2, (end - start) * 2, paint)
                start = end
            }
        }
    }

    companion object {
        const val MAX_DOTS = 16384
        private val CORNER_X = intArrayOf(0, 1, 0, 1, 1, 0)
        private val CORNER_Y = intArrayOf(0, 0, 1, 0, 1, 1)
        private const val ALPHA_STEP = 17

        private val canDrawSquares by lazy {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && isQualcomm()
        }

        private fun isQualcomm(): Boolean {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val maker = Build.SOC_MANUFACTURER
                if (maker.equals("QTI", ignoreCase = true) || maker.contains("qualcomm", ignoreCase = true)) return true
            }
            return Build.HARDWARE.equals("qcom", ignoreCase = true)
        }
    }
}

