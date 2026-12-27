package app.shilex.android.ui

import androidx.annotation.DrawableRes
import androidx.compose.ui.graphics.Color
import app.shilex.android.R
import app.shilex.android.data.AssistantCategory

/** Normalized rectangle `[0f, 1f]` tightly wrapping just the mouth/lips for crisp artifact-free lip-sync. */
data class MouthOverlayRect(
    val left: Float,
    val right: Float,
    val top: Float,
    val bottom: Float,
)

/** Normalized rectangle `[0f, 1f]` tightly wrapping both eyes for crisp blink crossfades. */
data class EyesOverlayRect(
    val left: Float,
    val right: Float,
    val top: Float,
    val bottom: Float,
)

/** Describes how outer hair strands sway while keeping face, shoulders, and outfit rock-steady. */
enum class HairLayout {
    /** Asymmetric flowing left hair with raised right sleeve/hand (Cyber Nova). */
    CyberLeftFlow,
    /** Symmetrical flowing hair flanking both sides of the face (Sakura, Mina, Astra). */
    SymmetricLongHair,
    /** Upper windswept left/right hair tufts above steady collar & jacket (all Male avatars). */
    UpperHairTufts,
}

/** Atmospheric theme used for full-screen non-transparent scenic backgrounds and subtle particles. */
enum class BackdropTheme {
    Cyber,
    Sakura,
    Fantasy,
    Street,
    Warm,
}

/** Stylized cel-shaded lower-body garment silhouette matching each character's top outfit. */
enum class LowerBodyStyle {
    CyberSuit,
    PleatedSkirt,
    StreetJoggers,
    FantasyTunic,
    CasualDenim,
}

/** Character-matched color palette for seamless waist-to-shoe full-body rendering. */
data class OutfitPalette(
    val waistHemColor: Color,
    val lowerGarmentColor: Color,
    val trimColor: Color,
    val shoeColor: Color,
    val skinTone: Color = Color(0xFFF6D5C0),
)

/** Complete catalog entry for one selectable glowing transparent anime avatar character. */
data class AnimeCharacterSpec(
    val id: String,
    val category: AssistantCategory,
    val name: String,
    val styleTag: String,
    @param:DrawableRes val idleRes: Int,
    @param:DrawableRes val talkRes: Int,
    @param:DrawableRes val blinkRes: Int,
    @param:DrawableRes val backgroundRes: Int,
    val backdropTheme: BackdropTheme,
    val glowPrimary: Color,
    val glowSecondary: Color,
    val eyeY: Float,
    val leftEyeX: Float,
    val rightEyeX: Float,
    /** Vertical collar/neck bending joint fraction `[0f, 1f]` for continuous mesh articulation. */
    val neckJointY: Float,
    /** Horizontal neck pivot X fraction `[0f, 1f]`. */
    val neckPivotX: Float,
    /** Tight eyes box used for blink crossfade without disturbing mouth or cheeks. */
    val eyesOverlay: EyesOverlayRect,
    /** Tight mouth box used for lip-sync crossfade without ghosting eyes or cheeks. */
    val mouthOverlay: MouthOverlayRect,
    val hairLayout: HairLayout,
    val lowerStyle: LowerBodyStyle = LowerBodyStyle.CasualDenim,
    val outfit: OutfitPalette = OutfitPalette(
        waistHemColor = Color(0xFF1E293B),
        lowerGarmentColor = Color(0xFF1E293B),
        trimColor = Color(0xFF38BDF8),
        shoeColor = Color(0xFF0F172A),
    ),
)

/**
 * Curated roster of 6 Female and 6 Male youthful (~19-20yo) glowing transparent anime characters
 * spanning diverse styles (Cyber, Classic, Street, Fantasy, Desi Fusion, Hoodie, Academy, Desi Casual, Varsity) —
 * all pixel-locked with matching idle, talking, and blinking frames plus exact head/neck/eyes/mouth rig coordinates.
 */
object AnimeCharacterCatalog {
    const val DEFAULT_FEMALE_ID = "f_cyber"
    const val DEFAULT_MALE_ID = "m_cyber"

