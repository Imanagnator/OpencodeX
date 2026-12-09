package dev.ocodex.opencode

import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure Kotlin JSON parser for OpenCode v2.4.6 HTTP API payloads and SSE events.
 * Handles both `{ "data": ... }` envelopes and direct JSON structures defensively.
 */
object OpenCodeJsonParser {

  fun parseServerInfo(rawJson: String): OpenCodeServerInfo {
    val root = JSONObject(rawJson)
    val obj = root.optJSONObject("data") ?: root
    return OpenCodeServerInfo(
        version = obj.optString("version", "2.4.6"),
        pid = obj.optInt("pid", 0),
        hostname = obj.optString("hostname", "127.0.0.1"),
    )
  }

  fun parseAgents(rawJson: String): List<OpenCodeAgent> {
    val arr = extractArray(rawJson) ?: return emptyList()
    val result = mutableListOf<OpenCodeAgent>()
    for (i in 0 until arr.length()) {
      val obj = arr.optJSONObject(i) ?: continue
      val id = obj.optString("id").ifBlank { continue }
      val hidden = obj.optBoolean("hidden", false)
      val mode = obj.optString("mode", "primary")
      if (!hidden && mode != "subagent") {
        result +=
            OpenCodeAgent(
                id = id,
                name = obj.optString("name", id).replaceFirstChar { it.uppercase() },
                description = obj.optString("description", ""),
                mode = mode,
                hidden = hidden,
            )
      }
    }
    return result.sortedWith(
        compareBy<OpenCodeAgent>(
            {
              when (it.id.lowercase()) {
                "build" -> 0
                "plan" -> 1
                else -> 2
              }
            },
            { it.name.lowercase() },
        )
    )
  }

  fun parseModels(rawJson: String): List<OpenCodeModel> {
    val arr = extractArray(rawJson) ?: return emptyList()
    val result = mutableListOf<OpenCodeModel>()
    for (i in 0 until arr.length()) {
      val obj = arr.optJSONObject(i) ?: continue
      parseModelObject(obj)?.let { if (it.enabled) result += it }
    }
    return result.sortedWith(
        compareByDescending<OpenCodeModel> { it.isFree }
            .thenBy { if (it.providerID.equals("opencode", ignoreCase = true)) 0 else 1 }
            .thenBy { it.providerID.lowercase() }
            .thenBy { it.name.lowercase() }
    )
  }

  fun parseSingleModel(rawJson: String): OpenCodeModel? {
    val root = JSONObject(rawJson)
    if (root.isNull("data")) return null
    val obj = root.optJSONObject("data") ?: root
    return parseModelObject(obj)
  }

  private fun parseModelObject(obj: JSONObject): OpenCodeModel? {
    val id = obj.optString("id").ifBlank { return null }
    val providerID = obj.optString("providerID").ifBlank { "opencode" }
    val modelID = obj.optString("modelID", id)
    val name = obj.optString("name", id)
    val status = obj.optString("status", "active")
    val enabled = obj.optBoolean("enabled", true)
    val limit = obj.optJSONObject("limit")
    val contextLimit = limit?.optInt("context", 0) ?: 0
    val outputLimit = limit?.optInt("output", 0) ?: 0

    var minInputCost = Double.MAX_VALUE
    var minOutputCost = Double.MAX_VALUE
    val costArr = obj.optJSONArray("cost")
    if (costArr != null && costArr.length() > 0) {
      for (i in 0 until costArr.length()) {
        val tier = costArr.optJSONObject(i) ?: continue
        minInputCost = minOf(minInputCost, tier.optDouble("input", 0.0))
        minOutputCost = minOf(minOutputCost, tier.optDouble("output", 0.0))
      }
    } else {
      minInputCost = 0.0
      minOutputCost = 0.0
    }
    if (minInputCost == Double.MAX_VALUE) minInputCost = 0.0
    if (minOutputCost == Double.MAX_VALUE) minOutputCost = 0.0

    val isFree =
        (minInputCost <= 0.0 && minOutputCost <= 0.0) ||
            id.contains("free", ignoreCase = true) ||
            name.contains("free", ignoreCase = true)

    return OpenCodeModel(
        id = id,
        modelID = modelID,
        providerID = providerID,
        name = name,
        status = status,
        enabled = enabled,
        contextLimit = contextLimit,
        outputLimit = outputLimit,
        inputCostPerMillion = minInputCost,
        outputCostPerMillion = minOutputCost,
        isFree = isFree,
    )
  }

