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
import androidx.compose.material.icons.automirrored.outlined.CallSplit
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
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
import dev.ocodex.ui.GitFileStatus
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
  var discardTarget by rememberSaveable { mutableStateOf<GitFileStatus?>(null) }
  discardTarget?.let { target ->
    AlertDialog(
        onDismissRequest = { discardTarget = null },
        title = { Text("Discard changes?") },
        text = {
          Text(
              if (target.untracked)
                  "\"${target.path}\" is untracked — discarding deletes the file from disk."
              else "Working-tree changes to \"${target.path}\" are restored to the last staged state.",
          )
        },
        confirmButton = {
          TextButton(onClick = {
            val t = discardTarget
            discardTarget = null
            if (t != null) viewModel.discardGitFiles(listOf(t.path))
          }) { Text("Discard", color = palette.red) }
        },
        dismissButton = { TextButton(onClick = { discardTarget = null }) { Text("Keep") } },
    )
  }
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
                    .padding(horizontal = 6.dp, vertical = 6.dp),
        ) {
          state.files.forEach { file ->
            GitFileRow(
                file = file,
                palette = palette,
                busy = state.fileOpRunning,
                onStage = { viewModel.stageGitFiles(listOf(file.path), unstage = false) },
                onUnstage = { viewModel.stageGitFiles(listOf(file.path), unstage = true) },
                onDiscard = { discardTarget = file },
                onOpenDiff = { viewModel.showGitFileDiff(file.path) },
            )
          }
        }
      }

      // ── Branches ──
      SectionLabel("Branches")
      if (state.branches.isEmpty()) {
        Text(
            text = "No local branches yet (a commit creates the first one).",
            style = MonoCaptionStyle,
            color = palette.faint,
            modifier = Modifier.padding(horizontal = 14.dp),
        )
      } else {
        Column(modifier = Modifier.padding(horizontal = 14.dp)) {
          state.branches.forEach { branch ->
            Row(
                modifier =
                    Modifier.fillMaxWidth()
                        .clickable(enabled = !state.branchOpRunning && !branch.current) {
                          viewModel.switchGitBranch(branch.name)
                        }
                        .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
              Icon(
                  Icons.AutoMirrored.Outlined.CallSplit,
                  contentDescription = "Branch ${branch.name}",
                  tint = if (branch.current) palette.accent else palette.faint,
                  modifier = Modifier.size(14.dp),
              )
              Column(modifier = Modifier.weight(1f).padding(start = 10.dp)) {
                Text(
                    text = branch.name + if (branch.current) "  (current)" else "",
                    style =
                        TextStyle(
                            fontFamily = JetBrainsMonoFamily,
                            fontSize = 12.sp,
                            fontWeight = if (branch.current) androidx.compose.ui.text.font.FontWeight.SemiBold else androidx.compose.ui.text.font.FontWeight.Normal,
                        ),
                    color = if (branch.current) palette.accent else palette.textDim,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (branch.upstream.isNotBlank()) {
                  Text(
                      text = "upstream ${branch.upstream}",
                      style = MonoCaptionStyle,
                      color = palette.faint,
                      maxLines = 1,
                      overflow = TextOverflow.Ellipsis,
                  )
                }
              }
              if (state.branchOpRunning && branch.current) {
                CircularProgressIndicator(
                    color = palette.accent,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(14.dp),
                )
              }
            }
          }
        }
      }
      Row(
          modifier =
              Modifier.fillMaxWidth()
                  .padding(horizontal = 14.dp)
                  .background(palette.surface2, RoundedCornerShape(10.dp))
                  .padding(horizontal = 12.dp),
          verticalAlignment = Alignment.CenterVertically,
      ) {
        BasicTextField(
            value = state.newBranchName,
            onValueChange = viewModel::updateNewBranchName,
            singleLine = true,
            enabled = !state.branchOpRunning,
            textStyle =
                TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 12.5.sp, color = palette.text),
            cursorBrush = SolidColor(palette.accent),
            decorationBox = { inner ->
              Box(modifier = Modifier.padding(vertical = 10.dp)) {
                if (state.newBranchName.isEmpty()) {
                  Text(
                      "new branch name",
                      style =
                          TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 12.sp, color = palette.faint),
                  )
                }
                inner()
              }
            },
            modifier = Modifier.weight(1f),
        )
        if (state.branchOpRunning) {
          CircularProgressIndicator(
              color = palette.accent,
              strokeWidth = 2.dp,
              modifier = Modifier.padding(start = 10.dp).size(16.dp),
          )
        } else {
          Text(
              text = "Create",
              style =
                  TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 12.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
              color = if (state.newBranchName.isNotBlank()) palette.accent else palette.faint,
              modifier =
                  Modifier.clickable(enabled = state.newBranchName.isNotBlank(), onClick = viewModel::createGitBranch)
                      .padding(start = 12.dp, top = 10.dp, bottom = 10.dp),
          )
        }
      }

      // ── Sync (pull / push) ──
      SectionLabel("Sync with remote")
      Row(
          modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        SyncButton(
            label = "Pull",
            icon = Icons.Outlined.CloudDownload,
            enabled = !state.syncRunning && state.branch.isNotBlank(),
            running = state.syncRunning,
            palette = palette,
            onClick = viewModel::pullGit,
        )
        SyncButton(
            label = "Push",
            icon = Icons.Outlined.CloudUpload,
            enabled = !state.syncRunning && state.branch.isNotBlank(),
            running = state.syncRunning,
            palette = palette,
            onClick = viewModel::pushGit,
        )
      }
      Text(
          text =
              "Pull fast-forwards only (no surprise merges). Push uses your remote's " +
                  "configured credentials — HTTPS remotes need them embedded, SSH needs a key.",
          style = MonoCaptionStyle,
          color = palette.faint,
          modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
      )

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

