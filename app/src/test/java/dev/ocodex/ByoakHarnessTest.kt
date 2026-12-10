package dev.ocodex

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.ocodex.engine.AgentMode
import dev.ocodex.engine.ByoakHarnessProfile
import dev.ocodex.engine.RuntimeConfigStore
import dev.ocodex.engine.RuntimeEnvironment
import dev.ocodex.opencode.HarnessClient
import dev.ocodex.opencode.OpenCodeAssistantPart
import dev.ocodex.opencode.OpenCodeMessage
import dev.ocodex.opencode.OpenCodeModelRef
import dev.ocodex.opencode.ToolRunStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * v4.4.0: BYOAK agent harness — profile persistence, agent-mode wire
 * compatibility, endpoint resolution and canonical conversation building.
 */
@RunWith(RobolectricTestRunner::class)
class ByoakHarnessTest {

  private fun context(): Context = ApplicationProvider.getApplicationContext()

  @Test
  fun `agent mode wire keeps old values and maps the harness mode`() {
    assertEquals(AgentMode.OPENCODE, AgentMode.fromWire(null))
    assertEquals(AgentMode.OPENCODE, AgentMode.fromWire("opencode"))
    assertEquals(AgentMode.BYOAK_DIRECT, AgentMode.fromWire("byoak"))
    assertEquals(AgentMode.BYOAK_HARNESS, AgentMode.fromWire("byoak_harness"))
    // Unknown values fall back to the primary system, never crash.
    assertEquals(AgentMode.OPENCODE, AgentMode.fromWire("nonsense"))
  }

  @Test
  fun `harness profiles persist with key pools round-trip`() {
    val store = RuntimeConfigStore(context())
    store.resetAll()

    val profiles =
        listOf(
            ByoakHarnessProfile(
                id = "agent_1",
                name = "Coder",
                providerId = "anthropic",
                providerType = ByoakHarnessProfile.TYPE_ANTHROPIC,
                baseUrl = "https://api.anthropic.com",
                model = "claude-sonnet-4-5",
                keys = List(12) { "sk-ant-key-$it" },
                toolsEnabled = true,
            ),
            ByoakHarnessProfile(
                id = "agent_2",
                name = "Researcher",
                providerId = "custom",
                customBaseUrl = "http://192.168.1.10:11434/v1",
                providerType = ByoakHarnessProfile.TYPE_OPENAI,
                baseUrl = "http://192.168.1.10:11434/v1",
                model = "qwen3-coder",
                keys = listOf("one", "two"),
                systemPrompt = "be terse",
                toolsEnabled = false,
            ),
        )
    assertTrue(store.writeHarnessProfiles(profiles))
    val loaded = store.readHarnessProfiles()
    assertEquals(2, loaded.size)
    assertEquals(profiles[0], loaded[0])
    assertEquals(profiles[1], loaded[1])
    assertEquals(12, loaded[0].keyCount)

    store.setActiveHarnessProfileId("agent_2")
    assertEquals("agent_2", store.readActiveHarnessProfileId())
  }

