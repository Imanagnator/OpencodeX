package com.example.ui.logbook

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Stop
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.engine.EngineState
import com.example.ui.ActiveSheet
import com.example.ui.LogbookUiState
import com.example.ui.OpencodeXViewModel
import com.example.ui.theme.LocalLogbookPalette

@Composable
fun LogbookScreen(
    viewModel: OpencodeXViewModel,
    modifier: Modifier = Modifier,
) {
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  val palette = LocalLogbookPalette.current
  val haptics = LocalHapticFeedback.current
  val listState = rememberLazyListState()

  var instrumentStripOpen by remember { mutableStateOf(false) }

  BackHandler(enabled = state.activeSheet != ActiveSheet.NONE || instrumentStripOpen) {
    if (state.activeSheet != ActiveSheet.NONE) {
      viewModel.closeSheet()
    } else {
      instrumentStripOpen = false
    }
  }

  // Keep scrolling ledger following new live messages cleanly
  LaunchedEffect(state.messages.size) {
    if (state.messages.isNotEmpty()) {
      listState.animateScrollToItem(state.messages.lastIndex)
    }
  }

  Scaffold(
      modifier = modifier.fillMaxSize(),
      containerColor = palette.paper,
      contentWindowInsets = WindowInsets(0, 0, 0, 0),
  ) { innerPadding ->
    Box(
        modifier = Modifier.fillMaxSize().padding(innerPadding).background(palette.paper),
        contentAlignment = Alignment.TopCenter,
    ) {
      Column(
          modifier =
              Modifier.fillMaxSize()
                  .widthIn(max = 760.dp)
                  .imePadding(),
      ) {
        // 1. Archival Ledger Masthead + Pull-Down Brass Instrument Strip
        LogbookMasthead(
            state = state,
            instrumentStripOpen = instrumentStripOpen,
            onSetInstrumentStripOpen = { open ->
              if (open != instrumentStripOpen) {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                instrumentStripOpen = open
              }
            },
            onOpenVoyages = { viewModel.openSheet(ActiveSheet.VOYAGES) },
            onOpenInstruments = { viewModel.openSheet(ActiveSheet.INSTRUMENTS) },
            onOpenEngineRoom = { viewModel.openSheet(ActiveSheet.ENGINE_ROOM) },
            onSelectAgent = viewModel::selectAgent,
        )

        // Quiet notice / error marginalia ribbon
        val bannerText = state.errorMessage ?: state.noticeMessage
        val isErrorBanner = state.errorMessage != null
        AnimatedVisibility(visible = !bannerText.isNullOrBlank()) {
          if (!bannerText.isNullOrBlank()) {
            Row(
                modifier =
                    Modifier.fillMaxWidth()
                        .background(if (isErrorBanner) palette.vermilionWash else palette.pineWash)
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Text(
                  text = bannerText,
                  style = MaterialTheme.typography.bodySmall,
                  color = if (isErrorBanner) palette.vermilion else palette.pine,
                  modifier = Modifier.weight(1f),
              )
              IconButton(
                  onClick = viewModel::clearNotice,
                  modifier = Modifier.size(32.dp),
              ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = "Dismiss notice",
                    tint = palette.inkMuted,
                    modifier = Modifier.size(16.dp),
                )
              }
            }
          }
        }

        // 2. Continuous Scrolling Ruled Logbook Ledger (signature vertical double-ink margin rule)
        Box(
            modifier =
                Modifier.weight(1f)
                    .fillMaxWidth()
                    .drawLogbookMarginRule(
                        brassRuleColor = palette.brass,
                        vermilionAccentColor = palette.vermilion,
                    )
        ) {
          if (state.messages.isEmpty()) {
            val engineStatusLine =
                when (val st = state.engine.state) {
                  is EngineState.Running -> "Local OpenCode server is running on port ${st.port}."
                  is EngineState.Starting -> st.stage
                  is EngineState.Error -> "${st.message}. ${st.details}"
                  EngineState.Stopped ->
                      "Start the bundled ARM64 OpenCode engine to chat directly with free coding models in your private workspace."
                }
            val modelLabel = state.selectedModel?.name ?: "OpenCode default free model"
            val isFree = state.selectedModel?.isFree ?: true
            LazyColumn(
                modifier = Modifier.fillMaxSize().testTag("logbook_empty_scroll"),
                contentPadding = PaddingValues(bottom = 24.dp),
            ) {
              item {
                LogbookEmptyChartState(
                    isServerConnected = state.isServerConnected,
                    activeWorkspaceName = shortWorkspaceName(state.activeWorkspacePath),
                    activeModelLabel = modelLabel,
                    isFreeModel = isFree,
                    engineStatusLine = engineStatusLine,
                    onStartEngine = viewModel::startLocalEngine,
                    onOpenEngineRoom = { viewModel.openSheet(ActiveSheet.ENGINE_ROOM) },
                    onPickPrompt = { suggestion -> viewModel.updateComposer(suggestion) },
                )
              }
            }
          } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().testTag("logbook_ledger_list"),
                contentPadding = PaddingValues(top = 4.dp, bottom = 20.dp),
            ) {
              items(state.messages, key = { it.id }) { msg ->
                LogbookMessageRow(message = msg)
              }
              if (state.sessionDiffs.isNotEmpty()) {
                item(key = "session_diffs") {
                  SessionDiffSummaryStrip(diffs = state.sessionDiffs)
                }
              }
            }
          }
        }

        // 3. Inline Swipeable Permission Slips (appear only when OpenCode awaits approval)
        state.pendingPermissions.forEach { req ->
          PermissionSlipCard(
              request = req,
              onReply = { decision -> viewModel.replyPermission(req, decision) },
          )
        }

        // 4. Content-Responsive Parchment Composer Bar
        LogbookComposer(
            text = state.composerText,
            isBusy = state.isSessionBusy,
            isSending = state.isSending,
            isConnected = state.isServerConnected,
            activeModeLabel = state.selectedAgent?.name ?: state.selectedAgentId.replaceFirstChar { it.uppercase() },
            activeModelLabel = state.selectedModel?.name ?: "Auto free model",
            onTextChange = viewModel::updateComposer,
            onSend = viewModel::sendPrompt,
            onInterrupt = viewModel::interruptActiveSession,
            onOpenInstruments = { viewModel.openSheet(ActiveSheet.INSTRUMENTS) },
        )
      }
    }
  }

  // Contextual Folio Sheets (only mounted when requested — zero bottom navigation chrome)
  when (state.activeSheet) {
    ActiveSheet.VOYAGES -> {
      VoyagesSheet(
          state = state,
          onDismiss = viewModel::closeSheet,
          onNewSession = viewModel::startNewSession,
          onSelectSession = viewModel::selectSession,
          onDeleteSession = viewModel::deleteSession,
          onSelectWorkspace = viewModel::selectWorkspaceFolder,
          onCreateWorkspace = viewModel::createWorkspaceFolder,
      )
    }
    ActiveSheet.INSTRUMENTS -> {
      InstrumentsSheet(
          state = state,
          onDismiss = viewModel::closeSheet,
          onSelectAgent = viewModel::selectAgent,
          onSelectModel = viewModel::selectModel,
          onAddApiKey = viewModel::addProviderApiKey,
          onDeleteCredential = viewModel::deleteCredential,
      )
    }
    ActiveSheet.ENGINE_ROOM -> {
      EngineRoomSheet(
          state = state,
          onDismiss = viewModel::closeSheet,
          onStart = viewModel::startLocalEngine,
          onStop = viewModel::stopLocalEngine,
          onRestart = viewModel::restartLocalEngine,
          onReconnect = viewModel::reconnectNow,
          onCopyLogs = viewModel::copyEngineLogs,
          onClearLogs = viewModel::clearEngineLogs,
          onSaveRemoteUrl = viewModel::saveRemoteUrl,
      )
    }
    ActiveSheet.NONE -> Unit
  }
}

