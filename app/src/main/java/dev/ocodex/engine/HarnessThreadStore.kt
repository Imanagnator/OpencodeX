package dev.ocodex.engine

import android.content.Context
import dev.ocodex.opencode.OpenCodeAssistantPart
import dev.ocodex.opencode.OpenCodeMessage
import dev.ocodex.opencode.OpenCodeModelRef
import java.io.File
import java.nio.charset.StandardCharsets
import org.json.JSONArray
import org.json.JSONObject

/**
 * Lightweight on-disk persistence for BYOAK Harness chat threads so Deep Sleep
 * (full app close + Agent Clock wake-up) resumes the exact same conversation
 * instead of starting from an empty thread.
 */
class HarnessThreadStore(context: Context) {
  private val file = File(context.applicationContext.filesDir, "byoak_harness_threads_v1.json")

  @Synchronized
  fun load(): Map<String, List<OpenCodeMessage>> = runCatching {
    if (!file.isFile) return@runCatching emptyMap()
    val root = JSONObject(file.readText(StandardCharsets.UTF_8))
    val out = mutableMapOf<String, List<OpenCodeMessage>>()
    val keys = root.keys()
    while (keys.hasNext()) {
      val profileId = keys.next()
      val arr = root.optJSONArray(profileId) ?: continue
      val list = mutableListOf<OpenCodeMessage>()
      for (i in 0 until arr.length()) {
        val o = arr.optJSONObject(i) ?: continue
        val type = o.optString("type")
        val id = o.optString("id").ifBlank { "ht_${i}" }
        val createdAt = o.optLong("createdAtMs", 0L)
        when (type) {
          "user" -> {
            list.add(
                OpenCodeMessage.UserMessage(
                    id = id,
                    sessionID = profileId,
                    text = o.optString("text"),
                    createdAtMs = createdAt,
                ),
            )
          }
          "assistant" -> {
            val text = o.optString("text")
            val parts =
                if (text.isNotEmpty()) {
                  listOf(OpenCodeAssistantPart.TextPart(ordinal = 0, text = text))
                } else {
                  emptyList()
                }
            val provId = o.optString("providerId", "")
            val modId = o.optString("modelId", "")
            val modelRef =
                if (provId.isNotBlank() && modId.isNotBlank()) {
                  OpenCodeModelRef(providerID = provId, id = modId)
                } else {
                  null
                }
            list.add(
                OpenCodeMessage.AssistantMessage(
                    id = id,
                    sessionID = profileId,
                    agentId = o.optString("agentId", "harness"),
                    modelRef = modelRef,
                    parts = parts,
                    createdAtMs = createdAt,
                    completedAtMs = o.optLong("completedAtMs", createdAt).takeIf { it > 0L },
                ),
            )
          }
          "ledger" -> {
            list.add(
                OpenCodeMessage.LedgerNote(
                    id = id,
                    sessionID = profileId,
                    kind = o.optString("kind", "agent_clock"),
                    summary = o.optString("summary"),
                    createdAtMs = createdAt,
                ),
            )
          }
        }
      }
      if (list.isNotEmpty()) out[profileId] = list
    }
    out
  }.getOrDefault(emptyMap())

  @Synchronized
  fun save(threads: Map<String, List<OpenCodeMessage>>) {
    runCatching {
      val root = JSONObject()
      threads.forEach { (profileId, msgs) ->
        if (profileId.isBlank()) return@forEach
        val bounded = msgs.takeLast(MAX_MESSAGES_PER_PROFILE)
        val arr = JSONArray()
        bounded.forEach { msg ->
          when (msg) {
            is OpenCodeMessage.UserMessage -> {
              arr.put(
                  JSONObject()
                      .put("type", "user")
                      .put("id", msg.id)
                      .put("text", msg.text)
                      .put("createdAtMs", msg.createdAtMs),
              )
            }
            is OpenCodeMessage.AssistantMessage -> {
              val text =
                  msg.parts
                      .filterIsInstance<OpenCodeAssistantPart.TextPart>()
                      .joinToString("\n\n") { it.text }
              if (text.isNotBlank()) {
                arr.put(
                    JSONObject()
                        .put("type", "assistant")
                        .put("id", msg.id)
                        .put("agentId", msg.agentId)
                        .put("modelId", msg.modelRef?.id.orEmpty())
                        .put("providerId", msg.modelRef?.providerID.orEmpty())
                        .put("text", text)
                        .put("createdAtMs", msg.createdAtMs)
                        .put("completedAtMs", msg.completedAtMs ?: 0L),
                )
              }
            }
            is OpenCodeMessage.LedgerNote -> {
              arr.put(
                  JSONObject()
                      .put("type", "ledger")
                      .put("id", msg.id)
                      .put("kind", msg.kind)
                      .put("summary", msg.summary)
                      .put("createdAtMs", msg.createdAtMs),
              )
            }
          }
        }
        root.put(profileId, arr)
      }
      file.writeText(root.toString(), StandardCharsets.UTF_8)
    }
  }

  companion object {
    private const val MAX_MESSAGES_PER_PROFILE = 40
  }
}
