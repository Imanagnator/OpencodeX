package dev.ocodex.engine

import org.json.JSONArray
import org.json.JSONObject

/**
 * Result of normalizing any GitHub profile or repository URL into the user's
 * main GitHub account URL (`https://github.com/<owner>`).
 *
 * Examples:
 * - `https://github.com/xxxxx` -> owner = "xxxxx", strippedSubpath = false
 * - `github.com/xxxxx` -> owner = "xxxxx", strippedSubpath = false
 * - `https://github.com/xxxxx/abcd` -> owner = "xxxxx", strippedSubpath = true
 */
data class NormalizedGitHubAccount(
    val owner: String,
    val accountUrl: String,
    val strippedSubpath: Boolean,
)

data class CloudWorkflowRun(
    val id: Long = 0L,
    val name: String = "",
    val status: String = "",
    val conclusion: String = "",
    val event: String = "",
    val createdAt: String = "",
    val updatedAt: String = "",
)

/**
 * Safe public snapshot of OpencodeX Cloud Workspace returned by the local Go bridge.
 * Security contract: the real GitHub PAT and raw random repository name are NEVER
 * present in this model.
 */
data class CloudWorkspaceStatus(
    val connected: Boolean = false,
    val githubLogin: String = "",
    val accountUrl: String = "",
    val workspaceCreated: Boolean = false,
    val workspaceId: String = "",
    val visibility: String = "public",
    val autoClean: Boolean = true,
    val proxyRunning: Boolean = false,
    val proxyPort: Int = 0,
    val proxyUrl: String = "",
    val scopedKeyMasked: String = "",
    val permissions: List<String> = listOf("contents:write", "actions:write", "workflows:write"),
    val secretGuardOn: Boolean = true,
    val lastSyncMs: Long = 0L,
    val lastCleanMs: Long = 0L,
    val lastBuildStatus: String = "",
    val recentRuns: List<CloudWorkflowRun> = emptyList(),
    val lastError: String = "",
)

data class CloudPushResult(
    val commitSha: String = "",
    val filesUploaded: Int = 0,
    val filesSkipped: Int = 0,
    val secretsBlocked: List<String> = emptyList(),
    val message: String = "",
)

data class CloudPullResult(
    val sourceDir: String = "",
    val sourceFilesPulled: Int = 0,
    val buildDir: String = "",
    val artifactFiles: List<String> = emptyList(),
    val runId: Long = 0L,
    val cleanedAfterPull: Boolean = false,
    val message: String = "",
)

data class CloudCleanResult(
    val orphanCommitSha: String = "",
    val runsDeleted: Int = 0,
    val message: String = "",
)

object CloudWorkspaceParser {
  private val ownerRegex = Regex("^[A-Za-z0-9](?:[A-Za-z0-9-]{0,37}[A-Za-z0-9])?$")

