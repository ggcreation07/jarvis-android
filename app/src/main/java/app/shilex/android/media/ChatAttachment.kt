package app.shilex.android.media

import java.util.Locale
import java.util.UUID

enum class AttachmentKind(val label: String) {
    Photo("Photo"),
    Video("Video"),
    Document("Document"),
}

/**
 * A user-selected photo, video, or document copied into app-private storage so Jarvis
 * can analyze it via Gemini multimodal API without needing broad storage permissions.
 */
data class ChatAttachment(
    val id: String = UUID.randomUUID().toString(),
    val kind: AttachmentKind,
    val displayName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val localPath: String,
    val durationMs: Long = 0L,
    val previewPath: String = "",
    val extractedText: String = "",
    val framePaths: List<String> = emptyList(),
    val note: String = "",
) {
    val sizeLabel: String get() = formatSize(sizeBytes)
    val durationLabel: String get() = formatDuration(durationMs)

    companion object {
        const val MAX_ATTACHMENTS = 5
        const val MAX_PDF_RENDER_PAGES = 6
        const val MAX_IMAGE_BYTES = 10L * 1024L * 1024L
        const val MAX_INLINE_VIDEO_BYTES = 8L * 1024L * 1024L
        const val MAX_VIDEO_COPY_BYTES = 50L * 1024L * 1024L
        const val MAX_DOCUMENT_BYTES = 15L * 1024L * 1024L
        const val MAX_EXTRACTED_TEXT_CHARS = 60_000

        /** Send button stays locked until every selected attachment finishes preparing and no request is in flight. */
        fun isSendEnabled(
            hasText: Boolean,
            readyCount: Int,
            preparingCount: Int,
            analyzing: Boolean,
        ): Boolean = (hasText || readyCount > 0) && preparingCount <= 0 && !analyzing

        private val IMAGE_EXTS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif")
        private val VIDEO_EXTS = setOf("mp4", "mov", "mkv", "webm", "3gp", "avi", "m4v")
        private val TEXT_EXTS = setOf(
            "txt", "md", "markdown", "csv", "tsv", "json", "xml", "html", "htm", "log",
            "kt", "kts", "java", "py", "js", "ts", "tsx", "jsx", "c", "cpp", "h", "sh", "yaml", "yml", "ini", "sql",
        )

        fun extensionOf(name: String): String =
            name.substringAfterLast('.', "").trim().lowercase(Locale.ROOT)

        fun classify(mimeType: String?, displayName: String): AttachmentKind {
            val mime = mimeType?.trim()?.lowercase(Locale.ROOT).orEmpty()
            val ext = extensionOf(displayName)
            return when {
                mime.startsWith("image/") || ext in IMAGE_EXTS -> AttachmentKind.Photo
                mime.startsWith("video/") || ext in VIDEO_EXTS -> AttachmentKind.Video
                else -> AttachmentKind.Document
            }
        }

        fun isPdf(mimeType: String?, displayName: String): Boolean {
            val mime = mimeType?.trim()?.lowercase(Locale.ROOT).orEmpty()
            return mime == "application/pdf" || extensionOf(displayName) == "pdf"
        }

        fun isDocx(mimeType: String?, displayName: String): Boolean {
            val mime = mimeType?.trim()?.lowercase(Locale.ROOT).orEmpty()
            return mime == "application/vnd.openxmlformats-officedocument.wordprocessingml.document" ||
                extensionOf(displayName) == "docx"
        }

        fun isInlineTextDocument(mimeType: String?, displayName: String): Boolean {
            val mime = mimeType?.trim()?.lowercase(Locale.ROOT).orEmpty()
            val ext = extensionOf(displayName)
            return mime.startsWith("text/") ||
                mime in setOf("application/json", "application/xml", "application/javascript", "application/x-yaml", "application/csv") ||
                ext in TEXT_EXTS
        }

        fun safeFileName(raw: String, fallbackExt: String = "bin"): String {
            val base = raw.substringAfterLast('/').substringAfterLast('\\').trim()
            val cleaned = base.replace(Regex("""[^A-Za-z0-9._\-\u0900-\u097F ]"""), "_")
                .replace(Regex("""\s+"""), "_")
                .take(80)
                .trim('_', '.')
            return cleaned.ifBlank { "attachment.$fallbackExt" }
        }

        fun formatSize(bytes: Long): String {
            if (bytes < 0L) return ""
            return when {
                bytes < 1024L -> "$bytes B"
                bytes < 1024L * 1024L -> "${bytes / 1024L} KB"
                else -> String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0))
            }
        }

        fun formatDuration(durationMs: Long): String {
            if (durationMs <= 0L) return ""
            val totalSeconds = durationMs / 1000L
            val mins = totalSeconds / 60L
            val secs = totalSeconds % 60L
            return String.format(Locale.ROOT, "%d:%02d", mins, secs)
        }

        fun formatChatLabel(attachments: List<ChatAttachment>, userText: String): String {
            val header = attachments.joinToString("\n") { item ->
                val icon = when (item.kind) {
                    AttachmentKind.Photo -> "Photo"
                    AttachmentKind.Video -> "Video"
                    AttachmentKind.Document -> "Doc"
                }
                val extra = buildList {
                    if (item.kind == AttachmentKind.Video && item.durationLabel.isNotBlank()) add(item.durationLabel)
                    if (item.sizeLabel.isNotBlank()) add(item.sizeLabel)
                }.joinToString(" • ")
                if (extra.isNotBlank()) "[$icon] ${item.displayName} ($extra)" else "[$icon] ${item.displayName}"
            }
            val cleanText = userText.trim()
            return when {
                header.isBlank() -> cleanText
                cleanText.isBlank() -> header
                else -> "$header\n$cleanText"
            }
        }

        fun defaultQuestionFor(attachments: List<ChatAttachment>): String {
            val hasPhoto = attachments.any { it.kind == AttachmentKind.Photo }
            val hasVideo = attachments.any { it.kind == AttachmentKind.Video }
            val hasDoc = attachments.any { it.kind == AttachmentKind.Document }
            return when {
                hasDoc && !hasPhoto && !hasVideo -> "Summarize and explain the key points of this document clearly."
                hasVideo && !hasPhoto && !hasDoc -> "Describe what happens in this video and highlight the important details."
                hasPhoto && !hasVideo && !hasDoc -> "Look carefully at this photo and describe or explain what is shown (including any readable text)."
                else -> "Examine all attached files carefully and explain the key details clearly."
            }
        }
    }
}
