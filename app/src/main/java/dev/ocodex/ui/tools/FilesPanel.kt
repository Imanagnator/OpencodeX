package dev.ocodex.ui.tools

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PostAdd
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ocodex.engine.WorkspaceExporter
import dev.ocodex.opencode.FsEntry
import dev.ocodex.opencode.FsSearchHit
import dev.ocodex.ui.FilesPanelState
import dev.ocodex.ui.OpenFileState
import dev.ocodex.ui.OpencodeXViewModel
import dev.ocodex.ui.theme.JetBrainsMonoFamily
import dev.ocodex.ui.theme.LocalOpencodePalette
import java.io.File

private val textExtensions =
    setOf(
        "md", "txt", "json", "yaml", "yml", "toml", "kt", "kts", "java", "py", "go", "rs",
        "c", "h", "cpp", "hpp", "cs", "rb", "php", "sh", "bash", "js", "mjs", "ts", "tsx",
        "jsx", "html", "css", "scss", "xml", "gradle", "properties", "csv", "sql", "ini",
        "conf", "log", "dart", "swift", "env", "gitignore", "lock", "pdf", "png", "jpg",
    )

private fun iconColorFor(name: String, palette: dev.ocodex.ui.theme.OpencodePalette): Color =
    when (name.substringAfterLast('.', "").lowercase()) {
        "md", "txt" -> palette.textDim
        "kt", "kts", "java" -> palette.accentSecondary
        "py", "rb", "php" -> palette.amber
        "js", "mjs", "ts", "tsx", "jsx" -> palette.accent
        "json", "yaml", "yml", "toml" -> palette.tokType
        else -> palette.muted
    }

