// Adapted from curbox-android (GPL-3.0-or-later) for offline use in MonoLauncher.
package app.olauncher.reducers.dots

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

internal abstract class DotPicture(val count: Int, val dotSize: Float) {
    val x = FloatArray(count)
    val y = FloatArray(count)
    val alpha = FloatArray(count) { 1f }
    val tone = FloatArray(count)

    abstract fun pose(time: Float)

    open fun startX(i: Int) = CENTER_X + (x[i] - CENTER_X) * 1.3f - (y[i] - CENTER_Y) * 0.8f
    open fun startY(i: Int) = CENTER_Y + (y[i] - CENTER_Y) * 1.3f + (x[i] - CENTER_X) * 0.8f
    open fun startDelay(i: Int) = hypot(x[i] - CENTER_X, y[i] - CENTER_Y) / WIDTH * 0.9f

    companion object {
        const val WIDTH = 360f
        const val HEIGHT = 430f
        const val CENTER_X = 188f
        const val CENTER_Y = 205f
        const val TURN = (2 * PI).toFloat()
        const val DOT_FILL = 0.74f

        fun radians(degrees: Float) = degrees / 360f * TURN
        fun bump(distance: Float, width: Float): Float {
            val d = distance / width
            return if (abs(d) > 3f) 0f else exp(-d * d)
        }
    }
}

internal class GodPicture(private val shape: DotShape) :
    DotPicture(min(shape.count, DotMesh.MAX_DOTS), CELL * DOT_FILL) {
    private val left = (WIDTH - shape.width * CELL) / 2f
    private val wing = FloatArray(count)
    private val ray = BooleanArray(count)
    private val fromHalo = FloatArray(count)

    init {
        for (i in 0 until count) {
            val dx = shape.xs[i] - HALO_X
            val dy = shape.ys[i] - HALO_Y
            wing[i] = ((abs(dx) - 34f) / 80f).coerceIn(0f, 1f).pow(1.4f)
            fromHalo[i] = hypot(dx, dy)
            ray[i] = dy < 0f && dx > -30f && dx < 38f && fromHalo[i] > 22f
        }
    }

    override fun pose(time: Float) {
        val float = sin(time * 0.9f) * 2.2f
        val light = time * 46f % 330f
        for (i in 0 until count) {
            val dx = shape.xs[i] - HALO_X
            var cellX = shape.xs[i]
            var cellY = shape.ys[i]
            val lit = bump(fromHalo[i] - light, 15f)
            if (ray[i]) {
                val stretch = 1f + 0.1f * sin(time * 1.7f + dx * 0.35f)
                cellX = HALO_X + dx * stretch
                cellY = HALO_Y + (cellY - HALO_Y) * stretch
                alpha[i] = 0.8f + 0.2f * sin(time * 2.6f - fromHalo[i] * 0.3f)
                tone[i] = 1f
            } else {
                if (wing[i] > 0f) {
                    val beat = sin(time * 0.9f - wing[i] * 1.3f)
                    cellY -= beat * wing[i] * 8f
                    cellX += (if (dx < 0f) -1f else 1f) * beat * wing[i] * 3f
                }
                val fade = min(1f, (shape.height - shape.ys[i]) / 60f)
                alpha[i] = (0.68f + 0.32f * lit) * fade
                tone[i] = lit
            }
            x[i] = left + cellX * CELL
            y[i] = 8f + cellY * CELL + float
        }
    }

    override fun startX(i: Int) = left + (HALO_X + (shape.xs[i] - HALO_X) * 0.15f) * CELL
    override fun startY(i: Int) = y[i] + wing[i] * 70f
    override fun startDelay(i: Int) = fromHalo[i] * 0.003f

    private companion object {
        const val CELL = 1.56f
        const val HALO_X = 135f
        const val HALO_Y = 58f
    }
}

private class RingDots(radii: List<Float>, spacing: Float, keep: (Float) -> Float, random: Random) {
    val radius: FloatArray
    val angle: FloatArray

