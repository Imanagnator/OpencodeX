package com.example.ui

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.BuildConfig
import com.example.engine.AppThemeMode
import com.example.engine.EngineSnapshot
import com.example.engine.EngineState
import com.example.engine.OpenCodeEngineManager
import com.example.engine.OpenCodeForegroundService
import com.example.engine.ProviderConfig
import com.example.engine.RuntimeConfigStore
import com.example.engine.RuntimeEnvironment
import com.example.engine.RuntimeSetupManager
import com.example.engine.SetupSnapshot
import com.example.opencode.OpenCodeAgent
import com.example.opencode.OpenCodeApiClient
import com.example.opencode.OpenCodeAssistantPart
import com.example.opencode.OpenCodeCredential
import com.example.opencode.OpenCodeFileDiff
import com.example.opencode.OpenCodeMessage
import com.example.opencode.OpenCodeModel
import com.example.opencode.OpenCodeModelRef
import com.example.opencode.OpenCodePermissionRequest
import com.example.opencode.OpenCodeProvider
import com.example.opencode.OpenCodeServerInfo
import com.example.opencode.OpenCodeSession
import com.example.opencode.OpenCodeSseClient
import com.example.opencode.OpenCodeSseEvent
import com.example.opencode.PermissionDecision
import com.example.opencode.ToolRunStatus
import java.io.File
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class ActiveOverlay {
  NONE,
  MODEL_PICKER,
  SETTINGS,
  FIRST_RUN_SETUP,
}

data class WorkspaceFolder(
    val name: String,
    val absolutePath: String,
    val fileCount: Int,
    val isGitRepo: Boolean,
)

data class ChatUiState(
    val engine: EngineSnapshot = EngineSnapshot(),
    val setup: SetupSnapshot = SetupSnapshot(),
    val serverInfo: OpenCodeServerInfo? = null,
    val isServerConnected: Boolean = false,
    val isSseLive: Boolean = false,
    val isSyncing: Boolean = false,
    val isSending: Boolean = false,
    val isSessionBusy: Boolean = false,
    val drawerOpen: Boolean = false,
    val activeOverlay: ActiveOverlay = ActiveOverlay.NONE,
    val searchQuery: String = "",
    val sessions: List<OpenCodeSession> = emptyList(),
    val activeSessionId: String? = null,
    val messages: List<OpenCodeMessage> = emptyList(),
    val sessionDiffs: List<OpenCodeFileDiff> = emptyList(),
    val agents: List<OpenCodeAgent> = emptyList(),
    val selectedAgentId: String = "build",
    val models: List<OpenCodeModel> = emptyList(),
    val selectedModelRef: OpenCodeModelRef? = null,
    val providers: List<OpenCodeProvider> = emptyList(),
    val credentials: List<OpenCodeCredential> = emptyList(),
    val pendingPermissions: List<OpenCodePermissionRequest> = emptyList(),
    val workspaceFolders: List<WorkspaceFolder> = emptyList(),
    val activeWorkspacePath: String = "",
    val composerText: String = "",
    val providerConfig: ProviderConfig = ProviderConfig(),
    val toastMessage: String? = null,
    val toastIsError: Boolean = false,
) {
  val activeSession: OpenCodeSession?
    get() = sessions.firstOrNull { it.id == activeSessionId }

  val filteredSessions: List<OpenCodeSession>
    get() {
      val q = searchQuery.trim().lowercase()
      if (q.isEmpty()) return sessions
      return sessions.filter { it.title.lowercase().contains(q) }
    }

  val selectedModel: OpenCodeModel?
    get() {
      val ref = selectedModelRef ?: return models.firstOrNull { it.isFree } ?: models.firstOrNull()
      return models.firstOrNull { it.providerID == ref.providerID && it.id == ref.id }
          ?: models.firstOrNull { it.id == ref.id }
    }

  val selectedAgent: OpenCodeAgent?
    get() = agents.firstOrNull { it.id == selectedAgentId } ?: agents.firstOrNull()

  val activeEndpointUrl: String
    get() {
      val remote = providerConfig.remoteServerUrl.trim()
      if (remote.isNotBlank()) return remote.trimEnd('/')
      return when (val st = engine.state) {
        is EngineState.Running -> st.url
        else -> "http://127.0.0.1:${BuildConfig.BRIDGE_PORT}"
      }
    }

  val isUsingLocalBridge: Boolean
    get() = providerConfig.remoteServerUrl.trim().isBlank()

  val activeBridgeToken: String?
    get() {
      if (!isUsingLocalBridge) return null
      val fromState = (engine.state as? EngineState.Running)?.authToken.orEmpty()
      return fromState.ifBlank { OpenCodeEngineManager.currentBridgeToken() }.ifBlank { null }
    }

  val showFirstRunSetupBanner: Boolean
    get() = !providerConfig.setupCompleted || (!isServerConnected && engine.state !is EngineState.Starting)
}

class OpencodeXViewModel(application: Application) : AndroidViewModel(application) {
  private val appContext = application.applicationContext
  private val configStore = RuntimeConfigStore(appContext)

  private val _uiState = MutableStateFlow(ChatUiState())
  val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

