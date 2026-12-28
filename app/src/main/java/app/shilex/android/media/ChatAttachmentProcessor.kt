package app.shilex.android.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import app.shilex.android.Diag
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.UUID
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Copies picked photos, videos, and documents from Android Photo Picker / SAF URIs into
 * app-private cache storage, prepares compact JPEG thumbnails/keyframes, and extracts readable
 * text from text/code/DOCX documents without requesting any storage permissions.
 */
object ChatAttachmentProcessor {
    private const val DIR_NAME = "chat_attachments"
    private const val MAX_IMAGE_SIDE = 1280
    private const val MAX_PDF_SIDE = 1024
    private const val MAX_THUMB_SIDE = 360
    private const val MAX_VIDEO_FRAMES = 6
    private const val MAX_SAVED_FILES = 60

    suspend fun importUri(context: Context, uri: Uri): Result<ChatAttachment> = withContext(Dispatchers.IO) {
        runCatching {
            val resolver = context.contentResolver
            val (rawName, reportedSize) = queryMeta(resolver, uri)
            val mimeType = resolver.getType(uri).orEmpty().ifBlank { guessMimeFromName(rawName) }
            val kind = ChatAttachment.classify(mimeType, rawName)
            val safeName = ChatAttachment.safeFileName(rawName, defaultExt(kind))

            val dir = File(context.cacheDir, DIR_NAME).apply { mkdirs() }
            pruneOldFiles(dir)

            val id = UUID.randomUUID().toString()
            when (kind) {
                AttachmentKind.Photo -> importPhoto(resolver, uri, dir, id, safeName, mimeType)
                AttachmentKind.Video -> importVideo(resolver, uri, dir, id, safeName, mimeType, reportedSize)
                AttachmentKind.Document -> importDocument(resolver, uri, dir, id, safeName, mimeType, reportedSize)
            }
        }.onFailure {
            Diag.w("chat-attach: import failed ${it.javaClass.simpleName}: ${it.message}")
        }
    }

    /** Deletes temporary local files associated with an attachment when user removes it. */
    fun removeLocalFiles(attachment: ChatAttachment) {
        runCatching {
            if (attachment.localPath.isNotBlank()) File(attachment.localPath).delete()
            if (attachment.previewPath.isNotBlank() && attachment.previewPath != attachment.localPath) {
                File(attachment.previewPath).delete()
            }
            attachment.framePaths.forEach { path ->
                if (path.isNotBlank()) File(path).delete()
            }
        }
    }

    /** Pure helper extracting readable paragraphs from a `.docx` ZIP input stream (unit-testable). */
    fun extractDocxText(zipStream: InputStream, maxChars: Int = ChatAttachment.MAX_EXTRACTED_TEXT_CHARS): String {
        val xmlBytes = ZipInputStream(zipStream).use { zis ->
            var entry = zis.nextEntry
            var found: ByteArray? = null
            while (entry != null) {
                if (entry.name == "word/document.xml") {
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(4096)
                    var read: Int
                    var total = 0
                    while (zis.read(buf).also { read = it } != -1 && total < 2_000_000) {
                        out.write(buf, 0, read)
                        total += read
                    }
                    found = out.toByteArray()
                    break
                }
                entry = zis.nextEntry
            }
            found
        } ?: return ""

        // Pure lightweight XML text extraction (works identically on Android & JVM unit tests).
        return extractWordXmlParagraphs(xmlBytes.toString(Charsets.UTF_8), maxChars)
    }

    /** Extracts paragraph text from OOXML `word/document.xml` without external libraries. */
    fun extractWordXmlParagraphs(xml: String, maxChars: Int = ChatAttachment.MAX_EXTRACTED_TEXT_CHARS): String {
        val sb = StringBuilder()
        val paragraphRegex = Regex("""<w:p\b[^>]*>(.*?)</w:p>""", setOf(RegexOption.DOT_MATCHES_ALL))
        val textRunRegex = Regex("""<w:t\b[^>]*>(.*?)</w:t>""", setOf(RegexOption.DOT_MATCHES_ALL))
        for (pMatch in paragraphRegex.findAll(xml)) {
            if (sb.length >= maxChars) break
            val runs = textRunRegex.findAll(pMatch.groupValues[1])
                .joinToString("") { decodeXmlEntities(it.groupValues[1]) }
                .trim()
            if (runs.isNotEmpty()) {
                if (sb.isNotEmpty()) sb.append('\n')
                sb.append(runs)
            }
        }
        return sb.toString().take(maxChars).trim()
    }

