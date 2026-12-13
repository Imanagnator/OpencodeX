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

class OpenCodeApiException(
    val statusCode: Int,
    override val message: String,
) : IOException(message)

/**
 * Pure Native HTTP client talking directly to OpenCode v2.4.6's local (or remote) HTTP server.
 * Zero WebView, zero mocks, zero proxy layers — direct `/api/...` protocol calls.
 *
 * Auth: OpenCode 2.4.x serves HTTP Basic auth (username `opencode`). When talking through the
 * local bridge, the bridge injects those credentials upstream and the app only sends its bridge
 * Bearer token. When talking to a remote OpenCode server directly, `basicPasswordProvider`
 * supplies the server password and the client sends `Authorization: Basic ...` itself.
 */
class OpenCodeApiClient(
    private val baseUrlProvider: () -> String,
    private val authTokenProvider: () -> String? = { null },
    private val useBridgePrefixProvider: () -> Boolean = { false },
    private val basicPasswordProvider: () -> String? = { null },
) {

  private fun baseUrl(): String = baseUrlProvider().trimEnd('/')

  private fun locationQuery(directory: String?): String {
    if (directory.isNullOrBlank()) return ""
    val encoded = URLEncoder.encode(directory, "UTF-8")
    return "location%5Bdirectory%5D=$encoded"
  }

  private fun buildUrl(path: String, vararg queryPairs: String): String {
    val routedPath =
        if (useBridgePrefixProvider() && path.startsWith("/api/")) {
          "/api/opencode/x/" + path.removePrefix("/api/")
        } else {
          path
        }
    val nonEmpty = queryPairs.filter { it.isNotBlank() }
    val qs = if (nonEmpty.isEmpty()) "" else "?" + nonEmpty.joinToString("&")
    return "${baseUrl()}$routedPath$qs"
  }

  suspend fun getServerInfo(): OpenCodeServerInfo =
      withContext(Dispatchers.IO) {
        val body = request("GET", buildUrl("/api/info"))
        OpenCodeJsonParser.parseServerInfo(body)
      }

  suspend fun listAgents(directory: String?): List<OpenCodeAgent> =
      withContext(Dispatchers.IO) {
        val body = request("GET", buildUrl("/api/agent", locationQuery(directory)))
        OpenCodeJsonParser.parseAgents(body)
      }

  suspend fun listModels(directory: String?): List<OpenCodeModel> =
      withContext(Dispatchers.IO) {
        val body = request("GET", buildUrl("/api/model", locationQuery(directory)))
        OpenCodeJsonParser.parseModels(body)
      }

  suspend fun getDefaultModel(directory: String?): OpenCodeModel? =
      withContext(Dispatchers.IO) {
        val body = request("GET", buildUrl("/api/model/default", locationQuery(directory)))
        OpenCodeJsonParser.parseSingleModel(body)
      }

  suspend fun listProviders(directory: String?): List<OpenCodeProvider> =
      withContext(Dispatchers.IO) {
        val body = request("GET", buildUrl("/api/provider", locationQuery(directory)))
        OpenCodeJsonParser.parseProviders(body)
      }

  suspend fun listSessions(directory: String?): List<OpenCodeSession> =
      withContext(Dispatchers.IO) {
        val body =
            request(
                "GET",
                buildUrl("/api/session", locationQuery(directory), "order=desc", "archived=false"),
            )
        OpenCodeJsonParser.parseSessions(body)
      }

  suspend fun createSession(
      directory: String?,
      title: String? = null,
      agentId: String? = null,
      modelRef: OpenCodeModelRef? = null,
  ): OpenCodeSession =
      withContext(Dispatchers.IO) {
        val payload = JSONObject()
        if (!title.isNullOrBlank()) payload.put("title", title)
        if (!directory.isNullOrBlank()) {
          payload.put("location", JSONObject().put("directory", directory))
        }
        if (!agentId.isNullOrBlank()) payload.put("agent", agentId)
        if (modelRef != null) {
          payload.put(
              "model",
              JSONObject()
                  .put("providerID", modelRef.providerID)
                  .put("id", modelRef.id)
                  .apply { modelRef.variant?.let { put("variant", it) } },
          )
        }
        val body = request("POST", buildUrl("/api/session"), payload.toString())
        OpenCodeJsonParser.parseSingleSession(body)
      }

  suspend fun deleteSession(sessionID: String) =
      withContext(Dispatchers.IO) {
        request("DELETE", buildUrl("/api/session/$sessionID"))
        Unit
      }

  suspend fun getSessionMessages(sessionID: String): List<OpenCodeMessage> =
      withContext(Dispatchers.IO) {
        val body = request("GET", buildUrl("/api/session/$sessionID/message"))
        OpenCodeJsonParser.parseMessages(body, fallbackSessionId = sessionID)
      }

  suspend fun sendPrompt(sessionID: String, text: String, directory: String?) =
      withContext(Dispatchers.IO) {
        val payload = JSONObject().put("text", text)
        request(
            "POST",
            buildUrl("/api/session/$sessionID/prompt", locationQuery(directory)),
            payload.toString(),
        )
        Unit
      }

  suspend fun selectAgent(sessionID: String, agentId: String) =
      withContext(Dispatchers.IO) {
        val payload = JSONObject().put("agent", agentId)
        request("POST", buildUrl("/api/session/$sessionID/agent"), payload.toString())
        Unit
      }

  suspend fun selectModel(sessionID: String, modelRef: OpenCodeModelRef) =
      withContext(Dispatchers.IO) {
        val modelObj =
            JSONObject()
                .put("providerID", modelRef.providerID)
                .put("id", modelRef.id)
                .apply { modelRef.variant?.let { put("variant", it) } }
        val payload = JSONObject().put("model", modelObj)
        request("POST", buildUrl("/api/session/$sessionID/model"), payload.toString())
        Unit
      }

  suspend fun interruptSession(sessionID: String) =
      withContext(Dispatchers.IO) {
        request("POST", buildUrl("/api/session/$sessionID/interrupt"), "{}")
        Unit
      }

  suspend fun getSessionDiffs(sessionID: String): List<OpenCodeFileDiff> =
      withContext(Dispatchers.IO) {
        val body = request("GET", buildUrl("/api/session/$sessionID/diff"))
        OpenCodeJsonParser.parseDiffs(body)
      }

  suspend fun listPendingPermissions(directory: String?): List<OpenCodePermissionRequest> =
      withContext(Dispatchers.IO) {
        val body = request("GET", buildUrl("/api/permission/request", locationQuery(directory)))
        OpenCodeJsonParser.parsePermissions(body)
      }

  suspend fun replyPermission(
      sessionID: String,
      requestID: String,
      decision: PermissionDecision,
      message: String? = null,
  ) =
      withContext(Dispatchers.IO) {
        val payload =
            JSONObject().put("decision", decision.wireValue).apply {
              if (!message.isNullOrBlank()) put("message", message)
            }
        request(
            "POST",
            buildUrl("/api/session/$sessionID/permission/$requestID/reply"),
            payload.toString(),
        )
        Unit
      }

  // ---- Forms / agent questions (Form.Info schema) ----

  suspend fun listPendingForms(directory: String?): List<OpenCodeForm> =
      withContext(Dispatchers.IO) {
        val body = request("GET", buildUrl("/api/form", locationQuery(directory)))
        OpenCodeJsonParser.parseForms(body)
      }

  /** Submits the user's answers: POST /api/session/:id/form/:formID/reply (204). */
  suspend fun replyForm(sessionID: String, formID: String, answers: OpenCodeFormAnswers) =
      withContext(Dispatchers.IO) {
        val answer = JSONObject()
        for ((key, value) in answers) {
          when (value) {
            is List<*> -> answer.put(key, JSONArray(value.map { it.toString() }))
            is Boolean -> answer.put(key, value)
            is Int -> answer.put(key, value)
            is Long -> answer.put(key, value)
            is Double -> answer.put(key, value)
            is Float -> answer.put(key, value.toDouble())
            else -> answer.put(key, value.toString())
          }
        }
        val payload = JSONObject().put("answer", answer)
        request("POST", buildUrl("/api/session/$sessionID/form/$formID/reply"), payload.toString())
        Unit
      }

  /** Cancels/discards a pending question without answering (DELETE form). */
  suspend fun cancelForm(sessionID: String, formID: String) =
      withContext(Dispatchers.IO) {
        request("DELETE", buildUrl("/api/session/$sessionID/form/$formID"))
        Unit
      }

  // ---- Slash commands, compact, fork ----

  suspend fun listCommands(directory: String?): List<OpenCodeCommand> =
      withContext(Dispatchers.IO) {
        val body = request("GET", buildUrl("/api/command", locationQuery(directory)))
        OpenCodeJsonParser.parseCommands(body)
      }

  /** Runs a registered command: POST /api/session/:id/command with {name, text=arguments}. */
  suspend fun runCommand(sessionID: String, name: String, arguments: String) =
      withContext(Dispatchers.IO) {
        val payload =
            JSONObject().put("name", name.trim()).put("text", arguments.trim())
        request(
            "POST",
            buildUrl("/api/session/$sessionID/command", locationQuery(null)),
            payload.toString(),
        )
        Unit
      }

  /** Queues a compaction summary: POST /api/session/:id/compact with {}. */
  suspend fun compactSession(sessionID: String) =
      withContext(Dispatchers.IO) {
        request("POST", buildUrl("/api/session/$sessionID/compact"), "{}")
        Unit
      }

  /** Forks a session: POST /api/session/:id/fork with optional messageID or {} (full history). */
  suspend fun forkSession(sessionID: String, messageID: String? = null): OpenCodeSession =
      withContext(Dispatchers.IO) {
        val payload =
            if (!messageID.isNullOrBlank()) {
              JSONObject().put("messageID", messageID).toString()
            } else {
              "{}"
            }
        val body =
            try {
              request("POST", buildUrl("/api/session/$sessionID/fork"), payload)
            } catch (e: Exception) {
              if (!messageID.isNullOrBlank()) {
                request("POST", buildUrl("/api/session/$sessionID/fork"), "{}")
              } else {
                throw e
              }
            }
        OpenCodeJsonParser.parseSingleSession(body)
      }

  suspend fun listCredentials(): List<OpenCodeCredential> =
      withContext(Dispatchers.IO) {
        val body = request("GET", buildUrl("/api/credential"))
        OpenCodeJsonParser.parseCredentials(body)
      }

  suspend fun createApiKeyCredential(
      integrationID: String,
      apiKey: String,
      label: String? = null,
  ): OpenCodeCredential =
      withContext(Dispatchers.IO) {
        val payload =
            JSONObject()
                .put("integrationID", integrationID.trim())
                .put("activate", true)
                .put(
                    "value",
                    JSONObject()
                        .put("type", "key")
                        .put("key", apiKey.trim()),
                )
        if (!label.isNullOrBlank()) payload.put("label", label.trim())
        val body = request("POST", buildUrl("/api/credential"), payload.toString())
        OpenCodeJsonParser.parseSingleCredential(body)
      }

  suspend fun deleteCredential(credentialID: String) =
      withContext(Dispatchers.IO) {
        request("DELETE", buildUrl("/api/credential/$credentialID"))
        Unit
      }

  private fun request(method: String, urlStr: String, jsonBody: String? = null): String {
    var conn: HttpURLConnection? = null
    try {
      conn =
          (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 8_000
            readTimeout = 20_000
            useCaches = false
            setRequestProperty("Accept", "application/json")
            val basicPassword = basicPasswordProvider()?.trim().orEmpty()
            if (basicPassword.isNotEmpty()) {
              // Remote mode: OpenCode servers require HTTP Basic auth (user "opencode").
              val raw = "opencode:$basicPassword"
              val encoded = android.util.Base64.encodeToString(raw.toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP)
              setRequestProperty("Authorization", "Basic $encoded")
            } else {
              val token = authTokenProvider()?.trim().orEmpty()
              if (token.isNotEmpty()) {
                setRequestProperty("Authorization", "Bearer $token")
              }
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
        val detail = extractReadableError(body).ifBlank { "HTTP $status from $urlStr" }
        throw OpenCodeApiException(status, detail)
      }
      return body
    } finally {
      conn?.disconnect()
    }
  }

  private fun extractReadableError(body: String): String {
    val trimmed = body.trim()
    if (trimmed.isEmpty()) return ""
    return runCatching {
      val obj = JSONObject(trimmed)
      obj.optString("message").ifBlank {
        obj.optJSONObject("error")?.optString("message").orEmpty().ifBlank {
          obj.optString("error").ifBlank { trimmed.take(180) }
        }
      }
    }.getOrDefault(trimmed.take(180))
  }
}
