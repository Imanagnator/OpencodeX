package dev.ocodex.engine

import android.system.Os
import dev.ocodex.BuildConfig
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream

/**
 * Extracts Termux's official `bootstrap-aarch64.zip`, performs exact 10-byte in-place
 * package relocation (`com.termux` -> `dev.ocodex`) so ELF binary offsets never shift,
 * sets POSIX executable bits & symlinks, and installs APT/dpkg auto-relocation hooks
 * backed by our Go bridge (`libbridge.so`).
 */
object TermuxBootstrapManager {
  const val SOURCE_PKG = "com.termux"
  val TARGET_PKG: String = BuildConfig.TERMUX_TARGET_PKG

  private val OLD_PKG_BYTES = SOURCE_PKG.toByteArray(StandardCharsets.US_ASCII)
  private val NEW_PKG_BYTES = TARGET_PKG.toByteArray(StandardCharsets.US_ASCII)

  init {
    require(OLD_PKG_BYTES.size == 10 && NEW_PKG_BYTES.size == 10) {
      "Package relocation requires exact 10-byte ASCII IDs ($SOURCE_PKG vs $TARGET_PKG)"
    }
  }

  /**
   * Swaps every occurrence of `com.termux` -> `dev.ocodex` byte-for-byte in memory.
   * Safe on ELF binaries, .so libraries, shell scripts, and configs because length is identical (10 bytes).
   */
  fun patchBytesInPlace(data: ByteArray): Int {
    if (data.size < OLD_PKG_BYTES.size) return 0
    var count = 0
    var i = 0
    val limit = data.size - OLD_PKG_BYTES.size
    while (i <= limit) {
      var match = true
      for (j in OLD_PKG_BYTES.indices) {
        if (data[i + j] != OLD_PKG_BYTES[j]) {
          match = false
          break
        }
      }
      if (match) {
        System.arraycopy(NEW_PKG_BYTES, 0, data, i, NEW_PKG_BYTES.size)
        i += NEW_PKG_BYTES.size
        count++
      } else {
        i++
      }
    }
    return count
  }

  data class BootstrapExtractStats(
      val filesExtracted: Int,
      val symlinksCreated: Int,
      val bytePatchesApplied: Int,
  )

  /**
   * Extracts `bootstrap-aarch64.zip` into [usrDir] (`/data/data/dev.ocodex/files/usr`),
   * patching every regular file in memory and creating all symlinks from `SYMLINKS.txt`.
   */
  fun extractAndPatchBootstrap(
      zipStream: ZipInputStream,
      usrDir: File,
      onProgress: (extractedFiles: Int, currentEntry: String) -> Unit = { _, _ -> },
  ): BootstrapExtractStats {
    usrDir.mkdirs()
    val symlinks = mutableListOf<Pair<String, String>>()
    var filesCount = 0
    var patchCount = 0

    var entry = zipStream.nextEntry
    while (entry != null) {
      val name = entry.name
      if (name == "SYMLINKS.txt") {
        val text =
            String(zipStream.readBytes(), StandardCharsets.UTF_8)
                .replace(SOURCE_PKG, TARGET_PKG)
        text.lines().forEach { line ->
          val sep = line.indexOf('←')
          if (sep > 0) {
            val target = line.substring(0, sep)
            val linkPath = line.substring(sep + 1)
            if (target.isNotEmpty() && linkPath.isNotEmpty()) {
              symlinks += target to linkPath
            }
          }
        }
      } else if (!name.contains("..")) {
        val outFile = File(usrDir, name)
        if (entry.isDirectory) {
          outFile.mkdirs()
        } else {
          outFile.parentFile?.mkdirs()
          val raw = zipStream.readBytes()
          if (!isZipLikeExtension(name)) {
            patchCount += patchBytesInPlace(raw)
          }
          if (outFile.exists() || isSymlink(outFile)) {
            outFile.delete()
          }
          outFile.writeBytes(raw)
          if (shouldBeExecutable(name, raw)) {
            chmod0755(outFile)
          }
          filesCount++
          if (filesCount % 25 == 0) {
            onProgress(filesCount, name)
          }
        }
      }
      zipStream.closeEntry()
      entry = zipStream.nextEntry
    }

    var symlinksCreated = 0
    for ((target, linkPath) in symlinks) {
      if (linkPath.contains("..")) continue
      val linkFile = File(usrDir, linkPath)
      linkFile.parentFile?.mkdirs()
      if (linkFile.exists() || isSymlink(linkFile)) {
        linkFile.delete()
      }
      runCatching {
        Os.symlink(target, linkFile.absolutePath)
        symlinksCreated++
      }
    }

    // Ensure standard Termux runtime subdirs exist
    File(usrDir, "tmp").mkdirs()
    File(usrDir, "var/cache/apt/archives/partial").mkdirs()
    File(usrDir, "var/lib/dpkg/updates").mkdirs()
    File(usrDir, "var/lib/dpkg/triggers").mkdirs()
    File(usrDir, "etc/apt/apt.conf.d").mkdirs()
    ensureResolvConf(usrDir)

    return BootstrapExtractStats(
        filesExtracted = filesCount,
        symlinksCreated = symlinksCreated,
        bytePatchesApplied = patchCount,
    )
  }

