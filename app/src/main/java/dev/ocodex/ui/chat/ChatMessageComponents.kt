package dev.ocodex.ui.chat

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.CallSplit
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DataObject
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.StopCircle
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.verticalScroll
import dev.ocodex.engine.ChatExportEngine
import dev.ocodex.engine.ChatExportFormat
import dev.ocodex.engine.PreparedExportFile
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ocodex.R
import dev.ocodex.opencode.OpenCodeAssistantPart
import dev.ocodex.opencode.OpenCodeFileDiff
import dev.ocodex.opencode.OpenCodeForm
import dev.ocodex.opencode.OpenCodeFormAnswers
import dev.ocodex.opencode.OpenCodeFormField
import dev.ocodex.opencode.OpenCodeMessage
import dev.ocodex.opencode.OpenCodePermissionRequest
import dev.ocodex.opencode.PermissionDecision
import dev.ocodex.opencode.ToolRunStatus
import dev.ocodex.ui.theme.CodeBlockStyle
import dev.ocodex.ui.theme.JetBrainsMonoFamily
import dev.ocodex.ui.theme.LocalOpencodePalette
import dev.ocodex.ui.theme.MonoPillStyle
import dev.ocodex.ui.theme.OpencodePalette
import dev.ocodex.ui.theme.PlusJakartaFamily
import kotlinx.coroutines.delay
import java.io.File
import java.util.Locale

// ─────────────────────────────────────────────────────────────────────────────
// Brand badge
// ─────────────────────────────────────────────────────────────────────────────

/**
 * The OpencodeX brand mark shown in the app UI (drawer header, onboarding, legacy headers).
 * v4.5.1: renders the clean uploaded OpenCode robot artwork (`ic_agent_opencode`) everywhere
 * so no legacy split black/white icon remains on any screen.
 */
@Composable
fun TerminalBrandBadge(
    size: androidx.compose.ui.unit.Dp,
    cornerRadius: androidx.compose.ui.unit.Dp,
    @Suppress("UNUSED_PARAMETER") fontSizeSp: Float = 0f,
) {
  val palette = LocalOpencodePalette.current
  Box(
      modifier =
          Modifier.size(size)
              .clip(RoundedCornerShape(cornerRadius))
              .background(palette.logoBgEnd)
              .border(1.dp, palette.logoBorder, RoundedCornerShape(cornerRadius)),
      contentAlignment = Alignment.Center,
  ) {
    Image(
        painter = painterResource(R.drawable.ic_agent_opencode),
        contentDescription = "OpencodeX logo",
        contentScale = ContentScale.Crop,
        modifier = Modifier.fillMaxSize(),
    )
  }
}

/**
 * Renders the user-provided dedicated icon for the active agent system:
 * - [dev.ocodex.engine.AgentMode.OPENCODE] -> uploaded OpenCode robot icon
 * - [dev.ocodex.engine.AgentMode.BYOAK_HARNESS] / [dev.ocodex.engine.AgentMode.BYOAK_DIRECT] -> uploaded BYOAK keyhole-robot icon
 */
@Composable
fun AgentIconBadge(
    agentMode: dev.ocodex.engine.AgentMode,
    size: androidx.compose.ui.unit.Dp,
    cornerRadius: androidx.compose.ui.unit.Dp,
    borderColor: Color? = null,
    borderWidth: androidx.compose.ui.unit.Dp = 1.dp,
) {
  val palette = LocalOpencodePalette.current
  val resId =
      if (agentMode == dev.ocodex.engine.AgentMode.OPENCODE) {
        R.drawable.ic_agent_opencode
      } else {
        R.drawable.ic_agent_byoak
      }
  val label =
      if (agentMode == dev.ocodex.engine.AgentMode.OPENCODE) {
        "OpenCode icon"
      } else {
        "BYOAK Harness Agent icon"
      }
  Box(
      modifier =
          Modifier.size(size)
              .clip(RoundedCornerShape(cornerRadius))
              .background(palette.logoBgEnd)
              .border(borderWidth, borderColor ?: palette.logoBorder, RoundedCornerShape(cornerRadius)),
      contentAlignment = Alignment.Center,
  ) {
    Image(
        painter = painterResource(resId),
        contentDescription = label,
        contentScale = ContentScale.Crop,
        modifier = Modifier.fillMaxSize(),
    )
  }
}

/**
 * Upper-mid segmented logo switch toggling between OpenCode and BYOAK Harness Agent.
 * Tapping either side activates that agent; tapping the already-active side toggles to the other.
 */
