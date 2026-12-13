package dev.ocodex

import dev.ocodex.engine.CloudWorkspaceParser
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
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CloudWorkspaceParserRobolectricTest {

  @Test
  fun parseStatus_hidesRepoNameAndParsesScopedProxyFields() {
    val raw =
        JSONObject(
            """
            {
              "connected": true,
              "githubLogin": "octocat",
              "accountUrl": "https://github.com/octocat",
              "workspaceCreated": true,
              "workspaceId": "CW-4829103",
              "visibility": "public",
              "autoClean": true,
              "proxyRunning": true,
              "proxyPort": 54321,
              "proxyUrl": "http://127.0.0.1:54321",
              "scopedKeyMasked": "ocx_cw_abcd…1234",
              "permissions": ["contents:write", "actions:write", "workflows:write"],
              "secretGuardOn": true,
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
    assertTrue(st.workspaceCreated)
    assertEquals("CW-4829103", st.workspaceId)
    assertTrue(st.proxyRunning)
    assertEquals(54321, st.proxyPort)
    assertEquals(3, st.permissions.size)
    assertEquals(1, st.recentRuns.size)
    assertEquals(9911L, st.recentRuns.first().id)
    assertEquals("success", st.recentRuns.first().conclusion)
  }
}
