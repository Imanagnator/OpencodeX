package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.NoteAdd
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.engine.WorkspaceFileEntry
import com.example.ui.FileEditorState
import com.example.ui.OpencodeXUiState
import com.example.ui.theme.JetBrainsMonoFontFamily

@Composable
fun WorkspaceScreen(
    uiState: OpencodeXUiState,
    onOpenDirectory: (String) -> Unit,
    onNavigateParent: () -> Unit,
    onOpenFile: (String) -> Unit,
    onCreateFile: (String) -> Unit,
    onCreateFolder: (String) -> Unit,
    onDeleteEntry: (String) -> Unit,
    onSetActiveWorkspace: () -> Unit,
    onEditorContentChange: (String) -> Unit,
    onSaveEditor: () -> Unit,
    onCloseEditor: () -> Unit,
    modifier: Modifier = Modifier,
) {
  val editor = uiState.openEditor
  if (editor != null) {
    InlineFileEditor(
        editor = editor,
        onContentChange = onEditorContentChange,
        onSave = onSaveEditor,
        onClose = onCloseEditor,
        modifier = modifier,
    )
    return
  }

  var showCreateFileDialog by remember { mutableStateOf(false) }
  var showCreateFolderDialog by remember { mutableStateOf(false) }
  var pendingDelete by remember { mutableStateOf<WorkspaceFileEntry?>(null) }

  val isActiveWorkspace = uiState.currentBrowseDir == uiState.engine.activeWorkspacePath

  Column(modifier = modifier.fillMaxSize()) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 2.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
      Column(
          modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
          IconButton(
              onClick = onNavigateParent,
              modifier = Modifier.testTag("files_parent_button"),
          ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = stringResource(R.string.cd_parent_dir),
            )
          }
          Column(modifier = Modifier.weight(1f)) {
            Text(text = "Workspace Files", style = MaterialTheme.typography.titleMedium)
            Text(
                text = uiState.currentBrowseDir,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = JetBrainsMonoFontFamily,
                color = MaterialTheme.colorScheme.secondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
          }
          IconButton(
              onClick = { showCreateFileDialog = true },
              modifier = Modifier.testTag("new_file_button"),
          ) {
            Icon(
                imageVector = Icons.Default.NoteAdd,
                contentDescription = stringResource(R.string.cd_new_file),
            )
          }
          IconButton(
              onClick = { showCreateFolderDialog = true },
              modifier = Modifier.testTag("new_folder_button"),
          ) {
            Icon(
                imageVector = Icons.Default.CreateNewFolder,
                contentDescription = stringResource(R.string.cd_new_folder),
            )
          }
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          if (isActiveWorkspace) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              Icon(
                  imageVector = Icons.Default.CheckCircle,
                  contentDescription = null,
                  tint = MaterialTheme.colorScheme.primary,
                  modifier = Modifier.size(16.dp),
              )
              Text(
                  text = "Active OpenCode Project Root",
                  style = MaterialTheme.typography.labelMedium,
                  color = MaterialTheme.colorScheme.primary,
              )
            }
          } else {
            OutlinedButton(
                onClick = onSetActiveWorkspace,
                modifier = Modifier.testTag("set_active_project_button"),
            ) {
              Text("Use Folder as Active Project")
            }
          }
          Text(
              text = "${uiState.workspaceFiles.size} items",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }
    }

    if (uiState.workspaceFiles.isEmpty()) {
      Box(
          modifier = Modifier.weight(1f).fillMaxWidth().padding(24.dp),
          contentAlignment = Alignment.Center,
      ) {
        Text(
            text = "Folder is empty. Tap + above to create a source file or directory.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    } else {
      LazyColumn(
          modifier = Modifier.weight(1f).fillMaxWidth(),
          contentPadding = PaddingValues(12.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        items(uiState.workspaceFiles, key = { it.absolutePath }) { entry ->
          WorkspaceEntryRow(
              entry = entry,
              onClick = {
                if (entry.isDirectory) onOpenDirectory(entry.absolutePath)
                else onOpenFile(entry.absolutePath)
              },
              onDelete = { pendingDelete = entry },
          )
        }
      }
    }
  }

  if (showCreateFileDialog) {
    CreateNameDialog(
        title = "New File",
        label = "File name (e.g. main.py, index.ts)",
        onDismiss = { showCreateFileDialog = false },
        onConfirm = { name ->
          showCreateFileDialog = false
          onCreateFile(name)
        },
    )
  }

  if (showCreateFolderDialog) {
    CreateNameDialog(
        title = "New Folder",
        label = "Folder name",
        onDismiss = { showCreateFolderDialog = false },
        onConfirm = { name ->
          showCreateFolderDialog = false
          onCreateFolder(name)
        },
    )
  }

  pendingDelete?.let { target ->
    AlertDialog(
        onDismissRequest = { pendingDelete = null },
        title = { Text("Delete ${target.name}?") },
        text = {
          Text(
              if (target.isDirectory)
                  "This will permanently delete the folder and all files inside it."
              else "This will permanently delete this file from your on-device workspace."
          )
        },
        confirmButton = {
          TextButton(
              onClick = {
                onDeleteEntry(target.absolutePath)
                pendingDelete = null
              }
          ) {
            Text("Delete", color = MaterialTheme.colorScheme.error)
          }
        },
        dismissButton = {
          TextButton(onClick = { pendingDelete = null }) { Text("Cancel") }
        },
    )
  }
}

@Composable
private fun WorkspaceEntryRow(
    entry: WorkspaceFileEntry,
    onClick: () -> Unit,
    onDelete: () -> Unit,
) {
  Card(
      shape = RoundedCornerShape(14.dp),
      colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
      border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
      modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
  ) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
      Icon(
          imageVector =
              if (entry.isDirectory) Icons.Default.Folder
              else Icons.AutoMirrored.Filled.InsertDriveFile,
          contentDescription = null,
          tint =
              if (entry.isDirectory) MaterialTheme.colorScheme.secondary
              else MaterialTheme.colorScheme.primary,
          modifier = Modifier.size(22.dp),
      )
      Spacer(modifier = Modifier.width(12.dp))
      Column(modifier = Modifier.weight(1f)) {
        Text(
            text = entry.name,
            style = MaterialTheme.typography.bodyLarge,
            fontFamily = JetBrainsMonoFontFamily,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = if (entry.isDirectory) "Directory" else formatBytes(entry.sizeBytes),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
      if (entry.name != ".git") {
        IconButton(onClick = onDelete) {
          Icon(
              imageVector = Icons.Default.DeleteOutline,
              contentDescription = stringResource(R.string.cd_delete_item),
              tint = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }
    }
  }
}

@Composable
private fun InlineFileEditor(
    editor: FileEditorState,
    onContentChange: (String) -> Unit,
    onSave: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
  BackHandler { onClose() }

  Column(modifier = modifier.fillMaxSize()) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 2.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
      Row(
          modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
          verticalAlignment = Alignment.CenterVertically,
      ) {
        IconButton(onClick = onClose, modifier = Modifier.testTag("close_editor_button")) {
          Icon(
              imageVector = Icons.AutoMirrored.Filled.ArrowBack,
              contentDescription = stringResource(R.string.cd_close_editor),
          )
        }
        Column(modifier = Modifier.weight(1f)) {
          Text(
              text = editor.fileName + if (editor.hasUnsavedChanges) " *" else "",
              style = MaterialTheme.typography.titleMedium,
              fontFamily = JetBrainsMonoFontFamily,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
          )
          Text(
              text = editor.filePath,
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
          )
        }
        Button(
            onClick = onSave,
            enabled = editor.hasUnsavedChanges,
            modifier = Modifier.padding(end = 6.dp).testTag("file_save_button"),
        ) {
          Icon(
              imageVector = Icons.Default.Save,
              contentDescription = null,
              modifier = Modifier.size(18.dp),
          )
          Spacer(modifier = Modifier.width(6.dp))
          Text(stringResource(R.string.action_save))
        }
      }
    }

    OutlinedTextField(
        value = editor.content,
        onValueChange = onContentChange,
        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
        modifier = Modifier.weight(1f).fillMaxWidth().padding(12.dp).testTag("file_editor_input"),
    )
  }
}

@Composable
private fun CreateNameDialog(
    title: String,
    label: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
  var name by remember { mutableStateOf("") }
  AlertDialog(
      onDismissRequest = onDismiss,
      title = { Text(title) },
      text = {
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            singleLine = true,
            label = { Text(label) },
        )
      },
      confirmButton = {
        TextButton(onClick = { onConfirm(name) }, enabled = name.isNotBlank()) { Text("Create") }
      },
      dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
  )
}

private fun formatBytes(bytes: Long): String =
    when {
      bytes < 1024L -> "$bytes B"
      bytes < 1024L * 1024L -> "${bytes / 1024L} KB"
      else -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
    }
