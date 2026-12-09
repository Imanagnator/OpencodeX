package dev.ocodex.opencode

import dev.ocodex.engine.ByoakDirectConfig
import dev.ocodex.opencode.OpenCodeAssistantPart.TextPart
import dev.ocodex.opencode.OpenCodeMessage.AssistantMessage
import dev.ocodex.opencode.OpenCodeMessage.UserMessage
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import org.json.JSONArray
import org.json.JSONObject

/**
 * v4.2.2: BYOAK direct chat — streaming conversations straight from an
 * OpenAI-compatible endpoint (`POST {base}/chat/completions` with
 * `stream: true`) using the user's own API key. This is the opt-in second
 * agent system; OpenCode remains the app's default and primary engine.
 *
 * Wire format: standard OpenAI chat-completions SSE (`data: {...}` frames with
 * `choices[0].delta.content`, terminated by `data: [DONE]`). Works with every
 * provider listed in [dev.ocodex.engine.RuntimeEnvironment.WELL_KNOWN_PROVIDER_BASE_URLS]
 * (OpenAI, Groq, DeepSeek, xAI, Mistral, Together, OpenRouter, Google's Gemini
 * compatibility layer) and with any custom OpenAI-compatible endpoint the user
 * added (Ollama, LM Studio, vLLM, gateways).
 *
 * Token-bleed rules honoured here: exactly ONE POST per send (no automatic
 * retries — a failed request is reported and the composer keeps its draft),
 * history is capped to the most recent [MAX_HISTORY_MESSAGES] messages, and a
 * cancelled request stops reading immediately without re-sending anything.
 */
class ByoakDirectClient(private val config: ByoakDirectConfig) {

  @Volatile private var cancelled = false

  /** Marks the in-flight stream as cancelled; the next read aborts the call. */
  fun cancel() {
    cancelled = true
  }

  /**
   * Streams one chat completion. [history] must ALREADY contain the new user
   * message as its last entry. Every received text chunk is passed to
   * [onDelta] as it arrives; the returned success value is the FULL assistant
   * text of this exchange. A user cancel or transport failure returns failure
   * with the partial text already delivered through [onDelta].
   */
  fun streamChat(
      history: List<OpenCodeMessage>,
      onDelta: (String) -> Unit,
  ): Result<String> {
    cancelled = false
    val body = buildRequestBody(history)
    var conn: HttpURLConnection? = null
    val collected = StringBuilder()
    return try {
      conn = (URL(chatUrl()).openConnection() as HttpURLConnection).apply {
        requestMethod = "POST"
        connectTimeout = 15_000
        readTimeout = 180_000
        useCaches = false
        doOutput = true
        setRequestProperty("Content-Type", "application/json")
        setRequestProperty("Accept", "text/event-stream")
        if (config.apiKey.isNotBlank()) {
          setRequestProperty("Authorization", "Bearer ${config.apiKey}")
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
        return Result.failure(
            IllegalStateException("HTTP $status from ${config.displayName}: ${errBody.take(300).ifBlank { "(no body)" }}"))
      }

      conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { reader ->
        var line: String?
        while (reader.readLine().also { line = it } != null) {
          if (cancelled) {
            return Result.failure(IllegalStateException("Stopped by user"))
          }
          val text = line ?: continue
          if (text.isBlank() || text.startsWith(":")) continue // keep-alive comment
          if (!text.startsWith("data:")) continue
          val payload = text.removePrefix("data:").trim()
          if (payload == "[DONE]") break
          val frame = runCatching { JSONObject(payload) }.getOrElse { continue }
          frame.optJSONObject("error")?.let { err ->
            val msg = err.optString("message").ifBlank { err.toString() }
            return Result.failure(IllegalStateException("${config.displayName} error: $msg"))
          }
          val delta = frame.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta")
          val piece = delta?.optString("content").orEmpty()
          if (piece.isNotEmpty()) {
            collected.append(piece)
            onDelta(piece)
          }
        }
      }
      if (collected.isBlank() && !cancelled) {
        Result.failure(IllegalStateException("${config.displayName} returned an empty reply"))
      } else {
        Result.success(collected.toString())
      }
    } catch (e: Exception) {
      val msg = if (cancelled) "Stopped by user" else (e.message ?: e.javaClass.simpleName)
      Result.failure(IllegalStateException(msg))
    } finally {
      conn?.disconnect()
    }
  }

  /**
   * Lists model IDs from the endpoint's `GET {base}/models` (OpenAI-compatible
   * surface). Used by Settings to populate the BYOAK model picker; callers
   * fall back to a manual model ID when the endpoint does not implement it.
   */
  fun fetchModels(): Result<List<String>> {
    var conn: HttpURLConnection? = null
    return try {
      conn = (URL(modelsUrl()).openConnection() as HttpURLConnection).apply {
        requestMethod = "GET"
        connectTimeout = 12_000
        readTimeout = 20_000
        useCaches = false
        if (config.apiKey.isNotBlank()) {
          setRequestProperty("Authorization", "Bearer ${config.apiKey}")
        }
      }
      val status = conn.responseCode
      if (status !in 200..299) {
        return Result.failure(IllegalStateException("HTTP $status while listing models"))
      }
      val body =
          conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
      val root = JSONObject(body)
      val array: JSONArray = root.optJSONArray("data")
          ?: root.optJSONArray("models")
          ?: return Result.failure(IllegalStateException("Endpoint returned no model list"))
      val ids = mutableListOf<String>()
      for (i in 0 until array.length()) {
        val item = array.optJSONObject(i) ?: continue
        val id = item.optString("id").ifBlank { item.optString("name") }
        if (id.isNotBlank()) ids += id
      }
      if (ids.isEmpty()) {
        Result.failure(IllegalStateException("Endpoint returned an empty model list"))
      } else {
        Result.success(ids.distinct().sorted())
      }
    } catch (e: Exception) {
      Result.failure(e)
    } finally {
      conn?.disconnect()
    }
  }

  // ── request assembly ──

  private fun chatUrl(): String = config.baseUrl.trimEnd('/') + "/chat/completions"

  private fun modelsUrl(): String = config.baseUrl.trimEnd('/') + "/models"

  private fun buildRequestBody(history: List<OpenCodeMessage>): JSONObject {
    val messages = JSONArray()
    // Cap the transcript so long chats do not silently grow the request cost
    // forever (token-bleed guard): only the most recent messages are sent.
    history.takeLast(MAX_HISTORY_MESSAGES).forEach { m ->
      when (m) {
        is UserMessage ->
            if (m.text.isNotBlank()) {
              messages.put(JSONObject().put("role", "user").put("content", m.text))
            }
        is AssistantMessage -> {
          val text =
              m.parts.filterIsInstance<TextPart>().joinToString(separator = "") { it.text }
          if (text.isNotBlank()) {
            messages.put(JSONObject().put("role", "assistant").put("content", text))
          }
        }
        else -> Unit
      }
    }
    return JSONObject()
        .put("model", config.model)
        .put("stream", true)
        .put("messages", messages)
  }

  companion object {
    private const val MAX_HISTORY_MESSAGES = 40
  }
}
