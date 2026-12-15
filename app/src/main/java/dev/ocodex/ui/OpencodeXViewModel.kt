package dev.ocodex.ui

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.ocodex.BuildConfig
import dev.ocodex.engine.AgentClockItem
import dev.ocodex.engine.AgentClockPermissions
import dev.ocodex.engine.AgentClockScheduler
import dev.ocodex.engine.AgentClockSessionTarget
import dev.ocodex.engine.AgentClockStatus
import dev.ocodex.engine.AgentClockStore
import dev.ocodex.engine.AgentClockWakeBus
import dev.ocodex.engine.AgentMode
import dev.ocodex.engine.AgentSleepMode
import dev.ocodex.engine.AiProviderEntry
import dev.ocodex.engine.AppThemeMode
import dev.ocodex.engine.ByoakDirectConfig
import dev.ocodex.engine.ByoakHarnessLogger
import dev.ocodex.engine.ByoakHarnessProfile
import dev.ocodex.engine.ChatExportEngine
import dev.ocodex.engine.ChatExportFormat
import dev.ocodex.engine.CloudWorkspaceParser
import dev.ocodex.engine.CloudWorkspaceStatus
import dev.ocodex.engine.EdgeTtsEngine
import dev.ocodex.engine.EdgeVoiceInfo
import dev.ocodex.engine.OfflineNeuralTtsManager
import dev.ocodex.engine.OfflineNeuralVoice
import dev.ocodex.engine.OfflineTtsCatalogState
import dev.ocodex.engine.PreparedExportFile
import dev.ocodex.engine.EngineLogEntry
import dev.ocodex.engine.ProjectSpace
import dev.ocodex.engine.ProjectStore
import dev.ocodex.engine.EngineSnapshot
import dev.ocodex.engine.EngineState
import dev.ocodex.engine.HarnessThreadStore
import dev.ocodex.engine.LogLevel
import dev.ocodex.engine.OpenCodeEngineManager
import dev.ocodex.engine.OpenCodeForegroundService
import dev.ocodex.engine.OpenCodeSwarmObserver
import dev.ocodex.engine.ProviderConfig
import dev.ocodex.engine.RuntimeConfigStore
import dev.ocodex.engine.RuntimeEnvironment
import dev.ocodex.engine.RuntimeSetupManager
import dev.ocodex.engine.SetupSnapshot
import dev.ocodex.engine.SwarmSnapshot
import dev.ocodex.engine.SwarmTask
import dev.ocodex.engine.WorkspaceExporter
import dev.ocodex.opencode.BackgroundJobInfo
import dev.ocodex.opencode.BridgeControlEvent
import dev.ocodex.opencode.BridgeWorkspaceClient
import dev.ocodex.opencode.ByoakDirectClient
import dev.ocodex.opencode.FsEntry
import dev.ocodex.opencode.FsSearchHit
import dev.ocodex.opencode.GitBranchEntry
import dev.ocodex.opencode.GitCommitEntry
import dev.ocodex.opencode.HarnessClient
import dev.ocodex.opencode.HarnessEvent
import dev.ocodex.opencode.OpenCodeAgent
import dev.ocodex.opencode.OpenCodeApiClient
import dev.ocodex.opencode.OpenCodeAssistantPart
import dev.ocodex.opencode.OpenCodeCommand
import dev.ocodex.opencode.OpenCodeCredential
import dev.ocodex.opencode.OpenCodeFileDiff
import dev.ocodex.opencode.OpenCodeForm
import dev.ocodex.opencode.OpenCodeFormAnswers
import dev.ocodex.opencode.OpenCodeMessage
import dev.ocodex.opencode.OpenCodeModel
import dev.ocodex.opencode.OpenCodeModelRef
import dev.ocodex.opencode.OpenCodePermissionRequest
import dev.ocodex.opencode.OpenCodeProvider
import dev.ocodex.opencode.OpenCodeServerInfo
import dev.ocodex.opencode.OpenCodeSession
import dev.ocodex.opencode.OpenCodeSseClient
import dev.ocodex.opencode.OpenCodeSseEvent
import dev.ocodex.opencode.PermissionDecision
import dev.ocodex.opencode.ToolRunStatus
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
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

/**
 * v4.2.2: BYOAK direct-chat delta flush throttle (ms) — coalesces rapid SSE
 * deltas so a fast stream does not recompose the thread on every token.
 */
private const val BYOAK_FLUSH_INTERVAL_MS = 60L

enum class ActiveOverlay {
  NONE,
  WELCOME,
  MODEL_PICKER,
  SETTINGS,
  FIRST_RUN_SETUP,
  // v4.4.0: dedicated BYOAK agent-harness full setup page (own window/tab
  // inside Settings), where the user configures agents, keys and models.
  HARNESS_SETUP,
}

enum class ActivePanel {
  NONE,
  FILES,
  GIT,
  CLOCK,
  SWARM,
}

data class PendingAppCloseState(
    val reason: String,
    val mode: String, // "full" | "minimize"
    val secondsRemaining: Int,
    val blockedBySetting: Boolean = false,
)

/** v5.2.0: a Project-space row for the drawer — registry entry plus live folder stats. */
data class ProjectSummary(
    val project: ProjectSpace,
    val fileCount: Int,
    val isGitRepo: Boolean,
)

data class IngestedFile(
    val displayName: String,
    val workspacePath: String,
    val sizeBytes: Long,
    val isText: Boolean,
)

data class OpenFileState(
    val path: String,
    val name: String,
    val content: String,
    val originalContent: String,
    val editable: Boolean,
    val truncated: Boolean,
    val sizeBytes: Long,
    val loading: Boolean = false,
    val saving: Boolean = false,
) {
  val isDirty: Boolean
    get() = content != originalContent
}

data class FilesPanelState(
    val currentDir: String = "",
    val entries: List<FsEntry> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
    val searchQuery: String = "",
    val searching: Boolean = false,
    val searchResults: List<FsSearchHit> = emptyList(),
    val searchActive: Boolean = false,
    val openFile: OpenFileState? = null,
)

data class GitFileStatus(
    val path: String,
    val origPath: String?,
    val indexState: Char,
    val workState: Char,
) {
  /** Has an index entry that differs from HEAD (or is new in the index). */
  val staged: Boolean
    get() = indexState != ' ' && indexState != '?'

  /** Untracked file ("??" in both columns). */
  val untracked: Boolean
    get() = indexState == '?' && workState == '?'

  /** Working tree differs from the index (or the file is untracked). */
  val hasUnstagedChanges: Boolean
    get() = workState != ' ' && workState != '?'
}

data class GitPanelState(
    val loading: Boolean = false,
    val available: Boolean = true,
    val branch: String = "",
    val statusRaw: String = "",
    val dirtyCount: Int = 0,
    val commits: List<GitCommitEntry> = emptyList(),
    val diffText: String = "",
    val diffExpandedFile: String? = null,
    val cloneUrl: String = "",
    val cloneRunning: Boolean = false,
    val commitMessage: String = "",
    val commitRunning: Boolean = false,
    val error: String? = null,
    // v4.6.0: interactive git — per-file rows, branch picker, pull/push.
    val files: List<GitFileStatus> = emptyList(),
    val branches: List<GitBranchEntry> = emptyList(),
    val newBranchName: String = "",
    val fileOpRunning: Boolean = false,
    val branchOpRunning: Boolean = false,
    val syncRunning: Boolean = false,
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
    val pendingForms: List<OpenCodeForm> = emptyList(),
    val commands: List<OpenCodeCommand> = emptyList(),
    // v5.2.0: Project spaces — persistent folders each holding exactly one chat.
    val projects: List<ProjectSummary> = emptyList(),
    val activeProjectId: String = "",
    val activeWorkspacePath: String = "",
    val composerText: String = "",
    val providerConfig: ProviderConfig = ProviderConfig(),
    val customProviders: List<AiProviderEntry> = emptyList(),
    // v4.2.2 BYOAK direct chat: separate thread so the OpenCode session history
    // is never mixed with the direct-provider conversation.
    val byoakMessages: List<OpenCodeMessage> = emptyList(),
    val byoakConfig: ByoakDirectConfig? = null,
    val byoakModelOptions: List<String> = emptyList(),
    // v4.4.0 BYOAK agent harness: independent agent profiles, each with its own
    // thread and API-key pool; several profiles can stream at the same time.
    val harnessProfiles: List<ByoakHarnessProfile> = emptyList(),
    val activeHarnessProfileId: String = "",
    val harnessThreads: Map<String, List<OpenCodeMessage>> = emptyMap(),
    val harnessBusy: Set<String> = emptySet(),
    val harnessModelOptions: Map<String, List<String>> = emptyMap(),
    val harnessLogs: List<EngineLogEntry> = emptyList(),
    val toastMessage: String? = null,
    val toastIsError: Boolean = false,
    val activePanel: ActivePanel = ActivePanel.NONE,
    val files: FilesPanelState = FilesPanelState(),
    val git: GitPanelState = GitPanelState(),
    val ingestedFiles: List<IngestedFile> = emptyList(),
    // v4.7.0: Workspace export, AI app-close countdown, Agent Clock & local background jobs.
    val isExportingFile: Boolean = false,
    val agentClocks: List<AgentClockItem> = emptyList(),
    val backgroundJobs: List<BackgroundJobInfo> = emptyList(),
    val clockPermissions: AgentClockPermissions = AgentClockPermissions(),
    val pendingAppClose: PendingAppCloseState? = null,
    // v4.8.0+: Microsoft Edge Online Neural TTS + v5.0.3 Native Downloadable Offline Neural TTS.
    val ttsSpeakingMessageId: String? = null,
    val ttsLoadingMessageId: String? = null,
    val ttsUsingOfflineFallback: Boolean = false,
    val ttsEngineLabel: String = "",
    val ttsLastError: String? = null,
    val ttsVoices: List<EdgeVoiceInfo> = EdgeTtsEngine.CURATED_FALLBACK_VOICES,
    val ttsVoicesLoading: Boolean = false,
    val offlineTts: OfflineTtsCatalogState = OfflineTtsCatalogState(),
    // v5.0.0: Agent Swarm multi-bot engine, learned Playbook & Avoid rules.
    val swarm: SwarmSnapshot = SwarmSnapshot(),
    val swarmLoading: Boolean = false,
    // v5.1.0: OpencodeX Cloud Workspace (encrypted GitHub PAT + local scoped proxy).
    val cloudWorkspace: CloudWorkspaceStatus = CloudWorkspaceStatus(),
    val cloudBusy: Boolean = false,
    val cloudActionMessage: String = "",
) {
  val activeSession: OpenCodeSession?
    get() = sessions.firstOrNull { it.id == activeSessionId }

  /**
   * v5.2.0: filesystem root of the CURRENT chat. The Files and Git panels are
   * scoped to exactly this directory — never to a global workspace:
   * - project chat  → the project folder (full source code, downloadable)
   * - normal chat    → the session's own scratch folder (everything that chat
   *                    created; legacy sessions keep their recorded directory)
   * - BYOAK modes    → the engine default workspace (harness tools write there)
   * Blank means the chat has no folder yet (fresh chat, nothing sent).
   */
  val activeChatRoot: String
    get() =
        when {
          providerConfig.agentMode != AgentMode.OPENCODE -> activeWorkspacePath
          activeProjectId.isNotBlank() ->
              projects.firstOrNull { it.project.id == activeProjectId }?.project?.dirPath ?: ""
          else -> activeSession?.directory?.takeIf { it.isNotBlank() } ?: ""
        }

  /**
   * v4.2.2: the messages the chat thread renders. OpenCode mode (default) shows
   * the engine session; BYOAK harness mode shows the active agent profile's
   * thread; BYOAK direct mode shows the direct-provider thread.
   */
  val threadMessages: List<OpenCodeMessage>
    get() =
        when (providerConfig.agentMode) {
          AgentMode.BYOAK_HARNESS -> harnessThreads[activeHarnessProfileId] ?: emptyList()
          AgentMode.BYOAK_DIRECT -> byoakMessages
          else -> messages
        }

  /** v4.4.0: the agent profile currently answering in the chat (harness mode). */
  val activeHarnessProfile: ByoakHarnessProfile?
    get() = harnessProfiles.firstOrNull { it.id == activeHarnessProfileId }

  /**
   * v4.4.0: whether the thread the user is LOOKING AT is streaming. Unlike the
   * single global engine send lock, harness runs are per-profile, so Agent 1
   * can keep working while the user chats with Agent 2.
   */
  val isThreadBusy: Boolean
    get() =
        when (providerConfig.agentMode) {
          AgentMode.BYOAK_HARNESS -> activeHarnessProfileId in harnessBusy
          else -> isSending
        }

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

  /**
   * Remote OpenCode servers are password-protected (HTTP Basic, user `opencode`).
   * In local mode the Go bridge injects those credentials itself, so this is null.
   */
  val remoteBasicPassword: String?
    get() =
        if (isUsingLocalBridge) {
          null
        } else {
          providerConfig.remoteServerPassword.trim().takeIf { it.isNotEmpty() }
        }

  val showFirstRunSetupBanner: Boolean
    get() =
        // v4.4.0: the BYOAK agent harness runs on the bridge alone and needs no
        // first-time engine setup, so the setup banner is suppressed there.
        providerConfig.agentMode != AgentMode.BYOAK_HARNESS &&
            (!providerConfig.setupCompleted || (!isServerConnected && engine.state !is EngineState.Starting))
}

class OpencodeXViewModel(application: Application) : AndroidViewModel(application) {
  private val appContext = application.applicationContext
  private val configStore = RuntimeConfigStore(appContext)

  companion object {
    const val MAX_INGEST_BYTES = 20 * 1024 * 1024
  }

  private val _uiState = MutableStateFlow(ChatUiState())
  val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

  // v4.3.0: full-exit handshake. The ViewModel owns everything that must be
  // stopped (engine, service, notification, in-flight reply); MainActivity
  // observes this flag and then finishes the task and ends the process — a
  // composable can neither finish the activity nor call exitProcess cleanly.
  private val _exitRequested = MutableStateFlow(false)
  val exitRequested: StateFlow<Boolean> = _exitRequested.asStateFlow()

  private val _minimizeRequested = MutableStateFlow(false)
  val minimizeRequested: StateFlow<Boolean> = _minimizeRequested.asStateFlow()

  private val clockStore = AgentClockStore(appContext)
  private val harnessThreadStore = HarnessThreadStore(appContext)
  // v5.2.0: Project-space registry (one folder + one chat per project).
  private val projectStore = ProjectStore(appContext)
  private val edgeTtsEngine = EdgeTtsEngine(appContext) { msg, isErr -> showToast(msg, isError = isErr) }

  private val apiClient =
      OpenCodeApiClient(
          baseUrlProvider = { _uiState.value.activeEndpointUrl },
          authTokenProvider = { _uiState.value.activeBridgeToken },
          useBridgePrefixProvider = { _uiState.value.isUsingLocalBridge },
          basicPasswordProvider = { _uiState.value.remoteBasicPassword },
      )
  private val sseClient =
      OpenCodeSseClient(
          baseUrlProvider = { _uiState.value.activeEndpointUrl },
          authTokenProvider = { _uiState.value.activeBridgeToken },
          useBridgePrefixProvider = { _uiState.value.isUsingLocalBridge },
          basicPasswordProvider = { _uiState.value.remoteBasicPassword },
      )
  private val bridgeClient =
      BridgeWorkspaceClient(
          baseUrlProvider = { _uiState.value.activeEndpointUrl },
          authTokenProvider = { _uiState.value.activeBridgeToken },
      )

  private var sseJob: Job? = null
  private var controlEventsJob: Job? = null
  private var appCloseCountdownJob: Job? = null
  private var toastClearJob: Job? = null
  private var autoRetryJob: Job? = null
  private var lastConnectedEndpoint: String? = null
  private var lastAutoConnectKey: String? = null
  private var cloudRehydratedForBridgeKey: String? = null
  private var lastAutoConnectAttemptMs: Long = 0L
  private var autoConnectFailStreak: Int = 0
  private var activeWakeChainDepth: Int = 0
  @Volatile private var activeClockWakeInProgress: Boolean = false
  private val seenControlEventIds = ConcurrentHashMap.newKeySet<String>()
  private val observedSwarmKeys = ConcurrentHashMap.newKeySet<String>()
  // v4.2.2 BYOAK direct chat: the in-flight client (cancel handle) — one at a time.
  private var byoakClient: ByoakDirectClient? = null

