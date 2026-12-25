package app.shilex.android.tools

import app.shilex.android.speaker.PendingSpeakerHandoff
import app.shilex.android.speaker.RecognitionStatus
import app.shilex.android.speaker.SpeakerMemoryScope
import app.shilex.android.speaker.SpeakerRecognitionCoordinator
import org.json.JSONObject

/**
 * Pure-backend voice tools for conversational speaker handoffs, automatic voice binding,
 * updates, deletion, and status — zero UI required.
 */
object SpeakerTools {
    fun all(): List<PhoneTool> = listOf(PrepareHandoff, Enroll, Update, Delete, Status)

    private object PrepareHandoff : PhoneTool {
        override val name = "speaker_prepare_handoff"

        override fun declaration() = Schema.function(
            name,
            "Arms JARVIS when the primary user asks to talk to another person in a specific role/persona/tone " +
                "(e.g. 'talk to my friend/partner/colleague/family as X'). The next different voice that speaks is " +
                "automatically bound to that persona without calling them Boss or leaking owner memory.",
            Schema.string("display_name", "Optional name of the other person if mentioned (e.g. Sneha, Kabir)."),
            Schema.string("relationship_label", "Optional relationship/role label requested by the user."),
            Schema.string("address_style", "How JARVIS should address that person (never Boss unless requested)."),
            Schema.string("tone_personality", "Requested persona, roleplay style, or tone while talking to them."),
            Schema.string("custom_instructions", "Specific behavior/instructions while talking to this other speaker.", required = true),
            Schema.string(
                "memory_scope",
                "Memory isolation for this other speaker (defaults to 'none' so owner memory stays private).",
                choices = listOf(
                    SpeakerMemoryScope.NONE.id,
                    SpeakerMemoryScope.PERSONAL_ONLY.id,
                    SpeakerMemoryScope.PERSONAL_AND_SHARED.id,
                ),
            ),
            Schema.boolean(
                "speaker_already_speaking",
                "Set true ONLY if the other person ALREADY started speaking right before this call.",
            ),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val instructions = args.text("custom_instructions")
            val name = args.text("display_name")
            val rel = args.text("relationship_label")
            val tone = args.text("tone_personality")
            val addr = args.text("address_style")
            val scopeRaw = args.text("memory_scope")
            val scope = if (scopeRaw.isNotEmpty()) SpeakerMemoryScope.fromId(scopeRaw) else SpeakerMemoryScope.NONE

            val handoff = PendingSpeakerHandoff(
                displayName = name,
                relationshipLabel = rel,
                addressStyle = addr,
                tonePersonality = tone,
                customInstructions = instructions,
                memoryScope = scope,
            )
            val bound = SpeakerRecognitionCoordinator.get(host.context).prepareHandoff(
                handoff = handoff,
                bindCurrentNonPrimaryImmediately = args.optBoolean("speaker_already_speaking", false),
            )
            return if (bound != null) {
                Results.done(
                    "Bound active speaker to '${bound.displayName}' right away. Never call them Boss; follow: $instructions",
                )
            } else {
                val targetLabel = name.ifBlank { rel.ifBlank { "the other person" } }
                Results.done(
                    "Handoff armed for $targetLabel. As soon as a different voice speaks next, JARVIS will switch to their persona and NOT call them Boss.",
                )
            }
        }
    }

    private object Enroll : PhoneTool {
        override val name = "speaker_enroll"