    val all: List<AnimeCharacterSpec> = listOf(
        // ── Female (6 distinct styles) ──
        AnimeCharacterSpec(
            id = "f_cyber",
            category = AssistantCategory.Female,
            name = "Nova",
            styleTag = "Cyber",
            idleRes = R.drawable.img_cyber_f_idle_1797774185172,
            talkRes = R.drawable.img_cyber_f_talk_1797774210226,
            blinkRes = R.drawable.img_cyber_f_blink_1797774209301,
            backgroundRes = R.drawable.img_bg_cyber_1798291715040,
            backdropTheme = BackdropTheme.Cyber,
            glowPrimary = Color(0xFF38BDF8),
            glowSecondary = Color(0xFFA78BFA),
            eyeY = 0.31f,
            leftEyeX = 0.51f,
            rightEyeX = 0.63f,
            neckJointY = 0.45f,
            neckPivotX = 0.54f,
            eyesOverlay = EyesOverlayRect(0.45f, 0.70f, 0.24f, 0.35f),
            mouthOverlay = MouthOverlayRect(0.50f, 0.62f, 0.35f, 0.43f),
            hairLayout = HairLayout.CyberLeftFlow,
            lowerStyle = LowerBodyStyle.CyberSuit,
            outfit = OutfitPalette(
                waistHemColor = Color(0xFF141B2E),
                lowerGarmentColor = Color(0xFF18223A),
                trimColor = Color(0xFF38BDF8),
                shoeColor = Color(0xFF0B1222),
            ),
        ),
        AnimeCharacterSpec(
            id = "f_sakura",
            category = AssistantCategory.Female,
            name = "Sakura",
            styleTag = "Classic",
            idleRes = R.drawable.img_f_sakura_idle_1797774718759,
            talkRes = R.drawable.img_f_sakura_talk_1797774772048,
            blinkRes = R.drawable.img_f_sakura_blink_1797774772274,
            backgroundRes = R.drawable.img_bg_sakura_1798291716524,
            backdropTheme = BackdropTheme.Sakura,
            glowPrimary = Color(0xFFF472B6),
            glowSecondary = Color(0xFFFDBA74),
            eyeY = 0.41f,
            leftEyeX = 0.41f,
            rightEyeX = 0.59f,
            neckJointY = 0.59f,
            neckPivotX = 0.50f,
            eyesOverlay = EyesOverlayRect(0.32f, 0.68f, 0.33f, 0.46f),
            mouthOverlay = MouthOverlayRect(0.42f, 0.58f, 0.47f, 0.57f),
            hairLayout = HairLayout.SymmetricLongHair,
            lowerStyle = LowerBodyStyle.PleatedSkirt,
            outfit = OutfitPalette(
                waistHemColor = Color(0xFF3A2D4F),
                lowerGarmentColor = Color(0xFF2D2542),
                trimColor = Color(0xFFF472B6),
                shoeColor = Color(0xFF3B1F2B),
            ),
        ),
        AnimeCharacterSpec(
            id = "f_cloud",
            category = AssistantCategory.Female,
            name = "Mina",
            styleTag = "Street",
            idleRes = R.drawable.img_f_cloud_idle_1797774720995,
            talkRes = R.drawable.img_f_cloud_talk_1797774772696,
            blinkRes = R.drawable.img_f_cloud_blink_1797774774256,
            backgroundRes = R.drawable.img_bg_street_1798291719021,
            backdropTheme = BackdropTheme.Street,
            glowPrimary = Color(0xFF34D399),
            glowSecondary = Color(0xFF67E8F9),
            eyeY = 0.41f,
            leftEyeX = 0.42f,
            rightEyeX = 0.58f,
            neckJointY = 0.58f,
            neckPivotX = 0.50f,
            eyesOverlay = EyesOverlayRect(0.33f, 0.67f, 0.33f, 0.46f),
            mouthOverlay = MouthOverlayRect(0.42f, 0.58f, 0.47f, 0.57f),
            hairLayout = HairLayout.SymmetricLongHair,
            lowerStyle = LowerBodyStyle.StreetJoggers,
            outfit = OutfitPalette(
                waistHemColor = Color(0xFF1F2937),
                lowerGarmentColor = Color(0xFF1E293B),
                trimColor = Color(0xFF34D399),
                shoeColor = Color(0xFFF1F5F9),
            ),
        ),
        AnimeCharacterSpec(
            id = "f_star",
            category = AssistantCategory.Female,
            name = "Astra",
            styleTag = "Fantasy",
            idleRes = R.drawable.img_f_star_idle_1797774720810,
            talkRes = R.drawable.img_f_star_talk_1797774770177,
            blinkRes = R.drawable.img_f_star_blink_1797774779239,
            backgroundRes = R.drawable.img_bg_fantasy_1798291718778,
            backdropTheme = BackdropTheme.Fantasy,
            glowPrimary = Color(0xFFFBBF24),
            glowSecondary = Color(0xFFA78BFA),
            eyeY = 0.39f,
            leftEyeX = 0.42f,
            rightEyeX = 0.58f,
            neckJointY = 0.56f,
            neckPivotX = 0.50f,
            eyesOverlay = EyesOverlayRect(0.33f, 0.67f, 0.31f, 0.44f),
            mouthOverlay = MouthOverlayRect(0.42f, 0.58f, 0.45f, 0.55f),
            hairLayout = HairLayout.SymmetricLongHair,
            lowerStyle = LowerBodyStyle.FantasyTunic,
            outfit = OutfitPalette(
                waistHemColor = Color(0xFF231F52),
                lowerGarmentColor = Color(0xFF1E1B4B),
                trimColor = Color(0xFFFBBF24),
                shoeColor = Color(0xFF312E81),
            ),
        ),
        AnimeCharacterSpec(
            id = "f_diya",
            category = AssistantCategory.Female,
            name = "Diya",
            styleTag = "Desi Fusion",
            idleRes = R.drawable.f_diya_idle_1798125869602,
            talkRes = R.drawable.f_diya_talk_1798125895928,
            blinkRes = R.drawable.f_diya_blink_1798125895987,
            backgroundRes = R.drawable.img_bg_warm_1798291718672,
            backdropTheme = BackdropTheme.Warm,
            glowPrimary = Color(0xFF2DD4BF),
            glowSecondary = Color(0xFFA78BFA),
            eyeY = 0.395f,
            leftEyeX = 0.42f,
            rightEyeX = 0.58f,
            neckJointY = 0.60f,
            neckPivotX = 0.50f,
            eyesOverlay = EyesOverlayRect(0.32f, 0.68f, 0.33f, 0.45f),
            mouthOverlay = MouthOverlayRect(0.42f, 0.58f, 0.49f, 0.57f),
            hairLayout = HairLayout.SymmetricLongHair,
            lowerStyle = LowerBodyStyle.FantasyTunic,
            outfit = OutfitPalette(
                waistHemColor = Color(0xFF115E59),
                lowerGarmentColor = Color(0xFF1E293B),
                trimColor = Color(0xFF2DD4BF),
                shoeColor = Color(0xFF4C1D95),
                skinTone = Color(0xFFE7BA99),
            ),
        ),
        AnimeCharacterSpec(
            id = "f_yuki",
            category = AssistantCategory.Female,
            name = "Yuki",
            styleTag = "Hoodie",
            idleRes = R.drawable.f_yuki_idle_1798125920868,
            talkRes = R.drawable.f_yuki_talk_1798126037194,
            blinkRes = R.drawable.f_yuki_blink_1798126036305,
            backgroundRes = R.drawable.img_bg_street_1798291719021,
            backdropTheme = BackdropTheme.Street,
            glowPrimary = Color(0xFF38BDF8),
            glowSecondary = Color(0xFFE0F2FE),
            eyeY = 0.385f,
            leftEyeX = 0.41f,
            rightEyeX = 0.59f,
            neckJointY = 0.59f,
            neckPivotX = 0.50f,
            eyesOverlay = EyesOverlayRect(0.31f, 0.69f, 0.32f, 0.44f),
            mouthOverlay = MouthOverlayRect(0.42f, 0.58f, 0.47f, 0.55f),
            hairLayout = HairLayout.SymmetricLongHair,
            lowerStyle = LowerBodyStyle.PleatedSkirt,
            outfit = OutfitPalette(
                waistHemColor = Color(0xFF1E3A5F),
                lowerGarmentColor = Color(0xFF1E293B),
                trimColor = Color(0xFF7DD3FC),
                shoeColor = Color(0xFFE2E8F0),
            ),
        ),

        // ── Male (6 distinct styles) ──
        AnimeCharacterSpec(
            id = "m_cyber",
            category = AssistantCategory.Male,
            name = "Kai",
            styleTag = "Cyber",
            idleRes = R.drawable.img_cyber_m_idle_1797774187287,
            talkRes = R.drawable.img_cyber_m_talk_1797774209971,
            blinkRes = R.drawable.img_cyber_m_blink_1797774210195,
            backgroundRes = R.drawable.img_bg_cyber_1798291715040,
            backdropTheme = BackdropTheme.Cyber,
            glowPrimary = Color(0xFF22D3EE),
            glowSecondary = Color(0xFF60A5FA),
            eyeY = 0.37f,
            leftEyeX = 0.42f,
            rightEyeX = 0.58f,
            neckJointY = 0.54f,
            neckPivotX = 0.50f,
            eyesOverlay = EyesOverlayRect(0.33f, 0.67f, 0.29f, 0.42f),
            mouthOverlay = MouthOverlayRect(0.42f, 0.58f, 0.43f, 0.53f),
            hairLayout = HairLayout.UpperHairTufts,
            lowerStyle = LowerBodyStyle.CyberSuit,
            outfit = OutfitPalette(
                waistHemColor = Color(0xFF111827),
                lowerGarmentColor = Color(0xFF162033),
                trimColor = Color(0xFF22D3EE),
                shoeColor = Color(0xFF0B1120),
            ),
        ),
        AnimeCharacterSpec(
            id = "m_kaze",
            category = AssistantCategory.Male,
            name = "Kaze",
            styleTag = "Street",
            idleRes = R.drawable.img_m_kaze_idle_1797774746943,
            talkRes = R.drawable.img_m_kaze_talk_1797774805007,
            blinkRes = R.drawable.img_m_kaze_blink_1797774803384,
            backgroundRes = R.drawable.img_bg_street_1798291719021,
            backdropTheme = BackdropTheme.Street,
            glowPrimary = Color(0xFF2DD4BF),
            glowSecondary = Color(0xFF38BDF8),
            eyeY = 0.38f,
            leftEyeX = 0.43f,
            rightEyeX = 0.57f,
            neckJointY = 0.56f,
            neckPivotX = 0.50f,
            eyesOverlay = EyesOverlayRect(0.34f, 0.66f, 0.30f, 0.43f),
            mouthOverlay = MouthOverlayRect(0.42f, 0.58f, 0.44f, 0.54f),
            hairLayout = HairLayout.UpperHairTufts,
            lowerStyle = LowerBodyStyle.StreetJoggers,
            outfit = OutfitPalette(
                waistHemColor = Color(0xFF1E293B),
                lowerGarmentColor = Color(0xFF1F2937),
                trimColor = Color(0xFF2DD4BF),
                shoeColor = Color(0xFFE5E7EB),
            ),
        ),
        AnimeCharacterSpec(
            id = "m_haru",
            category = AssistantCategory.Male,
            name = "Haru",
            styleTag = "Academy",
            idleRes = R.drawable.img_m_haru_idle_1797774745872,
            talkRes = R.drawable.img_m_haru_talk_1797774805155,
            blinkRes = R.drawable.img_m_haru_blink_1797774805207,
            backgroundRes = R.drawable.img_bg_warm_1798291718672,
            backdropTheme = BackdropTheme.Warm,
            glowPrimary = Color(0xFF60A5FA),
            glowSecondary = Color(0xFFFCD34D),
            eyeY = 0.41f,
            leftEyeX = 0.44f,
            rightEyeX = 0.56f,
            neckJointY = 0.57f,
            neckPivotX = 0.50f,
            eyesOverlay = EyesOverlayRect(0.35f, 0.65f, 0.33f, 0.46f),
            mouthOverlay = MouthOverlayRect(0.42f, 0.58f, 0.46f, 0.56f),
            hairLayout = HairLayout.UpperHairTufts,
            lowerStyle = LowerBodyStyle.CasualDenim,
            outfit = OutfitPalette(
                waistHemColor = Color(0xFF1E293B),
                lowerGarmentColor = Color(0xFF334155),
                trimColor = Color(0xFFFCD34D),
                shoeColor = Color(0xFF1E1B18),
            ),
        ),
        AnimeCharacterSpec(
            id = "m_ren",
            category = AssistantCategory.Male,
            name = "Ren",
            styleTag = "Fantasy",
            idleRes = R.drawable.img_m_ren_idle_1797774747500,
            talkRes = R.drawable.img_m_ren_talk_1797774804440,
            blinkRes = R.drawable.img_m_ren_blink_1797774804509,
            backgroundRes = R.drawable.img_bg_fantasy_1798291718778,
            backdropTheme = BackdropTheme.Fantasy,
            glowPrimary = Color(0xFF818CF8),
            glowSecondary = Color(0xFFCBD5E1),
            eyeY = 0.39f,
            leftEyeX = 0.42f,
            rightEyeX = 0.58f,
            neckJointY = 0.56f,
            neckPivotX = 0.50f,
            eyesOverlay = EyesOverlayRect(0.34f, 0.66f, 0.31f, 0.44f),
            mouthOverlay = MouthOverlayRect(0.42f, 0.58f, 0.45f, 0.55f),
            hairLayout = HairLayout.UpperHairTufts,
            lowerStyle = LowerBodyStyle.FantasyTunic,
            outfit = OutfitPalette(
                waistHemColor = Color(0xFF1E1B4B),
                lowerGarmentColor = Color(0xFF1E293B),
                trimColor = Color(0xFFCBD5E1),
                shoeColor = Color(0xFF0F172A),
            ),
        ),
        AnimeCharacterSpec(
            id = "m_aarav",
            category = AssistantCategory.Male,
            name = "Aarav",
            styleTag = "Desi Casual",
            idleRes = R.drawable.m_aarav_idle_1798125870859,
            talkRes = R.drawable.m_aarav_talk_1798125898541,
            blinkRes = R.drawable.m_aarav_blink_1798125895019,
            backgroundRes = R.drawable.img_bg_warm_1798291718672,
            backdropTheme = BackdropTheme.Warm,
            glowPrimary = Color(0xFFF59E0B),
            glowSecondary = Color(0xFF38BDF8),
            eyeY = 0.375f,
            leftEyeX = 0.42f,
            rightEyeX = 0.58f,
            neckJointY = 0.60f,
            neckPivotX = 0.50f,
            eyesOverlay = EyesOverlayRect(0.32f, 0.68f, 0.31f, 0.43f),
            mouthOverlay = MouthOverlayRect(0.41f, 0.59f, 0.48f, 0.57f),
            hairLayout = HairLayout.UpperHairTufts,
            lowerStyle = LowerBodyStyle.CasualDenim,
            outfit = OutfitPalette(
                waistHemColor = Color(0xFF3E2723),
                lowerGarmentColor = Color(0xFF1E3A5F),
                trimColor = Color(0xFFF59E0B),
                shoeColor = Color(0xFFF1F5F9),
                skinTone = Color(0xFFE0B290),
            ),
        ),
        AnimeCharacterSpec(
            id = "m_dev",
            category = AssistantCategory.Male,
            name = "Dev",
            styleTag = "Varsity",
            idleRes = R.drawable.m_dev_idle_1798125927081,
            talkRes = R.drawable.m_dev_talk_1798126039309,
            blinkRes = R.drawable.m_dev_blink_1798126038415,
            backgroundRes = R.drawable.img_bg_street_1798291719021,
            backdropTheme = BackdropTheme.Street,
            glowPrimary = Color(0xFF34D399),
            glowSecondary = Color(0xFFFDE68A),
            eyeY = 0.395f,
            leftEyeX = 0.41f,
            rightEyeX = 0.59f,
            neckJointY = 0.60f,
            neckPivotX = 0.50f,
            eyesOverlay = EyesOverlayRect(0.31f, 0.69f, 0.33f, 0.45f),
            mouthOverlay = MouthOverlayRect(0.41f, 0.59f, 0.49f, 0.57f),
            hairLayout = HairLayout.UpperHairTufts,
            lowerStyle = LowerBodyStyle.StreetJoggers,
            outfit = OutfitPalette(
                waistHemColor = Color(0xFF064E3B),
                lowerGarmentColor = Color(0xFF18181B),
                trimColor = Color(0xFFFDE68A),
                shoeColor = Color(0xFFF8FAFC),
                skinTone = Color(0xFFE2B592),
            ),
        ),
    )

    fun defaultIdFor(category: AssistantCategory): String =
        if (category == AssistantCategory.Female) DEFAULT_FEMALE_ID else DEFAULT_MALE_ID

    fun forCategory(category: AssistantCategory): List<AnimeCharacterSpec> =
        all.filter { it.category == category }

    fun resolve(category: AssistantCategory, characterId: String?): AnimeCharacterSpec {
        val options = forCategory(category)
        if (!characterId.isNullOrBlank()) {
            options.firstOrNull { it.id.equals(characterId.trim(), ignoreCase = true) }?.let { return it }
        }
        return options.first()
    }
}
