/*
 * OpencodeX — Native Android OpenCode & BYOAK Harness Client
 * Copyright (c) 2026 Tamal Mitra. All rights reserved.
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package dev.ocodex.engine

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.FileProvider
import dev.ocodex.opencode.OpenCodeAssistantPart
import dev.ocodex.opencode.OpenCodeMessage
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

enum class ChatExportFormat(
    val extension: String,
    val mimeType: String,
    val displayLabel: String,
) {
  DOCX(
      extension = "docx",
      mimeType = "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
      displayLabel = "Docs (.docx)",
  ),
  MARKDOWN(
      extension = "md",
      mimeType = "text/markdown",
      displayLabel = "Markdown (.md)",
  ),
  PDF(
      extension = "pdf",
      mimeType = "application/pdf",
      displayLabel = "PDF (.pdf)",
  ),
}

data class PreparedExportFile(
    val file: File,
    val fileName: String,
    val format: ChatExportFormat,
    val byteSize: Long,
)

/**
 * Generates real, spec-compliant `.docx` (OOXML), `.md` (Markdown), and `.pdf`
 * (Android PdfDocument) exports from any OpencodeX assistant reply, and handles
 * both Storage Access Framework saving and FileProvider sharing/opening.
 */
object ChatExportEngine {

  private const val EXPORTS_DIR = "exports"
  private const val PDF_PAGE_WIDTH = 595 // A4 width in 72dpi points
  private const val PDF_PAGE_HEIGHT = 842 // A4 height in 72dpi points
  private const val PDF_MARGIN_X = 42f
  private const val PDF_MARGIN_TOP = 44f
  private const val PDF_MARGIN_BOTTOM = 48f

  sealed class DocBlock {
    data class Heading(val level: Int, val text: String) : DocBlock()
    data class Paragraph(val text: String) : DocBlock()
    data class Bullet(val text: String) : DocBlock()
    data class CodeBlock(val language: String, val code: String) : DocBlock()
    data class Quote(val text: String) : DocBlock()
    data object Divider : DocBlock()
  }

  /** Extracts readable body text from an assistant message (falling back to tool summary if needed). */
  fun extractMessageBody(message: OpenCodeMessage.AssistantMessage): String {
    val prose =
        message.parts
            .filterIsInstance<OpenCodeAssistantPart.TextPart>()
            .joinToString("\n\n") { it.text.trim() }
            .trim()
    if (prose.isNotBlank()) return prose
    val tools =
        message.parts
            .filterIsInstance<OpenCodeAssistantPart.ToolPart>()
            .joinToString("\n") { t ->
              val title = t.inputSummary.ifBlank { t.name }
              val out = t.outputSummary.ifBlank { t.errorMessage.orEmpty() }.take(400)
              if (out.isNotBlank()) "- **$title**: $out" else "- **$title**"
            }
            .trim()
    if (tools.isNotBlank()) return tools
    return message.errorMessage?.trim().orEmpty()
  }

  fun extractThinkingSteps(message: OpenCodeMessage.AssistantMessage): List<String> =
      message.parts
          .filterIsInstance<OpenCodeAssistantPart.ReasoningPart>()
          .map { it.text.trim() }
          .filter { it.isNotEmpty() }

  fun formatModelLabel(message: OpenCodeMessage.AssistantMessage): String {
    val ref = message.modelRef
    return when {
      ref != null && ref.providerID.isNotBlank() && ref.id.isNotBlank() ->
          "${ref.providerID}/${ref.id}"
      ref != null && ref.id.isNotBlank() -> ref.id
      message.agentId.isNotBlank() -> message.agentId
      else -> "OpencodeX AI"
    }
  }