@Composable
fun AgentModeLogoSwitch(
    activeMode: dev.ocodex.engine.AgentMode,
    onSelectMode: (dev.ocodex.engine.AgentMode) -> Unit,
    modifier: Modifier = Modifier,
) {
  val palette = LocalOpencodePalette.current
  val isOpencode = activeMode == dev.ocodex.engine.AgentMode.OPENCODE
  val isByoak = !isOpencode

  Row(
      modifier =
          modifier
              .testTag("agent_logo_switch")
              .clip(RoundedCornerShape(999.dp))
              .background(palette.surface2)
              .border(1.dp, palette.borderStrong, RoundedCornerShape(999.dp))
              .padding(3.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    // OpenCode side
    val openBg by
        androidx.compose.animation.animateColorAsState(
            targetValue = if (isOpencode) palette.surface3 else Color.Transparent,
            label = "opencodeSwitchBg",
        )
    val openBorder by
        androidx.compose.animation.animateColorAsState(
            targetValue = if (isOpencode) palette.accent.copy(alpha = 0.72f) else Color.Transparent,
            label = "opencodeSwitchBorder",
        )
    Row(
        modifier =
            Modifier.testTag("agent_switch_opencode")
                .clip(RoundedCornerShape(999.dp))
                .background(openBg)
                .border(1.dp, openBorder, RoundedCornerShape(999.dp))
                .clickable {
                  val target =
                      if (isOpencode) dev.ocodex.engine.AgentMode.BYOAK_HARNESS
                      else dev.ocodex.engine.AgentMode.OPENCODE
                  onSelectMode(target)
                }
                .padding(start = 5.dp, end = 11.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
      AgentIconBadge(
          agentMode = dev.ocodex.engine.AgentMode.OPENCODE,
          size = 28.dp,
          cornerRadius = 14.dp,
          borderColor = if (isOpencode) palette.accent else palette.border,
          borderWidth = if (isOpencode) 1.5.dp else 1.dp,
      )
      Text(
          text = "OpenCode",
          style =
              TextStyle(
                  fontFamily = PlusJakartaFamily,
                  fontWeight = if (isOpencode) FontWeight.SemiBold else FontWeight.Medium,
                  fontSize = 12.sp,
              ),
          color = if (isOpencode) palette.text else palette.muted,
          maxLines = 1,
      )
    }

    // BYOAK Harness Agent side
    val byoakBg by
        androidx.compose.animation.animateColorAsState(
            targetValue = if (isByoak) palette.surface3 else Color.Transparent,
            label = "byoakSwitchBg",
        )
    val byoakBorder by
        androidx.compose.animation.animateColorAsState(
            targetValue = if (isByoak) palette.accent.copy(alpha = 0.72f) else Color.Transparent,
            label = "byoakSwitchBorder",
        )
    Row(
        modifier =
            Modifier.testTag("agent_switch_byoak")
                .clip(RoundedCornerShape(999.dp))
                .background(byoakBg)
                .border(1.dp, byoakBorder, RoundedCornerShape(999.dp))
                .clickable {
                  val target =
                      if (isByoak) dev.ocodex.engine.AgentMode.OPENCODE
                      else dev.ocodex.engine.AgentMode.BYOAK_HARNESS
                  onSelectMode(target)
                }
                .padding(start = 5.dp, end = 11.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
      AgentIconBadge(
          agentMode = dev.ocodex.engine.AgentMode.BYOAK_HARNESS,
          size = 28.dp,
          cornerRadius = 14.dp,
          borderColor = if (isByoak) palette.accent else palette.border,
          borderWidth = if (isByoak) 1.5.dp else 1.dp,
      )
      Text(
          text =
              if (activeMode == dev.ocodex.engine.AgentMode.BYOAK_DIRECT) "BYOAK Direct"
              else "BYOAK Agent",
          style =
              TextStyle(
                  fontFamily = PlusJakartaFamily,
                  fontWeight = if (isByoak) FontWeight.SemiBold else FontWeight.Medium,
                  fontSize = 12.sp,
              ),
          color = if (isByoak) palette.text else palette.muted,
          maxLines = 1,
      )
    }
  }
}

// ─────────────────────────────────────────────────────────────────────────────
// Empty state
// ─────────────────────────────────────────────────────────────────────────────

@Composable
fun ChatEmptyState(
    showSetupBanner: Boolean,
    isSetupRunning: Boolean,
    needsBundledApk: Boolean,
    activeAgentMode: dev.ocodex.engine.AgentMode,
    activeModelLabel: String,
    activeWorkspaceName: String,
    onOpenSetup: () -> Unit,
    onPickSuggestion: (String) -> Unit,
) {
  val palette = LocalOpencodePalette.current

  Column(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 22.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Spacer(Modifier.height(34.dp))
    AgentIconBadge(
        agentMode = activeAgentMode,
        size = 66.dp,
        cornerRadius = 20.dp,
        borderColor = palette.borderStrong,
        borderWidth = 1.5.dp,
    )
    Spacer(Modifier.height(16.dp))
    Text(
        text = "What should we build?",
        style =
            androidx.compose.ui.text.TextStyle(
                fontFamily = PlusJakartaFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 25.sp,
                letterSpacing = (-0.5).sp,
            ),
        color = palette.text,
    )
    Text(
        text =
            when (activeAgentMode) {
              dev.ocodex.engine.AgentMode.BYOAK_HARNESS ->
                  "BYOAK Harness Agent is ready on your device"
              dev.ocodex.engine.AgentMode.BYOAK_DIRECT ->
                  "BYOAK Direct chat with your provider key"
              dev.ocodex.engine.AgentMode.OPENCODE ->
                  "OpenCode is running locally on your phone"
            },
        style = MaterialTheme.typography.bodyMedium,
        color = palette.muted,
        modifier = Modifier.padding(top = 6.dp),
    )
    Row(
        modifier = Modifier.padding(top = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
      MonoPill(activeModelLabel, palette.accent, palette.accentSoft, palette.accentSoftStrong)
      MonoPill(activeWorkspaceName.ifBlank { "workspace" }, palette.textDim, palette.surface2, palette.border)
    }

    if (showSetupBanner) {
      Spacer(Modifier.height(20.dp))
      Column(
          modifier =
              Modifier.fillMaxWidth()
                  .clip(RoundedCornerShape(14.dp))
                  .background(palette.surface2)
                  .border(1.dp, palette.border, RoundedCornerShape(14.dp))
                  .clickable(enabled = !isSetupRunning && !needsBundledApk, onClick = onOpenSetup)
                  .padding(16.dp),
      ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
          Box(
              modifier =
                  Modifier.size(9.dp)
                      .background(
                          if (isSetupRunning) palette.amber else palette.accent,
                          CircleShape,
                      ),
          )
          Text(
              text =
                  when {
                    isSetupRunning -> "First-time setup is downloading…"
                    needsBundledApk -> "Install the full engine APK from GitHub Releases"
                    else -> "Finish one-time setup to start the engine"
                  },
              style = MaterialTheme.typography.titleSmall,
              color = palette.text,
              modifier = Modifier.padding(start = 9.dp),
          )
        }
        Text(
            text =
                when {
                  isSetupRunning -> "Termux bootstrap + native Bionic OpenCode are being downloaded and relocated to dev.ocodex."
                  needsBundledApk -> "This preview build can't run the ARM64 engine — grab the full APK from the Releases page."
                  else -> "Downloads Termux bootstrap (~32 MB) & native Bionic OpenCode (~68 MB) once. After that everything runs fully offline on-device."
                },
            style = MaterialTheme.typography.bodySmall,
            color = palette.muted,
            modifier = Modifier.padding(top = 6.dp),
        )
      }
    }

    Spacer(Modifier.height(26.dp))

    val suggestions =
        listOf(
            "Build a Python CLI that renames photos by EXIF date",
            "Write unit tests for src/main.kt and run them",
            "Clone a GitHub repo here and explain its structure",
            "Create a landing page with clean modern CSS",
        )
    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
      suggestions.forEach { suggestion ->
        Row(
            modifier =
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.surface2)
                    .border(1.dp, palette.border, RoundedCornerShape(12.dp))
                    .clickable { onPickSuggestion(suggestion) }
                    .padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
          Icon(
              imageVector = Icons.Outlined.Build,
              contentDescription = null,
              tint = palette.accent,
              modifier = Modifier.size(14.dp),
          )
          Text(
              text = suggestion,
              style = MaterialTheme.typography.bodyMedium,
              color = palette.textDim,
              modifier = Modifier.padding(start = 10.dp),
          )
        }
      }
    }
  }
}

@Composable
private fun MonoPill(label: String, fg: Color, bg: Color, border: Color) {
  Text(
      text = label,
      style = MonoPillStyle,
      color = fg,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
      modifier =
          Modifier.clip(RoundedCornerShape(20.dp))
              .background(bg)
              .border(1.dp, border, RoundedCornerShape(20.dp))
              .padding(horizontal = 10.dp, vertical = 4.dp),
  )
}

// ─────────────────────────────────────────────────────────────────────────────
// Message bubbles
// ─────────────────────────────────────────────────────────────────────────────

@Composable
fun ChatMessageBubble(
    message: OpenCodeMessage,
    isStreamingMessage: Boolean,
    onCopyText: (String) -> Unit,
    onEditAndResend: (String) -> Unit,
    ttsSpeakingMessageId: String? = null,
    ttsLoadingMessageId: String? = null,
    onToggleSpeak: (messageId: String, text: String) -> Unit = { _, _ -> },
    onShareMessage: (OpenCodeMessage.AssistantMessage) -> Unit = {},
    onBranchMessage: (OpenCodeMessage.AssistantMessage) -> Unit = {},
    onExportMessage: (OpenCodeMessage.AssistantMessage, ChatExportFormat) -> Unit = { _, _ -> },
    onShowThinkingSteps: (OpenCodeMessage.AssistantMessage) -> Unit = {},
) {
  when (message) {
    is OpenCodeMessage.UserMessage ->
        UserBubble(
            message = message,
            onCopyText = onCopyText,
            onEditAndResend = onEditAndResend,
            isSpeaking = ttsSpeakingMessageId == message.id,
            isLoadingTts = ttsLoadingMessageId == message.id,
            onToggleSpeak = { onToggleSpeak(message.id, message.text) },
        )
    is OpenCodeMessage.AssistantMessage ->
        AssistantBubble(
            message = message,
            isStreamingMessage = isStreamingMessage,
            onCopyText = onCopyText,
            isSpeaking = ttsSpeakingMessageId == message.id,
            isLoadingTts = ttsLoadingMessageId == message.id,
            onToggleSpeak = { fullText -> onToggleSpeak(message.id, fullText) },
            onShareMessage = { onShareMessage(message) },
            onBranchMessage = { onBranchMessage(message) },
            onExportMessage = { format -> onExportMessage(message, format) },
            onShowThinkingSteps = { onShowThinkingSteps(message) },
        )
    is OpenCodeMessage.LedgerNote -> LedgerNoteRow(message.summary)
  }
}

@Composable
private fun UserBubble(
    message: OpenCodeMessage.UserMessage,
    onCopyText: (String) -> Unit,
    onEditAndResend: (String) -> Unit,
    isSpeaking: Boolean,
    isLoadingTts: Boolean,
    onToggleSpeak: () -> Unit,
) {
  val palette = LocalOpencodePalette.current
  var copiedFlash by remember(message.id) { mutableStateOf(false) }
  LaunchedEffect(copiedFlash) {
    if (copiedFlash) {
      delay(1_400L)
      copiedFlash = false
    }
  }

  Column(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
      horizontalAlignment = Alignment.End,
  ) {
    Box(
        modifier =
            Modifier.widthIn(max = 320.dp)
                .clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomStart = 16.dp, bottomEnd = 4.dp))
                .background(
                    androidx.compose.ui.graphics.Brush.linearGradient(
                        colors = listOf(palette.userBubbleStart, palette.userBubbleEnd),
                    ),
                )
                .border(1.dp, palette.userBorder, RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomStart = 16.dp, bottomEnd = 4.dp))
                .padding(horizontal = 14.dp, vertical = 11.dp),
    ) {
      Text(
          text = message.text,
          style = MaterialTheme.typography.bodyLarge,
          color = palette.userText,
      )
    }
    Row(
        modifier = Modifier.padding(top = 4.dp, end = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
      Text(
          text = formatClockTime(message.createdAtMs),
          style = MonoPillStyle,
          color = palette.faint,
          modifier = Modifier.padding(end = 6.dp),
      )
      MessageActionIcon(
          icon = if (copiedFlash) Icons.Outlined.Check else Icons.Outlined.ContentCopy,
          contentDescription = "Copy message",
          tint = if (copiedFlash) palette.green else palette.muted,
          onClick = {
            onCopyText(message.text)
            copiedFlash = true
          },
          testTag = "copy_user_msg_${message.id}",
      )
      MessageTtsActionIcon(
          isSpeaking = isSpeaking,
          isLoading = isLoadingTts,
          onClick = onToggleSpeak,
          testTag = "tts_user_msg_${message.id}",
      )
      MessageActionIcon(
          icon = Icons.Outlined.Edit,
          contentDescription = "Edit and reuse prompt",
          tint = palette.muted,
          onClick = { onEditAndResend(message.text) },
          testTag = "edit_user_msg_${message.id}",
      )
    }
  }
}