@Composable
fun FilesPanel(
    state: FilesPanelState,
    workspaceRoot: String,
    isExportingFile: Boolean = false,
    viewModel: OpencodeXViewModel,
    onClose: () -> Unit,
) {
  val palette = LocalOpencodePalette.current
  var showNewFileDialog by rememberSaveable { mutableStateOf(false) }
  var showNewFolderDialog by rememberSaveable { mutableStateOf(false) }
  var renameTarget by remember { mutableStateOf<FsEntry?>(null) }
  var deleteTarget by remember { mutableStateOf<FsEntry?>(null) }
  var menuForPath by remember { mutableStateOf<String?>(null) }
  var pendingExportTarget by remember { mutableStateOf<Pair<String, Boolean>?>(null) }

  val zipExportLauncher =
      rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val target = pendingExportTarget
        pendingExportTarget = null
        if (uri != null && target != null) {
          viewModel.exportWorkspaceEntry(sourcePath = target.first, isDir = true, destUri = uri)
        }
      }

  val fileExportLauncher =
      rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        val target = pendingExportTarget
        pendingExportTarget = null
        if (uri != null && target != null) {
          viewModel.exportWorkspaceEntry(sourcePath = target.first, isDir = false, destUri = uri)
        }
      }

  fun requestDownload(sourcePath: String, isDir: Boolean) {
    if (sourcePath.isBlank()) return
    pendingExportTarget = sourcePath to isDir
    val suggested = WorkspaceExporter.suggestedExportName(sourcePath, isDir)
    if (isDir) {
      zipExportLauncher.launch(suggested)
    } else {
      fileExportLauncher.launch(suggested)
    }
  }

  ToolPanelScaffold(
      title = "Files",
      subtitle = relativeLabel(workspaceRoot, state.currentDir),
      onClose = onClose,
      headerActions = {
        Row(verticalAlignment = Alignment.CenterVertically) {
          IconButton(
              onClick = {
                val targetDir = state.currentDir.ifBlank { workspaceRoot }
                requestDownload(targetDir, isDir = true)
              },
              enabled = !isExportingFile && (state.currentDir.isNotBlank() || workspaceRoot.isNotBlank()),
              modifier = Modifier.testTag("files_download_zip_button"),
          ) {
            if (isExportingFile) {
              CircularProgressIndicator(
                  color = palette.accent,
                  strokeWidth = 2.dp,
                  modifier = Modifier.size(16.dp),
              )
            } else {
              Icon(
                  Icons.Outlined.Download,
                  contentDescription = "Download current folder as ZIP",
                  tint = palette.accent,
              )
            }
          }
          IconButton(onClick = viewModel::filesUp, enabled = !state.loading) {
            Icon(
                Icons.Outlined.ArrowUpward,
                contentDescription = "Up one level",
                tint = palette.textDim,
            )
          }
          IconButton(onClick = { showNewFileDialog = true }) {
            Icon(
                Icons.Outlined.PostAdd,
                contentDescription = "New file",
                tint = palette.textDim,
            )
          }
          IconButton(onClick = { showNewFolderDialog = true }) {
            Icon(
                Icons.Outlined.CreateNewFolder,
                contentDescription = "New folder",
                tint = palette.textDim,
            )
          }
          IconButton(onClick = viewModel::refreshFiles, enabled = !state.loading) {
            Icon(
                Icons.Outlined.Refresh,
                contentDescription = "Refresh",
                tint = palette.textDim,
            )
          }
        }
      },
  ) {
    val open = state.openFile
    if (open != null) {
      FileEditorView(
          open = open,
          isExportingFile = isExportingFile,
          onContentChange = viewModel::updateOpenFileContent,
          onSave = viewModel::saveOpenFile,
          onDownload = { requestDownload(open.path, isDir = false) },
          onClose = viewModel::closeFileEditor,
      )
      return@ToolPanelScaffold
    }

    Column(modifier = Modifier.fillMaxSize().imePadding()) {
      // Search field
      Row(
          modifier =
              Modifier.fillMaxWidth()
                  .padding(horizontal = 14.dp, vertical = 8.dp)
                  .background(palette.surface2, RoundedCornerShape(10.dp))
                  .padding(horizontal = 12.dp, vertical = 2.dp),
          verticalAlignment = Alignment.CenterVertically,
      ) {
        Icon(
            Icons.Outlined.Search,
            contentDescription = null,
            tint = palette.muted,
            modifier = Modifier.size(16.dp),
        )
        BasicTextField(
            value = state.searchQuery,
            onValueChange = viewModel::updateFileSearchQuery,
            singleLine = true,
            textStyle =
                TextStyle(
                    fontFamily = JetBrainsMonoFamily,
                    fontSize = 12.5.sp,
                    color = palette.text,
                ),
            cursorBrush = SolidColor(palette.accent),
            decorationBox = { inner ->
              Box(modifier = Modifier.padding(start = 8.dp, top = 8.dp, bottom = 8.dp)) {
                if (state.searchQuery.isEmpty()) {
                  Text(
                      "Search file names & contents",
                      style =
                          TextStyle(
                              fontFamily = JetBrainsMonoFamily,
                              fontSize = 12.sp,
                              color = palette.faint,
                          ),
                  )
                }
                inner()
              }
            },
            modifier = Modifier.weight(1f),
        )
        if (state.searchQuery.isNotEmpty()) {
          Text(
              text = "clear",
              style = MonoCaptionStyle,
              color = palette.accent,
              modifier =
                  Modifier.clickable { viewModel.clearFileSearch() }.padding(horizontal = 6.dp),
          )
        }
      }

      when {
        state.loading -> {
          Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = palette.accent, strokeWidth = 2.dp)
          }
        }
        state.error != null -> {
          Column(
              modifier = Modifier.fillMaxSize().padding(24.dp),
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.Center,
          ) {
            Text("Could not list files", style = MaterialTheme.typography.titleMedium, color = palette.text)
            Spacer(Modifier.height(6.dp))
            Text(
                state.error,
                style = MaterialTheme.typography.bodySmall,
                color = palette.muted,
            )
            Spacer(Modifier.height(14.dp))
            TextButton(onClick = viewModel::refreshFiles) { Text("Retry") }
          }
        }
        state.searchActive -> {
          if (state.searching) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
              CircularProgressIndicator(color = palette.accent, strokeWidth = 2.dp)
            }
          } else if (state.searchResults.isEmpty()) {
            EmptyPanelNote("No matches for \"${state.searchQuery}\" in this workspace")
          } else {
            LazyColumn(contentPadding = PaddingValues(vertical = 6.dp)) {
              items(state.searchResults, key = { it.path }) { hit ->
                SearchHitRow(hit) { viewModel.openFileInEditor(hit.path) }
              }
            }
          }
        }
        else -> {
          if (state.entries.isEmpty()) {
            EmptyPanelNote("This folder is empty — create a file or clone a Git repo.")
          } else {
            LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
              items(state.entries, key = { it.path }) { entry ->
                FileEntryRow(
                    entry = entry,
                    menuOpen = menuForPath == entry.path,
                    onMenuToggle = { open ->
                      menuForPath = if (open) entry.path else null
                    },
                    onOpen = {
                      menuForPath = null
                      if (entry.isDir) viewModel.browseFiles(entry.path) else viewModel.openFileInEditor(entry.path)
                    },
                    onDownload = {
                      menuForPath = null
                      requestDownload(entry.path, isDir = entry.isDir)
                    },
                    onRename = {
                      menuForPath = null
                      renameTarget = entry
                    },
                    onDelete = {
                      menuForPath = null
                      deleteTarget = entry
                    },
                )
              }
            }
          }
        }
      }
    }
  }

  if (showNewFileDialog) {
    NamePromptDialog(
        title = "New file",
        placeholder = "notes.md",
        onDismiss = { showNewFileDialog = false },
        onConfirm = { name ->
          showNewFileDialog = false
          viewModel.createWorkspaceEntry(name, isFolder = false)
        },
    )
  }
  if (showNewFolderDialog) {
    NamePromptDialog(
        title = "New folder",
        placeholder = "my-project",
        onDismiss = { showNewFolderDialog = false },
        onConfirm = { name ->
          showNewFolderDialog = false
          viewModel.createWorkspaceEntry(name, isFolder = true)
        },
    )
  }
  renameTarget?.let { target ->
    NamePromptDialog(
        title = "Rename ${target.name}",
        placeholder = target.name,
        initialText = target.name,
        onDismiss = { renameTarget = null },
        onConfirm = { name ->
          renameTarget = null
          viewModel.renameEntry(target.path, name)
        },
    )
  }
  deleteTarget?.let { target ->
    AlertDialog(
        onDismissRequest = { deleteTarget = null },
        title = { Text("Delete ${target.name}?") },
        text = {
          Text(
              if (target.isDir)
                  "The folder and everything inside it will be removed from your workspace."
              else "The file will be removed from your workspace.",
              style = MaterialTheme.typography.bodyMedium,
          )
        },
        confirmButton = {
          TextButton(onClick = {
            deleteTarget = null
            viewModel.deleteEntry(target.path)
          }) {
            Text("Delete", color = palette.red)
          }
        },
        dismissButton = {
          TextButton(onClick = { deleteTarget = null }) { Text("Cancel") }
        },
    )
  }
}

