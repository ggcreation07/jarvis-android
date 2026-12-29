package app.shilex.android.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.annotation.DrawableRes
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Lightweight transparent anime cutout layers used by the continuous single-mesh renderer. */
internal data class AnimeCutoutAssets(
    val idle: ImageBitmap,
    val fullBody: ImageBitmap,
    val talkMouthFeathered: ImageBitmap,
    val talkMouthRect: MouthOverlayRect,
    val blinkEyesFeathered: ImageBitmap,
    val blinkEyesRect: EyesOverlayRect,
)

/** Full-body transparent cutout paired with its cached silhouette-hugging graded glow aura bitmap. */
internal data class FullBodyCutoutAssets(
    val cutout: ImageBitmap,
    val glowAura: ImageBitmap,
)

/** Normalized `[0f, 1f]` square head-to-chest crop inside a `9:16` full-body illustration. */
internal data class PortraitCropRect(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
)

/** Futuristic upper-body portrait derived from `fullBodyRes` paired with its silhouette graded glow aura. */
internal data class FuturisticPortraitAssets(
    val cutout: ImageBitmap,
    val glowAura: ImageBitmap,
    val crop: PortraitCropRect,
    val portraitSpec: AnimeCharacterSpec,
)

/**
 * Converts solid chroma-green (#00FF00) anime sprite JPGs into crisp, transparent floating
 * cutouts with smooth edge feathering, green-spill removal, soft bottom chest fade for compact
 * docks, a crisp `fullBody` bitmap paired with a silhouette-hugging dual-tone graded glow aura
 * for Full-Screen stage mode, and soft elliptical mouth/eye overlays extracted directly from
 * cropped regions to minimize CPU and memory load.
 */
internal object AnimeCutoutProcessor {
    private const val MAX_CUTOUT_PX = 768
    private const val MAX_FULL_BODY_PX = 1024
    private const val MAX_TALL_FULL_BODY_PX = 1376
    private val cache = LruCache<String, AnimeCutoutAssets>(4)
    private val fullBodyCache = LruCache<String, FullBodyCutoutAssets>(3)
    private val portraitCache = LruCache<String, FuturisticPortraitAssets>(8)

    /** Pure JVM-testable square upper-body crop centering each character's head, hair crown, and shoulders. */
    internal fun portraitCropRect(spec: AnimeCharacterSpec): PortraitCropRect {
        val rig = spec.fullBodyRig
        val cropH = 0.39f
        val cropW = (cropH * AnimeFullBodyRig.FULL_BODY_HEIGHT_RATIO).coerceAtMost(0.92f)
        val cx = rig.resolvedMouthX
        val left = (cx - cropW * 0.5f).coerceIn(0f, 1f - cropW)
        val top = (rig.eyeY - 0.118f).coerceIn(0.01f, 0.12f).coerceAtMost(1f - cropH)
        return PortraitCropRect(left = left, top = top, width = cropW, height = cropH)
    }