@Composable
private fun AssistantBubble(
    message: OpenCodeMessage.AssistantMessage,
    isStreamingMessage: Boolean,
    onCopyText: (String) -> Unit,
    isSpeaking: Boolean,
    isLoadingTts: Boolean,
    onToggleSpeak: (String) -> Unit,
    onShareMessage: () -> Unit,
    onBranchMessage: () -> Unit,
    onExportMessage: (ChatExportFormat) -> Unit,
    onShowThinkingSteps: () -> Unit,
) {
  val palette = LocalOpencodePalette.current
  Column(
      modifier =
          Modifier.fillMaxWidth()
              .padding(horizontal = 12.dp)
              .clip(RoundedCornerShape(14.dp))
              .background(palette.surface.copy(alpha = 0.55f))
              .border(1.dp, palette.border, RoundedCornerShape(14.dp))
              .padding(horizontal = 13.dp, vertical = 11.dp)
              .animateContentSize(),
  ) {
    // Assistant header: agent mode + model
    Row(verticalAlignment = Alignment.CenterVertically) {
      Box(
          modifier =
              Modifier.clip(RoundedCornerShape(6.dp))
                  .background(palette.accentSoft)
                  .border(1.dp, palette.accentSoftStrong, RoundedCornerShape(6.dp))
                  .padding(horizontal = 7.dp, vertical = 2.dp),
      ) {
        Text(
            text = message.agentId.uppercase(Locale.ROOT),
            style =
                androidx.compose.ui.text.TextStyle(
                    fontFamily = JetBrainsMonoFamily,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 9.5.sp,
                    letterSpacing = 1.sp,
                ),
            color = palette.accent,
        )
      }
      message.modelRef?.let { ref ->
        Text(
            text = "${ref.providerID}/${ref.id}",
            style = MonoPillStyle,
            color = palette.faint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 8.dp).weight(1f),
        )
      } ?: Spacer(Modifier.weight(1f))
      if (isStreamingMessage) {
        TypingDots()
      }
    }

    Spacer(Modifier.height(9.dp))

    if (message.parts.isEmpty() && isStreamingMessage) {
      Text(
          text = "Thinking…",
          style = MaterialTheme.typography.bodyMedium,
          color = palette.muted,
          fontStyle = FontStyle.Italic,
      )
    }

    message.parts.forEach { part ->
      when (part) {
        is OpenCodeAssistantPart.ReasoningPart ->
            ReasoningCollapseCard(part, palette)
        is OpenCodeAssistantPart.TextPart ->
            MarkdownProseView(
                text = part.text,
                showCursor = isStreamingMessage,
                onCopyCode = onCopyText,
            )
        is OpenCodeAssistantPart.ToolPart ->
            ToolRunCard(part, onCopyText)
      }
      Spacer(Modifier.height(8.dp))
    }

    if (message.errorMessage != null) {
      Row(
          modifier =
              Modifier.fillMaxWidth()
                  .clip(RoundedCornerShape(9.dp))
                  .background(palette.red.copy(alpha = 0.12f))
                  .border(1.dp, palette.red.copy(alpha = 0.35f), RoundedCornerShape(9.dp))
                  .padding(horizontal = 10.dp, vertical = 8.dp),
          verticalAlignment = Alignment.CenterVertically,
      ) {
        Icon(
            Icons.Outlined.ErrorOutline,
            contentDescription = null,
            tint = palette.red,
            modifier = Modifier.size(14.dp),
        )
        Text(
            text = message.errorMessage,
            style = MaterialTheme.typography.bodySmall,
            color = palette.red,
            modifier = Modifier.padding(start = 8.dp),
        )
      }
    }

    // Footer action bar matching user design:
    // Left: Share, Copy, More popup menu (Branch, Export to Docs, Export as MD,
    // See thinking steps, Export as PDF, Used <model>) — Right: Microsoft Neural TTS Speaker
    val plainAssistantText =
        remember(message.parts, message.errorMessage) {
          ChatExportEngine.extractMessageBody(message)
        }
    val modelFooterLabel = remember(message.modelRef, message.agentId) { ChatExportEngine.formatModelLabel(message) }
    var copiedFlash by remember(message.id) { mutableStateOf(false) }
    var menuExpanded by remember(message.id) { mutableStateOf(false) }
    LaunchedEffect(copiedFlash) {
      if (copiedFlash) {
        delay(1_400L)
        copiedFlash = false
      }
    }

    val footerBits = buildList {
      message.costUsd?.let { add("$" + String.format(java.util.Locale.US, "%.4f", it)) }
      val completed = message.completedAtMs
      if (!isStreamingMessage && completed != null && completed > 0 && message.createdAtMs > 0) {
        val secs = (completed - message.createdAtMs) / 1000
        if (secs > 0) add("${secs}s")
      }
    }

    if (!isStreamingMessage && (plainAssistantText.isNotEmpty() || footerBits.isNotEmpty())) {
      Row(
          modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(2.dp),
      ) {
        if (plainAssistantText.isNotEmpty()) {
          MessageActionIcon(
              icon = Icons.Outlined.Share,
              contentDescription = "Share response",
              tint = palette.muted,
              onClick = onShareMessage,
              testTag = "share_assistant_msg_${message.id}",
          )
          MessageActionIcon(
              icon = if (copiedFlash) Icons.Outlined.Check else Icons.Outlined.ContentCopy,
              contentDescription = "Copy response",
              tint = if (copiedFlash) palette.green else palette.muted,
              onClick = {
                onCopyText(plainAssistantText)
                copiedFlash = true
              },
              testTag = "copy_assistant_msg_${message.id}",
          )
          Box {
            MessageActionIcon(
                icon = Icons.Outlined.MoreVert,
                contentDescription = "More message actions",
                tint = if (menuExpanded) palette.accent else palette.muted,
                onClick = { menuExpanded = true },
                testTag = "more_assistant_msg_${message.id}",
            )
            DropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false },
                modifier =
                    Modifier.widthIn(min = 228.dp, max = 264.dp)
                        .background(palette.surface2)
                        .border(1.dp, palette.borderStrong, RoundedCornerShape(16.dp)),
                shape = RoundedCornerShape(16.dp),
                containerColor = palette.surface2,
            ) {
              AssistantPopupMenuItem(
                  icon = Icons.AutoMirrored.Outlined.CallSplit,
                  label = "Branch in new chat",
                  testTag = "menu_branch_${message.id}",
                  onClick = {
                    menuExpanded = false
                    onBranchMessage()
                  },
              )
              HorizontalDivider(color = palette.border, thickness = 0.6.dp)
              AssistantPopupMenuItem(
                  icon = Icons.Outlined.Description,
                  label = "Export to Docs",
                  testTag = "menu_export_docx_${message.id}",
                  onClick = {
                    menuExpanded = false
                    onExportMessage(ChatExportFormat.DOCX)
                  },
              )
              AssistantPopupMenuItem(
                  icon = Icons.Outlined.Code,
                  label = "Export as MD",
                  testTag = "menu_export_md_${message.id}",
                  onClick = {
                    menuExpanded = false
                    onExportMessage(ChatExportFormat.MARKDOWN)
                  },
              )
              HorizontalDivider(color = palette.border, thickness = 0.6.dp)
              AssistantPopupMenuItem(
                  icon = Icons.Outlined.Psychology,
                  label = "See thinking steps",
                  testTag = "menu_thinking_${message.id}",
                  onClick = {
                    menuExpanded = false
                    onShowThinkingSteps()
                  },
              )
              HorizontalDivider(color = palette.border, thickness = 0.6.dp)
              AssistantPopupMenuItem(
                  icon = Icons.Outlined.PictureAsPdf,
                  label = "Export as PDF",
                  testTag = "menu_export_pdf_${message.id}",
                  onClick = {
                    menuExpanded = false
                    onExportMessage(ChatExportFormat.PDF)
                  },
              )
              HorizontalDivider(color = palette.border, thickness = 0.6.dp)
              Text(
                  text = "Used $modelFooterLabel",
                  style = MonoPillStyle,
                  color = palette.faint,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                  modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
              )
            }
          }
        }
        Spacer(Modifier.weight(1f))
        if (footerBits.isNotEmpty()) {
          Text(
              text = footerBits.joinToString("  ·  "),
              style = MonoPillStyle,
              color = palette.faint,
              modifier = Modifier.padding(end = 6.dp),
          )
        }
        if (plainAssistantText.isNotEmpty()) {
          MessageTtsActionIcon(
              isSpeaking = isSpeaking,
              isLoading = isLoadingTts,
              onClick = { onToggleSpeak(plainAssistantText) },
              testTag = "tts_assistant_msg_${message.id}",
          )
        }
      }
    }
  }
}

@Composable
private fun AssistantPopupMenuItem(
    icon: ImageVector,
    label: String,
    testTag: String,
    onClick: () -> Unit,
) {
  val palette = LocalOpencodePalette.current
  Row(
      modifier =
          Modifier.fillMaxWidth()
              .clickable(onClick = onClick)
              .padding(horizontal = 16.dp, vertical = 12.dp)
              .testTag(testTag),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Icon(
        imageVector = icon,
        contentDescription = null,
        tint = palette.textDim,
        modifier = Modifier.size(18.dp),
    )
    Text(
        text = label,
        style = MaterialTheme.typography.bodyMedium,
        fontWeight = FontWeight.Medium,
        color = palette.text,
    )
  }
}

