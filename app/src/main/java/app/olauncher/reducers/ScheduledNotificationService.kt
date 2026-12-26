// Portions adapted from curbox-android (GPL-3.0-or-later) for offline use in MonoLauncher.
package app.olauncher.reducers

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import app.olauncher.R

/**
 * Holds distracting notifications via system snoozeNotification until the next digest time.
 * Zero notification contents are read or saved.
 */
class ScheduledNotificationService : NotificationListenerService() {
    companion object {
        private const val CHANNEL_ID = "mono_digest"
        private const val DIGEST_NOTIF_ID = 7105
        private const val RELEASE_WINDOW_MS = 2 * 60_000L
    }

    private val handler = Handler(Looper.getMainLooper())
    private var heldCount = 0
    private var pingAtMs = 0L

    private val pingRunnable = Runnable {
        pingIfDue(System.currentTimeMillis())
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?, rankingMap: RankingMap?) {
        val notifSbn = sbn ?: return
        runCatching {
            val now = System.currentTimeMillis()
            pingIfDue(now)
            val cfg = ReducerStore.get(applicationContext).scheduledNotifs
            if (!cfg.enabled || !shouldHold(notifSbn, rankingMap, cfg)) return

            val last = ScheduleMatcher.lastDeliveryAtMs(now, cfg.deliveryMinutes)
            if (last != null && now - last < RELEASE_WINDOW_MS) return
            val next = ScheduleMatcher.nextDeliveryAtMs(now, cfg.deliveryMinutes) ?: return
            val delay = next - now
            if (delay <= 0L) return

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                snoozeNotification(notifSbn.key, delay)
                val isGroupSummary = (notifSbn.notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0
                if (!isGroupSummary) heldCount++
                schedulePing(next, now)
            }
        }
    }

    private fun shouldHold(
        sbn: StatusBarNotification,
        rankingMap: RankingMap?,
        cfg: ScheduledNotifsConfig,
    ): Boolean {
        if (sbn.packageName == packageName || sbn.packageName in cfg.allowedPackages) return false
        if (sbn.isOngoing || !sbn.isClearable) return false
        val n = sbn.notification ?: return false
        if (n.fullScreenIntent != null) return false
        if (n.category == Notification.CATEGORY_CALL || n.category == Notification.CATEGORY_ALARM) return false
        if (cfg.allowPriorityConversations && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && rankingMap != null) {
            val ranking = Ranking()
            if (rankingMap.getRanking(sbn.key, ranking) && ranking.channel?.isImportantConversation == true) {
                return false
            }
        }
        return true
    }

    private fun schedulePing(atMs: Long, now: Long) {
        if (atMs == pingAtMs) return
        pingAtMs = atMs
        handler.removeCallbacks(pingRunnable)
        handler.postDelayed(pingRunnable, (atMs - now).coerceAtLeast(1_000L))
    }

    private fun pingIfDue(now: Long) {
        if (pingAtMs == 0L || now < pingAtMs) return
        val count = heldCount
        heldCount = 0
        pingAtMs = 0L
        if (count <= 0 || !ReducerPermissions.isGranted(applicationContext, ReducerKey.NOTIFICATIONS)) return

        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Notification digest", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val notif = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_settings_home)
            .setContentTitle(getString(R.string.digest_ready_title))
            .setContentText("$count notification${if (count == 1) "" else "s"} delivered")
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(DIGEST_NOTIF_ID, notif) }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
