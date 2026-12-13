package dev.ocodex.engine

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

enum class AgentSleepMode(val wireValue: String, val displayName: String) {
  DEEP_SLEEP("deep_sleep", "Deep Sleep · Close App"),
  LIGHT_SLEEP("light_sleep", "Light Sleep · Keep Background"),
  ;

  companion object {
    fun fromWire(value: String?): AgentSleepMode =
        entries.firstOrNull { it.wireValue.equals(value, ignoreCase = true) } ?: DEEP_SLEEP
  }
}

enum class AgentClockStatus(val wireValue: String) {
  SCHEDULED("scheduled"),
  FIRED("fired"),
  COMPLETED("completed"),
  CANCELLED("cancelled"),
  FAILED("failed"),
  ;

  companion object {
    fun fromWire(value: String?): AgentClockStatus =
        entries.firstOrNull { it.wireValue.equals(value, ignoreCase = true) } ?: SCHEDULED
  }
}

enum class AgentClockSessionTarget(val wireValue: String, val displayName: String) {
  SAME_SESSION("same_session", "Same session"),
  NEW_SESSION("new_session", "New session"),
  ;

  companion object {
    fun fromWire(value: String?): AgentClockSessionTarget =
        when (value?.trim()?.lowercase()) {
          "new", "new_session", "new-session", "separate", "fresh" -> NEW_SESSION
          else -> SAME_SESSION
        }
  }
}

data class AgentClockItem(
    val id: String,
    val label: String,
    val prompt: String,
    val triggerAtMs: Long,
    val createdAtMs: Long,
    val sleepMode: AgentSleepMode,
    val targetAgentMode: AgentMode,
    val targetSessionId: String = "",
    val sessionTarget: AgentClockSessionTarget = AgentClockSessionTarget.SAME_SESSION,
    val newSessionTitle: String = "",
    val targetHarnessProfileId: String = "",
    val workspacePath: String = "",
    val watchJobId: String = "",
    val watchCommand: String = "",
    val closeAfterWake: Boolean = false,
    val chainDepth: Int = 1,
    val status: AgentClockStatus = AgentClockStatus.SCHEDULED,
    val lastResultSummary: String = "",
)

/**
 * Persistent JSON store for scheduled and historical Agent Clock wake-ups.
 * Backed by SharedPreferences so scheduled alarms survive full app closure
 * (Deep Sleep) and phone reboots.
 */
class AgentClockStore(context: Context) {
  private val prefs =
      context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

  @Synchronized
  fun loadAll(): List<AgentClockItem> = runCatching {
    val raw = prefs.getString(KEY_ITEMS, null).orEmpty()
    if (raw.isBlank()) return@runCatching emptyList()
    val arr = JSONArray(raw)
    val out = mutableListOf<AgentClockItem>()
    for (i in 0 until arr.length()) {
      val o = arr.optJSONObject(i) ?: continue
      val id = o.optString("id").trim()
      if (id.isEmpty()) continue
      out.add(
          AgentClockItem(
              id = id,
              label = o.optString("label", "Agent Clock"),
              prompt = o.optString("prompt"),
              triggerAtMs = o.optLong("triggerAtMs", 0L),
              createdAtMs = o.optLong("createdAtMs", 0L),
              sleepMode = AgentSleepMode.fromWire(o.optString("sleepMode")),
              targetAgentMode = AgentMode.fromWire(o.optString("targetAgentMode")),
              targetSessionId = o.optString("targetSessionId"),
              sessionTarget = AgentClockSessionTarget.fromWire(o.optString("sessionTarget")),
              newSessionTitle = o.optString("newSessionTitle"),
              targetHarnessProfileId = o.optString("targetHarnessProfileId"),
              workspacePath = o.optString("workspacePath"),
              watchJobId = o.optString("watchJobId"),
              watchCommand = o.optString("watchCommand"),
              closeAfterWake = o.optBoolean("closeAfterWake", false),
              chainDepth = o.optInt("chainDepth", 1).coerceAtLeast(1),
              status = AgentClockStatus.fromWire(o.optString("status")),
              lastResultSummary = o.optString("lastResultSummary"),
          ),
      )
    }
    out.sortedByDescending { it.createdAtMs }
  }.getOrDefault(emptyList())

