package dev.ocodex.ui.settings

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.ocodex.BuildConfig
import dev.ocodex.engine.AgentClockScheduler
import dev.ocodex.engine.AgentMode
import dev.ocodex.engine.AppThemeMode
import dev.ocodex.ui.ChatUiState
import dev.ocodex.ui.chat.AgentIconBadge
import dev.ocodex.ui.chat.SettingsSection
import dev.ocodex.ui.chat.colorFor
import dev.ocodex.ui.chat.resolveConnectionIndicator
import dev.ocodex.ui.theme.AmoledBg
import dev.ocodex.ui.theme.DarkAccent
import dev.ocodex.ui.theme.DarkBg
import dev.ocodex.ui.theme.LightAccent
import dev.ocodex.ui.theme.LightBg
import dev.ocodex.ui.theme.LocalOpencodePalette
import dev.ocodex.ui.theme.MonoPillStyle
import dev.ocodex.ui.theme.StudioAccent
import dev.ocodex.ui.theme.StudioBg

/**
 * Dedicated App Settings window: theme customization, active agent overview,
 * AI autonomy & Agent Clock controls, Android background/alarm permissions,
 * system status & diagnostics summary, onboarding tour, reset, and full exit.
 */
@Composable
fun AppSettingsPane(
    state: ChatUiState,
    onSetTheme: (AppThemeMode) -> Unit,
    onSetAgentMode: (AgentMode) -> Unit,
    onSetAllowAgentAppClose: (Boolean) -> Unit,
    onSetAgentClockEnabled: (Boolean) -> Unit,
    onSetAgentClockMaxChain: (Int) -> Unit,
    onSetAgentClockAutoRunBackground: (Boolean) -> Unit,
    onSetAgentClockAllowFullScreen: (Boolean) -> Unit,
    onRefreshClockPermissions: () -> Unit,
    onOpenAgentClockPanel: () -> Unit,
    onOpenCategory: (SettingsCategory) -> Unit,
    onReplayIntro: () -> Unit,
    onRequestReset: () -> Unit,
    onRequestExit: () -> Unit,
) {
  val palette = LocalOpencodePalette.current
  val context = LocalContext.current
  val connInfo = resolveConnectionIndicator(state)
  val connColor = connInfo.state.colorFor(palette)
  val cfg = state.providerConfig
  val perms = state.clockPermissions

  // ── Appearance / Theme ──
  SettingsSection("Theme & appearance")
  Text(
      text = "Default is Dark Gray & White (Max AI style). Switch anytime to match your taste.",
      style = MonoPillStyle,
      color = palette.muted,
  )
  Spacer(Modifier.height(8.dp))
  Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
    AppThemeMode.entries.forEach { mode ->
      val active = state.providerConfig.themeMode == mode
      val (bgSwatch, fgSwatch) = themeSwatches(mode)
      Row(
          modifier =
              Modifier.fillMaxWidth()
                  .testTag("theme_option_${mode.wireValue}")
                  .clip(RoundedCornerShape(11.dp))
                  .background(if (active) palette.accentSoft else palette.surface2)
                  .border(1.dp, if (active) palette.accent else palette.border, RoundedCornerShape(11.dp))
                  .clickable { onSetTheme(mode) }
                  .padding(horizontal = 11.dp, vertical = 10.dp),
          verticalAlignment = Alignment.CenterVertically,
      ) {
        // Two-tone swatch showing background + primary accent
        Box(
            modifier =
                Modifier.size(26.dp)
                    .clip(CircleShape)
                    .background(bgSwatch)
                    .border(1.5.dp, palette.borderStrong, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
          Box(modifier = Modifier.size(10.dp).background(fgSwatch, CircleShape))
        }
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
          Text(
              text = mode.displayName,
              style = MaterialTheme.typography.bodyMedium,
              fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
              color = if (active) palette.text else palette.textDim,
          )
          Text(
              text = mode.description,
              style = MonoPillStyle,
              color = palette.muted,
          )
        }
        if (active) {
          Icon(
              Icons.Filled.Check,
              contentDescription = "Active theme",
              tint = palette.accent,
              modifier = Modifier.size(16.dp),
          )
        }
      }
    }
  }

  // ── Active Agent System ──
  SettingsSection("Active agent system")
  Text(
      text = "You can also switch between OpenCode and BYOAK Harness anytime from the top-center logo switch on the chat screen.",
      style = MonoPillStyle,
      color = palette.muted,
  )
  Spacer(Modifier.height(8.dp))
  AgentSwitchCard(
      agentMode = AgentMode.OPENCODE,
      title = "OpenCode (default)",
      subtitle = "Local coding engine · tools, files, git, free models",
      active = state.providerConfig.agentMode == AgentMode.OPENCODE,
      onClick = { onSetAgentMode(AgentMode.OPENCODE) },
      onConfigure = { onOpenCategory(SettingsCategory.OPENCODE) },
  )
  Spacer(Modifier.height(7.dp))
  AgentSwitchCard(
      agentMode = AgentMode.BYOAK_HARNESS,
      title = "BYOAK Harness Agent",
      subtitle =
          state.activeHarnessProfile?.let {
            "${it.displayName} · ${it.model.ifBlank { "no model" }} · ${it.keyCount}/12 keys"
          } ?: "Multi-key agentic tool loop with your own API keys",
      active = state.providerConfig.agentMode == AgentMode.BYOAK_HARNESS,
      onClick = { onSetAgentMode(AgentMode.BYOAK_HARNESS) },
      onConfigure = { onOpenCategory(SettingsCategory.BYOAK_HARNESS) },
  )

  // ── AI Autonomy & Agent Clock ──
  SettingsSection("AI autonomy & Agent Clock")
  Text(
      text = "Control whether the AI can close OpencodeX (with a 5-second cancel countdown) and how Deep Sleep / Light Sleep wake-ups run.",
      style = MonoPillStyle,
      color = palette.muted,
  )
  Spacer(Modifier.height(8.dp))
  Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
    SettingToggleRow(
        title = "Allow AI to close app",
        subtitle = "When a task finishes or on abuse, shows a 5s cancellable banner before closing.",
        checked = cfg.allowAgentAppClose,
        onCheckedChange = onSetAllowAgentAppClose,
        testTag = "toggle_allow_ai_close",
    )
    SettingToggleRow(
        title = "Enable Agent Clock",
        subtitle = "Allows scheduled Deep Sleep alarm wake-ups and Light Sleep local job watchers.",
        checked = cfg.agentClockEnabled,
        onCheckedChange = onSetAgentClockEnabled,
        testTag = "toggle_agent_clock",
    )
    SettingToggleRow(
        title = "Auto-run wake prompts in background",
        subtitle = "If you are using another app when an alarm fires, run the prompt via foreground service.",
        checked = cfg.agentClockAutoRunBackground,
        onCheckedChange = onSetAgentClockAutoRunBackground,
        testTag = "toggle_clock_bg_autorun",
    )
    SettingToggleRow(
        title = "Full-screen alarm wake when locked",
        subtitle = "Turns screen on and opens OpencodeX over the lock screen like an alarm clock.",
        checked = cfg.agentClockAllowFullScreen,
        onCheckedChange = onSetAgentClockAllowFullScreen,
        testTag = "toggle_clock_fullscreen",
    )
  }

  Spacer(Modifier.height(8.dp))
  Column(
      modifier =
          Modifier.fillMaxWidth()
              .clip(RoundedCornerShape(11.dp))
              .background(palette.surface2)
              .border(1.dp, palette.border, RoundedCornerShape(11.dp))
              .padding(horizontal = 11.dp, vertical = 10.dp),
      verticalArrangement = Arrangement.spacedBy(7.dp),
  ) {
    Text(
        text = "Max autonomous wake-up chain",
        style = MaterialTheme.typography.bodyMedium,
        fontWeight = FontWeight.SemiBold,
        color = palette.text,
    )
    Text(
        text = "Caps how many back-to-back clocks the AI can schedule on its own to protect battery & API quota.",
        style = MonoPillStyle,
        color = palette.muted,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
      listOf(1, 3, 5, 10).forEach { cap ->
        val selected = cfg.agentClockMaxChain == cap
        Box(
            modifier =
                Modifier.clip(RoundedCornerShape(8.dp))
                    .background(if (selected) palette.accentSoft else palette.bg)
                    .border(1.dp, if (selected) palette.accent else palette.border, RoundedCornerShape(8.dp))
                    .clickable { onSetAgentClockMaxChain(cap) }
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                    .testTag("chain_cap_$cap"),
        ) {
          Text(
              text = "${cap}x",
              style = MonoPillStyle,
              color = if (selected) palette.accent else palette.textDim,
              fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
          )
        }
      }
    }
    TextButton(onClick = onOpenAgentClockPanel) {
      Icon(Icons.Outlined.Alarm, contentDescription = null, tint = palette.accent, modifier = Modifier.size(15.dp))
      Text("  Open Agent Clock panel →", style = MonoPillStyle, color = palette.accent)
    }
  }

  // ── Background & Alarm Permissions ──
  SettingsSection("Background & alarm permissions")
  Text(
      text = "Grant these so Light Sleep local jobs keep running while you use other apps and Deep Sleep alarms wake out of Doze.",
      style = MonoPillStyle,
      color = palette.muted,
  )
  Spacer(Modifier.height(8.dp))
  Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
    PermissionCheckRow(
        title = "Unrestricted background",
        subtitle = "Prevents Android from killing Light Sleep local commands while you switch apps",
        granted = perms.batteryUnrestricted,
        onClick = { launchSystemIntent(context, AgentClockScheduler.batteryOptimizationIntent(context)) },
    )
    PermissionCheckRow(
        title = "Exact alarms & reminders",
        subtitle = "Lets Deep Sleep Agent Clocks wake accurately even after full app close",
        granted = perms.exactAlarmGranted,
        onClick = { launchSystemIntent(context, AgentClockScheduler.exactAlarmSettingsIntent(context)) },
    )
    PermissionCheckRow(
        title = "Full-screen alarm wake",
        subtitle = "Turns screen on and displays OpencodeX when locked",
        granted = perms.fullScreenIntentGranted,
        onClick = { launchSystemIntent(context, AgentClockScheduler.fullScreenIntentSettingsIntent(context)) },
    )
    PermissionCheckRow(
        title = "Notifications",
        subtitle = "Required for Agent Clock alerts and background service status",
        granted = perms.notificationsGranted,
        onClick = { launchSystemIntent(context, AgentClockScheduler.notificationSettingsIntent(context)) },
    )
    PermissionCheckRow(
        title = "Display over other apps (optional)",
        subtitle = "Lets an alarm jump straight to OpencodeX even while using another app",
        granted = perms.overlayGranted,
        optional = true,
        onClick = { launchSystemIntent(context, AgentClockScheduler.overlayPermissionIntent(context)) },
    )
  }
  TextButton(onClick = onRefreshClockPermissions) {
    Icon(Icons.Outlined.Refresh, contentDescription = null, tint = palette.textDim, modifier = Modifier.size(14.dp))
    Text("  Refresh permission status", style = MonoPillStyle, color = palette.textDim)
  }

  // ── Connection & System Info ──
  SettingsSection("App system status")
  Column(
      modifier =
          Modifier.fillMaxWidth()
              .clip(RoundedCornerShape(11.dp))
              .background(palette.surface2)
              .border(1.dp, palette.border, RoundedCornerShape(11.dp))
              .padding(horizontal = 12.dp, vertical = 10.dp),
      verticalArrangement = Arrangement.spacedBy(5.dp),
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Box(modifier = Modifier.size(9.dp).background(connColor, CircleShape))
      Spacer(Modifier.width(8.dp))
      Text(
          text = "Status: ${connInfo.label}",
          style = MaterialTheme.typography.bodyMedium,
          fontWeight = FontWeight.SemiBold,
          color = palette.text,
      )
    }
    Text(
        text = "Green = Connected · Yellow = Connecting · Red = Disconnected",
        style = MonoPillStyle,
        color = palette.faint,
    )
    Spacer(Modifier.height(2.dp))
    Text(
        text = "Version: v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
        style = MonoPillStyle,
        color = palette.muted,
    )
    Text(
        text = "Package: ${BuildConfig.APPLICATION_ID}",
        style = MonoPillStyle,
        color = palette.muted,
    )
    Text(
        text = "Bridge: 127.0.0.1:${BuildConfig.BRIDGE_PORT}",
        style = MonoPillStyle,
        color = palette.muted,
    )
  }

  // ── App Actions ──
  SettingsSection("System & exit")
  TextButton(onClick = onReplayIntro) {
    Icon(Icons.Outlined.Info, contentDescription = null, tint = palette.textDim, modifier = Modifier.size(15.dp))
    Text("  Show intro tour again", color = palette.textDim)
  }
  TextButton(onClick = onRequestReset) {
    Icon(Icons.Outlined.RestartAlt, contentDescription = null, tint = palette.red, modifier = Modifier.size(15.dp))
    Text("  Reset all local settings…", color = palette.red)
  }
  TextButton(onClick = onRequestExit) {
    Icon(Icons.Outlined.PowerSettingsNew, contentDescription = null, tint = palette.red, modifier = Modifier.size(15.dp))
    Text("  Exit OpencodeX (close everything)", color = palette.red)
  }
}

