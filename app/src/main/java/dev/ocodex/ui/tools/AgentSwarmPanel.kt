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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Replay
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ocodex.engine.AgentClockSessionTarget
import dev.ocodex.engine.AttemptLog
import dev.ocodex.engine.AvoidRule
import dev.ocodex.engine.BotWorker
import dev.ocodex.engine.PlaybookPattern
import dev.ocodex.engine.SwarmNote
import dev.ocodex.engine.SwarmTask
import dev.ocodex.engine.TechRecipe
import dev.ocodex.ui.ChatUiState
import dev.ocodex.ui.theme.JetBrainsMonoFamily
import dev.ocodex.ui.theme.LocalOpencodePalette
import dev.ocodex.ui.theme.MonoPillStyle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay

private enum class SwarmTab(val label: String) {
  SWARM("Swarm"),
  PLAYBOOK("DO Playbook"),
  RECIPES("Recipes"),
  AVOID("DON'T Avoid"),
  NOTES("Notes"),
}

/**
 * v5.0.0: Agent Swarm Command Center.
 *
 * Manages local multitasking worker bots (`Bot-1..Bot-N`), plain-English & command
 * task dispatch with self-healing retries, automatically learned AI & bot Playbook
 * (DO) patterns, Avoid (DON'T) anti-patterns, and the live Swarm Field Notebook.
 */