  @Synchronized
  fun saveAll(items: List<AgentClockItem>) {
    val bounded =
        items
            .sortedByDescending { it.createdAtMs }
            .take(MAX_STORED_ITEMS)
    val arr = JSONArray()
    bounded.forEach { item ->
      arr.put(
          JSONObject()
              .put("id", item.id)
              .put("label", item.label)
              .put("prompt", item.prompt)
              .put("triggerAtMs", item.triggerAtMs)
              .put("createdAtMs", item.createdAtMs)
              .put("sleepMode", item.sleepMode.wireValue)
              .put("targetAgentMode", item.targetAgentMode.wireValue)
              .put("targetSessionId", item.targetSessionId)
              .put("sessionTarget", item.sessionTarget.wireValue)
              .put("newSessionTitle", item.newSessionTitle)
              .put("targetHarnessProfileId", item.targetHarnessProfileId)
              .put("workspacePath", item.workspacePath)
              .put("watchJobId", item.watchJobId)
              .put("watchCommand", item.watchCommand)
              .put("closeAfterWake", item.closeAfterWake)
              .put("chainDepth", item.chainDepth)
              .put("status", item.status.wireValue)
              .put("lastResultSummary", item.lastResultSummary),
      )
    }
    prefs.edit().putString(KEY_ITEMS, arr.toString()).commit()
    AgentClockWakeBus.publishList(bounded)
  }

  @Synchronized
  fun upsert(item: AgentClockItem): List<AgentClockItem> {
    val next = loadAll().filterNot { it.id == item.id } + item
    saveAll(next)
    return next.sortedByDescending { it.createdAtMs }
  }

  @Synchronized
  fun getById(id: String): AgentClockItem? = loadAll().firstOrNull { it.id == id }

  @Synchronized
  fun findScheduledByJobId(jobId: String): AgentClockItem? =
      loadAll().firstOrNull {
        it.status == AgentClockStatus.SCHEDULED && it.watchJobId.isNotBlank() && it.watchJobId == jobId
      }

  @Synchronized
  fun updateStatus(
      id: String,
      status: AgentClockStatus,
      summary: String? = null,
  ): AgentClockItem? {
    val all = loadAll()
    var updated: AgentClockItem? = null
    val next =
        all.map { item ->
          if (item.id == id) {
            val copy =
                item.copy(
                    status = status,
                    lastResultSummary = summary ?: item.lastResultSummary,
                )
            updated = copy
            copy
          } else {
            item
          }
        }
    if (updated != null) saveAll(next)
    return updated
  }

  @Synchronized
  fun clearHistory(): List<AgentClockItem> {
    val activeOnly = loadAll().filter { it.status == AgentClockStatus.SCHEDULED }
    saveAll(activeOnly)
    return activeOnly
  }

  companion object {
    private const val PREFS_NAME = "opencodex_agent_clock"
    private const val KEY_ITEMS = "clock_items_v1"
    private const val MAX_STORED_ITEMS = 40
  }
}

/**
 * Process-wide reactive bridge between BroadcastReceivers / ForegroundService
 * and OpencodeXViewModel so Agent Clock wake-ups and status updates are never
 * dropped whether MainActivity is already running or cold-started by an alarm.
 */
object AgentClockWakeBus {
  data class PendingWake(
      val clockId: String,
      val promptOverride: String? = null,
      val wokenAtMs: Long = System.currentTimeMillis(),
  )

  private val _clocks = MutableStateFlow<List<AgentClockItem>>(emptyList())
  val clocks: StateFlow<List<AgentClockItem>> = _clocks.asStateFlow()

  private val _pendingWake = MutableStateFlow<PendingWake?>(null)
  val pendingWake: StateFlow<PendingWake?> = _pendingWake.asStateFlow()

  fun publishList(items: List<AgentClockItem>) {
    _clocks.value = items
  }

  fun refresh(context: Context) {
    _clocks.value = AgentClockStore(context).loadAll()
  }

  fun enqueueWake(clockId: String, promptOverride: String? = null) {
    _pendingWake.value = PendingWake(clockId = clockId, promptOverride = promptOverride)
  }

  fun consumeWake(clockId: String) {
    if (_pendingWake.value?.clockId == clockId) {
      _pendingWake.value = null
    }
  }
}
