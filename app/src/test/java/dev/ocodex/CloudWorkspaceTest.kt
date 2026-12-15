package dev.ocodex

import dev.ocodex.engine.CloudWorkspaceParser
import dev.ocodex.engine.CloudWorkspaceStatus
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

class CloudWorkspaceTest {

  @Test
  fun normalizeGitHubOwnerUrl_stripsRepoSubpath() {
    val withRepo = CloudWorkspaceParser.normalizeGitHubOwnerUrl("https://github.com/Imanagnator/OpencodeX")
    assertNotNull(withRepo)
    assertEquals("Imanagnator", withRepo!!.owner)
    assertEquals("https://github.com/Imanagnator", withRepo.accountUrl)
    assertTrue(withRepo.strippedSubpath)

    val bareWithRepo = CloudWorkspaceParser.normalizeGitHubOwnerUrl("github.com/octocat/hello-world.git")
    assertNotNull(bareWithRepo)
    assertEquals("octocat", bareWithRepo!!.owner)
    assertEquals("https://github.com/octocat", bareWithRepo.accountUrl)
    assertTrue(bareWithRepo.strippedSubpath)
  }

  @Test
  fun normalizeGitHubOwnerUrl_acceptsProfileAndBareHandle() {
    val profile = CloudWorkspaceParser.normalizeGitHubOwnerUrl("https://github.com/octocat")
    assertNotNull(profile)
    assertEquals("octocat", profile!!.owner)
    assertEquals("https://github.com/octocat", profile.accountUrl)
    assertFalse(profile.strippedSubpath)

    val bareProfile = CloudWorkspaceParser.normalizeGitHubOwnerUrl("github.com/octocat")
    assertNotNull(bareProfile)
    assertEquals("octocat", bareProfile!!.owner)
    assertFalse(bareProfile.strippedSubpath)

    val handle = CloudWorkspaceParser.normalizeGitHubOwnerUrl("octocat")
    assertNotNull(handle)
    assertEquals("octocat", handle!!.owner)
    assertEquals("https://github.com/octocat", handle.accountUrl)
  }

  @Test
  fun normalizeGitHubOwnerUrl_rejectsNonGitHubAndInvalidHosts() {
    assertNull(CloudWorkspaceParser.normalizeGitHubOwnerUrl(""))
    assertNull(CloudWorkspaceParser.normalizeGitHubOwnerUrl("https://gitlab.com/octocat"))
    assertNull(CloudWorkspaceParser.normalizeGitHubOwnerUrl("https://evil.example/octocat"))
    assertNull(CloudWorkspaceParser.normalizeGitHubOwnerUrl("https://github.com/"))
    assertNull(CloudWorkspaceParser.normalizeGitHubOwnerUrl("ftp://github.com/octocat"))
  }

