package dev.ocodex.engine

import dev.ocodex.opencode.OpenCodeAssistantPart
import dev.ocodex.opencode.OpenCodeMessage
import dev.ocodex.opencode.ToolRunStatus
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

data class BotWorker(
    val id: String,
    val name: String,
    val status: String, // idle | running | retrying
    val currentTaskId: String = "",
    val currentTaskTitle: String = "",
    val currentCommand: String = "",
    val completedCount: Int = 0,
    val failedCount: Int = 0,
    val lastActivityMs: Long = 0L,
) {
  val isBusy: Boolean
    get() = status == "running" || status == "retrying"

  companion object {
    fun fromJson(o: JSONObject): BotWorker =
        BotWorker(
            id = o.optString("id"),
            name = o.optString("name", o.optString("id")),
            status = o.optString("status", "idle"),
            currentTaskId = o.optString("currentTaskId"),
            currentTaskTitle = o.optString("currentTaskTitle"),
            currentCommand = o.optString("currentCommand"),
            completedCount = o.optInt("completedCount", 0),
            failedCount = o.optInt("failedCount", 0),
            lastActivityMs = o.optLong("lastActivityMs", 0L),
        )
  }
}

data class AttemptLog(
    val attempt: Int,
    val botId: String,
    val command: String,
    val strategy: String, // explicit | playbook | error_fix | auto_adjust
    val exitCode: Int,
    val durationMs: Long,
    val errorSignature: String = "",
    val outputTail: String = "",
    val note: String = "",
    val timestampMs: Long = 0L,
) {
  companion object {
    fun fromJson(o: JSONObject): AttemptLog =
        AttemptLog(
            attempt = o.optInt("attempt", 1),
            botId = o.optString("botId"),
            command = o.optString("command"),
            strategy = o.optString("strategy", "explicit"),
            exitCode = o.optInt("exitCode", 0),
            durationMs = o.optLong("durationMs", 0L),
            errorSignature = o.optString("errorSignature"),
            outputTail = o.optString("outputTail"),
            note = o.optString("note"),
            timestampMs = o.optLong("timestampMs", 0L),
        )
  }
}

data class SwarmTask(
    val id: String,
    val title: String,
    val goal: String,
    val dir: String,
    val commands: List<String> = emptyList(),
    val autoMatchPlaybook: Boolean = true,
    val status: String = "queued", // queued | running | completed | dead_end | cancelled
    val assignedBotId: String = "",
    val maxRetries: Int = 5,
    val wakeOnDeadEnd: Boolean = true,
    val wakeOnComplete: Boolean = false,
    val sessionTarget: String = "same_session",
    val sessionTitle: String = "",
    val attempts: List<AttemptLog> = emptyList(),
    val winningCommand: String = "",
    val finalNote: String = "",
    val createdAtMs: Long = 0L,
    val startedAtMs: Long = 0L,
    val endedAtMs: Long = 0L,
) {
  val isActive: Boolean
    get() = status == "queued" || status == "running"

  val isDeadEnd: Boolean
    get() = status == "dead_end"

  val isCompleted: Boolean
    get() = status == "completed"

  fun buildAiReportPrompt(): String =
      buildString {
        append(
            if (isDeadEnd) {
              "[Agent Swarm Dead-End Escalation]\n"
            } else {
              "[Agent Swarm Task Field Report]\n"
            }
        )
        append("Task: ").append(title).append(" (").append(id).append(")\n")
        append("Goal: ").append(goal).append("\n")
        append("Workspace dir: ").append(dir).append("\n")
        append("Status: ").append(status).append("\n")
        if (winningCommand.isNotBlank()) {
          append("Winning command: ").append(winningCommand).append("\n")
        }
        if (finalNote.isNotBlank()) {
          append("Bot conclusion: ").append(finalNote).append("\n")
        }
        if (attempts.isNotEmpty()) {
          append("\nAttempts tried by local bots:\n")
          attempts.forEach { a ->
            append("- #").append(a.attempt)
                .append(" [").append(a.botId).append(" / ").append(a.strategy).append("] ")
                .append("exit=").append(a.exitCode)
                .append(" (").append(a.durationMs).append("ms): `")
                .append(a.command).append("`\n")
            if (a.errorSignature.isNotBlank()) {
              append("  Error signature: ").append(a.errorSignature).append("\n")
            }
            if (a.note.isNotBlank()) {
              append("  Bot note: ").append(a.note).append("\n")
            }
            if (a.outputTail.isNotBlank()) {
              append("  Output tail:\n  ").append(a.outputTail.trim().takeLast(600).replace("\n", "\n  ")).append("\n")
            }
          }
        }
        append(
            if (isDeadEnd) {
              "\nPlease diagnose why the bots hit a dead end, fix the root cause, and teach the winning pattern back to the Swarm Playbook."
            } else {
              "\nReview the Swarm results above and proceed with the next step."
            }
        )
      }

  companion object {
    fun fromJson(o: JSONObject): SwarmTask =
        SwarmTask(
            id = o.optString("id"),
            title = o.optString("title"),
            goal = o.optString("goal"),
            dir = o.optString("dir"),
            commands = jsonStringList(o.optJSONArray("commands")),
            autoMatchPlaybook = o.optBoolean("autoMatchPlaybook", true),
            status = o.optString("status", "queued"),
            assignedBotId = o.optString("assignedBotId"),
            maxRetries = o.optInt("maxRetries", 5),
            wakeOnDeadEnd = o.optBoolean("wakeOnDeadEnd", true),
            wakeOnComplete = o.optBoolean("wakeOnComplete", false),
            sessionTarget = o.optString("sessionTarget", "same_session"),
            sessionTitle = o.optString("sessionTitle"),
            attempts = jsonObjectList(o.optJSONArray("attempts"), AttemptLog::fromJson),
            winningCommand = o.optString("winningCommand"),
            finalNote = o.optString("finalNote"),
            createdAtMs = o.optLong("createdAtMs", 0L),
            startedAtMs = o.optLong("startedAtMs", 0L),
            endedAtMs = o.optLong("endedAtMs", 0L),
        )
  }
}

