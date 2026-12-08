package dev.ocodex.ui.tools

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ocodex.ui.theme.JetBrainsMonoFamily
import dev.ocodex.ui.theme.LocalOpencodePalette
import dev.ocodex.ui.theme.OpencodePalette

val MonoCaptionStyle =
    TextStyle(
        fontFamily = JetBrainsMonoFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
    )

/**
 * Full-height slideover dock used by the Files and Git tool panels.
 * Slides in from the end edge with a scrim; the chat stays mounted behind it.
 */
@Composable
fun ToolPanelScaffold(
    title: String,
    subtitle: String?,
    onClose: () -> Unit,
    headerActions: @Composable () -> Unit = {},
    content: @Composable () -> Unit,
) {
  val palette = LocalOpencodePalette.current
  Surface(
      modifier = Modifier.fillMaxHeight().fillMaxWidth(0.94f),
      color = palette.bg,
      shape = RoundedCornerShape(topStart = 18.dp, bottomStart = 18.dp),
  ) {
    Column(
        modifier =
            Modifier.fillMaxSize()
                .background(palette.bg)
                .statusBarsPadding()
                .navigationBarsPadding(),
    ) {
      Row(
          modifier = Modifier.fillMaxWidth().height(60.dp).padding(horizontal = 6.dp),
          verticalAlignment = Alignment.CenterVertically,
      ) {
        Box(
            modifier =
                Modifier.padding(start = 10.dp)
                    .size(10.dp)
                    .background(palette.accent, CircleShape),
        )
        Column(modifier = Modifier.weight(1f).padding(start = 10.dp)) {
          Text(
              text = title,
              style = MaterialTheme.typography.titleMedium,
              color = palette.text,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
          )
          if (!subtitle.isNullOrBlank()) {
            Text(
                text = subtitle,
                style = MonoCaptionStyle,
                color = palette.muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
          }
        }
        headerActions()
        IconButton(onClick = onClose) {
          Icon(
              imageVector = Icons.Filled.Close,
              contentDescription = "Close panel",
              tint = palette.textDim,
          )
        }
      }

      Box(
          modifier =
              Modifier.fillMaxWidth()
                  .height(1.dp)
                  .background(palette.border),
      )

      Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
        content()
      }
    }
  }
}

/** Renders a unified `git diff` text with added/removed line coloring. */
@Composable
fun DiffLinesView(
    diffText: String,
    palette: OpencodePalette,
    modifier: Modifier = Modifier,
    maxCollapsedLines: Int = 16,
) {
  if (diffText.isBlank()) {
    Text(
        text = "No working changes — the workspace tree is clean.",
        style = MaterialTheme.typography.bodySmall,
        color = palette.muted,
        modifier = modifier.padding(horizontal = 14.dp, vertical = 10.dp),
    )
    return
  }
  val lines = diffText.lines()
  val canCollapse = lines.size > maxCollapsedLines
  var expanded by rememberSaveable { mutableStateOf(false) }
  val visible = if (expanded || !canCollapse) lines else lines.take(maxCollapsedLines)

  Column(modifier = modifier.fillMaxWidth()) {
    Column(
        modifier =
            Modifier.fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .background(palette.codeBg),
    ) {
      visible.forEachIndexed { idx, line ->
        val (bg, fg) =
            when {
              line.startsWith("+++") || line.startsWith("---") || line.startsWith("diff --git") ->
                  Pair(Color.Transparent, palette.gutterText)
              line.startsWith("@@") -> Pair(palette.accentSoft, palette.accentSecondary)
              line.startsWith("+") -> Pair(palette.diffAddedBg, palette.diffAddedText)
              line.startsWith("-") -> Pair(palette.diffRemovedBg, palette.diffRemovedText)
              else -> Pair(Color.Transparent, palette.textDim)
            }
        Text(
            text = line.ifBlank { " " },
            style =
                TextStyle(
                    fontFamily = JetBrainsMonoFamily,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                ),
            color = fg,
            modifier =
                Modifier.fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .background(bg)
                    .padding(horizontal = 10.dp),
        )
        if (idx == visible.lastIndex) {
          Box(Modifier.height(2.dp))
        }
      }
    }
    if (canCollapse) {
      Text(
          text = if (expanded) "Collapse diff" else "Show all ${lines.size} lines",
          style = MonoCaptionStyle,
          color = palette.accent,
          modifier =
              Modifier.fillMaxWidth()
                  .clickable { expanded = !expanded }
                  .padding(horizontal = 14.dp, vertical = 8.dp),
      )
    }
  }
}

/** Keeps a max width for panel content on tablets without affecting phones. */
@Composable
fun PanelContentWidth(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
  Box(modifier = modifier.fillMaxSize().width(720.dp), contentAlignment = Alignment.TopCenter) {
    content()
  }
}
