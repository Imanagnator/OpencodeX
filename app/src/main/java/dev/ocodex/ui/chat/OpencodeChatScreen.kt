package dev.ocodex.ui.chat

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ocodex.R
import dev.ocodex.engine.EngineState
import dev.ocodex.opencode.OpenCodeAssistantPart
import dev.ocodex.opencode.OpenCodeMessage
import dev.ocodex.ui.ActiveOverlay
import dev.ocodex.ui.ActivePanel
import dev.ocodex.ui.ChatUiState
import dev.ocodex.ui.OpencodeXViewModel
import dev.ocodex.ui.theme.JetBrainsMonoFamily
import dev.ocodex.ui.theme.LocalOpencodePalette
import dev.ocodex.ui.theme.MonoPillStyle
import dev.ocodex.ui.theme.PlusJakartaFamily
import dev.ocodex.engine.AgentClockStatus
import dev.ocodex.engine.ChatExportFormat
import dev.ocodex.engine.PreparedExportFile
import dev.ocodex.ui.PendingAppCloseState
import dev.ocodex.ui.settings.SettingsCategory
import dev.ocodex.ui.settings.SettingsScreen
import dev.ocodex.ui.tools.AgentClockPanel
import dev.ocodex.ui.tools.AgentSwarmPanel
import dev.ocodex.ui.tools.FilesPanel
import dev.ocodex.ui.tools.GitPanel
import kotlinx.coroutines.launch

