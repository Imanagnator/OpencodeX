package dev.ocodex.engine

import android.content.Context
import android.net.Uri
import dev.ocodex.opencode.BridgeWorkspaceClient
import java.io.File
import java.io.FileInputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Exports single workspace files or whole directories/workspaces (as ZIP) into
 * any Android Storage Access Framework [Uri] chosen by the user — zero storage
 * permissions required. Streams directly through the local Go bridge when live,
 * or directly from the app-private directory (canonical jail-checked) when the
 * bridge is stopped.
 */
object WorkspaceExporter {
  private val SKIPPED_JUNK_DIRS =
      setOf(
          ".git",
          "node_modules",
          "__pycache__",
          ".gradle",
          "build",
          "dist",
          ".cache",
          ".venv",
          "venv",
          ".mypy_cache",
      )

  private const val MAX_ZIP_FILES = 2500
  private const val MAX_ZIP_BYTES = 150L * 1024L * 1024L

  fun suggestedExportName(sourcePath: String, isDir: Boolean): String {
    val base = File(sourcePath).name.ifBlank { "workspace" }
    return if (isDir) "$base.zip" else base
  }

  fun mimeTypeFor(sourcePath: String, isDir: Boolean): String {
    if (isDir) return "application/zip"
    return when (sourcePath.substringAfterLast('.', "").lowercase()) {
      "png" -> "image/png"
      "jpg", "jpeg" -> "image/jpeg"
      "gif" -> "image/gif"
      "webp" -> "image/webp"
      "svg" -> "image/svg+xml"
      "pdf" -> "application/pdf"
      "zip" -> "application/zip"
      "apk" -> "application/vnd.android.package-archive"
      "json" -> "application/json"
      "md", "markdown" -> "text/markdown"
      "html", "htm" -> "text/html"
      "css" -> "text/css"
      "csv" -> "text/csv"
      "txt", "log", "kt", "java", "py", "go", "js", "ts", "sh", "yaml", "yml", "xml", "toml" -> "text/plain"
      else -> "application/octet-stream"
    }
  }

  suspend fun exportToUri(
      context: Context,
      bridgeClient: BridgeWorkspaceClient,
      useBridge: Boolean,
      sourcePath: String,
      isDir: Boolean,
      destUri: Uri,
      includeJunk: Boolean = false,
  ): Result<Long> =
      withContext(Dispatchers.IO) {
        runCatching {
          val out =
              context.contentResolver.openOutputStream(destUri, "w")
                  ?: error("Could not open destination for writing")
          out.use { stream ->
            if (useBridge) {
              if (isDir) {
                bridgeClient.downloadZipTo(sourcePath, stream, includeJunk = includeJunk)
              } else {
                bridgeClient.downloadFileTo(sourcePath, stream)
              }
            } else {
              exportDirectFromLocalJail(context, sourcePath, isDir, stream, includeJunk)
            }
          }
        }
      }

  private fun exportDirectFromLocalJail(
      context: Context,
      sourcePath: String,
      isDir: Boolean,
      output: OutputStream,
      includeJunk: Boolean,
  ): Long {
    val homeCanonical = RuntimeEnvironment.homeDir(context).canonicalFile
    val target = File(sourcePath).canonicalFile
    require(
        target.path == homeCanonical.path ||
            target.path.startsWith(homeCanonical.path + File.separator),
    ) { "Path is outside private app home" }
    require(target.exists()) { "Source path no longer exists" }

    if (!isDir) {
      require(target.isFile) { "Expected a file" }
      var copied = 0L
      val buf = ByteArray(16 * 1024)
      FileInputStream(target).use { input ->
        while (true) {
          val n = input.read(buf)
          if (n <= 0) break
          output.write(buf, 0, n)
          copied += n
        }
      }
      output.flush()
      return copied
    }

    require(target.isDirectory) { "Expected a directory" }
    var fileCount = 0
    var totalBytes = 0L
    val rootCanonicalPath = target.canonicalPath

    ZipOutputStream(output).use { zos ->
      fun walk(dir: File, relPrefix: String) {
        val children = dir.listFiles()?.sortedBy { it.name.lowercase() } ?: return
        for (child in children) {
          // Skip symlinks (canonical path diverges from parent+name)
          val childCanonical = runCatching { child.canonicalFile }.getOrNull() ?: continue
          if (!childCanonical.path.startsWith(rootCanonicalPath + File.separator)) continue
          val rel = if (relPrefix.isEmpty()) child.name else "$relPrefix/${child.name}"
          if (child.isDirectory) {
            if (!includeJunk && child.name in SKIPPED_JUNK_DIRS) continue
            walk(child, rel)
          } else if (child.isFile) {
            fileCount++
            require(fileCount <= MAX_ZIP_FILES) { "Directory exceeds $MAX_ZIP_FILES-file archive limit" }
            totalBytes += child.length()
            require(totalBytes <= MAX_ZIP_BYTES) { "Directory exceeds 150 MB archive limit" }
            zos.putNextEntry(ZipEntry(rel))
            FileInputStream(child).use { it.copyTo(zos) }
            zos.closeEntry()
          }
        }
      }
      walk(target, "")
      zos.finish()
    }
    return totalBytes
  }
}
