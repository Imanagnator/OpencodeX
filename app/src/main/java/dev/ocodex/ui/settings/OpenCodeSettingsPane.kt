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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
 * Dedicated OpenCode configuration window:
 * local engine lifecycle, first-run setup, remote OpenCode server,
 * OpenCode provider API keys, custom opencode.json providers, and engine logs.
 */
@Composable
fun OpenCodeSettingsPane(
    state: ChatUiState,
    onOpenSetup: () -> Unit,
    onStartEngine: () -> Unit,
    onStopEngine: () -> Unit,
    onRestartEngine: () -> Unit,
    onReconnect: () -> Unit,
    onSaveRemoteUrl: (String) -> Unit,
    onSaveRemotePassword: (String) -> Unit,
    onAddApiKey: (String, String) -> Unit,
    onAddCustomProvider: (String, String, String, String, String) -> Unit,
    onRemoveCustomProvider: (String) -> Unit,
    onDeleteCredential: (String) -> Unit,
    onCopyLogs: () -> Unit,
    onClearLogs: () -> Unit,
) {
  val palette = LocalOpencodePalette.current
  var remoteUrl by rememberSaveable { mutableStateOf(state.providerConfig.remoteServerUrl) }
  var remotePassword by rememberSaveable { mutableStateOf(state.providerConfig.remoteServerPassword) }
  var showPassword by rememberSaveable { mutableStateOf(false) }
  var keyProvider by rememberSaveable { mutableStateOf("anthropic") }
  var keyValue by rememberSaveable { mutableStateOf("") }
  var showKey by rememberSaveable { mutableStateOf(false) }
  var customId by rememberSaveable { mutableStateOf("") }
  var customName by rememberSaveable { mutableStateOf("") }
  var customBaseUrl by rememberSaveable { mutableStateOf("") }
  var customApiKey by rememberSaveable { mutableStateOf("") }
  var showCustomKey by rememberSaveable { mutableStateOf(false) }
  var customModels by rememberSaveable { mutableStateOf("") }

  // ── Engine ──
  SettingsSection("Local OpenCode engine")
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
        icon = Icons.Outlined.OpenInNew,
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

  // ── Remote server ──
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
      text = "Leave URL empty to use the on-device engine. Tools (Files & Git) only work on-device.",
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

  // ── Engine Provider API Keys ──
  SettingsSection("OpenCode provider API keys")
  Text(
      text = "Injected into the local OpenCode engine on boot. Keys stay on this device.",
      style = MonoPillStyle,
      color = palette.faint,
  )
  Spacer(Modifier.height(8.dp))
  val wellKnownProviders =
      listOf("anthropic", "openai", "gemini", "openrouter", "groq", "deepseek", "xai", "mistral", "together")
  Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    wellKnownProviders.chunked(3).forEach { row ->
      Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        row.forEach { provider ->
          val active = keyProvider == provider
          Box(
              modifier =
                  Modifier.weight(1f)
                      .clip(RoundedCornerShape(8.dp))
                      .background(if (active) palette.accentSoft else palette.surface2)
                      .border(1.dp, if (active) palette.accent else palette.border, RoundedCornerShape(8.dp))
                      .clickable { keyProvider = provider }
                      .padding(horizontal = 6.dp, vertical = 7.dp),
              contentAlignment = Alignment.Center,
          ) {
            Text(
                text = provider,
                style = MonoPillStyle,
                color = if (active) palette.accent else palette.textDim,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
          }
        }
        if (row.size < 3) repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
      }
    }
  }
  OutlinedTextField(
      value = keyValue,
      onValueChange = { keyValue = it },
      singleLine = true,
      placeholder = { Text("paste $keyProvider API key", color = palette.faint) },
      textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 12.5.sp, color = palette.text),
      visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
      trailingIcon = {
        IconButtonLike(onClick = { showKey = !showKey }) {
          Icon(
              Icons.Outlined.Visibility,
              contentDescription = if (showKey) "Hide key" else "Show key",
              tint = palette.muted,
              modifier = Modifier.size(17.dp),
          )
        }
      },
      modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
  )
  Row(modifier = Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    PrimaryButton(
        label = "Save key",
        enabled = keyValue.isNotBlank(),
        onClick = {
          onAddApiKey(keyProvider, keyValue)
          keyValue = ""
        },
        modifier = Modifier.weight(1f),
    )
  }
  if (state.credentials.isNotEmpty()) {
    Text(
        text = "${state.credentials.size} credential(s) active",
        style = MonoPillStyle,
        color = palette.muted,
        modifier = Modifier.padding(top = 6.dp),
    )
  }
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
        Icon(Icons.Outlined.Delete, contentDescription = "Remove credential", tint = palette.faint, modifier = Modifier.size(14.dp))
      }
    }
  }

  // ── Custom OpenAI-compatible provider (opencode.json) ──
  SettingsSection("Custom OpenCode API")
  Text(
      text = "Add any OpenAI-compatible endpoint (Ollama, LM Studio, vLLM, gateway) into opencode.json.",
      style = MonoPillStyle,
      color = palette.faint,
  )
  Spacer(Modifier.height(8.dp))
  OutlinedTextField(
      value = customId,
      onValueChange = { customId = it },
      singleLine = true,
      placeholder = { Text("provider id (e.g. my-gateway)", color = palette.faint) },
      textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 12.5.sp, color = palette.text),
      modifier = Modifier.fillMaxWidth(),
  )
  OutlinedTextField(
      value = customName,
      onValueChange = { customName = it },
      singleLine = true,
      placeholder = { Text("display name (e.g. My Gateway)", color = palette.faint) },
      textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 12.5.sp, color = palette.text),
      modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
  )
  OutlinedTextField(
      value = customBaseUrl,
      onValueChange = { customBaseUrl = it },
      singleLine = true,
      placeholder = { Text("http://192.168.1.10:11434/v1", color = palette.faint) },
      textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 12.5.sp, color = palette.text),
      modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
  )
  OutlinedTextField(
      value = customApiKey,
      onValueChange = { customApiKey = it },
      singleLine = true,
      placeholder = { Text("API key (optional for local)", color = palette.faint) },
      textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 12.5.sp, color = palette.text),
      visualTransformation = if (showCustomKey) VisualTransformation.None else PasswordVisualTransformation(),
      trailingIcon = {
        IconButtonLike(onClick = { showCustomKey = !showCustomKey }) {
          Icon(
              Icons.Outlined.Visibility,
              contentDescription = if (showCustomKey) "Hide key" else "Show key",
              tint = palette.muted,
              modifier = Modifier.size(17.dp),
          )
        }
      },
      modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
  )
  OutlinedTextField(
      value = customModels,
      onValueChange = { customModels = it },
      placeholder = { Text("model IDs (comma separated)", color = palette.faint) },
      textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 12.5.sp, color = palette.text),
      modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
  )
  PrimaryButton(
      label = "Save custom provider",
      enabled = customId.isNotBlank() && customBaseUrl.isNotBlank() && customModels.isNotBlank(),
      onClick = {
        onAddCustomProvider(customId.trim(), customName.trim(), customBaseUrl.trim(), customApiKey.trim(), customModels.trim())
        customId = ""
        customName = ""
        customBaseUrl = ""
        customApiKey = ""
        customModels = ""
      },
      modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
  )
  state.customProviders.forEach { provider ->
    Row(
        modifier =
            Modifier.fillMaxWidth()
                .padding(top = 6.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(palette.surface2)
                .border(1.dp, palette.border, RoundedCornerShape(10.dp))
                .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
      Column(modifier = Modifier.weight(1f)) {
        Text(
            text = "${provider.name}  ·  ${provider.id}",
            style = MaterialTheme.typography.bodyMedium,
            color = palette.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text =
                buildString {
                  append(provider.baseUrl)
                  append(" · ")
                  append(if (provider.hasApiKey) "key set" else "no key")
                  if (provider.modelIds.isNotEmpty()) {
                    append(" · ")
                    append(provider.modelIds.take(2).joinToString(", "))
                    if (provider.modelIds.size > 2) append(" +${provider.modelIds.size - 2}")
                  }
                },
            style = MonoPillStyle,
            color = palette.faint,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
      }
      IconButtonLike(onClick = { onRemoveCustomProvider(provider.id) }) {
        Icon(Icons.Outlined.Delete, contentDescription = "Remove provider ${provider.id}", tint = palette.faint, modifier = Modifier.size(14.dp))
      }
    }
  }

  // ── Engine Logs ──
  SettingsSection("Engine logs (${state.engine.logs.size})")
  if (state.engine.logs.isNotEmpty()) {
    Column(
        modifier =
            Modifier.fillMaxWidth()
                .height(140.dp)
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
    SecondaryButton(label = "Copy logs", icon = Icons.Outlined.ContentCopy, onClick = onCopyLogs, modifier = Modifier.weight(1f))
    SecondaryButton(label = "Clear", icon = Icons.Outlined.Close, onClick = onClearLogs, modifier = Modifier.weight(1f))
  }
}