    init {
        val rList = ArrayList<Float>()
        val aList = ArrayList<Float>()
        for (ring in radii) {
            val dots = ((2 * PI).toFloat() * ring / spacing).toInt()
            val shift = random.nextFloat() * (2 * PI).toFloat()
            for (dot in 0 until dots) {
                if (random.nextFloat() > keep(ring)) continue
                rList += ring
                aList += shift + dot * (2 * PI).toFloat() / dots
            }
        }
        radius = rList.toFloatArray()
        angle = aList.toFloatArray()
    }

    val count get() = radius.size
}

private class Stars(private val from: Int, private val count: Int, random: Random, isFree: (Float, Float) -> Boolean) {
    private val places = generateSequence {
        floatArrayOf(random.nextFloat() * DotPicture.WIDTH, random.nextFloat() * DotPicture.HEIGHT)
    }.filter { isFree(it[0], it[1]) }.take(count).toList()

    fun pose(picture: DotPicture, time: Float) {
        for (star in 0 until count) {
            val i = from + star
            picture.x[i] = places[star][0]
            picture.y[i] = places[star][1]
            picture.alpha[i] = 0.5f + 0.4f * sin(time * (0.6f + star % 5 * 0.3f) + star * 2.4f)
        }
    }
}

internal class BlackHolePicture private constructor(
    private val disk: RingDots,
    random: Random,
) : DotPicture(disk.count + 480 + 70, 1.3f) {
    constructor() : this(Random(7))
    private constructor(random: Random) : this(
        RingDots(
            radii = (0 until 30).map { 5.6f + (16.5f - 5.6f) * (it / 29f).pow(1.25f) },
            spacing = 0.2f,
            keep = { 0.97f - 0.5f * ((it - 5.6f) / (16.5f - 5.6f)) },
            random = random,
        ),
        random,
    )

    private val speed = FloatArray(disk.count) { 7f * disk.radius[it].pow(-1.5f) }
    private val bend = FloatArray(disk.count) { 1f - 2f / disk.radius[it] }
    private val bendRoot = FloatArray(disk.count) { sqrt(bend[it]) }
    private val photonAngle = FloatArray(480) { it * TURN / 160 }
    private val stars = Stars(disk.count + 480, 70, random) { x, y ->
        hypot(x - CENTER_X, y - CENTER_Y) > 130f
    }

    override fun pose(time: Float) {
        val tilt = radians(81f + 2.5f * sin(time * 0.23f))
        val tiltCos = cos(tilt)
        val tiltSin = sin(tilt)
        val rollCos = cos(radians(-20f))
        val rollSin = sin(radians(-20f))
        for (i in 0 until disk.count) {
            val radius = disk.radius[i]
            val angle = disk.angle[i] + time * speed[i]
            val across = cos(angle)
            val toward = sin(angle)
            val down = toward * tiltCos
            val leaving = 1f - (1f - toward * tiltSin) * bend[i]
            val reach = radius * sqrt(max(0f, 1f - leaving * leaving)) / bendRoot[i]
            val flat = max(0.0001f, sqrt(across * across + down * down))
            val sx = across / flat * reach
            val sy = down / flat * reach
            x[i] = CENTER_X + (sx * rollCos - sy * rollSin) * 10.2f
            y[i] = CENTER_Y + (sx * rollSin + sy * rollCos) * 10.2f
            val beam = 1f / (1f + 0.4f * across * 5.6f / radius)
            val far = (radius - 5.6f) / (16.5f - 5.6f)
            alpha[i] = (beam * beam * (0.85f - 0.5f * far)).coerceIn(0.15f, 1f)
            tone[i] = (1.15f - far * 2f).coerceIn(0f, 1f)
        }
        for (dot in 0 until 480) {
            val i = disk.count + dot
            val angle = photonAngle[dot] + time * 0.25f
            val radius = 5.2f + dot / 160 * 0.19f
            val sx = cos(angle) * radius
            val sy = sin(angle) * radius
            x[i] = CENTER_X + (sx * rollCos - sy * rollSin) * 10.2f
            y[i] = CENTER_Y + (sx * rollSin + sy * rollCos) * 10.2f
            alpha[i] = if (sy > 5.6f * tiltCos * 0.9f && sy < 16.5f * tiltCos) 0f else 0.85f
            tone[i] = 1f
        }
        stars.pose(this, time)
    }
}

