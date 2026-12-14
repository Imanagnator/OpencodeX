package dev.ocodex.engine

import android.content.Context
import java.io.File
import java.nio.charset.StandardCharsets
import org.json.JSONArray
import org.json.JSONObject

/**
 * v5.2.0 Project spaces: a project is a persistent named folder under
 * `files/home/projects` with exactly ONE engine chat bound to it. The whole
 * folder is treated as source code and can be downloaded as a single zip.
 *
 * The registry is a small JSON file in the app's private storage so the drawer
 * can always rebuild the project list, even after Deep Sleep (full process
 * death) — same persistence contract as [HarnessThreadStore].
 */
data class ProjectSpace(
    val id: String,
    val name: String,
    val dirPath: String,
    /** Engine (OpenCode) session bound to this project; blank until connected. */
    val sessionId: String,
    val createdAtMs: Long,
)

class ProjectStore(context: Context) {
  private val file = File(context.applicationContext.filesDir, "projects_v1.json")

  @Synchronized
  fun load(): List<ProjectSpace> = runCatching {
    if (!file.isFile) return@runCatching emptyList()
    val arr = JSONArray(file.readText(StandardCharsets.UTF_8))
    (0 until arr.length())
        .mapNotNull { i ->
          val o = arr.optJSONObject(i) ?: return@mapNotNull null
          ProjectSpace(
              id = o.optString("id"),
              name = o.optString("name"),
              dirPath = o.optString("dirPath"),
              sessionId = o.optString("sessionId"),
              createdAtMs = o.optLong("createdAtMs", 0L),
          )
        }
        .filter { it.id.isNotBlank() && it.dirPath.isNotBlank() }
  }
      .getOrDefault(emptyList())

  @Synchronized
  fun save(projects: List<ProjectSpace>) {
    runCatching {
      val arr = JSONArray()
      projects.forEach { p ->
        arr.put(
            JSONObject()
                .put("id", p.id)
                .put("name", p.name)
                .put("dirPath", p.dirPath)
                .put("sessionId", p.sessionId)
                .put("createdAtMs", p.createdAtMs),
        )
      }
      file.writeText(arr.toString(), StandardCharsets.UTF_8)
    }
  }

  @Synchronized
  fun add(project: ProjectSpace): List<ProjectSpace> {
    val next = load().filterNot { it.id == project.id } + project
    save(next)
    return next
  }

  @Synchronized
  fun updateSessionId(projectId: String, sessionId: String): List<ProjectSpace> {
    val next = load().map { if (it.id == projectId) it.copy(sessionId = sessionId) else it }
    save(next)
    return next
  }

  @Synchronized
  fun remove(projectId: String): List<ProjectSpace> {
    val next = load().filterNot { it.id == projectId }
    save(next)
    return next
  }

  /** Unbinds the chat of any project that was bound to the deleted session. */
  @Synchronized
  fun clearSessionFor(sessionId: String): List<ProjectSpace> {
    val next = load().map { if (it.sessionId == sessionId) it.copy(sessionId = "") else it }
    save(next)
    return next
  }

  companion object {
    /**
     * Project names become on-disk folder names, so keep them filesystem-safe.
     * Same character class as the old workspace-folder rule, additionally
     * trimmed of leading/trailing dashes, capped in length, and dot-only names
     * ("." / "..") are refused — they would resolve to parent folders.
     */
    fun sanitizeProjectName(raw: String): String {
      val cleaned =
          raw.trim()
              .replace(Regex("[^A-Za-z0-9._-]"), "-")
              .trim('-')
              .take(MAX_NAME_LENGTH)
      if (cleaned.isEmpty() || cleaned.all { it == '.' }) return ""
      return cleaned
    }

    const val MAX_NAME_LENGTH = 40
  }
}
