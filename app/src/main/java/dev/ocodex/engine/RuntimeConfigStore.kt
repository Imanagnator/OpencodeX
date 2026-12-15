package dev.ocodex.engine

import android.content.Context
import android.util.Log

/**
 * v4.5.4 (P1-3): all API keys and the remote-server password are stored
 * ENCRYPTED (Android Keystore AES-256-GCM via [KeyVault]). Legacy plaintext
 * values from <= 4.5.3 migrate transparently: [load] decrypts them for use
 * and [save] re-encrypts on the next write.
 */
class RuntimeConfigStore(context: Context) {
  private val prefs =
      context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

  fun load(): ProviderConfig =
      ProviderConfig(
          anthropicApiKey = readSecret(KEY_ANTHROPIC),
          openAiApiKey = readSecret(KEY_OPENAI),
          geminiApiKey = readSecret(KEY_GEMINI),
          openRouterApiKey = readSecret(KEY_OPENROUTER),
          groqApiKey = readSecret(KEY_GROQ),
          deepseekApiKey = readSecret(KEY_DEEPSEEK),
          xaiApiKey = readSecret(KEY_XAI),
          mistralApiKey = readSecret(KEY_MISTRAL),
          togetherApiKey = readSecret(KEY_TOGETHER),
          remoteServerUrl = prefs.getString(KEY_REMOTE_URL, "").orEmpty(),
          remoteServerPassword = readSecret(KEY_REMOTE_PASSWORD),
          activeWorkspacePath = prefs.getString(KEY_WORKSPACE, "").orEmpty(),
          themeMode = AppThemeMode.fromWire(prefs.getString(KEY_THEME_MODE, AppThemeMode.DARK.wireValue)),
          setupCompleted = prefs.getBoolean(KEY_SETUP_COMPLETED, false),
          setupCompletedAtMs = prefs.getLong(KEY_SETUP_COMPLETED_AT, 0L),
          onboardingCompleted = prefs.getBoolean(KEY_ONBOARDING_COMPLETED, false),
          agentMode = AgentMode.fromWire(prefs.getString(KEY_AGENT_MODE, AgentMode.OPENCODE.wireValue)),
          byoakProviderId = prefs.getString(KEY_BYOAK_PROVIDER, "").orEmpty(),
          byoakModel = prefs.getString(KEY_BYOAK_MODEL, "").orEmpty(),
          allowAgentAppClose = prefs.getBoolean(KEY_ALLOW_AGENT_APP_CLOSE, false),
          agentClockEnabled = prefs.getBoolean(KEY_AGENT_CLOCK_ENABLED, true),
          agentClockMaxChain = prefs.getInt(KEY_AGENT_CLOCK_MAX_CHAIN, 3).coerceIn(1, 10),
          agentClockAutoRunBackground = prefs.getBoolean(KEY_AGENT_CLOCK_AUTO_BG, true),
          agentClockAllowFullScreen = prefs.getBoolean(KEY_AGENT_CLOCK_FULL_SCREEN, true),
          agentClockSoundEnabled = prefs.getBoolean(KEY_AGENT_CLOCK_SOUND, false),
          ttsVoiceShortName = prefs.getString(KEY_TTS_VOICE, EdgeTtsEngine.DEFAULT_VOICE).orEmpty().ifBlank { EdgeTtsEngine.DEFAULT_VOICE },
          ttsRatePercent = prefs.getInt(KEY_TTS_RATE_PERCENT, 0).coerceIn(-40, 60),
          githubPat = readSecret(KEY_GITHUB_PAT),
          githubMainUrl = prefs.getString(KEY_GITHUB_MAIN_URL, "").orEmpty(),
          githubLogin = prefs.getString(KEY_GITHUB_LOGIN, "").orEmpty(),
          githubLockedRepo = prefs.getString(KEY_GITHUB_LOCKED_REPO, "").orEmpty(),
          githubLockedBranch = prefs.getString(KEY_GITHUB_LOCKED_BRANCH, "main").orEmpty().ifBlank { "main" },
          githubExecutionMode =
              prefs.getString(KEY_GITHUB_EXECUTION_MODE, CloudWorkspaceStatus.MODE_LOCAL)
                  .orEmpty()
                  .lowercase()
                  .let {
                    if (it == CloudWorkspaceStatus.MODE_GITHUB) CloudWorkspaceStatus.MODE_GITHUB
                    else CloudWorkspaceStatus.MODE_LOCAL
                  },
          githubPushCooldownSeconds =
              prefs
                  .getInt(KEY_GITHUB_PUSH_COOLDOWN_SEC, CloudWorkspaceStatus.DEFAULT_PUSH_COOLDOWN_SECONDS)
                  .coerceIn(
                      CloudWorkspaceStatus.MIN_PUSH_COOLDOWN_SECONDS,
                      CloudWorkspaceStatus.MAX_PUSH_COOLDOWN_SECONDS,
                  ),
      )

