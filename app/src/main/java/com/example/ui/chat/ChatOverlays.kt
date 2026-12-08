package com.example.ui.chat

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.engine.AppThemeMode
import com.example.engine.EngineState
import com.example.engine.LogLevel
import com.example.engine.SetupStepStatus
import com.example.opencode.OpenCodeAgent
import com.example.opencode.OpenCodeModel
import com.example.ui.ChatUiState
import com.example.ui.theme.CodeBlockStyle
import com.example.ui.theme.LocalOpencodePalette
import com.example.ui.theme.MonoPillStyle
import java.io.File

/**
 * Slide-in Conversations & Workspace Drawer inspired by the uploaded HTML design.
 */
@Composable
fun ConversationsDrawerPanel(
    state: ChatUiState,
    onClose: () -> Unit,
    onSearchChange: (String) -> Unit,
    onNewChat: () -> Unit,
    onSelectSession: (String) -> Unit,
    onDeleteSession: (String) -> Unit,
    onSelectWorkspace: (String) -> Unit,
    onCreateWorkspace: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onExportChat: () -> Unit,
    modifier: Modifier = Modifier,
) {
  val palette = LocalOpencodePalette.current
  var newFolderName by remember { mutableStateOf("") }

  Column(
      modifier =
          modifier
              .width(310.dp)
              .fillMaxHeight()
              .background(palette.surface)
              .statusBarsPadding()
              .navigationBarsPadding(),
  ) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 18.dp, end = 8.dp, top = 12.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
          text = "Conversations",
          style = MaterialTheme.typography.titleLarge,
          color = palette.text,
          modifier = Modifier.weight(1f),
      )
      IconButton(onClick = onNewChat, modifier = Modifier.testTag("drawer_new_chat_btn")) {
        Icon(
            imageVector = Icons.Outlined.Add,
            contentDescription = stringResource(R.string.cd_new_chat),
            tint = palette.textDim,
        )
      }
      IconButton(onClick = onClose, modifier = Modifier.testTag("drawer_close_btn")) {
        Icon(
            imageVector = Icons.Outlined.Close,
            contentDescription = stringResource(R.string.cd_close),
            tint = palette.textDim,
        )
      }
    }
    HorizontalDivider(color = palette.border)

    OutlinedTextField(
        value = state.searchQuery,
        onValueChange = onSearchChange,
        placeholder = { Text("Search conversations…", style = MaterialTheme.typography.bodySmall) },
        leadingIcon = {
          Icon(
              imageVector = Icons.Outlined.Search,
              contentDescription = null,
              tint = palette.muted,
              modifier = Modifier.size(18.dp),
          )
        },
        singleLine = true,
        shape = RoundedCornerShape(10.dp),
        modifier =
            Modifier.fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp)
                .testTag("drawer_search_input"),
    )

    LazyColumn(
        modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      if (state.filteredSessions.isEmpty()) {
        item {
          Text(
              text =
                  if (state.searchQuery.isNotBlank()) "No matching conversations."
                  else "No conversations yet. Start chatting to save sessions automatically.",
              style = MaterialTheme.typography.bodySmall,
              color = palette.faint,
              modifier = Modifier.padding(horizontal = 10.dp, vertical = 20.dp),
          )
        }
      } else {
        items(state.filteredSessions, key = { it.id }) { session ->
          val isActive = session.id == state.activeSessionId
          Row(
              modifier =
                  Modifier.fillMaxWidth()
                      .testTag("drawer_session_${session.id}")
                      .clip(RoundedCornerShape(12.dp))
                      .background(if (isActive) palette.accentSoft else Color.Transparent)
                      .clickable { onSelectSession(session.id) }
                      .padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
              verticalAlignment = Alignment.CenterVertically,
          ) {
            Column(modifier = Modifier.weight(1f)) {
              Text(
                  text = session.title,
                  style = MaterialTheme.typography.titleSmall,
                  color = if (isActive) palette.accent else palette.text,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
              )
              Text(
                  text = formatRelativeTime(session.updatedAtMs.takeIf { it > 0L } ?: session.createdAtMs),
                  style = MaterialTheme.typography.labelSmall,
                  color = palette.faint,
                  modifier = Modifier.padding(top = 2.dp),
              )
            }
            IconButton(
                onClick = { onDeleteSession(session.id) },
                modifier = Modifier.size(34.dp).testTag("drawer_delete_${session.id}"),
            ) {
              Icon(
                  imageVector = Icons.Outlined.DeleteOutline,
                  contentDescription = stringResource(R.string.cd_delete_session),
                  tint = palette.muted,
                  modifier = Modifier.size(16.dp),
              )
            }
          }
        }
      }

      item {
        Spacer(modifier = Modifier.height(10.dp))
        HorizontalDivider(color = palette.border)
        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = "Private Workspace",
            style = MaterialTheme.typography.labelMedium,
            color = palette.muted,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
      }

      items(state.workspaceFolders, key = { it.absolutePath }) { folder ->
        val selected = folder.absolutePath == state.activeWorkspacePath
        Row(
            modifier =
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (selected) palette.surface3 else Color.Transparent)
                    .clickable { onSelectWorkspace(folder.absolutePath) }
                    .padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Icon(
              imageVector = Icons.Outlined.Folder,
              contentDescription = null,
              tint = if (selected) palette.green else palette.muted,
              modifier = Modifier.size(17.dp),
          )
          Column(modifier = Modifier.weight(1f)) {
            Text(
                text = folder.name,
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                color = palette.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text =
                    "${folder.fileCount} item${if (folder.fileCount == 1) "" else "s"}" +
                        if (folder.isGitRepo) " · git" else "",
                style = MaterialTheme.typography.labelSmall,
                color = palette.faint,
            )
          }
          if (selected) {
            Icon(
                imageVector = Icons.Outlined.Check,
                contentDescription = "Selected workspace",
                tint = palette.green,
                modifier = Modifier.size(16.dp),
            )
          }
        }
      }

      item {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
          OutlinedTextField(
              value = newFolderName,
              onValueChange = { newFolderName = it },
              placeholder = { Text("New project folder", style = MaterialTheme.typography.bodySmall) },
              singleLine = true,
              shape = RoundedCornerShape(10.dp),
              modifier = Modifier.weight(1f).testTag("drawer_new_folder_input"),
          )
          Surface(
              onClick = {
                if (newFolderName.isNotBlank()) {
                  onCreateWorkspace(newFolderName)
                  newFolderName = ""
                }
              },
              color = palette.surface3,
              shape = RoundedCornerShape(10.dp),
              modifier =
                  Modifier.testTag("drawer_create_folder_btn")
                      .border(1.dp, palette.borderStrong, RoundedCornerShape(10.dp)),
          ) {
            Icon(
                imageVector = Icons.Outlined.CreateNewFolder,
                contentDescription = "Create folder",
                tint = palette.text,
                modifier = Modifier.padding(12.dp).size(20.dp),
            )
          }
        }
      }
    }

    HorizontalDivider(color = palette.border)
    Row(
        modifier = Modifier.fillMaxWidth().padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Surface(
          onClick = onOpenSettings,
          color = palette.surface2,
          shape = RoundedCornerShape(10.dp),
          modifier =
              Modifier.weight(1f)
                  .testTag("drawer_settings_btn")
                  .border(1.dp, palette.border, RoundedCornerShape(10.dp)),
      ) {
        Row(
            modifier = Modifier.padding(vertical = 11.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
          Icon(
              imageVector = Icons.Outlined.Settings,
              contentDescription = null,
              tint = palette.textDim,
              modifier = Modifier.size(15.dp),
          )
          Spacer(modifier = Modifier.width(6.dp))
          Text(
              text = "Settings",
              style = MaterialTheme.typography.labelLarge,
              color = palette.textDim,
          )
        }
      }

      Surface(
          onClick = onExportChat,
          color = palette.surface2,
          shape = RoundedCornerShape(10.dp),
          modifier =
              Modifier.weight(1f)
                  .testTag("drawer_export_btn")
                  .border(1.dp, palette.border, RoundedCornerShape(10.dp)),
      ) {
        Row(
            modifier = Modifier.padding(vertical = 11.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
          Icon(
              imageVector = Icons.Outlined.Share,
              contentDescription = null,
              tint = palette.textDim,
              modifier = Modifier.size(15.dp),
          )
          Spacer(modifier = Modifier.width(6.dp))
          Text(
              text = "Export",
              style = MaterialTheme.typography.labelLarge,
              color = palette.textDim,
          )
        }
      }
    }
  }
}

