package com.example.engine

import android.system.Os
import com.example.BuildConfig
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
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
   */
  fun installAptAndDpkgHooks(
      usrDir: File,
      homeDir: File,
      bridgeBinary: File,
  ) {
    val prefix = usrDir.absolutePath
    val bridgePath = bridgeBinary.absolutePath
    val binDir = File(usrDir, "bin").apply { mkdirs() }
    val libexecDir = File(usrDir, "libexec/ocodex").apply { mkdirs() }
    val aptConfDir = File(usrDir, "etc/apt/apt.conf.d").apply { mkdirs() }

    val shPath =
        if (File(binDir, "sh").exists()) "$prefix/bin/sh" else "/system/bin/sh"

    // 1. $PREFIX/bin/patch-prefix
    val patchPrefixScript = File(binDir, "patch-prefix")
    patchPrefixScript.writeText(
        """
        #!$shPath
        export PREFIX="$prefix"
        export HOME="${homeDir.absolutePath}"
        exec "$bridgePath" patch-prefix --from="$SOURCE_PKG" --to="$TARGET_PKG" --skip-home="${homeDir.absolutePath}" "${'$'}@"
        """
            .trimIndent() + "\n",
        StandardCharsets.UTF_8,
    )
    chmod0755(patchPrefixScript)

    // 2. $PREFIX/libexec/ocodex/relocate-debs (APT DPkg::Pre-Install-Pkgs hook)
    val relocateHook = File(libexecDir, "relocate-debs")
    relocateHook.writeText(
        """
        #!$shPath
        export PREFIX="$prefix"
        export PATH="$prefix/bin:/system/bin"
        export LD_LIBRARY_PATH="$prefix/lib"
        exec "$bridgePath" relocate-debs --apt --from="$SOURCE_PKG" --to="$TARGET_PKG"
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
                  "$bridgePath" relocate-debs --from="$SOURCE_PKG" --to="$TARGET_PKG" "${'$'}arg" || true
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

  fun ensureResolvConf(usrDir: File) {
    val etcDir = File(usrDir, "etc").apply { mkdirs() }
    val resolv = File(etcDir, "resolv.conf")
    if (!resolv.isFile || resolv.length() == 0L) {
      resolv.writeText("nameserver 8.8.8.8\nnameserver 1.1.1.1\n", StandardCharsets.UTF_8)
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
