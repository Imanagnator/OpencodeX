package dev.ocodex.engine

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import dev.ocodex.BuildConfig
import dev.ocodex.MainActivity
import dev.ocodex.R
import dev.ocodex.opencode.ByoakDirectClient
import dev.ocodex.opencode.HarnessClient
import dev.ocodex.opencode.OpenCodeApiClient
import dev.ocodex.opencode.OpenCodeAssistantPart
import dev.ocodex.opencode.OpenCodeMessage
import dev.ocodex.opencode.OpenCodeModelRef
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/**
 * Foreground service that keeps the local ARM64 bridge/engine alive while the
 * user switches apps, watches Light Sleep local background tasks, and executes
 * Agent Clock alarm wake-ups (full-screen wake when locked + background prompt
 * dispatch when the user is in another app).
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
      ACTION_LIGHT_SLEEP_WATCH -> {
        val label = intent.getStringExtra(EXTRA_STATUS_TEXT).orEmpty().ifBlank { "background task" }
        ensureNotificationChannel()
        promoteForeground("Light Sleep · watching $label")
        acquireWakeLock()
        return START_STICKY
      }
      ACTION_WAKE_AGENT_CLOCK -> {
        val clockId = intent.getStringExtra(AgentClockScheduler.EXTRA_CLOCK_ID).orEmpty()
        val promptOverride = intent.getStringExtra(EXTRA_PROMPT_OVERRIDE)
        ensureNotificationChannel()
        ensureAlarmNotificationChannel()
        promoteForeground("Agent Clock waking up…")
        acquireWakeLock()
        if (clockId.isNotBlank()) {
          Thread(
                  { handleAgentClockWake(clockId, promptOverride) },
                  "opencodex-agent-clock-wake",
              )
              .start()
        } else {
          restoreOrStopAfterEmptyWake()
        }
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

  private fun handleAgentClockWake(clockId: String, promptOverride: String?) {
    val store = AgentClockStore(applicationContext)
    val item = store.getById(clockId)
    if (item == null) {
      restoreOrStopAfterEmptyWake()
      return
    }
    val cfg = RuntimeConfigStore(applicationContext).load()

    // 1. Enqueue wake on the in-process bus so a live or newly opened MainActivity
    // picks it up immediately and dispatches the prompt in the visible chat UI.
    AgentClockWakeBus.enqueueWake(clockId, promptOverride)

    // 2. Fire the alarm-clock notification with full-screen wake intent (wakes the
    // screen over lock screen when locked, or pops a heads-up alert when active).
    val notifId = CLOCK_NOTIFICATION_ID_BASE + (AgentClockScheduler.requestCodeFor(clockId) % 500)
    postAgentClockAlarmNotification(
        item = item,
        notifId = notifId,
        allowFullScreen = cfg.agentClockAllowFullScreen,
        soundEnabled = cfg.agentClockSoundEnabled,
    )

    // 3. If the screen is OFF or optional "Display over other apps" is granted,
    // bring MainActivity to the foreground directly.
    val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
    val screenOff = pm?.isInteractive == false
    val canOverlay = runCatching { Settings.canDrawOverlays(applicationContext) }.getOrDefault(false)
    if (screenOff || canOverlay) {
      val launchIntent =
          Intent(applicationContext, MainActivity::class.java).apply {
            flags =
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(AgentClockScheduler.EXTRA_CLOCK_ID, clockId)
            putExtra(AgentClockScheduler.EXTRA_WAKE_FROM_CLOCK, true)
          }
      runCatching { startActivity(launchIntent) }
    }

    // 4. Give MainActivity ~2.5s to come up and consume the wake event cleanly.
    // If MainActivity is NOT in the foreground (e.g., user is using another app
    // and Android kept the Activity behind the heads-up notification) AND
    // auto-run-in-background is enabled, execute the saved prompt directly here
    // and post a completion notification with the AI's reply!
    try {
      Thread.sleep(2_500L)
    } catch (_: InterruptedException) {
      return
    }
    val stillPending = AgentClockWakeBus.pendingWake.value?.clockId == clockId
    if (!stillPending) {
      return
    }
    if (!cfg.agentClockAutoRunBackground) {
      updateOngoingNotification("Agent Clock ready: ${item.label} (tap notification to run)")
      return
    }

    AgentClockWakeBus.consumeWake(clockId)
    val effectivePrompt = promptOverride?.takeIf { it.isNotBlank() } ?: item.prompt
    updateOngoingNotification("Agent Clock running: ${item.label}")
    val replyResult = runBackgroundWakePrompt(item, cfg, effectivePrompt)
    replyResult.fold(
        onSuccess = { summary ->
          val clean = summary.trim().ifBlank { "Completed wake check." }.take(280)
          store.updateStatus(clockId, AgentClockStatus.COMPLETED, clean)
          postAgentClockResultNotification(item, notifId, clean, isError = false, soundEnabled = cfg.agentClockSoundEnabled)
          if (item.closeAfterWake && cfg.allowAgentAppClose) {
            OpenCodeEngineManager.stopEngine()
            releaseWakeLock()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
          } else {
            updateOngoingNotification("Agent Clock finished: ${item.label}")
          }
        },
        onFailure = { err ->
          val msg = err.message ?: "Wake prompt failed"
          store.updateStatus(clockId, AgentClockStatus.FAILED, msg.take(240))
          postAgentClockResultNotification(item, notifId, msg, isError = true, soundEnabled = cfg.agentClockSoundEnabled)
          updateOngoingNotification("Agent Clock failed: ${item.label}")
        },
    )
  }

  private fun runBackgroundWakePrompt(
      item: AgentClockItem,
      cfg: ProviderConfig,
      prompt: String,
  ): Result<String> = runCatching {
    when (item.targetAgentMode) {
      AgentMode.BYOAK_DIRECT -> {
        val direct =
            RuntimeEnvironment.resolveByoakDirectConfig(applicationContext, cfg, requireModel = true)
                ?: error("BYOAK Direct provider/model is not configured")
        val sb = StringBuilder()
        val msg =
            dev.ocodex.opencode.OpenCodeMessage.UserMessage(
                id = "clock_${item.id}",
                sessionID = "agent-clock",
                text = prompt,
                createdAtMs = System.currentTimeMillis(),
            )
        ByoakDirectClient(direct)
            .streamChat(
                history = listOf(msg),
                onDelta = { sb.append(it) },
            )
            .getOrThrow()
        sb.toString()
      }
      AgentMode.BYOAK_HARNESS -> {
        if (!OpenCodeEngineManager.isEngineAlive()) {
          val ok = OpenCodeEngineManager.startBridgeOnlyBlocking(applicationContext)
          if (!ok) error("Go bridge failed to start for BYOAK wake-up")
        }
        val store = RuntimeConfigStore(applicationContext)
        val profiles = store.readHarnessProfiles()
        val raw =
            profiles.firstOrNull { it.id == item.targetHarnessProfileId }
                ?: profiles.firstOrNull { it.id == store.readActiveHarnessProfileId() }
                ?: profiles.firstOrNull()
                ?: error("No BYOAK harness agent profile configured")
        val resolved = RuntimeEnvironment.resolveHarnessProfile(raw) ?: error("Invalid BYOAK harness profile endpoint")
        val snap = OpenCodeEngineManager.snapshot.value.state as? EngineState.Running
        val url = snap?.url ?: "http://127.0.0.1:${BuildConfig.BRIDGE_PORT}"
        val token = snap?.authToken ?: OpenCodeEngineManager.currentBridgeToken()
        val ws = item.workspacePath.ifBlank { RuntimeEnvironment.harnessWorkspaceDir(applicationContext) }
        val threadStore = HarnessThreadStore(applicationContext)
        val allThreads = threadStore.load().toMutableMap()
        val priorMessages: List<OpenCodeMessage> =
            if (item.sessionTarget == AgentClockSessionTarget.NEW_SESSION) {
              val title = item.newSessionTitle.trim()
              if (title.isNotBlank()) {
                listOf(
                    OpenCodeMessage.LedgerNote(
                        id = "clk_session_${System.currentTimeMillis()}",
                        sessionID = resolved.id,
                        kind = "agent_clock",
                        summary = "Agent Clock session · $title",
                        createdAtMs = System.currentTimeMillis(),
                    ),
                )
              } else {
                emptyList()
              }
            } else {
              allThreads[resolved.id].orEmpty()
            }
        val conv = JSONArray()
        priorMessages.takeLast(24).forEach { msg ->
          when (msg) {
            is OpenCodeMessage.UserMessage -> {
              if (msg.text.isNotBlank()) {
                conv.put(
                    JSONObject()
                        .put("role", "user")
                        .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", msg.text))),
                )
              }
            }
            is OpenCodeMessage.AssistantMessage -> {
              val text =
                  msg.parts
                      .filterIsInstance<OpenCodeAssistantPart.TextPart>()
                      .joinToString("\n\n") { it.text }
              if (text.isNotBlank()) {
                conv.put(
                    JSONObject()
                        .put("role", "assistant")
                        .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", text))),
                )
              }
            }
            is OpenCodeMessage.LedgerNote -> Unit
          }
        }
        val wakeMessageText = "[Agent Clock · ${item.label}]\n$prompt"
        conv.put(
            JSONObject()
                .put("role", "user")
                .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", wakeMessageText))),
        )
        ByoakHarnessLogger.info("Agent Clock background wake running (${item.label}) -> ${resolved.displayName}")
        val startedAt = System.currentTimeMillis()
        val replyText =
            HarnessClient(url, token)
                .run(
                    profile = resolved,
                    conversation = conv,
                    workspaceDir = ws,
                    onEvent = {},
                )
                .getOrThrow()
        val nowMs = System.currentTimeMillis()
        val updatedThread =
            priorMessages +
                OpenCodeMessage.UserMessage(
                    id = "clk_u_${item.id}_$startedAt",
                    sessionID = resolved.id,
                    text = wakeMessageText,
                    createdAtMs = startedAt,
                ) +
                OpenCodeMessage.AssistantMessage(
                    id = "clk_a_${item.id}_$nowMs",
                    sessionID = resolved.id,
                    agentId = resolved.displayName,
                    modelRef = OpenCodeModelRef(providerID = resolved.providerId, id = resolved.model),
                    parts = listOf(OpenCodeAssistantPart.TextPart(ordinal = 0, text = replyText)),
                    createdAtMs = nowMs,
                    completedAtMs = nowMs,
                )
        allThreads[resolved.id] = updatedThread
        threadStore.save(allThreads)
        replyText
      }
      AgentMode.OPENCODE -> {
        if (!OpenCodeEngineManager.isEngineAlive() || OpenCodeEngineManager.isBridgeOnly()) {
          val ok = OpenCodeEngineManager.startEngineBlocking(applicationContext)
          if (!ok) error("Local OpenCode engine failed to start for Agent Clock wake-up")
        }
        val running = OpenCodeEngineManager.snapshot.value.state as? EngineState.Running
        val baseUrl = cfg.remoteServerUrl.trim().ifBlank { running?.url ?: "http://127.0.0.1:${BuildConfig.BRIDGE_PORT}" }
        val token = running?.authToken ?: OpenCodeEngineManager.currentBridgeToken()
        val isLocal = cfg.remoteServerUrl.isBlank()
        val api =
            OpenCodeApiClient(
                baseUrlProvider = { baseUrl },
                authTokenProvider = { token.ifBlank { null } },
                useBridgePrefixProvider = { isLocal },
                basicPasswordProvider = { cfg.remoteServerPassword.ifBlank { null } },
            )
        val ws = item.workspacePath.ifBlank { RuntimeEnvironment.defaultWorkspaceDir(applicationContext).absolutePath }
        runBlocking {
          val sid =
              if (item.sessionTarget == AgentClockSessionTarget.NEW_SESSION) {
                val customTitle = item.newSessionTitle.trim().ifBlank { "Agent Clock · ${item.label.take(36)}" }
                api.createSession(title = customTitle, directory = ws).id
              } else {
                val sessions = runCatching { api.listSessions(ws) }.getOrDefault(emptyList())
                val matched = item.targetSessionId.takeIf { id -> id.isNotBlank() && sessions.any { it.id == id } }
                matched
                    ?: item.targetSessionId.takeIf { it.isNotBlank() }
                    ?: sessions.firstOrNull()?.id
                    ?: api.createSession(title = "Agent Clock · ${item.label.take(36)}", directory = ws).id
              }
          api.sendPrompt(sid, prompt, ws)
          "Prompt dispatched to OpenCode session ($sid)."
        }
      }
    }
  }

  override fun onDestroy() {
    OpenCodeEngineManager.stopEngine()
    releaseWakeLock()
    super.onDestroy()
  }

  override fun onBind(intent: Intent?): IBinder? = null

  private fun restoreOrStopAfterEmptyWake() {
    if (OpenCodeEngineManager.isEngineAlive()) {
      updateOngoingNotification("Bridge (:1244) & OpenCode running")
    } else {
      releaseWakeLock()
      stopForeground(STOP_FOREGROUND_REMOVE)
      stopSelf()
    }
  }

  private fun updateOngoingNotification(text: String) {
    val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
    nm?.notify(NOTIFICATION_ID, buildNotification(text))
  }

  private fun updateNotificationAfterBoot(started: Boolean) {
    if (started) {
      updateOngoingNotification("Bridge (:1244) & OpenCode running")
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

  private fun ensureAlarmNotificationChannel() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
      // Silent channel (DEFAULT): wakes screen / fires full-screen automation without ringing or waking the user.
      val silentChannel =
          NotificationChannel(
                  CLOCK_CHANNEL_SILENT_ID,
                  "Agent Clock (Silent Automation)",
                  NotificationManager.IMPORTANCE_HIGH,
              )
              .apply {
                description = "Silent wake-ups for autonomous AI Agent Clock automation"
                enableVibration(false)
                setSound(null, null)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
              }
      nm.createNotificationChannel(silentChannel)

      // Opt-in audible alarm channel: only used when user enables Agent Clock alarm sound in App Settings.
      val alarmSound =
          RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
              ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
      val audibleChannel =
          NotificationChannel(
                  CLOCK_CHANNEL_AUDIBLE_ID,
                  "Agent Clock Alarms (Sound On)",
                  NotificationManager.IMPORTANCE_HIGH,
              )
              .apply {
                description = "Audible alarm-clock wake-ups when Agent Clock sound is turned on in App Settings"
                enableVibration(true)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                setSound(
                    alarmSound,
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
              }
      nm.createNotificationChannel(audibleChannel)
    }
  }

  private fun postAgentClockAlarmNotification(
      item: AgentClockItem,
      notifId: Int,
      allowFullScreen: Boolean,
      soundEnabled: Boolean,
  ) {
    val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
    val openPi = AgentClockScheduler.showActivityPendingIntent(applicationContext, item.id)
    val dismissPi =
        PendingIntent.getBroadcast(
            applicationContext,
            AgentClockScheduler.requestCodeFor(item.id) + 20_000,
            Intent(applicationContext, AgentClockReceiver::class.java).apply {
              action = AgentClockScheduler.ACTION_DISMISS_ALARM
              putExtra(AgentClockScheduler.EXTRA_CLOCK_ID, item.id)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    val channelId = if (soundEnabled) CLOCK_CHANNEL_AUDIBLE_ID else CLOCK_CHANNEL_SILENT_ID
    val builder =
        NotificationCompat.Builder(this, channelId)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Agent Clock · ${item.label}")
            .setContentText(item.prompt.take(120))
            .setStyle(NotificationCompat.BigTextStyle().bigText(item.prompt.take(400)))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setSilent(!soundEnabled)
            .setAutoCancel(true)
            .setContentIntent(openPi)
            .addAction(android.R.drawable.ic_menu_view, "Open", openPi)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Dismiss", dismissPi)

    if (allowFullScreen) {
      builder.setFullScreenIntent(openPi, true)
    }
    nm.notify(notifId, builder.build())
  }

  private fun postAgentClockResultNotification(
      item: AgentClockItem,
      notifId: Int,
      summary: String,
      isError: Boolean,
      soundEnabled: Boolean,
  ) {
    val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
    val openPi = AgentClockScheduler.showActivityPendingIntent(applicationContext, item.id)
    val channelId = if (soundEnabled) CLOCK_CHANNEL_AUDIBLE_ID else CLOCK_CHANNEL_SILENT_ID
    val builder =
        NotificationCompat.Builder(this, channelId)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(
                if (isError) "Agent Clock failed · ${item.label}"
                else "Agent Clock done · ${item.label}",
            )
            .setContentText(summary.take(140))
            .setStyle(NotificationCompat.BigTextStyle().bigText(summary))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setSilent(!soundEnabled)
            .setAutoCancel(true)
            .setContentIntent(openPi)
    nm.notify(notifId, builder.build())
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
    const val ACTION_WAKE_AGENT_CLOCK = "dev.ocodex.ACTION_WAKE_AGENT_CLOCK"
    const val ACTION_LIGHT_SLEEP_WATCH = "dev.ocodex.ACTION_LIGHT_SLEEP_WATCH"
    const val EXTRA_STATUS_TEXT = "extra_status_text"
    const val EXTRA_PROMPT_OVERRIDE = "extra_prompt_override"
    private const val CHANNEL_ID = "opencodex_local_engine"
    const val CLOCK_CHANNEL_SILENT_ID = "opencodex_agent_clock_silent"
    const val CLOCK_CHANNEL_AUDIBLE_ID = "opencodex_agent_clock_audible"
    private const val NOTIFICATION_ID = 1244
    const val CLOCK_NOTIFICATION_ID_BASE = 2200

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

    fun enterLightSleep(context: Context, label: String) {
      val intent =
          Intent(context, OpenCodeForegroundService::class.java).apply {
            action = ACTION_LIGHT_SLEEP_WATCH
            putExtra(EXTRA_STATUS_TEXT, label)
          }
      ContextCompat.startForegroundService(context, intent)
    }

    fun wakeForAgentClock(context: Context, clockId: String, promptOverride: String? = null) {
      val intent =
          Intent(context, OpenCodeForegroundService::class.java).apply {
            action = ACTION_WAKE_AGENT_CLOCK
            putExtra(AgentClockScheduler.EXTRA_CLOCK_ID, clockId)
            if (!promptOverride.isNullOrBlank()) {
              putExtra(EXTRA_PROMPT_OVERRIDE, promptOverride)
            }
          }
      ContextCompat.startForegroundService(context, intent)
    }

    fun cancelNotification(context: Context) {
      val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
      runCatching { nm?.cancel(NOTIFICATION_ID) }
    }
  }
}