  fun parseProviders(rawJson: String): List<OpenCodeProvider> {
    val arr = extractArray(rawJson) ?: return emptyList()
    val result = mutableListOf<OpenCodeProvider>()
    for (i in 0 until arr.length()) {
      val obj = arr.optJSONObject(i) ?: continue
      val id = obj.optString("id").ifBlank { continue }
      val name = obj.optString("name", id)
      val connected =
          obj.optBoolean("connected", false) ||
              obj.optBoolean("enabled", false) ||
              id.equals("opencode", ignoreCase = true)
      result += OpenCodeProvider(id = id, name = name, connected = connected)
    }
    return result
  }

  fun parseSessions(rawJson: String): List<OpenCodeSession> {
    val arr = extractArray(rawJson) ?: return emptyList()
    val result = mutableListOf<OpenCodeSession>()
    for (i in 0 until arr.length()) {
      val obj = arr.optJSONObject(i) ?: continue
      parseSessionObject(obj)?.let { result += it }
    }
    return result.sortedByDescending { maxOf(it.updatedAtMs, it.createdAtMs) }
  }

  fun parseSingleSession(rawJson: String): OpenCodeSession {
    val root = JSONObject(rawJson)
    val obj = root.optJSONObject("data") ?: root
    return parseSessionObject(obj)
        ?: throw IllegalArgumentException("Missing session id in server response")
  }

  private fun parseSessionObject(obj: JSONObject): OpenCodeSession? {
    val id = obj.optString("id").ifBlank { return null }
    val title = obj.optString("title").ifBlank { "Untitled watch" }
    val loc = obj.optJSONObject("location")
    val directory = loc?.optString("directory").orEmpty()
    val agentId = obj.optString("agent").takeIf { it.isNotBlank() }
    val modelRef = parseModelRef(obj.optJSONObject("model"))
    val time = obj.optJSONObject("time")
    return OpenCodeSession(
        id = id,
        title = title,
        directory = directory,
        agentId = agentId,
        modelRef = modelRef,
        createdAtMs = parseTimestampMs(time, "created"),
        updatedAtMs = parseTimestampMs(time, "updated"),
        busyAtMs = parseOptionalTimestampMs(time, "busy"),
        idleAtMs = parseOptionalTimestampMs(time, "idle"),
        outcome = obj.optString("outcome").takeIf { it.isNotBlank() },
        totalCostUsd = obj.optDouble("cost", 0.0),
    )
  }

  fun parseMessages(rawJson: String, fallbackSessionId: String = ""): List<OpenCodeMessage> {
    val arr = extractArray(rawJson) ?: return emptyList()
    val result = mutableListOf<OpenCodeMessage>()
    for (i in 0 until arr.length()) {
      val obj = arr.optJSONObject(i) ?: continue
      parseMessageObject(obj, fallbackSessionId)?.let { result += it }
    }
    return result
  }

