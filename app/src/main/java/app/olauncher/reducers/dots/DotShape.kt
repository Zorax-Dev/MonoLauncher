// Adapted from curbox-android (GPL-3.0-or-later) for offline use in MonoLauncher.
package app.olauncher.reducers.dots

import kotlin.math.abs
import kotlin.math.max

/**
 * Braille ASCII dot shape sorted along a Hilbert space-filling curve.
 */
internal class DotShape private constructor(
    val xs: FloatArray,
    val ys: FloatArray,
    val width: Float,
    val height: Float,
) {
    val count get() = xs.size

    private class Builder(val width: Float, val height: Float) {
        private val dots = ArrayList<FloatArray>()

        fun add(x: Float, y: Float) {
            dots += floatArrayOf(x, y)
        }

        fun build(): DotShape {
            val minX = dots.minOf { it[0] }
            val minY = dots.minOf { it[1] }
            val span = max(1f, max(dots.maxOf { it[0] } - minX, dots.maxOf { it[1] } - minY))
            val sorted = dots.sortedBy {
                curveIndex(
                    ((it[0] - minX) / span * (CURVE_SIZE - 1)).toInt(),
                    ((it[1] - minY) / span * (CURVE_SIZE - 1)).toInt()
                )
            }
            return DotShape(
                FloatArray(sorted.size) { sorted[it][0] },
                FloatArray(sorted.size) { sorted[it][1] },
                width,
                height,
            )
        }

        private fun curveIndex(startX: Int, startY: Int): Int {
            var x = startX
            var y = startY
            var index = 0
            var step = CURVE_SIZE / 2
            while (step > 0) {
                val right = if (x and step > 0) 1 else 0
                val down = if (y and step > 0) 1 else 0
                index += step * step * ((3 * right) xor down)
                if (down == 0) {
                    if (right == 1) {
                        x = CURVE_SIZE - 1 - x
                        y = CURVE_SIZE - 1 - y
                    }
                    val swap = x
                    x = y
                    y = swap
                }
                step /= 2
            }
            return index
        }
    }

    companion object {
        private const val CURVE_SIZE = 256
        private val BRAILLE_X = intArrayOf(0, 0, 0, 1, 1, 1, 0, 1)
        private val BRAILLE_Y = intArrayOf(0, 1, 2, 0, 1, 2, 3, 3)

        fun fromBraille(art: String): DotShape {
            val xs = ArrayList<Int>()
            val ys = ArrayList<Int>()
            art.lines().forEachIndexed { row, line ->
                line.forEachIndexed { column, char ->
                    val bits = char.code - 0x2800
                    if (bits in 1..255) {
                        for (bit in 0 until 8) {
                            if ((bits shr bit) and 1 == 1) {
                                xs += column * 2 + BRAILLE_X[bit]
                                ys += row * 4 + BRAILLE_Y[bit]
                            }
                        }
                    }
                }
            }
            if (xs.isEmpty()) {
                xs += 0
                ys += 0
            }
            val left = xs.min()
            val top = ys.min()
            val builder = Builder((xs.max() - left + 1).toFloat(), (ys.max() - top + 1).toFloat())
            for (i in xs.indices) {
                builder.add((xs[i] - left).toFloat(), (ys[i] - top).toFloat())
            }
            return builder.build()
        }

        fun bouquet(art: String): DotShape = fromBraille(art.replace(" ", ""))
    }
}

