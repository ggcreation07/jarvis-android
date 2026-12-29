package app.shilex.android.ui

import androidx.compose.ui.graphics.Color
import app.shilex.android.assistant.Phase
import app.shilex.android.data.AssistantCategory

/** Unified high-level companion states with smooth crossfading across every renderer mode. */
enum class AvatarState {
    Idle,
    Listening,
    Thinking,
    Speaking;

    companion object {
        fun fromPhase(phase: Phase): AvatarState = when (phase) {
            Phase.Off -> Idle
            Phase.Listening -> Listening
            Phase.Connecting -> Thinking
            Phase.Speaking -> Speaking
        }
    }
}

/** Renderer backend resolved cleanly per state (supports optional looping MP4/WebM clips + rigged fallback). */
enum class AvatarRenderMode {
    LoopingClip,
    RiggedMesh,
}

/**
 * Optional seamless looping MP4/WebM clip hooks per companion state.
 * When a clip path/URI is null or missing at runtime, [resolveMode] safely falls back
 * to [AvatarRenderMode.RiggedMesh] with zero crashes or blank frames.
 */
data class AvatarClipSet(
    val idleClip: String? = null,
    val listeningClip: String? = null,
    val thinkingClip: String? = null,
    val speakingClip: String? = null,
) {
    fun clipPathFor(state: AvatarState): String? = when (state) {
        AvatarState.Idle -> idleClip
        AvatarState.Listening -> listeningClip
        AvatarState.Thinking -> thinkingClip
        AvatarState.Speaking -> speakingClip
    }

    fun resolveMode(state: AvatarState, assetExists: (String) -> Boolean = { false }): AvatarRenderMode {
        val candidate = clipPathFor(state)?.takeIf { it.isNotBlank() } ?: return AvatarRenderMode.RiggedMesh
        return if (assetExists(candidate)) AvatarRenderMode.LoopingClip else AvatarRenderMode.RiggedMesh
    }
}

/** Per-character unique multi-stop gradient backdrop, cutout grading glow, and lighting finish. */
data class AvatarVisualTheme(
    val gradientTop: Color,
    val gradientMid: Color,
    val gradientBottom: Color,
    val glowTop: Color,
    val glowBottom: Color,
    val accentAura: Color,
    val rimGlowStrength: Float = 0.92f,
    val gradeContrast: Float = 1.08f,
    val gradeSaturation: Float = 1.14f,
    val gradeBrightness: Float = 3.0f,
    val lightAngleDeg: Float = 35f,
) {
    val backdropStops: List<Color>
        get() = listOf(gradientTop, gradientMid, gradientBottom)

    companion object {
        fun defaultFor(category: AssistantCategory): AvatarVisualTheme =
            if (category == AssistantCategory.Female) {
                AvatarVisualTheme(
                    gradientTop = Color(0xFF0A1026),
                    gradientMid = Color(0xFF1D2250),
                    gradientBottom = Color(0xFF142A47),
                    glowTop = Color(0xFF5CE1FF),
                    glowBottom = Color(0xFFC084FC),
                    accentAura = Color(0xFFF472B6),
                )
            } else {
                AvatarVisualTheme(
                    gradientTop = Color(0xFF08101E),
                    gradientMid = Color(0xFF11293C),
                    gradientBottom = Color(0xFF182542),
                    glowTop = Color(0xFF38BDF8),
                    glowBottom = Color(0xFF2DD4BF),
                    accentAura = Color(0xFF818CF8),
                )
            }
    }
}

/** Voice-sync sensitivity & kinematic tuning hooks shared across every character profile. */
data class AvatarVoiceHooks(
    val amplitudeGain: Float = 1.0f,
    val jawCoupling: Float = 0.16f,
    val blinkOnEmphasis: Boolean = true,
    val headNodOnProsody: Float = 1.0f,
    val glowReactsToVoice: Boolean = true,
)

/**
 * Shared reusable avatar configuration uniting identity, personality kinematics, pivot landmarks,
 * custom gradient backdrop + cutout glow palette, voice hooks, and optional looping clip hooks.
 */
data class AvatarConfig(
    val id: String,
    val spec: AnimeCharacterSpec,
    val personality: AnimePersonalityProfile,
    val visualTheme: AvatarVisualTheme,
    val clips: AvatarClipSet = AvatarClipSet(),
    val voiceHooks: AvatarVoiceHooks = AvatarVoiceHooks(),
    val proportionScale: Float = 1.0f,
    val motionIntensity: Float = 1.0f,
    val breathRateScale: Float = 1.0f,
)

