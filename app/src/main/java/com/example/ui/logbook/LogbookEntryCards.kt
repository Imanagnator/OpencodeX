package com.example.ui.logbook

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.HourglassTop
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.opencode.OpenCodeAssistantPart
import com.example.opencode.OpenCodeFileDiff
import com.example.opencode.OpenCodeMessage
import com.example.opencode.ToolRunStatus
import com.example.ui.theme.CodeExcerptStyle
import com.example.ui.theme.LocalLogbookPalette
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

val MarginColumnWidth: Dp = 56.dp

/**
 * Signature visual detail: draws the continuous double-ink vertical margin rule
 * down the entire scrolling logbook canvas, mimicking a bound ship's ledger.
 */
fun Modifier.drawLogbookMarginRule(
    brassRuleColor: Color,
    vermilionAccentColor: Color,
    marginWidth: Dp = MarginColumnWidth,
): Modifier =
    drawBehind {
      val xPrimary = marginWidth.toPx()
      val xSecondary = xPrimary + 3.dp.toPx()
      drawLine(
          color = brassRuleColor.copy(alpha = 0.55f),
          start = Offset(xPrimary, 0f),
          end = Offset(xPrimary, size.height),
          strokeWidth = 1.dp.toPx(),
      )
      drawLine(
          color = vermilionAccentColor.copy(alpha = 0.28f),
          start = Offset(xSecondary, 0f),
          end = Offset(xSecondary, size.height),
          strokeWidth = 0.6.dp.toPx(),
      )
    }

@Composable
fun LogbookMessageRow(
    message: OpenCodeMessage,
    modifier: Modifier = Modifier,
) {
  val palette = LocalLogbookPalette.current
  val timeLabel = remember(message.createdAtMs) { formatWatchTime(message.createdAtMs) }

  Column(modifier = modifier.fillMaxWidth()) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 14.dp),
        verticalAlignment = Alignment.Top,
    ) {
      // Left archival margin column: watch timestamp + subtle wax/ink mark
      Column(
          modifier = Modifier.width(MarginColumnWidth).padding(top = 2.dp, end = 8.dp),
          horizontalAlignment = Alignment.End,
      ) {
        Text(
            text = timeLabel,
            style = MaterialTheme.typography.labelSmall,
            color = palette.inkFaded,
        )
        Spacer(modifier = Modifier.height(6.dp))
        val dotColor =
            when (message) {
              is OpenCodeMessage.UserMessage -> palette.brass
              is OpenCodeMessage.AssistantMessage -> palette.pine
              is OpenCodeMessage.LedgerNote -> palette.inkFaded
            }
        Box(
            modifier =
                Modifier.size(7.dp).background(color = dotColor, shape = CircleShape)
        )
      }

      Spacer(modifier = Modifier.width(14.dp))

      // Right folio body column
      Column(
          modifier = Modifier.weight(1f).padding(end = 16.dp),
          verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        when (message) {
          is OpenCodeMessage.UserMessage -> {
            Text(
                text = "Your entry",
                style = MaterialTheme.typography.labelMedium,
                color = palette.brass,
            )
            Text(
                text = message.text,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Normal),
                color = palette.ink,
            )
          }

          is OpenCodeMessage.AssistantMessage -> {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Text(
                  text = "OpenCode",
                  style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                  color = palette.pine,
              )
              val subtitle =
                  buildList {
                        add(message.agentId.replaceFirstChar { it.uppercase() })
                        message.modelRef?.id?.let { add(it) }
                      }
                      .joinToString(" · ")
              Text(
                  text = subtitle,
                  style = MaterialTheme.typography.labelSmall,
                  color = palette.inkFaded,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
              )
            }

            if (message.parts.isEmpty() && message.errorMessage == null) {
              Text(
                  text = "Charting response…",
                  style = MaterialTheme.typography.bodyMedium.copy(fontStyle = FontStyle.Italic),
                  color = palette.inkMuted,
              )
            }

            message.parts.forEach { part ->
              when (part) {
                is OpenCodeAssistantPart.ReasoningPart -> {
                  ReasoningMarginaliaBlock(part = part)
                }
                is OpenCodeAssistantPart.TextPart -> {
                  AssistantProseBlock(text = part.text)
                }
                is OpenCodeAssistantPart.ToolPart -> {
                  ToolManeuverSlip(part = part)
                }
              }
            }

            if (!message.errorMessage.isNullOrBlank()) {
              Surface(
                  color = palette.vermilionWash,
                  shape = MaterialTheme.shapes.small,
                  modifier =
                      Modifier.fillMaxWidth()
                          .border(1.dp, palette.vermilion.copy(alpha = 0.45f), MaterialTheme.shapes.small),
              ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                  Icon(
                      imageVector = Icons.Outlined.ErrorOutline,
                      contentDescription = "Error",
                      tint = palette.vermilion,
                      modifier = Modifier.size(18.dp),
                  )
                  Text(
                      text = message.errorMessage,
                      style = MaterialTheme.typography.bodySmall,
                      color = palette.ink,
                  )
                }
              }
            }
          }

          is OpenCodeMessage.LedgerNote -> {
            Text(
                text = message.summary,
                style = MaterialTheme.typography.bodySmall.copy(fontStyle = FontStyle.Italic),
                color = palette.inkMuted,
            )
          }
        }
      }
    }

    HorizontalDivider(
        modifier = Modifier.padding(start = MarginColumnWidth + 14.dp, end = 16.dp),
        thickness = 0.75.dp,
        color = palette.ruleSubtle,
    )
  }
}