@Composable
fun ThinkingStepsDialog(
    message: OpenCodeMessage.AssistantMessage,
    onCopyText: (String) -> Unit,
    onDismiss: () -> Unit,
) {
  val palette = LocalOpencodePalette.current
  val thinkingBlocks = remember(message.parts) { ChatExportEngine.extractThinkingSteps(message) }
  val toolSteps =
      remember(message.parts) {
        message.parts.filterIsInstance<OpenCodeAssistantPart.ToolPart>()
      }
  val combinedCopy =
      remember(thinkingBlocks, toolSteps) {
        buildString {
          if (thinkingBlocks.isNotEmpty()) {
            append("## Thinking steps\n\n")
            append(thinkingBlocks.joinToString("\n\n---\n\n"))
          }
          if (toolSteps.isNotEmpty()) {
            if (isNotEmpty()) append("\n\n")
            append("## Tool actions\n\n")
            toolSteps.forEach { t ->
              append("- ${t.name}: ${t.inputSummary.ifBlank { t.status.name }}\n")
            }
          }
        }.trim()
      }

  Dialog(
      onDismissRequest = onDismiss,
      properties = DialogProperties(usePlatformDefaultWidth = false),
  ) {
    Column(
        modifier =
            Modifier.fillMaxWidth(0.92f)
                .fillMaxHeight(0.76f)
                .clip(RoundedCornerShape(18.dp))
                .background(palette.surface)
                .border(1.dp, palette.borderStrong, RoundedCornerShape(18.dp))
                .padding(16.dp),
    ) {
      Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
      ) {
        Icon(
            Icons.Outlined.Psychology,
            contentDescription = null,
            tint = palette.accent,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
          Text(
              text = "Thinking steps",
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold,
              color = palette.text,
          )
          Text(
              text = "Used ${ChatExportEngine.formatModelLabel(message)}",
              style = MonoPillStyle,
              color = palette.muted,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
          )
        }
        if (combinedCopy.isNotEmpty()) {
          MessageActionIcon(
              icon = Icons.Outlined.ContentCopy,
              contentDescription = "Copy thinking steps",
              tint = palette.textDim,
              onClick = { onCopyText(combinedCopy) },
              testTag = "copy_thinking_steps_btn",
          )
        }
        MessageActionIcon(
            icon = Icons.Outlined.Close,
            contentDescription = "Close thinking steps",
            tint = palette.textDim,
            onClick = onDismiss,
            testTag = "close_thinking_steps_btn",
        )
      }

      Spacer(Modifier.height(12.dp))
      HorizontalDivider(color = palette.border, thickness = 0.8.dp)
      Spacer(Modifier.height(10.dp))

      Column(
          modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
          verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        if (thinkingBlocks.isEmpty() && toolSteps.isEmpty()) {
          Text(
              text = "This model did not expose separate reasoning or tool steps for this reply.",
              style = MaterialTheme.typography.bodyMedium,
              color = palette.muted,
          )
        } else {
          thinkingBlocks.forEachIndexed { idx, step ->
            Column(
                modifier =
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(palette.surface2)
                        .border(1.dp, palette.border, RoundedCornerShape(12.dp))
                        .padding(12.dp),
            ) {
              Text(
                  text = "STEP ${idx + 1}",
                  style = MonoPillStyle,
                  color = palette.accent,
                  fontWeight = FontWeight.SemiBold,
              )
              Spacer(Modifier.height(6.dp))
              Text(
                  text = step,
                  style = MaterialTheme.typography.bodySmall,
                  color = palette.textDim,
              )
            }
          }
          if (toolSteps.isNotEmpty()) {
            Text(
                text = "TOOL EXECUTION TRACE (${toolSteps.size})",
                style = MonoPillStyle,
                color = palette.muted,
                fontWeight = FontWeight.SemiBold,
            )
            toolSteps.forEach { t ->
              Row(
                  modifier =
                      Modifier.fillMaxWidth()
                          .clip(RoundedCornerShape(10.dp))
                          .background(palette.toolSurface)
                          .border(1.dp, palette.border, RoundedCornerShape(10.dp))
                          .padding(horizontal = 10.dp, vertical = 8.dp),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(8.dp),
              ) {
                Icon(
                    toolIcon(t.name),
                    contentDescription = null,
                    tint = palette.textDim,
                    modifier = Modifier.size(14.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                  Text(
                      text = t.inputSummary.ifBlank { t.name },
                      style = MaterialTheme.typography.bodySmall,
                      fontWeight = FontWeight.Medium,
                      color = palette.text,
                      maxLines = 2,
                      overflow = TextOverflow.Ellipsis,
                  )
                  val detail = (t.errorMessage ?: t.outputSummary).trim().take(180)
                  if (detail.isNotEmpty()) {
                    Text(
                        text = detail,
                        style = MonoPillStyle,
                        color = if (t.errorMessage != null) palette.red else palette.faint,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                  }
                }
              }
            }
          }
        }
      }
    }
  }
}

@Composable
fun ExportReadyDialog(
    prepared: PreparedExportFile,
    onSaveToDevice: () -> Unit,
    onShareOrOpen: () -> Unit,
    onDismiss: () -> Unit,
) {
  val palette = LocalOpencodePalette.current
  val kb = (prepared.byteSize / 1024L).coerceAtLeast(1L)
  val icon =
      when (prepared.format) {
        ChatExportFormat.DOCX -> Icons.Outlined.Description
        ChatExportFormat.MARKDOWN -> Icons.Outlined.Code
        ChatExportFormat.PDF -> Icons.Outlined.PictureAsPdf
      }
  Dialog(onDismissRequest = onDismiss) {
    Column(
        modifier =
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(palette.surface)
                .border(1.dp, palette.borderStrong, RoundedCornerShape(18.dp))
                .padding(16.dp),
    ) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier =
                Modifier.size(36.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(palette.accentSoft)
                    .border(1.dp, palette.accentSoftStrong, RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center,
        ) {
          Icon(icon, contentDescription = null, tint = palette.accent, modifier = Modifier.size(19.dp))
        }
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
          Text(
              text = "Export ${prepared.format.displayLabel}",
              style = MaterialTheme.typography.titleSmall,
              fontWeight = FontWeight.Bold,
              color = palette.text,
          )
          Text(
              text = "${prepared.fileName} · $kb KB",
              style = MonoPillStyle,
              color = palette.muted,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
          )
        }
        MessageActionIcon(
            icon = Icons.Outlined.Close,
            contentDescription = "Close export dialog",
            tint = palette.muted,
            onClick = onDismiss,
            testTag = "export_dialog_close",
        )
      }

      Spacer(Modifier.height(14.dp))

      Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Row(
            modifier =
                Modifier.weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.surface2)
                    .border(1.dp, palette.borderStrong, RoundedCornerShape(12.dp))
                    .clickable(onClick = onSaveToDevice)
                    .padding(horizontal = 12.dp, vertical = 12.dp)
                    .testTag("export_save_device_btn"),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
          Icon(Icons.Outlined.Download, contentDescription = null, tint = palette.text, modifier = Modifier.size(16.dp))
          Spacer(Modifier.width(6.dp))
          Text(
              text = "Save to phone",
              style = MaterialTheme.typography.labelLarge,
              color = palette.text,
              fontWeight = FontWeight.SemiBold,
          )
        }

        Row(
            modifier =
                Modifier.weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.accent)
                    .clickable(onClick = onShareOrOpen)
                    .padding(horizontal = 12.dp, vertical = 12.dp)
                    .testTag("export_open_share_btn"),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
          Icon(Icons.Outlined.Share, contentDescription = null, tint = palette.onAccent, modifier = Modifier.size(16.dp))
          Spacer(Modifier.width(6.dp))
          Text(
              text = if (prepared.format == ChatExportFormat.DOCX) "Open / Docs" else "Share / Open",
              style = MaterialTheme.typography.labelLarge,
              color = palette.onAccent,
              fontWeight = FontWeight.SemiBold,
          )
        }
      }
    }
  }
}

@Composable
private fun MessageActionIcon(
    icon: ImageVector,
    contentDescription: String,
    tint: Color,
    onClick: () -> Unit,
    testTag: String,
) {
  Box(
      modifier =
          Modifier.size(32.dp)
              .clip(RoundedCornerShape(8.dp))
              .clickable(onClick = onClick)
              .testTag(testTag),
      contentAlignment = Alignment.Center,
  ) {
    Icon(
        imageVector = icon,
        contentDescription = contentDescription,
        tint = tint,
        modifier = Modifier.size(16.dp),
    )
  }
}

@Composable
private fun MessageTtsActionIcon(
    isSpeaking: Boolean,
    isLoading: Boolean,
    onClick: () -> Unit,
    testTag: String,
) {
  val palette = LocalOpencodePalette.current
  Box(
      modifier =
          Modifier.size(32.dp)
              .clip(RoundedCornerShape(8.dp))
              .background(if (isSpeaking || isLoading) palette.accentSoft else Color.Transparent)
              .clickable(onClick = onClick)
              .testTag(testTag),
      contentAlignment = Alignment.Center,
  ) {
    when {
      isLoading -> {
        CircularProgressIndicator(
            strokeWidth = 1.8.dp,
            color = palette.accent,
            modifier = Modifier.size(15.dp),
        )
      }
      isSpeaking -> {
        Icon(
            imageVector = Icons.Outlined.StopCircle,
            contentDescription = "Stop reading aloud",
            tint = palette.accent,
            modifier = Modifier.size(17.dp),
        )
      }
      else -> {
        Icon(
            imageVector = Icons.AutoMirrored.Outlined.VolumeUp,
            contentDescription = "Read aloud with Microsoft Neural voice",
            tint = palette.muted,
            modifier = Modifier.size(17.dp),
        )
      }
    }
  }
}

