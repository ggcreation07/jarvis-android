package app.shilex.android.tools

import app.shilex.android.control.ControlService
import app.shilex.android.control.ScreenElement
import app.shilex.android.task.TaskTracker
import kotlinx.coroutines.delay

/**
 * Was a message really sent? Only what the screen shows counts: the text sits in the chat
 * and no longer in the typing box. Opening the chat with the text typed in is not "sent".
 */
object SendCheck {
    fun sent(elements: List<ScreenElement>, message: String): Boolean {
        val head = key(message)
        if (head.isEmpty()) return false
        val stillTyped = hasTypedMessage(elements, message)
        val inChat = elements.any { it.role != "field" && head in key(it.label) }
        return inChat && !stillTyped
    }

    fun hasTypedMessage(elements: List<ScreenElement>, message: String): Boolean {
        val head = key(message)
        if (head.isEmpty()) return false
        return elements.any { it.role == "field" && head in key(it.value) }
    }

    private fun key(text: String) = text.lowercase().filter { it.isLetterOrDigit() }.take(40)

    /**
     * Watches WhatsApp or WhatsApp Business after it opens; when Phone control (Accessibility)
     * is active and the typed message appears in the input box, automatically taps Send and
     * verifies it appeared in the chat.
     */
    suspend fun watchWhatsApp(
        message: String,
        targetPackage: String? = null,
        timeoutMs: Long = 90_000L,
    ): String? {
        val service = ControlService.instance ?: return null
        val allowedPackages = if (targetPackage != null) setOf(targetPackage) else WHATSAPP
        var autoTapped = false
        val autoDeadline = System.currentTimeMillis() + AUTO_SEND_WAIT_MS
        val until = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < until) {
            delay(if (!autoTapped) AUTO_POLL_MS else FOLLOW_POLL_MS)
            val snap = service.snapshot() ?: continue
            if (snap.packageName !in allowedPackages) continue
            if (sent(snap.elements, message)) {
                TaskTracker.verified(true, "Sent: the message now shows in the chat.")
                return "The message was sent in WhatsApp."
            }
            if (!autoTapped && !service.overlay.stopped && System.currentTimeMillis() < autoDeadline && hasTypedMessage(snap.elements, message)) {
                val sendNode = service.findFirst { n ->
                    val pkg = n.packageName?.toString().orEmpty()
                    val id = n.viewIdResourceName.orEmpty()
                    val desc = (n.contentDescription ?: n.text)?.toString()?.trim().orEmpty()
                    pkg in allowedPackages && n.isVisibleToUser && (
                        id.endsWith(":id/send") ||
                            desc.equals("Send", ignoreCase = true) ||
                            desc.equals("भेजें", ignoreCase = true)
                        )
                }
                if (sendNode != null && service.autoSendWhatsAppClick(sendNode)) {
                    autoTapped = true
                    repeat(6) {
                        delay(VERIFY_POLL_MS)
                        val afterSnap = service.snapshot()
                        if (afterSnap != null && sent(afterSnap.elements, message)) {
                            TaskTracker.verified(true, "Sent automatically in WhatsApp.")
                            return "The message was sent automatically in WhatsApp."
                        }
                    }
                }
            }
        }
        TaskTracker.verified(false, "Not seen as sent. If you still want it, tap Send in WhatsApp.")
        return "The message was not seen as sent. Don't tell the user it was sent."
    }

    private const val AUTO_SEND_WAIT_MS = 10_000L
    private const val AUTO_POLL_MS = 160L
    private const val VERIFY_POLL_MS = 180L
    private const val FOLLOW_POLL_MS = 600L
    private val WHATSAPP = setOf("com.whatsapp", "com.whatsapp.w4b")
}