@Composable
private fun ReasoningMarginaliaBlock(part: OpenCodeAssistantPart.ReasoningPart) {
  val palette = LocalLogbookPalette.current
  var expanded by remember(part.ordinal) { mutableStateOf(false) }

  Column(
      modifier =
          Modifier.fillMaxWidth()
              .background(palette.vellum.copy(alpha = 0.55f), MaterialTheme.shapes.small)
              .border(0.75.dp, palette.ruleSubtle, MaterialTheme.shapes.small)
              .clickable { expanded = !expanded }
              .padding(horizontal = 10.dp, vertical = 8.dp)
  ) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      Icon(
          imageVector = if (expanded) Icons.Outlined.ExpandMore else Icons.Outlined.ChevronRight,
          contentDescription = if (expanded) "Collapse reasoning" else "Expand reasoning",
          tint = palette.inkFaded,
          modifier = Modifier.size(16.dp),
      )
      Text(
          text = if (expanded) "Hide working notes" else "Working notes",
          style = MaterialTheme.typography.labelSmall,
          color = palette.inkMuted,
      )
    }
    AnimatedVisibility(visible = expanded) {
      Text(
          text = part.text.trim(),
          style = MaterialTheme.typography.bodySmall.copy(fontStyle = FontStyle.Italic),
          color = palette.inkMuted,
          modifier = Modifier.padding(top = 6.dp),
      )
    }
  }
}

@Composable
private fun AssistantProseBlock(text: String) {
  val palette = LocalLogbookPalette.current
  // Split fenced ```code``` blocks from warm archival prose cleanly
  val segments = remember(text) { splitMarkdownFences(text) }
  Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    segments.forEach { seg ->
      if (seg.isCode) {
        Column(
            modifier =
                Modifier.fillMaxWidth()
                    .background(palette.vellum, MaterialTheme.shapes.small)
                    .border(1.dp, palette.rule, MaterialTheme.shapes.small)
                    .padding(10.dp)
        ) {
          if (seg.language.isNotBlank()) {
            Text(
                text = seg.language,
                style = MaterialTheme.typography.labelSmall,
                color = palette.brass,
                modifier = Modifier.padding(bottom = 4.dp),
            )
          }
          Text(
              text = seg.content,
              style = CodeExcerptStyle,
              color = palette.ink,
          )
        }
      } else if (seg.content.isNotBlank()) {
        Text(
            text = seg.content.trim(),
            style = MaterialTheme.typography.bodyLarge,
            color = palette.ink,
        )
      }
    }
  }
}