@Composable
fun AgentSwarmPanel(
    state: ChatUiState,
    onRefresh: () -> Unit,
    onDispatchTask: (
        title: String,
        goal: String,
        commands: List<String>,
        autoMatchPlaybook: Boolean,
        maxRetries: Int,
        wakeOnDeadEnd: Boolean,
        wakeOnComplete: Boolean,
        sessionTarget: AgentClockSessionTarget,
        sessionTitle: String,
    ) -> Unit,
    onCancelTask: (String) -> Unit,
    onRetryTask: (String) -> Unit,
    onDeleteTask: (String) -> Unit,
    onWakeAiWithTask: (SwarmTask) -> Unit,
    onLearnPattern: (
        title: String,
        triggers: List<String>,
        commands: List<String>,
        fixesErrorSignature: String,
        notes: String,
    ) -> Unit,
    onLearnAvoidRule: (commandPattern: String, errorSignature: String, reason: String) -> Unit,
    onDeletePlaybookEntry: (String) -> Unit,
    onClearNotes: () -> Unit,
    onSetConfig: (workerCount: Int?, autoLearnEnabled: Boolean?, autoRecoverBgJobs: Boolean?) -> Unit,
    onClose: () -> Unit,
) {
  val palette = LocalOpencodePalette.current
  val swarm = state.swarm
  var selectedTabName by rememberSaveable { mutableStateOf(SwarmTab.SWARM.name) }
  val selectedTab = remember(selectedTabName) { SwarmTab.entries.firstOrNull { it.name == selectedTabName } ?: SwarmTab.SWARM }

  // Live refresh while panel is open so bot progress & attempts update in real time.
  LaunchedEffect(Unit) {
    while (true) {
      delay(2_500L)
      onRefresh()
    }
  }

  ToolPanelScaffold(
      title = "Agent Swarm",
      subtitle =
          "${swarm.busyWorkerCount}/${swarm.workerCount} bots · " +
              "${swarm.playbook.size} DO · ${swarm.recipes.size} recipes · " +
              "${swarm.avoidRules.size} DON'T · ${swarm.metrics.estimatedAiCallsSaved} saved",
      onClose = onClose,
      headerActions = {
        IconButton(
            onClick = onRefresh,
            modifier = Modifier.testTag("swarm_refresh_button"),
        ) {
          Icon(
              Icons.Outlined.Refresh,
              contentDescription = "Refresh Agent Swarm",
              tint = palette.textDim,
          )
        }
      },
  ) {
    Column(modifier = Modifier.fillMaxSize()) {
      // 5-tab switcher strip
      Row(
          modifier =
              Modifier.fillMaxWidth()
                  .horizontalScroll(rememberScrollState())
                  .padding(horizontal = 12.dp, vertical = 8.dp),
          horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        SwarmTab.entries.forEach { tab ->
          val active = tab == selectedTab
          val count =
              when (tab) {
                SwarmTab.SWARM -> swarm.tasks.size
                SwarmTab.PLAYBOOK -> swarm.playbook.size
                SwarmTab.RECIPES -> swarm.recipes.size
                SwarmTab.AVOID -> swarm.avoidRules.size
                SwarmTab.NOTES -> swarm.notes.size
              }
          Box(
              modifier =
                  Modifier.clip(RoundedCornerShape(9.dp))
                      .background(if (active) palette.accentSoft else palette.surface2)
                      .border(
                          1.dp,
                          if (active) palette.accent else palette.border,
                          RoundedCornerShape(9.dp),
                      )
                      .clickable { selectedTabName = tab.name }
                      .padding(horizontal = 11.dp, vertical = 7.dp)
                      .testTag("swarm_tab_${tab.name.lowercase(Locale.US)}"),
          ) {
            Text(
                text = "${tab.label} ($count)",
                style = MonoPillStyle,
                color = if (active) palette.accent else palette.textDim,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
            )
          }
        }
      }

      Column(
          modifier =
              Modifier.weight(1f)
                  .fillMaxWidth()
                  .verticalScroll(rememberScrollState())
                  .imePadding()
                  .padding(horizontal = 14.dp, vertical = 6.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        when (selectedTab) {
          SwarmTab.SWARM -> {
            SwarmOverviewTab(
                state = state,
                onDispatchTask = onDispatchTask,
                onCancelTask = onCancelTask,
                onRetryTask = onRetryTask,
                onDeleteTask = onDeleteTask,
                onWakeAiWithTask = onWakeAiWithTask,
                onSetConfig = onSetConfig,
            )
          }
          SwarmTab.PLAYBOOK -> {
            SwarmPlaybookTab(
                patterns = swarm.playbook,
                onRunPattern = { pat ->
                  onDispatchTask(
                      pat.title,
                      pat.title,
                      pat.commands,
                      true,
                      5,
                      true,
                      false,
                      AgentClockSessionTarget.SAME_SESSION,
                      "",
                  )
                  selectedTabName = SwarmTab.SWARM.name
                },
                onLearnPattern = onLearnPattern,
                onDeletePattern = onDeletePlaybookEntry,
            )
          }
          SwarmTab.RECIPES -> {
            SwarmRecipesTab(
                recipes = swarm.recipes,
                onRunRecipe = { rcp ->
                  val cmd = rcp.runnableCommand
                  if (cmd.isNotBlank()) {
                    onDispatchTask(
                        rcp.title,
                        rcp.title,
                        listOf(cmd),
                        true,
                        4,
                        true,
                        false,
                        AgentClockSessionTarget.SAME_SESSION,
                        "",
                    )
                    selectedTabName = SwarmTab.SWARM.name
                  }
                },
                onDeleteRecipe = onDeletePlaybookEntry,
            )
          }
          SwarmTab.AVOID -> {
            SwarmAvoidTab(
                rules = swarm.avoidRules,
                onLearnAvoidRule = onLearnAvoidRule,
                onDeleteRule = onDeletePlaybookEntry,
            )
          }
          SwarmTab.NOTES -> {
            SwarmNotesTab(
                notes = swarm.notes,
                onClearNotes = onClearNotes,
            )
          }
        }
        Spacer(Modifier.height(16.dp))
      }
    }
  }
}

// ─────────────────────────────────────────────────────────────────────────────
// Tab 1: Swarm Pool, Metrics, Dispatch & Live Task Queue
// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun SwarmOverviewTab(
    state: ChatUiState,
    onDispatchTask: (
        title: String,
        goal: String,
        commands: List<String>,
        autoMatchPlaybook: Boolean,
        maxRetries: Int,
        wakeOnDeadEnd: Boolean,
        wakeOnComplete: Boolean,
        sessionTarget: AgentClockSessionTarget,
        sessionTitle: String,
    ) -> Unit,
    onCancelTask: (String) -> Unit,
    onRetryTask: (String) -> Unit,
    onDeleteTask: (String) -> Unit,
    onWakeAiWithTask: (SwarmTask) -> Unit,
    onSetConfig: (workerCount: Int?, autoLearnEnabled: Boolean?, autoRecoverBgJobs: Boolean?) -> Unit,
) {
  val palette = LocalOpencodePalette.current
  val swarm = state.swarm
  val metrics = swarm.metrics

  var goalText by rememberSaveable { mutableStateOf("") }
  var commandsText by rememberSaveable { mutableStateOf("") }
  var wakeOnDeadEnd by rememberSaveable { mutableStateOf(true) }
  var wakeOnComplete by rememberSaveable { mutableStateOf(false) }

  // Cost-savings & autonomy KPI bar
  Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    SwarmStatTile(
        label = "AI Saved",
        value = metrics.estimatedAiCallsSaved.toString(),
        accent = palette.accent,
        modifier = Modifier.weight(1f),
    )
    SwarmStatTile(
        label = "Completed",
        value = metrics.totalTasksCompleted.toString(),
        accent = palette.green,
        modifier = Modifier.weight(1f),
    )
    SwarmStatTile(
        label = "Auto-Fixed",
        value = metrics.totalAutoRecoveries.toString(),
        accent = palette.amber,
        modifier = Modifier.weight(1f),
    )
    SwarmStatTile(
        label = "Dead Ends",
        value = metrics.totalDeadEnds.toString(),
        accent = if (metrics.totalDeadEnds > 0) palette.red else palette.muted,
        modifier = Modifier.weight(1f),
    )
  }

  // Worker Bot Pool & Auto-Learn Controls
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
      Icon(Icons.Outlined.Hub, contentDescription = null, tint = palette.accent, modifier = Modifier.size(16.dp))
      Spacer(Modifier.width(7.dp))
      Text(
          text = "Local Bot Pool (Zero AI Token Cost)",
          style = MaterialTheme.typography.titleSmall,
          fontWeight = FontWeight.SemiBold,
          color = palette.text,
          modifier = Modifier.weight(1f),
      )
    }

    val safeCap = swarm.maxSafeWorkers.coerceIn(1, 6)
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      Text("Parallel bots:", style = MonoCaptionStyle, color = palette.textDim)
      Spacer(Modifier.width(2.dp))
      (1..safeCap).forEach { count ->
        val picked = swarm.workerCount == count
        Box(
            modifier =
                Modifier.clip(RoundedCornerShape(7.dp))
                    .background(if (picked) palette.accentSoft else palette.bg)
                    .border(1.dp, if (picked) palette.accent else palette.border, RoundedCornerShape(7.dp))
                    .clickable { onSetConfig(count, null, null) }
                    .padding(horizontal = 9.dp, vertical = 5.dp)
                    .testTag("swarm_workers_$count"),
        ) {
          Text(
              text = "$count",
              style = MonoCaptionStyle,
              color = if (picked) palette.accent else palette.textDim,
              fontWeight = if (picked) FontWeight.Bold else FontWeight.Medium,
          )
        }
      }
    }

    // 4 GB RAM safety guard + JSON storage budget + Background job watcher telemetry
    val stateKb = ((swarm.stateSizeBytes + 512) / 1024).coerceAtLeast(if (swarm.stateSizeBytes > 0) 1 else 0)
    val ramLabel =
        if (swarm.deviceRamMb > 0) {
          val gb = String.format(Locale.US, "%.1f GB", swarm.deviceRamMb / 1024f)
          if (swarm.ramGuardActive) "RAM Guard ON ($gb · max $safeCap bots)" else "RAM $gb · cap $safeCap bots"
        } else {
          "Safe bot cap: $safeCap"
        }
    Row(
        modifier =
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(palette.bg)
                .border(
                    1.dp,
                    if (swarm.ramGuardActive) palette.amber.copy(alpha = 0.45f) else palette.border,
                    RoundedCornerShape(8.dp),
                )
                .padding(horizontal = 9.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
          text = "$ramLabel · Memory ${stateKb}KB/256KB · BG ${metrics.backgroundJobsWatched} watched/${metrics.backgroundJobsAutoFixed} fixed",
          style = MonoCaptionStyle,
          color = if (swarm.ramGuardActive) palette.amber else palette.muted,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
      )
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
      Column(modifier = Modifier.weight(1f)) {
        Text(
            text = "Auto-record AI technical memory",
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
            color = palette.text,
        )
        Text(
            text = "Captures DO commands, compact code edit recipes & DON'T rules (no chat prose)",
            style = MonoCaptionStyle,
            color = palette.muted,
        )
      }
      Switch(
          checked = swarm.autoLearnEnabled,
          onCheckedChange = { enabled -> onSetConfig(null, enabled, null) },
          modifier = Modifier.testTag("swarm_autolearn_switch"),
      )
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
      Column(modifier = Modifier.weight(1f)) {
        Text(
            text = "Auto-recover failed background jobs",
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
            color = palette.text,
        )
        Text(
            text = "Bots passively watch all background jobs and retry/heal failures before waking AI",
            style = MonoCaptionStyle,
            color = palette.muted,
        )
      }
      Switch(
          checked = swarm.autoRecoverBgJobs,
          onCheckedChange = { enabled -> onSetConfig(null, null, enabled) },
          modifier = Modifier.testTag("swarm_autorecover_bg_switch"),
      )
    }

    // Live worker bot chips
    if (swarm.workers.isNotEmpty()) {
      Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        swarm.workers.forEach { bot ->
          BotWorkerRow(bot = bot)
        }
      }
    }
  }

  // Dispatch New Task Card
  Column(
      modifier =
          Modifier.fillMaxWidth()
              .clip(RoundedCornerShape(12.dp))
              .background(palette.surface2)
              .border(1.dp, palette.border, RoundedCornerShape(12.dp))
              .padding(12.dp),
      verticalArrangement = Arrangement.spacedBy(9.dp),
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Icon(Icons.Outlined.Bolt, contentDescription = null, tint = palette.green, modifier = Modifier.size(16.dp))
      Spacer(Modifier.width(7.dp))
      Text(
          text = "Dispatch Autonomous Bot Task",
          style = MaterialTheme.typography.titleSmall,
          fontWeight = FontWeight.SemiBold,
          color = palette.text,
      )
    }

    SwarmTextField(
        value = goalText,
        onValueChange = { goalText = it },
        placeholder = "Plain-English instruction (bots auto-match DO Playbook, e.g. Run unit tests)",
        singleLine = true,
        modifier = Modifier.fillMaxWidth().testTag("swarm_goal_input"),
    )

    SwarmTextField(
        value = commandsText,
        onValueChange = { commandsText = it },
        placeholder = "Optional commands (1 per line: line 1 = primary, extra lines = fallback patterns)",
        singleLine = false,
        monospace = true,
        minHeightDp = 56,
        modifier = Modifier.fillMaxWidth().testTag("swarm_commands_input"),
    )

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      SwarmToggleChip(
          label = "Wake AI on Dead End",
          selected = wakeOnDeadEnd,
          onClick = { wakeOnDeadEnd = !wakeOnDeadEnd },
          modifier = Modifier.weight(1f),
      )
      SwarmToggleChip(
          label = "Wake AI on Complete",
          selected = wakeOnComplete,
          onClick = { wakeOnComplete = !wakeOnComplete },
          modifier = Modifier.weight(1f),
      )
    }

    val parsedCommands = commandsText.lines().map { it.trim() }.filter { it.isNotEmpty() }
    val canDispatch = goalText.isNotBlank() || parsedCommands.isNotEmpty()
    Button(
        onClick = {
          onDispatchTask(
              goalText.trim().take(64),
              goalText.trim(),
              parsedCommands,
              true,
              5,
              wakeOnDeadEnd,
              wakeOnComplete,
              AgentClockSessionTarget.SAME_SESSION,
              "",
          )
          goalText = ""
          commandsText = ""
        },
        enabled = canDispatch,
        colors =
            ButtonDefaults.buttonColors(
                containerColor = palette.accent,
                contentColor = palette.onAccent,
            ),
        modifier = Modifier.fillMaxWidth().testTag("swarm_dispatch_button"),
    ) {
      Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
      Spacer(Modifier.width(6.dp))
      Text("Dispatch to Bot Swarm")
    }
  }

  // Task Queue & Execution History
  SwarmSectionLabel("Tasks & Attempt Logs (${swarm.tasks.size})")
  if (swarm.tasks.isEmpty()) {
    SwarmEmptyCard(
        "No Swarm tasks yet. Dispatch a plain-English goal above or ask the AI to hand off tasks to the Swarm before sleeping.",
    )
  } else {
    swarm.tasks.forEach { task ->
      SwarmTaskCard(
          task = task,
          onCancel = { onCancelTask(task.id) },
          onRetry = { onRetryTask(task.id) },
          onWakeAi = { onWakeAiWithTask(task) },
          onDelete = { onDeleteTask(task.id) },
      )
    }
  }
}

