package app.shilex.android.control

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SendIntentTest {
    @Test
    fun recognisesUserSendRequestsAndRespectsNegation() {
        listOf(
            "Instagram pe Rahul ko hi bhejo",
            "send hello to Priya",
            "instagram me massage send karo",
            "reply ok I am coming",
            "DM Rahul hi",
            "Rahul ko msg bhej do",
            "मैसेज भेजो",
        ).forEach { assertTrue(it, SendIntent.userAskedToSend(it)) }

        listOf(
            "",
            "what's the weather",
            "open instagram",
            "read my notifications",
            "don't send it",
            "mat bhejo",
            "nahi bhejna",
            "cancel send",
        ).forEach { assertFalse(it, SendIntent.userAskedToSend(it)) }
    }

    @Test
    fun allowsOnlyDirectMessageSendButtonsNeverMoneyDestructiveCallsOrAllow() {
        assertTrue(SendIntent.isMessageSendButton("Send", ""))
        assertTrue(SendIntent.isMessageSendButton("Send message", ""))
        assertTrue(SendIntent.isMessageSendButton("Reply", ""))
        assertTrue(SendIntent.isMessageSendButton("भेजें", ""))
        assertTrue(SendIntent.isMessageSendButton("", "com.instagram.android:id/row_thread_composer_button_send"))
        assertTrue(SendIntent.isMessageSendButton("", "com.whatsapp:id/send"))

        listOf(
            "Pay ₹500" to "",
            "Buy now" to "",
            "Delete" to "",
            "Delete for everyone" to "",
            "Block" to "",
            "Log out" to "",
            "Call" to "",
            "Voice call" to "",
            "Book tickets" to "",
            "Allow" to "",
            "Install" to "",
            "Next" to "",
        ).forEach { (label, id) ->
            assertFalse("$label / $id", SendIntent.isMessageSendButton(label, id))
        }
    }

    @Test
    fun mayAutoSendRequiresBothUserIntentAndSendButton() {
        assertTrue(SendIntent.mayAutoSend("Instagram pe Rahul ko hi bhejo", "Send", "com.instagram.android:id/row_thread_composer_button_send"))
        assertFalse(SendIntent.mayAutoSend("Instagram open karo", "Send", ""))
        assertFalse(SendIntent.mayAutoSend("Instagram pe Rahul ko hi bhejo", "Delete", ""))
        assertFalse(SendIntent.mayAutoSend("Instagram pe Rahul ko hi bhejo", "Allow", ""))
        assertFalse(SendIntent.mayAutoSend("Instagram pe Rahul ko hi bhejo", "Pay ₹100", ""))
    }
}