@Composable
fun OpencodeChatScreen(
    viewModel: OpencodeXViewModel,
    modifier: Modifier = Modifier,
) {
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  val palette = LocalOpencodePalette.current
  val listState = rememberLazyListState()
  val scope = rememberCoroutineScope()

  var thinkingPreviewMessage by remember { mutableStateOf<OpenCodeMessage.AssistantMessage?>(null) }
  var pendingExportFile by remember { mutableStateOf<PreparedExportFile?>(null) }

  val attachFileLauncher =
      rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.attachDocumentUri(uri)
      }

  val saveExportDocxLauncher =
      rememberLauncherForActivityResult(
          ActivityResultContracts.CreateDocument(ChatExportFormat.DOCX.mimeType),
      ) { uri ->
        val file = pendingExportFile
        if (uri != null && file != null) {
          viewModel.savePreparedExportToUri(file, uri)
          pendingExportFile = null
        }
      }

  val saveExportMdLauncher =
      rememberLauncherForActivityResult(
          ActivityResultContracts.CreateDocument(ChatExportFormat.MARKDOWN.mimeType),
      ) { uri ->
        val file = pendingExportFile
        if (uri != null && file != null) {
          viewModel.savePreparedExportToUri(file, uri)
          pendingExportFile = null
        }
      }

  val saveExportPdfLauncher =
      rememberLauncherForActivityResult(
          ActivityResultContracts.CreateDocument(ChatExportFormat.PDF.mimeType),
      ) { uri ->
        val file = pendingExportFile
        if (uri != null && file != null) {
          viewModel.savePreparedExportToUri(file, uri)
          pendingExportFile = null
        }
      }

  BackHandler(enabled = state.drawerOpen || state.activeOverlay != ActiveOverlay.NONE || state.activePanel != ActivePanel.NONE) {
    when {
      // Backing out of the one-time tour counts as "seen it" — never trap the
      // user in an intro they didn't ask to re-enter.
      state.activeOverlay == ActiveOverlay.WELCOME -> viewModel.completeOnboarding()
      state.activeOverlay != ActiveOverlay.NONE -> viewModel.closeOverlay()
      state.activePanel != ActivePanel.NONE -> viewModel.closePanel()
      state.drawerOpen -> viewModel.setDrawerOpen(false)
    }
  }

  val showScrollToBottom by remember {
    derivedStateOf {
      val total = listState.layoutInfo.totalItemsCount
      val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
      total > 2 && lastVisible < total - 2
    }
  }

  // v4.2.0 chat direction fix: the thread is anchored to the BOTTOM (like every
  // normal chat app). Short conversations hug the composer and grow upward; the
  // scroll bar only engages once the content actually overflows.
  val isAtBottom by remember {
    derivedStateOf {
      val info = listState.layoutInfo
      val total = info.totalItemsCount
      val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: 0
      total <= 1 || lastVisible >= total - 2
    }
  }

  // Jump (animated) to the newest item when a message is appended — but never
  // yank the list while the user is reading back through history.
  // v4.2.2: threadMessages so the auto-follow works in BOTH agent systems
  // (OpenCode engine session and BYOAK direct chat).
  LaunchedEffect(state.threadMessages.size) {
    if (state.threadMessages.isNotEmpty() && isAtBottom) {
      val target = listState.layoutInfo.totalItemsCount - 1
      if (target >= 0) listState.animateScrollToItem(target)
    }
  }

  // While a reply streams, its text grows without changing the item count.
  // Follow the growth only when the reader is already at the bottom.
  val lastMessageTextLength =
      remember(state.threadMessages) {
        (state.threadMessages.lastOrNull() as? OpenCodeMessage.AssistantMessage)
            ?.parts
            ?.sumOf { part -> (part as? OpenCodeAssistantPart.TextPart)?.text?.length ?: 0 }
            ?: 0
      }
  LaunchedEffect(lastMessageTextLength) {
    if (state.threadMessages.isNotEmpty() && isAtBottom && lastMessageTextLength > 0) {
      val target = listState.layoutInfo.totalItemsCount - 1
      if (target >= 0) listState.scrollToItem(target)
    }
  }

  Box(
      modifier =
          modifier
              .fillMaxSize()
              .background(palette.bg)
              .drawBehind {
                drawCircle(
                    brush =
                        Brush.radialGradient(
                            colors =
                                listOf(
                                    palette.bgGlow.copy(alpha = if (palette.isDark) 0.22f else 0.14f),
                                    Color.Transparent,
                                ),
                            center = Offset(size.width * 0.5f, 0f),
                            radius = size.width * 0.9f,
                        ),
                    radius = size.width * 0.9f,
                    center = Offset(size.width * 0.5f, 0f),
                )
              },
  ) {
    Column(modifier = Modifier.fillMaxSize().widthIn(max = 760.dp).align(Alignment.TopCenter)) {
      // ── Top bar ──
      StudioTopBar(
          state = state,
          onOpenDrawer = { viewModel.setDrawerOpen(true) },
          onSelectAgentMode = viewModel::setAgentMode,
          onOpenModelPicker = { viewModel.openOverlay(ActiveOverlay.MODEL_PICKER) },
          onNewChat = viewModel::startNewChat,
          onOpenSettings = { viewModel.openOverlay(ActiveOverlay.SETTINGS) },
          onOpenFiles = { viewModel.openPanel(ActivePanel.FILES) },
          onOpenGit = { viewModel.openPanel(ActivePanel.GIT) },
          onOpenClock = { viewModel.openPanel(ActivePanel.CLOCK) },
          onOpenSwarm = { viewModel.openPanel(ActivePanel.SWARM) },
      )

      // ── AI App-Close Cancellable Countdown / Blocked Banner ──
      state.pendingAppClose?.let { pending ->
        AgentAppCloseBanner(
            pending = pending,
            onCancel = viewModel::cancelPendingAppClose,
            onConfirmNow = viewModel::confirmPendingAppCloseNow,
        )
      }

      // ── Chat thread ──
      Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
        if (state.threadMessages.isEmpty()) {
          LazyColumn(
              modifier = Modifier.fillMaxSize().testTag("chat_empty_scroll"),
              contentPadding = PaddingValues(bottom = 20.dp),
          ) {
            item {
              ChatEmptyState(
                  showSetupBanner = state.showFirstRunSetupBanner,
                  isSetupRunning = state.setup.isRunning,
                  needsBundledApk = state.setup.needsBundledApk,
                  activeAgentMode = state.providerConfig.agentMode,
                  // v4.4.0: name the ACTIVE agent system — OpenCode model in
                  // engine mode, the harness agent + model in BYOAK harness mode.
                  activeModelLabel =
                      when {
                        state.providerConfig.agentMode == dev.ocodex.engine.AgentMode.BYOAK_HARNESS ->
                            state.activeHarnessProfile?.let { "${it.displayName} · ${it.model.ifBlank { "no model yet" }}" } ?: "BYOAK agent harness"
                        state.providerConfig.agentMode == dev.ocodex.engine.AgentMode.BYOAK_DIRECT ->
                            state.providerConfig.byoakModel.ifBlank { "BYOAK direct chat" }
                        else -> state.selectedModel?.name ?: "OpenCode Free"
                      },
                  activeWorkspaceName = shortWorkspaceLabel(state.activeChatRoot),
                  onOpenSetup = { viewModel.openOverlay(ActiveOverlay.FIRST_RUN_SETUP) },
                  onPickSuggestion = { prompt -> viewModel.updateComposer(prompt) },
              )
            }
          }
        } else {
          LazyColumn(
              state = listState,
              modifier = Modifier.fillMaxSize().testTag("chat_messages_list"),
              contentPadding = PaddingValues(top = 10.dp, bottom = 16.dp),
              verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.Bottom),
          ) {
            item(key = "session_pill") {
              Row(
                  modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                  horizontalArrangement = Arrangement.Center,
                  verticalAlignment = Alignment.CenterVertically,
              ) {
                Text(
                    // v4.4.0: harness threads are per-agent — show which agent's
                    // thread this is instead of the engine session title.
                    text =
                        when {
                          state.providerConfig.agentMode == dev.ocodex.engine.AgentMode.BYOAK_HARNESS ->
                              "${state.activeHarnessProfile?.displayName ?: "Agent"} · agent harness"
                          else -> state.activeSession?.title?.take(34) ?: "New session"
                        },
                    style = MonoPillStyle,
                    color = palette.faint,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier =
                        Modifier.clip(RoundedCornerShape(20.dp))
                            .background(palette.surface2)
                            .border(1.dp, palette.border, RoundedCornerShape(20.dp))
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                )
                Spacer(Modifier.width(6.dp))
                Row(
                    modifier =
                        Modifier.clip(RoundedCornerShape(20.dp))
                            .background(palette.surface2)
                            .border(1.dp, palette.border, RoundedCornerShape(20.dp))
                            .clickable { viewModel.copyFullConversation() }
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                            .testTag("copy_full_chat_button"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                  Icon(
                      Icons.Outlined.ContentCopy,
                      contentDescription = "Copy entire chat",
                      tint = palette.textDim,
                      modifier = Modifier.size(12.dp),
                  )
                  Text(
                      text = "Copy chat",
                      style = MonoPillStyle,
                      color = palette.textDim,
                  )
                }
              }
            }

            itemsIndexed(state.threadMessages, key = { _, m -> m.id }) { idx, msg ->
              // v4.4.0: isThreadBusy covers BYOAK harness runs so the streaming
              // indicator attaches to the newest bubble in the active agent's
              // thread too (isSessionBusy only covers the engine session).
              val isStreaming =
                  (state.isSessionBusy || state.isThreadBusy) &&
                      idx == state.threadMessages.lastIndex &&
                      msg is OpenCodeMessage.AssistantMessage
              ChatMessageBubble(
                  message = msg,
                  isStreamingMessage = isStreaming,
                  onCopyText = { text -> viewModel.copyToClipboard("OpencodeX", text, "Copied") },
                  onEditAndResend = { text -> viewModel.updateComposer(text) },
                  ttsSpeakingMessageId = state.ttsSpeakingMessageId,
                  ttsLoadingMessageId = state.ttsLoadingMessageId,
                  onToggleSpeak = viewModel::toggleSpeakMessage,
                  onShareMessage = viewModel::shareAssistantMessage,
                  onBranchMessage = viewModel::branchFromMessage,
                  onExportMessage = { targetMsg, format ->
                    viewModel.prepareAssistantExport(targetMsg, format) { prepared ->
                      pendingExportFile = prepared
                    }
                  },
                  onShowThinkingSteps = { targetMsg -> thinkingPreviewMessage = targetMsg },
              )
            }

            if (state.sessionDiffs.isNotEmpty()) {
              item(key = "workspace_diffs") {
                Column(modifier = Modifier.fillMaxWidth()) {
                  Text(
                      text = "WORKSPACE CHANGES",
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
                  WorkspaceDiffCard(diffs = state.sessionDiffs)
                }
              }
            }
          }
        }

        // Scroll-to-bottom pill
        androidx.compose.animation.AnimatedVisibility(
            visible = showScrollToBottom,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomEnd).padding(14.dp),
        ) {
          Surface(
              onClick = {
                scope.launch {
                  // v4.3.0: target the true LAST item of the LazyColumn — the
                  // message list is preceded by the session pill (index 0), so
                  // scrolling to threadMessages.lastIndex landed one bubble too
                  // early. totalItemsCount also covers the workspace-diffs item.
                  if (state.threadMessages.isNotEmpty()) {
                    listState.animateScrollToItem(listState.layoutInfo.totalItemsCount - 1)
                  }
                }
              },
              color = palette.surface3,
              shape = CircleShape,
              modifier =
                  Modifier.size(38.dp)
                      .border(1.dp, palette.borderStrong, CircleShape)
                      .testTag("scroll_bottom_button"),
          ) {
            Box(contentAlignment = Alignment.Center) {
              Icon(
                  imageVector = Icons.Outlined.ArrowDownward,
                  contentDescription = stringResource(R.string.cd_scroll_bottom),
                  tint = palette.textDim,
                  modifier = Modifier.size(17.dp),
              )
            }
          }
        }

        // Toast
        androidx.compose.animation.AnimatedVisibility(
            visible = !state.toastMessage.isNullOrBlank(),
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp),
        ) {
          val msg = state.toastMessage.orEmpty()
          val bg = if (state.toastIsError) palette.red.copy(alpha = 0.22f) else palette.surface3
          val border = if (state.toastIsError) palette.red.copy(alpha = 0.45f) else palette.borderStrong
          Text(
              text = msg,
              style = MaterialTheme.typography.bodySmall,
              color = palette.text,
              modifier =
                  Modifier.clip(RoundedCornerShape(12.dp))
                      .background(bg)
                      .border(1.dp, border, RoundedCornerShape(12.dp))
                      .padding(horizontal = 16.dp, vertical = 9.dp),
          )
        }
      }

      // ── Agent questions (forms) & permissions ──
      state.pendingForms.forEach { form ->
        FormRequestCard(
            form = form,
            onReply = { answers -> viewModel.replyForm(form, answers) },
            onCancel = { viewModel.cancelForm(form) },
        )
      }

      state.pendingPermissions.forEach { req ->
        PermissionRequestCard(
            request = req,
            onReply = { decision -> viewModel.replyPermission(req, decision) },
        )
      }

      // ── Composer ──
      ComposerDock(
          state = state,
          onTextChange = viewModel::updateComposer,
          onToggleMode = viewModel::toggleBuildPlanAgent,
          onAttachFile = {
            attachFileLauncher.launch(arrayOf("text/*", "application/json", "image/*", "*/*"))
          },
          onCommandPick = viewModel::updateComposer,
          onSend = {
            // A leading slash runs a registered OpenCode command (TUI parity):
            // "/init", "/review fix the parser", etc.
            val text = state.composerText.trim()
            if (text.startsWith("/") && text.length > 1) {
              val name = text.drop(1).substringBefore(' ').trim()
              val args = text.drop(1).substringAfter(' ', "").trim()
              viewModel.runCommand(name, args)
            } else {
              viewModel.sendPrompt()
            }
          },
          onStop = viewModel::stopActiveReply,
          onRemoveIngested = viewModel::removeIngestedFile,
      )
    }

    // ── Drawer scrim + panel ──
    AnimatedVisibility(
        visible = state.drawerOpen,
        enter = fadeIn(),
        exit = fadeOut(),
    ) {
      Box(
          modifier =
              Modifier.fillMaxSize()
                  .background(Color.Black.copy(alpha = 0.58f))
                  .clickable { viewModel.setDrawerOpen(false) },
      )
    }
    AnimatedVisibility(
        visible = state.drawerOpen,
        enter = slideInHorizontally(initialOffsetX = { -it }),
        exit = slideOutHorizontally(targetOffsetX = { -it }),
        modifier = Modifier.align(Alignment.CenterStart),
    ) {
      ConversationsDrawerPanel(
          state = state,
          onClose = { viewModel.setDrawerOpen(false) },
          onSearchChange = viewModel::updateSearchQuery,
          onNewChat = viewModel::startNewChat,
          onSelectSession = viewModel::selectSession,
          onDeleteSession = viewModel::deleteSession,
          onCompactSession = viewModel::compactActiveSession,
          onForkSession = viewModel::forkActiveSession,
          onSelectProject = viewModel::selectProject,
          onCreateProject = viewModel::createProject,
          onDeleteProject = viewModel::deleteProject,
          onOpenSettings = { viewModel.openOverlay(ActiveOverlay.SETTINGS) },
          onExportChat = {
            val md = viewModel.exportActiveSessionMarkdown()
            if (md != null) {
              viewModel.copyToClipboard("OpencodeX Session", md, "Session Markdown copied")
              viewModel.setDrawerOpen(false)
            } else {
              viewModel.showToast("No messages to export yet", isError = true)
            }
          },
          onExitApp = viewModel::exitApplication,
          onSelectHarnessProfile = viewModel::setActiveHarnessProfile,
      )
    }

    // ── Tool panel scrim ──
    AnimatedVisibility(
        visible = state.activePanel != ActivePanel.NONE,
        enter = fadeIn(),
        exit = fadeOut(),
    ) {
      Box(
          modifier =
              Modifier.fillMaxSize()
                  .background(Color.Black.copy(alpha = 0.5f))
                  .clickable { viewModel.closePanel() },
      )
    }

    // ── Files panel ──
    AnimatedVisibility(
        visible = state.activePanel == ActivePanel.FILES,
        enter = slideInHorizontally(initialOffsetX = { it }),
        exit = slideOutHorizontally(targetOffsetX = { it }),
        modifier = Modifier.align(Alignment.CenterEnd),
    ) {
      FilesPanel(
          state = state.files,
          // v5.2.0: the folder icon shows ONLY the current chat's content — the
          // project folder for a project chat, the chat's own folder otherwise.
          workspaceRoot = state.activeChatRoot,
          isExportingFile = state.isExportingFile,
          viewModel = viewModel,
          onClose = viewModel::closePanel,
      )
    }

    // ── Git panel ──
    AnimatedVisibility(
        visible = state.activePanel == ActivePanel.GIT,
        enter = slideInHorizontally(initialOffsetX = { it }),
        exit = slideOutHorizontally(targetOffsetX = { it }),
        modifier = Modifier.align(Alignment.CenterEnd),
    ) {
      GitPanel(
          state = state.git,
          viewModel = viewModel,
          onClose = viewModel::closePanel,
      )
    }

    // ── Agent Clock panel ──
    AnimatedVisibility(
        visible = state.activePanel == ActivePanel.CLOCK,
        enter = slideInHorizontally(initialOffsetX = { it }),
        exit = slideOutHorizontally(targetOffsetX = { it }),
        modifier = Modifier.align(Alignment.CenterEnd),
    ) {
      AgentClockPanel(
          state = state,
          onScheduleClock = { label, prompt, delayMin, sleepMode, sessionTarget, newSessionTitle, watchCmd, sleepNow ->
            viewModel.scheduleAgentClock(
                label = label,
                prompt = prompt,
                delayMinutes = delayMin,
                sleepMode = sleepMode,
                sessionTarget = sessionTarget,
                newSessionTitle = newSessionTitle,
                watchCommand = watchCmd,
                sleepImmediately = sleepNow,
                fromAiTool = false,
            )
          },
          onCancelClock = viewModel::cancelAgentClock,
          onRunClockNow = viewModel::runAgentClockNow,
          onClearHistory = viewModel::clearAgentClockHistory,
          onRefreshJobs = viewModel::refreshBackgroundJobs,
          onKillJob = viewModel::killBackgroundJob,
          onOpenPermissions = {
            viewModel.closePanel()
            viewModel.openOverlay(ActiveOverlay.SETTINGS)
          },
          onClose = viewModel::closePanel,
      )
    }

    // ── Agent Swarm panel ──
    AnimatedVisibility(
        visible = state.activePanel == ActivePanel.SWARM,
        enter = slideInHorizontally(initialOffsetX = { it }),
        exit = slideOutHorizontally(targetOffsetX = { it }),
        modifier = Modifier.align(Alignment.CenterEnd),
    ) {
      AgentSwarmPanel(
          state = state,
          onRefresh = { viewModel.refreshSwarmState(silent = true) },
          onDispatchTask = { title, goal, commands, autoMatch, maxRetries, wakeDeadEnd, wakeComplete, sessionTarget, sessionTitle ->
            viewModel.dispatchSwarmTask(
                title = title,
                goal = goal,
                commands = commands,
                autoMatchPlaybook = autoMatch,
                maxRetries = maxRetries,
                wakeOnDeadEnd = wakeDeadEnd,
                wakeOnComplete = wakeComplete,
                sessionTarget = sessionTarget,
                sessionTitle = sessionTitle,
            )
          },
          onCancelTask = viewModel::cancelSwarmTask,
          onRetryTask = viewModel::retrySwarmTask,
          onDeleteTask = viewModel::deleteSwarmTask,
          onWakeAiWithTask = viewModel::wakeAiWithSwarmTask,
          onLearnPattern = viewModel::learnSwarmPattern,
          onLearnAvoidRule = viewModel::learnSwarmAvoidRule,
          onDeletePlaybookEntry = viewModel::deleteSwarmPlaybookEntry,
          onClearNotes = viewModel::clearSwarmNotes,
          onSetConfig = viewModel::setSwarmConfig,
          onClose = viewModel::closePanel,
      )
    }
  }

  // ── Modal sheets ──
  when (state.activeOverlay) {
    ActiveOverlay.FIRST_RUN_SETUP -> {
      FirstRunSetupSheet(
          state = state,
          onDismiss = viewModel::closeOverlay,
          onRunSetup = viewModel::runFirstTimeSetupAndDownload,
          onCheckLatestApk = viewModel::checkLatestBundledApk,
          onOpenSettings = { viewModel.openOverlay(ActiveOverlay.SETTINGS) },
      )
    }
    ActiveOverlay.MODEL_PICKER -> {
      ModelPickerSheet(
          state = state,
          onDismiss = viewModel::closeOverlay,
          onSelectAgent = viewModel::selectAgent,
          onSelectModel = viewModel::selectModel,
          onOpenSettings = {
            viewModel.openOverlay(
                if (state.providerConfig.agentMode != dev.ocodex.engine.AgentMode.OPENCODE) {
                  ActiveOverlay.HARNESS_SETUP
                } else {
                  ActiveOverlay.SETTINGS
                },
            )
          },
          onSetHarnessModel = viewModel::setHarnessModelActive,
          onFetchHarnessModels = viewModel::fetchActiveHarnessModels,
          onSetByoakModel = viewModel::setByoakModel,
          onFetchByoakModels = viewModel::fetchByoakModels,
      )
    }
    ActiveOverlay.SETTINGS,
    ActiveOverlay.HARNESS_SETUP -> {
      val initialCategory =
          if (state.activeOverlay == ActiveOverlay.HARNESS_SETUP) {
            SettingsCategory.BYOAK_HARNESS
          } else {
            SettingsCategory.APP_SETTINGS
          }
      SettingsScreen(
          state = state,
          initialCategory = initialCategory,
          onDismiss = viewModel::closeOverlay,
          onOpenSetup = { viewModel.openOverlay(ActiveOverlay.FIRST_RUN_SETUP) },
          onStartEngine = viewModel::startLocalEngine,
          onStopEngine = viewModel::stopLocalEngine,
          onRestartEngine = viewModel::restartLocalEngine,
          onReconnect = viewModel::reconnectNow,
          onSetTheme = viewModel::setThemeMode,
          onSetAgentMode = viewModel::setAgentMode,
          onSetByoakProvider = viewModel::setByoakProvider,
          onSetByoakModel = viewModel::setByoakModel,
          onFetchByoakModels = viewModel::fetchByoakModels,
          onSaveRemoteUrl = viewModel::saveRemoteUrl,
          onSaveRemotePassword = viewModel::saveRemotePassword,
          onAddApiKey = { provider, key -> viewModel.addProviderApiKey(provider, key, provider) },
          onRemoveApiKey = viewModel::removeProviderApiKey,
          onAddCustomProvider = viewModel::addCustomAiProvider,
          onRemoveCustomProvider = viewModel::removeCustomAiProvider,
          onReplayIntro = viewModel::replayOnboarding,
          onDeleteCredential = viewModel::deleteCredential,
          onCopyLogs = viewModel::copyEngineLogs,
          onClearLogs = viewModel::clearEngineLogs,
          onCopyHarnessLogs = viewModel::copyHarnessLogs,
          onClearHarnessLogs = viewModel::clearHarnessLogs,
          onResetAll = viewModel::resetAllLocalSettings,
          onExitApp = viewModel::exitApplication,
          onAddHarnessProfile = viewModel::addHarnessProfile,
          onDeleteHarnessProfile = viewModel::deleteHarnessProfile,
          onSelectHarnessProfile = viewModel::setActiveHarnessProfile,
          onSetHarnessProfileName = viewModel::setHarnessName,
          onSetHarnessProfileProvider = viewModel::setHarnessProvider,
          onSetHarnessProfileCustomBaseUrl = viewModel::setHarnessCustomBaseUrl,
          onSetHarnessProfileModel = viewModel::setHarnessModel,
          onFetchHarnessProfileModels = viewModel::fetchHarnessModels,
          onAddHarnessKey = viewModel::addHarnessKey,
          onRemoveHarnessKey = viewModel::removeHarnessKey,
          onSetHarnessSystemPrompt = viewModel::setHarnessSystemPrompt,
          onSetHarnessToolsEnabled = viewModel::setHarnessToolsEnabled,
          onSetAllowAgentAppClose = viewModel::setAllowAgentAppClose,
          onSetAgentClockEnabled = viewModel::setAgentClockEnabled,
          onSetAgentClockMaxChain = viewModel::setAgentClockMaxChain,
          onSetAgentClockAutoRunBackground = viewModel::setAgentClockAutoRunBackground,
          onSetAgentClockAllowFullScreen = viewModel::setAgentClockAllowFullScreen,
          onSetAgentClockSoundEnabled = viewModel::setAgentClockSoundEnabled,
          onLoadTtsVoices = viewModel::loadTtsVoices,
          onSetTtsVoice = viewModel::setTtsVoice,
          onSetTtsRatePercent = viewModel::setTtsRatePercent,
          onPreviewTtsVoice = viewModel::previewTtsVoice,
          onPreviewOfflineTtsVoice = viewModel::previewOfflineTtsVoice,
          onDownloadOfflineTtsVoice = viewModel::downloadOfflineTtsVoice,
          onDeleteOfflineTtsVoice = viewModel::deleteOfflineTtsVoice,
          onRefreshOfflineTts = viewModel::refreshOfflineTtsState,
          onStopTts = viewModel::stopSpeaking,
          onRefreshClockPermissions = viewModel::refreshAgentClockPermissions,
          onOpenAgentClockPanel = { viewModel.openPanel(ActivePanel.CLOCK) },
          onConnectGitHubCloud = viewModel::connectGitHubCloud,
          onRefreshGitHubRepos = viewModel::refreshGitHubRepos,
          onLockGitHubRepo = viewModel::lockGitHubRepo,
          onUnlockGitHubRepo = viewModel::unlockGitHubRepo,
          onToggleWorkspaceMode = viewModel::toggleWorkspaceExecutionMode,
          onSetGitHubPushCooldown = viewModel::setGitHubPushCooldown,
          onRefreshCloudWorkspace = { viewModel.refreshCloudWorkspace(fetchRuns = true) },
          onPushToCloudWorkspace = { viewModel.pushToCloudWorkspace() },
          onPullFromCloudWorkspace = viewModel::pullFromCloudWorkspace,
          onLogoutGitHubCloud = viewModel::logoutGitHubCloud,
      )
    }
    ActiveOverlay.WELCOME -> {
      OnboardingTour(
          state = state,
          onRunSetup = viewModel::runFirstTimeSetupAndDownload,
          onOpenSettings = { viewModel.completeOnboarding(ActiveOverlay.SETTINGS) },
          onComplete = viewModel::completeOnboarding,
      )
    }
    ActiveOverlay.NONE -> Unit
  }

  thinkingPreviewMessage?.let { targetMsg ->
    ThinkingStepsDialog(
        message = targetMsg,
        onCopyText = { text -> viewModel.copyToClipboard("Thinking steps", text, "Thinking steps copied") },
        onDismiss = { thinkingPreviewMessage = null },
    )
  }

  pendingExportFile?.let { prepared ->
    ExportReadyDialog(
        prepared = prepared,
        onSaveToDevice = {
          when (prepared.format) {
            ChatExportFormat.DOCX -> saveExportDocxLauncher.launch(prepared.fileName)
            ChatExportFormat.MARKDOWN -> saveExportMdLauncher.launch(prepared.fileName)
            ChatExportFormat.PDF -> saveExportPdfLauncher.launch(prepared.fileName)
          }
        },
        onShareOrOpen = {
          viewModel.sharePreparedExport(prepared)
          pendingExportFile = null
        },
        onDismiss = { pendingExportFile = null },
    )
  }
}