    private fun decodeXmlEntities(raw: String): String = raw
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")

    private fun importPhoto(
        resolver: android.content.ContentResolver,
        uri: Uri,
        dir: File,
        id: String,
        safeName: String,
        mimeType: String,
    ): ChatAttachment {
        val rawFile = File(dir, "${id}_raw_${safeName}")
        val copied = copyStreamWithLimit(resolver, uri, rawFile, ChatAttachment.MAX_IMAGE_BYTES)
        if (copied <= 0L) {
            rawFile.delete()
            error("Could not read this photo.")
        }
        val jpegFile = File(dir, "${id}.jpg")
        val decoded = decodeScaledBitmap(rawFile, MAX_IMAGE_SIDE)
            ?: run {
                rawFile.delete()
                error("Could not decode this photo.")
            }
        val oriented = rotateIfNeeded(decoded, rawFile)
        FileOutputStream(jpegFile).use { out ->
            oriented.compress(Bitmap.CompressFormat.JPEG, 82, out)
        }
        if (oriented !== decoded) decoded.recycle()
        oriented.recycle()
        rawFile.delete()

        return ChatAttachment(
            id = id,
            kind = AttachmentKind.Photo,
            displayName = safeName,
            mimeType = "image/jpeg",
            sizeBytes = jpegFile.length(),
            localPath = jpegFile.absolutePath,
            previewPath = jpegFile.absolutePath,
            note = if (mimeType.isNotBlank() && mimeType != "image/jpeg") "Converted from $mimeType" else "",
        )
    }

    private fun importVideo(
        resolver: android.content.ContentResolver,
        uri: Uri,
        dir: File,
        id: String,
        safeName: String,
        mimeType: String,
        reportedSize: Long,
    ): ChatAttachment {
        if (reportedSize > ChatAttachment.MAX_VIDEO_COPY_BYTES) {
            error("Video is too large (${ChatAttachment.formatSize(reportedSize)}). Please choose a video under 50 MB.")
        }
        val ext = ChatAttachment.extensionOf(safeName).ifBlank { "mp4" }
        val videoFile = File(dir, "${id}_$safeName")
        val copied = copyStreamWithLimit(resolver, uri, videoFile, ChatAttachment.MAX_VIDEO_COPY_BYTES)
        if (copied <= 0L) {
            videoFile.delete()
            error("Could not read this video.")
        }

        val retriever = MediaMetadataRetriever()
        var durationMs = 0L
        val framePaths = mutableListOf<String>()
        var previewPath = ""
        try {
            retriever.setDataSource(videoFile.absolutePath)
            durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val frameCount = when {
                durationMs in 1..8_000L -> 4
                durationMs > 0L -> MAX_VIDEO_FRAMES
                else -> 1
            }
            for (i in 0 until frameCount) {
                val fraction = if (frameCount == 1) 0.1 else (i + 0.5) / frameCount
                val timeUs = (durationMs * 1000L * fraction).toLong().coerceAtLeast(0L)
                val frame = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: continue
                val scaled = scaleBitmap(frame, 864)
                val fOut = File(dir, "${id}_frame_${i}.jpg")
                FileOutputStream(fOut).use { out ->
                    scaled.compress(Bitmap.CompressFormat.JPEG, 78, out)
                }
                if (scaled !== frame) frame.recycle()
                scaled.recycle()
                if (previewPath.isEmpty()) previewPath = fOut.absolutePath
                framePaths += fOut.absolutePath
            }
        } catch (e: Throwable) {
            Diag.w("chat-attach: video metadata error ${e.javaClass.simpleName}")
        } finally {
            runCatching { retriever.release() }
        }

        val note = if (framePaths.isNotEmpty()) {
            "Prepared ${framePaths.size} frame(s) for Gemini Live (visual frames only; audio not included)."
        } else {
            "Could not extract video frames on this device."
        }
        val cleanMime = mimeType.ifBlank { "video/$ext" }.let { if (it.startsWith("video/")) it else "video/mp4" }
        return ChatAttachment(
            id = id,
            kind = AttachmentKind.Video,
            displayName = safeName,
            mimeType = cleanMime,
            sizeBytes = copied,
            localPath = videoFile.absolutePath,
            durationMs = durationMs,
            previewPath = previewPath,
            framePaths = framePaths,
            note = note,
        )
    }