  private fun parseMessageObject(obj: JSONObject, fallbackSessionId: String): OpenCodeMessage? {
    val id = obj.optString("id").ifBlank { return null }
    val sessionID = obj.optString("sessionID").ifBlank { fallbackSessionId }
    val type = obj.optString("type")
    val timeObj = obj.optJSONObject("time")
    val createdMs =
        parseTimestampMs(timeObj, "created").takeIf { it > 0L }
            ?: parseTimestampMs(obj, "createdAt")

    return when (type) {
      "user" -> {
        OpenCodeMessage.UserMessage(
            id = id,
            sessionID = sessionID,
            text = obj.optString("text", ""),
            createdAtMs = createdMs,
        )
      }
      "assistant" -> {
        val parts = mutableListOf<OpenCodeAssistantPart>()
        val contentArr = obj.optJSONArray("content")
        if (contentArr != null) {
          var textOrdinal = 0
          var reasoningOrdinal = 0
          for (j in 0 until contentArr.length()) {
            val part = contentArr.optJSONObject(j) ?: continue
            when (part.optString("type")) {
              "text" -> {
                val txt = part.optString("text", "")
                if (txt.isNotEmpty()) {
                  parts += OpenCodeAssistantPart.TextPart(ordinal = textOrdinal++, text = txt)
                }
              }
              "reasoning" -> {
                val txt = part.optString("text", "")
                val pTime = part.optJSONObject("time")
                if (txt.isNotEmpty()) {
                  parts +=
                      OpenCodeAssistantPart.ReasoningPart(
                          ordinal = reasoningOrdinal++,
                          text = txt,
                          createdMs = parseTimestampMs(pTime, "created"),
                          completedMs = parseOptionalTimestampMs(pTime, "completed"),
                      )
                }
              }
              "tool" -> {
                parts += parseToolPart(part)
              }
            }
          }
        }
        OpenCodeMessage.AssistantMessage(
            id = id,
            sessionID = sessionID,
            agentId = obj.optString("agent", "build"),
            modelRef = parseModelRef(obj.optJSONObject("model")),
            parts = parts,
            finish = obj.optString("finish").takeIf { it.isNotBlank() },
            costUsd = if (obj.has("cost") && !obj.isNull("cost")) obj.optDouble("cost") else null,
            errorMessage = extractErrorMessage(obj.opt("error")),
            createdAtMs = createdMs,
            completedAtMs = parseOptionalTimestampMs(timeObj, "completed"),
        )
      }
      "agent-switched" -> {
        val agent = obj.optString("agent", "")
        OpenCodeMessage.LedgerNote(
            id = id,
            sessionID = sessionID,
            kind = "agent",
            summary = "Switched instrument mode to ${agent.replaceFirstChar { it.uppercase() }}",
            createdAtMs = createdMs,
        )
      }
      "model-switched" -> {
        val m = parseModelRef(obj.optJSONObject("model"))
        OpenCodeMessage.LedgerNote(
            id = id,
            sessionID = sessionID,
            kind = "model",
            summary = "Switched model to ${m?.id ?: "default"}",
            createdAtMs = createdMs,
        )
      }
      "shell" -> {
        val cmd = obj.optString("command", "")
        val status = obj.optString("status", "")
        OpenCodeMessage.LedgerNote(
            id = id,
            sessionID = sessionID,
            kind = "shell",
            summary = "Shell ($status): $cmd",
            createdAtMs = createdMs,
        )
      }
      "compaction" -> {
        OpenCodeMessage.LedgerNote(
            id = id,
            sessionID = sessionID,
            kind = "compaction",
            summary = "Logbook context compacted to preserve room for new work.",
            createdAtMs = createdMs,
        )
      }
      "system", "synthetic" -> {
        val desc = obj.optString("description").ifBlank { obj.optString("text").take(140) }
        if (desc.isBlank()) null
        else
            OpenCodeMessage.LedgerNote(
                id = id,
                sessionID = sessionID,
                kind = type,
                summary = desc,
                createdAtMs = createdMs,
            )
      }
      else -> null
    }
  }

  private fun parseToolPart(part: JSONObject): OpenCodeAssistantPart.ToolPart {
    val toolId = part.optString("id", "tool_${System.nanoTime()}")
    val name = part.optString("name", "tool")
    val state = part.optJSONObject("state")
    val statusStr = state?.optString("status", "running") ?: "running"
    val status =
        when (statusStr) {
          "streaming" -> ToolRunStatus.STREAMING
          "running" -> ToolRunStatus.RUNNING
          "completed" -> ToolRunStatus.COMPLETED
          "error" -> ToolRunStatus.ERROR
          else -> ToolRunStatus.RUNNING
        }
    val rawInputObj = state?.opt("input")
    val rawInputJson =
        when (rawInputObj) {
          is JSONObject -> rawInputObj.toString(2)
          is String -> rawInputObj
          else -> ""
        }
    val inputSummary = summarizeToolInput(rawInputObj)
    val outputSummary = extractToolContentText(state?.optJSONArray("content"))
    val errorMessage = extractErrorMessage(state?.opt("error"))
    val pTime = part.optJSONObject("time")
    return OpenCodeAssistantPart.ToolPart(
        id = toolId,
        name = name,
        status = status,
        inputSummary = inputSummary,
        rawInputJson = rawInputJson,
        outputSummary = outputSummary,
        errorMessage = errorMessage,
        createdMs = parseTimestampMs(pTime, "created"),
        completedMs = parseOptionalTimestampMs(pTime, "completed"),
    )
  }

