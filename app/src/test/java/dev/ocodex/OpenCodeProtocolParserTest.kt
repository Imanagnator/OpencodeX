package dev.ocodex

import dev.ocodex.opencode.OpenCodeAssistantPart
import dev.ocodex.opencode.OpenCodeJsonParser
import dev.ocodex.opencode.OpenCodeMessage
import dev.ocodex.opencode.OpenCodeSseEvent
import dev.ocodex.opencode.ToolRunStatus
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

  @Test
  fun `parses forms with every field type and defaults`() {
    val json =
        """
        {
          "data": [
            {
              "id": "frm_01",
              "sessionID": "ses_1",
              "title": "Deployment options",
              "fields": [
                { "key": "target", "type": "string", "title": "Target env", "required": true,
                  "default": "staging",
                  "options": [
                    { "value": "staging", "label": "Staging", "description": "Test cluster" },
                    { "value": "prod", "label": "Production" }
                  ] },
                { "key": "region", "type": "multiselect", "title": "Regions", "minItems": 1,
                  "options": [ { "value": "us", "label": "US" }, { "value": "eu", "label": "EU" } ],
                  "default": ["eu"] },
                { "key": "replicas", "type": "integer", "title": "Replicas", "default": 3, "required": true },
                { "key": "dryrun", "type": "boolean", "title": "Dry run", "default": true },
                { "key": "note", "type": "string", "title": "Note", "placeholder": "optional" },
                { "key": "dash", "type": "external", "title": "Dashboard", "url": "https://example.test" },
                { "key": "secret", "type": "string", "title": "Hidden", "hidden": true }
              ]
            }
          ]
        }
        """.trimIndent()

    val forms = OpenCodeJsonParser.parseForms(json)
    assertEquals(1, forms.size)
    val form = forms[0]
    assertEquals("frm_01", form.id)
    assertEquals("ses_1", form.sessionID)
    assertEquals("Deployment options", form.title)
    // hidden fields are preserved for the API but the UI filters them out
    assertEquals(7, form.fields.size)
    val target = form.fields[0]
    assertEquals("string", target.type)
    assertTrue(target.required)
    assertEquals("staging", target.defaultValue)
    assertEquals(2, target.options.size)
    assertEquals("Test cluster", target.options[0].description)
    val region = form.fields[1]
    assertTrue(region.allowMultiple)
    assertEquals(1, region.minSelections)
    val replicas = form.fields[2]
    assertEquals("integer", replicas.type)
    assertEquals("3", replicas.defaultValue)
    val dryrun = form.fields[3]
    assertEquals("boolean", dryrun.type)
    assertEquals("true", dryrun.defaultValue)
    val note = form.fields[4]
    assertEquals("optional", note.placeholder)
    val dash = form.fields[5]
    assertEquals("external", dash.type)
    assertEquals("https://example.test", dash.externalUrl)
  }

  @Test
  fun `parses form created replied and cancelled SSE events`() {
    val created =
        OpenCodeJsonParser.parseSseEvent(
            """{"type":"form.created","data":{"form":{"id":"frm_9","sessionID":"ses_9","title":"Pick one","fields":[{"key":"choice","type":"string","title":"Choice","options":[{"value":"a","label":"A"}]}]}}}"""
        )
    assertTrue(created is OpenCodeSseEvent.FormCreated)
    val form = (created as OpenCodeSseEvent.FormCreated).form
    assertEquals("frm_9", form.id)
    assertEquals("ses_9", form.sessionID)
    assertEquals(1, form.fields.size)

    val replied =
        OpenCodeJsonParser.parseSseEvent(
            """{"type":"form.replied","data":{"id":"frm_9","sessionID":"ses_9","answer":{}}}"""
        )
    assertTrue(replied is OpenCodeSseEvent.FormReplied)
    assertEquals("frm_9", (replied as OpenCodeSseEvent.FormReplied).formID)

    val cancelled =
        OpenCodeJsonParser.parseSseEvent(
            """{"type":"form.cancelled","data":{"id":"frm_9","sessionID":"ses_9"}}"""
        )
    assertTrue(cancelled is OpenCodeSseEvent.FormCancelled)
    assertEquals("frm_9", (cancelled as OpenCodeSseEvent.FormCancelled).formID)
  }

  @Test
  fun `parses registered commands`() {
    val json =
        """
        {
          "data": [
            { "name": "init", "description": "guided AGENTS.md setup" },
            { "name": "review" },
            { "name": "", "description": "skipped" }
          ]
        }
        """.trimIndent()
    val commands = OpenCodeJsonParser.parseCommands(json)
    assertEquals(2, commands.size)
    assertEquals("init", commands[0].name)
    assertEquals("guided AGENTS.md setup", commands[0].description)
    assertEquals("review", commands[1].name)
    assertEquals("", commands[1].description)
  }
}
