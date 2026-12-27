package app.olauncher.helper

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import app.olauncher.R
import app.olauncher.data.Prefs
import app.olauncher.reducers.ReducerEngine

class MyAccessibilityService : AccessibilityService() {
    private var lockLayoutDesc: String = ""

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    override fun onServiceConnected() {
        lockLayoutDesc = getString(R.string.lock_layout_description)
        Prefs(applicationContext).lockModeOn = true
        ReducerEngine.attach(this)
        super.onServiceConnected()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        try {
            if (event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED) {
                val source: AccessibilityNodeInfo? = event.source
                if (source != null) {
                    try {
                        if (source.className == "android.widget.FrameLayout" &&
                            source.contentDescription == lockLayoutDesc &&
                            Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                        ) {
                            performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
                            return
                        }
                    } finally {
                        @Suppress("DEPRECATION")
                        source.recycle()
                    }
                }
            }
            if (ReducerEngine.hasActiveAccessibilityReducer()) {
                ReducerEngine.onAccessibilityEvent(this, event)
            }
        } catch (_: Exception) {
            return
        }
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        ReducerEngine.detach(this)
        super.onDestroy()
    }
}
