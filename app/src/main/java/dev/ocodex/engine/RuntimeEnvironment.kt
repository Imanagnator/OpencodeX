package dev.ocodex.engine

import android.content.Context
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
    TermuxBootstrapManager.ensureResolvConf(usr)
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
    val ptyBin = File(usr, "bin/opencode-pty")
    if (ptyBin.isFile && ptyBin.length() > 0L) {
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

    if (config.anthropicApiKey.isNotBlank()) env["ANTHROPIC_API_KEY"] = config.anthropicApiKey
    if (config.openAiApiKey.isNotBlank()) env["OPENAI_API_KEY"] = config.openAiApiKey
    if (config.geminiApiKey.isNotBlank()) {
      env["GOOGLE_GENERATIVE_AI_API_KEY"] = config.geminiApiKey
      env["GEMINI_API_KEY"] = config.geminiApiKey
    }
    if (config.openRouterApiKey.isNotBlank()) env["OPENROUTER_API_KEY"] = config.openRouterApiKey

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
    if (file.isFile && file.length() > 2L) return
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