  /**
   * Installs `$PREFIX/bin/patch-prefix`, `$PREFIX/libexec/ocodex/relocate-debs`,
   * `$PREFIX/etc/apt/apt.conf.d/99-ocodex-relocate`, and the `$PREFIX/bin/dpkg` wrapper
   * so future `pkg install` / `apt install` / `dpkg -i` commands auto-patch `com.termux` -> `dev.ocodex`.
   *
   * P0-2: hooks used to embed the APK's native-library path, which Android
   * rewrites on EVERY app update (`/data/app/~~<hash>/dev.ocodex-<hash>/lib/arm64`).
   * After an update the hooks exec'd a dead path and relocate-debs exited 127.
   * The bridge binary is now copied ONCE to the stable, app-update-independent
   * path `$PREFIX/libexec/ocodex/libbridge.so` and the hooks point there.
   */
  fun installAptAndDpkgHooks(
      usrDir: File,
      homeDir: File,
      bridgeBinary: File,
  ) {
    val prefix = usrDir.absolutePath
    val bridgePath = ensureStableBridgeCopy(usrDir, bridgeBinary).absolutePath
    val binDir = File(usrDir, "bin").apply { mkdirs() }
    val libexecDir = File(usrDir, "libexec/ocodex").apply { mkdirs() }
    val aptConfDir = File(usrDir, "etc/apt/apt.conf.d").apply { mkdirs() }

    val shPath =
        if (File(binDir, "sh").exists()) "$prefix/bin/sh" else "/system/bin/sh"

    // P0-1 belt-and-braces: the source package name is assembled at shell-parse
    // time ("com"."termux" -> com.termux) so the raw 10 bytes NEVER appear in the
    // script — even a stray patch-prefix pass cannot rewrite the hook into the
    // `--from="dev.ocodex"` no-op that broke every fresh install. The Go-side
    // protected-path exclusion in PatchDirectory is the primary fix.
    val fromEncoded = encodedFromLiteral()

    // 1. $PREFIX/bin/patch-prefix
    val patchPrefixScript = File(binDir, "patch-prefix")
    patchPrefixScript.writeText(
        """
        #!$shPath
        export PREFIX="$prefix"
        export HOME="${homeDir.absolutePath}"
        exec "$bridgePath" patch-prefix --from=$fromEncoded --to="$TARGET_PKG" --skip-home="${homeDir.absolutePath}" "${'$'}@"
        """
            .trimIndent() + "\n",
        StandardCharsets.UTF_8,
    )
    chmod0755(patchPrefixScript)

    // 1b. $PREFIX/bin/ocodex-ctl (v4.7.0: OpenCode CLI bridge to Agent Clock, background jobs & app-close)
    val ocodexCtlScript = File(binDir, "ocodex-ctl")
    ocodexCtlScript.writeText(
        """
        #!$shPath
        exec "$bridgePath" ctl "${'$'}@"
        """
            .trimIndent() + "\n",
        StandardCharsets.UTF_8,
    )
    chmod0755(ocodexCtlScript)

    // 2. $PREFIX/libexec/ocodex/relocate-debs (APT DPkg::Pre-Install-Pkgs hook)
    val relocateHook = File(libexecDir, "relocate-debs")
    relocateHook.writeText(
        """
        #!$shPath
        export PREFIX="$prefix"
        export PATH="$prefix/bin:/system/bin"
        export LD_LIBRARY_PATH="$prefix/lib"
        exec "$bridgePath" relocate-debs --apt --from=$fromEncoded --to="$TARGET_PKG"
        """
            .trimIndent() + "\n",
        StandardCharsets.UTF_8,
    )
    chmod0755(relocateHook)

    // 3. $PREFIX/etc/apt/apt.conf.d/99-ocodex-relocate
    val aptConf = File(aptConfDir, "99-ocodex-relocate")
    aptConf.writeText(
        """
        DPkg::Pre-Install-Pkgs { "${relocateHook.absolutePath}"; };
        DPkg::Post-Invoke { "${patchPrefixScript.absolutePath} $prefix"; };
        """
            .trimIndent() + "\n",
        StandardCharsets.UTF_8,
    )

    // 4. Wrap $PREFIX/bin/dpkg -> dpkg.real so manual `dpkg -i file.deb` also relocates before preinst/postinst
    val dpkgFile = File(binDir, "dpkg")
    val dpkgReal = File(binDir, "dpkg.real")
    if (dpkgFile.exists() && !dpkgReal.exists()) {
      val head = runCatching { dpkgFile.readBytes().take(64).toByteArray() }.getOrDefault(ByteArray(0))
      val isAlreadyWrapper = String(head, StandardCharsets.UTF_8).contains("OCODEX_DPKG_WRAPPER")
      if (!isAlreadyWrapper) {
        if (!dpkgFile.renameTo(dpkgReal)) {
          dpkgFile.copyTo(dpkgReal, overwrite = true)
          dpkgFile.delete()
        }
        chmod0755(dpkgReal)
      }
    }
    if (dpkgReal.exists()) {
      dpkgFile.writeText(
          """
          #!$shPath
          # OCODEX_DPKG_WRAPPER
          export PREFIX="$prefix"
          export PATH="$prefix/bin:/system/bin"
          export LD_LIBRARY_PATH="$prefix/lib"
          for arg in "${'$'}@"; do
            case "${'$'}arg" in
              *.deb)
                if [ -f "${'$'}arg" ]; then
                  "$bridgePath" relocate-debs --from=$fromEncoded --to="$TARGET_PKG" "${'$'}arg" || true
                fi
                ;;
            esac
          done
          exec "${dpkgReal.absolutePath}" "${'$'}@"
          """
              .trimIndent() + "\n",
          StandardCharsets.UTF_8,
      )
      chmod0755(dpkgFile)
    }

    ensureResolvConf(usrDir)
  }

  /**
   * P0-1: shell literal for the relocation source package with the byte string
   * split across two quoted chunks ("com.""termux"); the shell concatenates
   * them to com.termux at parse time. The dot stays in the first chunk so the
   * concatenation reproduces the package id exactly. internal for the test.
   */
  internal fun encodedFromLiteral(): String {
    val dot = SOURCE_PKG.indexOf('.')
    require(dot > 0 && dot < SOURCE_PKG.length - 1) { "SOURCE_PKG must contain a dot separator" }
    return "\"${SOURCE_PKG.substring(0, dot + 1)}\"\"${SOURCE_PKG.substring(dot + 1)}\""
  }

  /** Bootstrap present? (local copy to keep this manager self-contained) */
  private fun hasBootstrapShell(usrDir: File): Boolean {
    return File(usrDir, "bin/bash").isFile || File(usrDir, "bin/sh").isFile
  }

