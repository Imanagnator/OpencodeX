package dev.ocodex.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.IosShare
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ocodex.BuildConfig
import dev.ocodex.engine.AgentMode
import dev.ocodex.engine.AppThemeMode
import dev.ocodex.engine.ProjectSpace
import dev.ocodex.engine.ByoakHarnessProfile
import dev.ocodex.engine.EngineSnapshot
import dev.ocodex.engine.EngineState
import dev.ocodex.engine.LogLevel
import dev.ocodex.engine.ProviderConfig
import dev.ocodex.engine.RuntimeEnvironment
import dev.ocodex.engine.SetupSnapshot
import dev.ocodex.engine.SetupStepItem
import dev.ocodex.engine.SetupStepStatus
import dev.ocodex.opencode.OpenCodeCredential
import dev.ocodex.opencode.OpenCodeMessage
import dev.ocodex.opencode.OpenCodeModel
import dev.ocodex.opencode.OpenCodeSession
import dev.ocodex.ui.ChatUiState
import dev.ocodex.ui.theme.JetBrainsMonoFamily
import dev.ocodex.ui.theme.LocalOpencodePalette
import dev.ocodex.ui.theme.MonoPillStyle
import dev.ocodex.ui.theme.PlusJakartaFamily

// ─────────────────────────────────────────────────────────────────────────────
// Shared sheet scaffolding
// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun StudioSheet(
    title: String,
    subtitle: String? = null,
    onDismiss: () -> Unit,
    content: @Composable () -> Unit,
) {
  val palette = LocalOpencodePalette.current
  Box(modifier = Modifier.fillMaxSize()) {
    Box(
        modifier =
            Modifier.matchParentSize()
                .background(Color.Black.copy(alpha = 0.62f))
                .clickable(onClick = onDismiss),
    )
    Column(
        modifier =
            Modifier.fillMaxWidth()
                .align(Alignment.BottomCenter)
                .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                .background(palette.bg)
                .clickable(enabled = false) { }
                .heightIn(max = 560.dp)
                .navigationBarsPadding(),
    ) {
      Box(
          modifier =
              Modifier.align(Alignment.CenterHorizontally)
                  .padding(top = 10.dp)
                  .width(40.dp)
                  .height(4.dp)
                  .background(palette.faint, RoundedCornerShape(4.dp)),
      )
      Row(
          modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp),
          verticalAlignment = Alignment.CenterVertically,
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(
              text = title,
              style =
                  TextStyle(
                      fontFamily = PlusJakartaFamily,
                      fontWeight = FontWeight.Bold,
                      fontSize = 17.sp,
                  ),
              color = palette.text,
          )
          if (subtitle != null) {
            Text(
                text = subtitle,
                style = MonoPillStyle,
                color = palette.muted,
                modifier = Modifier.padding(top = 2.dp),
            )
          }
        }
        IconButtonLike(onClick = onDismiss) {
          Icon(Icons.Outlined.Close, contentDescription = "Close", tint = palette.textDim)
        }
      }
      Box(
          modifier = Modifier.fillMaxWidth().height(1.dp).background(palette.border),
      )
      content()
    }
  }
}

@Composable
private fun StudioFullScreen(
    title: String,
    subtitle: String? = null,
    onDismiss: () -> Unit,
    content: @Composable () -> Unit,
) {
  val palette = LocalOpencodePalette.current
  // v4.2.2: settings is a full-screen tab, not a small bottom popup — the user
  // asked for a real settings window where everything can be set up in one place.
  Column(
      modifier =
          Modifier.fillMaxSize()
              .background(palette.bg)
              .statusBarsPadding()
              .navigationBarsPadding(),
  ) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
      // v4.3.0: the official OpencodeX robot logo leads the full-screen header.
      TerminalBrandBadge(size = 27.dp, cornerRadius = 8.dp)
      Spacer(Modifier.width(10.dp))
      Column(modifier = Modifier.weight(1f)) {
        Text(
            text = title,
            style =
                TextStyle(
                    fontFamily = PlusJakartaFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 19.sp,
                ),
            color = palette.text,
        )
        if (subtitle != null) {
          Text(
              text = subtitle,
              style = MonoPillStyle,
              color = palette.muted,
              modifier = Modifier.padding(top = 2.dp),
          )
        }
      }
      IconButtonLike(onClick = onDismiss) {
        Icon(Icons.Outlined.Close, contentDescription = "Close", tint = palette.textDim)
      }
    }
    Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(palette.border))
    content()
  }
}

@Composable
internal fun IconButtonLike(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
  Box(
      modifier =
          modifier
              .size(36.dp)
              .clip(CircleShape)
              .background(Color.Transparent)
              .clickable(enabled = enabled, onClick = onClick),
      contentAlignment = Alignment.Center,
  ) {
    content()
  }
}

// ─────────────────────────────────────────────────────────────────────────────
// Conversations & workspace drawer
// ─────────────────────────────────────────────────────────────────────────────