  fun parsePermissions(rawJson: String): List<OpenCodePermissionRequest> {
    val arr = extractArray(rawJson) ?: return emptyList()
    val result = mutableListOf<OpenCodePermissionRequest>()
    for (i in 0 until arr.length()) {
      val obj = arr.optJSONObject(i) ?: continue
      parsePermissionObject(obj)?.let { result += it }
    }
    return result
  }

  private fun parsePermissionObject(obj: JSONObject): OpenCodePermissionRequest? {
    val id = obj.optString("id").ifBlank { return null }
    val sessionID = obj.optString("sessionID").ifBlank { return null }
    val action = obj.optString("action", "execute")
    val resources = mutableListOf<String>()
    val resArr = obj.optJSONArray("resources")
    if (resArr != null) {
      for (j in 0 until resArr.length()) {
        val r = resArr.optString(j)
        if (r.isNotBlank()) resources += r
      }
    }
    val message = obj.optString("message").takeIf { it.isNotBlank() }
    return OpenCodePermissionRequest(
        id = id,
        sessionID = sessionID,
        action = action,
        resources = resources,
        message = message,
    )
  }

  // ---- Forms (agent questions) & commands ----

  /** Parses `GET /api/form` → `{data: [Form.Info...]}` (or a bare array). */
  fun parseForms(rawJson: String): List<OpenCodeForm> {
    val arr = extractArray(rawJson) ?: return emptyList()
    val result = mutableListOf<OpenCodeForm>()
    for (i in 0 until arr.length()) {
      val obj = arr.optJSONObject(i) ?: continue
      parseFormObject(obj)?.let { result += it }
    }
    return result
  }

  fun parseFormObject(obj: JSONObject): OpenCodeForm? {
    val id = obj.optString("id").ifBlank { return null }
    val sessionID = obj.optString("sessionID").ifBlank { return null }
    val fields = mutableListOf<OpenCodeFormField>()
    val fieldsArr = obj.optJSONArray("fields")
    if (fieldsArr != null) {
      for (i in 0 until fieldsArr.length()) {
        val f = fieldsArr.optJSONObject(i) ?: continue
        parseFormFieldObject(f)?.let { fields += it }
      }
    }
    return OpenCodeForm(
        id = id,
        sessionID = sessionID,
        title = obj.optString("title", "Agent question").ifBlank { "Agent question" },
        fields = fields,
    )
  }

  private fun parseFormFieldObject(f: JSONObject): OpenCodeFormField? {
    val key = f.optString("key").ifBlank { return null }
    val type = f.optString("type", "string")
    val options = mutableListOf<OpenCodeFormOption>()
    val optArr = f.optJSONArray("options")
    if (optArr != null) {
      for (j in 0 until optArr.length()) {
        val o = optArr.optJSONObject(j) ?: continue
        val value = o.optString("value").ifBlank { continue }
        options += OpenCodeFormOption(
            value = value,
            label = o.optString("label", value),
            description = o.optString("description", ""),
        )
      }
    }
    val defaultRaw = f.opt("default")
    val defaultValue = when (defaultRaw) {
      null, JSONObject.NULL -> ""
      is JSONArray -> (0 until defaultRaw.length()).joinToString(",") { defaultRaw.optString(it) }
      else -> defaultRaw.toString()
    }
    return OpenCodeFormField(
        key = key,
        type = type,
        title = f.optString("title", key).ifBlank { key },
        description = f.optString("description", ""),
        required = f.optBoolean("required", false),
        hidden = f.optBoolean("hidden", false),
        placeholder = f.optString("placeholder", ""),
        defaultValue = defaultValue,
        options = options,
        allowMultiple = type.equals("multiselect", ignoreCase = true),
        minSelections = if (f.has("minItems") && !f.isNull("minItems")) f.optInt("minItems") else null,
        maxSelections = if (f.has("maxItems") && !f.isNull("maxItems")) f.optInt("maxItems") else null,
        externalUrl = f.optString("url", ""),
    )
  }

