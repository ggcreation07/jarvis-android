package app.shilex.android.media

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatAttachmentTest {

    @Test
    fun classifyDetectsPhotosVideosAndDocumentsByMimeOrExtension() {
        assertEquals(AttachmentKind.Photo, ChatAttachment.classify("image/jpeg", "pic.bin"))
        assertEquals(AttachmentKind.Photo, ChatAttachment.classify("", "screenshot.PNG"))
        assertEquals(AttachmentKind.Video, ChatAttachment.classify("video/mp4", "clip.dat"))
        assertEquals(AttachmentKind.Video, ChatAttachment.classify("", "demo.mov"))
        assertEquals(AttachmentKind.Document, ChatAttachment.classify("application/pdf", "notes.pdf"))
        assertEquals(AttachmentKind.Document, ChatAttachment.classify("", "chapter1.docx"))
        assertEquals(AttachmentKind.Document, ChatAttachment.classify("text/plain", "script.txt"))
    }

    @Test
    fun documentTypeHelpersAndFormattersWorkCorrectly() {
        assertTrue(ChatAttachment.isPdf("application/pdf", "file.bin"))
        assertTrue(ChatAttachment.isPdf("", "lesson_plan.PDF"))
        assertFalse(ChatAttachment.isPdf("text/plain", "notes.txt"))

        assertTrue(ChatAttachment.isDocx("", "report.docx"))
        assertTrue(ChatAttachment.isDocx("application/vnd.openxmlformats-officedocument.wordprocessingml.document", "x"))
        assertFalse(ChatAttachment.isDocx("", "report.pdf"))

        assertTrue(ChatAttachment.isInlineTextDocument("text/csv", "data.csv"))
        assertTrue(ChatAttachment.isInlineTextDocument("", "MainActivity.kt"))
        assertFalse(ChatAttachment.isInlineTextDocument("application/pdf", "book.pdf"))

        assertEquals("512 B", ChatAttachment.formatSize(512))
        assertEquals("42 KB", ChatAttachment.formatSize(42 * 1024L))
        assertEquals("2.5 MB", ChatAttachment.formatSize((2.5 * 1024 * 1024).toLong()))
        assertEquals("0:09", ChatAttachment.formatDuration(9_000L))
        assertEquals("2:05", ChatAttachment.formatDuration(125_000L))
        assertEquals("notes_final.pdf", ChatAttachment.safeFileName("../../dir/notes final.pdf", "pdf"))
        assertEquals("attachment.jpg", ChatAttachment.safeFileName("///", "jpg"))
    }

    @Test
    fun chatLabelAndDefaultQuestionAdaptToAttachedTypes() {
        val photo = ChatAttachment(
            kind = AttachmentKind.Photo,
            displayName = "board.jpg",
            mimeType = "image/jpeg",
            sizeBytes = 200 * 1024L,
            localPath = "",
        )
        val video = ChatAttachment(
            kind = AttachmentKind.Video,
            displayName = "experiment.mp4",
            mimeType = "video/mp4",
            sizeBytes = 3 * 1024 * 1024L,
            localPath = "",
            durationMs = 18_000L,
        )
        val doc = ChatAttachment(
            kind = AttachmentKind.Document,
            displayName = "kaal_lesson.pdf",
            mimeType = "application/pdf",
            sizeBytes = 120 * 1024L,
            localPath = "",
        )

        val label = ChatAttachment.formatChatLabel(listOf(photo, video), "Isme kya dikh raha hai?")
        assertTrue(label.contains("[Photo] board.jpg (200 KB)"))
        assertTrue(label.contains("[Video] experiment.mp4 (0:18 • 3.0 MB)"))
        assertTrue(label.endsWith("Isme kya dikh raha hai?"))

        assertTrue(ChatAttachment.defaultQuestionFor(listOf(photo)).contains("photo"))
        assertTrue(ChatAttachment.defaultQuestionFor(listOf(video)).contains("video"))
        assertTrue(ChatAttachment.defaultQuestionFor(listOf(doc)).contains("document"))
    }

    @Test
    fun extractDocxTextReadsParagraphsAndDecodesXmlEntities() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:body>
                <w:p><w:r><w:t>Hello &amp; Welcome</w:t></w:r></w:p>
                <w:p><w:r><w:t>Class 4 </w:t></w:r><w:r><w:t>Marathi &lt;Kaal&gt;</w:t></w:r></w:p>
              </w:body>
            </w:document>
        """.trimIndent()
        val zipBytes = ByteArrayOutputStream().use { bos ->
            ZipOutputStream(bos).use { zos ->
                zos.putNextEntry(ZipEntry("word/document.xml"))
                zos.write(xml.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
            bos.toByteArray()
        }

        val extracted = ChatAttachmentProcessor.extractDocxText(ByteArrayInputStream(zipBytes))
        assertEquals("Hello & Welcome\nClass 4 Marathi <Kaal>", extracted)
    }

    @Test
    fun buildRequestBodyEncodesPhotoPdfTextAndVideoFramesCorrectly() {
        val imgFile = File.createTempFile("chat_test_img_", ".jpg").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val pdfFile = File.createTempFile("chat_test_doc_", ".pdf").apply { writeBytes(byteArrayOf(5, 6, 7)) }
        val frameFile = File.createTempFile("chat_test_frame_", ".jpg").apply { writeBytes(byteArrayOf(8, 9, 10)) }
        try {
            val attachments = listOf(
                ChatAttachment(
                    kind = AttachmentKind.Photo,
                    displayName = "diagram.jpg",
                    mimeType = "image/jpeg",
                    sizeBytes = 4L,
                    localPath = imgFile.absolutePath,
                ),
                ChatAttachment(
                    kind = AttachmentKind.Video,
                    displayName = "big_clip.mp4",
                    mimeType = "video/mp4",
                    sizeBytes = 12_000_000L,
                    localPath = "",
                    durationMs = 45_000L,
                    framePaths = listOf(frameFile.absolutePath),
                ),
                ChatAttachment(
                    kind = AttachmentKind.Document,
                    displayName = "syllabus.pdf",
                    mimeType = "application/pdf",
                    sizeBytes = 3L,
                    localPath = pdfFile.absolutePath,
                ),
                ChatAttachment(
                    kind = AttachmentKind.Document,
                    displayName = "notes.txt",
                    mimeType = "text/plain",
                    sizeBytes = 20L,
                    localPath = "",
                    extractedText = "Water cycle: evaporation, condensation, precipitation.",
                ),
            )

            val body = ChatAttachmentAnalyzer.buildRequestBody(
                attachments = attachments,
                userQuestion = "Explain these files briefly",
                assistantName = "JARVIS",
                replyLanguage = "Auto",
            )
            val parts = body.getJSONArray("contents").getJSONObject(0).getJSONArray("parts")
            val mimes = mutableListOf<String>()
            val texts = StringBuilder()
            for (i in 0 until parts.length()) {
                val p = parts.getJSONObject(i)
                if (p.has("inline_data")) {
                    mimes += p.getJSONObject("inline_data").getString("mime_type")
                }
                if (p.has("text")) {
                    texts.append(p.getString("text")).append('\n')
                }
            }
            assertEquals(listOf("image/jpeg", "image/jpeg", "application/pdf"), mimes)
            assertTrue(texts.toString().contains("Explain these files briefly"))
            assertTrue(texts.toString().contains("Frame 1:"))
            assertTrue(texts.toString().contains("Water cycle: evaporation"))
        } finally {
            imgFile.delete()
            pdfFile.delete()
            frameFile.delete()
        }
    }

    @Test
    fun extractResponseTextParsesGeminiCandidatesAndHandlesEmptyPayloads() {
        val valid = """
            {
              "candidates": [
                {
                  "content": {
                    "parts": [
                      { "text": "Ye ek clean blackboard diagram hai." },
                      { "text": "Isme teen kaal dikhaye gaye hain." }
                    ]
                  }
                }
              ]
            }
        """.trimIndent()
        assertEquals(
            "Ye ek clean blackboard diagram hai.\nIsme teen kaal dikhaye gaye hain.",
            ChatAttachmentAnalyzer.extractResponseText(valid),
        )
        assertNull(ChatAttachmentAnalyzer.extractResponseText("""{"candidates":[]}"""))
        assertNull(ChatAttachmentAnalyzer.extractResponseText("not json"))
    }
}
