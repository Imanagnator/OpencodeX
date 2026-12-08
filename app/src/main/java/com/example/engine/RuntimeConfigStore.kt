package com.example.engine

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
          activeWorkspacePath = prefs.getString(KEY_WORKSPACE, "").orEmpty(),
      )

  fun save(config: ProviderConfig) {
    prefs
        .edit()
        .putString(KEY_ANTHROPIC, config.anthropicApiKey.trim())
        .putString(KEY_OPENAI, config.openAiApiKey.trim())
        .putString(KEY_GEMINI, config.geminiApiKey.trim())
        .putString(KEY_OPENROUTER, config.openRouterApiKey.trim())
        .putString(KEY_REMOTE_URL, config.remoteServerUrl.trim())
        .putString(KEY_WORKSPACE, config.activeWorkspacePath.trim())
        .apply()
  }

  fun setActiveWorkspace(path: String) {
    prefs.edit().putString(KEY_WORKSPACE, path.trim()).apply()
  }

  companion object {
    private const val PREFS_NAME = "opencodex_runtime_config"
    private const val KEY_ANTHROPIC = "anthropic_api_key"
    private const val KEY_OPENAI = "openai_api_key"
    private const val KEY_GEMINI = "gemini_api_key"
    private const val KEY_OPENROUTER = "openrouter_api_key"
    private const val KEY_REMOTE_URL = "remote_server_url"
    private const val KEY_WORKSPACE = "active_workspace_path"
  }
}
