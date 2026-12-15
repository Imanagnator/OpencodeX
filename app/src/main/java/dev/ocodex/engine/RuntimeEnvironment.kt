package dev.ocodex.engine

import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.util.Base64
import dev.ocodex.BuildConfig
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.cert.X509Certificate
import org.json.JSONObject

/**
 * Manages the on-device relocated Termux `$PREFIX` (`/data/data/dev.ocodex/files/usr`),
 * app-private `$HOME` & workspace, Go Bridge binary (`libbridge.so`), TLS CA certs,
 * and environment variables for launching the Go Bridge and native Android Bionic OpenCode.
 */
object RuntimeEnvironment {
  const val BIN_BRIDGE = "libbridge.so"

  /** npm adapter used for every BYOAK custom provider entry (OpenAI-compatible). */
  const val CUSTOM_PROVIDER_NPM = "@ai-sdk/openai-compatible"

  fun filesRoot(context: Context): File = context.applicationContext.filesDir

  fun prefixDir(context: Context): File {
    val usr = File(filesRoot(context), "usr")
    usr.mkdirs()
    return try {
      usr.canonicalFile
    } catch (_: IOException) {
      usr
    }
  }

  fun homeDir(context: Context): File {
    val home = File(filesRoot(context), "home")
    home.mkdirs()
    return try {
      home.canonicalFile
    } catch (_: IOException) {
      home
    }
  }

  fun defaultWorkspaceDir(context: Context): File {
    val ws = File(homeDir(context), "workspace")
    ws.mkdirs()
    return ws
  }

  /**
   * v5.2.0: persistent root for Project spaces — one named folder per project,
   * each holding the full source code of exactly one project chat.
   */
  fun projectsRootDir(context: Context): File {
    val root = File(homeDir(context), "projects")
    root.mkdirs()
    return root
  }

  /**
   * v5.2.0: root for the private scratch folder of every normal (non-project)
   * chat — "everything created in that session" lives here, never in a shared
   * workspace.
   */
  fun chatSessionsRootDir(context: Context): File {
    val root = File(homeDir(context), "sessions")
    root.mkdirs()
    return root
  }

  fun nativeLibDir(context: Context): File {
    val app = context.applicationContext
    val raw = app.applicationInfo?.nativeLibraryDir
    return if (!raw.isNullOrBlank()) File(raw) else File(app.filesDir, "native-lib-unavailable")
  }

  fun bridgeBinary(context: Context): File = File(nativeLibDir(context), BIN_BRIDGE)

  fun isBootstrapInstalled(context: Context): Boolean {
    val usr = prefixDir(context)
    return File(usr, "bin/bash").isFile || File(usr, "bin/sh").isFile
  }

  fun isOpenCodeInstalled(context: Context): Boolean =
      TermuxBootstrapManager.findInstalledOpenCodeBinary(prefixDir(context)) != null

  fun configFile(context: Context): File {
    val dir = File(homeDir(context), ".config/opencode")
    dir.mkdirs()
    return File(dir, "opencode.json")
  }

