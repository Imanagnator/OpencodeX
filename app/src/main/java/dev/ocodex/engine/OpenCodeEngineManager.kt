package dev.ocodex.engine

import android.content.Context
import android.util.Log
import dev.ocodex.BuildConfig
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Manages the lifecycle of the AntiGem-style Go Bridge (`libbridge.so` on 127.0.0.1:1244),
 * which in turn boots and supervises the native Android Bionic `opencode serve` process,
 * relays HTTP + SSE traffic cleanly, and provides shell/git/file access inside `dev.ocodex`.
 */
object OpenCodeEngineManager {
  private const val TAG = "OpencodeXBridge"
  private const val MAX_LOG_ENTRIES = 500
  private const val BRIDGE_BOOT_TIMEOUT_MS = 15_000L
  private const val OPENCODE_BOOT_TIMEOUT_MS = 50_000L

  private val processLock = Any()
  /**
   * v4.2.2: serializes engine boots. The old entry check only short-circuited a
   * FULLY Running engine, so two concurrent callers (app-open auto-boot colliding
   * with a send-fallback boot, a setup-completion boot, or a service restart)
   * BOTH spawned `libbridge.so`; the loser could not bind 127.0.0.1:1244
   * ("address already in use"), its supervisor reported "Bridge exited while
   * booting OpenCode", and its failure path called stopEngine() — killing the
   * winner's healthy bridge + OpenCode. Real-device log on v4.2.0/4.1.x showed
   * exactly this cascade. Holding bootLock for the whole boot makes a second
   * caller WAIT, then early-return when the first boot reached Running (or a
   * serial retry when it failed — which is what the send-fallback wants).
   */
  private val bootLock = Any()
  private var bridgeProcess: Process? = null
  @Volatile private var intentionalStop = false
  @Volatile private var currentAuthToken: String = ""
  /**
   * v4.4.0: true while the registered bridge process was started WITHOUT
   * OpenCode (BYOAK agent-harness mode). The full-engine boot uses this to
   * replace the bridge-only process with the complete stack, and the app skips
   * the OpenCode SSE handshake while it is set.
   */
  @Volatile private var bridgeOnlyMode = false

  private val _snapshot = MutableStateFlow(EngineSnapshot())
  val snapshot: StateFlow<EngineSnapshot> = _snapshot.asStateFlow()

  fun currentBridgeToken(): String = currentAuthToken

  /** True while the bridge runs in BYOAK-harness-only mode (no OpenCode). */
  fun isBridgeOnly(): Boolean = bridgeOnlyMode && synchronized(processLock) { bridgeProcess?.isAlive == true }

  fun refreshDiagnostics(context: Context) {
    val diag = RuntimeEnvironment.inspect(context)
    val cfg = RuntimeConfigStore(context).load()
    val activeWs = cfg.activeWorkspacePath.ifBlank { diag.workspaceDir }
    _snapshot.update {
      it.copy(
          diagnostics = diag,
          activeWorkspacePath = activeWs,
          remoteServerUrl = cfg.remoteServerUrl,
      )
    }
  }

  fun appendLog(level: LogLevel, message: String) {
    val clean = message.trimEnd()
    if (clean.isEmpty()) return
    _snapshot.update { current ->
      val next = current.logs + EngineLogEntry(System.currentTimeMillis(), level, clean)
      val trimmed = if (next.size > MAX_LOG_ENTRIES) next.takeLast(MAX_LOG_ENTRIES) else next
      current.copy(logs = trimmed)
    }
  }

  fun clearLogs() {
    _snapshot.update { it.copy(logs = emptyList()) }
  }