@Composable
private fun SettingToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String,
) {
  val palette = LocalOpencodePalette.current
  Row(
      modifier =
          Modifier.fillMaxWidth()
              .clip(RoundedCornerShape(11.dp))
              .background(palette.surface2)
              .border(1.dp, palette.border, RoundedCornerShape(11.dp))
              .clickable { onCheckedChange(!checked) }
              .padding(horizontal = 11.dp, vertical = 9.dp)
              .testTag(testTag),
      verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
      Text(
          text = title,
          style = MaterialTheme.typography.bodyMedium,
          fontWeight = FontWeight.Medium,
          color = palette.text,
      )
      Text(
          text = subtitle,
          style = MonoPillStyle,
          color = palette.muted,
      )
    }
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        colors =
            SwitchDefaults.colors(
                checkedThumbColor = palette.onAccent,
                checkedTrackColor = palette.accent,
                uncheckedThumbColor = palette.muted,
                uncheckedTrackColor = palette.bg,
            ),
    )
  }
}

@Composable
private fun PermissionCheckRow(
    title: String,
    subtitle: String,
    granted: Boolean,
    optional: Boolean = false,
    onClick: () -> Unit,
) {
  val palette = LocalOpencodePalette.current
  val pillColor =
      when {
        granted -> palette.green
        optional -> palette.muted
        else -> palette.amber
      }
  val pillLabel =
      when {
        granted -> "Granted"
        optional -> "Optional"
        else -> "Allow"
      }
  Row(
      modifier =
          Modifier.fillMaxWidth()
              .clip(RoundedCornerShape(11.dp))
              .background(palette.surface2)
              .border(1.dp, palette.border, RoundedCornerShape(11.dp))
              .clickable(onClick = onClick)
              .padding(horizontal = 11.dp, vertical = 9.dp),
      verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
      Text(
          text = title,
          style = MaterialTheme.typography.bodyMedium,
          fontWeight = FontWeight.Medium,
          color = palette.text,
      )
      Text(
          text = subtitle,
          style = MonoPillStyle,
          color = palette.muted,
      )
    }
    Box(
        modifier =
            Modifier.clip(RoundedCornerShape(8.dp))
                .background(pillColor.copy(alpha = 0.16f))
                .border(1.dp, pillColor.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                .padding(horizontal = 9.dp, vertical = 4.dp),
    ) {
      Text(
          text = pillLabel,
          style = MonoPillStyle,
          color = pillColor,
          fontWeight = FontWeight.SemiBold,
      )
    }
  }
}