/**
 * Non-standard interaction #1: Pull-down masthead gesture.
 * Drag downward on the archival masthead (or tap its brass grip rule) to unfold the
 * hidden Brass Instrument Strip without switching screens.
 */
@Composable
private fun LogbookMasthead(
    state: LogbookUiState,
    instrumentStripOpen: Boolean,
    onSetInstrumentStripOpen: (Boolean) -> Unit,
    onOpenVoyages: () -> Unit,
    onOpenInstruments: () -> Unit,
    onOpenEngineRoom: () -> Unit,
    onSelectAgent: (String) -> Unit,
) {
  val palette = LocalLogbookPalette.current
  var dragAccumulator by remember { mutableFloatStateOf(0f) }

  val statusColor =
      when {
        state.isServerConnected && state.isSessionBusy -> palette.brass
        state.isServerConnected -> palette.pine
        state.engine.state is EngineState.Starting -> palette.brass
        state.engine.state is EngineState.Error -> palette.vermilion
        else -> palette.inkFaded
      }

  val statusPlainText =
      when {
        state.isServerConnected && state.isSessionBusy -> "Working on entry"
        state.isServerConnected -> "Ready · Free models"
        state.engine.state is EngineState.Starting -> "Starting local engine…"
        state.engine.state is EngineState.Error -> "Engine needs attention"
        else -> "Engine offline"
      }

  Column(
      modifier =
          Modifier.fillMaxWidth()
              .background(palette.paperBright)
              .statusBarsPadding()
              .pointerInput(instrumentStripOpen) {
                detectVerticalDragGestures(
                    onDragStart = { dragAccumulator = 0f },
                    onVerticalDrag = { _, dragAmount ->
                      dragAccumulator += dragAmount
                      if (!instrumentStripOpen && dragAccumulator > 36f) {
                        onSetInstrumentStripOpen(true)
                        dragAccumulator = 0f
                      } else if (instrumentStripOpen && dragAccumulator < -36f) {
                        onSetInstrumentStripOpen(false)
                        dragAccumulator = 0f
                      }
                    },
                )
              },
  ) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
      Column(modifier = Modifier.weight(1f)) {
        Text(
            text = state.activeSession?.title ?: "OpencodeX",
            style = MaterialTheme.typography.titleLarge,
            color = palette.ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.padding(top = 2.dp),
        ) {
          Box(modifier = Modifier.size(7.dp).background(statusColor, CircleShape))
          Text(
              text = statusPlainText,
              style = MaterialTheme.typography.labelSmall,
              color = palette.inkMuted,
          )
        }
      }

      IconButton(
          onClick = onOpenVoyages,
          modifier = Modifier.testTag("masthead_voyages_button"),
      ) {
        Icon(
            imageVector = Icons.Outlined.AutoStories,
            contentDescription = stringResource(R.string.cd_open_voyages),
            tint = palette.ink,
        )
      }

      IconButton(
          onClick = onOpenInstruments,
          modifier = Modifier.testTag("masthead_instruments_button"),
      ) {
        Icon(
            imageVector = Icons.Outlined.Tune,
            contentDescription = stringResource(R.string.cd_open_instruments),
            tint = palette.ink,
        )
      }

      IconButton(
          onClick = onOpenEngineRoom,
          modifier = Modifier.testTag("masthead_engine_room_button"),
      ) {
        Icon(
            imageVector = Icons.Outlined.Memory,
            contentDescription = stringResource(R.string.cd_open_engine_room),
            tint = statusColor,
        )
      }
    }

    // Hidden Brass Instrument Strip revealed by dragging the masthead downward
    AnimatedVisibility(
        visible = instrumentStripOpen,
        enter = expandVertically(),
        exit = shrinkVertically(),
    ) {
      Column(
          modifier =
              Modifier.fillMaxWidth()
                  .background(palette.vellum)
                  .padding(horizontal = 16.dp, vertical = 10.dp),
          verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          val buildSelected = state.selectedAgentId.equals("build", ignoreCase = true)
          val planSelected = state.selectedAgentId.equals("plan", ignoreCase = true)

          Surface(
              onClick = { onSelectAgent("build") },
              color = if (buildSelected) palette.brass else palette.paperBright,
              shape = MaterialTheme.shapes.small,
              modifier =
                  Modifier.testTag("strip_mode_build")
                      .border(1.dp, palette.brass, MaterialTheme.shapes.small),
          ) {
            Text(
                text = "Build mode",
                style = MaterialTheme.typography.labelMedium,
                color = if (buildSelected) palette.paperBright else palette.ink,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            )
          }

          Surface(
              onClick = { onSelectAgent("plan") },
              color = if (planSelected) palette.pine else palette.paperBright,
              shape = MaterialTheme.shapes.small,
              modifier =
                  Modifier.testTag("strip_mode_plan")
                      .border(1.dp, palette.pine, MaterialTheme.shapes.small),
          ) {
            Text(
                text = "Plan mode",
                style = MaterialTheme.typography.labelMedium,
                color = if (planSelected) palette.paperBright else palette.ink,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            )
          }

          Spacer(modifier = Modifier.weight(1f))

          Surface(
              onClick = onOpenEngineRoom,
              color = palette.paperBright,
              shape = MaterialTheme.shapes.small,
              modifier = Modifier.border(1.dp, palette.rule, MaterialTheme.shapes.small),
          ) {
            Text(
                text = "Engine room",
                style = MaterialTheme.typography.labelMedium,
                color = palette.ink,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            )
          }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Column(modifier = Modifier.weight(1f).clickable(onClick = onOpenInstruments)) {
            Text(
                text = state.selectedModel?.name ?: "Default free model",
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                color = palette.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "Workspace: ${shortWorkspaceName(state.activeWorkspacePath)} · Tap to change model",
                style = MaterialTheme.typography.labelSmall,
                color = palette.inkMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
          }
        }
      }
    }

    // Tactile brass pull-bar handle at the foot of the masthead
    Box(
        modifier =
            Modifier.fillMaxWidth()
                .testTag("masthead_pull_handle")
                .clickable { onSetInstrumentStripOpen(!instrumentStripOpen) }
                .padding(vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
      Box(
          modifier =
              Modifier.width(44.dp)
                  .height(3.dp)
                  .background(palette.brass.copy(alpha = 0.65f), MaterialTheme.shapes.extraSmall)
      )
    }

    HorizontalDivider(thickness = 1.dp, color = palette.rule)
  }
}