  private val apiClient =
      OpenCodeApiClient(
          baseUrlProvider = { _uiState.value.activeEndpointUrl },
          authTokenProvider = { _uiState.value.activeBridgeToken },
          useBridgePrefixProvider = { _uiState.value.isUsingLocalBridge },
      )
  private val sseClient =
      OpenCodeSseClient(
          baseUrlProvider = { _uiState.value.activeEndpointUrl },
          authTokenProvider = { _uiState.value.activeBridgeToken },
          useBridgePrefixProvider = { _uiState.value.isUsingLocalBridge },
      )

  private var sseJob: Job? = null
  private var toastClearJob: Job? = null
  private var lastConnectedEndpoint: String? = null

  init {
    val saved = configStore.load()
    OpenCodeEngineManager.refreshDiagnostics(appContext)
    RuntimeSetupManager.syncInitialState(appContext)
    val defaultWs = RuntimeEnvironment.defaultWorkspaceDir(appContext).absolutePath
    val activeWs = saved.activeWorkspacePath.takeIf { File(it).isDirectory } ?: defaultWs

    _uiState.update {
      it.copy(
          providerConfig = saved,
          activeWorkspacePath = activeWs,
          // Open First-Run Setup automatically on fresh install so the user can download & configure everything once
          activeOverlay =
              if (!saved.setupCompleted && saved.remoteServerUrl.isBlank()) {
                ActiveOverlay.FIRST_RUN_SETUP
              } else {
                ActiveOverlay.NONE
              },
      )
    }
    refreshWorkspaceFolders()

    viewModelScope.launch {
      OpenCodeEngineManager.snapshot.collectLatest { snap ->
        _uiState.update { it.copy(engine = snap) }
        val remoteConfigured = _uiState.value.providerConfig.remoteServerUrl.isNotBlank()
        if (snap.state is EngineState.Running) {
          connectToOpenCodeServer(snap.state.url)
        } else if (!remoteConfigured) {
          disconnectSse()
          _uiState.update { it.copy(isServerConnected = false, isSseLive = false) }
        }
      }
    }

    viewModelScope.launch {
      RuntimeSetupManager.snapshot.collectLatest { setupSnap ->
        _uiState.update { it.copy(setup = setupSnap) }
      }
    }

    // If setup already completed previously (or remote server configured), auto-boot immediately!
    val diag = OpenCodeEngineManager.snapshot.value.diagnostics
    if (saved.remoteServerUrl.isNotBlank()) {
      connectToOpenCodeServer(saved.remoteServerUrl.trimEnd('/'))
    } else if (saved.setupCompleted &&
        diag?.canStartNativeEngine == true &&
        OpenCodeEngineManager.snapshot.value.state is EngineState.Stopped) {
      startLocalEngine()
    }
  }

  // ---- Navigation & Overlays ----

  fun setDrawerOpen(open: Boolean) {
    _uiState.update { it.copy(drawerOpen = open) }
    if (open) {
      refreshWorkspaceFolders()
      if (_uiState.value.isServerConnected) {
        viewModelScope.launch { reloadSessions() }
      }
    }
  }

  fun openOverlay(overlay: ActiveOverlay) {
    _uiState.update { it.copy(activeOverlay = overlay, drawerOpen = false) }
    when (overlay) {
      ActiveOverlay.MODEL_PICKER -> {
        if (_uiState.value.isServerConnected) {
          viewModelScope.launch { reloadCatalog() }
        }
      }
      ActiveOverlay.SETTINGS -> {
        OpenCodeEngineManager.refreshDiagnostics(appContext)
        refreshWorkspaceFolders()
        if (_uiState.value.isServerConnected) {
          viewModelScope.launch { reloadCatalog() }
        }
      }
      ActiveOverlay.FIRST_RUN_SETUP -> {
        RuntimeSetupManager.syncInitialState(appContext)
      }
      ActiveOverlay.NONE -> Unit
    }
  }

  fun closeOverlay() {
    _uiState.update { it.copy(activeOverlay = ActiveOverlay.NONE) }
  }

  fun updateSearchQuery(query: String) {
    _uiState.update { it.copy(searchQuery = query) }
  }

  fun updateComposer(text: String) {
    _uiState.update { it.copy(composerText = text) }
  }

  fun appendComposerTemplate(template: String) {
    _uiState.update { current ->
      val trimmed = current.composerText.trimEnd()
      val next = if (trimmed.isEmpty()) template else "$trimmed\n\n$template"
      current.copy(composerText = next)
    }
  }

  fun setThemeMode(mode: AppThemeMode) {
    configStore.setThemeMode(mode)
    _uiState.update { it.copy(providerConfig = it.providerConfig.copy(themeMode = mode)) }
  }

  // ---- First-Run Setup & Downloads ----

  fun runFirstTimeSetupAndDownload() {
    if (_uiState.value.setup.isRunning) return
    viewModelScope.launch {
      val ok = RuntimeSetupManager.runFullSetup(appContext)
      val reloaded = configStore.load()
      _uiState.update { it.copy(providerConfig = reloaded) }
      OpenCodeEngineManager.refreshDiagnostics(appContext)
      refreshWorkspaceFolders()
      if (ok) {
        connectToOpenCodeServer(_uiState.value.activeEndpointUrl, force = true)
        showToast("Setup complete — OpenCode is ready")
      }
    }
  }

