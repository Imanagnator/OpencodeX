package com.example.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.engine.EngineSnapshot
import com.example.engine.OpenCodeEngineManager
import com.example.engine.OpenCodeForegroundService
import com.example.engine.ProviderConfig
import com.example.engine.RuntimeConfigStore
import com.example.engine.RuntimeEnvironment
import com.example.engine.ShellCommandResult
import com.example.engine.WorkspaceFileEntry
import java.io.File
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class OpencodeXTab {
  WORKBENCH,
  SHELL,
  FILES,
  ENGINE,
}

data class FileEditorState(
    val filePath: String,
    val fileName: String,
    val content: String,
    val savedContent: String,
) {
  val hasUnsavedChanges: Boolean
    get() = content != savedContent
}

data class OpencodeXUiState(
    val selectedTab: OpencodeXTab = OpencodeXTab.WORKBENCH,
    val engine: EngineSnapshot = EngineSnapshot(),
    val providerConfig: ProviderConfig = ProviderConfig(),
    val openCodeConfigJson: String = "{}",
    val currentBrowseDir: String = "",
    val workspaceFiles: List<WorkspaceFileEntry> = emptyList(),
    val openEditor: FileEditorState? = null,
    val shellHistory: List<ShellCommandResult> = emptyList(),
    val isRunningShellCommand: Boolean = false,
    val statusBanner: String? = null,
    val webViewReloadToken: Int = 0,
)

class OpencodeXViewModel(application: Application) : AndroidViewModel(application) {
  private val configStore = RuntimeConfigStore(application)
  private val defaultWorkspace = RuntimeEnvironment.defaultWorkspaceDir(application)

  private val localState =
      MutableStateFlow(
          OpencodeXUiState(
              providerConfig = configStore.load(),
              openCodeConfigJson = RuntimeEnvironment.readOpenCodeConfigText(application),
              currentBrowseDir =
                  configStore.load().activeWorkspacePath.takeIf { File(it).isDirectory }
                      ?: defaultWorkspace.absolutePath,
          )
      )

  val uiState: StateFlow<OpencodeXUiState> =
      combine(localState, OpenCodeEngineManager.snapshot) { local, engine ->
            local.copy(engine = engine)
          }
          .stateIn(
              scope = viewModelScope,
              started = SharingStarted.WhileSubscribed(5_000),
              initialValue = localState.value,
          )

  init {
    OpenCodeEngineManager.refreshDiagnostics(application)
    refreshWorkspaceFiles()
    // Auto-start local engine on ARM64 phones when bundled binaries are present
    val diag = OpenCodeEngineManager.snapshot.value.diagnostics
    if (diag != null && diag.canStartNativeEngine && !OpenCodeEngineManager.isEngineAlive()) {
      OpenCodeForegroundService.start(application)
    }
  }

  fun selectTab(tab: OpencodeXTab) {
    localState.update { it.copy(selectedTab = tab) }
    if (tab == OpencodeXTab.FILES) {
      refreshWorkspaceFiles()
    } else if (tab == OpencodeXTab.ENGINE) {
      OpenCodeEngineManager.refreshDiagnostics(getApplication())
    }
  }

  fun startLocalEngine() {
    OpenCodeForegroundService.start(getApplication())
  }

  fun restartLocalEngine() {
    OpenCodeForegroundService.restart(getApplication())
  }

  fun stopLocalEngine() {
    OpenCodeForegroundService.stop(getApplication())
  }

  fun triggerWebViewReload() {
    localState.update { it.copy(webViewReloadToken = it.webViewReloadToken + 1) }
  }

  fun clearLogs() {
    OpenCodeEngineManager.clearLogs()
  }

  fun dismissStatusBanner() {
    localState.update { it.copy(statusBanner = null) }
  }

  fun saveProviderAndConfig(config: ProviderConfig, rawJson: String) {
    viewModelScope.launch {
      val jsonResult =
          withContext(Dispatchers.IO) {
            RuntimeEnvironment.writeOpenCodeConfigText(getApplication(), rawJson)
          }
      if (jsonResult.isFailure) {
        localState.update {
          it.copy(
              statusBanner =
                  "Invalid opencode.json syntax: ${jsonResult.exceptionOrNull()?.message ?: "check JSON"}"
          )
        }
        return@launch
      }
      configStore.save(config)
      OpenCodeEngineManager.refreshDiagnostics(getApplication())
      localState.update {
        it.copy(
            providerConfig = config,
            openCodeConfigJson = rawJson,
            statusBanner = "Configuration saved. Restart engine to apply new keys.",
        )
      }
    }
  }

  fun connectRemoteUrl(url: String) {
    val trimmed = url.trim()
    val updated = localState.value.providerConfig.copy(remoteServerUrl = trimmed)
    configStore.save(updated)
    OpenCodeEngineManager.refreshDiagnostics(getApplication())
    localState.update {
      it.copy(
          providerConfig = updated,
          statusBanner =
              if (trimmed.isNotEmpty()) "Remote server configured: $trimmed"
              else "Remote server URL cleared.",
      )
    }
  }

  // --- Shell ---

  fun runShellCommand(command: String) {
    val clean = command.trim()
    if (clean.isEmpty() || localState.value.isRunningShellCommand) return
    val workDir = localState.value.currentBrowseDir
    localState.update { it.copy(isRunningShellCommand = true) }
    viewModelScope.launch {
      val result = OpenCodeEngineManager.runShellCommand(getApplication(), clean, workDir)
      localState.update { current ->
        current.copy(
            isRunningShellCommand = false,
            shellHistory = (current.shellHistory + result).takeLast(100),
        )
      }
      refreshWorkspaceFiles()
    }
  }

