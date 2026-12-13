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
    val strategy: String, // explicit | playbook | error_fix | auto_adjust | bg_recovery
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
    val status: String = "queued", // queued | running | completed | recovered | dead_end | cancelled
    val assignedBotId: String = "",
    val maxRetries: Int = 5,
    val wakeOnDeadEnd: Boolean = true,
    val wakeOnComplete: Boolean = false,
    val sessionTarget: String = "same_session",
    val sessionTitle: String = "",
    val originJobId: String = "",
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

  val isRecovered: Boolean
    get() = status == "recovered"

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
            originJobId = o.optString("originJobId"),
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

/**
 * Compact, strictly structured technical memory entry (file diff, small write,
 * or verified shell recipe — never raw chat prose).
 */
data class TechRecipe(
    val id: String,
    val kind: String, // file_edit | file_write | shell_recipe
    val title: String,
    val triggers: List<String> = emptyList(),
    val errorSignature: String = "",
    val filePath: String = "",
    val oldSnippet: String = "",
    val newSnippet: String = "",
    val command: String = "",
    val verifyCommand: String = "",
    val whyNote: String = "",
    val source: String = "ai_recorded",
    val successCount: Int = 1,
    val createdAtMs: Long = 0L,
    val lastUsedMs: Long = 0L,
) {
  val runnableCommand: String
    get() = command.ifBlank { verifyCommand }

  companion object {
    fun fromJson(o: JSONObject): TechRecipe =
        TechRecipe(
            id = o.optString("id"),
            kind = o.optString("kind", "shell_recipe"),
            title = o.optString("title"),
            triggers = jsonStringList(o.optJSONArray("triggers")),
            errorSignature = o.optString("errorSignature"),
            filePath = o.optString("filePath"),
            oldSnippet = o.optString("oldSnippet"),
            newSnippet = o.optString("newSnippet"),
            command = o.optString("command"),
            verifyCommand = o.optString("verifyCommand"),
            whyNote = o.optString("whyNote"),
            source = o.optString("source", "ai_recorded"),
            successCount = o.optInt("successCount", 1),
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
    val immediate: Boolean = false,
    val failCount: Int = 1,
    val createdAtMs: Long = 0L,
    val lastSeenMs: Long = 0L,
) {
  val isImmediateBlock: Boolean
    get() = immediate || source == "manual"

  companion object {
    fun fromJson(o: JSONObject): AvoidRule =
        AvoidRule(
            id = o.optString("id"),
            commandPattern = o.optString("commandPattern"),
            errorSignature = o.optString("errorSignature"),
            reason = o.optString("reason"),
            source = o.optString("source", "swarm_learned"),
            immediate = o.optBoolean("immediate", false),
            failCount = o.optInt("failCount", 1),
            createdAtMs = o.optLong("createdAtMs", 0L),
            lastSeenMs = o.optLong("lastSeenMs", 0L),
        )
  }
}

data class SwarmNote(
    val id: String,
    val source: String = "bot", // bot | ai | user
    val kind: String = "learned", // success | failure | recovery | dead_end | learned | avoid | bg_job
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
    val totalTechRecipes: Int = 0,
    val backgroundJobsWatched: Int = 0,
    val backgroundJobsAutoFixed: Int = 0,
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
          totalTechRecipes = o.optInt("totalTechRecipes", 0),
          backgroundJobsWatched = o.optInt("backgroundJobsWatched", 0),
          backgroundJobsAutoFixed = o.optInt("backgroundJobsAutoFixed", 0),
          estimatedAiCallsSaved = o.optInt("estimatedAiCallsSaved", 0),
      )
    }
  }
}

