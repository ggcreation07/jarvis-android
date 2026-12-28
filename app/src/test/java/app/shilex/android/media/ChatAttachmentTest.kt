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

    @Test
    fun geminiLivePayloadAndSendGatingWorkProperly() {
        val models = ChatAttachmentAnalyzer.liveModelCandidates()
        assertTrue(models.isNotEmpty())
        assertTrue(models.all { it.contains("live", ignoreCase = true) })
        assertFalse(models.contains("gemini-2.0-flash"))
        assertFalse(models.contains("gemini-2.5-flash"))
        assertFalse(models.contains("gemini-flash-latest"))

        // Send stays locked while any file is preparing or while analyzing.
        assertFalse(ChatAttachment.isSendEnabled(hasText = false, readyCount = 0, preparingCount = 0, analyzing = false))
        assertFalse(ChatAttachment.isSendEnabled(hasText = true, readyCount = 1, preparingCount = 1, analyzing = false))
        assertFalse(ChatAttachment.isSendEnabled(hasText = false, readyCount = 2, preparingCount = 1, analyzing = false))
        assertFalse(ChatAttachment.isSendEnabled(hasText = true, readyCount = 2, preparingCount = 0, analyzing = true))
        assertTrue(ChatAttachment.isSendEnabled(hasText = false, readyCount = 2, preparingCount = 0, analyzing = false))
        assertTrue(ChatAttachment.isSendEnabled(hasText = true, readyCount = 0, preparingCount = 0, analyzing = false))

        val photo = File.createTempFile("live_photo_", ".jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val videoFrame = File.createTempFile("live_vid_", ".jpg").apply { writeBytes(byteArrayOf(4, 5, 6)) }
        val pdfPage = File.createTempFile("live_pdf_", ".jpg").apply { writeBytes(byteArrayOf(7, 8, 9)) }
        try {
            val (liveJson, _, rawFrames) = ChatAttachmentAnalyzer.buildLivePayload(
                attachments = listOf(
                    ChatAttachment(
                        kind = AttachmentKind.Photo,
                        displayName = "page1.jpg",
                        mimeType = "image/jpeg",
                        sizeBytes = 3,
                        localPath = photo.absolutePath,
                    ),
                    ChatAttachment(
                        kind = AttachmentKind.Video,
                        displayName = "clip.mp4",
                        mimeType = "video/mp4",
                        sizeBytes = 1000,
                        localPath = videoFrame.absolutePath,
                        framePaths = listOf(videoFrame.absolutePath),
                    ),
                    ChatAttachment(
                        kind = AttachmentKind.Document,
                        displayName = "lesson.pdf",
                        mimeType = "application/pdf",
                        sizeBytes = 2000,
                        localPath = pdfPage.absolutePath,
                        framePaths = listOf(pdfPage.absolutePath),
                    ),
                    ChatAttachment(
                        kind = AttachmentKind.Document,
                        displayName = "notes.txt",
                        mimeType = "text/plain",
                        sizeBytes = 120,
                        localPath = "",
                        extractedText = "Unit Four Read a Book",
                    ),
                ),
                userQuestion = "Explain all files",
                assistantName = "JARVIS",
                replyLanguage = "Auto",
            )
            val parts = org.json.JSONObject(liveJson)
                .getJSONObject("clientContent")
                .getJSONArray("turns")
                .getJSONObject(0)
                .getJSONArray("parts")
            val mimes = mutableListOf<String>()
            val combinedText = StringBuilder()
            for (i in 0 until parts.length()) {
                val p = parts.getJSONObject(i)
                if (p.has("inlineData")) mimes += p.getJSONObject("inlineData").getString("mimeType")
                if (p.has("text")) combinedText.append(p.getString("text")).append('\n')
            }
            // Gemini Live gets ONLY image/jpeg frames for photos, video frames, and rendered PDF pages (never raw application/pdf).
            assertEquals(listOf("image/jpeg", "image/jpeg", "image/jpeg"), mimes)
            assertEquals(3, rawFrames.size)
            assertTrue(combinedText.toString().contains("Video frame 1:"))
            assertTrue(combinedText.toString().contains("PDF Page 1:"))
            assertTrue(combinedText.toString().contains("Unit Four Read a Book"))
        } finally {
            photo.delete()
            videoFrame.delete()
            pdfPage.delete()
        }
    }
}