internal class GalaxyPicture(shape: DotShape) : DotPicture(shape.count, 1.2f) {
    private val flatX = FloatArray(count)
    private val flatY = FloatArray(count)
    private val fromCore = FloatArray(count)
    private val tiltCos = cos(radians(30f))
    private val tiltSin = sin(radians(30f))

    init {
        for (i in 0 until count) {
            val dx = shape.xs[i] - shape.width * 0.505f
            val dy = shape.ys[i] - shape.height * 0.5f
            flatX[i] = dx * tiltCos + dy * tiltSin
            flatY[i] = (dy * tiltCos - dx * tiltSin) / 0.5f
            fromCore[i] = hypot(flatX[i], flatY[i])
        }
    }

    override fun pose(time: Float) {
        val tc = cos(time * 0.075f)
        val ts = sin(time * 0.075f)
        val squash = 0.5f + 0.05f * sin(time * 0.2f)
        val light = time * 26f % 190f
        for (i in 0 until count) {
            val along = flatX[i] * tc - flatY[i] * ts
            val across = (flatX[i] * ts + flatY[i] * tc) * squash
            x[i] = CENTER_X + (along * tiltCos - across * tiltSin) * 1.65f
            y[i] = CENTER_Y + (along * tiltSin + across * tiltCos) * 1.65f
            val lit = bump(fromCore[i] - light, 12f) * 0.6f
            val core = (1.25f - fromCore[i] / 42f).coerceIn(0f, 1f)
            val twinkle = if (i % 7 == 0) 0.25f * sin(time * 2f + i) else 0f
            alpha[i] = (0.65f + 0.2f * core + lit * 0.3f + twinkle).coerceIn(0f, 1f)
            tone[i] = max(core, lit)
        }
    }
}

internal class SaturnPicture private constructor(
    private val rings: RingDots,
    private val planet: List<FloatArray>,
    random: Random,
) : DotPicture(rings.count + planet.size + 18 + 80, 1.35f) {
    constructor() : this(Random(11))
    private constructor(random: Random) : this(
        RingDots(
            radii = (0..26).map { 1.3f + it * 0.038f }.filter { it !in 1.9f..2.0f },
            spacing = 0.034f,
            keep = { if (it < 1.5f) 0.5f else if (it < 1.9f) 0.9f else 0.65f },
            random = random,
        ),
        createPlanet(),
        random,
    )

    private val speed = FloatArray(rings.count) { 0.42f * rings.radius[it].pow(-1.5f) }
    private val stars = Stars(count - 80, 80, random) { x, y -> hypot(x - CENTER_X, y - CENTER_Y) > 120f }

    override fun pose(time: Float) {
        val tilt = cos(radians(74f + 4f * sin(time * 0.3f)))
        for (i in 0 until rings.count) {
            val angle = rings.angle[i] + time * speed[i]
            val toward = sin(angle)
            val rx = cos(angle) * rings.radius[i]
            val ry = toward * rings.radius[i] * tilt
            put(i, rx, ry)
            val behind = toward < 0f
            alpha[i] = if (behind && rx * rx + ry * ry < 1.02f) 0f else if (behind && rx > 0f && rx < 1.45f) 0.2f else 0.85f
            tone[i] = 1f
        }
        for (dot in planet.indices) {
            val i = rings.count + dot
            val px = planet[dot][0]
            val py = planet[dot][1]
            put(i, px, py)
            val onRing = hypot(px, py / tilt)
            alpha[i] = if (py > 0f && onRing > 1.27f && onRing < 2.32f) 0f else 0.8f
        }
        val mA = time * 0.22f + 0.6f
        val mx = cos(mA) * 2.55f
        val my = sin(mA) * 2.55f * tilt
        for (dot in 0 until 18) {
            val i = rings.count + planet.size + dot
            val ring = sqrt(dot / 18f) * 0.06f
            put(i, mx + cos(dot * 2.4f) * ring, my + sin(dot * 2.4f) * ring)
            alpha[i] = if (sin(mA) < 0f && hypot(mx, my) < 1.05f) 0f else 0.9f
        }
        stars.pose(this, time)
    }

    private fun put(i: Int, ax: Float, ay: Float) {
        val rc = cos(radians(-22f))
        val rs = sin(radians(-22f))
        x[i] = CENTER_X + (ax * rc - ay * rs) * 71f
        y[i] = CENTER_Y + (ax * rs + ay * rc) * 71f
    }

    private companion object {
        val DITHER = intArrayOf(0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5)
        fun createPlanet(): List<FloatArray> {
            val dots = ArrayList<FloatArray>()
            for (r in -37..37) for (c in -37..37) {
                val x = c / 37f
                val y = r / 37f
                val d = 1f - x * x - y * y
                if (d <= 0f) continue
                val light = -0.62f * x - 0.42f * y + 0.66f * sqrt(d)
                val bands = 0.16f * sin(y * 13f + x * x * 2f) + 0.08f * sin(y * 29f + x * x * 4f)
                if (light + bands > DITHER[(r and 3) * 4 + (c and 3)] / 16f + 0.03f) dots += floatArrayOf(x, y)
            }
            return dots
        }
    }
}

