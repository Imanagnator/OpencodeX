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

data class GitHubRepoInfo(
    val id: Long = 0L,
    val owner: String = "",
    val name: String = "",
    val fullName: String = "",
    val isPrivate: Boolean = false,
    val defaultBranch: String = "main",
    val updatedAt: String = "",
)

data class GitHubRateLimitInfo(
    val limit: Int = 0,
    val used: Int = 0,
    val remaining: Int = 0,
    val resetAtUnix: Long = 0L,
    val updatedAtMs: Long = 0L,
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
 * Safe public snapshot of OpencodeX GitHub Workspace Automation returned by
 * the local Go bridge. Security contract: the real GitHub PAT is NEVER present
 * in this model.
 */
data class CloudWorkspaceStatus(
    val connected: Boolean = false,
    val githubLogin: String = "",
    val accountUrl: String = "",
    val executionMode: String = MODE_LOCAL, // "local" | "github"
    val repoLocked: Boolean = false,
    val lockedRepoFullName: String = "",
    val lockedRepoOwner: String = "",
    val lockedRepoName: String = "",
    val lockedRepoBranch: String = "main",
    val lockedRepoPrivate: Boolean = false,
    val localBuildBlocked: Boolean = false,
    val proxyRunning: Boolean = false,
    val proxyPort: Int = 0,
    val proxyUrl: String = "",
    val scopedKeyMasked: String = "",
    val permissions: List<String> =
        listOf("contents:write", "actions:write", "workflows:write", "no-delete", "single-repo-lock"),
    val secretGuardOn: Boolean = true,
    val pushCooldownSeconds: Int = DEFAULT_PUSH_COOLDOWN_SECONDS,
    val nextPushAllowedAtMs: Long = 0L,
    val cooldownRemainingSec: Int = 0,
    val rateLimit: GitHubRateLimitInfo = GitHubRateLimitInfo(),
    val availableRepos: List<GitHubRepoInfo> = emptyList(),
    val lastSyncMs: Long = 0L,
    val lastBuildStatus: String = "",
    val recentRuns: List<CloudWorkflowRun> = emptyList(),
    val lastError: String = "",
) {
  val isGitHubModeActive: Boolean
    get() = executionMode.equals(MODE_GITHUB, ignoreCase = true) && connected && repoLocked

  companion object {
    const val MODE_LOCAL = "local"
    const val MODE_GITHUB = "github"
    const val MIN_PUSH_COOLDOWN_SECONDS = 15
    const val MAX_PUSH_COOLDOWN_SECONDS = 20
    const val DEFAULT_PUSH_COOLDOWN_SECONDS = 18
  }
}

data class CloudPushResult(
    val commitSha: String = "",
    val filesUploaded: Int = 0,
    val filesSkipped: Int = 0,
    val secretsBlocked: List<String> = emptyList(),
    val cooldownSeconds: Int = CloudWorkspaceStatus.DEFAULT_PUSH_COOLDOWN_SECONDS,
    val nextPushAllowedAtMs: Long = 0L,
    val message: String = "",
)

data class CloudPullResult(
    val sourceDir: String = "",
    val sourceFilesPulled: Int = 0,
    val buildDir: String = "",
    val artifactFiles: List<String> = emptyList(),
    val runId: Long = 0L,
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
    val rawMode = obj.optString("executionMode", CloudWorkspaceStatus.MODE_LOCAL).lowercase()
    val mode =
        if (rawMode == CloudWorkspaceStatus.MODE_GITHUB) CloudWorkspaceStatus.MODE_GITHUB
        else CloudWorkspaceStatus.MODE_LOCAL
    val cooldown =
        obj.optInt("pushCooldownSeconds", CloudWorkspaceStatus.DEFAULT_PUSH_COOLDOWN_SECONDS)
            .coerceIn(
                CloudWorkspaceStatus.MIN_PUSH_COOLDOWN_SECONDS,
                CloudWorkspaceStatus.MAX_PUSH_COOLDOWN_SECONDS,
            )
    return CloudWorkspaceStatus(
        connected = obj.optBoolean("connected", false),
        githubLogin = obj.optString("githubLogin", ""),
        accountUrl = obj.optString("accountUrl", ""),
        executionMode = mode,
        repoLocked = obj.optBoolean("repoLocked", false),
        lockedRepoFullName = obj.optString("lockedRepoFullName", ""),
        lockedRepoOwner = obj.optString("lockedRepoOwner", ""),
        lockedRepoName = obj.optString("lockedRepoName", ""),
        lockedRepoBranch = obj.optString("lockedRepoBranch", "main").ifBlank { "main" },
        lockedRepoPrivate = obj.optBoolean("lockedRepoPrivate", false),
        localBuildBlocked = obj.optBoolean("localBuildBlocked", false),
        proxyRunning = obj.optBoolean("proxyRunning", false),
        proxyPort = obj.optInt("proxyPort", 0),
        proxyUrl = obj.optString("proxyUrl", ""),
        scopedKeyMasked = obj.optString("scopedKeyMasked", ""),
        permissions = parseStringList(obj.optJSONArray("permissions")).ifEmpty {
          listOf("contents:write", "actions:write", "workflows:write", "no-delete", "single-repo-lock")
        },
        secretGuardOn = obj.optBoolean("secretGuardOn", true),
        pushCooldownSeconds = cooldown,
        nextPushAllowedAtMs = obj.optLong("nextPushAllowedAtMs", 0L),
        cooldownRemainingSec = obj.optInt("cooldownRemainingSec", 0).coerceAtLeast(0),
        rateLimit = parseRateLimit(obj.optJSONObject("rateLimit")),
        availableRepos = parseRepos(obj.optJSONArray("availableRepos")),
        lastSyncMs = obj.optLong("lastSyncMs", 0L),
        lastBuildStatus = obj.optString("lastBuildStatus", ""),
        recentRuns = parseRuns(obj.optJSONArray("recentRuns")),
        lastError = obj.optString("lastError", ""),
    )
  }

  fun parseRepos(arr: JSONArray?): List<GitHubRepoInfo> {
    if (arr == null) return emptyList()
    val out = mutableListOf<GitHubRepoInfo>()
    for (i in 0 until arr.length()) {
      val o = arr.optJSONObject(i) ?: continue
      val fullName = o.optString("fullName", "")
      if (fullName.isBlank()) continue
      out.add(
          GitHubRepoInfo(
              id = o.optLong("id", 0L),
              owner = o.optString("owner", ""),
              name = o.optString("name", ""),
              fullName = fullName,
              isPrivate = o.optBoolean("private", false),
              defaultBranch = o.optString("defaultBranch", "main").ifBlank { "main" },
              updatedAt = o.optString("updatedAt", ""),
          )
      )
    }
    return out
  }

  fun parseRateLimit(obj: JSONObject?): GitHubRateLimitInfo {
    if (obj == null) return GitHubRateLimitInfo()
    return GitHubRateLimitInfo(
        limit = obj.optInt("limit", 0).coerceAtLeast(0),
        used = obj.optInt("used", 0).coerceAtLeast(0),
        remaining = obj.optInt("remaining", 0).coerceAtLeast(0),
        resetAtUnix = obj.optLong("resetAtUnix", 0L).coerceAtLeast(0L),
        updatedAtMs = obj.optLong("updatedAtMs", 0L).coerceAtLeast(0L),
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
        cooldownSeconds =
            obj.optInt("cooldownSeconds", CloudWorkspaceStatus.DEFAULT_PUSH_COOLDOWN_SECONDS),
        nextPushAllowedAtMs = obj.optLong("nextPushAllowedAtMs", 0L),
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
