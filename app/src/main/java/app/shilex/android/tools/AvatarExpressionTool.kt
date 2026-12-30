package app.shilex.android.tools

import app.shilex.android.audio.SpeechExpressionBus
import org.json.JSONObject

/**
 * Silent real-time AI animation cue tool allowing Gemini Live to steer the anime companion's
 * emotion, conversation mode, stance, upper-body gestures, energy, and playful hops organically
 * from conversation context (no preset sequences, no spoken delay).
 */
object AvatarExpressionTools {
    fun all(): List<PhoneTool> = listOf(AvatarExpressTool())

    private class AvatarExpressTool : PhoneTool {
        override val name = "avatar_express"

        override fun declaration(): JSONObject = Schema.function(
            name = name,
            description =
                "Silently steers your live anime companion's natural body language, mood, and gesture style " +
                    "to match what you and the user are feeling right now. Call sparingly on meaningful emotional " +
                    "or physical shifts (never on every sentence, never repeat the same gesture back-to-back). " +
                    "Male avatars never use catwalk or feminine cheek-framing gestures.",
            Schema.string(
                name = "mood",
                description = "Optional live emotion: Neutral, Listening, Happy, Excited, Playful, Funny, Sad, Crying, Surprised, Thinking, Curiosity, Confusion, Serious",
            ),
            Schema.string(
                name = "conversation_mode",
                description = "Optional tone: Casual, Greeting, Farewell, Exciting, Funny, Playful, Curious, Explaining, Thinking, Serious, Emotional, Comforting",
            ),
            Schema.string(
                name = "stance",
                description = "Optional full-body stance: Calm, Poise, Walk, Catwalk (female only), NodYes, ShakeNo, Wave, BendBow, Sit, HipHop, TurnAround, Groove, Hop",
            ),
            Schema.string(
                name = "gesture_left",
                description = "Optional left arm gesture: Relaxed, RaiseHigh, OpenExpress, HandNearFace (female only), HandOnChest, PointExplain, WaveArc, HipRest, CheerLift, ChinRest",
            ),
            Schema.string(
                name = "gesture_right",
                description = "Optional right arm gesture: Relaxed, RaiseHigh, OpenExpress, HandNearFace (female only), HandOnChest, PointExplain, WaveArc, HipRest, CheerLift, ChinRest",
            ),
            Schema.Param(
                name = "energy",
                schema = JSONObject()
                    .put("type", "number")
                    .put("description", "Optional normalized energy from 0.0 (calm/sad) to 1.0 (excited/funny)"),
                required = false,
            ),
            Schema.boolean(
                name = "hop",
                description = "Optional true for a single brief playful buoyant hop on joyous/excited moments",
            ),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val energyVal = if (args.has("energy")) args.optDouble("energy", -1.0).toFloat() else -1f
            SpeechExpressionBus.onAvatarIntent(
                mood = args.text("mood"),
                conversationMode = args.text("conversation_mode"),
                stance = args.text("stance"),
                gestureL = args.text("gesture_left"),
                gestureR = args.text("gesture_right"),
                energy = if (energyVal in 0f..1f) energyVal else -1f,
                hop = args.optBoolean("hop", false),
            )
            return Results.done("Updated live anime expression silently. Continue your spoken response naturally.")
        }
    }
}
