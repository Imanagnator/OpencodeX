package dev.ocodex

import dev.ocodex.engine.OpenCodeSwarmObserver
import dev.ocodex.engine.SwarmSnapshot
import dev.ocodex.opencode.BridgeControlEvent
import dev.ocodex.opencode.OpenCodeAssistantPart
import dev.ocodex.opencode.OpenCodeMessage
import dev.ocodex.opencode.ToolRunStatus
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class V500SwarmEngineTest {

  @Test
  fun swarmSnapshot_parsesBridgeEnvelopePayload() {
    val raw =
        """
        {
          "ok": true,
          "swarm": {
            "workerCount": 4,
            "autoLearnEnabled": true,
            "workers": [
              {"id": "bot-1", "name": "Bot-1", "status": "running", "currentTaskId": "swm_1", "currentTaskTitle": "Run tests", "currentCommand": "pytest -q", "completedCount": 3, "failedCount": 1},
              {"id": "bot-2", "name": "Bot-2", "status": "idle", "completedCount": 2, "failedCount": 0}
            ],
            "tasks": [
              {
                "id": "swm_1",
                "title": "Run tests",
                "goal": "run project unit tests",
                "dir": "/workspace/demo",
                "commands": ["pytest -q"],
                "autoMatchPlaybook": true,
                "status": "dead_end",
                "assignedBotId": "bot-1",
                "maxRetries": 5,
                "wakeOnDeadEnd": true,
                "wakeOnComplete": false,
                "attempts": [
                  {"attempt": 1, "botId": "bot-1", "command": "pytest -q", "strategy": "explicit", "exitCode": 1, "durationMs": 420, "errorSignature": "missing_dependency", "outputTail": "ModuleNotFoundError: foo", "note": "Attempt #1 failed"}
                ],
                "finalNote": "Hit dead end after 1 attempt"
              }
            ],
            "playbook": [
              {"id": "pat_1", "title": "Build APK", "triggers": ["build", "apk"], "commands": ["./gradlew assembleDebug"], "source": "ai_recorded", "successCount": 4, "failCount": 1}
            ],
            "avoidRules": [
              {"id": "avd_1", "commandPattern": "bad-cmd --broken", "errorSignature": "command_not_found", "reason": "Missing tool", "source": "swarm_learned", "failCount": 2}
            ],
            "notes": [
              {"id": "note_1", "source": "bot", "kind": "dead_end", "taskId": "swm_1", "title": "Dead end", "body": "Escalating to AI", "timestampMs": 1700000000000}
            ],
            "metrics": {
              "totalTasksCompleted": 9,
              "totalDeadEnds": 1,
              "totalAutoRecoveries": 3,
              "totalPatternsLearned": 1,
              "totalAvoidRules": 1,
              "estimatedAiCallsSaved": 14
            }
          }
        }
        """.trimIndent()

    val root = JSONObject(raw)
    val snap = SwarmSnapshot.fromJson(root.getJSONObject("swarm"))

    assertEquals(4, snap.workerCount)
    assertTrue(snap.autoLearnEnabled)
    assertEquals(2, snap.workers.size)
    assertEquals(1, snap.busyWorkerCount)
    assertEquals(1, snap.deadEndTaskCount)
    assertEquals(14, snap.metrics.estimatedAiCallsSaved)
    assertEquals(80, snap.playbook.first().successRatePercent)
    assertEquals("bad-cmd --broken", snap.avoidRules.first().commandPattern)

    val report = snap.tasks.first().buildAiReportPrompt()
    assertTrue(report.contains("Dead-End Escalation"))
    assertTrue(report.contains("ModuleNotFoundError: foo"))
    assertTrue(report.contains("missing_dependency"))
  }

  @Test
  fun openCodeSwarmObserver_extractsSafeCommandsAndScrubsSecrets() {
    val messages =
        listOf(
            OpenCodeMessage.UserMessage(
                id = "u1",
                sessionID = "s1",
                text = "Run tests and push release with token",
            ),
            OpenCodeMessage.AssistantMessage(
                id = "a1",
                sessionID = "s1",
                agentId = "build",
                modelRef = null,
                parts =
                    listOf(
                        OpenCodeAssistantPart.ToolPart(
                            id = "t1",
                            name = "bash",
                            status = ToolRunStatus.COMPLETED,
                            rawInputJson = """{"command":"./gradlew testDebugUnitTest"}""",
                            outputSummary = "BUILD SUCCESSFUL",
                            createdMs = 1000L,
                            completedMs = 4500L,
                        ),
                        OpenCodeAssistantPart.ToolPart(
                            id = "t2",
                            name = "bash",
                            status = ToolRunStatus.ERROR,
                            rawInputJson = """{"command":"curl -H 'Authorization: Bearer sk-supersecret1234567890' https://api.example.com"}""",
                            errorMessage = "HTTP 401 unauthorized",
                            createdMs = 5000L,
                            completedMs = 5400L,
                        ),
                        OpenCodeAssistantPart.ToolPart(
                            id = "t3",
                            name = "bash",
                            status = ToolRunStatus.COMPLETED,
                            rawInputJson = """{"command":"rm -rf /"}""",
                            outputSummary = "blocked",
                        ),
                        OpenCodeAssistantPart.ToolPart(
                            id = "t4",
                            name = "read",
                            status = ToolRunStatus.COMPLETED,
                            rawInputJson = """{"path":"README.md"}""",
                            outputSummary = "ok",
                        ),
                    ),
            ),
        )

    val observations = OpenCodeSwarmObserver.extractFromMessages(messages)
    assertEquals(2, observations.size)

    val first = observations[0]
    assertEquals("./gradlew testDebugUnitTest", first.command)
    assertFalse(first.isError)
    assertEquals(3500L, first.durationMs)
    assertTrue(first.goal.contains("Run tests"))

    val second = observations[1]
    assertTrue(second.isError)
    assertFalse(second.command.contains("sk-supersecret1234567890"))
    assertTrue(second.command.contains("[REDACTED_API_KEY]"))
  }

  @Test
  fun bridgeControlEvent_parsesSwarmDeadEndPayload() {
    val ev =
        BridgeControlEvent.fromJson(
            JSONObject(
                """
                {
                  "id": "ctl_swm_99",
                  "action": "swarm_dead_end",
                  "jobId": "swm_abc123",
                  "label": "Swarm Dead End · Build APK",
                  "prompt": "[Agent Swarm Dead-End Escalation] Attempt #1 failed",
                  "sessionTarget": "new_session",
                  "sessionTitle": "Swarm Escalation"
                }
                """.trimIndent(),
            ),
        )

    assertEquals("swarm_dead_end", ev.action)
    assertEquals("swm_abc123", ev.jobId)
    assertEquals("new_session", ev.sessionTarget)
    assertEquals("Swarm Escalation", ev.sessionTitle)
    assertTrue(ev.prompt.contains("Dead-End Escalation"))
  }
}
