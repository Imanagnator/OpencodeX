package com.example.ui.chat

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
import androidx.compose.foundation.layout.WindowInsets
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
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.engine.EngineState
import com.example.opencode.OpenCodeMessage
import com.example.ui.ActiveOverlay
import com.example.ui.ChatUiState
import com.example.ui.OpencodeXViewModel
import com.example.ui.theme.LocalOpencodePalette
import com.example.ui.theme.MonoPillStyle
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

  val attachFileLauncher =
      rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.attachDocumentUri(uri)
      }

  BackHandler(enabled = state.drawerOpen || state.activeOverlay != ActiveOverlay.NONE) {
    when {
      state.activeOverlay != ActiveOverlay.NONE -> viewModel.closeOverlay()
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

  LaunchedEffect(state.messages.size) {
    if (state.messages.isNotEmpty()) {
      listState.animateScrollToItem(state.messages.lastIndex)
    }
  }

  Scaffold(
      modifier = modifier.fillMaxSize(),
      containerColor = palette.bg,
      contentWindowInsets = WindowInsets(0, 0, 0, 0),
  ) { innerPadding ->
    Box(
        modifier =
            Modifier.fillMaxSize()
                .padding(innerPadding)
                .background(palette.bg)
                .drawBehind {
                  // Top atmospheric cobalt glow matching the uploaded reference design
                  drawCircle(
                      brush =
                          Brush.radialGradient(
                              colors =
                                  listOf(
                                      palette.bgGlow.copy(alpha = if (palette.isDark) 0.28f else 0.16f),
                                      Color.Transparent,
                                  ),
                              center = Offset(size.width * 0.5f, 0f),
                              radius = size.width * 0.85f,
                          ),
                      radius = size.width * 0.85f,
                      center = Offset(size.width * 0.5f, 0f),
                  )
                },
        contentAlignment = Alignment.TopCenter,
    ) {
      Column(
          modifier = Modifier.fillMaxSize().widthIn(max = 760.dp).imePadding(),
      ) {
        // 1. Sleek Frosted Top App Bar
        ChatTopAppBar(
            state = state,
            onOpenDrawer = { viewModel.setDrawerOpen(true) },
            onOpenModelPicker = { viewModel.openOverlay(ActiveOverlay.MODEL_PICKER) },
            onNewChat = viewModel::startNewChat,
            onOpenSettings = { viewModel.openOverlay(ActiveOverlay.SETTINGS) },
        )

        // 2. Main Chat Thread / Empty State
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
          if (state.messages.isEmpty()) {
            LazyColumn(
                modifier = Modifier.fillMaxSize().testTag("chat_empty_scroll"),
                contentPadding = PaddingValues(bottom = 20.dp),
            ) {
              item {
                ChatEmptyState(
                    showSetupBanner = state.showFirstRunSetupBanner,
                    isSetupRunning = state.setup.isRunning,
                    needsBundledApk = state.setup.needsBundledApk,
                    activeModelLabel = state.selectedModel?.name ?: "OpenCode Free",
                    activeWorkspaceName = shortWorkspaceLabel(state.activeWorkspacePath),
                    onOpenSetup = { viewModel.openOverlay(ActiveOverlay.FIRST_RUN_SETUP) },
                    onPickSuggestion = { prompt -> viewModel.updateComposer(prompt) },
                )
              }
            }
          } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().testTag("chat_messages_list"),
                contentPadding = PaddingValues(top = 14.dp, bottom = 18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
              item(key = "day_pill") {
                Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                  Text(
                      text = state.activeSession?.title?.take(36) ?: "Active session",
                      style = MonoPillStyle,
                      color = palette.faint,
                      modifier =
                          Modifier.clip(RoundedCornerShape(20.dp))
                              .background(palette.surface2)
                              .border(1.dp, palette.border, RoundedCornerShape(20.dp))
                              .padding(horizontal = 12.dp, vertical = 4.dp),
                  )
                }
              }

              itemsIndexed(state.messages, key = { _, m -> m.id }) { idx, msg ->
                val isStreaming =
                    state.isSessionBusy &&
                        idx == state.messages.lastIndex &&
                        msg is OpenCodeMessage.AssistantMessage
                ChatMessageBubble(
                    message = msg,
                    isStreamingMessage = isStreaming,
                    onCopyText = { text -> viewModel.copyToClipboard("OpencodeX", text, "Copied") },
                    onEditAndResend = { text -> viewModel.updateComposer(text) },
                )
              }

              if (state.sessionDiffs.isNotEmpty()) {
                item(key = "workspace_diffs") {
                  WorkspaceDiffCard(diffs = state.sessionDiffs)
                }
              }
            }
          }

          // Floating scroll-to-bottom button
          androidx.compose.animation.AnimatedVisibility(
              visible = showScrollToBottom,
              enter = fadeIn(),
              exit = fadeOut(),
              modifier = Modifier.align(Alignment.BottomEnd).padding(14.dp),
          ) {
            Surface(
                onClick = {
                  scope.launch {
                    if (state.messages.isNotEmpty()) {
                      listState.animateScrollToItem(state.messages.lastIndex)
                    }
                  }
                },
                color = palette.surface3,
                shape = CircleShape,
                modifier =
                    Modifier.size(40.dp)
                        .border(1.dp, palette.borderStrong, CircleShape)
                        .testTag("scroll_bottom_button"),
            ) {
              Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Outlined.ArrowDownward,
                    contentDescription = stringResource(R.string.cd_scroll_bottom),
                    tint = palette.textDim,
                    modifier = Modifier.size(18.dp),
                )
              }
            }
          }

          // Floating Toast pill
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

        // 3. Inline Permission Approval Cards
        state.pendingPermissions.forEach { req ->
          PermissionRequestCard(
              request = req,
              onReply = { decision -> viewModel.replyPermission(req, decision) },
          )
        }

        // 4. Bottom Floating Composer Dock (Quick Chips + Pill Shell)
        ChatComposerDock(
            text = state.composerText,
            isBusy = state.isSessionBusy,
            isSending = state.isSending,
            activeAgentId = state.selectedAgentId,
            onTextChange = viewModel::updateComposer,
            onQuickChip = viewModel::appendComposerTemplate,
            onToggleMode = viewModel::toggleBuildPlanAgent,
            onAttachFile = { attachFileLauncher.launch(arrayOf("text/*", "application/json", "*/*")) },
            onSend = { viewModel.sendPrompt() },
            onStop = viewModel::interruptActiveSession,
        )
      }

      // Slide-in Conversations & Workspace Drawer Overlay
      AnimatedVisibility(
          visible = state.drawerOpen,
          enter = fadeIn(),
          exit = fadeOut(),
      ) {
        Box(
            modifier =
                Modifier.fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.58f))
                    .clickable { viewModel.setDrawerOpen(false) }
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
            onSelectWorkspace = viewModel::selectWorkspaceFolder,
            onCreateWorkspace = viewModel::createWorkspaceFolder,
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
        )
      }
    }
  }

  // Contextual Modal Overlays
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
          onOpenSettings = { viewModel.openOverlay(ActiveOverlay.SETTINGS) },
      )
    }
    ActiveOverlay.SETTINGS -> {
      SettingsSheet(
          state = state,
          onDismiss = viewModel::closeOverlay,
          onOpenSetup = { viewModel.openOverlay(ActiveOverlay.FIRST_RUN_SETUP) },
          onStartEngine = viewModel::startLocalEngine,
          onStopEngine = viewModel::stopLocalEngine,
          onRestartEngine = viewModel::restartLocalEngine,
          onReconnect = viewModel::reconnectNow,
          onSetTheme = viewModel::setThemeMode,
          onSaveRemoteUrl = viewModel::saveRemoteUrl,
          onAddApiKey = { provider, key -> viewModel.addProviderApiKey(provider, key, provider) },
          onDeleteCredential = viewModel::deleteCredential,
          onCopyLogs = viewModel::copyEngineLogs,
          onClearLogs = viewModel::clearEngineLogs,
          onResetAll = viewModel::resetAllLocalSettings,
      )
    }
    ActiveOverlay.NONE -> Unit
  }
}

