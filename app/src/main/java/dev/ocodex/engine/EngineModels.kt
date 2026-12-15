package dev.ocodex.engine

sealed interface EngineState {
  data object Stopped : EngineState
  data class Starting(val stage: String) : EngineState
  data class Running(
      val url: String,
      val port: Int,
      val proxyPort: Int,
      val startedAtMs: Long,
      val authToken: String = "",
  ) : EngineState
  data class Error(val message: String, val details: String = "") : EngineState
}

data class BinaryInfo(
    val fileName: String,
    val displayName: String,
    val role: String,
    val isPresent: Boolean,
    val isExecutable: Boolean,
    val sizeBytes: Long,
    val sha256Short: String = "",
)

data class RuntimeDiagnostics(
    val deviceAbis: List<String>,
    val isArm64Device: Boolean,
    val nativeLibDir: String,
    val homeDir: String,
    val workspaceDir: String,
    val bundledOpenCodeVersion: String,
    val manifestBundled: Boolean,
    val manifestBuiltAt: String,
    val binaries: List<BinaryInfo>,
    val canStartNativeEngine: Boolean,
    val missingRequiredBinaries: List<String>,
    val totalBundledBytes: Long,
    val prefixDir: String = "",
    val isBridgePresent: Boolean = false,
    val isBootstrapInstalled: Boolean = false,
    val isOpenCodeInstalled: Boolean = false,
)

enum class LogLevel { INFO, WARN, ERROR, STDOUT }

data class EngineLogEntry(
    val timestampMs: Long,
    val level: LogLevel,
    val message: String,
)

enum class AppThemeMode(
    val wireValue: String,
    val displayName: String,
    val description: String,
) {
  DARK("dark", "Dark Gray", "Default · Max AI charcoal & crisp white"),
  LIGHT("light", "Light", "Clean white canvas & charcoal ink"),
  AMOLED("amoled", "Pure Black", "True OLED black & pure white"),
  STUDIO("studio", "Emerald Studio", "Deep slate & emerald studio accent"),
  SYSTEM("system", "System", "Matches Android dark or light mode");

  companion object {
    fun fromWire(value: String?): AppThemeMode =
        entries.firstOrNull { it.wireValue.equals(value, ignoreCase = true) } ?: DARK
  }
}

/**
 * v4.2.2: which agent brain answers the chat composer.
 *
 * - [OPENCODE] is the app's PRIMARY and DEFAULT system: the full local coding
 *   agent (tools, files, git, sessions, slash commands).
 * - [BYOAK_HARNESS] (v4.4.0) is the BYOAK agent harness: a Claude-Code-style
 *   agentic tool loop that runs on-device behind the Go bridge, driven by the
 *   user's own API keys (up to 12 per agent profile with automatic key
 *   rotation on rate limits, and multiple profiles that can run in parallel).
 * - [BYOAK_DIRECT] is the opt-in plain-chat mode kept from v4.2.2: the app
 *   streams straight from an OpenAI-compatible endpoint with no tools.
 */
enum class AgentMode(val wireValue: String) {
  OPENCODE("opencode"),
  BYOAK_HARNESS("byoak_harness"),
  BYOAK_DIRECT("byoak");

  companion object {
    fun fromWire(value: String?): AgentMode =
        entries.firstOrNull { it.wireValue.equals(value, ignoreCase = true) } ?: OPENCODE
  }
}