  fun save(config: ProviderConfig) {
    prefs
        .edit()
        .putString(KEY_ANTHROPIC, writeSecret(config.anthropicApiKey.trim()))
        .putString(KEY_OPENAI, writeSecret(config.openAiApiKey.trim()))
        .putString(KEY_GEMINI, writeSecret(config.geminiApiKey.trim()))
        .putString(KEY_OPENROUTER, writeSecret(config.openRouterApiKey.trim()))
        .putString(KEY_GROQ, writeSecret(config.groqApiKey.trim()))
        .putString(KEY_DEEPSEEK, writeSecret(config.deepseekApiKey.trim()))
        .putString(KEY_XAI, writeSecret(config.xaiApiKey.trim()))
        .putString(KEY_MISTRAL, writeSecret(config.mistralApiKey.trim()))
        .putString(KEY_TOGETHER, writeSecret(config.togetherApiKey.trim()))
        .putString(KEY_REMOTE_URL, config.remoteServerUrl.trim())
        .putString(KEY_REMOTE_PASSWORD, writeSecret(config.remoteServerPassword))
        .putString(KEY_WORKSPACE, config.activeWorkspacePath.trim())
        .putString(KEY_THEME_MODE, config.themeMode.wireValue)
        .putBoolean(KEY_SETUP_COMPLETED, config.setupCompleted)
        .putLong(KEY_SETUP_COMPLETED_AT, config.setupCompletedAtMs)
        .putBoolean(KEY_ONBOARDING_COMPLETED, config.onboardingCompleted)
        .putString(KEY_AGENT_MODE, config.agentMode.wireValue)
        .putString(KEY_BYOAK_PROVIDER, config.byoakProviderId.trim().lowercase())
        .putString(KEY_BYOAK_MODEL, config.byoakModel.trim())
        .putBoolean(KEY_ALLOW_AGENT_APP_CLOSE, config.allowAgentAppClose)
        .putBoolean(KEY_AGENT_CLOCK_ENABLED, config.agentClockEnabled)
        .putInt(KEY_AGENT_CLOCK_MAX_CHAIN, config.agentClockMaxChain.coerceIn(1, 10))
        .putBoolean(KEY_AGENT_CLOCK_AUTO_BG, config.agentClockAutoRunBackground)
        .putBoolean(KEY_AGENT_CLOCK_FULL_SCREEN, config.agentClockAllowFullScreen)
        .putBoolean(KEY_AGENT_CLOCK_SOUND, config.agentClockSoundEnabled)
        .putString(KEY_TTS_VOICE, config.ttsVoiceShortName.trim().ifBlank { EdgeTtsEngine.DEFAULT_VOICE })
        .putInt(KEY_TTS_RATE_PERCENT, config.ttsRatePercent.coerceIn(-40, 60))
        .putString(KEY_GITHUB_PAT, writeSecret(config.githubPat.trim()))
        .putString(KEY_GITHUB_MAIN_URL, config.githubMainUrl.trim())
        .putString(KEY_GITHUB_LOGIN, config.githubLogin.trim())
        .putString(KEY_GITHUB_LOCKED_REPO, config.githubLockedRepo.trim())
        .putString(KEY_GITHUB_LOCKED_BRANCH, config.githubLockedBranch.trim().ifBlank { "main" })
        .putString(
            KEY_GITHUB_EXECUTION_MODE,
            if (config.githubExecutionMode.equals(CloudWorkspaceStatus.MODE_GITHUB, ignoreCase = true))
              CloudWorkspaceStatus.MODE_GITHUB
            else CloudWorkspaceStatus.MODE_LOCAL,
        )
        .putInt(
            KEY_GITHUB_PUSH_COOLDOWN_SEC,
            config.githubPushCooldownSeconds.coerceIn(
                CloudWorkspaceStatus.MIN_PUSH_COOLDOWN_SECONDS,
                CloudWorkspaceStatus.MAX_PUSH_COOLDOWN_SECONDS,
            ),
        )
        .apply()
  }

  fun setActiveWorkspace(path: String) {
    prefs.edit().putString(KEY_WORKSPACE, path.trim()).apply()
  }

