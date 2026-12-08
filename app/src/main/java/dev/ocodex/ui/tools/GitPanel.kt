package dev.ocodex.ui.tools

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ocodex.ui.GitPanelState
import dev.ocodex.ui.OpencodeXViewModel
import dev.ocodex.ui.theme.JetBrainsMonoFamily
import dev.ocodex.ui.theme.LocalOpencodePalette

@Composable
fun GitPanel(
    state: GitPanelState,
    viewModel: OpencodeXViewModel,
    onClose: () -> Unit,
) {
  val palette = LocalOpencodePalette.current
  ToolPanelScaffold(
      title = "Git",
      subtitle = if (state.branch.isBlank()) "workspace" else "branch ${state.branch}",
      onClose = onClose,
      headerActions = {
        IconButton(onClick = viewModel::refreshGitData, enabled = !state.loading) {
          Icon(Icons.Outlined.Refresh, contentDescription = "Refresh", tint = palette.textDim)
        }
      },
  ) {
    Column(
        modifier =
            Modifier.fillMaxSize()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(bottom = 24.dp),
    ) {
      if (state.loading) {
        Box(
            modifier = Modifier.fillMaxWidth().padding(vertical = 36.dp),
            contentAlignment = Alignment.Center,
        ) {
          CircularProgressIndicator(color = palette.accent, strokeWidth = 2.dp)
        }
        return@Column
      }

      if (state.error != null) {
        PanelNotice(text = state.error, color = palette.red)
      }

      if (!state.available) {
        PanelNotice(
            text =
                "git is not installed in the relocated engine prefix yet.\n" +
                    "Run one-time setup again (Settings → Set up & download) — the bootstrap includes git — " +
                    "or run `pkg install git` in the engine.",
            color = palette.amber,
        )
        return@Column
      }

      // ── Clone section ──
      SectionLabel("Clone a repository")
      Row(
          modifier =
              Modifier.fillMaxWidth()
                  .padding(horizontal = 14.dp)
                  .background(palette.surface2, RoundedCornerShape(10.dp))
                  .padding(horizontal = 12.dp),
          verticalAlignment = Alignment.CenterVertically,
      ) {
        BasicTextField(
            value = state.cloneUrl,
            onValueChange = viewModel::updateGitCloneUrl,
            singleLine = true,
            enabled = !state.cloneRunning,
            textStyle =
                TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 12.5.sp, color = palette.text),
            cursorBrush = SolidColor(palette.accent),
            decorationBox = { inner ->
              Box(modifier = Modifier.padding(vertical = 10.dp)) {
                if (state.cloneUrl.isEmpty()) {
                  Text(
                      "https://github.com/user/repo.git",
                      style =
                          TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 12.sp, color = palette.faint),
                  )
                }
                inner()
              }
            },
            modifier = Modifier.weight(1f),
        )
        if (state.cloneRunning) {
          CircularProgressIndicator(
              color = palette.accent,
              strokeWidth = 2.dp,
              modifier = Modifier.padding(start = 10.dp).size(16.dp),
          )
        } else {
          Text(
              text = "Clone",
              style =
                  TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 12.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
              color = palette.accent,
              modifier =
                  Modifier.clickable(enabled = state.cloneUrl.isNotBlank(), onClick = viewModel::cloneGitRepo)
                      .padding(start = 12.dp, top = 10.dp, bottom = 10.dp),
          )
        }
      }
      Text(
          text = "Clones into a new folder inside your workspace.",
          style = MonoCaptionStyle,
          color = palette.faint,
          modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
      )

      // ── Status section ──
      SectionLabel("Workspace status")
      Row(
          modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 2.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        StatusChip(
            label = if (state.branch.isBlank()) "no branch" else state.branch,
            color = palette.accent,
            softColor = palette.accentSoft,
        )
        StatusChip(
            label = if (state.dirtyCount == 0) "clean" else "$state.dirtyCount change${if (state.dirtyCount == 1) "" else "s"}",
            color = if (state.dirtyCount == 0) palette.green else palette.amber,
            softColor = if (state.dirtyCount == 0) palette.diffAddedBg else palette.amber.copy(alpha = 0.14f),
        )
        Spacer(Modifier.weight(1f))
      }
      if (state.statusRaw.isNotBlank() && state.dirtyCount > 0) {
        Column(
            modifier =
                Modifier.fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 8.dp)
                    .background(palette.codeBg, RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
          state.statusRaw.lines()
              .filter { it.isNotBlank() && !it.startsWith("## ") }
              .forEach { line ->
                Text(
                    text = line,
                    style =
                        TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 11.sp, lineHeight = 16.sp),
                    color = palette.textDim,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
              }
        }
      }

      // ── Commit section ──
      SectionLabel("Commit changes")
      Row(
          modifier =
              Modifier.fillMaxWidth()
                  .padding(horizontal = 14.dp)
                  .background(palette.surface2, RoundedCornerShape(10.dp))
                  .padding(horizontal = 12.dp),
          verticalAlignment = Alignment.CenterVertically,
      ) {
        BasicTextField(
            value = state.commitMessage,
            onValueChange = viewModel::updateCommitMessage,
            singleLine = true,
            enabled = !state.commitRunning,
            textStyle =
                TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 12.5.sp, color = palette.text),
            cursorBrush = SolidColor(palette.accent),
            decorationBox = { inner ->
              Box(modifier = Modifier.padding(vertical = 10.dp)) {
                if (state.commitMessage.isEmpty()) {
                  Text(
                      "What did you change?",
                      style =
                          TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 12.sp, color = palette.faint),
                  )
                }
                inner()
              }
            },
            modifier = Modifier.weight(1f),
        )
        if (state.commitRunning) {
          CircularProgressIndicator(
              color = palette.accent,
              strokeWidth = 2.dp,
              modifier = Modifier.padding(start = 10.dp).size(16.dp),
          )
        } else {
          Text(
              text = "Commit",
              style =
                  TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 12.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
              color = if (state.commitMessage.isNotBlank()) palette.accent else palette.faint,
              modifier =
                  Modifier.clickable(enabled = state.commitMessage.isNotBlank(), onClick = viewModel::commitGitChanges)
                      .padding(start = 12.dp, top = 10.dp, bottom = 10.dp),
          )
        }
      }
      Text(
          text = "Stages all workspace changes (git add -A) and commits them.",
          style = MonoCaptionStyle,
          color = palette.faint,
          modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
      )

      // ── Working diff ──
      SectionLabel("Working changes diff")
      Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp)) {
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = palette.toolSurface,
            border = androidx.compose.foundation.BorderStroke(1.dp, palette.border),
        ) {
          DiffLinesView(diffText = state.diffText, palette = palette)
        }
      }

      // ── Recent commits ──
      SectionLabel("Recent commits")
      if (state.commits.isEmpty()) {
        PanelNotice(text = "No commits yet in this workspace.", color = palette.muted)
      } else {
        Column(modifier = Modifier.padding(horizontal = 14.dp)) {
          state.commits.forEach { commit ->
            Row(
                modifier =
                    Modifier.fillMaxWidth()
                        .clickable { viewModel.showGitFileDiff(null) }
                        .padding(vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
              Text(
                  text = commit.hash.take(7),
                  style =
                      TextStyle(
                          fontFamily = JetBrainsMonoFamily,
                          fontSize = 11.5.sp,
                          color = palette.accentSecondary,
                      ),
              )
              Column(modifier = Modifier.weight(1f).padding(start = 10.dp)) {
                Text(
                    text = commit.subject,
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${commit.author} · ${relativeTime(commit.timestamp * 1000)}",
                    style = MonoCaptionStyle,
                    color = palette.faint,
                )
              }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun SectionLabel(text: String) {
  val palette = LocalOpencodePalette.current
  Text(
      text = text,
      style =
          TextStyle(
              fontFamily = JetBrainsMonoFamily,
              fontSize = 11.sp,
              fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
              letterSpacing = 1.2.sp,
          ),
      color = palette.muted,
      modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
  )
}

@Composable
private fun StatusChip(label: String, color: androidx.compose.ui.graphics.Color, softColor: androidx.compose.ui.graphics.Color) {
  val palette = LocalOpencodePalette.current
  Box(
      modifier =
          Modifier.background(softColor, RoundedCornerShape(20.dp))
              .border(1.dp, color.copy(alpha = 0.35f), RoundedCornerShape(20.dp))
              .padding(horizontal = 10.dp, vertical = 4.dp),
  ) {
    Text(
        text = label,
        style =
            TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 11.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium),
        color = color,
    )
  }
}

@Composable
private fun PanelNotice(text: String, color: androidx.compose.ui.graphics.Color) {
  val palette = LocalOpencodePalette.current
  Text(
      text = text,
      style = MaterialTheme.typography.bodySmall,
      color = color,
      modifier =
          Modifier.fillMaxWidth()
              .padding(horizontal = 14.dp, vertical = 8.dp)
              .background(color.copy(alpha = 0.10f), RoundedCornerShape(10.dp))
              .padding(12.dp),
  )
}

private fun relativeTime(ms: Long): String {
  val diff = System.currentTimeMillis() - ms
  val minutes = diff / 60_000
  return when {
    minutes < 1 -> "just now"
    minutes < 60 -> "$minutes min ago"
    minutes < 60 * 24 -> "${minutes / 60} h ago"
    minutes < 60 * 24 * 30 -> "${minutes / (60 * 24)} d ago"
    else -> "${minutes / (60 * 24 * 30)} mo ago"
  }
}
