package dev.ocodex.opencode

/**
 * Strongly-typed Kotlin models mirroring OpenCode v2.4.6 HTTP API & SSE event schemas
 * (`anomalyco/opencode@v2.4.6`).
 */
data class OpenCodeServerInfo(
    val version: String,
    val pid: Int = 0,
    val hostname: String = "127.0.0.1",
)

data class OpenCodeModelRef(
    val providerID: String,
    val id: String,
    val variant: String? = null,
) {
  fun canonicalKey(): String =
      if (variant.isNullOrBlank()) "$providerID/$id" else "$providerID/$id#$variant"
}

data class OpenCodeModel(
    val id: String,
    val modelID: String,
    val providerID: String,
    val name: String,
    val status: String = "active",
    val enabled: Boolean = true,
    val contextLimit: Int = 0,
    val outputLimit: Int = 0,
    val inputCostPerMillion: Double = 0.0,
    val outputCostPerMillion: Double = 0.0,
    val isFree: Boolean = false,
) {
  fun toRef(): OpenCodeModelRef = OpenCodeModelRef(providerID = providerID, id = id)
}

data class OpenCodeAgent(
    val id: String,
    val name: String,
    val description: String = "",
    val mode: String = "primary",
    val hidden: Boolean = false,
)

data class OpenCodeProvider(
    val id: String,
    val name: String,
    val connected: Boolean = false,
)

data class OpenCodeSession(
    val id: String,
    val title: String,
    val directory: String,
    val agentId: String? = null,
    val modelRef: OpenCodeModelRef? = null,
    val createdAtMs: Long = 0L,
    val updatedAtMs: Long = 0L,
    val busyAtMs: Long? = null,
    val idleAtMs: Long? = null,
    val outcome: String? = null,
    val totalCostUsd: Double = 0.0,
) {
  val isBusy: Boolean
    get() = busyAtMs != null && (idleAtMs == null || busyAtMs > idleAtMs)
}

enum class ToolRunStatus {
  STREAMING,
  RUNNING,
  COMPLETED,
  ERROR,
}

sealed interface OpenCodeAssistantPart {
  data class TextPart(
      val ordinal: Int,
      val text: String,
  ) : OpenCodeAssistantPart

  data class ReasoningPart(
      val ordinal: Int,
      val text: String,
      val createdMs: Long = 0L,
      val completedMs: Long? = null,
  ) : OpenCodeAssistantPart

  data class ToolPart(
      val id: String,
      val name: String,
      val status: ToolRunStatus,
      val inputSummary: String = "",
      val rawInputJson: String = "",
      val outputSummary: String = "",
      val errorMessage: String? = null,
      val createdMs: Long = 0L,
      val completedMs: Long? = null,
  ) : OpenCodeAssistantPart
}

sealed interface OpenCodeMessage {
  val id: String
  val sessionID: String
  val createdAtMs: Long

  data class UserMessage(
      override val id: String,
      override val sessionID: String,
      val text: String,
      override val createdAtMs: Long = 0L,
  ) : OpenCodeMessage

  data class AssistantMessage(
      override val id: String,
      override val sessionID: String,
      val agentId: String,
      val modelRef: OpenCodeModelRef?,
      val parts: List<OpenCodeAssistantPart>,
      val finish: String? = null,
      val costUsd: Double? = null,
      val errorMessage: String? = null,
      override val createdAtMs: Long = 0L,
      val completedAtMs: Long? = null,
  ) : OpenCodeMessage

  data class LedgerNote(
      override val id: String,
      override val sessionID: String,
      val kind: String,
      val summary: String,
      override val createdAtMs: Long = 0L,
  ) : OpenCodeMessage
}

data class OpenCodePermissionRequest(
    val id: String,
    val sessionID: String,
    val action: String,
    val resources: List<String>,
    val message: String? = null,
)

enum class PermissionDecision(val wireValue: String) {
  ONCE("once"),
  ALWAYS("always"),
  REJECT("reject"),
}

data class OpenCodeCredential(
    val id: String,
    val integrationID: String,
    val label: String,
    val active: Boolean,
    val type: String,
)

data class OpenCodeFileDiff(
    val file: String,
    val additions: Int = 0,
    val deletions: Int = 0,
    val status: String = "",
    val diffText: String = "",
)

/** One selectable option inside a string/multiselect form field. */
data class OpenCodeFormOption(
    val value: String,
    val label: String,
    val description: String = "",
)