  fun setThemeMode(mode: AppThemeMode) {
    prefs.edit().putString(KEY_THEME_MODE, mode.wireValue).apply()
  }

  fun markSetupCompleted(completed: Boolean) {
    prefs
        .edit()
        .putBoolean(KEY_SETUP_COMPLETED, completed)
        .putLong(KEY_SETUP_COMPLETED_AT, if (completed) System.currentTimeMillis() else 0L)
        .apply()
  }

  fun setOnboardingCompleted(completed: Boolean) {
    prefs.edit().putBoolean(KEY_ONBOARDING_COMPLETED, completed).apply()
  }

  /** v4.2.2: persists the agent-system switch without touching other settings. */
  fun setAgentMode(mode: AgentMode) {
    prefs.edit().putString(KEY_AGENT_MODE, mode.wireValue).apply()
  }

  /** v4.2.2: persists the BYOAK direct-chat provider/model pair. */
  fun setByoakTarget(providerId: String, model: String) {
    prefs
        .edit()
        .putString(KEY_BYOAK_PROVIDER, providerId.trim().lowercase())
        .putString(KEY_BYOAK_MODEL, model.trim())
        .apply()
  }

  // ── v4.7.0: AI app-close autonomy & Agent Clock preferences ──

  fun setAllowAgentAppClose(allowed: Boolean) {
    prefs.edit().putBoolean(KEY_ALLOW_AGENT_APP_CLOSE, allowed).apply()
  }

  fun setAgentClockEnabled(enabled: Boolean) {
    prefs.edit().putBoolean(KEY_AGENT_CLOCK_ENABLED, enabled).apply()
  }

  fun setAgentClockMaxChain(maxChain: Int) {
    prefs.edit().putInt(KEY_AGENT_CLOCK_MAX_CHAIN, maxChain.coerceIn(1, 10)).apply()
  }

  fun setAgentClockAutoRunBackground(autoRun: Boolean) {
    prefs.edit().putBoolean(KEY_AGENT_CLOCK_AUTO_BG, autoRun).apply()
  }

  fun setAgentClockAllowFullScreen(allowFullScreen: Boolean) {
    prefs.edit().putBoolean(KEY_AGENT_CLOCK_FULL_SCREEN, allowFullScreen).apply()
  }

  fun setAgentClockSoundEnabled(soundEnabled: Boolean) {
    prefs.edit().putBoolean(KEY_AGENT_CLOCK_SOUND, soundEnabled).apply()
  }

  fun setTtsVoiceShortName(voiceShortName: String) {
    prefs.edit().putString(KEY_TTS_VOICE, voiceShortName.trim().ifBlank { EdgeTtsEngine.DEFAULT_VOICE }).apply()
  }

  fun setTtsRatePercent(ratePercent: Int) {
    prefs.edit().putInt(KEY_TTS_RATE_PERCENT, ratePercent.coerceIn(-40, 60)).apply()
  }

  // ── v5.3.0: OpencodeX GitHub Workspace Automation (encrypted PAT via KeyVault) ──

  fun saveGitHubSession(
      pat: String,
      mainUrl: String,
      login: String,
      pushCooldownSeconds: Int = CloudWorkspaceStatus.DEFAULT_PUSH_COOLDOWN_SECONDS,
  ) {
    prefs
        .edit()
        .putString(KEY_GITHUB_PAT, writeSecret(pat.trim()))
        .putString(KEY_GITHUB_MAIN_URL, mainUrl.trim())
        .putString(KEY_GITHUB_LOGIN, login.trim())
        .putInt(
            KEY_GITHUB_PUSH_COOLDOWN_SEC,
            pushCooldownSeconds.coerceIn(
                CloudWorkspaceStatus.MIN_PUSH_COOLDOWN_SECONDS,
                CloudWorkspaceStatus.MAX_PUSH_COOLDOWN_SECONDS,
            ),
        )
        .apply()
  }

  fun setGitHubLockedRepo(repoFullName: String, defaultBranch: String, executionMode: String) {
    val normMode =
        if (executionMode.equals(CloudWorkspaceStatus.MODE_GITHUB, ignoreCase = true))
          CloudWorkspaceStatus.MODE_GITHUB
        else CloudWorkspaceStatus.MODE_LOCAL
    prefs
        .edit()
        .putString(KEY_GITHUB_LOCKED_REPO, repoFullName.trim())
        .putString(KEY_GITHUB_LOCKED_BRANCH, defaultBranch.trim().ifBlank { "main" })
        .putString(KEY_GITHUB_EXECUTION_MODE, normMode)
        .apply()
  }

