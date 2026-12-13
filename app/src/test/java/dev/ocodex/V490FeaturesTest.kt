/*
 * OpencodeX — Native Android OpenCode & BYOAK Harness Client
 * Copyright (c) 2026 Tamal Mitra. All rights reserved.
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package dev.ocodex

import androidx.test.core.app.ApplicationProvider
import dev.ocodex.engine.ChatExportEngine
import dev.ocodex.engine.ChatExportFormat
import dev.ocodex.opencode.OpenCodeAssistantPart
import dev.ocodex.opencode.OpenCodeMessage
import dev.ocodex.opencode.OpenCodeModelRef
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets
import java.util.zip.ZipInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class V490FeaturesTest {

  private fun sampleAssistantMessage(): OpenCodeMessage.AssistantMessage =
      OpenCodeMessage.AssistantMessage(
          id = "msg_490_1",
          sessionID = "ses_490",
          agentId = "build",
          modelRef = OpenCodeModelRef(providerID = "openrouter", id = "anthropic/claude-sonnet-4"),
          parts =
              listOf(
                  OpenCodeAssistantPart.ReasoningPart(
                      ordinal = 0,
                      text = "First inspect the build config, then patch the exporter.",
                  ),
                  OpenCodeAssistantPart.TextPart(
                      ordinal = 1,
                      text =
                          """
                          # Deployment Summary

                          Everything is **verified** and ready with `gradle assembleRelease`.

                          - Validated `.docx` OOXML structure
                          - Verified `.md` export
                          - Added A4 `.pdf` pagination

                          ```kotlin
                          fun greet(name: String) = "Hello, ${'$'}name & <world>"
                          ```
                          """.trimIndent(),
                  ),
              ),
          createdAtMs = 1_765_574_400_000L,
          completedAtMs = 1_765_574_404_000L,
      )

  @Test
  fun markdownExportIncludesModelThinkingAndAttribution() {
    val msg = sampleAssistantMessage()
    val md = ChatExportEngine.buildMarkdown("Release Check", msg, includeThinking = true)
    assertTrue(md.contains("# Release Check"))
    assertTrue(md.contains("openrouter/anthropic/claude-sonnet-4"))
    assertTrue(md.contains("<summary>Thinking steps</summary>"))
    assertTrue(md.contains("First inspect the build config"))
    assertTrue(md.contains("Deployment Summary"))
    assertTrue(md.contains("Copyright © 2026 Tamal Mitra"))
  }

  @Test
  fun docxExportBuildsValidOpenXmlArchiveWithEscapedContent() {
    val msg = sampleAssistantMessage()
    val bytes = ChatExportEngine.buildDocxBytes("Release Check", msg)
    assertTrue("DOCX must be non-empty ZIP", bytes.size > 500)
    // ZIP magic bytes PK\x03\x04
    assertEquals('P'.code.toByte(), bytes[0])
    assertEquals('K'.code.toByte(), bytes[1])

    val entries = mutableMapOf<String, String>()
    ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
      var entry = zis.nextEntry
      while (entry != null) {
        entries[entry.name] = zis.readBytes().toString(StandardCharsets.UTF_8)
        entry = zis.nextEntry
      }
    }
    assertTrue(entries.containsKey("[Content_Types].xml"))
    assertTrue(entries.containsKey("_rels/.rels"))
    assertTrue(entries.containsKey("word/document.xml"))
    assertTrue(entries.containsKey("word/styles.xml"))

    val docXml = entries["word/document.xml"]!!
    assertTrue(docXml.contains("Deployment Summary"))
    assertTrue(docXml.contains("verified"))
    assertTrue("XML special chars must be escaped", docXml.contains("&amp; &lt;world&gt;"))
    assertFalse("Raw unescaped <world> must not exist", docXml.contains("<world>"))
    assertTrue(docXml.contains("Tamal Mitra"))
  }

  @Test
  fun pdfExportProducesNonEmptyPdfFileInCache() {
    val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
    val msg = sampleAssistantMessage()
    val prepared =
        ChatExportEngine.prepareExportFile(
            context = ctx,
            title = "Release Check",
            message = msg,
            format = ChatExportFormat.PDF,
        )
    assertTrue(prepared.file.isFile)
    assertTrue(prepared.fileName.endsWith(".pdf"))
    assertTrue(prepared.byteSize > 300L)
    val raw = prepared.file.readBytes().toString(StandardCharsets.ISO_8859_1)
    assertTrue("PDF must start with %PDF-", raw.startsWith("%PDF-"))
    assertTrue("PDF must contain xref table", raw.contains("xref"))
    assertTrue("PDF must end with %%EOF", raw.trimEnd().endsWith("%%EOF"))
    assertTrue("PDF must include heading", raw.contains("Release Check"))
    assertTrue("PDF must include copyright attribution", raw.contains("Tamal Mitra"))
  }

  @Test
  fun thinkingStepsAndModelLabelHelpersWorkAccurately() {
    val msg = sampleAssistantMessage()
    val steps = ChatExportEngine.extractThinkingSteps(msg)
    assertEquals(1, steps.size)
    assertTrue(steps[0].contains("inspect the build config"))
    assertEquals("openrouter/anthropic/claude-sonnet-4", ChatExportEngine.formatModelLabel(msg))
    assertEquals(
        "my-chat-20251212-2120.docx".substring(0, 8),
        ChatExportEngine.suggestFileName("My Chat!!", ChatExportFormat.DOCX).substring(0, 8),
    )
  }
}