  /** Parses `GET /api/command` → `{data: [{name, description?}...]}` (or a bare array). */
  fun parseCommands(rawJson: String): List<OpenCodeCommand> {
    val arr = extractArray(rawJson) ?: return emptyList()
    val result = mutableListOf<OpenCodeCommand>()
    for (i in 0 until arr.length()) {
      val obj = arr.optJSONObject(i) ?: continue
      val name = obj.optString("name").ifBlank { continue }
      result += OpenCodeCommand(name = name, description = obj.optString("description", ""))
    }
    return result
  }

  fun parseCredentials(rawJson: String): List<OpenCodeCredential> {
    val arr = extractArray(rawJson) ?: return emptyList()
    val result = mutableListOf<OpenCodeCredential>()
    for (i in 0 until arr.length()) {
      val obj = arr.optJSONObject(i) ?: continue
      val id = obj.optString("id").ifBlank { continue }
      val value = obj.optJSONObject("value")
      result +=
          OpenCodeCredential(
              id = id,
              integrationID = obj.optString("integrationID", ""),
              label = obj.optString("label", id),
              active = obj.optBoolean("active", true),
              type = value?.optString("type", "key") ?: "key",
          )
    }
    return result
  }

  fun parseSingleCredential(rawJson: String): OpenCodeCredential {
    val root = JSONObject(rawJson)
    val obj = root.optJSONObject("data") ?: root
    val value = obj.optJSONObject("value")
    return OpenCodeCredential(
        id = obj.optString("id", ""),
        integrationID = obj.optString("integrationID", ""),
        label = obj.optString("label", ""),
        active = obj.optBoolean("active", true),
        type = value?.optString("type", "key") ?: "key",
    )
  }

  fun parseDiffs(rawJson: String): List<OpenCodeFileDiff> {
    val arr = extractArray(rawJson) ?: return emptyList()
    val result = mutableListOf<OpenCodeFileDiff>()
    for (i in 0 until arr.length()) {
      val obj = arr.optJSONObject(i) ?: continue
      val file = obj.optString("file").ifBlank { obj.optString("path") }
      if (file.isBlank()) continue
      result +=
          OpenCodeFileDiff(
              file = file,
              additions = obj.optInt("additions", 0),
              deletions = obj.optInt("deletions", 0),
              status = obj.optString("status", ""),
              diffText = obj.optString("patch").ifBlank { obj.optString("diff", "") },
          )
    }
    return result
  }