  fun clearGitHubLockedRepo() {
    prefs
        .edit()
        .remove(KEY_GITHUB_LOCKED_REPO)
        .remove(KEY_GITHUB_LOCKED_BRANCH)
        .putString(KEY_GITHUB_EXECUTION_MODE, CloudWorkspaceStatus.MODE_LOCAL)
        .apply()
  }

  fun setGitHubExecutionMode(mode: String) {
    val normMode =
        if (mode.equals(CloudWorkspaceStatus.MODE_GITHUB, ignoreCase = true))
          CloudWorkspaceStatus.MODE_GITHUB
        else CloudWorkspaceStatus.MODE_LOCAL
    prefs.edit().putString(KEY_GITHUB_EXECUTION_MODE, normMode).apply()
  }

  fun setGitHubPushCooldownSeconds(seconds: Int) {
    val clamped =
        seconds.coerceIn(
            CloudWorkspaceStatus.MIN_PUSH_COOLDOWN_SECONDS,
            CloudWorkspaceStatus.MAX_PUSH_COOLDOWN_SECONDS,
        )
    prefs.edit().putInt(KEY_GITHUB_PUSH_COOLDOWN_SEC, clamped).apply()
  }

  fun clearGitHubSession() {
    prefs
        .edit()
        .remove(KEY_GITHUB_PAT)
        .remove(KEY_GITHUB_MAIN_URL)
        .remove(KEY_GITHUB_LOGIN)
        .remove(KEY_GITHUB_LOCKED_REPO)
        .remove(KEY_GITHUB_LOCKED_BRANCH)
        .putString(KEY_GITHUB_EXECUTION_MODE, CloudWorkspaceStatus.MODE_LOCAL)
        .apply()
  }

  // ── v4.4.0: BYOAK agent-harness profiles ──

  /** Reads the saved agent profiles (JSON list); empty/invalid store = empty list. */
  fun readHarnessProfiles(): List<ByoakHarnessProfile> = runCatching {
    val raw = prefs.getString(KEY_HARNESS_PROFILES, null).orEmpty()
    if (raw.isBlank()) return@runCatching emptyList()
    val arr = org.json.JSONArray(raw)
    val out = mutableListOf<ByoakHarnessProfile>()
    for (i in 0 until arr.length()) {
      val o = arr.optJSONObject(i) ?: continue
      val keysJson = o.optJSONArray("keys")
      val keys = mutableListOf<String>()
      keysJson?.let { k ->
        for (j in 0 until k.length()) {
          // v4.5.4 (P1-3): stored key elements are encrypted; legacy plaintext
          // elements pass through and are re-encrypted on the next write.
          val key = KeyVault.decrypt(k.optString(j).trim())
          if (key.isNotEmpty()) keys.add(key)
        }
      }
      val providerType =
          if (o.optString("providerType") == ByoakHarnessProfile.TYPE_ANTHROPIC) {
            ByoakHarnessProfile.TYPE_ANTHROPIC
          } else {
            ByoakHarnessProfile.TYPE_OPENAI
          }
      out.add(
          ByoakHarnessProfile(
              id = o.optString("id"),
              name = o.optString("name"),
              providerId = o.optString("providerId"),
              customBaseUrl = o.optString("customBaseUrl"),
              providerType = providerType,
              baseUrl = o.optString("baseUrl"),
              model = o.optString("model"),
              keys = keys,
              systemPrompt = o.optString("systemPrompt"),
              toolsEnabled = o.optBoolean("toolsEnabled", true),
          )
      )
    }
    out
  }.getOrDefault(emptyList())

  /** Persists the agent profiles; returns false when serialization failed. */
  fun writeHarnessProfiles(profiles: List<ByoakHarnessProfile>): Boolean = runCatching {
    val arr = org.json.JSONArray()
    profiles.forEach { p ->
      val keys = org.json.JSONArray()
      // v4.5.4 (P1-3): every harness key is encrypted before it touches prefs.
      p.keys.forEach { keys.put(KeyVault.encrypt(it)) }
      arr.put(
          org.json.JSONObject()
              .put("id", p.id)
              .put("name", p.name)
              .put("providerId", p.providerId)
              .put("customBaseUrl", p.customBaseUrl)
              .put("providerType", p.providerType)
              .put("baseUrl", p.baseUrl)
              .put("model", p.model)
              .put("keys", keys)
              .put("systemPrompt", p.systemPrompt)
              .put("toolsEnabled", p.toolsEnabled)
      )
    }
    prefs.edit().putString(KEY_HARNESS_PROFILES, arr.toString()).apply()
    true
  }.getOrDefault(false)

