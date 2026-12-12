package dev.ocodex.opencode

import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class FsEntry(
    val name: String,
    val path: String,
    val isDir: Boolean,
    val sizeBytes: Long,
    val modifiedMs: Long,
)

data class FsReadResult(
    val path: String,
    val content: String,
    val encoding: String,
    val sizeBytes: Long,
    val truncated: Boolean,
    val editable: Boolean,
)

data class FsSearchHit(
    val path: String,
    val isDir: Boolean,
    val match: String,
    val snippet: String,
)

data class GitStatusResult(
    val available: Boolean,
    val ok: Boolean,
    val dir: String,
    val output: String,
)

data class GitCloneResult(
    val ok: Boolean,
    val name: String,
    val path: String,
    val output: String,
    val error: String,
)

data class GitCommitEntry(
    val hash: String,
    val author: String,
    val timestamp: Long,
    val subject: String,
)

data class GitCommitResult(
    val ok: Boolean,
    val stage: String,
    val output: String,
    val error: String,
)

data class GitOpResult(
    val ok: Boolean,
    val output: String,
    val error: String,
)

data class GitBranchEntry(
    val name: String,
    val current: Boolean,
    val upstream: String,
    val hash: String,
)

data class GitBranchesResult(
    val ok: Boolean,
    val current: String,
    val branches: List<GitBranchEntry>,
    val error: String,
)

data class GitDiscardResult(
    val ok: Boolean,
    val restored: List<String>,
    val removed: List<String>,
    val failures: List<String>,
)

/**
 * Native client for the Go Bridge's workspace tool endpoints (`/api/bridge/...`):
 * file browser/editor, search, attachment ingest and git operations.
 *
 * These endpoints only exist on the local on-device bridge (127.0.0.1:1244);
 * they are never routed through the `/api/opencode/x/` OpenCode relay.
 */