@Composable
fun ConversationsDrawerPanel(
    state: ChatUiState,
    onClose: () -> Unit,
    onSearchChange: (String) -> Unit,
    onNewChat: () -> Unit,
    onSelectSession: (String) -> Unit,
    onDeleteSession: (String) -> Unit,
    onCompactSession: () -> Unit,
    onForkSession: () -> Unit,
    onSelectProject: (String) -> Unit,
    onCreateProject: (String) -> Unit,
    onDeleteProject: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onExportChat: () -> Unit,
    onExitApp: () -> Unit,
    onSelectHarnessProfile: (String) -> Unit,
) {
  val palette = LocalOpencodePalette.current
  var showCreateProject by rememberSaveable { mutableStateOf(false) }
  var deleteCandidateProject by remember { mutableStateOf<ProjectSpace?>(null) }
  var deleteCandidate by remember { mutableStateOf<OpenCodeSession?>(null) }
  // v4.3.0: Exit confirmation — exiting stops the engine & service and ends
  // the process, so it must never fire from a stray tap.
  var confirmExit by remember { mutableStateOf(false) }

  Box(modifier = Modifier.fillMaxSize()) {
    Column(
        modifier =
            Modifier.fillMaxSize()
                .widthIn(max = 360.dp)
                .background(palette.bg)
                .statusBarsPadding()
                .navigationBarsPadding(),
    ) {
      // Header
      Row(
          modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
          verticalAlignment = Alignment.CenterVertically,
      ) {
        TerminalBrandBadge(size = 30.dp, cornerRadius = 10.dp, fontSizeSp = 11f)
        Text(
            text = "OpencodeX",
            style =
                TextStyle(
                    fontFamily = PlusJakartaFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                ),
            color = palette.text,
            modifier = Modifier.padding(start = 10.dp).weight(1f),
        )
        IconButtonLike(onClick = onOpenSettings) {
          Icon(Icons.Outlined.Settings, contentDescription = "Settings", tint = palette.textDim)
        }
      }

      // v5.2.0: the "New chat" button moved below the conversation list, so the
      // drawer reads top-down exactly like its sections: Projects → Chats.

      // Search
      Row(
          modifier =
              Modifier.fillMaxWidth()
                  .padding(horizontal = 14.dp, vertical = 10.dp)
                  .background(palette.surface2, RoundedCornerShape(10.dp))
                  .padding(horizontal = 12.dp),
          verticalAlignment = Alignment.CenterVertically,
      ) {
        Icon(Icons.Outlined.Search, contentDescription = null, tint = palette.muted, modifier = Modifier.size(15.dp))
        BasicTextField(
            value = state.searchQuery,
            onValueChange = onSearchChange,
            singleLine = true,
            textStyle = TextStyle(fontFamily = PlusJakartaFamily, fontSize = 13.sp, color = palette.text),
            cursorBrush = SolidColor(palette.accent),
            decorationBox = { inner ->
              Box(modifier = Modifier.padding(start = 8.dp, top = 8.dp, bottom = 8.dp)) {
                if (state.searchQuery.isEmpty()) {
                  Text("Search conversations", style = TextStyle(fontSize = 12.5.sp, color = palette.faint))
                }
                inner()
              }
            },
            modifier = Modifier.weight(1f),
        )
      }

      // v4.4.0: harness agents — each agent profile is its own thread; two
      // agents can stream at the same time (busy dot) on different key pools.
      if (state.providerConfig.agentMode == AgentMode.BYOAK_HARNESS && state.harnessProfiles.isNotEmpty()) {
        SectionHeaderRow("Agent threads")
        state.harnessProfiles.forEach { profile ->
          val active = profile.id == state.activeHarnessProfileId
          val busy = profile.id in state.harnessBusy
          Row(
              modifier =
                  Modifier.fillMaxWidth()
                      .padding(horizontal = 10.dp, vertical = 2.dp)
                      .clip(RoundedCornerShape(10.dp))
                      .background(if (active) palette.accentSoft else Color.Transparent)
                      .clickable { onSelectHarnessProfile(profile.id) }
                      .padding(horizontal = 10.dp, vertical = 8.dp),
              verticalAlignment = Alignment.CenterVertically,
          ) {
            AgentIconBadge(
                agentMode = AgentMode.BYOAK_HARNESS,
                size = 20.dp,
                cornerRadius = 6.dp,
                borderColor = if (busy) palette.green else palette.border,
            )
            Column(modifier = Modifier.padding(start = 8.dp).weight(1f)) {
              Text(
                  text = profile.displayName,
                  style = MaterialTheme.typography.bodyMedium,
                  color = if (active) palette.accent else palette.text,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
              )
              Text(
                  text =
                      buildString {
                        append(profile.model.ifBlank { "no model" })
                        append("  ·  ")
                        append(profile.keyCount).append(" keys")
                      },
                  style = MonoPillStyle,
                  color = palette.faint,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
              )
            }
            if (busy) {
              Box(modifier = Modifier.size(8.dp).background(palette.green, CircleShape))
            }
          }
        }
      }

      Column(modifier = Modifier.weight(1f).fillMaxWidth()) {
        // v5.2.0: PROJECT SPACE — one named folder + one chat per project, above
        // the normal chat history. The folder IS the project's source code.
        SectionHeaderRow("Projects")
        if (state.projects.isEmpty()) {
          Text(
              text = "No projects yet",
              style = MaterialTheme.typography.bodySmall,
              color = palette.faint,
              modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
          )
        } else {
          Column(
              modifier =
                  Modifier.fillMaxWidth()
                      .heightIn(max = 190.dp)
                      .verticalScroll(rememberScrollState()),
          ) {
            state.projects.forEach { summary ->
              val project = summary.project
              val active = project.id == state.activeProjectId
              Row(
                  modifier =
                      Modifier.fillMaxWidth()
                          .padding(horizontal = 10.dp, vertical = 2.dp)
                          .clip(RoundedCornerShape(10.dp))
                          .background(if (active) palette.surface2 else Color.Transparent)
                          .border(
                              1.dp,
                              if (active) palette.accentSoftStrong else Color.Transparent,
                              RoundedCornerShape(10.dp),
                          )
                          .clickable { onSelectProject(project.id) }
                          .padding(horizontal = 10.dp, vertical = 8.dp),
                  verticalAlignment = Alignment.CenterVertically,
              ) {
                Icon(
                    Icons.Outlined.FolderOpen,
                    contentDescription = null,
                    tint = if (active) palette.accent else palette.muted,
                    modifier = Modifier.size(15.dp),
                )
                Column(modifier = Modifier.weight(1f).padding(start = 9.dp)) {
                  Text(
                      text = project.name,
                      style = MaterialTheme.typography.bodyMedium,
                      color = if (active) palette.text else palette.textDim,
                      maxLines = 1,
                      overflow = TextOverflow.Ellipsis,
                  )
                  Text(
                      text =
                          buildString {
                            append("${summary.fileCount} items")
                            if (summary.isGitRepo) append("  ·  git")
                          },
                      style = MonoPillStyle,
                      color = palette.faint,
                  )
                }
                if (active) {
                  IconButtonLike(onClick = { deleteCandidateProject = project }) {
                    Icon(
                        Icons.Outlined.Delete,
                        contentDescription = "Delete project chat",
                        tint = palette.faint,
                        modifier = Modifier.size(15.dp),
                    )
                  }
                  Box(
                      modifier =
                          Modifier.size(7.dp).background(palette.accent, CircleShape),
                  )
                }
              }
            }
          }
        }
        // The add option: creates the folder AND the project's chat in one step.
        TextButton(
            onClick = { showCreateProject = true },
            modifier = Modifier.padding(start = 4.dp),
        ) {
          Icon(Icons.Outlined.Add, contentDescription = null, tint = palette.accent, modifier = Modifier.size(14.dp))
          Text("  New project", color = palette.accent)
        }

        // Conversations — normal chat history. Project chats show their folder.
        SectionHeaderRow("Conversations")
        if (state.filteredSessions.isEmpty()) {
          Text(
              text = "No conversations yet",
              style = MaterialTheme.typography.bodySmall,
              color = palette.faint,
              modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
          )
        } else {
          LazyColumn(
              modifier = Modifier.weight(1f).fillMaxWidth(),
              contentPadding = PaddingValues(bottom = 8.dp),
          ) {
            items(state.filteredSessions, key = { it.id }) { session ->
              val active = session.id == state.activeSessionId
              val owningProject =
                  state.projects.firstOrNull { it.project.sessionId == session.id }?.project
              Row(
                  modifier =
                      Modifier.fillMaxWidth()
                          .padding(horizontal = 10.dp, vertical = 2.dp)
                          .clip(RoundedCornerShape(10.dp))
                          .background(if (active) palette.accentSoft else Color.Transparent)
                          .border(
                              1.dp,
                              if (active) palette.accentSoftStrong else Color.Transparent,
                              RoundedCornerShape(10.dp),
                          )
                          .clickable { onSelectSession(session.id) }
                          .padding(horizontal = 10.dp, vertical = 8.dp),
                  verticalAlignment = Alignment.CenterVertically,
              ) {
                if (owningProject != null) {
                  Icon(
                      Icons.Outlined.FolderOpen,
                      contentDescription = "Project chat",
                      tint = palette.muted,
                      modifier = Modifier.size(14.dp),
                  )
                  Spacer(modifier = Modifier.width(7.dp))
                }
                Column(modifier = Modifier.weight(1f)) {
                  Text(
                      text = session.title.ifBlank { "Untitled session" },
                      style = MaterialTheme.typography.bodyMedium,
                      color = if (active) palette.text else palette.textDim,
                      maxLines = 1,
                      overflow = TextOverflow.Ellipsis,
                  )
                  Text(
                      text =
                          buildString {
                            append(formatRelativeTime(session.updatedAtMs))
                            if (session.isBusy) append("  ·  running")
                            owningProject?.let { append("  ·  ").append(it.name) }
                          },
                      style = MonoPillStyle,
                      color = if (session.isBusy) palette.accent else palette.faint,
                  )
                }
                if (active) {
                  IconButtonLike(
                      onClick = onCompactSession,
                      enabled = state.isServerConnected && state.messages.isNotEmpty(),
                  ) {
                    Icon(
                        Icons.Outlined.Clear,
                        contentDescription = "Compact conversation context",
                        tint = palette.faint,
                        modifier = Modifier.size(15.dp),
                    )
                  }
                  IconButtonLike(
                      onClick = onForkSession,
                      enabled = state.isServerConnected && state.messages.isNotEmpty(),
                  ) {
                    Icon(
                        Icons.Outlined.AccountTree,
                        contentDescription = "Fork conversation",
                        tint = palette.faint,
                        modifier = Modifier.size(15.dp),
                    )
                  }
                  IconButtonLike(onClick = { deleteCandidate = session }) {
                    Icon(
                        Icons.Outlined.Delete,
                        contentDescription = "Delete conversation",
                        tint = palette.faint,
                        modifier = Modifier.size(15.dp),
                    )
                  }
                }
              }
            }
          }
        }

        // New chat — sits with the history it creates into (v5.2.0 layout).
        Row(
            modifier =
                Modifier.fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(
                        Brush.horizontalGradient(
                            listOf(palette.accentSoft, palette.accentSoft.copy(alpha = 0.4f)),
                        ),
                    )
                    .border(1.dp, palette.accentSoftStrong, RoundedCornerShape(12.dp))
                    .clickable(onClick = onNewChat)
                    .padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
          Icon(Icons.Outlined.Add, contentDescription = null, tint = palette.accent, modifier = Modifier.size(16.dp))
          Text(
              "New chat",
              style = MaterialTheme.typography.labelLarge,
              color = palette.accent,
              modifier = Modifier.padding(start = 8.dp),
          )
        }
      }

      // Footer actions — v5.2.0: "New folder" is gone with the workspace concept;
      // project folders are created via "New project", chat-folder folders inside
      // the Files panel.
      Row(
          modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        TextButton(
            onClick = onExportChat,
            modifier = Modifier.weight(1f),
            enabled = state.messages.isNotEmpty() || state.byoakMessages.isNotEmpty(),
        ) {
          Icon(Icons.Outlined.IosShare, contentDescription = null, tint = palette.textDim, modifier = Modifier.size(14.dp))
          Text("  Export chat", color = palette.textDim)
        }
      }

      // v4.3.0: real Exit button — stops the engine, bridge, service and its
      // notification, then closes the app completely (not just “move to back”).
      Row(
          modifier =
              Modifier.fillMaxWidth()
                  .padding(horizontal = 14.dp)
                  .padding(bottom = 6.dp)
                  .clip(RoundedCornerShape(12.dp))
                  .background(palette.red.copy(alpha = 0.08f))
                  .border(1.dp, palette.red.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                  .clickable { confirmExit = true }
                  .padding(horizontal = 14.dp, vertical = 11.dp),
          verticalAlignment = Alignment.CenterVertically,
      ) {
        Icon(
            Icons.Outlined.PowerSettingsNew,
            contentDescription = null,
            tint = palette.red,
            modifier = Modifier.size(16.dp),
        )
        Text(
            "Exit OpencodeX (close everything)",
            style = MaterialTheme.typography.labelLarge,
            color = palette.red,
            modifier = Modifier.padding(start = 8.dp),
        )
      }
    }

    // Create project dialog (folder + one chat, in one step)
    if (showCreateProject) {
      SimpleInputDialog(
          title = "New project",
          placeholder = "my-app",
          onDismiss = { showCreateProject = false },
          onConfirm = { name ->
            showCreateProject = false
            onCreateProject(name)
          },
      )
    }
    deleteCandidateProject?.let { project ->
      ConfirmDialog(
          title = "Delete \"${project.name}\"?",
          body =
              "The project chat is removed from the engine and the project list. The " +
                  "project folder and all its files stay on disk.",
          confirmLabel = "Delete",
          danger = true,
          onDismiss = { deleteCandidateProject = null },
          onConfirm = {
            deleteCandidateProject = null
            onDeleteProject(project.id)
          },
      )
    }
    deleteCandidate?.let { session ->
      ConfirmDialog(
          title = "Delete \"${session.title.take(32)}\"?",
          body = "This conversation and its messages will be removed from the engine.",
          confirmLabel = "Delete",
          danger = true,
          onDismiss = { deleteCandidate = null },
          onConfirm = {
            deleteCandidate = null
            onDeleteSession(session.id)
          },
      )
    }
    if (confirmExit) {
      ConfirmDialog(
          title = "Exit OpencodeX?",
          body =
              "The local engine, Go bridge, notification and the app process are all " +
                  "stopped — the app closes completely. Your projects, chats and API keys stay saved on the device.",
          confirmLabel = "Exit",
          danger = true,
          onDismiss = { confirmExit = false },
          onConfirm = {
            confirmExit = false
            onExitApp()
          },
      )
    }
  }
}

@Composable
private fun SectionHeaderRow(title: String) {
  val palette = LocalOpencodePalette.current
  Text(
      text = title.uppercase(),
      style =
          TextStyle(
              fontFamily = JetBrainsMonoFamily,
              fontWeight = FontWeight.SemiBold,
              fontSize = 10.sp,
              letterSpacing = 1.4.sp,
          ),
      color = palette.muted,
      modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
  )
}

// ─────────────────────────────────────────────────────────────────────────────
// First-run setup sheet
// ─────────────────────────────────────────────────────────────────────────────

@Composable
fun FirstRunSetupSheet(
    state: ChatUiState,
    onDismiss: () -> Unit,
    onRunSetup: () -> Unit,
    onCheckLatestApk: () -> Unit,
    onOpenSettings: () -> Unit,
) {
  val palette = LocalOpencodePalette.current
  val setup = state.setup

  StudioSheet(
      title = "One-time setup & download",
      subtitle = "Everything runs on your phone after this",
      onDismiss = onDismiss,
  ) {
    Column(modifier = Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 18.dp)) {
      Text(
          text = setup.statusHeadline,
          style = MaterialTheme.typography.bodyMedium,
          color = palette.textDim,
      )
      if (setup.isRunning) {
        Spacer(Modifier.height(10.dp))
        LinearProgressRow(setup.overallProgress, palette)
      }
      Spacer(Modifier.height(14.dp))
      setup.steps.forEach { step -> SetupStepRow(step, palette) }
      if (setup.errorSummary != null) {
        Spacer(Modifier.height(10.dp))
        Text(
            text = setup.errorSummary,
            style = MaterialTheme.typography.bodySmall,
            color = palette.red,
        )
      }
      Spacer(Modifier.height(16.dp))
      val setupBusy = setup.isRunning
      Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
        PrimaryButton(
            label =
                when {
                  setupBusy -> "Working…"
                  setup.isCompleted -> "Run setup again"
                  else -> "Set up & download all"
                },
            enabled = !setupBusy && !setup.needsBundledApk,
            onClick = onRunSetup,
            modifier = Modifier.weight(1f),
        )
        SecondaryButton(
            label = if (setup.needsBundledApk) "Find engine APK" else "Settings",
            icon = if (setup.needsBundledApk) Icons.AutoMirrored.Outlined.OpenInNew else Icons.Outlined.Settings,
            onClick = if (setup.needsBundledApk) onCheckLatestApk else onOpenSettings,
            modifier = Modifier.weight(0.8f),
        )
      }
      if (setup.latestRelease != null) {
        Text(
            text = "Latest bundled APK: ${setup.latestRelease.tagName} · ${"%.1f".format(setup.latestRelease.sizeBytes / (1024f * 1024f))} MB — download it from the GitHub Releases page.",
            style = MaterialTheme.typography.bodySmall,
            color = palette.muted,
            modifier = Modifier.padding(top = 10.dp),
        )
      }
      Spacer(Modifier.height(14.dp))
      Text(
          text =
              "Setup downloads Termux's bootstrap (~32 MB) and native Android Bionic OpenCode v2.4.6 (~68 MB), " +
                  "byte-relocates com.termux → dev.ocodex, installs relocation hooks, and prepares your private workspace. " +
                  "It runs only once; future launches boot instantly.",
          style = MonoPillStyle,
          color = palette.faint,
      )
      Spacer(Modifier.height(18.dp))
    }
  }
}

