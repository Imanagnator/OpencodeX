package com.example.engine

import android.content.Context
import android.util.Log
import com.example.BuildConfig
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/**
 * Manages the lifecycle of the bundled ARM64 native `opencode serve` process,
 * health monitoring, live log streaming, and on-device shell execution.
 */
object OpenCodeEngineManager {
  private const val TAG = "OpencodeXEngine"
  private const val MAX_LOG_ENTRIES = 500
  private const val HEALTH_TIMEOUT_MS = 45_000L

  private val processLock = Any()
  private var engineProcess: Process? = null
  @Volatile private var intentionalStop = false

  private val _snapshot = MutableStateFlow(EngineSnapshot())
  val snapshot: StateFlow<EngineSnapshot> = _snapshot.asStateFlow()

  fun refreshDiagnostics(context: Context) {
    val diag = RuntimeEnvironment.inspect(context)
    val cfg = RuntimeConfigStore(context).load()
    val activeWs =
        cfg.activeWorkspacePath.ifBlank { diag.workspaceDir }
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
      val next = (current.logs + EngineLogEntry(System.currentTimeMillis(), level, clean))
      val trimmed = if (next.size > MAX_LOG_ENTRIES) next.takeLast(MAX_LOG_ENTRIES) else next
      current.copy(logs = trimmed)
    }
  }

  fun clearLogs() {
    _snapshot.update { it.copy(logs = emptyList()) }
  }

  /**
   * Starts the local `opencode serve` daemon on 127.0.0.1:[port].
   * Must be called from a background thread (typically [OpenCodeForegroundService]).
   */
  fun startEngineBlocking(context: Context, port: Int = BuildConfig.OPENCODE_PORT): Boolean {
    val app = context.applicationContext
    synchronized(processLock) {
      if (engineProcess?.isAlive == true && _snapshot.value.state is EngineState.Running) {
        return true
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
          state = EngineState.Starting("Checking native ARM64 binaries..."),
      )
    }

    if (!diag.isArm64Device) {
      val msg =
          "Unsupported CPU ABI (${diag.deviceAbis.joinToString()}). Native OpenCode engine requires arm64-v8a."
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

    if (diag.missingRequiredBinaries.isNotEmpty()) {
      val missing = diag.missingRequiredBinaries.joinToString(", ")
      val msg =
          "Bundled native binaries not found in APK ($missing). Build via GitHub Actions to bundle the ~260 MB ARM64 OpenCode runtime."
      appendLog(LogLevel.WARN, msg)
      _snapshot.update {
        it.copy(
            state =
                EngineState.Error(
                    message = "Native runtime binaries not bundled in this build",
                    details = msg,
                )
        )
      }
      return false
    }

    return try {
      _snapshot.update { it.copy(state = EngineState.Starting("Starting loopback DNS proxy...")) }
      val proxyPort = LocalNetworkProxy.start()
      appendLog(LogLevel.INFO, "Loopback DNS proxy ready on 127.0.0.1:$proxyPort")

      _snapshot.update { it.copy(state = EngineState.Starting("Preparing Linux userspace & CA certs...")) }
      val env = RuntimeEnvironment.prepareEnvironment(app, proxyPort, cfg)
      val nd = RuntimeEnvironment.nativeLibDir(app)
      val musl = File(nd, RuntimeEnvironment.BIN_LD_MUSL)
      val opencodeBin = File(nd, RuntimeEnvironment.BIN_OPENCODE)
      val muslLibPath = env["OPENCODEX_MUSL_LIB_PATH"] ?: nd.absolutePath
      val workDir = File(activeWs).apply { mkdirs() }

      val command =
          listOf(
              musl.absolutePath,
              "--library-path",
              muslLibPath,
              opencodeBin.absolutePath,
              "serve",
              "--hostname",
              "127.0.0.1",
              "--port",
              port.toString(),
              "--print-logs",
              "--log-level",
              "INFO",
          )

      appendLog(LogLevel.INFO, "Launching OpenCode v${diag.bundledOpenCodeVersion} on 127.0.0.1:$port")
      _snapshot.update { it.copy(state = EngineState.Starting("Booting opencode serve on port $port...")) }

      val pb =
          ProcessBuilder(command)
              .directory(workDir)
              .redirectErrorStream(true)
      pb.environment().clear()
      pb.environment().putAll(env)

      val proc = pb.start()
      synchronized(processLock) { engineProcess = proc }

      Thread(
              {
                try {
                  BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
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
                  if (!intentionalStop) {
                    appendLog(LogLevel.WARN, "OpenCode process exited unexpectedly (code=$exit)")
                    _snapshot.update { current ->
                      if (current.state is EngineState.Running) {
                        current.copy(
                            state =
                                EngineState.Error(
                                    message = "Engine stopped unexpectedly (exit $exit)",
                                    details = "Check the live logs in the Engine tab and tap Restart.",
                                )
                        )
                      } else {
                        current
                      }
                    }
                  }
                }
              },
              "opencodex-engine-stdout",
          )
          .apply {
            isDaemon = true
            start()
          }

      val healthy = waitForServerReady(port, proc, HEALTH_TIMEOUT_MS)
      if (!healthy) {
        val alive = proc.isAlive
        stopEngine()
        val detail =
            if (alive) {
              "Server did not respond on http://127.0.0.1:$port within ${HEALTH_TIMEOUT_MS / 1000}s."
            } else {
              "Process terminated before becoming healthy (exit=${runCatching { proc.exitValue() }.getOrDefault(-1)})."
            }
        appendLog(LogLevel.ERROR, detail)
        _snapshot.update {
          it.copy(state = EngineState.Error("OpenCode engine failed to boot", detail))
        }
        return false
      }

      val url = "http://127.0.0.1:$port"
      appendLog(LogLevel.INFO, "OpenCode server healthy and listening at $url")
      _snapshot.update {
        it.copy(
            state =
                EngineState.Running(
                    url = url,
                    port = port,
                    proxyPort = proxyPort,
                    startedAtMs = System.currentTimeMillis(),
                )
        )
      }
      true
    } catch (e: Exception) {
      Log.e(TAG, "Failed to start OpenCode engine", e)
      stopEngine()
      val msg = e.message ?: e.javaClass.simpleName
      appendLog(LogLevel.ERROR, "Start error: $msg")
      _snapshot.update {
        it.copy(state = EngineState.Error("Failed to start engine", msg))
      }
      false
    }
  }

  fun stopEngine() {
    val proc: Process?
    synchronized(processLock) {
      intentionalStop = true
      proc = engineProcess
      engineProcess = null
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
    LocalNetworkProxy.stop()
    appendLog(LogLevel.INFO, "OpenCode engine stopped.")
    _snapshot.update { it.copy(state = EngineState.Stopped) }
  }

  fun isEngineAlive(): Boolean = synchronized(processLock) { engineProcess?.isAlive == true }

  /**
   * Executes a real shell command on-device inside the workspace directory using
   * the bundled BusyBox shell (`libbusybox.so`) or Android `/system/bin/sh`.
   * Automatically defines `git` and `opencode` shell wrappers invoking `libld_musl.so`.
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
        val proxyPort = LocalNetworkProxy.port()
        val env = RuntimeEnvironment.prepareEnvironment(app, proxyPort, cfg)
        val nd = RuntimeEnvironment.nativeLibDir(app)
        val musl = File(nd, RuntimeEnvironment.BIN_LD_MUSL)
        val gitBin = File(nd, RuntimeEnvironment.BIN_GIT)
        val ocBin = File(nd, RuntimeEnvironment.BIN_OPENCODE)
        val busybox = File(nd, RuntimeEnvironment.BIN_BUSYBOX)
        val muslLibPath = env["OPENCODEX_MUSL_LIB_PATH"] ?: nd.absolutePath

        val dir = File(workingDirPath).takeIf { it.isDirectory } ?: RuntimeEnvironment.defaultWorkspaceDir(app)

        val preamble = buildString {
          if (musl.isFile && gitBin.isFile) {
            append(
                "git() { '${musl.absolutePath}' --library-path '$muslLibPath' '${gitBin.absolutePath}' \"\$@\"; }; "
            )
          }
          if (musl.isFile && ocBin.isFile) {
            append(
                "opencode() { '${musl.absolutePath}' --library-path '$muslLibPath' '${ocBin.absolutePath}' \"\$@\"; }; "
            )
          }
        }

        val shellCmd =
            if (busybox.isFile) {
              listOf(busybox.absolutePath, "sh", "-c", preamble + rawCommand)
            } else {
              listOf("/system/bin/sh", "-c", preamble + rawCommand)
            }

        try {
          val pb =
              ProcessBuilder(shellCmd)
                  .directory(dir)
                  .redirectErrorStream(true)
          pb.environment().clear()
          pb.environment().putAll(env)

          val proc = pb.start()
          val out = StringBuilder()
          BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
            var line: String?
            while (reader.readLine().also { line = it } != null && out.length < 128_000) {
              out.append(line).append('\n')
            }
          }
          val finished = proc.waitFor(30, TimeUnit.SECONDS)
          val exitCode =
              if (finished) {
                proc.exitValue()
              } else {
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

  private fun waitForServerReady(port: Int, proc: Process, timeoutMs: Long): Boolean {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < deadline) {
      if (intentionalStop || !proc.isAlive) return false
      if (probeEndpoint("http://127.0.0.1:$port/api/info") ||
          probeEndpoint("http://127.0.0.1:$port/global/health") ||
          probeEndpoint("http://127.0.0.1:$port/")) {
        return true
      }
      try {
        Thread.sleep(350)
      } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        return false
      }
    }
    return false
  }

  private fun probeEndpoint(urlStr: String): Boolean {
    var conn: HttpURLConnection? = null
    return try {
      conn =
          (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 800
            readTimeout = 1_200
            useCaches = false
            requestMethod = "GET"
          }
      val code = conn.responseCode
      code in 200..499
    } catch (_: Exception) {
      false
    } finally {
      conn?.disconnect()
    }
  }
}
