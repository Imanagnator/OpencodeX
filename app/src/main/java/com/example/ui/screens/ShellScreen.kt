package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.engine.ShellCommandResult
import com.example.ui.OpencodeXUiState
import com.example.ui.theme.JetBrainsMonoFontFamily

private val QUICK_COMMANDS =
    listOf(
        "ls -la",
        "pwd",
        "uname -a",
        "git status",
        "rg --version",
        "opencode --version",
    )

@Composable
fun ShellScreen(
    uiState: OpencodeXUiState,
    onRunCommand: (String) -> Unit,
    onClearHistory: () -> Unit,
    modifier: Modifier = Modifier,
) {
  var commandInput by rememberSaveable { mutableStateOf("") }
  val listState = rememberLazyListState()

  LaunchedEffect(uiState.shellHistory.size) {
    if (uiState.shellHistory.isNotEmpty()) {
      listState.animateScrollToItem(uiState.shellHistory.lastIndex)
    }
  }

  Column(modifier = modifier.fillMaxSize()) {
    // Top working directory header
    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 2.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
      Row(
          modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(
              text = "On-Device Native Shell",
              style = MaterialTheme.typography.titleMedium,
          )
          Text(
              text = uiState.currentBrowseDir,
              style = MaterialTheme.typography.labelSmall,
              fontFamily = JetBrainsMonoFontFamily,
              color = MaterialTheme.colorScheme.secondary,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
          )
        }
        IconButton(
            onClick = onClearHistory,
            enabled = uiState.shellHistory.isNotEmpty(),
            modifier = Modifier.testTag("shell_clear_button"),
        ) {
          Icon(
              imageVector = Icons.Default.DeleteSweep,
              contentDescription = stringResource(R.string.action_clear),
          )
        }
      }
    }

    // Quick command chips
    Row(
        modifier =
            Modifier.fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      QUICK_COMMANDS.forEach { preset ->
        AssistChip(
            onClick = { onRunCommand(preset) },
            enabled = !uiState.isRunningShellCommand,
            label = {
              Text(
                  text = preset,
                  style = MaterialTheme.typography.labelMedium,
                  fontFamily = JetBrainsMonoFontFamily,
              )
            },
        )
      }
    }

    // Terminal transcript
    if (uiState.shellHistory.isEmpty()) {
      Box(
          modifier = Modifier.weight(1f).fillMaxWidth().padding(24.dp),
          contentAlignment = Alignment.Center,
      ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Icon(
              imageVector = Icons.Default.Terminal,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.7f),
              modifier = Modifier.size(44.dp),
          )
          Text(
              text = "Ready for Native Commands",
              style = MaterialTheme.typography.titleMedium,
          )
          Text(
              text =
                  "Tap a quick command above or type any shell command. Bundled busybox, ripgrep (rg), git, and opencode are automatically wired into PATH.",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }
    } else {
      LazyColumn(
          state = listState,
          modifier = Modifier.weight(1f).fillMaxWidth(),
          contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
          verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        items(uiState.shellHistory, key = { "${it.timestampMs}_${it.command}" }) { entry ->
          ShellResultCard(entry = entry)
        }
      }
    }

    // Command input bar
    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 4.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
      Row(
          modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        OutlinedTextField(
            value = commandInput,
            onValueChange = { commandInput = it },
            singleLine = true,
            placeholder = {
              Text(
                  text = "$ enter command...",
                  fontFamily = JetBrainsMonoFontFamily,
                  style = MaterialTheme.typography.bodyMedium,
              )
            },
            textStyle =
                MaterialTheme.typography.bodyMedium.copy(fontFamily = JetBrainsMonoFontFamily),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions =
                KeyboardActions(
                    onSend = {
                      if (commandInput.isNotBlank()) {
                        onRunCommand(commandInput)
                        commandInput = ""
                      }
                    }
                ),
            modifier = Modifier.weight(1f).testTag("shell_command_input"),
        )
        FilledIconButton(
            onClick = {
              if (commandInput.isNotBlank()) {
                onRunCommand(commandInput)
                commandInput = ""
              }
            },
            enabled = commandInput.isNotBlank() && !uiState.isRunningShellCommand,
            modifier = Modifier.size(52.dp).testTag("shell_run_button"),
        ) {
          if (uiState.isRunningShellCommand) {
            CircularProgressIndicator(
                modifier = Modifier.size(20.dp),
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.onPrimary,
            )
          } else {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.Send,
                contentDescription = stringResource(R.string.action_run),
            )
          }
        }
      }
    }
  }
}

@Composable
private fun ShellResultCard(entry: ShellCommandResult) {
  val ok = entry.exitCode == 0
  val badgeColor = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error

  Card(
      shape = RoundedCornerShape(14.dp),
      colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
      border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
      modifier = Modifier.fillMaxWidth(),
  ) {
    Column(modifier = Modifier.padding(12.dp)) {
      Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Text(
            text = "$ ${entry.command}",
            style = MaterialTheme.typography.labelMedium,
            fontFamily = JetBrainsMonoFontFamily,
            color = MaterialTheme.colorScheme.secondary,
            modifier = Modifier.weight(1f),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = badgeColor.copy(alpha = 0.16f),
        ) {
          Text(
              text = "exit ${entry.exitCode} · ${entry.durationMs}ms",
              style = MaterialTheme.typography.labelSmall,
              fontFamily = JetBrainsMonoFontFamily,
              color = badgeColor,
              modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
          )
        }
      }
      Spacer(modifier = Modifier.height(8.dp))
      SelectionContainer {
        Text(
            text = entry.output,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = JetBrainsMonoFontFamily,
            color = MaterialTheme.colorScheme.onSurface,
        )
      }
    }
  }
}