  /** Stable, app-update-independent home of the bridge binary inside `$PREFIX`. */
  fun stableBridgeBinary(usrDir: File): File = File(usrDir, "libexec/ocodex/libbridge.so")

  /**
   * P0-2: keeps `$PREFIX/libexec/ocodex/libbridge.so` in sync with the APK's
   * current `libbridge.so` (size or mtime mismatch -> re-copy) and returns it.
   * Falls back to the APK binary itself when no copy can be produced.
   */
  fun ensureStableBridgeCopy(usrDir: File, bridgeBinary: File): File {
    if (!bridgeBinary.isFile) return bridgeBinary
    val stable = stableBridgeBinary(usrDir)
    stable.parentFile?.mkdirs()
    val needsCopy =
        !stable.isFile ||
            stable.length() != bridgeBinary.length() ||
            stable.lastModified() != bridgeBinary.lastModified()
    if (needsCopy) {
      runCatching {
        val tmp = File(stable.parentFile, stable.name + ".tmp")
        bridgeBinary.copyTo(tmp, overwrite = true)
        if (stable.exists() || isSymlink(stable)) stable.delete()
        if (!tmp.renameTo(stable)) {
          tmp.copyTo(stable, overwrite = true)
          tmp.delete()
        }
        chmod0755(stable)
      }
    }
    return if (stable.isFile) stable else bridgeBinary
  }

  /**
   * P0-2 self-heal: re-installs the APT/dpkg relocation hooks on EVERY engine
   * boot (not only first-time setup), so an app update can never leave stale
   * hooks behind. Cheap — rewrites 3 small scripts + 1 apt conf file. Skipped
   * before first-time setup (nothing to hook yet) or without the bridge binary.
   */
  fun ensureRuntimeHooks(
      context: android.content.Context,
      onLog: (String) -> Unit = {},
  ) {
    val usrDir = RuntimeEnvironment.prefixDir(context)
    if (!hasBootstrapShell(usrDir)) return
    val bridge = RuntimeEnvironment.bridgeBinary(context)
    if (!bridge.isFile) return
    installAptAndDpkgHooks(usrDir, RuntimeEnvironment.homeDir(context), bridge)
    onLog("APT/dpkg relocation hooks refreshed (stable bridge copy at ${stableBridgeBinary(usrDir).absolutePath})")
  }

  /**
   * P2-9 / v4.5.4 (report 3.1, 3.11): OpenCode's pty client creates
   * `~/.local/state/opencode/pty/<uuid>/` for every shell call even when the
   * daemon cannot start. Called at engine boot — no daemon can be live at
   * that moment — so EVERY dir without `service.json` is dead weight and is
   * deleted regardless of age (252 stale dirs were observed on-device).
   * Dirs WITH `service.json` are kept for 24 h as live-daemon state.
   */
  fun cleanupStalePtyRuntimeDirs(
      homeDir: File,
      maxAgeMs: Long = 24L * 60 * 60 * 1000,
  ) {
    val ptyRoot = File(homeDir, ".local/state/opencode/pty")
    if (!ptyRoot.isDirectory) return
    val cutoff = System.currentTimeMillis() - maxAgeMs
    val entries = ptyRoot.listFiles() ?: return
    for (dir in entries) {
      if (!dir.isDirectory) continue
      val hasServiceJson = File(dir, "service.json").exists()
      if (!hasServiceJson) {
        // No live daemon state — dead dir (empty or lock-only), remove now.
        runCatching { dir.deleteRecursively() }
        continue
      }
      val lastModified = runCatching { dir.lastModified() }.getOrDefault(0L)
      if (lastModified <= 0L || lastModified > cutoff) continue
      runCatching { dir.deleteRecursively() }
    }
  }

  // ── v4.5.4 (P0-2): pty daemon probe / disable machinery ───────────────────

  /** Verdict marker for the current daemon version, stored under `$PREFIX/libexec/ocodex`. */
  private fun ptyStatusMarkerFile(usrDir: File): File =
      File(usrDir, "libexec/ocodex/pty-daemon-status")

  private fun ptyMarkerUsable(version: String) = "usable:$version:r2"

  /**
   * v4.6.0: the probe contract got its own revision suffix. The `:r2` marks
   * probes that pass the REAL production env (XDG_STATE_HOME +
   * OPENCODE_PTY_SOCKET_DIR) instead of the v4.5.4 probe that cleared the env
   * and left the socket root on the upstream default `/tmp` — unwritable for
   * the app UID, which is what produced the bogus "unusable" verdict.
   * Markers written before this revision match neither helper, so every
   * upgraded install re-probes exactly once.
   */
  private fun ptyMarkerUnusablePrefix(version: String) = "unusable:$version:r2"

  /**
   * Marker-only check (no process spawn — safe on hot paths): true when the
   * probe verdict for the CURRENT daemon version is "usable".
   */
  fun isPtyDaemonUsable(usrDir: File): Boolean {
    val marker = ptyStatusMarkerFile(usrDir)
    if (!marker.isFile) return false
    val firstLine = runCatching { marker.readText().lineSequence().firstOrNull().orEmpty() }.getOrDefault("")
    return firstLine.trim() == ptyMarkerUsable(PTY_DAEMON_VERSION)
  }

  /**
   * v4.6.0: a v4.5.4 install that hit the broken probe has its binary parked
   * as `opencode-pty.disabled`. Restore it before any marker/probe decision,
   * otherwise the restored probe would see "binary missing" and the daemon
   * would stay disabled forever even though the env contract is now fixed.
   */
  private fun restoreDisabledPtyBinary(usrDir: File, onLog: (String) -> Unit) {
    val bin = ptyDaemonBinary(usrDir)
    if (bin.isFile && bin.length() > 0L) return
    val disabled = File(bin.parentFile, bin.name + ".disabled")
    if (!disabled.isFile || disabled.length() == 0L) return
    runCatching {
      if (!disabled.renameTo(bin)) {
        disabled.copyTo(bin, overwrite = true)
        disabled.delete()
      }
      chmod0755(bin)
      onLog("restored opencode-pty from ${disabled.name} for re-probe under the v4.6.0 env contract")
    }
  }