  fun checkLatestBundledApk() {
    viewModelScope.launch {
      showToast("Checking GitHub Releases…")
      val rel = RuntimeSetupManager.fetchLatestBundledRelease()
      if (rel != null) {
        _uiState.update { it.copy(setup = it.setup.copy(latestRelease = rel)) }
        showToast("Found ${rel.tagName} (${String.format("%.1f", rel.sizeBytes / (1024.0 * 1024.0))} MB)")
      } else {
        showToast("Could not reach GitHub Releases right now", isError = true)
      }
    }
  }

  // ---- Engine Lifecycle ----

  fun startLocalEngine() {
    OpenCodeForegroundService.start(appContext)
  }

  fun stopLocalEngine() {
    disconnectSse()
    OpenCodeForegroundService.stop(appContext)
    _uiState.update { it.copy(isServerConnected = false, isSseLive = false, isSessionBusy = false) }
  }

  fun restartLocalEngine() {
    disconnectSse()
    OpenCodeForegroundService.restart(appContext)
  }

  fun clearEngineLogs() {
    OpenCodeEngineManager.clearLogs()
  }

  fun copyToClipboard(label: String, text: String, toastLabel: String = "Copied") {
    val cm = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
    showToast(toastLabel)
  }

  fun copyEngineLogs() {
    val logs = _uiState.value.engine.logs.joinToString("\n") { "[${it.level}] ${it.message}" }
    copyToClipboard("OpencodeX Engine Logs", logs.ifEmpty { "(no logs)" }, "Engine logs copied")
  }

  fun saveRemoteUrl(remoteUrl: String) {
    val clean = remoteUrl.trim().trimEnd('/')
    if (clean.isNotEmpty() && !clean.startsWith("http://") && !clean.startsWith("https://")) {
      showToast("Server URL must start with http:// or https://", isError = true)
      return
    }
    val updated = _uiState.value.providerConfig.copy(remoteServerUrl = clean)
    configStore.save(updated)
    OpenCodeEngineManager.refreshDiagnostics(appContext)
    _uiState.update { it.copy(providerConfig = updated) }
    if (clean.isNotBlank()) {
      configStore.markSetupCompleted(true)
      _uiState.update { it.copy(providerConfig = it.providerConfig.copy(setupCompleted = true)) }
      connectToOpenCodeServer(clean, force = true)
      showToast("Connected to $clean")
    } else {
      val local = (_uiState.value.engine.state as? EngineState.Running)?.url
      if (local != null) {
        connectToOpenCodeServer(local, force = true)
      } else {
        disconnectSse()
        _uiState.update { it.copy(isServerConnected = false, isSseLive = false) }
      }
      showToast("Switched back to local on-device engine")
    }
  }

  fun resetAllLocalSettings() {
    stopLocalEngine()
    configStore.resetAll()
    val defaultWs = RuntimeEnvironment.defaultWorkspaceDir(appContext).absolutePath
    _uiState.update {
      it.copy(
          providerConfig = ProviderConfig(),
          activeWorkspacePath = defaultWs,
          activeSessionId = null,
          messages = emptyList(),
          sessionDiffs = emptyList(),
          activeOverlay = ActiveOverlay.FIRST_RUN_SETUP,
      )
    }
    RuntimeSetupManager.syncInitialState(appContext)
    showToast("Settings reset")
  }

  // ---- File Attachment (Play-compliant OpenDocument URI reader) ----

