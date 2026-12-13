package dev.ocodex.opencode

import dev.ocodex.engine.ByoakHarnessProfile
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import org.json.JSONArray
import org.json.JSONObject

/**
 * v4.4.0: client for the BYOAK agent harness (Claude-Code-style agentic tool
 * loop) served by the Go bridge at `POST /api/bridge/harness/run`. One run =
 * one SSE stream of typed events (text deltas, tool calls/results, key
 * rotations, done/error); the app renders them into the chat thread.
 *
 * Token-bleed rules: exactly ONE POST per send. The only repeated request is
 * the user-requested key rotation — a 429/auth rejection BEFORE content
 * streams triggers the next key of the pool (implemented bridge-side).
 */
class HarnessClient(
    private val bridgeUrl: String,
    private val bridgeToken: String?,
) {

  @Volatile private var cancelled = false

  /** Marks the in-flight run cancelled; the stream read aborts immediately. */
  fun cancel() {
    cancelled = true
  }

  /**
   * Streams one agent run. [conversation] is the canonical (Anthropic-shaped)
   * history INCLUDING the new user message; every harness event is passed to
   * [onEvent] as it arrives. The success value is the final reply text.
   */
  fun run(
      profile: ByoakHarnessProfile,
      conversation: JSONArray,
      workspaceDir: String,
      maxTurns: Int = DEFAULT_MAX_TURNS,
      onEvent: (HarnessEvent) -> Unit,
  ): Result<String> {
    cancelled = false
    val body =
        JSONObject()
            .put("providerType", profile.providerType)
            .put("baseUrl", profile.baseUrl)
            .put("model", profile.model)
            .put(
                "system",
                profile.systemPrompt.trim().ifBlank { dev.ocodex.engine.RuntimeEnvironment.HARNESS_DEFAULT_SYSTEM_PROMPT },
            )
            .put("keys", JSONArray().apply { profile.keys.forEach { put(it) } })
            .put("messages", conversation)
            .put("maxTurns", maxTurns)
            .put("workspace", workspaceDir)
            .put("toolsEnabled", profile.toolsEnabled)

    var conn: HttpURLConnection? = null
    var finalText: String? = null
    return try {
      conn = (URL(runUrl()).openConnection() as HttpURLConnection).apply {
        requestMethod = "POST"
        connectTimeout = 10_000
        readTimeout = 0 // the run streams for its natural lifetime; cancel() aborts
        useCaches = false
        doOutput = true
        setRequestProperty("Content-Type", "application/json")
        setRequestProperty("Accept", "text/event-stream")
        if (!bridgeToken.isNullOrBlank()) {
          setRequestProperty("Authorization", "Bearer $bridgeToken")
        }
      }
      conn.outputStream.use { out ->
        out.write(body.toString().toByteArray(StandardCharsets.UTF_8))
        out.flush()
      }
      val status = conn.responseCode
      if (status !in 200..299) {
        val errBody = runCatching {
          conn.errorStream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }
        }.getOrNull().orEmpty()
        return Result.failure(IllegalStateException("harness run rejected: HTTP $status ${errBody.take(240).ifBlank { "" }}"))
      }

      conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { reader ->
        var line: String?
        while (reader.readLine().also { line = it } != null) {
          if (cancelled) {
            return Result.failure(IllegalStateException("Stopped by user"))
          }
          val text = (line ?: continue).trim()
          if (text.isEmpty() || !text.startsWith("data:")) continue
          val payload = text.removePrefix("data:").trim()
          if (payload.isEmpty() || payload == "[DONE]") continue
          val frame = runCatching { JSONObject(payload) }.getOrElse { continue }
          val event = parseEvent(frame) ?: continue
          if (event is HarnessEvent.Done) finalText = event.text
          if (event is HarnessEvent.Error) {
            return Result.failure(IllegalStateException(event.message))
          }
          onEvent(event)
        }
      }
      val text = finalText
      if (text == null && !cancelled) {
        Result.failure(IllegalStateException("Harness stream ended without a result"))
      } else {
        Result.success(text.orEmpty())
      }
    } catch (e: Exception) {
      val msg = if (cancelled) "Stopped by user" else (e.message ?: e.javaClass.simpleName)
      Result.failure(IllegalStateException(msg))
    } finally {
      conn?.disconnect()
    }
  }

  /**
   * Dynamic model listing for the harness profile via the bridge
   * (`POST /api/bridge/harness/models`) — the bridge rotates through the
   * profile's key pool when the first key is rate-limited, and speaks both
   * the Anthropic and the OpenAI-compatible listing endpoints.
   */
  fun fetchModels(profile: ByoakHarnessProfile): Result<List<String>> {
    val body =
        JSONObject()
            .put("providerType", profile.providerType)
            .put("baseUrl", profile.baseUrl)
            .put("keys", JSONArray().apply { profile.keys.forEach { put(it) } })
    var conn: HttpURLConnection? = null
    return try {
      conn = (URL(modelsUrl()).openConnection() as HttpURLConnection).apply {
        requestMethod = "POST"
        connectTimeout = 10_000
        readTimeout = 25_000
        useCaches = false
        doOutput = true
        setRequestProperty("Content-Type", "application/json")
        if (!bridgeToken.isNullOrBlank()) {
          setRequestProperty("Authorization", "Bearer $bridgeToken")
        }
      }
      conn.outputStream.use { out ->
        out.write(body.toString().toByteArray(StandardCharsets.UTF_8))
        out.flush()
      }
      val status = conn.responseCode
      val errBody =
          if (status in 200..299) {
            ""
          } else {
            runCatching {
              conn.errorStream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }
            }.getOrNull().orEmpty()
          }
      if (status !in 200..299) {
        return Result.failure(IllegalStateException(errBody.take(240).ifBlank { "HTTP $status" }))
      }
      val root = JSONObject(conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() })
      val arr = root.optJSONArray("models") ?: return Result.failure(IllegalStateException("No model list returned"))
      val ids = mutableListOf<String>()
      for (i in 0 until arr.length()) {
        val id = arr.optString(i).trim()
        if (id.isNotEmpty()) ids.add(id)
      }
      if (ids.isEmpty()) {
        Result.failure(IllegalStateException("Provider returned an empty model list"))
      } else {
        Result.success(ids)
      }
    } catch (e: Exception) {
      Result.failure(e)
    } finally {
      conn?.disconnect()
    }
  }

  private fun runUrl(): String = bridgeUrl.trimEnd('/') + "/api/bridge/harness/run"

  private fun modelsUrl(): String = bridgeUrl.trimEnd('/') + "/api/bridge/harness/models"

  private fun parseEvent(frame: JSONObject): HarnessEvent? {
    return when (frame.optString("type")) {
      "run_started" -> HarnessEvent.RunStarted(model = frame.optString("text"), maxTurns = frame.optInt("maxTurns"))
      "turn" -> HarnessEvent.Turn(turn = frame.optInt("turn"), maxTurns = frame.optInt("maxTurns"))
      "text" -> HarnessEvent.TextDelta(delta = frame.optString("text"))
      "tool_call" -> HarnessEvent.ToolCall(id = frame.optString("id"), name = frame.optString("name"), inputJson = frame.optJSONObject("input")?.toString() ?: "{}")
      "tool_result" ->
          HarnessEvent.ToolResult(
              id = frame.optString("id"),
              name = frame.optString("name"),
              output = frame.optString("output"),
              isError = frame.optBoolean("isError"),
              durationMs = frame.optLong("durationMs"),
          )
      "key_rotation" ->
          HarnessEvent.KeyRotation(
              fromKey = frame.optInt("fromKey"),
              toKey = frame.optInt("toKey"),
              reason = frame.optString("reason"),
              detail = frame.optString("detail"),
          )
      "notice" -> HarnessEvent.Notice(text = frame.optString("text"))
      "app_control" ->
          frame.optJSONObject("control")?.let { HarnessEvent.AppControl(BridgeControlEvent.fromJson(it)) }
      "done" -> HarnessEvent.Done(text = frame.optString("text"), toolCalls = frame.optInt("toolCalls"))
      "error" -> HarnessEvent.Error(message = frame.optString("message").ifBlank { "Unknown harness error" })
      else -> null
    }
  }

  companion object {
    const val DEFAULT_MAX_TURNS = 25

    /**
     * Builds the canonical (Anthropic-shaped) conversation for a harness run
     * from the rendered thread. Tool cards carry the exact input/output the
     * model exchanged last run, so tool_use/tool_result pairs reconstruct
     * faithfully; the new user text is appended as the final message.
     */
    fun buildConversation(
        thread: List<OpenCodeMessage>,
        newText: String,
        maxTextChars: Int = 12_000,
    ): JSONArray {
      val out = JSONArray()
      fun push(role: String, blocks: JSONArray) {
        if (blocks.length() > 0) {
          out.put(JSONObject().put("role", role).put("content", blocks))
        }
      }

      thread.forEach { m ->
        when (m) {
          is OpenCodeMessage.UserMessage ->
              if (m.text.isNotBlank()) {
                push("user", JSONArray().put(JSONObject().put("type", "text").put("text", m.text)))
              }
          is OpenCodeMessage.AssistantMessage -> {
            val assistantBlocks = JSONArray()
            val resultBlocks = JSONArray()
            m.parts.forEach { part ->
              when (part) {
                is OpenCodeAssistantPart.TextPart ->
                    if (part.text.isNotBlank()) {
                      assistantBlocks.put(JSONObject().put("type", "text").put("text", part.text.take(maxTextChars)))
                    }
                is OpenCodeAssistantPart.ToolPart -> {
                  val input = runCatching { JSONObject(part.rawInputJson) }.getOrElse { JSONObject() }
                  assistantBlocks.put(
                      JSONObject()
                          .put("type", "tool_use")
                          .put("id", part.id)
                          .put("name", part.name)
                          .put("input", input)
                  )
                  val content =
                      buildString {
                        append(part.outputSummary.ifBlank { "(no output)" })
                        part.errorMessage?.let { append("\n[error] ").append(it) }
                      }
                  resultBlocks.put(
                      JSONObject()
                          .put("type", "tool_result")
                          .put("tool_use_id", part.id)
                          .put("content", content.take(8_000))
                          .put("is_error", part.errorMessage != null || part.status == ToolRunStatus.ERROR)
                  )
                }
                else -> Unit
              }
            }
            // Assistant turn, then its tool results as the following user turn
            // (the canonical tool_use -> tool_result pairing both dialects use).
            push("assistant", assistantBlocks)
            if (resultBlocks.length() > 0) {
              push("user", resultBlocks)
            }
          }
          else -> Unit
        }
      }
      if (newText.isNotBlank()) {
        push("user", JSONArray().put(JSONObject().put("type", "text").put("text", newText)))
      }
      return out
    }
  }
}

/** One typed harness SSE event, decoded for the ViewModel/UI. */
sealed class HarnessEvent {
  data class RunStarted(val model: String, val maxTurns: Int) : HarnessEvent()
  data class Turn(val turn: Int, val maxTurns: Int) : HarnessEvent()
  data class TextDelta(val delta: String) : HarnessEvent()
  data class ToolCall(val id: String, val name: String, val inputJson: String) : HarnessEvent()
  data class ToolResult(val id: String, val name: String, val output: String, val isError: Boolean, val durationMs: Long) : HarnessEvent()
  data class KeyRotation(val fromKey: Int, val toKey: Int, val reason: String, val detail: String) : HarnessEvent()
  data class Notice(val text: String) : HarnessEvent()
  data class AppControl(val event: BridgeControlEvent) : HarnessEvent()
  data class Done(val text: String, val toolCalls: Int) : HarnessEvent()
  data class Error(val message: String) : HarnessEvent()
}