  @Test
  fun `harness profile resolution fills well-known endpoints and rejects incomplete profiles`() {
    val anthropic =
        ByoakHarnessProfile(
            id = "a",
            name = "A",
            providerId = "anthropic",
            providerType = ByoakHarnessProfile.TYPE_ANTHROPIC,
            baseUrl = "",
            model = "claude-sonnet-4-5",
            keys = listOf("k1", "k2"),
        )
    val resolved = RuntimeEnvironment.resolveHarnessProfile(anthropic)
    assertTrue(resolved != null)
    assertEquals("https://api.anthropic.com", resolved!!.baseUrl)
    assertEquals("anthropic", resolved.providerType)

    // Custom providers keep their own URL, dialect stays as configured.
    val custom =
        ByoakHarnessProfile(
            id = "c",
            name = "C",
            providerId = "custom",
            customBaseUrl = "http://localhost:11434/v1/",
            providerType = ByoakHarnessProfile.TYPE_OPENAI,
            baseUrl = "",
            model = "m",
            keys = listOf("k"),
        )
    val resolvedCustom = RuntimeEnvironment.resolveHarnessProfile(custom)
    assertEquals("http://localhost:11434/v1", resolvedCustom!!.baseUrl)

    // No keys -> unusable.
    assertNull(RuntimeEnvironment.resolveHarnessProfile(anthropic.copy(keys = emptyList())))
    // Custom without URL -> unusable.
    assertNull(RuntimeEnvironment.resolveHarnessProfile(custom.copy(customBaseUrl = "")))
    // No model -> unusable when required.
    assertNull(RuntimeEnvironment.resolveHarnessProfile(anthropic.copy(model = "")))
    // ...but usable for the model-listing path (requireModel=false).
    assertTrue(RuntimeEnvironment.resolveHarnessProfile(anthropic.copy(model = ""), requireModel = false) != null)
  }

  @Test
  fun `conversation builder reconstructs tool_use and tool_result pairs`() {
    val thread =
        listOf(
            OpenCodeMessage.UserMessage(id = "u1", sessionID = "t", text = "make a file", createdAtMs = 1),
            OpenCodeMessage.AssistantMessage(
                id = "a1",
                sessionID = "t",
                agentId = "byoak-harness",
                modelRef = OpenCodeModelRef(providerID = "anthropic", id = "claude-sonnet-4-5"),
                parts =
                    listOf(
                        OpenCodeAssistantPart.TextPart(ordinal = 0, text = "Writing the file."),
                        OpenCodeAssistantPart.ToolPart(
                            id = "toolu_1",
                            name = "write",
                            status = ToolRunStatus.COMPLETED,
                            inputSummary = "{\"path\":\"a.txt\"}",
                            rawInputJson = "{\"path\":\"a.txt\"}",
                            outputSummary = "Wrote 12 bytes to a.txt",
                            createdMs = 2,
                            completedMs = 3,
                        ),
                    ),
                createdAtMs = 4,
            ),
        )

    val conversation = HarnessClient.buildConversation(thread, newText = "now verify it")
    // user text -> assistant (text + tool_use) -> tool_result turn -> new user text
    assertEquals(4, conversation.length())

    val firstUser = conversation.getJSONObject(0)
    assertEquals("user", firstUser.getString("role"))
    assertEquals("make a file", firstUser.getJSONArray("content").getJSONObject(0).getString("text"))

    val assistant = conversation.getJSONObject(1)
    assertEquals("assistant", assistant.getString("role"))
    val assistantBlocks = assistant.getJSONArray("content")
    assertEquals(2, assistantBlocks.length())
    assertEquals("text", assistantBlocks.getJSONObject(0).getString("type"))
    val toolUse = assistantBlocks.getJSONObject(1)
    assertEquals("tool_use", toolUse.getString("type"))
    assertEquals("toolu_1", toolUse.getString("id"))
    assertEquals("write", toolUse.getString("name"))
    assertEquals("a.txt", toolUse.getJSONObject("input").getString("path"))

    val results = conversation.getJSONObject(2)
    assertEquals("user", results.getString("role"))
    val resultBlock = results.getJSONArray("content").getJSONObject(0)
    assertEquals("tool_result", resultBlock.getString("type"))
    assertEquals("toolu_1", resultBlock.getString("tool_use_id"))
    assertTrue(resultBlock.getString("content").contains("Wrote 12 bytes"))

    val last = conversation.getJSONObject(3)
    assertEquals("user", last.getString("role"))
    assertEquals("now verify it", last.getJSONArray("content").getJSONObject(0).getString("text"))
    // The whole conversation must re-serialize into valid JSON of ARRAY shape
    // (the wire format the harness bridge consumes).
    assertEquals(4, org.json.JSONArray(conversation.toString()).length())
  }
}