@Composable
internal fun LinearProgressRow(progress: Float, palette: dev.ocodex.ui.theme.OpencodePalette) {
  Box(
      modifier =
          Modifier.fillMaxWidth()
              .height(6.dp)
              .clip(RoundedCornerShape(6.dp))
              .background(palette.surface3),
  ) {
    Box(
        modifier =
            Modifier.fillMaxWidth(progress.coerceIn(0.02f, 1f))
                .height(6.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(
                    Brush.horizontalGradient(listOf(palette.accent.copy(alpha = 0.7f), palette.accent)),
                ),
    )
  }
}

@Composable
internal fun SetupStepRow(step: SetupStepItem, palette: dev.ocodex.ui.theme.OpencodePalette) {
  val icon: ImageVector =
      when (step.status) {
        SetupStepStatus.DONE -> Icons.Filled.Check
        SetupStepStatus.FAILED -> Icons.Outlined.Close
        SetupStepStatus.WARNING -> Icons.Outlined.Info
        SetupStepStatus.RUNNING -> Icons.Outlined.Refresh
        SetupStepStatus.PENDING -> Icons.Outlined.Download
      }
  val tint =
      when (step.status) {
        SetupStepStatus.DONE -> palette.green
        SetupStepStatus.FAILED -> palette.red
        SetupStepStatus.WARNING -> palette.amber
        SetupStepStatus.RUNNING -> palette.accent
        SetupStepStatus.PENDING -> palette.faint
      }
  Row(
      modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
      verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(
        modifier =
            Modifier.size(30.dp)
                .clip(CircleShape)
                .background(tint.copy(alpha = 0.12f)),
        contentAlignment = Alignment.Center,
    ) {
      if (step.status == SetupStepStatus.RUNNING) {
        CircularProgressIndicator(color = palette.accent, strokeWidth = 2.dp, modifier = Modifier.size(15.dp))
      } else {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(14.dp))
      }
    }
    Column(modifier = Modifier.weight(1f).padding(start = 11.dp)) {
      Text(
          text = step.title,
          style = MaterialTheme.typography.titleSmall,
          color = palette.text,
      )
      Text(
          text = step.detail,
          style = MonoPillStyle,
          color = palette.muted,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
      )
      if (step.status == SetupStepStatus.RUNNING && step.progress != null) {
        Spacer(Modifier.height(5.dp))
        LinearProgressRow(step.progress, palette)
      }
    }
  }
}

// ─────────────────────────────────────────────────────────────────────────────
// Model picker sheet
// ─────────────────────────────────────────────────────────────────────────────

@Composable
fun ModelPickerSheet(
    state: ChatUiState,
    onDismiss: () -> Unit,
    onSelectAgent: (String) -> Unit,
    onSelectModel: (OpenCodeModel) -> Unit,
    onOpenSettings: () -> Unit,
    onSetHarnessModel: (String) -> Unit,
    onFetchHarnessModels: () -> Unit,
    onSetByoakModel: (String) -> Unit,
    onFetchByoakModels: () -> Unit,
) {
  val palette = LocalOpencodePalette.current
  var query by rememberSaveable { mutableStateOf("") }
  val harnessMode = state.providerConfig.agentMode == AgentMode.BYOAK_HARNESS
  val directMode = state.providerConfig.agentMode == AgentMode.BYOAK_DIRECT

  StudioSheet(
      title =
          when {
            harnessMode -> "BYOAK agent model"
            directMode -> "BYOAK direct model"
            else -> "Model & mode"
          },
      subtitle =
          when {
            harnessMode -> state.activeHarnessProfile?.displayName ?: "agent harness"
            directMode -> "your own provider key"
            else -> if (state.isServerConnected) "engine connected" else "engine offline"
          },
      onDismiss = onDismiss,
  ) {
    Column(modifier = Modifier.verticalScroll(rememberScrollState()).padding(bottom = 14.dp)) {
      when {
        // ── v4.4.0: BYOAK agent harness — dynamic models of the active agent ──
        harnessMode -> {
          val profile = state.activeHarnessProfile
          if (profile == null) {
            Text(
                text = "No agent profile yet — create one in Settings → BYOAK agent harness.",
                style = MaterialTheme.typography.bodySmall,
                color = palette.amber,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
          } else {
            val options = state.harnessModelOptions[profile.id].orEmpty()
            Text(
                text = "${profile.displayName} · ${profile.providerId} — the provider's live model list; tap one to use it.",
                style = MonoPillStyle,
                color = palette.faint,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
            if (options.isEmpty()) {
              Text(
                  text = "Models not fetched yet — tap \"Fetch models\" to load them from ${profile.providerId} (key pool rotates automatically).",
                  style = MonoPillStyle,
                  color = palette.muted,
                  modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
              )
            } else {
              val filtered =
                  options.filter { id ->
                    query.isBlank() || id.contains(query, ignoreCase = true)
                  }
              filtered.forEach { id ->
                val selected = profile.model == id
                Row(
                    modifier =
                        Modifier.fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 3.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (selected) palette.accentSoft else Color.Transparent)
                            .border(
                                1.dp,
                                if (selected) palette.accentSoftStrong else Color.Transparent,
                                RoundedCornerShape(12.dp),
                            )
                            .clickable { onSetHarnessModel(id) }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                  Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = id,
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = profile.providerId,
                        style = MonoPillStyle,
                        color = palette.faint,
                    )
                  }
                  if (selected) {
                    Icon(Icons.Filled.Check, contentDescription = "Selected", tint = palette.accent, modifier = Modifier.size(16.dp))
                  }
                }
              }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              SecondaryButton(
                  label = if (options.isEmpty()) "Fetch models" else "Refresh models",
                  icon = Icons.Outlined.Refresh,
                  enabled = true,
                  onClick = onFetchHarnessModels,
                  modifier = Modifier.weight(1f),
              )
            }
            ManualModelEntry(
                current = profile.model,
                palette = palette,
                onApply = onSetHarnessModel,
            )
          }
          TextButton(onClick = onOpenSettings, modifier = Modifier.padding(start = 8.dp)) {
            Icon(Icons.Outlined.Settings, contentDescription = null, tint = palette.textDim, modifier = Modifier.size(14.dp))
            Text("  Agent harness setup (keys, providers)", color = palette.textDim)
          }
        }
        // ── v4.2.2 (kept): BYOAK direct chat — dynamic provider models ──
        directMode -> {
          val options = state.byoakModelOptions
          val current = state.providerConfig.byoakModel
          Text(
              text = "Live model list from your provider (GET /models). Tap one to use it.",
              style = MonoPillStyle,
              color = palette.faint,
              modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
          )
          if (options.isEmpty()) {
            Text(
                text = "Models not fetched yet — tap \"Fetch models\" (a saved key is required).",
                style = MonoPillStyle,
                color = palette.muted,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
          } else {
            options
                .filter { id -> query.isBlank() || id.contains(query, ignoreCase = true) }
                .forEach { id ->
                  val selected = current == id
                  Row(
                      modifier =
                          Modifier.fillMaxWidth()
                              .padding(horizontal = 12.dp, vertical = 3.dp)
                              .clip(RoundedCornerShape(12.dp))
                              .background(if (selected) palette.accentSoft else Color.Transparent)
                              .border(
                                  1.dp,
                                  if (selected) palette.accentSoftStrong else Color.Transparent,
                                  RoundedCornerShape(12.dp),
                              )
                              .clickable { onSetByoakModel(id) }
                              .padding(horizontal = 12.dp, vertical = 9.dp),
                      verticalAlignment = Alignment.CenterVertically,
                  ) {
                    Text(
                        text = id,
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (selected) {
                      Icon(Icons.Filled.Check, contentDescription = "Selected", tint = palette.accent, modifier = Modifier.size(16.dp))
                    }
                  }
                }
          }
          Row(
              modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
              horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            SecondaryButton(
                label = if (options.isEmpty()) "Fetch models" else "Refresh models",
                icon = Icons.Outlined.Refresh,
                enabled = true,
                onClick = onFetchByoakModels,
                modifier = Modifier.weight(1f),
            )
          }
          ManualModelEntry(
              current = current,
              palette = palette,
              onApply = onSetByoakModel,
          )
          TextButton(onClick = onOpenSettings, modifier = Modifier.padding(start = 8.dp)) {
            Icon(Icons.Outlined.Settings, contentDescription = null, tint = palette.textDim, modifier = Modifier.size(14.dp))
            Text("  Provider API keys & settings", color = palette.textDim)
          }
        }
        // ── OpenCode engine catalog (default · primary) — unchanged ──
        else -> {
          // Agent mode switcher
          Row(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            state.agents
                .filter { !it.hidden && it.mode == "primary" }
                .ifEmpty { state.agents }
                .forEach { agent ->
                  val active = agent.id == state.selectedAgentId
                  Box(
                      modifier =
                          Modifier.clip(RoundedCornerShape(10.dp))
                              .background(if (active) palette.accentSoft else palette.surface2)
                              .border(
                                  1.dp,
                                  if (active) palette.accent else palette.border,
                                  RoundedCornerShape(10.dp),
                              )
                              .clickable { onSelectAgent(agent.id) }
                              .padding(horizontal = 14.dp, vertical = 8.dp),
                  ) {
                    Text(
                        text = agent.name.ifBlank { agent.id },
                        style = MaterialTheme.typography.labelLarge,
                        color = if (active) palette.accent else palette.textDim,
                    )
                  }
                }
          }

          // Search
          Row(
              modifier =
                  Modifier.fillMaxWidth()
                      .padding(horizontal = 16.dp, vertical = 6.dp)
                      .background(palette.surface2, RoundedCornerShape(10.dp))
                      .padding(horizontal = 12.dp),
              verticalAlignment = Alignment.CenterVertically,
          ) {
            Icon(Icons.Outlined.Search, contentDescription = null, tint = palette.muted, modifier = Modifier.size(15.dp))
            BasicTextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                textStyle = TextStyle(fontFamily = PlusJakartaFamily, fontSize = 13.sp, color = palette.text),
                cursorBrush = SolidColor(palette.accent),
                decorationBox = { inner ->
                  Box(modifier = Modifier.padding(start = 8.dp, top = 8.dp, bottom = 8.dp)) {
                    if (query.isEmpty()) {
                      Text("Filter models", style = TextStyle(fontSize = 12.5.sp, color = palette.faint))
                    }
                    inner()
                  }
                },
                modifier = Modifier.weight(1f),
            )
          }

          if (!state.isServerConnected) {
            Row(
                modifier =
                    Modifier.fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .background(palette.amber.copy(alpha = 0.08f), RoundedCornerShape(10.dp))
                        .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
              Icon(Icons.Outlined.Info, contentDescription = null, tint = palette.amber, modifier = Modifier.size(15.dp))
              Text(
                  "Start the local engine to load the live model catalog.",
                  style = MaterialTheme.typography.bodySmall,
                  color = palette.amber,
                  modifier = Modifier.padding(start = 8.dp),
              )
            }
          }

          val models =
              state.models
                  .filter { model ->
                    query.isBlank() ||
                        model.name.contains(query, ignoreCase = true) ||
                        model.id.contains(query, ignoreCase = true) ||
                        model.providerID.contains(query, ignoreCase = true)
                  }
                  .sortedWith(
                      compareByDescending<OpenCodeModel> { it.isFree }
                          .thenBy { it.providerID }
                          .thenBy { it.name },
                  )

          if (models.isEmpty()) {
            Text(
                text = if (state.isServerConnected) "No models match \"${query}\"" else "Models load once the engine is running",
                style = MaterialTheme.typography.bodySmall,
                color = palette.faint,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
          } else {
            models.forEach { model ->
              val selected =
                  state.selectedModelRef?.let { ref ->
                    ref.providerID == model.providerID && ref.id == model.id
                  } ?: false
              ModelRowCard(model = model, selected = selected, onSelect = { onSelectModel(model) })
            }
          }

          TextButton(onClick = onOpenSettings, modifier = Modifier.padding(start = 8.dp)) {
            Icon(Icons.Outlined.Settings, contentDescription = null, tint = palette.textDim, modifier = Modifier.size(14.dp))
            Text("  Provider API keys & settings", color = palette.textDim)
          }
        }
      }
    }
  }
}

/**
 * v4.4.0: manual model-ID entry for the BYOAK pickers — providers without a
 * model-listing endpoint (or a user who wants a specific variant) can type
 * the exact ID.
 */
@Composable
private fun ManualModelEntry(
    current: String,
    palette: dev.ocodex.ui.theme.OpencodePalette,
    onApply: (String) -> Unit,
) {
  var manual by rememberSaveable { mutableStateOf("") }
  Row(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    OutlinedTextField(
        value = manual,
        onValueChange = { manual = it },
        singleLine = true,
        placeholder = { Text("model ID manually (e.g. claude-sonnet-4-5)", color = palette.faint) },
        textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 13.sp, color = palette.text),
        modifier = Modifier.weight(1f),
    )
    TextButton(
        onClick = {
          val v = manual.trim()
          if (v.isNotEmpty()) {
            onApply(v)
            manual = ""
          }
        },
        enabled = manual.isNotBlank(),
    ) {
      Text("Use", color = palette.accent)
    }
  }
  if (current.isNotBlank()) {
    Text(
        text = "In use: $current",
        style = MonoPillStyle,
        color = palette.muted,
        modifier = Modifier.padding(horizontal = 20.dp),
    )
  }
}

