package dev.ocodex

import androidx.test.core.app.ApplicationProvider
import dev.ocodex.engine.AgentClockItem
import dev.ocodex.engine.AgentClockSessionTarget
import dev.ocodex.engine.AgentClockStatus
import dev.ocodex.engine.AgentClockStore
import dev.ocodex.engine.AgentMode
import dev.ocodex.engine.AgentSleepMode
import dev.ocodex.engine.EdgeTtsEngine
import dev.ocodex.engine.HarnessThreadStore
import dev.ocodex.engine.OpenCodeForegroundService
import dev.ocodex.engine.RuntimeConfigStore
import dev.ocodex.opencode.BridgeControlEvent
import dev.ocodex.opencode.OpenCodeAssistantPart
import dev.ocodex.opencode.OpenCodeMessage
import dev.ocodex.opencode.OpenCodeModelRef
import java.nio.charset.StandardCharsets
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class V480FeaturesTest {

  @Test
  fun edgeTtsSecMsGecIsDeterministicWithinFiveMinuteWindow() {
    val t1 = 1765574410.0 // 2025-12-12T21:20:10Z
    val t2 = 1765574690.0 // same 5-minute window
    val t3 = 1765574710.0 // next 5-minute window
    val g1 = EdgeTtsEngine.generateSecMsGec(t1)
    val g2 = EdgeTtsEngine.generateSecMsGec(t2)
    val g3 = EdgeTtsEngine.generateSecMsGec(t3)

    assertEquals("2-143.0.3650.75", EdgeTtsEngine.SEC_MS_GEC_VERSION)
    assertEquals(81, g1.length)
    assertEquals(
        "59C18C894F295720-49424A879EF6ED076694E850D1F93D250AD35A5DEFE352812834C81F36849B42",
        g1,
    )
    assertEquals(g1, g2)
    assertNotEquals(g1, g3)
  }

  @Test
  fun edgeTtsFormatsCanonicalServerVoiceNamesInSsml() {
    assertEquals(
        "Microsoft Server Speech Text to Speech Voice (en-US, AndrewMultilingualNeural)",
        EdgeTtsEngine.formatServerVoiceName("en-US-AndrewMultilingualNeural"),
    )
    assertEquals(
        "Microsoft Server Speech Text to Speech Voice (bn-IN, TanishaaNeural)",
        EdgeTtsEngine.formatServerVoiceName("bn-IN-TanishaaNeural"),
    )
    assertEquals(
        "Microsoft Server Speech Text to Speech Voice (zh-CN-liaoning, XiaobeiNeural)",
        EdgeTtsEngine.formatServerVoiceName("zh-CN-liaoning-XiaobeiNeural"),
    )
    assertEquals(
        "Microsoft Server Speech Text to Speech Voice (iu-Latn-CA, TaqqiqNeural)",
        EdgeTtsEngine.formatServerVoiceName("iu-Latn-CA-TaqqiqNeural"),
    )
    val ssml =
        EdgeTtsEngine.buildSsmlFrame(
            requestId = "req123",
            timestamp = "Fri Dec 12 2026 21:20:10 GMT+0000 (Coordinated Universal Time)",
            voiceShortName = "bn-IN-TanishaaNeural",
            ratePercent = 20,
            text = "Hello & welcome",
        )
    assertTrue(ssml.contains("Microsoft Server Speech Text to Speech Voice (bn-IN, TanishaaNeural)"))
    assertTrue(ssml.contains("rate='+20%'"))
    assertTrue(ssml.contains("Hello &amp; welcome"))
  }

  @Test
  fun edgeTtsAudioBinaryFrameExtractionParsesHeaderAndPayload() {
    val header = "X-RequestId:abc123\r\nContent-Type:audio/mpeg\r\nPath:audio\r\n"
    val headerBytes = header.toByteArray(StandardCharsets.UTF_8)
    val mp3Payload = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x64, 0x11, 0x22)
    val frame = ByteArray(2 + headerBytes.size + mp3Payload.size)
    frame[0] = ((headerBytes.size shr 8) and 0xFF).toByte()
    frame[1] = (headerBytes.size and 0xFF).toByte()
    System.arraycopy(headerBytes, 0, frame, 2, headerBytes.size)
    System.arraycopy(mp3Payload, 0, frame, 2 + headerBytes.size, mp3Payload.size)

    val extracted = EdgeTtsEngine.extractAudioPayload(frame)
    assertNotNull(extracted)
    assertArrayEquals(mp3Payload, extracted)

    // Non-audio frame must return null
    val metaHeader = "Path:audio.metadata\r\n".toByteArray(StandardCharsets.UTF_8)
    val metaFrame = ByteArray(2 + metaHeader.size + 4)
    metaFrame[0] = 0
    metaFrame[1] = metaHeader.size.toByte()
    System.arraycopy(metaHeader, 0, metaFrame, 2, metaHeader.size)
    assertNull(EdgeTtsEngine.extractAudioPayload(metaFrame))
  }

  @Test
  fun edgeTtsCleansMarkdownAndSplitsLongTextIntoChunks() {
    val md =
        """
        ## Summary
        Here is **bold text** with [a link](https://example.com) and `inline_code`.
        ```kotlin
        fun main() = println("hi")
        ```
        Visit https://github.com/Imanagnator/OpencodeX for details.
        """.trimIndent()
    val clean = EdgeTtsEngine.cleanTextForSpeech(md)
    assertFalse(clean.contains("```"))
    assertFalse(clean.contains("**"))
    assertFalse(clean.contains("https://"))
    assertTrue(clean.contains("Summary"))
    assertTrue(clean.contains("bold text"))
    assertTrue(clean.contains("a link"))

    val longText = (1..80).joinToString(" ") { "Sentence number $it is spoken cleanly by Microsoft Neural TTS." }
    val chunks = EdgeTtsEngine.splitIntoSpeechChunks(longText, maxChars = 400)
    assertTrue(chunks.size >= 4)
    assertTrue(chunks.all { it.length <= 400 })
  }

  @Test
  fun edgeTtsParsesVoicesJsonCatalog() {
    val raw =
        """
        [
          {"ShortName":"bn-IN-TanishaaNeural","FriendlyName":"Microsoft Tanishaa Online (Natural) - Bengali (India)","Locale":"bn-IN","Gender":"Female"},
          {"ShortName":"en-US-AndrewMultilingualNeural","FriendlyName":"Microsoft Andrew Multilingual Online (Natural) - English (United States)","Locale":"en-US","Gender":"Male"}
        ]
        """.trimIndent()
    val voices = EdgeTtsEngine.parseVoicesJson(raw)
    assertEquals(2, voices.size)
    assertEquals("bn-IN-TanishaaNeural", voices[0].shortName)
    assertEquals("Tanishaa - Bengali (India)", voices[0].displayName)
    assertEquals("en-US-AndrewMultilingualNeural", voices[1].shortName)
  }

  @Test
  fun edgeTtsFormatsAdjustedTimestampAndExposesDiagnosticState() {
    val ts = EdgeTtsEngine.jsDateTimestamp(1765574410.0)
    assertEquals("Fri Dec 12 2025 21:20:10 GMT+0000 (Coordinated Universal Time)", ts)

    val state = dev.ocodex.engine.TtsPlaybackState()
    assertEquals("", state.lastEngineLabel)
    assertNull(state.lastError)
    assertFalse(state.usingOfflineFallback)
  }

  @Test
  fun agentClockAlarmSoundIsSilentByDefaultAndPersistsToggle() {
    val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
    val store = RuntimeConfigStore(ctx)
    store.resetAll()

    val defaults = store.load()
    assertFalse("Agent Clock alarms must be silent by default", defaults.agentClockSoundEnabled)
    assertEquals(EdgeTtsEngine.DEFAULT_VOICE, defaults.ttsVoiceShortName)
    assertEquals(0, defaults.ttsRatePercent)
    assertNotEquals(
        OpenCodeForegroundService.CLOCK_CHANNEL_SILENT_ID,
        OpenCodeForegroundService.CLOCK_CHANNEL_AUDIBLE_ID,
    )

    store.setAgentClockSoundEnabled(true)
    store.setTtsVoiceShortName("bn-IN-TanishaaNeural")
    store.setTtsRatePercent(20)

    val reloaded = store.load()
    assertTrue(reloaded.agentClockSoundEnabled)
    assertEquals("bn-IN-TanishaaNeural", reloaded.ttsVoiceShortName)
    assertEquals(20, reloaded.ttsRatePercent)
  }

  @Test
  fun agentClockStorePersistsSessionTargetAndCustomNewSessionTitle() {
    val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
    val store = AgentClockStore(ctx)
    store.saveAll(emptyList())

    val sameSessionClock =
        AgentClockItem(
            id = "clk_same",
            label = "Continue CI check",
            prompt = "Check CI status in current session",
            triggerAtMs = System.currentTimeMillis() + 600_000L,
            createdAtMs = 1000L,
            sleepMode = AgentSleepMode.DEEP_SLEEP,
            targetAgentMode = AgentMode.OPENCODE,
            targetSessionId = "ses_existing_42",
            sessionTarget = AgentClockSessionTarget.SAME_SESSION,
            status = AgentClockStatus.SCHEDULED,
        )
    val newSessionClock =
        AgentClockItem(
            id = "clk_new",
            label = "Nightly Audit Bot",
            prompt = "Audit open PRs and write report",
            triggerAtMs = System.currentTimeMillis() + 1_200_000L,
            createdAtMs = 2000L,
            sleepMode = AgentSleepMode.DEEP_SLEEP,
            targetAgentMode = AgentMode.OPENCODE,
            targetSessionId = "ses_existing_42",
            sessionTarget = AgentClockSessionTarget.NEW_SESSION,
            newSessionTitle = "Nightly CI Audit",
            status = AgentClockStatus.SCHEDULED,
        )

    store.upsert(sameSessionClock)
    store.upsert(newSessionClock)

    val loadedSame = store.getById("clk_same")!!
    assertEquals(AgentClockSessionTarget.SAME_SESSION, loadedSame.sessionTarget)
    assertEquals("ses_existing_42", loadedSame.targetSessionId)

    val loadedNew = store.getById("clk_new")!!
    assertEquals(AgentClockSessionTarget.NEW_SESSION, loadedNew.sessionTarget)
    assertEquals("Nightly CI Audit", loadedNew.newSessionTitle)

    val parsedEv =
        BridgeControlEvent.fromJson(
            JSONObject()
                .put("id", "ctl_1")
                .put("action", "schedule_clock")
                .put("prompt", "Run audit")
                .put("sessionTarget", "new_session")
                .put("sessionTitle", "Custom Bot Task"),
        )
    assertEquals("new_session", parsedEv.sessionTarget)
    assertEquals("Custom Bot Task", parsedEv.sessionTitle)
  }

  @Test
  fun harnessThreadStorePersistsThreadsAcrossDeepSleep() {
    val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
    val store = HarnessThreadStore(ctx)
    val thread =
        listOf(
            OpenCodeMessage.UserMessage(
                id = "u1",
                sessionID = "prof_1",
                text = "Start task and sleep 10m",
                createdAtMs = 100L,
            ),
            OpenCodeMessage.AssistantMessage(
                id = "a1",
                sessionID = "prof_1",
                agentId = "Coder",
                modelRef = OpenCodeModelRef(providerID = "openai", id = "gpt-4o"),
                parts = listOf(OpenCodeAssistantPart.TextPart(ordinal = 0, text = "Scheduled Deep Sleep alarm.")),
                createdAtMs = 200L,
                completedAtMs = 250L,
            ),
        )
    store.save(mapOf("prof_1" to thread))
    val restored = store.load()
    assertEquals(1, restored.size)
    assertEquals(2, restored["prof_1"]?.size)
    assertEquals("Start task and sleep 10m", (restored["prof_1"]!![0] as OpenCodeMessage.UserMessage).text)
    val reply = restored["prof_1"]!![1] as OpenCodeMessage.AssistantMessage
    assertEquals("Scheduled Deep Sleep alarm.", (reply.parts.first() as OpenCodeAssistantPart.TextPart).text)
  }

  @Test
  fun offlineNeuralTtsCatalogAndSpeedScaleAreValid() {
    val catalog = dev.ocodex.engine.OfflineNeuralTtsManager.CATALOG
    assertTrue("Expected at least 10 curated offline voices", catalog.size >= 10)
    val uniqueIds = catalog.map { it.id }.toSet()
    assertEquals(catalog.size, uniqueIds.size)
    catalog.forEach { v ->
      assertTrue(v.voiceKey.startsWith("offline:"))
      assertTrue(dev.ocodex.engine.OfflineNeuralTtsManager.isOfflineVoiceKey(v.voiceKey))
      assertEquals(v.id, dev.ocodex.engine.OfflineNeuralTtsManager.stripPrefix(v.voiceKey))
      assertTrue(v.downloadUrl.startsWith("https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/"))
      assertTrue(v.archiveName.endsWith(".tar.bz2"))
      assertTrue(v.onnxFileName.endsWith(".onnx"))
    }
    assertTrue(dev.ocodex.engine.OfflineNeuralTtsManager.ENGINE_RELEASE_URL.endsWith("android-aarch64-termux-shared.tar.bz2"))
    // Faster speech (+40%) must produce a smaller length_scale (< 1.0); slower (-20%) must produce > 1.0
    val normal = dev.ocodex.engine.OfflineNeuralTtsManager.computeLengthScale(0)
    val faster = dev.ocodex.engine.OfflineNeuralTtsManager.computeLengthScale(40)
    val slower = dev.ocodex.engine.OfflineNeuralTtsManager.computeLengthScale(-20)
    assertEquals(1.0f, normal, 0.01f)
    assertTrue(faster < normal)
    assertTrue(slower > normal)
  }
}
