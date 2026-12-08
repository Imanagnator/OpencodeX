package com.example.engine

import android.content.Context
import android.os.Build
import android.system.Os
import android.util.Base64
import android.util.Log
import com.example.BuildConfig
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.cert.X509Certificate
import org.json.JSONObject

/**
 * Prepares the on-device Linux userspace layout, SELinux-safe musl library symlinks,
 * CA certificate bundle, git config, and OpenCode configuration inside app-private storage.
 */
object RuntimeEnvironment {
  private const val TAG = "OpencodeXEnv"

  const val BIN_OPENCODE = "libopencode_bin.so"
  const val BIN_LD_MUSL = "libld_musl.so"
  const val BIN_STDCXX = "libstdcxx.so"
  const val BIN_GCC_S = "libgcc_s.so"
  const val BIN_RIPGREP = "librg.so"
  const val BIN_BUSYBOX = "libbusybox.so"
  const val BIN_GIT = "libgit_bin.so"

  private val REQUIRED_FOR_ENGINE = listOf(BIN_OPENCODE, BIN_LD_MUSL)

  private val BUSYBOX_APPLETS =
      listOf(
          "sh",
          "ash",
          "ls",
          "cat",
          "grep",
          "egrep",
          "fgrep",
          "sed",
          "awk",
          "find",
          "tar",
          "gzip",
          "gunzip",
          "mkdir",
          "cp",
          "mv",
          "rm",
          "head",
          "tail",
          "diff",
          "patch",
          "wc",
          "env",
          "pwd",
          "which",
          "uname",
          "touch",
          "chmod",
          "ln",
          "readlink",
          "sort",
          "uniq",
          "tr",
          "cut",
          "xargs",
          "dirname",
          "basename",
          "echo",
          "printf",
          "test",
          "true",
          "false",
          "sleep",
          "date",
          "ps",
          "kill",
          "mktemp",
          "realpath",
          "stat",
          "du",
          "df",
          "tee",
          "clear",
      )