/**
 * Non-standard interaction #3: Long-press any tool entry to reveal full raw JSON arguments
 * and complete tool output inline with tactile haptic feedback.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ToolManeuverSlip(part: OpenCodeAssistantPart.ToolPart) {
  val palette = LocalLogbookPalette.current
  val haptics = LocalHapticFeedback.current
  var showRawInspection by remember(part.id) { mutableStateOf(false) }

  val accent =
      when (part.status) {
        ToolRunStatus.COMPLETED -> palette.pine
        ToolRunStatus.ERROR -> palette.vermilion
        ToolRunStatus.RUNNING, ToolRunStatus.STREAMING -> palette.brass
      }
  val statusLabel =
      when (part.status) {
        ToolRunStatus.STREAMING -> "Preparing"
        ToolRunStatus.RUNNING -> "Running"
        ToolRunStatus.COMPLETED -> "Done"
        ToolRunStatus.ERROR -> "Failed"
      }
  val statusIcon =
      when (part.status) {
        ToolRunStatus.COMPLETED -> Icons.Outlined.CheckCircle
        ToolRunStatus.ERROR -> Icons.Outlined.ErrorOutline
        ToolRunStatus.RUNNING, ToolRunStatus.STREAMING -> Icons.Outlined.HourglassTop
      }

  Column(
      modifier =
          Modifier.fillMaxWidth()
              .testTag("tool_slip_${part.id}")
              .background(palette.paperBright, MaterialTheme.shapes.small)
              .border(1.dp, accent.copy(alpha = 0.45f), MaterialTheme.shapes.small)
              .combinedClickable(
                  onClick = { showRawInspection = !showRawInspection },
                  onLongClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    showRawInspection = !showRawInspection
                  },
              )
              .padding(horizontal = 12.dp, vertical = 10.dp),
  ) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Icon(
          imageVector = Icons.Outlined.Build,
          contentDescription = null,
          tint = accent,
          modifier = Modifier.size(16.dp),
      )
      Text(
          text = part.name,
          style = MaterialTheme.typography.titleSmall,
          color = palette.ink,
          modifier = Modifier.weight(1f),
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
      )
      Icon(
          imageVector = statusIcon,
          contentDescription = statusLabel,
          tint = accent,
          modifier = Modifier.size(15.dp),
      )
      Text(
          text = statusLabel,
          style = MaterialTheme.typography.labelSmall,
          color = accent,
      )
    }

    if (part.inputSummary.isNotBlank()) {
      Text(
          text = part.inputSummary,
          style = CodeExcerptStyle,
          color = palette.inkMuted,
          maxLines = if (showRawInspection) 20 else 2,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.padding(top = 6.dp),
      )
    }

    if (!showRawInspection && (part.rawInputJson.isNotBlank() || part.outputSummary.isNotBlank())) {
      Text(
          text = "Hold or tap to inspect details",
          style = MaterialTheme.typography.labelSmall,
          color = palette.inkFaded,
          modifier = Modifier.padding(top = 4.dp),
      )
    }

    AnimatedVisibility(visible = showRawInspection) {
      Column(
          modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        HorizontalDivider(thickness = 0.75.dp, color = palette.ruleSubtle)
        if (part.rawInputJson.isNotBlank()) {
          Text(
              text = "Parameters",
              style = MaterialTheme.typography.labelSmall,
              color = palette.brass,
          )
          Text(
              text = part.rawInputJson.take(1_600),
              style = CodeExcerptStyle,
              color = palette.ink,
          )
        }
        if (part.outputSummary.isNotBlank()) {
          Text(
              text = "Output",
              style = MaterialTheme.typography.labelSmall,
              color = palette.pine,
          )
          Text(
              text = part.outputSummary.take(2_400),
              style = CodeExcerptStyle,
              color = palette.inkMuted,
          )
        }
        if (!part.errorMessage.isNullOrBlank()) {
          Text(
              text = part.errorMessage,
              style = MaterialTheme.typography.bodySmall,
              color = palette.vermilion,
          )
        }
      }
    }
  }
}

@Composable
fun SessionDiffSummaryStrip(
    diffs: List<OpenCodeFileDiff>,
    modifier: Modifier = Modifier,
) {
  if (diffs.isEmpty()) return
  val palette = LocalLogbookPalette.current
  var expanded by remember { mutableStateOf(false) }
  val totalAdd = remember(diffs) { diffs.sumOf { it.additions } }
  val totalDel = remember(diffs) { diffs.sumOf { it.deletions } }

  Column(
      modifier =
          modifier
              .fillMaxWidth()
              .padding(start = MarginColumnWidth + 14.dp, end = 16.dp, top = 8.dp, bottom = 12.dp)
              .background(palette.vellum, MaterialTheme.shapes.small)
              .border(1.dp, palette.rule, MaterialTheme.shapes.small)
              .clickable { expanded = !expanded }
              .padding(12.dp),
  ) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Icon(
          imageVector = Icons.Outlined.Description,
          contentDescription = "Changed files",
          tint = palette.brass,
          modifier = Modifier.size(18.dp),
      )
      Text(
          text = "${diffs.size} file${if (diffs.size == 1) "" else "s"} altered in workspace",
          style = MaterialTheme.typography.titleSmall,
          color = palette.ink,
          modifier = Modifier.weight(1f),
      )
      Text(
          text = "+$totalAdd  -$totalDel",
          style = CodeExcerptStyle,
          color = palette.pine,
      )
    }

    AnimatedVisibility(visible = expanded) {
      Column(
          modifier = Modifier.padding(top = 10.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        HorizontalDivider(color = palette.ruleSubtle)
        diffs.forEach { diff ->
          Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
              Text(
                  text = diff.file,
                  style = CodeExcerptStyle,
                  color = palette.ink,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                  modifier = Modifier.weight(1f),
              )
              Text(
                  text = "+${diff.additions} / -${diff.deletions}",
                  style = MaterialTheme.typography.labelSmall,
                  color = palette.inkMuted,
              )
            }
            if (diff.diffText.isNotBlank()) {
              Text(
                  text = diff.diffText.take(1_200),
                  style = CodeExcerptStyle,
                  color = palette.inkMuted,
              )
            }
          }
        }
      }
    }
  }
}

/**
 * Signature detail #2: Hand-drafted archival compass rose empty state on the blank ledger.
 */