@Composable
private fun ChatTopAppBar(
    state: ChatUiState,
    onOpenDrawer: () -> Unit,
    onOpenModelPicker: () -> Unit,
    onNewChat: () -> Unit,
    onOpenSettings: () -> Unit,
) {
  val palette = LocalOpencodePalette.current
  val statusDotColor =
      when {
        state.isServerConnected -> palette.green
        state.engine.state is EngineState.Starting || state.setup.isRunning -> palette.amber
        state.engine.state is EngineState.Error -> palette.red
        else -> palette.faint
      }
  val pillLabel =
      buildString {
        append(state.selectedModel?.id ?: if (state.isServerConnected) "free-auto" else "setup needed")
        append(" · ")
        append(state.selectedAgentId.replaceFirstChar { it.uppercase() })
      }

  Column(
      modifier =
          Modifier.fillMaxWidth()
              .background(palette.surface.copy(alpha = 0.86f))
              .statusBarsPadding()
  ) {
    Row(
        modifier = Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      IconButton(
          onClick = onOpenDrawer,
          modifier = Modifier.testTag("appbar_drawer_button"),
      ) {
        Icon(
            imageVector = Icons.Outlined.Menu,
            contentDescription = stringResource(R.string.cd_open_drawer),
            tint = palette.textDim,
        )
      }

      TerminalBrandBadge(size = 34.dp, cornerRadius = 11.dp, fontSizeSp = 12.5f)
      Spacer(modifier = Modifier.width(6.dp))

      Column(modifier = Modifier.weight(1f)) {
        Text(
            text = "opencode",
            style = MaterialTheme.typography.titleMedium,
            color = palette.text,
            maxLines = 1,
        )
        Row(
            modifier =
                Modifier.padding(top = 2.dp)
                    .testTag("appbar_model_pill")
                    .clip(RoundedCornerShape(20.dp))
                    .background(palette.surface2)
                    .border(1.dp, palette.border, RoundedCornerShape(20.dp))
                    .clickable(onClick = onOpenModelPicker)
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
          Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(statusDotColor))
          Text(
              text = pillLabel,
              style = MonoPillStyle,
              color = palette.muted,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.widthIn(max = 155.dp),
          )
          Icon(
              imageVector = Icons.Outlined.KeyboardArrowDown,
              contentDescription = stringResource(R.string.cd_model_picker),
              tint = palette.muted,
              modifier = Modifier.size(13.dp),
          )
        }
      }

      IconButton(
          onClick = onNewChat,
          modifier = Modifier.testTag("appbar_new_chat_button"),
      ) {
        Icon(
            imageVector = Icons.Outlined.Add,
            contentDescription = stringResource(R.string.cd_new_chat),
            tint = palette.textDim,
        )
      }

      IconButton(
          onClick = onOpenSettings,
          modifier = Modifier.testTag("appbar_settings_button"),
      ) {
        Icon(
            imageVector = Icons.Outlined.Settings,
            contentDescription = stringResource(R.string.cd_open_settings),
            tint = palette.textDim,
        )
      }
    }
    HorizontalDivider(color = palette.border)
  }
}

