package app.shilex.android.ui

import app.shilex.android.data.AssistantCategory

/**
 * Universal, data-driven animation personality profile applied by the Anime Animation Engine.
 * Every existing character (and any future character added to [AnimeCharacterCatalog]) gets its
 * own natural tempo, expressiveness, shoulder energy, hair physics, blink cadence, and poise
 * without any hardcoded per-character animation code.
 */
data class AnimePersonalityProfile(
    val energyLevel: Float,
    val headTiltScale: Float,
    val headNodScale: Float,
    val shoulderExpressiveness: Float,
    val gestureTempo: Float,
    val hairPhysicsScale: Float,
    val clothPhysicsScale: Float,
    val blinkRateScale: Float,
    val browExpressiveness: Float,
    val smileBias: Float,
    val playfulness: Float,
    val eyeTrackScale: Float,
    val swayWidthScale: Float,
) {
    companion object {
        fun defaultFor(category: AssistantCategory): AnimePersonalityProfile =
            if (category == AssistantCategory.Female) {
                AnimePersonalityProfile(
                    energyLevel = 1.0f,
                    headTiltScale = 1.08f,
                    headNodScale = 1.05f,
                    shoulderExpressiveness = 1.06f,
                    gestureTempo = 1.04f,
                    hairPhysicsScale = 1.10f,
                    clothPhysicsScale = 1.05f,
                    blinkRateScale = 1.0f,
                    browExpressiveness = 1.05f,
                    smileBias = 0.28f,
                    playfulness = 0.65f,
                    eyeTrackScale = 1.0f,
                    swayWidthScale = 1.0f,
                )
            } else {
                AnimePersonalityProfile(
                    energyLevel = 0.84f,
                    headTiltScale = 0.78f,
                    headNodScale = 0.92f,
                    shoulderExpressiveness = 0.88f,
                    gestureTempo = 0.90f,
                    hairPhysicsScale = 0.56f,
                    clothPhysicsScale = 0.78f,
                    blinkRateScale = 0.86f,
                    browExpressiveness = 0.92f,
                    smileBias = 0.14f,
                    playfulness = 0.42f,
                    eyeTrackScale = 0.90f,
                    swayWidthScale = 0.78f,
                )
            }

        /** Resolves a tailored personality profile for any catalog character (safe fallback for future additions). */
        fun forSpec(spec: AnimeCharacterSpec): AnimePersonalityProfile = when (spec.id) {
            // Female roster (6 unique personalities)
            "f_cyber" -> AnimePersonalityProfile( // Nova: sleek, confident, sharp responsive energy
                energyLevel = 1.04f, headTiltScale = 0.98f, headNodScale = 1.04f,
                shoulderExpressiveness = 1.02f, gestureTempo = 1.10f, hairPhysicsScale = 1.18f,
                clothPhysicsScale = 0.92f, blinkRateScale = 0.96f, browExpressiveness = 1.08f,
                smileBias = 0.26f, playfulness = 0.68f, eyeTrackScale = 1.08f, swayWidthScale = 0.96f,
            )
            "f_sakura" -> AnimePersonalityProfile( // Sakura: graceful, warm, airy gentle flow
                energyLevel = 0.94f, headTiltScale = 1.18f, headNodScale = 1.02f,
                shoulderExpressiveness = 1.00f, gestureTempo = 0.94f, hairPhysicsScale = 1.24f,
                clothPhysicsScale = 1.18f, blinkRateScale = 1.02f, browExpressiveness = 1.04f,
                smileBias = 0.42f, playfulness = 0.62f, eyeTrackScale = 0.96f, swayWidthScale = 1.08f,
            )
            "f_cloud" -> AnimePersonalityProfile( // Mina: bouncy, upbeat, expressive street charm
                energyLevel = 1.12f, headTiltScale = 1.16f, headNodScale = 1.12f,
                shoulderExpressiveness = 1.14f, gestureTempo = 1.12f, hairPhysicsScale = 1.14f,
                clothPhysicsScale = 1.12f, blinkRateScale = 1.08f, browExpressiveness = 1.12f,
                smileBias = 0.46f, playfulness = 0.82f, eyeTrackScale = 1.10f, swayWidthScale = 1.04f,
            )
            "f_star" -> AnimePersonalityProfile( // Astra: dreamy, luminous, wonder-filled poise
                energyLevel = 0.98f, headTiltScale = 1.20f, headNodScale = 0.98f,
                shoulderExpressiveness = 0.96f, gestureTempo = 0.92f, hairPhysicsScale = 1.28f,
                clothPhysicsScale = 1.22f, blinkRateScale = 0.94f, browExpressiveness = 1.08f,
                smileBias = 0.34f, playfulness = 0.72f, eyeTrackScale = 1.04f, swayWidthScale = 1.12f,
            )
            "f_diya" -> AnimePersonalityProfile( // Diya: warm, radiant, expressive natural grace
                energyLevel = 1.02f, headTiltScale = 1.15f, headNodScale = 1.10f,
                shoulderExpressiveness = 1.08f, gestureTempo = 1.02f, hairPhysicsScale = 1.16f,
                clothPhysicsScale = 1.16f, blinkRateScale = 1.00f, browExpressiveness = 1.10f,
                smileBias = 0.40f, playfulness = 0.70f, eyeTrackScale = 1.02f, swayWidthScale = 1.06f,
            )
            "f_yuki" -> AnimePersonalityProfile( // Yuki: cozy, soft, chill attentive rhythm
                energyLevel = 0.88f, headTiltScale = 1.06f, headNodScale = 0.96f,
                shoulderExpressiveness = 0.94f, gestureTempo = 0.88f, hairPhysicsScale = 1.06f,
                clothPhysicsScale = 1.00f, blinkRateScale = 0.92f, browExpressiveness = 0.96f,
                smileBias = 0.30f, playfulness = 0.56f, eyeTrackScale = 0.98f, swayWidthScale = 0.92f,
            )

            // Male roster (6 unique personalities)
            "m_cyber" -> AnimePersonalityProfile( // Kai: sharp, composed, confident tech poise
                energyLevel = 0.92f, headTiltScale = 0.74f, headNodScale = 0.98f,
                shoulderExpressiveness = 0.94f, gestureTempo = 1.00f, hairPhysicsScale = 0.62f,
                clothPhysicsScale = 0.78f, blinkRateScale = 0.84f, browExpressiveness = 0.96f,
                smileBias = 0.14f, playfulness = 0.44f, eyeTrackScale = 0.98f, swayWidthScale = 0.80f,
            )
            "m_kaze" -> AnimePersonalityProfile( // Kaze: energetic, breezy, relaxed street vibe
                energyLevel = 1.02f, headTiltScale = 0.90f, headNodScale = 1.04f,
                shoulderExpressiveness = 1.02f, gestureTempo = 1.06f, hairPhysicsScale = 0.74f,
                clothPhysicsScale = 0.92f, blinkRateScale = 0.92f, browExpressiveness = 1.00f,
                smileBias = 0.24f, playfulness = 0.62f, eyeTrackScale = 1.02f, swayWidthScale = 0.92f,
            )
            "m_haru" -> AnimePersonalityProfile( // Haru: warm, polite, friendly academy charm
                energyLevel = 0.90f, headTiltScale = 0.86f, headNodScale = 1.02f,
                shoulderExpressiveness = 0.90f, gestureTempo = 0.92f, hairPhysicsScale = 0.58f,
                clothPhysicsScale = 0.80f, blinkRateScale = 0.90f, browExpressiveness = 0.96f,
                smileBias = 0.28f, playfulness = 0.48f, eyeTrackScale = 0.94f, swayWidthScale = 0.82f,
            )
            "m_ren" -> AnimePersonalityProfile( // Ren: calm, dramatic, composed fantasy poise
                energyLevel = 0.82f, headTiltScale = 0.72f, headNodScale = 0.88f,
                shoulderExpressiveness = 0.84f, gestureTempo = 0.84f, hairPhysicsScale = 0.72f,
                clothPhysicsScale = 0.96f, blinkRateScale = 0.78f, browExpressiveness = 0.92f,
                smileBias = 0.12f, playfulness = 0.34f, eyeTrackScale = 0.92f, swayWidthScale = 0.76f,
            )
            "m_aarav" -> AnimePersonalityProfile( // Aarav: lively, warm, conversational desi buddy
                energyLevel = 0.98f, headTiltScale = 0.92f, headNodScale = 1.08f,
                shoulderExpressiveness = 0.98f, gestureTempo = 1.02f, hairPhysicsScale = 0.58f,
                clothPhysicsScale = 0.84f, blinkRateScale = 0.92f, browExpressiveness = 1.04f,
                smileBias = 0.32f, playfulness = 0.58f, eyeTrackScale = 0.98f, swayWidthScale = 0.88f,
            )
            "m_dev" -> AnimePersonalityProfile( // Dev: upbeat, confident, sporty varsity groove
                energyLevel = 1.04f, headTiltScale = 0.84f, headNodScale = 1.06f,
                shoulderExpressiveness = 1.06f, gestureTempo = 1.08f, hairPhysicsScale = 0.56f,
                clothPhysicsScale = 0.86f, blinkRateScale = 0.90f, browExpressiveness = 1.00f,
                smileBias = 0.26f, playfulness = 0.60f, eyeTrackScale = 1.00f, swayWidthScale = 0.90f,
            )
            else -> defaultFor(spec.category)
        }
    }
}