  fun inspect(context: Context): RuntimeDiagnostics {
    val app = context.applicationContext
    val nd = nativeLibDir(app)
    val usr = prefixDir(app)
    val home = homeDir(app)
    val ws = defaultWorkspaceDir(app)
    val abis = Build.SUPPORTED_ABIS?.toList().orEmpty()
    val isArm64 = abis.any { it.equals("arm64-v8a", ignoreCase = true) }

    val manifestJson =
        readAssetText(app, "runtime/bridge-manifest.json")?.let {
          runCatching { JSONObject(it) }.getOrNull()
        }
    val manifestBundled = manifestJson?.optBoolean("bundled", false) ?: false
    val manifestBuiltAt = manifestJson?.optString("builtAtUtc", "").orEmpty()
    val bridgeSha = manifestJson?.optString("sha256", "").orEmpty().take(12)

    val bridgeFile = File(nd, BIN_BRIDGE)
    val bashFile = File(usr, "bin/bash")
    val aptFile = File(usr, "bin/apt")
    val opencodeFile = TermuxBootstrapManager.findInstalledOpenCodeBinary(usr) ?: File(usr, "bin/opencode")

    val isBridgePresent = bridgeFile.isFile
    val isBootstrapReady = bashFile.isFile || File(usr, "bin/sh").isFile
    val isOpenCodeReady = opencodeFile.isFile

    val binaries =
        listOf(
            BinaryInfo(
                fileName = BIN_BRIDGE,
                displayName = "Go Bridge (libbridge.so)",
                role = "Local HTTP/SSE server (:1244) & .deb relocator",
                isPresent = isBridgePresent,
                isExecutable = isBridgePresent && bridgeFile.canExecute(),
                sizeBytes = if (isBridgePresent) bridgeFile.length() else 0L,
                sha256Short = bridgeSha,
            ),
            BinaryInfo(
                fileName = "usr/bin/bash",
                displayName = "Relocated Termux Bootstrap",
                role = "Native Bionic bash, coreutils, apt & dpkg (${BuildConfig.TERMUX_TARGET_PKG})",
                isPresent = isBootstrapReady,
                isExecutable = bashFile.isFile && bashFile.canExecute(),
                sizeBytes = if (bashFile.isFile) bashFile.length() else 0L,
            ),
            BinaryInfo(
                fileName = "usr/bin/apt",
                displayName = "APT & dpkg Auto-Patcher",
                role = "Auto-relocates com.termux -> ${BuildConfig.TERMUX_TARGET_PKG} on pkg install",
                isPresent = aptFile.isFile,
                isExecutable = aptFile.isFile && aptFile.canExecute(),
                sizeBytes = if (aptFile.isFile) aptFile.length() else 0L,
            ),
            BinaryInfo(
                fileName = "usr/bin/opencode",
                displayName = "Native Bionic OpenCode",
                role = "Android Bionic ARM64 OpenCode v${BuildConfig.OPENCODE_BUNDLED_VERSION}",
                isPresent = isOpenCodeReady,
                isExecutable = isOpenCodeReady && opencodeFile.canExecute(),
                sizeBytes = if (isOpenCodeReady) opencodeFile.length() else 0L,
            ),
        )

    val missing = mutableListOf<String>()
    if (!isBridgePresent) missing += BIN_BRIDGE
    if (!isBootstrapReady) missing += "bootstrap-aarch64"
    if (!isOpenCodeReady) missing += "opencode-bionic"

    val totalBytes = if (isBridgePresent) bridgeFile.length() else 0L

    return RuntimeDiagnostics(
        deviceAbis = abis,
        isArm64Device = isArm64,
        nativeLibDir = nd.absolutePath,
        homeDir = home.absolutePath,
        workspaceDir = ws.absolutePath,
        bundledOpenCodeVersion = BuildConfig.OPENCODE_BUNDLED_VERSION,
        manifestBundled = manifestBundled,
        manifestBuiltAt = manifestBuiltAt,
        binaries = binaries,
        canStartNativeEngine = isArm64 && isBridgePresent && isBootstrapReady && isOpenCodeReady,
        missingRequiredBinaries = missing,
        totalBundledBytes = totalBytes,
        prefixDir = usr.absolutePath,
        isBridgePresent = isBridgePresent,
        isBootstrapInstalled = isBootstrapReady,
        isOpenCodeInstalled = isOpenCodeReady,
    )
  }