  /**
   * Starts `libbridge.so serve` on `127.0.0.1:1244` with a random per-boot Bearer token,
   * waits for the bridge health check, and starts native Bionic `opencode serve` via the bridge.
   */
  fun startEngineBlocking(context: Context, port: Int = BuildConfig.BRIDGE_PORT): Boolean {
    val app = context.applicationContext
    // v4.2.2 single-flight: only one boot sequence may run at a time (see bootLock).
    synchronized(bootLock) {
      synchronized(processLock) {
        if (bridgeProcess?.isAlive == true && _snapshot.value.state is EngineState.Running) {
          // v4.4.0: a bridge-only process (harness runtime) is not a complete
          // engine — replace it instead of early-returning.
          if (!bridgeOnlyMode) return true
          intentionalStop = true
          bridgeProcess?.destroy()
          bridgeProcess = null
        }
        intentionalStop = false
      }

    val diag = RuntimeEnvironment.inspect(app)
    val cfg = RuntimeConfigStore(app).load()
    val activeWs = cfg.activeWorkspacePath.takeIf { File(it).isDirectory } ?: diag.workspaceDir
    _snapshot.update {
      it.copy(
          diagnostics = diag,
          activeWorkspacePath = activeWs,
          remoteServerUrl = cfg.remoteServerUrl,
          state = EngineState.Starting("Checking Go bridge & Bionic OpenCode runtime…"),
      )
    }

    if (!diag.isArm64Device) {
      val msg =
          "Unsupported CPU ABI (${diag.deviceAbis.joinToString()}). Native OpenCode requires arm64-v8a."
      appendLog(LogLevel.ERROR, msg)
      _snapshot.update {
        it.copy(
            state =
                EngineState.Error(
                    message = "ARM64 device required for local engine",
                    details = "$msg You can still connect to a remote OpenCode server URL in Settings.",
                )
        )
      }
      return false
    }

    val bridgeBin = RuntimeEnvironment.bridgeBinary(app)
    if (!bridgeBin.isFile) {
      val msg =
          "Go bridge binary (libbridge.so) is not bundled in this build. Install the ARM64 APK from GitHub Releases."
      appendLog(LogLevel.WARN, msg)
      _snapshot.update {
        it.copy(state = EngineState.Error("Go bridge not bundled in this build", msg))
      }
      return false
    }

    if (!diag.isBootstrapInstalled || !diag.isOpenCodeInstalled) {
      val msg =
          "Linux bootstrap or native Bionic OpenCode is not installed yet. Open 'Set up OpencodeX' and tap 'Set up & download all'."
      appendLog(LogLevel.WARN, msg)
      _snapshot.update {
        it.copy(state = EngineState.Error("First-time setup required", msg))
      }
      return false
    }

    return try {
      // v4.1.1: one-time install of OpenCode's process daemon (opencode-pty) so background
      // shell commands survive server restarts. Verified on v2.4.6: without it every spawn
      // logs "process daemon unavailable; spawning shell command instead". Non-fatal by
      // design — OpenCode falls back to direct spawns when the daemon cannot be fetched.
      // v4.5.4 (P0-2): the downloaded daemon is additionally PROBED once per version;
      // the upstream binary hardcodes /tmp (unwritable on Android), so when the probe
      // fails the daemon is disabled (binary moved aside, env var not exported) and the
      // verdict is cached — no per-shell-call spawn attempts, no 3 MB re-download per boot.
      runCatching {
        TermuxBootstrapManager.installPtyDaemonIfNeeded(RuntimeEnvironment.prefixDir(app)) { msg ->
          appendLog(LogLevel.INFO, msg)
        }
      }
          .onFailure {
            appendLog(
                LogLevel.WARN,
                "opencode-pty process daemon unavailable (${it.message}) — OpenCode will spawn shell commands directly; background commands will not survive restarts",
            )
          }
      runCatching {
        TermuxBootstrapManager.ensurePtyDaemonProbe(
            RuntimeEnvironment.prefixDir(app),
            RuntimeEnvironment.homeDir(app),
        ) { msg -> appendLog(LogLevel.INFO, msg) }
      }

      // v4.5.3 P0-2: refresh the APT/dpkg relocation hooks against the stable
      // bridge copy on EVERY boot — an app update used to leave the hooks
      // pointing at the APK's old (now-dead) native-library path, so relocate-debs
      // exited 127 and every fresh `pkg install` failed until re-setup.
      runCatching {
        TermuxBootstrapManager.ensureRuntimeHooks(app) { msg -> appendLog(LogLevel.INFO, msg) }
      }
          .onFailure { appendLog(LogLevel.WARN, "Relocation hook refresh failed: ${it.message}") }

      // v4.5.3 P2-9: purge stale ~/.local/state/opencode/pty runtime dirs (the
      // pty client leaks one per shell call while the daemon cannot start).
      runCatching { TermuxBootstrapManager.cleanupStalePtyRuntimeDirs(RuntimeEnvironment.homeDir(app)) }

      val env = RuntimeEnvironment.prepareEnvironment(app, proxyPort = 0, config = cfg)
      val prefixDir = RuntimeEnvironment.prefixDir(app)
      val homeDir = RuntimeEnvironment.homeDir(app)
      val workDir = File(activeWs).apply { mkdirs() }
      val token = generateRandomTokenHex(24)
      currentAuthToken = token

      val command =
          listOf(
              bridgeBin.absolutePath,
              "serve",
              "--port=$port",
              "--token=$token",
              "--prefix=${prefixDir.absolutePath}",
              "--home=${homeDir.absolutePath}",
              "--workspace=${workDir.absolutePath}",
              "--autostart=true",
          )

      appendLog(LogLevel.INFO, "Launching Go bridge (libbridge.so) on 127.0.0.1:$port")
      _snapshot.update { it.copy(state = EngineState.Starting("Starting Go bridge on 127.0.0.1:$port…")) }

      val pb = ProcessBuilder(command).directory(workDir).redirectErrorStream(true)
      pb.environment().clear()
      pb.environment().putAll(env)
      pb.environment()["BRIDGE_AUTH_TOKEN"] = token

      val proc = pb.start()
      synchronized(processLock) { bridgeProcess = proc }

      Thread(
              {
                try {
                  BufferedReader(InputStreamReader(proc.inputStream, StandardCharsets.UTF_8)).use { reader ->
                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                      val text = line ?: continue
                      Log.i(TAG, text)
                      val lvl =
                          when {
                            text.contains("ERROR", ignoreCase = true) -> LogLevel.ERROR
                            text.contains("WARN", ignoreCase = true) -> LogLevel.WARN
                            else -> LogLevel.STDOUT
                          }
                      appendLog(lvl, text)
                    }
                  }
                } catch (_: Exception) {
                } finally {
                  val exit = runCatching { proc.waitFor() }.getOrDefault(-1)
                  // v4.2.2: only report an unexpected exit when this process is still
                  // the registered bridge. A process that lost its registration (failed
                  // bind, superseded boot, targeted stop) would otherwise log scary
                  // WARN lines for a bridge that never served traffic.
                  val stillCurrent = synchronized(processLock) { bridgeProcess === proc }
                  if (!intentionalStop && stillCurrent) {
                    appendLog(LogLevel.WARN, "Go bridge exited unexpectedly (code=$exit)")
                    _snapshot.update { current ->
                      if (current.state is EngineState.Running) {
                        current.copy(
                            state =
                                EngineState.Error(
                                    message = "Local bridge stopped unexpectedly (exit $exit)",
                                    details = "Check live logs in Settings and tap Restart.",
                                )
                        )
                      } else {
                        current
                      }
                    }
                  }
                }
              },
              "opencodex-bridge-stdout",
          )
          .apply {
            isDaemon = true
            start()
          }

      if (!waitForBridgeHealth(port, proc, BRIDGE_BOOT_TIMEOUT_MS)) {
        val alive = proc.isAlive
        stopEngine()
        val detail =
            if (alive) "Go bridge did not answer /api/bridge/health within ${BRIDGE_BOOT_TIMEOUT_MS / 1000}s."
            else "Go bridge terminated early (exit=${runCatching { proc.exitValue() }.getOrDefault(-1)})."
        appendLog(LogLevel.ERROR, detail)
        _snapshot.update { it.copy(state = EngineState.Error("Go bridge failed to start", detail)) }
        return false
      }

      appendLog(LogLevel.INFO, "Go bridge live on 127.0.0.1:$port — starting native Bionic OpenCode…")
      _snapshot.update { it.copy(state = EngineState.Starting("Starting native Bionic OpenCode via bridge…")) }

      val ocPort = waitForOpenCodeViaBridge(port, token, proc, OPENCODE_BOOT_TIMEOUT_MS)
      if (ocPort <= 0) {
        val alive = proc.isAlive
        stopEngine()
        val detail =
            if (alive) "Native Bionic OpenCode did not become ready within ${OPENCODE_BOOT_TIMEOUT_MS / 1000}s."
            else "Bridge exited while booting OpenCode."
        appendLog(LogLevel.ERROR, detail)
        _snapshot.update { it.copy(state = EngineState.Error("OpenCode failed to boot", detail)) }
        return false
      }

      val bridgeUrl = "http://127.0.0.1:$port"
      appendLog(LogLevel.INFO, "Bridge ($bridgeUrl) + OpenCode (:$ocPort) ready")
      _snapshot.update {
        it.copy(
            state =
                EngineState.Running(
                    url = bridgeUrl,
                    port = port,
                    proxyPort = ocPort,
                    startedAtMs = System.currentTimeMillis(),
                    authToken = token,
                ),
            bridgeOnly = false,
        )
      }
      true
    } catch (e: Exception) {
      Log.e(TAG, "Failed to start Go bridge", e)
      stopEngine()
      val msg = e.message ?: e.javaClass.simpleName
      appendLog(LogLevel.ERROR, "Start error: $msg")
      _snapshot.update { it.copy(state = EngineState.Error("Failed to start engine", msg)) }
      false
    }
    } // end bootLock — v4.2.2 single-flight boot serialization
  }

  fun stopEngine() {
    val proc: Process?
    val hadEngine: Boolean
    synchronized(processLock) {
      intentionalStop = true
      proc = bridgeProcess
      hadEngine = proc != null || _snapshot.value.state !is EngineState.Stopped
      bridgeProcess = null
      currentAuthToken = ""
    }
    if (proc != null) {
      try {
        proc.destroy()
        if (!proc.waitFor(3, TimeUnit.SECONDS)) {
          proc.destroyForcibly()
        }
      } catch (_: Exception) {
      }
    }
    // v4.2.2: only log/state-change when something was actually running or in a
    // non-stopped state — repeated stop calls from racing supervisors used to
    // stack identical "Local Go bridge & OpenCode stopped." lines in the log.
    if (hadEngine) {
      appendLog(LogLevel.INFO, "Local Go bridge & OpenCode stopped.")
      _snapshot.update { it.copy(state = EngineState.Stopped, bridgeOnly = false) }
    }
    bridgeOnlyMode = false
  }

  fun isEngineAlive(): Boolean = synchronized(processLock) { bridgeProcess?.isAlive == true }

  /**
   * v4.4.0: BYOAK agent-harness runtime — starts ONLY the Go bridge
   * (`libbridge.so serve --autostart=false`, no native OpenCode boot) so the
   * harness endpoints (`/api/bridge/harness/run` and `/api/bridge/harness/models`)
   * answer within a couple of
   * seconds without waiting for the 50s OpenCode engine boot. The harness
   * tool loop, Files and Git panels all work through the bridge; the OpenCode
   * session machinery is simply not up. Shares the single-flight boot lock
   * and process registry with [startEngineBlocking], so the two boot paths
   * can never spawn competing bridges (the v4.2.2 lesson).
   */
  fun startBridgeOnlyBlocking(context: Context): Boolean {
    val app = context.applicationContext
    synchronized(bootLock) {
      synchronized(processLock) {
        if (bridgeProcess?.isAlive == true) {
          // Either a bridge-only runtime (done) or the full engine (its bridge
          // already serves the harness endpoints) — reuse it.
          return true
        }
        intentionalStop = false
      }

      val diag = RuntimeEnvironment.inspect(app)
      if (!diag.isBridgePresent) {
        val msg = "Go bridge binary (libbridge.so) is not bundled in this build."
        appendLog(LogLevel.WARN, msg)
        _snapshot.update { it.copy(state = EngineState.Error("Go bridge not bundled in this build", msg)) }
        return false
      }

      val cfg = RuntimeConfigStore(app).load()
      val activeWs = cfg.activeWorkspacePath.takeIf { File(it).isDirectory } ?: diag.workspaceDir
      _snapshot.update {
        it.copy(
            diagnostics = diag,
            activeWorkspacePath = activeWs,
            remoteServerUrl = cfg.remoteServerUrl,
            state = EngineState.Starting("Starting Go bridge (agent harness runtime)…"),
        )
      }

      return try {
        val env = RuntimeEnvironment.prepareEnvironment(app, proxyPort = 0, config = cfg)
        val prefixDir = RuntimeEnvironment.prefixDir(app)
        val homeDir = RuntimeEnvironment.homeDir(app)
        val workDir = File(activeWs).apply { mkdirs() }
        val token = generateRandomTokenHex(24)
        currentAuthToken = token
        bridgeOnlyMode = true

        // v4.5.3 P0-2/P2-9: same runtime self-heal as the full engine boot —
        // the harness runtime also exposes exec/git used for `pkg install`.
        runCatching {
          TermuxBootstrapManager.ensureRuntimeHooks(app) { msg -> appendLog(LogLevel.INFO, msg) }
        }
            .onFailure { appendLog(LogLevel.WARN, "Relocation hook refresh failed: ${it.message}") }
        runCatching { TermuxBootstrapManager.cleanupStalePtyRuntimeDirs(homeDir) }

        val bridgeBin = RuntimeEnvironment.bridgeBinary(app)
        val command =
            listOf(
                bridgeBin.absolutePath,
                "serve",
                "--port=${BuildConfig.BRIDGE_PORT}",
                "--token=$token",
                "--prefix=${prefixDir.absolutePath}",
                "--home=${homeDir.absolutePath}",
                "--workspace=${workDir.absolutePath}",
                "--autostart=false",
            )

        appendLog(LogLevel.INFO, "Launching Go bridge (agent harness runtime) on 127.0.0.1:${BuildConfig.BRIDGE_PORT}")
        val pb = ProcessBuilder(command).directory(workDir).redirectErrorStream(true)
        pb.environment().clear()
        pb.environment().putAll(env)
        pb.environment()["BRIDGE_AUTH_TOKEN"] = token

        val proc = pb.start()
        synchronized(processLock) { bridgeProcess = proc }

        Thread(
                {
                  try {
                    BufferedReader(InputStreamReader(proc.inputStream, StandardCharsets.UTF_8)).use { reader ->
                      var line: String?
                      while (reader.readLine().also { line = it } != null) {
                        val text = line ?: continue
                        Log.i(TAG, text)
                        val lvl =
                            when {
                              text.contains("ERROR", ignoreCase = true) -> LogLevel.ERROR
                              text.contains("WARN", ignoreCase = true) -> LogLevel.WARN
                              else -> LogLevel.STDOUT
                            }
                        appendLog(lvl, text)
                      }
                    }
                  } catch (_: Exception) {
                  } finally {
                    val exit = runCatching { proc.waitFor() }.getOrDefault(-1)
                    val stillCurrent = synchronized(processLock) { bridgeProcess === proc }
                    if (!intentionalStop && stillCurrent) {
                      appendLog(LogLevel.WARN, "Go bridge exited unexpectedly (code=$exit)")
                      _snapshot.update { it.copy(state = EngineState.Error("Local bridge stopped unexpectedly (exit $exit)", "Tap Restart in Settings.")) }
                    }
                  }
                },
                "opencodex-bridge-stdout-harness",
            )
            .apply {
              isDaemon = true
              start()
            }

        if (!waitForBridgeHealth(BuildConfig.BRIDGE_PORT, proc, BRIDGE_BOOT_TIMEOUT_MS)) {
          stopEngine()
          appendLog(LogLevel.ERROR, "Go bridge (harness runtime) failed to answer health check.")
          _snapshot.update { it.copy(state = EngineState.Error("Go bridge failed to start", "The agent harness runtime could not be started.")) }
          return false
        }

        val bridgeUrl = "http://127.0.0.1:${BuildConfig.BRIDGE_PORT}"
        appendLog(LogLevel.INFO, "Go bridge (agent harness runtime) ready on $bridgeUrl — OpenCode engine not booted (not needed for the harness)")
        _snapshot.update {
          it.copy(
              state =
                  EngineState.Running(
                      url = bridgeUrl,
                      port = BuildConfig.BRIDGE_PORT,
                      proxyPort = 0,
                      startedAtMs = System.currentTimeMillis(),
                      authToken = token,
                  ),
              bridgeOnly = true,
          )
        }
        true
      } catch (e: Exception) {
        Log.e(TAG, "Failed to start bridge-only runtime", e)
        stopEngine()
        val msg = e.message ?: e.javaClass.simpleName
        appendLog(LogLevel.ERROR, "Harness runtime start error: $msg")
        _snapshot.update { it.copy(state = EngineState.Error("Failed to start agent harness runtime", msg)) }
        false
      }
    }
  }

  /**
   * Executes a real shell command inside the relocated Termux `$PREFIX/bin/bash`
   * (where `pkg`, `apt`, `dpkg`, `git`, and `opencode` run natively).
   */
  suspend fun runShellCommand(
      context: Context,
      rawCommand: String,
      workingDirPath: String,
  ): ShellCommandResult =
      withContext(Dispatchers.IO) {
        val startMs = System.currentTimeMillis()
        val app = context.applicationContext
        val cfg = RuntimeConfigStore(app).load()
        val env = RuntimeEnvironment.prepareEnvironment(app, proxyPort = 0, config = cfg)
        val usr = RuntimeEnvironment.prefixDir(app)
        val dir = File(workingDirPath).takeIf { it.isDirectory } ?: RuntimeEnvironment.defaultWorkspaceDir(app)
        val bash = File(usr, "bin/bash").takeIf { it.isFile }
            ?: File(usr, "bin/sh").takeIf { it.isFile }
        val shellCmd =
            if (bash != null) listOf(bash.absolutePath, "-c", rawCommand)
            else listOf("/system/bin/sh", "-c", rawCommand)

        try {
          val pb = ProcessBuilder(shellCmd).directory(dir).redirectErrorStream(true)
          pb.environment().clear()
          pb.environment().putAll(env)
          val proc = pb.start()
          val out = StringBuilder()
          BufferedReader(InputStreamReader(proc.inputStream, StandardCharsets.UTF_8)).use { reader ->
            var line: String?
            while (reader.readLine().also { line = it } != null && out.length < 128_000) {
              out.append(line).append('\n')
            }
          }
          val finished = proc.waitFor(30, TimeUnit.SECONDS)
          val exitCode =
              if (finished) proc.exitValue()
              else {
                proc.destroyForcibly()
                out.append("\n[Timed out after 30s]")
                124
              }
          ShellCommandResult(
              command = rawCommand,
              workingDir = dir.absolutePath,
              output = out.toString().trimEnd().ifEmpty { "(no output)" },
              exitCode = exitCode,
              durationMs = System.currentTimeMillis() - startMs,
              timestampMs = System.currentTimeMillis(),
          )
        } catch (e: Exception) {
          ShellCommandResult(
              command = rawCommand,
              workingDir = dir.absolutePath,
              output = "Execution error: ${e.message ?: e.javaClass.simpleName}",
              exitCode = -1,
              durationMs = System.currentTimeMillis() - startMs,
              timestampMs = System.currentTimeMillis(),
          )
        }
      }

  private fun waitForBridgeHealth(port: Int, proc: Process, timeoutMs: Long): Boolean {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < deadline) {
      if (intentionalStop || !proc.isAlive) return false
      val health = getJson("http://127.0.0.1:$port/api/bridge/health", token = null)
      if (health?.optBoolean("ok", false) == true) return true
      try {
        Thread.sleep(250)
      } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        return false
      }
    }
    return false
  }

  private fun waitForOpenCodeViaBridge(port: Int, token: String, proc: Process, timeoutMs: Long): Int {
    val deadline = System.currentTimeMillis() + timeoutMs
    var triggerAttempted = false
    while (System.currentTimeMillis() < deadline) {
      if (intentionalStop || !proc.isAlive) return 0
      // v4.6.0: /api/bridge/health no longer fingerprints the runtime at all
      // (it returns only the constant {ok:true}); the OpenCode running state
      // and port come from the AUTHENTICATED /api/bridge/status endpoint.
      val status = getJson("http://127.0.0.1:$port/api/bridge/status", token = token)
      val oc = status?.optJSONObject("opencode")
      if (oc?.optBoolean("running", false) == true && oc.optInt("port", 0) > 0) {
        return oc.optInt("port", BuildConfig.OPENCODE_PORT)
      }
      if (!triggerAttempted) {
        triggerAttempted = true
        postEmpty("http://127.0.0.1:$port/api/bridge/opencode/start", token)
      }
      try {
        Thread.sleep(450)
      } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        return 0
      }
    }
    return 0
  }

  private fun getJson(urlStr: String, token: String?): JSONObject? {
    var conn: HttpURLConnection? = null
    return try {
      conn =
          (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 1_000
            readTimeout = 2_000
            useCaches = false
            if (!token.isNullOrBlank()) setRequestProperty("Authorization", "Bearer $token")
          }
      if (conn.responseCode !in 200..299) return null
      val body = conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
      JSONObject(body)
    } catch (_: Exception) {
      null
    } finally {
      conn?.disconnect()
    }
  }

  private fun postEmpty(urlStr: String, token: String): Boolean {
    var conn: HttpURLConnection? = null
    return try {
      conn =
          (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 2_000
            readTimeout = 45_000
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Content-Type", "application/json")
          }
      conn.outputStream.use { it.write("{}".toByteArray(StandardCharsets.UTF_8)) }
      conn.responseCode in 200..299
    } catch (_: Exception) {
      false
    } finally {
      conn?.disconnect()
    }
  }

  private fun generateRandomTokenHex(numBytes: Int): String {
    val bytes = ByteArray(numBytes)
    SecureRandom().nextBytes(bytes)
    return bytes.joinToString("") { "%02x".format(it) }
  }
}
