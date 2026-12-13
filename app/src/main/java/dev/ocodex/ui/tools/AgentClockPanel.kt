package dev.ocodex.ui.tools

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ocodex.engine.AgentClockItem
import dev.ocodex.engine.AgentClockSessionTarget
import dev.ocodex.engine.AgentClockStatus
import dev.ocodex.engine.AgentSleepMode
import dev.ocodex.opencode.BackgroundJobInfo
import dev.ocodex.ui.ChatUiState
import dev.ocodex.ui.theme.JetBrainsMonoFamily
import dev.ocodex.ui.theme.LocalOpencodePalette
import dev.ocodex.ui.theme.MonoPillStyle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay

/**
 * Dedicated Agent Clock & Background Jobs slide-over panel.
 *
 * Supports two real Android sleep modes:
 * - **Deep Sleep**: schedules an exact Android Alarm Clock (`setAlarmClock`),
 *   closes OpencodeX completely, wakes the phone when the timer expires, and
 *   dispatches the saved prompt (ideal for Git/CI/cloud checks).
 * - **Light Sleep**: keeps the Go bridge + local command running in the
 *   foreground service while letting the user switch to other apps, waking the
 *   AI immediately when the job finishes (or on a backup timer).
 */
@Composable
fun AgentClockPanel(
    state: ChatUiState,
    onScheduleClock: (
        label: String,
        prompt: String,
        delayMinutes: Int,
        sleepMode: AgentSleepMode,
        sessionTarget: AgentClockSessionTarget,
        newSessionTitle: String,
        watchCommand: String,
        sleepImmediately: Boolean,
    ) -> Unit,
    onCancelClock: (String) -> Unit,
    onRunClockNow: (String) -> Unit,
    onClearHistory: () -> Unit,
    onRefreshJobs: () -> Unit,
    onKillJob: (String) -> Unit,
    onOpenPermissions: () -> Unit,
    onClose: () -> Unit,
) {
  val palette = LocalOpencodePalette.current
  var label by rememberSaveable { mutableStateOf("") }
  var prompt by rememberSaveable { mutableStateOf("") }
  var sleepModeWire by rememberSaveable { mutableStateOf(AgentSleepMode.DEEP_SLEEP.wireValue) }
  var sessionTargetWire by rememberSaveable { mutableStateOf(AgentClockSessionTarget.SAME_SESSION.wireValue) }
  var newSessionTitle by rememberSaveable { mutableStateOf("") }
  var delayText by rememberSaveable { mutableStateOf("10") }
  var watchCommand by rememberSaveable { mutableStateOf("") }

  val sleepMode = AgentSleepMode.fromWire(sleepModeWire)
  val sessionTarget = AgentClockSessionTarget.fromWire(sessionTargetWire)
  val scheduledClocks = state.agentClocks.filter { it.status == AgentClockStatus.SCHEDULED }
  val historyClocks = state.agentClocks.filter { it.status != AgentClockStatus.SCHEDULED }
  val runningJobs = state.backgroundJobs.filter { it.isRunning }

  // 1-second live ticker so countdown badges tick smoothly while panel is open
  var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
  LaunchedEffect(Unit) {
    while (true) {
      delay(1_000L)
      nowMs = System.currentTimeMillis()
    }
  }

  val perms = state.clockPermissions
  val missingCriticalPerms = !perms.exactAlarmGranted || !perms.batteryUnrestricted || !perms.notificationsGranted

  ToolPanelScaffold(
      title = "Agent Clock",
      subtitle =
          buildString {
            append("${scheduledClocks.size} active")
            if (runningJobs.isNotEmpty()) append(" · ${runningJobs.size} local job(s)")
            append(" · max chain ${state.providerConfig.agentClockMaxChain}")
          },
      onClose = onClose,
      headerActions = {
        Row(verticalAlignment = Alignment.CenterVertically) {
          IconButton(onClick = onRefreshJobs) {
            Icon(
                Icons.Outlined.Refresh,
                contentDescription = "Refresh jobs and clocks",
                tint = palette.textDim,
            )
          }
          IconButton(onClick = onOpenPermissions) {
            Icon(
                Icons.Outlined.Settings,
                contentDescription = "Agent Clock permissions & settings",
                tint = if (missingCriticalPerms) palette.amber else palette.textDim,
            )
          }
        }
      },
  ) {
    Column(
        modifier =
            Modifier.fillMaxSize()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      // Disabled notice
      if (!state.providerConfig.agentClockEnabled) {
        Row(
            modifier =
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(palette.red.copy(alpha = 0.14f))
                    .border(1.dp, palette.red.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
              text = "Agent Clock is paused in App Settings.",
              style = MaterialTheme.typography.bodySmall,
              color = palette.text,
              modifier = Modifier.weight(1f),
          )
          TextButton(onClick = onOpenPermissions) { Text("Enable", color = palette.accent) }
        }
      }

      // Permission readiness banner
      if (missingCriticalPerms) {
        Row(
            modifier =
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(palette.amber.copy(alpha = 0.13f))
                    .border(1.dp, palette.amber.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
                    .clickable(onClick = onOpenPermissions)
                    .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
          Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "Background & alarm permissions recommended",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = palette.amber,
            )
            Text(
                text =
                    buildList {
                      if (!perms.batteryUnrestricted) add("Unrestricted Battery")
                      if (!perms.exactAlarmGranted) add("Exact Alarms")
                      if (!perms.notificationsGranted) add("Notifications")
                    }.joinToString(" · "),
                style = MonoCaptionStyle,
                color = palette.textDim,
            )
          }
          Text(
              text = "Fix →",
              style = MonoPillStyle,
              color = palette.accent,
              fontWeight = FontWeight.SemiBold,
          )
        }
      }

      // ── Schedule New Agent Clock Card ──
      Column(
          modifier =
              Modifier.fillMaxWidth()
                  .clip(RoundedCornerShape(12.dp))
                  .background(palette.surface2)
                  .border(1.dp, palette.border, RoundedCornerShape(12.dp))
                  .padding(12.dp),
          verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
          Icon(
              Icons.Outlined.Alarm,
              contentDescription = null,
              tint = palette.accent,
              modifier = Modifier.size(17.dp),
          )
          Spacer(Modifier.width(7.dp))
          Text(
              text = "Schedule Agent Clock",
              style = MaterialTheme.typography.titleSmall,
              fontWeight = FontWeight.SemiBold,
              color = palette.text,
          )
        }

        // Two-mode sleep selector
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          SleepModeChip(
              title = "Deep Sleep",
              subtitle = "Close app · Exact alarm",
              selected = sleepMode == AgentSleepMode.DEEP_SLEEP,
              onClick = { sleepModeWire = AgentSleepMode.DEEP_SLEEP.wireValue },
              modifier = Modifier.weight(1f).testTag("clock_mode_deep_sleep"),
          )
          SleepModeChip(
              title = "Light Sleep",
              subtitle = "Background · Local job",
              selected = sleepMode == AgentSleepMode.LIGHT_SLEEP,
              onClick = { sleepModeWire = AgentSleepMode.LIGHT_SLEEP.wireValue },
              modifier = Modifier.weight(1f).testTag("clock_mode_light_sleep"),
          )
        }

        Text(
            text =
                if (sleepMode == AgentSleepMode.DEEP_SLEEP) {
                  "Best for Git/CI/cloud tasks: saves your prompt, closes OpencodeX completely, and wakes the phone like an alarm clock."
                } else {
                  "Best for local commands: keeps the local process running in the background while you use other apps, then wakes the AI when done."
                },
            style = MonoCaptionStyle,
            color = palette.muted,
        )

        ClockTextField(
            value = label,
            onValueChange = { label = it },
            placeholder = "Label (e.g. Check GitHub CI or Watch tests)",
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("clock_label_input"),
        )

        ClockTextField(
            value = prompt,
            onValueChange = { prompt = it },
            placeholder = "Wake-up prompt: what should the AI inspect or run when it wakes up?",
            singleLine = false,
            minHeightDp = 64,
            modifier = Modifier.fillMaxWidth().testTag("clock_prompt_input"),
        )

        if (sleepMode == AgentSleepMode.LIGHT_SLEEP) {
          ClockTextField(
              value = watchCommand,
              onValueChange = { watchCommand = it },
              placeholder = "Local command to watch (optional, e.g. pytest -q)",
              singleLine = true,
              monospace = true,
              modifier = Modifier.fillMaxWidth().testTag("clock_command_input"),
          )
        }

        // Wake-up session automation target (Same session default vs New custom-named session)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Text(
              text = "Wake-up session",
              style = MonoCaptionStyle,
              color = palette.textDim,
          )
          Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            SleepModeChip(
                title = "This session",
                subtitle = "Default · continue task",
                selected = sessionTarget == AgentClockSessionTarget.SAME_SESSION,
                onClick = { sessionTargetWire = AgentClockSessionTarget.SAME_SESSION.wireValue },
                modifier = Modifier.weight(1f).testTag("clock_session_same"),
            )
            SleepModeChip(
                title = "New session",
                subtitle = "Separate bot task",
                selected = sessionTarget == AgentClockSessionTarget.NEW_SESSION,
                onClick = { sessionTargetWire = AgentClockSessionTarget.NEW_SESSION.wireValue },
                modifier = Modifier.weight(1f).testTag("clock_session_new"),
            )
          }
          if (sessionTarget == AgentClockSessionTarget.NEW_SESSION) {
            ClockTextField(
                value = newSessionTitle,
                onValueChange = { newSessionTitle = it },
                placeholder = "Custom session name (optional, e.g. Nightly CI Audit)",
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("clock_new_session_title_input"),
            )
          }
        }

        // Delay quick presets + numeric minutes field
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Text(
              text =
                  if (sleepMode == AgentSleepMode.LIGHT_SLEEP && watchCommand.isNotBlank()) {
                    "Backup timer (minutes · 0 = wake on job exit only)"
                  } else {
                    "Wake delay (minutes)"
                  },
              style = MonoCaptionStyle,
              color = palette.textDim,
          )
          Row(
              modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
              horizontalArrangement = Arrangement.spacedBy(6.dp),
              verticalAlignment = Alignment.CenterVertically,
          ) {
            listOf(1, 5, 10, 30, 60).forEach { mins ->
              val isPicked = delayText.trim() == mins.toString()
              Box(
                  modifier =
                      Modifier.clip(RoundedCornerShape(8.dp))
                          .background(if (isPicked) palette.accentSoft else palette.surface3)
                          .border(
                              1.dp,
                              if (isPicked) palette.accent else palette.border,
                              RoundedCornerShape(8.dp),
                          )
                          .clickable { delayText = mins.toString() }
                          .padding(horizontal = 10.dp, vertical = 6.dp),
              ) {
                Text(
                    text = "${mins}m",
                    style = MonoCaptionStyle,
                    color = if (isPicked) palette.accent else palette.textDim,
                    fontWeight = if (isPicked) FontWeight.SemiBold else FontWeight.Medium,
                )
              }
            }
            Box(
                modifier =
                    Modifier.width(74.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(palette.bg)
                        .border(1.dp, palette.border, RoundedCornerShape(8.dp))
                        .padding(horizontal = 8.dp, vertical = 6.dp),
            ) {
              BasicTextField(
                  value = delayText,
                  onValueChange = { raw -> delayText = raw.filter { it.isDigit() }.take(4) },
                  singleLine = true,
                  keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                  textStyle =
                      TextStyle(
                          fontFamily = JetBrainsMonoFamily,
                          fontSize = 12.sp,
                          color = palette.text,
                      ),
                  cursorBrush = SolidColor(palette.accent),
                  modifier = Modifier.fillMaxWidth().testTag("clock_delay_input"),
              )
            }
          }
        }

        val parsedMinutes = delayText.trim().toIntOrNull() ?: 0
        val canSubmit =
            state.providerConfig.agentClockEnabled &&
                prompt.isNotBlank() &&
                (parsedMinutes >= 1 || (sleepMode == AgentSleepMode.LIGHT_SLEEP && watchCommand.isNotBlank()))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          OutlinedButton(
              onClick = {
                onScheduleClock(
                    label.ifBlank { if (sleepMode == AgentSleepMode.DEEP_SLEEP) "Deep Sleep Check" else "Local Job Watch" },
                    prompt.trim(),
                    parsedMinutes,
                    sleepMode,
                    sessionTarget,
                    newSessionTitle.trim(),
                    watchCommand.trim(),
                    false,
                )
                label = ""
                prompt = ""
                newSessionTitle = ""
                watchCommand = ""
              },
              enabled = canSubmit,
              modifier = Modifier.weight(1f).testTag("clock_schedule_button"),
          ) {
            Text("Schedule", color = if (canSubmit) palette.text else palette.faint, maxLines = 1)
          }
          Button(
              onClick = {
                onScheduleClock(
                    label.ifBlank { if (sleepMode == AgentSleepMode.DEEP_SLEEP) "Deep Sleep Check" else "Local Job Watch" },
                    prompt.trim(),
                    parsedMinutes,
                    sleepMode,
                    sessionTarget,
                    newSessionTitle.trim(),
                    watchCommand.trim(),
                    true,
                )
                label = ""
                prompt = ""
                newSessionTitle = ""
                watchCommand = ""
              },
              enabled = canSubmit,
              colors =
                  ButtonDefaults.buttonColors(
                      containerColor = palette.accent,
                      contentColor = palette.onAccent,
                  ),
              modifier = Modifier.weight(1.35f).testTag("clock_schedule_and_sleep_button"),
          ) {
            Icon(Icons.Outlined.Bedtime, contentDescription = null, modifier = Modifier.size(15.dp))
            Spacer(Modifier.width(5.dp))
            Text(
                text = if (sleepMode == AgentSleepMode.DEEP_SLEEP) "Sleep & Close" else "Run in Bg",
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
          }
        }
      }

      // ── Active / Scheduled Clocks ──
      SectionLabel("Scheduled clocks (${scheduledClocks.size})")
      if (scheduledClocks.isEmpty()) {
        MutedEmptyCard("No active Agent Clocks. Schedule one above or ask the AI to set an Agent Clock before going to sleep.")
      } else {
        scheduledClocks.forEach { item ->
          ScheduledClockCard(
              item = item,
              nowMs = nowMs,
              maxChain = state.providerConfig.agentClockMaxChain,
              onRunNow = { onRunClockNow(item.id) },
              onCancel = { onCancelClock(item.id) },
          )
        }
      }

      // ── Running / Recent Local Background Jobs ──
      SectionLabel("Background local jobs (${state.backgroundJobs.size})")
      if (state.backgroundJobs.isEmpty()) {
        MutedEmptyCard("No local background jobs yet. Start one with Light Sleep or let the AI run a background command.")
      } else {
        state.backgroundJobs.forEach { job ->
          BackgroundJobCard(
              job = job,
              nowMs = nowMs,
              onKill = { onKillJob(job.id) },
          )
        }
      }

      // ── Past History ──
      if (historyClocks.isNotEmpty()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
          SectionLabel("Recent history (${historyClocks.size})", modifier = Modifier.weight(1f))
          TextButton(onClick = onClearHistory) {
            Icon(Icons.Outlined.DeleteOutline, contentDescription = null, tint = palette.muted, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(4.dp))
            Text("Clear", style = MonoCaptionStyle, color = palette.muted)
          }
        }
        historyClocks.take(12).forEach { item ->
          HistoryClockRow(item = item)
        }
      }

      Spacer(Modifier.height(16.dp))
    }
  }
}