@Composable
private fun LedgerNoteRow(summary: String) {
  val palette = LocalOpencodePalette.current
  Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
    Text(
        text = summary,
        style = MonoPillStyle,
        color = palette.faint,
        modifier =
            Modifier.clip(RoundedCornerShape(20.dp))
                .background(palette.surface2)
                .padding(horizontal = 12.dp, vertical = 4.dp),
    )
  }
}

@Composable
fun TypingDots() {
  val palette = LocalOpencodePalette.current
  var tick by remember { mutableStateOf(0) }
  LaunchedEffect(Unit) {
    while (true) {
      delay(320)
      tick++
    }
  }
  Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
    repeat(3) { idx ->
      val active = tick % 3 == idx
      Box(
          modifier =
              Modifier.size(5.dp)
                  .background(
                      if (active) palette.accent else palette.faint,
                      CircleShape,
                  ),
      )
    }
  }
}

// ─────────────────────────────────────────────────────────────────────────────
// Tool run card (full agent detail)
// ─────────────────────────────────────────────────────────────────────────────

private fun toolIcon(name: String): ImageVector =
    when (name.lowercase()) {
      "read" -> Icons.Outlined.Description
      "edit", "patch" -> Icons.Outlined.Edit
      "write", "save" -> Icons.Outlined.Save
      "bash", "shell", "run" -> Icons.Outlined.Terminal
      "grep", "search", "find" -> Icons.Outlined.Search
      "glob", "ls", "list" -> Icons.Outlined.FolderOpen
      "webfetch", "fetch", "web" -> Icons.Outlined.Language
      "todowrite", "todo", "task" -> Icons.Outlined.CheckCircle
      "json", "config" -> Icons.Outlined.DataObject
      else -> Icons.Outlined.Build
    }

@Composable
private fun ToolRunCard(
    part: OpenCodeAssistantPart.ToolPart,
    onCopyText: (String) -> Unit,
) {
  val palette = LocalOpencodePalette.current
  var expanded by remember(part.id) {
    mutableStateOf(part.status == ToolRunStatus.RUNNING || part.status == ToolRunStatus.ERROR)
  }

  val statusColor =
      when (part.status) {
        ToolRunStatus.STREAMING -> palette.amber
        ToolRunStatus.RUNNING -> palette.accentSecondary
        ToolRunStatus.COMPLETED -> palette.green
        ToolRunStatus.ERROR -> palette.red
      }

  Column(
      modifier =
          Modifier.fillMaxWidth()
              .clip(RoundedCornerShape(10.dp))
              .background(palette.toolSurface)
              .border(1.dp, palette.border, RoundedCornerShape(10.dp))
              .animateContentSize(),
  ) {
    Row(
        modifier =
            Modifier.fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
      Icon(
          imageVector = toolIcon(part.name),
          contentDescription = null,
          tint = palette.textDim,
          modifier = Modifier.size(14.dp),
      )
      Text(
          text = part.name,
          style =
              androidx.compose.ui.text.TextStyle(
                  fontFamily = JetBrainsMonoFamily,
                  fontWeight = FontWeight.Medium,
                  fontSize = 12.sp,
              ),
          color = palette.text,
          modifier = Modifier.padding(start = 8.dp),
      )
      Spacer(Modifier.weight(1f))
      if (part.status == ToolRunStatus.RUNNING || part.status == ToolRunStatus.STREAMING) {
        TypingDots()
        Spacer(Modifier.width(6.dp))
      } else {
        Icon(
            imageVector =
                when (part.status) {
                  ToolRunStatus.COMPLETED -> Icons.Outlined.Check
                  ToolRunStatus.ERROR -> Icons.Outlined.ErrorOutline
                  ToolRunStatus.RUNNING, ToolRunStatus.STREAMING -> Icons.Outlined.Build
                },
            contentDescription = null,
            tint = statusColor,
            modifier = Modifier.size(13.dp),
        )
      }
      Text(
          text = part.status.name.lowercase(),
          style = MonoPillStyle,
          color = statusColor,
          modifier = Modifier.padding(start = 5.dp),
      )
      Icon(
          imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
          contentDescription = if (expanded) "Collapse" else "Expand",
          tint = palette.faint,
          modifier = Modifier.size(15.dp).padding(start = 4.dp),
      )
    }

    if (part.inputSummary.isNotBlank()) {
      Text(
          text = part.inputSummary,
          style =
              androidx.compose.ui.text.TextStyle(
                  fontFamily = JetBrainsMonoFamily,
                  fontSize = 11.sp,
                  lineHeight = 15.sp,
              ),
          color = palette.textDim,
          maxLines = if (expanded) 6 else 2,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.padding(horizontal = 12.dp),
      )
    }

    if (expanded) {
      val prettyInput = remember(part.rawInputJson) { prettyJson(part.rawInputJson) }
      if (prettyInput.isNotBlank()) {
        DetailBlock(
            label = "INPUT",
            text = prettyInput,
            palette = palette,
            onCopy = { onCopyText(prettyInput) },
        )
      }
      if (part.outputSummary.isNotBlank()) {
        DetailBlock(
            label = "OUTPUT",
            text = part.outputSummary.take(6_000),
            palette = palette,
            onCopy = { onCopyText(part.outputSummary) },
        )
      }
      if (part.errorMessage != null) {
        DetailBlock(
            label = "ERROR",
            text = part.errorMessage,
            palette = palette,
            onCopy = { onCopyText(part.errorMessage) },
            tint = palette.red,
        )
      }
      val duration =
          if (part.completedMs != null && part.createdMs > 0 && part.completedMs > part.createdMs) {
            val ms = part.completedMs - part.createdMs
            if (ms >= 1000) "${"%.1f".format(ms / 1000f)}s" else "${ms}ms"
          } else {
            ""
          }
      if (duration.isNotBlank()) {
        Text(
            text = "took $duration",
            style = MonoPillStyle,
            color = palette.faint,
            modifier = Modifier.padding(start = 12.dp, bottom = 8.dp),
        )
      }
    }
  }
}

@Composable
private fun DetailBlock(
    label: String,
    text: String,
    palette: OpencodePalette,
    onCopy: () -> Unit,
    tint: Color? = null,
) {
  var copied by remember { mutableStateOf(false) }
  LaunchedEffect(copied) {
    if (copied) {
      delay(1_500)
      copied = false
    }
  }
  Column(
      modifier =
          Modifier.fillMaxWidth()
              .padding(horizontal = 10.dp, vertical = 5.dp)
              .clip(RoundedCornerShape(8.dp))
              .background(palette.codeBg)
              .border(1.dp, palette.border, RoundedCornerShape(8.dp)),
  ) {
    Row(
        modifier =
            Modifier.fillMaxWidth()
                .background(palette.surface2.copy(alpha = 0.7f))
                .padding(horizontal = 9.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
          text = label,
          style =
              androidx.compose.ui.text.TextStyle(
                  fontFamily = JetBrainsMonoFamily,
                  fontWeight = FontWeight.SemiBold,
                  fontSize = 9.5.sp,
                  letterSpacing = 1.sp,
              ),
          color = tint ?: palette.muted,
      )
      Spacer(Modifier.weight(1f))
      Icon(
          imageVector = if (copied) Icons.Outlined.Check else Icons.Outlined.ContentCopy,
          contentDescription = "Copy $label",
          tint = if (copied) palette.green else palette.muted,
          modifier =
              Modifier.size(12.dp).clickable {
                onCopy()
                copied = true
              },
      )
    }
    Text(
        text = text.ifBlank { "—" },
        style =
            androidx.compose.ui.text.TextStyle(
                fontFamily = JetBrainsMonoFamily,
                fontSize = 10.5.sp,
                lineHeight = 15.sp,
            ),
        color = tint ?: palette.textDim,
        modifier =
            Modifier.fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 9.dp, vertical = 7.dp),
    )
  }
}

private fun prettyJson(raw: String): String {
  val trimmed = raw.trim()
  if (trimmed.isEmpty()) return ""
  return try {
    val obj = org.json.JSONObject(trimmed)
    obj.toString(2)
  } catch (_: Exception) {
    try {
      val arr = org.json.JSONArray(trimmed)
      arr.toString(2)
    } catch (_: Exception) {
      trimmed
    }
  }
}