  fun homeDir(context: Context): File {
    val home = File(context.applicationContext.filesDir, "home")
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

  fun configFile(context: Context): File {
    val dir = File(homeDir(context), ".config/opencode")
    dir.mkdirs()
    return File(dir, "opencode.json")
  }

  fun inspect(context: Context): RuntimeDiagnostics {
    val app = context.applicationContext
    val nd = nativeLibDir(app)
    val home = homeDir(app)
    val ws = defaultWorkspaceDir(app)
    val abis = Build.SUPPORTED_ABIS?.toList().orEmpty()
    val isArm64 = abis.any { it.equals("arm64-v8a", ignoreCase = true) }

    val manifestJson = readAssetText(app, "runtime/runtime-manifest.json")?.let {
      runCatching { JSONObject(it) }.getOrNull()
    }
    val manifestBundled = manifestJson?.optBoolean("bundled", false) ?: false
    val manifestBuiltAt = manifestJson?.optString("builtAtUtc", "").orEmpty()
    val manifestOcVersion =
        manifestJson?.optString("opencodeVersion", BuildConfig.OPENCODE_BUNDLED_VERSION)
            ?: BuildConfig.OPENCODE_BUNDLED_VERSION

    val shaMap = mutableMapOf<String, String>()
    val manifestBins = manifestJson?.optJSONArray("binaries")
    if (manifestBins != null) {
      for (i in 0 until manifestBins.length()) {
        val obj = manifestBins.optJSONObject(i) ?: continue
        val name = obj.optString("name")
        val sha = obj.optString("sha256")
        if (name.isNotEmpty() && sha.isNotEmpty()) {
          shaMap[name] = sha.take(12)
        }
      }
    }

    val coreSpecs =
        listOf(
            Triple(BIN_OPENCODE, "OpenCode Engine", "Core AI Agent & HTTP Workbench Server (v$manifestOcVersion)"),
            Triple(BIN_LD_MUSL, "musl Dynamic Loader", "Pure ARM64 ELF interpreter (ld-musl-aarch64.so.1)"),
            Triple(BIN_STDCXX, "libstdc++", "GNU C++ Standard Runtime"),
            Triple(BIN_GCC_S, "libgcc_s", "GCC Low-Level Runtime Library"),
            Triple(BIN_RIPGREP, "ripgrep (rg)", "Ultra-fast native ARM64 code search"),
            Triple(BIN_BUSYBOX, "BusyBox Shell", "POSIX sh & Unix coreutils suite"),
            Triple(BIN_GIT, "Git CLI", "Native ARM64 distributed version control"),
        )

    val binaries =
        coreSpecs.map { (fileName, displayName, role) ->
          val file = File(nd, fileName)
          BinaryInfo(
              fileName = fileName,
              displayName = displayName,
              role = role,
              isPresent = file.isFile,
              isExecutable = file.isFile && file.canExecute(),
              sizeBytes = if (file.isFile) file.length() else 0L,
              sha256Short = shaMap[fileName].orEmpty(),
          )
        }

    val missingRequired =
        REQUIRED_FOR_ENGINE.filter { req -> !File(nd, req).isFile }

    val totalBundledBytes =
        nd.listFiles()?.filter { it.isFile && it.name.endsWith(".so") }?.sumOf { it.length() } ?: 0L

    return RuntimeDiagnostics(
        deviceAbis = abis,
        isArm64Device = isArm64,
        nativeLibDir = nd.absolutePath,
        homeDir = home.absolutePath,
        workspaceDir = ws.absolutePath,
        bundledOpenCodeVersion = manifestOcVersion,
        manifestBundled = manifestBundled,
        manifestBuiltAt = manifestBuiltAt,
        binaries = binaries,
        canStartNativeEngine = isArm64 && missingRequired.isEmpty(),
        missingRequiredBinaries = missingRequired,
        totalBundledBytes = totalBundledBytes,
    )
  }

  /**
   * Prepares directories, SELinux-compliant symlinks into nativeLibraryDir, CA certs,
   * OpenCode config, and returns the exact environment map for spawning processes.
   */
  fun prepareEnvironment(
      context: Context,
      proxyPort: Int,
      config: ProviderConfig,
  ): Map<String, String> {
    val app = context.applicationContext
    val nd = nativeLibDir(app)
    val home = homeDir(app)
    val workspace =
        config.activeWorkspacePath
            .takeIf { it.isNotBlank() }
            ?.let { File(it) }
            ?.takeIf { it.isDirectory }
            ?: defaultWorkspaceDir(app)

    val tmp = File(app.cacheDir, "tmp").apply { mkdirs() }
    val libDir = File(home, "lib").apply { mkdirs() }
    val nativeBinDir = File(home, ".native-bin").apply { mkdirs() }
    val configDir = File(home, ".config/opencode").apply { mkdirs() }
    val shareDir = File(home, ".local/share").apply { mkdirs() }
    val cacheDir = File(home, ".cache").apply { mkdirs() }
    val stateDir = File(home, ".local/state").apply { mkdirs() }
    val runDir = File(home, ".run").apply { mkdirs() }
    val etcDir = File(home, ".oc-etc").apply { mkdirs() }

    // 1. Create SELinux-safe symlinks for musl shared libraries (inode remains in nativeLibraryDir)
    val sonameMap = loadSonameMap(app)
    sonameMap.forEach { (soname, jniFileName) ->
      val target = File(nd, jniFileName)
      if (target.isFile) {
        ensureSymlink(target, File(libDir, soname))
      }
    }

    // 2. Link static native binaries (rg, busybox + POSIX applets) into .native-bin
    val rgBin = File(nd, BIN_RIPGREP)
    if (rgBin.isFile) {
      ensureSymlink(rgBin, File(nativeBinDir, "rg"))
    }
    val busyboxBin = File(nd, BIN_BUSYBOX)
    if (busyboxBin.isFile) {
      ensureSymlink(busyboxBin, File(nativeBinDir, "busybox"))
      BUSYBOX_APPLETS.forEach { applet ->
        ensureSymlink(busyboxBin, File(nativeBinDir, applet))
      }
    }

    // 3. Prepare CA certificates PEM bundle (bundled Alpine CA bundle -> fallback AndroidCAStore)
    val caFile = File(etcDir, "cacert.pem")
    ensureCaBundle(app, caFile)

    // 4. Write default opencode.json if absent, plus .gitconfig
    ensureDefaultOpenCodeConfig(configDir)
    ensureGitConfig(home)

    // 5. Build PATH & Environment
    val pathValue =
        listOf(
                nativeBinDir.absolutePath,
                "/system/bin",
                "/system/xbin",
                "/vendor/bin",
                nd.absolutePath,
            )
            .joinToString(":")

    val shellBin =
        if (busyboxBin.isFile) File(nativeBinDir, "sh").absolutePath else "/system/bin/sh"
    val appUser = "u0_a${android.os.Process.myUid() % 100000}"

    val env = linkedMapOf<String, String>()
    env["HOME"] = home.absolutePath
    env["PWD"] = workspace.absolutePath
    env["TMPDIR"] = tmp.absolutePath
    env["BUN_TMPDIR"] = tmp.absolutePath
    env["XDG_CONFIG_HOME"] = File(home, ".config").absolutePath
    env["XDG_DATA_HOME"] = shareDir.absolutePath
    env["XDG_CACHE_HOME"] = cacheDir.absolutePath
    env["XDG_STATE_HOME"] = stateDir.absolutePath
    env["XDG_RUNTIME_DIR"] = runDir.absolutePath
    env["ANDROID_ROOT"] = "/system"
    env["ANDROID_DATA"] = "/data"
    env["SHELL"] = shellBin
    env["PATH"] = pathValue
    env["LANG"] = "C.UTF-8"
    env["LC_ALL"] = "C.UTF-8"
    env["TERM"] = "xterm-256color"
    env["USER"] = appUser
    env["LOGNAME"] = appUser
    env["NO_COLOR"] = "1"
    env["CI"] = "1"
    env["OPENCODE_DISABLE_AUTOUPDATE"] = "1"
    env["OPENCODE_RUNTIME"] = "native"
    env["OPENCODE_NATIVE_LIB_DIR"] = nd.absolutePath
    env["OPENCODEX_MUSL_LIB_PATH"] = "${libDir.absolutePath}:${nd.absolutePath}"
    env["GIT_CONFIG_NOSYSTEM"] = "1"

    if (caFile.isFile && caFile.length() > 0L) {
      val caPath = caFile.absolutePath
      env["SSL_CERT_FILE"] = caPath
      env["CURL_CA_BUNDLE"] = caPath
      env["NODE_EXTRA_CA_CERTS"] = caPath
      env["GIT_SSL_CAINFO"] = caPath
    }

    if (proxyPort > 0) {
      val proxyUrl = "http://127.0.0.1:$proxyPort"
      env["HTTP_PROXY"] = proxyUrl
      env["HTTPS_PROXY"] = proxyUrl
      env["ALL_PROXY"] = proxyUrl
      env["http_proxy"] = proxyUrl
      env["https_proxy"] = proxyUrl
      env["all_proxy"] = proxyUrl
      env["NO_PROXY"] = "127.0.0.1,localhost"
      env["no_proxy"] = "127.0.0.1,localhost"
    }

    // Pass user-configured AI provider API keys cleanly into engine process env
    if (config.anthropicApiKey.isNotBlank()) env["ANTHROPIC_API_KEY"] = config.anthropicApiKey
    if (config.openAiApiKey.isNotBlank()) env["OPENAI_API_KEY"] = config.openAiApiKey
    if (config.geminiApiKey.isNotBlank()) {
      env["GOOGLE_GENERATIVE_AI_API_KEY"] = config.geminiApiKey
      env["GEMINI_API_KEY"] = config.geminiApiKey
    }
    if (config.openRouterApiKey.isNotBlank()) env["OPENROUTER_API_KEY"] = config.openRouterApiKey

    // Ensure workspace has a valid starter project & .git repo so OpenCode scopes worktree cleanly
    ensureStarterWorkspace(workspace)
    ensureWorkspaceGitRepo(nd, libDir, workspace, env)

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
    // Validate JSON syntax before persisting so we never corrupt opencode.json
    JSONObject(jsonText)
    configFile(context).writeText(jsonText, StandardCharsets.UTF_8)
  }

  private fun loadSonameMap(context: Context): Map<String, String> {
    val result =
        linkedMapOf(
            "ld-musl-aarch64.so.1" to BIN_LD_MUSL,
            "libc.musl-aarch64.so.1" to BIN_LD_MUSL,
            "libstdc++.so.6" to BIN_STDCXX,
            "libgcc_s.so.1" to BIN_GCC_S,
        )
    val raw = readAssetText(context, "runtime/soname-map.json") ?: return result
    runCatching {
      val json = JSONObject(raw)
      val keys = json.keys()
      while (keys.hasNext()) {
        val k = keys.next()
        val v = json.optString(k)
        if (k.isNotBlank() && v.isNotBlank()) {
          result[k] = v
        }
      }
    }
    return result
  }

  private fun ensureSymlink(target: File, link: File) {
    try {
      if (link.exists() || isSymlink(link)) {
        val existingTarget = runCatching { Os.readlink(link.absolutePath) }.getOrNull()
        if (existingTarget == target.absolutePath) return
        link.delete()
      }
      Os.symlink(target.absolutePath, link.absolutePath)
    } catch (e: Exception) {
      Log.w(TAG, "Symlink failed ${link.name} -> ${target.name}: ${e.message}")
    }
  }

  private fun isSymlink(file: File): Boolean =
      runCatching {
        Os.lstat(file.absolutePath)
        true
      }.getOrDefault(false)

  private fun ensureCaBundle(context: Context, caFile: File) {
    if (caFile.isFile && caFile.length() > 10_000L) return
    val assetStream = runCatching { context.assets.open("runtime/cacert.pem") }.getOrNull()
    if (assetStream != null) {
      assetStream.use { input ->
        FileOutputStream(caFile).use { output -> input.copyTo(output) }
      }
      return
    }
    // Fallback: export trusted system CA certificates from AndroidCAStore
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

          This is your on-device OpencodeX project folder.
          Create files here, open the built-in Shell, or let the local OpenCode coding agent inspect and edit this project directly on your phone.
          """
              .trimIndent() + "\n",
          StandardCharsets.UTF_8,
      )
    }
  }

  private fun ensureWorkspaceGitRepo(
      nd: File,
      libDir: File,
      workspace: File,
      env: Map<String, String>,
  ) {
    val dotGit = File(workspace, ".git")
    if (File(dotGit, "HEAD").isFile) return
    val musl = File(nd, BIN_LD_MUSL)
    val gitBin = File(nd, BIN_GIT)
    if (!musl.isFile || !gitBin.isFile) return
    runCatching {
      val pb =
          ProcessBuilder(
                  musl.absolutePath,
                  "--library-path",
                  "${libDir.absolutePath}:${nd.absolutePath}",
                  gitBin.absolutePath,
                  "init",
                  "-q",
              )
              .directory(workspace)
              .redirectErrorStream(true)
      pb.environment().clear()
      pb.environment().putAll(env)
      val proc = pb.start()
      proc.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)
    }
  }

  private fun readAssetText(context: Context, assetPath: String): String? =
      runCatching {
        context.assets.open(assetPath).bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
      }.getOrNull()
}