  fun attachDocumentUri(uri: Uri) {
    viewModelScope.launch {
      val attached =
          withContext(Dispatchers.IO) {
            runCatching {
              val cr = appContext.contentResolver
              var displayName = "attachment.txt"
              cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
                  ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                      val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                      if (nameIdx >= 0) {
                        displayName = cursor.getString(nameIdx) ?: displayName
                      }
                      val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                      if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        val size = cursor.getLong(sizeIdx)
                        if (size > 512 * 1024L) {
                          throw IllegalArgumentException("File too large (max 512 KB)")
                        }
                      }
                    }
                  }
              val rawBytes =
                  cr.openInputStream(uri)?.use { it.readBytes() }
                      ?: throw IllegalStateException("Could not read file")
              if (rawBytes.size > 512 * 1024) {
                throw IllegalArgumentException("File too large (max 512 KB)")
              }
              val text = String(rawBytes, StandardCharsets.UTF_8)
              val trimmed =
                  if (text.length > 20_000) text.take(20_000) + "\n… (truncated)" else text
              val ext = displayName.substringAfterLast('.', "").lowercase()
              Pair(displayName, "File: $displayName\n```$ext\n$trimmed\n```")
            }
          }
      attached
          .onSuccess { (name, block) ->
            appendComposerTemplate(block)
            showToast("Attached $name")
          }
          .onFailure { e ->
            showToast(e.message ?: "Failed to read file", isError = true)
          }
    }
  }

  fun exportActiveSessionMarkdown(): String? {
    val session = _uiState.value.activeSession ?: return null
    val msgs = _uiState.value.messages
    if (msgs.isEmpty()) return null
    val body =
        msgs.joinToString("\n\n---\n\n") { m ->
          when (m) {
            is OpenCodeMessage.UserMessage -> "### User\n\n${m.text}"
            is OpenCodeMessage.AssistantMessage -> {
              val txt =
                  m.parts
                      .filterIsInstance<OpenCodeAssistantPart.TextPart>()
                      .joinToString("\n\n") { it.text }
              "### OpenCode (${m.agentId})\n\n$txt"
            }
            is OpenCodeMessage.LedgerNote -> "_${m.summary}_"
          }
        }
    return "# ${session.title}\n\n$body\n"
  }

  // ---- Server Connection & Sync ----

  fun reconnectNow() {
    connectToOpenCodeServer(_uiState.value.activeEndpointUrl, force = true)
  }

  private fun connectToOpenCodeServer(endpoint: String, force: Boolean = false) {
    if (!force && lastConnectedEndpoint == endpoint && _uiState.value.isServerConnected) return
    lastConnectedEndpoint = endpoint
    viewModelScope.launch {
      _uiState.update { it.copy(isSyncing = true) }
      try {
        val info = apiClient.getServerInfo()
        _uiState.update { it.copy(serverInfo = info, isServerConnected = true) }
        reloadCatalog()
        reloadSessions(selectFirstIfNone = true)
        reloadPendingPermissions()
        startSseLoop()
      } catch (e: Exception) {
        _uiState.update { it.copy(isServerConnected = false) }
        if (force) {
          showToast("Could not connect: ${e.message ?: "connection refused"}", isError = true)
        }
      } finally {
        _uiState.update { it.copy(isSyncing = false) }
      }
    }
  }

  private suspend fun reloadCatalog() {
    val ws = _uiState.value.activeWorkspacePath
    val agents = runCatching { apiClient.listAgents(ws) }.getOrDefault(emptyList())
    val models = runCatching { apiClient.listModels(ws) }.getOrDefault(emptyList())
    val defaultModel = runCatching { apiClient.getDefaultModel(ws) }.getOrNull()
    val providers = runCatching { apiClient.listProviders(ws) }.getOrDefault(emptyList())
    val creds = runCatching { apiClient.listCredentials() }.getOrDefault(emptyList())

    _uiState.update { current ->
      val chosenAgent =
          current.selectedAgentId.takeIf { id -> agents.any { it.id == id } }
              ?: agents.firstOrNull { it.id == "build" }?.id
              ?: agents.firstOrNull()?.id
              ?: "build"
      val chosenModel =
          current.selectedModelRef
              ?: defaultModel?.toRef()
              ?: models.firstOrNull { it.isFree }?.toRef()
              ?: models.firstOrNull()?.toRef()
      current.copy(
          agents = agents,
          models = models,
          providers = providers,
          credentials = creds,
          selectedAgentId = chosenAgent,
          selectedModelRef = chosenModel,
      )
    }
  }

  private suspend fun reloadSessions(selectFirstIfNone: Boolean = false) {
    val ws = _uiState.value.activeWorkspacePath
    val sessions = runCatching { apiClient.listSessions(ws) }.getOrDefault(emptyList())
    val currentActiveId = _uiState.value.activeSessionId
    val resolvedId =
        when {
          currentActiveId != null && sessions.any { it.id == currentActiveId } -> currentActiveId
          selectFirstIfNone -> sessions.firstOrNull()?.id
          else -> currentActiveId
        }
    val active = sessions.firstOrNull { it.id == resolvedId }
    _uiState.update { state ->
      state.copy(
          sessions = sessions,
          activeSessionId = resolvedId,
          selectedAgentId = active?.agentId ?: state.selectedAgentId,
          selectedModelRef = active?.modelRef ?: state.selectedModelRef,
          isSessionBusy = active?.isBusy ?: false,
      )
    }
    if (resolvedId != null) {
      reloadMessages(resolvedId)
    } else {
      _uiState.update { it.copy(messages = emptyList(), sessionDiffs = emptyList()) }
    }
  }

  private suspend fun reloadMessages(sessionId: String) {
    val msgs = runCatching { apiClient.getSessionMessages(sessionId) }.getOrNull() ?: return
    val diffs = runCatching { apiClient.getSessionDiffs(sessionId) }.getOrDefault(emptyList())
    _uiState.update { current ->
      if (current.activeSessionId == sessionId) {
        current.copy(messages = msgs, sessionDiffs = diffs)
      } else {
        current
      }
    }
  }

  private suspend fun reloadPendingPermissions() {
    val ws = _uiState.value.activeWorkspacePath
    val perms = runCatching { apiClient.listPendingPermissions(ws) }.getOrDefault(emptyList())
    _uiState.update { it.copy(pendingPermissions = perms) }
  }

  // ---- Sessions & Prompts ----

  fun startNewChat() {
    if (!_uiState.value.isServerConnected) {
      _uiState.update {
        it.copy(
            activeSessionId = null,
            messages = emptyList(),
            sessionDiffs = emptyList(),
            drawerOpen = false,
        )
      }
      return
    }
    viewModelScope.launch {
      try {
        val state = _uiState.value
        val created =
            apiClient.createSession(
                directory = state.activeWorkspacePath,
                agentId = state.selectedAgentId,
                modelRef = state.selectedModelRef,
            )
        _uiState.update {
          it.copy(
              sessions = listOf(created) + it.sessions.filterNot { s -> s.id == created.id },
              activeSessionId = created.id,
              messages = emptyList(),
              sessionDiffs = emptyList(),
              isSessionBusy = false,
              drawerOpen = false,
          )
        }
        showToast("New chat started")
      } catch (e: Exception) {
        showToast("Could not create chat: ${e.message ?: "unknown error"}", isError = true)
      }
    }
  }

  fun selectSession(sessionId: String) {
    val chosen = _uiState.value.sessions.firstOrNull { it.id == sessionId }
    _uiState.update {
      it.copy(
          activeSessionId = sessionId,
          selectedAgentId = chosen?.agentId ?: it.selectedAgentId,
          selectedModelRef = chosen?.modelRef ?: it.selectedModelRef,
          isSessionBusy = chosen?.isBusy ?: false,
          drawerOpen = false,
      )
    }
    viewModelScope.launch {
      reloadMessages(sessionId)
      reloadPendingPermissions()
    }
  }

  fun deleteSession(sessionId: String) {
    viewModelScope.launch {
      try {
        apiClient.deleteSession(sessionId)
        val remaining = _uiState.value.sessions.filterNot { it.id == sessionId }
        val nextActive =
            if (_uiState.value.activeSessionId == sessionId) remaining.firstOrNull()?.id
            else _uiState.value.activeSessionId
        _uiState.update {
          it.copy(
              sessions = remaining,
              activeSessionId = nextActive,
              messages = if (nextActive == null) emptyList() else it.messages,
              isSessionBusy = false,
          )
        }
        if (nextActive != null) {
          reloadMessages(nextActive)
        }
        showToast("Conversation deleted")
      } catch (e: Exception) {
        showToast("Could not delete: ${e.message ?: "unknown error"}", isError = true)
      }
    }
  }

  fun sendPrompt(overrideText: String? = null) {
    val text = (overrideText ?: _uiState.value.composerText).trim()
    if (text.isEmpty() || _uiState.value.isSending) return
    if (!_uiState.value.isServerConnected) {
      openOverlay(ActiveOverlay.FIRST_RUN_SETUP)
      showToast("Set up and start OpenCode first", isError = true)
      return
    }
    viewModelScope.launch {
      _uiState.update {
        it.copy(
            isSending = true,
            composerText = if (overrideText == null) "" else it.composerText,
        )
      }
      try {
        val state = _uiState.value
        val sessionId =
            state.activeSessionId
                ?: apiClient
                    .createSession(
                        directory = state.activeWorkspacePath,
                        agentId = state.selectedAgentId,
                        modelRef = state.selectedModelRef,
                    )
                    .also { created ->
                      _uiState.update {
                        it.copy(
                            sessions = listOf(created) + it.sessions,
                            activeSessionId = created.id,
                        )
                      }
                    }
                    .id

        val optimistic =
            OpenCodeMessage.UserMessage(
                id = "pending_${System.currentTimeMillis()}",
                sessionID = sessionId,
                text = text,
                createdAtMs = System.currentTimeMillis(),
            )
        _uiState.update {
          it.copy(
              messages = it.messages + optimistic,
              isSessionBusy = true,
          )
        }
        apiClient.sendPrompt(sessionId, text, _uiState.value.activeWorkspacePath)
        delay(350)
        reloadMessages(sessionId)
      } catch (e: Exception) {
        if (overrideText == null) {
          _uiState.update { it.copy(composerText = text) }
        }
        _uiState.update { it.copy(isSessionBusy = false) }
        showToast("Request failed: ${e.message ?: "unknown error"}", isError = true)
      } finally {
        _uiState.update { it.copy(isSending = false) }
      }
    }
  }

  fun interruptActiveSession() {
    val sid = _uiState.value.activeSessionId ?: return
    viewModelScope.launch {
      try {
        apiClient.interruptSession(sid)
        _uiState.update { it.copy(isSessionBusy = false) }
        showToast("Stopped")
      } catch (e: Exception) {
        showToast("Could not stop: ${e.message ?: "unknown error"}", isError = true)
      }
    }
  }

  fun selectAgent(agentId: String) {
    _uiState.update { it.copy(selectedAgentId = agentId) }
    val sid = _uiState.value.activeSessionId ?: return
    if (!_uiState.value.isServerConnected) return
    viewModelScope.launch {
      runCatching { apiClient.selectAgent(sid, agentId) }
          .onSuccess { showToast("Switched to ${agentId.replaceFirstChar { c -> c.uppercase() }} mode") }
          .onFailure { e -> showToast("Mode switch failed: ${e.message}", isError = true) }
    }
  }

  fun toggleBuildPlanAgent() {
    val next = if (_uiState.value.selectedAgentId.equals("build", ignoreCase = true)) "plan" else "build"
    selectAgent(next)
  }

  fun selectModel(model: OpenCodeModel) {
    val ref = model.toRef()
    _uiState.update { it.copy(selectedModelRef = ref, activeOverlay = ActiveOverlay.NONE) }
    val sid = _uiState.value.activeSessionId
    if (sid != null && _uiState.value.isServerConnected) {
      viewModelScope.launch {
        runCatching { apiClient.selectModel(sid, ref) }
            .onSuccess { showToast("Model: ${model.name}") }
            .onFailure { e -> showToast("Model switch failed: ${e.message}", isError = true) }
      }
    } else {
      showToast("Model: ${model.name}")
    }
  }

  // ---- Permissions ----

  fun replyPermission(request: OpenCodePermissionRequest, decision: PermissionDecision) {
    _uiState.update { current ->
      current.copy(pendingPermissions = current.pendingPermissions.filterNot { it.id == request.id })
    }
    viewModelScope.launch {
      try {
        apiClient.replyPermission(request.sessionID, request.id, decision)
        val label =
            when (decision) {
              PermissionDecision.ONCE -> "Approved once"
              PermissionDecision.ALWAYS -> "Always allowed"
              PermissionDecision.REJECT -> "Declined"
            }
        showToast(label)
      } catch (e: Exception) {
        reloadPendingPermissions()
        showToast("Permission reply failed: ${e.message ?: "unknown error"}", isError = true)
      }
    }
  }

  // ---- Optional Provider API Keys ----

  fun addProviderApiKey(integrationId: String, apiKey: String, label: String) {
    val cleanProvider = integrationId.trim().lowercase()
    val cleanKey = apiKey.trim()
    if (cleanProvider.isBlank() || cleanKey.isBlank()) {
      showToast("Enter both provider ID and API key", isError = true)
      return
    }
    viewModelScope.launch {
      try {
        if (_uiState.value.isServerConnected) {
          apiClient.createApiKeyCredential(
              integrationID = cleanProvider,
              apiKey = cleanKey,
              label = label.ifBlank { cleanProvider },
          )
        }
        val cur = _uiState.value.providerConfig
        val next =
            when (cleanProvider) {
              "anthropic" -> cur.copy(anthropicApiKey = cleanKey)
              "openai" -> cur.copy(openAiApiKey = cleanKey)
              "google", "gemini" -> cur.copy(geminiApiKey = cleanKey)
              "openrouter" -> cur.copy(openRouterApiKey = cleanKey)
              else -> cur
            }
        configStore.save(next)
        _uiState.update { it.copy(providerConfig = next) }
        if (_uiState.value.isServerConnected) reloadCatalog()
        showToast("Saved key for $cleanProvider")
      } catch (e: Exception) {
        showToast("Could not save key: ${e.message ?: "unknown error"}", isError = true)
      }
    }
  }

  fun deleteCredential(credentialId: String) {
    viewModelScope.launch {
      try {
        apiClient.deleteCredential(credentialId)
        reloadCatalog()
        showToast("Credential removed")
      } catch (e: Exception) {
        showToast("Remove failed: ${e.message ?: "unknown error"}", isError = true)
      }
    }
  }

  // ---- App-Private Workspace Folders ----

  fun refreshWorkspaceFolders() {
    viewModelScope.launch {
      val folders =
          withContext(Dispatchers.IO) {
            val root = RuntimeEnvironment.defaultWorkspaceDir(appContext).apply { mkdirs() }
            val result = mutableListOf<WorkspaceFolder>()
            result += folderSummary("Main Workspace", root)
            root.listFiles()
                ?.filter { it.isDirectory && !it.name.startsWith(".") }
                ?.sortedBy { it.name.lowercase() }
                ?.forEach { child -> result += folderSummary(child.name, child) }
            result
          }
      _uiState.update { it.copy(workspaceFolders = folders) }
    }
  }

  private fun folderSummary(displayName: String, dir: File): WorkspaceFolder {
    val entries = dir.listFiles()?.filterNot { it.name.startsWith(".") }.orEmpty()
    return WorkspaceFolder(
        name = displayName,
        absolutePath = dir.absolutePath,
        fileCount = entries.size,
        isGitRepo = File(dir, ".git").exists(),
    )
  }

  fun createWorkspaceFolder(folderName: String) {
    val clean = folderName.trim().replace(Regex("[^A-Za-z0-9._-]"), "-")
    if (clean.isEmpty()) {
      showToast("Enter a folder name", isError = true)
      return
    }
    viewModelScope.launch {
      val dir =
          withContext(Dispatchers.IO) {
            val root = RuntimeEnvironment.defaultWorkspaceDir(appContext).apply { mkdirs() }
            val target = File(root, clean).apply { mkdirs() }
            File(target, "README.md").takeIf { !it.exists() }?.writeText("# $clean\n")
            target
          }
      selectWorkspaceFolder(dir.absolutePath)
      refreshWorkspaceFolders()
      showToast("Created workspace $clean")
    }
  }

  fun selectWorkspaceFolder(path: String) {
    configStore.setActiveWorkspace(path)
    _uiState.update {
      it.copy(
          activeWorkspacePath = path,
          activeSessionId = null,
          messages = emptyList(),
          sessionDiffs = emptyList(),
      )
    }
    OpenCodeEngineManager.refreshDiagnostics(appContext)
    if (_uiState.value.isServerConnected) {
      viewModelScope.launch {
        reloadCatalog()
        reloadSessions(selectFirstIfNone = true)
        reloadPendingPermissions()
      }
    }
  }

  // ---- Real-Time SSE Streaming ----

  private fun startSseLoop() {
    sseJob?.cancel()
    sseJob =
        viewModelScope.launch {
          sseClient.observeEvents().collect { event -> handleSseEvent(event) }
        }
  }

  private fun disconnectSse() {
    sseJob?.cancel()
    sseJob = null
  }

  private fun handleSseEvent(event: OpenCodeSseEvent) {
    when (event) {
      OpenCodeSseEvent.ServerConnected -> {
        _uiState.update { it.copy(isSseLive = true, isServerConnected = true) }
      }
      is OpenCodeSseEvent.SessionCreated,
      is OpenCodeSseEvent.SessionDeleted -> {
        viewModelScope.launch { reloadSessions() }
      }
      is OpenCodeSseEvent.SessionRenamed -> {
        _uiState.update { state ->
          state.copy(
              sessions =
                  state.sessions.map {
                    if (it.id == event.sessionID) it.copy(title = event.title) else it
                  }
          )
        }
      }
      is OpenCodeSseEvent.SessionAgentSelected -> {
        if (event.sessionID == _uiState.value.activeSessionId) {
          _uiState.update { it.copy(selectedAgentId = event.agentId) }
        }
      }
      is OpenCodeSseEvent.SessionModelSelected -> {
        if (event.sessionID == _uiState.value.activeSessionId) {
          _uiState.update { it.copy(selectedModelRef = event.modelRef) }
        }
      }
      is OpenCodeSseEvent.ExecutionStarted -> {
        if (event.sessionID == _uiState.value.activeSessionId) {
          _uiState.update { it.copy(isSessionBusy = true) }
        }
      }
      is OpenCodeSseEvent.ExecutionSucceeded -> {
        if (event.sessionID == _uiState.value.activeSessionId) {
          _uiState.update { it.copy(isSessionBusy = false) }
          viewModelScope.launch {
            reloadMessages(event.sessionID)
            reloadSessions()
          }
        }
      }
      is OpenCodeSseEvent.ExecutionFailed -> {
        if (event.sessionID == _uiState.value.activeSessionId) {
          _uiState.update { it.copy(isSessionBusy = false) }
          showToast(event.errorMessage, isError = true)
          viewModelScope.launch { reloadMessages(event.sessionID) }
        }
      }
      is OpenCodeSseEvent.ExecutionInterrupted -> {
        if (event.sessionID == _uiState.value.activeSessionId) {
          _uiState.update { it.copy(isSessionBusy = false) }
          viewModelScope.launch { reloadMessages(event.sessionID) }
        }
      }
      is OpenCodeSseEvent.StepStarted -> {
        if (event.sessionID != _uiState.value.activeSessionId) return
        ensureAssistantMessage(event.sessionID, event.assistantMessageID, event.agentId, event.modelRef)
      }
      is OpenCodeSseEvent.StepEnded -> {
        if (event.sessionID != _uiState.value.activeSessionId) return
        updateAssistantMessage(event.assistantMessageID) { msg ->
          msg.copy(costUsd = event.costUsd ?: msg.costUsd, completedAtMs = System.currentTimeMillis())
        }
      }
      is OpenCodeSseEvent.StepFailed -> {
        if (event.sessionID != _uiState.value.activeSessionId) return
        updateAssistantMessage(event.assistantMessageID) { msg ->
          msg.copy(errorMessage = event.errorMessage)
        }
      }
      is OpenCodeSseEvent.TextDelta -> {
        if (event.sessionID != _uiState.value.activeSessionId) return
        ensureAssistantMessage(event.sessionID, event.assistantMessageID)
        updateAssistantMessage(event.assistantMessageID) { msg ->
          val parts = msg.parts.toMutableList()
          val idx = parts.indexOfFirst { it is OpenCodeAssistantPart.TextPart && it.ordinal == event.ordinal }
          if (idx >= 0) {
            val prev = parts[idx] as OpenCodeAssistantPart.TextPart
            parts[idx] = prev.copy(text = prev.text + event.delta)
          } else {
            parts += OpenCodeAssistantPart.TextPart(event.ordinal, event.delta)
          }
          msg.copy(parts = parts)
        }
      }
      is OpenCodeSseEvent.TextEnded -> {
        if (event.sessionID != _uiState.value.activeSessionId) return
        ensureAssistantMessage(event.sessionID, event.assistantMessageID)
        updateAssistantMessage(event.assistantMessageID) { msg ->
          val parts = msg.parts.toMutableList()
          val idx = parts.indexOfFirst { it is OpenCodeAssistantPart.TextPart && it.ordinal == event.ordinal }
          val updated = OpenCodeAssistantPart.TextPart(event.ordinal, event.text)
          if (idx >= 0) parts[idx] = updated else parts += updated
          msg.copy(parts = parts)
        }
      }
      is OpenCodeSseEvent.ReasoningDelta -> {
        if (event.sessionID != _uiState.value.activeSessionId) return
        ensureAssistantMessage(event.sessionID, event.assistantMessageID)
        updateAssistantMessage(event.assistantMessageID) { msg ->
          val parts = msg.parts.toMutableList()
          val idx = parts.indexOfFirst { it is OpenCodeAssistantPart.ReasoningPart && it.ordinal == event.ordinal }
          if (idx >= 0) {
            val prev = parts[idx] as OpenCodeAssistantPart.ReasoningPart
            parts[idx] = prev.copy(text = prev.text + event.delta)
          } else {
            parts += OpenCodeAssistantPart.ReasoningPart(event.ordinal, event.delta, System.currentTimeMillis())
          }
          msg.copy(parts = parts)
        }
      }
      is OpenCodeSseEvent.ReasoningEnded -> {
        if (event.sessionID != _uiState.value.activeSessionId) return
        ensureAssistantMessage(event.sessionID, event.assistantMessageID)
        updateAssistantMessage(event.assistantMessageID) { msg ->
          val parts = msg.parts.toMutableList()
          val idx = parts.indexOfFirst { it is OpenCodeAssistantPart.ReasoningPart && it.ordinal == event.ordinal }
          val updated = OpenCodeAssistantPart.ReasoningPart(event.ordinal, event.text, completedMs = System.currentTimeMillis())
          if (idx >= 0) parts[idx] = updated else parts += updated
          msg.copy(parts = parts)
        }
      }
      is OpenCodeSseEvent.ToolInputStarted -> {
        if (event.sessionID != _uiState.value.activeSessionId) return
        ensureAssistantMessage(event.sessionID, event.assistantMessageID)
        updateAssistantMessage(event.assistantMessageID) { msg ->
          val parts = msg.parts.toMutableList()
          if (parts.none { it is OpenCodeAssistantPart.ToolPart && it.id == event.toolId }) {
            parts +=
                OpenCodeAssistantPart.ToolPart(
                    id = event.toolId,
                    name = event.name,
                    status = ToolRunStatus.STREAMING,
                    createdMs = System.currentTimeMillis(),
                )
          }
          msg.copy(parts = parts)
        }
      }
      is OpenCodeSseEvent.ToolCalled -> {
        if (event.sessionID != _uiState.value.activeSessionId) return
        ensureAssistantMessage(event.sessionID, event.assistantMessageID)
        updateAssistantMessage(event.assistantMessageID) { msg ->
          val parts = msg.parts.toMutableList()
          val idx = parts.indexOfFirst { it is OpenCodeAssistantPart.ToolPart && it.id == event.toolId }
          if (idx >= 0) {
            val prev = parts[idx] as OpenCodeAssistantPart.ToolPart
            parts[idx] =
                prev.copy(
                    status = ToolRunStatus.RUNNING,
                    inputSummary = event.inputSummary,
                    rawInputJson = event.rawInputJson,
                )
          } else {
            parts +=
                OpenCodeAssistantPart.ToolPart(
                    id = event.toolId,
                    name = "tool",
                    status = ToolRunStatus.RUNNING,
                    inputSummary = event.inputSummary,
                    rawInputJson = event.rawInputJson,
                    createdMs = System.currentTimeMillis(),
                )
          }
          msg.copy(parts = parts)
        }
      }
      is OpenCodeSseEvent.ToolFinished -> {
        if (event.sessionID != _uiState.value.activeSessionId) return
        updateAssistantMessage(event.assistantMessageID) { msg ->
          val parts = msg.parts.toMutableList()
          val idx = parts.indexOfFirst { it is OpenCodeAssistantPart.ToolPart && it.id == event.toolId }
          if (idx >= 0) {
            val prev = parts[idx] as OpenCodeAssistantPart.ToolPart
            parts[idx] =
                prev.copy(
                    status = if (event.errorMessage != null) ToolRunStatus.ERROR else ToolRunStatus.COMPLETED,
                    outputSummary = event.outputSummary.ifBlank { prev.outputSummary },
                    errorMessage = event.errorMessage,
                    completedMs = System.currentTimeMillis(),
                )
          }
          msg.copy(parts = parts)
        }
      }
      is OpenCodeSseEvent.PermissionAsked -> {
        _uiState.update { state ->
          val filtered = state.pendingPermissions.filterNot { it.id == event.request.id }
          state.copy(pendingPermissions = filtered + event.request)
        }
      }
      is OpenCodeSseEvent.PermissionReplied -> {
        _uiState.update { state ->
          state.copy(pendingPermissions = state.pendingPermissions.filterNot { it.id == event.requestID })
        }
      }
      is OpenCodeSseEvent.CatalogUpdated -> {
        viewModelScope.launch { reloadCatalog() }
      }
      is OpenCodeSseEvent.Unknown -> Unit
    }
  }

  private fun ensureAssistantMessage(
      sessionId: String,
      assistantId: String,
      agentId: String = _uiState.value.selectedAgentId,
      modelRef: OpenCodeModelRef? = _uiState.value.selectedModelRef,
  ) {
    if (assistantId.isBlank()) return
    _uiState.update { state ->
      if (state.messages.any { it.id == assistantId }) return@update state
      val created =
          OpenCodeMessage.AssistantMessage(
              id = assistantId,
              sessionID = sessionId,
              agentId = agentId,
              modelRef = modelRef,
              parts = emptyList(),
              createdAtMs = System.currentTimeMillis(),
          )
      state.copy(messages = state.messages + created)
    }
  }

  private fun updateAssistantMessage(
      assistantId: String,
      transform: (OpenCodeMessage.AssistantMessage) -> OpenCodeMessage.AssistantMessage,
  ) {
    if (assistantId.isBlank()) return
    _uiState.update { state ->
      state.copy(
          messages =
              state.messages.map { msg ->
                if (msg is OpenCodeMessage.AssistantMessage && msg.id == assistantId) {
                  transform(msg)
                } else {
                  msg
                }
              }
      )
    }
  }

  fun showToast(message: String, isError: Boolean = false) {
    _uiState.update { it.copy(toastMessage = message, toastIsError = isError) }
    toastClearJob?.cancel()
    toastClearJob =
        viewModelScope.launch {
          delay(2_800)
          _uiState.update { it.copy(toastMessage = null, toastIsError = false) }
        }
  }

  override fun onCleared() {
    disconnectSse()
    super.onCleared()
  }
}