  fun parseSseEvent(rawJson: String): OpenCodeSseEvent? {
    val trimmed = rawJson.trim()
    if (trimmed.isEmpty() || !trimmed.startsWith("{")) return null
    val root = runCatching { JSONObject(trimmed) }.getOrNull() ?: return null
    val type = root.optString("type").ifBlank { return null }
    val payload = root.optJSONObject("data") ?: root.optJSONObject("properties") ?: root

    return when (type) {
      "server.connected" -> OpenCodeSseEvent.ServerConnected
      "session.created" ->
          OpenCodeSseEvent.SessionCreated(payload.optString("sessionID"))
      "session.renamed" ->
          OpenCodeSseEvent.SessionRenamed(
              sessionID = payload.optString("sessionID"),
              title = payload.optString("title"),
          )
      "session.deleted" ->
          OpenCodeSseEvent.SessionDeleted(payload.optString("sessionID"))
      "session.agent.selected" ->
          OpenCodeSseEvent.SessionAgentSelected(
              sessionID = payload.optString("sessionID"),
              agentId = payload.optString("agent"),
          )
      "session.model.selected" -> {
        val ref = parseModelRef(payload.optJSONObject("model"))
        if (ref != null) {
          OpenCodeSseEvent.SessionModelSelected(payload.optString("sessionID"), ref)
        } else {
          OpenCodeSseEvent.Unknown(type)
        }
      }
      "session.execution.started" ->
          OpenCodeSseEvent.ExecutionStarted(payload.optString("sessionID"))
      "session.execution.succeeded" ->
          OpenCodeSseEvent.ExecutionSucceeded(payload.optString("sessionID"))
      "session.execution.failed" ->
          OpenCodeSseEvent.ExecutionFailed(
              sessionID = payload.optString("sessionID"),
              errorMessage = extractErrorMessage(payload.opt("error")) ?: "Execution failed",
          )
      "session.execution.interrupted" ->
          OpenCodeSseEvent.ExecutionInterrupted(
              sessionID = payload.optString("sessionID"),
              reason = payload.optString("reason", "user"),
          )
      "session.step.started" ->
          OpenCodeSseEvent.StepStarted(
              sessionID = payload.optString("sessionID"),
              assistantMessageID = payload.optString("assistantMessageID"),
              agentId = payload.optString("agent", "build"),
              modelRef = parseModelRef(payload.optJSONObject("model")),
          )
      "session.step.ended" ->
          OpenCodeSseEvent.StepEnded(
              sessionID = payload.optString("sessionID"),
              assistantMessageID = payload.optString("assistantMessageID"),
              costUsd = if (payload.has("cost")) payload.optDouble("cost") else null,
          )
      "session.step.failed" ->
          OpenCodeSseEvent.StepFailed(
              sessionID = payload.optString("sessionID"),
              assistantMessageID = payload.optString("assistantMessageID"),
              errorMessage = extractErrorMessage(payload.opt("error")) ?: "Step failed",
          )
      "session.text.delta" ->
          OpenCodeSseEvent.TextDelta(
              sessionID = payload.optString("sessionID"),
              assistantMessageID = payload.optString("assistantMessageID"),
              ordinal = payload.optInt("ordinal", 0),
              delta = payload.optString("delta", ""),
          )
      "session.text.ended" ->
          OpenCodeSseEvent.TextEnded(
              sessionID = payload.optString("sessionID"),
              assistantMessageID = payload.optString("assistantMessageID"),
              ordinal = payload.optInt("ordinal", 0),
              text = payload.optString("text", ""),
          )
      "session.reasoning.delta" ->
          OpenCodeSseEvent.ReasoningDelta(
              sessionID = payload.optString("sessionID"),
              assistantMessageID = payload.optString("assistantMessageID"),
              ordinal = payload.optInt("ordinal", 0),
              delta = payload.optString("delta", ""),
          )
      "session.reasoning.ended" ->
          OpenCodeSseEvent.ReasoningEnded(
              sessionID = payload.optString("sessionID"),
              assistantMessageID = payload.optString("assistantMessageID"),
              ordinal = payload.optInt("ordinal", 0),
              text = payload.optString("text", ""),
          )
      "session.tool.input.started" ->
          OpenCodeSseEvent.ToolInputStarted(
              sessionID = payload.optString("sessionID"),
              assistantMessageID = payload.optString("assistantMessageID"),
              toolId = payload.optString("id"),
              name = payload.optString("name", "tool"),
          )
      "session.tool.called" -> {
        val inputObj = payload.opt("input")
        OpenCodeSseEvent.ToolCalled(
            sessionID = payload.optString("sessionID"),
            assistantMessageID = payload.optString("assistantMessageID"),
            toolId = payload.optString("id"),
            inputSummary = summarizeToolInput(inputObj),
            rawInputJson = if (inputObj is JSONObject) inputObj.toString(2) else inputObj?.toString().orEmpty(),
        )
      }
      "session.tool.success" ->
          OpenCodeSseEvent.ToolFinished(
              sessionID = payload.optString("sessionID"),
              assistantMessageID = payload.optString("assistantMessageID"),
              toolId = payload.optString("id"),
              outputSummary = extractToolContentText(payload.optJSONArray("content")),
              errorMessage = null,
          )
      "session.tool.failed" ->
          OpenCodeSseEvent.ToolFinished(
              sessionID = payload.optString("sessionID"),
              assistantMessageID = payload.optString("assistantMessageID"),
              toolId = payload.optString("id"),
              outputSummary = extractToolContentText(payload.optJSONArray("content")),
              errorMessage = extractErrorMessage(payload.opt("error")) ?: "Tool failed",
          )
      "permission.asked" -> {
        parsePermissionObject(payload)?.let { OpenCodeSseEvent.PermissionAsked(it) }
            ?: OpenCodeSseEvent.Unknown(type)
      }
      "permission.replied" ->
          OpenCodeSseEvent.PermissionReplied(
              sessionID = payload.optString("sessionID"),
              requestID = payload.optString("requestID"),
              reply = payload.optString("reply", ""),
          )
      "form.created" -> {
        val formObj = payload.optJSONObject("form")
        if (formObj != null) {
          parseFormObject(formObj)?.let { OpenCodeSseEvent.FormCreated(it) }
              ?: OpenCodeSseEvent.Unknown(type)
        } else {
          OpenCodeSseEvent.Unknown(type)
        }
      }
      "form.replied" ->
          OpenCodeSseEvent.FormReplied(
              formID = payload.optString("id"),
              sessionID = payload.optString("sessionID"),
          )
      "form.cancelled" ->
          OpenCodeSseEvent.FormCancelled(
              formID = payload.optString("id"),
              sessionID = payload.optString("sessionID"),
          )
      "model.updated", "agent.updated", "credential.updated", "credential.switched" ->
          OpenCodeSseEvent.CatalogUpdated(type)
      else -> OpenCodeSseEvent.Unknown(type)
    }
  }

