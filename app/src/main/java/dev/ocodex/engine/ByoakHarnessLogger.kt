package dev.ocodex.engine

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Dedicated, thread-safe rolling logger for the BYOAK Harness & BYOAK Direct system.
 * Completely isolated from [OpenCodeEngineManager] logs so BYOAK events (bridge-only boot,
 * agent creation, model fetches, tool calls, key rotations, and errors) never mix with
 * OpenCode engine logs and have their own live console in BYOAK Settings.
 */
object ByoakHarnessLogger {
  private const val MAX_LOG_LINES = 300

  private val _logs = MutableStateFlow<List<EngineLogEntry>>(emptyList())
  val logs: StateFlow<List<EngineLogEntry>> = _logs.asStateFlow()

  fun append(level: LogLevel, message: String) {
    val clean = message.trim()
    if (clean.isEmpty()) return
    val entry =
        EngineLogEntry(
            timestampMs = System.currentTimeMillis(),
            level = level,
            message = clean,
        )
    _logs.update { current ->
      if (current.size >= MAX_LOG_LINES) {
        current.drop(current.size - MAX_LOG_LINES + 1) + entry
      } else {
        current + entry
      }
    }
  }

  fun info(message: String) = append(LogLevel.INFO, message)

  fun warn(message: String) = append(LogLevel.WARN, message)

  fun error(message: String) = append(LogLevel.ERROR, message)

  fun stdout(message: String) = append(LogLevel.STDOUT, message)

  fun clear() {
    _logs.value = emptyList()
  }

  fun formatAll(entries: List<EngineLogEntry> = _logs.value): String {
    if (entries.isEmpty()) return "(no BYOAK harness logs)"
    val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
    return entries.joinToString("\n") { e ->
      "[${fmt.format(Date(e.timestampMs))}] [${e.level}] ${e.message}"
    }
  }
}
