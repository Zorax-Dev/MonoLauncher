// Adapted from curbox-android (GPL-3.0-or-later) for offline use in MonoLauncher.
package app.olauncher.reducers.dots

import android.app.ActivityManager
import android.content.Context
import androidx.core.content.edit
import app.olauncher.BuildConfig
import app.olauncher.helper.isEinkDisplay
import app.olauncher.helper.isSystemAnimationsDisabled
import kotlin.math.max
import kotlin.math.min

internal class DotMotion(context: Context) {
    private val context = context.applicationContext

    /** Null = auto based on device speed; true = always on; false = still. */
    var choice: Boolean? = null

    val isOn get() =
        !context.isEinkDisplay() && !context.isSystemAnimationsDisabled() && (choice ?: !isTooSlow(context))

    private var warmUp = 0f
    private var watched = 0f
    private var slow = 0f
    private var frames = 0

    fun restartWatch() {
        warmUp = 0f
        watched = 0f
        slow = 0f
        frames = 0
    }

    fun onFrame(seconds: Float, planned: Float = 0f) {
        if (choice != null) return
        val took = min(max(0f, seconds - planned), LONGEST_FRAME)
        if (warmUp < WARM_UP_SECONDS) {
            warmUp += took + planned
            return
        }
        watched += took + planned
        frames++
        if (took > SLOW_FRAME) slow += took + planned
        if (watched < WATCH_SECONDS || frames < MIN_FRAMES) return
        val slowShare = slow / watched
        if (slowShare > TOO_SLOW) reportSlow(context) else if (slowShare < FINE) reportFine(context)
        watched = 0f
        slow = 0f
        frames = 0
    }

    companion object {
        private const val PREFS = "dot_motion"
        private const val KEY_SLOW_RUNS = "slowRuns"
        private const val KEY_VERSION = "version"
        private const val MAX_SLOW_RUNS = 3
        private const val WARM_UP_SECONDS = 0.8f
        private const val WATCH_SECONDS = 2f
        private const val MIN_FRAMES = 10
        private const val SLOW_FRAME = 0.045f
        private const val LONGEST_FRAME = 0.2f
        private const val TOO_SLOW = 0.6f
        private const val FINE = 0.2f

        private var isSlowThisRun = false
        private var isLowMemoryPhone: Boolean? = null
        private var slowRuns: Int? = null

        fun isTooSlow(context: Context) =
            isSlowThisRun || isLowMemoryPhone(context) || slowRuns(context) >= MAX_SLOW_RUNS

        private fun isLowMemoryPhone(context: Context) = isLowMemoryPhone
            ?: (context.getSystemService(ActivityManager::class.java)?.isLowRamDevice == true)
                .also { isLowMemoryPhone = it }

        private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        private fun slowRuns(context: Context) = slowRuns ?: prefs(context).let {
            if (it.getInt(KEY_VERSION, 0) == BuildConfig.VERSION_CODE) it.getInt(KEY_SLOW_RUNS, 0) else 0
        }.also { slowRuns = it }

        private fun reportSlow(context: Context) {
            if (isSlowThisRun) return
            isSlowThisRun = true
            saveSlowRuns(context, slowRuns(context) + 1)
        }

        private fun reportFine(context: Context) {
            if (!isSlowThisRun && slowRuns(context) > 0) saveSlowRuns(context, 0)
        }

        private fun saveSlowRuns(context: Context, runs: Int) {
            slowRuns = runs
            prefs(context).edit {
                putInt(KEY_SLOW_RUNS, runs)
                putInt(KEY_VERSION, BuildConfig.VERSION_CODE)
            }
        }
    }
}

