package com.example.ui.logbook

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.GppMaybe
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.example.opencode.OpenCodePermissionRequest
import com.example.opencode.PermissionDecision
import com.example.ui.theme.CodeExcerptStyle
import com.example.ui.theme.LocalLogbookPalette
import kotlin.math.roundToInt

/**
 * Non-standard interaction #2: Swipeable Archival Permission Slip.
 * Drag right to approve once, drag left to decline, or use the direct plain-language buttons.
 */
@Composable
fun PermissionSlipCard(
    request: OpenCodePermissionRequest,
    onReply: (PermissionDecision) -> Unit,
    modifier: Modifier = Modifier,
) {
  val palette = LocalLogbookPalette.current
  val haptics = LocalHapticFeedback.current
  val thresholdPx = with(LocalDensity.current) { 96.dp.toPx() }

  var rawDragX by remember(request.id) { mutableFloatStateOf(0f) }
  val animatedOffsetX by
      animateFloatAsState(
          targetValue = rawDragX,
          animationSpec = spring(stiffness = 450f),
          label = "permission_slip_drag",
      )

  val underBackground =
      when {
        rawDragX > 24f -> palette.pineWash
        rawDragX < -24f -> palette.vermilionWash
        else -> palette.vellumDeep
      }

  Box(
      modifier =
          modifier
              .fillMaxWidth()
              .padding(horizontal = 16.dp, vertical = 6.dp)
              .background(underBackground, MaterialTheme.shapes.small)
              .border(1.dp, palette.brass.copy(alpha = 0.65f), MaterialTheme.shapes.small),
  ) {
    // Underlay swipe feedback hints
    Row(
        modifier = Modifier.fillMaxWidth().matchParentSize().padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
      Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        Icon(
            imageVector = Icons.Outlined.Check,
            contentDescription = null,
            tint = palette.pine,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = if (rawDragX >= thresholdPx) "Release to allow" else "Swipe right to allow",
            style = MaterialTheme.typography.labelMedium,
            color = palette.pine,
        )
      }
      Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        Text(
            text = if (rawDragX <= -thresholdPx) "Release to decline" else "Swipe left to decline",
            style = MaterialTheme.typography.labelMedium,
            color = palette.vermilion,
        )
        Icon(
            imageVector = Icons.Outlined.Close,
            contentDescription = null,
            tint = palette.vermilion,
            modifier = Modifier.size(18.dp),
        )
      }
    }

    // Foreground draggable slip
    Column(
        modifier =
            Modifier.fillMaxWidth()
                .offset { IntOffset(animatedOffsetX.roundToInt(), 0) }
                .background(palette.paperBright, MaterialTheme.shapes.small)
                .border(1.dp, palette.brass, MaterialTheme.shapes.small)
                .pointerInput(request.id) {
                  detectHorizontalDragGestures(
                      onHorizontalDrag = { _, dragAmount ->
                        rawDragX = (rawDragX + dragAmount).coerceIn(-thresholdPx * 1.45f, thresholdPx * 1.45f)
                      },
                      onDragCancel = { rawDragX = 0f },
                      onDragEnd = {
                        when {
                          rawDragX >= thresholdPx -> {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            rawDragX = 0f
                            onReply(PermissionDecision.ONCE)
                          }
                          rawDragX <= -thresholdPx -> {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            rawDragX = 0f
                            onReply(PermissionDecision.REJECT)
                          }
                          else -> rawDragX = 0f
                        }
                      },
                  )
                }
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
            tint = palette.brass,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = "Approval requested · ${request.action}",
            style = MaterialTheme.typography.titleSmall,
            color = palette.ink,
            modifier = Modifier.weight(1f),
        )
      }

      if (!request.message.isNullOrBlank()) {
        Text(
            text = request.message,
            style = MaterialTheme.typography.bodySmall,
            color = palette.inkMuted,
        )
      }

      if (request.resources.isNotEmpty()) {
        Text(
            text = request.resources.joinToString("\n"),
            style = CodeExcerptStyle,
            color = palette.ink,
            modifier =
                Modifier.fillMaxWidth()
                    .background(palette.vellum, MaterialTheme.shapes.extraSmall)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
        )
      }

      Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalAlignment = Alignment.CenterVertically,
      ) {
        Surface(
            onClick = { onReply(PermissionDecision.ONCE) },
            color = palette.pine,
            shape = MaterialTheme.shapes.small,
            modifier = Modifier.testTag("permission_allow_once_${request.id}"),
        ) {
          Text(
              text = "Allow once",
              style = MaterialTheme.typography.labelLarge,
              color = palette.paperBright,
              modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
          )
        }
        Surface(
            onClick = { onReply(PermissionDecision.ALWAYS) },
            color = palette.vellum,
            shape = MaterialTheme.shapes.small,
            modifier =
                Modifier.testTag("permission_allow_always_${request.id}")
                    .border(1.dp, palette.rule, MaterialTheme.shapes.small),
        ) {
          Text(
              text = "Always allow",
              style = MaterialTheme.typography.labelLarge,
              color = palette.ink,
              modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
          )
        }
        Surface(
            onClick = { onReply(PermissionDecision.REJECT) },
            color = palette.vermilionWash,
            shape = MaterialTheme.shapes.small,
            modifier =
                Modifier.testTag("permission_reject_${request.id}")
                    .border(1.dp, palette.vermilion.copy(alpha = 0.4f), MaterialTheme.shapes.small),
        ) {
          Text(
              text = "Decline",
              style = MaterialTheme.typography.labelLarge,
              color = palette.vermilion,
              modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
          )
        }
      }

      Text(
          text = "Tip: swipe slip right to allow once, or left to decline",
          style = MaterialTheme.typography.labelSmall,
          color = palette.inkFaded,
      )
    }
  }
}
