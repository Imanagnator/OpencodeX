package com.example.ui.logbook

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.engine.EngineState
import com.example.engine.LogLevel
import com.example.opencode.OpenCodeModel
import com.example.ui.LogbookUiState
import com.example.ui.theme.CodeExcerptStyle
import com.example.ui.theme.LocalLogbookPalette
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoyagesSheet(
    state: LogbookUiState,
    onDismiss: () -> Unit,
    onNewSession: () -> Unit,
    onSelectSession: (String) -> Unit,
    onDeleteSession: (String) -> Unit,
    onSelectWorkspace: (String) -> Unit,
    onCreateWorkspace: (String) -> Unit,
) {
  val palette = LocalLogbookPalette.current
  val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
  var newFolderName by remember { mutableStateOf("") }

  ModalBottomSheet(
      onDismissRequest = onDismiss,
      sheetState = sheetState,
      containerColor = palette.paper,
      contentColor = palette.ink,
      shape = MaterialTheme.shapes.medium,
  ) {
    LazyColumn(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      item {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
          Column {
            Text(
                text = "Sessions & workspace",
                style = MaterialTheme.typography.headlineSmall,
                color = palette.ink,
            )
            Text(
                text = "Stored privately inside OpencodeX on this device",
                style = MaterialTheme.typography.bodySmall,
                color = palette.inkMuted,
            )
          }
          Surface(
              onClick = onNewSession,
              color = palette.pine,
              shape = MaterialTheme.shapes.small,
              modifier = Modifier.testTag("sheet_new_session_button"),
          ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
              Icon(
                  imageVector = Icons.Outlined.Add,
                  contentDescription = stringResource(R.string.cd_new_session),
                  tint = palette.paperBright,
                  modifier = Modifier.size(18.dp),
              )
              Text(
                  text = "New session",
                  style = MaterialTheme.typography.labelLarge,
                  color = palette.paperBright,
              )
            }
          }
        }
      }

      item { HorizontalDivider(color = palette.rule) }

      item {
        Text(
            text = "OpenCode sessions",
            style = MaterialTheme.typography.titleSmall,
            color = palette.brass,
        )
      }

      if (state.sessions.isEmpty()) {
        item {
          Text(
              text = "No sessions in this workspace yet. Send a message or tap New session.",
              style = MaterialTheme.typography.bodyMedium,
              color = palette.inkMuted,
          )
        }
      } else {
        items(state.sessions, key = { it.id }) { session ->
          val isCurrent = session.id == state.activeSessionId
          Row(
              modifier =
                  Modifier.fillMaxWidth()
                      .testTag("session_row_${session.id}")
                      .background(
                          if (isCurrent) palette.brassWash else palette.paperBright,
                          MaterialTheme.shapes.small,
                      )
                      .border(
                          1.dp,
                          if (isCurrent) palette.brass else palette.rule,
                          MaterialTheme.shapes.small,
                      )
                      .clickable { onSelectSession(session.id) }
                      .padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
              verticalAlignment = Alignment.CenterVertically,
          ) {
            Column(modifier = Modifier.weight(1f)) {
              Text(
                  text = session.title,
                  style = MaterialTheme.typography.titleSmall,
                  color = palette.ink,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
              )
              val sub =
                  buildList {
                        session.agentId?.let { add(it.replaceFirstChar { c -> c.uppercase() }) }
                        if (session.isBusy) add("Working")
                      }
                      .joinToString(" · ")
              if (sub.isNotBlank()) {
                Text(
                    text = sub,
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.inkMuted,
                )
              }
            }
            IconButton(
                onClick = { onDeleteSession(session.id) },
                modifier = Modifier.testTag("delete_session_${session.id}"),
            ) {
              Icon(
                  imageVector = Icons.Outlined.DeleteOutline,
                  contentDescription = stringResource(R.string.cd_delete_session),
                  tint = palette.inkFaded,
              )
            }
          }
        }
      }

      item {
        Spacer(modifier = Modifier.height(6.dp))
        HorizontalDivider(color = palette.rule)
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "Private app workspace folders",
            style = MaterialTheme.typography.titleSmall,
            color = palette.brass,
        )
      }

      items(state.workspaceFolders, key = { it.absolutePath }) { folder ->
        val isActive = folder.absolutePath == state.activeWorkspacePath
        Row(
            modifier =
                Modifier.fillMaxWidth()
                    .testTag("workspace_folder_${folder.name}")
                    .background(
                        if (isActive) palette.pineWash else palette.paperBright,
                        MaterialTheme.shapes.small,
                    )
                    .border(
                        1.dp,
                        if (isActive) palette.pine else palette.rule,
                        MaterialTheme.shapes.small,
                    )
                    .clickable { onSelectWorkspace(folder.absolutePath) }
                    .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Icon(
              imageVector = Icons.Outlined.Folder,
              contentDescription = null,
              tint = if (isActive) palette.pine else palette.brass,
              modifier = Modifier.size(20.dp),
          )
          Column(modifier = Modifier.weight(1f)) {
            Text(
                text = folder.name,
                style = MaterialTheme.typography.titleSmall,
                color = palette.ink,
            )
            Text(
                text =
                    "${folder.fileCount} item${if (folder.fileCount == 1) "" else "s"}" +
                        if (folder.isGitRepo) " · Git ready" else "",
                style = MaterialTheme.typography.labelSmall,
                color = palette.inkMuted,
            )
          }
          if (isActive) {
            Icon(
                imageVector = Icons.Outlined.Check,
                contentDescription = "Active workspace",
                tint = palette.pine,
                modifier = Modifier.size(18.dp),
            )
          }
        }
      }

      item {
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
          OutlinedTextField(
              value = newFolderName,
              onValueChange = { newFolderName = it },
              label = { Text("New project folder") },
              singleLine = true,
              modifier = Modifier.weight(1f).testTag("new_workspace_folder_input"),
          )
          Surface(
              onClick = {
                if (newFolderName.isNotBlank()) {
                  onCreateWorkspace(newFolderName)
                  newFolderName = ""
                }
              },
              color = palette.ink,
              shape = MaterialTheme.shapes.small,
              modifier = Modifier.testTag("create_workspace_folder_button"),
          ) {
            Icon(
                imageVector = Icons.Outlined.CreateNewFolder,
                contentDescription = "Create workspace folder",
                tint = palette.paperBright,
                modifier = Modifier.padding(14.dp).size(22.dp),
            )
          }
        }
        Spacer(modifier = Modifier.height(28.dp))
      }
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InstrumentsSheet(
    state: LogbookUiState,
    onDismiss: () -> Unit,
    onSelectAgent: (String) -> Unit,
    onSelectModel: (OpenCodeModel) -> Unit,
    onAddApiKey: (providerId: String, apiKey: String, label: String) -> Unit,
    onDeleteCredential: (String) -> Unit,
) {
  val palette = LocalLogbookPalette.current
  val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
  var showKeyForm by remember { mutableStateOf(false) }
  var providerId by remember { mutableStateOf("anthropic") }
  var apiKey by remember { mutableStateOf("") }

  val freeModels = remember(state.models) { state.models.filter { it.isFree } }
  val otherModels = remember(state.models) { state.models.filterNot { it.isFree } }

  ModalBottomSheet(
      onDismissRequest = onDismiss,
      sheetState = sheetState,
      containerColor = palette.paper,
      contentColor = palette.ink,
      shape = MaterialTheme.shapes.medium,
  ) {
    LazyColumn(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      item {
        Text(
            text = "Mode, models & keys",
            style = MaterialTheme.typography.headlineSmall,
            color = palette.ink,
        )
        Text(
            text = "OpenCode's free models work immediately without signing in or adding a key.",
            style = MaterialTheme.typography.bodySmall,
            color = palette.inkMuted,
            modifier = Modifier.padding(top = 2.dp),
        )
      }

      item { HorizontalDivider(color = palette.rule) }

      item {
        Text(
            text = "Agent mode",
            style = MaterialTheme.typography.titleSmall,
            color = palette.brass,
        )
        Spacer(modifier = Modifier.height(8.dp))
        val agentsToShow =
            state.agents.ifEmpty {
              listOf(
                  com.example.opencode.OpenCodeAgent("build", "Build", "Edits files and runs tools"),
                  com.example.opencode.OpenCodeAgent("plan", "Plan", "Reads and designs without editing"),
              )
            }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          agentsToShow.take(3).forEach { agent ->
            val selected = agent.id == state.selectedAgentId
            Column(
                modifier =
                    Modifier.weight(1f)
                        .testTag("agent_option_${agent.id}")
                        .background(
                            if (selected) palette.brassWash else palette.paperBright,
                            MaterialTheme.shapes.small,
                        )
                        .border(
                            1.dp,
                            if (selected) palette.brass else palette.rule,
                            MaterialTheme.shapes.small,
                        )
                        .clickable { onSelectAgent(agent.id) }
                        .padding(12.dp),
            ) {
              Text(
                  text = agent.name,
                  style = MaterialTheme.typography.titleSmall,
                  color = palette.ink,
              )
              if (agent.description.isNotBlank()) {
                Text(
                    text = agent.description,
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.inkMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
              }
            }
          }
        }
      }

      item {
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "Free models — no login needed (${freeModels.size})",
            style = MaterialTheme.typography.titleSmall,
            color = palette.pine,
        )
      }

      if (freeModels.isEmpty()) {
        item {
          Text(
              text =
                  if (state.isServerConnected) {
                    "No free models reported yet. Check internet connectivity or tap Refresh in Engine room."
                  } else {
                    "Start the local OpenCode engine to load OpenCode's login-free models."
                  },
              style = MaterialTheme.typography.bodySmall,
              color = palette.inkMuted,
          )
        }
      } else {
        items(freeModels, key = { "${it.providerID}/${it.id}" }) { model ->
          ModelLedgerRow(
              model = model,
              isSelected =
                  state.selectedModel?.id == model.id &&
                      state.selectedModel?.providerID == model.providerID,
              onSelect = { onSelectModel(model) },
          )
        }
      }

      if (otherModels.isNotEmpty()) {
        item {
          Spacer(modifier = Modifier.height(4.dp))
          Text(
              text = "Other available models (${otherModels.size})",
              style = MaterialTheme.typography.titleSmall,
              color = palette.brass,
          )
        }
        items(otherModels.take(30), key = { "${it.providerID}/${it.id}" }) { model ->
          ModelLedgerRow(
              model = model,
              isSelected =
                  state.selectedModel?.id == model.id &&
                      state.selectedModel?.providerID == model.providerID,
              onSelect = { onSelectModel(model) },
          )
        }
      }

      item {
        Spacer(modifier = Modifier.height(6.dp))
        HorizontalDivider(color = palette.rule)
        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier =
                Modifier.fillMaxWidth()
                    .clickable { showKeyForm = !showKeyForm }
                    .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Icon(
              imageVector = Icons.Outlined.Key,
              contentDescription = null,
              tint = palette.brass,
              modifier = Modifier.size(18.dp),
          )
          Text(
              text = if (showKeyForm) "Hide optional provider API key" else "Add optional provider API key",
              style = MaterialTheme.typography.titleSmall,
              color = palette.ink,
          )
        }
      }

      if (showKeyForm) {
        item {
          Column(
              modifier =
                  Modifier.fillMaxWidth()
                      .background(palette.vellum, MaterialTheme.shapes.small)
                      .border(1.dp, palette.rule, MaterialTheme.shapes.small)
                      .padding(12.dp),
              verticalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            Text(
                text = "Optional: unlock paid providers such as anthropic, openai, google, or openrouter.",
                style = MaterialTheme.typography.bodySmall,
                color = palette.inkMuted,
            )
            OutlinedTextField(
                value = providerId,
                onValueChange = { providerId = it },
                label = { Text("Provider ID (e.g. anthropic, openai)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("credential_provider_input"),
            )
            OutlinedTextField(
                value = apiKey,
                onValueChange = { apiKey = it },
                label = { Text("API key") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth().testTag("credential_key_input"),
            )
            Surface(
                onClick = {
                  onAddApiKey(providerId, apiKey, providerId)
                  apiKey = ""
                },
                color = palette.ink,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.testTag("save_credential_button"),
            ) {
              Text(
                  text = "Save key to OpenCode",
                  style = MaterialTheme.typography.labelLarge,
                  color = palette.paperBright,
                  modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
              )
            }

            if (state.credentials.isNotEmpty()) {
              HorizontalDivider(color = palette.ruleSubtle)
              state.credentials.forEach { cred ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                  Text(
                      text = "${cred.integrationID} (${cred.label})",
                      style = MaterialTheme.typography.bodySmall,
                      color = palette.ink,
                  )
                  IconButton(onClick = { onDeleteCredential(cred.id) }) {
                    Icon(
                        imageVector = Icons.Outlined.DeleteOutline,
                        contentDescription = "Remove credential",
                        tint = palette.vermilion,
                    )
                  }
                }
              }
            }
          }
        }
      }

      item { Spacer(modifier = Modifier.height(28.dp)) }
    }
  }
}