/** v4.6.0: one changed file with stage / unstage / discard actions. */
@Composable
private fun GitFileRow(
    file: GitFileStatus,
    palette: dev.ocodex.ui.theme.OpencodePalette,
    busy: Boolean,
    onStage: () -> Unit,
    onUnstage: () -> Unit,
    onDiscard: () -> Unit,
    onOpenDiff: () -> Unit,
) {
  Row(
      modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
      verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(
        text = "${file.indexState}${file.workState}",
        style =
            TextStyle(
                fontFamily = JetBrainsMonoFamily,
                fontSize = 11.sp,
                fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
            ),
        color =
            when {
              file.untracked -> palette.amber
              file.staged -> palette.green
              else -> palette.accentSecondary
            },
        modifier = Modifier.padding(start = 8.dp),
    )
    Column(
        modifier =
            Modifier.weight(1f)
                .clickable(enabled = !busy, onClick = onOpenDiff)
                .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
      Text(
          text = file.path,
          style =
              TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 11.5.sp, lineHeight = 15.sp),
          color = palette.textDim,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
      )
      if (file.origPath != null) {
        Text(
            text = "renamed from ${file.origPath}",
            style = MonoCaptionStyle,
            color = palette.faint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
      }
    }
    if (!busy && file.hasUnstagedChanges) {
      IconButton(onClick = onStage, enabled = !busy, modifier = Modifier.size(30.dp)) {
        Icon(
            Icons.Outlined.Add,
            contentDescription = "Stage ${file.path}",
            tint = palette.green,
            modifier = Modifier.size(16.dp),
        )
      }
    }
    if (!busy && file.staged) {
      IconButton(onClick = onUnstage, enabled = !busy, modifier = Modifier.size(30.dp)) {
        Icon(
            Icons.AutoMirrored.Outlined.Undo,
            contentDescription = "Unstage ${file.path}",
            tint = palette.textDim,
            modifier = Modifier.size(16.dp),
        )
      }
    }
    if (!busy && (file.hasUnstagedChanges || file.untracked)) {
      IconButton(onClick = onDiscard, enabled = !busy, modifier = Modifier.size(30.dp)) {
        Icon(
            Icons.Outlined.Delete,
            contentDescription = "Discard changes in ${file.path}",
            tint = palette.red,
            modifier = Modifier.size(16.dp),
        )
      }
    }
  }
}

/** v4.6.0: bordered Pull/Push action button with an inline busy spinner. */
@Composable
private fun SyncButton(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    enabled: Boolean,
    running: Boolean,
    palette: dev.ocodex.ui.theme.OpencodePalette,
    onClick: () -> Unit,
) {
  Surface(
      shape = RoundedCornerShape(10.dp),
      color = palette.surface2,
      border = BorderStroke(1.dp, if (enabled) palette.accent.copy(alpha = 0.4f) else palette.border),
      modifier = Modifier.clickable(enabled = enabled && !running, onClick = onClick),
  ) {
    Row(
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
      if (running) {
        CircularProgressIndicator(
            color = palette.accent,
            strokeWidth = 2.dp,
            modifier = Modifier.size(14.dp),
        )
      } else {
        Icon(icon, contentDescription = label, tint = palette.accent, modifier = Modifier.size(15.dp))
      }
      Text(
          text = label,
          style =
              TextStyle(
                  fontFamily = JetBrainsMonoFamily,
                  fontSize = 12.sp,
                  fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
              ),
          color = if (enabled) palette.accent else palette.faint,
          modifier = Modifier.padding(start = 8.dp),
      )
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