@Composable
private fun SwarmStatTile(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier,
) {
  val palette = LocalOpencodePalette.current
  Column(
      modifier =
          modifier
              .clip(RoundedCornerShape(10.dp))
              .background(palette.surface2)
              .border(1.dp, palette.border, RoundedCornerShape(10.dp))
              .padding(horizontal = 8.dp, vertical = 8.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Text(
        text = value,
        style = TextStyle(fontFamily = JetBrainsMonoFamily, fontWeight = FontWeight.Bold, fontSize = 15.sp),
        color = accent,
    )
    Text(
        text = label,
        style = MonoCaptionStyle,
        color = palette.muted,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
  }
}

@Composable
private fun BotWorkerRow(bot: BotWorker) {
  val palette = LocalOpencodePalette.current
  val dotColor =
      when (bot.status) {
        "running" -> palette.green
        "retrying" -> palette.amber
        else -> palette.faint
      }
  Row(
      modifier =
          Modifier.fillMaxWidth()
              .clip(RoundedCornerShape(8.dp))
              .background(palette.bg)
              .border(1.dp, palette.border, RoundedCornerShape(8.dp))
              .padding(horizontal = 10.dp, vertical = 7.dp),
      verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(modifier = Modifier.size(8.dp).background(dotColor, CircleShape))
    Spacer(Modifier.width(8.dp))
    Column(modifier = Modifier.weight(1f)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = bot.name,
            style = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
            color = palette.text,
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = bot.status.uppercase(Locale.US),
            style = MonoCaptionStyle,
            color = dotColor,
        )
      }
      if (bot.isBusy && bot.currentTaskTitle.isNotBlank()) {
        Text(
            text = "${bot.currentTaskTitle} · ${bot.currentCommand}",
            style = MonoCaptionStyle,
            color = palette.textDim,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
      }
    }
    Text(
        text = "${bot.completedCount}✓ ${bot.failedCount}✗",
        style = MonoCaptionStyle,
        color = palette.muted,
    )
  }
}

@Composable
private fun SwarmTaskCard(
    task: SwarmTask,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onWakeAi: () -> Unit,
    onDelete: () -> Unit,
) {
  val palette = LocalOpencodePalette.current
  var expanded by remember(task.id) { mutableStateOf(task.isDeadEnd || task.isActive) }
  val statusColor =
      when (task.status) {
        "running" -> palette.green
        "queued" -> palette.accent
        "completed" -> palette.green
        "recovered" -> palette.amber
        "dead_end" -> palette.red
        else -> palette.muted
      }

  Column(
      modifier =
          Modifier.fillMaxWidth()
              .clip(RoundedCornerShape(11.dp))
              .background(palette.surface2)
              .border(
                  1.dp,
                  when {
                    task.isDeadEnd -> palette.red.copy(alpha = 0.55f)
                    task.isRecovered -> palette.amber.copy(alpha = 0.45f)
                    else -> palette.border
                  },
                  RoundedCornerShape(11.dp),
              )
              .padding(11.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp),
  ) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable { expanded = !expanded },
        verticalAlignment = Alignment.CenterVertically,
    ) {
      Box(modifier = Modifier.size(8.dp).background(statusColor, CircleShape))
      Spacer(Modifier.width(7.dp))
      Column(modifier = Modifier.weight(1f)) {
        Text(
            text = task.title,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = palette.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text =
                buildString {
                  append(task.status.replace('_', ' ').uppercase(Locale.US))
                  if (task.originJobId.isNotBlank()) append(" · BG ${task.originJobId}")
                  if (task.assignedBotId.isNotBlank()) append(" · ${task.assignedBotId}")
                  append(" · ${task.attempts.size} attempt(s)")
                },
            style = MonoCaptionStyle,
            color = statusColor,
        )
      }
      Icon(
          imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
          contentDescription = if (expanded) "Collapse task details" else "Expand task details",
          tint = palette.muted,
          modifier = Modifier.size(18.dp),
      )
    }

    if (task.winningCommand.isNotBlank()) {
      Text(
          text =
              if (task.isRecovered) {
                "Recovered with: ${task.winningCommand}"
              } else {
                "Won with: ${task.winningCommand}"
              },
          style = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 11.sp),
          color = if (task.isRecovered) palette.amber else palette.green,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
      )
    }

    if (task.finalNote.isNotBlank()) {
      Text(
          text = task.finalNote,
          style = MaterialTheme.typography.bodySmall,
          color = if (task.isDeadEnd || task.isRecovered) palette.amber else palette.textDim,
      )
    }

    if (expanded && task.attempts.isNotEmpty()) {
      Column(
          modifier =
              Modifier.fillMaxWidth()
                  .clip(RoundedCornerShape(8.dp))
                  .background(palette.codeBg)
                  .padding(8.dp),
          verticalArrangement = Arrangement.spacedBy(7.dp),
      ) {
        task.attempts.forEach { attempt ->
          AttemptLogRow(attempt = attempt)
        }
      }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically,
    ) {
      if (task.isActive) {
        TextButton(onClick = onCancel) {
          Icon(Icons.Outlined.Stop, contentDescription = null, tint = palette.red, modifier = Modifier.size(14.dp))
          Spacer(Modifier.width(3.dp))
          Text("Stop", style = MonoCaptionStyle, color = palette.red)
        }
      } else {
        TextButton(onClick = onRetry) {
          Icon(Icons.Outlined.Replay, contentDescription = null, tint = palette.accent, modifier = Modifier.size(14.dp))
          Spacer(Modifier.width(3.dp))
          Text("Retry", style = MonoCaptionStyle, color = palette.accent)
        }
        TextButton(onClick = onWakeAi) {
          Icon(Icons.Outlined.SmartToy, contentDescription = null, tint = palette.amber, modifier = Modifier.size(14.dp))
          Spacer(Modifier.width(3.dp))
          Text("Send to AI", style = MonoCaptionStyle, color = palette.amber)
        }
        TextButton(onClick = onDelete) {
          Icon(Icons.Outlined.DeleteOutline, contentDescription = null, tint = palette.muted, modifier = Modifier.size(14.dp))
          Spacer(Modifier.width(3.dp))
          Text("Remove", style = MonoCaptionStyle, color = palette.muted)
        }
      }
    }
  }
}