  @Test
  fun statusModel_isGitHubModeActive_requiresConnectedLockedAndGitHubMode() {
    val localUnlocked =
        CloudWorkspaceStatus(
            connected = true,
            executionMode = CloudWorkspaceStatus.MODE_LOCAL,
            repoLocked = false,
        )
    assertFalse(localUnlocked.isGitHubModeActive)

    val githubUnlocked =
        CloudWorkspaceStatus(
            connected = true,
            executionMode = CloudWorkspaceStatus.MODE_GITHUB,
            repoLocked = false,
        )
    assertFalse(githubUnlocked.isGitHubModeActive)

    val localLocked =
        CloudWorkspaceStatus(
            connected = true,
            executionMode = CloudWorkspaceStatus.MODE_LOCAL,
            repoLocked = true,
            lockedRepoFullName = "octocat/demo",
        )
    assertFalse(localLocked.isGitHubModeActive)

    val githubLocked =
        CloudWorkspaceStatus(
            connected = true,
            executionMode = CloudWorkspaceStatus.MODE_GITHUB,
            repoLocked = true,
            lockedRepoFullName = "octocat/demo",
            localBuildBlocked = true,
        )
    assertTrue(githubLocked.isGitHubModeActive)
    assertTrue(githubLocked.permissions.contains("no-delete"))
    assertTrue(githubLocked.permissions.contains("single-repo-lock"))
  }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CloudWorkspaceParserRobolectricTest {

  @Test
  fun parseStatus_parsesRepoLockRateLimitCooldownAndExecutionMode() {
    val raw =
        JSONObject(
            """
            {
              "connected": true,
              "githubLogin": "octocat",
              "accountUrl": "https://github.com/octocat",
              "executionMode": "github",
              "repoLocked": true,
              "lockedRepoFullName": "octocat/heavy-app",
              "lockedRepoOwner": "octocat",
              "lockedRepoName": "heavy-app",
              "lockedRepoBranch": "main",
              "lockedRepoPrivate": true,
              "localBuildBlocked": true,
              "proxyRunning": true,
              "proxyPort": 54321,
              "proxyUrl": "http://127.0.0.1:54321",
              "scopedKeyMasked": "ocx_gh_abcd…1234",
              "permissions": ["contents:write", "actions:write", "workflows:write", "no-delete", "single-repo-lock"],
              "secretGuardOn": true,
              "pushCooldownSeconds": 18,
              "cooldownRemainingSec": 12,
              "nextPushAllowedAtMs": 1700000018000,
              "rateLimit": {
                "limit": 5000,
                "used": 42,
                "remaining": 4958,
                "resetAtUnix": 1700003600
              },
              "availableRepos": [
                {
                  "id": 101,
                  "owner": "octocat",
                  "name": "heavy-app",
                  "fullName": "octocat/heavy-app",
                  "private": true,
                  "defaultBranch": "main"
                },
                {
                  "id": 102,
                  "owner": "octocat",
                  "name": "other-repo",
                  "fullName": "octocat/other-repo",
                  "private": false,
                  "defaultBranch": "develop"
                }
              ],
              "recentRuns": [
                {
                  "id": 9911,
                  "name": "Build APK",
                  "status": "completed",
                  "conclusion": "success",
                  "event": "workflow_dispatch"
                }
              ]
            }
            """.trimIndent()
        )
    val st = CloudWorkspaceParser.parseStatus(raw)
    assertTrue(st.connected)
    assertEquals("octocat", st.githubLogin)
    assertEquals(CloudWorkspaceStatus.MODE_GITHUB, st.executionMode)
    assertTrue(st.repoLocked)
    assertEquals("octocat/heavy-app", st.lockedRepoFullName)
    assertTrue(st.lockedRepoPrivate)
    assertTrue(st.localBuildBlocked)
    assertTrue(st.isGitHubModeActive)
    assertTrue(st.proxyRunning)
    assertEquals(54321, st.proxyPort)
    assertEquals(18, st.pushCooldownSeconds)
    assertEquals(12, st.cooldownRemainingSec)
    assertEquals(5000, st.rateLimit.limit)
    assertEquals(42, st.rateLimit.used)
    assertEquals(4958, st.rateLimit.remaining)
    assertEquals(2, st.availableRepos.size)
    assertEquals("octocat/other-repo", st.availableRepos[1].fullName)
    assertEquals("develop", st.availableRepos[1].defaultBranch)
    assertEquals(5, st.permissions.size)
    assertEquals(1, st.recentRuns.size)
    assertEquals(9911L, st.recentRuns.first().id)
    assertEquals("success", st.recentRuns.first().conclusion)
  }

  @Test
  fun parseStatus_clampsPushCooldownBetween15And20Seconds() {
    val low = CloudWorkspaceParser.parseStatus(JSONObject("""{"pushCooldownSeconds": 3}"""))
    assertEquals(15, low.pushCooldownSeconds)

    val high = CloudWorkspaceParser.parseStatus(JSONObject("""{"pushCooldownSeconds": 99}"""))
    assertEquals(20, high.pushCooldownSeconds)
  }
}