@Composable
private fun SleepModeChip(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
  val palette = LocalOpencodePalette.current
  Column(
      modifier =
          modifier
              .clip(RoundedCornerShape(10.dp))
              .background(if (selected) palette.accentSoft else palette.bg)
              .border(1.dp, if (selected) palette.accent else palette.border, RoundedCornerShape(10.dp))
              .clickable(onClick = onClick)
              .padding(horizontal = 10.dp, vertical = 8.dp),
  ) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.SemiBold,
        color = if (selected) palette.text else palette.textDim,
        maxLines = 1,
    )
    Text(
        text = subtitle,
        style = MonoCaptionStyle,
        color = if (selected) palette.accent else palette.faint,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
  }
}

@Composable
private fun ScheduledClockCard(
    item: AgentClockItem,
    nowMs: Long,
    maxChain: Int,
    onRunNow: () -> Unit,
    onCancel: () -> Unit,
) {
  val palette = LocalOpencodePalette.current
  val countdownText =
      if (item.triggerAtMs > 0L) {
        val remSec = ((item.triggerAtMs - nowMs) / 1000L).coerceAtLeast(0L)
        val hh = remSec / 3600
        val mm = (remSec % 3600) / 60
        val ss = remSec % 60
        val clockTime = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(item.triggerAtMs))
        val dur = if (hh > 0) "${hh}h ${mm}m ${ss}s" else "${mm}m ${ss}s"
        "in $dur · $clockTime"
      } else {
        "on local job exit"
      }

  Column(
      modifier =
          Modifier.fillMaxWidth()
              .clip(RoundedCornerShape(11.dp))
              .background(palette.surface2)
              .border(1.dp, palette.border, RoundedCornerShape(11.dp))
              .padding(11.dp),
      verticalArrangement = Arrangement.spacedBy(5.dp),
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Box(
          modifier =
              Modifier.size(8.dp)
                  .background(
                      if (item.sleepMode == AgentSleepMode.DEEP_SLEEP) palette.accent else palette.green,
                      CircleShape,
                  ),
      )
      Spacer(Modifier.width(7.dp))
      Text(
          text = item.label,
          style = MaterialTheme.typography.bodyMedium,
          fontWeight = FontWeight.SemiBold,
          color = palette.text,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f),
      )
      Text(
          text = countdownText,
          style = MonoCaptionStyle,
          color = palette.accent,
      )
    }
    val sessionNote =
        if (item.sessionTarget == AgentClockSessionTarget.NEW_SESSION) {
          val custom = item.newSessionTitle.trim()
          if (custom.isNotEmpty()) "new session \"$custom\"" else "new session"
        } else {
          "same session"
        }
    Text(
        text = "${item.sleepMode.displayName} · $sessionNote · chain ${item.chainDepth}/$maxChain",
        style = MonoCaptionStyle,
        color = palette.muted,
    )
    if (item.watchCommand.isNotBlank() || item.watchJobId.isNotBlank()) {
      Text(
          text = "Watching: ${item.watchCommand.ifBlank { item.watchJobId }}",
          style = MonoCaptionStyle,
          color = palette.green,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
      )
    }
    Text(
        text = item.prompt,
        style = MaterialTheme.typography.bodySmall,
        color = palette.textDim,
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End,
    ) {
      TextButton(onClick = onRunNow) {
        Icon(Icons.Outlined.PlayArrow, contentDescription = null, tint = palette.accent, modifier = Modifier.size(15.dp))
        Spacer(Modifier.width(3.dp))
        Text("Run now", style = MonoCaptionStyle, color = palette.accent)
      }
      TextButton(onClick = onCancel) {
        Icon(Icons.Outlined.Close, contentDescription = null, tint = palette.red, modifier = Modifier.size(15.dp))
        Spacer(Modifier.width(3.dp))
        Text("Cancel", style = MonoCaptionStyle, color = palette.red)
      }
    }
  }
}