  fun clearShellHistory() {
    localState.update { it.copy(shellHistory = emptyList()) }
  }

  // --- Workspace File Browser & Editor ---

  fun refreshWorkspaceFiles() {
    val targetPath =
        localState.value.currentBrowseDir.ifBlank { defaultWorkspace.absolutePath }
    viewModelScope.launch {
      val entries =
          withContext(Dispatchers.IO) {
            val dir = File(targetPath).apply { if (!exists()) mkdirs() }
            dir.listFiles()
                .orEmpty()
                .sortedWith(compareByDescending<File> { it.isDirectory }.thenBy { it.name.lowercase() })
                .map { f ->
                  WorkspaceFileEntry(
                      name = f.name,
                      absolutePath = f.absolutePath,
                      isDirectory = f.isDirectory,
                      sizeBytes = if (f.isFile) f.length() else 0L,
                      lastModifiedMs = f.lastModified(),
                  )
                }
          }
      localState.update { it.copy(workspaceFiles = entries) }
    }
  }

  fun openDirectory(path: String) {
    val dir = File(path)
    if (!dir.isDirectory) return
    localState.update { it.copy(currentBrowseDir = dir.absolutePath, openEditor = null) }
    refreshWorkspaceFiles()
  }

  fun navigateToParentDirectory() {
    val home = RuntimeEnvironment.homeDir(getApplication()).absolutePath
    val current = File(localState.value.currentBrowseDir)
    val parent = current.parentFile ?: return
    if (parent.absolutePath.length >= home.length && parent.absolutePath.startsWith(home)) {
      openDirectory(parent.absolutePath)
    }
  }

  fun setCurrentDirAsActiveWorkspace() {
    val dir = localState.value.currentBrowseDir
    configStore.setActiveWorkspace(dir)
    val updated = localState.value.providerConfig.copy(activeWorkspacePath = dir)
    OpenCodeEngineManager.refreshDiagnostics(getApplication())
    localState.update {
      it.copy(
          providerConfig = updated,
          statusBanner = "Active project set to ${File(dir).name}. Restart engine to switch.",
      )
    }
  }

  fun createFile(name: String) {
    val clean = name.trim()
    if (clean.isEmpty() || clean.contains('/') || clean.contains("..")) {
      localState.update { it.copy(statusBanner = "Enter a valid file name without slashes.") }
      return
    }
    viewModelScope.launch {
      val file = File(localState.value.currentBrowseDir, clean)
      val created =
          withContext(Dispatchers.IO) {
            runCatching {
              if (!file.exists()) file.createNewFile()
              true
            }.getOrDefault(false)
          }
      if (created) {
        refreshWorkspaceFiles()
        openFileInEditor(file.absolutePath)
      } else {
        localState.update { it.copy(statusBanner = "Could not create $clean") }
      }
    }
  }

  fun createFolder(name: String) {
    val clean = name.trim()
    if (clean.isEmpty() || clean.contains('/') || clean.contains("..")) {
      localState.update { it.copy(statusBanner = "Enter a valid folder name without slashes.") }
      return
    }
    viewModelScope.launch {
      val ok =
          withContext(Dispatchers.IO) {
            File(localState.value.currentBrowseDir, clean).mkdirs()
          }
      if (ok) {
        refreshWorkspaceFiles()
      } else {
        localState.update { it.copy(statusBanner = "Folder already exists or could not be created.") }
      }
    }
  }

  fun deleteEntry(path: String) {
    viewModelScope.launch {
      val ok = withContext(Dispatchers.IO) { File(path).deleteRecursively() }
      if (ok) {
        if (localState.value.openEditor?.filePath == path) {
          localState.update { it.copy(openEditor = null) }
        }
        refreshWorkspaceFiles()
      } else {
        localState.update { it.copy(statusBanner = "Could not delete item.") }
      }
    }
  }

  fun openFileInEditor(path: String) {
    viewModelScope.launch {
      val file = File(path)
      if (!file.isFile) return@launch
      if (file.length() > 512 * 1024) {
        localState.update { it.copy(statusBanner = "File exceeds 512 KB editor limit.") }
        return@launch
      }
      val text =
          withContext(Dispatchers.IO) {
            runCatching { file.readText(StandardCharsets.UTF_8) }.getOrNull()
          }
      if (text == null) {
        localState.update { it.copy(statusBanner = "Unable to read ${file.name}") }
        return@launch
      }
      localState.update {
        it.copy(
            openEditor =
                FileEditorState(
                    filePath = file.absolutePath,
                    fileName = file.name,
                    content = text,
                    savedContent = text,
                )
        )
      }
    }
  }

  fun updateEditorContent(newContent: String) {
    localState.update { state ->
      val editor = state.openEditor ?: return@update state
      state.copy(openEditor = editor.copy(content = newContent))
    }
  }

  fun saveOpenFile() {
    val editor = localState.value.openEditor ?: return
    viewModelScope.launch {
      val ok =
          withContext(Dispatchers.IO) {
            runCatching {
              File(editor.filePath).writeText(editor.content, StandardCharsets.UTF_8)
              true
            }.getOrDefault(false)
          }
      if (ok) {
        localState.update { state ->
          state.copy(
              openEditor = state.openEditor?.copy(savedContent = editor.content),
              statusBanner = "Saved ${editor.fileName}",
          )
        }
        refreshWorkspaceFiles()
      } else {
        localState.update { it.copy(statusBanner = "Failed to save ${editor.fileName}") }
      }
    }
  }

  fun closeEditor() {
    localState.update { it.copy(openEditor = null) }
  }
}