@Composable
fun LogbookEmptyChartState(
    isServerConnected: Boolean,
    activeWorkspaceName: String,
    activeModelLabel: String,
    isFreeModel: Boolean,
    engineStatusLine: String,
    onStartEngine: () -> Unit,
    onOpenEngineRoom: () -> Unit,
    onPickPrompt: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
  val palette = LocalLogbookPalette.current

  Column(
      modifier =
          modifier
              .fillMaxWidth()
              .padding(start = MarginColumnWidth + 16.dp, end = 20.dp, top = 28.dp, bottom = 32.dp),
      verticalArrangement = Arrangement.spacedBy(16.dp),
  ) {
    // Hand-drawn Compass Rose Emblem
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
      CompassRoseArtwork(
          brassColor = palette.brass,
          inkColor = palette.ink,
          pineColor = palette.pine,
          modifier = Modifier.size(64.dp),
      )
      Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(
            text = "Fresh watch log",
            style = MaterialTheme.typography.headlineSmall,
            color = palette.ink,
        )
        Text(
            text = "Workspace: $activeWorkspaceName",
            style = MaterialTheme.typography.bodySmall,
            color = palette.inkMuted,
        )
      }
    }

    HorizontalDivider(color = palette.rule)

    if (isServerConnected) {
      Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text =
                if (isFreeModel) {
                  "OpenCode is ready on this phone using $activeModelLabel (Free — no login needed)."
                } else {
                  "OpenCode is ready on this phone using $activeModelLabel."
                },
            style = MaterialTheme.typography.bodyMedium,
            color = palette.ink,
        )
        Text(
            text =
                "Write any coding task below, or drag the brass bar at the top downward to switch Build/Plan mode and models.",
            style = MaterialTheme.typography.bodySmall,
            color = palette.inkMuted,
        )
      }

      val suggestions =
          listOf(
              "Inspect the files in this workspace and explain the project layout.",
              "Create a clean Kotlin utility script with unit tests in this workspace.",
              "Initialize a git repository here and draft a concise README.",
          )
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "Suggested opening entries",
            style = MaterialTheme.typography.labelMedium,
            color = palette.brass,
        )
        suggestions.forEachIndexed { idx, prompt ->
          Row(
              modifier =
                  Modifier.fillMaxWidth()
                      .testTag("starter_prompt_$idx")
                      .background(palette.paperBright, MaterialTheme.shapes.small)
                      .border(1.dp, palette.rule, MaterialTheme.shapes.small)
                      .clickable { onPickPrompt(prompt) }
                      .padding(horizontal = 12.dp, vertical = 12.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            Text(
                text = prompt,
                style = MaterialTheme.typography.bodyMedium,
                color = palette.ink,
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = Icons.Outlined.ChevronRight,
                contentDescription = "Use prompt",
                tint = palette.brass,
                modifier = Modifier.size(18.dp),
            )
          }
        }
      }
    } else {
      Column(
          modifier =
              Modifier.fillMaxWidth()
                  .background(palette.vellum, MaterialTheme.shapes.small)
                  .border(1.dp, palette.brass.copy(alpha = 0.55f), MaterialTheme.shapes.small)
                  .padding(14.dp),
          verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Text(
            text = "Local OpenCode engine",
            style = MaterialTheme.typography.titleMedium,
            color = palette.ink,
        )
        Text(
            text = engineStatusLine,
            style = MaterialTheme.typography.bodyMedium,
            color = palette.inkMuted,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
          Surface(
              onClick = onStartEngine,
              color = palette.pine,
              shape = MaterialTheme.shapes.small,
              modifier = Modifier.testTag("empty_start_engine_button"),
          ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              Icon(
                  imageVector = Icons.Outlined.PlayArrow,
                  contentDescription = null,
                  tint = palette.paperBright,
                  modifier = Modifier.size(18.dp),
              )
              Text(
                  text = "Start local engine",
                  style = MaterialTheme.typography.labelLarge,
                  color = palette.paperBright,
              )
            }
          }

          Surface(
              onClick = onOpenEngineRoom,
              color = palette.paperBright,
              shape = MaterialTheme.shapes.small,
              modifier =
                  Modifier.testTag("empty_engine_room_button")
                      .border(1.dp, palette.rule, MaterialTheme.shapes.small),
          ) {
            Text(
                text = "Engine room",
                style = MaterialTheme.typography.labelLarge,
                color = palette.ink,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            )
          }
        }
      }
    }
  }
}