@Composable
private fun ModelRowCard(
    model: OpenCodeModel,
    selected: Boolean,
    onSelect: () -> Unit,
) {
  val palette = LocalOpencodePalette.current
  Row(
      modifier =
          Modifier.fillMaxWidth()
              .padding(horizontal = 12.dp, vertical = 3.dp)
              .clip(RoundedCornerShape(12.dp))
              .background(if (selected) palette.accentSoft else Color.Transparent)
              .border(
                  1.dp,
                  if (selected) palette.accentSoftStrong else Color.Transparent,
                  RoundedCornerShape(12.dp),
              )
              .clickable(onClick = onSelect)
              .padding(horizontal = 12.dp, vertical = 9.dp),
      verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(modifier = Modifier.weight(1f)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = model.name,
            style = MaterialTheme.typography.bodyMedium,
            color = palette.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (model.isFree) {
          Text(
              text = "FREE",
              style =
                  TextStyle(
                      fontFamily = JetBrainsMonoFamily,
                      fontWeight = FontWeight.Bold,
                      fontSize = 8.5.sp,
                      letterSpacing = 1.sp,
                  ),
              color = palette.accent,
              modifier =
                  Modifier.padding(start = 7.dp)
                      .clip(RoundedCornerShape(4.dp))
                      .background(palette.accentSoft)
                      .padding(horizontal = 5.dp, vertical = 2.dp),
          )
        }
      }
      Text(
          text =
              buildString {
                append(model.providerID)
                append("/")
                append(model.id)
                if (model.contextLimit > 0) {
                  append("  ·  ${model.contextLimit / 1000}k ctx")
                }
              },
          style = MonoPillStyle,
          color = palette.faint,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
      )
    }
    if (selected) {
      Icon(Icons.Filled.Check, contentDescription = "Selected", tint = palette.accent, modifier = Modifier.size(16.dp))
    }
  }
}

