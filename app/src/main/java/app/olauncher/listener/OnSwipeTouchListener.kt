package app.olauncher.listener

import android.content.Context
import android.view.GestureDetector
import android.view.GestureDetector.SimpleOnGestureListener
import android.view.MotionEvent
import android.view.View
import android.view.View.OnTouchListener
import android.view.ViewConfiguration
import kotlin.math.abs

/*
Swipe, double tap and long press touch listener for a view
Source: https://www.tutorialspoint.com/how-to-handle-swipe-gestures-in-kotlin
*/

internal open class OnSwipeTouchListener(c: Context?) : OnTouchListener {

    private val density = c?.resources?.displayMetrics?.density ?: 1f
    private val config = c?.let { ViewConfiguration.get(it) }
    private val swipeThreshold = maxOf((config?.scaledTouchSlop ?: 8) * 2, (40 * density).toInt())
    private val dragThreshold = maxOf((config?.scaledTouchSlop ?: 8) * 4, (72 * density).toInt())
    private val swipeVelocityThreshold = (config?.scaledMinimumFlingVelocity ?: 50) * 2
    private val gestureDetector = GestureDetector(c, GestureListener())

    private var startX = 0f
    private var startY = 0f
    private var gestureHandled = false
    private var longPressed = false
    private var multiTouch = false

    override fun onTouch(view: View, motionEvent: MotionEvent): Boolean {
        when (motionEvent.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startX = motionEvent.x
                startY = motionEvent.y
                gestureHandled = false
                longPressed = false
                multiTouch = false
            }

            MotionEvent.ACTION_POINTER_DOWN -> multiTouch = true

            MotionEvent.ACTION_CANCEL -> {
                gestureHandled = true
                return gestureDetector.onTouchEvent(motionEvent)
            }
        }
        val handled = gestureDetector.onTouchEvent(motionEvent)
        if (motionEvent.actionMasked == MotionEvent.ACTION_UP && !multiTouch && !longPressed && !gestureHandled) {
            if (dispatchSwipe(motionEvent.x - startX, motionEvent.y - startY, dragThreshold)) {
                gestureHandled = true
                return true
            }
        }
        return handled
    }

    private fun dispatchSwipe(diffX: Float, diffY: Float, threshold: Int): Boolean {
        if (abs(diffX) > abs(diffY)) {
            if (abs(diffX) <= threshold) return false
            if (diffX > 0) onSwipeRight() else onSwipeLeft()
            return true
        }
        if (abs(diffY) <= threshold) return false
        if (diffY < 0) onSwipeUp() else onSwipeDown()
        return true
    }

    private inner class GestureListener : SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            if (multiTouch || longPressed || gestureHandled) return false
            onClick()
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (multiTouch || longPressed || gestureHandled) return false
            onDoubleClick()
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            if (multiTouch || gestureHandled) return
            longPressed = true
            onLongClick()
        }

        override fun onFling(
            event1: MotionEvent?,
            event2: MotionEvent,
            velocityX: Float,
            velocityY: Float,
        ): Boolean {
            if (multiTouch || longPressed || gestureHandled) return false
            val diffX = event2.x - (event1?.x ?: startX)
            val diffY = event2.y - (event1?.y ?: startY)
            val hasVelocity = if (abs(diffX) > abs(diffY)) {
                abs(velocityX) > swipeVelocityThreshold
            } else {
                abs(velocityY) > swipeVelocityThreshold
            }
            if (!hasVelocity) return false
            return dispatchSwipe(diffX, diffY, swipeThreshold).also {
                if (it) gestureHandled = true
            }
        }
    }

    open fun onSwipeRight() {}
    open fun onSwipeLeft() {}
    open fun onSwipeUp() {}
    open fun onSwipeDown() {}
    open fun onLongClick() {}
    open fun onDoubleClick() {}
    open fun onClick() {}
}
