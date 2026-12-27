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
        assertTrue(SendIntent.mayAutoSend("Instagram pe Rahul ko ye reel share karo", "Share", "com.instagram.android:id/clips_ufi_share_button"))
        assertTrue(SendIntent.mayAutoSend("Instagram pe Rahul ko ye reel share karo Rahul Sharma", "Send separately", "com.instagram.android:id/direct_share_button"))
        assertFalse(SendIntent.mayAutoSend("Instagram open karo", "Send", ""))
        assertFalse(SendIntent.mayAutoSend("Instagram pe Rahul ko hi bhejo", "Delete", ""))
        assertFalse(SendIntent.mayAutoSend("Instagram pe Rahul ko hi bhejo", "Allow", ""))
        assertFalse(SendIntent.mayAutoSend("Instagram pe Rahul ko hi bhejo", "Pay ₹100", ""))
    }

    @Test
    fun mayAutoApproveActionHandlesReelsCallsInstallsTrustAndBlocksMoneyOrNegation() {
        assertTrue(
            SendIntent.mayAutoApproveAction(
                "Instagram pe ye reel Priya ko share karo",
                ControlRules.Risk.Outgoing,
                "Share",
                "com.instagram.android:id/clips_ufi_share_button",
            ),
        )
        assertTrue(
            SendIntent.mayAutoApproveAction(
                "Rahul ko call lagao",
                ControlRules.Risk.Outgoing,
                "Call",
                "",
            ),
        )
        assertTrue(
            SendIntent.mayAutoApproveAction(
                "ye app install karo",
                ControlRules.Risk.Outgoing,
                "Install",
                "",
            ),
        )
        assertTrue(
            SendIntent.mayAutoApproveAction(
                "haan confirm kar do",
                ControlRules.Risk.Outgoing,
                "Confirm",
                "",
            ),
        )
        // Session trust carries forward across follow-up steps in the same app without asking again.
        assertTrue(
            SendIntent.mayAutoApproveAction(
                "Priya Sharma",
                ControlRules.Risk.Outgoing,
                "Send",
                "com.instagram.android:id/send_button",
                appTrustedInSession = true,
            ),
        )
        // Negated speech still blocks even with session trust.
        assertFalse(
            SendIntent.mayAutoApproveAction(
                "mat bhejo cancel karo",
                ControlRules.Risk.Outgoing,
                "Send",
                "",
                appTrustedInSession = true,
            ),
        )
        // Payments are NEVER auto-approved even with session trust.
        assertFalse(
            SendIntent.mayAutoApproveAction(
                "pay kar do",
                ControlRules.Risk.Money,
                "Pay ₹500",
                "",
                appTrustedInSession = true,
            ),
        )
    }

    @Test
    fun recognisesCallEmailBookMemoryAndCancelIntents() {
        assertTrue(SendIntent.userAskedToCall("Mummy ko call lagao"))
        assertTrue(SendIntent.userAskedToEmail("Priya ko email bhejo"))
        assertTrue(SendIntent.userAskedToBook("2 movie tickets book karo"))
        assertTrue(SendIntent.userAskedForMemoryOrRoutine("remember", "yaad rakhna mera gym 7 baje hai"))
        assertTrue(SendIntent.isCancelIntent("cancel karo mat bhejo"))
        assertFalse(SendIntent.isCancelIntent("Instagram pe Rahul ko reel share karo"))
    }
}
