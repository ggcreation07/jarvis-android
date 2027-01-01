package app.shilex.android.permissions

import android.app.Activity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DefaultAssistantReliabilityTest {

    private val jarvisPkg = "app.shilex.android"
    private val googlePkg = "com.google.android.googlequicksearchbox"

    @Test
    fun detectsSilentResetBackToGoogleAssistant() {
        // Active when voice_interaction_service points to JARVIS.
        assertTrue(
            PermissionManager.isAssistantComponentActive(
                packageName = jarvisPkg,
                roleHeld = true,
                assistantSetting = "$jarvisPkg/.AssistActivity",
                voiceInteractionSetting = "$jarvisPkg/.assist.JarvisInteractionService",
            ),
        )
        // Must report FALSE when OEM silently resets voice_interaction_service back to Google,
        // even if stale roleHeld or assistant component still references JARVIS.
        assertFalse(
            PermissionManager.isAssistantComponentActive(
                packageName = jarvisPkg,
                roleHeld = true,
                assistantSetting = "$jarvisPkg/.AssistActivity",
                voiceInteractionSetting = "$googlePkg/com.google.android.voiceinteraction.GsaVoiceInteractionService",
            ),
        )
        // Falls back cleanly when voice_interaction_service is blank (older ROMs / pre-bind).
        assertTrue(
            PermissionManager.isAssistantComponentActive(
                packageName = jarvisPkg,
                roleHeld = true,
                assistantSetting = "",
                voiceInteractionSetting = null,
            ),
        )
        assertFalse(
            PermissionManager.isAssistantComponentActive(
                packageName = jarvisPkg,
                roleHeld = false,
                assistantSetting = "$googlePkg/.SearchActivity",
                voiceInteractionSetting = "",
            ),
        )
    }

    @Test
    fun oemFallbackTriggersOnFastCanceledRoleDialog() {
        assertTrue(
            PermissionManager.shouldFallbackAfterRoleResult(
                isDefaultNow = false,
                resultCode = Activity.RESULT_CANCELED,
                elapsedMs = 150L,
            ),
        )
        assertFalse(
            PermissionManager.shouldFallbackAfterRoleResult(
                isDefaultNow = true,
                resultCode = Activity.RESULT_OK,
                elapsedMs = 120L,
            ),
        )
        assertFalse(
            PermissionManager.shouldFallbackAfterRoleResult(
                isDefaultNow = false,
                resultCode = Activity.RESULT_CANCELED,
                elapsedMs = 3_500L,
            ),
        )
    }

    @Test
    fun autoStartComponentsAreWellFormedAndCoverMajorOems() {
        val entries = PermissionManager.autoStartComponents()
        assertTrue("Expected OEM autostart entries", entries.size >= 10)
        entries.forEach { (pkg, cls) ->
            assertTrue("Package must be non-blank", pkg.isNotBlank())
            assertTrue("Class must be non-blank", cls.isNotBlank())
            assertTrue("Class should be fully qualified ($cls)", '.' in cls)
        }
        val pkgs = entries.map { it.first }.toSet()
        assertTrue("com.miui.securitycenter" in pkgs)
        assertTrue("com.coloros.safecenter" in pkgs)
        assertTrue("com.iqoo.secure" in pkgs)
        assertTrue("com.samsung.android.lool" in pkgs)
    }
}