  // v4.4.0 BYOAK agent harness: one cancel handle per running profile — two
  // agents can stream at the same time and Stop only affects the visible one.
  private val harnessClients = ConcurrentHashMap<String, HarnessClient>()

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
          // v4.2.0: first launch shows the one-time feature tour (everything once,
          // then a single Proceed). Returning users who already finished it land
          // straight in a clean chat; a still-unset-up install after the tour
          // falls back to the classic setup sheet.
          activeOverlay =
              when {
                !saved.onboardingCompleted -> ActiveOverlay.WELCOME
                !saved.setupCompleted && saved.remoteServerUrl.isBlank() -> {
                  ActiveOverlay.FIRST_RUN_SETUP
                }
                else -> ActiveOverlay.NONE
              },
      )
    }
    refreshProjects()
    resolveByoakConfig()

    // v4.4.0: load the agent-harness profiles (id, keys, model per agent) and
    // the profile that answers in chat. A stored id that no longer exists
    // (deleted on another run) falls back to the first profile.
    val savedProfiles = configStore.readHarnessProfiles()
    val savedActiveId = configStore.readActiveHarnessProfileId()
    val activeProfileId =
        if (savedProfiles.any { it.id == savedActiveId }) savedActiveId
        else savedProfiles.firstOrNull()?.id.orEmpty()
    val restoredThreads =
        harnessThreadStore.load().filterKeys { id -> savedProfiles.any { it.id == id } }
    _uiState.update {
      it.copy(
          harnessProfiles = savedProfiles,
          activeHarnessProfileId = activeProfileId,
          harnessThreads = restoredThreads,
      )
    }

    viewModelScope.launch {
      OpenCodeEngineManager.snapshot.collectLatest { snap ->
        _uiState.update { it.copy(engine = snap) }
        val remoteConfigured = _uiState.value.providerConfig.remoteServerUrl.isNotBlank()
        if (snap.state is EngineState.Running) {
          startControlEventStream()
          refreshSwarmState(silent = true)
          val bridgeKey = "${snap.state.url}:${snap.state.startedAtMs}"
          if (bridgeKey != cloudRehydratedForBridgeKey) {
            cloudRehydratedForBridgeKey = bridgeKey
            rehydrateCloudWorkspaceIfSaved()
          }
          if (snap.bridgeOnly) {
            // v4.4.0: harness-only runtime — the bridge is live but no OpenCode
            // server sits behind it, so there is nothing to SSE-connect to and
            // no model catalog to load. Files/Git panels still work (bridge).
            lastAutoConnectKey = null
            disconnectSse()
            _uiState.update { it.copy(isServerConnected = false, isSseLive = false) }
            return@collectLatest
          }
          // React only to real engine transitions (url/port changes). The snapshot
          // is re-emitted for EVERY streamed log line too — connecting on each of
          // those emissions caused the v4.0.x 401 request storm on the device.
          val key = "${snap.state.url}:${snap.state.port}"
          if (key != lastAutoConnectKey) {
            lastAutoConnectKey = key
            connectToOpenCodeServer(snap.state.url)
          }
        } else if (!remoteConfigured) {
          lastAutoConnectKey = null
          cloudRehydratedForBridgeKey = null
          disconnectSse()
          stopControlEventStream()
          _uiState.update { it.copy(isServerConnected = false, isSseLive = false) }
        }
      }
    }

    viewModelScope.launch {
      RuntimeSetupManager.snapshot.collectLatest { setupSnap ->
        _uiState.update { it.copy(setup = setupSnap) }
      }
    }

    viewModelScope.launch {
      ByoakHarnessLogger.logs.collectLatest { entries ->
        _uiState.update { it.copy(harnessLogs = entries) }
      }
    }

    AgentClockWakeBus.refresh(appContext)
    refreshAgentClockPermissions()
    viewModelScope.launch {
      AgentClockWakeBus.clocks.collectLatest { items ->
        _uiState.update { it.copy(agentClocks = items) }
      }
    }
    viewModelScope.launch {
      AgentClockWakeBus.pendingWake.collectLatest { pending ->
        if (pending != null) {
          executePendingAgentClockWake(pending)
        }
      }
    }

    viewModelScope.launch {
      edgeTtsEngine.state.collectLatest { tts ->
        _uiState.update {
          it.copy(
              ttsSpeakingMessageId = tts.speakingMessageId,
              ttsLoadingMessageId = tts.loadingMessageId,
              ttsUsingOfflineFallback = tts.usingOfflineFallback,
              ttsEngineLabel = tts.lastEngineLabel,
              ttsLastError = tts.lastError,
          )
        }
      }
    }
    viewModelScope.launch {
      edgeTtsEngine.voices.collectLatest { list ->
        _uiState.update { it.copy(ttsVoices = list) }
      }
    }
    viewModelScope.launch {
      edgeTtsEngine.voicesLoading.collectLatest { loading ->
        _uiState.update { it.copy(ttsVoicesLoading = loading) }
      }
    }
    viewModelScope.launch {
      edgeTtsEngine.offlineManager.state.collectLatest { offline ->
        _uiState.update { it.copy(offlineTts = offline) }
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
      refreshProjects()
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
        refreshProjects()
        refreshCustomProviders()
        if (_uiState.value.isServerConnected) {
          viewModelScope.launch { reloadCatalog() }
        }
      }
      ActiveOverlay.FIRST_RUN_SETUP -> {
        RuntimeSetupManager.syncInitialState(appContext)
      }
      // The tour drives its own state; nothing to pre-load here.
      ActiveOverlay.WELCOME -> Unit
      // v4.4.0: the harness setup tab reads live profile state — nothing to
      // pre-load; the model options arrive via fetchHarnessModels on demand.
      ActiveOverlay.HARNESS_SETUP -> Unit
      ActiveOverlay.NONE -> Unit
    }
  }

  fun closeOverlay() {
    _uiState.update { it.copy(activeOverlay = ActiveOverlay.NONE) }
  }

  /**
   * Finishes the one-time tour: persists the flag so it never shows again and
   * opens a clean chat (or another requested overlay, e.g. Settings when the
   * user jumps straight to "add your API key" from the tour).
   */
  fun completeOnboarding(thenOpen: ActiveOverlay = ActiveOverlay.NONE) {
    configStore.setOnboardingCompleted(true)
    _uiState.update {
      it.copy(
          providerConfig = it.providerConfig.copy(onboardingCompleted = true),
          activeOverlay = thenOpen,
          drawerOpen = false,
      )
    }
    if (thenOpen == ActiveOverlay.SETTINGS) {
      OpenCodeEngineManager.refreshDiagnostics(appContext)
      refreshProjects()
      refreshCustomProviders()
      if (_uiState.value.isServerConnected) {
        viewModelScope.launch { reloadCatalog() }
      }
    }
  }

  /** Replays the tour on demand from Settings ("Show intro again"). */
  fun replayOnboarding() {
    _uiState.update { it.copy(activeOverlay = ActiveOverlay.WELCOME, drawerOpen = false) }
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
      refreshProjects()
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

  /**
   * v4.3.0: the Exit button — a REAL full exit, not a "move task to back":
   * 1. cancel any in-flight reply (BYOAK stream or engine session interrupt),
   * 2. disconnect the live SSE stream,
   * 3. stop the local engine — `stopEngine()` destroys the bridge process; the
   *    Go bridge's SIGTERM handler shuts the native OpenCode server down first,
   * 4. stop the foreground service and remove its notification,
   * then flip `exitRequested` so MainActivity finishes the task and ends the
   * process. Every step is idempotent, so exiting while the engine is already
   * stopped (BYOAK direct chat) is safe.
   */
  fun exitApplication() {
    if (_exitRequested.value) return
    viewModelScope.launch {
      runCatching { stopAllHarnessRuns() }
      runCatching { stopActiveReply() }
      disconnectSse()
      runCatching { OpenCodeEngineManager.stopEngine() }
      runCatching { OpenCodeForegroundService.stop(appContext) }
      runCatching { OpenCodeForegroundService.cancelNotification(appContext) }
      _exitRequested.value = true
    }
  }

  /** v4.4.0: cancels every running harness profile (used by the full exit). */
  private fun stopAllHarnessRuns() {
    harnessClients.values.forEach { runCatching { it.cancel() } }
    harnessClients.clear()
    _uiState.update { it.copy(harnessBusy = emptySet()) }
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

  fun copyHarnessLogs() {
    val logs = ByoakHarnessLogger.formatAll(_uiState.value.harnessLogs)
    copyToClipboard("OpencodeX BYOAK Harness Logs", logs, "BYOAK logs copied")
  }

  fun clearHarnessLogs() {
    ByoakHarnessLogger.clear()
    showToast("BYOAK harness logs cleared")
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

  fun saveRemotePassword(password: String) {
    val updated = _uiState.value.providerConfig.copy(remoteServerPassword = password)
    configStore.save(updated)
    _uiState.update { it.copy(providerConfig = updated) }
    showToast(
        if (password.isBlank()) "Server password cleared" else "Server password saved",
    )
    // Reconnect immediately so the new credentials take effect.
    if (updated.remoteServerUrl.isNotBlank()) {
      connectToOpenCodeServer(updated.remoteServerUrl.trimEnd('/'), force = true)
    }
  }

  fun resetAllLocalSettings() {
    stopLocalEngine()
    configStore.resetAll()
    val defaultWs = RuntimeEnvironment.defaultWorkspaceDir(appContext).absolutePath
    _uiState.update {
      it.copy(
          providerConfig = ProviderConfig(),
          customProviders = emptyList(),
          byoakMessages = emptyList(),
          byoakConfig = null,
          byoakModelOptions = emptyList(),
          harnessProfiles = emptyList(),
          activeHarnessProfileId = "",
          harnessThreads = emptyMap(),
          harnessBusy = emptySet(),
          harnessModelOptions = emptyMap(),
          activeWorkspacePath = defaultWs,
          activeSessionId = null,
          messages = emptyList(),
          sessionDiffs = emptyList(),
          // Everything was erased — including the onboarding flag — so the
          // one-time tour plays again and ends in a clean chat.
          activeOverlay = ActiveOverlay.WELCOME,
      )
    }
    RuntimeSetupManager.syncInitialState(appContext)
    showToast("Settings reset")
  }

  // ---- File & Image Ingest (copies into the private workspace, then references it in the prompt) ----

  fun attachDocumentUri(uri: Uri) {
    viewModelScope.launch {
      val ingest =
          withContext(Dispatchers.IO) {
            runCatching {
              val cr = appContext.contentResolver
              var displayName = "attachment.bin"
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
                        if (size > MAX_INGEST_BYTES) {
                          throw IllegalArgumentException("File too large (max 20 MB)")
                        }
                      }
                    }
                  }
              val rawBytes =
                  cr.openInputStream(uri)?.use { it.readBytes() }
                      ?: throw IllegalStateException("Could not read file")
              if (rawBytes.size > MAX_INGEST_BYTES) {
                throw IllegalArgumentException("File too large (max 20 MB)")
              }
              displayName = displayName.trim().replace(Regex("[^A-Za-z0-9 ._()\\-]"), "_").ifBlank { "attachment.bin" }

              val wsRoot =
                  File(
                      // v5.2.0: attachments belong to the current chat's folder.
                      _uiState.value.activeChatRoot.ifBlank {
                        RuntimeEnvironment.defaultWorkspaceDir(appContext).absolutePath
                      }
                  )
              val attachDir = File(wsRoot, "attachments").apply { mkdirs() }
              val base = displayName.substringBeforeLast('.')
              val ext = displayName.substringAfterLast('.', "")
              var target = File(attachDir, displayName)
              var n = 2
              while (target.exists()) {
                displayName = if (ext.isBlank()) "$base-$n" else "$base-$n.$ext"
                target = File(attachDir, displayName)
                n++
              }
              target.writeBytes(rawBytes)

              val textBlock = buildComposerFileBlock(displayName, rawBytes)
              Triple(displayName, target, textBlock)
            }
          }
      ingest
          .onSuccess { (name, file, block) ->
            _uiState.update {
              it.copy(
                  ingestedFiles =
                      it.ingestedFiles +
                          IngestedFile(
                              displayName = name,
                              workspacePath = file.absolutePath,
                              sizeBytes = file.length(),
                              isText = block != null,
                          )
              )
            }
            if (block != null) {
              appendComposerTemplate(block)
            } else {
              appendComposerTemplate(
                  "Attached \"$name\" — it is saved in my workspace at attachments/$name. Use your file tools on that path when you need it."
              )
            }
            showToast("Saved $name to workspace attachments")
          }
          .onFailure { e ->
            showToast(e.message ?: "Failed to read file", isError = true)
          }
    }
  }

  private fun buildComposerFileBlock(displayName: String, rawBytes: ByteArray): String? {
    if (rawBytes.size > 512 * 1024) return null
    val text = String(rawBytes, StandardCharsets.UTF_8)
    if (text.contains('\u0000')) return null
    if (!looksLikeTextFile(displayName, text)) return null
    val trimmed =
        if (text.length > 20_000) text.take(20_000) + "\n… (truncated)" else text
    val ext = displayName.substringAfterLast('.', "").lowercase()
    return "File: $displayName (saved at attachments/$displayName)\n```$ext\n$trimmed\n```"
  }

  private fun looksLikeTextFile(displayName: String, text: String): Boolean {
    val ext = displayName.substringAfterLast('.', "").lowercase()
    val knownText =
        setOf(
            "txt", "md", "markdown", "json", "yaml", "yml", "toml", "kt", "kts", "java", "py",
            "go", "rs", "c", "h", "cpp", "hpp", "cs", "rb", "php", "sh", "bash", "js", "mjs",
            "cjs", "ts", "tsx", "jsx", "html", "css", "scss", "xml", "gradle", "properties",
            "csv", "sql", "ini", "conf", "log", "dart", "swift", "env", "gitignore", "lock",
        )
    val knownBinary =
        setOf(
            "png", "jpg", "jpeg", "gif", "webp", "bmp", "heic", "pdf", "zip", "apk", "aab",
            "mp4", "mp3", "wav", "ogg", "bin", "so", "class", "jar", "7z", "gz", "tar", "rar",
        )
    if (ext in knownText) return true
    if (ext in knownBinary) return false
    val sample = text.take(2_000)
    if (sample.isEmpty()) return true
    val printable = sample.count { !it.isISOControl() || it == '\n' || it == '\t' || it == '\r' }
    return printable.toFloat() / sample.length.toFloat() > 0.9f
  }

  fun exportActiveSessionMarkdown(): String? {
    val state = _uiState.value
    val msgs = state.threadMessages
    if (msgs.isEmpty()) return null
    val title =
        when (state.providerConfig.agentMode) {
          AgentMode.BYOAK_HARNESS -> {
            val prof = state.activeHarnessProfile
            "BYOAK Harness${prof?.let { " — ${it.displayName} · ${it.model}" } ?: ""}"
          }
          AgentMode.BYOAK_DIRECT -> {
            val cfg = state.byoakConfig
            "BYOAK direct chat${cfg?.let { " — ${it.displayName} · ${it.model}" } ?: ""}"
          }
          AgentMode.OPENCODE -> state.activeSession?.title ?: "OpenCode session"
        }
    val body =
        msgs.joinToString("\n\n---\n\n") { m ->
          when (m) {
            is OpenCodeMessage.UserMessage -> "### User\n\n${m.text}"
            is OpenCodeMessage.AssistantMessage -> {
              val txt =
                  m.parts
                      .filterIsInstance<OpenCodeAssistantPart.TextPart>()
                      .joinToString("\n\n") { it.text }
              "### ${m.agentId.ifBlank { "Assistant" }}\n\n$txt"
            }
            is OpenCodeMessage.LedgerNote -> "_${m.summary}_"
          }
        }
    return "# $title\n\n$body\n"
  }

  fun copyFullConversation() {
    val md = exportActiveSessionMarkdown()
    if (md != null) {
      copyToClipboard("OpencodeX Chat", md, "Full chat copied")
    } else {
      showToast("No messages to copy yet", isError = true)
    }
  }

  private fun activeExportTitle(): String {
    val state = _uiState.value
    return when (state.providerConfig.agentMode) {
      AgentMode.BYOAK_HARNESS -> state.activeHarnessProfile?.displayName ?: "BYOAK Harness"
      AgentMode.BYOAK_DIRECT -> state.byoakConfig?.displayName ?: "BYOAK Chat"
      AgentMode.OPENCODE -> state.activeSession?.title?.ifBlank { "OpenCode Chat" } ?: "OpenCode Chat"
    }
  }

  fun shareAssistantMessage(message: OpenCodeMessage.AssistantMessage) {
    val body = ChatExportEngine.extractMessageBody(message)
    if (body.isBlank()) {
      showToast("Nothing to share in this reply", isError = true)
      return
    }
    runCatching {
      ChatExportEngine.sharePlainText(
          context = getApplication(),
          subject = activeExportTitle(),
          text = body,
      )
    }.onFailure { err ->
      showToast("Could not open share sheet: ${err.message ?: "error"}", isError = true)
    }
  }

  fun prepareAssistantExport(
      message: OpenCodeMessage.AssistantMessage,
      format: ChatExportFormat,
      onReady: (PreparedExportFile) -> Unit,
  ) {
    val body = ChatExportEngine.extractMessageBody(message)
    if (body.isBlank()) {
      showToast("Nothing to export in this reply", isError = true)
      return
    }
    val title = activeExportTitle()
    viewModelScope.launch {
      val result =
          withContext(Dispatchers.IO) {
            runCatching {
              ChatExportEngine.prepareExportFile(
                  context = getApplication(),
                  title = title,
                  message = message,
                  format = format,
              )
            }
          }
      result
          .onSuccess { prepared -> onReady(prepared) }
          .onFailure { err ->
            showToast(
                "Export ${format.displayLabel} failed: ${err.message ?: "unknown error"}",
                isError = true,
            )
          }
    }
  }

  fun savePreparedExportToUri(prepared: PreparedExportFile, destUri: Uri) {
    viewModelScope.launch {
      val result =
          withContext(Dispatchers.IO) {
            runCatching { ChatExportEngine.copyExportToUri(getApplication(), prepared, destUri) }
          }
      result
          .onSuccess { bytes ->
            val kb = (bytes / 1024L).coerceAtLeast(1L)
            showToast("Saved ${prepared.fileName} (${kb} KB)")
          }
          .onFailure { err ->
            showToast("Save failed: ${err.message ?: "could not write file"}", isError = true)
          }
    }
  }

  fun sharePreparedExport(prepared: PreparedExportFile) {
    runCatching { ChatExportEngine.sharePreparedFile(getApplication(), prepared) }
        .onFailure { err ->
          showToast("Could not share file: ${err.message ?: "error"}", isError = true)
        }
  }

  // ---- Server Connection & Sync ----

  fun reconnectNow() {
    connectToOpenCodeServer(_uiState.value.activeEndpointUrl, force = true)
  }

  private fun autoRetryDelayMs(): Long =
      (1_000L shl autoConnectFailStreak.coerceAtMost(5)).coerceAtMost(30_000L)

  private fun connectToOpenCodeServer(endpoint: String, force: Boolean = false) {
    if (!force) {
      if (lastConnectedEndpoint == endpoint && _uiState.value.isServerConnected) return
      // Auto attempts are rate-limited with exponential backoff (1s → 30s) so a
      // failing engine can never turn into another request storm.
      val now = System.currentTimeMillis()
      if (now - lastAutoConnectAttemptMs < autoRetryDelayMs()) return
      lastAutoConnectAttemptMs = now
    } else {
      lastAutoConnectAttemptMs = System.currentTimeMillis()
    }
    lastConnectedEndpoint = endpoint
    viewModelScope.launch {
      _uiState.update { it.copy(isSyncing = true) }
      try {
        val info = apiClient.getServerInfo()
        _uiState.update { it.copy(serverInfo = info, isServerConnected = true) }
        autoConnectFailStreak = 0
        autoRetryJob?.cancel()
        reloadCatalog()
        reloadSessions(selectFirstIfNone = true)
        reloadPendingPermissions()
        reloadPendingForms()
        startSseLoop()
      } catch (e: Exception) {
        autoConnectFailStreak++
        _uiState.update { it.copy(isServerConnected = false) }
        if (force) {
          showToast("Could not connect: ${e.message ?: "connection refused"}", isError = true)
        } else {
          scheduleAutoRetry(endpoint)
        }
      } finally {
        _uiState.update { it.copy(isSyncing = false) }
      }
    }
  }

  private fun scheduleAutoRetry(endpoint: String) {
    val delayMs = autoRetryDelayMs()
    autoRetryJob?.cancel()
    autoRetryJob =
        viewModelScope.launch {
          delay(delayMs)
          if (!_uiState.value.isServerConnected && lastConnectedEndpoint == endpoint) {
            connectToOpenCodeServer(endpoint)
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
    val cmds = runCatching { apiClient.listCommands(ws) }.getOrDefault(emptyList())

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
          commands = cmds,
          selectedAgentId = chosenAgent,
          selectedModelRef = chosenModel,
      )
    }
  }

  private suspend fun reloadSessions(selectFirstIfNone: Boolean = false) {
    // v5.2.0: chats live in their own directories now (projects + per-chat
    // scratch folders), so aggregate the engine session list across all of them.
    val defaultWs = RuntimeEnvironment.defaultWorkspaceDir(appContext).absolutePath
    val dirs =
        buildList {
          add(defaultWs)
          _uiState.value.projects.forEach { add(it.project.dirPath) }
        }
            .distinct()
    val sessions =
        dirs.flatMap { dir ->
              runCatching { apiClient.listSessions(dir) }.getOrDefault(emptyList())
            }
            .distinctBy { it.id }
            .sortedByDescending { it.updatedAtMs }
    // While an Agent Clock wake-up is explicitly resolving its target session,
    // only refresh the sessions list — never overwrite activeSessionId out from under it.
    if (activeClockWakeInProgress) {
      _uiState.update { it.copy(sessions = sessions) }
      return
    }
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
        current.copy(messages = msgs.sortedChronologically(), sessionDiffs = diffs)
      } else {
        current
      }
    }
  }

  private suspend fun reloadPendingPermissions() {
    val ws = promptScopedDirectory()
    val perms = runCatching { apiClient.listPendingPermissions(ws) }.getOrDefault(emptyList())
    _uiState.update { it.copy(pendingPermissions = perms) }
  }

  private suspend fun reloadPendingForms() {
    val ws = promptScopedDirectory()
    val forms = runCatching { apiClient.listPendingForms(ws) }.getOrDefault(emptyList())
    _uiState.update { it.copy(pendingForms = forms) }
  }

  // ---- Sessions & Prompts ----

  fun startNewChat() {
    if (!_uiState.value.isServerConnected) {
      _uiState.update {
        it.copy(
            activeSessionId = null,
            messages = emptyList(),
            sessionDiffs = emptyList(),
            // v4.2.2: in BYOAK direct mode "New chat" clears the direct thread.
            // v4.4.0: in harness mode it clears the ACTIVE agent's thread.
            byoakMessages =
                if (_uiState.value.providerConfig.agentMode == AgentMode.BYOAK_DIRECT) {
                  emptyList()
                } else {
                  it.byoakMessages
                },
            harnessThreads =
                if (_uiState.value.providerConfig.agentMode == AgentMode.BYOAK_HARNESS && _uiState.value.activeHarnessProfileId.isNotBlank()) {
                  it.harnessThreads + (_uiState.value.activeHarnessProfileId to emptyList())
                } else {
                  it.harnessThreads
                },
            drawerOpen = false,
        )
      }
      return
    }
    // v4.2.2: BYOAK direct / v4.4.0 harness mode have no engine session —
    // "New chat" just clears the active thread instead of talking to the engine.
    if (_uiState.value.providerConfig.agentMode == AgentMode.BYOAK_DIRECT) {
      _uiState.update {
        it.copy(byoakMessages = emptyList(), isSessionBusy = false, drawerOpen = false)
      }
      showToast("New chat started")
      return
    }
    if (_uiState.value.providerConfig.agentMode == AgentMode.BYOAK_HARNESS) {
      val id = _uiState.value.activeHarnessProfileId
      _uiState.update {
        it.copy(
            harnessThreads = if (id.isNotBlank()) it.harnessThreads + (id to emptyList()) else it.harnessThreads,
            isSessionBusy = false,
            drawerOpen = false,
        )
      }
      harnessThreadStore.save(_uiState.value.harnessThreads)
      showToast("New chat started")
      return
    }
    viewModelScope.launch {
      try {
        val state = _uiState.value
        val created =
            apiClient.createSession(
                // v5.2.0: a new chat is a NORMAL chat — it gets its own scratch
                // folder, never a shared workspace.
                directory = withContext(Dispatchers.IO) { newChatDirectory() },
                agentId = state.selectedAgentId,
                modelRef = state.selectedModelRef,
            )
        _uiState.update {
          it.copy(
              sessions = listOf(created) + it.sessions.filterNot { s -> s.id == created.id },
              activeSessionId = created.id,
              activeProjectId = "",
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
    // v5.2.0: if this chat belongs to a Project, mark the project active so the
    // Files/Git panels scope to the project folder; otherwise clear it.
    val owningProjectId =
        _uiState.value.projects.firstOrNull { it.project.sessionId == sessionId }?.project?.id
            ?: ""
    _uiState.update {
      it.copy(
          activeSessionId = sessionId,
          activeProjectId = owningProjectId,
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
    // The Files panel follows the chat: re-scope it to the selected chat's dir.
    if (_uiState.value.activePanel == ActivePanel.FILES) {
      val root = _uiState.value.activeChatRoot
      if (root.isNotBlank()) {
        _uiState.update { it.copy(files = FilesPanelState(currentDir = root)) }
        browseFiles(root)
      }
    }
  }

  fun deleteSession(sessionId: String) {
    viewModelScope.launch {
      try {
        // v5.2.0: capture the session before removal so its scratch folder can
        // be pruned if the chat never created anything in it.
        val removed = _uiState.value.sessions.firstOrNull { it.id == sessionId }
        apiClient.deleteSession(sessionId)
        // If the deleted chat belonged to a project, unbind the project chat.
        projectStore.clearSessionFor(sessionId)
        refreshProjects()
        val remaining = _uiState.value.sessions.filterNot { it.id == sessionId }
        val nextActive =
            if (_uiState.value.activeSessionId == sessionId) remaining.firstOrNull()?.id
            else _uiState.value.activeSessionId
        _uiState.update {
          it.copy(
              sessions = remaining,
              activeSessionId = nextActive,
              activeProjectId =
                  when {
                    _uiState.value.activeProjectId.isBlank() -> ""
                    _uiState.value.projects.any { p -> p.project.sessionId == nextActive } ->
                        _uiState.value.activeProjectId
                    else ->
                        _uiState.value.projects
                            .firstOrNull { p -> p.project.sessionId.isNotBlank() &&
                                remaining.any { s -> s.id == p.project.sessionId } }
                            ?.project?.id
                            ?: ""
                  },
              messages = if (nextActive == null) emptyList() else it.messages,
              isSessionBusy = false,
          )
        }
        if (nextActive != null) {
          reloadMessages(nextActive)
        }
        // Prune the chat's own scratch folder ONLY if it is completely empty —
        // anything the chat created is user data and stays on disk.
        removed?.directory?.takeIf { it.isNotBlank() }?.let { dirPath ->
          withContext(Dispatchers.IO) {
            val sessionsRoot =
                RuntimeEnvironment.chatSessionsRootDir(appContext).canonicalPath
            val dir = File(dirPath)
            val inside =
                runCatching { dir.canonicalPath.startsWith(sessionsRoot + File.separator) }
                    .getOrDefault(false)
            if (inside && dir.isDirectory && dir.listFiles()?.isEmpty() == true) {
              dir.delete()
            }
          }
        }
        showToast("Conversation deleted")
      } catch (e: Exception) {
        showToast("Could not delete: ${e.message ?: "unknown error"}", isError = true)
      }
    }
  }

  fun sendPrompt(overrideText: String? = null, explicitSessionId: String? = null) {
    val text = (overrideText ?: _uiState.value.composerText).trim()
    if (text.isEmpty()) return
    // v4.2.2: BYOAK direct mode routes the composer straight to the user's own
    // OpenAI-compatible provider — the local engine is NOT required for this
    // chat path (that is the point of the opt-in second agent system).
    // v4.4.0: harness mode routes to the agentic tool loop of the ACTIVE
    // profile; the guard is per-profile so a second agent can send while the
    // first is still working ("2 agents doing different tasks").
    when (_uiState.value.providerConfig.agentMode) {
      AgentMode.BYOAK_DIRECT -> {
        if (_uiState.value.isSending) return
        sendByoakPrompt(text, clearComposer = overrideText == null)
        return
      }
      AgentMode.BYOAK_HARNESS -> {
        if (_uiState.value.activeHarnessProfileId in _uiState.value.harnessBusy) return
        sendHarnessPrompt(text, clearComposer = overrideText == null)
        return
      }
      else -> if (_uiState.value.isSending) return
    }
    if (!_uiState.value.isServerConnected) {
      // v4.0.x jumped straight to the first-run setup sheet here, yanking the user
      // out of the chat on every submit while the engine was still booting or
      // reconnecting. Keep the draft in the composer, kick a reconnect / engine
      // boot, and let the user stay in the chat.
      showToast("Engine is not connected yet — connecting…", isError = true)
      when (_uiState.value.engine.state) {
        is EngineState.Running -> reconnectNow()
        else -> startLocalEngine()
      }
      return
    }
    viewModelScope.launch {
      _uiState.update {
        it.copy(
            isSending = true,
            composerText = if (overrideText == null) "" else it.composerText,
        )
      }
      // Session creation is resolved before the guarded block so its id stays in
      // scope for the delivery re-check below (a `val` inside try{} is not
      // visible from catch{} in Kotlin).
      val sessionId =
          try {
            explicitSessionId?.takeIf { it.isNotBlank() } ?: ensureActiveSession()
          } catch (e: Exception) {
            if (overrideText == null) {
              _uiState.update { it.copy(composerText = text) }
            }
            _uiState.update { it.copy(isSessionBusy = false) }
            showToast("Could not open a chat: ${e.message ?: "unknown error"}", isError = true)
            return@launch
          }
      try {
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
        apiClient.sendPrompt(sessionId, text, promptScopedDirectory())
        delay(350)
        reloadMessages(sessionId)
      } catch (e: Exception) {
        // A failed POST does not always mean a failed prompt: a timeout or a
        // dropped connection can happen AFTER the engine accepted the request
        // and started generating. If the session is actually running now, treat
        // the prompt as delivered and keep the composer clear — restoring the
        // draft invites a second send of the same text, i.e. the user pays for
        // the prompt twice. Only restore it when the engine really rejected it.
        val delivered =
            runCatching {
              apiClient.listSessions(promptScopedDirectory())
                  .any { it.id == sessionId && it.isBusy }
            }.getOrDefault(false)
        if (delivered) {
          _uiState.update { it.copy(isSessionBusy = true) }
          showToast("Sent — connection hiccup while confirming; the reply keeps streaming")
        } else {
          if (overrideText == null) {
            _uiState.update { it.copy(composerText = text) }
          }
          _uiState.update { it.copy(isSessionBusy = false) }
          showToast("Request failed: ${e.message ?: "unknown error"}", isError = true)
        }
      } finally {
        _uiState.update { it.copy(isSending = false) }
      }
    }
  }

  /** Reuses the active session or creates one with the selected agent/model. */
  private suspend fun ensureActiveSession(): String {
    val state = _uiState.value
    state.activeSessionId?.let { return it }
    val created =
        apiClient.createSession(
            directory = withContext(Dispatchers.IO) { newChatDirectory() },
            agentId = state.selectedAgentId,
            modelRef = state.selectedModelRef,
        )
    _uiState.update {
      it.copy(
          sessions = listOf(created) + it.sessions,
          activeSessionId = created.id,
          activeProjectId = "",
      )
    }
    return created.id
  }

  // ---- Agent questions (forms) ----

  fun replyForm(form: OpenCodeForm, answers: OpenCodeFormAnswers) {
    viewModelScope.launch {
      try {
        apiClient.replyForm(form.sessionID, form.id, answers)
        _uiState.update { state ->
          state.copy(pendingForms = state.pendingForms.filterNot { it.id == form.id })
        }
        showToast("Answer sent")
      } catch (e: Exception) {
        showToast("Could not send answer: ${e.message ?: "unknown error"}", isError = true)
      }
    }
  }

  fun cancelForm(form: OpenCodeForm) {
    viewModelScope.launch {
      runCatching { apiClient.cancelForm(form.sessionID, form.id) }
          .onSuccess {
            _uiState.update { state ->
              state.copy(pendingForms = state.pendingForms.filterNot { it.id == form.id })
            }
          }
          .onFailure { e -> showToast("Could not dismiss: ${e.message}", isError = true) }
    }
  }

  // ---- Slash commands ----

  /** Runs a registered command (`/name arguments`) in the active session. */
  fun runCommand(name: String, arguments: String) {
    // Guard against firing a command while a prompt/request is still in flight —
    // two concurrent submissions to one session is exactly the duplicated-cost
    // bug class we keep out of this app.
    if (_uiState.value.isSending) return
    // v4.2.2: slash commands are an OpenCode-engine capability; in BYOAK direct
    // chat there is no engine session to run them in.
    // v4.4.0: the harness has its own native tools instead of slash commands.
    if (_uiState.value.providerConfig.agentMode == AgentMode.BYOAK_DIRECT ||
        _uiState.value.providerConfig.agentMode == AgentMode.BYOAK_HARNESS) {
      showToast(
          "Slash commands run with the OpenCode engine — switch the agent system in Settings",
          isError = true,
      )
      return
    }
    if (!_uiState.value.isServerConnected) {
      showToast("Engine is not connected yet — connecting…", isError = true)
      when (_uiState.value.engine.state) {
        is EngineState.Running -> reconnectNow()
        else -> startLocalEngine()
      }
      return
    }
    viewModelScope.launch {
      _uiState.update { it.copy(isSending = true) }
      try {
        val sessionId = ensureActiveSession()
        apiClient.runCommand(sessionId, name, arguments)
        _uiState.update { it.copy(isSessionBusy = true) }
        delay(350)
        reloadMessages(sessionId)
        showToast("/$name sent")
      } catch (e: Exception) {
        showToast("Command failed: ${e.message ?: "unknown error"}", isError = true)
      } finally {
        _uiState.update { it.copy(isSending = false) }
      }
    }
  }

  // ---- Session maintenance (web-UI parity) ----

  fun compactActiveSession() {
    val sid = _uiState.value.activeSessionId ?: return
    if (!_uiState.value.isServerConnected) {
      showToast("Engine is not connected", isError = true)
      return
    }
    viewModelScope.launch {
      runCatching { apiClient.compactSession(sid) }
          .onSuccess { showToast("Compacting this session…") }
          .onFailure { showToast("Compact failed: ${it.message}", isError = true) }
    }
  }

  fun forkActiveSession() {
    val sid = _uiState.value.activeSessionId ?: return
    if (!_uiState.value.isServerConnected) {
      showToast("Engine is not connected", isError = true)
      return
    }
    viewModelScope.launch {
      runCatching { apiClient.forkSession(sid) }
          .onSuccess { created ->
            _uiState.update {
              it.copy(sessions = listOf(created) + it.sessions, activeSessionId = created.id)
            }
            reloadMessages(created.id)
            showToast("Forked — now working on the copy")
          }
          .onFailure { showToast("Fork failed: ${it.message}", isError = true) }
    }
  }

  fun branchFromMessage(message: OpenCodeMessage.AssistantMessage) {
    val state = _uiState.value
    when (state.providerConfig.agentMode) {
      AgentMode.OPENCODE -> {
        val sid = state.activeSessionId
        if (sid == null || !state.isServerConnected) {
          showToast("OpenCode engine is not connected", isError = true)
          return
        }
        viewModelScope.launch {
          runCatching { apiClient.forkSession(sid, message.id) }
              .onSuccess { created ->
                _uiState.update {
                  it.copy(sessions = listOf(created) + it.sessions, activeSessionId = created.id)
                }
                reloadMessages(created.id)
                showToast("Branched into new chat")
              }
              .onFailure { err ->
                showToast("Branch failed: ${err.message ?: "error"}", isError = true)
              }
        }
      }
      AgentMode.BYOAK_HARNESS -> {
        val pid = state.activeHarnessProfileId
        if (pid.isBlank()) {
          showToast("No active BYOAK Harness profile", isError = true)
          return
        }
        val current = state.harnessThreads[pid].orEmpty()
        val cutIndex = current.indexOfFirst { it.id == message.id }
        val sliced = if (cutIndex >= 0) current.subList(0, cutIndex + 1) else current
        val marker =
            OpenCodeMessage.LedgerNote(
                id = "branch_${System.currentTimeMillis()}",
                sessionID = pid,
                kind = "branch",
                summary = "Branched in new thread from this reply",
                createdAtMs = System.currentTimeMillis(),
            )
        val updated = state.harnessThreads + (pid to (sliced + marker))
        _uiState.update { it.copy(harnessThreads = updated) }
        harnessThreadStore.save(updated)
        showToast("Branched from this reply")
      }
      AgentMode.BYOAK_DIRECT -> {
        val current = state.byoakMessages
        val cutIndex = current.indexOfFirst { it.id == message.id }
        val sliced = if (cutIndex >= 0) current.subList(0, cutIndex + 1) else current
        val marker =
            OpenCodeMessage.LedgerNote(
                id = "branch_${System.currentTimeMillis()}",
                sessionID = "byoak_direct",
                kind = "branch",
                summary = "Branched in new chat from this reply",
                createdAtMs = System.currentTimeMillis(),
            )
        _uiState.update { it.copy(byoakMessages = sliced + marker) }
        showToast("Branched from this reply")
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

  // ---- v4.2.2 Agent system: OpenCode (default/primary) vs BYOAK direct chat ----

  /** Silent re-resolution of the BYOAK direct endpoint from the saved settings. */
  private fun resolveByoakConfig() {
    viewModelScope.launch {
      val cfg = _uiState.value.providerConfig
      val resolved =
          withContext(Dispatchers.IO) {
            RuntimeEnvironment.resolveByoakDirectConfig(appContext, cfg)
          }
      _uiState.update { it.copy(byoakConfig = resolved) }
    }
  }

  /** Settings switch: OpenCode stays the primary agent; BYOAK modes are opt-in. */
  fun setAgentMode(mode: AgentMode) {
    val updated = _uiState.value.providerConfig.copy(agentMode = mode)
    configStore.setAgentMode(mode)
    _uiState.update { it.copy(providerConfig = updated) }
    viewModelScope.launch {
      val resolved =
          withContext(Dispatchers.IO) {
            RuntimeEnvironment.resolveByoakDirectConfig(appContext, updated)
          }
      _uiState.update { it.copy(byoakConfig = resolved) }
      when (mode) {
        AgentMode.OPENCODE -> showToast("OpenCode agent (default) — the full coding engine answers")
        AgentMode.BYOAK_HARNESS -> {
          val profile = _uiState.value.activeHarnessProfile
          ByoakHarnessLogger.info(
              if (profile == null) "Switched to BYOAK Harness mode (no agent profile configured yet)"
              else "Switched to BYOAK Harness mode — active agent: ${profile.displayName} (${profile.providerId}/${profile.model.ifBlank { "no model" }}, ${profile.keyCount} keys)",
          )
          showToast(
              if (profile == null) "BYOAK agent harness — create an agent in Settings → BYOAK harness"
              else "BYOAK agent harness — ${profile.displayName} · ${profile.model.ifBlank { "pick a model" }}",
          )
          // Boot the bridge-only harness runtime (no 50s OpenCode wait) so the
          // first send is ready immediately.
          if (!OpenCodeEngineManager.isEngineAlive()) {
            ByoakHarnessLogger.info("Starting local Go bridge runtime for BYOAK Harness (127.0.0.1:${BuildConfig.BRIDGE_PORT})…")
            val ok = withContext(Dispatchers.IO) { OpenCodeEngineManager.startBridgeOnlyBlocking(appContext) }
            if (ok) {
              ByoakHarnessLogger.info("BYOAK bridge runtime ready on 127.0.0.1:${BuildConfig.BRIDGE_PORT}")
            } else {
              ByoakHarnessLogger.error("Failed to start local Go bridge runtime for BYOAK Harness")
            }
          }
        }
        AgentMode.BYOAK_DIRECT -> {
            ByoakHarnessLogger.info(
                if (resolved == null) "Switched to BYOAK Direct mode (pick provider & model)"
                else "Switched to BYOAK Direct mode — ${resolved.displayName} · ${resolved.model}",
            )
            if (resolved == null) {
              showToast("BYOAK direct chat — now pick a provider & model below")
            } else {
              showToast("BYOAK direct chat — ${resolved.displayName} · ${resolved.model}")
            }
        }
      }
    }
  }

  /** Switching provider resets the model — every provider has its own model IDs. */
  fun setByoakProvider(providerId: String) {
    val updated = _uiState.value.providerConfig.copy(byoakProviderId = providerId, byoakModel = "")
    configStore.setByoakTarget(providerId, "")
    _uiState.update { it.copy(providerConfig = updated, byoakModelOptions = emptyList()) }
    resolveByoakConfig()
  }

  fun setByoakModel(model: String) {
    val updated = _uiState.value.providerConfig.copy(byoakModel = model)
    configStore.setByoakTarget(updated.byoakProviderId, model)
    _uiState.update { it.copy(providerConfig = updated) }
    resolveByoakConfig()
  }

  /** Fetches the endpoint's model list (GET /models) for the BYOAK model picker. */
  fun fetchByoakModels() {
    val pc = _uiState.value.providerConfig
    viewModelScope.launch {
      val listing =
          withContext(Dispatchers.IO) {
            RuntimeEnvironment.resolveByoakDirectConfig(appContext, pc, requireModel = false)
          }
      if (listing == null) {
        showToast("Save a key for this provider first (BYOAK section above)", isError = true)
        return@launch
      }
      val result = withContext(Dispatchers.IO) { ByoakDirectClient(listing).fetchModels() }
      result
          .onSuccess { ids ->
            _uiState.update { it.copy(byoakModelOptions = ids) }
            showToast("${ids.size} models fetched — tap one to use it")
          }
          .onFailure { e ->
            showToast(
                "Could not list models: ${e.message ?: "unknown error"} — type the model ID manually",
                isError = true,
            )
          }
    }
  }

  /** Composer stop button: routes to whichever agent system is answering. */
  fun stopActiveReply() {
    when (_uiState.value.providerConfig.agentMode) {
      AgentMode.BYOAK_HARNESS -> {
        // Stop only the visible agent's run — the other agent keeps working.
        val id = _uiState.value.activeHarnessProfileId
        harnessClients[id]?.cancel()
      }
      AgentMode.BYOAK_DIRECT -> byoakClient?.cancel()
      else -> interruptActiveSession()
    }
  }

  // ---- v4.4.0 BYOAK agent harness: profiles, keys, model fetch, agent runs ----

  /**
   * Persists [profiles] and mirrors them into the UI state. Every harness
   * mutation funnels through here so SharedPreferences and the composable
   * tree never disagree.
   */
  private fun commitHarnessProfiles(profiles: List<ByoakHarnessProfile>) {
    val ok = configStore.writeHarnessProfiles(profiles)
    _uiState.update {
      it.copy(
          harnessProfiles = profiles,
          activeHarnessProfileId =
              if (profiles.any { p -> p.id == it.activeHarnessProfileId }) it.activeHarnessProfileId
              else profiles.firstOrNull()?.id.orEmpty(),
      )
    }
    if (!ok) showToast("Could not save the agent profile locally", isError = true)
  }

  private fun updateHarnessProfile(id: String, transform: (ByoakHarnessProfile) -> ByoakHarnessProfile) {
    val profiles = _uiState.value.harnessProfiles
    if (profiles.none { it.id == id }) return
    commitHarnessProfiles(profiles.map { if (it.id == id) transform(it) else it })
  }

  /** Creates a new agent profile (Settings → BYOAK agent harness → + agent). */
  fun addHarnessProfile(name: String, providerId: String, customBaseUrl: String, providerType: String) {
    val profiles = _uiState.value.harnessProfiles
    if (profiles.size >= ByoakHarnessProfile.MAX_PROFILES) {
      showToast("Up to ${ByoakHarnessProfile.MAX_PROFILES} agents — delete one first", isError = true)
      return
    }
    val id = "agent_${System.currentTimeMillis()}"
    val wellKnown = RuntimeEnvironment.HARNESS_PROVIDER_BASE_URLS[providerId.trim().lowercase()]
    val profile =
        ByoakHarnessProfile(
            id = id,
            name = name.trim().ifBlank { "Agent ${profiles.size + 1}" },
            providerId = providerId.trim().lowercase(),
            customBaseUrl = customBaseUrl.trim().trimEnd('/'),
            providerType = wellKnown?.first ?: providerType.ifBlank { ByoakHarnessProfile.TYPE_OPENAI },
            baseUrl = wellKnown?.second ?: customBaseUrl.trim().trimEnd('/'),
            model = "",
            keys = emptyList(),
        )
    commitHarnessProfiles(profiles + profile)
    setActiveHarnessProfile(id)
    ByoakHarnessLogger.info("Created BYOAK agent \"${profile.displayName}\" (${profile.providerId}, dialect=${profile.providerType})")
    showToast("Agent \"${profile.displayName}\" created — add API keys next")
  }

  fun deleteHarnessProfile(id: String) {
    if (harnessClients.containsKey(id)) {
      showToast("Stop the running agent first", isError = true)
      return
    }
    val removed = _uiState.value.harnessProfiles.firstOrNull { it.id == id }
    val profiles = _uiState.value.harnessProfiles.filterNot { it.id == id }
    _uiState.update { it.copy(harnessThreads = it.harnessThreads - id, harnessModelOptions = it.harnessModelOptions - id) }
    commitHarnessProfiles(profiles)
    configStore.setActiveHarnessProfileId(_uiState.value.activeHarnessProfileId)
    ByoakHarnessLogger.info("Deleted BYOAK agent \"${removed?.displayName ?: id}\"")
    showToast("Agent deleted")
  }

  /** Switches which agent answers in chat (harness mode). */
  fun setActiveHarnessProfile(id: String) {
    if (_uiState.value.harnessProfiles.none { it.id == id }) return
    _uiState.update { it.copy(activeHarnessProfileId = id, drawerOpen = false) }
    configStore.setActiveHarnessProfileId(id)
    val p = _uiState.value.harnessProfiles.first { it.id == id }
    ByoakHarnessLogger.info("Active BYOAK agent set to \"${p.displayName}\" (${p.providerId}/${p.model.ifBlank { "no model" }})")
    showToast("${p.displayName} is now the active agent")
  }

  // ── per-profile field editors (the harness setup tab) ──

  fun setHarnessName(id: String, name: String) = updateHarnessProfile(id) { it.copy(name = name.trim().ifBlank { it.name }) }

  fun setHarnessProvider(id: String, providerId: String) {
    val wellKnown = RuntimeEnvironment.HARNESS_PROVIDER_BASE_URLS[providerId.trim().lowercase()]
    updateHarnessProfile(id) {
      it.copy(
          providerId = providerId.trim().lowercase(),
          providerType = wellKnown?.first ?: it.providerType,
          baseUrl = wellKnown?.second ?: it.customBaseUrl,
          model = "",
      )
    }
    _uiState.update { it.copy(harnessModelOptions = it.harnessModelOptions - id) }
    ByoakHarnessLogger.info("Agent $id provider changed to ${providerId.trim().lowercase()}")
  }

  fun setHarnessCustomBaseUrl(id: String, url: String) {
    val clean = url.trim().trimEnd('/')
    if (clean.isNotEmpty() && !clean.startsWith("http://") && !clean.startsWith("https://")) {
      showToast("Base URL must start with http:// or https://", isError = true)
      return
    }
    updateHarnessProfile(id) { it.copy(customBaseUrl = clean, baseUrl = clean) }
    ByoakHarnessLogger.info("Agent $id custom base URL updated to $clean")
  }

  fun setHarnessModel(id: String, model: String) {
    val clean = model.trim()
    updateHarnessProfile(id) { it.copy(model = clean) }
    ByoakHarnessLogger.info("Agent $id model set to $clean")
  }

  fun setHarnessSystemPrompt(id: String, prompt: String) = updateHarnessProfile(id) { it.copy(systemPrompt = prompt.trim()) }

  fun setHarnessToolsEnabled(id: String, enabled: Boolean) {
    updateHarnessProfile(id) { it.copy(toolsEnabled = enabled) }
    ByoakHarnessLogger.info("Agent $id tools ${if (enabled) "enabled" else "disabled"}")
  }

  /** + icon: adds one API key to the pool (max 12; duplicates ignored). */
  fun addHarnessKey(id: String, rawKey: String) {
    val key = rawKey.trim()
    if (key.isEmpty()) {
      showToast("Paste an API key first", isError = true)
      return
    }
    var overLimit = false
    var duplicate = false
    updateHarnessProfile(id) { p ->
      when {
        p.keys.size >= ByoakHarnessProfile.MAX_KEYS -> {
          overLimit = true
          p
        }
        p.keys.contains(key) -> {
          duplicate = true
          p
        }
        else -> p.copy(keys = p.keys + key)
      }
    }
    when {
      overLimit -> {
        ByoakHarnessLogger.warn("Key pool full for agent $id (max ${ByoakHarnessProfile.MAX_KEYS})")
        showToast("Key pool is full (max ${ByoakHarnessProfile.MAX_KEYS})", isError = true)
      }
      duplicate -> showToast("That key is already in this pool", isError = true)
      else -> {
        val prof = _uiState.value.harnessProfiles.firstOrNull { it.id == id }
        val n = prof?.keyCount ?: 0
        ByoakHarnessLogger.info("Added key #$n to \"${prof?.displayName ?: id}\" key pool ($n/${ByoakHarnessProfile.MAX_KEYS})")
        showToast("Key $n saved — auto-rotation ready (${n}/${ByoakHarnessProfile.MAX_KEYS})")
      }
    }
  }

  /** Removes the key at [index] from the pool. */
  fun removeHarnessKey(id: String, index: Int) {
    val prof = _uiState.value.harnessProfiles.firstOrNull { it.id == id }
    updateHarnessProfile(id) { p -> p.copy(keys = p.keys.filterIndexed { i, _ -> i != index }) }
    ByoakHarnessLogger.info("Removed key #${index + 1} from \"${prof?.displayName ?: id}\" key pool")
    showToast("Key ${index + 1} removed")
  }

  /** Chat model picker (harness mode): sets the ACTIVE agent's model. */
  fun setHarnessModelActive(model: String) {
    val id = _uiState.value.activeHarnessProfileId
    if (id.isBlank()) {
      showToast("No agent profile is active yet", isError = true)
      return
    }
    setHarnessModel(id, model)
    showToast("Model set: $model")
  }

  /** Chat model picker (harness mode): fetches the ACTIVE agent's models. */
  fun fetchActiveHarnessModels() {
    val id = _uiState.value.activeHarnessProfileId
    if (id.isBlank()) {
      showToast("No agent profile is active yet", isError = true)
      return
    }
    fetchHarnessModels(id)
  }

  /**
   * Dynamic model fetch for the harness profile (Settings + chat model picker).
   * Goes through the bridge so the key pool rotates when a key is rate-limited.
   * Boots the bridge-only runtime on demand (fast, no OpenCode boot).
   */
  fun fetchHarnessModels(profileId: String) {
    val profileRaw = _uiState.value.harnessProfiles.firstOrNull { it.id == profileId }
    if (profileRaw == null) {
      showToast("No agent profile selected", isError = true)
      return
    }
    if (profileRaw.keys.isEmpty()) {
      showToast("Add at least one API key for ${profileRaw.displayName} first", isError = true)
      return
    }
    val profile = RuntimeEnvironment.resolveHarnessProfile(profileRaw, requireModel = false)
    if (profile == null) {
      showToast("Set a valid base URL for ${profileRaw.displayName}", isError = true)
      return
    }
    viewModelScope.launch {
      ByoakHarnessLogger.info("Fetching models for \"${profile.displayName}\" (${profile.providerId} @ ${profile.baseUrl})…")
      if (!OpenCodeEngineManager.isEngineAlive()) {
        ByoakHarnessLogger.info("Booting BYOAK bridge runtime on demand…")
        val ok = withContext(Dispatchers.IO) { OpenCodeEngineManager.startBridgeOnlyBlocking(appContext) }
        if (!ok) {
          ByoakHarnessLogger.error("Could not start BYOAK bridge runtime for model fetch")
          showToast("Could not start the harness runtime", isError = true)
          return@launch
        }
      }
      val token = (_uiState.value.engine.state as? EngineState.Running)?.authToken
          ?: OpenCodeEngineManager.currentBridgeToken()
      val url = (_uiState.value.engine.state as? EngineState.Running)?.url ?: "http://127.0.0.1:${BuildConfig.BRIDGE_PORT}"
      val result = withContext(Dispatchers.IO) { HarnessClient(url, token).fetchModels(profile) }
      result
          .onSuccess { ids ->
            _uiState.update { it.copy(harnessModelOptions = it.harnessModelOptions + (profileId to ids)) }
            ByoakHarnessLogger.info("Fetched ${ids.size} models for \"${profile.displayName}\" (${profile.providerId})")
            showToast("${ids.size} models fetched — tap one to use it")
          }
          .onFailure { e ->
            ByoakHarnessLogger.error("Model fetch failed for \"${profile.displayName}\": ${e.message ?: "unknown error"}")
            showToast("Could not list models: ${e.message ?: "unknown error"} — type the model ID manually", isError = true)
          }
    }
  }

  /**
   * BYOAK harness send: ONE POST to the bridge harness endpoint, which runs
   * the Claude-Code-style agentic tool loop with the profile's key pool
   * (auto-rotating on rate limits). Events stream into the thread as they
   * arrive: text deltas, tool cards, key rotations. No silent retries of a
   * streamed response — the only repeat is a rejected request on the next key
   * (the user's explicit rotation request).
   */
  private fun sendHarnessPrompt(text: String, clearComposer: Boolean) {
    val state = _uiState.value
    val profileRaw = state.harnessProfiles.firstOrNull { it.id == state.activeHarnessProfileId }
    if (profileRaw == null) {
      showToast("Create an agent in Settings → BYOAK agent harness first", isError = true)
      return
    }
    if (profileRaw.keys.isEmpty()) {
      showToast("${profileRaw.displayName} has no API keys — add one in the BYOAK harness tab", isError = true)
      return
    }
    if (profileRaw.model.isBlank()) {
      showToast("Pick a model for ${profileRaw.displayName} (Settings → BYOAK harness)", isError = true)
      return
    }
    val profile = RuntimeEnvironment.resolveHarnessProfile(profileRaw)
    if (profile == null) {
      showToast("${profileRaw.displayName} has an invalid endpoint — check the base URL", isError = true)
      return
    }
    val profileId = profile.id
    viewModelScope.launch {
      // Bridge runtime on demand: full engine if already running (its bridge
      // serves the harness too), otherwise the fast bridge-only boot.
      if (!OpenCodeEngineManager.isEngineAlive()) {
        val ok = withContext(Dispatchers.IO) { OpenCodeEngineManager.startBridgeOnlyBlocking(appContext) }
        if (!ok) {
          showToast("The agent-harness runtime could not start — check Settings → Engine", isError = true)
          return@launch
        }
      }

      _uiState.update {
        it.copy(
            composerText = if (clearComposer) "" else it.composerText,
            harnessBusy = it.harnessBusy + profileId,
            isSending = if (it.activeHarnessProfileId == profileId) true else it.isSending,
        )
      }

      val threadKey = "harness-$profileId"
      val userMsg =
          OpenCodeMessage.UserMessage(
              id = "h_u_${System.currentTimeMillis()}",
              sessionID = threadKey,
              text = text,
              createdAtMs = System.currentTimeMillis(),
          )
      val assistantId = "h_a_${System.currentTimeMillis()}"
      val placeholder =
          OpenCodeMessage.AssistantMessage(
              id = assistantId,
              sessionID = threadKey,
              agentId = "byoak-harness",
              modelRef = OpenCodeModelRef(providerID = profile.providerId, id = profile.model),
              parts = listOf(OpenCodeAssistantPart.TextPart(ordinal = 0, text = "")),
              createdAtMs = System.currentTimeMillis(),
          )
      _uiState.update {
        it.copy(harnessThreads = it.harnessThreads + (profileId to ((it.harnessThreads[profileId] ?: emptyList()) + userMsg + placeholder)))
      }

      // History minus the fresh placeholder; the new user text is already the
      // last entry, so the conversation needs no extra append.
      val history = _uiState.value.harnessThreads[profileId].orEmpty().dropLast(1)
      val conversation = HarnessClient.buildConversation(history, newText = "")

      var lastFlushMs = 0L
      val buffer = StringBuilder()

      fun updateHarnessMessage(pid: String, mid: String, transform: (OpenCodeMessage.AssistantMessage) -> OpenCodeMessage.AssistantMessage) {
        _uiState.update { st ->
          val next =
              (st.harnessThreads[pid] ?: emptyList()).map { m ->
                if (m is OpenCodeMessage.AssistantMessage && m.id == mid) transform(m) else m
              }
          st.copy(harnessThreads = st.harnessThreads + (pid to next))
        }
      }

      fun flushBuffer(force: Boolean) {
        if (buffer.isEmpty()) return
        val now = System.currentTimeMillis()
        if (!force && now - lastFlushMs < BYOAK_FLUSH_INTERVAL_MS) return
        lastFlushMs = now
        val chunk = buffer.toString()
        buffer.setLength(0)
        updateHarnessMessage(profileId, assistantId) { msg ->
          val parts =
              msg.parts.mapIndexed { i, p ->
                if (p is OpenCodeAssistantPart.TextPart && i == 0) p.copy(text = p.text + chunk) else p
              }
          msg.copy(parts = parts)
        }
      }

      val url = (_uiState.value.engine.state as? EngineState.Running)?.url ?: "http://127.0.0.1:${BuildConfig.BRIDGE_PORT}"
      val token = (_uiState.value.engine.state as? EngineState.Running)?.authToken ?: OpenCodeEngineManager.currentBridgeToken()
      val client = HarnessClient(url, token)
      harnessClients[profileId] = client

      val workspaceDir = _uiState.value.activeWorkspacePath.ifBlank { RuntimeEnvironment.harnessWorkspaceDir(appContext) }
      ByoakHarnessLogger.info(
          "Run started · agent=\"${profile.displayName}\" · ${profile.providerId}/${profile.model} · ${profile.keyCount} key(s) · tools=${profile.toolsEnabled}",
      )
      val result =
          withContext(Dispatchers.IO) {
            client.run(
                profile = profile,
                conversation = conversation,
                workspaceDir = workspaceDir,
                onEvent = { e ->
                  when (e) {
                    is HarnessEvent.TextDelta -> {
                      buffer.append(e.delta)
                      flushBuffer(force = false)
                    }
                    is HarnessEvent.ToolCall -> {
                      ByoakHarnessLogger.stdout("[${profile.displayName}] tool call: ${e.name} ${e.inputJson.take(100)}")
                      updateHarnessMessage(profileId, assistantId) { msg ->
                        msg.copy(
                            parts = msg.parts +
                                OpenCodeAssistantPart.ToolPart(
                                    id = e.id,
                                    name = e.name,
                                    status = ToolRunStatus.RUNNING,
                                    inputSummary = e.inputJson.take(160),
                                    rawInputJson = e.inputJson,
                                    createdMs = System.currentTimeMillis(),
                                )
                        )
                      }
                    }
                    is HarnessEvent.ToolResult -> {
                      if (e.isError) {
                        ByoakHarnessLogger.warn("[${profile.displayName}] tool error (${e.id.take(8)}): ${e.output.take(160)}")
                      } else {
                        ByoakHarnessLogger.stdout("[${profile.displayName}] tool ok (${e.id.take(8)}): ${e.output.take(100)}")
                      }
                      updateHarnessMessage(profileId, assistantId) { msg ->
                        msg.copy(
                            parts = msg.parts.map { p ->
                              if (p is OpenCodeAssistantPart.ToolPart && p.id == e.id) {
                                p.copy(
                                    status = if (e.isError) ToolRunStatus.ERROR else ToolRunStatus.COMPLETED,
                                    outputSummary = e.output,
                                    errorMessage = if (e.isError) e.output.take(240) else null,
                                    completedMs = System.currentTimeMillis(),
                                )
                              } else p
                            }
                        )
                      }
                    }
                    is HarnessEvent.KeyRotation -> {
                      ByoakHarnessLogger.warn(
                          "[${profile.displayName}] key rotation: key #${e.fromKey} ${e.reason} → switching to key #${e.toKey}",
                      )
                      showToast("Key #${e.fromKey} hit a ${if (e.reason == "auth") "bad key" else "rate limit"} — switched to key #${e.toKey}")
                    }
                    is HarnessEvent.Notice -> {
                      ByoakHarnessLogger.info("[${profile.displayName}] ${e.text}")
                      showToast(e.text)
                    }
                    is HarnessEvent.AppControl -> {
                      handleBridgeControlEvent(e.event)
                    }
                    else -> Unit // run_started / turn / done are cosmetic only
                  }
                },
            )
          }
      flushBuffer(force = true)
      harnessClients.remove(profileId)
      _uiState.update {
        it.copy(
            harnessBusy = it.harnessBusy - profileId,
            isSending = if (it.activeHarnessProfileId == profileId) false else it.isSending,
        )
      }
      result
          .onSuccess {
            ByoakHarnessLogger.info("Run finished · agent=\"${profile.displayName}\" (${profile.providerId}/${profile.model})")
          }
          .onFailure { err ->
            val stoppedByUser = err.message?.contains("Stopped by user") == true
            val assistantBlank =
                _uiState.value.harnessThreads[profileId].orEmpty().any { m ->
                  m is OpenCodeMessage.AssistantMessage &&
                      m.id == assistantId &&
                      m.parts.filterIsInstance<OpenCodeAssistantPart.TextPart>().all { it.text.isBlank() }
                }
            if (assistantBlank) {
              _uiState.update { st ->
                st.copy(harnessThreads = st.harnessThreads + (profileId to st.harnessThreads[profileId].orEmpty().filterNot { it.id == assistantId }))
              }
            }
            if (stoppedByUser) {
              ByoakHarnessLogger.warn("Run stopped by user · agent=\"${profile.displayName}\"")
              showToast("Stopped")
            } else {
              ByoakHarnessLogger.error("Run failed · agent=\"${profile.displayName}\": ${err.message ?: "unknown error"}")
              showToast("Harness run failed: ${err.message ?: "unknown error"}", isError = true)
            }
          }
      harnessThreadStore.save(_uiState.value.harnessThreads)
    }
  }


  /**
   * BYOAK direct send: exactly ONE streaming POST to the user's provider. No
   * retries anywhere — a retry after a partial stream would double-bill the
   * user (the app's standing token-bleed rule); failures keep the thread
   * intact and are reported honestly.
   */
  private fun sendByoakPrompt(text: String, clearComposer: Boolean) {
    val cfg = _uiState.value.byoakConfig
    if (cfg == null) {
      showToast("Pick a provider & model for BYOAK chat in Settings first", isError = true)
      return
    }
    viewModelScope.launch {
      _uiState.update {
        it.copy(
            isSending = true,
            isSessionBusy = true,
            composerText = if (clearComposer) "" else it.composerText,
        )
      }
      val userMsg =
          OpenCodeMessage.UserMessage(
              id = "byoak_u_${System.currentTimeMillis()}",
              sessionID = "byoak-direct",
              text = text,
              createdAtMs = System.currentTimeMillis(),
          )
      val assistantId = "byoak_a_${System.currentTimeMillis()}"
      val placeholder =
          OpenCodeMessage.AssistantMessage(
              id = assistantId,
              sessionID = "byoak-direct",
              agentId = "byoak",
              modelRef = OpenCodeModelRef(providerID = cfg.providerId, id = cfg.model),
              parts = listOf(OpenCodeAssistantPart.TextPart(ordinal = 0, text = "")),
              createdAtMs = System.currentTimeMillis(),
          )
      _uiState.update { it.copy(byoakMessages = it.byoakMessages + userMsg + placeholder) }

      val historyForRequest = _uiState.value.byoakMessages
      val client = ByoakDirectClient(cfg)
      byoakClient = client
      var lastFlushMs = 0L
      val buffer = StringBuilder()
      fun flushBuffer(force: Boolean) {
        if (buffer.isEmpty()) return
        val now = System.currentTimeMillis()
        if (!force && now - lastFlushMs < BYOAK_FLUSH_INTERVAL_MS) return
        lastFlushMs = now
        val chunk = buffer.toString()
        buffer.setLength(0)
        _uiState.update { st ->
          val next =
              st.byoakMessages.map { msg ->
                if (msg is OpenCodeMessage.AssistantMessage && msg.id == assistantId) {
                  val parts =
                      msg.parts.mapIndexed { i, p ->
                        if (p is OpenCodeAssistantPart.TextPart && i == 0) {
                          p.copy(text = p.text + chunk)
                        } else p
                      }
                  msg.copy(parts = parts)
                } else msg
              }
          st.copy(byoakMessages = next)
        }
      }

      val result =
          withContext(Dispatchers.IO) {
            client.streamChat(historyForRequest) { piece ->
              buffer.append(piece)
              flushBuffer(force = false)
            }
          }
      flushBuffer(force = true)
      byoakClient = null
      _uiState.update { it.copy(isSending = false, isSessionBusy = false) }
      result
          .onSuccess {
            /* deltas already painted the reply into the thread */
            viewModelScope.launch { observeByoakDirectMessagesForSwarm() }
          }
          .onFailure { e ->
            val stoppedByUser = e.message?.contains("Stopped by user") == true
            val assistantBlank =
                _uiState.value.byoakMessages.any { m ->
                  m is OpenCodeMessage.AssistantMessage &&
                      m.id == assistantId &&
                      m.parts.filterIsInstance<OpenCodeAssistantPart.TextPart>().all {
                        it.text.isBlank()
                      }
                }
            if (assistantBlank) {
              // Nothing arrived — remove the empty bubble instead of showing a
              // dead message stub.
              _uiState.update { st ->
                st.copy(byoakMessages = st.byoakMessages.filterNot { it.id == assistantId })
              }
            }
            if (stoppedByUser) {
              showToast("Stopped")
            } else {
              showToast("BYOAK request failed: ${e.message ?: "unknown error"}", isError = true)
            }
          }
    }
  }

  // ---- Optional Provider API Keys (BYOAK) ----

  /**
   * Restart the local engine after provider settings changed so the new env vars
   * / opencode.json entries actually take effect. Skipped while a reply is
   * streaming — a restart would abort it — in which case the user is told when
   * the change will apply instead.
   */
  private fun maybeApplyProviderChanges() {
    val st = _uiState.value.engine.state
    if (st !is EngineState.Running) return
    if (_uiState.value.isSessionBusy) {
      showToast("Saved — it applies after the current reply finishes (or tap Restart in Settings)")
      return
    }
    showToast("Restarting engine to apply provider changes…")
    restartLocalEngine()
  }

  /**
   * Saves a BYOAK provider API key strictly inside the BYOAK local store.
   * v4.5.2: NEVER registers keys onto the OpenCode server and NEVER restarts the
   * OpenCode engine — OpenCode and BYOAK are strictly isolated.
   */
  fun addProviderApiKey(integrationId: String, apiKey: String, @Suppress("UNUSED_PARAMETER") label: String) {
    val cleanProvider = integrationId.trim().lowercase()
    val cleanKey = apiKey.trim()
    if (cleanProvider.isBlank() || cleanKey.isBlank()) {
      showToast("Enter both provider ID and API key", isError = true)
      return
    }
    viewModelScope.launch {
      val cur = _uiState.value.providerConfig
      val next =
          when (cleanProvider) {
            "anthropic" -> cur.copy(anthropicApiKey = cleanKey)
            "openai" -> cur.copy(openAiApiKey = cleanKey)
            "google", "gemini" -> cur.copy(geminiApiKey = cleanKey)
            "openrouter" -> cur.copy(openRouterApiKey = cleanKey)
            "groq" -> cur.copy(groqApiKey = cleanKey)
            "deepseek" -> cur.copy(deepseekApiKey = cleanKey)
            "xai" -> cur.copy(xaiApiKey = cleanKey)
            "mistral" -> cur.copy(mistralApiKey = cleanKey)
            "together" -> cur.copy(togetherApiKey = cleanKey)
            else -> cur
          }
      configStore.save(next)
      _uiState.update { it.copy(providerConfig = next) }
      resolveByoakConfig()
      ByoakHarnessLogger.info("Saved BYOAK provider key for $cleanProvider (isolated from OpenCode)")
      showToast("Saved BYOAK key for $cleanProvider")
    }
  }

  /** Removes a saved BYOAK provider API key from local device storage. */
  fun removeProviderApiKey(integrationId: String) {
    val cleanProvider = integrationId.trim().lowercase()
    viewModelScope.launch {
      val cur = _uiState.value.providerConfig
      val next =
          when (cleanProvider) {
            "anthropic" -> cur.copy(anthropicApiKey = "")
            "openai" -> cur.copy(openAiApiKey = "")
            "google", "gemini" -> cur.copy(geminiApiKey = "")
            "openrouter" -> cur.copy(openRouterApiKey = "")
            "groq" -> cur.copy(groqApiKey = "")
            "deepseek" -> cur.copy(deepseekApiKey = "")
            "xai" -> cur.copy(xaiApiKey = "")
            "mistral" -> cur.copy(mistralApiKey = "")
            "together" -> cur.copy(togetherApiKey = "")
            else -> cur
          }
      configStore.save(next)
      _uiState.update { it.copy(providerConfig = next) }
      resolveByoakConfig()
      ByoakHarnessLogger.info("Removed BYOAK provider key for $cleanProvider")
      showToast("Removed BYOAK key for $cleanProvider")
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

  // ---- BYOAK custom OpenAI-compatible endpoints (isolated from OpenCode restart) ----

  private fun refreshCustomProviders() {
    viewModelScope.launch {
      val list = withContext(Dispatchers.IO) { RuntimeEnvironment.readCustomAiProviders(appContext) }
      _uiState.update { it.copy(customProviders = list) }
      resolveByoakConfig()
    }
  }

  fun addCustomAiProvider(
      providerId: String,
      displayName: String,
      baseUrl: String,
      apiKey: String,
      modelsCsv: String,
  ) {
    if (providerId.isBlank() || baseUrl.isBlank() || modelsCsv.isBlank()) {
      showToast("Provider ID, base URL and at least one model ID are required", isError = true)
      return
    }
    viewModelScope.launch {
      val result =
          withContext(Dispatchers.IO) {
            RuntimeEnvironment.mergeCustomAiProvider(
                appContext,
                providerId,
                displayName,
                baseUrl,
                apiKey,
                modelsCsv.split(','),
            )
          }
      result
          .onSuccess {
            refreshCustomProviders()
            ByoakHarnessLogger.info("Saved custom BYOAK endpoint \"${providerId.trim().lowercase()}\" (${baseUrl.trim()})")
            showToast("BYOAK endpoint ${providerId.trim().lowercase()} saved")
          }
          .onFailure { e ->
            ByoakHarnessLogger.error("Failed to save custom BYOAK endpoint: ${e.message ?: "unknown error"}")
            showToast(e.message ?: "Could not save provider", isError = true)
          }
    }
  }

  fun removeCustomAiProvider(providerId: String) {
    viewModelScope.launch {
      val result =
          withContext(Dispatchers.IO) { RuntimeEnvironment.removeCustomAiProvider(appContext, providerId) }
      result
          .onSuccess {
            refreshCustomProviders()
            ByoakHarnessLogger.info("Removed custom BYOAK endpoint \"$providerId\"")
            showToast("BYOAK endpoint removed")
          }
          .onFailure { e ->
            ByoakHarnessLogger.error("Failed to remove custom BYOAK endpoint \"$providerId\": ${e.message ?: "unknown error"}")
            showToast("Remove failed: ${e.message ?: "unknown error"}", isError = true)
          }
    }
  }

  // ---- Project Spaces (v5.2.0) ----
  //
  // A project = one persistent named folder + exactly ONE engine chat bound to
  // it. The folder IS the source code of that project (downloadable as a zip);
  // the Files and Git panels of the project chat are scoped to it. The global
  // "Main Workspace" concept is gone — normal chats get a private scratch
  // folder per session instead.

  fun refreshProjects() {
    viewModelScope.launch {
      val rows =
          withContext(Dispatchers.IO) {
            projectStore.load().map { p ->
              val dir = File(p.dirPath)
              val entries = dir.listFiles()?.filterNot { it.name.startsWith(".") }.orEmpty()
              ProjectSummary(
                  project = p,
                  fileCount = entries.size,
                  isGitRepo = File(dir, ".git").exists(),
              )
            }
          }
      _uiState.update { st ->
        st.copy(
            projects = rows,
            // Drop a stale selection (project removed on another run).
            activeProjectId =
                if (rows.any { it.project.id == st.activeProjectId }) st.activeProjectId else "",
        )
      }
    }
  }

  fun createProject(rawName: String) {
    val clean = ProjectStore.sanitizeProjectName(rawName)
    if (clean.isEmpty()) {
      showToast("Enter a project name", isError = true)
      return
    }
    if (_uiState.value.projects.any { it.project.name == clean }) {
      showToast("A project named \"$clean\" already exists", isError = true)
      return
    }
    viewModelScope.launch {
      val dir =
          withContext(Dispatchers.IO) {
            val root = RuntimeEnvironment.projectsRootDir(appContext)
            // Two projects can never share one folder: suffix -2, -3, … if needed.
            var target = File(root, clean)
            var n = 2
            while (target.exists()) {
              target = File(root, "$clean-$n")
              n++
            }
            target.mkdirs()
            File(target, "README.md").takeIf { !it.exists() }?.writeText("# ${target.name}\n")
            target
          }
      val project =
          ProjectSpace(
              id = "prj_${System.currentTimeMillis()}",
              name = dir.name,
              dirPath = dir.absolutePath,
              sessionId = "",
              createdAtMs = System.currentTimeMillis(),
          )
      projectStore.add(project)
      refreshProjects()
      selectProject(project.id)
      showToast("Project \"${dir.name}\" created")
    }
  }

  /** Selects the project and opens (or lazily creates) its one chat. */
  fun selectProject(projectId: String) {
    // The registry is the source of truth — right after createProject() the
    // async refresh may not have landed in the UI state yet.
    val project =
        _uiState.value.projects.firstOrNull { it.project.id == projectId }?.project
            ?: projectStore.load().firstOrNull { it.id == projectId }
            ?: return
    val connected =
        _uiState.value.isServerConnected &&
            _uiState.value.providerConfig.agentMode == AgentMode.OPENCODE
    if (project.sessionId.isBlank() && connected) {
      viewModelScope.launch {
        try {
          val created =
              apiClient.createSession(
                  directory = project.dirPath,
                  agentId = _uiState.value.selectedAgentId,
                  modelRef = _uiState.value.selectedModelRef,
              )
          projectStore.updateSessionId(project.id, created.id)
          refreshProjects()
          activateProjectChat(project.copy(sessionId = created.id), created.id)
        } catch (e: Exception) {
          showToast(
              "Could not create the project chat: ${e.message ?: "unknown error"}",
              isError = true,
          )
          activateProjectChat(project, "")
        }
      }
      return
    }
    if (project.sessionId.isBlank()) {
      when {
        _uiState.value.providerConfig.agentMode != AgentMode.OPENCODE ->
            showToast(
                "Project chats run on the OpenCode engine — switch the agent mode to use this chat",
                isError = true,
            )
        else -> showToast("Engine is offline — the project chat starts when the engine connects")
      }
    }
    activateProjectChat(project, project.sessionId)
  }

  private fun activateProjectChat(project: ProjectSpace, sessionId: String?) {
    val root = project.dirPath
    _uiState.update {
      it.copy(
          activeProjectId = project.id,
          activeSessionId = sessionId?.takeIf { id -> id.isNotBlank() },
          messages = emptyList(),
          sessionDiffs = emptyList(),
          ingestedFiles = emptyList(),
          files = FilesPanelState(currentDir = root),
          git = GitPanelState(),
          drawerOpen = false,
      )
    }
    if (!sessionId.isNullOrBlank()) {
      viewModelScope.launch {
        reloadMessages(sessionId)
        reloadPendingPermissions()
      }
    }
    if (_uiState.value.activePanel == ActivePanel.FILES && root.isNotBlank()) {
      browseFiles(root)
    }
    if (_uiState.value.activePanel == ActivePanel.GIT) {
      refreshGitData()
    }
  }

  /**
   * Removes a project chat from the engine and the registry. The project
   * folder and its files are NEVER deleted from disk — the user's source code
   * stays downloadable and the folder can be re-registered later.
   */
  fun deleteProject(projectId: String) {
    val project =
        _uiState.value.projects.firstOrNull { it.project.id == projectId }?.project ?: return
    viewModelScope.launch {
      if (project.sessionId.isNotBlank()) {
        runCatching { apiClient.deleteSession(project.sessionId) }
      }
      projectStore.remove(projectId)
      refreshProjects()
      if (_uiState.value.activeProjectId == projectId) {
        _uiState.update {
          it.copy(
              activeProjectId = "",
              activeSessionId = null,
              messages = emptyList(),
              sessionDiffs = emptyList(),
              ingestedFiles = emptyList(),
              files = FilesPanelState(),
              git = GitPanelState(),
          )
        }
      }
      showToast("Project chat removed — files kept in \"${project.name}\"")
    }
  }

  /**
   * v5.2.0: every normal (non-project) chat gets its own scratch folder under
   * files/home/sessions — everything the AI creates in that chat stays inside
   * it and is downloadable on its own.
   */
  private fun newChatDirectory(): String {
    val root = RuntimeEnvironment.chatSessionsRootDir(appContext)
    val stamp =
        java.text.SimpleDateFormat("MMdd-HHmmss", java.util.Locale.US)
            .format(java.util.Date())
    var dir = File(root, "chat-$stamp")
    var n = 2
    while (dir.exists()) {
      dir = File(root, "chat-$stamp-$n")
      n++
    }
    dir.mkdirs()
    return dir.absolutePath
  }

  /**
   * v5.2.0: the directory engine requests (prompts, permissions, forms) must
   * be scoped to — the active session's own directory when it has one.
   */
  private fun promptScopedDirectory(): String =
      _uiState.value.activeSession?.directory?.takeIf { it.isNotBlank() }
          ?: _uiState.value.activeChatRoot.ifBlank { _uiState.value.activeWorkspacePath }

  // ---- Workspace Tool Panels (Files / Git) ----

  private fun requireLocalBridge(): Boolean {
    if (_uiState.value.isUsingLocalBridge) return true
    showToast("Files & Git tools run on the on-device engine — clear the remote server URL in Settings", isError = true)
    return false
  }

  fun openPanel(panel: ActivePanel) {
    if (panel == ActivePanel.NONE) {
      closePanel()
      return
    }
    if (panel == ActivePanel.CLOCK) {
      _uiState.update { it.copy(activePanel = ActivePanel.CLOCK, drawerOpen = false) }
      AgentClockWakeBus.refresh(appContext)
      refreshAgentClockPermissions()
      refreshBackgroundJobs()
      return
    }
    if (!requireLocalBridge()) return
    _uiState.update { it.copy(activePanel = panel, drawerOpen = false) }
    when (panel) {
      ActivePanel.FILES -> {
        val state = _uiState.value.files
        // v5.2.0: the Files panel shows ONLY the current chat's directory —
        // the project folder for a project chat, the chat's scratch folder for
        // a normal chat. Never the old global workspace tree.
        val root = _uiState.value.activeChatRoot
        if (root.isBlank()) {
          _uiState.update {
            it.copy(
                files =
                    FilesPanelState(
                        error =
                            "No files yet — send a message and everything this chat creates " +
                                "will appear here",
                    )
            )
          }
        } else {
          val dir =
              state.currentDir
                  .takeIf { d -> d.isNotBlank() && d.startsWith(root) }
                  ?: root
          browseFiles(dir)
        }
      }
      ActivePanel.GIT -> refreshGitData()
      ActivePanel.SWARM -> refreshSwarmState(silent = false)
      ActivePanel.CLOCK,
      ActivePanel.NONE -> Unit
    }
  }

  fun closePanel() {
    _uiState.update {
      it.copy(
          activePanel = ActivePanel.NONE,
          files = it.files.copy(openFile = null),
      )
    }
  }

  fun browseFiles(dir: String) {
    _uiState.update { it.copy(files = it.files.copy(loading = true, error = null, currentDir = dir)) }
    viewModelScope.launch {
      runCatching { bridgeClient.listFiles(dir) }
          .onSuccess { entries ->
            _uiState.update {
              it.copy(files = it.files.copy(entries = entries, loading = false, error = null))
            }
          }
          .onFailure { e ->
            _uiState.update {
              it.copy(files = it.files.copy(loading = false, error = e.message ?: "listing failed"))
            }
          }
    }
  }

  fun refreshFiles() {
    val root = _uiState.value.activeChatRoot
    if (root.isBlank()) return
    val dir = _uiState.value.files.currentDir.ifBlank { root }
    if (_uiState.value.files.searchActive) {
      runFileSearch()
    } else {
      browseFiles(dir)
    }
  }

  fun filesUp() {
    val current = _uiState.value.files.currentDir
    val root = _uiState.value.activeChatRoot
    if (root.isBlank()) return
    val wsRoot = File(root)
    val parent = File(current).parentFile ?: return
    // Stay at or above the current chat's root; the bridge jail still protects everything.
    if (parent.absolutePath.length < wsRoot.absolutePath.length) return
    _uiState.update { it.copy(files = it.files.copy(searchActive = false, searchQuery = "", searchResults = emptyList())) }
    browseFiles(parent.absolutePath)
  }

  fun updateFileSearchQuery(query: String) {
    _uiState.update {
      it.copy(
          files =
              it.files.copy(
                  searchQuery = query,
                  searchActive = query.isNotBlank(),
                  searchResults = if (query.isBlank()) emptyList() else it.files.searchResults,
              )
      )
    }
    if (query.isBlank()) return
    if (query.length < 2) return
    runFileSearch()
  }

  private var fileSearchJob: Job? = null

  private fun runFileSearch() {
    val query = _uiState.value.files.searchQuery.trim()
    if (query.length < 2) return
    fileSearchJob?.cancel()
    fileSearchJob =
        viewModelScope.launch {
          delay(250) // debounce keystrokes
          val dir = _uiState.value.files.currentDir.ifBlank { _uiState.value.activeChatRoot }
          if (dir.isBlank()) return@launch
          _uiState.update { it.copy(files = it.files.copy(searching = true)) }
          runCatching { bridgeClient.search(query, dir) }
              .onSuccess { hits ->
                _uiState.update {
                  it.copy(files = it.files.copy(searching = false, searchResults = hits, error = null))
                }
              }
              .onFailure { e ->
                _uiState.update {
                  it.copy(files = it.files.copy(searching = false, error = e.message ?: "search failed"))
                }
              }
        }
  }

  fun clearFileSearch() {
    fileSearchJob?.cancel()
    _uiState.update {
      it.copy(files = it.files.copy(searchQuery = "", searchActive = false, searching = false, searchResults = emptyList()))
    }
  }

  fun openFileInEditor(path: String) {
    if (_uiState.value.files.openFile?.path == path && !_uiState.value.files.openFile!!.isDirty) return
    _uiState.update {
      it.copy(
          files =
              it.files.copy(
                  openFile =
                      OpenFileState(
                          path = path,
                          name = path.substringAfterLast('/'),
                          content = "",
                          originalContent = "",
                          editable = false,
                          truncated = false,
                          sizeBytes = 0,
                          loading = true,
                      )
              )
      )
    }
    viewModelScope.launch {
      runCatching { bridgeClient.readFile(path) }
          .onSuccess { res ->
            val content = if (res.encoding == "base64") "" else res.content
            _uiState.update {
              it.copy(
                  files =
                      it.files.copy(
                          openFile =
                              OpenFileState(
                                  path = res.path,
                                  name = res.path.substringAfterLast('/'),
                                  content = content,
                                  originalContent = content,
                                  editable = res.editable,
                                  truncated = res.truncated,
                                  sizeBytes = res.sizeBytes,
                              )
                      )
              )
            }
          }
          .onFailure { e ->
            _uiState.update {
              it.copy(files = it.files.copy(openFile = null))
            }
            showToast(e.message ?: "Could not open file", isError = true)
          }
    }
  }

  fun updateOpenFileContent(content: String) {
    _uiState.update { state ->
      val open = state.files.openFile ?: return@update state
      state.copy(files = state.files.copy(openFile = open.copy(content = content)))
    }
  }

  fun saveOpenFile() {
    val open = _uiState.value.files.openFile ?: return
    if (!open.editable || open.saving) return
    _uiState.update { state ->
      state.copy(files = state.files.copy(openFile = open.copy(saving = true)))
    }
    viewModelScope.launch {
      runCatching { bridgeClient.writeFile(open.path, open.content) }
          .onSuccess {
            _uiState.update { state ->
              state.copy(
                  files =
                      state.files.copy(
                          openFile = state.files.openFile?.copy(saving = false, originalContent = open.content)
                      )
              )
            }
            showToast("Saved ${open.name}")
          }
          .onFailure { e ->
            _uiState.update { state ->
              state.copy(files = state.files.copy(openFile = state.files.openFile?.copy(saving = false)))
            }
            showToast("Save failed: ${e.message ?: "unknown error"}", isError = true)
          }
    }
  }

  fun closeFileEditor() {
    _uiState.update { it.copy(files = it.files.copy(openFile = null)) }
  }

  fun createWorkspaceEntry(name: String, isFolder: Boolean) {
    val clean = name.trim().replace(Regex("[^A-Za-z0-9._ -]"), "").trim()
    if (clean.isEmpty()) {
      showToast("Enter a name", isError = true)
      return
    }
    val base = _uiState.value.files.currentDir.ifBlank { _uiState.value.activeChatRoot }
    if (base.isBlank()) {
      showToast("Send a message to start this chat's folder first", isError = true)
      return
    }
    val target = "$base/$clean"
    viewModelScope.launch {
      runCatching {
        if (isFolder) bridgeClient.mkdir(target) else bridgeClient.writeFile(target, "")
      }
          .onSuccess {
            showToast(if (isFolder) "Created folder $clean" else "Created file $clean")
            refreshFiles()
          }
          .onFailure { e -> showToast("Create failed: ${e.message ?: "unknown error"}", isError = true) }
    }
  }

  fun deleteEntry(path: String) {
    viewModelScope.launch {
      runCatching { bridgeClient.deletePath(path) }
          .onSuccess {
            showToast("Deleted ${path.substringAfterLast('/')}")
            if (_uiState.value.files.openFile?.path == path) closeFileEditor()
            refreshFiles()
            if (_uiState.value.activePanel == ActivePanel.GIT) refreshGitData()
          }
          .onFailure { e -> showToast("Delete failed: ${e.message ?: "unknown error"}", isError = true) }
    }
  }

  fun renameEntry(oldPath: String, newName: String) {
    val clean = newName.trim().replace(Regex("[^A-Za-z0-9._ -]"), "").trim()
    if (clean.isEmpty()) {
      showToast("Enter a new name", isError = true)
      return
    }
    val parent = oldPath.substringBeforeLast('/')
    viewModelScope.launch {
      runCatching { bridgeClient.renamePath(oldPath, "$parent/$clean") }
          .onSuccess {
            showToast("Renamed to $clean")
            refreshFiles()
            if (_uiState.value.activePanel == ActivePanel.GIT) refreshGitData()
          }
          .onFailure { e -> showToast("Rename failed: ${e.message ?: "unknown error"}", isError = true) }
    }
  }

  fun removeIngestedFile(file: IngestedFile) {
    _uiState.update { it.copy(ingestedFiles = it.ingestedFiles.filterNot { f -> f.displayName == file.displayName }) }
  }

  fun updateGitCloneUrl(url: String) {
    _uiState.update { it.copy(git = it.git.copy(cloneUrl = url)) }
  }

  fun updateCommitMessage(message: String) {
    _uiState.update { it.copy(git = it.git.copy(commitMessage = message)) }
  }

  fun cloneGitRepo() {
    if (!requireLocalBridge()) return
    val url = _uiState.value.git.cloneUrl.trim()
    if (url.isBlank()) {
      showToast("Paste a repository URL first", isError = true)
      return
    }
    if (_uiState.value.git.cloneRunning) return
    _uiState.update { it.copy(git = it.git.copy(cloneRunning = true, error = null)) }
    viewModelScope.launch {
      runCatching {
        bridgeClient.gitClone(url, dir = _uiState.value.activeChatRoot)
      }
          .onSuccess { result ->
            _uiState.update { it.copy(git = it.git.copy(cloneRunning = false)) }
            if (result.ok) {
              _uiState.update { it.copy(git = it.git.copy(cloneUrl = "")) }
              showToast("Cloned ${result.name}")
              refreshProjects()
              refreshGitData()
            } else {
              val reason = result.error.ifBlank { result.output.ifBlank { "clone failed" } }
              showToast(reason.take(140), isError = true)
            }
          }
          .onFailure { e ->
            _uiState.update { it.copy(git = it.git.copy(cloneRunning = false)) }
            showToast("Clone failed: ${e.message ?: "network error"}", isError = true)
          }
    }
  }

  fun refreshGitData() {
    if (!requireLocalBridge()) return
    // v5.2.0: Git is scoped to the current chat's directory — for a project
    // chat that is the project folder (its full source code), never a global
    // workspace.
    val dir = _uiState.value.activeChatRoot
    if (dir.isBlank()) {
      _uiState.update {
        it.copy(
            git =
                GitPanelState(
                    available = false,
                    statusRaw =
                        "Send a message to start this chat's folder — its git history will " +
                            "appear here",
                )
        )
      }
      return
    }
    _uiState.update { it.copy(git = it.git.copy(loading = true, error = null)) }
    viewModelScope.launch {
      val status = runCatching { bridgeClient.gitStatus(dir) }.getOrNull()
      if (status == null) {
        _uiState.update {
          it.copy(git = it.git.copy(loading = false, error = "Could not reach the bridge"))
        }
        return@launch
      }
      if (!status.available) {
        _uiState.update {
          it.copy(
              git =
                  it.git.copy(
                      loading = false,
                      available = false,
                      branch = "",
                      statusRaw = status.output,
                      dirtyCount = 0,
                      commits = emptyList(),
                      diffText = "",
                  )
          )
        }
        return@launch
      }
      val branchLine = status.output.lineSequence().firstOrNull { it.startsWith("## ") }.orEmpty()
      val branch = branchLine.removePrefix("## ").substringBefore("...").substringBefore(" ").trim()
      val dirty =
          status.output.lineSequence().count { it.isNotBlank() && !it.startsWith("## ") }
      val commits = runCatching { bridgeClient.gitLog(dir, 30) }.getOrDefault(emptyList())
      val diff = runCatching { bridgeClient.gitDiff(dir) }.getOrDefault("")
      val branches =
          runCatching { bridgeClient.gitBranches(dir) }.getOrNull()?.branches ?: emptyList()
      _uiState.update {
        it.copy(
            git =
                it.git.copy(
                    loading = false,
                    available = true,
                    branch = branch,
                    statusRaw = status.output,
                    dirtyCount = dirty,
                    commits = commits,
                    diffText = diff,
                    files = parseGitStatusLines(status.output),
                    branches = branches,
                )
        )
      }
    }
  }

  /** Parses `git status --short` rows (XY <path> / "R  old -> new"). */
  private fun parseGitStatusLines(raw: String): List<GitFileStatus> =
      raw.lineSequence()
          .filter { it.isNotBlank() && !it.startsWith("## ") && it.length >= 4 }
          .map { line ->
            val x = line[0]
            val y = line[1]
            var rest = line.substring(3).trim()
            var orig: String? = null
            val arrow = rest.indexOf(" -> ")
            if (arrow >= 0) {
              orig = rest.substring(0, arrow)
              rest = rest.substring(arrow + 4)
            }
            GitFileStatus(path = rest, origPath = orig, indexState = x, workState = y)
          }
          .toList()

  fun showGitFileDiff(path: String?) {
    val dir = _uiState.value.activeChatRoot
    if (dir.isBlank()) {
      showToast("No chat folder yet — send a message first", isError = true)
      return
    }
    _uiState.update { it.copy(git = it.git.copy(diffExpandedFile = path)) }
    if (path == null) {
      viewModelScope.launch {
        val diff = runCatching { bridgeClient.gitDiff(dir) }.getOrDefault("")
        _uiState.update { it.copy(git = it.git.copy(diffText = diff)) }
      }
      return
    }
    viewModelScope.launch {
      val diff = runCatching { bridgeClient.gitDiff(dir, path) }.getOrDefault("")
      _uiState.update { it.copy(git = it.git.copy(diffText = diff)) }
    }
  }

  fun commitGitChanges() {
    if (!requireLocalBridge()) return
    val message = _uiState.value.git.commitMessage.trim()
    if (message.isEmpty()) {
      showToast("Write a commit message first", isError = true)
      return
    }
    if (_uiState.value.git.commitRunning) return
    _uiState.update { it.copy(git = it.git.copy(commitRunning = true, error = null)) }
    val dir = _uiState.value.activeChatRoot
    if (dir.isBlank()) {
      showToast("No chat folder yet — send a message first", isError = true)
      return
    }
    viewModelScope.launch {
      runCatching { bridgeClient.gitCommit(dir, message) }
          .onSuccess { result ->
            _uiState.update { it.copy(git = it.git.copy(commitRunning = false)) }
            if (result.ok) {
              _uiState.update { it.copy(git = it.git.copy(commitMessage = "")) }
              showToast("Committed")
              refreshGitData()
            } else {
              val reason = result.error.ifBlank { result.output.ifBlank { "commit failed" } }
              showToast(reason.take(140), isError = true)
            }
          }
          .onFailure { e ->
            _uiState.update { it.copy(git = it.git.copy(commitRunning = false)) }
            showToast("Commit failed: ${e.message ?: "unknown error"}", isError = true)
          }
    }
  }

  // ── v4.6.0: interactive git — stage/unstage, discard, branches, pull/push ──

  /** Client-side mirror of the bridge's branch-name rules (git-check-refnames subset). */
  private fun isValidBranchName(name: String): Boolean =
      name.matches(Regex("^[A-Za-z0-9][A-Za-z0-9._/-]{0,120}$")) &&
          !name.contains("..") && !name.endsWith(".lock") && !name.contains("//")

  fun stageGitFiles(paths: List<String>, unstage: Boolean) {
    if (!requireLocalBridge()) return
    if (paths.isEmpty()) return
    if (_uiState.value.git.fileOpRunning) return
    _uiState.update { it.copy(git = it.git.copy(fileOpRunning = true)) }
    val dir = _uiState.value.activeChatRoot
    if (dir.isBlank()) {
      showToast("No chat folder yet — send a message first", isError = true)
      return
    }
    viewModelScope.launch {
      runCatching { bridgeClient.gitStage(dir, paths, unstage) }
          .onSuccess { result ->
            _uiState.update { it.copy(git = it.git.copy(fileOpRunning = false)) }
            if (!result.ok) {
              showToast(result.error.ifBlank { result.output.ifBlank { "git add failed" } }.take(140), isError = true)
            }
            refreshGitData()
          }
          .onFailure { e ->
            _uiState.update { it.copy(git = it.git.copy(fileOpRunning = false)) }
            showToast("Staging failed: ${e.message ?: "network error"}", isError = true)
          }
    }
  }

  fun discardGitFiles(paths: List<String>) {
    if (!requireLocalBridge()) return
    if (paths.isEmpty()) return
    if (_uiState.value.git.fileOpRunning) return
    _uiState.update { it.copy(git = it.git.copy(fileOpRunning = true)) }
    val dir = _uiState.value.activeChatRoot
    if (dir.isBlank()) {
      showToast("No chat folder yet — send a message first", isError = true)
      return
    }
    viewModelScope.launch {
      runCatching { bridgeClient.gitDiscard(dir, paths) }
          .onSuccess { result ->
            _uiState.update { it.copy(git = it.git.copy(fileOpRunning = false)) }
            if (result.ok) {
              val n = result.restored.size + result.removed.size
              showToast("Discarded $n change${if (n == 1) "" else "s"}")
            } else {
              showToast(result.failures.firstOrNull()?.take(140) ?: "discard failed", isError = true)
            }
            refreshGitData()
          }
          .onFailure { e ->
            _uiState.update { it.copy(git = it.git.copy(fileOpRunning = false)) }
            showToast("Discard failed: ${e.message ?: "network error"}", isError = true)
          }
    }
  }

  fun updateNewBranchName(name: String) {
    _uiState.update { it.copy(git = it.git.copy(newBranchName = name)) }
  }

  fun switchGitBranch(name: String) {
    if (!requireLocalBridge()) return
    if (_uiState.value.git.branchOpRunning) return
    _uiState.update { it.copy(git = it.git.copy(branchOpRunning = true)) }
    val dir = _uiState.value.activeChatRoot
    if (dir.isBlank()) {
      showToast("No chat folder yet — send a message first", isError = true)
      return
    }
    viewModelScope.launch {
      runCatching { bridgeClient.gitBranchOp(dir, name, create = false) }
          .onSuccess { result ->
            _uiState.update { it.copy(git = it.git.copy(branchOpRunning = false)) }
            if (result.ok) {
              showToast("Switched to $name")
            } else {
              showToast(result.error.ifBlank { result.output.ifBlank { "checkout failed" } }.take(140), isError = true)
            }
            refreshGitData()
          }
          .onFailure { e ->
            _uiState.update { it.copy(git = it.git.copy(branchOpRunning = false)) }
            showToast("Checkout failed: ${e.message ?: "network error"}", isError = true)
          }
    }
  }

  fun createGitBranch() {
    if (!requireLocalBridge()) return
    val name = _uiState.value.git.newBranchName.trim()
    if (!isValidBranchName(name)) {
      showToast("Branch name: letters, digits, '.', '_' '/' or '-'", isError = true)
      return
    }
    if (_uiState.value.git.branchOpRunning) return
    _uiState.update { it.copy(git = it.git.copy(branchOpRunning = true)) }
    val dir = _uiState.value.activeChatRoot
    if (dir.isBlank()) {
      showToast("No chat folder yet — send a message first", isError = true)
      return
    }
    viewModelScope.launch {
      runCatching { bridgeClient.gitBranchOp(dir, name, create = true) }
          .onSuccess { result ->
            _uiState.update { it.copy(git = it.git.copy(branchOpRunning = false, newBranchName = "")) }
            if (result.ok) {
              showToast("Created branch $name")
            } else {
              showToast(result.error.ifBlank { result.output.ifBlank { "branch creation failed" } }.take(140), isError = true)
            }
            refreshGitData()
          }
          .onFailure { e ->
            _uiState.update { it.copy(git = it.git.copy(branchOpRunning = false)) }
            showToast("Branch creation failed: ${e.message ?: "network error"}", isError = true)
          }
    }
  }

  fun pullGit() {
    if (!requireLocalBridge()) return
    if (_uiState.value.git.syncRunning) return
    _uiState.update { it.copy(git = it.git.copy(syncRunning = true)) }
    val dir = _uiState.value.activeChatRoot
    if (dir.isBlank()) {
      showToast("No chat folder yet — send a message first", isError = true)
      return
    }
    viewModelScope.launch {
      runCatching { bridgeClient.gitPull(dir) }
          .onSuccess { result ->
            _uiState.update { it.copy(git = it.git.copy(syncRunning = false)) }
            if (result.ok) {
              showToast(result.output.ifBlank { "Pull complete" }.take(140))
            } else {
              showToast(result.error.ifBlank { result.output.ifBlank { "pull failed" } }.take(140), isError = true)
            }
            refreshGitData()
          }
          .onFailure { e ->
            _uiState.update { it.copy(git = it.git.copy(syncRunning = false)) }
            showToast("Pull failed: ${e.message ?: "network error"}", isError = true)
          }
    }
  }

  fun pushGit() {
    if (!requireLocalBridge()) return
    if (_uiState.value.git.syncRunning) return
    _uiState.update { it.copy(git = it.git.copy(syncRunning = true)) }
    val dir = _uiState.value.activeChatRoot
    if (dir.isBlank()) {
      showToast("No chat folder yet — send a message first", isError = true)
      return
    }
    viewModelScope.launch {
      runCatching { bridgeClient.gitPush(dir) }
          .onSuccess { result ->
            _uiState.update { it.copy(git = it.git.copy(syncRunning = false)) }
            if (result.ok) {
              showToast(result.output.ifBlank { "Push complete" }.take(140))
            } else {
              showToast(result.error.ifBlank { result.output.ifBlank { "push failed" } }.take(140), isError = true)
            }
            refreshGitData()
          }
          .onFailure { e ->
            _uiState.update { it.copy(git = it.git.copy(syncRunning = false)) }
            showToast("Push failed: ${e.message ?: "network error"}", isError = true)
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
            observeOpenCodeMessagesForSwarm()
          }
        }
      }
      is OpenCodeSseEvent.ExecutionFailed -> {
        if (event.sessionID == _uiState.value.activeSessionId) {
          _uiState.update { it.copy(isSessionBusy = false) }
          showToast(event.errorMessage, isError = true)
          viewModelScope.launch {
            reloadMessages(event.sessionID)
            observeOpenCodeMessagesForSwarm()
          }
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
      is OpenCodeSseEvent.FormCreated -> {
        _uiState.update { state ->
          val others = state.pendingForms.filterNot { it.id == event.form.id }
          state.copy(pendingForms = others + event.form)
        }
      }
      is OpenCodeSseEvent.FormReplied -> {
        _uiState.update { state ->
          state.copy(pendingForms = state.pendingForms.filterNot { it.id == event.formID })
        }
      }
      is OpenCodeSseEvent.FormCancelled -> {
        _uiState.update { state ->
          state.copy(pendingForms = state.pendingForms.filterNot { it.id == event.formID })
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

  // ── v4.7.0: Workspace Downloads, AI App Close & Agent Clock ──

  fun exportWorkspaceEntry(
      sourcePath: String,
      isDir: Boolean,
      destUri: Uri,
      includeJunk: Boolean = false,
  ) {
    val label = WorkspaceExporter.suggestedExportName(sourcePath, isDir)
    _uiState.update { it.copy(isExportingFile = true) }
    viewModelScope.launch {
      val useBridge = _uiState.value.isUsingLocalBridge && OpenCodeEngineManager.isEngineAlive()
      val res =
          WorkspaceExporter.exportToUri(
              context = appContext,
              bridgeClient = bridgeClient,
              useBridge = useBridge,
              sourcePath = sourcePath,
              isDir = isDir,
              destUri = destUri,
              includeJunk = includeJunk,
          )
      _uiState.update { it.copy(isExportingFile = false) }
      res.onSuccess { bytes ->
        val sizeStr =
            when {
              bytes < 1024L -> "$bytes B"
              bytes < 1024L * 1024L -> "%.1f KB".format(bytes / 1024f)
              else -> "%.1f MB".format(bytes / (1024f * 1024f))
            }
        showToast("Saved $label ($sizeStr)")
      }.onFailure { err ->
        showToast("Download failed: ${err.message ?: "unknown error"}", isError = true)
      }
    }
  }

  fun setAllowAgentAppClose(allowed: Boolean) {
    configStore.setAllowAgentAppClose(allowed)
    _uiState.update { it.copy(providerConfig = it.providerConfig.copy(allowAgentAppClose = allowed)) }
    showToast(if (allowed) "AI app-close enabled (5s cancel countdown)" else "AI app-close disabled")
  }

  fun setAgentClockEnabled(enabled: Boolean) {
    configStore.setAgentClockEnabled(enabled)
    _uiState.update { it.copy(providerConfig = it.providerConfig.copy(agentClockEnabled = enabled)) }
    if (!enabled) {
      clockStore.loadAll()
          .filter { it.status == AgentClockStatus.SCHEDULED }
          .forEach { AgentClockScheduler.cancel(appContext, it.id) }
      showToast("Agent Clock paused")
    } else {
      AgentClockScheduler.rescheduleAll(appContext)
      showToast("Agent Clock enabled")
    }
  }

  fun setAgentClockMaxChain(maxChain: Int) {
    val clamped = maxChain.coerceIn(1, 10)
    configStore.setAgentClockMaxChain(clamped)
    _uiState.update { it.copy(providerConfig = it.providerConfig.copy(agentClockMaxChain = clamped)) }
  }

  fun setAgentClockAutoRunBackground(autoRun: Boolean) {
    configStore.setAgentClockAutoRunBackground(autoRun)
    _uiState.update { it.copy(providerConfig = it.providerConfig.copy(agentClockAutoRunBackground = autoRun)) }
  }

  fun setAgentClockAllowFullScreen(allowFullScreen: Boolean) {
    configStore.setAgentClockAllowFullScreen(allowFullScreen)
    _uiState.update { it.copy(providerConfig = it.providerConfig.copy(agentClockAllowFullScreen = allowFullScreen)) }
  }

  fun setAgentClockSoundEnabled(soundEnabled: Boolean) {
    configStore.setAgentClockSoundEnabled(soundEnabled)
    _uiState.update { it.copy(providerConfig = it.providerConfig.copy(agentClockSoundEnabled = soundEnabled)) }
    showToast(if (soundEnabled) "Agent Clock alarm sound ON" else "Agent Clock alarms set to silent")
  }

  // ── v4.8.0: Microsoft Edge Neural TTS ──

  fun toggleSpeakMessage(messageId: String, text: String) {
    val cfg = _uiState.value.providerConfig
    edgeTtsEngine.toggleSpeak(
        messageId = messageId,
        rawText = text,
        voiceShortName = cfg.ttsVoiceShortName,
        ratePercent = cfg.ttsRatePercent,
    )
  }

  fun stopSpeaking() {
    edgeTtsEngine.stop()
  }

  fun loadTtsVoices(forceRefresh: Boolean = false) {
    viewModelScope.launch {
      edgeTtsEngine.fetchVoices(forceRefresh = forceRefresh)
    }
  }

  fun setTtsVoice(voiceShortName: String) {
    val clean = voiceShortName.trim().ifBlank { EdgeTtsEngine.DEFAULT_VOICE }
    edgeTtsEngine.stop()
    configStore.setTtsVoiceShortName(clean)
    _uiState.update { it.copy(providerConfig = it.providerConfig.copy(ttsVoiceShortName = clean)) }
    val label =
        if (OfflineNeuralTtsManager.isOfflineVoiceKey(clean)) {
          edgeTtsEngine.offlineManager.findVoice(clean)?.displayName ?: clean
        } else {
          _uiState.value.ttsVoices.firstOrNull { it.shortName == clean }?.displayName ?: clean
        }
    showToast("Voice set to $label")
  }

  fun setTtsRatePercent(ratePercent: Int) {
    val clamped = ratePercent.coerceIn(-40, 60)
    configStore.setTtsRatePercent(clamped)
    _uiState.update { it.copy(providerConfig = it.providerConfig.copy(ttsRatePercent = clamped)) }
  }

  fun previewTtsVoice(voice: EdgeVoiceInfo) {
    val rate = _uiState.value.providerConfig.ttsRatePercent
    edgeTtsEngine.speak(
        messageId = "preview_${voice.shortName}",
        rawText = "Hello! I am ${voice.displayName.substringBefore(' ')}, ready to read your OpencodeX chats aloud.",
        voiceShortName = voice.shortName,
        ratePercent = rate,
    )
  }

  fun previewOfflineTtsVoice(voice: OfflineNeuralVoice) {
    val rate = _uiState.value.providerConfig.ttsRatePercent
    edgeTtsEngine.speak(
        messageId = "preview_${voice.voiceKey}",
        rawText = "Hello! I am ${voice.displayName.substringBefore(' ')}, running natively offline on your phone.",
        voiceShortName = voice.voiceKey,
        ratePercent = rate,
    )
  }

  fun downloadOfflineTtsVoice(voiceId: String) {
    viewModelScope.launch {
      val result = edgeTtsEngine.offlineManager.downloadAndInstallVoice(voiceId)
      result
          .onSuccess { voice ->
            configStore.setTtsVoiceShortName(voice.voiceKey)
            _uiState.update {
              it.copy(providerConfig = it.providerConfig.copy(ttsVoiceShortName = voice.voiceKey))
            }
            showToast("Offline voice ${voice.displayName} installed & selected")
          }
          .onFailure { err ->
            showToast("Voice download failed: ${err.message?.take(100) ?: "unknown error"}", isError = true)
          }
    }
  }

  fun deleteOfflineTtsVoice(voiceId: String) {
    viewModelScope.launch {
      edgeTtsEngine.stop()
      val deletedKey = "${OfflineNeuralVoice.OFFLINE_VOICE_PREFIX}${OfflineNeuralTtsManager.stripPrefix(voiceId)}"
      val ok = edgeTtsEngine.offlineManager.deleteVoice(voiceId)
      if (ok && _uiState.value.providerConfig.ttsVoiceShortName == deletedKey) {
        val fallback = edgeTtsEngine.offlineManager.firstInstalledVoiceKey() ?: EdgeTtsEngine.DEFAULT_VOICE
        configStore.setTtsVoiceShortName(fallback)
        _uiState.update { it.copy(providerConfig = it.providerConfig.copy(ttsVoiceShortName = fallback)) }
      }
      if (ok) showToast("Offline voice removed")
    }
  }

  fun refreshOfflineTtsState() {
    edgeTtsEngine.offlineManager.refreshState()
  }

  fun refreshAgentClockPermissions() {
    val perms = AgentClockScheduler.inspectPermissions(appContext)
    _uiState.update { it.copy(clockPermissions = perms) }
  }

  fun consumeMinimizeRequest() {
    _minimizeRequested.value = false
  }

  fun minimizeToBackground() {
    _minimizeRequested.value = true
  }

  fun cancelPendingAppClose() {
    appCloseCountdownJob?.cancel()
    appCloseCountdownJob = null
    _uiState.update { it.copy(pendingAppClose = null) }
    showToast("Cancelled AI app close")
  }

  fun confirmPendingAppCloseNow() {
    val pending = _uiState.value.pendingAppClose ?: return
    appCloseCountdownJob?.cancel()
    appCloseCountdownJob = null
    _uiState.update { it.copy(pendingAppClose = null) }
    if (pending.mode == "minimize") {
      minimizeToBackground()
    } else {
      exitApplication()
    }
  }

  fun triggerAgentAppClose(reason: String, mode: String = "full") {
    val cleanReason = reason.trim().ifBlank { "Task completed" }
    val normalizedMode = if (mode.equals("minimize", ignoreCase = true)) "minimize" else "full"
    val allowed = _uiState.value.providerConfig.allowAgentAppClose
    ByoakHarnessLogger.info("AI close_app requested (mode=$normalizedMode, allowed=$allowed): $cleanReason")
    if (!allowed) {
      _uiState.update {
        it.copy(
            pendingAppClose =
                PendingAppCloseState(
                    reason = cleanReason,
                    mode = normalizedMode,
                    secondsRemaining = 0,
                    blockedBySetting = true,
                ),
        )
      }
      return
    }
    appCloseCountdownJob?.cancel()
    appCloseCountdownJob =
        viewModelScope.launch {
          for (sec in 5 downTo 1) {
            _uiState.update {
              it.copy(
                  pendingAppClose =
                      PendingAppCloseState(
                          reason = cleanReason,
                          mode = normalizedMode,
                          secondsRemaining = sec,
                          blockedBySetting = false,
                      ),
              )
            }
            delay(1_000L)
          }
          _uiState.update { it.copy(pendingAppClose = null) }
          if (normalizedMode == "minimize") {
            minimizeToBackground()
          } else {
            exitApplication()
          }
        }
  }

  fun scheduleAgentClock(
      label: String,
      prompt: String,
      delayMinutes: Int,
      sleepMode: AgentSleepMode,
      sessionTarget: AgentClockSessionTarget = AgentClockSessionTarget.SAME_SESSION,
      newSessionTitle: String = "",
      watchCommand: String = "",
      watchJobId: String = "",
      closeAfterWake: Boolean = false,
      sleepImmediately: Boolean = false,
      fromAiTool: Boolean = false,
  ) {
    val cfg = _uiState.value.providerConfig
    if (!cfg.agentClockEnabled) {
      showToast("Agent Clock is disabled in App Settings", isError = true)
      return
    }
    val cleanPrompt = prompt.trim()
    if (cleanPrompt.isEmpty()) {
      showToast("Enter a wake-up prompt for the Agent Clock", isError = true)
      return
    }
    val nextDepth = if (fromAiTool) activeWakeChainDepth + 1 else 1
    if (fromAiTool && nextDepth > cfg.agentClockMaxChain) {
      val msg =
          "Agent Clock safety limit reached (${cfg.agentClockMaxChain} consecutive auto-wakeups). Reset or raise the cap in App Settings."
      ByoakHarnessLogger.warn(msg)
      showToast(msg, isError = true)
      return
    }

    viewModelScope.launch {
      val cleanLabel = label.trim().ifBlank { "Agent Clock" }
      val ws = _uiState.value.activeWorkspacePath.ifBlank { RuntimeEnvironment.defaultWorkspaceDir(appContext).absolutePath }
      var resolvedJobId = watchJobId.trim()
      val cleanCmd = watchCommand.trim()

      // If user supplied a local command to watch in Light Sleep, start it on the bridge now.
      if (sleepMode == AgentSleepMode.LIGHT_SLEEP && cleanCmd.isNotEmpty() && resolvedJobId.isEmpty()) {
        if (!OpenCodeEngineManager.isEngineAlive()) {
          val booted = withContext(Dispatchers.IO) { OpenCodeEngineManager.startBridgeOnlyBlocking(appContext) }
          if (!booted) {
            showToast("Could not start local bridge for background job", isError = true)
            return@launch
          }
        }
        val started =
            runCatching {
              bridgeClient.startBackgroundJob(
                  command = cleanCmd,
                  dir = ws,
                  wakePrompt = cleanPrompt,
                  wakeLabel = cleanLabel,
              )
            }.getOrElse { err ->
              showToast("Background job failed: ${err.message ?: "unknown"}", isError = true)
              return@launch
            }
        resolvedJobId = started.id
        refreshBackgroundJobs()
      }

      val now = System.currentTimeMillis()
      val clampedDelay =
          when {
            delayMinutes >= 1 -> delayMinutes.coerceAtMost(10_080)
            resolvedJobId.isNotEmpty() -> 0
            else -> 1
          }
      val triggerAtMs = if (clampedDelay > 0) now + clampedDelay * 60_000L else 0L
      val item =
          AgentClockItem(
              id = "clk_${now}_${(1000..9999).random()}",
              label = cleanLabel,
              prompt = cleanPrompt,
              triggerAtMs = triggerAtMs,
              createdAtMs = now,
              sleepMode = sleepMode,
              targetAgentMode = cfg.agentMode,
              targetSessionId = _uiState.value.activeSessionId.orEmpty(),
              sessionTarget = sessionTarget,
              newSessionTitle = newSessionTitle.trim(),
              targetHarnessProfileId = _uiState.value.activeHarnessProfileId,
              workspacePath = ws,
              watchJobId = resolvedJobId,
              watchCommand = cleanCmd,
              closeAfterWake = closeAfterWake,
              chainDepth = nextDepth,
              status = AgentClockStatus.SCHEDULED,
          )
      clockStore.upsert(item)

      val exactUsed =
          if (triggerAtMs > 0L) {
            AgentClockScheduler.schedule(appContext, item)
          } else {
            true
          }

      ByoakHarnessLogger.info(
          "Agent Clock scheduled: \"${item.label}\" · ${sleepMode.displayName} · delay=${clampedDelay}m · job=${resolvedJobId.ifBlank { "none" }} · chain=$nextDepth/${cfg.agentClockMaxChain}",
      )

      if (sleepMode == AgentSleepMode.LIGHT_SLEEP) {
        OpenCodeForegroundService.enterLightSleep(appContext, cleanLabel)
        showToast(
            if (resolvedJobId.isNotEmpty()) "Light Sleep active · watching job $resolvedJobId"
            else "Light Sleep Agent Clock set (${clampedDelay}m)",
        )
        if (sleepImmediately) {
          delay(450L)
          minimizeToBackground()
        }
      } else {
        showToast(
            if (exactUsed) "Deep Sleep Alarm set for ${clampedDelay}m · ${item.label}"
            else "Alarm set (${clampedDelay}m) — grant Exact Alarms in Settings for Doze precision",
        )
        if (sleepImmediately) {
          delay(550L)
          exitApplication()
        } else if (fromAiTool && cfg.allowAgentAppClose) {
          triggerAgentAppClose("Deep Sleep Agent Clock armed (${clampedDelay}m): ${item.label}", mode = "full")
        }
      }
    }
  }

  fun cancelAgentClock(clockId: String) {
    AgentClockScheduler.cancel(appContext, clockId)
    val item = clockStore.getById(clockId)
    clockStore.updateStatus(clockId, AgentClockStatus.CANCELLED, "Cancelled by user")
    if (item != null && item.watchJobId.isNotBlank()) {
      killBackgroundJob(item.watchJobId)
    }
    showToast("Agent Clock cancelled")
  }

  fun runAgentClockNow(clockId: String) {
    val item = clockStore.getById(clockId) ?: return
    AgentClockScheduler.cancel(appContext, clockId)
    clockStore.updateStatus(clockId, AgentClockStatus.FIRED, "Triggered manually")
    AgentClockWakeBus.enqueueWake(clockId)
    closePanel()
  }

  fun clearAgentClockHistory() {
    clockStore.clearHistory()
    showToast("Cleared past Agent Clock entries")
  }

  fun refreshBackgroundJobs() {
    if (!_uiState.value.isUsingLocalBridge || !OpenCodeEngineManager.isEngineAlive()) {
      _uiState.update { it.copy(backgroundJobs = emptyList()) }
      return
    }
    viewModelScope.launch {
      runCatching { bridgeClient.listBackgroundJobs() }
          .onSuccess { jobs -> _uiState.update { it.copy(backgroundJobs = jobs) } }
    }
  }

  fun killBackgroundJob(jobId: String) {
    if (jobId.isBlank()) return
    viewModelScope.launch {
      runCatching { bridgeClient.killBackgroundJob(jobId) }
          .onSuccess {
            showToast("Stopped background job $jobId")
            refreshBackgroundJobs()
          }
          .onFailure { err ->
            showToast("Could not stop job: ${err.message ?: "unknown"}", isError = true)
          }
    }
  }

  fun handleAgentClockWakeFromActivity(clockId: String) {
    val item = clockStore.getById(clockId) ?: return
    if (item.status == AgentClockStatus.COMPLETED || item.status == AgentClockStatus.CANCELLED) return
    AgentClockWakeBus.enqueueWake(clockId)
  }

  private fun executePendingAgentClockWake(pending: AgentClockWakeBus.PendingWake) {
    AgentClockWakeBus.consumeWake(pending.clockId)
    val item = clockStore.getById(pending.clockId) ?: return
    if (item.status == AgentClockStatus.COMPLETED || item.status == AgentClockStatus.CANCELLED) return

    activeWakeChainDepth = item.chainDepth
    val effectivePrompt = pending.promptOverride?.takeIf { it.isNotBlank() } ?: item.prompt
    ByoakHarnessLogger.info(
        "Agent Clock woke UI: \"${item.label}\" (chain=${item.chainDepth}, mode=${item.targetAgentMode.wireValue}, sessionTarget=${item.sessionTarget.wireValue}, targetSessionId=${item.targetSessionId.ifBlank { "none" }})",
    )
    showToast("Agent Clock woke: ${item.label}")

    viewModelScope.launch {
      activeClockWakeInProgress = true
      try {
        // Switch workspace & agent mode to match the clock target.
        val resolvedWs =
            if (item.workspacePath.isNotBlank() && File(item.workspacePath).isDirectory) {
              if (_uiState.value.activeWorkspacePath != item.workspacePath) {
                configStore.setActiveWorkspace(item.workspacePath)
                _uiState.update { it.copy(activeWorkspacePath = item.workspacePath) }
              }
              item.workspacePath
            } else {
              _uiState.value.activeWorkspacePath.ifBlank {
                RuntimeEnvironment.defaultWorkspaceDir(appContext).absolutePath
              }
            }

        if (item.targetAgentMode != _uiState.value.providerConfig.agentMode) {
          setAgentMode(item.targetAgentMode)
        }
        if (item.targetAgentMode == AgentMode.BYOAK_HARNESS && item.targetHarnessProfileId.isNotBlank()) {
          if (_uiState.value.harnessProfiles.any { it.id == item.targetHarnessProfileId }) {
            setActiveHarnessProfile(item.targetHarnessProfileId)
          }
        }

        val wakeMessageText = "[Agent Clock · ${item.label}]\n$effectivePrompt"

        when (item.targetAgentMode) {
          AgentMode.OPENCODE -> {
            // Wait for local or remote OpenCode engine to become ready (up to 45s)
            if (!_uiState.value.isServerConnected) {
              if (OpenCodeEngineManager.snapshot.value.state !is EngineState.Starting) {
                startLocalEngine()
              }
              val deadline = System.currentTimeMillis() + 45_000L
              while (!_uiState.value.isServerConnected && System.currentTimeMillis() < deadline) {
                delay(350L)
              }
              if (!_uiState.value.isServerConnected) {
                clockStore.updateStatus(item.id, AgentClockStatus.FAILED, "OpenCode engine did not connect in time")
                showToast("Agent Clock could not connect to OpenCode engine", isError = true)
                return@launch
              }
            }

            // Always fetch fresh sessions directly from server so cold-start
            // wakes NEVER race with reloadSessions() or accidentally create a new session!
            val freshSessions = runCatching { apiClient.listSessions(resolvedWs) }.getOrDefault(_uiState.value.sessions)

            val resolvedSessionId: String =
                if (item.sessionTarget == AgentClockSessionTarget.NEW_SESSION) {
                  val customTitle =
                      item.newSessionTitle.trim().ifBlank { item.label.ifBlank { "Agent Clock" } }
                  val created =
                      runCatching {
                        apiClient.createSession(
                            directory = resolvedWs,
                            title = customTitle,
                            agentId = _uiState.value.selectedAgentId,
                            modelRef = _uiState.value.selectedModelRef,
                        )
                      }.getOrElse { err ->
                        clockStore.updateStatus(item.id, AgentClockStatus.FAILED, "Could not create wake session: ${err.message}")
                        showToast("Agent Clock failed to create new session", isError = true)
                        return@launch
                      }
                  _uiState.update { st ->
                    st.copy(
                        sessions = listOf(created) + freshSessions.filterNot { it.id == created.id },
                        activeSessionId = created.id,
                        messages = emptyList(),
                        sessionDiffs = emptyList(),
                        isSessionBusy = false,
                    )
                  }
                  created.id
                } else {
                  // SAME_SESSION (default): resume the AI's exact saved session!
                  val exactMatch =
                      item.targetSessionId.takeIf { id -> id.isNotBlank() && freshSessions.any { it.id == id } }
                  val targetId =
                      exactMatch
                          ?: item.targetSessionId.takeIf { it.isNotBlank() }
                          ?: freshSessions.firstOrNull()?.id
                  if (targetId != null) {
                    val targetSession = freshSessions.firstOrNull { it.id == targetId }
                    _uiState.update { st ->
                      st.copy(
                          sessions = freshSessions,
                          activeSessionId = targetId,
                          selectedAgentId = targetSession?.agentId ?: st.selectedAgentId,
                          selectedModelRef = targetSession?.modelRef ?: st.selectedModelRef,
                          isSessionBusy = false,
                      )
                    }
                    // Await loading prior messages synchronously so the resumed thread renders cleanly
                    reloadMessages(targetId)
                    targetId
                  } else {
                    val created =
                        apiClient.createSession(
                            directory = resolvedWs,
                            title = item.label.ifBlank { "Agent Clock" },
                            agentId = _uiState.value.selectedAgentId,
                            modelRef = _uiState.value.selectedModelRef,
                        )
                    _uiState.update { st ->
                      st.copy(
                          sessions = listOf(created) + freshSessions,
                          activeSessionId = created.id,
                          messages = emptyList(),
                          sessionDiffs = emptyList(),
                      )
                    }
                    created.id
                  }
                }

            clockStore.updateStatus(
                item.id,
                AgentClockStatus.COMPLETED,
                "Woke (${item.sessionTarget.displayName}) & sent: ${effectivePrompt.take(110)}",
            )
            sendPrompt(overrideText = wakeMessageText, explicitSessionId = resolvedSessionId)
          }
          AgentMode.BYOAK_HARNESS -> {
            if (item.sessionTarget == AgentClockSessionTarget.NEW_SESSION) {
              val pid = _uiState.value.activeHarnessProfileId
              val note =
                  item.newSessionTitle.trim().takeIf { it.isNotBlank() }?.let {
                    listOf(
                        OpenCodeMessage.LedgerNote(
                            id = "clk_session_${System.currentTimeMillis()}",
                            sessionID = pid,
                            kind = "agent_clock",
                            summary = "Agent Clock session · $it",
                            createdAtMs = System.currentTimeMillis(),
                        ),
                    )
                  } ?: emptyList()
              if (pid.isNotBlank()) {
                _uiState.update { it.copy(harnessThreads = it.harnessThreads + (pid to note)) }
                harnessThreadStore.save(_uiState.value.harnessThreads)
              }
            }
            clockStore.updateStatus(
                item.id,
                AgentClockStatus.COMPLETED,
                "Woke (${item.sessionTarget.displayName}) & sent: ${effectivePrompt.take(110)}",
            )
            sendPrompt(overrideText = wakeMessageText)
          }
          AgentMode.BYOAK_DIRECT -> {
            if (item.sessionTarget == AgentClockSessionTarget.NEW_SESSION) {
              _uiState.update { it.copy(byoakMessages = emptyList()) }
            }
            clockStore.updateStatus(
                item.id,
                AgentClockStatus.COMPLETED,
                "Woke (${item.sessionTarget.displayName}) & sent: ${effectivePrompt.take(110)}",
            )
            sendPrompt(overrideText = wakeMessageText)
          }
        }
      } finally {
        activeClockWakeInProgress = false
      }
    }
  }

  private fun startControlEventStream() {
    if (controlEventsJob?.isActive == true) return
    if (!_uiState.value.isUsingLocalBridge) return
    controlEventsJob =
        viewModelScope.launch {
          while (true) {
            if (!OpenCodeEngineManager.isEngineAlive()) {
              delay(1_500L)
              continue
            }
            runCatching {
              bridgeClient.streamControlEvents { ev ->
                handleBridgeControlEvent(ev)
              }
            }
            delay(2_000L)
          }
        }
  }

  private fun stopControlEventStream() {
    controlEventsJob?.cancel()
    controlEventsJob = null
  }

  private fun handleBridgeControlEvent(ev: BridgeControlEvent) {
    if (ev.id.isNotBlank() && !seenControlEventIds.add(ev.id)) {
      return
    }
    when (ev.action) {
      "close_app" -> {
        viewModelScope.launch {
          triggerAgentAppClose(reason = ev.reason, mode = ev.mode.ifBlank { "full" })
        }
      }
      "schedule_clock" -> {
        viewModelScope.launch {
          val mode =
              if (ev.mode.equals("light_sleep", ignoreCase = true) || ev.jobId.isNotBlank()) {
                AgentSleepMode.LIGHT_SLEEP
              } else {
                AgentSleepMode.DEEP_SLEEP
              }
          scheduleAgentClock(
              label = ev.label.ifBlank { "Agent Clock" },
              prompt = ev.prompt,
              delayMinutes = ev.delayMinutes,
              sleepMode = mode,
              sessionTarget = AgentClockSessionTarget.fromWire(ev.sessionTarget),
              newSessionTitle = ev.sessionTitle,
              watchCommand = ev.command,
              watchJobId = ev.jobId,
              closeAfterWake = ev.closeAfterWake,
              sleepImmediately = false,
              fromAiTool = true,
          )
        }
      }
      "cancel_clock" -> {
        if (ev.clockId.isNotBlank()) {
          viewModelScope.launch { cancelAgentClock(ev.clockId) }
        }
      }
      "job_completed" -> {
        viewModelScope.launch {
          refreshBackgroundJobs()
          val matchedClock = clockStore.findScheduledByJobId(ev.jobId)
          if (matchedClock != null) {
            AgentClockScheduler.cancel(appContext, matchedClock.id)
            val tail = ev.outputTail.trim().takeLast(2500)
            val enrichedPrompt =
                buildString {
                  append(matchedClock.prompt)
                  append("\n\n[Local background job finished]")
                  append("\nJob ID: ").append(ev.jobId)
                  append("\nCommand: ").append(ev.command.ifBlank { matchedClock.watchCommand })
                  append("\nStatus: ").append(ev.mode.ifBlank { if (ev.exitCode == 0) "completed" else "failed" })
                  append(" (exit code ").append(ev.exitCode).append(", ").append(ev.durationMs).append(" ms)")
                  if (tail.isNotBlank()) {
                    append("\nOutput tail:\n").append(tail)
                  }
                }
            clockStore.updateStatus(
                matchedClock.id,
                AgentClockStatus.FIRED,
                "Background job finished (exit ${ev.exitCode}) — waking AI",
            )
            OpenCodeForegroundService.wakeForAgentClock(appContext, matchedClock.id, enrichedPrompt)
          } else {
            showToast("Background job finished (exit ${ev.exitCode}): ${ev.command.take(40)}")
          }
        }
      }
      "swarm_dead_end" -> {
        viewModelScope.launch {
          refreshSwarmState(silent = true)
          val wakePrompt =
              ev.prompt.trim().ifBlank {
                "Agent Swarm task ${ev.label.ifBlank { ev.jobId }} hit a dead end. Inspect swarm_status and resolve."
              }
          val now = System.currentTimeMillis()
          val ws = _uiState.value.activeWorkspacePath.ifBlank { RuntimeEnvironment.defaultWorkspaceDir(appContext).absolutePath }
          val cfg = _uiState.value.providerConfig
          val clock =
              AgentClockItem(
                  id = "swarm_wake_${now}_${(1000..9999).random()}",
                  label = ev.label.ifBlank { "Swarm Dead End" },
                  prompt = wakePrompt,
                  triggerAtMs = now,
                  createdAtMs = now,
                  sleepMode = AgentSleepMode.LIGHT_SLEEP,
                  targetAgentMode = cfg.agentMode,
                  targetSessionId = _uiState.value.activeSessionId.orEmpty(),
                  sessionTarget = AgentClockSessionTarget.fromWire(ev.sessionTarget),
                  newSessionTitle = ev.sessionTitle,
                  targetHarnessProfileId = _uiState.value.activeHarnessProfileId,
                  workspacePath = ws,
                  watchJobId = ev.jobId,
                  watchCommand = ev.command,
                  closeAfterWake = false,
                  chainDepth = 0,
                  status = AgentClockStatus.FIRED,
                  lastResultSummary = "Swarm dead end — escalating full bot notebook to AI",
              )
          clockStore.upsert(clock)
          OpenCodeForegroundService.wakeForAgentClock(appContext, clock.id, wakePrompt)
        }
      }
      "swarm_task_completed" -> {
        viewModelScope.launch {
          refreshSwarmState(silent = true)
          if (ev.prompt.isNotBlank()) {
            val now = System.currentTimeMillis()
            val ws = _uiState.value.activeWorkspacePath.ifBlank { RuntimeEnvironment.defaultWorkspaceDir(appContext).absolutePath }
            val cfg = _uiState.value.providerConfig
            val clock =
                AgentClockItem(
                    id = "swarm_done_${now}_${(1000..9999).random()}",
                    label = ev.label.ifBlank { "Swarm Completed" },
                    prompt = ev.prompt,
                    triggerAtMs = now,
                    createdAtMs = now,
                    sleepMode = AgentSleepMode.LIGHT_SLEEP,
                    targetAgentMode = cfg.agentMode,
                    targetSessionId = _uiState.value.activeSessionId.orEmpty(),
                    sessionTarget = AgentClockSessionTarget.fromWire(ev.sessionTarget),
                    newSessionTitle = ev.sessionTitle,
                    targetHarnessProfileId = _uiState.value.activeHarnessProfileId,
                    workspacePath = ws,
                    watchJobId = ev.jobId,
                    watchCommand = ev.command,
                    closeAfterWake = false,
                    chainDepth = 0,
                    status = AgentClockStatus.FIRED,
                    lastResultSummary = "Swarm task completed — notifying AI",
                )
            clockStore.upsert(clock)
            OpenCodeForegroundService.wakeForAgentClock(appContext, clock.id, ev.prompt)
          } else {
            showToast("Swarm completed: ${ev.label.ifBlank { ev.jobId }}")
          }
        }
      }
    }
  }

  // ---- v5.0.0: Agent Swarm Engine ----

  private suspend fun ensureBridgeReadyForSwarm(): Boolean {
    if (!_uiState.value.isUsingLocalBridge) {
      showToast("Agent Swarm runs on the local on-device bridge", isError = true)
      return false
    }
    if (OpenCodeEngineManager.isEngineAlive()) return true
    val booted = withContext(Dispatchers.IO) { OpenCodeEngineManager.startBridgeOnlyBlocking(appContext) }
    if (!booted) {
      showToast("Could not start local bridge for Agent Swarm", isError = true)
    }
    return booted
  }

  fun refreshSwarmState(silent: Boolean = true) {
    if (!_uiState.value.isUsingLocalBridge || !OpenCodeEngineManager.isEngineAlive()) {
      if (!silent) _uiState.update { it.copy(swarmLoading = false) }
      return
    }
    if (!silent) _uiState.update { it.copy(swarmLoading = true) }
    viewModelScope.launch {
      runCatching { bridgeClient.getSwarmState() }
          .onSuccess { snap ->
            _uiState.update { it.copy(swarm = snap, swarmLoading = false) }
          }
          .onFailure { err ->
            _uiState.update { it.copy(swarmLoading = false) }
            if (!silent) {
              showToast("Swarm refresh failed: ${err.message ?: "bridge unavailable"}", isError = true)
            }
          }
    }
  }

  fun dispatchSwarmTask(
      title: String,
      goal: String,
      commands: List<String> = emptyList(),
      autoMatchPlaybook: Boolean = true,
      maxRetries: Int = 5,
      wakeOnDeadEnd: Boolean = true,
      wakeOnComplete: Boolean = false,
      sessionTarget: AgentClockSessionTarget = AgentClockSessionTarget.SAME_SESSION,
      sessionTitle: String = "",
  ) {
    val cleanGoal = goal.trim()
    val cleanTitle = title.trim().ifBlank { cleanGoal.take(64) }
    val cleanCmds = commands.map { it.trim() }.filter { it.isNotEmpty() }
    if (cleanGoal.isEmpty() && cleanCmds.isEmpty()) {
      showToast("Enter a goal or command for the Swarm", isError = true)
      return
    }
    viewModelScope.launch {
      if (!ensureBridgeReadyForSwarm()) return@launch
      val ws = _uiState.value.activeWorkspacePath.ifBlank { RuntimeEnvironment.defaultWorkspaceDir(appContext).absolutePath }
      runCatching {
        bridgeClient.dispatchSwarmTask(
            title = cleanTitle.ifBlank { cleanCmds.firstOrNull()?.take(48) ?: "Swarm Task" },
            goal = cleanGoal.ifBlank { cleanTitle },
            dir = ws,
            commands = cleanCmds,
            autoMatchPlaybook = autoMatchPlaybook,
            maxRetries = maxRetries.coerceIn(1, 10),
            wakeOnDeadEnd = wakeOnDeadEnd,
            wakeOnComplete = wakeOnComplete,
            sessionTarget = sessionTarget.wireValue,
            sessionTitle = sessionTitle.trim(),
        )
      }.onSuccess { task ->
        OpenCodeForegroundService.enterLightSleep(appContext, "Swarm: ${task.title}")
        showToast("Swarm bot queued: ${task.title}")
        refreshSwarmState(silent = true)
      }.onFailure { err ->
        showToast("Swarm dispatch failed: ${err.message ?: "unknown"}", isError = true)
      }
    }
  }

  fun cancelSwarmTask(taskId: String) {
    if (taskId.isBlank()) return
    viewModelScope.launch {
      runCatching { bridgeClient.cancelSwarmTask(taskId) }
          .onSuccess {
            showToast("Cancelled Swarm task")
            refreshSwarmState(silent = true)
          }
          .onFailure { err ->
            showToast("Cancel failed: ${err.message ?: "unknown"}", isError = true)
          }
    }
  }

  fun retrySwarmTask(taskId: String) {
    if (taskId.isBlank()) return
    viewModelScope.launch {
      if (!ensureBridgeReadyForSwarm()) return@launch
      runCatching { bridgeClient.retrySwarmTask(taskId) }
          .onSuccess { task ->
            showToast("Re-queued Swarm task: ${task.title}")
            refreshSwarmState(silent = true)
          }
          .onFailure { err ->
            showToast("Retry failed: ${err.message ?: "unknown"}", isError = true)
          }
    }
  }

  fun deleteSwarmTask(taskId: String) {
    if (taskId.isBlank()) return
    viewModelScope.launch {
      runCatching { bridgeClient.deleteSwarmTask(taskId) }
          .onSuccess { refreshSwarmState(silent = true) }
          .onFailure { err ->
            showToast("Delete failed: ${err.message ?: "unknown"}", isError = true)
          }
    }
  }

  fun learnSwarmPattern(
      title: String,
      triggers: List<String>,
      commands: List<String>,
      fixesErrorSignature: String = "",
      notes: String = "",
  ) {
    val cleanCmds = commands.map { it.trim() }.filter { it.isNotEmpty() }
    if (cleanCmds.isEmpty()) {
      showToast("Provide at least one command to save to the Playbook", isError = true)
      return
    }
    viewModelScope.launch {
      if (!ensureBridgeReadyForSwarm()) return@launch
      runCatching {
        bridgeClient.learnSwarm(
            kind = "do",
            title = title.trim().ifBlank { cleanCmds.first().take(48) },
            triggers = triggers.map { it.trim() }.filter { it.isNotEmpty() },
            commands = cleanCmds,
            fixesErrorSignature = fixesErrorSignature.trim(),
            reason = notes.trim(),
            source = "manual",
        )
      }.onSuccess {
        showToast("Saved DO pattern to Swarm Playbook")
        refreshSwarmState(silent = true)
      }.onFailure { err ->
        showToast("Could not save pattern: ${err.message ?: "unknown"}", isError = true)
      }
    }
  }

  fun learnSwarmAvoidRule(commandPattern: String, errorSignature: String = "", reason: String = "") {
    val cleanCmd = commandPattern.trim()
    if (cleanCmd.isEmpty()) {
      showToast("Enter a command pattern to avoid", isError = true)
      return
    }
    viewModelScope.launch {
      if (!ensureBridgeReadyForSwarm()) return@launch
      runCatching {
        bridgeClient.learnSwarm(
            kind = "dont",
            command = cleanCmd,
            errorSignature = errorSignature.trim(),
            reason = reason.trim().ifBlank { "Marked Do-Not-Do by user" },
            source = "manual",
        )
      }.onSuccess {
        showToast("Added DON'T avoid rule")
        refreshSwarmState(silent = true)
      }.onFailure { err ->
        showToast("Could not save avoid rule: ${err.message ?: "unknown"}", isError = true)
      }
    }
  }

  fun deleteSwarmPlaybookEntry(id: String) {
    if (id.isBlank()) return
    viewModelScope.launch {
      runCatching { bridgeClient.deleteSwarmPlaybookEntry(id) }
          .onSuccess {
            showToast("Removed Swarm rule")
            refreshSwarmState(silent = true)
          }
          .onFailure { err ->
            showToast("Remove failed: ${err.message ?: "unknown"}", isError = true)
          }
    }
  }

  fun clearSwarmNotes() {
    viewModelScope.launch {
      runCatching { bridgeClient.clearSwarmNotes() }
          .onSuccess {
            showToast("Cleared Swarm notebook")
            refreshSwarmState(silent = true)
          }
          .onFailure { err ->
            showToast("Clear failed: ${err.message ?: "unknown"}", isError = true)
          }
    }
  }

  fun setSwarmConfig(
      workerCount: Int? = null,
      autoLearnEnabled: Boolean? = null,
      autoRecoverBgJobs: Boolean? = null,
  ) {
    viewModelScope.launch {
      if (!ensureBridgeReadyForSwarm()) return@launch
      runCatching {
        bridgeClient.setSwarmConfig(
            workerCount = workerCount,
            autoLearnEnabled = autoLearnEnabled,
            autoRecoverBgJobs = autoRecoverBgJobs,
        )
      }.onSuccess { snap ->
        _uiState.update { it.copy(swarm = snap) }
        if (workerCount != null) {
          if (snap.workerCount < workerCount) {
            showToast("RAM guard capped Swarm at ${snap.workerCount} parallel bot(s)")
          } else {
            showToast("Swarm pool set to ${snap.workerCount} bot(s)")
          }
        }
      }.onFailure { err ->
        showToast("Swarm config update failed: ${err.message ?: "unknown"}", isError = true)
      }
    }
  }

  fun wakeAiWithSwarmTask(task: SwarmTask) {
    val prompt = task.buildAiReportPrompt()
    closePanel()
    sendPrompt(overrideText = prompt)
  }

  private suspend fun observeOpenCodeMessagesForSwarm() {
    if (!_uiState.value.isUsingLocalBridge || !OpenCodeEngineManager.isEngineAlive()) return
    if (!_uiState.value.swarm.autoLearnEnabled) return
    val currentMessages = _uiState.value.messages
    val observations = OpenCodeSwarmObserver.extractFromMessages(currentMessages)
    var learnedAny = false
    for (obs in observations) {
      if (!observedSwarmKeys.add(obs.observationKey)) continue
      runCatching {
        bridgeClient.learnSwarm(
            kind = "observe",
            goal = obs.goal,
            command = obs.command,
            output = obs.output,
            isError = obs.isError,
            durationMs = obs.durationMs,
            source = "ai_recorded",
        )
        learnedAny = true
      }
    }
    if (submitStructuredRecipesToSwarm(currentMessages)) {
      learnedAny = true
    }
    if (learnedAny) {
      refreshSwarmState(silent = true)
    }
  }

  private suspend fun observeByoakDirectMessagesForSwarm() {
    if (!_uiState.value.isUsingLocalBridge || !OpenCodeEngineManager.isEngineAlive()) return
    if (!_uiState.value.swarm.autoLearnEnabled) return
    if (submitStructuredRecipesToSwarm(_uiState.value.byoakMessages)) {
      refreshSwarmState(silent = true)
    }
  }

  private suspend fun submitStructuredRecipesToSwarm(messages: List<OpenCodeMessage>): Boolean {
    val recipes = OpenCodeSwarmObserver.extractStructuredRecipes(messages)
    var learnedAny = false
    for (rcp in recipes) {
      if (!observedSwarmKeys.add(rcp.observationKey)) continue
      runCatching {
        bridgeClient.learnSwarm(
            kind = "recipe",
            recipeKind = rcp.recipeKind,
            title = rcp.title,
            goal = rcp.goal,
            filePath = rcp.filePath,
            oldSnippet = rcp.oldSnippet,
            newSnippet = rcp.newSnippet,
            command = rcp.command,
            verifyCommand = rcp.verifyCommand,
            source = "ai_recorded",
        )
        learnedAny = true
      }
    }
    return learnedAny
  }

  // ---- v5.3.0: OpencodeX GitHub Workspace Automation ----

  private suspend fun ensureBridgeReadyForCloud(): Boolean {
    if (!_uiState.value.isUsingLocalBridge) {
      showToast("GitHub Workspace requires the local on-device bridge", isError = true)
      return false
    }
    if (OpenCodeEngineManager.isEngineAlive()) return true
    val booted = withContext(Dispatchers.IO) { OpenCodeEngineManager.startBridgeOnlyBlocking(appContext) }
    if (!booted) {
      showToast("Could not start local bridge for GitHub Workspace", isError = true)
    }
    return booted
  }

  private fun rehydrateCloudWorkspaceIfSaved() {
    val cfg = _uiState.value.providerConfig
    if (cfg.githubPat.isBlank() || cfg.githubMainUrl.isBlank()) {
      viewModelScope.launch {
        runCatching { bridgeClient.getGitHubStatus() }
            .onSuccess { st -> _uiState.update { it.copy(cloudWorkspace = st) } }
      }
      return
    }
    viewModelScope.launch {
      runCatching {
        val connected =
            bridgeClient.connectGitHub(
                pat = cfg.githubPat,
                mainUrl = cfg.githubMainUrl,
                pushCooldownSeconds = cfg.githubPushCooldownSeconds,
            )
        _uiState.update { it.copy(cloudWorkspace = connected) }
        if (cfg.githubLockedRepo.isNotBlank()) {
          val locked =
              bridgeClient.lockGitHubRepo(
                  repoFullName = cfg.githubLockedRepo,
                  defaultBranch = cfg.githubLockedBranch,
                  pushCooldownSeconds = cfg.githubPushCooldownSeconds,
                  executionMode = cfg.githubExecutionMode,
              )
          _uiState.update { it.copy(cloudWorkspace = locked) }
        }
      }.onFailure { err ->
        _uiState.update {
          it.copy(
              cloudWorkspace =
                  it.cloudWorkspace.copy(
                      lastError = err.message ?: "Could not reconnect GitHub Workspace",
                  )
          )
        }
      }
    }
  }

  fun connectGitHubCloud(pat: String, mainUrl: String) {
    val cleanPat = pat.trim()
    val norm = CloudWorkspaceParser.normalizeGitHubOwnerUrl(mainUrl)
    if (cleanPat.isEmpty()) {
      showToast("Paste your GitHub Personal Access Token (PAT) first", isError = true)
      return
    }
    if (norm == null) {
      showToast("Enter a valid GitHub link like https://github.com/username", isError = true)
      return
    }
    viewModelScope.launch {
      _uiState.update {
        it.copy(
            cloudBusy = true,
            cloudActionMessage = "Verifying GitHub token, loading repos & API limits…",
        )
      }
      if (!ensureBridgeReadyForCloud()) {
        _uiState.update { it.copy(cloudBusy = false, cloudActionMessage = "") }
        return@launch
      }
      val cfg = _uiState.value.providerConfig
      runCatching {
        bridgeClient.connectGitHub(
            pat = cleanPat,
            mainUrl = norm.accountUrl,
            pushCooldownSeconds = cfg.githubPushCooldownSeconds,
        )
      }
          .onSuccess { st ->
            configStore.saveGitHubSession(
                pat = cleanPat,
                mainUrl = st.accountUrl.ifBlank { norm.accountUrl },
                login = st.githubLogin.ifBlank { norm.owner },
                pushCooldownSeconds = cfg.githubPushCooldownSeconds,
            )
            val updatedCfg =
                _uiState.value.providerConfig.copy(
                    githubPat = cleanPat,
                    githubMainUrl = st.accountUrl.ifBlank { norm.accountUrl },
                    githubLogin = st.githubLogin.ifBlank { norm.owner },
                )
            _uiState.update {
              it.copy(
                  providerConfig = updatedCfg,
                  cloudWorkspace = st,
                  cloudBusy = false,
                  cloudActionMessage =
                      "Connected as @${st.githubLogin} · ${st.availableRepos.size} repo(s) loaded",
              )
            }
            showToast("GitHub connected as @${st.githubLogin}")
          }
          .onFailure { err ->
            val msg = err.message ?: "GitHub login failed"
            _uiState.update {
              it.copy(
                  cloudBusy = false,
                  cloudActionMessage = "",
                  cloudWorkspace = it.cloudWorkspace.copy(lastError = msg),
              )
            }
            showToast(msg, isError = true)
          }
    }
  }

  fun refreshGitHubRepos() {
    viewModelScope.launch {
      _uiState.update { it.copy(cloudBusy = true, cloudActionMessage = "Loading GitHub repositories…") }
      if (!ensureBridgeReadyForCloud()) {
        _uiState.update { it.copy(cloudBusy = false, cloudActionMessage = "") }
        return@launch
      }
      val cfg = _uiState.value.providerConfig
      runCatching {
        if (!_uiState.value.cloudWorkspace.connected && cfg.githubPat.isNotBlank() && cfg.githubMainUrl.isNotBlank()) {
          bridgeClient.connectGitHub(
              pat = cfg.githubPat,
              mainUrl = cfg.githubMainUrl,
              pushCooldownSeconds = cfg.githubPushCooldownSeconds,
          )
        }
        bridgeClient.listGitHubRepos().second
      }
          .onSuccess { st ->
            _uiState.update {
              it.copy(
                  cloudWorkspace = st,
                  cloudBusy = false,
                  cloudActionMessage = "Loaded ${st.availableRepos.size} repository(s)",
              )
            }
          }
          .onFailure { err ->
            val msg = err.message ?: "Failed to load repositories"
            _uiState.update {
              it.copy(
                  cloudBusy = false,
                  cloudActionMessage = "",
                  cloudWorkspace = it.cloudWorkspace.copy(lastError = msg),
              )
            }
            showToast(msg, isError = true)
          }
    }
  }

  fun lockGitHubRepo(repoFullName: String, defaultBranch: String = "main") {
    val cleanRepo = repoFullName.trim()
    if (cleanRepo.isEmpty()) {
      showToast("Select a repository from the dropdown first", isError = true)
      return
    }
    viewModelScope.launch {
      _uiState.update {
        it.copy(
            cloudBusy = true,
            cloudActionMessage = "Locking GitHub Workspace to $cleanRepo…",
        )
      }
      if (!ensureBridgeReadyForCloud()) {
        _uiState.update { it.copy(cloudBusy = false, cloudActionMessage = "") }
        return@launch
      }
      val cfg = _uiState.value.providerConfig
      runCatching {
        if (!_uiState.value.cloudWorkspace.connected && cfg.githubPat.isNotBlank() && cfg.githubMainUrl.isNotBlank()) {
          bridgeClient.connectGitHub(
              pat = cfg.githubPat,
              mainUrl = cfg.githubMainUrl,
              pushCooldownSeconds = cfg.githubPushCooldownSeconds,
          )
        }
        bridgeClient.lockGitHubRepo(
            repoFullName = cleanRepo,
            defaultBranch = defaultBranch.ifBlank { "main" },
            pushCooldownSeconds = cfg.githubPushCooldownSeconds,
            executionMode = CloudWorkspaceStatus.MODE_GITHUB,
        )
      }
          .onSuccess { st ->
            configStore.setGitHubLockedRepo(
                repoFullName = st.lockedRepoFullName.ifBlank { cleanRepo },
                defaultBranch = st.lockedRepoBranch.ifBlank { defaultBranch },
                executionMode = st.executionMode,
            )
            val updatedCfg =
                _uiState.value.providerConfig.copy(
                    githubLockedRepo = st.lockedRepoFullName.ifBlank { cleanRepo },
                    githubLockedBranch = st.lockedRepoBranch.ifBlank { defaultBranch },
                    githubExecutionMode = st.executionMode,
                )
            _uiState.update {
              it.copy(
                  providerConfig = updatedCfg,
                  cloudWorkspace = st,
                  cloudBusy = false,
                  cloudActionMessage =
                      "Locked to ${st.lockedRepoFullName} · GitHub Workspace active (local builds blocked)",
              )
            }
            showToast("Locked to ${st.lockedRepoFullName} · GitHub Workspace ON")
          }
          .onFailure { err ->
            val msg = err.message ?: "Failed to lock repository"
            _uiState.update {
              it.copy(
                  cloudBusy = false,
                  cloudActionMessage = "",
                  cloudWorkspace = it.cloudWorkspace.copy(lastError = msg),
              )
            }
            showToast(msg, isError = true)
          }
    }
  }

  fun unlockGitHubRepo() {
    viewModelScope.launch {
      _uiState.update { it.copy(cloudBusy = true, cloudActionMessage = "Unlocking repository…") }
      configStore.clearGitHubLockedRepo()
      val st =
          if (_uiState.value.isUsingLocalBridge && OpenCodeEngineManager.isEngineAlive()) {
            runCatching { bridgeClient.unlockGitHubRepo() }
                .getOrElse {
                  _uiState.value.cloudWorkspace.copy(
                      repoLocked = false,
                      lockedRepoFullName = "",
                      executionMode = CloudWorkspaceStatus.MODE_LOCAL,
                      localBuildBlocked = false,
                      proxyRunning = false,
                  )
                }
          } else {
            _uiState.value.cloudWorkspace.copy(
                repoLocked = false,
                lockedRepoFullName = "",
                executionMode = CloudWorkspaceStatus.MODE_LOCAL,
                localBuildBlocked = false,
                proxyRunning = false,
            )
          }
      _uiState.update {
        it.copy(
            providerConfig =
                it.providerConfig.copy(
                    githubLockedRepo = "",
                    githubLockedBranch = "main",
                    githubExecutionMode = CloudWorkspaceStatus.MODE_LOCAL,
                ),
            cloudWorkspace = st,
            cloudBusy = false,
            cloudActionMessage = "Repository unlocked · Switched to Local Workspace",
        )
      }
      showToast("Repo unlocked · Local Workspace active")
    }
  }

  /**
   * 1-tap Workspace Mode toggle:
   * - If currently Local -> switches to GitHub Workspace (green) if a repo is locked
   * - If currently GitHub -> switches back to Local Workspace (green) while keeping the repo locked
   */
  fun toggleWorkspaceExecutionMode() {
    val current = _uiState.value.cloudWorkspace
    val cfg = _uiState.value.providerConfig
    val currentlyGitHub =
        current.isGitHubModeActive ||
            (cfg.githubExecutionMode == CloudWorkspaceStatus.MODE_GITHUB &&
                cfg.githubLockedRepo.isNotBlank() &&
                current.repoLocked)
    val nextMode =
        if (currentlyGitHub) CloudWorkspaceStatus.MODE_LOCAL
        else CloudWorkspaceStatus.MODE_GITHUB

    if (nextMode == CloudWorkspaceStatus.MODE_GITHUB && !current.repoLocked && cfg.githubLockedRepo.isBlank()) {
      showToast("Select and lock a GitHub repository from the dropdown first", isError = true)
      return
    }

    viewModelScope.launch {
      _uiState.update {
        it.copy(
            cloudBusy = true,
            cloudActionMessage =
                if (nextMode == CloudWorkspaceStatus.MODE_GITHUB) "Switching to GitHub Workspace…"
                else "Switching to Local Workspace…",
        )
      }
      if (!ensureBridgeReadyForCloud()) {
        _uiState.update { it.copy(cloudBusy = false, cloudActionMessage = "") }
        return@launch
      }
      runCatching {
        if (nextMode == CloudWorkspaceStatus.MODE_GITHUB &&
            !_uiState.value.cloudWorkspace.repoLocked &&
            cfg.githubPat.isNotBlank() &&
            cfg.githubLockedRepo.isNotBlank()) {
          if (!_uiState.value.cloudWorkspace.connected) {
            bridgeClient.connectGitHub(
                pat = cfg.githubPat,
                mainUrl = cfg.githubMainUrl,
                pushCooldownSeconds = cfg.githubPushCooldownSeconds,
            )
          }
          bridgeClient.lockGitHubRepo(
              repoFullName = cfg.githubLockedRepo,
              defaultBranch = cfg.githubLockedBranch,
              pushCooldownSeconds = cfg.githubPushCooldownSeconds,
              executionMode = CloudWorkspaceStatus.MODE_GITHUB,
          )
        } else {
          bridgeClient.setGitHubExecutionMode(nextMode)
        }
      }
          .onSuccess { st ->
            configStore.setGitHubExecutionMode(st.executionMode)
            _uiState.update {
              it.copy(
                  providerConfig = it.providerConfig.copy(githubExecutionMode = st.executionMode),
                  cloudWorkspace = st,
                  cloudBusy = false,
                  cloudActionMessage =
                      if (st.isGitHubModeActive)
                        "GitHub Workspace ON · Local builds blocked · Locked to ${st.lockedRepoFullName}"
                      else "Local Workspace ON · Local builds enabled",
              )
            }
            showToast(
                if (st.isGitHubModeActive) "GitHub Workspace active"
                else "Local Workspace active",
            )
          }
          .onFailure { err ->
            val msg = err.message ?: "Failed to switch workspace mode"
            _uiState.update {
              it.copy(
                  cloudBusy = false,
                  cloudActionMessage = "",
                  cloudWorkspace = it.cloudWorkspace.copy(lastError = msg),
              )
            }
            showToast(msg, isError = true)
          }
    }
  }

  fun setGitHubPushCooldown(seconds: Int) {
    val clamped =
        seconds.coerceIn(
            CloudWorkspaceStatus.MIN_PUSH_COOLDOWN_SECONDS,
            CloudWorkspaceStatus.MAX_PUSH_COOLDOWN_SECONDS,
        )
    configStore.setGitHubPushCooldownSeconds(clamped)
    _uiState.update {
      it.copy(
          providerConfig = it.providerConfig.copy(githubPushCooldownSeconds = clamped),
          cloudWorkspace = it.cloudWorkspace.copy(pushCooldownSeconds = clamped),
      )
    }
    viewModelScope.launch {
      if (_uiState.value.isUsingLocalBridge && OpenCodeEngineManager.isEngineAlive()) {
        runCatching { bridgeClient.setGitHubPushCooldown(clamped) }
            .onSuccess { st -> _uiState.update { it.copy(cloudWorkspace = st) } }
      }
    }
  }

  fun refreshCloudWorkspace(fetchRuns: Boolean = true) {
    viewModelScope.launch {
      if (!_uiState.value.isUsingLocalBridge || !OpenCodeEngineManager.isEngineAlive()) return@launch
      _uiState.update { it.copy(cloudBusy = true, cloudActionMessage = "Refreshing GitHub Workspace & API limits…") }
      runCatching {
        if (_uiState.value.cloudWorkspace.connected) {
          runCatching { bridgeClient.refreshGitHubRateLimit() }
        }
        if (fetchRuns && _uiState.value.cloudWorkspace.repoLocked) {
          bridgeClient.listGitHubRuns(limit = 8).second
        } else {
          bridgeClient.getGitHubStatus()
        }
      }
          .onSuccess { st ->
            _uiState.update {
              it.copy(cloudWorkspace = st, cloudBusy = false, cloudActionMessage = "")
            }
          }
          .onFailure { err ->
            _uiState.update {
              it.copy(
                  cloudBusy = false,
                  cloudActionMessage = "",
                  cloudWorkspace = it.cloudWorkspace.copy(lastError = err.message ?: "Refresh failed"),
              )
            }
          }
    }
  }

  fun pushToCloudWorkspace(commitMessage: String = "") {
    viewModelScope.launch {
      _uiState.update {
        it.copy(
            cloudBusy = true,
            cloudActionMessage = "Scanning secrets & pushing to locked GitHub repo…",
        )
      }
      if (!ensureBridgeReadyForCloud()) {
        _uiState.update { it.copy(cloudBusy = false, cloudActionMessage = "") }
        return@launch
      }
      val activeDir = _uiState.value.activeChatRoot.ifBlank { _uiState.value.activeWorkspacePath }
      runCatching { bridgeClient.pushGitHubWorkspace(dir = activeDir, message = commitMessage) }
          .onSuccess { (res, st) ->
            _uiState.update {
              it.copy(cloudWorkspace = st, cloudBusy = false, cloudActionMessage = res.message)
            }
            showToast(res.message.ifBlank { "Pushed ${res.filesUploaded} files to ${st.lockedRepoFullName}" })
          }
          .onFailure { err ->
            val msg = err.message ?: "Push failed"
            // Refresh status so cooldown timer stays accurate even after 429 rejection
            val refreshed = runCatching { bridgeClient.getGitHubStatus() }.getOrNull()
            _uiState.update {
              it.copy(
                  cloudBusy = false,
                  cloudActionMessage = "",
                  cloudWorkspace = (refreshed ?: it.cloudWorkspace).copy(lastError = msg),
              )
            }
            showToast(msg, isError = true)
          }
    }
  }

  fun pullFromCloudWorkspace() {
    viewModelScope.launch {
      _uiState.update {
        it.copy(
            cloudBusy = true,
            cloudActionMessage = "Downloading source + compiled GitHub Actions artifacts…",
        )
      }
      if (!ensureBridgeReadyForCloud()) {
        _uiState.update { it.copy(cloudBusy = false, cloudActionMessage = "") }
        return@launch
      }
      runCatching {
        // Preserves v5.2.0 Project Spaces: pull source AND build artifacts into
        // the active project/chat folder so they are immediately visible in its Files panel.
        val chatRoot = _uiState.value.activeChatRoot
        bridgeClient.pullGitHubWorkspace(
            runId = 0L,
            sourceDir = chatRoot,
            buildDir = chatRoot,
        )
      }
          .onSuccess { (res, st) ->
            _uiState.update {
              it.copy(cloudWorkspace = st, cloudBusy = false, cloudActionMessage = res.message)
            }
            showToast(res.message.ifBlank { "Downloaded source & artifacts to local workspace" })
          }
          .onFailure { err ->
            val msg = err.message ?: "Pull failed"
            _uiState.update {
              it.copy(
                  cloudBusy = false,
                  cloudActionMessage = "",
                  cloudWorkspace = it.cloudWorkspace.copy(lastError = msg),
              )
            }
            showToast(msg, isError = true)
          }
    }
  }

  fun logoutGitHubCloud() {
    viewModelScope.launch {
      _uiState.update { it.copy(cloudBusy = true, cloudActionMessage = "Logging out & stopping local proxy…") }
      configStore.clearGitHubSession()
      val st =
          if (_uiState.value.isUsingLocalBridge && OpenCodeEngineManager.isEngineAlive()) {
            runCatching { bridgeClient.disconnectGitHub() }.getOrDefault(CloudWorkspaceStatus())
          } else {
            CloudWorkspaceStatus()
          }
      _uiState.update {
        it.copy(
            providerConfig =
                it.providerConfig.copy(
                    githubPat = "",
                    githubMainUrl = "",
                    githubLogin = "",
                    githubLockedRepo = "",
                    githubLockedBranch = "main",
                    githubExecutionMode = CloudWorkspaceStatus.MODE_LOCAL,
                ),
            cloudWorkspace = st,
            cloudBusy = false,
            cloudActionMessage = "",
        )
      }
      showToast("Logged out of GitHub Workspace (all remote repos remain untouched)")
    }
  }

  override fun onCleared() {
    edgeTtsEngine.release()
    disconnectSse()
    stopControlEventStream()
    appCloseCountdownJob?.cancel()
    super.onCleared()
  }
}

/**
 * v4.3.0 chat-order fix: the OpenCode server answers `GET /session/:id/message`
 * NEWEST-FIRST, and the thread UI renders the list top-to-bottom — so sending
 * "1", "2", "3" displayed "3" at the top and "1" above the composer. Every
 * server-ordered list is normalized to chronological order (oldest at the top,
 * newest at the bottom — like every chat app) exactly once, at this boundary.
 * `sortedBy` is a stable sort, so messages whose timestamps tie or are missing
 * keep their server-relative order instead of jumping around; SSE-appended
 * messages already arrive in arrival order and are appended at the end.
 */
private fun List<OpenCodeMessage>.sortedChronologically(): List<OpenCodeMessage> =
    sortedBy { it.createdAtMs }