  /**
   * Probes (once per daemon version) whether `opencode-pty` can actually run
   * inside the Android sandbox, then caches the verdict in a marker file.
   *
   * v4.5.4 (P0-2): the shipped binary never starts — every shell call paid a
   * failed spawn, a WARN line and a leaked state dir. When the probe fails we
   * DISABLE the daemon: the binary is moved aside (`opencode-pty.disabled`)
   * so OpenCode's PATH lookup fails fast and spawns shell commands directly,
   * `OPENCODE_PTY_BIN` is not exported (see [RuntimeEnvironment]), and the
   * download step skips re-fetching the ~3 MB tarball on every boot.
   *
   * v4.6.0 (source audit of upstream `packages/process-daemon/src/daemon/unix.rs`
   * at the pinned OpenCode ref): the daemon does NOT hardcode `/tmp` for its
   * state — it resolves the control-socket root from `OPENCODE_PTY_SOCKET_DIR`
   * (absolute path, upstream default `/tmp`) and the runtime dir from
   * `--runtime-dir` / `XDG_STATE_HOME`. The v4.5.4 probe cleared the env and
   * set only TMPDIR, so the socket root still fell back to `/tmp` → `EACCES`
   * → "Permission denied". The probe now reproduces the EXACT env the OpenCode
   * client's detached spawn inherits in production (XDG_STATE_HOME +
   * OPENCODE_PTY_SOCKET_DIR exported by [RuntimeEnvironment]), and upgraded
   * installs get their disabled binary restored for one honest re-probe.
   *
   * @return true when the daemon is usable (probe passed or cached verdict).
   */
  fun ensurePtyDaemonProbe(
      usrDir: File,
      homeDir: File,
      onLog: (String) -> Unit = {},
  ): Boolean {
    restoreDisabledPtyBinary(usrDir, onLog)
    val marker = ptyStatusMarkerFile(usrDir)
    if (marker.isFile) {
      val firstLine = runCatching { marker.readText().lineSequence().firstOrNull().orEmpty() }.getOrDefault("").trim()
      if (firstLine == ptyMarkerUsable(PTY_DAEMON_VERSION)) return true
      if (firstLine.startsWith(ptyMarkerUnusablePrefix(PTY_DAEMON_VERSION))) return false
      // Marker from another daemon version or pre-r2 contract — re-probe.
    }
    val bin = ptyDaemonBinary(usrDir)
    if (!bin.isFile || bin.length() == 0L) {
      writePtyMarker(marker, false, "binary missing")
      return false
    }
    val (usable, detail) = probePtyDaemon(bin, usrDir, homeDir)
    writePtyMarker(marker, usable, detail)
    if (usable) {
      onLog("opencode-pty daemon probe passed ($detail)")
    } else {
      onLog(
          "opencode-pty daemon unavailable on Android ($detail) — " +
              "disabling it; background shell commands will spawn directly and NOT survive server restarts")
      // Hide the binary from $PATH so OpenCode's client fails fast instead of
      // attempting (and failing) a daemon spawn on every shell call.
      runCatching {
        val disabled = File(bin.parentFile, bin.name + ".disabled")
        if (disabled.exists()) disabled.delete()
        if (!bin.renameTo(disabled)) {
          bin.copyTo(disabled, overwrite = true)
          bin.delete()
        }
        chmod0755(disabled)
      }
    }
    return usable
  }

  private fun writePtyMarker(marker: File, usable: Boolean, detail: String) {
    runCatching {
      marker.parentFile?.mkdirs()
      val verdict = if (usable) ptyMarkerUsable(PTY_DAEMON_VERSION) else ptyMarkerUnusablePrefix(PTY_DAEMON_VERSION)
      marker.writeText(verdict + "\n" + detail.take(300) + "\n")
    }
  }

  /**
   * Runs `opencode-pty daemon --name ocodex-probe` with a 6 s budget.
   * A working daemon stays alive (we destroy it); the known Android failure
   * exits non-zero almost immediately with EACCES on `/tmp`.
   */
  private fun probePtyDaemon(bin: File, usrDir: File, homeDir: File): Pair<Boolean, String> {
    val pb = ProcessBuilder(bin.absolutePath, "daemon", "--name", "ocodex-probe")
        .directory(usrDir)
        .redirectErrorStream(true)
    pb.environment().clear()
    pb.environment()["PREFIX"] = usrDir.absolutePath
    pb.environment()["HOME"] = homeDir.absolutePath
    pb.environment()["TMPDIR"] = File(usrDir, "tmp").apply { mkdirs() }.absolutePath
    pb.environment()["PATH"] = usrDir.absolutePath + "/bin:/system/bin"
    // v4.6.0: the probe MUST test the exact env production uses, or it lies.
    // XDG_STATE_HOME and OPENCODE_PTY_SOCKET_DIR are exported by
    // RuntimeEnvironment for the OpenCode child, whose detached daemon spawn
    // inherits them; the upstream daemon otherwise defaults its socket root
    // to /tmp, which the app UID cannot create (EACCES → "Permission denied").
    pb.environment()["XDG_STATE_HOME"] = File(homeDir, ".local/state").apply { mkdirs() }.absolutePath
    pb.environment()["OPENCODE_PTY_SOCKET_DIR"] = File(usrDir, "tmp").apply { mkdirs() }.absolutePath
    return try {
      val proc = pb.start()
      val out = StringBuilder()
      val drain = Thread {
        try {
          proc.inputStream.bufferedReader(StandardCharsets.UTF_8).forEachLine { line ->
            synchronized(out) { if (out.length < 4_000) out.append(line).append('\n') }
          }
        } catch (_: Exception) {
        }
      }
      drain.isDaemon = true
      drain.start()
      val finished = proc.waitFor(6, TimeUnit.SECONDS)
      if (!finished) {
        proc.destroyForcibly()
        return true to "daemon stayed alive (healthy)"
      }
      val code = proc.exitValue()
      val text = synchronized(out) { out.toString().trim() }
      val denied = text.contains("Permission denied", ignoreCase = true) || text.contains("EACCES", ignoreCase = true)
      if (code == 0 && !denied) {
        true to "exited 0 without errors"
      } else {
        false to "exit=$code${if (text.isBlank()) "" else ": " + text.take(200)}"
      }
    } catch (e: Exception) {
      false to "probe error: ${e.message ?: e.javaClass.simpleName}"
    }
  }