    /** Returns a cached futuristic upper-body portrait & silhouette graded glow derived from `fullBodyRes`. */
    fun getOrProcessFuturisticPortrait(
        context: Context,
        spec: AnimeCharacterSpec,
        theme: AvatarVisualTheme = AvatarConfigRegistry.themeFor(spec),
    ): FuturisticPortraitAssets {
        val key = "p_${spec.id}_${theme.glowTop.value}_${theme.glowBottom.value}"
        portraitCache.get(key)?.let { return it }

        val fullBmp = processChromaCutout(context, spec.fullBodyRes, maxPx = MAX_TALL_FULL_BODY_PX)
        val crop = portraitCropRect(spec)
        val sx = (fullBmp.width * crop.left).roundToInt().coerceIn(0, fullBmp.width - 1)
        val sy = (fullBmp.height * crop.top).roundToInt().coerceIn(0, fullBmp.height - 1)
        val sw = (fullBmp.width * crop.width).roundToInt().coerceIn(1, fullBmp.width - sx)
        val sh = (fullBmp.height * crop.height).roundToInt().coerceIn(1, fullBmp.height - sy)
        val cropped = Bitmap.createBitmap(fullBmp, sx, sy, sw, sh)
        if (cropped !== fullBmp) fullBmp.recycle()

        val faded = createBottomFadedCutout(cropped, maxPx = MAX_CUTOUT_PX, fadeStartCenter = 0.72f)
        if (faded !== cropped) cropped.recycle()

        val glowBmp = createGradedSilhouetteGlow(
            cutout = faded,
            topColorArgb = colorToArgb(theme.glowTop),
            bottomColorArgb = colorToArgb(theme.glowBottom),
            accentColorArgb = colorToArgb(theme.accentAura),
        )

        val rig = spec.fullBodyRig
        val pEyeY = ((rig.eyeY - crop.top) / crop.height).coerceIn(0.18f, 0.50f)
        val pLeftEyeX = ((rig.leftEyeX - crop.left) / crop.width).coerceIn(0.28f, 0.52f)
        val pRightEyeX = ((rig.rightEyeX - crop.left) / crop.width).coerceIn(0.48f, 0.72f)
        val pMouthY = ((rig.mouthY - crop.top) / crop.height).coerceIn(pEyeY + 0.06f, 0.62f)
        val pNeckY = ((rig.neckY - crop.top) / crop.height).coerceIn(pMouthY + 0.04f, 0.72f)
        val pCx = ((rig.resolvedMouthX - crop.left) / crop.width).coerceIn(0.38f, 0.62f)
        val portraitSpec = spec.copy(
            eyeY = pEyeY,
            leftEyeX = pLeftEyeX,
            rightEyeX = pRightEyeX,
            neckJointY = pNeckY,
            neckPivotX = pCx,
            eyesOverlay = EyesOverlayRect(
                left = (pLeftEyeX - 0.09f).coerceAtLeast(0.22f),
                right = (pRightEyeX + 0.09f).coerceAtMost(0.78f),
                top = (pEyeY - 0.08f).coerceAtLeast(0.14f),
                bottom = (pEyeY + 0.08f).coerceAtMost(pMouthY - 0.01f),
            ),
            mouthOverlay = MouthOverlayRect(
                left = (pCx - 0.08f).coerceAtLeast(0.28f),
                right = (pCx + 0.08f).coerceAtMost(0.72f),
                top = (pMouthY - 0.04f).coerceAtLeast(pEyeY + 0.02f),
                bottom = (pMouthY + 0.05f).coerceAtMost(pNeckY),
            ),
            hairLayout = if (spec.hairLayout == HairLayout.UpperHairTufts) HairLayout.UpperHairTufts else HairLayout.SymmetricLongHair,
        )
        return FuturisticPortraitAssets(
            cutout = faded.asImageBitmap(),
            glowAura = glowBmp.asImageBitmap(),
            crop = crop,
            portraitSpec = portraitSpec,
        ).also { portraitCache.put(key, it) }
    }

    fun getOrProcessFullBody(
        context: Context,
        spec: AnimeCharacterSpec,
    ): ImageBitmap = getOrProcessFullBodyAssets(context, spec).cutout

    fun getOrProcessFullBodyAssets(
        context: Context,
        spec: AnimeCharacterSpec,
        theme: AvatarVisualTheme = AvatarConfigRegistry.themeFor(spec),
    ): FullBodyCutoutAssets {
        val key = "${spec.id}_${theme.glowTop.value}_${theme.glowBottom.value}"
        fullBodyCache.get(key)?.let { return it }
        val bmp = processChromaCutout(context, spec.fullBodyRes, maxPx = MAX_TALL_FULL_BODY_PX)
        val glowBmp = createGradedSilhouetteGlow(
            cutout = bmp,
            topColorArgb = colorToArgb(theme.glowTop),
            bottomColorArgb = colorToArgb(theme.glowBottom),
            accentColorArgb = colorToArgb(theme.accentAura),
        )
        return FullBodyCutoutAssets(
            cutout = bmp.asImageBitmap(),
            glowAura = glowBmp.asImageBitmap(),
        ).also { fullBodyCache.put(key, it) }
    }

