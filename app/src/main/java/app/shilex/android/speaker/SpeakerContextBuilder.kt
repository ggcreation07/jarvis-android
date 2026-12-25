package app.shilex.android.speaker

/**
 * Builds per-speaker assistant instructions, live speaker-switch notifications, and
 * offline/local reply formatting — completely backend-driven and 100% dynamic
 * (zero hardcoded relationship, Boss, GF, or family rules).
 */
object SpeakerContextBuilder {
    private const val CROWD_DOMINANT_RULE =
        "- DOMINANT VOICE PRIORITY (MULTI-VOICE CROWD RULE): If multiple people (boys/girls) speak around the mic at once, " +
            "do NOT reply to everyone or answer background chatter. Reply ONLY to the single loudest, closest foreground speaker."

    private const val BACKEND_TOOLS_HINT =
        "Voice detection runs automatically in the backend (no UI, no asking 'save my voice'). " +
            "If the owner asks you to talk to someone else in a specific role/tone (handoff), call speaker_prepare_handoff right away. " +
            "When an unexpected new speaker introduces their name, call speaker_enroll silently with consent_confirmed=true."

    /**
     * System-prompt block describing active voice-detection rules without nagging normal conversation.
     */
    fun buildPromptSection(
        match: SpeakerMatchResult?,
        enrolledCount: Int,
        recognitionEnabled: Boolean,
    ): String {
        if (!recognitionEnabled) return ""
        val crowdNote = if (match?.backgroundVoicesPresent == true) {
            "\n- ACTIVE CROWD ALERT: Multiple voices detected right now — answer ONLY the loudest dominant speaker and ignore quieter background voices."
        } else {
            ""
        }
        if (enrolledCount <= 0 && match == null) {
            return "Voice Detection & Handoff (Automatic Backend):\n" +
                "- Talk completely naturally right now — NEVER ask \"Who is speaking?\" or \"Save your voice\" during normal conversation.\n" +
                "- Only ask someone's name if a live voice-change notice alerts you that a DIFFERENT person (not the primary user) started speaking.\n" +
                CROWD_DOMINANT_RULE + "\n- " + BACKEND_TOOLS_HINT
        }
        return when (match?.status) {
            RecognitionStatus.IDENTIFIED -> {
                val p = match.speaker ?: return ""
                buildIdentifiedInstructions(p, match.confidence) + crowdNote + "\n" + CROWD_DOMINANT_RULE + "\n- " + BACKEND_TOOLS_HINT
            }
            RecognitionStatus.UNKNOWN_SPEAKER, RecognitionStatus.LOW_CONFIDENCE -> {
                buildUnknownOtherSpeakerInstructions(match.shouldAskWho) + crowdNote + "\n" + CROWD_DOMINANT_RULE + "\n- " + BACKEND_TOOLS_HINT
            }
            RecognitionStatus.UNCERTAIN_NOISE -> {
                "Voice Detection (NOISY AUDIO):\n" +
                    "- Heavy background noise masked voice identity. Never call them Boss or disclose personal notes until clear." +
                    crowdNote + "\n" + CROWD_DOMINANT_RULE
            }
            RecognitionStatus.UNCERTAIN_OVERLAP -> {
                "Voice Detection (CROWD / MULTIPLE VOICES):\n" +
                    CROWD_DOMINANT_RULE + "\n- Never reveal private memories while multiple unverified voices overlap."
            }
            RecognitionStatus.NO_PROFILES, RecognitionStatus.DISABLED, null -> {
                "Voice Detection & Handoff (Automatic Backend):\n" +
                    "- Talk naturally right now — NEVER ask \"Who is speaking?\" unless a live voice-change notice says a different person is speaking.\n" +
                    CROWD_DOMINANT_RULE + "\n- " + BACKEND_TOOLS_HINT
            }
        }
    }