data class PlaybookPattern(
    val id: String,
    val title: String,
    val triggers: List<String> = emptyList(),
    val commands: List<String> = emptyList(),
    val fixesErrorSignature: String = "",
    val notes: String = "",
    val source: String = "manual", // ai_recorded | swarm_learned | manual
    val successCount: Int = 0,
    val failCount: Int = 0,
    val avgDurationMs: Long = 0L,
    val createdAtMs: Long = 0L,
    val lastUsedMs: Long = 0L,
) {
  val successRatePercent: Int
    get() {
      val total = successCount + failCount
      return if (total <= 0) 100 else ((successCount * 100) / total).coerceIn(0, 100)
    }

  companion object {
    fun fromJson(o: JSONObject): PlaybookPattern =
        PlaybookPattern(
            id = o.optString("id"),
            title = o.optString("title"),
            triggers = jsonStringList(o.optJSONArray("triggers")),
            commands = jsonStringList(o.optJSONArray("commands")),
            fixesErrorSignature = o.optString("fixesErrorSignature"),
            notes = o.optString("notes"),
            source = o.optString("source", "manual"),
            successCount = o.optInt("successCount", 0),
            failCount = o.optInt("failCount", 0),
            avgDurationMs = o.optLong("avgDurationMs", 0L),
            createdAtMs = o.optLong("createdAtMs", 0L),
            lastUsedMs = o.optLong("lastUsedMs", 0L),
        )
  }
}

data class AvoidRule(
    val id: String,
    val commandPattern: String,
    val errorSignature: String = "",
    val reason: String = "",
    val source: String = "swarm_learned",
    val failCount: Int = 1,
    val createdAtMs: Long = 0L,
    val lastSeenMs: Long = 0L,
) {
  companion object {
    fun fromJson(o: JSONObject): AvoidRule =
        AvoidRule(
            id = o.optString("id"),
            commandPattern = o.optString("commandPattern"),
            errorSignature = o.optString("errorSignature"),
            reason = o.optString("reason"),
            source = o.optString("source", "swarm_learned"),
            failCount = o.optInt("failCount", 1),
            createdAtMs = o.optLong("createdAtMs", 0L),
            lastSeenMs = o.optLong("lastSeenMs", 0L),
        )
  }
}

data class SwarmNote(
    val id: String,
    val source: String = "bot", // bot | ai | user
    val kind: String = "learned", // success | failure | recovery | dead_end | learned | avoid
    val taskId: String = "",
    val title: String = "",
    val body: String = "",
    val timestampMs: Long = 0L,
) {
  companion object {
    fun fromJson(o: JSONObject): SwarmNote =
        SwarmNote(
            id = o.optString("id"),
            source = o.optString("source", "bot"),
            kind = o.optString("kind", "learned"),
            taskId = o.optString("taskId"),
            title = o.optString("title"),
            body = o.optString("body"),
            timestampMs = o.optLong("timestampMs", 0L),
        )
  }
}