    fun getOrProcess(
        context: Context,
        spec: AnimeCharacterSpec,
    ): AnimeCutoutAssets {
        cache.get(spec.id)?.let { return it }

        // Decode and chroma-key idleRes ONCE, then derive compact dock cutout via fast downscale + mist fade.
        val fullBodyBmp = processChromaCutout(context, spec.idleRes, maxPx = MAX_FULL_BODY_PX)
        val idleBmp = createBottomFadedCutout(fullBodyBmp, maxPx = MAX_CUTOUT_PX)

        val mouthRect = paddedMouthBounds(spec)
        val mouthBmp = extractFeatheredOvalFromRes(
            context = context,
            resId = spec.talkRes,
            leftFrac = mouthRect.left,
            rightFrac = mouthRect.right,
            topFrac = mouthRect.top,
            bottomFrac = mouthRect.bottom,
            solidRadius = 0.44f,
            maxReferencePx = MAX_CUTOUT_PX,
        )

        val eyesRect = paddedEyesBounds(spec)
        val eyesBmp = extractFeatheredOvalFromRes(
            context = context,
            resId = spec.blinkRes,
            leftFrac = eyesRect.left,
            rightFrac = eyesRect.right,
            topFrac = eyesRect.top,
            bottomFrac = eyesRect.bottom,
            solidRadius = 0.54f,
            maxReferencePx = MAX_CUTOUT_PX,
        )

        return AnimeCutoutAssets(
            idle = idleBmp.asImageBitmap(),
            fullBody = fullBodyBmp.asImageBitmap(),
            talkMouthFeathered = mouthBmp.asImageBitmap(),
            talkMouthRect = mouthRect,
            blinkEyesFeathered = eyesBmp.asImageBitmap(),
            blinkEyesRect = eyesRect,
        ).also { cache.put(spec.id, it) }
    }

    /** Pure pixel chroma-keying + anti-green despill helper (JVM unit-testable). */
    internal fun chromaKeyPixel(argb: Int): Int {
        val a = (argb ushr 24) and 0xFF
        if (a == 0) return 0
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        val maxRb = max(r, b)
        val gDiff = g - maxRb

        return when {
            // Pure neon chroma-green background or gaps between hair strands -> transparent.
            gDiff > 58 && g > 105 -> 0
            // Anti-aliased edge fringe -> smooth alpha ramp + green spill removal.
            gDiff > 16 && g > 68 -> {
                val factor = ((58 - gDiff).toFloat() / 42f).coerceIn(0f, 1f)
                val outA = (a * factor).roundToInt().coerceIn(0, 255)
                val cleanG = min(g, maxRb + 6)
                (outA shl 24) or (r shl 16) or (cleanG shl 8) or b
            }
            // Faint green bounce on dark hair edges -> neutral despill keeping full opacity.
            gDiff > 6 && g > 48 -> {
                val cleanG = min(g, maxRb + 4)
                (a shl 24) or (r shl 16) or (cleanG shl 8) or b
            }
            else -> argb
        }
    }

    /**
     * Pure curved organic bottom-fade factor in `[0f, 1f]`.
     * Center chest fades gently near the bottom while left/right outer edges dissolve higher up
     * in a soft organic curve (never a flat straight horizontal line!).
     */
    internal fun bottomFadeAlpha(xNorm: Float, yNorm: Float, fadeStartCenter: Float = 0.62f): Float {
        val distFromCenter = abs(xNorm - 0.5f) * 2f // 0 at center, 1 at outer sides
        val organicWave = sin(xNorm * 9.5f) * 0.022f + cos(xNorm * 5.1f) * 0.018f
        // Fade begins just below the chest while outer sides dissolve gently in an organic curve.
        val fadeStart = (fadeStartCenter - distFromCenter * distFromCenter * 0.16f + organicWave).coerceIn(0.38f, 0.80f)
        val fadeEnd = (fadeStart + 0.22f).coerceAtMost(0.98f)
        if (yNorm <= fadeStart) return 1f
        if (yNorm >= fadeEnd) return 0f
        val t = ((yNorm - fadeStart) / (fadeEnd - fadeStart)).coerceIn(0f, 1f)
        return 1f - smoothstep(t)
    }

    /**
     * Smooth head/neck bottom feather (`1f` across entire face, chin & jaw -> `0f` just below neck joint).
     * Tight feather band eliminates double-neck / double-collar ghosting when the head tilts independently.
     */
    internal fun headNeckFeatherAlpha(yNorm: Float, neckJointY: Float): Float {
        val fadeStart = (neckJointY - 0.005f).coerceIn(0.30f, 0.85f)
        val fadeEnd = (neckJointY + 0.048f).coerceIn(fadeStart + 0.02f, 0.94f)
        if (yNorm <= fadeStart) return 1f
        if (yNorm >= fadeEnd) return 0f
        val t = ((yNorm - fadeStart) / (fadeEnd - fadeStart)).coerceIn(0f, 1f)
        return 1f - smoothstep(t)
    }