data class ProviderConfig(
    val anthropicApiKey: String = "",
    val openAiApiKey: String = "",
    val geminiApiKey: String = "",
    val openRouterApiKey: String = "",
    // v4.2.0 BYOAK: additional well-known providers. Keys are injected into the
    // engine environment on boot (same mechanism as the four originals above).
    val groqApiKey: String = "",
    val deepseekApiKey: String = "",
    val xaiApiKey: String = "",
    val mistralApiKey: String = "",
    val togetherApiKey: String = "",
    val remoteServerUrl: String = "",
    val remoteServerPassword: String = "",
    val activeWorkspacePath: String = "",
    val themeMode: AppThemeMode = AppThemeMode.DARK,
    val setupCompleted: Boolean = false,
    val setupCompletedAtMs: Long = 0L,
    // v4.2.0: one-time feature tour. False for every existing user exactly once,
    // then persisted so the tour never nags again.
    val onboardingCompleted: Boolean = false,
    // v4.2.2: agent system switch (Settings). OPENCODE is the default/primary.
    val agentMode: AgentMode = AgentMode.OPENCODE,
    // v4.2.2: BYOAK direct-chat target (provider id from the well-known list or
    // a custom provider id, plus the model to request). Empty until configured.
    val byoakProviderId: String = "",
    val byoakModel: String = "",
    // v4.7.0: AI app-close autonomy & Agent Clock preferences.
    val allowAgentAppClose: Boolean = false,
    val agentClockEnabled: Boolean = true,
    val agentClockMaxChain: Int = 3,
    val agentClockAutoRunBackground: Boolean = true,
    val agentClockAllowFullScreen: Boolean = true,
    // v4.8.0: silent Agent Clock alarms by default (opt-in sound toggle) & Microsoft Neural TTS.
    val agentClockSoundEnabled: Boolean = false,
    val ttsVoiceShortName: String = EdgeTtsEngine.DEFAULT_VOICE,
    val ttsRatePercent: Int = 0,
    // v5.3.0: OpencodeX GitHub Workspace Automation (PAT encrypted at rest via Android Keystore AES-256-GCM).
    val githubPat: String = "",
    val githubMainUrl: String = "",
    val githubLogin: String = "",
    val githubLockedRepo: String = "",
    val githubLockedBranch: String = "main",
    val githubExecutionMode: String = CloudWorkspaceStatus.MODE_LOCAL,
    val githubPushCooldownSeconds: Int = CloudWorkspaceStatus.DEFAULT_PUSH_COOLDOWN_SECONDS,
)

/**
 * v4.2.2: fully-resolved endpoint for BYOAK direct chat (OpenAI-compatible
 * /chat/completions with streaming). Built by RuntimeEnvironment from the
 * saved provider keys / custom providers; `null` until the user picked both a
 * provider (with a key) and a model.
 */
data class ByoakDirectConfig(
    val providerId: String,
    val displayName: String,
    val baseUrl: String,
    val apiKey: String,
    val model: String,
)

/**
 * v4.4.0: one BYOAK agent-harness profile — an independent agent with its own
 * provider, model, API-key pool (max [ByoakHarnessProfile.MAX_KEYS]) and
 * optional system prompt. Multiple profiles can run at the same time on
 * different threads ("2 agents doing different tasks with different APIs").
 *
 * [providerId] is a well-known harness provider id (see
 * [RuntimeEnvironment.HARNESS_PROVIDER_BASE_URLS]) or "custom"; for custom
 * profiles [customBaseUrl] carries the OpenAI-compatible/Anthropic endpoint.
 * [providerType] selects the wire dialect: "anthropic" (Messages API) or
 * "openai" (chat/completions, the OpenAI-compatible surface).
 */
data class ByoakHarnessProfile(
    val id: String,
    val name: String,
    val providerId: String,
    val customBaseUrl: String = "",
    val providerType: String,
    val baseUrl: String,
    val model: String,
    val keys: List<String> = emptyList(),
    val systemPrompt: String = "",
    val toolsEnabled: Boolean = true,
) {
  val displayName: String
    get() = name.ifBlank { "Agent" }

  val keyCount: Int
    get() = keys.size

  companion object {
    const val MAX_KEYS = 12
    const val MAX_PROFILES = 4
    const val TYPE_ANTHROPIC = "anthropic"
    const val TYPE_OPENAI = "openai"
  }
}

/**
 * A user-defined AI provider written into `~/.config/opencode/opencode.json`
 * under the `provider` map (Bring-Your-Own-API-Key). Rendered in Settings and
 * removable from there too.
 */
data class AiProviderEntry(
    val id: String,
    val name: String,
    val baseUrl: String,
    val modelIds: List<String>,
    val hasApiKey: Boolean,
)

data class EngineSnapshot(
    val state: EngineState = EngineState.Stopped,
    val diagnostics: RuntimeDiagnostics? = null,
    val logs: List<EngineLogEntry> = emptyList(),
    val activeWorkspacePath: String = "",
    val remoteServerUrl: String = "",
    /**
     * v4.4.0: true while only the Go bridge runs (BYOAK agent-harness runtime)
     * without the native OpenCode engine behind it. The chat works in harness
     * mode; OpenCode-specific machinery (sessions, SSE catalog) is offline.
     */
    val bridgeOnly: Boolean = false,
)

data class ShellCommandResult(
    val command: String,
    val workingDir: String,
    val output: String,
    val exitCode: Int,
    val durationMs: Long,
    val timestampMs: Long,
)

data class WorkspaceFileEntry(
    val name: String,
    val absolutePath: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
)