internal class FlowerPicture(
    private val shape: DotShape,
    private val cell: Float,
    rootX: Float,
    rootY: Float,
    private val blossoms: Array<FloatArray>,
) : DotPicture(shape.count + 36, cell * DOT_FILL) {
    private val left = CENTER_X + 12f - shape.width * cell / 2f
    private val top = max(4f, CENTER_Y - shape.height * cell / 2f)
    private val rX = left + rootX * shape.width * cell
    private val rY = top + rootY * shape.height * cell
    private val blossom = IntArray(shape.count)
    private val petal = FloatArray(shape.count)

    init {
        for (i in 0 until shape.count) for (b in blossoms.indices) {
            val dist = hypot(shape.xs[i] - blossoms[b][0] * shape.width, shape.ys[i] - blossoms[b][1] * shape.height)
            val w = 1f - ((dist / blossoms[b][2] - 0.75f) / 0.6f).coerceIn(0f, 1f)
            if (w > petal[i]) {
                petal[i] = w
                blossom[i] = b
            }
        }
    }

    override fun pose(time: Float) {
        for (i in 0 until shape.count) {
            var cx = shape.xs[i]
            var cy = shape.ys[i]
            val reach = 1f - cy / shape.height
            if (petal[i] > 0f) {
                val b = blossom[i]
                val dx = cx - blossoms[b][0] * shape.width
                val dy = cy - blossoms[b][1] * shape.height
                val open = 0.075f * petal[i] * sin(time * 1.1f + b * 1.9f - sqrt(dx * dx + dy * dy) * 0.05f)
                cx += dx * open
                cy += dy * open
            }
            val breeze = sin(time * 0.95f - reach * 1.6f) + 0.35f * sin(time * 2.1f - reach * 3f)
            x[i] = left + cx * cell + breeze * reach * sqrt(reach) * 9f
            y[i] = top + cy * cell
            alpha[i] = (0.7f + 0.2f * petal[i]) * min(1f, 0.1f + reach * 7f)
            tone[i] = petal[i]
        }
        for (grain in 0 until 36) {
            val i = shape.count + grain
            val life = (time * 0.09f + grain * 0.618f) % 1f
            val b = grain % blossoms.size
            x[i] = left + blossoms[b][0] * shape.width * cell + sin(grain * 2.4f) * (12f + 95f * life) + sin(time * 0.8f + grain) * 7f
            y[i] = top + blossoms[b][1] * shape.height * cell + cos(grain * 1.7f) * 20f - life * 110f
            alpha[i] = sin(life * TURN / 2f) * 0.9f
            tone[i] = 1f
        }
    }

    override fun startX(i: Int) = rX + (x[i] - rX) * 0.1f
    override fun startY(i: Int) = rY + (y[i] - rY) * 0.15f
    override fun startDelay(i: Int) = max(0f, rY - y[i]) / HEIGHT * 0.7f
}