/** Central registry returning unique tailored [AvatarConfig] instances for all 12 catalog characters. */
object AvatarConfigRegistry {
    fun forCharacter(spec: AnimeCharacterSpec): AvatarConfig {
        val personality = AnimePersonalityProfile.forSpec(spec)
        val theme = themeFor(spec)
        val voiceHooks = voiceHooksFor(spec)
        val breathScale = when (spec.id) {
            "f_yuki", "m_ren" -> 0.90f
            "f_cloud", "m_dev", "m_kaze" -> 1.08f
            "f_star", "f_sakura" -> 0.95f
            else -> 1.0f
        }
        val motionScale = personality.energyLevel.coerceIn(0.80f, 1.18f)
        return AvatarConfig(
            id = spec.id,
            spec = spec,
            personality = personality,
            visualTheme = theme,
            clips = AvatarClipSet(), // Ready for bundled/remote MP4/WebM clips; safely falls back to RiggedMesh.
            voiceHooks = voiceHooks,
            proportionScale = 1.0f,
            motionIntensity = motionScale,
            breathRateScale = breathScale,
        )
    }

    fun themeFor(spec: AnimeCharacterSpec): AvatarVisualTheme = when (spec.id) {
        // ── Female (6 distinct atmospheric worlds & grading glows) ──
        "f_cyber" -> AvatarVisualTheme( // Nova: electric cyber neon midnight
            gradientTop = Color(0xFF060B1E),
            gradientMid = Color(0xFF131D4A),
            gradientBottom = Color(0xFF0B2740),
            glowTop = Color(0xFF38E8FF),
            glowBottom = Color(0xFFB36BFF),
            accentAura = Color(0xFF22D3EE),
            rimGlowStrength = 1.02f,
            gradeContrast = 1.09f,
            gradeSaturation = 1.16f,
            gradeBrightness = 2.5f,
            lightAngleDeg = 28f,
        )
        "f_sakura" -> AvatarVisualTheme( // Sakura: twilight blossom rose dusk
            gradientTop = Color(0xFF241229),
            gradientMid = Color(0xFF562849),
            gradientBottom = Color(0xFF9E516B),
            glowTop = Color(0xFFFFA8CC),
            glowBottom = Color(0xFFFFD8A8),
            accentAura = Color(0xFFF472B6),
            rimGlowStrength = 0.96f,
            gradeContrast = 1.06f,
            gradeSaturation = 1.14f,
            gradeBrightness = 4.0f,
            lightAngleDeg = 42f,
        )
        "f_cloud" -> AvatarVisualTheme( // Mina: breezy sky periwinkle & soft peach
            gradientTop = Color(0xFF13223C),
            gradientMid = Color(0xFF2A4A75),
            gradientBottom = Color(0xFF5B6D9A),
            glowTop = Color(0xFF7DD3FC),
            glowBottom = Color(0xFFFDA4AF),
            accentAura = Color(0xFF67E8F9),
            rimGlowStrength = 0.94f,
            gradeContrast = 1.06f,
            gradeSaturation = 1.15f,
            gradeBrightness = 4.0f,
            lightAngleDeg = 32f,
        )
        "f_star" -> AvatarVisualTheme( // Astra: deep celestial cosmos gold & violet
            gradientTop = Color(0xFF070820),
            gradientMid = Color(0xFF21174E),
            gradientBottom = Color(0xFF12234C),
            glowTop = Color(0xFFFDE047),
            glowBottom = Color(0xFFA78BFA),
            accentAura = Color(0xFF818CF8),
            rimGlowStrength = 1.04f,
            gradeContrast = 1.09f,
            gradeSaturation = 1.18f,
            gradeBrightness = 2.0f,
            lightAngleDeg = 48f,
        )
        "f_diya" -> AvatarVisualTheme( // Diya: warm festive amber maroon & velvet teal
            gradientTop = Color(0xFF24101D),
            gradientMid = Color(0xFF5C2832),
            gradientBottom = Color(0xFF2B3F4F),
            glowTop = Color(0xFFFBBF24),
            glowBottom = Color(0xFFFB7185),
            accentAura = Color(0xFF34D399),
            rimGlowStrength = 0.98f,
            gradeContrast = 1.07f,
            gradeSaturation = 1.16f,
            gradeBrightness = 3.5f,
            lightAngleDeg = 38f,
        )
        "f_yuki" -> AvatarVisualTheme( // Yuki: frosty arctic twilight & pearl mist
            gradientTop = Color(0xFF0E1A2A),
            gradientMid = Color(0xFF1E3B57),
            gradientBottom = Color(0xFF3D6480),
            glowTop = Color(0xFFBAE6FD),
            glowBottom = Color(0xFF818CF8),
            accentAura = Color(0xFFE0F2FE),
            rimGlowStrength = 0.94f,
            gradeContrast = 1.07f,
            gradeSaturation = 1.12f,
            gradeBrightness = 3.5f,
            lightAngleDeg = 22f,
        )

        // ── Male (6 distinct atmospheric worlds & grading glows) ──
        "m_cyber" -> AvatarVisualTheme( // Kai: sleek carbon obsidian & electric cyan
            gradientTop = Color(0xFF050C17),
            gradientMid = Color(0xFF0E2938),
            gradientBottom = Color(0xFF132238),
            glowTop = Color(0xFF22D3EE),
            glowBottom = Color(0xFF3B82F6),
            accentAura = Color(0xFF2DD4BF),
            rimGlowStrength = 1.00f,
            gradeContrast = 1.10f,
            gradeSaturation = 1.15f,
            gradeBrightness = 2.5f,
            lightAngleDeg = 26f,
        )
        "m_kaze" -> AvatarVisualTheme( // Kaze: urban street slate & mint breeze
            gradientTop = Color(0xFF101B26),
            gradientMid = Color(0xFF223C4C),
            gradientBottom = Color(0xFF1D4F5E),
            glowTop = Color(0xFF5EEAD4),
            glowBottom = Color(0xFFFBBF24),
            accentAura = Color(0xFF38BDF8),
            rimGlowStrength = 0.95f,
            gradeContrast = 1.08f,
            gradeSaturation = 1.14f,
            gradeBrightness = 3.0f,
            lightAngleDeg = 34f,
        )
        "m_haru" -> AvatarVisualTheme( // Haru: golden-hour lavender & soft apricot
            gradientTop = Color(0xFF181C33),
            gradientMid = Color(0xFF37355E),
            gradientBottom = Color(0xFF6B4D5C),
            glowTop = Color(0xFFFCD34D),
            glowBottom = Color(0xFF93C5FD),
            accentAura = Color(0xFFFDA4AF),
            rimGlowStrength = 0.92f,
            gradeContrast = 1.06f,
            gradeSaturation = 1.13f,
            gradeBrightness = 3.5f,
            lightAngleDeg = 44f,
        )
        "m_ren" -> AvatarVisualTheme( // Ren: dramatic midnight crimson & royal indigo
            gradientTop = Color(0xFF0E0816),
            gradientMid = Color(0xFF2C132D),
            gradientBottom = Color(0xFF1C2038),
            glowTop = Color(0xFFFB7185),
            glowBottom = Color(0xFF818CF8),
            accentAura = Color(0xFFC084FC),
            rimGlowStrength = 1.00f,
            gradeContrast = 1.10f,
            gradeSaturation = 1.16f,
            gradeBrightness = 2.0f,
            lightAngleDeg = 40f,
        )
        "m_aarav" -> AvatarVisualTheme( // Aarav: sunset terracotta & deep slate dusk
            gradientTop = Color(0xFF1B1118),
            gradientMid = Color(0xFF4C2A2E),
            gradientBottom = Color(0xFF2B3B54),
            glowTop = Color(0xFFFB923C),
            glowBottom = Color(0xFF2DD4BF),
            accentAura = Color(0xFFFDE047),
            rimGlowStrength = 0.95f,
            gradeContrast = 1.07f,
            gradeSaturation = 1.14f,
            gradeBrightness = 3.0f,
            lightAngleDeg = 36f,
        )
        "m_dev" -> AvatarVisualTheme( // Dev: energetic varsity cobalt & coral dusk
            gradientTop = Color(0xFF0A1228),
            gradientMid = Color(0xFF1A3462),
            gradientBottom = Color(0xFF3E2949),
            glowTop = Color(0xFF60A5FA),
            glowBottom = Color(0xFFFB7185),
            accentAura = Color(0xFF38BDF8),
            rimGlowStrength = 0.98f,
            gradeContrast = 1.09f,
            gradeSaturation = 1.16f,
            gradeBrightness = 3.0f,
            lightAngleDeg = 30f,
        )
        else -> AvatarVisualTheme.defaultFor(spec.category)
    }

    private fun voiceHooksFor(spec: AnimeCharacterSpec): AvatarVoiceHooks = when (spec.category) {
        AssistantCategory.Female -> AvatarVoiceHooks(
            amplitudeGain = 1.04f,
            jawCoupling = 0.16f,
            blinkOnEmphasis = true,
            headNodOnProsody = 1.05f,
            glowReactsToVoice = true,
        )
        AssistantCategory.Male -> AvatarVoiceHooks(
            amplitudeGain = 0.96f,
            jawCoupling = 0.14f,
            blinkOnEmphasis = true,
            headNodOnProsody = 0.94f,
            glowReactsToVoice = true,
        )
    }
}