@Composable
private fun CompassRoseArtwork(
    brassColor: Color,
    inkColor: Color,
    pineColor: Color,
    modifier: Modifier = Modifier,
) {
  Canvas(modifier = modifier) {
    val cx = size.width / 2f
    val cy = size.height / 2f
    val rOuter = size.minDimension * 0.44f
    val rInner = size.minDimension * 0.14f

    // Outer calibrated ring
    drawCircle(
        color = brassColor.copy(alpha = 0.65f),
        radius = rOuter * 0.78f,
        center = Offset(cx, cy),
        style = Stroke(width = 1.2.dp.toPx()),
    )
    drawCircle(
        color = inkColor.copy(alpha = 0.25f),
        radius = rOuter * 0.62f,
        center = Offset(cx, cy),
        style = Stroke(width = 0.8.dp.toPx()),
    )

    // Four cardinal compass needles
    val cardinals = listOf(0.0, 90.0, 180.0, 270.0)
    cardinals.forEach { deg ->
      val rad = Math.toRadians(deg - 90.0)
      val tip = Offset(cx + (rOuter * cos(rad)).toFloat(), cy + (rOuter * sin(rad)).toFloat())
      val leftRad = Math.toRadians(deg - 90.0 - 90.0)
      val rightRad = Math.toRadians(deg - 90.0 + 90.0)
      val left = Offset(cx + (rInner * cos(leftRad)).toFloat(), cy + (rInner * sin(leftRad)).toFloat())
      val right = Offset(cx + (rInner * cos(rightRad)).toFloat(), cy + (rInner * sin(rightRad)).toFloat())

      val star =
          Path().apply {
            moveTo(tip.x, tip.y)
            lineTo(left.x, left.y)
            lineTo(cx, cy)
            lineTo(right.x, right.y)
            close()
          }
      drawPath(
          path = star,
          color = if (deg == 0.0) pineColor else brassColor,
          style = Stroke(width = 1.4.dp.toPx(), cap = StrokeCap.Square),
      )
    }

    // Center hub
    drawCircle(
        color = inkColor,
        radius = 3.dp.toPx(),
        center = Offset(cx, cy),
    )
  }
}

private data class ProseSegment(
    val content: String,
    val isCode: Boolean,
    val language: String = "",
)

private fun splitMarkdownFences(raw: String): List<ProseSegment> {
  val result = mutableListOf<ProseSegment>()
  val lines = raw.lines()
  val buf = StringBuilder()
  var inCode = false
  var lang = ""

  for (line in lines) {
    val trimmed = line.trimStart()
    if (trimmed.startsWith("```")) {
      if (!inCode) {
        if (buf.isNotEmpty()) {
          result += ProseSegment(buf.toString(), isCode = false)
          buf.setLength(0)
        }
        inCode = true
        lang = trimmed.removePrefix("```").trim()
      } else {
        result += ProseSegment(buf.toString().trimEnd(), isCode = true, language = lang)
        buf.setLength(0)
        inCode = false
        lang = ""
      }
    } else {
      if (buf.isNotEmpty()) buf.append('\n')
      buf.append(line)
    }
  }
  if (buf.isNotEmpty()) {
    result += ProseSegment(buf.toString(), isCode = inCode, language = lang)
  }
  return result
}

private fun formatWatchTime(timestampMs: Long): String {
  if (timestampMs <= 0L) return "--:--"
  return SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(timestampMs))
}