  /**
   * Builds the exact native Android Bionic / relocated Termux environment map for launching
   * `libbridge.so`, `dpkg`/`apt`, `bash`, and native Bionic `opencode serve`.
   */
  fun prepareEnvironment(
      context: Context,
      proxyPort: Int = 0,
      config: ProviderConfig = RuntimeConfigStore(context).load(),
  ): Map<String, String> {
    val app = context.applicationContext
    val usr = prefixDir(app)
    val home = homeDir(app)
    val tmp = File(usr, "tmp").apply { mkdirs() }
    val workspace =
        config.activeWorkspacePath
            .takeIf { it.isNotBlank() }
            ?.let { File(it) }
            ?.takeIf { it.isDirectory }
            ?: defaultWorkspaceDir(app)

    val configDir = File(home, ".config/opencode").apply { mkdirs() }
    val shareDir = File(home, ".local/share").apply { mkdirs() }
    val cacheDir = File(home, ".cache").apply { mkdirs() }
    val stateDir = File(home, ".local/state").apply { mkdirs() }
    val tlsDir = File(usr, "etc/tls").apply { mkdirs() }

    val certFile = File(tlsDir, "cert.pem")
    ensureFallbackCaBundle(certFile)
    // P1-7: populate resolv.conf from the device's actual DNS servers and
    // refresh it on every boot (network changes take effect on next start).
    TermuxBootstrapManager.ensureResolvConf(usr, systemDnsServers(app))
    ensureDefaultOpenCodeConfig(configDir)
    ensureGitConfig(home)
    ensureStarterWorkspace(workspace)

    val prefixPath = usr.absolutePath
    val bashBin = File(usr, "bin/bash")
    val shBin = File(usr, "bin/sh")
    val shellPath =
        when {
          bashBin.isFile -> bashBin.absolutePath
          shBin.isFile -> shBin.absolutePath
          else -> "/system/bin/sh"
        }

    val env = linkedMapOf<String, String>()
    env["PREFIX"] = prefixPath
    env["HOME"] = home.absolutePath
    env["PWD"] = workspace.absolutePath
    env["TMPDIR"] = tmp.absolutePath
    env["BUN_TMPDIR"] = tmp.absolutePath
    env["PATH"] = "$prefixPath/bin:/system/bin:/system/xbin"
    env["LD_LIBRARY_PATH"] = "$prefixPath/lib"
    env["SHELL"] = shellPath
    env["TERM"] = "xterm-256color"
    env["LANG"] = "C.UTF-8"
    env["LC_ALL"] = "C.UTF-8"
    env["NO_COLOR"] = "1"
    env["OPENCODE_DISABLE_AUTOUPDATE"] = "1"
    env["XDG_CONFIG_HOME"] = File(home, ".config").absolutePath
    env["XDG_DATA_HOME"] = shareDir.absolutePath
    env["XDG_CACHE_HOME"] = cacheDir.absolutePath
    env["XDG_STATE_HOME"] = stateDir.absolutePath
    env["ANDROID_ROOT"] = "/system"
    env["ANDROID_DATA"] = "/data"

    // v4.1.1: point OpenCode at its process daemon by absolute path. Verified against
    // v2.4.6 sources (packages/core/src/persistent-pty/daemon.ts): the client resolves
    // `process.env.OPENCODE_PTY_BIN || "opencode-pty"`; an absolute pin removes any
    // dependence on $PATH lookup for the daemon spawn.
    // v4.6.0: the daemon resolves its control-socket root from OPENCODE_PTY_SOCKET_DIR
    // (verified upstream at the pinned ref: packages/process-daemon/src/daemon/unix.rs
    // falls back to a hardcoded `/tmp/opencode-pty-<uid>/` when unset — `/tmp` is
    // unwritable for the app UID, which is what failed the v4.5.4 probe with EACCES /
    // "Permission denied"). $PREFIX/tmp exists and is app-writable; OpenCode's client
    // spawns the daemon detached WITHOUT an env override, so the daemon inherits this
    // variable and both sides agree on the socket location. The runtime dir is already
    // correct via XDG_STATE_HOME below (client passes --runtime-dir explicitly).
    env["OPENCODE_PTY_SOCKET_DIR"] = tmp.absolutePath
    // v4.5.4 (P0-2): only when the boot-time probe verdict for the CURRENT daemon
    // version says "usable". A failing probe parks the binary aside and leaves the
    // env var unset; OpenCode then fails its PATH lookup instantly and spawns shell
    // commands directly.
    val ptyBin = File(usr, "bin/opencode-pty")
    if (ptyBin.isFile && ptyBin.length() > 0L && TermuxBootstrapManager.isPtyDaemonUsable(usr)) {
      env["OPENCODE_PTY_BIN"] = ptyBin.absolutePath
    }

    if (certFile.isFile && certFile.length() > 1024L) {
      val caPath = certFile.absolutePath
      env["SSL_CERT_FILE"] = caPath
      env["CURL_CA_BUNDLE"] = caPath
      env["NODE_EXTRA_CA_CERTS"] = caPath
      env["GIT_SSL_CAINFO"] = caPath
    }

    if (proxyPort > 0) {
      val proxyUrl = "http://127.0.0.1:$proxyPort"
      env["HTTP_PROXY"] = proxyUrl
      env["HTTPS_PROXY"] = proxyUrl
      env["NO_PROXY"] = "127.0.0.1,localhost"
    }

    // v4.5.2: BYOAK API keys (ProviderConfig.*ApiKey and ByoakHarnessProfile.keys) are
    // strictly isolated to the BYOAK system and are NOT injected into the OpenCode engine
    // environment, preventing cross-leakage and stale-key 401 errors inside OpenCode.
    return env
  }