  /**
   * Relocates and installs a native Android Bionic OpenCode `.deb` package into [usrDir].
   * Uses `libbridge.so relocate-debs` first, then runs patched `dpkg -i --force-depends`,
   * and verifies `$PREFIX/bin/opencode` is executable.
   */
  fun installBionicOpenCodeDeb(
      debFile: File,
      usrDir: File,
      homeDir: File,
      bridgeBinary: File,
      env: Map<String, String>,
      onLog: (String) -> Unit = {},
  ): Result<File> = runCatching {
    require(debFile.isFile) { "OpenCode .deb file missing: ${debFile.absolutePath}" }
    require(bridgeBinary.isFile) { "Go bridge binary missing: ${bridgeBinary.absolutePath}" }

    // 1. Relocate .deb from com.termux -> dev.ocodex using Go bridge
    onLog("Relocating ${debFile.name} for $TARGET_PKG…")
    val relocOut =
        runProcess(
            command =
                listOf(
                    bridgeBinary.absolutePath,
                    "relocate-debs",
                    "--from=$SOURCE_PKG",
                    "--to=$TARGET_PKG",
                    debFile.absolutePath,
                ),
            workingDir = usrDir,
            env = env,
            timeoutSec = 120,
        )
    if (relocOut.first != 0) {
      onLog("relocate-debs notice (${relocOut.first}): ${relocOut.second}")
    } else if (relocOut.second.isNotBlank()) {
      onLog(relocOut.second)
    }

    // 2. Install via relocated dpkg (preferring dpkg.real directly since we already relocated)
    val dpkgBin =
        File(usrDir, "bin/dpkg.real").takeIf { it.isFile }
            ?: File(usrDir, "bin/dpkg").takeIf { it.isFile }
    if (dpkgBin != null) {
      onLog("Installing ${debFile.name} via dpkg…")
      val dpkgRes =
          runProcess(
              command = listOf(dpkgBin.absolutePath, "-i", "--force-depends", "--force-overwrite", debFile.absolutePath),
              workingDir = usrDir,
              env = env,
              timeoutSec = 180,
          )
      if (dpkgRes.second.isNotBlank()) onLog(dpkgRes.second.take(600))
    }

    // 3. Fallback: if opencode binary is still missing, extract data.tar.* via busybox/dpkg-deb
    var opencodeBin = findInstalledOpenCodeBinary(usrDir)
    if (opencodeBin == null) {
      val dpkgDeb = File(usrDir, "bin/dpkg-deb")
      if (dpkgDeb.isFile) {
        onLog("Extracting package payload with dpkg-deb…")
        val extractRoot = File(usrDir, "tmp/oc-extract").apply {
          deleteRecursively()
          mkdirs()
        }
        runProcess(
            command = listOf(dpkgDeb.absolutePath, "-x", debFile.absolutePath, extractRoot.absolutePath),
            workingDir = usrDir,
            env = env,
            timeoutSec = 120,
        )
        // Copy extracted /data/data/<pkg>/files/usr/* into usrDir
        val nestedUsr =
            listOf(
                    File(extractRoot, "data/data/$TARGET_PKG/files/usr"),
                    File(extractRoot, "data/data/$SOURCE_PKG/files/usr"),
                )
                .firstOrNull { it.isDirectory }
        if (nestedUsr != null) {
          nestedUsr.copyRecursively(usrDir, overwrite = true)
        }
        extractRoot.deleteRecursively()
      }
      opencodeBin = findInstalledOpenCodeBinary(usrDir)
    }

    // 4. Final pass: patch any remaining com.termux references in $PREFIX (skipping $HOME)
    runProcess(
        command =
            listOf(
                bridgeBinary.absolutePath,
                "patch-prefix",
                "--from=$SOURCE_PKG",
                "--to=$TARGET_PKG",
                "--skip-home=${homeDir.absolutePath}",
                usrDir.absolutePath,
            ),
        workingDir = usrDir,
        env = env,
        timeoutSec = 120,
    )

    val resolved =
        opencodeBin
            ?: findInstalledOpenCodeBinary(usrDir)
            ?: throw IllegalStateException("OpenCode binary not found in ${usrDir.absolutePath}/bin after install")
    chmod0755(resolved)
    resolved
  }

  fun findInstalledOpenCodeBinary(usrDir: File): File? =
      listOf(
              File(usrDir, "bin/opencode"),
              File(usrDir, "libexec/opencode/opencode.bin"),
          )
          .firstOrNull { it.isFile }

  /** Official npm version of OpenCode's process daemon, pinned by `opencode` v2.4.6 (`packages/core/package.json` -> `@opencode/pty: 0.6.0`). */
  const val PTY_DAEMON_VERSION = "0.6.0"

  /** Upstream npm package shipping the static ARM64 musl `opencode-pty` binary (runs unmodified on Android's ARM64 kernel). */
  const val PTY_DAEMON_TARBALL_URL =
      "https://registry.npmjs.org/@opencode/pty-linux-arm64-musl/-/pty-linux-arm64-musl-$PTY_DAEMON_VERSION.tgz"

  /** SHA-1 (`dist.shasum`) published by the npm registry for that exact tarball, re-verified 2026-12-09 by downloading the artifact and comparing `sha1sum`. */
  const val PTY_DAEMON_TARBALL_SHA1 = "d12fbfc14e5ab59fd72f2cb4f988175fe9ab3eae"