    /**
     * Smooth torso top feather (`0f` above collar -> `1f` right beneath the neck base) so anchored chest
     * & shoulders blend invisibly beneath the rotating head with minimal overlap.
     */
    internal fun torsoTopFeatherAlpha(yNorm: Float, neckJointY: Float): Float {
        val fadeStart = (neckJointY - 0.008f).coerceIn(0.20f, 0.80f)
        val fadeEnd = (neckJointY + 0.032f).coerceIn(fadeStart + 0.01f, 0.90f)
        if (yNorm <= fadeStart) return 0f
        if (yNorm >= fadeEnd) return 1f
        val t = ((yNorm - fadeStart) / (fadeEnd - fadeStart)).coerceIn(0f, 1f)
        return smoothstep(t)
    }

    /** Left shoulder/arm horizontal partition mask (pairs with [chestCenterMask] and [shoulderRightMask] to sum to 1.0f). */
    internal fun shoulderLeftMask(xNorm: Float): Float {
        if (xNorm <= 0.28f) return 1f
        if (xNorm >= 0.36f) return 0f
        return 1f - smoothstep(((xNorm - 0.28f) / 0.08f).coerceIn(0f, 1f))
    }

    /** Right shoulder/arm horizontal partition mask (pairs with [shoulderLeftMask] and [chestCenterMask] to sum to 1.0f). */
    internal fun shoulderRightMask(xNorm: Float): Float {
        if (xNorm >= 0.72f) return 1f
        if (xNorm <= 0.64f) return 0f
        return smoothstep(((xNorm - 0.64f) / 0.08f).coerceIn(0f, 1f))
    }

    /** Center chest/collar partition mask (strictly `1 - left - right` for zero-doubling verification). */
    internal fun chestCenterMask(xNorm: Float): Float =
        (1f - shoulderLeftMask(xNorm) - shoulderRightMask(xNorm)).coerceIn(0f, 1f)

    /** Slightly wider opaque core mask for drawn torsoCenter so moving shoulders never open a transparent crack. */
    internal fun torsoCoreBackdropMask(xNorm: Float): Float {
        val left = if (xNorm <= 0.24f) 0f else if (xNorm >= 0.29f) 1f else smoothstep((xNorm - 0.24f) / 0.05f)
        val right = if (xNorm >= 0.76f) 0f else if (xNorm <= 0.71f) 1f else 1f - smoothstep((xNorm - 0.71f) / 0.05f)
        return min(left, right)
    }

    /** Outer left hair strand mask in `[0f, 1f]` tailored to [HairLayout] so face/ears stay 100% untouched. */
    internal fun leftHairMask(xNorm: Float, yNorm: Float, spec: AnimeCharacterSpec): Float {
        val xLimit = when (spec.hairLayout) {
            HairLayout.SymmetricLongHair -> 0.31f
            HairLayout.CyberLeftFlow -> 0.35f
            HairLayout.UpperHairTufts -> return 0f
        }
        val xSolid = xLimit - 0.07f
        val xFactor = when {
            xNorm <= xSolid -> 1f
            xNorm >= xLimit -> 0f
            else -> 1f - smoothstep(((xNorm - xSolid) / (xLimit - xSolid)).coerceIn(0f, 1f))
        }
        if (xFactor <= 0f) return 0f
        // Keep scalp crown center continuous; outer side strands begin smoothly below upper crown.
        val vStart = 0.16f
        val vFull = 0.26f
        val yFactor = when {
            yNorm <= vStart -> 0f
            yNorm >= vFull -> 1f
            else -> smoothstep(((yNorm - vStart) / (vFull - vStart)).coerceIn(0f, 1f))
        }
        return (xFactor * yFactor).coerceIn(0f, 1f)
    }

