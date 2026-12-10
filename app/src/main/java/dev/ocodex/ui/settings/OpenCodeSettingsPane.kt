package dev.ocodex.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ocodex.engine.AgentMode
import dev.ocodex.engine.EngineState
import dev.ocodex.engine.LogLevel
import dev.ocodex.ui.ChatUiState
import dev.ocodex.ui.chat.EngineStatusCard
import dev.ocodex.ui.chat.IconButtonLike
import dev.ocodex.ui.chat.PrimaryButton
import dev.ocodex.ui.chat.SecondaryButton
import dev.ocodex.ui.chat.SettingsSection
import dev.ocodex.ui.theme.JetBrainsMonoFamily
import dev.ocodex.ui.theme.LocalOpencodePalette
import dev.ocodex.ui.theme.MonoPillStyle

/**
 * Dedicated OpenCode configuration window — strictly OpenCode engine features only:
 * activating OpenCode mode, local OpenCode engine lifecycle & setup, remote OpenCode server,
 * active OpenCode server credentials, and OpenCode engine logs.
 *
 * All BYOAK API keys, key pools, custom endpoints, and agent harness profiles live separately
 * inside [ByoakHarnessSettingsPane].
 */
@Composable
fun OpenCodeSettingsPane(
    state: ChatUiState,
    onSetAgentMode: (AgentMode) -> Unit,
    onOpenSetup: () -> Unit,
    onStartEngine: () -> Unit,
    onStopEngine: () -> Unit,
    onRestartEngine: () -> Unit,
    onReconnect: () -> Unit,
    onSaveRemoteUrl: (String) -> Unit,
    onSaveRemotePassword: (String) -> Unit,
    onDeleteCredential: (String) -> Unit,
    onCopyLogs: () -> Unit,
    onClearLogs: () -> Unit,
) {
  val palette = LocalOpencodePalette.current
  var remoteUrl by rememberSaveable { mutableStateOf(state.providerConfig.remoteServerUrl) }
  var remotePassword by rememberSaveable { mutableStateOf(state.providerConfig.remoteServerPassword) }
  var showPassword by rememberSaveable { mutableStateOf(false) }

  val isOpenCodeActive = state.providerConfig.agentMode == AgentMode.OPENCODE

  if (!isOpenCodeActive) {
    PrimaryButton(
        label = "Activate OpenCode in chat",
        enabled = true,
        onClick = { onSetAgentMode(AgentMode.OPENCODE) },
        modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
    )
  }

  // ── Engine ──
  SettingsSection("Local OpenCode engine")
  Text(
      text =
          "Native on-device OpenCode coding engine with built-in login-free Free models, " +
              "workspace tools, sessions, diffs, and slash commands.",
      style = MonoPillStyle,
      color = palette.faint,
      modifier = Modifier.padding(bottom = 8.dp),
  )
  EngineStatusCard(state.engine, state.isServerConnected, state.isSseLive, palette)
  Spacer(Modifier.height(10.dp))
  val running = state.engine.state is EngineState.Running
  val starting = state.engine.state is EngineState.Starting
  Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
    SecondaryButton(
        label = if (running) "Restart" else "Start",
        icon = Icons.Outlined.Refresh,
        enabled = !starting,
        onClick = if (running) onRestartEngine else onStartEngine,
        modifier = Modifier.weight(1f),
    )
    SecondaryButton(
        label = "Stop",
        icon = Icons.Outlined.Close,
        enabled = running,
        onClick = onStopEngine,
        modifier = Modifier.weight(1f),
    )
  }
  Spacer(Modifier.height(6.dp))
  Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
    SecondaryButton(
        label = "Reconnect",
        icon = Icons.AutoMirrored.Outlined.OpenInNew,
        enabled = state.isServerConnected,
        onClick = onReconnect,
        modifier = Modifier.weight(1f),
    )
    SecondaryButton(
        label = "Re-run setup",
        icon = Icons.Outlined.Download,
        onClick = onOpenSetup,
        modifier = Modifier.weight(1f),
    )
  }

  // ── Remote OpenCode server ──
  SettingsSection("Remote OpenCode server (optional)")
  OutlinedTextField(
      value = remoteUrl,
      onValueChange = { remoteUrl = it },
      singleLine = true,
      placeholder = { Text("https://your-server:4096", color = palette.faint) },
      textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 12.5.sp, color = palette.text),
      modifier = Modifier.fillMaxWidth(),
  )
  OutlinedTextField(
      value = remotePassword,
      onValueChange = { remotePassword = it },
      singleLine = true,
      placeholder = { Text("server password (user: opencode)", color = palette.faint) },
      textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 12.5.sp, color = palette.text),
      visualTransformation =
          if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
      trailingIcon = {
        IconButton(onClick = { showPassword = !showPassword }) {
          Icon(
              Icons.Outlined.Visibility,
              contentDescription = if (showPassword) "Hide password" else "Show password",
              tint = palette.muted,
              modifier = Modifier.size(18.dp),
          )
        }
      },
      modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
  )
  Text(
      text = "Leave URL empty to use the on-device OpenCode engine. Tools (Files & Git) only work on-device.",
      style = MonoPillStyle,
      color = palette.faint,
      modifier = Modifier.padding(top = 5.dp),
  )
  Row(modifier = Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    PrimaryButton(
        label = "Save server",
        enabled = true,
        onClick = { onSaveRemoteUrl(remoteUrl) },
        modifier = Modifier.weight(1f),
    )
    if (state.providerConfig.remoteServerUrl.isNotBlank()) {
      TextButton(onClick = { remoteUrl = ""; onSaveRemoteUrl("") }) {
        Text("Use local", color = palette.textDim)
      }
    }
  }
  TextButton(
      onClick = { onSaveRemotePassword(remotePassword) },
      enabled = remotePassword != state.providerConfig.remoteServerPassword,
  ) {
    Icon(Icons.Filled.Check, contentDescription = null, tint = palette.textDim, modifier = Modifier.size(14.dp))
    Text("  Apply password", color = palette.textDim)
  }

  // ── Live OpenCode Server Credentials (read from OpenCode server) ──
  if (state.credentials.isNotEmpty()) {
    SettingsSection("OpenCode server credentials (${state.credentials.size})")
    state.credentials.forEach { credential ->
      Row(
          modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
          verticalAlignment = Alignment.CenterVertically,
      ) {
        Icon(Icons.Filled.Check, contentDescription = null, tint = palette.green, modifier = Modifier.size(13.dp))
        Text(
            text = "${credential.integrationID} — ${credential.label.ifBlank { credential.id.take(10) }}",
            style = MonoPillStyle,
            color = palette.textDim,
            modifier = Modifier.padding(start = 8.dp).weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        IconButtonLike(onClick = { onDeleteCredential(credential.id) }) {
          Icon(
              Icons.Outlined.Delete,
              contentDescription = "Remove credential",
              tint = palette.faint,
              modifier = Modifier.size(14.dp),
          )
        }
      }
    }
  }

  // ── OpenCode Engine Logs ──
  SettingsSection("OpenCode engine logs (${state.engine.logs.size})")
  if (state.engine.logs.isNotEmpty()) {
    Column(
        modifier =
            Modifier.fillMaxWidth()
                .height(150.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(palette.codeBg)
                .border(1.dp, palette.border, RoundedCornerShape(10.dp))
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
      state.engine.logs.takeLast(50).forEach { entry ->
        Text(
            text = "[${entry.level.name.take(1)}] ${entry.message}",
            style = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 9.5.sp, lineHeight = 13.sp),
            color =
                when (entry.level) {
                  LogLevel.ERROR -> palette.red
                  LogLevel.WARN -> palette.amber
                  LogLevel.STDOUT -> palette.textDim
                  LogLevel.INFO -> palette.muted
                },
        )
      }
    }
  } else {
    Text(
        text = "No engine logs recorded yet.",
        style = MonoPillStyle,
        color = palette.faint,
    )
  }
  Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
    SecondaryButton(
        label = "Copy logs",
        icon = Icons.Outlined.ContentCopy,
        onClick = onCopyLogs,
        modifier = Modifier.weight(1f),
    )
    SecondaryButton(
        label = "Clear",
        icon = Icons.Outlined.Close,
        onClick = onClearLogs,
        modifier = Modifier.weight(1f),
    )
  }
}