@Composable
private fun AttemptLogRow(attempt: AttemptLog) {
  val palette = LocalOpencodePalette.current
  val ok = attempt.exitCode == 0
  Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
    Text(
        text = "#${attempt.attempt} [${attempt.botId} · ${attempt.strategy}] exit=${attempt.exitCode} (${attempt.durationMs}ms)",
        style = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold),
        color = if (ok) palette.green else palette.red,
    )
    Text(
        text = "$ ${attempt.command}",
        style = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 10.5.sp),
        color = palette.text,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
    if (attempt.errorSignature.isNotBlank()) {
      Text(
          text = "Error: ${attempt.errorSignature}",
          style = MonoCaptionStyle,
          color = palette.amber,
      )
    }
    if (attempt.note.isNotBlank()) {
      Text(
          text = "Note: ${attempt.note}",
          style = MonoCaptionStyle,
          color = palette.textDim,
      )
    }
    if (attempt.outputTail.isNotBlank()) {
      Text(
          text = attempt.outputTail.trim().takeLast(220),
          style = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 10.sp, lineHeight = 13.sp),
          color = palette.muted,
          maxLines = 4,
          overflow = TextOverflow.Ellipsis,
      )
    }
  }
}

// ─────────────────────────────────────────────────────────────────────────────
// Tab 2: Learned DO Playbook
// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun SwarmPlaybookTab(
    patterns: List<PlaybookPattern>,
    onRunPattern: (PlaybookPattern) -> Unit,
    onLearnPattern: (
        title: String,
        triggers: List<String>,
        commands: List<String>,
        fixesErrorSignature: String,
        notes: String,
    ) -> Unit,
    onDeletePattern: (String) -> Unit,
) {
  val palette = LocalOpencodePalette.current
  var showAddForm by rememberSaveable { mutableStateOf(false) }
  var searchQuery by rememberSaveable { mutableStateOf("") }
  var title by rememberSaveable { mutableStateOf("") }
  var triggers by rememberSaveable { mutableStateOf("") }
  var commands by rememberSaveable { mutableStateOf("") }
  var fixesErr by rememberSaveable { mutableStateOf("") }
  var notes by rememberSaveable { mutableStateOf("") }

  val filteredPatterns =
      remember(patterns, searchQuery) {
        val q = searchQuery.trim().lowercase(Locale.US)
        if (q.isEmpty()) {
          patterns
        } else {
          val terms = q.split(Regex("\\s+")).filter { it.isNotBlank() }
          patterns.filter { pat ->
            val hay =
                buildString {
                  append(pat.title).append(' ')
                  append(pat.triggers.joinToString(" ")).append(' ')
                  append(pat.commands.joinToString(" ")).append(' ')
                  append(pat.fixesErrorSignature).append(' ')
                  append(pat.notes)
                }.lowercase(Locale.US)
            terms.all { hay.contains(it) }
          }
        }
      }

  Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
  ) {
    SwarmSectionLabel(
        if (searchQuery.isBlank()) {
          "Learned DO Patterns (${patterns.size})"
        } else {
          "Learned DO Patterns (${filteredPatterns.size}/${patterns.size})"
        },
        modifier = Modifier.weight(1f),
    )
    TextButton(
        onClick = { showAddForm = !showAddForm },
        modifier = Modifier.testTag("swarm_add_pattern_toggle"),
    ) {
      Icon(Icons.Outlined.Add, contentDescription = null, tint = palette.accent, modifier = Modifier.size(15.dp))
      Spacer(Modifier.width(3.dp))
      Text(if (showAddForm) "Close" else "Teach DO", style = MonoCaptionStyle, color = palette.accent)
    }
  }

  if (patterns.isNotEmpty()) {
    SwarmTextField(
        value = searchQuery,
        onValueChange = { searchQuery = it },
        placeholder = "Search playbook by title, trigger, command, or error...",
        singleLine = true,
        modifier = Modifier.fillMaxWidth().testTag("swarm_playbook_search"),
    )
  }

  if (showAddForm) {
    Column(
        modifier =
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(11.dp))
                .background(palette.surface2)
                .border(1.dp, palette.accent.copy(alpha = 0.45f), RoundedCornerShape(11.dp))
                .padding(11.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      SwarmTextField(
          value = title,
          onValueChange = { title = it },
          placeholder = "Pattern title (e.g. Build & test Go bridge)",
          singleLine = true,
          modifier = Modifier.fillMaxWidth(),
      )
      SwarmTextField(
          value = triggers,
          onValueChange = { triggers = it },
          placeholder = "Plain-English triggers (comma-separated, e.g. build bridge, go test)",
          singleLine = true,
          modifier = Modifier.fillMaxWidth(),
      )
      SwarmTextField(
          value = commands,
          onValueChange = { commands = it },
          placeholder = "Winning commands (1 per line, primary + fallbacks)",
          singleLine = false,
          monospace = true,
          minHeightDp = 54,
          modifier = Modifier.fillMaxWidth(),
      )
      SwarmTextField(
          value = fixesErr,
          onValueChange = { fixesErr = it },
          placeholder = "Optional error signature this fixes (e.g. go_mod_missing)",
          singleLine = true,
          monospace = true,
          modifier = Modifier.fillMaxWidth(),
      )
      SwarmTextField(
          value = notes,
          onValueChange = { notes = it },
          placeholder = "Technical notes (optional)",
          singleLine = true,
          modifier = Modifier.fillMaxWidth(),
      )
      Button(
          onClick = {
            onLearnPattern(
                title,
                triggers.split(",").map { it.trim() }.filter { it.isNotEmpty() },
                commands.lines().map { it.trim() }.filter { it.isNotEmpty() },
                fixesErr,
                notes,
            )
            title = ""
            triggers = ""
            commands = ""
            fixesErr = ""
            notes = ""
            showAddForm = false
          },
          enabled = commands.isNotBlank(),
          colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.onAccent),
          modifier = Modifier.fillMaxWidth(),
      ) {
        Text("Save to DO Playbook")
      }
    }
  }

  if (patterns.isEmpty()) {
    SwarmEmptyCard(
        "No Playbook patterns yet. As the AI runs bash commands or bots solve tasks, working recipes are automatically recorded here so future bots can run plain-English instructions.",
    )
  } else if (filteredPatterns.isEmpty()) {
    SwarmEmptyCard("No Playbook patterns match \"$searchQuery\".")
  } else {
    filteredPatterns.forEach { pat ->
      val sourceLabel =
          when (pat.source) {
            "ai_recorded" -> "AI Recorded"
            "swarm_learned" -> "Bot Learned"
            else -> "Manual"
          }
      val sourceColor =
          when (pat.source) {
            "ai_recorded" -> palette.accent
            "swarm_learned" -> palette.green
            else -> palette.textDim
          }
      Column(
          modifier =
              Modifier.fillMaxWidth()
                  .clip(RoundedCornerShape(11.dp))
                  .background(palette.surface2)
                  .border(1.dp, palette.border, RoundedCornerShape(11.dp))
                  .padding(11.dp),
          verticalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
          Text(
              text = pat.title,
              style = MaterialTheme.typography.bodyMedium,
              fontWeight = FontWeight.SemiBold,
              color = palette.text,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.weight(1f),
          )
          Text(
              text = "$sourceLabel · ${pat.successRatePercent}% (${pat.successCount}✓/${pat.failCount}✗)",
              style = MonoCaptionStyle,
              color = sourceColor,
          )
        }
        if (pat.fixesErrorSignature.isNotBlank()) {
          Text(
              text = "Auto-fixes error: ${pat.fixesErrorSignature}",
              style = MonoCaptionStyle,
              color = palette.amber,
          )
        }
        if (pat.triggers.isNotEmpty()) {
          Text(
              text = "Triggers: ${pat.triggers.joinToString(", ")}",
              style = MonoCaptionStyle,
              color = palette.muted,
              maxLines = 2,
              overflow = TextOverflow.Ellipsis,
          )
        }
        Text(
            text = pat.commands.joinToString("\n"),
            style = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 11.sp, lineHeight = 15.sp),
            color = palette.text,
            modifier =
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(7.dp))
                    .background(palette.codeBg)
                    .padding(8.dp),
        )
        if (pat.notes.isNotBlank()) {
          Text(text = pat.notes, style = MaterialTheme.typography.bodySmall, color = palette.textDim)
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
          TextButton(onClick = { onRunPattern(pat) }) {
            Icon(Icons.Outlined.PlayArrow, contentDescription = null, tint = palette.green, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(3.dp))
            Text("Run with Bot", style = MonoCaptionStyle, color = palette.green)
          }
          TextButton(onClick = { onDeletePattern(pat.id) }) {
            Icon(Icons.Outlined.DeleteOutline, contentDescription = null, tint = palette.red, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(3.dp))
            Text("Delete", style = MonoCaptionStyle, color = palette.red)
          }
        }
      }
    }
  }
}