// ─────────────────────────────────────────────────────────────────────────────
// Top bar
// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun StudioTopBar(
    state: ChatUiState,
    onOpenDrawer: () -> Unit,
    onSelectAgentMode: (dev.ocodex.engine.AgentMode) -> Unit,
    onOpenModelPicker: () -> Unit,
    onNewChat: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenFiles: () -> Unit,
    onOpenGit: () -> Unit,
    onOpenClock: () -> Unit,
    onOpenSwarm: () -> Unit,
) {
  val palette = LocalOpencodePalette.current
  val connInfo = resolveConnectionIndicator(state)
  val statusColor = connInfo.state.colorFor(palette)
  val statusLabel = connInfo.label
  val hasActiveClock =
      state.agentClocks.any { it.status == AgentClockStatus.SCHEDULED } ||
          state.backgroundJobs.any { it.isRunning }
  val swarmActive = state.swarm.busyWorkerCount > 0 || state.swarm.activeTaskCount > 0
  val swarmDeadEnd = state.swarm.deadEndTaskCount > 0

  Column(
      modifier =
          Modifier.fillMaxWidth()
              .background(palette.surface.copy(alpha = 0.92f))
              .statusBarsPadding(),
  ) {
    // Row 1: Drawer + OpencodeX title & Green/Yellow/Red indicator (no logo before title) + action buttons
    Row(
        modifier = Modifier.fillMaxWidth().height(54.dp).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
      IconAction(
          icon = Icons.Outlined.Menu,
          contentDescription = stringResource(R.string.cd_open_drawer),
          onClick = onOpenDrawer,
      )
      Column(modifier = Modifier.weight(1f).padding(start = 6.dp)) {
        Text(
            text = "OpencodeX",
            style =
                TextStyle(
                    fontFamily = PlusJakartaFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                ),
            color = palette.text,
            maxLines = 1,
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.testTag("connection_status_indicator"),
        ) {
          Box(modifier = Modifier.size(8.dp).background(statusColor, CircleShape))
          Text(
              text = statusLabel,
              style = MonoPillStyle,
              color = statusColor,
              modifier = Modifier.padding(start = 5.dp),
          )
        }
      }

      Box(modifier = Modifier.testTag("topbar_swarm_button")) {
        IconAction(
            icon = Icons.Outlined.Hub,
            contentDescription = "Open Agent Swarm panel",
            onClick = onOpenSwarm,
            active = state.activePanel == ActivePanel.SWARM,
        )
        if (swarmActive || swarmDeadEnd) {
          Box(
              modifier =
                  Modifier.align(Alignment.TopEnd)
                      .padding(top = 6.dp, end = 6.dp)
                      .size(7.dp)
                      .background(if (swarmDeadEnd) palette.red else palette.green, CircleShape),
          )
        }
      }
      Box(modifier = Modifier.testTag("topbar_clock_button")) {
        IconAction(
            icon = Icons.Outlined.Alarm,
            contentDescription = "Open Agent Clock panel",
            onClick = onOpenClock,
            active = state.activePanel == ActivePanel.CLOCK,
        )
        if (hasActiveClock) {
          Box(
              modifier =
                  Modifier.align(Alignment.TopEnd)
                      .padding(top = 6.dp, end = 6.dp)
                      .size(7.dp)
                      .background(palette.green, CircleShape),
          )
        }
      }
      IconAction(
          icon = Icons.Outlined.AccountTree,
          contentDescription = "Open Git panel",
          onClick = onOpenGit,
          active = state.activePanel == ActivePanel.GIT,
      )
      IconAction(
          icon = Icons.Outlined.Folder,
          contentDescription = "Open Files panel",
          onClick = onOpenFiles,
          active = state.activePanel == ActivePanel.FILES,
      )
      IconAction(
          icon = Icons.Outlined.Add,
          contentDescription = "New chat",
          onClick = onNewChat,
      )
      IconAction(
          icon = Icons.Outlined.Settings,
          contentDescription = "Settings",
          onClick = onOpenSettings,
      )
    }

    // Upper-mid section: centered logo switch toggling between OpenCode and BYOAK Harness Agent
    Box(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
      AgentModeLogoSwitch(
          activeMode = state.providerConfig.agentMode,
          onSelectMode = onSelectAgentMode,
      )
    }

    // Model · mode pill row
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      // v4.4.0: in BYOAK harness mode the pill shows the ACTIVE agent + its own
      // model — the OpenCode agent/catalog only apply in engine mode.
      val harnessMode = state.providerConfig.agentMode == dev.ocodex.engine.AgentMode.BYOAK_HARNESS
      val directMode = state.providerConfig.agentMode == dev.ocodex.engine.AgentMode.BYOAK_DIRECT
      val modeLabel =
          when {
            harnessMode -> state.activeHarnessProfile?.displayName ?: "BYOAK agent"
            directMode -> "BYOAK direct"
            else -> state.selectedAgentId.replaceFirstChar { it.uppercase() }
          }
      val modelLabel =
          when {
            harnessMode ->
                state.activeHarnessProfile?.model?.takeIf { it.isNotBlank() }
                    ?: "pick a model (BYOAK harness settings)"
            directMode -> state.providerConfig.byoakModel.takeIf { it.isNotBlank() } ?: "pick provider & model"
            else -> state.selectedModel?.name ?: if (state.isServerConnected) "auto (free)" else "connect to load models"
          }
      Box(
          modifier =
              Modifier.weight(1f)
                  .testTag("appbar_model_pill")
                  .clip(RoundedCornerShape(9.dp))
                  .background(palette.surface2)
                  .border(1.dp, palette.border, RoundedCornerShape(9.dp))
                  .clickable(onClick = onOpenModelPicker)
                  .padding(horizontal = 10.dp, vertical = 5.dp),
      ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
          Text(
              text = modeLabel,
              style =
                  TextStyle(
                      fontFamily = JetBrainsMonoFamily,
                      fontWeight = FontWeight.SemiBold,
                      fontSize = 11.sp,
                      letterSpacing = 0.6.sp,
                  ),
              color = palette.accent,
          )
          Text(
              text = "  ·  $modelLabel",
              style = MonoPillStyle,
              color = palette.textDim,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
          )
        }
      }
    }
    Spacer(Modifier.height(8.dp))
    Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(palette.border))
  }
}

