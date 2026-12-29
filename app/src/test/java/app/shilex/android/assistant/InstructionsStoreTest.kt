package app.shilex.android.assistant

import app.shilex.android.control.ScreenElement
import app.shilex.android.control.ScreenText
import java.time.ZonedDateTime
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InstructionsStoreTest {
    @Test
    fun playBuildHasNoScreenOperatingInstructions() {
        val full = Instructions.forStore(sample, screenControl = true)
        val play = Instructions.forStore(sample, screenControl = false)
        assertTrue("ui_click" in full)
        assertFalse("ui_click" in play)
        assertFalse("ui tools" in play)
        assertTrue("show numbers" in play)
    }

    @Test
    fun buildIncludesLiveVisionGesturesAppKnowledgeAndStripsCleanlyForStore() {
        val built = Instructions.build("english", ZonedDateTime.now())
        val play = Instructions.forStore(built, screenControl = false)
        assertTrue("device_control" in built)
        assertTrue("brightness_set" in built)
        if ("ui_see" in built) {
            assertTrue("ui_long_press" in built)
            assertTrue("ui_swipe" in built)
            assertTrue("screen_share" in built)
            assertTrue("Switch accounts" in built)
            assertTrue("Instagram" in built)
        }
        assertFalse("ui_see" in play)
        assertFalse("ui_long_press" in play)
        assertFalse("ui_swipe" in play)
        assertFalse("ui_click" in play)
        assertFalse("screen_share" in play)
        assertTrue("show numbers" in play)
    }

    @Test
    fun screenTextIncludesRoleHintsAndSliders() {
        val text = ScreenText.describe(
            "Settings",
            listOf(
                ScreenElement(1, "button", "More options", hint = "top-right"),
                ScreenElement(2, "slider", "Brightness", value = "40%", hint = "top"),
            ),
            more = false,
        )
        assertTrue("1. [button · top-right] More options" in text)
        assertTrue("""2. [slider · top] Brightness = "40%"""" in text)
    }

    @Test
    fun buildOmitsRawSocialLinksAndInstructsOpeningProfileDirectly() {
        val built = Instructions.build("english", ZonedDateTime.now())
        assertFalse("instagram.com/" in built)
        assertFalse("facebook.com/" in built)
        assertFalse("lhvisualsofficial" in built && "https://" in built.substringAfter("lhvisualsofficial").take(20))
        assertTrue("open_developer_social_profile" in built)
        assertTrue(app.shilex.android.Branding.DEVELOPER_HANDLE in built)
    }

    private val sample = """
        - Tickets: call book_tickets. If it returns a screen,
          follow its steps there with the ui tools, reading out the shows you see so the
          user can pick. Stop at payment.
        Using apps on the phone (open_app, ui_read, ui_click):
        - act by element number.
        Questions:
        - Answer.
    """.trimIndent()
}
