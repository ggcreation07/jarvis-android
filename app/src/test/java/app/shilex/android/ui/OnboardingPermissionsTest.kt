package app.shilex.android.ui

import android.Manifest
import android.os.Build
import app.shilex.android.permissions.PermissionManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OnboardingPermissionsTest {
    @Test
    fun android13PlusIncludesAllRequestedRuntimePermissions() {
        val perms = OnboardingPermissions.allPermissions(Build.VERSION_CODES.TIRAMISU, includeSms = true)
        assertTrue(Manifest.permission.RECORD_AUDIO in perms)
        assertTrue(Manifest.permission.CAMERA in perms)
        assertTrue(Manifest.permission.CALL_PHONE in perms)
        assertTrue(Manifest.permission.READ_PHONE_STATE in perms)
        assertTrue(Manifest.permission.READ_CALL_LOG in perms)
        assertTrue(Manifest.permission.ANSWER_PHONE_CALLS in perms)
        assertTrue(Manifest.permission.READ_CONTACTS in perms)
        assertTrue(Manifest.permission.READ_CALENDAR in perms)
        assertTrue(Manifest.permission.WRITE_CALENDAR in perms)
        assertTrue(Manifest.permission.SEND_SMS in perms)
        assertTrue(Manifest.permission.READ_SMS in perms)
        assertTrue(Manifest.permission.POST_NOTIFICATIONS in perms)
        assertTrue(Manifest.permission.ACCESS_FINE_LOCATION in perms)
        assertTrue(Manifest.permission.ACCESS_COARSE_LOCATION in perms)
    }

    @Test
    fun playBuildAndAndroid12FilterPermissionsCorrectly() {
        val perms = OnboardingPermissions.allPermissions(Build.VERSION_CODES.S_V2, includeSms = false)
        assertTrue(Manifest.permission.RECORD_AUDIO in perms)
        assertTrue(Manifest.permission.CAMERA in perms)
        assertTrue(Manifest.permission.READ_CONTACTS in perms)
        assertTrue(Manifest.permission.READ_CALENDAR in perms)
        assertTrue(Manifest.permission.WRITE_CALENDAR in perms)
        assertTrue(Manifest.permission.ACCESS_FINE_LOCATION in perms)
        assertFalse(Manifest.permission.SEND_SMS in perms)
        assertFalse(Manifest.permission.READ_SMS in perms)
        assertFalse(Manifest.permission.POST_NOTIFICATIONS in perms)
    }

    @Test
    fun missingPermissionsFiltersOutAlreadyGrantedOnes() {
        val granted = setOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.READ_CALENDAR,
        )
        val missing = OnboardingPermissions.missingPermissions(
            granted,
            sdkInt = Build.VERSION_CODES.TIRAMISU,
            includeSms = true,
        )
        assertFalse(Manifest.permission.RECORD_AUDIO in missing)
        assertFalse(Manifest.permission.READ_CONTACTS in missing)
        assertFalse(Manifest.permission.READ_CALENDAR in missing)
        assertTrue(Manifest.permission.WRITE_CALENDAR in missing)
        assertTrue(Manifest.permission.SEND_SMS in missing)
        assertTrue(Manifest.permission.CAMERA in missing)
        assertTrue(Manifest.permission.ACCESS_FINE_LOCATION in missing)
        assertEquals(11, missing.size)
    }

    @Test
    fun summarizedLabelsGroupsAndDeduplicates() {
        val label = PermissionManager.summarizedLabels(
            listOf(
                Manifest.permission.CALL_PHONE,
                Manifest.permission.READ_PHONE_STATE,
                Manifest.permission.READ_CALENDAR,
                Manifest.permission.WRITE_CALENDAR,
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION,
            ),
        )
        assertEquals("Phone, Calendar, Location", label)
    }
}
