package app.shilex.android.ui

import android.Manifest
import android.os.Build
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OnboardingPermissionsTest {
    @Test
    fun android13PlusIncludesMediaAudioAndPostNotifications() {
        val perms = OnboardingPermissions.allPermissions(Build.VERSION_CODES.TIRAMISU)
        assertTrue(Manifest.permission.READ_CONTACTS in perms)
        assertTrue(Manifest.permission.READ_PHONE_STATE in perms)
        assertTrue(Manifest.permission.READ_CALL_LOG in perms)
        assertTrue(Manifest.permission.ANSWER_PHONE_CALLS in perms)
        assertTrue(Manifest.permission.CALL_PHONE in perms)
        assertTrue(Manifest.permission.READ_CALENDAR in perms)
        assertTrue(Manifest.permission.READ_MEDIA_AUDIO in perms)
        assertTrue(Manifest.permission.POST_NOTIFICATIONS in perms)
        assertFalse(Manifest.permission.READ_EXTERNAL_STORAGE in perms)
    }

    @Test
    fun android12UsesLegacyStorageInsteadOfMediaAudioOrPostNotifications() {
        val perms = OnboardingPermissions.allPermissions(Build.VERSION_CODES.S_V2)
        assertTrue(Manifest.permission.READ_CONTACTS in perms)
        assertTrue(Manifest.permission.READ_CALENDAR in perms)
        assertTrue(Manifest.permission.READ_CALL_LOG in perms)
        assertTrue(Manifest.permission.READ_EXTERNAL_STORAGE in perms)
        assertFalse(Manifest.permission.READ_MEDIA_AUDIO in perms)
        assertFalse(Manifest.permission.POST_NOTIFICATIONS in perms)
    }

    @Test
    fun missingPermissionsFiltersOutAlreadyGrantedOnes() {
        val granted = setOf(
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.READ_CALENDAR,
        )
        val missing = OnboardingPermissions.missingPermissions(granted, Build.VERSION_CODES.TIRAMISU)
        assertFalse(Manifest.permission.READ_CONTACTS in missing)
        assertFalse(Manifest.permission.READ_CALENDAR in missing)
        assertTrue(Manifest.permission.READ_CALL_LOG in missing)
        assertTrue(Manifest.permission.READ_MEDIA_AUDIO in missing)
        assertEquals(6, missing.size)
    }
}