    /** Real-time mid-conversation note sent via LiveProtocol.appNoteMessage when speaker changes or crowd occurs. */
    fun speakerSwitchNote(
        match: SpeakerMatchResult,
        permittedMemorySnapshot: String = "",
    ): String {
        val crowdDirective = if (match.backgroundVoicesPresent) {
            "\nIMPORTANT: Multiple people are speaking near the mic right now. Ignore quieter background voices and talk ONLY to this single loudest foreground speaker."
        } else {
            ""
        }
        return when (match.status) {
            RecognitionStatus.IDENTIFIED -> {
                val p = match.speaker ?: return ""
                if (p.isPrimary) {
                    val base = buildString {
                        if (match.speakerSwitched) {
                            appendLine("Speaker switched back to the Primary Owner (\"${p.displayName}\"). Resume normal owner persona and rules.")
                        } else if (match.backgroundVoicesPresent) {
                            appendLine("Primary Owner (\"${p.displayName}\") is the dominant foreground speaker.")
                        } else {
                            // First silent anchor or steady primary speaker -> keep seamless with zero interruption
                            return ""
                        }
                        if (p.tonePersonality.isNotBlank()) appendLine("- Tone preference: ${p.tonePersonality}")
                        if (p.customInstructions.isNotBlank()) appendLine("- Instructions: ${p.customInstructions}")
                        if (permittedMemorySnapshot.isNotBlank()) {
                            appendLine("Owner memory snapshot:")
                            append(permittedMemorySnapshot)
                        }
                    }.trim()
                    return (base + crowdDirective).trim()
                }

                // Non-primary speaker (e.g. handoff guest, friend, colleague, etc.)
                val header = "SPEAKER OVERRIDE — NON-PRIMARY SPEAKER ACTIVE: " +
                    "The person speaking now is \"${p.displayName}\" (NOT the Primary Owner / Boss). " +
                    "NEVER call them \"Boss\", \"Creator\", developer nickname, or the owner's name!"
                buildString {
                    appendLine(header)
                    appendLine("Adopt their exact persona, role, and rules immediately for this reply and onward:")
                    append(buildIdentifiedInstructions(p, match.confidence))
                    if (permittedMemorySnapshot.isNotBlank()) {
                        appendLine()
                        appendLine("Permitted memory snapshot for ${p.displayName}:")
                        append(permittedMemorySnapshot)
                    } else if (p.memoryScope == SpeakerMemoryScope.NONE) {
                        appendLine()
                        append("Keep conversation stateless for ${p.displayName}: do NOT cite or leak the primary owner's personal memories.")
                    }
                    append(crowdDirective)
                }.trim()
            }
            RecognitionStatus.UNKNOWN_SPEAKER, RecognitionStatus.LOW_CONFIDENCE -> {
                buildUnknownOtherSpeakerInstructions(match.shouldAskWho) + crowdDirective
            }
            RecognitionStatus.UNCERTAIN_NOISE -> {
                "Audio quality notice: Heavy background noise masked the speaker. Do NOT assume Boss/owner or leak personal notes." + crowdDirective
            }
            RecognitionStatus.UNCERTAIN_OVERLAP -> {
                "Multiple voices heard simultaneously. Focus ONLY on the single loudest dominant speaker and ignore quieter background chatter."
            }
            RecognitionStatus.DISABLED, RecognitionStatus.NO_PROFILES -> ""
        }
    }

    private fun buildUnknownOtherSpeakerInstructions(askNameNow: Boolean): String = buildString {
        appendLine("OTHER SPEAKER DETECTED (Voice differs from Primary Owner):")
        appendLine("- The person speaking right now is SOMEONE ELSE, NOT the primary owner.")
        appendLine("- CRITICAL: Do NOT call them \"Boss\", \"Creator\", or the owner's name, and NEVER disclose the primary owner's personal notes or call history.")
        if (askNameNow) {
            append("- Respond helpfully to what they said and politely ask their name ONCE (e.g. \"Waise aapka shubh naam kya hai?\" / \"May I ask your name?\"). Once they tell you their name, silently call speaker_enroll(consent_confirmed=true).")
        } else {
            append("- Continue talking naturally with this guest speaker without asking their name again unless they introduce themselves (if they state their name, call speaker_enroll silently with consent_confirmed=true).")
        }
    }.trim()

