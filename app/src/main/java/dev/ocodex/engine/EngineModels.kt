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

enum class AppThemeMode(val wireValue: String) {
  DARK("dark"),
  LIGHT("light"),
  SYSTEM("system");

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
 * - [BYOAK_DIRECT] is an opt-in plain-chat mode: the app streams straight from
 *   an OpenAI-compatible endpoint with the user's own API key — no engine
 *   round-trip, no agent tools. Switchable only in Settings; the local engine
 *   keeps booting as the app's backbone (Files/Git panels, engine mode chat).
 */
enum class AgentMode(val wireValue: String) {
  OPENCODE("opencode"),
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
