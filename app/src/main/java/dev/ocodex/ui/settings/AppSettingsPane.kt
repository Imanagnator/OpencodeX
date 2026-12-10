package dev.ocodex.ui.settings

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
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.ocodex.BuildConfig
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
 * system status & diagnostics summary, onboarding tour, reset, and full exit.
 */
@Composable
fun AppSettingsPane(
    state: ChatUiState,
    onSetTheme: (AppThemeMode) -> Unit,
    onSetAgentMode: (AgentMode) -> Unit,
    onOpenCategory: (SettingsCategory) -> Unit,
    onReplayIntro: () -> Unit,
    onRequestReset: () -> Unit,
    onRequestExit: () -> Unit,
) {
  val palette = LocalOpencodePalette.current
  val connInfo = resolveConnectionIndicator(state)
  val connColor = connInfo.state.colorFor(palette)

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