        override fun declaration() = Schema.function(
            name,
            "Associates the current active voice with a speaker name/profile using buffered session audio. " +
                "Call automatically when an unexpected other speaker tells you their name, or when asked to save a voice with consent.",
            Schema.string("display_name", "The speaker's name, e.g. Rahul, Sneha.", required = true),
            Schema.boolean("consent_confirmed", "True when the speaker introduced themselves or gave consent to recognize them."),
            Schema.string("relationship_label", "Optional user-defined relationship/role label."),
            Schema.string("address_style", "Optional preferred way JARVIS should address this speaker."),
            Schema.string("tone_personality", "Optional preferred tone/personality for this speaker."),
            Schema.string("custom_instructions", "Optional per-speaker instructions when this speaker is talking."),
            Schema.string(
                "memory_scope",
                "Memory isolation policy for this speaker.",
                choices = listOf(
                    SpeakerMemoryScope.PERSONAL_ONLY.id,
                    SpeakerMemoryScope.PERSONAL_AND_SHARED.id,
                    SpeakerMemoryScope.NONE.id,
                ),
            ),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val consent = args.optBoolean("consent_confirmed", false)
            if (!consent) {
                return Results.failed(
                    "consent_required",
                    "Only save a voice profile once the speaker introduces themselves or consents.",
                )
            }
            val displayName = args.text("display_name")
            if (displayName.isEmpty()) {
                return Results.failed("empty_name", "Ask the speaker what name to use.")
            }
            val scopeRaw = args.text("memory_scope")
            val scope = if (scopeRaw.isNotEmpty()) SpeakerMemoryScope.fromId(scopeRaw) else SpeakerMemoryScope.PERSONAL_ONLY
            val coord = SpeakerRecognitionCoordinator.get(host.context)
            return when (
                val outcome = coord.enrollCurrentVoice(
                    displayName = displayName,
                    consentGranted = true,
                    relationshipLabel = args.text("relationship_label"),
                    addressStyle = args.text("address_style"),
                    tonePersonality = args.text("tone_personality"),
                    customInstructions = args.text("custom_instructions"),
                    memoryScope = scope,
                )
            ) {
                is SpeakerRecognitionCoordinator.EnrollOutcome.Saved -> {
                    val p = outcome.profile
                    Results.done(
                        "Remembered voice for ${p.displayName} locally (${p.embeddings.size} sample(s), memory=${p.memoryScope.id}). Never call them Boss unless they are Primary Owner.",
                    )
                }
                is SpeakerRecognitionCoordinator.EnrollOutcome.Failed -> {
                    Results.failed(outcome.code, outcome.message)
                }
            }
        }
    }

    private object Update : PhoneTool {
        override val name = "speaker_update"

        override fun declaration() = Schema.function(
            name,
            "Edits or renames an enrolled speaker profile's name, custom relationship label, address style, tone, custom instructions, or memory scope.",
            Schema.string("target_name", "Existing speaker name/ID to edit, or 'current' for the currently identified speaker.", required = true),
            Schema.string("new_name", "Optional renamed display name."),
            Schema.string("relationship_label", "Optional updated relationship/role label."),
            Schema.string("address_style", "Optional updated address style."),
            Schema.string("tone_personality", "Optional updated tone/personality."),
            Schema.string("custom_instructions", "Optional updated per-speaker instructions."),
            Schema.string(
                "memory_scope",
                "Optional updated memory scope.",
                choices = listOf(
                    SpeakerMemoryScope.PERSONAL_ONLY.id,
                    SpeakerMemoryScope.PERSONAL_AND_SHARED.id,
                    SpeakerMemoryScope.NONE.id,
                ),
            ),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val coord = SpeakerRecognitionCoordinator.get(host.context)
            val rawTarget = args.text("target_name")
            val resolvedTarget = if (rawTarget.equals("current", ignoreCase = true)) {
                coord.activeMatch.value?.speaker?.id
                    ?: return Results.failed("no_active_speaker", "No active speaker profile identified right now.")
            } else {
                rawTarget
            }
            val scope = args.text("memory_scope").takeIf { it.isNotEmpty() }?.let { SpeakerMemoryScope.fromId(it) }
            val updated = coord.updateSpeaker(
                targetQuery = resolvedTarget,
                newName = args.text("new_name").takeIf { args.has("new_name") && it.isNotEmpty() },
                relationshipLabel = if (args.has("relationship_label")) args.text("relationship_label") else null,
                addressStyle = if (args.has("address_style")) args.text("address_style") else null,
                tonePersonality = if (args.has("tone_personality")) args.text("tone_personality") else null,
                customInstructions = if (args.has("custom_instructions")) args.text("custom_instructions") else null,
                memoryScope = scope,
            ) ?: return Results.failed("not_found", "No speaker profile matched '$rawTarget'.")

            return Results.done(
                "Updated speaker '${updated.displayName}' (address='${updated.effectiveAddress()}', memory=${updated.memoryScope.id}).",
            )
        }
    }