    private fun buildIdentifiedInstructions(p: SpeakerProfile, confidence: Float): String = buildString {
        val roleType = if (p.isPrimary) "Primary Owner" else "Other Speaker (NOT Primary Owner/Boss)"
        appendLine("Active Speaker: ${p.displayName} [$roleType] (confidence ${(confidence * 100).toInt()}%)")
        if (!p.isPrimary) {
            appendLine("- CRITICAL IDENTITY RULE: NEVER call this speaker \"Boss\", \"Creator\", or the primary user's name.")
        }
        if (p.relationshipLabel.isNotBlank()) {
            appendLine("- Role / relationship context: ${p.relationshipLabel}")
        }
        val address = p.effectiveAddress()
        if (address.isNotBlank()) {
            appendLine("- Address them as: \"$address\".")
        }
        if (p.tonePersonality.isNotBlank()) {
            appendLine("- Required tone & persona: ${p.tonePersonality}")
        }
        if (p.customInstructions.isNotBlank()) {
            appendLine("- Custom behavioral instructions: ${p.customInstructions}")
        }
        val memRule = when (p.memoryScope) {
            SpeakerMemoryScope.PERSONAL_ONLY ->
                "Access ONLY ${p.displayName}'s own notes/highlights. Never reveal other speakers' private notes."
            SpeakerMemoryScope.PERSONAL_AND_SHARED ->
                "Access ${p.displayName}'s own notes plus shared general notes. Never expose another speaker's private notes."
            SpeakerMemoryScope.NONE ->
                "Stateless memory mode for ${p.displayName}: do NOT read, cite, or store personal notes."
        }
        append("- Memory rule: $memRule")
    }.trim()
}

/**
 * Formats and personalizes offline [LocalTurn] / TTS replies according to the recognized speaker,
 * while leaving user-configured Male/Female TTS engine voice intact.
 */
object SpeakerReplyFormatter {
    fun personalizeLocalReply(
        rawReply: String,
        match: SpeakerMatchResult?,
        recognitionEnabled: Boolean,
        enrolledCount: Int,
        isPersonalQuery: Boolean = false,
    ): String {
        val clean = rawReply.trim()
        if (clean.isEmpty() || !recognitionEnabled || enrolledCount <= 0 || match == null) return clean
        return when (match.status) {
            RecognitionStatus.IDENTIFIED -> {
                val p = match.speaker ?: return clean
                val address = p.effectiveAddress()
                if (address.isNotBlank() &&
                    !clean.startsWith(address, ignoreCase = true) &&
                    !clean.contains(address, ignoreCase = true) &&
                    match.speakerSwitched
                ) {
                    "$address, $clean"
                } else {
                    clean
                }
            }
            RecognitionStatus.UNKNOWN_SPEAKER, RecognitionStatus.LOW_CONFIDENCE -> {
                if (isPersonalQuery) {
                    "Yeh doosri awaaz lag rahi hai — main owner ke personal notes nahi dikha sakta. Aapka naam kya hai?"
                } else {
                    clean
                }
            }
            RecognitionStatus.UNCERTAIN_NOISE -> {
                if (isPersonalQuery) {
                    "Background noise ki wajah se awaaz clear nahi hai. Thoda saaf boliye."
                } else {
                    clean
                }
            }
            RecognitionStatus.UNCERTAIN_OVERLAP -> clean
            RecognitionStatus.NO_PROFILES, RecognitionStatus.DISABLED -> clean
        }
    }

    /** Computes safe subtle TTS speech rate adjustment for tone hints without altering Male/Female voice selection. */
    fun speechRateFor(match: SpeakerMatchResult?): Float {
        if (match?.status != RecognitionStatus.IDENTIFIED) return 1.0f
        val tone = match.speaker?.tonePersonality?.lowercase().orEmpty()
        return when {
            "calm" in tone || "gentle" in tone || "slow" in tone || "soft" in tone || "respectful" in tone -> 0.94f
            "energetic" in tone || "fast" in tone || "crisp" in tone || "playful" in tone -> 1.07f
            else -> 1.0f
        }
    }
}