data class SwarmSnapshot(
    val workerCount: Int = 2,
    val maxSafeWorkers: Int = 2,
    val deviceRamMb: Int = 0,
    val ramGuardActive: Boolean = false,
    val autoLearnEnabled: Boolean = true,
    val autoRecoverBgJobs: Boolean = true,
    val stateSizeBytes: Int = 0,
    val workers: List<BotWorker> = emptyList(),
    val tasks: List<SwarmTask> = emptyList(),
    val playbook: List<PlaybookPattern> = emptyList(),
    val recipes: List<TechRecipe> = emptyList(),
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
            workerCount = o.optInt("workerCount", 2),
            maxSafeWorkers = o.optInt("maxSafeWorkers", 4).coerceIn(1, 6),
            deviceRamMb = o.optInt("deviceRamMb", 0),
            ramGuardActive = o.optBoolean("ramGuardActive", false),
            autoLearnEnabled = o.optBoolean("autoLearnEnabled", true),
            autoRecoverBgJobs = o.optBoolean("autoRecoverBgJobs", true),
            stateSizeBytes = o.optInt("stateSizeBytes", 0),
            workers = jsonObjectList(o.optJSONArray("workers"), BotWorker::fromJson),
            tasks = jsonObjectList(o.optJSONArray("tasks"), SwarmTask::fromJson),
            playbook = jsonObjectList(o.optJSONArray("playbook"), PlaybookPattern::fromJson),
            recipes = jsonObjectList(o.optJSONArray("recipes"), TechRecipe::fromJson),
            avoidRules = jsonObjectList(o.optJSONArray("avoidRules"), AvoidRule::fromJson),
            notes = jsonObjectList(o.optJSONArray("notes"), SwarmNote::fromJson),
            metrics = SwarmMetrics.fromJson(o.optJSONObject("metrics")),
        )
  }
}