  fun suggestFileName(
      sessionTitle: String,
      format: ChatExportFormat,
      nowMs: Long = System.currentTimeMillis(),
  ): String {
    val slug =
        sessionTitle
            .lowercase(Locale.US)
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
            .take(36)
            .ifBlank { "opencodex-reply" }
    val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date(nowMs))
    return "${slug}-${stamp}.${format.extension}"
  }

  /** Builds a clean Markdown document for a single AI reply (with optional thinking steps). */
  fun buildMarkdown(
      title: String,
      message: OpenCodeMessage.AssistantMessage,
      includeThinking: Boolean = true,
  ): String {
    val heading = title.trim().ifBlank { "OpencodeX Export" }
    val modelLabel = formatModelLabel(message)
    val agentLabel = message.agentId.ifBlank { "Assistant" }
    val dateLabel =
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
            .format(Date(message.createdAtMs.takeIf { it > 0L } ?: System.currentTimeMillis()))
    val body = extractMessageBody(message)
    val thinking = if (includeThinking) extractThinkingSteps(message) else emptyList()

    return buildString {
      append("# ").append(heading).append("\n\n")
      append("> **Agent:** ").append(agentLabel)
      append(" · **Model:** `").append(modelLabel).append("`")
      append(" · **Exported:** ").append(dateLabel).append("\n\n")
      if (thinking.isNotEmpty()) {
        append("<details>\n<summary>Thinking steps</summary>\n\n")
        append(thinking.joinToString("\n\n"))
        append("\n\n</details>\n\n")
      }
      append(body).append("\n\n---\n\n")
      append("_Exported from OpencodeX — Copyright © 2026 Tamal Mitra_\n")
    }
  }

  /** Parses Markdown text into structured document blocks for DOCX and PDF rendering. */
  fun parseMarkdownBlocks(markdown: String): List<DocBlock> {
    val blocks = mutableListOf<DocBlock>()
    val lines = markdown.replace("\r\n", "\n").split('\n')
    var i = 0
    val paraBuf = StringBuilder()

    fun flushParagraph() {
      val text = paraBuf.toString().trim()
      if (text.isNotEmpty()) {
        blocks.add(DocBlock.Paragraph(text))
      }
      paraBuf.setLength(0)
    }

    while (i < lines.size) {
      val line = lines[i]
      val trimmed = line.trim()

      // Fenced code block
      if (trimmed.startsWith("```")) {
        flushParagraph()
        val lang = trimmed.removePrefix("```").trim()
        val codeLines = mutableListOf<String>()
        i++
        while (i < lines.size && !lines[i].trim().startsWith("```")) {
          codeLines.add(lines[i])
          i++
        }
        if (i < lines.size) i++ // consume closing ```
        blocks.add(DocBlock.CodeBlock(lang, codeLines.joinToString("\n")))
        continue
      }

      if (trimmed.isEmpty()) {
        flushParagraph()
        i++
        continue
      }

      if (trimmed == "---" || trimmed == "***" || trimmed == "___") {
        flushParagraph()
        blocks.add(DocBlock.Divider)
        i++
        continue
      }

      val headingMatch = Regex("^(#{1,4})\\s+(.*)$").find(trimmed)
      if (headingMatch != null) {
        flushParagraph()
        val level = headingMatch.groupValues[1].length
        val text = headingMatch.groupValues[2].trim()
        blocks.add(DocBlock.Heading(level, text))
        i++
        continue
      }

      if (trimmed.startsWith("> ")) {
        flushParagraph()
        blocks.add(DocBlock.Quote(trimmed.removePrefix("> ").trim()))
        i++
        continue
      }

      val bulletMatch = Regex("^([-*+]|\\d+\\.)\\s+(.*)$").find(trimmed)
      if (bulletMatch != null) {
        flushParagraph()
        val marker = bulletMatch.groupValues[1]
        val content = bulletMatch.groupValues[2].trim()
        val prefix = if (marker.endsWith(".")) "$marker " else "• "
        blocks.add(DocBlock.Bullet(prefix + content))
        i++
        continue
      }

      if (paraBuf.isNotEmpty()) paraBuf.append(' ')
      paraBuf.append(trimmed)
      i++
    }
    flushParagraph()
    return blocks
  }

  /**
   * Generates a genuine OOXML `.docx` file (readable by Google Docs, Microsoft Word,
   * and LibreOffice Writer) using standard ZIP + WordprocessingML XML.
   */
  fun buildDocxBytes(
      title: String,
      message: OpenCodeMessage.AssistantMessage,
  ): ByteArray {
    val heading = title.trim().ifBlank { "OpencodeX Export" }
    val modelLabel = formatModelLabel(message)
    val agentLabel = message.agentId.ifBlank { "Assistant" }
    val dateLabel =
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
            .format(Date(message.createdAtMs.takeIf { it > 0L } ?: System.currentTimeMillis()))
    val body = extractMessageBody(message)
    val blocks = parseMarkdownBlocks(body)

    val docXml = buildString {
      append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>")
      append(
          "<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\">" +
              "<w:body>",
      )
      // Document Title
      append(docxParagraph(heading, styleId = "Title", bold = true, fontSizeHalfPt = 36, colorHex = "18181B", spaceAfter = 80))
      // Subtitle metadata
      append(
          docxParagraph(
              "$agentLabel  ·  $modelLabel  ·  $dateLabel",
              styleId = "Normal",
              bold = false,
              fontSizeHalfPt = 18,
              colorHex = "6B7280",
              spaceAfter = 220,
          ),
      )

      blocks.forEach { block ->
        when (block) {
          is DocBlock.Heading -> {
            val size = when (block.level) {
              1 -> 30
              2 -> 26
              else -> 23
            }
            append(
                docxParagraph(
                    stripInlineMarkdown(block.text),
                    styleId = "Heading${block.level.coerceIn(1, 3)}",
                    bold = true,
                    fontSizeHalfPt = size,
                    colorHex = "111827",
                    spaceBefore = 180,
                    spaceAfter = 100,
                ),
            )
          }
          is DocBlock.Paragraph -> {
            append(docxRichParagraph(block.text, spaceAfter = 140))
          }
          is DocBlock.Bullet -> {
            append(docxRichParagraph(block.text, indentLeft = 360, spaceAfter = 90))
          }
          is DocBlock.Quote -> {
            append(
                docxParagraph(
                    stripInlineMarkdown(block.text),
                    styleId = "Normal",
                    bold = false,
                    italic = true,
                    fontSizeHalfPt = 21,
                    colorHex = "4B5563",
                    indentLeft = 360,
                    spaceAfter = 120,
                ),
            )
          }
          is DocBlock.CodeBlock -> {
            if (block.language.isNotBlank()) {
              append(
                  docxParagraph(
                      block.language.uppercase(Locale.US),
                      styleId = "Code",
                      bold = true,
                      fontSizeHalfPt = 16,
                      colorHex = "6B7280",
                      monospace = true,
                      shadedBg = "F3F4F6",
                      spaceBefore = 120,
                      spaceAfter = 20,
                  ),
              )
            }
            val codeLines = block.code.split('\n')
            codeLines.forEachIndexed { idx, codeLine ->
              append(
                  docxParagraph(
                      codeLine.ifEmpty { " " },
                      styleId = "Code",
                      bold = false,
                      fontSizeHalfPt = 18,
                      colorHex = "1F2937",
                      monospace = true,
                      shadedBg = "F3F4F6",
                      spaceBefore = if (idx == 0 && block.language.isBlank()) 100 else 0,
                      spaceAfter = if (idx == codeLines.lastIndex) 140 else 20,
                  ),
              )
            }
          }
          DocBlock.Divider -> {
            append(
                docxParagraph(
                    "────────────────────────────────────────",
                    styleId = "Normal",
                    bold = false,
                    fontSizeHalfPt = 16,
                    colorHex = "D1D5DB",
                    spaceBefore = 80,
                    spaceAfter = 120,
                ),
            )
          }
        }
      }

      // Footer attribution
      append(
          docxParagraph(
              "Exported from OpencodeX — Copyright © 2026 Tamal Mitra",
              styleId = "Normal",
              bold = false,
              italic = true,
              fontSizeHalfPt = 16,
              colorHex = "9CA3AF",
              spaceBefore = 240,
              spaceAfter = 0,
          ),
      )

      append(
          "<w:sectPr>" +
              "<w:pgSz w:w=\"11906\" w:h=\"16838\"/>" +
              "<w:pgMar w:top=\"1134\" w:right=\"1134\" w:bottom=\"1134\" w:left=\"1134\"/>" +
              "</w:sectPr>",
      )
      append("</w:body></w:document>")
    }

    val contentTypesXml =
        """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
  <Default Extension="xml" ContentType="application/xml"/>
  <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
  <Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/>
</Types>"""

    val rootRelsXml =
        """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
</Relationships>"""

    val docRelsXml =
        """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
</Relationships>"""

    val stylesXml =
        """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
  <w:style w:type="paragraph" w:default="1" w:styleId="Normal">
    <w:name w:val="Normal"/>
    <w:rPr><w:rFonts w:ascii="Calibri" w:hAnsi="Calibri"/><w:sz w:val="22"/></w:rPr>
  </w:style>
  <w:style w:type="paragraph" w:styleId="Title">
    <w:name w:val="Title"/>
    <w:rPr><w:b/><w:sz w:val="36"/></w:rPr>
  </w:style>
  <w:style w:type="paragraph" w:styleId="Heading1">
    <w:name w:val="heading 1"/>
    <w:rPr><w:b/><w:sz w:val="30"/></w:rPr>
  </w:style>
  <w:style w:type="paragraph" w:styleId="Heading2">
    <w:name w:val="heading 2"/>
    <w:rPr><w:b/><w:sz w:val="26"/></w:rPr>
  </w:style>
  <w:style w:type="paragraph" w:styleId="Heading3">
    <w:name w:val="heading 3"/>
    <w:rPr><w:b/><w:sz w:val="23"/></w:rPr>
  </w:style>
  <w:style w:type="paragraph" w:styleId="Code">
    <w:name w:val="Code"/>
    <w:rPr><w:rFonts w:ascii="Consolas" w:hAnsi="Consolas"/><w:sz w:val="18"/></w:rPr>
  </w:style>
</w:styles>"""

    val baos = ByteArrayOutputStream()
    ZipOutputStream(baos).use { zos ->
      fun putEntry(name: String, content: String) {
        zos.putNextEntry(ZipEntry(name))
        zos.write(content.toByteArray(StandardCharsets.UTF_8))
        zos.closeEntry()
      }
      putEntry("[Content_Types].xml", contentTypesXml)
      putEntry("_rels/.rels", rootRelsXml)
      putEntry("word/_rels/document.xml.rels", docRelsXml)
      putEntry("word/styles.xml", stylesXml)
      putEntry("word/document.xml", docXml)
    }
    return baos.toByteArray()
  }

  /**
   * Renders a real multi-page A4 PDF using Android's native `PdfDocument` API
   * with proper pagination, wrapped prose, headings, bullets, and shaded code cards.
   */
  fun buildPdfBytes(
      title: String,
      message: OpenCodeMessage.AssistantMessage,
  ): ByteArray {
    val heading = title.trim().ifBlank { "OpencodeX Export" }
    val modelLabel = formatModelLabel(message)
    val agentLabel = message.agentId.ifBlank { "Assistant" }
    val dateLabel =
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
            .format(Date(message.createdAtMs.takeIf { it > 0L } ?: System.currentTimeMillis()))
    val body = extractMessageBody(message)
    val blocks = parseMarkdownBlocks(body)

    val pdf = PdfDocument()
    val contentWidth = (PDF_PAGE_WIDTH - PDF_MARGIN_X * 2).toInt()
    val maxY = PDF_PAGE_HEIGHT - PDF_MARGIN_BOTTOM

    val titlePaint =
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
          color = Color.rgb(20, 20, 24)
          textSize = 18f
          typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
    val metaPaint =
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
          color = Color.rgb(107, 114, 128)
          textSize = 9.5f
          typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }
    val headingPaint =
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
          color = Color.rgb(17, 24, 39)
          textSize = 13.5f
          typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
    val bodyPaint =
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
          color = Color.rgb(31, 41, 55)
          textSize = 10.5f
          typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }
    val quotePaint =
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
          color = Color.rgb(75, 85, 99)
          textSize = 10f
          typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.ITALIC)
        }
    val codePaint =
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
          color = Color.rgb(24, 24, 27)
          textSize = 8.8f
          typeface = Typeface.MONOSPACE
        }
    val codeBgPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
          color = Color.rgb(243, 244, 246)
          style = Paint.Style.FILL
        }
    val borderPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
          color = Color.rgb(218, 222, 228)
          style = Paint.Style.STROKE
          strokeWidth = 0.8f
        }
    val footerPaint =
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
          color = Color.rgb(156, 163, 175)
          textSize = 8f
          typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }

    var pageNum = 0
    var currentPage: PdfDocument.Page? = null
    var canvas: Canvas? = null
    var cursorY = PDF_MARGIN_TOP

    fun finishCurrentPage() {
      val page = currentPage ?: return
      val c = canvas ?: return
      c.drawLine(PDF_MARGIN_X, PDF_PAGE_HEIGHT - 34f, PDF_PAGE_WIDTH - PDF_MARGIN_X, PDF_PAGE_HEIGHT - 34f, borderPaint)
      c.drawText(
          "OpencodeX · Copyright © 2026 Tamal Mitra",
          PDF_MARGIN_X,
          PDF_PAGE_HEIGHT - 20f,
          footerPaint,
      )
      val pageTag = "Page $pageNum"
      val tagW = footerPaint.measureText(pageTag)
      c.drawText(pageTag, PDF_PAGE_WIDTH - PDF_MARGIN_X - tagW, PDF_PAGE_HEIGHT - 20f, footerPaint)
      pdf.finishPage(page)
      currentPage = null
      canvas = null
    }

    fun startNewPage() {
      finishCurrentPage()
      pageNum++
      val info = PdfDocument.PageInfo.Builder(PDF_PAGE_WIDTH, PDF_PAGE_HEIGHT, pageNum).create()
      val page = pdf.startPage(info)
      currentPage = page
      canvas = page.canvas
      cursorY = PDF_MARGIN_TOP
    }

    fun buildLayout(text: String, paint: TextPaint, width: Int): StaticLayout =
        StaticLayout.Builder.obtain(text, 0, text.length, paint, width.coerceAtLeast(60))
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(2.5f, 1.0f)
            .setIncludePad(false)
            .build()

    fun drawWrapped(
        text: String,
        paint: TextPaint,
        indentX: Float = 0f,
        extraBottom: Float = 8f,
    ) {
      val availW = (contentWidth - indentX).toInt()
      val layout = buildLayout(text, paint, availW)
      if (cursorY + layout.height > maxY && cursorY > PDF_MARGIN_TOP + 20f) {
        startNewPage()
      }
      val c = canvas ?: return
      c.save()
      c.translate(PDF_MARGIN_X + indentX, cursorY)
      layout.draw(c)
      c.restore()
      cursorY += layout.height + extraBottom
    }

    try {
      startNewPage()
      drawWrapped(heading, titlePaint, extraBottom = 5f)
      drawWrapped("$agentLabel  ·  $modelLabel  ·  $dateLabel", metaPaint, extraBottom = 10f)
      canvas?.drawLine(PDF_MARGIN_X, cursorY, PDF_PAGE_WIDTH - PDF_MARGIN_X, cursorY, borderPaint)
      cursorY += 14f

      blocks.forEach { block ->
        when (block) {
          is DocBlock.Heading -> {
            headingPaint.textSize = when (block.level) {
              1 -> 14.5f
              2 -> 13f
              else -> 11.5f
            }
            cursorY += 4f
            drawWrapped(stripInlineMarkdown(block.text), headingPaint, extraBottom = 6f)
          }
          is DocBlock.Paragraph -> {
            drawWrapped(stripInlineMarkdown(block.text), bodyPaint, extraBottom = 9f)
          }
          is DocBlock.Bullet -> {
            drawWrapped(stripInlineMarkdown(block.text), bodyPaint, indentX = 14f, extraBottom = 6f)
          }
          is DocBlock.Quote -> {
            drawWrapped("❝ ${stripInlineMarkdown(block.text)}", quotePaint, indentX = 12f, extraBottom = 8f)
          }
          is DocBlock.Divider -> {
            if (cursorY + 14f > maxY) startNewPage()
            canvas?.drawLine(PDF_MARGIN_X, cursorY + 4f, PDF_PAGE_WIDTH - PDF_MARGIN_X, cursorY + 4f, borderPaint)
            cursorY += 14f
          }
          is DocBlock.CodeBlock -> {
            val codeText =
                if (block.language.isNotBlank()) {
                  "[${block.language.uppercase(Locale.US)}]\n${block.code}"
                } else {
                  block.code
                }
            // Split long code blocks into chunks so no single chunk overflows one page
            val lines = codeText.split('\n')
            val chunkSize = 42
            var idx = 0
            while (idx < lines.size) {
              val chunk = lines.subList(idx, (idx + chunkSize).coerceAtMost(lines.size)).joinToString("\n")
              val layout = buildLayout(chunk, codePaint, contentWidth - 18)
              val boxHeight = layout.height + 14f
              if (cursorY + boxHeight > maxY && cursorY > PDF_MARGIN_TOP + 20f) {
                startNewPage()
              }
              val c = canvas ?: break
              val rect = RectF(PDF_MARGIN_X, cursorY, PDF_PAGE_WIDTH - PDF_MARGIN_X, cursorY + boxHeight)
              c.drawRoundRect(rect, 6f, 6f, codeBgPaint)
              c.drawRoundRect(rect, 6f, 6f, borderPaint)
              c.save()
              c.translate(PDF_MARGIN_X + 9f, cursorY + 7f)
              layout.draw(c)
              c.restore()
              cursorY += boxHeight + 8f
              idx += chunkSize
            }
          }
        }
      }

      finishCurrentPage()
      val out = ByteArrayOutputStream()
      pdf.writeTo(out)
      val rendered = out.toByteArray()
      if (rendered.isNotEmpty()) return rendered
    } catch (_: Throwable) {
      // Fallback below when native Skia PdfDocument is unavailable (e.g. JVM tests or OEM quirk)
    } finally {
      runCatching { pdf.close() }
    }
    return buildPurePdf14Bytes(heading, "$agentLabel · $modelLabel · $dateLabel", blocks)
  }

  /**
   * Standards-compliant pure-Kotlin PDF 1.4 generator (A4, multi-page, Helvetica + Courier,
   * exact xref byte offsets). Serves as a reliable fallback when native Skia `PdfDocument`
   * cannot initialize (such as headless JVM tests or stripped OEM ROMs).
   */
  fun buildPurePdf14Bytes(
      heading: String,
      metaLine: String,
      blocks: List<DocBlock>,
  ): ByteArray {
    data class PdfLine(val text: String, val font: String, val size: Int, val leading: Int, val indent: Int)
    val lines = mutableListOf<PdfLine>()

    fun addWrapped(raw: String, font: String, size: Int, leading: Int, indent: Int, maxChars: Int) {
      val clean = sanitizePdfAscii(raw)
      if (clean.isEmpty()) {
        lines.add(PdfLine("", font, size, leading, indent))
        return
      }
      var idx = 0
      while (idx < clean.length) {
        val end = (idx + maxChars).coerceAtMost(clean.length)
        val cut =
            if (end == clean.length) end
            else clean.lastIndexOf(' ', end).takeIf { it > idx + maxChars / 3 } ?: end
        lines.add(PdfLine(clean.substring(idx, cut).trimEnd(), font, size, leading, indent))
        idx = cut
        while (idx < clean.length && clean[idx] == ' ') idx++
      }
    }

    addWrapped(heading, "F2", 16, 22, 0, 56)
    addWrapped(metaLine, "F1", 9, 14, 0, 92)
    lines.add(PdfLine("--------------------------------------------------------------------------------", "F3", 8, 14, 0))

    blocks.forEach { block ->
      when (block) {
        is DocBlock.Heading -> {
          lines.add(PdfLine("", "F1", 6, 6, 0))
          addWrapped(stripInlineMarkdown(block.text), "F2", 12, 17, 0, 70)
        }
        is DocBlock.Paragraph -> {
          addWrapped(stripInlineMarkdown(block.text), "F1", 10, 14, 0, 86)
          lines.add(PdfLine("", "F1", 4, 5, 0))
        }
        is DocBlock.Bullet -> {
          addWrapped(stripInlineMarkdown(block.text), "F1", 10, 14, 14, 82)
        }
        is DocBlock.Quote -> {
          addWrapped("> ${stripInlineMarkdown(block.text)}", "F1", 10, 14, 14, 82)
        }
        is DocBlock.CodeBlock -> {
          if (block.language.isNotBlank()) {
            addWrapped("[${block.language.uppercase(Locale.US)}]", "F3", 8, 12, 8, 86)
          }
          block.code.split('\n').forEach { codeLine ->
            addWrapped(codeLine, "F3", 8, 11, 8, 88)
          }
          lines.add(PdfLine("", "F1", 5, 6, 0))
        }
        DocBlock.Divider -> {
          lines.add(PdfLine("--------------------------------------------------------------------------------", "F3", 8, 14, 0))
        }
      }
    }

    // Paginate into A4 pages (y from 790 down to 56)
    val pages = mutableListOf<List<Pair<Int, PdfLine>>>()
    var current = mutableListOf<Pair<Int, PdfLine>>()
    var y = 790
    for (ln in lines) {
      if (y - ln.leading < 56 && current.isNotEmpty()) {
        pages.add(current)
        current = mutableListOf()
        y = 790
      }
      current.add(y to ln)
      y -= ln.leading
    }
    if (current.isNotEmpty() || pages.isEmpty()) pages.add(current)

    // Object numbering:
    // 1 = Catalog, 2 = Pages, 3 = F1 Helvetica, 4 = F2 Helvetica-Bold, 5 = F3 Courier
    // For each page p (0..N-1): pageObj = 6 + p*2, contentObj = 7 + p*2
    val out = ByteArrayOutputStream()
    val offsets = mutableListOf<Int>()

    fun writeStr(s: String) {
      out.write(s.toByteArray(StandardCharsets.ISO_8859_1))
    }

    fun startObj(id: Int) {
      offsets.add(out.size())
      writeStr("$id 0 obj\n")
    }

    writeStr("%PDF-1.4\n")
    startObj(1)
    writeStr("<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")

    val kidsRefs = (0 until pages.size).joinToString(" ") { "${6 + it * 2} 0 R" }
    startObj(2)
    writeStr("<< /Type /Pages /Kids [ $kidsRefs ] /Count ${pages.size} >>\nendobj\n")

    startObj(3)
    writeStr("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>\nendobj\n")
    startObj(4)
    writeStr("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold >>\nendobj\n")
    startObj(5)
    writeStr("<< /Type /Font /Subtype /Type1 /BaseFont /Courier >>\nendobj\n")

    pages.forEachIndexed { pageIdx, pageLines ->
      val pageObjId = 6 + pageIdx * 2
      val contentObjId = 7 + pageIdx * 2
      val stream = buildString {
        append("BT\n")
        pageLines.forEach { (py, ln) ->
          if (ln.text.isNotEmpty()) {
            append("/${ln.font} ${ln.size} Tf\n")
            append("1 0 0 1 ${42 + ln.indent} $py Tm\n")
            append("(${escapePdfString(ln.text)}) Tj\n")
          }
        }
        append("/F1 8 Tf\n")
        append("1 0 0 1 42 26 Tm\n")
        append("(OpencodeX - Copyright (c) 2026 Tamal Mitra | Page ${pageIdx + 1} of ${pages.size}) Tj\n")
        append("ET\n")
      }
      val streamBytes = stream.toByteArray(StandardCharsets.ISO_8859_1)

      startObj(pageObjId)
      writeStr(
          "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 $PDF_PAGE_WIDTH $PDF_PAGE_HEIGHT] " +
              "/Resources << /Font << /F1 3 0 R /F2 4 0 R /F3 5 0 R >> >> " +
              "/Contents $contentObjId 0 R >>\nendobj\n",
      )

      startObj(contentObjId)
      writeStr("<< /Length ${streamBytes.size} >>\nstream\n")
      out.write(streamBytes)
      writeStr("endstream\nendobj\n")
    }

    val xrefOffset = out.size()
    writeStr("xref\n0 ${offsets.size + 1}\n")
    writeStr("0000000000 65535 f \n")
    offsets.forEach { off ->
      writeStr(String.format(Locale.US, "%010d 00000 n \n", off))
    }
    writeStr("trailer\n<< /Size ${offsets.size + 1} /Root 1 0 R >>\nstartxref\n$xrefOffset\n%%EOF\n")
    return out.toByteArray()
  }

  private fun sanitizePdfAscii(s: String): String =
      buildString(s.length) {
        for (ch in s) {
          when {
            ch in ' '..'~' -> append(ch)
            ch == '•' || ch == '·' -> append('-')
            ch == '—' || ch == '–' -> append('-')
            ch == '©' -> append("(c)")
            ch == '‘' || ch == '’' -> append('\'')
            ch == '“' || ch == '”' -> append('"')
            ch == '\t' -> append("  ")
            else -> append(' ')
          }
        }
      }

  private fun escapePdfString(s: String): String =
      s.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)")

  /** Writes the exported file into `cacheDir/exports/` for immediate FileProvider sharing or SAF save. */
  fun prepareExportFile(
      context: Context,
      title: String,
      message: OpenCodeMessage.AssistantMessage,
      format: ChatExportFormat,
  ): PreparedExportFile {
    val dir = File(context.cacheDir, EXPORTS_DIR).apply { mkdirs() }
    // Keep cache tidy (retain last 12 exported files)
    dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(12)?.forEach {
      runCatching { it.delete() }
    }
    val fileName = suggestFileName(title, format)
    val bytes =
        when (format) {
          ChatExportFormat.DOCX -> buildDocxBytes(title, message)
          ChatExportFormat.MARKDOWN -> buildMarkdown(title, message).toByteArray(StandardCharsets.UTF_8)
          ChatExportFormat.PDF -> buildPdfBytes(title, message)
        }
    val target = File(dir, fileName)
    target.writeBytes(bytes)
    return PreparedExportFile(
        file = target,
        fileName = fileName,
        format = format,
        byteSize = bytes.size.toLong(),
    )
  }

  /** Copies an already-prepared export file to a user-chosen Storage Access Framework Uri. */
  fun copyExportToUri(context: Context, prepared: PreparedExportFile, destUri: Uri): Long {
    val bytes = prepared.file.readBytes()
    context.contentResolver.openOutputStream(destUri)?.use { out ->
      out.write(bytes)
      out.flush()
    } ?: error("Could not open destination file")
    return bytes.size.toLong()
  }

  /** Launches Android's native Share sheet for plain text (Share button under each reply). */
  fun sharePlainText(context: Context, subject: String, text: String) {
    val send =
        Intent(Intent.ACTION_SEND).apply {
          type = "text/plain"
          putExtra(Intent.EXTRA_SUBJECT, subject)
          putExtra(Intent.EXTRA_TEXT, text)
        }
    val chooser =
        Intent.createChooser(send, "Share response").apply {
          addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    context.startActivity(chooser)
  }

  /** Shares/opens a prepared `.docx`, `.md`, or `.pdf` file via `FileProvider`. */
  fun sharePreparedFile(context: Context, prepared: PreparedExportFile) {
    val authority = "${context.packageName}.fileprovider"
    val uri = FileProvider.getUriForFile(context, authority, prepared.file)
    val send =
        Intent(Intent.ACTION_SEND).apply {
          type = prepared.format.mimeType
          putExtra(Intent.EXTRA_STREAM, uri)
          putExtra(Intent.EXTRA_SUBJECT, prepared.fileName)
          clipData = ClipData.newRawUri(prepared.fileName, uri)
          addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    val chooserTitle =
        when (prepared.format) {
          ChatExportFormat.DOCX -> "Open in Docs or share"
          ChatExportFormat.MARKDOWN -> "Share Markdown file"
          ChatExportFormat.PDF -> "Open or share PDF"
        }
    val chooser =
        Intent.createChooser(send, chooserTitle).apply {
          addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    context.startActivity(chooser)
  }

  // ── Internal OOXML helpers ──────────────────────────────────────────────

  private fun docxRichParagraph(
      markdownLine: String,
      indentLeft: Int = 0,
      spaceAfter: Int = 120,
  ): String {
    val pPr = buildString {
      append("<w:pPr>")
      append("<w:spacing w:after=\"").append(spaceAfter).append("\"/>")
      if (indentLeft > 0) {
        append("<w:ind w:left=\"").append(indentLeft).append("\"/>")
      }
      append("</w:pPr>")
    }
    // Parse inline **bold** and `code` segments
    val tokenRegex = Regex("(\\*\\*[^*]+\\*\\*|`[^`]+`)")
    val runs = StringBuilder()
    var last = 0
    for (m in tokenRegex.findAll(markdownLine)) {
      if (m.range.first > last) {
        val plain = markdownLine.substring(last, m.range.first)
        runs.append(docxRun(plain, bold = false, italic = false, monospace = false, fontSizeHalfPt = 22, colorHex = "1F2937"))
      }
      val tok = m.value
      when {
        tok.startsWith("**") && tok.endsWith("**") && tok.length > 4 -> {
          runs.append(docxRun(tok.substring(2, tok.length - 2), bold = true, italic = false, monospace = false, fontSizeHalfPt = 22, colorHex = "111827"))
        }
        tok.startsWith("`") && tok.endsWith("`") && tok.length > 2 -> {
          runs.append(docxRun(tok.substring(1, tok.length - 1), bold = false, italic = false, monospace = true, fontSizeHalfPt = 20, colorHex = "1E3A8A"))
        }
        else -> {
          runs.append(docxRun(tok, bold = false, italic = false, monospace = false, fontSizeHalfPt = 22, colorHex = "1F2937"))
        }
      }
      last = m.range.last + 1
    }
    if (last < markdownLine.length) {
      runs.append(docxRun(markdownLine.substring(last), bold = false, italic = false, monospace = false, fontSizeHalfPt = 22, colorHex = "1F2937"))
    }
    return "<w:p>$pPr$runs</w:p>"
  }

  private fun docxParagraph(
      text: String,
      styleId: String,
      bold: Boolean,
      italic: Boolean = false,
      fontSizeHalfPt: Int = 22,
      colorHex: String = "1F2937",
      monospace: Boolean = false,
      shadedBg: String? = null,
      indentLeft: Int = 0,
      spaceBefore: Int = 0,
      spaceAfter: Int = 100,
  ): String {
    val pPr = buildString {
      append("<w:pPr>")
      append("<w:pStyle w:val=\"").append(styleId).append("\"/>")
      append("<w:spacing w:before=\"").append(spaceBefore).append("\" w:after=\"").append(spaceAfter).append("\"/>")
      if (indentLeft > 0) {
        append("<w:ind w:left=\"").append(indentLeft).append("\"/>")
      }
      if (!shadedBg.isNullOrBlank()) {
        append("<w:shd w:val=\"clear\" w:color=\"auto\" w:fill=\"").append(shadedBg).append("\"/>")
      }
      append("</w:pPr>")
    }
    val run = docxRun(text, bold, italic, monospace, fontSizeHalfPt, colorHex)
    return "<w:p>$pPr$run</w:p>"
  }

  private fun docxRun(
      text: String,
      bold: Boolean,
      italic: Boolean,
      monospace: Boolean,
      fontSizeHalfPt: Int,
      colorHex: String,
  ): String {
    val rPr = buildString {
      append("<w:rPr>")
      if (monospace) {
        append("<w:rFonts w:ascii=\"Consolas\" w:hAnsi=\"Consolas\"/>")
      }
      if (bold) append("<w:b/>")
      if (italic) append("<w:i/>")
      append("<w:color w:val=\"").append(colorHex).append("\"/>")
      append("<w:sz w:val=\"").append(fontSizeHalfPt).append("\"/>")
      append("</w:rPr>")
    }
    return "<w:r>$rPr<w:t xml:space=\"preserve\">${xmlEscape(text)}</w:t></w:r>"
  }

  fun stripInlineMarkdown(s: String): String =
      s.replace(Regex("\\[([^\\]]+)\\]\\(([^)]+)\\)"), "$1 ($2)")
          .replace(Regex("\\*\\*([^*]+)\\*\\*"), "$1")
          .replace(Regex("__([^_]+)__"), "$1")
          .replace(Regex("`([^`]+)`"), "$1")

  fun xmlEscape(s: String): String =
      buildString(s.length) {
        for (ch in s) {
          when (ch) {
            '&' -> append("&amp;")
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '"' -> append("&quot;")
            '\'' -> append("&apos;")
            else -> {
              // Strip invalid XML 1.0 control characters
              val code = ch.code
              if (code == 0x9 || code == 0xA || code == 0xD || code >= 0x20) {
                append(ch)
              }
            }
          }
        }
      }
}
