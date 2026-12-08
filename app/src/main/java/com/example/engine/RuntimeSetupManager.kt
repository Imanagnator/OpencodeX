package com.example.engine

import android.content.Context
import com.example.BuildConfig
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import org.json.JSONObject

enum class SetupStepStatus {
  PENDING,
  RUNNING,
  DONE,
  WARNING,
  FAILED,
}

data class SetupStepItem(
    val id: String,
    val title: String,
    val detail: String,
    val status: SetupStepStatus = SetupStepStatus.PENDING,
    val progress: Float? = null,
)

data class BundledReleaseInfo(
    val tagName: String,
    val assetName: String,
    val downloadUrl: String,
    val releasePageUrl: String,
    val sizeBytes: Long,
)

data class SetupSnapshot(
    val isRunning: Boolean = false,
    val isCompleted: Boolean = false,
    val needsBundledApk: Boolean = false,
    val overallProgress: Float = 0f,
    val statusHeadline: String = "Ready to set up OpenCode on this device",
    val steps: List<SetupStepItem> = defaultSteps(),
    val latestRelease: BundledReleaseInfo? = null,
    val errorSummary: String? = null,
) {
  companion object {
    fun defaultSteps(): List<SetupStepItem> =
        listOf(
            SetupStepItem(
                id = "verify_binaries",
                title = "Check bundled ARM64 OpenCode engine",
                detail = "Verify OpenCode v${BuildConfig.OPENCODE_BUNDLED_VERSION}, musl loader, git, ripgrep, and BusyBox",
            ),
            SetupStepItem(
                id = "download_ca_certs",
                title = "Download TLS root certificates",
                detail = "Fetch fresh Mozilla CA bundle (cacert.pem) for secure HTTPS & git calls",
            ),
            SetupStepItem(
                id = "download_model_catalog",
                title = "Download OpenCode model registry",
                detail = "Sync latest free & provider model definitions from models.dev",
            ),
            SetupStepItem(
                id = "provision_userspace",
                title = "Configure private Linux workspace",
                detail = "Create library links, git config, opencode.json, and workspace folder",
            ),
            SetupStepItem(
                id = "boot_engine",
                title = "Start local OpenCode server",
                detail = "Boot 127.0.0.1:${BuildConfig.OPENCODE_PORT} and verify live API readiness",
            ),
        )
  }
}

/**
 * Real first-install setup and asset download orchestrator.
 * Downloads fresh CA root certificates and OpenCode's models.dev catalog with live progress,
 * prepares the app-private Linux environment, verifies the bundled ARM64 native engine,
 * and queries GitHub Releases if the user is running an unbundled preview APK.
 */
object RuntimeSetupManager {
  private const val CA_BUNDLE_URL = "https://curl.se/ca/cacert.pem"
  private const val MODELS_CATALOG_URL = "https://models.dev/api.json"
  private const val GITHUB_LATEST_RELEASE_API =
      "https://api.github.com/repos/Imanagnator/OpencodeX/releases/latest"

  private val _snapshot = MutableStateFlow(SetupSnapshot())
  val snapshot: StateFlow<SetupSnapshot> = _snapshot.asStateFlow()

  fun syncInitialState(context: Context) {
    val store = RuntimeConfigStore(context)
    val cfg = store.load()
    val diag = RuntimeEnvironment.inspect(context)
    _snapshot.update { current ->
      if (current.isRunning) return@update current
      current.copy(
          isCompleted = cfg.setupCompleted && diag.canStartNativeEngine,
          needsBundledApk = !diag.canStartNativeEngine,
          overallProgress = if (cfg.setupCompleted && diag.canStartNativeEngine) 1f else current.overallProgress,
          statusHeadline =
              when {
                cfg.setupCompleted && diag.canStartNativeEngine ->
                    "OpenCode v${diag.bundledOpenCodeVersion} is set up and ready"
                diag.canStartNativeEngine ->
                    "First-time setup downloads certificates, model catalog & prepares your workspace"
                else ->
                    "This preview build has no bundled ARM64 engine — download the full APK or connect remotely"
              },
      )
    }
  }

  suspend fun runFullSetup(context: Context): Boolean =
      withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val store = RuntimeConfigStore(app)
        val cfg = store.load()

        _snapshot.value =
            SetupSnapshot(
                isRunning = true,
                isCompleted = false,
                overallProgress = 0.04f,
                statusHeadline = "Setting up OpenCode environment…",
                steps = SetupSnapshot.defaultSteps(),
            )