@Composable
private fun FileEntryRow(
    entry: FsEntry,
    menuOpen: Boolean,
    onMenuToggle: (Boolean) -> Unit,
    onOpen: () -> Unit,
    onDownload: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
  val palette = LocalOpencodePalette.current
  Row(
      modifier =
          Modifier.fillMaxWidth()
              .clickable(onClick = onOpen)
              .padding(horizontal = 10.dp, vertical = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(
        modifier =
            Modifier.size(34.dp)
                .background(
                    if (entry.isDir) palette.accentSoft else palette.surface2,
                    RoundedCornerShape(9.dp),
                ),
        contentAlignment = Alignment.Center,
    ) {
      Icon(
          imageVector = if (entry.isDir) Icons.Outlined.Folder else Icons.Outlined.Description,
          contentDescription = null,
          tint = if (entry.isDir) palette.accent else iconColorFor(entry.name, palette),
          modifier = Modifier.size(17.dp),
      )
    }
    Column(modifier = Modifier.weight(1f).padding(start = 11.dp)) {
      Text(
          text = entry.name,
          style = MaterialTheme.typography.bodyLarge,
          color = palette.text,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
      )
      Text(
          text = if (entry.isDir) "folder" else formatSize(entry.sizeBytes),
          style = MonoCaptionStyle,
          color = palette.faint,
      )
    }
    Box {
      IconButton(onClick = { onMenuToggle(!menuOpen) }) {
        Icon(
            Icons.Outlined.MoreVert,
            contentDescription = "More actions",
            tint = palette.muted,
        )
      }
      DropdownMenu(expanded = menuOpen, onDismissRequest = { onMenuToggle(false) }) {
        DropdownMenuItem(
            text = { Text(if (entry.isDir) "Download as ZIP" else "Download", color = palette.text) },
            leadingIcon = { Icon(Icons.Outlined.Download, null, tint = palette.accent) },
            onClick = onDownload,
        )
        DropdownMenuItem(
            text = { Text("Rename", color = palette.text) },
            leadingIcon = { Icon(Icons.Outlined.Edit, null, tint = palette.textDim) },
            onClick = onRename,
        )
        DropdownMenuItem(
            text = { Text("Delete", color = palette.red) },
            leadingIcon = { Icon(Icons.Outlined.Close, null, tint = palette.red) },
            onClick = onDelete,
        )
      }
    }
  }
}

@Composable
private fun SearchHitRow(hit: FsSearchHit, onOpen: () -> Unit) {
  val palette = LocalOpencodePalette.current
  Column(
      modifier =
          Modifier.fillMaxWidth()
              .clickable(onClick = onOpen)
              .padding(horizontal = 14.dp, vertical = 7.dp),
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Icon(
          imageVector = if (hit.isDir) Icons.Outlined.Folder else Icons.Outlined.Description,
          contentDescription = null,
          tint = if (hit.isDir) palette.accent else palette.textDim,
          modifier = Modifier.size(14.dp),
      )
      Text(
          text = hit.path.substringAfterLast('/'),
          style = MaterialTheme.typography.bodyMedium,
          color = palette.text,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.padding(start = 8.dp),
      )
      Text(
          text = relativeDirLabel(hit.path),
          style = MonoCaptionStyle,
          color = palette.faint,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.padding(start = 8.dp),
      )
    }
    if (hit.snippet.isNotBlank()) {
      Text(
          text = hit.snippet,
          style =
              TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 11.sp, lineHeight = 15.sp),
          color = palette.muted,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.padding(start = 22.dp, top = 3.dp),
      )
    }
  }
}