// ─────────────────────────────────────────────────────────────────────────────
// Reasoning (thinking) collapse card
// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun ReasoningCollapseCard(
    part: OpenCodeAssistantPart.ReasoningPart,
    palette: OpencodePalette,
) {
  var expanded by remember { mutableStateOf(false) }
  Column(
      modifier =
          Modifier.fillMaxWidth()
              .clip(RoundedCornerShape(10.dp))
              .background(palette.surface2.copy(alpha = 0.7f))
              .border(1.dp, palette.border, RoundedCornerShape(10.dp))
              .clickable { expanded = !expanded }
              .padding(horizontal = 10.dp, vertical = 8.dp)
              .animateContentSize(),
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Icon(
          imageVector = Icons.Outlined.Build,
          contentDescription = null,
          tint = palette.faint,
          modifier = Modifier.size(13.dp),
      )
      Text(
          text =
              if (part.completedMs != null && part.createdMs > 0 && part.completedMs > part.createdMs) {
                "Thought for ${"%.1f".format((part.completedMs - part.createdMs) / 1000f)}s"
              } else {
                "Thinking"
              },
          style = MonoPillStyle,
          color = palette.muted,
          modifier = Modifier.padding(start = 8.dp).weight(1f),
      )
      Icon(
          imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
          contentDescription = if (expanded) "Collapse reasoning" else "Expand reasoning",
          tint = palette.faint,
          modifier = Modifier.size(15.dp),
      )
    }
    if (expanded && part.text.isNotBlank()) {
      Text(
          text = part.text,
          style =
              androidx.compose.ui.text.TextStyle(
                  fontFamily = PlusJakartaFamily,
                  fontSize = 12.5.sp,
                  lineHeight = 18.sp,
              ),
          color = palette.muted,
          modifier = Modifier.padding(top = 7.dp),
      )
    }
  }
}

// ─────────────────────────────────────────────────────────────────────────────
// Permission request card
// ─────────────────────────────────────────────────────────────────────────────

@Composable
fun PermissionRequestCard(
    request: OpenCodePermissionRequest,
    onReply: (PermissionDecision) -> Unit,
) {
  val palette = LocalOpencodePalette.current
  Column(
      modifier =
          Modifier.fillMaxWidth()
              .padding(horizontal = 16.dp, vertical = 6.dp)
              .clip(RoundedCornerShape(14.dp))
              .background(palette.amber.copy(alpha = 0.08f))
              .border(1.dp, palette.amber.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
              .padding(14.dp)
              .testTag("permission_card_${request.id}"),
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Icon(
          Icons.Outlined.ErrorOutline,
          contentDescription = null,
          tint = palette.amber,
          modifier = Modifier.size(16.dp),
      )
      Text(
          text = "OpenCode needs your approval",
          style = MaterialTheme.typography.titleSmall,
          color = palette.text,
          modifier = Modifier.padding(start = 8.dp),
      )
    }
    Text(
        text = request.message ?: request.action.replaceFirstChar { it.uppercase() },
        style = MaterialTheme.typography.bodyMedium,
        color = palette.textDim,
        modifier = Modifier.padding(top = 7.dp),
    )
    if (request.resources.isNotEmpty()) {
      Column(
          modifier =
              Modifier.fillMaxWidth()
                  .padding(top = 8.dp)
                  .clip(RoundedCornerShape(8.dp))
                  .background(palette.codeBg)
                  .padding(horizontal = 10.dp, vertical = 7.dp),
      ) {
        request.resources.forEach { resource ->
          Text(
              text = resource,
              style =
                  androidx.compose.ui.text.TextStyle(
                      fontFamily = JetBrainsMonoFamily,
                      fontSize = 11.sp,
                      lineHeight = 15.sp,
                  ),
              color = palette.textDim,
              maxLines = 3,
              overflow = TextOverflow.Ellipsis,
          )
        }
      }
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      SmallActionButton(
          label = "Always",
          fg = palette.textDim,
          bg = palette.surface2,
          border = palette.border,
          onClick = { onReply(PermissionDecision.ALWAYS) },
          modifier = Modifier.weight(1f),
      )
      SmallActionButton(
          label = "Allow once",
          fg = palette.accent,
          bg = palette.accentSoft,
          border = palette.accentSoftStrong,
          onClick = { onReply(PermissionDecision.ONCE) },
          modifier = Modifier.weight(1.2f),
      )
      SmallActionButton(
          label = "Deny",
          fg = palette.red,
          bg = palette.red.copy(alpha = 0.10f),
          border = palette.red.copy(alpha = 0.35f),
          onClick = { onReply(PermissionDecision.REJECT) },
          modifier = Modifier.weight(1f),
      )
    }
  }
}

@Composable
private fun SmallActionButton(
    label: String,
    fg: Color,
    bg: Color,
    border: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
  Box(
      modifier =
          modifier
              .clip(RoundedCornerShape(9.dp))
              .background(bg)
              .border(1.dp, border, RoundedCornerShape(9.dp))
              .clickable(onClick = onClick)
              .padding(horizontal = 10.dp, vertical = 9.dp),
      contentAlignment = Alignment.Center,
  ) {
    Text(
        text = label,
        style = MaterialTheme.typography.labelLarge,
        color = fg,
    )
  }
}

// ─────────────────────────────────────────────────────────────────────────────
// Agent question (form) card — OpenCode 2.4.6 Form.Info schema
// ─────────────────────────────────────────────────────────────────────────────

