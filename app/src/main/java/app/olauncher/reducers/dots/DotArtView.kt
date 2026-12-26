// Adapted from curbox-android (GPL-3.0-or-later) for offline use in MonoLauncher.
package app.olauncher.reducers.dots

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import androidx.core.graphics.ColorUtils
import app.olauncher.R
import app.olauncher.helper.getColorFromAttr
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Interactive living halftone dot-art backdrop matching Curbox's Usage tab.
 * Reacts to touches with spring displacement + expanding ripple waves + shade glow.
 */
class DotArtView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    class Loaded internal constructor(internal val picture: DotPicture, internal val mesh: DotMesh) {
        val count = picture.count
        val offX = FloatArray(count)
        val offY = FloatArray(count)
        val speedX = FloatArray(count)
        val speedY = FloatArray(count)
        val heat = FloatArray(count)
        val wait = FloatArray(count)
        val shown = FloatArray(count)
        val quirk = Random(7).let { r -> FloatArray(count) { r.nextFloat() } }
    }

    private class Wave(val x: Float, val y: Float, var radius: Float = 0f)

    private val density = resources.displayMetrics.density
    private var loaded: Loaded? = null
    private var time = 0f
    private var lastFrameNanos = 0L
    private var isDisturbed = false
    private var plannedWait = 0f
    private var touching = false
    private var touchX = 0f
    private var touchY = 0f
    private val waves = ArrayList<Wave>()
    private val visiblePart = Rect()

    private val scrollListener = ViewTreeObserver.OnScrollChangedListener {
        if (lastFrameNanos == 0L && isInSight()) invalidate()
    }

    private val shades: IntArray = run {
        val ink = app.olauncher.reducers.MonoUi.fg(context)
        val muted = app.olauncher.reducers.MonoUi.fgMuted(context)
        IntArray(SHADES) { ColorUtils.blendARGB(muted, ink, it / (SHADES - 1f)) and 0xFFFFFF }
    }

    private val motion = DotMotion(context)
    private val canMove get() = motion.isOn

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun setMotion(choice: Boolean?) {
        motion.choice = choice
        invalidate()
    }

    private fun scale() = min(width / DotPicture.WIDTH, height / DotPicture.HEIGHT * MAX_STRETCH).coerceAtLeast(0.01f)
    private fun left() = (width - DotPicture.WIDTH * scale()) / 2f

    /** Prepare a picture off the main thread, then pass to [show]. */
    fun load(art: DotArt): Loaded {
        val picture = art.load(context)
        return Loaded(picture, DotMesh(picture.count, picture.dotSize * density * 1.5f))
    }

    fun show(next: Loaded) {
        loaded = next
        time = 0f
        lastFrameNanos = 0L
        motion.restartWatch()
        waves.clear()
        val picture = next.picture
        picture.pose(0f)
        if (canMove) {
            for (i in 0 until next.count) {
                next.offX[i] = picture.startX(i) - picture.x[i]
                next.offY[i] = picture.startY(i) - picture.y[i]
                next.speedX[i] = next.offY[i] * 2f
                next.speedY[i] = -next.offX[i] * 2f
                next.heat[i] = next.quirk[i]
                next.wait[i] = picture.startDelay(i) + next.quirk[i] * 0.15f
                next.shown[i] = 0f
            }
            isDisturbed = true
        } else {
            next.shown.fill(1f)
        }
        invalidate()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (loaded == null || !canMove) return false
        if (event.actionMasked == MotionEvent.ACTION_DOWN) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        react(event, event.x, event.y)
        return true
    }

    @SuppressLint("ClickableViewAccessibility")
    fun alsoFollowTouchesOn(front: View) {
        val frontAt = IntArray(2)
        val artAt = IntArray(2)
        front.setOnTouchListener { _, event ->
            front.getLocationInWindow(frontAt)
            getLocationInWindow(artAt)
            react(event, frontAt[0] - artAt[0] + event.x, frontAt[1] - artAt[1] + event.y)
            false
        }
    }

    private fun react(event: MotionEvent, atX: Float, atY: Float) {
        if (loaded == null || !canMove) return
        touchX = (atX - left()) / scale()
        touchY = atY / scale()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touching = true
                if (waves.size >= MAX_WAVES) waves.removeAt(0)
                waves += Wave(touchX, touchY)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> touching = false
        }
        isDisturbed = true
        postInvalidateOnAnimation()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnScrollChangedListener(scrollListener)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnScrollChangedListener(scrollListener)
        super.onDetachedFromWindow()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        lastFrameNanos = 0L
        motion.restartWatch()
        if (isVisible) invalidate()
    }

    private fun isInSight() = isShown && getLocalVisibleRect(visiblePart)

    override fun onDraw(canvas: Canvas) {
        val current = loaded ?: return
        if (width <= 0 || height <= 0) return
        if (canMove) {
            val now = System.nanoTime()
            val elapsed = if (lastFrameNanos == 0L) 1f / 60f else (now - lastFrameNanos) / 1e9f
            if (lastFrameNanos != 0L) motion.onFrame(elapsed, plannedWait)
            val dt = min(elapsed, MAX_FRAME_SECONDS)
            time += dt
            current.picture.pose(time)
            if (isDisturbed) {
                step(current, dt / 2f)
                step(current, dt / 2f)
            }
            if (isInSight()) {
                lastFrameNanos = now
                plannedWait = if (isDisturbed) 0f else IDLE_FRAME_MS / 1000f
                if (isDisturbed) postInvalidateOnAnimation() else postInvalidateDelayed(IDLE_FRAME_MS)
            } else {
                lastFrameNanos = 0L
            }
        } else {
            settle(current)
        }
        drawDots(canvas, current)
    }

    private fun settle(current: Loaded) {
        current.offX.fill(0f)
        current.offY.fill(0f)
        current.speedX.fill(0f)
        current.speedY.fill(0f)
        current.heat.fill(0f)
        current.wait.fill(0f)
        current.shown.fill(1f)
        waves.clear()
        touching = false
        isDisturbed = false
        lastFrameNanos = 0L
    }

    private fun step(current: Loaded, dt: Float) {
        for (w in waves.indices) waves[w].radius += WAVE_SPEED * dt
        waves.removeAll { it.radius > DotPicture.HEIGHT * 1.2f }
        val picture = current.picture
        val cooling = exp(-2.6f * dt)
        val appearing = min(1f, dt * 5f)
        var unrest = 0f
        for (i in 0 until current.count) {
            if (current.wait[i] > 0f) {
                current.wait[i] -= dt
                unrest = 1f
                continue
            }
            current.shown[i] += (1f - current.shown[i]) * appearing
            current.heat[i] *= cooling
            val pull = 7f + 4f * current.quirk[i]
            var fx = -current.offX[i] * pull * pull - current.speedX[i] * 1.4f * pull
            var fy = -current.offY[i] * pull * pull - current.speedY[i] * 1.4f * pull
            if (touching) {
                val dx = picture.x[i] + current.offX[i] - touchX
                val dy = picture.y[i] + current.offY[i] - touchY
                val sq = dx * dx + dy * dy
                if (sq < TOUCH_RADIUS * TOUCH_RADIUS && sq > 0.01f) {
                    val d = sqrt(sq)
                    val near = 1f - d / TOUCH_RADIUS
                    fx += dx / d * near * TOUCH_FORCE
                    fy += dy / d * near * TOUCH_FORCE
                    current.heat[i] = max(current.heat[i], near * 1.4f)
                }
            }
            for (w in waves.indices) {
                val wave = waves[w]
                val dx = picture.x[i] + current.offX[i] - wave.x
                val dy = picture.y[i] + current.offY[i] - wave.y
                val d = sqrt(dx * dx + dy * dy)
                val off = abs(d - wave.radius)
                if (off < WAVE_BAND && d > 0.1f) {
                    val near = 1f - off / WAVE_BAND
                    fx += dx / d * near * WAVE_FORCE
                    fy += dy / d * near * WAVE_FORCE
                    current.heat[i] = max(current.heat[i], near * 0.7f)
                }
            }
            current.speedX[i] += fx * dt
            current.speedY[i] += fy * dt
            current.offX[i] += current.speedX[i] * dt
            current.offY[i] += current.speedY[i] * dt
            unrest = max(unrest, abs(current.offX[i]) + abs(current.offY[i]) + (abs(current.speedX[i]) + abs(current.speedY[i])) * 0.1f + current.heat[i])
        }
        isDisturbed = touching || waves.isNotEmpty() || unrest > 0.05f
    }

    private fun drawDots(canvas: Canvas, current: Loaded) {
        val picture = current.picture
        val mesh = current.mesh
        val scale = scale()
        val left = left()
        mesh.start(picture.dotSize * scale)
        for (i in 0 until current.count) {
            val ax = picture.x[i] + current.offX[i]
            val ay = picture.y[i] + current.offY[i]
            val edge = min(ay / TOP_FADE, (DotPicture.HEIGHT - ay) / BOTTOM_FADE).coerceIn(0f, 1f)
            val warmth = min(1f, current.heat[i])
            val strength = INK_STRENGTH + (ACCENT_STRENGTH - INK_STRENGTH) * max(picture.tone[i], warmth)
            val opacity = (picture.alpha[i] * current.shown[i] * edge * strength * 255f).toInt()
            if (opacity <= 2) continue
            val shade = picture.tone[i] + (1f - 2f * picture.tone[i]) * warmth
            val color = shades[(shade * (SHADES - 1)).toInt().coerceIn(0, SHADES - 1)]
            mesh.add(left + ax * scale, ay * scale, color or (min(opacity, 255) shl 24))
        }
        mesh.draw(canvas)
    }

    private companion object {
        const val SHADES = 32
        const val INK_STRENGTH = 0.56f
        const val ACCENT_STRENGTH = 0.85f
        const val TOP_FADE = 18f
        const val BOTTOM_FADE = 80f
        const val MAX_STRETCH = 1.25f
        const val MAX_FRAME_SECONDS = 1f / 25f
        const val IDLE_FRAME_MS = 24L
        const val TOUCH_RADIUS = 62f
        const val TOUCH_FORCE = 6500f
        const val WAVE_SPEED = 620f
        const val WAVE_BAND = 36f
        const val WAVE_FORCE = 3200f
        const val MAX_WAVES = 3
    }
}