    private object Delete : PhoneTool {
        override val name = "speaker_delete"

        override fun declaration() = Schema.function(
            name,
            "Deletes a local speaker voiceprint profile (and optionally their personal saved notes/highlights). Call only after user confirmation.",
            Schema.string("target_name", "Name or ID of the speaker profile to delete.", required = true),
            Schema.boolean("delete_personal_memory", "If true (default), also clears saved notes tagged exclusively to this speaker."),
            Schema.boolean("confirmed", "True ONLY if the user explicitly asked/confirmed to delete this profile."),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            if (!args.optBoolean("confirmed", false)) {
                return Results.failed("confirmation_required", "Ask the user to confirm deleting that speaker profile first.")
            }
            val target = args.text("target_name")
            if (target.isEmpty()) {
                return Results.failed("empty_name", "Ask which speaker profile to delete.")
            }
            val clearMemory = args.optBoolean("delete_personal_memory", true)
            val deleted = SpeakerRecognitionCoordinator.get(host.context)
                .deleteSpeaker(target, alsoDeletePersonalMemory = clearMemory)
                ?: return Results.failed("not_found", "No speaker profile matched '$target'.")
            val memNote = if (clearMemory) " and their personal notes" else ""
            return Results.done("Deleted voice profile for ${deleted.displayName}$memNote from this phone.")
        }
    }

    private object Status : PhoneTool {
        override val name = "speaker_status"

        override fun declaration() = Schema.function(
            name,
            "Checks who is currently speaking according to on-device voice detection and lists remembered speaker names.",
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val coord = SpeakerRecognitionCoordinator.get(host.context)
            val profiles = coord.profiles.value
            val active = coord.activeMatch.value
            val activeDesc = when (active?.status) {
                RecognitionStatus.IDENTIFIED ->
                    "Identified: ${active.speaker?.displayName} (${(active.confidence * 100).toInt()}%, primary=${active.isPrimarySpeaker})"
                RecognitionStatus.UNKNOWN_SPEAKER -> "Different / unknown speaker (not primary owner)"
                RecognitionStatus.LOW_CONFIDENCE -> "Uncertain / low confidence (${(active.confidence * 100).toInt()}%)"
                RecognitionStatus.UNCERTAIN_NOISE -> "Unclear due to background noise"
                RecognitionStatus.UNCERTAIN_OVERLAP -> "Multiple voices detected"
                RecognitionStatus.NO_PROFILES -> "Default mode (awaiting first clear voice anchor)"
                RecognitionStatus.DISABLED -> "Speaker detection disabled"
                null -> "Awaiting spoken audio"
            }
            val listDesc = if (profiles.isEmpty()) {
                "Remembered speakers: none yet."
            } else {
                "Remembered speakers (${profiles.size}): " + profiles.joinToString("; ") { p ->
                    val role = if (p.isPrimary) "Primary" else p.relationshipLabel.ifBlank { "Guest" }
                    "${p.displayName} [$role] (samples=${p.embeddings.size}, memory=${p.memoryScope.id})"
                }
            }
            return Results.done("$activeDesc. $listDesc Model: ${coord.modelInfo.modelName} (${coord.modelInfo.embeddingDim}-D, offline).")
        }
    }
}