@Composable
fun FormRequestCard(
    form: OpenCodeForm,
    onReply: (OpenCodeFormAnswers) -> Unit,
    onCancel: () -> Unit,
) {
  val palette = LocalOpencodePalette.current
  val uriHandler = LocalUriHandler.current
  val visibleFields = remember(form.id, form.fields) { form.fields.filterNot { it.hidden } }

  val textValues = remember(form.id) { mutableStateMapOf<String, String>() }
  val boolValues = remember(form.id) { mutableStateMapOf<String, Boolean>() }
  val singleValues = remember(form.id) { mutableStateMapOf<String, String>() }
  val multiValues = remember(form.id) { mutableStateMapOf<String, Set<String>>() }
  var validationError by remember(form.id) { mutableStateOf<String?>(null) }

  // Seed field defaults exactly once per form identity.
  LaunchedEffect(form.id, visibleFields) {
    for (f in visibleFields) {
      when {
        f.type == "boolean" -> boolValues[f.key] = f.defaultValue.equals("true", ignoreCase = true)
        f.allowMultiple ->
            multiValues[f.key] =
                f.defaultValue
                    .split(',')
                    .map { it.trim() }
                    .filter { it.isNotBlank() && f.options.any { o -> o.value == it } }
                    .toSet()
        f.options.isNotEmpty() -> {
          if (f.defaultValue.isNotBlank() && f.options.any { it.value == f.defaultValue }) {
            singleValues[f.key] = f.defaultValue
          }
        }
        f.type != "external" -> if (f.defaultValue.isNotBlank()) textValues[f.key] = f.defaultValue
      }
    }
  }

  fun collectAnswers(): OpenCodeFormAnswers? {
    val answers = mutableMapOf<String, Any>()
    for (f in visibleFields) {
      when {
        f.type == "boolean" -> answers[f.key] = boolValues[f.key] ?: false
        f.allowMultiple -> {
          val sel = multiValues[f.key] ?: emptySet()
          if (f.required && sel.isEmpty()) {
            validationError = "\"${f.title}\" needs at least one selection"
            return null
          }
          if (sel.isNotEmpty()) answers[f.key] = sel.toList()
        }
        f.type == "number" || f.type == "integer" -> {
          val raw = textValues[f.key]?.trim().orEmpty()
          if (raw.isEmpty()) {
            if (f.required) {
              validationError = "\"${f.title}\" is required"
              return null
            }
          } else {
            if (f.type == "integer") {
              val whole = raw.toLongOrNull()
              if (whole == null) {
                validationError = "\"${f.title}\" must be a whole number"
                return null
              }
              answers[f.key] = whole
            } else {
              val num = raw.toDoubleOrNull()
              if (num == null) {
                validationError = "\"${f.title}\" must be a number"
                return null
              }
              answers[f.key] = num
            }
          }
        }
        f.type == "external" -> Unit // completed outside this device; never blocks submit
        else -> {
          val raw = (singleValues[f.key] ?: textValues[f.key]?.trim().orEmpty()).trim()
          if (raw.isEmpty()) {
            if (f.required) {
              validationError = "\"${f.title}\" is required"
              return null
            }
          } else {
            answers[f.key] = raw
          }
        }
      }
    }
    return answers
  }

  Column(
      modifier =
          Modifier.fillMaxWidth()
              .padding(horizontal = 16.dp, vertical = 6.dp)
              .clip(RoundedCornerShape(14.dp))
              .background(palette.accentSoft)
              .border(1.dp, palette.accentSoftStrong, RoundedCornerShape(14.dp))
              .padding(14.dp)
              .testTag("form_card_${form.id}"),
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Icon(
          Icons.AutoMirrored.Outlined.HelpOutline,
          contentDescription = null,
          tint = palette.accent,
          modifier = Modifier.size(16.dp),
      )
      Text(
          text = "OpenCode is asking you",
          style = MaterialTheme.typography.titleSmall,
          color = palette.text,
          modifier = Modifier.padding(start = 8.dp),
      )
    }
    Text(
        text = form.title,
        style = MaterialTheme.typography.bodyMedium,
        color = palette.textDim,
        modifier = Modifier.padding(top = 7.dp),
    )

    visibleFields.forEach { field ->
      Column(modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
          Text(
              text = field.title,
              style = MaterialTheme.typography.labelLarge,
              color = palette.text,
          )
          if (field.required) {
            Text(
                text = " *",
                style = MaterialTheme.typography.labelLarge,
                color = palette.red,
            )
          }
        }
        if (field.description.isNotBlank()) {
          Text(
              text = field.description,
              style = MaterialTheme.typography.bodySmall,
              color = palette.muted,
              modifier = Modifier.padding(top = 2.dp),
          )
        }
        when {
          field.type == "boolean" -> {
            val checked = boolValues[field.key] ?: false
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
              Switch(
                  checked = checked,
                  onCheckedChange = { boolValues[field.key] = it },
                  colors =
                      SwitchDefaults.colors(
                          checkedTrackColor = palette.accent,
                          checkedThumbColor = palette.bg,
                          uncheckedTrackColor = palette.surface2,
                          uncheckedThumbColor = palette.muted,
                      ),
              )
              Text(
                  text = if (checked) "Yes" else "No",
                  style = MonoPillStyle,
                  color = palette.textDim,
                  modifier = Modifier.padding(start = 10.dp),
              )
            }
          }
          field.type == "multiselect" -> {
            val selected = multiValues[field.key] ?: emptySet()
            Column(modifier = Modifier.padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
              field.options.forEach { option ->
                val active = option.value in selected
                Row(
                    modifier =
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (active) palette.accentSoft else palette.surface2)
                            .border(
                                1.dp,
                                if (active) palette.accent else palette.border,
                                RoundedCornerShape(10.dp),
                            )
                            .clickable {
                              val next = selected.toMutableSet()
                              if (active) next.remove(option.value) else next.add(option.value)
                              multiValues[field.key] = next
                            }
                            .padding(horizontal = 11.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                  if (active) {
                    Icon(
                        Icons.Outlined.Check,
                        contentDescription = null,
                        tint = palette.accent,
                        modifier = Modifier.size(14.dp),
                    )
                  }
                  Column(modifier = Modifier.padding(start = if (active) 7.dp else 0.dp)) {
                    Text(
                        text = option.label,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (active) palette.accent else palette.textDim,
                    )
                    if (option.description.isNotBlank()) {
                      Text(
                          text = option.description,
                          style = MaterialTheme.typography.bodySmall,
                          color = palette.muted,
                      )
                    }
                  }
                }
              }
            }
          }
          field.type == "external" -> {
            Row(modifier = Modifier.padding(top = 6.dp)) {
              SmallActionButton(
                  label = "Open link",
                  fg = palette.accent,
                  bg = palette.surface2,
                  border = palette.border,
                  onClick = {
                    runCatching { uriHandler.openUri(field.externalUrl) }
                  },
              )
            }
          }
          field.options.isNotEmpty() -> {
            val selected = singleValues[field.key].orEmpty()
            Column(modifier = Modifier.padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
              field.options.forEach { option ->
                val active = option.value == selected
                Row(
                    modifier =
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (active) palette.accentSoft else palette.surface2)
                            .border(
                                1.dp,
                                if (active) palette.accent else palette.border,
                                RoundedCornerShape(10.dp),
                            )
                            .clickable { singleValues[field.key] = option.value }
                            .padding(horizontal = 11.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                  if (active) {
                    Icon(
                        Icons.Outlined.Check,
                        contentDescription = null,
                        tint = palette.accent,
                        modifier = Modifier.size(14.dp),
                    )
                  }
                  Column(modifier = Modifier.padding(start = if (active) 7.dp else 0.dp)) {
                    Text(
                        text = option.label,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (active) palette.accent else palette.textDim,
                    )
                    if (option.description.isNotBlank()) {
                      Text(
                          text = option.description,
                          style = MaterialTheme.typography.bodySmall,
                          color = palette.muted,
                      )
                    }
                  }
                }
              }
            }
          }
          else -> {
            BasicTextField(
                value = textValues[field.key].orEmpty(),
                onValueChange = { textValues[field.key] = it },
                singleLine = true,
                keyboardOptions =
                    KeyboardOptions(
                        keyboardType =
                            when (field.type) {
                              "number", "integer" -> KeyboardType.Number
                              else -> KeyboardType.Text
                            },
                    ),
                textStyle =
                    TextStyle(fontFamily = PlusJakartaFamily, fontSize = 14.sp, color = palette.text),
                cursorBrush = SolidColor(palette.accent),
                modifier =
                    Modifier.fillMaxWidth()
                        .padding(top = 6.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(palette.surface2)
                        .border(1.dp, palette.border, RoundedCornerShape(10.dp))
                        .padding(horizontal = 11.dp, vertical = 10.dp),
                decorationBox = { inner ->
                  Box {
                    if ((textValues[field.key].isNullOrEmpty()) && field.placeholder.isNotBlank()) {
                      Text(
                          text = field.placeholder,
                          style = TextStyle(fontFamily = PlusJakartaFamily, fontSize = 13.5.sp, color = palette.faint),
                      )
                    }
                    inner()
                  }
                },
            )
          }
        }
      }
    }

    validationError?.let { err ->
      Text(
          text = err,
          style = MaterialTheme.typography.bodySmall,
          color = palette.red,
          modifier = Modifier.padding(top = 8.dp),
      )
    }

    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      SmallActionButton(
          label = "Dismiss",
          fg = palette.textDim,
          bg = palette.surface2,
          border = palette.border,
          onClick = onCancel,
          modifier = Modifier.weight(1f),
      )
      SmallActionButton(
          label = "Send answer",
          fg = palette.accent,
          bg = palette.surface3,
          border = palette.accent,
          onClick = {
            val answers = collectAnswers()
            if (answers != null) {
              validationError = null
              onReply(answers)
            }
          },
          modifier = Modifier.weight(1.6f),
      )
    }
  }
}

// ─────────────────────────────────────────────────────────────────────────────
// Workspace diffs (OpenCode session diff API)
// ─────────────────────────────────────────────────────────────────────────────

@Composable
fun WorkspaceDiffCard(diffs: List<OpenCodeFileDiff>) {
  val palette = LocalOpencodePalette.current
  if (diffs.isEmpty()) return
  Column(modifier = Modifier.fillMaxWidth()) {
    diffs.forEach { diff ->
      var expanded by remember(diff.file) { mutableStateOf(false) }
      val lines = diff.diffText.lines()
      val canCollapse = lines.size > 14
      Column(
          modifier =
              Modifier.fillMaxWidth()
                  .clip(RoundedCornerShape(10.dp))
                  .background(palette.toolSurface)
                  .border(1.dp, palette.border, RoundedCornerShape(10.dp)),
      ) {
        Row(
            modifier =
                Modifier.fillMaxWidth()
                    .clickable(enabled = canCollapse) { expanded = !expanded }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
          Icon(
              Icons.Outlined.Description,
              contentDescription = null,
              tint = palette.textDim,
              modifier = Modifier.size(14.dp),
          )
          Text(
              text = diff.file,
              style =
                  androidx.compose.ui.text.TextStyle(
                      fontFamily = JetBrainsMonoFamily,
                      fontSize = 11.5.sp,
                  ),
              color = palette.text,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.padding(start = 8.dp).weight(1f),
          )
          Text(
              text = "+${diff.additions}",
              style = MonoPillStyle,
              color = palette.diffAddedText,
          )
          Text(
              text = "  -${diff.deletions}",
              style = MonoPillStyle,
              color = palette.diffRemovedText,
          )
        }
        if (diff.diffText.isNotBlank()) {
          val visible = if (expanded || !canCollapse) lines else lines.take(14)
          Column(
              modifier =
                  Modifier.fillMaxWidth()
                      .background(palette.codeBg)
                      .horizontalScroll(rememberScrollState()),
          ) {
            visible.forEach { line ->
              val (bg, fg) =
                  when {
                    line.startsWith("+") -> Pair(palette.diffAddedBg, palette.diffAddedText)
                    line.startsWith("-") -> Pair(palette.diffRemovedBg, palette.diffRemovedText)
                    line.startsWith("@@") -> Pair(palette.accentSoft, palette.accentSecondary)
                    else -> Pair(Color.Transparent, palette.textDim)
                  }
              Text(
                  text = line.ifBlank { " " },
                  style =
                      androidx.compose.ui.text.TextStyle(
                          fontFamily = JetBrainsMonoFamily,
                          fontSize = 10.5.sp,
                          lineHeight = 15.sp,
                      ),
                  color = fg,
                  modifier =
                      Modifier.fillMaxWidth()
                          .background(bg)
                          .padding(horizontal = 10.dp),
              )
            }
          }
          if (canCollapse) {
            Text(
                text = if (expanded) "Collapse" else "Show all ${lines.size} lines",
                style = MonoPillStyle,
                color = palette.accent,
                modifier =
                    Modifier.fillMaxWidth()
                        .clickable { expanded = !expanded }
                        .padding(horizontal = 12.dp, vertical = 7.dp),
            )
          }
        }
      }
      Spacer(Modifier.height(8.dp))
    }
  }
}