// ─────────────────────────────────────────────────────────────────────────────
// Tab 3: Structured Technical Recipes (Code Edits, Compact Writes, Shell Recipes)
// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun SwarmRecipesTab(
    recipes: List<TechRecipe>,
    onRunRecipe: (TechRecipe) -> Unit,
    onDeleteRecipe: (String) -> Unit,
) {
  val palette = LocalOpencodePalette.current
  var searchQuery by rememberSaveable { mutableStateOf("") }
  val filteredRecipes =
      remember(recipes, searchQuery) {
        val q = searchQuery.trim().lowercase(Locale.US)
        if (q.isEmpty()) {
          recipes
        } else {
          val terms = q.split(Regex("\\s+")).filter { it.isNotBlank() }
          recipes.filter { rcp ->
            val hay =
                buildString {
                  append(rcp.title).append(' ')
                  append(rcp.filePath).append(' ')
                  append(rcp.command).append(' ')
                  append(rcp.verifyCommand).append(' ')
                  append(rcp.errorSignature).append(' ')
                  append(rcp.whyNote).append(' ')
                  append(rcp.triggers.joinToString(" "))
                }.lowercase(Locale.US)
            terms.all { hay.contains(it) }
          }
        }
      }

  SwarmSectionLabel(
      if (searchQuery.isBlank()) {
        "Structured Technical Recipes (${recipes.size})"
      } else {
        "Structured Technical Recipes (${filteredRecipes.size}/${recipes.size})"
      },
  )
  if (recipes.isNotEmpty()) {
    SwarmTextField(
        value = searchQuery,
        onValueChange = { searchQuery = it },
        placeholder = "Search recipes by file, command, verify check, or why-note...",
        singleLine = true,
        modifier = Modifier.fillMaxWidth().testTag("swarm_recipes_search"),
    )
  }
  if (recipes.isEmpty()) {
    SwarmEmptyCard(
        "No technical recipes yet. When the AI edits files or outputs verified shell recipes, structured diffs & verify commands are captured here (never conversational chat prose) under a strict 256 KB cap.",
    )
  } else if (filteredRecipes.isEmpty()) {
    SwarmEmptyCard("No technical recipes match \"$searchQuery\".")
  } else {
    filteredRecipes.forEach { rcp ->
      val kindLabel =
          when (rcp.kind) {
            "file_edit" -> "FILE EDIT"
            "file_write" -> "FILE WRITE"
            else -> "SHELL RECIPE"
          }
      val kindColor =
          when (rcp.kind) {
            "file_edit" -> palette.accent
            "file_write" -> palette.amber
            else -> palette.green
          }
      Column(
          modifier =
              Modifier.fillMaxWidth()
                  .clip(RoundedCornerShape(11.dp))
                  .background(palette.surface2)
                  .border(1.dp, palette.border, RoundedCornerShape(11.dp))
                  .padding(11.dp),
          verticalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
          Text(
              text = kindLabel,
              style = MonoCaptionStyle,
              fontWeight = FontWeight.Bold,
              color = kindColor,
          )
          Spacer(Modifier.width(7.dp))
          Text(
              text = rcp.title,
              style = MaterialTheme.typography.bodyMedium,
              fontWeight = FontWeight.SemiBold,
              color = palette.text,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.weight(1f),
          )
          Text(
              text = "${rcp.successCount}×",
              style = MonoCaptionStyle,
              color = palette.muted,
          )
        }
        if (rcp.filePath.isNotBlank()) {
          Text(
              text = "File: ${rcp.filePath}",
              style = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 10.5.sp),
              color = palette.textDim,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
          )
        }
        if (rcp.errorSignature.isNotBlank()) {
          Text(
              text = "Fixes error: ${rcp.errorSignature}",
              style = MonoCaptionStyle,
              color = palette.amber,
          )
        }
        if (rcp.oldSnippet.isNotBlank() || rcp.newSnippet.isNotBlank()) {
          Column(
              modifier =
                  Modifier.fillMaxWidth()
                      .clip(RoundedCornerShape(7.dp))
                      .background(palette.codeBg)
                      .padding(8.dp),
              verticalArrangement = Arrangement.spacedBy(3.dp),
          ) {
            if (rcp.oldSnippet.isNotBlank()) {
              Text(
                  text = "- ${rcp.oldSnippet.take(180)}",
                  style = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 10.5.sp, lineHeight = 14.sp),
                  color = palette.red,
                  maxLines = 4,
                  overflow = TextOverflow.Ellipsis,
              )
            }
            if (rcp.newSnippet.isNotBlank()) {
              Text(
                  text = "+ ${rcp.newSnippet.take(220)}",
                  style = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 10.5.sp, lineHeight = 14.sp),
                  color = palette.green,
                  maxLines = 5,
                  overflow = TextOverflow.Ellipsis,
              )
            }
          }
        }
        if (rcp.command.isNotBlank()) {
          Text(
              text = "$ ${rcp.command}",
              style = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 11.sp, lineHeight = 15.sp),
              color = palette.text,
              modifier =
                  Modifier.fillMaxWidth()
                      .clip(RoundedCornerShape(7.dp))
                      .background(palette.codeBg)
                      .padding(8.dp),
          )
        }
        if (rcp.verifyCommand.isNotBlank()) {
          Text(
              text = "Verify: ${rcp.verifyCommand}",
              style = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 10.5.sp),
              color = palette.green,
              maxLines = 2,
              overflow = TextOverflow.Ellipsis,
          )
        }
        if (rcp.whyNote.isNotBlank()) {
          Text(
              text = "Why: ${rcp.whyNote}",
              style = MaterialTheme.typography.bodySmall,
              color = palette.textDim,
              maxLines = 2,
              overflow = TextOverflow.Ellipsis,
          )
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
          if (rcp.runnableCommand.isNotBlank()) {
            TextButton(onClick = { onRunRecipe(rcp) }) {
              Icon(Icons.Outlined.PlayArrow, contentDescription = null, tint = palette.green, modifier = Modifier.size(14.dp))
              Spacer(Modifier.width(3.dp))
              Text(if (rcp.command.isNotBlank()) "Run Recipe" else "Run Verify", style = MonoCaptionStyle, color = palette.green)
            }
          }
          TextButton(onClick = { onDeleteRecipe(rcp.id) }) {
            Icon(Icons.Outlined.DeleteOutline, contentDescription = null, tint = palette.red, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(3.dp))
            Text("Delete", style = MonoCaptionStyle, color = palette.red)
          }
        }
      }
    }
  }
}

