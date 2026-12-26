package app.olauncher.reducers

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.ActivityCompat
import app.olauncher.R
import app.olauncher.helper.appUsagePermissionGranted
import app.olauncher.helper.isAccessServiceEnabled

enum class ReducerKey(
    val labelRes: Int,
    val titleRes: Int,
    val messageRes: Int,
) {
    ACCESSIBILITY(
        R.string.key_accessibility,
        R.string.perm_accessibility_title,
        R.string.perm_accessibility_msg,
    ),
    USAGE(
        R.string.key_usage,
        R.string.perm_usage_title,
        R.string.perm_usage_msg,
    ),
    OVERLAY(
        R.string.key_overlay,
        R.string.perm_overlay_title,
        R.string.perm_overlay_msg,
    ),
    NOTIFICATIONS(
        R.string.key_notifications,
        R.string.perm_notifications_title,
        R.string.perm_notifications_msg,
    ),
    DND(
        R.string.key_dnd,
        R.string.perm_dnd_title,
        R.string.perm_dnd_msg,
    ),
    NOTIFICATION_LISTENER(
        R.string.key_notif_listener,
        R.string.perm_notif_listener_title,
        R.string.perm_notif_listener_msg,
    ),
}

object ReducerPermissions {
    fun isGranted(context: Context, key: ReducerKey): Boolean = when (key) {
        ReducerKey.ACCESSIBILITY -> isAccessServiceEnabled(context)
        ReducerKey.USAGE -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && context.appUsagePermissionGranted()
        ReducerKey.OVERLAY -> Settings.canDrawOverlays(context)
        ReducerKey.NOTIFICATIONS -> Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ActivityCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ReducerKey.DND -> {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.isNotificationPolicyAccessGranted
        }
        ReducerKey.NOTIFICATION_LISTENER -> {
            val flat = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
                ?: return false
            val target = ComponentName(context, ScheduledNotificationService::class.java)
            flat.split(':').any { ComponentName.unflattenFromString(it) == target }
        }
    }

    fun missingKeys(context: Context, required: Collection<ReducerKey>): List<ReducerKey> =
        required.filter { !isGranted(context, it) }

    fun openPermission(activity: Activity, key: ReducerKey) {
        if (key == ReducerKey.NOTIFICATIONS && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ActivityCompat.requestPermissions(activity, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 4401)
            return
        }
        val intent = when (key) {
            ReducerKey.ACCESSIBILITY -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            ReducerKey.USAGE -> Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
            ReducerKey.OVERLAY -> Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:${activity.packageName}")
            )
            ReducerKey.NOTIFICATIONS -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName)
            }
            ReducerKey.DND -> Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
            ReducerKey.NOTIFICATION_LISTENER -> Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        }
        runCatching { activity.startActivity(intent) }.onFailure {
            runCatching { activity.startActivity(Intent(Settings.ACTION_SETTINGS)) }
        }
    }
}