@Composable
private fun IconAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    active: Boolean = false,
) {
  val palette = LocalOpencodePalette.current
  Box(
      modifier =
          Modifier.size(38.dp)
              .clip(CircleShape)
              .background(if (active) palette.accentSoft else Color.Transparent)
              .clickable(onClick = onClick),
      contentAlignment = Alignment.Center,
  ) {
    Icon(
        imageVector = icon,
        contentDescription = contentDescription,
        tint = if (active) palette.accent else palette.textDim,
        modifier = Modifier.size(19.dp),
    )
  }
}

@Composable
private fun AgentAppCloseBanner(
    pending: PendingAppCloseState,
    onCancel: () -> Unit,
    onConfirmNow: () -> Unit,
) {
  val palette = LocalOpencodePalette.current
  val accent = if (pending.blockedBySetting) palette.amber else palette.red
  val title =
      when {
        pending.blockedBySetting -> "AI asked to close app (blocked by App Settings)"
        pending.mode == "minimize" -> "AI moving app to background in ${pending.secondsRemaining}s"
        else -> "AI closing OpencodeX in ${pending.secondsRemaining}s"
      }

  Column(
      modifier =
          Modifier.fillMaxWidth()
              .padding(horizontal = 12.dp, vertical = 6.dp)
              .clip(RoundedCornerShape(12.dp))
              .background(accent.copy(alpha = 0.14f))
              .border(1.dp, accent.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
              .padding(horizontal = 12.dp, vertical = 9.dp)
              .testTag("ai_app_close_banner"),
      verticalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Icon(
          Icons.Outlined.PowerSettingsNew,
          contentDescription = null,
          tint = accent,
          modifier = Modifier.size(17.dp),
      )
      Spacer(Modifier.width(7.dp))
      Text(
          text = title,
          style = MaterialTheme.typography.labelLarge,
          fontWeight = FontWeight.SemiBold,
          color = palette.text,
          modifier = Modifier.weight(1f),
      )
    }
    Text(
        text = pending.reason,
        style = MaterialTheme.typography.bodySmall,
        color = palette.textDim,
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End,
    ) {
      TextButton(
          onClick = onCancel,
          modifier = Modifier.testTag("app_close_cancel_button"),
      ) {
        Text(
            text = if (pending.blockedBySetting) "Dismiss" else "Cancel",
            color = palette.text,
            fontWeight = FontWeight.SemiBold,
        )
      }
      TextButton(
          onClick = onConfirmNow,
          modifier = Modifier.testTag("app_close_now_button"),
      ) {
        Text(
            text = if (pending.mode == "minimize") "Minimize now" else "Close now",
            color = accent,
            fontWeight = FontWeight.SemiBold,
        )
      }
    }
  }
}