  private fun parseModelRef(obj: JSONObject?): OpenCodeModelRef? {
    if (obj == null) return null
    val id = obj.optString("id").ifBlank { return null }
    val providerID = obj.optString("providerID").ifBlank { "opencode" }
    val variant = obj.optString("variant").takeIf { it.isNotBlank() }
    return OpenCodeModelRef(providerID = providerID, id = id, variant = variant)
  }

  private fun extractArray(rawJson: String): JSONArray? {
    val trimmed = rawJson.trim()
    if (trimmed.isEmpty()) return null
    if (trimmed.startsWith("[")) return JSONArray(trimmed)
    val root = JSONObject(trimmed)
    return root.optJSONArray("data")
  }

  private fun summarizeToolInput(raw: Any?): String {
    if (raw == null) return ""
    if (raw is String) return raw.take(120)
    if (raw !is JSONObject) return raw.toString().take(120)
    val preferredKeys =
        listOf("command", "filePath", "file_path", "path", "pattern", "query", "url", "description")
    for (key in preferredKeys) {
      val v = raw.optString(key)
      if (v.isNotBlank()) return v.take(160)
    }
    val keys = raw.keys()
    return if (keys.hasNext()) {
      val k = keys.next()
      "$k: ${raw.opt(k)?.toString()?.take(100).orEmpty()}"
    } else {
      ""
    }
  }

  private fun extractToolContentText(arr: JSONArray?): String {
    if (arr == null || arr.length() == 0) return ""
    val sb = StringBuilder()
    for (i in 0 until arr.length()) {
      val item = arr.optJSONObject(i) ?: continue
      val txt = item.optString("text")
      if (txt.isNotBlank()) {
        if (sb.isNotEmpty()) sb.append('\n')
        sb.append(txt)
      }
    }
    return sb.toString().trim()
  }

  private fun extractErrorMessage(raw: Any?): String? {
    if (raw == null || raw == JSONObject.NULL) return null
    if (raw is String) return raw.takeIf { it.isNotBlank() }
    if (raw is JSONObject) {
      val data = raw.optJSONObject("data")
      val msg =
          raw.optString("message").ifBlank {
            data?.optString("message").orEmpty().ifBlank { raw.optString("name") }
          }
      return msg.takeIf { it.isNotBlank() }
    }
    return raw.toString().takeIf { it.isNotBlank() }
  }

  private fun parseTimestampMs(obj: JSONObject?, key: String): Long =
      parseOptionalTimestampMs(obj, key) ?: 0L

  private fun parseOptionalTimestampMs(obj: JSONObject?, key: String): Long? {
    if (obj == null || !obj.has(key) || obj.isNull(key)) return null
    val raw = obj.opt(key) ?: return null
    return when (raw) {
      is Number -> raw.toLong()
      is String -> {
        raw.toLongOrNull() ?: parseIsoUtc(raw)
      }
      else -> null
    }
  }

  private fun parseIsoUtc(iso: String): Long? {
    val formats =
        listOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
        )
    for (pattern in formats) {
      val parsed =
          runCatching {
            SimpleDateFormat(pattern, Locale.US)
                .apply { timeZone = TimeZone.getTimeZone("UTC") }
                .parse(iso)
                ?.time
          }.getOrNull()
      if (parsed != null) return parsed
    }
    return null
  }
}