  /** v4.6.0: in-call retry budget for [downloadTo]; attempts resume from the kept `.part`. */
  const val DOWNLOAD_MAX_ATTEMPTS = 3

  fun ptyDaemonBinary(usrDir: File): File = File(usrDir, "bin/opencode-pty")

  /**
   * Ensures OpenCode's process daemon (`opencode-pty`) is installed in `$PREFIX/bin`.
   *
   * Verified against the real artifacts on 2026-12-09: neither the Bionic OpenCode `.deb`
   * (bd-loser/opencode-bionic v2.4.6, ships only `usr/bin/opencode`) nor the upstream
   * `opencode-linux-arm64-musl.tar.gz` (ships only `opencode`) contain the daemon, so on
   * device every shell command logs `process daemon unavailable; spawning shell command
   * instead` (`Executable not found in $PATH: "opencode-pty"`) and background commands die
   * with the server instead of surviving restarts.
   *
   * The daemon comes from the official npm package `@opencode/pty-linux-arm64-musl` —
   * a statically linked ARM64 musl ELF (no dynamic loader needed), extracted from the
   * registry tarball after SHA-1 verification.
   *
   * Returns the installed binary, or `null` when a valid daemon was already present.
   * Failures are returned as [Result.failure] — callers MUST treat this as non-fatal:
   * OpenCode gracefully falls back to direct spawns when the daemon is missing.
   *
   * v4.5.4 (P0-2): when the probe verdict for the CURRENT daemon version is
   * "unusable" (the daemon hardcodes `/tmp`, unwritable on Android), the
   * download is skipped entirely — otherwise every engine boot re-fetched
   * ~3 MB for a binary that cannot start. Callers then run
   * [ensurePtyDaemonProbe] which re-probes when the version changes.
   */
  fun installPtyDaemonIfNeeded(
      usrDir: File,
      cacheDir: File = File(usrDir, "tmp"),
      onLog: (String) -> Unit = {},
  ): Result<File?> =
      runCatching {
        // v4.6.0: bring back a binary the v4.5.4 probe parked as .disabled —
        // with the fixed env contract it deserves a re-probe, and if the
        // restored binary is intact we must NOT waste a re-download.
        restoreDisabledPtyBinary(usrDir, onLog)
        // Skip the re-download while the current version's probe verdict says
        // the daemon cannot run in this sandbox.
        val marker = ptyStatusMarkerFile(usrDir)
        if (marker.isFile) {
          val firstLine = runCatching { marker.readText().lineSequence().firstOrNull().orEmpty() }.getOrDefault("").trim()
          if (firstLine.startsWith(ptyMarkerUnusablePrefix(PTY_DAEMON_VERSION))) {
            onLog("opencode-pty download skipped (probe verdict for $PTY_DAEMON_VERSION: unusable on Android)")
            return@runCatching null
          }
        }
        val target = ptyDaemonBinary(usrDir)
        if (target.isFile && target.length() > 1_000_000L && hasElfMagic(target)) {
          return@runCatching null
        }
        cacheDir.mkdirs()
        val tarball = File(cacheDir, "opencode-pty-$PTY_DAEMON_VERSION.tgz")
        try {
          onLog("Downloading opencode-pty $PTY_DAEMON_VERSION process daemon (static ARM64 musl, ~3 MB)…")
          downloadTo(
              urlStr = PTY_DAEMON_TARBALL_URL,
              destination = tarball,
              minValidBytes = 1_000_000L,
          )
          val actualSha = sha1Hex(tarball)
          if (!actualSha.equals(PTY_DAEMON_TARBALL_SHA1, ignoreCase = true)) {
            throw IllegalStateException(
                "SHA-1 mismatch for opencode-pty tarball (expected $PTY_DAEMON_TARBALL_SHA1, got $actualSha)")
          }
          val binary =
              extractGzipTarEntry(tarball) { name -> name == "package/bin/opencode-pty" }
                  ?: throw IllegalStateException("package/bin/opencode-pty not found inside the npm tarball")
          if (binary.size < 1_000_000) {
            throw IllegalStateException("extracted opencode-pty too small (${binary.size} bytes)")
          }
          if (!hasElfMagic(binary)) {
            throw IllegalStateException("extracted opencode-pty is not an ELF binary")
          }
          target.parentFile?.mkdirs()
          if (target.exists() || isSymlink(target)) {
            target.delete()
          }
          target.writeBytes(binary)
          chmod0755(target)
          onLog(
              "Installed opencode-pty daemon (${String.format("%.1f", binary.size / 1_048_576.0)} MB, SHA-1 verified) -> ${target.absolutePath}")
          target
        } finally {
          tarball.delete()
        }
      }

  private fun hasElfMagic(file: File): Boolean =
      runCatching {
        FileInputStream(file).use { input ->
          val magic = ByteArray(4)
          var read = 0
          while (read < 4) {
            val n = input.read(magic, read, 4 - read)
            if (n < 0) break
            read += n
          }
          read == 4 && magic[0] == 0x7F.toByte() && magic[1] == 'E'.code.toByte() &&
              magic[2] == 'L'.code.toByte() && magic[3] == 'F'.code.toByte()
        }
      }.getOrDefault(false)

  private fun hasElfMagic(data: ByteArray): Boolean =
      data.size >= 4 && data[0] == 0x7F.toByte() && data[1] == 'E'.code.toByte() &&
          data[2] == 'L'.code.toByte() && data[3] == 'F'.code.toByte()

  private fun sha1Hex(file: File): String {
    val md = MessageDigest.getInstance("SHA-1")
    FileInputStream(file).use { input ->
      val buf = ByteArray(64 * 1024)
      var read: Int
      while (input.read(buf).also { read = it } != -1) {
        md.update(buf, 0, read)
      }
    }
    return md.digest().joinToString("") { "%02x".format(it) }
  }