// ─────────────────────────────────────────────────────────────────────────────
// Composer dock
// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun ComposerDock(
    state: ChatUiState,
    onTextChange: (String) -> Unit,
    onToggleMode: () -> Unit,
    onAttachFile: () -> Unit,
    onCommandPick: (String) -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
    onRemoveIngested: (dev.ocodex.ui.IngestedFile) -> Unit,
) {
  val palette = LocalOpencodePalette.current

  Column(
      modifier =
          Modifier.fillMaxWidth()
              .background(palette.surface.copy(alpha = 0.8f))
              .navigationBarsPadding()
              .imePadding()
              .padding(horizontal = 12.dp, vertical = 8.dp),
  ) {
    // Slash-command palette (TUI parity): typing "/" lists registered commands.
    if (state.composerText.startsWith("/") && !state.composerText.contains('\n')) {
      val query = state.composerText.drop(1).substringBefore(' ').trim().lowercase()
      val matches =
          state.commands
              .filter { cmd ->
                query.isBlank() ||
                    cmd.name.lowercase().startsWith(query) ||
                    cmd.name.lowercase().contains(query)
              }
              .take(6)
      if (matches.isNotEmpty()) {
        Column(
            modifier =
                Modifier.fillMaxWidth()
                    .padding(bottom = 8.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.surface2)
                    .border(1.dp, palette.border, RoundedCornerShape(12.dp))
                    .padding(vertical = 4.dp),
        ) {
          matches.forEach { cmd ->
            Row(
                modifier =
                    Modifier.fillMaxWidth()
                        .clickable { onCommandPick("/${cmd.name} ") }
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
              Text(
                  text = "/${cmd.name}",
                  style =
                      TextStyle(
                          fontFamily = JetBrainsMonoFamily,
                          fontWeight = FontWeight.SemiBold,
                          fontSize = 12.sp,
                      ),
                  color = palette.accent,
              )
              Text(
                  text = cmd.description.ifBlank { "command" },
                  style = MonoPillStyle,
                  color = palette.faint,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                  modifier = Modifier.padding(start = 10.dp),
              )
            }
          }
          Text(
              text = "Tap a command to fill it — add arguments after the name",
              style = MonoPillStyle,
              color = palette.faint,
              modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
          )
        }
      }
    }

    // Ingested file chips
    if (state.ingestedFiles.isNotEmpty()) {
      val chipScroll = rememberScrollState()
      Row(
          modifier = Modifier.fillMaxWidth().horizontalScroll(chipScroll),
          horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        state.ingestedFiles.forEach { file ->
          Row(
              modifier =
                  Modifier.clip(RoundedCornerShape(8.dp))
                      .background(palette.accentSoft)
                      .border(1.dp, palette.accentSoftStrong, RoundedCornerShape(8.dp))
                      .padding(start = 9.dp, top = 5.dp, bottom = 5.dp),
              verticalAlignment = Alignment.CenterVertically,
          ) {
            Icon(
                Icons.Outlined.Description,
                contentDescription = null,
                tint = palette.accent,
                modifier = Modifier.size(12.dp),
            )
            Text(
                text = file.displayName,
                style = MonoPillStyle,
                color = palette.accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 5.dp),
            )
            Icon(
                Icons.Outlined.Close,
                contentDescription = "Remove ${file.displayName}",
                tint = palette.muted,
                modifier =
                    Modifier.size(13.dp)
                        .clickable { onRemoveIngested(file) }
                        .padding(horizontal = 5.dp),
            )
          }
        }
      }
      Spacer(Modifier.height(8.dp))
    }

    // Input row: > glyph + field + attach + send
    Row(
        modifier =
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(palette.surface2)
                .border(1.dp, palette.borderStrong, RoundedCornerShape(14.dp))
                .padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
      Text(
          text = ">",
          style =
              TextStyle(
                  fontFamily = JetBrainsMonoFamily,
                  fontWeight = FontWeight.Bold,
                  fontSize = 15.sp,
              ),
          color = palette.accent,
          modifier = Modifier.padding(bottom = 12.dp),
      )
      BasicTextField(
          value = state.composerText,
          onValueChange = onTextChange,
          textStyle =
              TextStyle(
                  fontFamily = PlusJakartaFamily,
                  fontSize = 14.5.sp,
                  lineHeight = 20.sp,
                  color = palette.text,
              ),
          cursorBrush = SolidColor(palette.accent),
          maxLines = 5,
          modifier =
              Modifier.weight(1f)
                  .padding(start = 9.dp, top = 10.dp, bottom = 10.dp)
                  .testTag("composer_input"),
          decorationBox = { inner ->
            Box {
              if (state.composerText.isEmpty()) {
                Text(
                    text = "Ask OpenCode to build anything…",
                    style = TextStyle(fontFamily = PlusJakartaFamily, fontSize = 14.sp, color = palette.faint),
                    modifier = Modifier.padding(top = 2.dp),
                )
              }
              inner()
            }
          },
      )
      IconAction(
          icon = Icons.Outlined.AttachFile,
          contentDescription = "Attach file",
          onClick = onAttachFile,
      )
      // v4.3.0: while a reply is streaming (session busy, our own POST already
      // finished) the send slot becomes a full-size Stop button.
      // v4.4.0: harness/direct runs stream for their whole lifetime with our
      // POST still open — there the thread busy state IS the stop state, so
      // Stop is reachable the entire run (this also fixes the v4.2.2 gap where
      // BYOAK direct chat never showed a Stop button). Engine mode keeps the
      // original semantics: Stop appears once the POST is accepted and the
      // session streams.
      val stopMode =
          when {
            state.providerConfig.agentMode == dev.ocodex.engine.AgentMode.BYOAK_HARNESS -> state.isThreadBusy
            state.providerConfig.agentMode == dev.ocodex.engine.AgentMode.BYOAK_DIRECT -> state.isSending
            else -> state.isSessionBusy && !state.isSending
          }
      Box(
          modifier =
              Modifier.size(36.dp)
                  .clip(RoundedCornerShape(11.dp))
                  .background(
                      when {
                        // v4.3.0: while a reply streams the whole 36dp box IS the
                        // Stop button — previously only the 18dp icon inside was
                        // clickable, a tap target far too small on a phone.
                        stopMode ->
                            Brush.horizontalGradient(
                                listOf(palette.red.copy(alpha = 0.22f), palette.red.copy(alpha = 0.12f)),
                            )
                        state.composerText.isNotBlank() && !state.isThreadBusy ->
                            Brush.horizontalGradient(
                                listOf(palette.accent.copy(alpha = 0.85f), palette.accent),
                            )
                        else ->
                            Brush.horizontalGradient(listOf(palette.surface3, palette.surface3))
                      }
                  )
                  .border(
                      1.dp,
                      if (stopMode) palette.red.copy(alpha = 0.45f) else Color.Transparent,
                      RoundedCornerShape(11.dp),
                  )
                  .clickable(
                      enabled = stopMode || (state.composerText.isNotBlank() && !state.isThreadBusy),
                      onClick = if (stopMode) onStop else onSend,
                  )
                  .testTag("composer_send"),
          contentAlignment = Alignment.Center,
      ) {
        if (stopMode) {
          Icon(
              Icons.Outlined.Stop,
              contentDescription = stringResource(R.string.cd_stop_streaming),
              tint = palette.red,
              modifier = Modifier.size(19.dp),
          )
        } else {
          Icon(
              Icons.AutoMirrored.Outlined.Send,
              contentDescription = "Send prompt",
              tint =
                  when {
                    state.isThreadBusy -> palette.faint
                    state.composerText.isNotBlank() -> palette.onAccent
                    else -> palette.faint
                  },
              modifier = Modifier.size(16.dp),
          )
        }
      }
    }

    // Mode toggle row
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
      Box(
          modifier =
              Modifier.testTag("composer_mode_toggle")
                  .clip(RoundedCornerShape(9.dp))
                  .background(palette.surface2)
                  .border(1.dp, palette.border, RoundedCornerShape(9.dp))
                  .clickable(onClick = onToggleMode)
                  .padding(horizontal = 12.dp, vertical = 6.dp),
      ) {
        Text(
            text = "Switch to ${if (state.selectedAgentId.equals("build", true)) "Plan" else "Build"}",
            style =
                TextStyle(
                    fontFamily = JetBrainsMonoFamily,
                    fontWeight = FontWeight.Medium,
                    fontSize = 11.sp,
                ),
            color = palette.accent,
        )
      }
      Spacer(Modifier.weight(1f))
      Text(
          text =
              when {
                state.providerConfig.agentMode == dev.ocodex.engine.AgentMode.BYOAK_HARNESS && state.isThreadBusy ->
                    "${state.activeHarnessProfile?.displayName ?: "BYOAK agent"} is working (tools)…"
                state.isSessionBusy ->
                    // v4.2.2: name whichever agent system is actually answering.
                    if (state.providerConfig.agentMode == dev.ocodex.engine.AgentMode.BYOAK_DIRECT) {
                      "BYOAK is answering…"
                    } else {
                      "OpenCode is working…"
                    }
                else -> ""
              },
          style = MonoPillStyle,
          color = palette.muted,
      )
    }
  }
}