// ─────────────────────────────────────────────────────────────────────────────
// Settings sheet
// ─────────────────────────────────────────────────────────────────────────────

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
    onSetAgentMode: (AgentMode) -> Unit,
    onOpenHarnessSetup: () -> Unit,
    onSetByoakProvider: (String) -> Unit,
    onSetByoakModel: (String) -> Unit,
    onFetchByoakModels: () -> Unit,
    onSaveRemoteUrl: (String) -> Unit,
    onSaveRemotePassword: (String) -> Unit,
    onAddApiKey: (String, String) -> Unit,
    onAddCustomProvider: (String, String, String, String, String) -> Unit,
    onRemoveCustomProvider: (String) -> Unit,
    onReplayIntro: () -> Unit,
    onDeleteCredential: (String) -> Unit,
    onCopyLogs: () -> Unit,
    onClearLogs: () -> Unit,
    onResetAll: () -> Unit,
    onExitApp: () -> Unit,
) {
  val palette = LocalOpencodePalette.current
  var remoteUrl by rememberSaveable { mutableStateOf(state.providerConfig.remoteServerUrl) }
  var remotePassword by rememberSaveable { mutableStateOf(state.providerConfig.remoteServerPassword) }
  var showPassword by rememberSaveable { mutableStateOf(false) }
  var keyProvider by rememberSaveable { mutableStateOf("anthropic") }
  var keyValue by rememberSaveable { mutableStateOf("") }
  var customId by rememberSaveable { mutableStateOf("") }
  var customName by rememberSaveable { mutableStateOf("") }
  var customBaseUrl by rememberSaveable { mutableStateOf("") }
  var customApiKey by rememberSaveable { mutableStateOf("") }
  var showCustomKey by rememberSaveable { mutableStateOf(false) }
  var customModels by rememberSaveable { mutableStateOf("") }
  var confirmReset by remember { mutableStateOf(false) }
  // v4.3.0: full-exit entry point in Settings (same handshake as the drawer).
  var confirmExit by remember { mutableStateOf(false) }

  StudioFullScreen(
      title = "Settings",
      subtitle = "agent · engine · keys · logs",
      onDismiss = onDismiss,
  ) {
    Column(modifier = Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 18.dp)) {
      // ── Engine ──
      SettingsSection("Engine")
      EngineStatusCard(state.engine, state.isServerConnected, state.isSseLive, palette)
      Spacer(Modifier.height(10.dp))
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        val running = state.engine.state is EngineState.Running
        val starting = state.engine.state is EngineState.Starting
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
        SecondaryButton(
            label = "Reconnect",
            icon = Icons.AutoMirrored.Outlined.OpenInNew,
            enabled = state.isServerConnected,
            onClick = onReconnect,
            modifier = Modifier.weight(1f),
        )
      }
      TextButton(onClick = onOpenSetup) {
        Icon(Icons.Outlined.Download, contentDescription = null, tint = palette.textDim, modifier = Modifier.size(14.dp))
        Text("  Set up & download (re-run)", color = palette.textDim)
      }

      // ── Agent system (v4.2.2; v4.4.0 adds the BYOAK agent harness) ──
      SettingsSection("Agent system")
      Text(
          text =
              "OpenCode is the default and PRIMARY agent — the full coding engine with " +
                  "tools, files, git and sessions. The BYOAK agent harness runs a " +
                  "Claude-Code-style agentic tool loop on your own API keys; BYOAK direct " +
                  "is plain chat with no tools.",
          style = MonoPillStyle,
          color = palette.faint,
      )
      Spacer(Modifier.height(8.dp))
      AgentModeCard(
          title = "OpenCode (default · primary)",
          body = "Full local coding agent: tools, files, git, slash commands, sessions.",
          active = state.providerConfig.agentMode == AgentMode.OPENCODE,
          palette = palette,
          onClick = { onSetAgentMode(AgentMode.OPENCODE) },
      )
      Spacer(Modifier.height(6.dp))
      AgentModeCard(
          title = "BYOAK agent harness",
          body =
              state.activeHarnessProfile?.let {
                "${it.displayName} · ${it.providerId} · ${it.model.ifBlank { "pick a model" }} · ${it.keyCount}/12 keys"
              }
                  ?: "Claude-Code-style agent loop with your own API keys — up to 12 keys per agent with auto-rotation, up to 4 agents in parallel.",
          active = state.providerConfig.agentMode == AgentMode.BYOAK_HARNESS,
          palette = palette,
          onClick = { onSetAgentMode(AgentMode.BYOAK_HARNESS) },
      )
      TextButton(onClick = onOpenHarnessSetup) {
        Icon(Icons.Outlined.SmartToy, contentDescription = null, tint = palette.textDim, modifier = Modifier.size(14.dp))
        Text("  BYOAK agent harness setup — agents, keys, models", color = palette.textDim)
      }
      Spacer(Modifier.height(6.dp))
      AgentModeCard(
          title = "BYOAK direct chat (plain, no tools)",
          body = "Stream straight from your own provider key. Plain conversation — no agent tools.",
          active = state.providerConfig.agentMode == AgentMode.BYOAK_DIRECT,
          palette = palette,
          onClick = { onSetAgentMode(AgentMode.BYOAK_DIRECT) },
      )
      if (state.providerConfig.agentMode == AgentMode.BYOAK_DIRECT) {
        Spacer(Modifier.height(10.dp))
        ByoakTargetPicker(
            state = state,
            palette = palette,
            onSetByoakProvider = onSetByoakProvider,
            onSetByoakModel = onSetByoakModel,
            onFetchByoakModels = onFetchByoakModels,
        )
      }

      // ── Theme ──
      SettingsSection("Theme")
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        AppThemeMode.entries.forEach { mode ->
          val active = state.providerConfig.themeMode == mode
          Box(
              modifier =
                  Modifier.weight(1f)
                      .clip(RoundedCornerShape(10.dp))
                      .background(if (active) palette.accentSoft else palette.surface2)
                      .border(1.dp, if (active) palette.accent else palette.border, RoundedCornerShape(10.dp))
                      .clickable { onSetTheme(mode) }
                      .padding(vertical = 9.dp),
              contentAlignment = Alignment.Center,
          ) {
            Text(
                text = mode.wireValue.replaceFirstChar { it.uppercase() },
                style = MaterialTheme.typography.labelLarge,
                color = if (active) palette.accent else palette.textDim,
            )
          }
        }
      }

      // ── Remote server ──
      SettingsSection("Remote OpenCode server (optional)")
      OutlinedTextField(
          value = remoteUrl,
          onValueChange = { remoteUrl = it },
          singleLine = true,
          placeholder = { Text("https://your-server:4096", color = palette.faint) },
          textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 13.sp, color = palette.text),
          modifier = Modifier.fillMaxWidth(),
      )
      OutlinedTextField(
          value = remotePassword,
          onValueChange = { remotePassword = it },
          singleLine = true,
          placeholder = { Text("server password (user: opencode)", color = palette.faint) },
          textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 13.sp, color = palette.text),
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
          text =
              "Leave URL empty to use the on-device engine. OpenCode servers require their " +
                  "password here (Basic auth, user \"opencode\"). Tools (Files & Git) only work on-device.",
          style = MonoPillStyle,
          color = palette.faint,
          modifier = Modifier.padding(top = 5.dp),
      )
      Row(modifier = Modifier.padding(top = 8.dp)) {
        PrimaryButton(label = "Save server", enabled = true, onClick = { onSaveRemoteUrl(remoteUrl) }, modifier = Modifier.weight(0.7f))
        if (state.providerConfig.remoteServerUrl.isNotBlank()) {
          TextButton(onClick = { remoteUrl = ""; onSaveRemoteUrl("") }) {
            Text("Use local engine", color = palette.textDim)
          }
        }
      }
      TextButton(onClick = { onSaveRemotePassword(remotePassword) }, enabled = remotePassword != state.providerConfig.remoteServerPassword) {
        Icon(Icons.Filled.Check, contentDescription = null, tint = palette.textDim, modifier = Modifier.size(14.dp))
        Text("  Apply password", color = palette.textDim)
      }

      // ── BYOAK: well-known provider keys ──
      SettingsSection("AI providers (BYOAK) — API keys")
      Text(
          text =
              "Paste a key for any supported provider. Keys stay on this device and are " +
                  "injected into the engine — they apply immediately (the engine restarts " +
                  "itself, but never while a reply is streaming).",
          style = MonoPillStyle,
          color = palette.faint,
      )
      Spacer(Modifier.height(8.dp))
      Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf("anthropic", "openai", "gemini", "openrouter", "groq")
            .chunked(3)
            .forEach { row ->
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
                              .padding(horizontal = 9.dp, vertical = 7.dp),
                      contentAlignment = Alignment.Center,
                  ) {
                    Text(
                        text = provider,
                        style = MonoPillStyle,
                        color = if (active) palette.accent else palette.textDim,
                    )
                  }
                }
                if (row.size < 3) repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
              }
            }
        listOf("deepseek", "xai", "mistral", "together")
            .chunked(4)
            .forEach { row ->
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
                              .padding(horizontal = 9.dp, vertical = 7.dp),
                      contentAlignment = Alignment.Center,
                  ) {
                    Text(
                        text = provider,
                        style = MonoPillStyle,
                        color = if (active) palette.accent else palette.textDim,
                    )
                  }
                }
              }
            }
      }
      var showKey by rememberSaveable { mutableStateOf(false) }
      OutlinedTextField(
          value = keyValue,
          onValueChange = { keyValue = it },
          singleLine = true,
          placeholder = { Text("paste $keyProvider API key", color = palette.faint) },
          textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 13.sp, color = palette.text),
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
            modifier = Modifier.weight(0.6f),
        )
        if (state.credentials.isNotEmpty()) {
          Text(
              text = "${state.credentials.size} credential(s) active",
              style = MonoPillStyle,
              color = palette.muted,
              modifier = Modifier.align(Alignment.CenterVertically),
          )
        }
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

      // ── BYOAK: custom OpenAI-compatible provider ──
      SettingsSection("Custom AI API (OpenAI-compatible)")
      Text(
          text =
              "Add any endpoint that speaks the OpenAI API — Ollama, LM Studio, vLLM, an " +
                  "internal gateway, or a provider we don't list. Saved into the engine's " +
                  "opencode.json; its models appear in the model picker after the restart.",
          style = MonoPillStyle,
          color = palette.faint,
      )
      Spacer(Modifier.height(8.dp))
      OutlinedTextField(
          value = customId,
          onValueChange = { customId = it },
          singleLine = true,
          placeholder = { Text("provider id — e.g. my-gateway (lowercase)", color = palette.faint) },
          textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 13.sp, color = palette.text),
          modifier = Modifier.fillMaxWidth(),
      )
      OutlinedTextField(
          value = customName,
          onValueChange = { customName = it },
          singleLine = true,
          placeholder = { Text("display name — e.g. My Gateway", color = palette.faint) },
          textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 13.sp, color = palette.text),
          modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
      )
      OutlinedTextField(
          value = customBaseUrl,
          onValueChange = { customBaseUrl = it },
          singleLine = true,
          placeholder = { Text("base URL — e.g. http://192.168.1.10:11434/v1", color = palette.faint) },
          textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 13.sp, color = palette.text),
          modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
      )
      OutlinedTextField(
          value = customApiKey,
          onValueChange = { customApiKey = it },
          singleLine = true,
          placeholder = { Text("API key (leave empty for local servers)", color = palette.faint) },
          textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 13.sp, color = palette.text),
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
          placeholder = { Text("model IDs, comma separated — e.g. qwen3-coder, glm-4.6", color = palette.faint) },
          textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 13.sp, color = palette.text),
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
      if (state.customProviders.isNotEmpty()) {
        Text(
            text = "${state.customProviders.size} custom provider(s) — they appear in the model picker",
            style = MonoPillStyle,
            color = palette.muted,
            modifier = Modifier.padding(top = 10.dp),
        )
      }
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
                      append("  ·  ")
                      append(if (provider.hasApiKey) "key set" else "no key")
                      if (provider.modelIds.isNotEmpty()) {
                        append("  ·  ")
                        append(provider.modelIds.take(3).joinToString(", "))
                        if (provider.modelIds.size > 3) append(" +${provider.modelIds.size - 3}")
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

      // ── Logs ──
      SettingsSection("Engine logs (${state.engine.logs.size})")
      if (state.engine.logs.isNotEmpty()) {
        Column(
            modifier =
                Modifier.fillMaxWidth()
                    .height(130.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(palette.codeBg)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp, vertical = 8.dp),
        ) {
          state.engine.logs.takeLast(40).forEach { entry ->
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
      }
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
        SecondaryButton(label = "Copy logs", icon = Icons.Outlined.ContentCopy, onClick = onCopyLogs, modifier = Modifier.weight(1f))
        SecondaryButton(label = "Clear", icon = Icons.Outlined.Close, onClick = onClearLogs, modifier = Modifier.weight(1f))
      }

      // ── Danger zone ──
      SettingsSection("Reset & exit")
      TextButton(onClick = onReplayIntro) {
        Icon(Icons.Outlined.Info, contentDescription = null, tint = palette.textDim, modifier = Modifier.size(14.dp))
        Text("  Show intro tour again", color = palette.textDim)
      }
      TextButton(onClick = { confirmReset = true }) {
        Text("Reset all local settings…", color = palette.red)
      }
      // v4.3.0: real Exit button — stops the engine, bridge, service and its
      // notification, then closes the app process completely.
      TextButton(onClick = { confirmExit = true }) {
        Icon(
            Icons.Outlined.PowerSettingsNew,
            contentDescription = null,
            tint = palette.red,
            modifier = Modifier.size(14.dp),
        )
        Text("  Exit OpencodeX (close everything)", color = palette.red)
      }
      Spacer(Modifier.height(8.dp))
      Text(
          text = "OpencodeX v${BuildConfig.VERSION_NAME} · local Go bridge on 127.0.0.1:${BuildConfig.BRIDGE_PORT}",
          style = MonoPillStyle,
          color = palette.faint,
      )
      Spacer(Modifier.height(16.dp))
    }
  }

  if (confirmReset) {
    ConfirmDialog(
        title = "Reset everything?",
        body = "Workspace setting, theme, API keys and setup state are erased from this device. The engine files stay installed.",
        confirmLabel = "Reset",
        danger = true,
        onDismiss = { confirmReset = false },
        onConfirm = {
          confirmReset = false
          onResetAll()
        },
    )
  }
  if (confirmExit) {
    ConfirmDialog(
        title = "Exit OpencodeX?",
        body =
            "The local engine, Go bridge, notification and the app process are all " +
                "stopped — the app closes completely. Your workspace, chats and API keys stay saved on the device.",
        confirmLabel = "Exit",
        danger = true,
        onDismiss = { confirmExit = false },
        onConfirm = {
          confirmExit = false
          onExitApp()
        },
    )
  }
}