  /** The profile that answers in chat when the agent system is the harness. */
  fun readActiveHarnessProfileId(): String = prefs.getString(KEY_HARNESS_ACTIVE, "").orEmpty()

  fun setActiveHarnessProfileId(id: String) {
    prefs.edit().putString(KEY_HARNESS_ACTIVE, id.trim()).apply()
  }

  fun resetAll() {
    prefs.edit().clear().apply()
  }

  /**
   * v4.5.4 (P1-3): reads one secret, decrypting `enc:v1:` values and passing
   * through legacy plaintext (which [writeSecret] re-encrypts on the next
   * save). A value that can no longer be decrypted (lost keystore key)
   * decrypts to "" — the user simply re-enters the key.
   */
  private fun readSecret(key: String): String {
    val stored = prefs.getString(key, "").orEmpty()
    if (stored.isEmpty()) return ""
    val plain = KeyVault.decrypt(stored)
    if (KeyVault.isEncrypted(stored) && plain.isEmpty() && KeyVault.degraded) {
      Log.w(TAG, "Secret for '$key' could not be decrypted (keystore unavailable) — re-enter it in Settings")
    }
    return plain
  }

  /** v4.5.4 (P1-3): encrypts one secret for storage. Empty stays empty. */
  private fun writeSecret(plain: String): String = KeyVault.encrypt(plain)

  companion object {
    private const val TAG = "OpencodeXRuntimeConfig"
    private const val PREFS_NAME = "opencodex_runtime_config"
    private const val KEY_ANTHROPIC = "anthropic_api_key"
    private const val KEY_OPENAI = "openai_api_key"
    private const val KEY_GEMINI = "gemini_api_key"
    private const val KEY_OPENROUTER = "openrouter_api_key"
    private const val KEY_GROQ = "groq_api_key"
    private const val KEY_DEEPSEEK = "deepseek_api_key"
    private const val KEY_XAI = "xai_api_key"
    private const val KEY_MISTRAL = "mistral_api_key"
    private const val KEY_TOGETHER = "together_api_key"
    private const val KEY_REMOTE_URL = "remote_server_url"
    private const val KEY_REMOTE_PASSWORD = "remote_server_password"
    private const val KEY_WORKSPACE = "active_workspace_path"
    private const val KEY_THEME_MODE = "theme_mode"
    private const val KEY_SETUP_COMPLETED = "setup_completed"
    private const val KEY_SETUP_COMPLETED_AT = "setup_completed_at_ms"
    private const val KEY_ONBOARDING_COMPLETED = "onboarding_completed"
    private const val KEY_AGENT_MODE = "agent_mode"
    private const val KEY_BYOAK_PROVIDER = "byoak_provider_id"
    private const val KEY_BYOAK_MODEL = "byoak_model_id"
    private const val KEY_HARNESS_PROFILES = "byoak_harness_profiles"
    private const val KEY_HARNESS_ACTIVE = "byoak_harness_active_profile"
    private const val KEY_ALLOW_AGENT_APP_CLOSE = "allow_agent_app_close"
    private const val KEY_AGENT_CLOCK_ENABLED = "agent_clock_enabled"
    private const val KEY_AGENT_CLOCK_MAX_CHAIN = "agent_clock_max_chain"
    private const val KEY_AGENT_CLOCK_AUTO_BG = "agent_clock_auto_run_bg"
    private const val KEY_AGENT_CLOCK_FULL_SCREEN = "agent_clock_full_screen"
    private const val KEY_AGENT_CLOCK_SOUND = "agent_clock_sound_enabled"
    private const val KEY_TTS_VOICE = "tts_voice_short_name"
    private const val KEY_TTS_RATE_PERCENT = "tts_rate_percent"
    private const val KEY_GITHUB_PAT = "github_cloud_pat_enc"
    private const val KEY_GITHUB_MAIN_URL = "github_cloud_main_url"
    private const val KEY_GITHUB_LOGIN = "github_cloud_login"
    private const val KEY_GITHUB_LOCKED_REPO = "github_ws_locked_repo"
    private const val KEY_GITHUB_LOCKED_BRANCH = "github_ws_locked_branch"
    private const val KEY_GITHUB_EXECUTION_MODE = "github_ws_execution_mode"
    private const val KEY_GITHUB_PUSH_COOLDOWN_SEC = "github_ws_push_cooldown_sec"
  }
}