/**
 * Non-standard interaction #4: Content-responsive parchment composer.
 * Smoothly adapts its height & displays a line-count ledger indicator when composing
 * multi-line notes or pasted code.
 */
@Composable
private fun LogbookComposer(
    text: String,
    isBusy: Boolean,
    isSending: Boolean,
    isConnected: Boolean,
    activeModeLabel: String,
    activeModelLabel: String,
    onTextChange: (String) -> Unit,
    onSend: () -> Unit,
    onInterrupt: () -> Unit,
    onOpenInstruments: () -> Unit,
) {
  val palette = LocalLogbookPalette.current
  val lineCount = remember(text) { if (text.isEmpty()) 1 else text.count { it == '\n' } + 1 }

  Column(
      modifier =
          Modifier.fillMaxWidth()
              .background(palette.vellum)
              .navigationBarsPadding()
              .animateContentSize(),
  ) {
    HorizontalDivider(thickness = 1.dp, color = palette.rule)

    // Quiet inline instrument caption above composer input
    Row(
        modifier =
            Modifier.fillMaxWidth()
                .clickable(onClick = onOpenInstruments)
                .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Text(
          text = "$activeModeLabel · $activeModelLabel",
          style = MaterialTheme.typography.labelSmall,
          color = palette.inkMuted,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f),
      )
      if (lineCount > 1) {
        Text(
            text = "$lineCount lines",
            style = MaterialTheme.typography.labelSmall,
            color = palette.brass,
        )
      }
    }

    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Box(
          modifier =
              Modifier.weight(1f)
                  .background(palette.paperBright, MaterialTheme.shapes.small)
                  .border(1.dp, palette.rule, MaterialTheme.shapes.small)
                  .padding(horizontal = 12.dp, vertical = 12.dp),
      ) {
        if (text.isEmpty()) {
          Text(
              text =
                  if (isConnected) "Write an entry for OpenCode…"
                  else "Start the local engine to write an entry…",
              style = MaterialTheme.typography.bodyLarge,
              color = palette.inkFaded,
          )
        }
        BasicTextField(
            value = text,
            onValueChange = onTextChange,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = palette.ink),
            cursorBrush = SolidColor(palette.brass),
            maxLines = 6,
            modifier = Modifier.fillMaxWidth().testTag("logbook_composer_input"),
        )
      }

      if (isBusy) {
        Surface(
            onClick = onInterrupt,
            color = palette.vermilion,
            shape = MaterialTheme.shapes.small,
            modifier = Modifier.size(48.dp).testTag("logbook_stop_button"),
        ) {
          Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = Icons.Outlined.Stop,
                contentDescription = stringResource(R.string.cd_stop_generation),
                tint = palette.paperBright,
                modifier = Modifier.size(22.dp),
            )
          }
        }
      } else {
        val canSend = text.isNotBlank() && isConnected && !isSending
        Surface(
            onClick = onSend,
            enabled = canSend,
            color = if (canSend) palette.ink else palette.vellumDeep,
            shape = MaterialTheme.shapes.small,
            modifier = Modifier.size(48.dp).testTag("logbook_send_button"),
        ) {
          Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.Send,
                contentDescription = stringResource(R.string.cd_send_entry),
                tint = if (canSend) palette.paperBright else palette.inkFaded,
                modifier = Modifier.size(20.dp),
            )
          }
        }
      }
    }
  }
}