// ─────────────────────────────────────────────────────────────────────────────
// BYOAK agent harness setup (v4.4.0) — the dedicated full-setup window/tab
// ─────────────────────────────────────────────────────────────────────────────

/**
 * Full-screen BYOAK agent harness setup: manage up to 4 agent profiles, each
 * with its own provider (Anthropic Messages API or any OpenAI-compatible
 * endpoint), model (fetched dynamically from the provider), system prompt,
 * tools toggle and an API-key pool of up to 12 keys with automatic rotation
 * ("if one key hits a limit, use the next"). Keys are added with the + icon.
 */
@Composable
fun HarnessSetupSheet(
    state: ChatUiState,
    onDismiss: () -> Unit,
    onAddProfile: (name: String, providerId: String, customBaseUrl: String, providerType: String) -> Unit,
    onDeleteProfile: (String) -> Unit,
    onSelectProfile: (String) -> Unit,
    onSetProfileName: (String, String) -> Unit,
    onSetProfileProvider: (String, String) -> Unit,
    onSetProfileCustomBaseUrl: (String, String) -> Unit,
    onSetProfileModel: (String, String) -> Unit,
    onFetchProfileModels: (String) -> Unit,
    onAddKey: (String, String) -> Unit,
    onRemoveKey: (String, Int) -> Unit,
    onSetSystemPrompt: (String, String) -> Unit,
    onSetToolsEnabled: (String, Boolean) -> Unit,
) {
  val palette = LocalOpencodePalette.current
  var selectedId by rememberSaveable { mutableStateOf("") }
  var newAgentName by rememberSaveable { mutableStateOf("") }
  var newAgentProvider by rememberSaveable { mutableStateOf("anthropic") }
  var newAgentBaseUrl by rememberSaveable { mutableStateOf("") }
  var newAgentDialect by rememberSaveable { mutableStateOf("openai") }
  var newKey by rememberSaveable { mutableStateOf("") }

  // Default the editor to the profile that answers in chat.
  LaunchedEffect(state.harnessProfiles.size, state.activeHarnessProfileId) {
    if (selectedId.isBlank() || state.harnessProfiles.none { it.id == selectedId }) {
      selectedId = state.activeHarnessProfileId.ifBlank { state.harnessProfiles.firstOrNull()?.id.orEmpty() }
    }
  }

  val selected = state.harnessProfiles.firstOrNull { it.id == selectedId }

  StudioFullScreen(
      title = "BYOAK agent harness",
      subtitle = "agents · API keys · models",
      onDismiss = onDismiss,
  ) {
    Column(modifier = Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 18.dp)) {
      SettingsSection("What this is")
      Text(
          text =
              "Each agent below is an independent Claude-Code-style harness: it plans with todos, " +
                  "runs real tools on this device (bash, read, write, edit, glob, grep), and is driven " +
                  "by YOUR provider keys. Up to 12 keys per agent — if one key hits a rate limit the " +
                  "run switches to the next automatically. Multiple agents can work at the same time " +
                  "on different tasks (each has its own chat thread).",
          style = MonoPillStyle,
          color = palette.faint,
      )
      Spacer(Modifier.height(4.dp))
      Text(
          text = "OpenCode remains the app's default and primary agent system — the harness is opt-in.",
          style = MonoPillStyle,
          color = palette.muted,
      )

      // ── Agent profiles ──
      SettingsSection("Agents (${state.harnessProfiles.size}/${ByoakHarnessProfile.MAX_PROFILES})")
      if (state.harnessProfiles.isEmpty()) {
        Text(
            text = "No agents yet — create your first one below.",
            style = MonoPillStyle,
            color = palette.amber,
        )
      }
      state.harnessProfiles.forEach { profile ->
        val active = profile.id == state.activeHarnessProfileId
        val busy = profile.id in state.harnessBusy
        Column(
            modifier =
                Modifier.fillMaxWidth()
                    .padding(top = 6.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(if (selectedId == profile.id) palette.accentSoft.copy(alpha = 0.5f) else palette.surface2)
                    .border(1.dp, if (active) palette.accent else palette.border, RoundedCornerShape(11.dp))
                    .clickable { selectedId = profile.id }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
          Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Outlined.SmartToy,
                contentDescription = null,
                tint = if (busy) palette.green else palette.textDim,
                modifier = Modifier.size(15.dp),
            )
            Text(
                text = profile.displayName,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = if (active) palette.accent else palette.text,
                modifier = Modifier.padding(start = 8.dp).weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (busy) {
              Text("running", style = MonoPillStyle, color = palette.green)
            }
            IconButtonLike(onClick = { onDeleteProfile(profile.id) }, enabled = !busy) {
              Icon(Icons.Outlined.Delete, contentDescription = "Delete agent ${profile.displayName}", tint = palette.faint, modifier = Modifier.size(14.dp))
            }
          }
          Text(
              text =
                  buildString {
                    append(profile.providerId)
                    if (profile.model.isNotBlank()) append("  ·  ").append(profile.model)
                    append("  ·  ").append(profile.keyCount).append("/").append(ByoakHarnessProfile.MAX_KEYS).append(" keys")
                    if (!profile.toolsEnabled) append("  ·  tools off")
                  },
              style = MonoPillStyle,
              color = palette.faint,
              modifier = Modifier.padding(top = 3.dp),
              maxLines = 2,
              overflow = TextOverflow.Ellipsis,
          )
          if (active) {
            Text(
                text = "answers in chat",
                style = MonoPillStyle,
                color = palette.accent,
                modifier = Modifier.padding(top = 3.dp),
            )
          } else {
            TextButton(onClick = { onSelectProfile(profile.id) }, enabled = !busy) {
              Text("Use this agent in chat", color = palette.textDim)
            }
          }
        }
      }

      // ── Create agent (+) ──
      SettingsSection("New agent")
      OutlinedTextField(
          value = newAgentName,
          onValueChange = { newAgentName = it },
          singleLine = true,
          placeholder = { Text("agent name — e.g. Coder, Researcher", color = palette.faint) },
          textStyle = TextStyle(fontFamily = PlusJakartaFamily, fontSize = 13.5.sp, color = palette.text),
          modifier = Modifier.fillMaxWidth(),
      )
      Text(text = "Provider", style = MonoPillStyle, color = palette.muted, modifier = Modifier.padding(top = 8.dp))
      Spacer(Modifier.height(5.dp))
      val providers = RuntimeEnvironment.HARNESS_PROVIDER_BASE_URLS.keys.toList() + listOf("custom")
      providers.chunked(5).forEach { row ->
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(vertical = 2.dp)) {
          row.forEach { provider ->
            val active = newAgentProvider == provider
            Box(
                modifier =
                    Modifier.weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (active) palette.accentSoft else palette.surface2)
                        .border(1.dp, if (active) palette.accent else palette.border, RoundedCornerShape(8.dp))
                        .clickable { newAgentProvider = provider }
                        .padding(horizontal = 8.dp, vertical = 7.dp),
                contentAlignment = Alignment.Center,
            ) {
              Text(text = provider, style = MonoPillStyle, color = if (active) palette.accent else palette.textDim)
            }
          }
          if (row.size < 5) repeat(5 - row.size) { Spacer(Modifier.weight(1f)) }
        }
      }
      if (newAgentProvider == "custom") {
        OutlinedTextField(
            value = newAgentBaseUrl,
            onValueChange = { newAgentBaseUrl = it },
            singleLine = true,
            placeholder = { Text("base URL — e.g. http://192.168.1.10:11434/v1", color = palette.faint) },
            textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 13.sp, color = palette.text),
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        )
        Text(text = "API dialect", style = MonoPillStyle, color = palette.muted, modifier = Modifier.padding(top = 6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
          listOf("anthropic" to "Anthropic Messages", "openai" to "OpenAI-compatible").forEach { (id, label) ->
            val active = newAgentDialect == id
            Box(
                modifier =
                    Modifier.weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (active) palette.accentSoft else palette.surface2)
                        .border(1.dp, if (active) palette.accent else palette.border, RoundedCornerShape(8.dp))
                        .clickable { newAgentDialect = id }
                        .padding(horizontal = 8.dp, vertical = 7.dp),
                contentAlignment = Alignment.Center,
            ) {
              Text(text = label, style = MonoPillStyle, color = if (active) palette.accent else palette.textDim)
            }
          }
        }
      }
      Row(
          modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        PrimaryButton(
            label = "Add agent",
            enabled = newAgentName.isNotBlank() && (newAgentProvider != "custom" || newAgentBaseUrl.isNotBlank()),
            onClick = {
              onAddProfile(newAgentName, newAgentProvider, newAgentBaseUrl, newAgentDialect)
              newAgentName = ""
              newAgentBaseUrl = ""
              selectedId = ""
            },
            modifier = Modifier.weight(1f),
        )
      }

      // ── Editor for the selected profile ──
      if (selected != null) {
        val pid = selected.id
        SettingsSection("Configure · ${selected.displayName}")

        Text(text = "Name", style = MonoPillStyle, color = palette.muted)
        var nameField by rememberSaveable(pid) { mutableStateOf(selected.name) }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          OutlinedTextField(
              value = nameField,
              onValueChange = { nameField = it },
              singleLine = true,
              textStyle = TextStyle(fontFamily = PlusJakartaFamily, fontSize = 13.5.sp, color = palette.text),
              modifier = Modifier.weight(1f),
          )
          TextButton(onClick = { onSetProfileName(pid, nameField) }, enabled = nameField.trim() != selected.name) {
            Text("Save", color = palette.accent)
          }
        }

        Text(text = "Provider", style = MonoPillStyle, color = palette.muted, modifier = Modifier.padding(top = 10.dp))
        Spacer(Modifier.height(5.dp))
        providers.chunked(5).forEach { row ->
          Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(vertical = 2.dp)) {
            row.forEach { provider ->
              val active = selected.providerId == provider
              Box(
                  modifier =
                      Modifier.weight(1f)
                          .clip(RoundedCornerShape(8.dp))
                          .background(if (active) palette.accentSoft else palette.surface2)
                          .border(1.dp, if (active) palette.accent else palette.border, RoundedCornerShape(8.dp))
                          .clickable { onSetProfileProvider(pid, provider) }
                          .padding(horizontal = 8.dp, vertical = 7.dp),
                  contentAlignment = Alignment.Center,
              ) {
                Text(text = provider, style = MonoPillStyle, color = if (active) palette.accent else palette.textDim)
              }
            }
            if (row.size < 5) repeat(5 - row.size) { Spacer(Modifier.weight(1f)) }
          }
        }
        if (selected.providerId == "custom") {
          var baseUrlField by rememberSaveable(pid) { mutableStateOf(selected.customBaseUrl) }
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = baseUrlField,
                onValueChange = { baseUrlField = it },
                singleLine = true,
                placeholder = { Text("base URL", color = palette.faint) },
                textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 13.sp, color = palette.text),
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { onSetProfileCustomBaseUrl(pid, baseUrlField) }, enabled = baseUrlField.trim() != selected.customBaseUrl) {
              Text("Save", color = palette.accent)
            }
          }
        }

        // Model (fetched dynamically)
        Text(text = "Model", style = MonoPillStyle, color = palette.muted, modifier = Modifier.padding(top = 10.dp))
        val options = state.harnessModelOptions[pid].orEmpty()
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(top = 4.dp),
        ) {
          Text(
              text = selected.model.ifBlank { "(none yet)" },
              style = MonoPillStyle,
              color = palette.textDim,
              modifier = Modifier.weight(1f),
          )
          SecondaryButton(
              label = if (options.isEmpty()) "Fetch models" else "Refresh",
              icon = Icons.Outlined.Refresh,
              enabled = true,
              onClick = { onFetchProfileModels(pid) },
          )
        }
        if (options.isNotEmpty()) {
          Column(
              modifier =
                  Modifier.fillMaxWidth()
                      .padding(top = 6.dp)
                      .heightIn(max = 170.dp)
                      .clip(RoundedCornerShape(10.dp))
                      .background(palette.surface2)
                      .border(1.dp, palette.border, RoundedCornerShape(10.dp))
                      .verticalScroll(rememberScrollState()),
          ) {
            options.forEach { id ->
              val active = selected.model == id
              Row(
                  modifier =
                      Modifier.fillMaxWidth()
                          .clickable { onSetProfileModel(pid, id) }
                          .padding(horizontal = 12.dp, vertical = 8.dp),
                  verticalAlignment = Alignment.CenterVertically,
              ) {
                Text(
                    text = id,
                    style = MonoPillStyle,
                    color = if (active) palette.accent else palette.textDim,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (active) Icon(Icons.Filled.Check, contentDescription = "Selected", tint = palette.accent, modifier = Modifier.size(14.dp))
              }
            }
          }
        } else {
          var manualModel by rememberSaveable(pid) { mutableStateOf("") }
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = manualModel,
                onValueChange = { manualModel = it },
                singleLine = true,
                placeholder = { Text("model ID manually (e.g. claude-sonnet-4-5)", color = palette.faint) },
                textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 13.sp, color = palette.text),
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = {
                  onSetProfileModel(pid, manualModel)
                  manualModel = ""
                },
                enabled = manualModel.isNotBlank(),
            ) {
              Text("Use", color = palette.accent)
            }
          }
        }

        // API key pool (+ icon to add)
        Text(
            text = "API keys (${selected.keyCount}/${ByoakHarnessProfile.MAX_KEYS}) — auto-rotation on rate limits",
            style = MonoPillStyle,
            color = palette.muted,
            modifier = Modifier.padding(top = 12.dp),
        )
        selected.keys.forEachIndexed { index, key ->
          Row(
              modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
              verticalAlignment = Alignment.CenterVertically,
          ) {
            Icon(Icons.Filled.Key, contentDescription = null, tint = palette.muted, modifier = Modifier.size(13.dp))
            Text(
                text = "Key ${index + 1} — ${maskKey(key)}",
                style = MonoPillStyle,
                color = palette.textDim,
                modifier = Modifier.padding(start = 8.dp).weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            IconButtonLike(onClick = { onRemoveKey(pid, index) }) {
              Icon(Icons.Outlined.Delete, contentDescription = "Remove key ${index + 1}", tint = palette.faint, modifier = Modifier.size(14.dp))
            }
          }
        }
        if (selected.keyCount >= ByoakHarnessProfile.MAX_KEYS) {
          Text(
              text = "Key pool is full (12 keys) — remove one to add another.",
              style = MonoPillStyle,
              color = palette.amber,
              modifier = Modifier.padding(top = 4.dp),
          )
        } else {
          Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              modifier = Modifier.padding(top = 6.dp),
          ) {
            var showNewKey by rememberSaveable { mutableStateOf(false) }
            OutlinedTextField(
                value = newKey,
                onValueChange = { newKey = it },
                singleLine = true,
                placeholder = { Text("paste API key #${selected.keyCount + 1}", color = palette.faint) },
                textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 13.sp, color = palette.text),
                visualTransformation = if (showNewKey) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                  IconButtonLike(onClick = { showNewKey = !showNewKey }) {
                    Icon(
                        Icons.Outlined.Visibility,
                        contentDescription = if (showNewKey) "Hide key" else "Show key",
                        tint = palette.muted,
                        modifier = Modifier.size(17.dp),
                    )
                  }
                },
                modifier = Modifier.weight(1f),
            )
            // The + icon the user asked for: adds the next key to the pool.
            Box(
                modifier =
                    Modifier.size(44.dp)
                        .clip(CircleShape)
                        .background(if (newKey.isNotBlank()) palette.accentSoft else palette.surface2)
                        .border(1.dp, if (newKey.isNotBlank()) palette.accent else palette.border, CircleShape)
                        .clickable(enabled = newKey.isNotBlank()) {
                          onAddKey(pid, newKey)
                          newKey = ""
                        },
                contentAlignment = Alignment.Center,
            ) {
              Icon(Icons.Outlined.Add, contentDescription = "Add API key", tint = if (newKey.isNotBlank()) palette.accent else palette.faint, modifier = Modifier.size(20.dp))
            }
          }
        }
        if (selected.keyCount > 1) {
          Text(
              text = "Rotation order: key 1 → 2 → … (first key is the primary).",
              style = MonoPillStyle,
              color = palette.faint,
              modifier = Modifier.padding(top = 4.dp),
          )
        }

        // System prompt (optional)
        Text(text = "System prompt (optional — overrides the default)", style = MonoPillStyle, color = palette.muted, modifier = Modifier.padding(top = 12.dp))
        var promptField by rememberSaveable(pid) { mutableStateOf(selected.systemPrompt) }
        OutlinedTextField(
            value = promptField,
            onValueChange = { promptField = it },
            minLines = 2,
            maxLines = 5,
            placeholder = { Text("keep empty to use the built-in coding-agent prompt", color = palette.faint) },
            textStyle = TextStyle(fontFamily = PlusJakartaFamily, fontSize = 13.sp, color = palette.text),
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        )
        TextButton(onClick = { onSetSystemPrompt(pid, promptField) }, enabled = promptField.trim() != selected.systemPrompt) {
          Icon(Icons.Filled.Check, contentDescription = null, tint = palette.textDim, modifier = Modifier.size(14.dp))
          Text("  Save prompt", color = palette.textDim)
        }

        // Tools toggle
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        ) {
          Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "Agent tools",
                style = MaterialTheme.typography.bodyMedium,
                color = palette.text,
            )
            Text(
                text = "bash · read · write · edit · glob · grep · todos — turn off for plain chat",
                style = MonoPillStyle,
                color = palette.faint,
            )
          }
          Switch(checked = selected.toolsEnabled, onCheckedChange = { onSetToolsEnabled(pid, it) })
        }
      }

      Spacer(Modifier.height(10.dp))
      Text(
          text = "Keys stay on this device. Runs stream through the local Go bridge — the OpenCode engine itself is NOT needed for the harness.",
          style = MonoPillStyle,
          color = palette.faint,
      )
      Spacer(Modifier.height(16.dp))
    }
  }
}