/**
 * First-Install Setup & Download Sheet:
 * Real downloads (Mozilla CA certs + OpenCode models.dev catalog), private workspace provisioning,
 * ARM64 engine verification, and direct bundled ARM64 APK link if running an unbundled preview build.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FirstRunSetupSheet(
    state: ChatUiState,
    onDismiss: () -> Unit,
    onRunSetup: () -> Unit,
    onCheckLatestApk: () -> Unit,
    onOpenSettings: () -> Unit,
) {
  val palette = LocalOpencodePalette.current
  val context = LocalContext.current
  val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

  ModalBottomSheet(
      onDismissRequest = onDismiss,
      sheetState = sheetState,
      containerColor = palette.surface,
      contentColor = palette.text,
      shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
  ) {
    LazyColumn(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      item {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          TerminalBrandBadge(size = 44.dp, cornerRadius = 14.dp, fontSizeSp = 15f)
          Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "Set up OpencodeX",
                style = MaterialTheme.typography.headlineSmall,
                color = palette.text,
            )
            Text(
                text = state.setup.statusHeadline,
                style = MaterialTheme.typography.bodySmall,
                color = palette.muted,
            )
          }
        }
      }

      if (state.setup.isRunning || state.setup.overallProgress > 0f) {
        item {
          LinearProgressIndicator(
              progress = { state.setup.overallProgress.coerceIn(0f, 1f) },
              color = palette.accent,
              trackColor = palette.surface3,
              modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(99.dp)),
          )
        }
      }

      items(state.setup.steps, key = { it.id }) { step ->
        Row(
            modifier =
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.surface2)
                    .border(1.dp, palette.border, RoundedCornerShape(12.dp))
                    .padding(12.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Box(modifier = Modifier.padding(top = 2.dp)) {
            when (step.status) {
              SetupStepStatus.RUNNING -> {
                CircularProgressIndicator(
                    color = palette.accent,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(18.dp),
                )
              }
              SetupStepStatus.DONE -> {
                Icon(
                    imageVector = Icons.Outlined.CheckCircle,
                    contentDescription = "Done",
                    tint = palette.green,
                    modifier = Modifier.size(18.dp),
                )
              }
              SetupStepStatus.WARNING -> {
                Icon(
                    imageVector = Icons.Outlined.WarningAmber,
                    contentDescription = "Notice",
                    tint = palette.amber,
                    modifier = Modifier.size(18.dp),
                )
              }
              SetupStepStatus.FAILED -> {
                Icon(
                    imageVector = Icons.Outlined.ErrorOutline,
                    contentDescription = "Failed",
                    tint = palette.red,
                    modifier = Modifier.size(18.dp),
                )
              }
              SetupStepStatus.PENDING -> {
                Box(
                    modifier =
                        Modifier.size(18.dp)
                            .border(1.5.dp, palette.faint, CircleShape)
                )
              }
            }
          }
          Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                text = step.title,
                style = MaterialTheme.typography.titleSmall,
                color = palette.text,
            )
            Text(
                text = step.detail,
                style = MaterialTheme.typography.bodySmall,
                color = palette.muted,
            )
            val stepProg = step.progress
            if (step.status == SetupStepStatus.RUNNING && stepProg != null && stepProg > 0f && stepProg < 1f) {
              LinearProgressIndicator(
                  progress = { stepProg },
                  color = palette.green,
                  trackColor = palette.surface3,
                  modifier =
                      Modifier.fillMaxWidth()
                          .padding(top = 4.dp)
                          .height(4.dp)
                          .clip(RoundedCornerShape(99.dp)),
              )
            }
          }
        }
      }

      if (state.setup.needsBundledApk) {
        item {
          val rel = state.setup.latestRelease
          Column(
              modifier =
                  Modifier.fillMaxWidth()
                      .clip(RoundedCornerShape(14.dp))
                      .background(palette.amber.copy(alpha = 0.10f))
                      .border(1.dp, palette.amber.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
                      .padding(14.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Text(
                text = "ARM64 GitHub Release APK required for local Go Bridge",
                style = MaterialTheme.typography.titleSmall,
                color = palette.amber,
            )
            Text(
                text =
                    "This preview build does not contain the compiled ARM64 Go bridge (libbridge.so). Install the lean ARM64 APK (~15 MB) from GitHub Releases — on first launch it downloads & patches Termux Linux (~32 MB) and native Bionic OpenCode v2.4.6 (~68 MB) automatically.",
                style = MaterialTheme.typography.bodySmall,
                color = palette.textDim,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              if (rel != null) {
                Surface(
                    onClick = {
                      runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(rel.downloadUrl)))
                      }
                    },
                    color = palette.accent,
                    shape = RoundedCornerShape(9.dp),
                    modifier = Modifier.testTag("download_bundled_apk_button"),
                ) {
                  val mb = String.format("%.1f", rel.sizeBytes / (1024.0 * 1024.0))
                  Text(
                      text = "Download ${rel.tagName} APK ($mb MB)",
                      style = MaterialTheme.typography.labelLarge,
                      color = Color.White,
                      modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                  )
                }
              } else {
                Surface(
                    onClick = onCheckLatestApk,
                    color = palette.surface3,
                    shape = RoundedCornerShape(9.dp),
                    modifier = Modifier.border(1.dp, palette.borderStrong, RoundedCornerShape(9.dp)),
                ) {
                  Text(
                      text = "Check latest ARM64 APK",
                      style = MaterialTheme.typography.labelLarge,
                      color = palette.text,
                      modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                  )
                }
              }
              Surface(
                  onClick = onOpenSettings,
                  color = palette.surface3,
                  shape = RoundedCornerShape(9.dp),
                  modifier = Modifier.border(1.dp, palette.borderStrong, RoundedCornerShape(9.dp)),
              ) {
                Text(
                    text = "Remote URL",
                    style = MaterialTheme.typography.labelLarge,
                    color = palette.text,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                )
              }
            }
          }
        }
      }

      item {
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Surface(
              onClick = onDismiss,
              color = palette.surface2,
              shape = RoundedCornerShape(12.dp),
              modifier =
                  Modifier.weight(1f)
                      .border(1.dp, palette.border, RoundedCornerShape(12.dp))
                      .testTag("setup_later_button"),
          ) {
            Box(
                modifier = Modifier.padding(vertical = 13.dp),
                contentAlignment = Alignment.Center,
            ) {
              Text(
                  text = if (state.setup.isCompleted) "Done" else "Later",
                  style = MaterialTheme.typography.labelLarge,
                  color = palette.textDim,
              )
            }
          }

          Box(
              modifier =
                  Modifier.weight(1.6f)
                      .testTag("setup_start_download_button")
                      .clip(RoundedCornerShape(12.dp))
                      .background(
                          Brush.linearGradient(listOf(palette.accent, palette.accentSecondary))
                      )
                      .clickable(enabled = !state.setup.isRunning) { onRunSetup() }
                      .padding(vertical = 13.dp),
              contentAlignment = Alignment.Center,
          ) {
            Text(
                text =
                    when {
                      state.setup.isRunning -> "Downloading & setting up…"
                      state.setup.isCompleted -> "Re-run setup & update"
                      else -> "Set up & download all"
                    },
                style = MaterialTheme.typography.labelLarge,
                color = Color.White,
            )
          }
        }
      }
    }
  }
}

/**
 * Model & Agent Quick Picker Sheet opened from the AppBar model pill.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelPickerSheet(
    state: ChatUiState,
    onDismiss: () -> Unit,
    onSelectAgent: (String) -> Unit,
    onSelectModel: (OpenCodeModel) -> Unit,
    onOpenSettings: () -> Unit,
) {
  val palette = LocalOpencodePalette.current
  val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
  val freeModels = remember(state.models) { state.models.filter { it.isFree } }
  val otherModels = remember(state.models) { state.models.filterNot { it.isFree } }

  ModalBottomSheet(
      onDismissRequest = onDismiss,
      sheetState = sheetState,
      containerColor = palette.surface,
      contentColor = palette.text,
      shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
  ) {
    LazyColumn(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      item {
        Text(
            text = "Model & Agent Mode",
            style = MaterialTheme.typography.headlineSmall,
            color = palette.text,
        )
        Text(
            text = "OpenCode's free models work without logging in or adding an API key.",
            style = MaterialTheme.typography.bodySmall,
            color = palette.muted,
            modifier = Modifier.padding(top = 2.dp),
        )
      }

      item {
        val agents =
            state.agents.ifEmpty {
              listOf(
                  OpenCodeAgent("build", "Build", "Edits files & runs tools"),
                  OpenCodeAgent("plan", "Plan", "Reads & plans safely"),
              )
            }
        Row(
            modifier =
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.surface2)
                    .border(1.dp, palette.border, RoundedCornerShape(12.dp))
                    .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
          agents.take(3).forEach { agent ->
            val selected = agent.id.equals(state.selectedAgentId, ignoreCase = true)
            Box(
                modifier =
                    Modifier.weight(1f)
                        .testTag("picker_agent_${agent.id}")
                        .clip(RoundedCornerShape(9.dp))
                        .background(if (selected) palette.surface3 else Color.Transparent)
                        .clickable { onSelectAgent(agent.id) }
                        .padding(vertical = 9.dp),
                contentAlignment = Alignment.Center,
            ) {
              Text(
                  text = agent.name,
                  style = MaterialTheme.typography.labelLarge,
                  color = if (selected) palette.text else palette.muted,
              )
            }
          }
        }
      }

      item {
        Text(
            text = "Free models — no login needed (${freeModels.size})",
            style = MaterialTheme.typography.labelLarge,
            color = palette.green,
            modifier = Modifier.padding(top = 4.dp),
        )
      }

      if (freeModels.isEmpty()) {
        item {
          Text(
              text =
                  if (state.isServerConnected) {
                    "No free models reported yet. Try reconnecting in Settings."
                  } else {
                    "Run setup & start the local OpenCode engine to load free models."
                  },
              style = MaterialTheme.typography.bodySmall,
              color = palette.muted,
          )
        }
      } else {
        items(freeModels, key = { "${it.providerID}/${it.id}" }) { model ->
          ModelRowCard(
              model = model,
              selected =
                  state.selectedModel?.id == model.id &&
                      state.selectedModel?.providerID == model.providerID,
              onClick = { onSelectModel(model) },
          )
        }
      }

      if (otherModels.isNotEmpty()) {
        item {
          Text(
              text = "Other available models (${otherModels.size})",
              style = MaterialTheme.typography.labelLarge,
              color = palette.textDim,
              modifier = Modifier.padding(top = 6.dp),
          )
        }
        items(otherModels.take(30), key = { "${it.providerID}/${it.id}" }) { model ->
          ModelRowCard(
              model = model,
              selected =
                  state.selectedModel?.id == model.id &&
                      state.selectedModel?.providerID == model.providerID,
              onClick = { onSelectModel(model) },
          )
        }
      }

      item {
        Surface(
            onClick = onOpenSettings,
            color = palette.surface2,
            shape = RoundedCornerShape(10.dp),
            modifier =
                Modifier.fillMaxWidth()
                    .padding(top = 4.dp, bottom = 24.dp)
                    .border(1.dp, palette.border, RoundedCornerShape(10.dp)),
        ) {
          Row(
              modifier = Modifier.padding(12.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Icon(
                imageVector = Icons.Outlined.Key,
                contentDescription = null,
                tint = palette.accent,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = "Add optional provider API keys in Settings",
                style = MaterialTheme.typography.labelLarge,
                color = palette.textDim,
            )
          }
        }
      }
    }
  }
}

@Composable
private fun ModelRowCard(
    model: OpenCodeModel,
    selected: Boolean,
    onClick: () -> Unit,
) {
  val palette = LocalOpencodePalette.current
  Row(
      modifier =
          Modifier.fillMaxWidth()
              .testTag("model_item_${model.id}")
              .clip(RoundedCornerShape(12.dp))
              .background(if (selected) palette.accentSoft else palette.surface2)
              .border(
                  1.dp,
                  if (selected) palette.accent else palette.border,
                  RoundedCornerShape(12.dp),
              )
              .clickable(onClick = onClick)
              .padding(horizontal = 12.dp, vertical = 11.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    Column(modifier = Modifier.weight(1f)) {
      Text(
          text = model.name,
          style = MaterialTheme.typography.titleSmall,
          color = palette.text,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
      )
      Text(
          text =
              buildList {
                    add(model.providerID)
                    if (model.contextLimit > 0) add("${model.contextLimit / 1000}k ctx")
                  }
                  .joinToString(" · "),
          style = MaterialTheme.typography.labelSmall,
          color = palette.muted,
      )
    }
    if (model.isFree) {
      Text(
          text = "Free",
          style = MonoPillStyle,
          color = palette.green,
          modifier =
              Modifier.clip(RoundedCornerShape(6.dp))
                  .background(palette.green.copy(alpha = 0.12f))
                  .padding(horizontal = 7.dp, vertical = 3.dp),
      )
    }
    if (selected) {
      Icon(
          imageVector = Icons.Outlined.Check,
          contentDescription = "Selected",
          tint = palette.accent,
          modifier = Modifier.size(18.dp),
      )
    }
  }
}

/**
 * Full Settings & Local Engine Sheet matching the uploaded HTML layout.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(
    state: ChatUiState,
    onDismiss: () -> Unit,
    onOpenSetup: () -> Unit,
    onStartEngine: () -> Unit,
    onStopEngine: () -> Unit,
    onRestartEngine: () -> Unit,
    onReconnect: () -> Unit,
    onSetTheme: (AppThemeMode) -> Unit,
    onSaveRemoteUrl: (String) -> Unit,
    onAddApiKey: (provider: String, key: String) -> Unit,
    onDeleteCredential: (String) -> Unit,
    onCopyLogs: () -> Unit,
    onClearLogs: () -> Unit,
    onResetAll: () -> Unit,
) {
  val palette = LocalOpencodePalette.current
  val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
  var remoteUrl by remember(state.providerConfig.remoteServerUrl) {
    mutableStateOf(state.providerConfig.remoteServerUrl)
  }
  var providerId by remember { mutableStateOf("anthropic") }
  var apiKey by remember { mutableStateOf("") }

  ModalBottomSheet(
      onDismissRequest = onDismiss,
      sheetState = sheetState,
      containerColor = palette.bg,
      contentColor = palette.text,
      shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
  ) {
    LazyColumn(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
      item {
        Text(
            text = "Settings",
            style = MaterialTheme.typography.headlineSmall,
            color = palette.text,
        )
      }

      // Theme Segmented Control (Dark / Light / System)
      item {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          Text(text = "Theme", style = MaterialTheme.typography.titleSmall, color = palette.textDim)
          Row(
              modifier =
                  Modifier.fillMaxWidth()
                      .clip(RoundedCornerShape(11.dp))
                      .background(palette.surface2)
                      .border(1.dp, palette.border, RoundedCornerShape(11.dp))
                      .padding(4.dp),
              horizontalArrangement = Arrangement.spacedBy(4.dp),
          ) {
            listOf(
                AppThemeMode.DARK to "Dark",
                AppThemeMode.LIGHT to "Light",
                AppThemeMode.SYSTEM to "System",
            ).forEach { (mode, label) ->
              val active = state.providerConfig.themeMode == mode
              Box(
                  modifier =
                      Modifier.weight(1f)
                          .testTag("theme_btn_${mode.wireValue}")
                          .clip(RoundedCornerShape(8.dp))
                          .background(if (active) palette.surface3 else Color.Transparent)
                          .clickable { onSetTheme(mode) }
                          .padding(vertical = 9.dp),
                  contentAlignment = Alignment.Center,
              ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (active) palette.text else palette.muted,
                )
              }
            }
          }
        }
      }

      // Local Engine & First-Run Setup Controls
      item {
        Column(
            modifier =
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(palette.surface2)
                    .border(1.dp, palette.border, RoundedCornerShape(14.dp))
                    .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Text(
              text = "Local Go Bridge & OpenCode Engine",
              style = MaterialTheme.typography.titleSmall,
              color = palette.text,
          )
          val statusDesc =
              when (val st = state.engine.state) {
                is EngineState.Running -> "Bridge 127.0.0.1:${st.port} -> Bionic OpenCode :${st.proxyPort}"
                is EngineState.Starting -> st.stage
                is EngineState.Error -> "${st.message} — ${st.details}"
                EngineState.Stopped -> "Local bridge & OpenCode are stopped."
              }
          Text(
              text = statusDesc,
              style = MaterialTheme.typography.bodySmall,
              color = palette.muted,
          )

          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val running = state.engine.state is EngineState.Running
            Surface(
                onClick = if (running) onRestartEngine else onStartEngine,
                color = palette.accent,
                shape = RoundedCornerShape(9.dp),
                modifier = Modifier.weight(1f).testTag("settings_start_engine_btn"),
            ) {
              Row(
                  modifier = Modifier.padding(vertical = 10.dp),
                  horizontalArrangement = Arrangement.Center,
                  verticalAlignment = Alignment.CenterVertically,
              ) {
                Icon(
                    imageVector = if (running) Icons.Outlined.Refresh else Icons.Outlined.PlayArrow,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(5.dp))
                Text(
                    text = if (running) "Restart" else "Start",
                    style = MaterialTheme.typography.labelLarge,
                    color = Color.White,
                )
              }
            }

            if (running) {
              Surface(
                  onClick = onStopEngine,
                  color = palette.red.copy(alpha = 0.14f),
                  shape = RoundedCornerShape(9.dp),
                  modifier =
                      Modifier.border(1.dp, palette.red.copy(alpha = 0.35f), RoundedCornerShape(9.dp)),
              ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                  Icon(
                      imageVector = Icons.Outlined.Stop,
                      contentDescription = null,
                      tint = palette.red,
                      modifier = Modifier.size(16.dp),
                  )
                  Spacer(modifier = Modifier.width(4.dp))
                  Text(text = "Stop", style = MaterialTheme.typography.labelLarge, color = palette.red)
                }
              }
            }

            Surface(
                onClick = onReconnect,
                color = palette.surface3,
                shape = RoundedCornerShape(9.dp),
                modifier = Modifier.border(1.dp, palette.borderStrong, RoundedCornerShape(9.dp)),
            ) {
              Text(
                  text = "Sync",
                  style = MaterialTheme.typography.labelLarge,
                  color = palette.text,
                  modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
              )
            }
          }

          Surface(
              onClick = onOpenSetup,
              color = palette.accentSoft,
              shape = RoundedCornerShape(9.dp),
              modifier =
                  Modifier.fillMaxWidth()
                      .testTag("settings_run_setup_btn")
                      .border(1.dp, palette.accentSoftStrong, RoundedCornerShape(9.dp)),
          ) {
            Row(
                modifier = Modifier.padding(vertical = 10.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
              Icon(
                  imageVector = Icons.Outlined.Download,
                  contentDescription = null,
                  tint = palette.accent,
                  modifier = Modifier.size(16.dp),
              )
              Spacer(modifier = Modifier.width(6.dp))
              Text(
                  text = "Setup & download runtime assets",
                  style = MaterialTheme.typography.labelLarge,
                  color = palette.accent,
              )
            }
          }
        }
      }

      // Optional Remote OpenCode Server URL
      item {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Text(
              text = "Remote OpenCode Server URL (optional)",
              style = MaterialTheme.typography.titleSmall,
              color = palette.textDim,
          )
          Row(
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              verticalAlignment = Alignment.CenterVertically,
          ) {
            OutlinedTextField(
                value = remoteUrl,
                onValueChange = { remoteUrl = it },
                placeholder = { Text("Leave blank for on-device engine") },
                singleLine = true,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.weight(1f).testTag("settings_remote_url_input"),
            )
            Surface(
                onClick = { onSaveRemoteUrl(remoteUrl) },
                color = palette.surface3,
                shape = RoundedCornerShape(10.dp),
                modifier =
                    Modifier.testTag("settings_save_remote_btn")
                        .border(1.dp, palette.borderStrong, RoundedCornerShape(10.dp)),
            ) {
              Text(
                  text = "Save",
                  style = MaterialTheme.typography.labelLarge,
                  color = palette.text,
                  modifier = Modifier.padding(horizontal = 14.dp, vertical = 14.dp),
              )
            }
          }
        }
      }

      // Optional Provider API Keys
      item {
        Column(
            modifier =
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(palette.surface2)
                    .border(1.dp, palette.border, RoundedCornerShape(14.dp))
                    .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Text(
              text = "Optional Provider API Keys",
              style = MaterialTheme.typography.titleSmall,
              color = palette.text,
          )
          Text(
              text = "Free OpenCode models require no key. Add keys below only if you want paid providers (anthropic, openai, google, openrouter).",
              style = MaterialTheme.typography.bodySmall,
              color = palette.muted,
          )
          OutlinedTextField(
              value = providerId,
              onValueChange = { providerId = it },
              label = { Text("Provider ID") },
              singleLine = true,
              shape = RoundedCornerShape(10.dp),
              modifier = Modifier.fillMaxWidth().testTag("settings_provider_input"),
          )
          OutlinedTextField(
              value = apiKey,
              onValueChange = { apiKey = it },
              label = { Text("API key") },
              singleLine = true,
              visualTransformation = PasswordVisualTransformation(),
              shape = RoundedCornerShape(10.dp),
              modifier = Modifier.fillMaxWidth().testTag("settings_apikey_input"),
          )
          Surface(
              onClick = {
                onAddApiKey(providerId, apiKey)
                apiKey = ""
              },
              color = palette.accent,
              shape = RoundedCornerShape(9.dp),
              modifier = Modifier.testTag("settings_save_key_btn"),
          ) {
            Text(
                text = "Save API key",
                style = MaterialTheme.typography.labelLarge,
                color = Color.White,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            )
          }

          state.credentials.forEach { cred ->
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
              Text(
                  text = "${cred.integrationID} (${cred.label})",
                  style = MonoPillStyle,
                  color = palette.textDim,
              )
              IconButton(onClick = { onDeleteCredential(cred.id) }) {
                Icon(
                    imageVector = Icons.Outlined.DeleteOutline,
                    contentDescription = "Delete key",
                    tint = palette.red,
                    modifier = Modifier.size(18.dp),
                )
              }
            }
          }
        }
      }

      // Live Engine Logs
      item {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Row(
              modifier = Modifier.fillMaxWidth(),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Text(
                text = "Engine Logs (${state.engine.logs.size})",
                style = MaterialTheme.typography.titleSmall,
                color = palette.textDim,
            )
            Row {
              IconButton(onClick = onCopyLogs) {
                Icon(
                    imageVector = Icons.Outlined.ContentCopy,
                    contentDescription = "Copy logs",
                    tint = palette.muted,
                    modifier = Modifier.size(18.dp),
                )
              }
              IconButton(onClick = onClearLogs) {
                Icon(
                    imageVector = Icons.Outlined.DeleteOutline,
                    contentDescription = "Clear logs",
                    tint = palette.muted,
                    modifier = Modifier.size(18.dp),
                )
              }
            }
          }
          Column(
              modifier =
                  Modifier.fillMaxWidth()
                      .heightIn(min = 80.dp, max = 180.dp)
                      .clip(RoundedCornerShape(10.dp))
                      .background(palette.codeBg)
                      .border(1.dp, palette.border, RoundedCornerShape(10.dp))
                      .padding(10.dp),
              verticalArrangement = Arrangement.spacedBy(3.dp),
          ) {
            if (state.engine.logs.isEmpty()) {
              Text(text = "No log output yet.", style = CodeBlockStyle, color = palette.faint)
            } else {
              state.engine.logs.takeLast(20).forEach { entry ->
                val color =
                    when (entry.level) {
                      LogLevel.ERROR -> palette.red
                      LogLevel.WARN -> palette.amber
                      else -> palette.textDim
                    }
                Text(
                    text = entry.message,
                    style = CodeBlockStyle,
                    color = color,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
              }
            }
          }
        }
      }

      // Danger Zone matching uploaded HTML
      item {
        Column(
            modifier =
                Modifier.fillMaxWidth()
                    .padding(bottom = 26.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.red.copy(alpha = 0.08f))
                    .border(1.dp, palette.red.copy(alpha = 0.25f), RoundedCornerShape(12.dp))
                    .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Text(
              text = "Danger zone",
              style = MaterialTheme.typography.titleSmall,
              color = palette.red,
          )
          Text(
              text = "Reset local settings, remote URL, and re-run first-time setup.",
              style = MaterialTheme.typography.bodySmall,
              color = palette.textDim,
          )
          Surface(
              onClick = onResetAll,
              color = Color.Transparent,
              shape = RoundedCornerShape(8.dp),
              modifier =
                  Modifier.testTag("settings_reset_all_btn")
                      .border(1.dp, palette.red.copy(alpha = 0.45f), RoundedCornerShape(8.dp)),
          ) {
            Text(
                text = "Reset settings",
                style = MaterialTheme.typography.labelLarge,
                color = palette.red,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
            )
          }
        }
      }
    }
  }
}

fun shortWorkspaceLabel(path: String): String {
  if (path.isBlank()) return "workspace"
  return File(path).name.ifBlank { path }
}

private fun formatRelativeTime(ts: Long): String {
  if (ts <= 0L) return "just now"
  val diffSec = ((System.currentTimeMillis() - ts) / 1000L).coerceAtLeast(0L)
  return when {
    diffSec < 60L -> "now"
    diffSec < 3600L -> "${diffSec / 60L}m ago"
    diffSec < 86400L -> "${diffSec / 3600L}h ago"
    else -> "${diffSec / 86400L}d ago"
  }
}
