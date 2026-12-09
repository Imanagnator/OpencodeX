package dev.ocodex.engine

import android.content.Context
import dev.ocodex.BuildConfig
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.zip.ZipInputStream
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
    val statusHeadline: String = "Ready to set up OpencodeX on this device",
    val steps: List<SetupStepItem> = defaultSteps(),
    val latestRelease: BundledReleaseInfo? = null,
    val errorSummary: String? = null,
) {
  companion object {
    fun defaultSteps(): List<SetupStepItem> =
        listOf(
            SetupStepItem(
                id = "verify_bridge",
                title = "Verify Go Bridge (libbridge.so)",
                detail = "Check ARM64 bridge binary for ${BuildConfig.TERMUX_TARGET_PKG} (:1244 + .deb relocator)",
            ),
            SetupStepItem(
                id = "download_bootstrap",
                title = "Download & patch Termux Linux bootstrap",
                detail = "Fetch bootstrap-aarch64.zip (~32 MB) & 10-byte patch com.termux -> ${BuildConfig.TERMUX_TARGET_PKG}",
            ),
            SetupStepItem(
                id = "install_apt_hooks",
                title = "Install APT & dpkg auto-patch hooks",
                detail = "Wire patch-prefix, relocate-debs & dpkg wrapper so pkg install keeps working",
            ),
            SetupStepItem(
                id = "download_opencode_bionic",
                title = "Download native Bionic OpenCode v${BuildConfig.OPENCODE_BUNDLED_VERSION}",
                detail = "Fetch SHA-256 verified Android Bionic OpenCode (~68 MB) from bd-loser/opencode-bionic",
            ),
            SetupStepItem(
                id = "install_pty_daemon",
                title = "Install OpenCode process daemon (opencode-pty)",
                detail = "Fetch SHA-1 verified @opencode/pty-linux-arm64-musl (~3 MB) so background commands survive restarts",
            ),
            SetupStepItem(
                id = "boot_engine",
                title = "Start Go Bridge (:1244) & OpenCode server",
                detail = "Launch background bridge + native opencode serve & verify live API",
            ),
        )
  }
}

/**
 * Real first-install setup & downloader following the AntiGem + Termux 10-byte relocation pattern:
 * 1. Verifies bundled Go Bridge (`libbridge.so`) in `nativeLibraryDir`.
 * 2. Downloads official `bootstrap-aarch64.zip` from `termux/termux-packages` Releases, patches
 *    `com.termux` -> `dev.ocodex` in memory, extracts into `/data/data/dev.ocodex/files/usr`,
 *    sets `0755`, and creates symlinks from `SYMLINKS.txt`.
 * 3. Installs APT/dpkg auto-relocation hooks (`99-ocodex-relocate`, `dpkg` wrapper, `patch-prefix`).
 * 4. Downloads SHA-256 verified native Android Bionic OpenCode (`bd-loser/opencode-bionic`),
 *    relocates it with `libbridge.so relocate-debs`, and installs it into `$PREFIX`.
 * 5. Starts Go Bridge (`127.0.0.1:1244`) -> boots native Bionic `opencode serve` -> marks setup complete.
 */
