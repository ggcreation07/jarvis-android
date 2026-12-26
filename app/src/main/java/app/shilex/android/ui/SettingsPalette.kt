package app.shilex.android.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color

/** Cohesive color palette for the 3-folder Settings design in both system Light and Dark modes. */
internal data class SettingsColors(
    val background: Color,
    val surface: Color,
    val titleText: Color,
    val mutedText: Color,
    val subtleBorder: Color,
    val navBarSurface: Color,
    val navBarBorder: Color,
    val navActivePill: Color,
    val navActiveContent: Color,
    val purpleCardBg: Color,
    val purpleCardBorder: Color,
    val purpleBadgeBg: Color,
    val purpleAccent: Color,
    val purpleDivider: Color,
    val blueCardBg: Color,
    val blueCardBorder: Color,
    val blueBadgeBg: Color,
    val blueAccent: Color,
    val blueDivider: Color,
    val tealCardBg: Color,
    val tealCardBorder: Color,
    val tealBadgeBg: Color,
    val tealAccent: Color,
    val tealDivider: Color,
    val neutralCardBg: Color,
    val neutralCardBorder: Color,
    val neutralBadgeBg: Color,
    val neutralAccent: Color,
    val neutralDivider: Color,
    val materialScheme: ColorScheme,
)

/** Light & Dark Material Design 3 tokens matching the phone's system theme. */
internal object SettingsPalette {
    val LightScheme = lightColorScheme(
        primary = Color(0xFF1D4ED8),
        onPrimary = Color.White,
        primaryContainer = Color(0xFFD0E8FF),
        onPrimaryContainer = Color(0xFF0B4F8A),
        secondary = Color(0xFF475569),
        onSecondary = Color.White,
        secondaryContainer = Color(0xFFE2E8F0),
        onSecondaryContainer = Color(0xFF1A1F2C),
        tertiary = Color(0xFFB45309),
        background = Color(0xFFF8FAFC),
        onBackground = Color(0xFF1A1F2C),
        surface = Color(0xFFFFFFFF),
        onSurface = Color(0xFF1A1F2C),
        surfaceVariant = Color(0xFFFFFFFF),
        onSurfaceVariant = Color(0xFF5E6978),
        surfaceContainer = Color(0xFFFFFFFF),
        surfaceContainerLow = Color(0xFFF1F5F9),
        surfaceContainerHigh = Color(0xFFE2E8F0),
        outline = Color(0xFFCBD5E1),
        outlineVariant = Color(0xFFE2E8F0),
        error = Color(0xFFB3261E),
        errorContainer = Color(0xFFFEE2E2),
        onErrorContainer = Color(0xFF7F1D1D),
    )

    val DarkScheme = darkColorScheme(
        primary = Color(0xFF4CD3EE),
        onPrimary = Color(0xFF00222B),
        primaryContainer = Color(0xFF133A52),
        onPrimaryContainer = Color(0xFFC6ECFA),
        secondary = Color(0xFF9DB0C8),
        onSecondary = Color(0xFF0E1726),
        secondaryContainer = Color(0xFF1D2636),
        onSecondaryContainer = Color(0xFFE7ECF3),
        tertiary = Color(0xFFFFB454),
        background = Color(0xFF0A0E15),
        onBackground = Color(0xFFE7ECF3),
        surface = Color(0xFF111723),
        onSurface = Color(0xFFE7ECF3),
        surfaceVariant = Color(0xFF151C28),
        onSurfaceVariant = Color(0xFF94A3B8),
        surfaceContainer = Color(0xFF111723),
        surfaceContainerLow = Color(0xFF0E141E),
        surfaceContainerHigh = Color(0xFF1B2433),
        outline = Color(0xFF2A3445),
        outlineVariant = Color(0xFF1F2836),
        error = Color(0xFFFF8A80),
        errorContainer = Color(0xFF3E1919),
        onErrorContainer = Color(0xFFFFDAD6),
    )

    val LightColors = SettingsColors(
        background = Color(0xFFF8FAFC),
        surface = Color(0xFFFFFFFF),
        titleText = Color(0xFF1A1F2C),
        mutedText = Color(0xFF5E6978),
        subtleBorder = Color(0xFFE2E8F0),
        navBarSurface = Color(0xFFFFFFFF),
        navBarBorder = Color(0xFFE5EAF0),
        navActivePill = Color(0xFFD0E8FF),
        navActiveContent = Color(0xFF0B4F8A),
        purpleCardBg = Color(0xFFF3F0FF),
        purpleCardBorder = Color(0xFFDDD6FE),
        purpleBadgeBg = Color(0xFFE6DFFF),
        purpleAccent = Color(0xFF6D28D9),
        purpleDivider = Color(0xFFE3DCFA),
        blueCardBg = Color(0xFFEFF6FF),
        blueCardBorder = Color(0xFFBFDBFE),
        blueBadgeBg = Color(0xFFDBEAFE),
        blueAccent = Color(0xFF1D4ED8),
        blueDivider = Color(0xFFD5E5FC),
        tealCardBg = Color(0xFFEDFBF9),
        tealCardBorder = Color(0xFF99F6E4),
        tealBadgeBg = Color(0xFFCCFBF1),
        tealAccent = Color(0xFF0F766E),
        tealDivider = Color(0xFFCAEFEA),
        neutralCardBg = Color(0xFFFFFFFF),
        neutralCardBorder = Color(0xFFE2E8F0),
        neutralBadgeBg = Color(0xFFF1F5F9),
        neutralAccent = Color(0xFF334155),
        neutralDivider = Color(0xFFEAEFF5),
        materialScheme = LightScheme,
    )