@Composable
private fun BackgroundJobCard(
    job: BackgroundJobInfo,
    nowMs: Long,
    onKill: () -> Unit,
) {
  val palette = LocalOpencodePalette.current
  val statusColor =
      when {
        job.isRunning -> palette.green
        job.exitCode == 0 -> palette.muted
        else -> palette.red
      }
  val elapsedSec =
      if (job.isRunning && job.startedAtMs > 0L) {
        ((nowMs - job.startedAtMs) / 1000L).coerceAtLeast(0L)
      } else {
        (job.durationMs / 1000L).coerceAtLeast(0L)
      }

  Column(
      modifier =
          Modifier.fillMaxWidth()
              .clip(RoundedCornerShape(11.dp))
              .background(palette.surface2)
              .border(1.dp, palette.border, RoundedCornerShape(11.dp))
              .padding(11.dp),
      verticalArrangement = Arrangement.spacedBy(5.dp),
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Icon(Icons.Outlined.Terminal, contentDescription = null, tint = statusColor, modifier = Modifier.size(15.dp))
      Spacer(Modifier.width(6.dp))
      Text(
          text = job.command,
          style = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 12.sp, fontWeight = FontWeight.Medium),
          color = palette.text,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f),
      )
      Text(
          text = if (job.isRunning) "running · ${elapsedSec}s" else "${job.status} (${job.exitCode})",
          style = MonoCaptionStyle,
          color = statusColor,
      )
    }
    if (job.outputTail.isNotBlank()) {
      Text(
          text = job.outputTail.trim().takeLast(240),
          style = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 10.5.sp, lineHeight = 14.sp),
          color = palette.muted,
          maxLines = 4,
          overflow = TextOverflow.Ellipsis,
          modifier =
              Modifier.fillMaxWidth()
                  .clip(RoundedCornerShape(7.dp))
                  .background(palette.codeBg)
                  .padding(7.dp),
      )
    }
    if (job.isRunning) {
      Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        TextButton(onClick = onKill) {
          Icon(Icons.Outlined.Stop, contentDescription = null, tint = palette.red, modifier = Modifier.size(15.dp))
          Spacer(Modifier.width(3.dp))
          Text("Stop job", style = MonoCaptionStyle, color = palette.red)
        }
      }
    }
  }
}