// ─────────────────────────────────────────────────────────────────────────────
// Tab 4: Learned DON'T Avoid Rules
// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun SwarmAvoidTab(
    rules: List<AvoidRule>,
    onLearnAvoidRule: (commandPattern: String, errorSignature: String, reason: String) -> Unit,
    onDeleteRule: (String) -> Unit,
) {
  val palette = LocalOpencodePalette.current
  var showAddForm by rememberSaveable { mutableStateOf(false) }
  var commandPattern by rememberSaveable { mutableStateOf("") }
  var errorSig by rememberSaveable { mutableStateOf("") }
  var reason by rememberSaveable { mutableStateOf("") }

  Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
  ) {
    SwarmSectionLabel("Do-Not-Do Anti-Patterns (${rules.size})", modifier = Modifier.weight(1f))
    TextButton(
        onClick = { showAddForm = !showAddForm },
        modifier = Modifier.testTag("swarm_add_avoid_toggle"),
    ) {
      Icon(Icons.Outlined.Block, contentDescription = null, tint = palette.red, modifier = Modifier.size(15.dp))
      Spacer(Modifier.width(3.dp))
      Text(if (showAddForm) "Close" else "Add DON'T", style = MonoCaptionStyle, color = palette.red)
    }
  }

  if (showAddForm) {
    Column(
        modifier =
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(11.dp))
                .background(palette.surface2)
                .border(1.dp, palette.red.copy(alpha = 0.45f), RoundedCornerShape(11.dp))
                .padding(11.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      SwarmTextField(
          value = commandPattern,
          onValueChange = { commandPattern = it },
          placeholder = "Command pattern bots should skip",
          singleLine = true,
          monospace = true,
          modifier = Modifier.fillMaxWidth(),
      )
      SwarmTextField(
          value = errorSig,
          onValueChange = { errorSig = it },
          placeholder = "Error signature (optional, e.g. command_not_found)",
          singleLine = true,
          monospace = true,
          modifier = Modifier.fillMaxWidth(),
      )
      SwarmTextField(
          value = reason,
          onValueChange = { reason = it },
          placeholder = "Why bots must avoid this command",
          singleLine = true,
          modifier = Modifier.fillMaxWidth(),
      )
      Button(
          onClick = {
            onLearnAvoidRule(commandPattern, errorSig, reason)
            commandPattern = ""
            errorSig = ""
            reason = ""
            showAddForm = false
          },
          enabled = commandPattern.isNotBlank(),
          colors = ButtonDefaults.buttonColors(containerColor = palette.red, contentColor = Color.White),
          modifier = Modifier.fillMaxWidth(),
      ) {
        Text("Save DON'T Avoid Rule")
      }
    }
  }

  if (rules.isEmpty()) {
    SwarmEmptyCard(
        "No Avoid rules yet. When a command fails repeatedly with the same error, bots automatically block it here so future runs skip straight to working alternatives.",
    )
  } else {
    rules.forEach { rule ->
      Column(
          modifier =
              Modifier.fillMaxWidth()
                  .clip(RoundedCornerShape(11.dp))
                  .background(palette.surface2)
                  .border(1.dp, palette.red.copy(alpha = 0.35f), RoundedCornerShape(11.dp))
                  .padding(11.dp),
          verticalArrangement = Arrangement.spacedBy(5.dp),
      ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
          Icon(Icons.Outlined.WarningAmber, contentDescription = null, tint = palette.red, modifier = Modifier.size(15.dp))
          Spacer(Modifier.width(6.dp))
          Text(
              text = rule.commandPattern,
              style = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 11.5.sp, fontWeight = FontWeight.Medium),
              color = palette.text,
              maxLines = 2,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.weight(1f),
          )
          Text(
              text = if (rule.isImmediateBlock) "IMMEDIATE · ${rule.failCount}✗" else "${rule.failCount}✗",
              style = MonoCaptionStyle,
              fontWeight = if (rule.isImmediateBlock) FontWeight.Bold else FontWeight.Normal,
              color = palette.red,
          )
        }
        if (rule.errorSignature.isNotBlank() || rule.isImmediateBlock) {
          Text(
              text =
                  buildString {
                    if (rule.errorSignature.isNotBlank()) {
                      append("Signature: ${rule.errorSignature} · ")
                    }
                    append(rule.source)
                    if (rule.isImmediateBlock) append(" · blocks on strike #1")
                  },
              style = MonoCaptionStyle,
              color = palette.amber,
          )
        }
        if (rule.reason.isNotBlank()) {
          Text(text = rule.reason, style = MaterialTheme.typography.bodySmall, color = palette.textDim)
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
          TextButton(onClick = { onDeleteRule(rule.id) }) {
            Icon(Icons.Outlined.DeleteOutline, contentDescription = null, tint = palette.muted, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(3.dp))
            Text("Unblock", style = MonoCaptionStyle, color = palette.muted)
          }
        }
      }
    }
  }
}