    private fun importDocument(
        resolver: android.content.ContentResolver,
        uri: Uri,
        dir: File,
        id: String,
        safeName: String,
        mimeType: String,
        reportedSize: Long,
    ): ChatAttachment {
        if (reportedSize > ChatAttachment.MAX_DOCUMENT_BYTES) {
            error("Document is too large (${ChatAttachment.formatSize(reportedSize)}). Please choose a file under 15 MB.")
        }
        val docFile = File(dir, "${id}_$safeName")
        val copied = copyStreamWithLimit(resolver, uri, docFile, ChatAttachment.MAX_DOCUMENT_BYTES)
        if (copied <= 0L) {
            docFile.delete()
            error("Could not read this document.")
        }

        val resolvedMime = when {
            ChatAttachment.isPdf(mimeType, safeName) -> "application/pdf"
            mimeType.isNotBlank() -> mimeType
            else -> guessMimeFromName(safeName).ifBlank { "application/octet-stream" }
        }
        val isPdfFile = ChatAttachment.isPdf(resolvedMime, safeName)
        val pdfPagePaths = if (isPdfFile) renderPdfPages(docFile, dir, id) else emptyList()
        val extractedText = when {
            ChatAttachment.isInlineTextDocument(resolvedMime, safeName) ->
                runCatching { docFile.readText(Charsets.UTF_8).take(ChatAttachment.MAX_EXTRACTED_TEXT_CHARS) }.getOrDefault("")
            ChatAttachment.isDocx(resolvedMime, safeName) ->
                runCatching { docFile.inputStream().use { extractDocxText(it) } }.getOrDefault("")
            else -> ""
        }
        val note = when {
            isPdfFile && pdfPagePaths.isNotEmpty() -> "Rendered ${pdfPagePaths.size} page image(s) for Gemini Live"
            isPdfFile -> "Could not render PDF pages on device."
            extractedText.isNotBlank() -> "${extractedText.length} chars extracted"
            else -> "Binary format ($resolvedMime); limited direct text extraction."
        }
        return ChatAttachment(
            id = id,
            kind = AttachmentKind.Document,
            displayName = safeName,
            mimeType = resolvedMime,
            sizeBytes = copied,
            localPath = docFile.absolutePath,
            previewPath = pdfPagePaths.firstOrNull().orEmpty(),
            extractedText = extractedText,
            framePaths = pdfPagePaths,
            note = note,
        )
    }

