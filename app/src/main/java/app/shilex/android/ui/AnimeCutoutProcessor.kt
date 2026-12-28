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

/**
 * Converts solid chroma-green (#00FF00) anime sprite JPGs into crisp, transparent floating
 * cutouts with smooth edge feathering, green-spill removal, soft bottom chest fade for compact
 * docks, a crisp `fullBody` bitmap for Full-Screen stage mode, and soft elliptical mouth/eye
 * overlays extracted directly from cropped regions to minimize CPU and memory load.
 */
internal object AnimeCutoutProcessor {
    private const val MAX_CUTOUT_PX = 768
    private const val MAX_FULL_BODY_PX = 1024
    private const val MAX_TALL_FULL_BODY_PX = 1376
    private val cache = LruCache<String, AnimeCutoutAssets>(4)
    private val fullBodyCache = LruCache<String, ImageBitmap>(3)

    fun getOrProcessFullBody(
        context: Context,
        spec: AnimeCharacterSpec,
    ): ImageBitmap {
        fullBodyCache.get(spec.id)?.let { return it }
        val bmp = processChromaCutout(context, spec.fullBodyRes, maxPx = MAX_TALL_FULL_BODY_PX)
        return bmp.asImageBitmap().also { fullBodyCache.put(spec.id, it) }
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
    internal fun bottomFadeAlpha(xNorm: Float, yNorm: Float): Float {
        val distFromCenter = abs(xNorm - 0.5f) * 2f // 0 at center, 1 at outer sides
        val organicWave = sin(xNorm * 9.5f) * 0.022f + cos(xNorm * 5.1f) * 0.018f
        // Fade begins just slightly below the chest (~0.62 center, ~0.42 outer sides) for ALL characters.
        val fadeStart = (0.62f - distFromCenter * distFromCenter * 0.20f + organicWave).coerceIn(0.38f, 0.68f)
        val fadeEnd = (fadeStart + 0.22f).coerceAtMost(0.88f)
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
                val fade = bottomFadeAlpha(x * invW, yNorm)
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
}
