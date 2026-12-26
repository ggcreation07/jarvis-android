package app.shilex.android.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsSummaryTest {
    @Test
    fun jarvisModificationsReflectsDefaultAndCustomNames() {
        assertEquals(
            "Female · Leda voice · Jarvis",
            SettingsSummaryFormatter.jarvisModifications("Female", "Leda", "Jarvis", "Jarvis"),
        )
        assertEquals(
            "Female · Leda voice · Custom name · Nova",
            SettingsSummaryFormatter.jarvisModifications("Female", "Leda", "Nova", "Jarvis"),
        )
    }

    @Test
    fun userProfileReflectsSavedNameOrPrompt() {
        assertEquals(
            "Boss · Personalized greeting",
            SettingsSummaryFormatter.userProfile("Boss"),
        )
        assertEquals(
            "Set your name · Personalized greeting",
            SettingsSummaryFormatter.userProfile("   "),
        )
    }

    @Test
    fun geminiConversationSummarizesKeyLanguageAndInterruption() {
        assertEquals(
            "Gemini API connected · Hinglish · Talk-over on",
            SettingsSummaryFormatter.geminiConversation(
                hasKey = true,
                languageLabel = "Hinglish",
                talkOver = true,
                waveToStop = true,
            ),
        )
        assertEquals(
            "No API key · English · Wave interrupt on",
            SettingsSummaryFormatter.geminiConversation(
                hasKey = false,
                languageLabel = "English",
                talkOver = false,
                waveToStop = true,
            ),
        )
        assertEquals(
            "No API key · Auto · Interrupt off",
            SettingsSummaryFormatter.geminiConversation(
                hasKey = false,
                languageLabel = "Auto",
                talkOver = false,
                waveToStop = false,
            ),
        )
    }

    @Test
    fun callsAndAlertsReflectLivePermissionAndBriefingState() {
        assertEquals(
            "On · Auto-answer (Saved contacts)",
            SettingsSummaryFormatter.busyCallAssistant(busyMode = true, autoAnswer = true),
        )
        assertEquals(
            "On · Voice command",
            SettingsSummaryFormatter.busyCallAssistant(busyMode = true, autoAnswer = false),
        )
        assertEquals(
            "Auto-answer (Saved contacts) on",
            SettingsSummaryFormatter.busyCallAssistant(busyMode = false, autoAnswer = true),
        )
        assertEquals(
            "Off · Tap to enable",
            SettingsSummaryFormatter.busyCallAssistant(busyMode = false, autoAnswer = false),
        )
        assertEquals(
            "Enabled · Briefing active · OTPs hidden",
            SettingsSummaryFormatter.notificationsAndAlerts(
                listenerAllowed = true,
                briefingOn = true,
                callAlertsGranted = true,
                missingRuntimeCount = 0,
            ),
        )
        assertEquals(
            "Access off · Turn on access · Call alerts needed",
            SettingsSummaryFormatter.notificationsAndAlerts(
                listenerAllowed = false,
                briefingOn = false,
                callAlertsGranted = false,
                missingRuntimeCount = 2,
            ),
        )
    }

    @Test
    fun systemControlsReflectAccessibilityLockScreenAndOverlay() {
        assertEquals(
            "Grid & gesture navigation active",
            SettingsSummaryFormatter.voiceControl(true, true, true),
        )
        assertEquals(
            "Turn on Accessibility for navigation",
            SettingsSummaryFormatter.voiceControl(false, true, true),
        )
        assertEquals(
            "Safe local actions allowed while locked",
            SettingsSummaryFormatter.lockScreen(true),
        )
        assertEquals(
            "Unlock required for all actions",
            SettingsSummaryFormatter.lockScreen(false),
        )
        assertEquals(
            "4:4 animated orb active",
            SettingsSummaryFormatter.homeAnimation(overlayAllowed = true, isDefaultAssistant = true),
        )
        assertEquals(
            "Overlay permission off",
            SettingsSummaryFormatter.homeAnimation(overlayAllowed = false, isDefaultAssistant = true),
        )
    }
}