    /** Renders up to [ChatAttachment.MAX_PDF_RENDER_PAGES] PDF pages as white-background JPEGs for Gemini Live vision. */
    private fun renderPdfPages(pdfFile: File, dir: File, id: String): List<String> {
        val outPaths = mutableListOf<String>()
        var pfd: ParcelFileDescriptor? = null
        var renderer: PdfRenderer? = null
        try {
            pfd = ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY)
            renderer = PdfRenderer(pfd)
            val count = minOf(renderer.pageCount, ChatAttachment.MAX_PDF_RENDER_PAGES)
            for (i in 0 until count) {
                renderer.openPage(i).use { page ->
                    val scale = (MAX_PDF_SIDE.toFloat() / maxOf(page.width, page.height).coerceAtLeast(1))
                        .coerceIn(0.5f, 2.5f)
                    val w = (page.width * scale).toInt().coerceAtLeast(1)
                    val h = (page.height * scale).toInt().coerceAtLeast(1)
                    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    Canvas(bmp).drawColor(Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    val outFile = File(dir, "${id}_pdf_page_${i + 1}.jpg")
                    FileOutputStream(outFile).use { out ->
                        bmp.compress(Bitmap.CompressFormat.JPEG, 82, out)
                    }
                    bmp.recycle()
                    outPaths += outFile.absolutePath
                }
            }
        } catch (e: Throwable) {
            Diag.w("chat-attach: pdf render failed ${e.javaClass.simpleName}: ${e.message}")
        } finally {
            runCatching { renderer?.close() }
            runCatching { pfd?.close() }
        }
        return outPaths
    }

    private fun queryMeta(resolver: android.content.ContentResolver, uri: Uri): Pair<String, Long> {
        var name = uri.lastPathSegment.orEmpty().substringAfterLast('/')
        var size = -1L
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0 && !c.isNull(nameIdx)) name = c.getString(nameIdx)
                    if (sizeIdx >= 0 && !c.isNull(sizeIdx)) size = c.getLong(sizeIdx)
                }
            }
        }
        return name to size
    }

    private fun copyStreamWithLimit(
        resolver: android.content.ContentResolver,
        uri: Uri,
        dest: File,
        maxBytes: Long,
    ): Long {
        var total = 0L
        resolver.openInputStream(uri)?.use { input ->
            FileOutputStream(dest).use { output ->
                val buf = ByteArray(16 * 1024)
                var read: Int
                while (input.read(buf).also { read = it } != -1) {
                    total += read
                    if (total > maxBytes) {
                        dest.delete()
                        error("File exceeds the ${ChatAttachment.formatSize(maxBytes)} limit.")
                    }
                    output.write(buf, 0, read)
                }
            }
        } ?: error("Cannot open selected file.")
        return total
    }

    private fun decodeScaledBitmap(file: File, maxSide: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > maxSide * 2 || bounds.outHeight / sample > maxSide * 2) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val raw = BitmapFactory.decodeFile(file.absolutePath, opts) ?: return null
        return scaleBitmap(raw, maxSide).also { if (it !== raw) raw.recycle() }
    }

    private fun scaleBitmap(src: Bitmap, maxSide: Int): Bitmap {
        val longest = maxOf(src.width, src.height)
        if (longest <= maxSide) return src
        val ratio = maxSide.toFloat() / longest.toFloat()
        val w = (src.width * ratio).toInt().coerceAtLeast(1)
        val h = (src.height * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(src, w, h, true)
    }

    private fun rotateIfNeeded(bitmap: Bitmap, file: File): Bitmap {
        val degrees = runCatching {
            when (ExifInterface(file.absolutePath).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
        }.getOrDefault(0f)
        if (degrees == 0f) return bitmap
        val matrix = Matrix().apply { postRotate(degrees) }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    private fun defaultExt(kind: AttachmentKind): String = when (kind) {
        AttachmentKind.Photo -> "jpg"
        AttachmentKind.Video -> "mp4"
        AttachmentKind.Document -> "bin"
    }

    private fun guessMimeFromName(name: String): String = when (ChatAttachment.extensionOf(name)) {
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "webp" -> "image/webp"
        "mp4", "m4v" -> "video/mp4"
        "mov" -> "video/quicktime"
        "webm" -> "video/webm"
        "pdf" -> "application/pdf"
        "txt", "md", "log" -> "text/plain"
        "csv" -> "text/csv"
        "json" -> "application/json"
        "xml" -> "application/xml"
        "html", "htm" -> "text/html"
        "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        else -> ""
    }

    private fun pruneOldFiles(dir: File) {
        val files = dir.listFiles()?.sortedByDescending { it.lastModified() } ?: return
        files.drop(MAX_SAVED_FILES).forEach { runCatching { it.delete() } }
    }
}