    /** Outer right hair strand mask in `[0f, 1f]` tailored to [HairLayout] so face/ears/raised hand stay 100% untouched. */
    internal fun rightHairMask(xNorm: Float, yNorm: Float, spec: AnimeCharacterSpec): Float {
        if (spec.hairLayout != HairLayout.SymmetricLongHair) return 0f
        val xStart = 0.69f
        val xSolid = 0.76f
        val xFactor = when {
            xNorm >= xSolid -> 1f
            xNorm <= xStart -> 0f
            else -> smoothstep(((xNorm - xStart) / (xSolid - xStart)).coerceIn(0f, 1f))
        }
        if (xFactor <= 0f) return 0f
        val vStart = 0.16f
        val vFull = 0.26f
        val yFactor = when {
            yNorm <= vStart -> 0f
            yNorm >= vFull -> 1f
            else -> smoothstep(((yNorm - vStart) / (vFull - vStart)).coerceIn(0f, 1f))
        }
        return (xFactor * yFactor).coerceIn(0f, 1f)
    }

    /** Upper windswept crown hair tufts mask in `[0f, 1f]` strictly above eyebrows/eyes for male characters. */
    internal fun topHairMask(xNorm: Float, yNorm: Float, spec: AnimeCharacterSpec): Float {
        if (spec.hairLayout != HairLayout.UpperHairTufts) return 0f
        val yEnd = (spec.eyesOverlay.top - 0.045f).coerceIn(0.18f, 0.29f)
        val ySolid = (yEnd - 0.065f).coerceAtLeast(0.08f)
        if (yNorm <= ySolid) return 1f
        if (yNorm >= yEnd) return 0f
        return (1f - smoothstep(((yNorm - ySolid) / (yEnd - ySolid)).coerceIn(0f, 1f))).coerceIn(0f, 1f)
    }

    /** Strict partition-of-unity core head mask (`1 - leftHair - rightHair - topHair == 1` total sum). */
    internal fun headCoreMask(xNorm: Float, yNorm: Float, spec: AnimeCharacterSpec): Float =
        (1f - leftHairMask(xNorm, yNorm, spec) - rightHairMask(xNorm, yNorm, spec) - topHairMask(xNorm, yNorm, spec))
            .coerceIn(0f, 1f)

    /**
     * Elliptical soft alpha mask in `[0f, 1f]` for mouth & eye overlays (`u, v in [0f, 1f]`).
     * Keeps center lips/eyes crisp while feathering smoothly to 0 before reaching the box border.
     */
    internal fun ovalFeatherAlpha(u: Float, v: Float, solidRadius: Float = 0.48f): Float {
        val dx = (u - 0.5f) * 2f
        val dy = (v - 0.5f) * 2f
        val r = hypot(dx, dy)
        if (r <= solidRadius) return 1f
        if (r >= 1f) return 0f
        val t = ((r - solidRadius) / (1f - solidRadius)).coerceIn(0f, 1f)
        return 1f - smoothstep(t)
    }

    /** Generous padded mouth crop rect that keeps lips crisp while giving cheeks/jaw smooth feather room. */
    internal fun paddedMouthBounds(spec: AnimeCharacterSpec): MouthOverlayRect {
        val left = (spec.mouthOverlay.left - 0.025f).coerceAtLeast(0f)
        val right = (spec.mouthOverlay.right + 0.025f).coerceAtMost(1f)
        val top = (spec.mouthOverlay.top - 0.010f)
            .coerceAtLeast(spec.eyesOverlay.bottom - 0.008f)
            .coerceAtLeast(0f)
        val bottom = (spec.mouthOverlay.bottom + 0.022f)
            .coerceAtMost(spec.neckJointY + 0.030f)
            .coerceAtMost(1f)
        return MouthOverlayRect(left = left, right = right, top = top, bottom = bottom)
    }

    /** Padded eyes crop rect for smooth zero-seam eyelid blink crossfades. */
    internal fun paddedEyesBounds(spec: AnimeCharacterSpec): EyesOverlayRect {
        val left = (spec.eyesOverlay.left - 0.018f).coerceAtLeast(0f)
        val right = (spec.eyesOverlay.right + 0.018f).coerceAtMost(1f)
        val top = (spec.eyesOverlay.top - 0.014f).coerceAtLeast(0f)
        val bottom = (spec.eyesOverlay.bottom + 0.014f)
            .coerceAtMost(spec.mouthOverlay.top + 0.006f)
            .coerceAtMost(1f)
        return EyesOverlayRect(left = left, right = right, top = top, bottom = bottom)
    }

    private fun smoothstep(t: Float): Float = t * t * (3f - 2f * t)