        // Step 1: Verify bundled ARM64 native binaries
        updateStep("verify_binaries", SetupStepStatus.RUNNING, "Inspecting native ARM64 binaries…")
        val diag = RuntimeEnvironment.inspect(app)
        var latestRelease: BundledReleaseInfo? = null
        val binariesReady = diag.canStartNativeEngine
        if (binariesReady) {
          val totalMb = String.format("%.1f", diag.totalBundledBytes / (1024.0 * 1024.0))
          updateStep(
              id = "verify_binaries",
              status = SetupStepStatus.DONE,
              detail = "Verified OpenCode v${diag.bundledOpenCodeVersion} + tools ($totalMb MB bundled in APK)",
              progress = 1f,
          )
        } else {
          val missing = diag.missingRequiredBinaries.joinToString(", ").ifBlank { "arm64-v8a CPU required" }
          latestRelease = fetchLatestBundledRelease()
          val relHint =
              if (latestRelease != null) {
                val mb = String.format("%.1f", latestRelease.sizeBytes / (1024.0 * 1024.0))
                "Not bundled in this APK ($missing). Full ${latestRelease.tagName} ARM64 APK ($mb MB) is available below."
              } else {
                "Not bundled in this APK ($missing). Install the full bundled ARM64 APK from GitHub Releases."
              }
          updateStep(
              id = "verify_binaries",
              status = SetupStepStatus.WARNING,
              detail = relHint,
              progress = 1f,
          )
        }
        updateOverall(0.20f, latestRelease = latestRelease, needsBundledApk = !binariesReady)

        // Step 2: Download fresh Mozilla CA certificates bundle (real HTTPS download)
        val home = RuntimeEnvironment.homeDir(app)
        val etcDir = File(home, ".oc-etc").apply { mkdirs() }
        val caFile = File(etcDir, "cacert.pem")
        updateStep("download_ca_certs", SetupStepStatus.RUNNING, "Connecting to curl.se/ca/cacert.pem…", 0f)
        val caResult =
            downloadFileWithProgress(
                urlStr = CA_BUNDLE_URL,
                destination = caFile,
                minValidBytes = 10_000L,
                validator = { bytes ->
                  String(bytes, 0, minOf(bytes.size, 4096), StandardCharsets.UTF_8)
                      .contains("BEGIN CERTIFICATE")
                },
            ) { downloaded, total ->
              val frac = if (total > 0L) (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f) else null
              val kb = downloaded / 1024
              val label =
                  if (total > 0L) "Downloading CA certs… $kb / ${total / 1024} KB"
                  else "Downloading CA certs… $kb KB"
              updateStep("download_ca_certs", SetupStepStatus.RUNNING, label, frac)
            }
        if (caResult.isSuccess) {
          val kb = caResult.getOrDefault(0L) / 1024
          updateStep("download_ca_certs", SetupStepStatus.DONE, "Downloaded fresh Mozilla CA bundle ($kb KB)", 1f)
        } else {
          updateStep(
              "download_ca_certs",
              SetupStepStatus.WARNING,
              "Offline or unreachable — using bundled/system Android CA certificates",
              1f,
          )
        }
        updateOverall(0.45f)

        // Step 3: Download live OpenCode models.dev registry (real HTTPS download)
        val cacheDir = File(home, ".cache/opencode").apply { mkdirs() }
        val modelsFile = File(cacheDir, "models.json")
        updateStep("download_model_catalog", SetupStepStatus.RUNNING, "Connecting to models.dev/api.json…", 0f)
        val modelsResult =
            downloadFileWithProgress(
                urlStr = MODELS_CATALOG_URL,
                destination = modelsFile,
                minValidBytes = 2_000L,
                validator = { bytes ->
                  val head = String(bytes, 0, minOf(bytes.size, 64), StandardCharsets.UTF_8).trimStart()
                  head.startsWith("{")
                },
            ) { downloaded, total ->
              val frac = if (total > 0L) (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f) else null
              val kb = downloaded / 1024
              val label =
                  if (total > 0L) "Downloading model registry… $kb / ${total / 1024} KB"
                  else "Downloading model registry… $kb KB"
              updateStep("download_model_catalog", SetupStepStatus.RUNNING, label, frac)
            }
        if (modelsResult.isSuccess) {
          val kb = modelsResult.getOrDefault(0L) / 1024
          updateStep(
              "download_model_catalog",
              SetupStepStatus.DONE,
              "Cached OpenCode model catalog ($kb KB — free & provider models ready)",
              1f,
          )
        } else {
          updateStep(
              "download_model_catalog",
              SetupStepStatus.WARNING,
              "Could not pre-fetch models.dev (${modelsResult.exceptionOrNull()?.message ?: "offline"}); OpenCode will retry on start",
              1f,
          )
        }
        updateOverall(0.70f)

