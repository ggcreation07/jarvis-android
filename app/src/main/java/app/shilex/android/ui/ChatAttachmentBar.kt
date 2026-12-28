package app.shilex.android.ui

import android.graphics.BitmapFactory
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.shilex.android.media.AttachmentKind
import app.shilex.android.media.ChatAttachment
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Clean Material paperclip vector icon (avoids adding material-icons-extended). */
val AttachClipIcon: ImageVector by lazy {
    ImageVector.Builder("AttachClip", 24.dp, 24.dp, 24f, 24f).apply {
        path(
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(21.44f, 11.05f)
            lineTo(12.25f, 20.24f)
            arcTo(6f, 6f, 0f, false, true, 3.76f, 11.75f)
            lineTo(12.95f, 2.56f)
            arcTo(4f, 4f, 0f, false, true, 18.61f, 8.22f)
            lineTo(9.41f, 17.41f)
            arcTo(2f, 2f, 0f, false, true, 6.59f, 14.59f)
            lineTo(15.07f, 6.1f)
        }
    }.build()
}

val AttachPhotoIcon: ImageVector by lazy {
    ImageVector.Builder("AttachPhoto", 24.dp, 24.dp, 24f, 24f).apply {
        path(
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(5f, 3f)
            lineTo(19f, 3f)
            arcTo(2f, 2f, 0f, false, true, 21f, 5f)
            lineTo(21f, 19f)
            arcTo(2f, 2f, 0f, false, true, 19f, 21f)
            lineTo(5f, 21f)
            arcTo(2f, 2f, 0f, false, true, 3f, 19f)
            lineTo(3f, 5f)
            arcTo(2f, 2f, 0f, false, true, 5f, 3f)
            close()
            moveTo(3f, 16f)
            lineTo(8f, 11f)
            lineTo(13f, 16f)
            lineTo(16f, 13f)
            lineTo(21f, 18f)
        }
    }.build()
}

val AttachVideoIcon: ImageVector by lazy {
    ImageVector.Builder("AttachVideo", 24.dp, 24.dp, 24f, 24f).apply {
        path(
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(3f, 7f)
            arcTo(2f, 2f, 0f, false, true, 5f, 5f)
            lineTo(14f, 5f)
            arcTo(2f, 2f, 0f, false, true, 16f, 7f)
            lineTo(16f, 17f)
            arcTo(2f, 2f, 0f, false, true, 14f, 19f)
            lineTo(5f, 19f)
            arcTo(2f, 2f, 0f, false, true, 3f, 17f)
            close()
            moveTo(16f, 10f)
            lineTo(21f, 7f)
            lineTo(21f, 17f)
            lineTo(16f, 14f)
            close()
        }
    }.build()
}

val AttachDocumentIcon: ImageVector by lazy {
    ImageVector.Builder("AttachDoc", 24.dp, 24.dp, 24f, 24f).apply {
        path(
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(14f, 2f)
            lineTo(6f, 2f)
            arcTo(2f, 2f, 0f, false, false, 4f, 4f)
            lineTo(4f, 20f)
            arcTo(2f, 2f, 0f, false, false, 6f, 22f)
            lineTo(18f, 22f)
            arcTo(2f, 2f, 0f, false, false, 20f, 20f)
            lineTo(20f, 8f)
            close()
            moveTo(14f, 2f)
            lineTo(14f, 8f)
            lineTo(20f, 8f)
            moveTo(8f, 13f)
            lineTo(16f, 13f)
            moveTo(8f, 17f)
            lineTo(13f, 17f)
        }
    }.build()
}

