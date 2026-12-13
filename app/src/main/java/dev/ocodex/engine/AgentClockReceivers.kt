package dev.ocodex.engine

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager

/**
 * Receives real AlarmManager wake-ups for scheduled Agent Clocks and hands off
 * immediately to [OpenCodeForegroundService] so the CPU stays awake while the
 * alarm notification / full-screen wake screen and AI prompt run.
 */
class AgentClockReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent?) {
    val action = intent?.action ?: return
    val clockId = intent.getStringExtra(AgentClockScheduler.EXTRA_CLOCK_ID).orEmpty()
    when (action) {
      AgentClockScheduler.ACTION_DISMISS_ALARM -> {
        if (clockId.isNotBlank()) {
          val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
          nm?.cancel(OpenCodeForegroundService.CLOCK_NOTIFICATION_ID_BASE + (AgentClockScheduler.requestCodeFor(clockId) % 500))
        }
      }
      AgentClockScheduler.ACTION_FIRE_CLOCK -> {
        if (clockId.isBlank()) return
        val cfg = RuntimeConfigStore(context).load()
        if (!cfg.agentClockEnabled) return

        val store = AgentClockStore(context)
        val item = store.getById(clockId) ?: return
        if (item.status != AgentClockStatus.SCHEDULED) return

        // Hold a short CPU wake lock across the BroadcastReceiver -> Service handoff
        runCatching {
          val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
          val wl = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OpencodeX::AgentClockFire")
          wl?.acquire(30_000L)
        }

        store.updateStatus(clockId, AgentClockStatus.FIRED, "Alarm triggered — waking OpencodeX")
        OpenCodeForegroundService.wakeForAgentClock(context, clockId)
      }
    }
  }
}

/**
 * Re-schedules pending Agent Clocks after phone reboot, app update, or exact
 * alarm permission grant so Deep Sleep schedules are never lost.
 */
class AgentClockBootReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent?) {
    val cfg = RuntimeConfigStore(context).load()
    if (!cfg.agentClockEnabled) return
    AgentClockScheduler.rescheduleAll(context)
  }
}
