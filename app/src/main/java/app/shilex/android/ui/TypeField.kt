package app.shilex.android.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import app.shilex.android.Branding
import app.shilex.android.assistant.VoiceSession
import app.shilex.android.local.LocalTurn
import app.shilex.android.media.ChatAttachment
import app.shilex.android.media.ChatAttachmentProcessor
import kotlinx.coroutines.launch

/**
 * Shared "Type to JARVIS" chat box (used on Home, full-screen anime stage, and Assist overlay).
 * Supports text-only commands/chat as well as zero-permission multi-file uploads of photos,
 * videos (sampled frames), and documents (rendered PDF pages, DOCX, TXT, CSV, code) sent
 * through Gemini Live. The Send button stays locked until EVERY attached file finishes preparing.
 */
@Composable
fun TypeField(modifier: Modifier = Modifier, assistantName: String = Branding.ASSISTANT_NAME) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val session = remember(context) { VoiceSession.get(context) }
    val sessionState by session.state.collectAsState()

    var text by rememberSaveable { mutableStateOf("") }
    var menuOpen by remember { mutableStateOf(false) }
    var preparingCount by remember { mutableIntStateOf(0) }
    var preparingTotal by remember { mutableIntStateOf(0) }
    var preparingDone by remember { mutableIntStateOf(0) }
    var localError by remember { mutableStateOf<String?>(null) }
    val pending = remember { mutableStateListOf<ChatAttachment>() }

    fun handlePickedUris(uris: List<android.net.Uri>) {
        if (uris.isEmpty()) return
        val remaining = (ChatAttachment.MAX_ATTACHMENTS - pending.size - preparingCount).coerceAtLeast(0)
        if (remaining <= 0) {
            localError = "You can attach up to ${ChatAttachment.MAX_ATTACHMENTS} files at once."
            return
        }
        val batch = uris.take(remaining)
        if (uris.size > remaining) {
            localError = "Only ${ChatAttachment.MAX_ATTACHMENTS} files allowed at once; added first ${batch.size}."
        } else {
            localError = null
        }
        session.clearAttachmentError()

        if (preparingCount == 0) {
            preparingDone = 0
            preparingTotal = batch.size
        } else {
            preparingTotal += batch.size
        }
        preparingCount += batch.size

        scope.launch {
            for (uri in batch) {
                ChatAttachmentProcessor.importUri(context, uri).fold(
                    onSuccess = { item -> pending += item },
                    onFailure = { err -> localError = err.message ?: "Could not load the selected file." },
                )
                preparingDone += 1
                preparingCount = (preparingCount - 1).coerceAtLeast(0)
            }
            if (preparingCount == 0) {
                preparingTotal = 0
                preparingDone = 0
            }
        }
    }

    val photoPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(maxItems = ChatAttachment.MAX_ATTACHMENTS),
    ) { uris -> handlePickedUris(uris) }
    val videoPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { uri -> if (uri != null) handlePickedUris(listOf(uri)) }
    val documentPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris -> handlePickedUris(uris) }

    val canSend = ChatAttachment.isSendEnabled(
        hasText = text.isNotBlank(),
        readyCount = pending.size,
        preparingCount = preparingCount,
        analyzing = sessionState.attachmentBusy,
    )

    val send = {
        if (canSend) {
            val typed = text.trim()
            if (pending.isNotEmpty()) {
                val batch = pending.toList()
                pending.clear()
                text = ""
                localError = null
                session.sendAttachments(batch, typed)
            } else if (typed.isNotEmpty()) {
                localError = null
                LocalTurn.get(context).typed(typed)
                text = ""
            }
        }
    }

    val shownError = localError ?: sessionState.attachmentError
    val showSendButton = text.isNotBlank() || pending.isNotEmpty() || preparingCount > 0 || sessionState.attachmentBusy

    Column(modifier = modifier) {
        PendingAttachmentStrip(
            attachments = pending,
            preparingCount = preparingCount,
            preparingDone = preparingDone,
            preparingTotal = preparingTotal,
            analyzing = sessionState.attachmentBusy,
            errorText = shownError,
            onRemove = { item ->
                pending.remove(item)
                ChatAttachmentProcessor.removeLocalFiles(item)
            },
            onDismissError = {
                localError = null
                session.clearAttachmentError()
            },
        )
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            placeholder = {
                Text(
                    when {
                        preparingCount > 0 -> "Uploading files… please wait"
                        pending.isNotEmpty() -> "Ask about ${if (pending.size == 1) "this file" else "these files"}…"
                        else -> "Type to $assistantName…"
                    },
                )
            },
            singleLine = true,
            shape = RoundedCornerShape(24.dp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { if (canSend) send() }),
            leadingIcon = {
                Box {
                    IconButton(
                        onClick = { menuOpen = true },
                        modifier = Modifier.testTag("attach_media_button"),
                    ) {
                        Icon(
                            imageVector = AttachClipIcon,
                            contentDescription = "Attach photo, video, or document",
                            tint = if (pending.isNotEmpty() || preparingCount > 0) Accent else Muted,
                            modifier = Modifier.size(21.dp),
                        )
                    }
                    AttachPickerMenu(
                        expanded = menuOpen,
                        canAddMore = pending.size + preparingCount < ChatAttachment.MAX_ATTACHMENTS,
                        onDismiss = { menuOpen = false },
                        onPickPhoto = {
                            photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        },
                        onPickVideo = {
                            videoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
                        },
                        onPickDocument = {
                            documentPicker.launch(
                                arrayOf(
                                    "application/pdf",
                                    "text/*",
                                    "application/json",
                                    "application/xml",
                                    "application/msword",
                                    "application/vnd.openxmlformats-officedocument.*",
                                    "application/rtf",
                                    "*/*",
                                ),
                            )
                        },
                    )
                }
            },
            trailingIcon = {
                if (showSendButton) {
                    IconButton(
                        enabled = canSend,
                        onClick = send,
                        modifier = Modifier.testTag("send_chat_button"),
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.Send,
                            contentDescription = if (canSend) "Send" else "Waiting for attachments to finish preparing",
                            tint = if (canSend) Accent else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f),
                        )
                    }
                }
            },
            modifier = Modifier.fillMaxWidth().testTag("type_chat_input"),
        )
    }
}
