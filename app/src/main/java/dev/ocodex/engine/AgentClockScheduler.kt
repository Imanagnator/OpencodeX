package dev.ocodex.engine

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import dev.ocodex.MainActivity

data class AgentClockPermissions(
    val exactAlarmGranted: Boolean = true,
    val fullScreenIntentGranted: Boolean = true,
    val batteryUnrestricted: Boolean = false,
    val overlayGranted: Boolean = false,
    val notificationsGranted: Boolean = true,
)

/**
 * Schedules and cancels real Android Alarm Clock wake-ups (`setAlarmClock`)
 * so OpencodeX wakes accurately out of Doze mode even after a full app exit,
 * plus inspects and opens Android permission screens for reliable background
 * and lock-screen operation.
 */
object AgentClockScheduler {
  const val ACTION_FIRE_CLOCK = "dev.ocodex.ACTION_AGENT_CLOCK_FIRE"
  const val ACTION_DISMISS_ALARM = "dev.ocodex.ACTION_AGENT_CLOCK_DISMISS"
  const val EXTRA_CLOCK_ID = "extra_agent_clock_id"
  const val EXTRA_WAKE_FROM_CLOCK = "extra_wake_from_agent_clock"

  fun inspectPermissions(context: Context): AgentClockPermissions {
    val app = context.applicationContext
    val am = app.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
    val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
    val pm = app.getSystemService(Context.POWER_SERVICE) as? PowerManager

    val exactAlarm =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
          runCatching { am?.canScheduleExactAlarms() == true }.getOrDefault(false)
        } else {
          true
        }
    val fullScreen =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
          runCatching { nm?.canUseFullScreenIntent() == true }.getOrDefault(false)
        } else {
          true
        }
    val batteryUnrestricted =
        runCatching { pm?.isIgnoringBatteryOptimizations(app.packageName) == true }.getOrDefault(false)
    val overlay =
        runCatching { Settings.canDrawOverlays(app) }.getOrDefault(false)
    val notifications =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
          ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) ==
              PackageManager.PERMISSION_GRANTED
        } else {
          true
        }

    return AgentClockPermissions(
        exactAlarmGranted = exactAlarm,
        fullScreenIntentGranted = fullScreen,
        batteryUnrestricted = batteryUnrestricted,
        overlayGranted = overlay,
        notificationsGranted = notifications,
    )
  }

  /**
   * Schedules an exact alarm clock when [item.triggerAtMs] is in the future.
   * Returns `true` if scheduled with exact AlarmClock accuracy, `false` if
   * fell back to inexact Doze-exempt alarm (e.g. exact-alarm permission revoked).
   */
  @SuppressLint("MissingPermission")
  fun schedule(context: Context, item: AgentClockItem): Boolean {
    if (item.triggerAtMs <= 0L) return true
    val app = context.applicationContext
    val am = app.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return false
    val firePi = firePendingIntent(app, item.id)
    val showPi = showActivityPendingIntent(app, item.id)
    val triggerAt = maxOf(item.triggerAtMs, System.currentTimeMillis() + 5_000L)

    val canExact = inspectPermissions(app).exactAlarmGranted
    return try {
      if (canExact) {
        am.setAlarmClock(AlarmManager.AlarmClockInfo(triggerAt, showPi), firePi)
        true
      } else {
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, firePi)
        false
      }
    } catch (_: SecurityException) {
      am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, firePi)
      false
    }
  }

  fun cancel(context: Context, clockId: String) {
    val app = context.applicationContext
    val am = app.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
    runCatching { am.cancel(firePendingIntent(app, clockId)) }
  }

  fun rescheduleAll(context: Context): Int {
    val app = context.applicationContext
    val now = System.currentTimeMillis()
    val store = AgentClockStore(app)
    var count = 0
    store.loadAll().forEach { item ->
      if (item.status == AgentClockStatus.SCHEDULED && item.triggerAtMs > 0L) {
        if (item.triggerAtMs > now - 60_000L) {
          schedule(app, item)
          count++
        } else {
          store.updateStatus(item.id, AgentClockStatus.FAILED, "Missed while device was powered off")
        }
      }
    }
    return count
  }

  fun firePendingIntent(context: Context, clockId: String): PendingIntent {
    val intent =
        Intent(context, AgentClockReceiver::class.java).apply {
          action = ACTION_FIRE_CLOCK
          putExtra(EXTRA_CLOCK_ID, clockId)
        }
    return PendingIntent.getBroadcast(
        context,
        requestCodeFor(clockId),
        intent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
  }

  fun showActivityPendingIntent(context: Context, clockId: String): PendingIntent {
    val intent =
        Intent(context, MainActivity::class.java).apply {
          flags =
              Intent.FLAG_ACTIVITY_NEW_TASK or
                  Intent.FLAG_ACTIVITY_SINGLE_TOP or
                  Intent.FLAG_ACTIVITY_CLEAR_TOP
          putExtra(EXTRA_CLOCK_ID, clockId)
          putExtra(EXTRA_WAKE_FROM_CLOCK, true)
        }
    return PendingIntent.getActivity(
        context,
        requestCodeFor(clockId) + 10_000,
        intent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
  }

  fun requestCodeFor(clockId: String): Int = (clockId.hashCode() and 0x0FFF) + 3000

  // ── One-tap Android Settings intent helpers ──

  @SuppressLint("BatteryLife")
  fun batteryOptimizationIntent(context: Context): Intent =
      Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
        data = Uri.parse("package:${context.packageName}")
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }

  fun exactAlarmSettingsIntent(context: Context): Intent =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
          data = Uri.parse("package:${context.packageName}")
          addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
      } else {
        appDetailsIntent(context)
      }

  fun fullScreenIntentSettingsIntent(context: Context): Intent =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT).apply {
          data = Uri.parse("package:${context.packageName}")
          addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
      } else {
        appDetailsIntent(context)
      }

  fun overlayPermissionIntent(context: Context): Intent =
      Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION).apply {
        data = Uri.parse("package:${context.packageName}")
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }

  fun notificationSettingsIntent(context: Context): Intent =
      Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }

  fun appDetailsIntent(context: Context): Intent =
      Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
        data = Uri.parse("package:${context.packageName}")
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }
}
