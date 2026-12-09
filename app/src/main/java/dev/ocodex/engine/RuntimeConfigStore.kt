package dev.ocodex.engine

import android.content.Context

class RuntimeConfigStore(context: Context) {
  private val prefs =
      context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

  fun load(): ProviderConfig =
      ProviderConfig(
          anthropicApiKey = prefs.getString(KEY_ANTHROPIC, "").orEmpty(),
          openAiApiKey = prefs.getString(KEY_OPENAI, "").orEmpty(),
          geminiApiKey = prefs.getString(KEY_GEMINI, "").orEmpty(),
          openRouterApiKey = prefs.getString(KEY_OPENROUTER, "").orEmpty(),
          remoteServerUrl = prefs.getString(KEY_REMOTE_URL, "").orEmpty(),
          remoteServerPassword = prefs.getString(KEY_REMOTE_PASSWORD, "").orEmpty(),
          activeWorkspacePath = prefs.getString(KEY_WORKSPACE, "").orEmpty(),
          themeMode = AppThemeMode.fromWire(prefs.getString(KEY_THEME_MODE, AppThemeMode.DARK.wireValue)),
          setupCompleted = prefs.getBoolean(KEY_SETUP_COMPLETED, false),
          setupCompletedAtMs = prefs.getLong(KEY_SETUP_COMPLETED_AT, 0L),
      )

  fun save(config: ProviderConfig) {
    prefs
        .edit()
        .putString(KEY_ANTHROPIC, config.anthropicApiKey.trim())
        .putString(KEY_OPENAI, config.openAiApiKey.trim())
        .putString(KEY_GEMINI, config.geminiApiKey.trim())
        .putString(KEY_OPENROUTER, config.openRouterApiKey.trim())
        .putString(KEY_REMOTE_URL, config.remoteServerUrl.trim())
        .putString(KEY_REMOTE_PASSWORD, config.remoteServerPassword)
        .putString(KEY_WORKSPACE, config.activeWorkspacePath.trim())
        .putString(KEY_THEME_MODE, config.themeMode.wireValue)
        .putBoolean(KEY_SETUP_COMPLETED, config.setupCompleted)
        .putLong(KEY_SETUP_COMPLETED_AT, config.setupCompletedAtMs)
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

  fun resetAll() {
    prefs.edit().clear().apply()
  }

  companion object {
    private const val PREFS_NAME = "opencodex_runtime_config"
    private const val KEY_ANTHROPIC = "anthropic_api_key"
    private const val KEY_OPENAI = "openai_api_key"
    private const val KEY_GEMINI = "gemini_api_key"
    private const val KEY_OPENROUTER = "openrouter_api_key"
    private const val KEY_REMOTE_URL = "remote_server_url"
    private const val KEY_REMOTE_PASSWORD = "remote_server_password"
    private const val KEY_WORKSPACE = "active_workspace_path"
    private const val KEY_THEME_MODE = "theme_mode"
    private const val KEY_SETUP_COMPLETED = "setup_completed"
    private const val KEY_SETUP_COMPLETED_AT = "setup_completed_at_ms"
  }
}