@Composable
private fun ModelLedgerRow(
    model: OpenCodeModel,
    isSelected: Boolean,
    onSelect: () -> Unit,
) {
  val palette = LocalLogbookPalette.current
  Row(
      modifier =
          Modifier.fillMaxWidth()
              .testTag("model_row_${model.id}")
              .background(
                  if (isSelected) palette.pineWash else palette.paperBright,
                  MaterialTheme.shapes.small,
              )
              .border(
                  1.dp,
                  if (isSelected) palette.pine else palette.rule,
                  MaterialTheme.shapes.small,
              )
              .clickable(onClick = onSelect)
              .padding(horizontal = 12.dp, vertical = 11.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    Column(modifier = Modifier.weight(1f)) {
      Text(
          text = model.name,
          style = MaterialTheme.typography.titleSmall,
          color = palette.ink,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
      )
      Text(
          text =
              buildList {
                    add(model.providerID)
                    if (model.contextLimit > 0) add("${model.contextLimit / 1000}k context")
                  }
                  .joinToString(" · "),
          style = MaterialTheme.typography.labelSmall,
          color = palette.inkMuted,
      )
    }
    if (model.isFree) {
      Text(
          text = "Free",
          style = MaterialTheme.typography.labelSmall,
          color = palette.pine,
          modifier =
              Modifier.background(palette.pineWash, MaterialTheme.shapes.extraSmall)
                  .border(0.75.dp, palette.pine.copy(alpha = 0.45f), MaterialTheme.shapes.extraSmall)
                  .padding(horizontal = 8.dp, vertical = 3.dp),
      )
    }
    if (isSelected) {
      Icon(
          imageVector = Icons.Outlined.Check,
          contentDescription = "Selected model",
          tint = palette.pine,
          modifier = Modifier.size(18.dp),
      )
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EngineRoomSheet(
    state: LogbookUiState,
    onDismiss: () -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onRestart: () -> Unit,
    onReconnect: () -> Unit,
    onCopyLogs: () -> Unit,
    onClearLogs: () -> Unit,
    onSaveRemoteUrl: (String) -> Unit,
) {
  val palette = LocalLogbookPalette.current
  val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
  var remoteUrlInput by remember(state.providerConfig.remoteServerUrl) {
    mutableStateOf(state.providerConfig.remoteServerUrl)
  }

  ModalBottomSheet(
      onDismissRequest = onDismiss,
      sheetState = sheetState,
      containerColor = palette.paper,
      contentColor = palette.ink,
      shape = MaterialTheme.shapes.medium,
  ) {
    LazyColumn(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      item {
        Text(
            text = "Engine room",
            style = MaterialTheme.typography.headlineSmall,
            color = palette.ink,
        )
        val statusSummary =
            when (val st = state.engine.state) {
              is EngineState.Running ->
                  "Running locally on 127.0.0.1:${st.port} (DNS proxy :${st.proxyPort})"
              is EngineState.Starting -> st.stage
              is EngineState.Error -> "${st.message}. ${st.details}"
              EngineState.Stopped -> "Local OpenCode daemon is stopped."
            }
        Text(
            text = statusSummary,
            style = MaterialTheme.typography.bodySmall,
            color = palette.inkMuted,
            modifier = Modifier.padding(top = 2.dp),
        )
      }

      item {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          val running = state.engine.state is EngineState.Running
          Surface(
              onClick = if (running) onRestart else onStart,
              color = palette.pine,
              shape = MaterialTheme.shapes.small,
              modifier = Modifier.weight(1f).testTag("engine_start_or_restart_button"),
          ) {
            Row(
                modifier = Modifier.padding(vertical = 12.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
              Icon(
                  imageVector = if (running) Icons.Outlined.Refresh else Icons.Outlined.PlayArrow,
                  contentDescription = null,
                  tint = palette.paperBright,
                  modifier = Modifier.size(18.dp),
              )
              Spacer(modifier = Modifier.size(6.dp))
              Text(
                  text = if (running) "Restart" else "Start engine",
                  style = MaterialTheme.typography.labelLarge,
                  color = palette.paperBright,
              )
            }
          }

          if (running) {
            Surface(
                onClick = onStop,
                color = palette.vermilionWash,
                shape = MaterialTheme.shapes.small,
                modifier =
                    Modifier.testTag("engine_stop_button")
                        .border(1.dp, palette.vermilion.copy(alpha = 0.5f), MaterialTheme.shapes.small),
            ) {
              Row(
                  modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                  verticalAlignment = Alignment.CenterVertically,
              ) {
                Icon(
                    imageVector = Icons.Outlined.Stop,
                    contentDescription = null,
                    tint = palette.vermilion,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.size(4.dp))
                Text(
                    text = "Stop",
                    style = MaterialTheme.typography.labelLarge,
                    color = palette.vermilion,
                )
              }
            }
          }

          Surface(
              onClick = onReconnect,
              color = palette.paperBright,
              shape = MaterialTheme.shapes.small,
              modifier =
                  Modifier.testTag("engine_reconnect_button")
                      .border(1.dp, palette.rule, MaterialTheme.shapes.small),
          ) {
            Text(
                text = "Reconnect",
                style = MaterialTheme.typography.labelLarge,
                color = palette.ink,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            )
          }
        }
      }

      item { HorizontalDivider(color = palette.rule) }

      val diag = state.engine.diagnostics
      if (diag != null) {
        item {
          Text(
              text = "Bundled ARM64 binaries (OpenCode v${diag.bundledOpenCodeVersion})",
              style = MaterialTheme.typography.titleSmall,
              color = palette.brass,
          )
          Text(
              text = "Device ABI: ${diag.deviceAbis.joinToString(", ")}",
              style = MaterialTheme.typography.labelSmall,
              color = palette.inkMuted,
              modifier = Modifier.padding(top = 2.dp),
          )
        }
        items(diag.binaries, key = { it.fileName }) { bin ->
          Row(
              modifier =
                  Modifier.fillMaxWidth()
                      .background(palette.paperBright, MaterialTheme.shapes.small)
                      .border(0.75.dp, palette.ruleSubtle, MaterialTheme.shapes.small)
                      .padding(horizontal = 12.dp, vertical = 9.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Column(modifier = Modifier.weight(1f)) {
              Text(
                  text = bin.displayName,
                  style = MaterialTheme.typography.bodyMedium,
                  color = palette.ink,
              )
              Text(
                  text = bin.role,
                  style = MaterialTheme.typography.labelSmall,
                  color = palette.inkFaded,
              )
            }
            Text(
                text =
                    if (bin.isPresent) {
                      "${String.format("%.1f", bin.sizeBytes / (1024.0 * 1024.0))} MB"
                    } else {
                      "Not bundled"
                    },
                style = MaterialTheme.typography.labelMedium,
                color = if (bin.isPresent) palette.pine else palette.vermilion,
            )
          }
        }
      }

      item {
        HorizontalDivider(color = palette.rule)
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "Optional remote OpenCode server URL",
            style = MaterialTheme.typography.titleSmall,
            color = palette.brass,
        )
        Text(
            text = "Leave blank to always use the on-device ARM64 engine.",
            style = MaterialTheme.typography.labelSmall,
            color = palette.inkMuted,
        )
        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
          OutlinedTextField(
              value = remoteUrlInput,
              onValueChange = { remoteUrlInput = it },
              placeholder = { Text("http://192.168.1.10:4096") },
              singleLine = true,
              modifier = Modifier.weight(1f).testTag("remote_server_url_input"),
          )
          Surface(
              onClick = { onSaveRemoteUrl(remoteUrlInput) },
              color = palette.ink,
              shape = MaterialTheme.shapes.small,
              modifier = Modifier.testTag("save_remote_url_button"),
          ) {
            Text(
                text = "Apply",
                style = MaterialTheme.typography.labelLarge,
                color = palette.paperBright,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 14.dp),
            )
          }
        }
      }

      item {
        HorizontalDivider(color = palette.rule)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
              text = "Live engine log (${state.engine.logs.size})",
              style = MaterialTheme.typography.titleSmall,
              color = palette.brass,
          )
          Row {
            IconButton(
                onClick = onCopyLogs,
                modifier = Modifier.testTag("copy_engine_logs_button"),
            ) {
              Icon(
                  imageVector = Icons.Outlined.ContentCopy,
                  contentDescription = stringResource(R.string.cd_copy_logs),
                  tint = palette.inkMuted,
              )
            }
            IconButton(
                onClick = onClearLogs,
                modifier = Modifier.testTag("clear_engine_logs_button"),
            ) {
              Icon(
                  imageVector = Icons.Outlined.DeleteOutline,
                  contentDescription = "Clear logs",
                  tint = palette.inkMuted,
              )
            }
          }
        }
        Column(
            modifier =
                Modifier.fillMaxWidth()
                    .heightIn(min = 90.dp, max = 220.dp)
                    .background(palette.vellum, MaterialTheme.shapes.small)
                    .border(1.dp, palette.rule, MaterialTheme.shapes.small)
                    .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
          if (state.engine.logs.isEmpty()) {
            Text(
                text = "No log lines recorded yet.",
                style = CodeExcerptStyle,
                color = palette.inkFaded,
            )
          } else {
            state.engine.logs.takeLast(25).forEach { entry ->
              val c =
                  when (entry.level) {
                    LogLevel.ERROR -> palette.vermilion
                    LogLevel.WARN -> palette.brass
                    else -> palette.ink
                  }
              Text(
                  text = entry.message,
                  style = CodeExcerptStyle,
                  color = c,
                  maxLines = 3,
                  overflow = TextOverflow.Ellipsis,
              )
            }
          }
        }
        Spacer(modifier = Modifier.height(28.dp))
      }
    }
  }
}

fun shortWorkspaceName(path: String): String {
  if (path.isBlank()) return "workspace"
  return File(path).name.ifBlank { path }
}
