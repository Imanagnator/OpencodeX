package dev.ocodex.engine

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import dev.ocodex.BuildConfig
import dev.ocodex.MainActivity
import dev.ocodex.R

/**
 * Foreground service that keeps the local ARM64 `opencode serve` engine alive
 * while the user switches apps or leaves long-running agent tasks running.
 */
class OpenCodeForegroundService : Service() {
  private var wakeLock: PowerManager.WakeLock? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    when (intent?.action) {
      ACTION_STOP -> {
        OpenCodeEngineManager.stopEngine()
        releaseWakeLock()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        return START_NOT_STICKY
      }
      ACTION_RESTART -> {
        ensureNotificationChannel()
        promoteForeground("Restarting OpencodeX engine...")
        acquireWakeLock()
        Thread(
                {
                  OpenCodeEngineManager.stopEngine()
                  val ok = OpenCodeEngineManager.startEngineBlocking(applicationContext)
                  updateNotificationAfterBoot(ok)
                },
                "opencodex-service-restart",
            )
            .start()
        return START_STICKY
      }
      else -> {
        ensureNotificationChannel()
        promoteForeground("Starting Go bridge on 127.0.0.1:${BuildConfig.BRIDGE_PORT}…")
        acquireWakeLock()
        Thread(
                {
                  val ok = OpenCodeEngineManager.startEngineBlocking(applicationContext)
                  updateNotificationAfterBoot(ok)
                },
                "opencodex-service-start",
            )
            .start()
        return START_STICKY
      }
    }
  }

  override fun onDestroy() {
    OpenCodeEngineManager.stopEngine()
    releaseWakeLock()
    super.onDestroy()
  }

  override fun onBind(intent: Intent?): IBinder? = null

  private fun updateNotificationAfterBoot(started: Boolean) {
    if (started) {
      val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
      nm?.notify(
          NOTIFICATION_ID,
          buildNotification("Bridge (:1244) & OpenCode running"),
      )
    } else {
      releaseWakeLock()
      stopForeground(STOP_FOREGROUND_REMOVE)
      stopSelf()
    }
  }

  private fun promoteForeground(statusText: String) {
    val notification = buildNotification(statusText)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      startForeground(
          NOTIFICATION_ID,
          notification,
          ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
      )
    } else {
      startForeground(NOTIFICATION_ID, notification)
    }
  }

  private fun ensureNotificationChannel() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
      val channel =
          NotificationChannel(
                  CHANNEL_ID,
                  getString(R.string.notification_channel_engine),
                  NotificationManager.IMPORTANCE_LOW,
              )
              .apply { description = getString(R.string.notification_channel_engine_desc) }
      nm.createNotificationChannel(channel)
    }
  }

  private fun buildNotification(statusText: String): Notification {
    val openIntent =
        PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
              flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    val stopIntent =
        PendingIntent.getService(
            this,
            1,
            Intent(this, OpenCodeForegroundService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    return NotificationCompat.Builder(this, CHANNEL_ID)
        // v4.2.0: dedicated flat white robot glyph — the full-colour launcher
        // mipmap renders as an unrecognisable blob in the status bar.
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(getString(R.string.app_name))
        .setContentText(statusText)
        .setOngoing(true)
        .setContentIntent(openIntent)
        .addAction(
            android.R.drawable.ic_media_pause,
            getString(R.string.action_stop_engine),
            stopIntent,
        )
        .build()
  }

  private fun acquireWakeLock() {
    if (wakeLock?.isHeld == true) return
    runCatching {
      val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
      wakeLock =
          pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OpencodeX::LocalEngineWakeLock").apply {
            setReferenceCounted(false)
            acquire(6 * 60 * 60 * 1000L)
          }
    }
  }

  private fun releaseWakeLock() {
    runCatching {
      wakeLock?.let { if (it.isHeld) it.release() }
      wakeLock = null
    }
  }

  companion object {
    const val ACTION_START = "dev.ocodex.ACTION_START"
    const val ACTION_STOP = "dev.ocodex.ACTION_STOP"
    const val ACTION_RESTART = "dev.ocodex.ACTION_RESTART"
    private const val CHANNEL_ID = "opencodex_local_engine"
    private const val NOTIFICATION_ID = 1244

    fun start(context: Context) {
      val intent = Intent(context, OpenCodeForegroundService::class.java).setAction(ACTION_START)
      ContextCompat.startForegroundService(context, intent)
    }

    fun restart(context: Context) {
      val intent = Intent(context, OpenCodeForegroundService::class.java).setAction(ACTION_RESTART)
      ContextCompat.startForegroundService(context, intent)
    }

    fun stop(context: Context) {
      val intent = Intent(context, OpenCodeForegroundService::class.java).setAction(ACTION_STOP)
      runCatching { context.startService(intent) }
    }

    /**
     * v4.3.0: removes the engine notification immediately. Used by the Exit
     * button — startService(ACTION_STOP) is async and the app process may end
     * before the service handles it, so the notification is cancelled directly
     * by its fixed ID (cancelling a non-existent notification is a no-op).
     */
    fun cancelNotification(context: Context) {
      val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
      runCatching { nm?.cancel(NOTIFICATION_ID) }
    }
  }
}