internal class LotusPicture(private val shape: DotShape) : DotPicture(shape.count * 2, 3.3f * DOT_FILL) {
    private val left = CENTER_X - shape.width * 3.3f / 2f
    private val heartX = shape.width / 2f
    private val heartY = shape.height * 0.75f

    override fun pose(time: Float) {
        val bob = sin(time * 0.9f) * 2.5f
        for (i in 0 until shape.count) {
            val dx = shape.xs[i] - heartX
            val dy = shape.ys[i] - heartY
            val dist = sqrt(dx * dx + dy * dy)
            val open = 1f + 0.065f * sin(time * 0.9f - dist * 0.07f)
            val px = left + (heartX + dx * open) * 3.3f
            val py = 272f - (shape.height - heartY - dy * open) * 3.3f
            x[i] = px
            y[i] = py + bob
            tone[i] = (1.2f - dist / 34f).coerceIn(0f, 1f)
            alpha[i] = 0.85f
            val m = i + shape.count
            val depth = max(0f, 272f - py) * 0.62f
            x[m] = px + sin(depth * 0.16f - time * 1.8f) * (1.5f + depth * 0.06f)
            y[m] = 279f + depth - bob
            tone[m] = tone[i]
            alpha[m] = max(0f, 0.42f - depth * 0.0026f)
        }
    }

    override fun startX(i: Int) = CENTER_X + (x[i] - CENTER_X) * 0.12f
    override fun startY(i: Int) = 272f + (y[i] - 272f) * 0.12f
    override fun startDelay(i: Int) = abs(y[i] - 272f) / HEIGHT * 0.5f
}

internal class JellyfishPicture(private val shape: DotShape) : DotPicture(shape.count + 45, 2.9f * DOT_FILL) {
    private val middle = shape.width / 2f

    override fun pose(time: Float) {
        val beat = time * 1.7f
        val lift = sin(beat - 1.1f) * 11f
        val driftX = CENTER_X + 20f + sin(time * 0.31f) * 16f
        val lean = sin(time * 0.31f + 1.2f) * 0.12f
        for (i in 0 until shape.count) {
            val cx = shape.xs[i] - middle
            val cy = shape.ys[i]
            val tail = max(0f, cy / shape.height - 0.3f) / 0.7f
            val squeeze = 1f - (0.11f + 0.06f * tail) * sin(beat - cy * 0.045f)
            val sway = sin(time * 1.9f - cy * 0.09f + cx * 0.04f) * tail * 5f
            val bx = cx * squeeze + sway
            val by = cy * (1f + 0.04f * sin(beat)) - shape.height / 2f
            x[i] = driftX + (bx - by * lean) * 2.9f
            y[i] = CENTER_Y + (by + bx * lean) * 2.9f - lift
            val glow = bump(cy - time * 34f % 150f, 11f)
            tone[i] = max(1f - tail * 2.5f, glow).coerceIn(0f, 1f)
            alpha[i] = 0.85f - 0.35f * tail * (1f - glow)
        }
        for (speck in 0 until 45) {
            val i = shape.count + speck
            x[i] = speck * 83f % WIDTH + sin(time * 0.6f + speck) * 8f
            y[i] = HEIGHT - ((time * (5f + speck % 4 * 2f) + speck * 61f) % HEIGHT)
            alpha[i] = 0.45f
        }
    }

    override fun startX(i: Int) = CENTER_X + (x[i] - CENTER_X) * 0.5f
    override fun startY(i: Int) = y[i] + 170f
    override fun startDelay(i: Int) = y[i] / HEIGHT * 0.6f
}