@Composable
private fun FileEditorView(
    open: OpenFileState,
    isExportingFile: Boolean,
    onContentChange: (String) -> Unit,
    onSave: () -> Unit,
    onDownload: () -> Unit,
    onClose: () -> Unit,
) {
  val palette = LocalOpencodePalette.current
  Column(modifier = Modifier.fillMaxSize()) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
      Column(modifier = Modifier.weight(1f)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
          Text(
              text = open.name,
              style = MaterialTheme.typography.titleSmall,
              color = palette.text,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
          )
          if (open.isDirty) {
            Box(
                modifier =
                    Modifier.padding(start = 7.dp)
                        .size(7.dp)
                        .background(palette.amber, CircleShape),
            )
          }
        }
        Text(
            text =
                buildString {
                  append(formatSize(open.sizeBytes))
                  if (open.truncated) append(" · preview truncated")
                  if (!open.editable) append(" · binary file (read-only)")
                },
            style = MonoCaptionStyle,
            color = palette.faint,
        )
      }
      IconButton(
          onClick = onDownload,
          enabled = !open.loading && !isExportingFile,
          modifier = Modifier.testTag("file_editor_download_button"),
      ) {
        if (isExportingFile) {
          CircularProgressIndicator(
              color = palette.accent,
              strokeWidth = 2.dp,
              modifier = Modifier.size(16.dp),
          )
        } else {
          Icon(
              Icons.Outlined.Download,
              contentDescription = "Download ${open.name}",
              tint = palette.accent,
          )
        }
      }
      if (open.editable) {
        TextButton(onClick = onSave, enabled = open.isDirty && !open.saving) {
          if (open.saving) {
            CircularProgressIndicator(
                color = palette.accent,
                strokeWidth = 2.dp,
                modifier = Modifier.size(14.dp),
            )
          } else {
            Text(
                text = if (open.isDirty) "Save" else "Saved",
                color = if (open.isDirty) palette.accent else palette.faint,
            )
          }
        }
      }
      TextButton(onClick = onClose) { Text("Close", color = palette.textDim) }
    }
    Box(
        modifier =
            Modifier.fillMaxWidth()
                .height(1.dp)
                .background(palette.border),
    )
    if (open.loading) {
      Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(color = palette.accent, strokeWidth = 2.dp)
      }
    } else if (!open.editable) {
      Column(
          modifier = Modifier.fillMaxSize().padding(24.dp),
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.Center,
      ) {
        Icon(
            Icons.Outlined.Description,
            contentDescription = null,
            tint = palette.faint,
            modifier = Modifier.size(34.dp),
        )
        Spacer(Modifier.height(10.dp))
        Text(
            "This file is binary or non-UTF-8, so the editor keeps it read-only.",
            style = MaterialTheme.typography.bodyMedium,
            color = palette.muted,
        )
        Text(
            "You can download it straight to your phone or ask the AI to process it.",
            style = MaterialTheme.typography.bodySmall,
            color = palette.faint,
            modifier = Modifier.padding(top = 4.dp),
        )
        Spacer(Modifier.height(16.dp))
        Button(
            onClick = onDownload,
            enabled = !isExportingFile,
            colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.onAccent),
        ) {
          Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(16.dp))
          Spacer(Modifier.width(8.dp))
          Text(if (isExportingFile) "Saving…" else "Download file to device")
        }
      }
    } else {
      BasicTextField(
          value = open.content,
          onValueChange = onContentChange,
          textStyle =
              TextStyle(
                  fontFamily = JetBrainsMonoFamily,
                  fontSize = 12.sp,
                  lineHeight = 18.sp,
                  color = palette.text,
              ),
          cursorBrush = SolidColor(palette.accent),
          modifier = Modifier.fillMaxSize().imePadding(),
          decorationBox = { inner ->
            Box(
                modifier =
                    Modifier.fillMaxSize()
                        .background(palette.codeBg)
                        .padding(horizontal = 14.dp, vertical = 12.dp),
            ) {
              if (open.content.isEmpty()) {
                Text(
                    "Empty file — start typing…",
                    style = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 12.sp, color = palette.faint),
                )
              }
              inner()
            }
          },
      )
    }
  }
}