// ─────────────────────────────────────────────────────────────────────────────
// Markdown renderer (ported engine, studio styling)
// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun MarkdownProseView(
    text: String,
    showCursor: Boolean,
    onCopyCode: (String) -> Unit,
) {
  val palette = LocalOpencodePalette.current
  val blocks = remember(text) { parseMarkdownBlocks(text) }

  Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    blocks.forEachIndexed { idx, block ->
      when (block) {
        is MdBlock.Code -> {
          SyntaxCodeCard(
              language = block.language,
              code = block.code,
              onCopy = { onCopyCode(block.code) },
          )
        }
        is MdBlock.Heading -> {
          Text(
              text = formatInlineMarkdown(block.text, palette),
              style =
                  when (block.level) {
                    1 -> MaterialTheme.typography.titleLarge
                    2 -> MaterialTheme.typography.titleMedium
                    else -> MaterialTheme.typography.titleSmall
                  },
              color = palette.text,
          )
        }
        is MdBlock.Paragraph -> {
          val suffix = if (showCursor && idx == blocks.lastIndex) " ▍" else ""
          Text(
              text = formatInlineMarkdown(block.text + suffix, palette),
              style = MaterialTheme.typography.bodyLarge,
              color = palette.text,
          )
        }
      }
    }
  }
}

@Composable
private fun SyntaxCodeCard(
    language: String,
    code: String,
    onCopy: () -> Unit,
) {
  val palette = LocalOpencodePalette.current
  var copied by remember { mutableStateOf(false) }

  LaunchedEffect(copied) {
    if (copied) {
      delay(1_500)
      copied = false
    }
  }

  val highlighted = remember(code, language, palette.isDark) { highlightSyntax(code, language, palette) }
  val langLabel = language.ifBlank { "code" }.lowercase()

  Column(
      modifier =
          Modifier.fillMaxWidth()
              .clip(RoundedCornerShape(10.dp))
              .background(palette.codeBg)
              .border(1.dp, palette.border, RoundedCornerShape(10.dp)),
  ) {
    Row(
        modifier =
            Modifier.fillMaxWidth()
                .background(palette.surface3.copy(alpha = 0.55f))
                .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Text(
          text = langLabel,
          style = MonoPillStyle,
          color = palette.accent,
          modifier =
              Modifier.clip(RoundedCornerShape(5.dp))
                  .background(palette.accentSoft)
                  .border(1.dp, palette.accentSoftStrong, RoundedCornerShape(5.dp))
                  .padding(horizontal = 6.dp, vertical = 2.dp),
      )
      Spacer(modifier = Modifier.weight(1f))
      Row(
          modifier =
              Modifier.clip(RoundedCornerShape(6.dp))
                  .clickable {
                    onCopy()
                    copied = true
                  }
                  .padding(horizontal = 6.dp, vertical = 3.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        Icon(
            imageVector = if (copied) Icons.Outlined.Check else Icons.Outlined.ContentCopy,
            contentDescription = "Copy code",
            tint = if (copied) palette.green else palette.muted,
            modifier = Modifier.size(13.dp),
        )
        Text(
            text = if (copied) "Copied" else "Copy",
            style = MaterialTheme.typography.labelMedium,
            color = if (copied) palette.green else palette.muted,
        )
      }
    }
    Box(
        modifier =
            Modifier.fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
      Text(text = highlighted, style = CodeBlockStyle, color = palette.text)
    }
  }
}

private sealed interface MdBlock {
  data class Paragraph(val text: String) : MdBlock
  data class Heading(val level: Int, val text: String) : MdBlock
  data class Code(val language: String, val code: String) : MdBlock
}

private fun parseMarkdownBlocks(raw: String): List<MdBlock> {
  val blocks = mutableListOf<MdBlock>()
  val lines = raw.lines()
  val buf = StringBuilder()
  var inCode = false
  var codeLang = ""

  fun flushParagraph() {
    val content = buf.toString().trim()
    if (content.isNotEmpty()) blocks += MdBlock.Paragraph(content)
    buf.setLength(0)
  }

  for (line in lines) {
    val trimmed = line.trimStart()
    if (trimmed.startsWith("```")) {
      if (!inCode) {
        flushParagraph()
        inCode = true
        codeLang = trimmed.removePrefix("```").trim()
      } else {
        blocks += MdBlock.Code(codeLang, buf.toString().trimEnd())
        buf.setLength(0)
        inCode = false
        codeLang = ""
      }
      continue
    }
    if (inCode) {
      if (buf.isNotEmpty()) buf.append('\n')
      buf.append(line)
      continue
    }
    val headingMatch = Regex("^(#{1,4})\\s+(.+)$").find(trimmed)
    if (headingMatch != null) {
      flushParagraph()
      blocks += MdBlock.Heading(headingMatch.groupValues[1].length, headingMatch.groupValues[2])
      continue
    }
    if (trimmed.isEmpty()) {
      flushParagraph()
    } else {
      if (buf.isNotEmpty()) buf.append('\n')
      buf.append(line)
    }
  }
  if (inCode) {
    blocks += MdBlock.Code(codeLang, buf.toString().trimEnd())
  } else {
    flushParagraph()
  }
  return blocks
}

private fun formatInlineMarkdown(text: String, palette: OpencodePalette): AnnotatedString =
    buildAnnotatedString {
      var i = 0
      val n = text.length
      while (i < n) {
        // Inline `code`
        if (text[i] == '`') {
          val end = text.indexOf('`', i + 1)
          if (end > i + 1) {
            withStyle(
                SpanStyle(
                    fontFamily = JetBrainsMonoFamily,
                    color = palette.accent,
                    background = palette.accentSoft,
                    fontSize = 12.5.sp,
                ),
            ) {
              append(" ${text.substring(i + 1, end)} ")
            }
            i = end + 1
            continue
          }
        }
        // **bold**
        if (i + 1 < n && text[i] == '*' && text[i + 1] == '*') {
          val end = text.indexOf("**", i + 2)
          if (end > i + 2) {
            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = palette.text)) {
              append(text.substring(i + 2, end))
            }
            i = end + 2
            continue
          }
        }
        append(text[i])
        i++
      }
    }

private val CODE_KEYWORDS =
    setOf(
        "fun", "val", "var", "class", "object", "interface", "sealed", "data", "override",
        "return", "if", "else", "when", "for", "while", "suspend", "import", "package",
        "private", "public", "internal", "companion", "try", "catch", "finally", "throw",
        "function", "const", "let", "async", "await", "export", "from", "default", "new",
        "true", "false", "null", "def", "elif", "lambda", "with", "as", "fn", "pub", "mut",
        "struct", "impl", "match", "func", "defer", "go", "type", "enum", "extends",
    )

private fun highlightSyntax(
    code: String,
    language: String,
    palette: OpencodePalette,
): AnnotatedString =
    buildAnnotatedString {
      val hashComments =
          language.lowercase() in setOf("py", "python", "sh", "bash", "shell", "yaml", "yml", "toml")
      var i = 0
      val n = code.length
      while (i < n) {
        val c = code[i]
        // // comment
        if (c == '/' && i + 1 < n && code[i + 1] == '/') {
          val end = code.indexOf('\n', i).let { if (it == -1) n else it }
          withStyle(SpanStyle(color = palette.tokComment, fontStyle = FontStyle.Italic)) {
            append(code.substring(i, end))
          }
          i = end
          continue
        }
        // # comment
        if (hashComments && c == '#') {
          val end = code.indexOf('\n', i).let { if (it == -1) n else it }
          withStyle(SpanStyle(color = palette.tokComment, fontStyle = FontStyle.Italic)) {
            append(code.substring(i, end))
          }
          i = end
          continue
        }
        // String literals
        if (c == '"' || c == '\'' || c == '`') {
          var j = i + 1
          while (j < n) {
            if (code[j] == '\\') {
              j += 2
              continue
            }
            if (code[j] == c) {
              j++
              break
            }
            j++
          }
          withStyle(SpanStyle(color = palette.tokString)) {
            append(code.substring(i, minOf(j, n)))
          }
          i = minOf(j, n)
          continue
        }
        // Numbers
        if (c.isDigit() && (i == 0 || !code[i - 1].isLetterOrDigit())) {
          var j = i
          while (j < n && (code[j].isDigit() || code[j] == '.' || code[j] == '_')) j++
          withStyle(SpanStyle(color = palette.tokNumber)) {
            append(code.substring(i, j))
          }
          i = j
          continue
        }
        // Identifiers / Keywords / Functions
        if (c.isLetter() || c == '_') {
          var j = i
          while (j < n && (code[j].isLetterOrDigit() || code[j] == '_')) j++
          val word = code.substring(i, j)
          when {
            word in CODE_KEYWORDS ->
                withStyle(SpanStyle(color = palette.tokKeyword)) { append(word) }
            j < n && code[j] == '(' ->
                withStyle(SpanStyle(color = palette.tokFunction)) { append(word) }
            word.first().isUpperCase() ->
                withStyle(SpanStyle(color = palette.tokType)) { append(word) }
            else -> append(word)
          }
          i = j
          continue
        }
        append(c)
        i++
      }
    }

fun formatClockTime(ts: Long): String {
  if (ts <= 0L) return ""
  val cal = java.util.Calendar.getInstance()
  cal.timeInMillis = ts
  return String.format(
      Locale.US,
      "%02d:%02d",
      cal.get(java.util.Calendar.HOUR_OF_DAY),
      cal.get(java.util.Calendar.MINUTE),
  )
}

fun shortWorkspaceLabel(path: String): String =
    if (path.isBlank()) "" else File(path).name.ifBlank { path }