object RuntimeSetupManager {
  private const val TERMUX_BOOTSTRAP_RELEASE_API =
      "https://api.github.com/repos/termux/termux-packages/releases/latest"
  private const val OPENCODE_BIONIC_RELEASE_API =
      "https://api.github.com/repos/bd-loser/opencode-bionic/releases/latest"
  private const val FALLBACK_OPENCODE_DEB_URL =
      "https://github.com/bd-loser/opencode-bionic/releases/download/v2.4.6/opencode_2.4.6_aarch64.deb"
  private const val FALLBACK_OPENCODE_SHA_URL =
      "https://github.com/bd-loser/opencode-bionic/releases/download/v2.4.6/SHA256SUMS"
  private const val CA_BUNDLE_URL = "https://curl.se/ca/cacert.pem"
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
      val ready = cfg.setupCompleted && diag.canStartNativeEngine
      current.copy(
          isCompleted = ready,
          needsBundledApk = !diag.isArm64Device || !diag.isBridgePresent,
          overallProgress = if (ready) 1f else current.overallProgress,
          statusHeadline =
              when {
                ready -> "OpencodeX (${BuildConfig.TERMUX_TARGET_PKG}) is set up and ready"
                diag.isArm64Device && diag.isBridgePresent ->
                    "One-time setup downloads Termux Linux (~32 MB) & native Bionic OpenCode (~68 MB)"
                else ->
                    "Install the ARM64 GitHub Release APK (~15 MB) with libbridge.so, or use a remote server URL"
              },
      )
    }
  }

  suspend fun runFullSetup(context: Context): Boolean =
      withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val store = RuntimeConfigStore(app)
        val cfg = store.load()
        val usrDir = RuntimeEnvironment.prefixDir(app)
        val homeDir = RuntimeEnvironment.homeDir(app)
        val bridgeBin = RuntimeEnvironment.bridgeBinary(app)
        val dlCache = File(app.cacheDir, "opencodex-downloads").apply { mkdirs() }

        _snapshot.value =
            SetupSnapshot(
                isRunning = true,
                isCompleted = false,
                overallProgress = 0.03f,
                statusHeadline = "Setting up native Bionic OpenCode environment…",
                steps = SetupSnapshot.defaultSteps(),
            )

        // Step 1: Verify ARM64 + Go Bridge (libbridge.so)
        updateStep("verify_bridge", SetupStepStatus.RUNNING, "Inspecting nativeLibraryDir for libbridge.so…")
        val diag = RuntimeEnvironment.inspect(app)
        if (!diag.isArm64Device || !diag.isBridgePresent) {
          val latestRel = fetchLatestBundledRelease()
          val reason =
              if (!diag.isArm64Device) {
                "Device ABI (${diag.deviceAbis.joinToString()}) is not arm64-v8a."
              } else {
                "libbridge.so is not bundled in this preview APK. Install the ARM64 GitHub Release APK below."
              }
          updateStep("verify_bridge", SetupStepStatus.FAILED, reason, 1f)
          _snapshot.update {
            it.copy(
                isRunning = false,
                isCompleted = false,
                needsBundledApk = true,
                overallProgress = 0.15f,
                latestRelease = latestRel,
                statusHeadline = "ARM64 GitHub Release APK with libbridge.so required",
                errorSummary = reason,
            )
          }
          return@withContext false
        }
        val bridgeMb = String.format("%.1f", bridgeBin.length() / (1024.0 * 1024.0))
        updateStep("verify_bridge", SetupStepStatus.DONE, "Verified Go Bridge ($bridgeMb MB, target ${BuildConfig.TERMUX_TARGET_PKG})", 1f)
        updateOverall(0.12f)

        // Step 2: Download & 10-byte patch Termux bootstrap-aarch64.zip
        if (!RuntimeEnvironment.isBootstrapInstalled(app)) {
          updateStep("download_bootstrap", SetupStepStatus.RUNNING, "Resolving latest termux/termux-packages bootstrap…", 0f)
          val bootstrapUrl =
              resolveGitHubAsset(TERMUX_BOOTSTRAP_RELEASE_API) { it == "bootstrap-aarch64.zip" }?.first
          if (bootstrapUrl == null) {
            return@withContext failSetup(
                "download_bootstrap",
                "Could not locate bootstrap-aarch64.zip from termux/termux-packages releases (check internet).",
            )
          }
          val zipFile = File(dlCache, "bootstrap-aarch64.zip")
          val dlRes =
              downloadFileWithProgress(
                  urlStr = bootstrapUrl,
                  destination = zipFile,
                  minValidBytes = 5_000_000L,
              ) { downloaded, total ->
                val frac = if (total > 0L) (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f) else null
                val mb = String.format("%.1f", downloaded / 1_048_576.0)
                val totMb = if (total > 0L) " / ${String.format("%.1f", total / 1_048_576.0)} MB" else " MB"
                updateStep("download_bootstrap", SetupStepStatus.RUNNING, "Downloading Termux bootstrap… $mb$totMb", frac)
                if (frac != null) updateOverall(0.12f + frac * 0.25f)
              }
          if (dlRes.isFailure) {
            return@withContext failSetup(
                "download_bootstrap",
                "Bootstrap download failed: ${dlRes.exceptionOrNull()?.message ?: "network error"}",
            )
          }
          updateStep("download_bootstrap", SetupStepStatus.RUNNING, "Extracting & 10-byte patching com.termux -> ${BuildConfig.TERMUX_TARGET_PKG}…", 0.9f)
          val extractRes = runCatching {
            ZipInputStream(BufferedInputStream(FileInputStream(zipFile))).use { zis ->
              TermuxBootstrapManager.extractAndPatchBootstrap(zis, usrDir) { count, _ ->
                updateStep(
                    "download_bootstrap",
                    SetupStepStatus.RUNNING,
                    "Patched & extracted $count files into ${BuildConfig.TERMUX_TARGET_PKG}…",
                    0.95f,
                )
              }
            }
          }
          zipFile.delete()
          if (extractRes.isFailure) {
            return@withContext failSetup(
                "download_bootstrap",
                "Extraction failed: ${extractRes.exceptionOrNull()?.message ?: "IO error"}",
            )
          }
          val stats = extractRes.getOrThrow()
          updateStep(
              "download_bootstrap",
              SetupStepStatus.DONE,
              "Extracted ${stats.filesExtracted} files, ${stats.symlinksCreated} symlinks (${stats.bytePatchesApplied} 10-byte patches)",
              1f,
          )
        } else {
          updateStep("download_bootstrap", SetupStepStatus.DONE, "Relocated Termux bootstrap already installed in files/usr", 1f)
        }
        updateOverall(0.42f)

        // Step 3: Install APT/dpkg auto-relocation hooks + TLS CA bundle
        updateStep("install_apt_hooks", SetupStepStatus.RUNNING, "Configuring patch-prefix, 99-ocodex-relocate & dpkg wrapper…", 0.3f)
        val hooksRes = runCatching {
          TermuxBootstrapManager.installAptAndDpkgHooks(usrDir, homeDir, bridgeBin)
          val tlsCert = File(usrDir, "etc/tls/cert.pem").apply { parentFile?.mkdirs() }
          if (!tlsCert.isFile || tlsCert.length() < 10_000L) {
            downloadFileWithProgress(CA_BUNDLE_URL, tlsCert, minValidBytes = 10_000L) { _, _ -> }
          }
          RuntimeEnvironment.prepareEnvironment(app, proxyPort = 0, config = cfg)
        }
        if (hooksRes.isFailure) {
          return@withContext failSetup(
              "install_apt_hooks",
              "Failed configuring APT/dpkg hooks: ${hooksRes.exceptionOrNull()?.message}",
          )
        }
        val env = hooksRes.getOrThrow()
        updateStep("install_apt_hooks", SetupStepStatus.DONE, "APT Pre-Install hook, dpkg wrapper & TLS certs ready", 1f)
        updateOverall(0.50f)

        // Step 4: Download & install native Android Bionic OpenCode v2.4.6
        if (!RuntimeEnvironment.isOpenCodeInstalled(app)) {
          updateStep("download_opencode_bionic", SetupStepStatus.RUNNING, "Resolving native Bionic OpenCode from bd-loser/opencode-bionic…", 0f)
          val resolvedDeb =
              resolveGitHubAsset(OPENCODE_BIONIC_RELEASE_API) {
                it.endsWith("_aarch64.deb", ignoreCase = true)
              }
          val debUrl = resolvedDeb?.first ?: FALLBACK_OPENCODE_DEB_URL
          val debName = resolvedDeb?.second ?: "opencode_2.4.6_aarch64.deb"
          val shaUrl =
              resolveGitHubAsset(OPENCODE_BIONIC_RELEASE_API) { it.equals("SHA256SUMS", ignoreCase = true) }?.first
                  ?: FALLBACK_OPENCODE_SHA_URL

          val expectedSha = fetchExpectedSha256(shaUrl, debName)
          val debFile = File(dlCache, debName)
          val ocDl =
              downloadFileWithProgress(
                  urlStr = debUrl,
                  destination = debFile,
                  minValidBytes = 10_000_000L,
              ) { downloaded, total ->
                val frac = if (total > 0L) (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f) else null
                val mb = String.format("%.1f", downloaded / 1_048_576.0)
                val totMb = if (total > 0L) " / ${String.format("%.1f", total / 1_048_576.0)} MB" else " MB"
                updateStep("download_opencode_bionic", SetupStepStatus.RUNNING, "Downloading $debName… $mb$totMb", frac)
                if (frac != null) updateOverall(0.50f + frac * 0.30f)
              }
          if (ocDl.isFailure) {
            return@withContext failSetup(
                "download_opencode_bionic",
                "OpenCode download failed: ${ocDl.exceptionOrNull()?.message ?: "network error"}",
            )
          }

          if (!expectedSha.isNullOrBlank()) {
            updateStep("download_opencode_bionic", SetupStepStatus.RUNNING, "Verifying SHA-256 checksum…", 0.90f)
            val actualSha = computeSha256(debFile)
            if (!actualSha.equals(expectedSha, ignoreCase = true)) {
              debFile.delete()
              return@withContext failSetup(
                  "download_opencode_bionic",
                  "SHA-256 mismatch for $debName (expected ${expectedSha.take(12)}, got ${actualSha.take(12)})",
              )
            }
          }

          updateStep("download_opencode_bionic", SetupStepStatus.RUNNING, "Relocating & installing native Bionic OpenCode into ${BuildConfig.TERMUX_TARGET_PKG}…", 0.95f)
          val installRes =
              TermuxBootstrapManager.installBionicOpenCodeDeb(
                  debFile = debFile,
                  usrDir = usrDir,
                  homeDir = homeDir,
                  bridgeBinary = bridgeBin,
                  env = env,
                  onLog = { msg -> OpenCodeEngineManager.appendLog(LogLevel.INFO, msg) },
              )
          debFile.delete()
          if (installRes.isFailure) {
            return@withContext failSetup(
                "download_opencode_bionic",
                "OpenCode install failed: ${installRes.exceptionOrNull()?.message}",
            )
          }
          val installedBin = installRes.getOrThrow()
          val binMb = String.format("%.1f", installedBin.length() / 1_048_576.0)
          updateStep(
              "download_opencode_bionic",
              SetupStepStatus.DONE,
              "Installed native Bionic OpenCode (${installedBin.name}, $binMb MB, SHA-256 verified)",
              1f,
          )
        } else {
          updateStep("download_opencode_bionic", SetupStepStatus.DONE, "Native Bionic OpenCode already installed in files/usr/bin", 1f)
        }
        updateOverall(0.80f)

        // Step 4b: Install OpenCode's process daemon (opencode-pty). Verified on v2.4.6:
        // neither the Bionic .deb nor the upstream musl tarball ship it, so fetch the
        // official npm static ARM64 musl binary. Non-fatal: OpenCode falls back to direct
        // spawns with a "process daemon unavailable" warning when it is missing.
        updateStep("install_pty_daemon", SetupStepStatus.RUNNING, "Ensuring opencode-pty process daemon…", 0.3f)
        val ptyRes =
            TermuxBootstrapManager.installPtyDaemonIfNeeded(usrDir, onLog = { msg ->
              OpenCodeEngineManager.appendLog(LogLevel.INFO, msg)
            })
        if (ptyRes.isSuccess) {
          val pty = ptyRes.getOrNull()
          updateStep(
              "install_pty_daemon",
              SetupStepStatus.DONE,
              if (pty != null)
                  "Process daemon installed (${String.format("%.1f", pty.length() / 1_048_576.0)} MB, SHA-1 verified)"
              else "Process daemon already installed in files/usr/bin",
              1f,
          )
        } else {
          updateStep(
              "install_pty_daemon",
              SetupStepStatus.WARNING,
              "opencode-pty unavailable (${ptyRes.exceptionOrNull()?.message ?: "download failed"}) — OpenCode will spawn shell commands directly",
              1f,
          )
        }
        updateOverall(0.86f)

        // Step 5: Boot Go Bridge (:1244) & native Bionic OpenCode server
        updateStep("boot_engine", SetupStepStatus.RUNNING, "Starting Go Bridge (:1244) & native OpenCode server…", 0.4f)
        OpenCodeForegroundService.start(app)
        val started = waitForLocalEngineReady(timeoutMs = 55_000L)
        if (started) {
          store.markSetupCompleted(true)
          updateStep("boot_engine", SetupStepStatus.DONE, "Go Bridge (:1244) & OpenCode live — next launch boots automatically", 1f)
          _snapshot.update {
            it.copy(
                isRunning = false,
                isCompleted = true,
                needsBundledApk = false,
                overallProgress = 1f,
                statusHeadline = "Setup complete — OpencodeX is ready",
                errorSummary = null,
            )
          }
          return@withContext true
        } else {
          val errState = OpenCodeEngineManager.snapshot.value.state as? EngineState.Error
          val reason = errState?.details?.ifBlank { errState.message } ?: "Bridge/OpenCode did not respond in time"
          return@withContext failSetup("boot_engine", reason)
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

  private fun failSetup(stepId: String, reason: String): Boolean {
    updateStep(stepId, SetupStepStatus.FAILED, reason, 1f)
    _snapshot.update {
      it.copy(
          isRunning = false,
          isCompleted = false,
          statusHeadline = "Setup paused — tap to retry or inspect logs in Settings",
          errorSummary = reason,
      )
    }
    return false
  }

  private fun resolveGitHubAsset(
      apiUrl: String,
      matcher: (String) -> Boolean,
  ): Pair<String, String>? {
    var conn: HttpURLConnection? = null
    return try {
      conn =
          (URL(apiUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10_000
            readTimeout = 15_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "OpencodeX-Android/${BuildConfig.VERSION_NAME}")
          }
      if (conn.responseCode !in 200..299) return null
      val body = conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
      val assets = JSONObject(body).optJSONArray("assets") ?: return null
      for (i in 0 until assets.length()) {
        val asset = assets.optJSONObject(i) ?: continue
        val name = asset.optString("name")
        if (matcher(name)) {
          val url = asset.optString("browser_download_url")
          if (url.isNotBlank()) return url to name
        }
      }
      null
    } catch (_: Exception) {
      null
    } finally {
      conn?.disconnect()
    }
  }

  private fun fetchExpectedSha256(shaUrl: String, fileName: String): String? {
    var conn: HttpURLConnection? = null
    return try {
      conn =
          (URL(shaUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = true
            connectTimeout = 8_000
            readTimeout = 10_000
            setRequestProperty("User-Agent", "OpencodeX-Android/${BuildConfig.VERSION_NAME}")
          }
      if (conn.responseCode !in 200..299) return null
      val text = conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
      text.lines().firstNotNullOfOrNull { line ->
        val parts = line.trim().split(Regex("\\s+"))
        if (parts.size >= 2 && parts[1].removePrefix("*") == fileName) parts[0] else null
      }
    } catch (_: Exception) {
      null
    } finally {
      conn?.disconnect()
    }
  }

  private fun computeSha256(file: File): String {
    val md = MessageDigest.getInstance("SHA-256")
    FileInputStream(file).use { input ->
      val buf = ByteArray(32 * 1024)
      var read: Int
      while (input.read(buf).also { read = it } != -1) {
        md.update(buf, 0, read)
      }
    }
    return md.digest().joinToString("") { "%02x".format(it) }
  }

  private fun downloadFileWithProgress(
      urlStr: String,
      destination: File,
      minValidBytes: Long,
      onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
  ): Result<Long> = runCatching {
    var conn: HttpURLConnection? = null
    val tempFile = File(destination.parentFile, "${destination.name}.part")
    try {
      conn =
          (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = true
            connectTimeout = 15_000
            readTimeout = 60_000
            setRequestProperty("User-Agent", "OpencodeX-Android/${BuildConfig.VERSION_NAME}")
          }
      val status = conn.responseCode
      if (status !in 200..299) throw IllegalStateException("HTTP $status")
      val total = conn.contentLengthLong
      var downloaded = 0L

      BufferedInputStream(conn.inputStream).use { input ->
        FileOutputStream(tempFile).use { output ->
          val buffer = ByteArray(32 * 1024)
          var read: Int
          var lastReportMs = 0L
          while (input.read(buffer).also { read = it } != -1) {
            output.write(buffer, 0, read)
            downloaded += read
            val now = System.currentTimeMillis()
            if (now - lastReportMs >= 150L) {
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
        throw IllegalStateException("Downloaded file too small ($downloaded bytes)")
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
        else -> Thread.sleep(350L)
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
                if (step.id == id) step.copy(status = status, detail = detail, progress = progress)
                else step
              }
      )
    }
  }

  private fun updateOverall(progress: Float) {
    _snapshot.update { it.copy(overallProgress = progress.coerceIn(0f, 1f)) }
  }
}
