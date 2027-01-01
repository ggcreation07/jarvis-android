package app.shilex.android.ui

import app.shilex.android.data.AssistantAvatarSize
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure JVM responsive portrait framing calculator for the default Android assistant overlay
 * (`AssistActivity`), floating over-app overlay (`FloatingOrb`), and Home screen anime stage.
 *
 * Eliminates unintended `1:1` square clipping by giving 3D/2D anime characters a balanced
 * vertical portrait aspect ratio with safe margins on all four screen edges, while leaving the
 * classic `4:4` Orb square unchanged.
 */
object AssistantOverlayFraming {
    /** Width-to-height ratio for anime portrait containers (prevents arm/twintail & vertical clipping). */
    const val ANIME_PORTRAIT_ASPECT = 0.72f

    /** Minimum safe inset on every screen edge (dp). */
    const val MIN_SAFE_MARGIN_DP = 14f

    /** Computed responsive overlay frame in density-independent pixels (`dp`). */
    data class OverlayFrameDp(
        val widthDp: Float,
        val heightDp: Float,
        val safeMarginHorizontalDp: Float,
        val safeMarginBottomDp: Float,
        val safeMarginTopDp: Float,
        val aspectRatio: Float,
    ) {
        fun widthPx(density: Float): Int = (widthDp * density).roundToInt().coerceAtLeast(1)
        fun heightPx(density: Float): Int = (heightDp * density).roundToInt().coerceAtLeast(1)
        fun marginBottomPx(density: Float): Int = (safeMarginBottomDp * density).roundToInt().coerceAtLeast(0)
        fun marginHorizontalPx(density: Float): Int = (safeMarginHorizontalDp * density).roundToInt().coerceAtLeast(0)
        fun marginTopPx(density: Float): Int = (safeMarginTopDp * density).roundToInt().coerceAtLeast(0)
    }

    /**
     * Computes a responsive portrait overlay box for the floating system overlay (`FloatingOrb`).
     * Scales smoothly across compact phones, tall 20:9 phones, landscape phones, and tablets.
     */
    fun computeFloatingOverlay(
        screenWidthDp: Float,
        screenHeightDp: Float,
        avatarSize: AssistantAvatarSize,
        isAnime: Boolean,
        isActive: Boolean,
    ): OverlayFrameDp {
        val safeW = screenWidthDp.coerceAtLeast(240f)
        val safeH = screenHeightDp.coerceAtLeast(240f)
        val marginH = MIN_SAFE_MARGIN_DP
        val marginTop = MIN_SAFE_MARGIN_DP
        val marginBottom = if (isAnime) 26f else 32f

        if (!isAnime) {
            val orbDp = if (isActive) 196f else 88f
            val clamped = min(orbDp, min(safeW - marginH * 2f, safeH - marginTop - marginBottom))
                .coerceAtLeast(64f)
            return OverlayFrameDp(
                widthDp = clamped,
                heightDp = clamped,
                safeMarginHorizontalDp = marginH,
                safeMarginBottomDp = marginBottom,
                safeMarginTopDp = marginTop,
                aspectRatio = 1f,
            )
        }

        if (!isActive) {
            val idleH = 112f
            val idleW = idleH * ANIME_PORTRAIT_ASPECT
            return OverlayFrameDp(
                widthDp = idleW,
                heightDp = idleH,
                safeMarginHorizontalDp = marginH,
                safeMarginBottomDp = marginBottom,
                safeMarginTopDp = marginTop,
                aspectRatio = ANIME_PORTRAIT_ASPECT,
            )
        }

        val scale = avatarSize.scaleFactor
        val maxAvailW = (safeW - marginH * 2f).coerceAtLeast(120f)
        val maxAvailH = (safeH - marginTop - marginBottom).coerceAtLeast(150f)

        // Comfortable default height: ~34% of portrait phone height (capped cleanly on tablets & landscape).
        val baseHeightCap = (min(safeW, safeH) * 0.72f).coerceIn(220f, 380f)
        val desiredH = (min(safeH * 0.36f, baseHeightCap) * scale).coerceIn(180f, 440f)
        val maxHByWidth = maxAvailW / ANIME_PORTRAIT_ASPECT
        val maxHByScreen = maxAvailH * 0.62f

        val finalH = min(desiredH, min(maxHByWidth, maxHByScreen)).coerceAtLeast(140f)
        val finalW = finalH * ANIME_PORTRAIT_ASPECT
        return OverlayFrameDp(
            widthDp = finalW,
            heightDp = finalH,
            safeMarginHorizontalDp = marginH,
            safeMarginBottomDp = marginBottom,
            safeMarginTopDp = marginTop,
            aspectRatio = ANIME_PORTRAIT_ASPECT,
        )
    }

    /**
     * Computes a responsive portrait frame for the bottom-docked Default Assistant (`AssistActivity`).
     * Reserves room for status card + text field below and safe breathing margin above.
     */
    fun computeAssistDock(
        availableWidthDp: Float,
        availableHeightDp: Float,
        avatarSize: AssistantAvatarSize,
        isAnime: Boolean,
    ): OverlayFrameDp {
        val safeW = availableWidthDp.coerceAtLeast(240f)
        val safeH = availableHeightDp.coerceAtLeast(240f)
        val marginH = 12f
        val marginTop = 12f
        val marginBottom = 8f

        if (!isAnime) {
            val orb = min(240f, min(safeW - marginH * 2f, safeH * 0.42f)).coerceAtLeast(120f)
            return OverlayFrameDp(
                widthDp = orb,
                heightDp = orb,
                safeMarginHorizontalDp = marginH,
                safeMarginBottomDp = marginBottom,
                safeMarginTopDp = marginTop,
                aspectRatio = 1f,
            )
        }

        val scale = avatarSize.scaleFactor
        val maxAvailW = (safeW - marginH * 2f).coerceAtLeast(140f)
        // Leave comfortable room for status/caption card + input dock (~188dp total below the character).
        val maxAvailH = (safeH - 208f).coerceIn(180f, 540f)

        val baseH = (min(safeW * 0.88f, safeH * 0.44f)).coerceIn(220f, 380f)
        val desiredH = (baseH * scale).coerceIn(190f, 480f)
        val maxHByWidth = maxAvailW / ANIME_PORTRAIT_ASPECT

        val finalH = min(desiredH, min(maxHByWidth, maxAvailH)).coerceAtLeast(160f)
        val finalW = finalH * ANIME_PORTRAIT_ASPECT
        return OverlayFrameDp(
            widthDp = finalW,
            heightDp = finalH,
            safeMarginHorizontalDp = marginH,
            safeMarginBottomDp = marginBottom,
            safeMarginTopDp = marginTop,
            aspectRatio = ANIME_PORTRAIT_ASPECT,
        )
    }

    /** Computes a portrait container size for the Home screen anime avatar without square cropping. */
    fun computeHomeStage(
        hasChat: Boolean,
        avatarSize: AssistantAvatarSize,
        isAnime: Boolean,
    ): OverlayFrameDp {
        if (!isAnime) {
            val s = if (hasChat) 116f else 220f
            return OverlayFrameDp(s, s, 0f, 0f, 0f, 1f)
        }
        val baseH = if (hasChat) 186f else 310f
        val h = (baseH * avatarSize.scaleFactor).coerceIn(if (hasChat) 150f else 248f, if (hasChat) 224f else 380f)
        val w = h * ANIME_PORTRAIT_ASPECT
        return OverlayFrameDp(w, h, 8f, 4f, 4f, ANIME_PORTRAIT_ASPECT)
    }
}