private fun launchSystemIntent(context: Context, intent: Intent) {
  runCatching { context.startActivity(intent) }
      .onFailure {
        runCatching { context.startActivity(AgentClockScheduler.appDetailsIntent(context)) }
      }
}

@Composable
private fun AgentSwitchCard(
    agentMode: AgentMode,
    title: String,
    subtitle: String,
    active: Boolean,
    onClick: () -> Unit,
    onConfigure: () -> Unit,
) {
  val palette = LocalOpencodePalette.current
  Column(
      modifier =
          Modifier.fillMaxWidth()
              .clip(RoundedCornerShape(11.dp))
              .background(if (active) palette.accentSoft else palette.surface2)
              .border(1.dp, if (active) palette.accent else palette.border, RoundedCornerShape(11.dp))
              .clickable(onClick = onClick)
              .padding(horizontal = 11.dp, vertical = 10.dp),
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      AgentIconBadge(
          agentMode = agentMode,
          size = 28.dp,
          cornerRadius = 8.dp,
          borderColor = if (active) palette.accent else palette.border,
      )
      Spacer(Modifier.width(9.dp))
      Column(modifier = Modifier.weight(1f)) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = palette.text,
        )
        Text(
            text = subtitle,
            style = MonoPillStyle,
            color = palette.muted,
        )
      }
      if (active) {
        Icon(Icons.Filled.Check, contentDescription = "Active", tint = palette.accent, modifier = Modifier.size(15.dp))
      }
    }
    TextButton(
        onClick = onConfigure,
        modifier = Modifier.padding(top = 2.dp),
    ) {
      Text(
          text = "Open ${if (agentMode == AgentMode.OPENCODE) "OpenCode" else "BYOAK Harness"} settings →",
          style = MonoPillStyle,
          color = palette.accent,
      )
    }
  }
}

private fun themeSwatches(mode: AppThemeMode): Pair<Color, Color> =
    when (mode) {
      AppThemeMode.DARK -> DarkBg to DarkAccent
      AppThemeMode.LIGHT -> LightBg to LightAccent
      AppThemeMode.AMOLED -> AmoledBg to Color.White
      AppThemeMode.STUDIO -> StudioBg to StudioAccent
      AppThemeMode.SYSTEM -> Color(0xFF404040) to Color(0xFFE5E5E5)
    }
