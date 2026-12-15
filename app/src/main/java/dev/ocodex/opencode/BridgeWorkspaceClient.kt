package dev.ocodex.opencode

import dev.ocodex.engine.CloudPullResult
import dev.ocodex.engine.CloudPushResult
import dev.ocodex.engine.CloudWorkflowRun
import dev.ocodex.engine.CloudWorkspaceParser
import dev.ocodex.engine.CloudWorkspaceStatus
import dev.ocodex.engine.GitHubRateLimitInfo
import dev.ocodex.engine.GitHubRepoInfo
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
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

data class BridgeControlEvent(
    val id: String,
    val action: String, // close_app | schedule_clock | cancel_clock | job_completed
    val reason: String = "",
    val mode: String = "",
    val label: String = "",
    val prompt: String = "",
    val delayMinutes: Int = 0,
    val jobId: String = "",
    val clockId: String = "",
    val exitCode: Int = 0,
    val durationMs: Long = 0L,
    val outputTail: String = "",
    val command: String = "",
    val closeAfterWake: Boolean = false,
    val sessionTarget: String = "same_session",
    val sessionTitle: String = "",
    val createdAtMs: Long = 0L,
) {
  companion object {
    fun fromJson(o: JSONObject): BridgeControlEvent =
        BridgeControlEvent(
            id = o.optString("id"),
            action = o.optString("action"),
            reason = o.optString("reason"),
            mode = o.optString("mode"),
            label = o.optString("label"),
            prompt = o.optString("prompt"),
            delayMinutes = o.optInt("delayMinutes", 0),
            jobId = o.optString("jobId"),
            clockId = o.optString("clockId"),
            exitCode = o.optInt("exitCode", 0),
            durationMs = o.optLong("durationMs", 0L),
            outputTail = o.optString("outputTail"),
            command = o.optString("command"),
            closeAfterWake = o.optBoolean("closeAfterWake", false),
            sessionTarget = o.optString("sessionTarget", "same_session"),
            sessionTitle = o.optString("sessionTitle"),
            createdAtMs = o.optLong("createdAtMs", 0L),
        )
  }
}