/** Masks an API key for the settings list: visible head + tail only. */
internal fun maskKey(key: String): String =
    if (key.length > 14) {
      key.take(7) + "…" + key.takeLast(4)
    } else {
      "•".repeat(key.length.coerceAtMost(12))
    }

@Composable
internal fun EngineStatusCard(
    engine: EngineSnapshot,
    connected: Boolean,
    sseLive: Boolean,
    palette: dev.ocodex.ui.theme.OpencodePalette,
) {
  val (dotColor, label) =
      when (val st = engine.state) {
        is EngineState.Running ->
            if (connected && sseLive) {
              Pair(palette.green, "Connected · live stream · ${st.url.substringAfterLast(':')}")
            } else if (connected) {
              Pair(palette.green, "Connected")
            } else if (engine.bridgeOnly) {
              Pair(palette.red, "Disconnected · OpenCode engine idle")
            } else {
              Pair(palette.amber, "Connecting…")
            }
        is EngineState.Starting -> Pair(palette.amber, "Connecting · ${st.stage}")
        is EngineState.Error -> Pair(palette.red, "Disconnected · ${st.message.take(60)}")
        EngineState.Stopped -> Pair(palette.red, "Disconnected")
      }
  Row(
      modifier =
          Modifier.fillMaxWidth()
              .clip(RoundedCornerShape(12.dp))
              .background(palette.surface2)
              .border(1.dp, palette.border, RoundedCornerShape(12.dp))
              .padding(horizontal = 12.dp, vertical = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(modifier = Modifier.size(9.dp).background(dotColor, CircleShape))
    Column(modifier = Modifier.weight(1f).padding(start = 10.dp)) {
      Text(text = label, style = MaterialTheme.typography.bodyMedium, color = palette.text)
      engine.diagnostics?.let { diag ->
        Text(
            text =
                buildString {
                  append(if (diag.isBridgePresent) "bridge ✓" else "bridge ✗")
                  append("  ")
                  append(if (diag.isBootstrapInstalled) "bootstrap ✓" else "bootstrap ✗")
                  append("  ")
                  append(if (diag.isOpenCodeInstalled) "opencode ✓" else "opencode ✗")
                },
            style = MonoPillStyle,
            color = if (diag.canStartNativeEngine) palette.green else palette.amber,
        )
      }
    }
  }
}

@Composable
internal fun AgentModeCard(
    title: String,
    body: String,
    active: Boolean,
    palette: dev.ocodex.ui.theme.OpencodePalette,
    onClick: () -> Unit,
) {
  Column(
      modifier =
          Modifier.fillMaxWidth()
              .clip(RoundedCornerShape(11.dp))
              .background(if (active) palette.accentSoft else palette.surface2)
              .border(1.dp, if (active) palette.accent else palette.border, RoundedCornerShape(11.dp))
              .clickable(onClick = onClick)
              .padding(horizontal = 12.dp, vertical = 10.dp),
  ) {
    Text(
        text = title,
        style = MaterialTheme.typography.bodyMedium,
        fontWeight = FontWeight.SemiBold,
        color = if (active) palette.accent else palette.text,
    )
    Text(
        text = body,
        style = MonoPillStyle,
        color = palette.faint,
        modifier = Modifier.padding(top = 3.dp),
    )
  }
}

/**
 * v4.2.2: BYOAK direct-chat target picker — only providers that can actually
 * answer in direct mode are selectable: well-known ones with a saved key
 * (Anthropic is excluded — its API is not OpenAI-compatible, it works in the
 * OpenCode engine via env-var injection) and the user's custom providers.
 */
@Composable
internal fun ByoakTargetPicker(
    state: ChatUiState,
    palette: dev.ocodex.ui.theme.OpencodePalette,
    onSetByoakProvider: (String) -> Unit,
    onSetByoakModel: (String) -> Unit,
    onFetchByoakModels: () -> Unit,
) {
  val wellKnownWithKeys =
      listOf(
          "openai" to state.providerConfig.openAiApiKey,
          "groq" to state.providerConfig.groqApiKey,
          "deepseek" to state.providerConfig.deepseekApiKey,
          "xai" to state.providerConfig.xaiApiKey,
          "mistral" to state.providerConfig.mistralApiKey,
          "together" to state.providerConfig.togetherApiKey,
          "openrouter" to state.providerConfig.openRouterApiKey,
          "gemini" to state.providerConfig.geminiApiKey,
      )
          .filter { it.second.isNotBlank() }
          .map { it.first }
  val selectable = wellKnownWithKeys + state.customProviders.map { it.id }

  if (selectable.isEmpty()) {
    Text(
        text =
            "No direct-chat provider yet — save a BYOAK provider API key (any OpenAI-compatible provider) " +
                "or add a custom BYOAK API endpoint below.",
        style = MonoPillStyle,
        color = palette.amber,
    )
    return
  }

  Text(text = "Direct provider", style = MonoPillStyle, color = palette.muted)
  Spacer(Modifier.height(6.dp))
  Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    selectable.chunked(3).forEach { row ->
      Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        row.forEach { provider ->
          val active = state.providerConfig.byoakProviderId == provider
          Box(
              modifier =
                  Modifier.weight(1f)
                      .clip(RoundedCornerShape(8.dp))
                      .background(if (active) palette.accentSoft else palette.surface2)
                      .border(
                          1.dp,
                          if (active) palette.accent else palette.border,
                          RoundedCornerShape(8.dp),
                      )
                      .clickable { onSetByoakProvider(provider) }
                      .padding(horizontal = 9.dp, vertical = 7.dp),
              contentAlignment = Alignment.Center,
          ) {
            Text(
                text = provider,
                style = MonoPillStyle,
                color = if (active) palette.accent else palette.textDim,
            )
          }
        }
        if (row.size < 3) repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
      }
    }
  }

  Spacer(Modifier.height(10.dp))
  Row(
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Text(
        text = "Model: " + state.providerConfig.byoakModel.ifBlank { "(none yet)" },
        style = MonoPillStyle,
        color = palette.textDim,
        modifier = Modifier.weight(1f),
    )
    SecondaryButton(
        label = "Fetch models",
        icon = Icons.Outlined.Refresh,
        enabled = true,
        onClick = onFetchByoakModels,
    )
  }
  if (state.byoakModelOptions.isNotEmpty()) {
    Spacer(Modifier.height(6.dp))
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
      state.byoakModelOptions.take(12).forEach { id ->
        val active = state.providerConfig.byoakModel == id
        Text(
            text = id,
            style = MonoPillStyle,
            color = if (active) palette.accent else palette.textDim,
            modifier =
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(7.dp))
                    .background(if (active) palette.accentSoft else palette.surface2)
                    .clickable { onSetByoakModel(id) }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
        )
      }
      if (state.byoakModelOptions.size > 12) {
        Text(
            text = "… and ${state.byoakModelOptions.size - 12} more — type its ID below",
            style = MonoPillStyle,
            color = palette.faint,
        )
      }
    }
  }
  var manualModel by rememberSaveable { mutableStateOf("") }
  Spacer(Modifier.height(6.dp))
  Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
    OutlinedTextField(
        value = manualModel,
        onValueChange = { manualModel = it },
        singleLine = true,
        placeholder = { Text("model id — e.g. qwen3-coder", color = palette.faint) },
        textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 13.sp, color = palette.text),
        modifier = Modifier.weight(1f),
    )
    SecondaryButton(
        label = "Use",
        icon = Icons.Filled.Check,
        enabled = manualModel.isNotBlank(),
        onClick = {
          onSetByoakModel(manualModel.trim())
          manualModel = ""
        },
    )
  }
  if (state.byoakConfig != null) {
    Text(
        text = "Ready: ${state.byoakConfig.displayName} · ${state.byoakConfig.model} — go back and chat.",
        style = MonoPillStyle,
        color = palette.green,
        modifier = Modifier.padding(top = 6.dp),
    )
  }
}