  /**
   * Streams a real download to [destination] through a `.part` temp file,
   * following redirects and RESUMING an interrupted transfer via HTTP Range.
   *
   * v4.6.0: previously any mid-download failure deleted the `.part` file and
   * the next attempt restarted from byte 0. Now a partial `.part` is kept on
   * transient I/O failures, the next attempt sends `Range: bytes=<len>-` and
   * appends a 206 body, a 200 answer (server ignored Range) restarts cleanly,
   * and 416 finalizes a part that already satisfies [minValidBytes] (or drops
   * it). A `.part.url` sidecar pins the part to one upstream URL so a changed
   * release asset can never append foreign bytes onto an old part. Up to
   * [DOWNLOAD_MAX_ATTEMPTS] attempts run inside this call so short connection
   * drops heal without surfacing to the caller; permanent 4xx errors (other
   * than 416) abort immediately and discard the part.
   */
  private fun downloadTo(
      urlStr: String,
      destination: File,
      minValidBytes: Long,
  ) {
    val tempFile = File(destination.parentFile, "${destination.name}.part")
    val partUrlNote = File(destination.parentFile, "${destination.name}.part.url")
    var lastError: Exception? = null
    for (attempt in 1..DOWNLOAD_MAX_ATTEMPTS) {
      var conn: HttpURLConnection? = null
      try {
        // A .part belongs to exactly one upstream URL (see KDoc).
        if (tempFile.isFile &&
            (!partUrlNote.isFile ||
                runCatching { partUrlNote.readText().trim() }.getOrDefault("") != urlStr)) {
          tempFile.delete()
          partUrlNote.delete()
        }
        val alreadyHave = if (tempFile.isFile) tempFile.length() else 0L
        conn =
            (URL(urlStr).openConnection() as HttpURLConnection).apply {
              requestMethod = "GET"
              instanceFollowRedirects = true
              connectTimeout = 10_000
              readTimeout = 30_000
              setRequestProperty("User-Agent", "OpencodeX-Android/${BuildConfig.VERSION_NAME}")
              setRequestProperty("Accept-Encoding", "identity")
              if (alreadyHave > 0L) setRequestProperty("Range", "bytes=$alreadyHave-")
            }
        val status = conn.responseCode
        var resumeFrom = 0L
        when {
          alreadyHave > 0L && status == 206 -> resumeFrom = alreadyHave
          status == 416 -> {
            // Range start at/behind EOF: the part is either complete (crash
            // between download end and rename) or nonsense.
            val partLen = if (tempFile.isFile) tempFile.length() else 0L
            if (partLen >= minValidBytes) {
              if (destination.exists()) destination.delete()
              if (!tempFile.renameTo(destination)) {
                tempFile.copyTo(destination, overwrite = true)
                tempFile.delete()
              }
              partUrlNote.delete()
              return
            }
            tempFile.delete()
            partUrlNote.delete()
            throw IOException("HTTP 416 for a ${partLen}-byte part (min $minValidBytes)")
          }
          status in 200..299 -> {
            resumeFrom = 0L
            if (alreadyHave > 0L) tempFile.delete()
          }
          status in 400..499 -> {
            tempFile.delete()
            partUrlNote.delete()
            throw IOException("HTTP $status for $urlStr")
          }
          else -> throw IOException("HTTP $status for $urlStr")
        }
        runCatching { partUrlNote.writeText(urlStr) }
        BufferedInputStream(conn.inputStream).use { input ->
          // Positional args only — Java constructors reject named arguments.
          FileOutputStream(tempFile, resumeFrom > 0L).use { output ->
            val buffer = ByteArray(64 * 1024)
            var read: Int
            while (input.read(buffer).also { read = it } != -1) {
              output.write(buffer, 0, read)
            }
            output.flush()
          }
        }
        if (tempFile.length() < minValidBytes) {
          throw IOException("downloaded file too small (${tempFile.length()} bytes)")
        }
        if (destination.exists()) destination.delete()
        if (!tempFile.renameTo(destination)) {
          tempFile.copyTo(destination, overwrite = true)
          tempFile.delete()
        }
        partUrlNote.delete()
        return
      } catch (e: IOException) {
        // Keep the .part (and its URL note) so the next attempt — here or on
        // a later boot — resumes from the byte count we already have.
        lastError = e
        if (attempt < DOWNLOAD_MAX_ATTEMPTS) {
          try {
            Thread.sleep(500L * attempt)
          } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            break
          }
        }
      } finally {
        conn?.disconnect()
      }
    }
    throw lastError ?: IOException("download failed for $urlStr")
  }

  private fun readFully(input: InputStream, buf: ByteArray) {
    var off = 0
    while (off < buf.size) {
      val read = input.read(buf, off, buf.size - off)
      if (read < 0) throw IOException("unexpected EOF inside tar payload")
      off += read
    }
  }

  private fun skipFully(input: InputStream, count: Long) {
    var remaining = count
    val skipBuf = ByteArray(64 * 1024)
    while (remaining > 0) {
      val skipped = input.read(skipBuf, 0, minOf(skipBuf.size.toLong(), remaining).toInt())
      if (skipped < 0) throw IOException("unexpected EOF while skipping tar entry")
      remaining -= skipped
    }
  }

  private fun parseTarString(header: ByteArray, offset: Int, length: Int): String? {
    var end = offset
    val limit = offset + length
    while (end < limit && header[end] != 0.toByte()) end++
    if (end == offset) return null
    return String(header, offset, end - offset, StandardCharsets.UTF_8).trimEnd()
  }

  /** Octal size field: leading zeros/spaces allowed, terminated by space/zero/NUL. */
  private fun parseTarOctal(header: ByteArray, offset: Int, length: Int): Long? {
    var value = 0L
    var any = false
    for (i in offset until offset + length) {
      val b = header[i].toInt() and 0xFF
      if (b == 0 || b == ' '.code) {
        if (any) break else continue
      }
      if (b < '0'.code || b > '7'.code) return null
      any = true
      value = value * 8 + (b - '0'.code)
    }
    return if (any) value else null
  }

  /**
   * Streams a gzipped POSIX/ustar tar archive and returns the bytes of the first regular
   * file whose entry name satisfies [predicate]. Handles ustar name splitting (name +
   * 155-byte prefix), GNU 'L' long-name entries, and reads through other entries without
   * buffering the whole archive. Entry payloads are padded to 512-byte boundaries.
   */
  private fun extractGzipTarEntry(
      tarGz: File,
      predicate: (name: String) -> Boolean,
  ): ByteArray? {
    GZIPInputStream(BufferedInputStream(FileInputStream(tarGz)), 64 * 1024).use { gz ->
      val header = ByteArray(512)
      var longName: String? = null
      while (true) {
        var off = 0
        while (off < 512) {
          val read = gz.read(header, off, 512 - off)
          if (read < 0) {
            if (off == 0) return null
            throw IOException("truncated tar header ($off/512 bytes)")
          }
          off += read
        }
        if (header.all { it == 0.toByte() }) return null // end-of-archive marker
        val size = parseTarOctal(header, 124, 12)
            ?: throw IOException("invalid tar size field for entry")
        val paddedSize = (size + 511) / 512 * 512
        val typeByte = header[156]
        val baseName = parseTarString(header, 0, 100).orEmpty()
        val prefix = parseTarString(header, 345, 155)
        val name = if (!prefix.isNullOrEmpty() && baseName.isNotEmpty()) "$prefix/$baseName" else baseName
        when {
          typeByte == 'L'.code.toByte() -> {
            // GNU long name: the payload is the name of the NEXT entry.
            val buf = ByteArray(size.toInt())
            readFully(gz, buf)
            skipFully(gz, paddedSize - size)
            longName = buf.toString(StandardCharsets.UTF_8).trimEnd('\u0000', '\n')
          }
          (typeByte == '0'.code.toByte() || typeByte == 0.toByte()) -> {
            val effectiveName = longName ?: name
            longName = null
            if (predicate(effectiveName)) {
              val buf = ByteArray(size.toInt())
              readFully(gz, buf)
              return buf
            }
            skipFully(gz, paddedSize)
          }
          else -> {
            longName = null
            skipFully(gz, paddedSize)
          }
        }
      }
    }
  }

  fun ensureResolvConf(usrDir: File, dnsServers: List<String> = emptyList()) {
    val etcDir = File(usrDir, "etc").apply { mkdirs() }
    val resolv = File(etcDir, "resolv.conf")
    // P1-7: prefer the REAL Android DNS servers (ConnectivityManager ->
    // LinkProperties, supplied by RuntimeEnvironment). Networks that block
    // Google/Cloudflare DNS used to break git/apt/model calls because the
    // file was hardcoded to 8.8.8.8 / 1.1.1.1 and never refreshed.
    val servers = dnsServers.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(4)
    val desired = buildString {
      if (servers.isEmpty()) {
        append("nameserver 8.8.8.8\n")
        append("nameserver 1.1.1.1\n")
      } else {
        servers.forEach { append("nameserver ").append(it).append('\n') }
        append("nameserver 8.8.8.8\n") // last-resort fallback after system servers
      }
    }
    val current = runCatching { resolv.readText(StandardCharsets.UTF_8) }.getOrDefault("")
    if (!resolv.isFile || current != desired) {
      resolv.writeText(desired, StandardCharsets.UTF_8)
    }
  }

  private fun shouldBeExecutable(entryName: String, raw: ByteArray): Boolean {
    if (entryName.startsWith("bin/") ||
        entryName.startsWith("libexec/") ||
        entryName.startsWith("lib/apt/methods/")) {
      return true
    }
    // ELF magic: 0x7F 'E' 'L' 'F'
    if (raw.size >= 4 &&
        raw[0] == 0x7F.toByte() &&
        raw[1] == 'E'.code.toByte() &&
        raw[2] == 'L'.code.toByte() &&
        raw[3] == 'F'.code.toByte()) {
      return true
    }
    // Shebang script: #!
    if (raw.size >= 2 && raw[0] == '#'.code.toByte() && raw[1] == '!'.code.toByte()) {
      return true
    }
    return false
  }

  private fun isZipLikeExtension(name: String): Boolean {
    val lower = name.lowercase()
    return lower.endsWith(".apk") ||
        lower.endsWith(".jar") ||
        lower.endsWith(".zip") ||
        lower.endsWith(".aar") ||
        lower.endsWith(".whl") ||
        lower.endsWith(".dex") ||
        lower.endsWith(".png") ||
        lower.endsWith(".jpg") ||
        lower.endsWith(".webp")
  }

  private fun chmod0755(file: File) {
    runCatching { Os.chmod(file.absolutePath, 0b111_101_101) }
        .onFailure { file.setExecutable(true, false) }
  }

  private fun isSymlink(file: File): Boolean =
      runCatching {
        Os.lstat(file.absolutePath)
        true
      }.getOrDefault(false)

  private fun runProcess(
      command: List<String>,
      workingDir: File,
      env: Map<String, String>,
      timeoutSec: Long,
  ): Pair<Int, String> {
    val pb = ProcessBuilder(command).directory(workingDir).redirectErrorStream(true)
    pb.environment().clear()
    pb.environment().putAll(env)
    val proc = pb.start()
    val sb = StringBuilder()
    BufferedReader(InputStreamReader(proc.inputStream, StandardCharsets.UTF_8)).use { reader ->
      var line: String?
      while (reader.readLine().also { line = it } != null && sb.length < 32_000) {
        sb.append(line).append('\n')
      }
    }
    val ok = proc.waitFor(timeoutSec, TimeUnit.SECONDS)
    val code =
        if (ok) proc.exitValue()
        else {
          proc.destroyForcibly()
          124
        }
    return code to sb.toString().trim()
  }
}