data class SwarmMetrics(
    val totalTasksCompleted: Int = 0,
    val totalDeadEnds: Int = 0,
    val totalAutoRecoveries: Int = 0,
    val totalPatternsLearned: Int = 0,
    val totalAvoidRules: Int = 0,
    val estimatedAiCallsSaved: Int = 0,
) {
  companion object {
    fun fromJson(o: JSONObject?): SwarmMetrics {
      if (o == null) return SwarmMetrics()
      return SwarmMetrics(
          totalTasksCompleted = o.optInt("totalTasksCompleted", 0),
          totalDeadEnds = o.optInt("totalDeadEnds", 0),
          totalAutoRecoveries = o.optInt("totalAutoRecoveries", 0),
          totalPatternsLearned = o.optInt("totalPatternsLearned", 0),
          totalAvoidRules = o.optInt("totalAvoidRules", 0),
          estimatedAiCallsSaved = o.optInt("estimatedAiCallsSaved", 0),
      )
    }
  }
}

data class SwarmSnapshot(
    val workerCount: Int = 3,
    val autoLearnEnabled: Boolean = true,
    val workers: List<BotWorker> = emptyList(),
    val tasks: List<SwarmTask> = emptyList(),
    val playbook: List<PlaybookPattern> = emptyList(),
    val avoidRules: List<AvoidRule> = emptyList(),
    val notes: List<SwarmNote> = emptyList(),
    val metrics: SwarmMetrics = SwarmMetrics(),
) {
  val busyWorkerCount: Int
    get() = workers.count { it.isBusy }

  val activeTaskCount: Int
    get() = tasks.count { it.isActive }

  val deadEndTaskCount: Int
    get() = tasks.count { it.isDeadEnd }

  companion object {
    fun fromJson(o: JSONObject): SwarmSnapshot =
        SwarmSnapshot(
            workerCount = o.optInt("workerCount", 3),
            autoLearnEnabled = o.optBoolean("autoLearnEnabled", true),
            workers = jsonObjectList(o.optJSONArray("workers"), BotWorker::fromJson),
            tasks = jsonObjectList(o.optJSONArray("tasks"), SwarmTask::fromJson),
            playbook = jsonObjectList(o.optJSONArray("playbook"), PlaybookPattern::fromJson),
            avoidRules = jsonObjectList(o.optJSONArray("avoidRules"), AvoidRule::fromJson),
            notes = jsonObjectList(o.optJSONArray("notes"), SwarmNote::fromJson),
            metrics = SwarmMetrics.fromJson(o.optJSONObject("metrics")),
        )
  }
}

private fun jsonStringList(arr: JSONArray?): List<String> {
  if (arr == null) return emptyList()
  return buildList {
    for (i in 0 until arr.length()) {
      val v = arr.opt(i)
      if (v is String && v.isNotBlank()) add(v)
    }
  }
}

private fun <T> jsonObjectList(arr: JSONArray?, mapper: (JSONObject) -> T): List<T> {
  if (arr == null) return emptyList()
  return buildList {
    for (i in 0 until arr.length()) {
      val obj = arr.optJSONObject(i) ?: continue
      add(mapper(obj))
    }
  }
}

/**
 * Passively observes completed OpenCode assistant turns and extracts safe,
 * secret-scrubbed shell tool executions so the Agent Swarm continuously learns
 * from OpenCode (in addition to BYOAK Harness which observes directly on the Go bridge).
 */
object OpenCodeSwarmObserver {

  data class TechnicalObservation(
      val observationKey: String,
      val goal: String,
      val command: String,
      val output: String,
      val isError: Boolean,
      val durationMs: Long,
  )

  private val shellToolNames = setOf("bash", "shell", "sh", "terminal", "execute", "run_command", "exec")

  private val secretPatterns =
      listOf(
          Regex("""github_pat_[A-Za-z0-9_]{12,}"""),
          Regex("""gh[pousr]_[A-Za-z0-9]{16,}"""),
          Regex("""sk-[A-Za-z0-9_\-]{16,}"""),
          Regex("""AIza[0-9A-Za-z\-_]{20,}"""),
          Regex("""(?i)(Bearer\s+)[A-Za-z0-9._\-]{12,}"""),
          Regex("""(?i)(https?://[^/\s:@]+:)[^@\s]+(@)"""),
          Regex("""(?i)\b([A-Z0-9_]*(?:TOKEN|SECRET|PASSWORD|API_KEY|PASSWD)[A-Z0-9_]*)=([^\s"'`]+)"""),
      )