data class SwarmSearchResult(
    val query: String = "",
    val playbook: List<PlaybookPattern> = emptyList(),
    val recipes: List<TechRecipe> = emptyList(),
    val avoidRules: List<AvoidRule> = emptyList(),
    val notes: List<SwarmNote> = emptyList(),
) {
  val totalHits: Int
    get() = playbook.size + recipes.size + avoidRules.size + notes.size

  companion object {
    fun fromJson(o: JSONObject): SwarmSearchResult =
        SwarmSearchResult(
            query = o.optString("query"),
            playbook = jsonObjectList(o.optJSONArray("playbook"), PlaybookPattern::fromJson),
            recipes = jsonObjectList(o.optJSONArray("recipes"), TechRecipe::fromJson),
            avoidRules = jsonObjectList(o.optJSONArray("avoidRules"), AvoidRule::fromJson),
            notes = jsonObjectList(o.optJSONArray("notes"), SwarmNote::fromJson),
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
 * Passively observes completed OpenCode & BYOAK Direct turns and extracts:
 * 1. Shell tool executions (`bash`/`shell`) -> DO Playbook / DON'T Avoid rules.
 * 2. Structured technical recipes (`edit`/`write` file diffs paired with passing
 *    verification commands, plus ONLY single-line fenced shell blocks from replies —
 *    NEVER raw conversational prose!).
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

  data class StructuredRecipeObservation(
      val observationKey: String,
      val recipeKind: String, // file_edit | file_write | shell_recipe
      val title: String,
      val goal: String,
      val filePath: String = "",
      val oldSnippet: String = "",
      val newSnippet: String = "",
      val command: String = "",
      val verifyCommand: String = "",
  )

  private val shellToolNames = setOf("bash", "shell", "sh", "terminal", "execute", "run_command", "exec")
  private val editToolNames = setOf("edit", "replace", "patch", "str_replace", "edit_file")
  private val writeToolNames = setOf("write", "write_file", "create_file")
  private val fencedShellRegex = Regex("""```(?:bash|sh|shell|zsh)\s*\n([\s\S]*?)```""")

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

  /**
   * Extracts strictly structured technical recipes from OpenCode tool calls
   * (`edit`/`write` paired with the next passing `bash` verify check) and ONLY
   * safe, single-line fenced shell blocks from assistant replies (works for
   * OpenCode AND BYOAK Direct; NEVER captures conversational prose).
   */
  fun extractStructuredRecipes(messages: List<OpenCodeMessage>): List<StructuredRecipeObservation> {
    if (messages.isEmpty()) return emptyList()
    val results = mutableListOf<StructuredRecipeObservation>()
    var latestUserGoal = ""

    for (msg in messages) {
      when (msg) {
        is OpenCodeMessage.UserMessage -> {
          val text = msg.text.trim()
          if (text.isNotEmpty() && !text.startsWith("[Agent Swarm")) {
            latestUserGoal = scrubSecrets(text).take(160)
          }
        }
        is OpenCodeMessage.AssistantMessage -> {
          val toolParts = msg.parts.filterIsInstance<OpenCodeAssistantPart.ToolPart>()
          for ((idx, part) in toolParts.withIndex()) {
            if (part.status != ToolRunStatus.COMPLETED) continue
            val toolName = part.name.lowercase(Locale.US)
            val raw = part.rawInputJson.trim()
            if (!raw.startsWith("{")) continue
            val obj = runCatching { JSONObject(raw) }.getOrNull() ?: continue

            // Find the nearest subsequent passing bash tool in this message as verification check
            val verifyCmd =
                toolParts
                    .drop(idx + 1)
                    .firstOrNull { next ->
                      next.status == ToolRunStatus.COMPLETED &&
                          shellToolNames.any {
                            val n = next.name.lowercase(Locale.US)
                            n == it || n.endsWith("_$it")
                          }
                    }
                    ?.let { scrubSecrets(extractShellCommand(it)).trim() }
                    ?.takeIf { isSafeToAutoLearn(it) }
                    .orEmpty()

            if (editToolNames.any { toolName == it || toolName.endsWith("_$it") }) {
              val path = obj.optString("path").ifBlank { obj.optString("filePath") }.trim()
              val oldStr =
                  obj.optString("old_string")
                      .ifBlank { obj.optString("oldString") }
                      .ifBlank { obj.optString("oldText") }
              val newStr =
                  obj.optString("new_string")
                      .ifBlank { obj.optString("newString") }
                      .ifBlank { obj.optString("newText") }
              if (path.isNotEmpty() && oldStr.isNotBlank() && newStr.isNotBlank() && oldStr != newStr) {
                results +=
                    StructuredRecipeObservation(
                        observationKey = "rcp:${msg.id}:${part.id}",
                        recipeKind = "file_edit",
                        title = "Edit ${path.substringAfterLast('/')}",
                        goal = latestUserGoal.ifBlank { "Edit $path" },
                        filePath = path,
                        oldSnippet = scrubSecrets(oldStr).take(400),
                        newSnippet = scrubSecrets(newStr).take(500),
                        verifyCommand = verifyCmd,
                    )
              }
            } else if (writeToolNames.any { toolName == it || toolName.endsWith("_$it") }) {
              val path = obj.optString("path").ifBlank { obj.optString("filePath") }.trim()
              val content = obj.optString("content")
              // Strictly cap compact writes (<= 500 bytes) to prevent JSON bloat
              if (path.isNotEmpty() && content.isNotBlank() && content.length <= 500) {
                results +=
                    StructuredRecipeObservation(
                        observationKey = "rcp:${msg.id}:${part.id}",
                        recipeKind = "file_write",
                        title = "Write ${path.substringAfterLast('/')}",
                        goal = latestUserGoal.ifBlank { "Write $path" },
                        filePath = path,
                        newSnippet = scrubSecrets(content).take(500),
                        verifyCommand = verifyCmd,
                    )
              }
            }
          }

          // Also extract ONLY clean fenced ```bash/sh commands from assistant text (zero prose!)
          val combinedText =
              msg.parts.filterIsInstance<OpenCodeAssistantPart.TextPart>().joinToString("\n") { it.text }
          if (combinedText.isNotBlank()) {
            val cmds = extractShellRecipesFromText(combinedText)
            cmds.forEachIndexed { cIdx, cmd ->
              results +=
                  StructuredRecipeObservation(
                      observationKey = "rcp_txt:${msg.id}:$cIdx:${cmd.hashCode()}",
                      recipeKind = "shell_recipe",
                      title = latestUserGoal.ifBlank { cmd.take(56) }.take(64),
                      goal = latestUserGoal.ifBlank { cmd },
                      command = cmd,
                  )
            }
          }
        }
        is OpenCodeMessage.LedgerNote -> Unit
      }
    }
    return results
  }

  fun extractShellRecipesFromText(replyText: String): List<String> {
    val out = mutableListOf<String>()
    val seen = hashSetOf<String>()
    for (match in fencedShellRegex.findAll(replyText)) {
      val block = match.groupValues.getOrNull(1).orEmpty()
      for (rawLine in block.lines()) {
        var line = rawLine.trim()
        if (line.isEmpty() || line.startsWith("#")) continue
        if (line.startsWith("$ ")) line = line.removePrefix("$ ").trim()
        if (line.contains("<") && line.contains(">")) continue
        if (line.contains("YOUR_") || line.contains("REPLACE_ME")) continue
        val scrubbed = scrubSecrets(line).replace(Regex("\\s+"), " ").trim()
        if (scrubbed.length > 260 || !isSafeToAutoLearn(scrubbed)) continue
        if (seen.add(scrubbed)) {
          out += scrubbed
          if (out.size >= 3) return out
        }
      }
    }
    return out
  }
}
