package com.example.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.GppMaybe
import androidx.compose.material.icons.outlined.HourglassTop
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.opencode.OpenCodeAssistantPart
import com.example.opencode.OpenCodeFileDiff
import com.example.opencode.OpenCodeMessage
import com.example.opencode.OpenCodePermissionRequest
import com.example.opencode.PermissionDecision
import com.example.opencode.ToolRunStatus
import com.example.ui.theme.CodeBlockStyle
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.LocalOpencodePalette
import com.example.ui.theme.MonoPillStyle
import com.example.ui.theme.OpencodePalette
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay

@Composable
fun TerminalBrandBadge(
    size: Dp,
    cornerRadius: Dp,
    fontSizeSp: Float,
    modifier: Modifier = Modifier,
) {
  val palette = LocalOpencodePalette.current
  val shape = RoundedCornerShape(cornerRadius)
  Box(
      modifier =
          modifier
              .size(size)
              .clip(shape)
              .background(
                  Brush.linearGradient(listOf(palette.logoBgStart, palette.logoBgEnd))
              )
              .border(1.dp, palette.logoBorder, shape),
      contentAlignment = Alignment.Center,
  ) {
    Text(
        text = ">_",
        fontFamily = JetBrainsMonoFamily,
        fontWeight = FontWeight.Bold,
        fontSize = fontSizeSp.sp,
        color = palette.green,
        letterSpacing = (-0.5).sp,
    )
  }
}