        // Step 4: Provision Linux userspace, SELinux symlinks, and private workspace
        updateStep("provision_userspace", SetupStepStatus.RUNNING, "Creating symlinks, config & private workspace…")
        val envPrep = runCatching {
          RuntimeEnvironment.prepareEnvironment(app, LocalNetworkProxy.port(), cfg)
        }
        if (envPrep.isSuccess) {
          val wsPath = cfg.activeWorkspacePath.ifBlank { diag.workspaceDir }
          updateStep(
              "provision_userspace",
              SetupStepStatus.DONE,
              "Workspace ready at ${File(wsPath).name} (symlinks, git & opencode.json configured)",
              1f,
          )
        } else {
          val err = envPrep.exceptionOrNull()?.message ?: "Failed to prepare workspace"
          updateStep("provision_userspace", SetupStepStatus.FAILED, err, 1f)
          _snapshot.update {
            it.copy(
                isRunning = false,
                isCompleted = false,
                errorSummary = err,
                statusHeadline = "Setup failed while preparing workspace",
            )
          }
          return@withContext false
        }
        updateOverall(0.85f)

        // Step 5: Start local OpenCode engine (if binaries are bundled)
        if (binariesReady) {
          updateStep("boot_engine", SetupStepStatus.RUNNING, "Starting local OpenCode v${diag.bundledOpenCodeVersion} server…")
          OpenCodeForegroundService.start(app)
          val started = waitForLocalEngineReady(timeoutMs = 35_000L)
          if (started) {
            store.markSetupCompleted(true)
            updateStep(
                "boot_engine",
                SetupStepStatus.DONE,
                "OpenCode server live at 127.0.0.1:${BuildConfig.OPENCODE_PORT}",
                1f,
            )
            _snapshot.update {
              it.copy(
                  isRunning = false,
                  isCompleted = true,
                  needsBundledApk = false,
                  overallProgress = 1f,
                  statusHeadline = "Setup complete — next time OpencodeX starts automatically",
                  errorSummary = null,
              )
            }
            return@withContext true
          } else {
            val errState = OpenCodeEngineManager.snapshot.value.state as? EngineState.Error
            val reason = errState?.details?.ifBlank { errState.message } ?: "Engine did not respond in time"
            updateStep("boot_engine", SetupStepStatus.FAILED, reason, 1f)
            _snapshot.update {
              it.copy(
                  isRunning = false,
                  isCompleted = false,
                  overallProgress = 0.90f,
                  statusHeadline = "Engine failed to start — check live logs in Settings",
                  errorSummary = reason,
              )
            }
            return@withContext false
          }
        } else {
          // Environment + certs + model catalog downloaded, but full bundled ARM64 APK is needed for on-device execution
          val hasRemote = cfg.remoteServerUrl.isNotBlank()
          updateStep(
              "boot_engine",
              if (hasRemote) SetupStepStatus.DONE else SetupStepStatus.WARNING,
              if (hasRemote) {
                "Using configured remote server (${cfg.remoteServerUrl})"
              } else {
                "Android requires native binaries bundled inside the APK. Download the full ARM64 APK below."
              },
              1f,
          )
          if (hasRemote) store.markSetupCompleted(true)
          _snapshot.update {
            it.copy(
                isRunning = false,
                isCompleted = hasRemote,
                needsBundledApk = !hasRemote,
                overallProgress = 1f,
                latestRelease = latestRelease,
                statusHeadline =
                    if (hasRemote) "Setup complete for remote OpenCode server"
                    else "Certificates & catalog downloaded — install full ARM64 APK to run locally",
                errorSummary = null,
            )
          }
          return@withContext hasRemote
        }
      }

  suspend fun fetchLatestBundledRelease(): BundledReleaseInfo? =
      withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
          conn =
              (URL(GITHUB_LATEST_RELEASE_API).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8_000
                readTimeout = 12_000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "OpencodeX-Android")
              }
          if (conn.responseCode !in 200..299) return@withContext null
          val body = conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
          val root = JSONObject(body)
          val tag = root.optString("tag_name").ifBlank { return@withContext null }
          val htmlUrl = root.optString("html_url", "https://github.com/Imanagnator/OpencodeX/releases")
          val assets = root.optJSONArray("assets") ?: return@withContext null
          for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            val name = asset.optString("name")
            if (name.endsWith(".apk", ignoreCase = true)) {
              return@withContext BundledReleaseInfo(
                  tagName = tag,
                  assetName = name,
                  downloadUrl = asset.optString("browser_download_url", htmlUrl),
                  releasePageUrl = htmlUrl,
                  sizeBytes = asset.optLong("size", 0L),
              )
            }
          }
          null
        } catch (_: Exception) {
          null
        } finally {
          conn?.disconnect()
        }
      }

  private fun downloadFileWithProgress(
      urlStr: String,
      destination: File,
      minValidBytes: Long,
      validator: (ByteArray) -> Boolean,
      onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
  ): Result<Long> = runCatching {
    var conn: HttpURLConnection? = null
    val tempFile = File(destination.parentFile, "${destination.name}.part")
    try {
      conn =
          (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = true
            connectTimeout = 10_000
            readTimeout = 25_000
            setRequestProperty("User-Agent", "OpencodeX-Android/${BuildConfig.VERSION_NAME}")
          }
      val status = conn.responseCode
      if (status !in 200..299) {
        throw IllegalStateException("HTTP $status")
      }
      val total = conn.contentLengthLong
      var downloaded = 0L
      val headerSample = ByteArray(4096)
      var sampleFilled = 0

      BufferedInputStream(conn.inputStream).use { input ->
        FileOutputStream(tempFile).use { output ->
          val buffer = ByteArray(16 * 1024)
          var read: Int
          var lastReportMs = 0L
          while (input.read(buffer).also { read = it } != -1) {
            output.write(buffer, 0, read)
            if (sampleFilled < headerSample.size) {
              val copyLen = minOf(read, headerSample.size - sampleFilled)
              System.arraycopy(buffer, 0, headerSample, sampleFilled, copyLen)
              sampleFilled += copyLen
            }
            downloaded += read
            val now = System.currentTimeMillis()
            if (now - lastReportMs >= 120L) {
              lastReportMs = now
              onProgress(downloaded, total)
            }
          }
          output.flush()
        }
      }
      onProgress(downloaded, total)
      if (downloaded < minValidBytes) {
        tempFile.delete()
        throw IllegalStateException("Downloaded payload too small ($downloaded bytes)")
      }
      if (!validator(headerSample.copyOf(sampleFilled))) {
        tempFile.delete()
        throw IllegalStateException("Downloaded payload failed format check")
      }
      if (destination.exists()) destination.delete()
      if (!tempFile.renameTo(destination)) {
        tempFile.copyTo(destination, overwrite = true)
        tempFile.delete()
      }
      downloaded
    } catch (e: Exception) {
      tempFile.delete()
      throw e
    } finally {
      conn?.disconnect()
    }
  }

  private fun waitForLocalEngineReady(timeoutMs: Long): Boolean {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < deadline) {
      when (OpenCodeEngineManager.snapshot.value.state) {
        is EngineState.Running -> return true
        is EngineState.Error -> return false
        else -> Thread.sleep(300L)
      }
    }
    return OpenCodeEngineManager.snapshot.value.state is EngineState.Running
  }

  private fun updateStep(
      id: String,
      status: SetupStepStatus,
      detail: String,
      progress: Float? = null,
  ) {
    _snapshot.update { current ->
      current.copy(
          steps =
              current.steps.map { step ->
                if (step.id == id) {
                  step.copy(status = status, detail = detail, progress = progress)
                } else {
                  step
                }
              }
      )
    }
  }

  private fun updateOverall(
      progress: Float,
      latestRelease: BundledReleaseInfo? = _snapshot.value.latestRelease,
      needsBundledApk: Boolean = _snapshot.value.needsBundledApk,
  ) {
    _snapshot.update {
      it.copy(
          overallProgress = progress,
          latestRelease = latestRelease,
          needsBundledApk = needsBundledApk,
      )
    }
  }
}
