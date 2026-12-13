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

  @Test
  fun swarmSnapshot_parsesV501RecipesRamGuardAndBackgroundJobMetrics() {
    val raw =
        """
        {
          "workerCount": 2,
          "maxSafeWorkers": 2,
          "deviceRamMb": 3890,
          "ramGuardActive": true,
          "autoLearnEnabled": true,
          "autoRecoverBgJobs": true,
          "stateSizeBytes": 18432,
          "tasks": [
            {
              "id": "swm_bg_1",
              "title": "Auto-recover BG job · Build",
              "goal": "Recover failed background job Build",
              "dir": "/workspace/demo",
              "originJobId": "job_99",
              "status": "completed"
            }
          ],
          "recipes": [
            {
              "id": "rcp_1",
              "kind": "file_edit",
              "title": "Edit main.go",
              "triggers": ["fix", "port", "main.go"],
              "errorSignature": "port_in_use",
              "filePath": "cmd/main.go",
              "oldSnippet": "port := 8080",
              "newSnippet": "port := 1244",
              "verifyCommand": "go test ./...",
              "source": "ai_recorded",
              "successCount": 2
            }
          ],
          "metrics": {
            "totalTasksCompleted": 4,
            "totalTechRecipes": 1,
            "backgroundJobsWatched": 7,
            "backgroundJobsAutoFixed": 2,
            "estimatedAiCallsSaved": 11
          }
        }
        """.trimIndent()

    val snap = SwarmSnapshot.fromJson(JSONObject(raw))
    assertEquals(2, snap.maxSafeWorkers)
    assertEquals(3890, snap.deviceRamMb)
    assertTrue(snap.ramGuardActive)
    assertTrue(snap.autoRecoverBgJobs)
    assertEquals(18432, snap.stateSizeBytes)
    assertEquals("job_99", snap.tasks.first().originJobId)
    assertEquals(1, snap.recipes.size)
    assertEquals("file_edit", snap.recipes.first().kind)
    assertEquals("cmd/main.go", snap.recipes.first().filePath)
    assertEquals("go test ./...", snap.recipes.first().runnableCommand)
    assertEquals(1, snap.metrics.totalTechRecipes)
    assertEquals(7, snap.metrics.backgroundJobsWatched)
    assertEquals(2, snap.metrics.backgroundJobsAutoFixed)
  }

  @Test
  fun openCodeSwarmObserver_extractsStructuredRecipesAndRejectsProseOrOversizedWrites() {
    val bigContent = "x".repeat(650)
    val messages =
        listOf(
            OpenCodeMessage.UserMessage(
                id = "u1",
                sessionID = "s1",
                text = "Fix Gradle build flag and verify",
            ),
            OpenCodeMessage.AssistantMessage(
                id = "a1",
                sessionID = "s1",
                agentId = "build",
                modelRef = null,
                parts =
                    listOf(
                        OpenCodeAssistantPart.ToolPart(
                            id = "t_edit",
                            name = "edit",
                            status = ToolRunStatus.COMPLETED,
                            rawInputJson =
                                """{"path":"gradle.properties","old_string":"org.gradle.daemon=true","new_string":"org.gradle.daemon=false"}""",
                            outputSummary = "edited",
                        ),
                        OpenCodeAssistantPart.ToolPart(
                            id = "t_bigwrite",
                            name = "write",
                            status = ToolRunStatus.COMPLETED,
                            rawInputJson = JSONObject().put("path", "dump.txt").put("content", bigContent).toString(),
                            outputSummary = "wrote",
                        ),
                        OpenCodeAssistantPart.ToolPart(
                            id = "t_verify",
                            name = "bash",
                            status = ToolRunStatus.COMPLETED,
                            rawInputJson = """{"command":"./gradlew assembleDebug --no-daemon"}""",
                            outputSummary = "BUILD SUCCESSFUL",
                        ),
                        OpenCodeAssistantPart.TextPart(
                            ordinal = 3,
                            text =
                                """
                                Sure! I updated gradle.properties and verified everything works cleanly.
                                Here is lots of conversational prose that must NEVER be stored in swarm_state_v1.json!

                                ```bash
                                # Run checks anytime
                                $ ./gradlew testDebugUnitTest --no-daemon
                                git push <YOUR_REMOTE> main
                                ```
                                """.trimIndent(),
                        ),
                    ),
            ),
        )

    val recipes = OpenCodeSwarmObserver.extractStructuredRecipes(messages)
    assertEquals(2, recipes.size)

    val editRecipe = recipes[0]
    assertEquals("file_edit", editRecipe.recipeKind)
    assertEquals("gradle.properties", editRecipe.filePath)
    assertEquals("org.gradle.daemon=true", editRecipe.oldSnippet)
    assertEquals("org.gradle.daemon=false", editRecipe.newSnippet)
    assertEquals("./gradlew assembleDebug --no-daemon", editRecipe.verifyCommand)

    val shellRecipe = recipes[1]
    assertEquals("shell_recipe", shellRecipe.recipeKind)
    assertEquals("./gradlew testDebugUnitTest --no-daemon", shellRecipe.command)
    // Conversational prose and <placeholder> lines must never leak into extracted recipes
    assertFalse(recipes.any { it.command.contains("conversational prose") || it.command.contains("<YOUR_REMOTE>") })
    assertFalse(recipes.any { it.filePath == "dump.txt" })
  }

  @Test
  fun swarmV502Models_parseRecoveredStatusImmediateAvoidWhyNoteAndSearchResult() {
    val snapRaw =
        """
        {
          "tasks": [
            {
              "id": "swm_rec_1",
              "title": "Build project",
              "goal": "build project",
              "dir": "/workspace",
              "status": "recovered",
              "winningCommand": "./gradlew test --no-daemon",
              "finalNote": "Recovered via auto_adjust after initial failure"
            }
          ],
          "recipes": [
            {
              "id": "rcp_why_1",
              "kind": "shell_recipe",
              "title": "Gradle no-daemon",
              "command": "./gradlew test --no-daemon",
              "whyNote": "Avoids OOM on 4GB Android phones"
            }
          ],
          "avoidRules": [
            {
              "id": "avd_imm_1",
              "commandPattern": "swarm_bad_cmd_test",
              "reason": "Explicitly forbidden",
              "source": "manual",
              "immediate": true,
              "failCount": 1
            },
            {
              "id": "avd_obs_1",
              "commandPattern": "flaky_cmd",
              "source": "swarm_learned",
              "immediate": false,
              "failCount": 1
            }
          ]
        }
        """.trimIndent()
    val snap = SwarmSnapshot.fromJson(JSONObject(snapRaw))
    assertTrue(snap.tasks.first().isRecovered)
    assertFalse(snap.tasks.first().isCompleted)
    assertEquals("Avoids OOM on 4GB Android phones", snap.recipes.first().whyNote)
    assertTrue(snap.avoidRules[0].immediate)
    assertTrue(snap.avoidRules[0].isImmediateBlock)
    assertFalse(snap.avoidRules[1].immediate)
    assertFalse(snap.avoidRules[1].isImmediateBlock)

    val searchRaw =
        """
        {
          "query": "gradle oom",
          "playbook": [
            {"id": "pat_1", "title": "Gradle tests", "commands": ["./gradlew test --no-daemon"]}
          ],
          "recipes": [
            {"id": "rcp_why_1", "kind": "shell_recipe", "title": "Gradle no-daemon", "command": "./gradlew test --no-daemon", "whyNote": "Avoids OOM on 4GB Android phones"}
          ],
          "avoidRules": [
            {"id": "avd_imm_1", "commandPattern": "gradle clean", "source": "manual", "immediate": true}
          ],
          "notes": [
            {"id": "n_1", "kind": "recovery", "title": "Recovered Gradle", "body": "Switched to --no-daemon"}
          ]
        }
        """.trimIndent()
    val res = dev.ocodex.engine.SwarmSearchResult.fromJson(JSONObject(searchRaw))
    assertEquals("gradle oom", res.query)
    assertEquals(4, res.totalHits)
    assertEquals("Avoids OOM on 4GB Android phones", res.recipes.first().whyNote)
    assertTrue(res.avoidRules.first().isImmediateBlock)
  }
}