  fun readOpenCodeConfigText(context: Context): String {
    val file = configFile(context)
    if (!file.isFile) {
      ensureDefaultOpenCodeConfig(file.parentFile!!)
    }
    return runCatching { file.readText(StandardCharsets.UTF_8) }.getOrDefault("{}")
  }

  fun writeOpenCodeConfigText(context: Context, jsonText: String): Result<Unit> = runCatching {
    JSONObject(jsonText)
    configFile(context).writeText(jsonText, StandardCharsets.UTF_8)
  }

  // ---- v4.2.0 BYOAK: custom OpenAI-compatible providers in opencode.json ----

  /**
   * Adds or updates a custom OpenAI-compatible provider under the `provider` map
   * of `~/.config/opencode/opencode.json`.
   *
   * Wire format (verified against the published config schema served for the
   * bundled engine line):
   *   "provider": {
   *     "<id>": {
   *       "npm": "@ai-sdk/openai-compatible",
   *       "name": "<display name>",
   *       "options": { "baseURL": "<url>", "apiKey": "<key>" },
   *       "models": { "<model-id>": { "name": "<model-id>" } }
   *     }
   *   }
   *
   * The existing file is MERGED — unrelated keys (schema, autoupdate, ...) are
   * preserved byte-for-byte where possible, and an existing entry with the same
   * id is replaced.
   */
  fun mergeCustomAiProvider(
      context: Context,
      rawId: String,
      displayName: String,
      rawBaseUrl: String,
      apiKey: String,
      modelIds: List<String>,
  ): Result<Unit> = runCatching {
    val id = rawId.trim().lowercase()
    val baseUrl = rawBaseUrl.trim().trimEnd('/')
    require(id.matches(Regex("^[a-z0-9][a-z0-9_-]{0,31}$"))) {
      "Provider ID must be 1-32 chars: lowercase letters, digits, - or _ (got \"$rawId\")"
    }
    require(baseUrl.startsWith("http://") || baseUrl.startsWith("https://")) {
      "Base URL must start with http:// or https://"
    }
    val models = modelIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    require(models.isNotEmpty()) { "Add at least one model ID (comma-separated)" }
    models.forEach { m ->
      require(m.matches(Regex("^[A-Za-z0-9._:/-]{1,120}$"))) {
        "Invalid model ID \"$m\" — allowed: letters, digits, . _ : / -"
      }
    }

    val file = configFile(context)
    val root =
        if (file.isFile) {
          runCatching { JSONObject(file.readText(StandardCharsets.UTF_8)) }.getOrElse { JSONObject() }
        } else {
          JSONObject()
        }
    val providers = root.optJSONObject("provider") ?: JSONObject().also { root.put("provider", it) }
    val options = JSONObject().put("baseURL", baseUrl)
    if (apiKey.isNotBlank()) options.put("apiKey", apiKey)
    val modelMap = JSONObject()
    models.forEach { m -> modelMap.put(m, JSONObject().put("name", m)) }
    val entry =
        JSONObject()
            .put("npm", CUSTOM_PROVIDER_NPM)
            .put("name", displayName.trim().ifBlank { id })
            .put("options", options)
            .put("models", modelMap)
    providers.put(id, entry)

    file.parentFile?.mkdirs()
    file.writeText(root.toString(2), StandardCharsets.UTF_8)
  }

  /** Removes a custom provider entry; unknown ids are a no-op. */
  fun removeCustomAiProvider(context: Context, rawId: String): Result<Unit> = runCatching {
    val id = rawId.trim().lowercase()
    val file = configFile(context)
    if (!file.isFile) return@runCatching
    val root = runCatching { JSONObject(file.readText(StandardCharsets.UTF_8)) }.getOrNull() ?: return@runCatching
    val providers = root.optJSONObject("provider") ?: return@runCatching
    if (providers.has(id)) {
      providers.remove(id)
      if (providers.length() == 0) root.remove("provider")
      file.writeText(root.toString(2), StandardCharsets.UTF_8)
    }
  }

