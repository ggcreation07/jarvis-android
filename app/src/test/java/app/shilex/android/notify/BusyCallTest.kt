package app.shilex.android.notify

import app.shilex.android.assistant.Instructions
import app.shilex.android.data.AssistantCategory
import app.shilex.android.local.LocalCommand
import app.shilex.android.local.LocalRouter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class BusyCallTest {
    private val now = ZonedDateTime.of(2026, 12, 19, 14, 30, 0, 0, ZoneId.of("Asia/Kolkata"))

    @Test
    fun localRouterMatchesBusyCallTalkAndToggleCommands() {
        assertEquals(LocalCommand.HandleBusyCall, LocalRouter.match("call utha ke baat karo"))
        assertEquals(LocalCommand.HandleBusyCall, LocalRouter.match("main busy hoon tum baat kar lo"))
        assertEquals(LocalCommand.HandleBusyCall, LocalRouter.match("answer and talk"))
        assertEquals(LocalCommand.HandleBusyCall, LocalRouter.match("handle this call"))
        assertEquals(LocalCommand.HandleBusyCall, LocalRouter.match("call pe baat karo"))

        assertEquals(LocalCommand.SetBusyCallMode(true), LocalRouter.match("main busy hoon"))
        assertEquals(LocalCommand.SetBusyCallMode(true), LocalRouter.match("busy mode on"))
        assertEquals(LocalCommand.SetBusyCallMode(false), LocalRouter.match("main free hoon"))
        assertEquals(LocalCommand.SetBusyCallMode(false), LocalRouter.match("busy mode off"))

        // Regular answer/reject remain unchanged
        assertEquals(LocalCommand.CallControl(accept = true), LocalRouter.match("call uthao"))
        assertEquals(LocalCommand.CallControl(accept = false), LocalRouter.match("call cut karo"))
    }

    @Test
    fun busyGreetingTextRespectsCategoryNameAndReason() {
        val female = CallAudioBridge.busyGreetingText(
            assistantName = "FRIDAY",
            category = AssistantCategory.Female,
            userName = "Rohit",
            reason = "meeting me hain",
        )
        assertTrue(female.contains("राम राम"))
        assertTrue(female.contains("FRIDAY बोलतेय"))
        assertTrue(female.contains("Rohit यांची असिस्टंट"))
        assertTrue(female.contains("meeting me hain"))
        assertTrue(female.contains("सांगून टाकते"))
        assertFalse(female.contains("सांगून टाकतो"))

        val male = CallAudioBridge.busyGreetingText(
            assistantName = "JARVIS",
            category = AssistantCategory.Male,
            userName = "",
            reason = "",
        )
        assertTrue(male.contains("राम राम"))
        assertTrue(male.contains("JARVIS बोलतोय"))
        assertTrue(male.contains("सध्या जरा कामात आहेत"))
        assertTrue(male.contains("सांगून टाकतो"))
        assertFalse(male.contains("सांगून टाकते"))
    }

    @Test
    fun busyCallInstructionsSpeakToCallerWithGenderAndReason() {
        val prompt = Instructions.buildBusyCall(
            replyLanguage = "hinglish",
            now = now,
            userName = "Aman",
            callerName = "Rahul",
            busyReason = "driving kar rahe hain",
            assistantName = "FRIDAY",
            assistantCategory = AssistantCategory.Female,
        )
        assertTrue(prompt.contains("talking directly to the CALLER (Rahul)"))
        assertTrue(prompt.contains("Deshi Marathi / Gavthi Marathi"))
        assertTrue(prompt.contains("AUTO LANGUAGE SWITCH"))
        assertTrue(prompt.contains("driving kar rahe hain"))
        assertTrue(prompt.contains("बोलतेय"))
        assertTrue(prompt.contains("सांगून टाकते"))
        assertTrue(prompt.contains("kar rahi hoon"))
        assertTrue(prompt.contains("bata dungi"))
        assertTrue(prompt.contains("call_control"))
        assertFalse(prompt.contains("bata dunga"))
        assertFalse(prompt.contains("सांगून टाकतो"))
    }

    @Test
    fun summaryFormattingUsesCallerLinesWhenPresent() {
        val withMsg = BusyCallManager.buildSummary(
            caller = "Priya",
            callerLines = listOf("5 baje call back karna"),
            usedAi = true,
        )
        assertEquals("5 baje call back karna", withMsg)

        val fallback = BusyCallManager.buildSummary(
            caller = "Priya",
            callerLines = emptyList(),
            usedAi = false,
        )
        assertTrue(fallback.contains("Priya"))
    }

    @Test
    fun autoAnswerAllowsOnlySavedContactsOrNumbers() {
        // Saved cellular number
        assertTrue(
            IncomingFormatter.isSavedContactCall(
                number = "+919876543210",
                lookupNameFromNumber = "Papa",
                savedContactByName = false,
            ),
        )

        // Unsaved cellular number (even if dialer/caller-ID supplies a name)
        assertFalse(
            IncomingFormatter.isSavedContactCall(
                number = "+919999988888",
                lookupNameFromNumber = null,
                savedContactByName = true,
            ),
        )

        // VoIP / numberless call matching an exact saved contact name
        assertTrue(
            IncomingFormatter.isSavedContactCall(
                number = "",
                lookupNameFromNumber = null,
                savedContactByName = true,
            ),
        )

        // Unknown / unsaved VoIP or private number
        assertFalse(
            IncomingFormatter.isSavedContactCall(
                number = "",
                lookupNameFromNumber = null,
                savedContactByName = false,
            ),
        )
    }

    @Test
    fun statusTextWarnsOnHeadsetAndMentionsAndroidLimitation() {
        val headset = CallAudioBridge.buildStatusText("Rahul", useLiveAi = true, externalHeadset = true)
        assertTrue(headset.contains("Headset/Bluetooth"))
        assertTrue(headset.contains("Rahul"))

        val speaker = CallAudioBridge.buildStatusText("Rahul", useLiveAi = true, externalHeadset = false)
        assertTrue(speaker.contains("max speakerphone"))
        assertTrue(speaker.contains("Android blocks direct voice injection"))
    }

    @Test
    fun externalDeviceClassificationDetectsBluetoothAndWiredConflicts() {
        assertEquals(
            CallAudioBridge.ExternalAudioKind.Bluetooth,
            CallAudioBridge.classifyExternalDeviceType(android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO),
        )
        assertEquals(
            CallAudioBridge.ExternalAudioKind.Bluetooth,
            CallAudioBridge.classifyExternalDeviceType(android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP),
        )
        assertEquals(
            CallAudioBridge.ExternalAudioKind.Bluetooth,
            CallAudioBridge.classifyExternalDeviceType(android.media.AudioDeviceInfo.TYPE_BLE_HEADSET),
        )
        assertEquals(
            CallAudioBridge.ExternalAudioKind.WiredOrUsb,
            CallAudioBridge.classifyExternalDeviceType(android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET),
        )
        assertEquals(
            CallAudioBridge.ExternalAudioKind.WiredOrUsb,
            CallAudioBridge.classifyExternalDeviceType(android.media.AudioDeviceInfo.TYPE_USB_HEADSET),
        )
        assertEquals(
            CallAudioBridge.ExternalAudioKind.None,
            CallAudioBridge.classifyExternalDeviceType(android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER),
        )
        assertEquals(
            CallAudioBridge.ExternalAudioKind.None,
            CallAudioBridge.classifyExternalDeviceType(android.media.AudioDeviceInfo.TYPE_BUILTIN_EARPIECE),
        )
    }

    @Test
    fun speakerCommunicationReassertsOnlyWhenDriftedFromBuiltInSpeaker() {
        assertFalse(CallAudioBridge.shouldReassertSpeaker(null))
        assertFalse(CallAudioBridge.shouldReassertSpeaker(android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
        assertTrue(CallAudioBridge.shouldReassertSpeaker(android.media.AudioDeviceInfo.TYPE_BUILTIN_EARPIECE))
        assertTrue(CallAudioBridge.shouldReassertSpeaker(android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO))
        assertTrue(CallAudioBridge.shouldReassertSpeaker(android.media.AudioDeviceInfo.TYPE_BLE_HEADSET))
    }

    @Test
    fun callAudioDiagnosticLabelsCoverExpectedModesAndDevices() {
        assertEquals("IN_CALL", CallAudioBridge.audioModeLabel(android.media.AudioManager.MODE_IN_CALL))
        assertEquals("IN_COMMUNICATION", CallAudioBridge.audioModeLabel(android.media.AudioManager.MODE_IN_COMMUNICATION))
        assertEquals("BUILTIN_SPEAKER", CallAudioBridge.deviceTypeLabel(android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
        assertEquals("BT_SCO", CallAudioBridge.deviceTypeLabel(android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO))
        assertEquals("none", CallAudioBridge.deviceTypeLabel(null))
    }

    @Test
    fun uplinkSilencedStatusIsHonestAndNeverClaimsCallerHeard() {
        val silenced = CallAudioBridge.buildStatusText(
            caller = "Rahul",
            useLiveAi = true,
            externalHeadset = false,
            uplinkSilenced = true,
            speakerRouted = true,
        )
        assertTrue(silenced.contains("Speaker active, uplink silenced"))
        assertFalse(silenced.contains("caller can still hear", ignoreCase = true))
        assertFalse(silenced.contains("caller heard", ignoreCase = true))

        val silencedWithHeadset = CallAudioBridge.buildStatusText(
            caller = "Rahul",
            useLiveAi = true,
            externalHeadset = true,
            uplinkSilenced = true,
            speakerRouted = false,
        )
        assertTrue(silencedWithHeadset.contains("Speaker active, uplink silenced"))
        assertTrue(silencedWithHeadset.contains("Headset/Bluetooth"))
    }

    @Test
    fun unconfirmedSpeakerRouteAndAecSafeModeReflectInStatusAndVolume() {
        val unconfirmed = CallAudioBridge.buildStatusText(
            caller = "Priya",
            useLiveAi = true,
            externalHeadset = false,
            uplinkSilenced = false,
            speakerRouted = false,
        )
        assertTrue(unconfirmed.contains("Speaker route unconfirmed"))
        assertTrue(unconfirmed.contains("Priya"))

        val aecSafe = CallAudioBridge.buildStatusText(
            caller = "Priya",
            useLiveAi = true,
            externalHeadset = false,
            uplinkSilenced = false,
            speakerRouted = true,
            aecSafeMode = true,
        )
        assertTrue(aecSafe.contains("AEC-safe speakerphone (72%)"))

        assertEquals(0.72f, CallAudioBridge.targetStreamFraction(aecSafeMode = true), 0.001f)
        assertEquals(1.0f, CallAudioBridge.targetStreamFraction(aecSafeMode = false), 0.001f)
    }

    @Test
    fun audioFocusLabelsCoverRequestResultsAndTransitions() {
        assertEquals("GRANTED", CallAudioBridge.audioFocusRequestLabel(android.media.AudioManager.AUDIOFOCUS_REQUEST_GRANTED))
        assertEquals("FAILED", CallAudioBridge.audioFocusRequestLabel(android.media.AudioManager.AUDIOFOCUS_REQUEST_FAILED))
        assertEquals("LOSS", CallAudioBridge.audioFocusLabel(android.media.AudioManager.AUDIOFOCUS_LOSS))
        assertEquals("LOSS_TRANSIENT", CallAudioBridge.audioFocusLabel(android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT))
        assertEquals("LOSS_CAN_DUCK", CallAudioBridge.audioFocusLabel(android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK))
        assertEquals("GAIN", CallAudioBridge.audioFocusLabel(android.media.AudioManager.AUDIOFOCUS_GAIN))
    }

    @Test
    fun ownerOverrideAndUnansweredCallPhrasesEscapeBusyCallMode() {
        assertTrue(BusyCallManager.isOwnerTakeoverOrUnansweredPhrase("me tera owner hu"))
        assertTrue(BusyCallManager.isOwnerTakeoverOrUnansweredPhrase("main tera owner hoon"))
        assertTrue(BusyCallManager.isOwnerTakeoverOrUnansweredPhrase("I am the owner"))
        assertTrue(BusyCallManager.isOwnerTakeoverOrUnansweredPhrase("tune call ab tak uthai nahi he"))
        assertTrue(BusyCallManager.isOwnerTakeoverOrUnansweredPhrase("call nahi uthai"))
        assertTrue(BusyCallManager.isOwnerTakeoverOrUnansweredPhrase("you didn't answer the call"))
        assertTrue(BusyCallManager.isOwnerTakeoverOrUnansweredPhrase("take over"))
        assertTrue(BusyCallManager.isOwnerTakeoverOrUnansweredPhrase("busy mode band karo"))
        assertTrue(BusyCallManager.isOwnerTakeoverOrUnansweredPhrase("main baat karta hoon"))

        // Normal caller lines must NOT falsely exit busy call mode
        assertFalse(BusyCallManager.isOwnerTakeoverOrUnansweredPhrase("Hello, Aman ghar pe hai kya?"))
        assertFalse(BusyCallManager.isOwnerTakeoverOrUnansweredPhrase("Unko bol dena shaam ko 5 baje milna hai"))
        assertFalse(BusyCallManager.isOwnerTakeoverOrUnansweredPhrase("Okay thank you"))

        // Negated unanswered-call complaint must NEVER trigger CallControl(accept=true) or HandleBusyCall
        assertFalse(LocalRouter.match("tune call ab tak uthai nahi he") is LocalCommand.CallControl)
        assertFalse(LocalRouter.match("tune call ab tak uthai nahi he") is LocalCommand.HandleBusyCall)
        assertFalse(LocalRouter.match("call answer nahi hua") is LocalCommand.CallControl)
        assertFalse(LocalRouter.match("call pick nahi kiya") is LocalCommand.HandleBusyCall)

        // Instructions must include owner override safety & exit_busy_mode tool option
        val prompt = Instructions.buildBusyCall(
            replyLanguage = "hinglish",
            now = now,
            userName = "Aman",
            callerName = "Rahul",
            busyReason = "busy",
        )
        assertTrue(prompt.contains("OWNER OVERRIDE"))
        assertTrue(prompt.contains("exit_busy_mode"))
    }

    @Test
    fun uplinkCapabilityAuditHonestlyReportsCellularRestrictionAndRecommendsVoip() {
        val inCallStandard = CallAudioBridge.evaluateUplinkCapabilities(
            audioMode = android.media.AudioManager.MODE_IN_CALL,
            isDefaultDialer = false,
            hasModifyPhoneState = false,
            hasCaptureAudioOutput = false,
            hasCallAudioInterception = false,
            speakerRouted = true,
            externalOutputActive = false,
            commDeviceLabel = "BUILTIN_SPEAKER",
            uplinkSilenced = false,
        )
        assertFalse(inCallStandard.cellularUplinkInjectable)
        assertFalse(inCallStandard.remoteDownlinkCapturable)
        assertEquals(CallAudioBridge.CallAudioRouteState.VOIP_BRIDGE_REQUIRED, inCallStandard.routeState)
        assertEquals("voip_sip_pstn_bridge", inCallStandard.recommendedArchitecture)
        assertTrue(inCallStandard.toLogLine().contains("cellularUplinkInjectable=false"))
        assertTrue(inCallStandard.toUserSummary().contains("BLOCKED by Android"))
        assertTrue(inCallStandard.toUserSummary().contains("VoIP/SIP-PSTN bridge"))

        val headset = CallAudioBridge.evaluateUplinkCapabilities(
            audioMode = android.media.AudioManager.MODE_IN_CALL,
            isDefaultDialer = false,
            hasModifyPhoneState = false,
            hasCaptureAudioOutput = false,
            hasCallAudioInterception = false,
            speakerRouted = false,
            externalOutputActive = true,
            commDeviceLabel = "BT_SCO",
        )
        assertEquals(CallAudioBridge.CallAudioRouteState.EXTERNAL_HEADSET_BLOCKED, headset.routeState)

        val unconfirmed = CallAudioBridge.evaluateUplinkCapabilities(
            audioMode = android.media.AudioManager.MODE_IN_CALL,
            isDefaultDialer = false,
            hasModifyPhoneState = false,
            hasCaptureAudioOutput = false,
            hasCallAudioInterception = false,
            speakerRouted = false,
            externalOutputActive = false,
            commDeviceLabel = "EARPIECE",
        )
        assertEquals(CallAudioBridge.CallAudioRouteState.SPEAKER_UNCONFIRMED, unconfirmed.routeState)

        val silenced = CallAudioBridge.evaluateUplinkCapabilities(
            audioMode = android.media.AudioManager.MODE_IN_CALL,
            isDefaultDialer = false,
            hasModifyPhoneState = false,
            hasCaptureAudioOutput = false,
            hasCallAudioInterception = false,
            speakerRouted = true,
            externalOutputActive = false,
            commDeviceLabel = "BUILTIN_SPEAKER",
            uplinkSilenced = true,
        )
        assertEquals(CallAudioBridge.CallAudioRouteState.UPLINK_SILENCED, silenced.routeState)
    }

    @Test
    fun callMicSourcesExcludeVoiceCommunicationAndProvideClearLabels() {
        val callSources = app.shilex.android.audio.MicRecorder.CALL_SOURCES
        assertFalse(
            "VOICE_COMMUNICATION must not be used during active cellular calls to avoid disrupting uplink HAL",
            callSources.contains(android.media.MediaRecorder.AudioSource.VOICE_COMMUNICATION),
        )
        assertEquals(
            "VOICE_RECOGNITION",
            app.shilex.android.audio.MicRecorder.audioSourceLabel(android.media.MediaRecorder.AudioSource.VOICE_RECOGNITION),
        )
        assertEquals(
            "MIC",
            app.shilex.android.audio.MicRecorder.audioSourceLabel(android.media.MediaRecorder.AudioSource.MIC),
        )
        assertEquals(
            "VOICE_COMMUNICATION",
            app.shilex.android.audio.MicRecorder.audioSourceLabel(android.media.MediaRecorder.AudioSource.VOICE_COMMUNICATION),
        )
    }

    @Test
    fun busyCallEchoTailIsWideEnoughForSpeakerphoneLatency() {
        assertTrue(
            "Busy-call echo tail must be >= 350ms to prevent speakerphone reverb feedback",
            app.shilex.android.assistant.VoiceSession.BUSY_CALL_ECHO_TAIL_MS >= 350L,
        )
    }

    @Test
    fun callAiTalkIsDisabledForSilentAnswerMode() {
        assertFalse(
            "AI talking on cellular calls must remain disabled while remote uplink is blocked",
            BusyCallManager.CALL_AI_TALK_ENABLED,
        )
        assertFalse(app.shilex.android.local.LocalResult("done").silent)
        assertTrue(app.shilex.android.local.LocalResult("answered", silent = true).silent)
    }
}