@Composable
private fun NamePromptDialog(
    title: String,
    placeholder: String,
    initialText: String = "",
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
  val palette = LocalOpencodePalette.current
  var text by rememberSaveable { mutableStateOf(initialText) }
  LaunchedEffect(title) { text = initialText }
  AlertDialog(
      onDismissRequest = onDismiss,
      title = { Text(title) },
      text = {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            singleLine = true,
            placeholder = { Text(placeholder, color = palette.faint) },
            textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 14.sp, color = palette.text),
        )
      },
      confirmButton = {
        TextButton(
            onClick = { if (text.isNotBlank()) onConfirm(text) },
            enabled = text.isNotBlank(),
        ) {
          Text("Create", color = palette.accent)
        }
      },
      dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
  )
}

@Composable
private fun EmptyPanelNote(message: String) {
  val palette = LocalOpencodePalette.current
  Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
    Text(
        text = message,
        style = MaterialTheme.typography.bodyMedium,
        color = palette.muted,
        modifier = Modifier.padding(horizontal = 28.dp),
    )
  }
}

private fun formatSize(bytes: Long): String =
    when {
      bytes < 1024 -> "$bytes B"
      bytes < 1024 * 1024 -> "%.1f KB".format(bytes / 1024f)
      else -> "%.1f MB".format(bytes / (1024f * 1024f))
    }

private fun relativeLabel(root: String, current: String): String {
  if (current.isBlank()) return "workspace"
  return File(current).name.ifBlank { "workspace" }
}

private fun relativeDirLabel(path: String): String =
    File(path).parent?.substringAfterLast(File.separator).orEmpty().ifBlank { "" }