    private fun decodeScaledResource(
        context: Context,
        @DrawableRes resId: Int,
        maxPx: Int,
    ): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeResource(context.resources, resId, bounds)
        val rawMax = max(bounds.outWidth, bounds.outHeight)
        var sampleSize = 1
        while (rawMax > 0 && (rawMax / (sampleSize * 2)) >= maxPx) {
            sampleSize *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inSampleSize = sampleSize
        }
        val decoded = BitmapFactory.decodeResource(context.resources, resId, opts)
            ?: return Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        if (decoded.width <= maxPx && decoded.height <= maxPx) {
            return decoded
        }
        val ratio = maxPx.toFloat() / max(decoded.width, decoded.height)
        return Bitmap.createScaledBitmap(
            decoded,
            (decoded.width * ratio).roundToInt().coerceAtLeast(1),
            (decoded.height * ratio).roundToInt().coerceAtLeast(1),
            true,
        ).also { if (it !== decoded) decoded.recycle() }
    }

    private fun processChromaCutout(
        context: Context,
        @DrawableRes resId: Int,
        maxPx: Int,
    ): Bitmap {
        val scaled = decodeScaledResource(context, resId, maxPx)
        val w = scaled.width
        val h = scaled.height
        val pixels = IntArray(w * h)
        scaled.getPixels(pixels, 0, w, 0, 0, w, h)
        for (i in pixels.indices) {
            pixels[i] = chromaKeyPixel(pixels[i])
        }
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(pixels, 0, w, 0, 0, w, h)
        if (scaled !== out) scaled.recycle()
        return out
    }

    private fun createBottomFadedCutout(
        fullBody: Bitmap,
        maxPx: Int,
        fadeStartCenter: Float = 0.62f,
    ): Bitmap {
        val ratio = if (fullBody.width > maxPx || fullBody.height > maxPx) {
            maxPx.toFloat() / max(fullBody.width, fullBody.height)
        } else {
            1f
        }
        val w = (fullBody.width * ratio).roundToInt().coerceAtLeast(1)
        val h = (fullBody.height * ratio).roundToInt().coerceAtLeast(1)
        val base = if (w == fullBody.width && h == fullBody.height) {
            fullBody
        } else {
            Bitmap.createScaledBitmap(fullBody, w, h, true)
        }
        val sharpPixels = IntArray(w * h)
        base.getPixels(sharpPixels, 0, w, 0, 0, w, h)

        val blurDown = Bitmap.createScaledBitmap(base, (w / 6).coerceAtLeast(16), (h / 6).coerceAtLeast(16), true)
        val blurUp = Bitmap.createScaledBitmap(blurDown, w, h, true)
        val blurPixels = IntArray(w * h)
        blurUp.getPixels(blurPixels, 0, w, 0, 0, w, h)
        blurDown.recycle()
        blurUp.recycle()
        if (base !== fullBody) base.recycle()

        val invW = 1f / (w - 1).coerceAtLeast(1)
        val invH = 1f / (h - 1).coerceAtLeast(1)

        for (y in 0 until h) {
            val yNorm = y * invH
            val rowOffset = y * w
            for (x in 0 until w) {
                val idx = rowOffset + x
                val fade = bottomFadeAlpha(x * invW, yNorm, fadeStartCenter = fadeStartCenter)
                if (fade <= 0.004f) {
                    sharpPixels[idx] = 0
                } else if (fade < 1f) {
                    val blurMix = (1f - fade).coerceIn(0f, 1f)
                    val sPix = sharpPixels[idx]
                    val bPix = blurPixels[idx]
                    val sr = (sPix ushr 16) and 0xFF
                    val sg = (sPix ushr 8) and 0xFF
                    val sb = sPix and 0xFF
                    val sa = (sPix ushr 24) and 0xFF

                    val br = (bPix ushr 16) and 0xFF
                    val bg = (bPix ushr 8) and 0xFF
                    val bb = bPix and 0xFF
                    val ba = (bPix ushr 24) and 0xFF

                    val outR = (sr + (br - sr) * blurMix).roundToInt().coerceIn(0, 255)
                    val outG = (sg + (bg - sg) * blurMix).roundToInt().coerceIn(0, 255)
                    val outB = (sb + (bb - sb) * blurMix).roundToInt().coerceIn(0, 255)
                    val outA = ((sa + (ba - sa) * blurMix * 0.6f) * fade).roundToInt().coerceIn(0, 255)
                    sharpPixels[idx] = (outA shl 24) or (outR shl 16) or (outG shl 8) or outB
                }
            }
        }

        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            setPixels(sharpPixels, 0, w, 0, 0, w, h)
        }
    }

    private fun extractFeatheredOvalFromRes(
        context: Context,
        @DrawableRes resId: Int,
        leftFrac: Float,
        rightFrac: Float,
        topFrac: Float,
        bottomFrac: Float,
        solidRadius: Float,
        maxReferencePx: Int,
    ): Bitmap {
        val scaled = decodeScaledResource(context, resId, maxReferencePx)
        val sx = (scaled.width * leftFrac).roundToInt().coerceIn(0, scaled.width - 1)
        val sxEnd = (scaled.width * rightFrac).roundToInt().coerceIn(sx + 1, scaled.width)
        val sy = (scaled.height * topFrac).roundToInt().coerceIn(0, scaled.height - 1)
        val syEnd = (scaled.height * bottomFrac).roundToInt().coerceIn(sy + 1, scaled.height)
        val cw = (sxEnd - sx).coerceAtLeast(1)
        val ch = (syEnd - sy).coerceAtLeast(1)
        val pixels = IntArray(cw * ch)
        scaled.getPixels(pixels, 0, cw, sx, sy, cw, ch)
        scaled.recycle()

        val invW = 1f / (cw - 1).coerceAtLeast(1)
        val invH = 1f / (ch - 1).coerceAtLeast(1)
        for (y in 0 until ch) {
            val v = y * invH
            val rowOffset = y * cw
            for (x in 0 until cw) {
                val idx = rowOffset + x
                val keyed = chromaKeyPixel(pixels[idx])
                val mask = ovalFeatherAlpha(x * invW, v, solidRadius)
                if (mask <= 0.004f || keyed == 0) {
                    pixels[idx] = 0
                } else if (mask < 0.999f) {
                    val a = (keyed ushr 24) and 0xFF
                    val outA = (a * mask).roundToInt().coerceIn(0, 255)
                    pixels[idx] = (outA shl 24) or (keyed and 0x00FFFFFF)
                } else {
                    pixels[idx] = keyed
                }
            }
        }
        return Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, cw, 0, 0, cw, ch)
        }
    }

    /** Pure JVM helper converting Compose [androidx.compose.ui.graphics.Color] into packed ARGB int. */
    private fun colorToArgb(color: androidx.compose.ui.graphics.Color): Int {
        val a = (color.alpha * 255f).roundToInt().coerceIn(0, 255)
        val r = (color.red * 255f).roundToInt().coerceIn(0, 255)
        val g = (color.green * 255f).roundToInt().coerceIn(0, 255)
        val b = (color.blue * 255f).roundToInt().coerceIn(0, 255)
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }

    /** Pure JVM 3-stop diagonal grading color blend for silhouette cutout glow halos. */
    internal fun gradedGlowRgb(
        xNorm: Float,
        yNorm: Float,
        topArgb: Int,
        bottomArgb: Int,
        accentArgb: Int,
    ): Int {
        val t = (yNorm * 0.78f + xNorm * 0.22f).coerceIn(0f, 1f)
        val c0: Int
        val c1: Int
        val localT: Float
        if (t < 0.52f) {
            c0 = topArgb
            c1 = accentArgb
            localT = (t / 0.52f).coerceIn(0f, 1f)
        } else {
            c0 = accentArgb
            c1 = bottomArgb
            localT = ((t - 0.52f) / 0.48f).coerceIn(0f, 1f)
        }
        val r = (((c0 ushr 16) and 0xFF) + (((c1 ushr 16) and 0xFF) - ((c0 ushr 16) and 0xFF)) * localT).roundToInt().coerceIn(0, 255)
        val g = (((c0 ushr 8) and 0xFF) + (((c1 ushr 8) and 0xFF) - ((c0 ushr 8) and 0xFF)) * localT).roundToInt().coerceIn(0, 255)
        val b = ((c0 and 0xFF) + ((c1 and 0xFF) - (c0 and 0xFF)) * localT).roundToInt().coerceIn(0, 255)
        return (r shl 16) or (g shl 8) or b
    }

    /**
     * Generates a cached, soft, silhouette-hugging dual-tone graded glow halo directly from the
     * cutout alpha channel. Rendered at `1/4` resolution with separable blur + slight dilation so
     * hair strands, outfits, and ribbons glow smoothly with zero per-frame blur cost.
     */
    private fun createGradedSilhouetteGlow(
        cutout: Bitmap,
        topColorArgb: Int,
        bottomColorArgb: Int,
        accentColorArgb: Int,
    ): Bitmap {
        val w = (cutout.width / 4).coerceIn(64, 240)
        val h = (cutout.height / 4).coerceIn(96, 360)
        val small = Bitmap.createScaledBitmap(cutout, w, h, true)
        val px = IntArray(w * h)
        small.getPixels(px, 0, w, 0, 0, w, h)
        if (small !== cutout) small.recycle()

        // Extract alpha mask (0..255) and lightly dilate silhouette outward.
        val alphaA = FloatArray(w * h) { i -> ((px[i] ushr 24) and 0xFF) / 255f }
        val dilated = FloatArray(w * h)
        val dilateR = 3
        for (y in 0 until h) {
            val y0 = (y - dilateR).coerceAtLeast(0)
            val y1 = (y + dilateR).coerceAtMost(h - 1)
            val rowOff = y * w
            for (x in 0 until w) {
                val x0 = (x - dilateR).coerceAtLeast(0)
                val x1 = (x + dilateR).coerceAtMost(w - 1)
                var m = alphaA[rowOff + x]
                for (yy in y0..y1) {
                    val ro = yy * w
                    for (xx in x0..x1) {
                        val a = alphaA[ro + xx]
                        if (a > m) m = a
                    }
                }
                dilated[rowOff + x] = m
            }
        }

        // Two separable box-blur passes produce a silky Gaussian-like graded halo falloff.
        val buf = FloatArray(w * h)
        repeat(2) {
            blurHorizontal(dilated, buf, w, h, radius = 6)
            blurVertical(buf, dilated, w, h, radius = 6)
        }

        val invW = 1f / (w - 1).coerceAtLeast(1)
        val invH = 1f / (h - 1).coerceAtLeast(1)
        for (y in 0 until h) {
            val yNorm = y * invH
            val rowOff = y * w
            for (x in 0 until w) {
                val idx = rowOff + x
                val soft = (dilated[idx] * 1.45f).coerceIn(0f, 1f)
                // Boost crispness right along silhouette rim while tapering gently into background.
                val shaped = soft * (0.72f + 0.28f * soft)
                val outA = (shaped * 238f).roundToInt().coerceIn(0, 255)
                if (outA <= 2) {
                    px[idx] = 0
                } else {
                    val rgb = gradedGlowRgb(x * invW, yNorm, topColorArgb, bottomColorArgb, accentColorArgb)
                    px[idx] = (outA shl 24) or rgb
                }
            }
        }

        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            setPixels(px, 0, w, 0, 0, w, h)
        }
    }

    private fun blurHorizontal(src: FloatArray, dst: FloatArray, w: Int, h: Int, radius: Int) {
        val window = radius * 2 + 1
        for (y in 0 until h) {
            val rowOff = y * w
            var sum = 0f
            for (k in -radius..radius) {
                sum += src[rowOff + k.coerceIn(0, w - 1)]
            }
            for (x in 0 until w) {
                dst[rowOff + x] = sum / window
                val removeX = (x - radius).coerceIn(0, w - 1)
                val addX = (x + radius + 1).coerceIn(0, w - 1)
                sum += src[rowOff + addX] - src[rowOff + removeX]
            }
        }
    }

    private fun blurVertical(src: FloatArray, dst: FloatArray, w: Int, h: Int, radius: Int) {
        val window = radius * 2 + 1
        for (x in 0 until w) {
            var sum = 0f
            for (k in -radius..radius) {
                sum += src[k.coerceIn(0, h - 1) * w + x]
            }
            for (y in 0 until h) {
                dst[y * w + x] = sum / window
                val removeY = (y - radius).coerceIn(0, h - 1)
                val addY = (y + radius + 1).coerceIn(0, h - 1)
                sum += src[addY * w + x] - src[removeY * w + x]
            }
        }
    }
}
