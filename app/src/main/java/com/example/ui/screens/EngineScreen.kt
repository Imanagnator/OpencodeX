package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.BuildConfig
import com.example.R
import com.example.engine.BinaryInfo
import com.example.engine.EngineState
import com.example.engine.LogLevel
import com.example.engine.ProviderConfig
import com.example.ui.OpencodeXUiState
import com.example.ui.theme.JetBrainsMonoFontFamily

@Composable
fun EngineScreen(
    uiState: OpencodeXUiState,
    onStartEngine: () -> Unit,
    onRestartEngine: () -> Unit,
    onStopEngine: () -> Unit,
    onClearLogs: () -> Unit,
    onSaveConfig: (ProviderConfig, String) -> Unit,
    modifier: Modifier = Modifier,
) {
  val clipboard = LocalClipboardManager.current
  val diag = uiState.engine.diagnostics
  val state = uiState.engine.state

  var anthropicKey by rememberSaveable { mutableStateOf(uiState.providerConfig.anthropicApiKey) }
  var openAiKey by rememberSaveable { mutableStateOf(uiState.providerConfig.openAiApiKey) }
  var geminiKey by rememberSaveable { mutableStateOf(uiState.providerConfig.geminiApiKey) }
  var openRouterKey by rememberSaveable { mutableStateOf(uiState.providerConfig.openRouterApiKey) }
  var remoteUrl by rememberSaveable { mutableStateOf(uiState.providerConfig.remoteServerUrl) }
  var rawConfigJson by rememberSaveable { mutableStateOf(uiState.openCodeConfigJson) }

  LaunchedEffect(uiState.openCodeConfigJson) {
    if (rawConfigJson == "{}" && uiState.openCodeConfigJson != "{}") {
      rawConfigJson = uiState.openCodeConfigJson
    }
  }

  Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
    Column(
        modifier =
            Modifier.widthIn(max = 680.dp)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
      // 1. Engine Controls Card
      Card(
          shape = RoundedCornerShape(18.dp),
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
          modifier = Modifier.fillMaxWidth(),
      ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            val dotColor =
                when (state) {
                  is EngineState.Running -> MaterialTheme.colorScheme.primary
                  is EngineState.Starting -> MaterialTheme.colorScheme.secondary
                  is EngineState.Error -> MaterialTheme.colorScheme.error
                  EngineState.Stopped -> MaterialTheme.colorScheme.tertiary
                }
            Box(modifier = Modifier.size(10.dp).clip(CircleShape).background(dotColor))
            Text(
                text = "Local OpenCode Daemon",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "v${BuildConfig.VERSION_NAME}",
                style = MaterialTheme.typography.labelMedium,
                fontFamily = JetBrainsMonoFontFamily,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }

          Text(
              text =
                  when (state) {
                    is EngineState.Running ->
                        "Listening on ${state.url} · DNS Proxy 127.0.0.1:${state.proxyPort}"
                    is EngineState.Starting -> state.stage
                    is EngineState.Error -> "${state.message}: ${state.details}"
                    EngineState.Stopped -> "Daemon stopped (port ${BuildConfig.OPENCODE_PORT})"
                  },
              style = MaterialTheme.typography.bodySmall,
              fontFamily = JetBrainsMonoFontFamily,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
          )

          Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Button(
                onClick = onStartEngine,
                enabled = state !is EngineState.Starting && state !is EngineState.Running,
                modifier = Modifier.weight(1f).testTag("engine_start_button"),
            ) {
              Icon(
                  imageVector = Icons.Default.PlayArrow,
                  contentDescription = null,
                  modifier = Modifier.size(18.dp),
              )
              Spacer(modifier = Modifier.width(4.dp))
              Text("Start")
            }
            OutlinedButton(
                onClick = onRestartEngine,
                enabled = state !is EngineState.Starting,
                modifier = Modifier.weight(1f).testTag("restart_engine_button"),
            ) {
              Icon(
                  imageVector = Icons.Default.Refresh,
                  contentDescription = null,
                  modifier = Modifier.size(18.dp),
              )
              Spacer(modifier = Modifier.width(4.dp))
              Text(stringResource(R.string.action_restart_engine))
            }
            OutlinedButton(
                onClick = onStopEngine,
                enabled = state is EngineState.Running || state is EngineState.Starting,
                modifier = Modifier.weight(1f).testTag("engine_stop_button"),
            ) {
              Icon(
                  imageVector = Icons.Default.Stop,
                  contentDescription = null,
                  modifier = Modifier.size(18.dp),
              )
              Spacer(modifier = Modifier.width(4.dp))
              Text(stringResource(R.string.action_stop_engine))
            }
          }
        }
      }

      // 2. Native ARM64 Binary Inspector
      Card(
          shape = RoundedCornerShape(18.dp),
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
          modifier = Modifier.fillMaxWidth(),
      ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Icon(
                imageVector = Icons.Default.Memory,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.secondary,
            )
            Text(
                text = "Bundled Native ARM64 Binaries",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = formatMb(diag?.totalBundledBytes ?: 0L),
                style = MaterialTheme.typography.labelMedium,
                fontFamily = JetBrainsMonoFontFamily,
                color = MaterialTheme.colorScheme.primary,
            )
          }

          if (diag != null) {
            Text(
                text =
                    "ABI: ${diag.deviceAbis.joinToString()} · nativeLibDir: ${diag.nativeLibDir}",
                style = MaterialTheme.typography.labelSmall,
                fontFamily = JetBrainsMonoFontFamily,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            diag.binaries.forEach { bin -> BinaryStatusRow(bin) }
          }
        }
      }

      // 3. Provider API Keys & opencode.json
      Card(
          shape = RoundedCornerShape(18.dp),
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
          modifier = Modifier.fillMaxWidth(),
      ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Icon(
                imageVector = Icons.Default.Key,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = "AI Provider Keys & opencode.json",
                style = MaterialTheme.typography.titleMedium,
            )
          }
          Text(
              text =
                  "Stored locally in app-private storage and injected only into your local OpenCode engine process.",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          OutlinedTextField(
              value = anthropicKey,
              onValueChange = { anthropicKey = it },
              singleLine = true,
              visualTransformation = PasswordVisualTransformation(),
              label = { Text("ANTHROPIC_API_KEY (optional)") },
              modifier = Modifier.fillMaxWidth(),
          )
          OutlinedTextField(
              value = openAiKey,
              onValueChange = { openAiKey = it },
              singleLine = true,
              visualTransformation = PasswordVisualTransformation(),
              label = { Text("OPENAI_API_KEY (optional)") },
              modifier = Modifier.fillMaxWidth(),
          )
          OutlinedTextField(
              value = geminiKey,
              onValueChange = { geminiKey = it },
              singleLine = true,
              visualTransformation = PasswordVisualTransformation(),
              label = { Text("GEMINI_API_KEY (optional)") },
              modifier = Modifier.fillMaxWidth(),
          )
          OutlinedTextField(
              value = openRouterKey,
              onValueChange = { openRouterKey = it },
              singleLine = true,
              visualTransformation = PasswordVisualTransformation(),
              label = { Text("OPENROUTER_API_KEY (optional)") },
              modifier = Modifier.fillMaxWidth(),
          )
          OutlinedTextField(
              value = remoteUrl,
              onValueChange = { remoteUrl = it },
              singleLine = true,
              label = { Text("Remote Server URL (optional fallback)") },
              modifier = Modifier.fillMaxWidth(),
          )
          OutlinedTextField(
              value = rawConfigJson,
              onValueChange = { rawConfigJson = it },
              minLines = 4,
              maxLines = 10,
              label = { Text("~/.config/opencode/opencode.json") },
              textStyle =
                  MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
              modifier = Modifier.fillMaxWidth().testTag("opencode_json_input"),
          )
          Button(
              onClick = {
                onSaveConfig(
                    ProviderConfig(
                        anthropicApiKey = anthropicKey,
                        openAiApiKey = openAiKey,
                        geminiApiKey = geminiKey,
                        openRouterApiKey = openRouterKey,
                        remoteServerUrl = remoteUrl,
                        activeWorkspacePath = uiState.engine.activeWorkspacePath,
                    ),
                    rawConfigJson,
                )
              },
              modifier = Modifier.fillMaxWidth().testTag("save_config_button"),
          ) {
            Icon(
                imageVector = Icons.Default.Save,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text("Save Provider Keys & Config")
          }
        }
      }

      // 4. Live Engine Logs
      Card(
          shape = RoundedCornerShape(18.dp),
          colors =
              CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
          modifier = Modifier.fillMaxWidth(),
      ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Row(
              modifier = Modifier.fillMaxWidth(),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Text(
                text = "Live Engine Console (${uiState.engine.logs.size})",
                style = MaterialTheme.typography.titleMedium,
            )
            Row {
              IconButton(
                  onClick = {
                    val all = uiState.engine.logs.joinToString("\n") { "[${it.level}] ${it.message}" }
                    clipboard.setText(AnnotatedString(all))
                  },
                  enabled = uiState.engine.logs.isNotEmpty(),
              ) {
                Icon(
                    imageVector = Icons.Default.ContentCopy,
                    contentDescription = stringResource(R.string.action_copy_logs),
                )
              }
              IconButton(
                  onClick = onClearLogs,
                  enabled = uiState.engine.logs.isNotEmpty(),
              ) {
                Icon(
                    imageVector = Icons.Default.DeleteSweep,
                    contentDescription = stringResource(R.string.action_clear),
                )
              }
            }
          }

          if (uiState.engine.logs.isEmpty()) {
            Text(
                text = "No logs yet. Start the local engine to stream live output.",
                style = MaterialTheme.typography.bodySmall,
                fontFamily = JetBrainsMonoFontFamily,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          } else {
            SelectionContainer {
              Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                uiState.engine.logs.takeLast(80).forEach { log ->
                  val color =
                      when (log.level) {
                        LogLevel.ERROR -> MaterialTheme.colorScheme.error
                        LogLevel.WARN -> MaterialTheme.colorScheme.tertiary
                        LogLevel.INFO -> MaterialTheme.colorScheme.secondary
                        LogLevel.STDOUT -> MaterialTheme.colorScheme.onSurface
                      }
                  Text(
                      text = log.message,
                      style = MaterialTheme.typography.labelSmall,
                      fontFamily = JetBrainsMonoFontFamily,
                      color = color,
                  )
                }
              }
            }
          }
        }
      }

      Spacer(modifier = Modifier.height(12.dp))
    }
  }
}

@Composable
private fun BinaryStatusRow(bin: BinaryInfo) {
  Row(
      modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    Icon(
        imageVector =
            if (bin.isPresent) Icons.Default.CheckCircle else Icons.Default.ErrorOutline,
        contentDescription = null,
        tint =
            if (bin.isPresent) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.tertiary,
        modifier = Modifier.size(18.dp),
    )
    Column(modifier = Modifier.weight(1f)) {
      Text(
          text = "${bin.displayName} (${bin.fileName})",
          style = MaterialTheme.typography.bodyMedium,
          fontWeight = FontWeight.Medium,
      )
      Text(
          text = bin.role,
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
    Surface(
        shape = RoundedCornerShape(8.dp),
        color =
            if (bin.isPresent) MaterialTheme.colorScheme.primaryContainer
            else MaterialTheme.colorScheme.surfaceVariant,
    ) {
      Text(
          text = if (bin.isPresent) formatMb(bin.sizeBytes) else "missing",
          style = MaterialTheme.typography.labelSmall,
          fontFamily = JetBrainsMonoFontFamily,
          color =
              if (bin.isPresent) MaterialTheme.colorScheme.onPrimaryContainer
              else MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
      )
    }
  }
}