@Composable
fun ChatEmptyState(
    showSetupBanner: Boolean,
    isSetupRunning: Boolean,
    needsBundledApk: Boolean,
    activeModelLabel: String,
    activeWorkspaceName: String,
    onOpenSetup: () -> Unit,
    onPickSuggestion: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
  val palette = LocalOpencodePalette.current
  val starters =
      remember {
        listOf(
            StarterItem(Icons.Outlined.Bolt, "Inspect this workspace & explain the layout"),
            StarterItem(Icons.Outlined.BugReport, "Debug an error or stack trace"),
            StarterItem(Icons.Outlined.Code, "Create a Kotlin module with unit tests"),
            StarterItem(Icons.Outlined.AutoAwesome, "Refactor a file for clarity & speed"),
        )
      }

  Column(
      modifier = modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 28.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Spacer(modifier = Modifier.height(14.dp))
    TerminalBrandBadge(size = 64.dp, cornerRadius = 20.dp, fontSizeSp = 21f)
    Spacer(modifier = Modifier.height(18.dp))
    Text(
        text = "How can I help?",
        style = MaterialTheme.typography.headlineMedium,
        color = palette.text,
    )
    Spacer(modifier = Modifier.height(6.dp))
    Text(
        text =
            if (showSetupBanner) {
              "Set up OpenCode once on this phone, then chat with free models anytime."
            } else {
              "Using $activeModelLabel in $activeWorkspaceName."
            },
        style = MaterialTheme.typography.bodyMedium,
        color = palette.muted,
        textAlign = TextAlign.Center,
        modifier = Modifier.widthIn(max = 300.dp),
    )

    if (showSetupBanner) {
      Spacer(modifier = Modifier.height(20.dp))
      Column(
          modifier =
              Modifier.fillMaxWidth()
                  .widthIn(max = 360.dp)
                  .clip(RoundedCornerShape(14.dp))
                  .background(palette.accentSoft)
                  .border(1.dp, palette.accentSoftStrong, RoundedCornerShape(14.dp))
                  .padding(14.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Icon(
              imageVector = Icons.Outlined.Download,
              contentDescription = null,
              tint = palette.accent,
              modifier = Modifier.size(18.dp),
          )
          Text(
              text =
                  if (needsBundledApk) "First-time setup & full APK check"
                  else "First-time setup required",
              style = MaterialTheme.typography.titleSmall,
              color = palette.text,
          )
        }
        Text(
            text =
                "Download TLS certificates, sync OpenCode's free model catalog, prepare your workspace, and boot the local engine so future launches run automatically.",
            style = MaterialTheme.typography.bodySmall,
            color = palette.textDim,
        )
        Surface(
            onClick = onOpenSetup,
            color = palette.accent,
            shape = RoundedCornerShape(9.dp),
            modifier = Modifier.testTag("empty_open_setup_button"),
        ) {
          Text(
              text = if (isSetupRunning) "View setup progress" else "Set up & download",
              style = MaterialTheme.typography.labelLarge,
              color = Color.White,
              modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
          )
        }
      }
    }

    Spacer(modifier = Modifier.height(22.dp))

    // 2x2 starter prompt grid matching the uploaded reference
    Column(
        modifier = Modifier.fillMaxWidth().widthIn(max = 360.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      starters.chunked(2).forEachIndexed { rowIdx, pair ->
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          pair.forEachIndexed { colIdx, item ->
            val index = rowIdx * 2 + colIdx
            Column(
                modifier =
                    Modifier.weight(1f)
                        .testTag("starter_card_$index")
                        .clip(RoundedCornerShape(14.dp))
                        .background(palette.surface2)
                        .border(1.dp, palette.border, RoundedCornerShape(14.dp))
                        .clickable { onPickSuggestion(item.prompt) }
                        .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Icon(
                  imageVector = item.icon,
                  contentDescription = null,
                  tint = palette.accent,
                  modifier = Modifier.size(18.dp),
              )
              Text(
                  text = item.prompt,
                  style = MaterialTheme.typography.bodySmall,
                  color = palette.textDim,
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

private data class StarterItem(
    val icon: ImageVector,
    val prompt: String,
)

@Composable
fun ChatMessageBubble(
    message: OpenCodeMessage,
    isStreamingMessage: Boolean,
    onCopyText: (String) -> Unit,
    onEditAndResend: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
  val palette = LocalOpencodePalette.current
  val timeStr = remember(message.createdAtMs) { formatClockTime(message.createdAtMs) }

  when (message) {
    is OpenCodeMessage.UserMessage -> {
      Column(
          modifier = modifier.fillMaxWidth().padding(horizontal = 14.dp),
          horizontalAlignment = Alignment.End,
      ) {
        val bubbleShape =
            RoundedCornerShape(
                topStart = 18.dp,
                topEnd = 18.dp,
                bottomStart = 18.dp,
                bottomEnd = 6.dp,
            )
        Box(
            modifier =
                Modifier.widthIn(max = 310.dp)
                    .clip(bubbleShape)
                    .background(
                        Brush.linearGradient(listOf(palette.userBubbleStart, palette.userBubbleEnd))
                    )
                    .border(1.dp, palette.userBorder, bubbleShape)
                    .padding(horizontal = 14.dp, vertical = 11.dp)
        ) {
          Text(
              text = message.text,
              style = MaterialTheme.typography.bodyLarge,
              color = palette.userText,
          )
        }
        Row(
            modifier = Modifier.padding(top = 4.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Text(
              text = timeStr,
              style = MaterialTheme.typography.labelSmall,
              color = palette.faint,
          )
          Text(
              text = "Copy",
              style = MaterialTheme.typography.labelMedium,
              color = palette.muted,
              modifier = Modifier.clickable { onCopyText(message.text) }.padding(vertical = 2.dp),
          )
          Text(
              text = "Edit",
              style = MaterialTheme.typography.labelMedium,
              color = palette.muted,
              modifier = Modifier.clickable { onEditAndResend(message.text) }.padding(vertical = 2.dp),
          )
        }
      }
    }

    is OpenCodeMessage.AssistantMessage -> {
      Row(
          modifier = modifier.fillMaxWidth().padding(horizontal = 14.dp),
          horizontalArrangement = Arrangement.spacedBy(10.dp),
          verticalAlignment = Alignment.Top,
      ) {
        TerminalBrandBadge(
            size = 28.dp,
            cornerRadius = 9.dp,
            fontSizeSp = 10f,
            modifier = Modifier.padding(top = 2.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
          val bubbleShape =
              RoundedCornerShape(
                  topStart = 18.dp,
                  topEnd = 18.dp,
                  bottomStart = 6.dp,
                  bottomEnd = 18.dp,
              )
          Column(
              modifier =
                  Modifier.fillMaxWidth()
                      .clip(bubbleShape)
                      .background(palette.surface2)
                      .border(1.dp, palette.border, bubbleShape)
                      .padding(horizontal = 14.dp, vertical = 12.dp),
              verticalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            if (message.parts.isEmpty() && message.errorMessage == null) {
              TypingDots()
            }

            message.parts.forEach { part ->
              when (part) {
                is OpenCodeAssistantPart.ReasoningPart -> {
                  ReasoningCollapseCard(part = part)
                }
                is OpenCodeAssistantPart.TextPart -> {
                  MarkdownProseView(
                      text = part.text,
                      showCursor = isStreamingMessage,
                      onCopyCode = onCopyText,
                  )
                }
                is OpenCodeAssistantPart.ToolPart -> {
                  ToolExecutionCard(part = part)
                }
              }
            }

            if (!message.errorMessage.isNullOrBlank()) {
              Column(
                  modifier =
                      Modifier.fillMaxWidth()
                          .clip(RoundedCornerShape(10.dp))
                          .background(palette.red.copy(alpha = 0.12f))
                          .border(1.dp, palette.red.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
                          .padding(10.dp),
                  verticalArrangement = Arrangement.spacedBy(4.dp),
              ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                  Icon(
                      imageVector = Icons.Outlined.ErrorOutline,
                      contentDescription = "Error",
                      tint = palette.red,
                      modifier = Modifier.size(15.dp),
                  )
                  Text(
                      text = "Request failed",
                      style = MaterialTheme.typography.titleSmall,
                      color = palette.red,
                  )
                }
                Text(
                    text = message.errorMessage,
                    style = MonoPillStyle,
                    color = palette.textDim,
                )
              }
            }
          }

          val fullText =
              remember(message.parts) {
                message.parts
                    .filterIsInstance<OpenCodeAssistantPart.TextPart>()
                    .joinToString("\n\n") { it.text }
              }
          Row(
              modifier = Modifier.padding(top = 4.dp, start = 4.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            Text(
                text = timeStr,
                style = MaterialTheme.typography.labelSmall,
                color = palette.faint,
            )
            Text(
                text = message.agentId.replaceFirstChar { it.uppercase() },
                style = MaterialTheme.typography.labelSmall,
                color = palette.muted,
            )
            if (fullText.isNotBlank()) {
              Text(
                  text = "Copy",
                  style = MaterialTheme.typography.labelMedium,
                  color = palette.muted,
                  modifier = Modifier.clickable { onCopyText(fullText) }.padding(vertical = 2.dp),
              )
            }
          }
        }
      }
    }

    is OpenCodeMessage.LedgerNote -> {
      Box(modifier = modifier.fillMaxWidth().padding(horizontal = 24.dp), contentAlignment = Alignment.Center) {
        Text(
            text = message.summary,
            style = MaterialTheme.typography.labelSmall,
            color = palette.muted,
            textAlign = TextAlign.Center,
            modifier =
                Modifier.clip(RoundedCornerShape(20.dp))
                    .background(palette.surface2)
                    .border(1.dp, palette.border, RoundedCornerShape(20.dp))
                    .padding(horizontal = 12.dp, vertical = 4.dp),
        )
      }
    }
  }
}

@Composable
private fun TypingDots() {
  val palette = LocalOpencodePalette.current
  val transition = rememberInfiniteTransition(label = "typing_dots")
  Row(
      modifier = Modifier.padding(vertical = 4.dp),
      horizontalArrangement = Arrangement.spacedBy(6.dp),
      verticalAlignment = Alignment.CenterVertically,
  ) {
    repeat(3) { i ->
      val alpha by
          transition.animateFloat(
              initialValue = 0.25f,
              targetValue = 1f,
              animationSpec =
                  infiniteRepeatable(
                      animation = tween(durationMillis = 650, delayMillis = i * 160),
                      repeatMode = RepeatMode.Reverse,
                  ),
              label = "dot_$i",
          )
      Box(
          modifier =
              Modifier.size(7.dp)
                  .alpha(alpha)
                  .clip(CircleShape)
                  .background(palette.muted)
      )
    }
  }
}

@Composable
private fun ReasoningCollapseCard(part: OpenCodeAssistantPart.ReasoningPart) {
  val palette = LocalOpencodePalette.current
  var expanded by remember(part.ordinal) { mutableStateOf(false) }

  Column(
      modifier =
          Modifier.fillMaxWidth()
              .clip(RoundedCornerShape(10.dp))
              .background(palette.surface3.copy(alpha = 0.7f))
              .border(1.dp, palette.border, RoundedCornerShape(10.dp))
              .clickable { expanded = !expanded }
              .padding(horizontal = 10.dp, vertical = 8.dp)
  ) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      Icon(
          imageVector = if (expanded) Icons.Outlined.ExpandMore else Icons.Outlined.ChevronRight,
          contentDescription = null,
          tint = palette.muted,
          modifier = Modifier.size(16.dp),
      )
      Text(
          text = if (expanded) "Hide thinking" else "Thinking",
          style = MaterialTheme.typography.labelMedium,
          color = palette.muted,
      )
    }
    AnimatedVisibility(visible = expanded) {
      Text(
          text = part.text.trim(),
          style = MaterialTheme.typography.bodySmall.copy(fontStyle = FontStyle.Italic),
          color = palette.textDim,
          modifier = Modifier.padding(top = 6.dp),
      )
    }
  }
}

@Composable
private fun ToolExecutionCard(part: OpenCodeAssistantPart.ToolPart) {
  val palette = LocalOpencodePalette.current
  var expanded by remember(part.id) { mutableStateOf(false) }

  val accent =
      when (part.status) {
        ToolRunStatus.COMPLETED -> palette.green
        ToolRunStatus.ERROR -> palette.red
        ToolRunStatus.RUNNING, ToolRunStatus.STREAMING -> palette.accent
      }
  val icon =
      when (part.status) {
        ToolRunStatus.COMPLETED -> Icons.Outlined.CheckCircle
        ToolRunStatus.ERROR -> Icons.Outlined.ErrorOutline
        ToolRunStatus.RUNNING, ToolRunStatus.STREAMING -> Icons.Outlined.HourglassTop
      }
  val statusText =
      when (part.status) {
        ToolRunStatus.STREAMING -> "Preparing"
        ToolRunStatus.RUNNING -> "Running"
        ToolRunStatus.COMPLETED -> "Done"
        ToolRunStatus.ERROR -> "Failed"
      }

  Column(
      modifier =
          Modifier.fillMaxWidth()
              .testTag("tool_card_${part.id}")
              .clip(RoundedCornerShape(11.dp))
              .background(palette.codeBg)
              .border(1.dp, accent.copy(alpha = 0.28f), RoundedCornerShape(11.dp))
              .clickable { expanded = !expanded }
              .padding(10.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp),
  ) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
      Icon(
          imageVector = Icons.Outlined.Build,
          contentDescription = null,
          tint = accent,
          modifier = Modifier.size(14.dp),
      )
      Text(
          text = part.name,
          style = MonoPillStyle.copy(fontWeight = FontWeight.SemiBold),
          color = palette.text,
          modifier = Modifier.weight(1f),
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
      )
      Icon(
          imageVector = icon,
          contentDescription = statusText,
          tint = accent,
          modifier = Modifier.size(14.dp),
      )
      Text(
          text = statusText,
          style = MonoPillStyle,
          color = accent,
      )
    }

    if (part.inputSummary.isNotBlank()) {
      Text(
          text = part.inputSummary,
          style = CodeBlockStyle,
          color = palette.textDim,
          maxLines = if (expanded) 16 else 2,
          overflow = TextOverflow.Ellipsis,
      )
    }

    AnimatedVisibility(visible = expanded) {
      Column(
          modifier = Modifier.padding(top = 4.dp),
          verticalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        HorizontalDivider(color = palette.border)
        if (part.rawInputJson.isNotBlank()) {
          Text(text = "Input", style = MaterialTheme.typography.labelSmall, color = palette.accent)
          Text(
              text = part.rawInputJson.take(1_400),
              style = CodeBlockStyle,
              color = palette.textDim,
          )
        }
        if (part.outputSummary.isNotBlank()) {
          Text(text = "Output", style = MaterialTheme.typography.labelSmall, color = palette.green)
          Text(
              text = part.outputSummary.take(2_000),
              style = CodeBlockStyle,
              color = palette.textDim,
          )
        }
        if (!part.errorMessage.isNullOrBlank()) {
          Text(text = part.errorMessage, style = MonoPillStyle, color = palette.red)
        }
      }
    }
  }
}

@Composable
fun PermissionRequestCard(
    request: OpenCodePermissionRequest,
    onReply: (PermissionDecision) -> Unit,
    modifier: Modifier = Modifier,
) {
  val palette = LocalOpencodePalette.current
  Column(
      modifier =
          modifier
              .fillMaxWidth()
              .padding(horizontal = 14.dp, vertical = 6.dp)
              .clip(RoundedCornerShape(14.dp))
              .background(palette.surface2)
              .border(1.dp, palette.accent.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
              .padding(14.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Icon(
          imageVector = Icons.Outlined.GppMaybe,
          contentDescription = "Permission required",
          tint = palette.amber,
          modifier = Modifier.size(18.dp),
      )
      Text(
          text = "Allow OpenCode to run ${request.action}?",
          style = MaterialTheme.typography.titleSmall,
          color = palette.text,
      )
    }
    if (!request.message.isNullOrBlank()) {
      Text(
          text = request.message,
          style = MaterialTheme.typography.bodySmall,
          color = palette.textDim,
      )
    }
    if (request.resources.isNotEmpty()) {
      Text(
          text = request.resources.joinToString("\n"),
          style = CodeBlockStyle,
          color = palette.green,
          modifier =
              Modifier.fillMaxWidth()
                  .clip(RoundedCornerShape(8.dp))
                  .background(palette.codeBg)
                  .padding(horizontal = 10.dp, vertical = 8.dp),
      )
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      Surface(
          onClick = { onReply(PermissionDecision.ONCE) },
          color = palette.accent,
          shape = RoundedCornerShape(9.dp),
          modifier = Modifier.testTag("perm_allow_once_${request.id}"),
      ) {
        Text(
            text = "Allow once",
            style = MaterialTheme.typography.labelLarge,
            color = Color.White,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
        )
      }
      Surface(
          onClick = { onReply(PermissionDecision.ALWAYS) },
          color = palette.surface3,
          shape = RoundedCornerShape(9.dp),
          modifier =
              Modifier.testTag("perm_allow_always_${request.id}")
                  .border(1.dp, palette.borderStrong, RoundedCornerShape(9.dp)),
      ) {
        Text(
            text = "Always",
            style = MaterialTheme.typography.labelLarge,
            color = palette.text,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
        )
      }
      Surface(
          onClick = { onReply(PermissionDecision.REJECT) },
          color = palette.red.copy(alpha = 0.14f),
          shape = RoundedCornerShape(9.dp),
          modifier =
              Modifier.testTag("perm_reject_${request.id}")
                  .border(1.dp, palette.red.copy(alpha = 0.35f), RoundedCornerShape(9.dp)),
      ) {
        Text(
            text = "Decline",
            style = MaterialTheme.typography.labelLarge,
            color = palette.red,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
        )
      }
    }
  }
}

@Composable
fun WorkspaceDiffCard(
    diffs: List<OpenCodeFileDiff>,
    modifier: Modifier = Modifier,
) {
  if (diffs.isEmpty()) return
  val palette = LocalOpencodePalette.current
  var expanded by remember { mutableStateOf(false) }
  val added = remember(diffs) { diffs.sumOf { it.additions } }
  val removed = remember(diffs) { diffs.sumOf { it.deletions } }

  Column(
      modifier =
          modifier
              .fillMaxWidth()
              .padding(horizontal = 14.dp, vertical = 4.dp)
              .clip(RoundedCornerShape(12.dp))
              .background(palette.surface2)
              .border(1.dp, palette.border, RoundedCornerShape(12.dp))
              .clickable { expanded = !expanded }
              .padding(12.dp),
  ) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Icon(
          imageVector = Icons.Outlined.Description,
          contentDescription = "Workspace file diffs",
          tint = palette.accent,
          modifier = Modifier.size(16.dp),
      )
      Text(
          text = "${diffs.size} workspace file${if (diffs.size == 1) "" else "s"} modified",
          style = MaterialTheme.typography.titleSmall,
          color = palette.text,
          modifier = Modifier.weight(1f),
      )
      Text(text = "+$added", style = MonoPillStyle, color = palette.green)
      Text(text = "-$removed", style = MonoPillStyle, color = palette.red)
    }
    AnimatedVisibility(visible = expanded) {
      Column(
          modifier = Modifier.padding(top = 10.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        HorizontalDivider(color = palette.border)
        diffs.forEach { d ->
          Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
              Text(
                  text = d.file,
                  style = MonoPillStyle,
                  color = palette.text,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                  modifier = Modifier.weight(1f),
              )
              Text(
                  text = "+${d.additions} / -${d.deletions}",
                  style = MonoPillStyle,
                  color = palette.muted,
              )
            }
            if (d.diffText.isNotBlank()) {
              Text(
                  text = d.diffText.take(1_400),
                  style = CodeBlockStyle,
                  color = palette.textDim,
                  modifier = Modifier.horizontalScroll(rememberScrollState()),
              )
            }
          }
        }
      }
    }
  }
}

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
              .clip(RoundedCornerShape(12.dp))
              .background(palette.codeBg)
              .border(1.dp, palette.border, RoundedCornerShape(12.dp))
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
    HorizontalDivider(color = palette.border)
    Box(
        modifier =
            Modifier.fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 10.dp)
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
                    color = palette.green,
                    background = palette.green.copy(alpha = 0.10f),
                    fontSize = 12.5.sp,
                )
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

private fun formatClockTime(ts: Long): String {
  if (ts <= 0L) return ""
  return SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ts))
}