/**
 * A single question/field of an agent-authored form (OpenCode 2.4.6 `question` tool /
 * `Form.Field` schema). `type` is one of: string, number, integer, boolean,
 * multiselect, external.
 */
data class OpenCodeFormField(
    val key: String,
    val type: String,
    val title: String,
    val description: String = "",
    val required: Boolean = false,
    val hidden: Boolean = false,
    val placeholder: String = "",
    val defaultValue: String = "",
    val options: List<OpenCodeFormOption> = emptyList(),
    val allowMultiple: Boolean = false,
    val minSelections: Int? = null,
    val maxSelections: Int? = null,
    val externalUrl: String = "",
)

/** A pending agent question the user must answer (SSE `form.created`). */
data class OpenCodeForm(
    val id: String,
    val sessionID: String,
    val title: String,
    val fields: List<OpenCodeFormField>,
)

/** A registered custom command exposed by `GET /api/command` (slash command). */
data class OpenCodeCommand(
    val name: String,
    val description: String = "",
)

/** The user's answers for a form: field key → string | number | boolean | list. */
typealias OpenCodeFormAnswers = Map<String, Any>

sealed interface OpenCodeSseEvent {
  data object ServerConnected : OpenCodeSseEvent
  data class SessionCreated(val sessionID: String) : OpenCodeSseEvent
  data class SessionRenamed(val sessionID: String, val title: String) : OpenCodeSseEvent
  data class SessionDeleted(val sessionID: String) : OpenCodeSseEvent
  data class SessionAgentSelected(val sessionID: String, val agentId: String) : OpenCodeSseEvent
  data class SessionModelSelected(val sessionID: String, val modelRef: OpenCodeModelRef) : OpenCodeSseEvent
  data class ExecutionStarted(val sessionID: String) : OpenCodeSseEvent
  data class ExecutionSucceeded(val sessionID: String) : OpenCodeSseEvent
  data class ExecutionFailed(val sessionID: String, val errorMessage: String) : OpenCodeSseEvent
  data class ExecutionInterrupted(val sessionID: String, val reason: String) : OpenCodeSseEvent
  data class StepStarted(
      val sessionID: String,
      val assistantMessageID: String,
      val agentId: String,
      val modelRef: OpenCodeModelRef?,
  ) : OpenCodeSseEvent
  data class StepEnded(
      val sessionID: String,
      val assistantMessageID: String,
      val costUsd: Double?,
  ) : OpenCodeSseEvent
  data class StepFailed(
      val sessionID: String,
      val assistantMessageID: String,
      val errorMessage: String,
  ) : OpenCodeSseEvent
  data class TextDelta(
      val sessionID: String,
      val assistantMessageID: String,
      val ordinal: Int,
      val delta: String,
  ) : OpenCodeSseEvent
  data class TextEnded(
      val sessionID: String,
      val assistantMessageID: String,
      val ordinal: Int,
      val text: String,
  ) : OpenCodeSseEvent
  data class ReasoningDelta(
      val sessionID: String,
      val assistantMessageID: String,
      val ordinal: Int,
      val delta: String,
  ) : OpenCodeSseEvent
  data class ReasoningEnded(
      val sessionID: String,
      val assistantMessageID: String,
      val ordinal: Int,
      val text: String,
  ) : OpenCodeSseEvent
  data class ToolInputStarted(
      val sessionID: String,
      val assistantMessageID: String,
      val toolId: String,
      val name: String,
  ) : OpenCodeSseEvent
  data class ToolCalled(
      val sessionID: String,
      val assistantMessageID: String,
      val toolId: String,
      val inputSummary: String,
      val rawInputJson: String,
  ) : OpenCodeSseEvent
  data class ToolFinished(
      val sessionID: String,
      val assistantMessageID: String,
      val toolId: String,
      val outputSummary: String,
      val errorMessage: String?,
  ) : OpenCodeSseEvent
  data class PermissionAsked(val request: OpenCodePermissionRequest) : OpenCodeSseEvent
  data class PermissionReplied(
      val sessionID: String,
      val requestID: String,
      val reply: String,
  ) : OpenCodeSseEvent
  data class FormCreated(val form: OpenCodeForm) : OpenCodeSseEvent
  data class FormReplied(val formID: String, val sessionID: String) : OpenCodeSseEvent
  data class FormCancelled(val formID: String, val sessionID: String) : OpenCodeSseEvent
  data class CatalogUpdated(val kind: String) : OpenCodeSseEvent
  data class Unknown(val type: String) : OpenCodeSseEvent
}