@Composable
fun AttachPickerMenu(
    expanded: Boolean,
    canAddMore: Boolean,
    onDismiss: () -> Unit,
    onPickPhoto: () -> Unit,
    onPickVideo: () -> Unit,
    onPickDocument: () -> Unit,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        modifier = Modifier.background(Surface),
    ) {
        DropdownMenuItem(
            text = {
                Column {
                    Text("Photo", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    Text("Show image or screenshot", style = MaterialTheme.typography.labelSmall, color = Muted)
                }
            },
            leadingIcon = { Icon(AttachPhotoIcon, contentDescription = null, tint = Accent, modifier = Modifier.size(20.dp)) },
            enabled = canAddMore,
            onClick = {
                onDismiss()
                onPickPhoto()
            },
            modifier = Modifier.testTag("attach_option_photo"),
        )
        DropdownMenuItem(
            text = {
                Column {
                    Text("Video", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    Text("Show video clip (up to 50 MB)", style = MaterialTheme.typography.labelSmall, color = Muted)
                }
            },
            leadingIcon = { Icon(AttachVideoIcon, contentDescription = null, tint = Accent, modifier = Modifier.size(20.dp)) },
            enabled = canAddMore,
            onClick = {
                onDismiss()
                onPickVideo()
            },
            modifier = Modifier.testTag("attach_option_video"),
        )
        DropdownMenuItem(
            text = {
                Column {
                    Text("Document", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    Text("PDF, DOCX, TXT, CSV, code…", style = MaterialTheme.typography.labelSmall, color = Muted)
                }
            },
            leadingIcon = { Icon(AttachDocumentIcon, contentDescription = null, tint = Accent, modifier = Modifier.size(20.dp)) },
            enabled = canAddMore,
            onClick = {
                onDismiss()
                onPickDocument()
            },
            modifier = Modifier.testTag("attach_option_document"),
        )
    }
}

@Composable
fun PendingAttachmentStrip(
    attachments: List<ChatAttachment>,
    preparingCount: Int,
    preparingDone: Int = 0,
    preparingTotal: Int = 0,
    analyzing: Boolean,
    errorText: String?,
    onRemove: (ChatAttachment) -> Unit,
    onDismissError: () -> Unit,
) {
    val importing = preparingCount > 0
    AnimatedVisibility(visible = attachments.isNotEmpty() || importing || analyzing || !errorText.isNullOrBlank()) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (importing || analyzing) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Accent.copy(alpha = 0.14f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    CircularProgressIndicator(strokeWidth = 2.dp, color = Accent, modifier = Modifier.size(16.dp))
                    Text(
                        text = when {
                            importing && preparingTotal > 1 ->
                                "Preparing $preparingDone/$preparingTotal files… Send unlocks when done"
                            importing -> "Preparing file… Send unlocks when done"
                            else -> "Sending to Gemini Live…"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            } else if (attachments.isNotEmpty()) {
                Text(
                    text = "${attachments.size} file${if (attachments.size == 1) "" else "s"} ready — tap Send",
                    style = MaterialTheme.typography.labelSmall,
                    color = Accent,
                    modifier = Modifier.padding(horizontal = 8.dp),
                )
            }
            if (!errorText.isNullOrBlank()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Warning.copy(alpha = 0.14f), RoundedCornerShape(12.dp))
                        .border(1.dp, Warning.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
                        .padding(start = 12.dp, end = 2.dp),
                ) {
                    Text(
                        text = errorText,
                        style = MaterialTheme.typography.labelSmall,
                        color = Warning,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(vertical = 8.dp),
                    )
                    IconButton(onClick = onDismissError) {
                        Icon(Icons.Filled.Close, contentDescription = "Dismiss error", tint = Warning, modifier = Modifier.size(16.dp))
                    }
                }
            }
            if (attachments.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .testTag("pending_attachment_strip"),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    attachments.forEach { item ->
                        AttachmentPreviewChip(item = item, onRemove = { onRemove(item) })
                    }
                }
            }
        }
    }
}

@Composable
private fun AttachmentPreviewChip(item: ChatAttachment, onRemove: () -> Unit) {
    val thumb by produceState<androidx.compose.ui.graphics.ImageBitmap?>(initialValue = null, item.previewPath) {
        value = withContext(Dispatchers.IO) {
            val path = item.previewPath
            if (path.isBlank() || !File(path).exists()) return@withContext null
            runCatching { BitmapFactory.decodeFile(path)?.asImageBitmap() }.getOrNull()
        }
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .widthIn(min = 112.dp, max = 230.dp)
            .height(54.dp)
            .background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(14.dp))
            .border(1.dp, Accent.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
            .padding(start = 6.dp, end = 0.dp),
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Accent.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center,
        ) {
            val bmp = thumb
            if (bmp != null) {
                Image(
                    bitmap = bmp,
                    contentDescription = item.displayName,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                if (item.kind == AttachmentKind.Video) {
                    Box(
                        modifier = Modifier
                            .size(18.dp)
                            .background(Color.Black.copy(alpha = 0.6f), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(AttachVideoIcon, contentDescription = null, tint = Color.White, modifier = Modifier.size(11.dp))
                    }
                }
            } else {
                Icon(
                    imageVector = when (item.kind) {
                        AttachmentKind.Photo -> AttachPhotoIcon
                        AttachmentKind.Video -> AttachVideoIcon
                        AttachmentKind.Document -> AttachDocumentIcon
                    },
                    contentDescription = item.kind.label,
                    tint = Accent,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.displayName,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val meta = buildList {
                add(item.kind.label)
                if (item.kind == AttachmentKind.Video && item.framePaths.isNotEmpty()) {
                    add("${item.framePaths.size} frames")
                } else if (item.kind == AttachmentKind.Document && item.framePaths.isNotEmpty()) {
                    add("${item.framePaths.size} pages")
                } else if (item.kind == AttachmentKind.Video && item.durationLabel.isNotBlank()) {
                    add(item.durationLabel)
                }
                if (item.sizeLabel.isNotBlank()) add(item.sizeLabel)
                add("Ready")
            }.joinToString(" • ")
            Text(
                text = meta,
                style = MaterialTheme.typography.labelSmall,
                color = Accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(
            onClick = onRemove,
            modifier = Modifier.testTag("remove_attachment_${item.id}"),
        ) {
            Icon(
                imageVector = Icons.Filled.Close,
                contentDescription = "Remove ${item.displayName}",
                tint = Muted,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}
