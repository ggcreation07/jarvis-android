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
    fun android13PlusIncludesAllRequestedRuntimePermissionsAndMedia() {
        val perms = OnboardingPermissions.allPermissions(
            sdkInt = Build.VERSION_CODES.TIRAMISU,
            includeSms = true,
            includeMedia = true,
        )
        assertTrue(Manifest.permission.RECORD_AUDIO in perms)
        assertTrue(Manifest.permission.CAMERA in perms)
        assertTrue(Manifest.permission.CALL_PHONE in perms)
        assertTrue(Manifest.permission.READ_PHONE_STATE in perms)
        assertTrue(Manifest.permission.READ_CALL_LOG in perms)
        assertTrue(Manifest.permission.ANSWER_PHONE_CALLS in perms)
        assertTrue(Manifest.permission.READ_CONTACTS in perms)
        assertTrue(Manifest.permission.READ_CALENDAR in perms)
        assertTrue(Manifest.permission.WRITE_CALENDAR in perms)
        assertTrue(Manifest.permission.READ_MEDIA_IMAGES in perms)
        assertTrue(Manifest.permission.READ_MEDIA_VIDEO in perms)
        assertTrue(Manifest.permission.READ_MEDIA_AUDIO in perms)
        assertFalse(Manifest.permission.READ_EXTERNAL_STORAGE in perms)
        assertTrue(Manifest.permission.SEND_SMS in perms)
        assertTrue(Manifest.permission.READ_SMS in perms)
        assertTrue(Manifest.permission.POST_NOTIFICATIONS in perms)
        assertTrue(Manifest.permission.ACCESS_FINE_LOCATION in perms)
        assertTrue(Manifest.permission.ACCESS_COARSE_LOCATION in perms)
    }

    @Test
    fun playBuildAndAndroid12FilterPermissionsAndUseStorageMediaOnLegacySdk() {
        val playPerms = OnboardingPermissions.allPermissions(
            sdkInt = Build.VERSION_CODES.S_V2,
            includeSms = false,
            includeMedia = false,
        )
        assertTrue(Manifest.permission.RECORD_AUDIO in playPerms)
        assertTrue(Manifest.permission.CAMERA in playPerms)
        assertTrue(Manifest.permission.READ_CONTACTS in playPerms)
        assertTrue(Manifest.permission.READ_CALENDAR in playPerms)
        assertTrue(Manifest.permission.WRITE_CALENDAR in playPerms)
        assertTrue(Manifest.permission.ACCESS_FINE_LOCATION in playPerms)
        assertFalse(Manifest.permission.SEND_SMS in playPerms)
        assertFalse(Manifest.permission.READ_SMS in playPerms)
        assertFalse(Manifest.permission.POST_NOTIFICATIONS in playPerms)
        assertFalse(Manifest.permission.READ_EXTERNAL_STORAGE in playPerms)

        val legacyMediaPerms = OnboardingPermissions.allPermissions(
            sdkInt = Build.VERSION_CODES.S_V2,
            includeSms = true,
            includeMedia = true,
        )
        assertTrue(Manifest.permission.READ_EXTERNAL_STORAGE in legacyMediaPerms)
        assertFalse(Manifest.permission.READ_MEDIA_IMAGES in legacyMediaPerms)
    }

    @Test
    fun missingPermissionsFiltersOutGrantedAndPartialVisualMedia() {
        val granted = setOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.READ_CALENDAR,
        )
        val missing = OnboardingPermissions.missingPermissions(
            granted,
            sdkInt = Build.VERSION_CODES.TIRAMISU,
            includeSms = true,
            includeMedia = true,
        )
        assertFalse(Manifest.permission.RECORD_AUDIO in missing)
        assertFalse(Manifest.permission.READ_CONTACTS in missing)
        assertFalse(Manifest.permission.READ_CALENDAR in missing)
        assertTrue(Manifest.permission.WRITE_CALENDAR in missing)
        assertTrue(Manifest.permission.READ_MEDIA_IMAGES in missing)
        assertTrue(Manifest.permission.READ_MEDIA_VIDEO in missing)
        assertTrue(Manifest.permission.READ_MEDIA_AUDIO in missing)
        assertTrue(Manifest.permission.SEND_SMS in missing)
        assertTrue(Manifest.permission.CAMERA in missing)
        assertTrue(Manifest.permission.ACCESS_FINE_LOCATION in missing)
        assertEquals(14, missing.size)

        // Android 14+ partial "Select photos and videos" satisfies visual image/video prompts, still asks audio.
        val missingAfterPartialVisual = OnboardingPermissions.missingPermissions(
            granted + Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            includeSms = true,
            includeMedia = true,
        )
        assertFalse(Manifest.permission.READ_MEDIA_IMAGES in missingAfterPartialVisual)
        assertFalse(Manifest.permission.READ_MEDIA_VIDEO in missingAfterPartialVisual)
        assertTrue(Manifest.permission.READ_MEDIA_AUDIO in missingAfterPartialVisual)
    }

    @Test
    fun summarizedLabelsGroupsMediaAndOtherPermissions() {
        val label = PermissionManager.summarizedLabels(
            listOf(
                Manifest.permission.CALL_PHONE,
                Manifest.permission.READ_PHONE_STATE,
                Manifest.permission.READ_CALENDAR,
                Manifest.permission.WRITE_CALENDAR,
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_AUDIO,
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION,
            ),
        )
        assertEquals("Phone, Calendar, Media, Location", label)
    }

    @Test
    fun abandoningHomeOrBackNeverPermanentlyBlocksFuturePrompts() {
        val perms = listOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.READ_MEDIA_AUDIO)
        // User pressed Home before choosing Allow/Deny.
        val afterHome = PermissionManager.applyPromptOutcome(
            results = mapOf(Manifest.permission.RECORD_AUDIO to false, Manifest.permission.READ_MEDIA_AUDIO to false),
            rationaleByPermission = mapOf(Manifest.permission.RECORD_AUDIO to false, Manifest.permission.READ_MEDIA_AUDIO to false),
            currentStates = emptyMap(),
            abandoned = true,
        )
        perms.forEach { perm ->
            val state = afterHome[perm] ?: PermissionManager.PermissionDecisionState()
            assertFalse(PermissionManager.isPermanentlyDenied(state, rationale = false))
        }

        // User pressed Back without choosing (OEM returned emptyMap or all-false with rationale=false).
        val afterBack = PermissionManager.applyPromptOutcome(
            results = mapOf(Manifest.permission.RECORD_AUDIO to false),
            rationaleByPermission = mapOf(Manifest.permission.RECORD_AUDIO to false),
            currentStates = emptyMap(),
            abandoned = false,
        )
        assertFalse(
            PermissionManager.isPermanentlyDenied(
                afterBack[Manifest.permission.RECORD_AUDIO] ?: PermissionManager.PermissionDecisionState(),
                rationale = false,
            ),
        )
    }

    @Test
    fun explicitFirstAndSecondDenyTransitionsCleanlyToPermanentDenial() {
        // 1st real Deny: Android flips rationale = true -> still requestable.
        val afterFirstDeny = PermissionManager.applyPromptOutcome(
            results = mapOf(Manifest.permission.RECORD_AUDIO to false),
            rationaleByPermission = mapOf(Manifest.permission.RECORD_AUDIO to true),
            currentStates = emptyMap(),
            abandoned = false,
        )
        val firstState = afterFirstDeny[Manifest.permission.RECORD_AUDIO]!!
        assertEquals(1, firstState.explicitDenials)
        assertTrue(firstState.sawRationale)
        assertFalse(PermissionManager.isPermanentlyDenied(firstState, rationale = true))

        // 2nd real Deny ("Don't ask again"): Android flips rationale = false -> permanently denied.
        val afterSecondDeny = PermissionManager.applyPromptOutcome(
            results = mapOf(Manifest.permission.RECORD_AUDIO to false),
            rationaleByPermission = mapOf(Manifest.permission.RECORD_AUDIO to false),
            currentStates = afterFirstDeny,
            abandoned = false,
        )
        val secondState = afterSecondDeny[Manifest.permission.RECORD_AUDIO]!!
        assertTrue(PermissionManager.isPermanentlyDenied(secondState, rationale = false))

        // Granted later clears denial history.
        val afterGrant = PermissionManager.applyPromptOutcome(
            results = mapOf(Manifest.permission.RECORD_AUDIO to true),
            rationaleByPermission = mapOf(Manifest.permission.RECORD_AUDIO to false),
            currentStates = afterSecondDeny,
            abandoned = false,
        )
        assertFalse(Manifest.permission.RECORD_AUDIO in afterGrant)
    }

    @Test
    fun parseAssistantPackageExtractsPackageForAndroid9Fallback() {
        assertEquals(
            "app.shilex.android",
            PermissionManager.parseAssistantPackage("app.shilex.android/app.shilex.android.MainActivity"),
        )
        assertEquals(
            "com.google.android.googlequicksearchbox",
            PermissionManager.parseAssistantPackage(" com.google.android.googlequicksearchbox "),
        )
        assertEquals("", PermissionManager.parseAssistantPackage(null))
        assertEquals("", PermissionManager.parseAssistantPackage("   "))
    }
}
