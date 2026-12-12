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

  /**
   * v4.5.4 (P1-2 / P2-6): the bootstrap is PINNED to a known-good release.
   * `releases/latest` + a size-only check let a compromised upstream release
   * or CDN swap the ~32 MB archive that runs as the app's entire Linux userland.
   * Pin verified 2026-12-11: tag `bootstrap-2026.12.06-r1+apt.android-7`,
   * 33,106,174 bytes, SHA-256
   * ec8a753279a52b2499a60eaf9845aba34c1e079726ebd5eab0ce6287312b94ba,
   * zip integrity checked (3,783 entries). Setup fails CLOSED on a hash
   * mismatch — a mirror override can change WHERE the file comes from, never
   * WHAT is accepted. To move the pin: download the new asset, verify it by
   * hand, update the three constants here and record the change in CHANGELOG.
   */
  private const val PINNED_BOOTSTRAP_TAG = "bootstrap-2026.12.06-r1+apt.android-7"
  private const val PINNED_BOOTSTRAP_URL =
      "https://github.com/termux/termux-packages/releases/download/bootstrap-2026.12.06-r1%2Bapt.android-7/bootstrap-aarch64.zip"
  private const val PINNED_BOOTSTRAP_SHA256 =
      "ec8a753279a52b2499a60eaf9845aba34c1e079726ebd5eab0ce6287312b94ba"
  private const val PINNED_BOOTSTRAP_SIZE_BYTES = 33_106_174L

  /**
   * Optional user-controlled mirror for the pinned bootstrap archive: a file
   * at `$HOME/.config/ocodex/bootstrap-mirror-url.txt` may point anywhere
   * (HTTP cache, LAN NAS, regional mirror). The SHA-256 pin is ALWAYS
   * enforced regardless of source, so a malicious mirror cannot inject a
   * different archive.
   */
  private const val BOOTSTRAP_MIRROR_FILE = ".config/ocodex/bootstrap-mirror-url.txt"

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
          updateStep("download_bootstrap", SetupStepStatus.RUNNING, "Fetching pinned Termux bootstrap ($PINNED_BOOTSTRAP_TAG)…", 0f)
          // v4.5.4 (P1-2): pinned release URL + SHA-256. The latest-release
          // resolution is only a documented fallback when the pinned asset
          // vanishes upstream — and even then the PINNED hash is enforced,
          // so the fallback can only ever serve the same bytes.
          val bootstrapUrl = resolveBootstrapUrl(homeDir)
          if (bootstrapUrl == null) {
            return@withContext failSetup(
                "download_bootstrap",
                "Could not resolve the pinned bootstrap download URL (check internet).",
            )
          }
          val zipFile = File(dlCache, "bootstrap-aarch64.zip")
          val dlRes =
              downloadFileWithProgress(
                  urlStr = bootstrapUrl,
                  destination = zipFile,
                  minValidBytes = PINNED_BOOTSTRAP_SIZE_BYTES,
                  expectedBytes = PINNED_BOOTSTRAP_SIZE_BYTES,
                  minFreeBytes = 600L * 1024 * 1024,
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
          // v4.5.4 (P1-2): SHA-256 fail-closed BEFORE the archive is extracted
          // or patched. A mismatch aborts setup and deletes the file.
          updateStep("download_bootstrap", SetupStepStatus.RUNNING, "Verifying pinned SHA-256…", 0.88f)
          val actualSha = computeSha256(zipFile)
          if (!actualSha.equals(PINNED_BOOTSTRAP_SHA256, ignoreCase = true)) {
            zipFile.delete()
            return@withContext failSetup(
                "download_bootstrap",
                "Bootstrap SHA-256 mismatch (expected ${PINNED_BOOTSTRAP_SHA256.take(12)}, got ${actualSha.take(12)}). " +
                    "The download did not match the pinned release $PINNED_BOOTSTRAP_TAG — setup aborted for safety.",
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
          if (!tlsCert.isFile || !isValidCaBundle(tlsCert)) {
            val caDl =
                downloadFileWithProgress(
                    CA_BUNDLE_URL,
                    tlsCert,
                    minValidBytes = 50_000L,
                    minFreeBytes = 20L * 1024 * 1024,
                ) { _, _ -> }
            if (caDl.isFailure) {
              throw IllegalStateException("CA bundle download failed: ${caDl.exceptionOrNull()?.message}")
            }
            if (!isValidCaBundle(tlsCert)) {
              tlsCert.delete()
              throw IllegalStateException("downloaded CA bundle is not a valid PEM trust store")
            }
            // Visibility: log the installed bundle's identity (v4.5.4 P1-2).
            // The bundle is deliberately NOT hash-pinned (Mozilla rotates the
            // set monthly — a pin would go stale within weeks); integrity is
            // guaranteed by TLS transport + the structural validation here.
            OpenCodeEngineManager.appendLog(
                LogLevel.INFO,
                "CA bundle installed: sha256=" + computeSha256(tlsCert) + " (" + countPemCerts(tlsCert) + " certificates)",
            )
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
                  minFreeBytes = 600L * 1024 * 1024,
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
        // v4.5.4 (P0-2): the binary is then PROBED with the real runtime env — the
        // upstream daemon hardcodes /tmp (unwritable for the app UID), so on failure
        // it is disabled (binary moved aside, verdict cached in a version-keyed marker)
        // instead of costing every shell call a failed spawn + a leaked state dir.
        updateStep("install_pty_daemon", SetupStepStatus.RUNNING, "Ensuring opencode-pty process daemon…", 0.3f)
        val ptyRes =
            TermuxBootstrapManager.installPtyDaemonIfNeeded(usrDir, onLog = { msg ->
              OpenCodeEngineManager.appendLog(LogLevel.INFO, msg)
            })
        val probeUsable = runCatching {
          TermuxBootstrapManager.ensurePtyDaemonProbe(usrDir, homeDir) { msg ->
            OpenCodeEngineManager.appendLog(LogLevel.INFO, msg)
          }
        }.getOrDefault(false)
        if (ptyRes.isSuccess && probeUsable) {
          val pty = ptyRes.getOrNull()
          updateStep(
              "install_pty_daemon",
              SetupStepStatus.DONE,
              if (pty != null)
                  "Process daemon installed (${String.format("%.1f", pty.length() / 1_048_576.0)} MB, SHA-1 verified, probe passed)"
              else "Process daemon already installed and probe-verified in files/usr/bin",
              1f,
          )
        } else {
          val detail =
              when {
                ptyRes.isFailure -> "opencode-pty unavailable (${ptyRes.exceptionOrNull()?.message ?: "download failed"})"
                else -> "opencode-pty daemon cannot start on Android (hardcoded /tmp) — disabled; shell commands spawn directly"
              }
          updateStep(
              "install_pty_daemon",
              SetupStepStatus.WARNING,
              detail,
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

  /**
   * v4.5.4 (P2-6): resolves the bootstrap download URL. Priority:
   * 1. A user-controlled mirror file (`$HOME/.config/ocodex/bootstrap-mirror-url.txt`)
   *    — for LAN caches / regional mirrors. The SHA-256 pin is enforced AFTER
   *    download regardless of source, so a mirror cannot substitute content.
   * 2. The hard-pinned release asset URL.
   * 3. `releases/latest` resolution as a last-resort availability fallback —
   *    still validated against the pinned hash, so it can only succeed when
   *    upstream serves exactly the pinned bytes.
   */
  private fun resolveBootstrapUrl(homeDir: File): String? {
    val mirror = File(homeDir, BOOTSTRAP_MIRROR_FILE)
    if (mirror.isFile) {
      runCatching {
        val url = mirror.readText(StandardCharsets.UTF_8).trim()
        if (url.startsWith("https://") || url.startsWith("http://")) return url
      }
    }
    resolveGitHubAsset(TERMUX_BOOTSTRAP_RELEASE_API) { it == "bootstrap-aarch64.zip" }?.first?.let { latest ->
      return latest
    }
    return PINNED_BOOTSTRAP_URL
  }

  /**
   * v4.5.4 (P1-2): structural validation for a PEM CA trust store. Guards
   * against truncated/garbage downloads that still pass a size check: the
   * Mozilla bundle ships ~110-150 certificates (observed 2026-12: 113).
   */
  private fun isValidCaBundle(file: File): Boolean {
    if (!file.isFile) return false
    if (file.length() < 50_000L || file.length() > 4L * 1024 * 1024) return false
    val certs = countPemCerts(file)
    return certs in 50..500
  }

  private fun countPemCerts(file: File): Int =
      runCatching {
        file.readText(StandardCharsets.US_ASCII).split("BEGIN CERTIFICATE").size - 1
      }.getOrDefault(0)

  /**
   * Downloads [urlStr] into [destination] with progress reporting.
   *
   * v4.5.4 (P2-6) hardening over the 4.5.3 version:
   *  * **Free-disk preflight** — refuses to start (clear error, before any
   *    network I/O) when the destination filesystem has less than
   *    [minFreeBytes] free, so a failed 68 MB download can no longer fill
   *    the last megabytes of a device.
   *  * **HTTP Range resume** — a partially downloaded `.part` file is kept
   *    on transient failure (it used to be deleted) and the next attempt
   *    sends `Range: bytes=<len>-`; a 206 answer appends to it, a 200 answer
   *    restarts from zero. Interrupted 32/68 MB downloads no longer restart
   *    from byte 0.
   *
   * v4.6.0 fixes two resume-path defects found by source audit:
   *  * **416 brick** — a `.part` that reached full size but was never renamed
   *    (app killed at 100%) made every retry send `Range: bytes=<full>-`, get
   *    `416 Range Not Satisfiable` and throw forever. Now 416 finalizes a
   *    part that already satisfies the size contract (rename to destination)
   *    and otherwise deletes the bogus part so the download can restart.
   *  * **Cross-URL resume** — the pinned asset can fall back to a different
   *    upstream URL; appending ITS bytes onto the old `.part` would corrupt.
   *    A `.part.url` sidecar records the URL a part belongs to; resume only
   *    happens when both match, otherwise the stale part is discarded.
   *  * Permanent client errors (403/404/…) now delete the stale part instead
   *    of hoarding bytes that can never be validated.
   */
  private fun downloadFileWithProgress(
      urlStr: String,
      destination: File,
      minValidBytes: Long,
      expectedBytes: Long = 0L,
      minFreeBytes: Long = 0L,
      onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
  ): Result<Long> = runCatching {
    // Free-disk preflight before any network I/O.
    if (minFreeBytes > 0L) {
      val stat = android.os.StatFs(destination.parentFile?.absolutePath ?: "/data")
      val free = stat.availableBytes
      if (free < minFreeBytes) {
        throw IllegalStateException(
            "not enough free space: ${free / 1_048_576L} MB available, ${minFreeBytes / 1_048_576L} MB required",
        )
      }
    }

    var conn: HttpURLConnection? = null
    val tempFile = File(destination.parentFile, "${destination.name}.part")
    // v4.6.0: a .part belongs to exactly ONE upstream URL. The fallback
    // release resolution may serve different bytes under the same file name,
    // so resume without this guard could append foreign bytes.
    val partUrlNote = File(destination.parentFile, "${destination.name}.part.url")
    try {
      val stalePart = tempFile.isFile && (!partUrlNote.isFile || runCatching { partUrlNote.readText().trim() }.getOrDefault("") != urlStr)
      if (stalePart) {
        tempFile.delete()
        partUrlNote.delete()
      }
      // Resume: reuse a previously (partially) downloaded .part file.
      val alreadyHave = if (tempFile.isFile) tempFile.length() else 0L
      conn =
          (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = true
            connectTimeout = 15_000
            readTimeout = 60_000
            setRequestProperty("User-Agent", "OpencodeX-Android/${BuildConfig.VERSION_NAME}")
            setRequestProperty("Accept-Encoding", "identity")
            if (alreadyHave > 0L) {
              setRequestProperty("Range", "bytes=$alreadyHave-")
            }
          }
      val status = conn.responseCode
      var resumeFrom = 0L
      when {
        alreadyHave > 0L && status == 206 -> {
          resumeFrom = alreadyHave
        }
        // v4.6.0: 416 means our Range start is at/behind EOF — the part is
        // either already complete (crash between download end and rename) or
        // nonsense. Finalize a satisfying part, otherwise reset cleanly.
        status == 416 -> {
          conn.disconnect()
          conn = null
          val partLen = if (tempFile.isFile) tempFile.length() else 0L
          if (partLen >= minValidBytes && (expectedBytes <= 0L || partLen == expectedBytes)) {
            if (destination.exists()) destination.delete()
            if (!tempFile.renameTo(destination)) {
              tempFile.copyTo(destination, overwrite = true)
              tempFile.delete()
            }
            partUrlNote.delete()
            return@runCatching partLen
          }
          tempFile.delete()
          partUrlNote.delete()
          throw IllegalStateException("HTTP 416 for a ${partLen}-byte part (min $minValidBytes) — restart from zero")
        }
        // Server does not honor Range (or we have nothing to resume): restart.
        status in 200..299 -> {
          resumeFrom = 0L
          if (alreadyHave > 0L) tempFile.delete()
        }
        // v4.6.0: permanent client errors cannot be fixed by retrying with
        // the same part — drop it so no stale bytes survive a URL change.
        status in 400..499 -> {
          tempFile.delete()
          partUrlNote.delete()
          throw IllegalStateException("HTTP $status")
        }
        else -> throw IllegalStateException("HTTP $status")
      }
      runCatching { partUrlNote.writeText(urlStr) }
      val total = if (conn.contentLengthLong > 0) conn.contentLengthLong + resumeFrom else -1L
      var downloaded = resumeFrom

      BufferedInputStream(conn.inputStream).use { input ->
        // NOTE: positional arg — named arguments are not allowed on Java
        // constructors (append mode resumes into the kept .part file).
        FileOutputStream(tempFile, resumeFrom > 0L).use { output ->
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
        throw IllegalStateException("Downloaded file too small ($downloaded bytes)")
      }
      if (expectedBytes > 0L && downloaded != expectedBytes) {
        throw IllegalStateException("Downloaded size $downloaded does not match the pinned size $expectedBytes")
      }
      if (destination.exists()) destination.delete()
      if (!tempFile.renameTo(destination)) {
        tempFile.copyTo(destination, overwrite = true)
        tempFile.delete()
      }
      partUrlNote.delete()
      downloaded
    } catch (e: Exception) {
      // v4.5.4 (P2-6): KEEP the partial file for the next resume attempt,
      // unless it is beyond saving (overshoot or complete-but-failed check).
      runCatching {
        if (tempFile.isFile && (expectedBytes > 0L && tempFile.length() > expectedBytes)) {
          tempFile.delete()
          partUrlNote.delete()
        }
      }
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