  /**
   * Lists the user-added OpenAI-compatible providers currently present in
   * opencode.json (used by the Settings screen to show and manage them).
   */
  fun readCustomAiProviders(context: Context): List<AiProviderEntry> = runCatching {
    val file = configFile(context)
    if (!file.isFile) return@runCatching emptyList()
    val root = runCatching { JSONObject(file.readText(StandardCharsets.UTF_8)) }.getOrNull() ?: return@runCatching emptyList()
    val providers = root.optJSONObject("provider") ?: return@runCatching emptyList()
    val result = mutableListOf<AiProviderEntry>()
    val keys = providers.keys()
    while (keys.hasNext()) {
      val id = keys.next()
      val entry = providers.optJSONObject(id) ?: continue
      val npm = entry.optString("npm")
      val options = entry.optJSONObject("options") ?: JSONObject()
      val baseUrl = options.optString("baseURL")
      // Only user-defined OpenAI-compatible entries are BYOAK-managed here;
      // anything else in the file belongs to advanced manual configs.
      if (npm != CUSTOM_PROVIDER_NPM || baseUrl.isBlank()) continue
      val modelsJson = entry.optJSONObject("models")
      val models = mutableListOf<String>()
      modelsJson?.keys()?.let { k -> while (k.hasNext()) models.add(k.next()) }
      result += AiProviderEntry(
          id = id,
          name = entry.optString("name").ifBlank { id },
          baseUrl = baseUrl,
          modelIds = models,
          hasApiKey = options.optString("apiKey").isNotBlank(),
      )
    }
    result.sortedBy { it.id }
  }.getOrDefault(emptyList())

  /** Returns the stored API key of a custom provider entry (empty when absent). */
  fun readCustomAiProviderApiKey(context: Context, providerId: String): String = runCatching {
    val id = providerId.trim().lowercase()
    val file = configFile(context)
    if (!file.isFile) return@runCatching ""
    val root = runCatching { JSONObject(file.readText(StandardCharsets.UTF_8)) }.getOrNull()
        ?: return@runCatching ""
    val entry = root.optJSONObject("provider")?.optJSONObject(id) ?: return@runCatching ""
    entry.optJSONObject("options")?.optString("apiKey").orEmpty()
  }.getOrDefault("")

  // ── v4.4.0: BYOAK agent harness (Claude-Code-style agentic loop) ──

  /**
   * Providers selectable in the BYOAK agent harness. Unlike the v4.2.2 direct
   * chat list, this one INCLUDES Anthropic: the harness speaks the native
   * Anthropic Messages API (x-api-key + anthropic-version), which is the wire
   * format Claude Code itself uses. Every other entry is the provider's
   * documented OpenAI-compatible base URL. "custom" profiles carry their own
   * base URL in [ByoakHarnessProfile.customBaseUrl].
   */
  val HARNESS_PROVIDER_BASE_URLS: Map<String, Pair<String, String>> =
      mapOf(
          // id -> (wire dialect, base URL)
          "anthropic" to Pair("anthropic", "https://api.anthropic.com"),
          "openai" to Pair("openai", "https://api.openai.com/v1"),
          "groq" to Pair("openai", "https://api.groq.com/openai/v1"),
          "deepseek" to Pair("openai", "https://api.deepseek.com/v1"),
          "xai" to Pair("openai", "https://api.x.ai/v1"),
          "mistral" to Pair("openai", "https://api.mistral.ai/v1"),
          "together" to Pair("openai", "https://api.together.xyz/v1"),
          "openrouter" to Pair("openai", "https://openrouter.ai/api/v1"),
          "gemini" to Pair("openai", "https://generativelanguage.googleapis.com/v1beta/openai"),
      )

  /**
   * Resolves a harness profile to its concrete endpoint: well-known ids use
   * the documented base URL; "custom" uses the stored URL. Returns null when
   * the profile is incomplete (no reachable base URL, no keys, or no model).
   */
  fun resolveHarnessProfile(profile: ByoakHarnessProfile, requireModel: Boolean = true): ByoakHarnessProfile? {
    val wellKnown = HARNESS_PROVIDER_BASE_URLS[profile.providerId.trim().lowercase()]
    val baseUrl = wellKnown?.second ?: profile.customBaseUrl.trim().trimEnd('/')
    if (baseUrl.isBlank()) return null
    val type = wellKnown?.first ?: profile.providerType.ifBlank { ByoakHarnessProfile.TYPE_OPENAI }
    if (profile.keys.none { it.isNotBlank() }) return null
    val model = profile.model.trim()
    if (model.isBlank() && requireModel) return null
    return profile.copy(baseUrl = baseUrl, providerType = type)
  }