  fun normalizeGitHubOwnerUrl(raw: String): NormalizedGitHubAccount? {
    var trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    trimmed = trimmed.removeSuffix(".git")
    val hasScheme = trimmed.contains("://")
    if (!hasScheme) {
      val low = trimmed.lowercase()
      if (low.startsWith("github.com/") || low.startsWith("www.github.com/")) {
        trimmed = "https://$trimmed"
      } else if (!trimmed.contains("/") && !trimmed.contains(".")) {
        if (!ownerRegex.matches(trimmed)) return null
        return NormalizedGitHubAccount(
            owner = trimmed,
            accountUrl = "https://github.com/$trimmed",
            strippedSubpath = false,
        )
      } else {
        return null
      }
    }
    val uri = runCatching { java.net.URI(trimmed) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase().orEmpty()
    if (scheme != "https" && scheme != "http") return null
    val host = uri.host?.lowercase().orEmpty()
    if (host != "github.com" && host != "www.github.com") return null
    val parts = uri.path.orEmpty().trim('/').split('/').filter { it.isNotBlank() }
    if (parts.isEmpty()) return null
    val owner = parts[0]
    if (!ownerRegex.matches(owner)) return null
    return NormalizedGitHubAccount(
        owner = owner,
        accountUrl = "https://github.com/$owner",
        strippedSubpath = parts.size > 1,
    )
  }

  fun parseStatus(obj: JSONObject?): CloudWorkspaceStatus {
    if (obj == null) return CloudWorkspaceStatus()
    return CloudWorkspaceStatus(
        connected = obj.optBoolean("connected", false),
        githubLogin = obj.optString("githubLogin", ""),
        accountUrl = obj.optString("accountUrl", ""),
        workspaceCreated = obj.optBoolean("workspaceCreated", false),
        workspaceId = obj.optString("workspaceId", ""),
        visibility = obj.optString("visibility", "public").ifBlank { "public" },
        autoClean = obj.optBoolean("autoClean", true),
        proxyRunning = obj.optBoolean("proxyRunning", false),
        proxyPort = obj.optInt("proxyPort", 0),
        proxyUrl = obj.optString("proxyUrl", ""),
        scopedKeyMasked = obj.optString("scopedKeyMasked", ""),
        permissions = parseStringList(obj.optJSONArray("permissions")).ifEmpty {
          listOf("contents:write", "actions:write", "workflows:write")
        },
        secretGuardOn = obj.optBoolean("secretGuardOn", true),
        lastSyncMs = obj.optLong("lastSyncMs", 0L),
        lastCleanMs = obj.optLong("lastCleanMs", 0L),
        lastBuildStatus = obj.optString("lastBuildStatus", ""),
        recentRuns = parseRuns(obj.optJSONArray("recentRuns")),
        lastError = obj.optString("lastError", ""),
    )
  }

  fun parseRuns(arr: JSONArray?): List<CloudWorkflowRun> {
    if (arr == null) return emptyList()
    val out = mutableListOf<CloudWorkflowRun>()
    for (i in 0 until arr.length()) {
      val o = arr.optJSONObject(i) ?: continue
      out.add(
          CloudWorkflowRun(
              id = o.optLong("id", 0L),
              name = o.optString("name", ""),
              status = o.optString("status", ""),
              conclusion = o.optString("conclusion", ""),
              event = o.optString("event", ""),
              createdAt = o.optString("createdAt", ""),
              updatedAt = o.optString("updatedAt", ""),
          )
      )
    }
    return out
  }

  fun parsePushResult(obj: JSONObject?): CloudPushResult {
    if (obj == null) return CloudPushResult()
    return CloudPushResult(
        commitSha = obj.optString("commitSha", ""),
        filesUploaded = obj.optInt("filesUploaded", 0),
        filesSkipped = obj.optInt("filesSkipped", 0),
        secretsBlocked = parseStringList(obj.optJSONArray("secretsBlocked")),
        message = obj.optString("message", ""),
    )
  }

  fun parsePullResult(obj: JSONObject?): CloudPullResult {
    if (obj == null) return CloudPullResult()
    return CloudPullResult(
        sourceDir = obj.optString("sourceDir", ""),
        sourceFilesPulled = obj.optInt("sourceFilesPulled", 0),
        buildDir = obj.optString("buildDir", ""),
        artifactFiles = parseStringList(obj.optJSONArray("artifactFiles")),
        runId = obj.optLong("runId", 0L),
        cleanedAfterPull = obj.optBoolean("cleanedAfterPull", false),
        message = obj.optString("message", ""),
    )
  }

  fun parseCleanResult(obj: JSONObject?): CloudCleanResult {
    if (obj == null) return CloudCleanResult()
    return CloudCleanResult(
        orphanCommitSha = obj.optString("orphanCommitSha", ""),
        runsDeleted = obj.optInt("runsDeleted", 0),
        message = obj.optString("message", ""),
    )
  }

  private fun parseStringList(arr: JSONArray?): List<String> {
    if (arr == null) return emptyList()
    val out = mutableListOf<String>()
    for (i in 0 until arr.length()) {
      val s = arr.optString(i, "")
      if (s.isNotEmpty()) out.add(s)
    }
    return out
  }
}