@Composable
internal fun SettingsSection(title: String) {
  val palette = LocalOpencodePalette.current
  Text(
      text = title.uppercase(),
      style =
          TextStyle(
              fontFamily = JetBrainsMonoFamily,
              fontWeight = FontWeight.SemiBold,
              fontSize = 10.sp,
              letterSpacing = 1.4.sp,
          ),
      color = palette.muted,
      modifier = Modifier.padding(top = 16.dp, bottom = 8.dp),
  )
}

@Composable
internal fun PrimaryButton(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
  val palette = LocalOpencodePalette.current
  Box(
      modifier =
          modifier
              .clip(RoundedCornerShape(11.dp))
              .background(
                  if (enabled) {
                    Brush.horizontalGradient(listOf(palette.accent.copy(alpha = 0.92f), palette.accent))
                  } else {
                    Brush.horizontalGradient(listOf(palette.surface3, palette.surface3))
                  },
              )
              .clickable(enabled = enabled, onClick = onClick)
              .padding(horizontal = 14.dp, vertical = 11.dp),
      contentAlignment = Alignment.Center,
  ) {
    Text(
        text = label,
        style = MaterialTheme.typography.labelLarge,
        color = if (enabled) palette.onAccent else palette.faint,
        fontWeight = FontWeight.SemiBold,
    )
  }
}

@Composable
internal fun SecondaryButton(
    label: String,
    icon: ImageVector,
    enabled: Boolean = true,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
  val palette = LocalOpencodePalette.current
  Row(
      modifier =
          modifier
              .clip(RoundedCornerShape(11.dp))
              .background(palette.surface2)
              .border(1.dp, palette.border, RoundedCornerShape(11.dp))
              .clickable(enabled = enabled, onClick = onClick)
              .padding(horizontal = 10.dp, vertical = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.Center,
  ) {
    Icon(icon, contentDescription = null, tint = palette.textDim, modifier = Modifier.size(14.dp))
    Text(
        text = label,
        style = MaterialTheme.typography.labelLarge,
        color = if (enabled) palette.textDim else palette.faint,
        modifier = Modifier.padding(start = 6.dp),
        maxLines = 1,
    )
  }
}

@Composable
private fun SimpleInputDialog(
    title: String,
    placeholder: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
  val palette = LocalOpencodePalette.current
  var text by rememberSaveable { mutableStateOf("") }
  StudioSheet(title = title, subtitle = null, onDismiss = onDismiss) {
    Column(modifier = Modifier.padding(horizontal = 18.dp).padding(bottom = 18.dp)) {
      OutlinedTextField(
          value = text,
          onValueChange = { text = it },
          singleLine = true,
          placeholder = { Text(placeholder, color = palette.faint) },
          textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 14.sp, color = palette.text),
          modifier = Modifier.fillMaxWidth(),
      )
      Row(modifier = Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        PrimaryButton(
            label = "Create",
            enabled = text.isNotBlank(),
            onClick = { onConfirm(text) },
            modifier = Modifier.weight(1f),
        )
        SecondaryButton(label = "Cancel", icon = Icons.Outlined.Close, onClick = onDismiss, modifier = Modifier.weight(0.7f))
      }
    }
  }
}

@Composable
internal fun ConfirmDialog(
    title: String,
    body: String,
    confirmLabel: String,
    danger: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
  val palette = LocalOpencodePalette.current
  StudioSheet(title = title, subtitle = null, onDismiss = onDismiss) {
    Column(modifier = Modifier.padding(horizontal = 18.dp).padding(bottom = 18.dp)) {
      Text(text = body, style = MaterialTheme.typography.bodyMedium, color = palette.textDim)
      Row(modifier = Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(
            modifier =
                Modifier.weight(1f)
                    .clip(RoundedCornerShape(11.dp))
                    .background(if (danger) palette.red.copy(alpha = 0.15f) else palette.accentSoft)
                    .border(
                        1.dp,
                        if (danger) palette.red.copy(alpha = 0.4f) else palette.accentSoftStrong,
                        RoundedCornerShape(11.dp),
                    )
                    .clickable(onClick = onConfirm)
                    .padding(horizontal = 14.dp, vertical = 11.dp),
            contentAlignment = Alignment.Center,
        ) {
          Text(
              text = confirmLabel,
              style = MaterialTheme.typography.labelLarge,
              color = if (danger) palette.red else palette.accent,
          )
        }
        SecondaryButton(label = "Cancel", icon = Icons.Outlined.Close, onClick = onDismiss, modifier = Modifier.weight(0.7f))
      }
    }
  }
}

fun formatRelativeTime(ts: Long): String {
  if (ts <= 0L) return "—"
  val diff = System.currentTimeMillis() - ts
  val minutes = diff / 60_000
  return when {
    minutes < 1 -> "just now"
    minutes < 60 -> "${minutes}m ago"
    minutes < 60 * 24 -> "${minutes / 60}h ago"
    minutes < 60 * 24 * 7 -> "${minutes / (60 * 24)}d ago"
    else -> "${minutes / (60 * 24 * 7)}w ago"
  }
}