  /**
   * The harness system prompt — modeled on Claude Code's agent contract: the
   * model is a coding agent that works with tools inside the on-device
   * workspace, keeps going until the task is done, and stays concise.
   * Profiles may override it entirely.
   */
  const val HARNESS_DEFAULT_SYSTEM_PROMPT =
      "You are the BYOAK agent of OpencodeX, an agentic coding assistant running on an Android device. " +
          "You work inside the user's private on-device workspace with the native tools: bash (relocated " +
          "Termux shell: busybox coreutils, git, and anything installed via pkg), read, write, edit, glob, " +
          "grep, todo_write, background_job, agent_clock_schedule, and close_app.\n" +
          "Guidelines:\n" +
          "- Plan multi-step work with todo_write and keep statuses updated as you go.\n" +
          "- Read files before editing them; make exact, minimal edits; verify results (re-read or run a command).\n" +
          "- Paths are relative to the workspace root; you cannot access anything outside the private app directory.\n" +
          "- For long-running local commands that should keep running while you sleep and the user switches apps, use background_job(action=\"start\", wake_prompt=...) (Light Sleep).\n" +
          "- For waiting on external/cloud/Git/CI work, use agent_clock_schedule(delay_minutes=..., prompt=..., sleep_mode=\"deep_sleep\") so OpencodeX can close completely and wake silently on time. By default (session_target=\"same_session\") it resumes this exact session to continue the task; pass session_target=\"new_session\" and optional session_title=\"...\" to launch a separate named session for an independent scheduled task.\n" +
          "- Use close_app(reason=..., mode=\"full\"|\"minimize\") only when a task is truly finished, the user asks to close/sleep, or to end a session cleanly (respects user settings).\n" +
          "- Keep going until the user's task is fully resolved; then answer concisely with what you did and any follow-ups.\n" +
          "- If something is impossible on this device (no network service, missing binary), say so plainly instead of guessing."

  /** The directory the harness tools operate in: the active workspace. */
  fun harnessWorkspaceDir(context: Context): String {
    val saved = RuntimeConfigStore(context).load().activeWorkspacePath
    return if (saved.isNotBlank() && File(saved).isDirectory) saved
    else defaultWorkspaceDir(context).absolutePath
  }

  /**
   * Documented OpenAI-compatible base URLs for the well-known providers whose
   * public APIs speak the `/chat/completions` wire format (verified against the
   * providers' published API references). Anthropic is intentionally absent:
   * its native API is NOT OpenAI-compatible, so its key works in OpenCode mode
   * (env-var injection) but not in BYOAK direct mode.
   */
  val WELL_KNOWN_PROVIDER_BASE_URLS: Map<String, String> =
      mapOf(
          "openai" to "https://api.openai.com/v1",
          "groq" to "https://api.groq.com/openai/v1",
          "deepseek" to "https://api.deepseek.com/v1",
          "xai" to "https://api.x.ai/v1",
          "mistral" to "https://api.mistral.ai/v1",
          "together" to "https://api.together.xyz/v1",
          "openrouter" to "https://openrouter.ai/api/v1",
          // Google's documented OpenAI-compatibility layer for Gemini models.
          "gemini" to "https://generativelanguage.googleapis.com/v1beta/openai",
      )

  /**
   * Resolves the user's BYOAK direct-chat selection into a concrete endpoint.
   * Custom providers come from opencode.json (base URL + stored key + model
   * list); well-known providers use their documented OpenAI-compatible base
   * URL plus the key saved in Settings. Returns null when the selection is
   * incomplete (no provider, no key, or no model) — the UI explains that.
   */
  fun resolveByoakDirectConfig(
      context: Context,
      config: ProviderConfig,
      requireModel: Boolean = true,
  ): ByoakDirectConfig? {
    val id = config.byoakProviderId.trim().lowercase()
    if (id.isBlank()) return null
    val custom = readCustomAiProviders(context).firstOrNull { it.id == id }
    if (custom != null) {
      val model = config.byoakModel.trim().ifBlank { custom.modelIds.firstOrNull().orEmpty() }
      // requireModel=false powers the GET /models listing (model not chosen yet).
      if (model.isBlank() && requireModel) return null
      val key = readCustomAiProviderApiKey(context, id)
      return ByoakDirectConfig(
          providerId = id,
          displayName = custom.name,
          baseUrl = custom.baseUrl.trimEnd('/'),
          apiKey = key,
          model = model,
      )
    }
    val baseUrl = WELL_KNOWN_PROVIDER_BASE_URLS[id] ?: return null
    val key =
        when (id) {
          "openai" -> config.openAiApiKey
          "groq" -> config.groqApiKey
          "deepseek" -> config.deepseekApiKey
          "xai" -> config.xaiApiKey
          "mistral" -> config.mistralApiKey
          "together" -> config.togetherApiKey
          "openrouter" -> config.openRouterApiKey
          "gemini" -> config.geminiApiKey
          else -> ""
        }
    if (key.isBlank()) return null
    val model = config.byoakModel.trim()
    if (model.isBlank() && requireModel) return null
    return ByoakDirectConfig(
        providerId = id,
        displayName = id,
        baseUrl = baseUrl,
        apiKey = key,
        model = model,
    )
  }