class BridgeWorkspaceClient(
    private val baseUrlProvider: () -> String,
    private val authTokenProvider: () -> String? = { null },
) {

  private fun baseUrl(): String = baseUrlProvider().trimEnd('/')

  private fun endpoint(path: String, vararg query: Pair<String, String>): String {
    val qs =
        if (query.isEmpty()) ""
        else "?" + query.joinToString("&") { (k, v) ->
          "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
        }
    return "${baseUrl()}$path$qs"
  }

  suspend fun listFiles(dir: String): List<FsEntry> =
      withContext(Dispatchers.IO) {
        val body = request("GET", endpoint("/api/bridge/files", "dir" to dir))
        val obj = JSONObject(body)
        val arr = obj.optJSONArray("entries") ?: JSONArray()
        (0 until arr.length()).mapNotNull { i ->
          val e = arr.optJSONObject(i) ?: return@mapNotNull null
          FsEntry(
              name = e.optString("name"),
              path = e.optString("path"),
              isDir = e.optBoolean("isDir"),
              sizeBytes = e.optLong("sizeBytes"),
              modifiedMs = e.optLong("modifiedMs"),
          )
        }
      }

  suspend fun readFile(path: String): FsReadResult =
      withContext(Dispatchers.IO) {
        val body = request("GET", endpoint("/api/bridge/fs/read", "path" to path))
        val obj = JSONObject(body)
        FsReadResult(
            path = obj.optString("path", path),
            content = obj.optString("content"),
            encoding = obj.optString("encoding", "utf8"),
            sizeBytes = obj.optLong("sizeBytes"),
            truncated = obj.optBoolean("truncated"),
            editable = obj.optBoolean("editable"),
        )
      }

  suspend fun writeFile(path: String, content: String) {
    withContext(Dispatchers.IO) {
      val payload = JSONObject().put("path", path).put("content", content)
      request("POST", endpoint("/api/bridge/fs/write"), payload.toString())
      Unit
    }
  }

  suspend fun mkdir(path: String) {
    withContext(Dispatchers.IO) {
      val payload = JSONObject().put("path", path)
      request("POST", endpoint("/api/bridge/fs/mkdir"), payload.toString())
      Unit
    }
  }

  suspend fun deletePath(path: String) {
    withContext(Dispatchers.IO) {
      val payload = JSONObject().put("path", path)
      request("POST", endpoint("/api/bridge/fs/delete"), payload.toString())
      Unit
    }
  }

  suspend fun renamePath(from: String, to: String) {
    withContext(Dispatchers.IO) {
      val payload = JSONObject().put("from", from).put("to", to)
      request("POST", endpoint("/api/bridge/fs/rename"), payload.toString())
      Unit
    }
  }

  suspend fun search(query: String, dir: String, maxResults: Int = 60): List<FsSearchHit> =
      withContext(Dispatchers.IO) {
        val body =
            request(
                "GET",
                endpoint(
                    "/api/bridge/fs/search",
                    "query" to query,
                    "dir" to dir,
                    "maxResults" to maxResults.toString(),
                ),
            )
        val obj = JSONObject(body)
        val arr = obj.optJSONArray("hits") ?: JSONArray()
        (0 until arr.length()).mapNotNull { i ->
          val e = arr.optJSONObject(i) ?: return@mapNotNull null
          FsSearchHit(
              path = e.optString("path"),
              isDir = e.optBoolean("isDir"),
              match = e.optString("match"),
              snippet = e.optString("snippet"),
          )
        }
      }

  suspend fun uploadFile(path: String, bytes: ByteArray) {
    withContext(Dispatchers.IO) {
      val payload =
          JSONObject()
              .put("path", path)
              .put("base64", android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP))
      request(
          "POST",
          endpoint("/api/bridge/fs/upload"),
          payload.toString(),
          readTimeoutMs = 60_000,
      )
      Unit
    }
  }

  suspend fun gitStatus(dir: String): GitStatusResult =
      withContext(Dispatchers.IO) {
        val body = request("GET", endpoint("/api/bridge/git/status", "dir" to dir))
        val obj = JSONObject(body)
        GitStatusResult(
            available = obj.optBoolean("available"),
            ok = obj.optBoolean("ok", false),
            dir = obj.optString("dir", dir),
            output = obj.optString("output").orEmpty(),
        )
      }

  suspend fun gitClone(url: String, name: String = "", timeoutMs: Int = 600_000): GitCloneResult =
      withContext(Dispatchers.IO) {
        val payload =
            JSONObject().put("url", url).put("name", name).put("timeoutMs", timeoutMs)
        val body =
            request(
                "POST",
                endpoint("/api/bridge/git/clone"),
                payload.toString(),
                readTimeoutMs = timeoutMs + 30_000,
            )
        val obj = JSONObject(body)
        GitCloneResult(
            ok = obj.optBoolean("ok", false),
            name = obj.optString("name", name),
            path = obj.optString("path"),
            output = obj.optString("output").orEmpty(),
            error = obj.optString("error").orEmpty(),
        )
      }

  suspend fun gitLog(dir: String, limit: Int = 30): List<GitCommitEntry> =
      withContext(Dispatchers.IO) {
        val body =
            request(
                "GET",
                endpoint(
                    "/api/bridge/git/log",
                    "dir" to dir,
                    "limit" to limit.toString(),
                ),
            )
        val obj = JSONObject(body)
        val arr = obj.optJSONArray("commits") ?: JSONArray()
        (0 until arr.length()).mapNotNull { i ->
          val e = arr.optJSONObject(i) ?: return@mapNotNull null
          GitCommitEntry(
              hash = e.optString("hash"),
              author = e.optString("author"),
              timestamp = e.optLong("timestamp"),
              subject = e.optString("subject"),
          )
        }
      }

  suspend fun gitDiff(dir: String, path: String? = null): String =
      withContext(Dispatchers.IO) {
        val query =
            buildList {
              add("dir" to dir)
              if (!path.isNullOrBlank()) add("path" to path)
            }.toTypedArray()
        val body = request("GET", endpoint("/api/bridge/git/diff", *query))
        JSONObject(body).optString("diff").orEmpty()
      }

  suspend fun gitCommit(dir: String, message: String): GitCommitResult =
      withContext(Dispatchers.IO) {
        val payload = JSONObject().put("message", message).put("dir", dir)
        val body =
            request(
                "POST",
                endpoint("/api/bridge/git/commit"),
                payload.toString(),
                readTimeoutMs = 60_000,
            )
        val obj = JSONObject(body)
        GitCommitResult(
            ok = obj.optBoolean("ok", false),
            stage = obj.optString("stage"),
            output = obj.optString("output").orEmpty(),
            error = obj.optString("error").orEmpty(),
        )
      }

  /** v4.6.0: stage ([unstage]=false) or unstage ([unstage]=true) explicit paths. */
  suspend fun gitStage(dir: String, paths: List<String>, unstage: Boolean): GitOpResult =
      withContext(Dispatchers.IO) {
        val arr = JSONArray()
        paths.forEach { arr.put(it) }
        val payload =
            JSONObject().put("dir", dir).put("paths", arr).put("unstage", unstage)
        val body =
            request(
                "POST",
                endpoint("/api/bridge/git/stage"),
                payload.toString(),
                readTimeoutMs = 60_000,
            )
        val obj = JSONObject(body)
        GitOpResult(
            ok = obj.optBoolean("ok", false),
            output = obj.optString("output").orEmpty(),
            error = obj.optString("error").orEmpty(),
        )
      }

  /** v4.6.0: discard working-tree changes (tracked: restore from index; untracked: delete). */
  suspend fun gitDiscard(dir: String, paths: List<String>): GitDiscardResult =
      withContext(Dispatchers.IO) {
        val arr = JSONArray()
        paths.forEach { arr.put(it) }
        val payload = JSONObject().put("dir", dir).put("paths", arr)
        val body =
            request(
                "POST",
                endpoint("/api/bridge/git/discard"),
                payload.toString(),
                readTimeoutMs = 60_000,
            )
        val obj = JSONObject(body)
        GitDiscardResult(
            ok = obj.optBoolean("ok", false),
            restored = optStringList(obj, "restored"),
            removed = optStringList(obj, "removed"),
            failures = optStringList(obj, "failures"),
        )
      }

  /** v4.6.0: local branches with current/upstream markers. */
  suspend fun gitBranches(dir: String): GitBranchesResult =
      withContext(Dispatchers.IO) {
        val body = request("GET", endpoint("/api/bridge/git/branches", "dir" to dir))
        val obj = JSONObject(body)
        val arr = obj.optJSONArray("branches") ?: JSONArray()
        GitBranchesResult(
            ok = obj.optBoolean("ok", false),
            current = obj.optString("current"),
            branches =
                (0 until arr.length()).mapNotNull { i ->
                  val e = arr.optJSONObject(i) ?: return@mapNotNull null
                  GitBranchEntry(
                      name = e.optString("name"),
                      current = e.optBoolean("current"),
                      upstream = e.optString("upstream"),
                      hash = e.optString("hash"),
                  )
                },
            error = obj.optString("error").orEmpty(),
        )
      }

  /** v4.6.0: switch to an existing branch ([create]=false) or create + checkout one. */
  suspend fun gitBranchOp(dir: String, name: String, create: Boolean, from: String = ""): GitOpResult =
      withContext(Dispatchers.IO) {
        val payload =
            JSONObject()
                .put("dir", dir)
                .put("name", name)
                .put("create", create)
                .put("from", from)
        val body =
            request(
                "POST",
                endpoint("/api/bridge/git/branch"),
                payload.toString(),
                readTimeoutMs = 60_000,
            )
        val obj = JSONObject(body)
        GitOpResult(
            ok = obj.optBoolean("ok", false),
            output = obj.optString("output").orEmpty(),
            error = obj.optString("error").orEmpty(),
        )
      }

  /** v4.6.0: fast-forward pull of the current branch (--ff-only, no surprise merges). */
  suspend fun gitPull(dir: String, timeoutMs: Int = 120_000): GitOpResult =
      withContext(Dispatchers.IO) {
        val payload = JSONObject().put("dir", dir).put("timeoutMs", timeoutMs)
        val body =
            request(
                "POST",
                endpoint("/api/bridge/git/pull"),
                payload.toString(),
                readTimeoutMs = timeoutMs + 30_000,
            )
        val obj = JSONObject(body)
        GitOpResult(
            ok = obj.optBoolean("ok", false),
            output = obj.optString("output").orEmpty(),
            error = obj.optString("error").orEmpty(),
        )
      }

  /** v4.6.0: push the current branch (first push falls back to `-u origin <branch>`). */
  suspend fun gitPush(dir: String, timeoutMs: Int = 120_000): GitOpResult =
      withContext(Dispatchers.IO) {
        val payload = JSONObject().put("dir", dir).put("timeoutMs", timeoutMs)
        val body =
            request(
                "POST",
                endpoint("/api/bridge/git/push"),
                payload.toString(),
                readTimeoutMs = timeoutMs + 30_000,
            )
        val obj = JSONObject(body)
        GitOpResult(
            ok = obj.optBoolean("ok", false),
            output = obj.optString("output").orEmpty(),
            error = obj.optString("error").orEmpty(),
        )
      }

  private fun optStringList(obj: JSONObject, key: String): List<String> {
    val arr = obj.optJSONArray(key) ?: return emptyList()
    return (0 until arr.length()).mapNotNull { i ->
      val v = arr.opt(i)
      if (v is String) v else null
    }
  }

  private fun request(
      method: String,
      urlStr: String,
      jsonBody: String? = null,
      readTimeoutMs: Int = 20_000,
  ): String {
    var conn: HttpURLConnection? = null
    try {
      conn =
          (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 8_000
            readTimeout = readTimeoutMs
            useCaches = false
            setRequestProperty("Accept", "application/json")
            val token = authTokenProvider()?.trim().orEmpty()
            if (token.isNotEmpty()) {
              setRequestProperty("Authorization", "Bearer $token")
            }
            if (jsonBody != null) {
              doOutput = true
              setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
          }
      if (jsonBody != null) {
        OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
          writer.write(jsonBody)
          writer.flush()
        }
      }
      val status = conn.responseCode
      val stream =
          if (status in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
      val body =
          if (stream != null) {
            BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
          } else {
            ""
          }
      if (status !in 200..299) {
        val detail =
            runCatching { JSONObject(body.trim()).optString("error") }
                .getOrDefault("")
                .ifBlank { "HTTP $status" }
        throw OpenCodeApiException(status, detail)
      }
      return body
    } finally {
      conn?.disconnect()
    }
  }
}