  private val unsafeFragments =
      listOf(
          "rm -rf /",
          "rm -fr /",
          "mkfs",
          "dd if=",
          ":(){",
          "shutdown",
          "reboot",
          "ocodex-ctl ",
      )

  fun scrubSecrets(raw: String): String {
    var s = raw
    s = secretPatterns[0].replace(s, "[REDACTED_GH_PAT]")
    s = secretPatterns[1].replace(s, "[REDACTED_GH_TOKEN]")
    s = secretPatterns[2].replace(s, "[REDACTED_API_KEY]")
    s = secretPatterns[3].replace(s, "[REDACTED_GOOGLE_KEY]")
    s = secretPatterns[4].replace(s) { "${it.groupValues[1]}[REDACTED]" }
    s = secretPatterns[5].replace(s) { "${it.groupValues[1]}[REDACTED]${it.groupValues[2]}" }
    s = secretPatterns[6].replace(s) { "${it.groupValues[1]}=[REDACTED]" }
    return s
  }

  fun isSafeToAutoLearn(command: String): Boolean {
    val clean = command.trim()
    if (clean.length < 3 || clean.length > 600) return false
    val lower = clean.lowercase(Locale.US)
    if (unsafeFragments.any { lower.contains(it) }) return false
    // Skip pure read-only trivial navigation/listing that aren't useful reusable tasks
    if (lower == "pwd" || lower == "ls" || lower == "ls -la" || lower == "ls -l") return false
    return true
  }

  fun extractShellCommand(part: OpenCodeAssistantPart.ToolPart): String {
    val raw = part.rawInputJson.trim()
    if (raw.startsWith("{")) {
      runCatching {
        val obj = JSONObject(raw)
        val cmd =
            obj.optString("command")
                .ifBlank { obj.optString("cmd") }
                .ifBlank { obj.optString("script") }
        if (cmd.isNotBlank()) return cmd.trim()
      }
    }
    return part.inputSummary.trim()
  }

  fun extractFromMessages(messages: List<OpenCodeMessage>): List<TechnicalObservation> {
    if (messages.isEmpty()) return emptyList()
    val results = mutableListOf<TechnicalObservation>()
    var latestUserGoal = ""

    for (msg in messages) {
      when (msg) {
        is OpenCodeMessage.UserMessage -> {
          val text = msg.text.trim()
          if (text.isNotEmpty() && !text.startsWith("[Agent Swarm")) {
            latestUserGoal = text.take(220)
          }
        }
        is OpenCodeMessage.AssistantMessage -> {
          for (part in msg.parts) {
            if (part !is OpenCodeAssistantPart.ToolPart) continue
            if (part.status != ToolRunStatus.COMPLETED && part.status != ToolRunStatus.ERROR) continue
            val toolName = part.name.lowercase(Locale.US)
            if (shellToolNames.none { toolName == it || toolName.endsWith("_$it") }) continue

            val rawCmd = extractShellCommand(part)
            val scrubbedCmd = scrubSecrets(rawCmd).trim()
            if (!isSafeToAutoLearn(scrubbedCmd)) continue

            val isErr = part.status == ToolRunStatus.ERROR || !part.errorMessage.isNullOrBlank()
            val rawOut =
                if (!part.errorMessage.isNullOrBlank()) {
                  "${part.errorMessage}\n${part.outputSummary}".trim()
                } else {
                  part.outputSummary.trim()
                }
            val dur =
                if (part.createdMs > 0L && (part.completedMs ?: 0L) >= part.createdMs) {
                  (part.completedMs ?: part.createdMs) - part.createdMs
                } else {
                  0L
                }
            results +=
                TechnicalObservation(
                    observationKey = "${msg.id}:${part.id}:${part.status.name}",
                    goal = scrubSecrets(latestUserGoal.ifBlank { scrubbedCmd.take(80) }),
                    command = scrubbedCmd,
                    output = scrubSecrets(rawOut).takeLast(1200),
                    isError = isErr,
                    durationMs = dur,
                )
          }
        }
        is OpenCodeMessage.LedgerNote -> Unit
      }
    }
    return results
  }
}