@Composable
private fun HistoryClockRow(item: AgentClockItem) {
  val palette = LocalOpencodePalette.current
  val badgeColor =
      when (item.status) {
        AgentClockStatus.COMPLETED -> palette.green
        AgentClockStatus.FIRED -> palette.amber
        AgentClockStatus.FAILED -> palette.red
        else -> palette.faint
      }
  Column(
      modifier =
          Modifier.fillMaxWidth()
              .clip(RoundedCornerShape(9.dp))
              .background(palette.surface2.copy(alpha = 0.65f))
              .border(1.dp, palette.border, RoundedCornerShape(9.dp))
              .padding(horizontal = 11.dp, vertical = 8.dp),
      verticalArrangement = Arrangement.spacedBy(2.dp),
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Text(
          text = item.label,
          style = MaterialTheme.typography.bodySmall,
          fontWeight = FontWeight.Medium,
          color = palette.text,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f),
      )
      Text(
          text = item.status.wireValue,
          style = MonoCaptionStyle,
          color = badgeColor,
      )
    }
    if (item.lastResultSummary.isNotBlank()) {
      Text(
          text = item.lastResultSummary,
          style = MonoCaptionStyle,
          color = palette.muted,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
      )
    }
  }
}

@Composable
private fun ClockTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    singleLine: Boolean,
    monospace: Boolean = false,
    minHeightDp: Int = 38,
    modifier: Modifier = Modifier,
) {
  val palette = LocalOpencodePalette.current
  Box(
      modifier =
          modifier
              .clip(RoundedCornerShape(9.dp))
              .background(palette.bg)
              .border(1.dp, palette.border, RoundedCornerShape(9.dp))
              .padding(horizontal = 10.dp, vertical = 9.dp),
  ) {
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = singleLine,
        textStyle =
            TextStyle(
                fontFamily = if (monospace) JetBrainsMonoFamily else MaterialTheme.typography.bodyMedium.fontFamily,
                fontSize = 12.5.sp,
                lineHeight = 18.sp,
                color = palette.text,
            ),
        cursorBrush = SolidColor(palette.accent),
        modifier = Modifier.fillMaxWidth().then(if (!singleLine) Modifier.height(minHeightDp.dp) else Modifier),
        decorationBox = { inner ->
          Box {
            if (value.isEmpty()) {
              Text(
                  text = placeholder,
                  style =
                      TextStyle(
                          fontFamily = if (monospace) JetBrainsMonoFamily else MaterialTheme.typography.bodyMedium.fontFamily,
                          fontSize = 12.sp,
                          color = palette.faint,
                      ),
              )
            }
            inner()
          }
        },
    )
  }
}

@Composable
private fun SectionLabel(text: String, modifier: Modifier = Modifier) {
  val palette = LocalOpencodePalette.current
  Text(
      text = text.uppercase(Locale.getDefault()),
      style =
          TextStyle(
              fontFamily = JetBrainsMonoFamily,
              fontWeight = FontWeight.SemiBold,
              fontSize = 10.5.sp,
              letterSpacing = 1.1.sp,
          ),
      color = palette.muted,
      modifier = modifier.padding(top = 4.dp),
  )
}

@Composable
private fun MutedEmptyCard(message: String) {
  val palette = LocalOpencodePalette.current
  Text(
      text = message,
      style = MaterialTheme.typography.bodySmall,
      color = palette.muted,
      modifier =
          Modifier.fillMaxWidth()
              .clip(RoundedCornerShape(10.dp))
              .background(palette.surface2.copy(alpha = 0.55f))
              .border(1.dp, palette.border, RoundedCornerShape(10.dp))
              .padding(horizontal = 12.dp, vertical = 10.dp),
  )
}