  /**
   * P1-7: the device's real DNS servers from the active network's
   * LinkProperties. Falls back to an empty list (resolv.conf then keeps the
   * 8.8.8.8/1.1.1.1 last-resort pair) when no network data is available —
   * e.g. offline engine boots.
   */
  fun systemDnsServers(context: Context): List<String> = runCatching {
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        ?: return@runCatching emptyList()
    val network = cm.activeNetwork ?: return@runCatching emptyList()
    val lp = cm.getLinkProperties(network) ?: return@runCatching emptyList()
    lp.dnsServers.mapNotNull { it.hostAddress }.filter { it.isNotBlank() }
  }.getOrDefault(emptyList())

  private fun ensureFallbackCaBundle(caFile: File) {
    if (caFile.isFile && caFile.length() > 10_000L) return
    runCatching {
      val ks = KeyStore.getInstance("AndroidCAStore")
      ks.load(null)
      val pem = StringBuilder()
      val aliases = ks.aliases()
      while (aliases.hasMoreElements()) {
        val cert = ks.getCertificate(aliases.nextElement()) as? X509Certificate ?: continue
        val encoded = Base64.encodeToString(cert.encoded, Base64.NO_WRAP)
        pem.append("-----BEGIN CERTIFICATE-----\n")
        var idx = 0
        while (idx < encoded.length) {
          val end = minOf(idx + 64, encoded.length)
          pem.append(encoded, idx, end).append('\n')
          idx = end
        }
        pem.append("-----END CERTIFICATE-----\n")
      }
      if (pem.isNotEmpty()) {
        caFile.writeText(pem.toString(), StandardCharsets.UTF_8)
      }
    }
  }