@Composable
private fun ChatComposerDock(
    text: String,
    isBusy: Boolean,
    isSending: Boolean,
    activeAgentId: String,
    onTextChange: (String) -> Unit,
    onQuickChip: (String) -> Unit,
    onToggleMode: () -> Unit,
    onAttachFile: () -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
) {
  val palette = LocalOpencodePalette.current

  Column(
      modifier =
          Modifier.fillMaxWidth()
              .background(palette.bg)
              .navigationBarsPadding()
              .padding(top = 6.dp, start = 12.dp, end = 12.dp, bottom = 10.dp),
  ) {
    // Quick action chips row inspired by uploaded reference
    Row(
        modifier =
            Modifier.fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(bottom = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
      QuickChip(
          icon = Icons.Outlined.Tune,
          label = "Mode: ${activeAgentId.replaceFirstChar { it.uppercase() }}",
          highlighted = true,
          onClick = onToggleMode,
          modifier = Modifier.testTag("chip_toggle_mode"),
      )
      QuickChip(
          icon = Icons.Outlined.AutoAwesome,
          label = "Explain code",
          onClick = { onQuickChip("Explain this code:\n\n```\n\n```") },
      )
      QuickChip(
          icon = Icons.Outlined.Bolt,
          label = "Fix a bug",
          onClick = { onQuickChip("Fix this bug and explain the root cause:\n\n") },
      )
      QuickChip(
          icon = Icons.Outlined.CheckCircle,
          label = "Write tests",
          onClick = { onQuickChip("Write thorough unit tests for this code:\n\n") },
      )
      QuickChip(
          icon = Icons.Outlined.SwapHoriz,
          label = "Refactor",
          onClick = { onQuickChip("Refactor this code for readability and safety:\n\n") },
      )
    }

    // Floating 28dp pill input shell
    Row(
        modifier =
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(28.dp))
                .background(palette.surface2)
                .border(1.dp, palette.borderStrong, RoundedCornerShape(28.dp))
                .padding(horizontal = 6.dp, vertical = 6.dp),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      IconButton(
          onClick = onAttachFile,
          modifier = Modifier.size(40.dp).testTag("composer_attach_button"),
      ) {
        Icon(
            imageVector = Icons.Outlined.AttachFile,
            contentDescription = stringResource(R.string.cd_attach_file),
            tint = palette.textDim,
            modifier = Modifier.size(20.dp),
        )
      }

      Box(
          modifier =
              Modifier.weight(1f)
                  .padding(vertical = 10.dp, horizontal = 2.dp),
      ) {
        if (text.isEmpty()) {
          Text(
              text = "Ask opencode anything…",
              style = MaterialTheme.typography.bodyLarge,
              color = palette.muted,
          )
        }
        BasicTextField(
            value = text,
            onValueChange = onTextChange,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = palette.text),
            cursorBrush = SolidColor(palette.accent),
            maxLines = 5,
            modifier = Modifier.fillMaxWidth().testTag("composer_text_input"),
        )
      }

      if (isBusy) {
        Box(
            modifier =
                Modifier.size(40.dp)
                    .testTag("composer_stop_button")
                    .clip(CircleShape)
                    .background(
                        Brush.linearGradient(listOf(Color(0xFFEF4444), Color(0xFFB91C1C)))
                    )
                    .clickable(onClick = onStop),
            contentAlignment = Alignment.Center,
        ) {
          Icon(
              imageVector = Icons.Outlined.Stop,
              contentDescription = stringResource(R.string.cd_stop_streaming),
              tint = Color.White,
              modifier = Modifier.size(20.dp),
          )
        }
      } else {
        val enabled = text.isNotBlank() && !isSending
        Box(
            modifier =
                Modifier.size(40.dp)
                    .testTag("composer_send_button")
                    .clip(CircleShape)
                    .background(
                        if (enabled) {
                          Brush.linearGradient(listOf(palette.accent, palette.accentSecondary))
                        } else {
                          Brush.linearGradient(listOf(palette.surface3, palette.surface3))
                        }
                    )
                    .clickable(enabled = enabled, onClick = onSend),
            contentAlignment = Alignment.Center,
        ) {
          Icon(
              imageVector = Icons.Outlined.ArrowUpward,
              contentDescription = stringResource(R.string.cd_send_message),
              tint = if (enabled) Color.White else palette.faint,
              modifier = Modifier.size(20.dp),
          )
        }
      }
    }

    Text(
        text = "OpencodeX runs real OpenCode AI locally in your private workspace.",
        style = MaterialTheme.typography.labelSmall,
        color = palette.faint,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(top = 7.dp),
    )
  }
}

@Composable
private fun QuickChip(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    highlighted: Boolean = false,
    modifier: Modifier = Modifier,
) {
  val palette = LocalOpencodePalette.current
  Row(
      modifier =
          modifier
              .clip(RoundedCornerShape(20.dp))
              .background(if (highlighted) palette.accentSoft else palette.surface2)
              .border(
                  1.dp,
                  if (highlighted) palette.accentSoftStrong else palette.border,
                  RoundedCornerShape(20.dp),
              )
              .clickable(onClick = onClick)
              .padding(horizontal = 12.dp, vertical = 7.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(6.dp),
  ) {
    Icon(
        imageVector = icon,
        contentDescription = null,
        tint = if (highlighted) palette.accent else palette.textDim,
        modifier = Modifier.size(14.dp),
    )
    Text(
        text = label,
        style = MaterialTheme.typography.labelMedium,
        color = if (highlighted) palette.accent else palette.textDim,
    )
  }
}