// ─────────────────────────────────────────────────────────────────────────────
// Tab 4: Swarm Field Notebook
// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun SwarmNotesTab(
    notes: List<SwarmNote>,
    onClearNotes: () -> Unit,
) {
  val palette = LocalOpencodePalette.current
  val timeFmt = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }

  Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
  ) {
    SwarmSectionLabel("Swarm Field Notebook (${notes.size})", modifier = Modifier.weight(1f))
    if (notes.isNotEmpty()) {
      TextButton(onClick = onClearNotes) {
        Icon(Icons.Outlined.DeleteOutline, contentDescription = null, tint = palette.muted, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(3.dp))
        Text("Clear", style = MonoCaptionStyle, color = palette.muted)
      }
    }
  }

  if (notes.isEmpty()) {
    SwarmEmptyCard(
        "The Swarm Field Notebook is empty. Bots automatically log successes, failure signatures, auto-recoveries, dead ends, and learned AI patterns here.",
    )
  } else {
    notes.forEach { note ->
      val kindColor =
          when (note.kind) {
            "success" -> palette.green
            "recovery", "bg_job" -> palette.amber
            "dead_end", "failure", "avoid" -> palette.red
            else -> palette.accent
          }
      Column(
          modifier =
              Modifier.fillMaxWidth()
                  .clip(RoundedCornerShape(10.dp))
                  .background(palette.surface2)
                  .border(1.dp, palette.border, RoundedCornerShape(10.dp))
                  .padding(10.dp),
          verticalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
          Text(
              text = note.kind.replace('_', ' ').uppercase(Locale.US),
              style = MonoCaptionStyle,
              fontWeight = FontWeight.Bold,
              color = kindColor,
          )
          Spacer(Modifier.width(6.dp))
          Text(
              text = note.title,
              style = MaterialTheme.typography.bodySmall,
              fontWeight = FontWeight.SemiBold,
              color = palette.text,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.weight(1f),
          )
          if (note.timestampMs > 0L) {
            Text(
                text = timeFmt.format(Date(note.timestampMs)),
                style = MonoCaptionStyle,
                color = palette.faint,
            )
          }
        }
        if (note.body.isNotBlank()) {
          Text(
              text = note.body,
              style = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 10.5.sp, lineHeight = 14.5.sp),
              color = palette.textDim,
          )
        }
      }
    }
  }
}

// ─────────────────────────────────────────────────────────────────────────────
// Shared UI primitives
// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun SwarmToggleChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
  val palette = LocalOpencodePalette.current
  Box(
      modifier =
          modifier
              .clip(RoundedCornerShape(8.dp))
              .background(if (selected) palette.accentSoft else palette.bg)
              .border(1.dp, if (selected) palette.accent else palette.border, RoundedCornerShape(8.dp))
              .clickable(onClick = onClick)
              .padding(horizontal = 9.dp, vertical = 7.dp),
      contentAlignment = Alignment.Center,
  ) {
    Text(
        text = label,
        style = MonoCaptionStyle,
        color = if (selected) palette.accent else palette.muted,
        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
  }
}

@Composable
private fun SwarmTextField(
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
private fun SwarmSectionLabel(text: String, modifier: Modifier = Modifier) {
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
private fun SwarmEmptyCard(message: String) {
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