data class BackgroundJobInfo(
    val id: String,
    val command: String,
    val dir: String,
    val status: String,
    val exitCode: Int,
    val startedAtMs: Long,
    val endedAtMs: Long,
    val durationMs: Long,
    val outputTail: String,
    val wakePrompt: String,
    val wakeLabel: String,
) {
  val isRunning: Boolean
    get() = status == "running"

  companion object {
    fun fromJson(o: JSONObject): BackgroundJobInfo =
        BackgroundJobInfo(
            id = o.optString("id"),
            command = o.optString("command"),
            dir = o.optString("dir"),
            status = o.optString("status"),
            exitCode = o.optInt("exitCode", 0),
            startedAtMs = o.optLong("startedAtMs", 0L),
            endedAtMs = o.optLong("endedAtMs", 0L),
            durationMs = o.optLong("durationMs", 0L),
            outputTail = o.optString("outputTail"),
            wakePrompt = o.optString("wakePrompt"),
            wakeLabel = o.optString("wakeLabel"),
        )
  }
}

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

  /** v4.7.0: streams a single workspace file from `/api/bridge/fs/raw` into [output]. */
  suspend fun downloadFileTo(path: String, output: OutputStream): Long =
      withContext(Dispatchers.IO) {
        streamDownload(endpoint("/api/bridge/fs/raw", "path" to path), output)
      }

  /** v4.7.0: streams a folder or entire workspace as a ZIP from `/api/bridge/fs/zip`. */
  suspend fun downloadZipTo(
      dir: String,
      output: OutputStream,
      includeJunk: Boolean = false,
  ): Long =
      withContext(Dispatchers.IO) {
        val url =
            endpoint(
                "/api/bridge/fs/zip",
                "path" to dir,
                "includeJunk" to if (includeJunk) "1" else "0",
            )
        streamDownload(url, output, readTimeoutMs = 120_000)
      }

  /** v4.7.0: starts a detached local background job for Light Sleep watching. */
  suspend fun startBackgroundJob(
      command: String,
      dir: String,
      wakePrompt: String = "",
      wakeLabel: String = "",
      maxMinutes: Int = 60,
  ): BackgroundJobInfo =
      withContext(Dispatchers.IO) {
        val payload =
            JSONObject()
                .put("command", command)
                .put("dir", dir)
                .put("wakePrompt", wakePrompt)
                .put("wakeLabel", wakeLabel)
                .put("maxMinutes", maxMinutes)
        val body = request("POST", endpoint("/api/bridge/jobs/start"), payload.toString(), readTimeoutMs = 20_000)
        val obj = JSONObject(body)
        BackgroundJobInfo.fromJson(obj.getJSONObject("job"))
      }

  suspend fun listBackgroundJobs(): List<BackgroundJobInfo> =
      withContext(Dispatchers.IO) {
        val body = request("GET", endpoint("/api/bridge/jobs"))
        val arr = JSONObject(body).optJSONArray("jobs") ?: JSONArray()
        (0 until arr.length()).mapNotNull { i ->
          arr.optJSONObject(i)?.let(BackgroundJobInfo::fromJson)
        }
      }

  suspend fun killBackgroundJob(id: String) {
    withContext(Dispatchers.IO) {
      val payload = JSONObject().put("id", id)
      request("POST", endpoint("/api/bridge/jobs/kill"), payload.toString())
      Unit
    }
  }

  // ---- v5.0.0: Agent Swarm Engine ----

  suspend fun getSwarmState(): dev.ocodex.engine.SwarmSnapshot =
      withContext(Dispatchers.IO) {
        val body = request("GET", endpoint("/api/bridge/swarm/state"))
        val obj = JSONObject(body)
        dev.ocodex.engine.SwarmSnapshot.fromJson(obj.optJSONObject("swarm") ?: obj)
      }

  suspend fun dispatchSwarmTask(
      title: String,
      goal: String,
      dir: String = "",
      commands: List<String> = emptyList(),
      autoMatchPlaybook: Boolean = true,
      maxRetries: Int = 5,
      wakeOnDeadEnd: Boolean = true,
      wakeOnComplete: Boolean = false,
      sessionTarget: String = "same_session",
      sessionTitle: String = "",
  ): dev.ocodex.engine.SwarmTask =
      withContext(Dispatchers.IO) {
        val cmdArr = JSONArray()
        commands.filter { it.isNotBlank() }.forEach { cmdArr.put(it.trim()) }
        val payload =
            JSONObject()
                .put("title", title)
                .put("goal", goal)
                .put("dir", dir)
                .put("commands", cmdArr)
                .put("autoMatchPlaybook", autoMatchPlaybook)
                .put("maxRetries", maxRetries)
                .put("wakeOnDeadEnd", wakeOnDeadEnd)
                .put("wakeOnComplete", wakeOnComplete)
                .put("sessionTarget", sessionTarget)
                .put("sessionTitle", sessionTitle)
        val body = request("POST", endpoint("/api/bridge/swarm/tasks"), payload.toString())
        val obj = JSONObject(body)
        dev.ocodex.engine.SwarmTask.fromJson(obj.getJSONObject("task"))
      }

  suspend fun cancelSwarmTask(id: String) {
    withContext(Dispatchers.IO) {
      request("POST", endpoint("/api/bridge/swarm/tasks/cancel"), JSONObject().put("id", id).toString())
      Unit
    }
  }

  suspend fun retrySwarmTask(id: String): dev.ocodex.engine.SwarmTask =
      withContext(Dispatchers.IO) {
        val body = request("POST", endpoint("/api/bridge/swarm/tasks/retry"), JSONObject().put("id", id).toString())
        dev.ocodex.engine.SwarmTask.fromJson(JSONObject(body).getJSONObject("task"))
      }

  suspend fun deleteSwarmTask(id: String) {
    withContext(Dispatchers.IO) {
      request("POST", endpoint("/api/bridge/swarm/tasks/delete"), JSONObject().put("id", id).toString())
      Unit
    }
  }

  suspend fun learnSwarm(
      kind: String, // do | dont | observe | recipe | note
      recipeKind: String = "",
      title: String = "",
      goal: String = "",
      triggers: List<String> = emptyList(),
      command: String = "",
      commands: List<String> = emptyList(),
      filePath: String = "",
      oldSnippet: String = "",
      newSnippet: String = "",
      verifyCommand: String = "",
      whyNote: String = "",
      fixesErrorSignature: String = "",
      errorSignature: String = "",
      reason: String = "",
      output: String = "",
      isError: Boolean = false,
      durationMs: Long = 0L,
      source: String = "",
  ) {
    withContext(Dispatchers.IO) {
      val payload =
          JSONObject()
              .put("kind", kind)
              .put("recipeKind", recipeKind)
              .put("title", title)
              .put("goal", goal)
              .put("command", command)
              .put("filePath", filePath)
              .put("oldSnippet", oldSnippet)
              .put("newSnippet", newSnippet)
              .put("verifyCommand", verifyCommand)
              .put("whyNote", whyNote)
              .put("fixesErrorSignature", fixesErrorSignature)
              .put("errorSignature", errorSignature)
              .put("reason", reason)
              .put("output", output)
              .put("isError", isError)
              .put("durationMs", durationMs)
              .put("source", source)
      if (triggers.isNotEmpty()) {
        val arr = JSONArray()
        triggers.filter { it.isNotBlank() }.forEach { arr.put(it.trim()) }
        payload.put("triggers", arr)
      }
      if (commands.isNotEmpty()) {
        val arr = JSONArray()
        commands.filter { it.isNotBlank() }.forEach { arr.put(it.trim()) }
        payload.put("commands", arr)
      }
      request("POST", endpoint("/api/bridge/swarm/learn"), payload.toString())
      Unit
    }
  }

  suspend fun searchSwarm(query: String, limit: Int = 6): dev.ocodex.engine.SwarmSearchResult =
      withContext(Dispatchers.IO) {
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val clamped = limit.coerceIn(1, 20)
        val body = request("GET", endpoint("/api/bridge/swarm/search?q=$encoded&limit=$clamped"))
        val obj = JSONObject(body)
        dev.ocodex.engine.SwarmSearchResult.fromJson(obj.optJSONObject("results") ?: obj)
      }

  suspend fun deleteSwarmPlaybookEntry(id: String) {
    withContext(Dispatchers.IO) {
      request("POST", endpoint("/api/bridge/swarm/playbook/delete"), JSONObject().put("id", id).toString())
      Unit
    }
  }

  suspend fun clearSwarmNotes() {
    withContext(Dispatchers.IO) {
      request("POST", endpoint("/api/bridge/swarm/notes/clear"), "{}")
      Unit
    }
  }

  suspend fun setSwarmConfig(
      workerCount: Int? = null,
      autoLearnEnabled: Boolean? = null,
      autoRecoverBgJobs: Boolean? = null,
  ): dev.ocodex.engine.SwarmSnapshot =
      withContext(Dispatchers.IO) {
        val payload = JSONObject()
        if (workerCount != null) payload.put("workerCount", workerCount)
        if (autoLearnEnabled != null) payload.put("autoLearnEnabled", autoLearnEnabled)
        if (autoRecoverBgJobs != null) payload.put("autoRecoverBgJobs", autoRecoverBgJobs)
        val body = request("POST", endpoint("/api/bridge/swarm/config"), payload.toString())
        val obj = JSONObject(body)
        dev.ocodex.engine.SwarmSnapshot.fromJson(obj.optJSONObject("swarm") ?: obj)
      }

  /**
   * v4.7.0: connects to `/api/bridge/control/events` (SSE) and delivers every
   * control event (AI close request, Agent Clock schedule, local job completion)
   * until cancelled or the bridge closes.
   */
  suspend fun streamControlEvents(onEvent: (BridgeControlEvent) -> Unit) =
      withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
          conn =
              (URL(endpoint("/api/bridge/control/events")).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8_000
                readTimeout = 0
                useCaches = false
                setRequestProperty("Accept", "text/event-stream")
                val token = authTokenProvider()?.trim().orEmpty()
                if (token.isNotEmpty()) {
                  setRequestProperty("Authorization", "Bearer $token")
                }
              }
          if (conn.responseCode !in 200..299) {
            throw OpenCodeApiException(conn.responseCode, "control stream HTTP ${conn.responseCode}")
          }
          BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
            while (isActive) {
              val raw = reader.readLine() ?: break
              val trimmed = raw.trim()
              if (!trimmed.startsWith("data:")) continue
              val payload = trimmed.removePrefix("data:").trim()
              if (payload.isEmpty()) continue
              val obj = runCatching { JSONObject(payload) }.getOrNull() ?: continue
              onEvent(BridgeControlEvent.fromJson(obj))
            }
          }
        } finally {
          conn?.disconnect()
        }
      }

  private fun streamDownload(
      urlStr: String,
      output: OutputStream,
      readTimeoutMs: Int = 60_000,
  ): Long {
    var conn: HttpURLConnection? = null
    try {
      conn =
          (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8_000
            readTimeout = readTimeoutMs
            useCaches = false
            val token = authTokenProvider()?.trim().orEmpty()
            if (token.isNotEmpty()) {
              setRequestProperty("Authorization", "Bearer $token")
            }
          }
      val status = conn.responseCode
      if (status !in 200..299) {
        val errBody =
            conn.errorStream?.let { s ->
              BufferedReader(InputStreamReader(s, Charsets.UTF_8)).use { it.readText() }
            }.orEmpty()
        val detail =
            runCatching { JSONObject(errBody.trim()).optString("error") }
                .getOrDefault("")
                .ifBlank { "HTTP $status" }
        throw OpenCodeApiException(status, detail)
      }
      var total = 0L
      val buf = ByteArray(16 * 1024)
      conn.inputStream.use { input ->
        while (true) {
          val n = input.read(buf)
          if (n <= 0) break
          output.write(buf, 0, n)
          total += n
        }
      }
      output.flush()
      return total
    } finally {
      conn?.disconnect()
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

  /**
   * v5.2.0: `dir` optionally selects the parent folder to clone into (the
   * current chat's directory). Blank = the bridge's workspace root (unchanged
   * legacy behavior).
   */
  suspend fun gitClone(
      url: String,
      name: String = "",
      timeoutMs: Int = 600_000,
      dir: String = "",
  ): GitCloneResult =
      withContext(Dispatchers.IO) {
        val payload =
            JSONObject()
                .put("url", url)
                .put("name", name)
                .put("timeoutMs", timeoutMs)
                .put("dir", dir.trim())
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

  // ---- v5.3.0: OpencodeX GitHub Workspace Automation ----

  private fun parseGitHubStatusObj(obj: JSONObject): CloudWorkspaceStatus =
      CloudWorkspaceParser.parseStatus(obj.optJSONObject("github") ?: obj.optJSONObject("cloud"))

  suspend fun getGitHubStatus(): CloudWorkspaceStatus =
      withContext(Dispatchers.IO) {
        val body = request("GET", endpoint("/api/bridge/github/status"), readTimeoutMs = 15_000)
        parseGitHubStatusObj(JSONObject(body))
      }

  suspend fun connectGitHub(
      pat: String,
      mainUrl: String,
      pushCooldownSeconds: Int = CloudWorkspaceStatus.DEFAULT_PUSH_COOLDOWN_SECONDS,
  ): CloudWorkspaceStatus =
      withContext(Dispatchers.IO) {
        val payload =
            JSONObject()
                .put("pat", pat.trim())
                .put("mainUrl", mainUrl.trim())
                .put(
                    "pushCooldownSeconds",
                    pushCooldownSeconds.coerceIn(
                        CloudWorkspaceStatus.MIN_PUSH_COOLDOWN_SECONDS,
                        CloudWorkspaceStatus.MAX_PUSH_COOLDOWN_SECONDS,
                    ),
                )
        val body =
            request(
                "POST",
                endpoint("/api/bridge/github/connect"),
                payload.toString(),
                readTimeoutMs = 30_000,
            )
        parseGitHubStatusObj(JSONObject(body))
      }

  suspend fun listGitHubRepos(): Pair<List<GitHubRepoInfo>, CloudWorkspaceStatus> =
      withContext(Dispatchers.IO) {
        val body = request("GET", endpoint("/api/bridge/github/repos"), readTimeoutMs = 30_000)
        val obj = JSONObject(body)
        CloudWorkspaceParser.parseRepos(obj.optJSONArray("repos")) to parseGitHubStatusObj(obj)
      }

  suspend fun lockGitHubRepo(
      repoFullName: String,
      defaultBranch: String = "main",
      pushCooldownSeconds: Int = CloudWorkspaceStatus.DEFAULT_PUSH_COOLDOWN_SECONDS,
      executionMode: String = CloudWorkspaceStatus.MODE_GITHUB,
  ): CloudWorkspaceStatus =
      withContext(Dispatchers.IO) {
        val payload =
            JSONObject()
                .put("repoFullName", repoFullName.trim())
                .put("defaultBranch", defaultBranch.trim().ifBlank { "main" })
                .put(
                    "pushCooldownSeconds",
                    pushCooldownSeconds.coerceIn(
                        CloudWorkspaceStatus.MIN_PUSH_COOLDOWN_SECONDS,
                        CloudWorkspaceStatus.MAX_PUSH_COOLDOWN_SECONDS,
                    ),
                )
                .put("executionMode", executionMode)
        val body =
            request(
                "POST",
                endpoint("/api/bridge/github/lock"),
                payload.toString(),
                readTimeoutMs = 30_000,
            )
        parseGitHubStatusObj(JSONObject(body))
      }

  suspend fun unlockGitHubRepo(): CloudWorkspaceStatus =
      withContext(Dispatchers.IO) {
        val body =
            request(
                "POST",
                endpoint("/api/bridge/github/unlock"),
                "{}",
                readTimeoutMs = 15_000,
            )
        parseGitHubStatusObj(JSONObject(body))
      }

  suspend fun setGitHubExecutionMode(executionMode: String): CloudWorkspaceStatus =
      withContext(Dispatchers.IO) {
        val payload = JSONObject().put("executionMode", executionMode.trim().lowercase())
        val body =
            request(
                "POST",
                endpoint("/api/bridge/github/mode"),
                payload.toString(),
                readTimeoutMs = 15_000,
            )
        parseGitHubStatusObj(JSONObject(body))
      }

  suspend fun setGitHubPushCooldown(seconds: Int): CloudWorkspaceStatus =
      withContext(Dispatchers.IO) {
        val clamped =
            seconds.coerceIn(
                CloudWorkspaceStatus.MIN_PUSH_COOLDOWN_SECONDS,
                CloudWorkspaceStatus.MAX_PUSH_COOLDOWN_SECONDS,
            )
        val payload = JSONObject().put("pushCooldownSeconds", clamped)
        val body =
            request(
                "POST",
                endpoint("/api/bridge/github/cooldown"),
                payload.toString(),
                readTimeoutMs = 15_000,
            )
        parseGitHubStatusObj(JSONObject(body))
      }

  suspend fun refreshGitHubRateLimit(): Pair<GitHubRateLimitInfo, CloudWorkspaceStatus> =
      withContext(Dispatchers.IO) {
        val body =
            request("GET", endpoint("/api/bridge/github/rate-limit"), readTimeoutMs = 15_000)
        val obj = JSONObject(body)
        CloudWorkspaceParser.parseRateLimit(obj.optJSONObject("rateLimit")) to
            parseGitHubStatusObj(obj)
      }

  suspend fun pushGitHubWorkspace(
      dir: String = "",
      message: String = "",
  ): Pair<CloudPushResult, CloudWorkspaceStatus> =
      withContext(Dispatchers.IO) {
        val payload =
            JSONObject()
                .put("dir", dir.trim())
                .put("message", message.trim())
        val body =
            request(
                "POST",
                endpoint("/api/bridge/github/push"),
                payload.toString(),
                readTimeoutMs = 120_000,
            )
        val obj = JSONObject(body)
        CloudWorkspaceParser.parsePushResult(obj.optJSONObject("result")) to
            parseGitHubStatusObj(obj)
      }

  suspend fun dispatchGitHubWorkflow(
      workflow: String = "",
      ref: String = "",
  ): Pair<String, CloudWorkspaceStatus> =
      withContext(Dispatchers.IO) {
        val payload =
            JSONObject()
                .put("workflow", workflow.trim())
                .put("ref", ref.trim())
        val body =
            request(
                "POST",
                endpoint("/api/bridge/github/dispatch"),
                payload.toString(),
                readTimeoutMs = 30_000,
            )
        val obj = JSONObject(body)
        obj.optString("message", "Workflow dispatched") to parseGitHubStatusObj(obj)
      }

  suspend fun listGitHubRuns(limit: Int = 8): Pair<List<CloudWorkflowRun>, CloudWorkspaceStatus> =
      withContext(Dispatchers.IO) {
        val body =
            request(
                "GET",
                endpoint("/api/bridge/github/runs?limit=${limit.coerceIn(1, 20)}"),
                readTimeoutMs = 30_000,
            )
        val obj = JSONObject(body)
        CloudWorkspaceParser.parseRuns(obj.optJSONArray("runs")) to parseGitHubStatusObj(obj)
      }

  /**
   * Preserves v5.2.0 Project Spaces: `buildDir` optionally selects the active
   * project/chat folder where compiled build artifacts are extracted
   * (`<buildDir>/github_builds/run_<id>`). Non-destructive — never purges the repo.
   */
  suspend fun pullGitHubWorkspace(
      runId: Long = 0L,
      sourceDir: String = "",
      buildDir: String = "",
  ): Pair<CloudPullResult, CloudWorkspaceStatus> =
      withContext(Dispatchers.IO) {
        val payload =
            JSONObject()
                .put("runId", runId)
                .put("sourceDir", sourceDir.trim())
                .put("buildDir", buildDir.trim())
        val body =
            request(
                "POST",
                endpoint("/api/bridge/github/pull"),
                payload.toString(),
                readTimeoutMs = 180_000,
            )
        val obj = JSONObject(body)
        CloudWorkspaceParser.parsePullResult(obj.optJSONObject("result")) to
            parseGitHubStatusObj(obj)
      }

  suspend fun disconnectGitHub(): CloudWorkspaceStatus =
      withContext(Dispatchers.IO) {
        val body =
            request(
                "POST",
                endpoint("/api/bridge/github/disconnect"),
                "{}",
                readTimeoutMs = 15_000,
            )
        parseGitHubStatusObj(JSONObject(body))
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
