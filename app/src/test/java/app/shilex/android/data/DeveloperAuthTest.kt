package app.shilex.android.data

import app.shilex.android.assistant.Instructions
import app.shilex.android.ui.SettingsSummaryFormatter
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeveloperAuthTest {
    @Test
    fun configuredHashMatchesRequestedMd5AndRejectsWrongInputs() {
        assertEquals("3734b20bee6db9a694c1067b09453c3e", DeveloperAuth.DEVELOPER_PASSWORD_MD5)
        assertEquals("5d41402abc4b2a76b9719d911017c592", DeveloperAuth.md5Hex("hello"))
        assertFalse(DeveloperAuth.verifyPassword(""))
        assertFalse(DeveloperAuth.verifyPassword("wrong-password"))
        assertFalse(DeveloperAuth.verifyPassword("3734b20bee6db9a694c1067b09453c3e"))
    }

    @Test
    fun instructionsReflectVerifiedDeveloperState() {
        val now = ZonedDateTime.now()
        val regular = Instructions.build("hinglish", now, isDeveloper = false)
        assertFalse(regular.contains("Developer identity (VERIFIED)"))

        val verified = Instructions.build("hinglish", now, isDeveloper = true)
        assertTrue(verified.contains("Developer identity (VERIFIED)"))
        assertTrue(verified.contains("Love Hacker"))
        assertTrue(verified.contains("Ganesh"))
    }

    @Test
    fun settingsSummaryFormatterShowsDeveloperStatus() {
        assertTrue(SettingsSummaryFormatter.developerAccess(false).startsWith("Locked"))
        assertTrue(SettingsSummaryFormatter.developerAccess(true).startsWith("Verified"))
    }
}
