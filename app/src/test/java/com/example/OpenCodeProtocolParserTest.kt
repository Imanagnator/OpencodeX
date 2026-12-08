package com.example

import com.example.opencode.OpenCodeAssistantPart
import com.example.opencode.OpenCodeJsonParser
import com.example.opencode.OpenCodeMessage
import com.example.opencode.OpenCodeSseEvent
import com.example.opencode.ToolRunStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OpenCodeProtocolParserTest {

  @Test
  fun `parses models and prioritizes OpenCode login-free models first`() {
    val json =
        """
        {
          "data": [
            {
              "id": "claude-sonnet-4",
              "modelID": "claude-sonnet-4",
              "providerID": "anthropic",
              "name": "Claude Sonnet 4",
              "enabled": true,
              "status": "active",
              "cost": [{ "input": 3.0, "output": 15.0, "cache": { "read": 0.3, "write": 3.75 } }],
              "limit": { "context": 200000, "output": 8192 }
            },
            {
              "id": "big-pickle",
              "modelID": "big-pickle",
              "providerID": "opencode",
              "name": "Big Pickle",
              "enabled": true,
              "status": "active",
              "cost": [{ "input": 0, "output": 0, "cache": { "read": 0, "write": 0 } }],
              "limit": { "context": 128000, "output": 8192 }
            }
          ]
        }
        """.trimIndent()

    val models = OpenCodeJsonParser.parseModels(json)
    assertEquals(2, models.size)
    assertEquals("big-pickle", models[0].id)
    assertTrue(models[0].isFree)
    assertEquals("claude-sonnet-4", models[1].id)
    assertFalse(models[1].isFree)
  }

  @Test
  fun `parses user and assistant messages with text, reasoning, and tool calls`() {
    val json =
        """
        {
          "data": [
            {
              "id": "msg_u1",
              "sessionID": "ses_1",
              "type": "user",
              "text": "List project files",
              "time": { "created": 1733600000000 }
            },
            {
              "id": "msg_a1",
              "sessionID": "ses_1",
              "type": "assistant",
              "agent": "build",
              "model": { "providerID": "opencode", "id": "big-pickle" },
              "content": [
                { "type": "reasoning", "text": "Checking workspace contents." },
                {
                  "type": "tool",
                  "id": "call_1",
                  "name": "bash",
                  "state": {
                    "status": "completed",
                    "input": { "command": "ls -la" },
                    "content": [{ "type": "text", "text": "README.md\nsrc/" }]
                  },
                  "time": { "created": 1733600001000, "completed": 1733600002000 }
                },
                { "type": "text", "text": "Found README.md and src/." }
              ],
              "time": { "created": 1733600001000, "completed": 1733600003000 }
            }
          ]
        }
        """.trimIndent()

    val messages = OpenCodeJsonParser.parseMessages(json)
    assertEquals(2, messages.size)
    val user = messages[0] as OpenCodeMessage.UserMessage
    assertEquals("List project files", user.text)

    val assistant = messages[1] as OpenCodeMessage.AssistantMessage
    assertEquals("build", assistant.agentId)
    assertEquals(3, assistant.parts.size)
    val tool = assistant.parts[1] as OpenCodeAssistantPart.ToolPart
    assertEquals("bash", tool.name)
    assertEquals(ToolRunStatus.COMPLETED, tool.status)
    assertEquals("ls -la", tool.inputSummary)
    assertTrue(tool.outputSummary.contains("README.md"))
  }

  @Test
  fun `parses live SSE delta and permission events`() {
    val deltaEvent =
        OpenCodeJsonParser.parseSseEvent(
            """{"type":"session.text.delta","data":{"sessionID":"ses_1","assistantMessageID":"msg_a1","ordinal":0,"delta":"Hello"}}"""
        )
    assertTrue(deltaEvent is OpenCodeSseEvent.TextDelta)
    assertEquals("Hello", (deltaEvent as OpenCodeSseEvent.TextDelta).delta)

    val permEvent =
        OpenCodeJsonParser.parseSseEvent(
            """{"type":"permission.asked","data":{"id":"per_01","sessionID":"ses_1","action":"bash","resources":["git status"],"message":"Run git status"}}"""
        )
    assertTrue(permEvent is OpenCodeSseEvent.PermissionAsked)
    val req = (permEvent as OpenCodeSseEvent.PermissionAsked).request
    assertEquals("per_01", req.id)
    assertEquals("bash", req.action)
    assertEquals(listOf("git status"), req.resources)
  }
}