    val DarkColors = SettingsColors(
        background = Color(0xFF0A0E15),
        surface = Color(0xFF121824),
        titleText = Color(0xFFE8EDF5),
        mutedText = Color(0xFF94A3B8),
        subtleBorder = Color(0xFF1F2A3A),
        navBarSurface = Color(0xFF111723),
        navBarBorder = Color(0xFF1D2636),
        navActivePill = Color(0xFF133A52),
        navActiveContent = Color(0xFF7DD3FC),
        purpleCardBg = Color(0xFF1A162B),
        purpleCardBorder = Color(0xFF342A59),
        purpleBadgeBg = Color(0xFF282047),
        purpleAccent = Color(0xFFC4B5FD),
        purpleDivider = Color(0xFF2B2347),
        blueCardBg = Color(0xFF121C2E),
        blueCardBorder = Color(0xFF23395B),
        blueBadgeBg = Color(0xFF1B2D4A),
        blueAccent = Color(0xFF7CB8FF),
        blueDivider = Color(0xFF1F314D),
        tealCardBg = Color(0xFF102224),
        tealCardBorder = Color(0xFF1E4447),
        tealBadgeBg = Color(0xFF163538),
        tealAccent = Color(0xFF5EEAD4),
        tealDivider = Color(0xFF1C3A3D),
        neutralCardBg = Color(0xFF131924),
        neutralCardBorder = Color(0xFF232E40),
        neutralBadgeBg = Color(0xFF1D2636),
        neutralAccent = Color(0xFFCBD5E1),
        neutralDivider = Color(0xFF202A3B),
        materialScheme = DarkScheme,
    )

    fun colors(dark: Boolean): SettingsColors = if (dark) DarkColors else LightColors

    @Composable
    @ReadOnlyComposable
    fun current(): SettingsColors = colors(isSystemInDarkTheme())
}

/** Pure subtitle formatters deriving Settings copy from live app state. */
internal object SettingsSummaryFormatter {
    fun jarvisModifications(
        categoryLabel: String,
        voice: String,
        assistantName: String,
        defaultName: String,
    ): String {
        val namePart = if (assistantName.equals(defaultName, ignoreCase = true)) {
            assistantName
        } else {
            "Custom name · $assistantName"
        }
        return "$categoryLabel · $voice voice · $namePart"
    }

    fun userProfile(savedName: String): String =
        if (savedName.isNotBlank()) {
            "$savedName · Personalized greeting"
        } else {
            "Set your name · Personalized greeting"
        }

    fun developerAccess(verified: Boolean): String =
        if (verified) {
            "Verified · Recognized as creator (${app.shilex.android.Branding.SOCIAL_NAME})"
        } else {
            "Locked · Enter developer password"
        }

    fun geminiConversation(
        hasKey: Boolean,
        languageLabel: String,
        talkOver: Boolean,
        waveToStop: Boolean,
    ): String {
        val apiPart = if (hasKey) "Gemini API connected" else "No API key"
        val interruptPart = when {
            talkOver -> "Talk-over on"
            waveToStop -> "Wave interrupt on"
            else -> "Interrupt off"
        }
        return "$apiPart · $languageLabel · $interruptPart"
    }

    fun busyCallAssistant(busyMode: Boolean, autoAnswer: Boolean): String = when {
        busyMode && autoAnswer -> "On · Auto-answer (Saved contacts)"
        busyMode -> "On · Voice command"
        autoAnswer -> "Auto-answer (Saved contacts) on"
        else -> "Off · Tap to enable"
    }

    fun notificationsAndAlerts(
        listenerAllowed: Boolean,
        briefingOn: Boolean,
        callAlertsGranted: Boolean,
        missingRuntimeCount: Int,
    ): String {
        val base = if (listenerAllowed) "Enabled" else "Access off"
        val briefingPart = when {
            briefingOn -> "Briefing active"
            listenerAllowed -> "What did I miss ready"
            else -> "Turn on access"
        }
        val extra = when {
            !callAlertsGranted -> "Call alerts needed"
            missingRuntimeCount > 0 -> "$missingRuntimeCount permission(s) pending"
            else -> "OTPs hidden"
        }
        return "$base · $briefingPart · $extra"
    }

    fun voiceControl(
        accessibilityRunning: Boolean,
        isDefaultAssistant: Boolean,
        batteryExempt: Boolean,
    ): String = when {
        accessibilityRunning && isDefaultAssistant && batteryExempt -> "Grid & gesture navigation active"
        accessibilityRunning -> "Grid & gesture navigation active"
        else -> "Turn on Accessibility for navigation"
    }

    fun lockScreen(lockScreenUse: Boolean): String =
        if (lockScreenUse) {
            "Safe local actions allowed while locked"
        } else {
            "Unlock required for all actions"
        }

    fun homeAnimation(
        overlayAllowed: Boolean,
        isDefaultAssistant: Boolean,
        isAnimeAvatar: Boolean = false,
        categoryLabel: String = "",
    ): String {
        if (isAnimeAvatar) {
            val label = if (categoryLabel.isNotBlank()) "$categoryLabel anime avatar" else "Anime talking avatar"
            return when {
                overlayAllowed && isDefaultAssistant -> "$label active · Lip-sync on"
                overlayAllowed -> "$label ready · Set default"
                else -> "$label selected · Overlay off"
            }
        }
        return when {
            overlayAllowed && isDefaultAssistant -> "4:4 animated orb active"
            overlayAllowed -> "4:4 animated orb ready · Set default"
            else -> "Overlay permission off"
        }
    }

    fun moreSettings(notes: Int, calls: Int, chats: Int, localOn: Boolean): String {
        val memoryCount = notes + calls + chats
        val localPart = if (localOn) "Local commands on" else "Local commands off"
        val memPart = if (memoryCount > 0) "$memoryCount saved memory item(s)" else "Privacy & About"
        return "$localPart · $memPart"
    }
}