  private fun ensureDefaultOpenCodeConfig(configDir: File) {
    val file = File(configDir, "opencode.json")
    if (!file.isFile || file.length() <= 2L) {
      val defaultJson =
          """
          {
            "${"$"}schema": "https://opencode.ai/config.json",
            "autoupdate": false
          }
          """
              .trimIndent() + "\n"
      file.writeText(defaultJson, StandardCharsets.UTF_8)
    }

    // v4.7.0: Document `ocodex-ctl` in OpenCode's global AGENTS.md (only if not
    // already created by the user) so OpenCode natively knows how to schedule
    // Agent Clock wake-ups, start detached Light Sleep background jobs, and
    // request app close without needing manual prompting.
    val agentsMd = File(configDir, "AGENTS.md")
    val existingAgents = if (agentsMd.isFile) runCatching { agentsMd.readText(StandardCharsets.UTF_8) }.getOrDefault("") else ""
    val shouldWriteAgents =
        !agentsMd.isFile ||
            existingAgents.length <= 2 ||
            (existingAgents.startsWith("# OpencodeX Android Environment") && !existingAgents.contains("github-status"))
    if (shouldWriteAgents) {
      agentsMd.writeText(
          """
          # OpencodeX Android Environment

          You are running inside **OpencodeX** on Android. You have a built-in CLI tool `ocodex-ctl` on `PATH` for controlling app lifecycle, Agent Clock Bot alarms, detached background jobs, the **Agent Swarm Engine** (local multi-bot workers at $0 AI cost), and **GitHub Workspace Automation** (compile apps on GitHub Actions inside the user's locked repository):

          - **Close or minimize app** (gated by user setting with a 5s cancel countdown):
            `ocodex-ctl close --reason "Task complete" --mode full` (or `--mode minimize`)
            Use only when the user asks you to close the app, after completing a long task cleanly, or if the user repeatedly abuses you.
          - **Deep Sleep Agent Clock Bot** (silent by default — closes the app and wakes on time):
            - Continue THIS session by default (`--session same_session`):
              `ocodex-ctl clock --delay 10 --mode deep_sleep --label "Check CI" --prompt "Check GitHub Actions status and continue"`
            - Or automate a SEPARATE named session (`--session new_session --session-title "..."`):
              `ocodex-ctl clock --delay 30 --mode deep_sleep --session new_session --session-title "Nightly Audit" --label "Audit" --prompt "Run repository audit and summarize findings"`
          - **Light Sleep Background Job** (for local builds/tests in Local Workspace mode — keeps running while user switches apps and wakes you on exit with exit code + output tail):
            `ocodex-ctl job-start --cmd "pytest -q" --label "Tests" --wake-prompt "Inspect the test output and summarize"`
            Check or stop jobs with `ocodex-ctl job-list` / `ocodex-ctl job-kill --id <id>`.
          - **Agent Swarm Engine** (multi-bot multitasking, self-healing retries, DO/DON'T learning Playbook, structured 256 KB technical memory — only wakes you on true dead ends with full bot attempt notes):
            - Queue a task for local bots (with optional fallback patterns separated by `;;`, or plain-English `--goal` alone to auto-match learned Playbook):
              `ocodex-ctl swarm-add --title "Build & Test" --goal "run project tests" --cmd "./gradlew test" --alt "./gradlew test --no-daemon"`
            - Inspect compact human/AI summary (low token) or full JSON snapshot:
              `ocodex-ctl swarm-status --summary` (or `ocodex-ctl swarm-status` for full JSON)
            - Search learned Playbook, Technical Recipes, Avoid Rules, and Notes locally at $0 cost:
              `ocodex-ctl swarm-search --query "gradle test" --limit 6`
            - Teach the Swarm a winning DO pattern, an immediate DO-NOT-DO avoid rule, or a structured technical recipe with a 1-line `--why` note:
              `ocodex-ctl swarm-learn --type do --title "Run Android tests" --trigger "test,gradle,unit" --cmd "./gradlew :app:testDebugUnitTest --no-daemon"`
              `ocodex-ctl swarm-learn --type dont --cmd "gradle clean" --reason "Slows builds unnecessarily"`
              `ocodex-ctl swarm-learn --type recipe --recipe-kind shell_recipe --title "Build release" --cmd "./gradlew assembleRelease" --verify "ls app/build/outputs/apk/release" --why "Verifies signed APK artifact exists"`
          - **GitHub Workspace Automation** (when switched to GitHub Workspace mode with a locked repo, local app scaffolding & local compilation are blocked and AI is strictly locked to the chosen repository — Secret Guard blocks `.env`/keystores automatically, a 15–20s cooldown is enforced between pushes, and repo purging is permanently disabled):
            - Check execution mode, locked repo, API rate limit & cooldown: `ocodex-ctl github-status`
            - Push project source + `.github/workflows/*.yml` to the locked repo (respects 15–20s cooldown): `ocodex-ctl github-push --msg "Build app"`
            - Trigger a GitHub Actions workflow & check run status: `ocodex-ctl github-dispatch --workflow build.yml` and `ocodex-ctl github-runs`
            - Download source code (`github_source/`) and compiled GitHub Actions build artifacts (`github_builds/run_<id>/`) into the active project folder (non-destructive):
              `ocodex-ctl github-pull --build-dir .`
          """
              .trimIndent() + "\n",
          StandardCharsets.UTF_8,
      )
    }
  }

  private fun ensureGitConfig(home: File) {
    val gitConfig = File(home, ".gitconfig")
    if (gitConfig.isFile) return
    gitConfig.writeText(
        """
        [safe]
                directory = *
        [init]
                defaultBranch = main
        [user]
                name = OpencodeX User
                email = user@opencodex.local
        """
            .trimIndent() + "\n",
        StandardCharsets.UTF_8,
    )
  }

  private fun ensureStarterWorkspace(workspace: File) {
    val readme = File(workspace, "README.md")
    if (!readme.exists() && workspace.listFiles().orEmpty().isEmpty()) {
      readme.writeText(
          """
          # OpencodeX Workspace

          This is your private on-device OpencodeX workspace running native Android Bionic OpenCode inside `${BuildConfig.TERMUX_TARGET_PKG}`.
          """
              .trimIndent() + "\n",
          StandardCharsets.UTF_8,
      )
    }
  }

  private fun readAssetText(context: Context, assetPath: String): String? =
      runCatching {
        context.assets.open(assetPath).bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
      }.getOrNull()
}
