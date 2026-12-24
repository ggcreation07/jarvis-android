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

/** Transparent anime cutout layers for clean zero-doubling articulated body-part animation. */
internal data class AnimeCutoutAssets(
    val idle: ImageBitmap,
    val headFeathered: ImageBitmap,
    val torsoCenter: ImageBitmap,
    val leftShoulder: ImageBitmap,
    val rightShoulder: ImageBitmap,
    val talkMouthFeathered: ImageBitmap,
    val talkMouthRect: MouthOverlayRect,
    val blinkEyesFeathered: ImageBitmap,
    val blinkEyesRect: EyesOverlayRect,
)

/**
 * Converts solid chroma-green (#00FF00) anime sprite JPGs into crisp, transparent floating
 * cutouts with smooth edge feathering, green-spill removal, soft bottom chest fade, soft
 * elliptical mouth/eye overlays (zero rectangular clipping), feathered head/neck blend, and
 * a pre-blurred silhouette mask used for glowing side halos. Cached in memory once per spec.
 */
internal object AnimeCutoutProcessor {
    private const val MAX_CUTOUT_PX = 480
    private val cache = LruCache<String, AnimeCutoutAssets>(12)

    fun getOrProcess(
        context: Context,
        spec: AnimeCharacterSpec,
    ): AnimeCutoutAssets {
        cache.get(spec.id)?.let { return it }
        val idleBmp = processCutout(context, spec.idleRes)
        val talkBmp = processCutout(context, spec.talkRes)
        val blinkBmp = processCutout(context, spec.blinkRes)

        val headBmp = buildHeadFeathered(idleBmp, spec.neckJointY)
        val torsoBmp = buildTorsoFeathered(idleBmp, spec.neckJointY)

        val (torsoCenterBmp, leftShoulderBmp, rightShoulderBmp) = buildArticulatedTorsoParts(torsoBmp)

        val mouthRect = paddedMouthBounds(spec)
        val mouthBmp = buildOvalFeatheredCrop(
            source = talkBmp,
            leftFrac = mouthRect.left,
            rightFrac = mouthRect.right,
            topFrac = mouthRect.top,
            bottomFrac = mouthRect.bottom,
            solidRadius = 0.44f,
        )

        val eyesRect = paddedEyesBounds(spec)
        val eyesBmp = buildOvalFeatheredCrop(
            source = blinkBmp,
            leftFrac = eyesRect.left,
            rightFrac = eyesRect.right,
            topFrac = eyesRect.top,
            bottomFrac = eyesRect.bottom,
            solidRadius = 0.54f,
        )

        torsoBmp.recycle()
        talkBmp.recycle()
        blinkBmp.recycle()

        return AnimeCutoutAssets(
            idle = idleBmp.asImageBitmap(),
            headFeathered = headBmp.asImageBitmap(),
            torsoCenter = torsoCenterBmp.asImageBitmap(),
            leftShoulder = leftShoulderBmp.asImageBitmap(),
            rightShoulder = rightShoulderBmp.asImageBitmap(),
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

    private fun processCutout(context: Context, @DrawableRes resId: Int): Bitmap {
        val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val decoded = BitmapFactory.decodeResource(context.resources, resId, opts)
            ?: return Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        val scaled = if (decoded.width > MAX_CUTOUT_PX || decoded.height > MAX_CUTOUT_PX) {
            val ratio = MAX_CUTOUT_PX.toFloat() / max(decoded.width, decoded.height)
            Bitmap.createScaledBitmap(
                decoded,
                (decoded.width * ratio).roundToInt().coerceAtLeast(1),
                (decoded.height * ratio).roundToInt().coerceAtLeast(1),
                true,
            ).also { if (it !== decoded) decoded.recycle() }
        } else {
            decoded
        }

        val w = scaled.width
        val h = scaled.height
        val sharpPixels = IntArray(w * h)
        scaled.getPixels(sharpPixels, 0, w, 0, 0, w, h)

        for (i in sharpPixels.indices) {
            sharpPixels[i] = chromaKeyPixel(sharpPixels[i])
        }

        val sharpOut = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        sharpOut.setPixels(sharpPixels, 0, w, 0, 0, w, h)

        // Soft blurred copy used to melt the lower chest/edges into a dreamy mist.
        val blurDown = Bitmap.createScaledBitmap(sharpOut, (w / 6).coerceAtLeast(16), (h / 6).coerceAtLeast(16), true)
        val blurUp = Bitmap.createScaledBitmap(blurDown, w, h, true)
        val blurPixels = IntArray(w * h)
        blurUp.getPixels(blurPixels, 0, w, 0, 0, w, h)
        blurDown.recycle()
        blurUp.recycle()

        val invW = 1f / (w - 1).coerceAtLeast(1)
        val invH = 1f / (h - 1).coerceAtLeast(1)

        for (y in 0 until h) {
            val yNorm = y * invH
            val rowOffset = y * w
            for (x in 0 until w) {
                val idx = rowOffset + x
                val xNorm = x * invW
                val fade = bottomFadeAlpha(xNorm, yNorm)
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

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(sharpPixels, 0, w, 0, 0, w, h)
        sharpOut.recycle()
        if (scaled !== out) scaled.recycle()
        return out
    }

    private fun buildHeadFeathered(source: Bitmap, neckJointY: Float): Bitmap {
        val w = source.width
        val h = source.height
        val pixels = IntArray(w * h)
        source.getPixels(pixels, 0, w, 0, 0, w, h)
        val invH = 1f / (h - 1).coerceAtLeast(1)
        for (y in 0 until h) {
            val mask = headNeckFeatherAlpha(y * invH, neckJointY)
            if (mask >= 0.999f) continue
            val rowOffset = y * w
            if (mask <= 0.004f) {
                for (x in 0 until w) pixels[rowOffset + x] = 0
            } else {
                for (x in 0 until w) {
                    val p = pixels[rowOffset + x]
                    val a = ((p ushr 24) and 0xFF)
                    if (a == 0) continue
                    val outA = (a * mask).roundToInt().coerceIn(0, 255)
                    pixels[rowOffset + x] = (outA shl 24) or (p and 0x00FFFFFF)
                }
            }
        }
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, w, 0, 0, w, h)
        }
    }

    private fun buildTorsoFeathered(source: Bitmap, neckJointY: Float): Bitmap {
        val w = source.width
        val h = source.height
        val pixels = IntArray(w * h)
        source.getPixels(pixels, 0, w, 0, 0, w, h)
        val invH = 1f / (h - 1).coerceAtLeast(1)
        for (y in 0 until h) {
            val mask = torsoTopFeatherAlpha(y * invH, neckJointY)
            if (mask >= 0.999f) continue
            val rowOffset = y * w
            if (mask <= 0.004f) {
                for (x in 0 until w) pixels[rowOffset + x] = 0
            } else {
                for (x in 0 until w) {
                    val p = pixels[rowOffset + x]
                    val a = (p ushr 24) and 0xFF
                    if (a == 0) continue
                    val outA = (a * mask).roundToInt().coerceIn(0, 255)
                    pixels[rowOffset + x] = (outA shl 24) or (p and 0x00FFFFFF)
                }
            }
        }
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, w, 0, 0, w, h)
        }
    }

    private fun buildOvalFeatheredCrop(
        source: Bitmap,
        leftFrac: Float,
        rightFrac: Float,
        topFrac: Float,
        bottomFrac: Float,
        solidRadius: Float,
    ): Bitmap {
        val sx = (source.width * leftFrac).roundToInt().coerceIn(0, source.width - 1)
        val sxEnd = (source.width * rightFrac).roundToInt().coerceIn(sx + 1, source.width)
        val sy = (source.height * topFrac).roundToInt().coerceIn(0, source.height - 1)
        val syEnd = (source.height * bottomFrac).roundToInt().coerceIn(sy + 1, source.height)
        val cw = (sxEnd - sx).coerceAtLeast(1)
        val ch = (syEnd - sy).coerceAtLeast(1)
        val pixels = IntArray(cw * ch)
        source.getPixels(pixels, 0, cw, sx, sy, cw, ch)
        val invW = 1f / (cw - 1).coerceAtLeast(1)
        val invH = 1f / (ch - 1).coerceAtLeast(1)
        for (y in 0 until ch) {
            val v = y * invH
            val rowOffset = y * cw
            for (x in 0 until cw) {
                val u = x * invW
                val mask = ovalFeatherAlpha(u, v, solidRadius)
                val idx = rowOffset + x
                if (mask <= 0.004f) {
                    pixels[idx] = 0
                } else if (mask < 0.999f) {
                    val p = pixels[idx]
                    val a = (p ushr 24) and 0xFF
                    if (a == 0) continue
                    val outA = (a * mask).roundToInt().coerceIn(0, 255)
                    pixels[idx] = (outA shl 24) or (p and 0x00FFFFFF)
                }
            }
        }
        return Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, cw, 0, 0, cw, ch)
        }
    }

    /** Splits [torsoSource] into center chest + independent left/right shoulders with zero ghosted duplicate outer strips. */
    private fun buildArticulatedTorsoParts(torsoSource: Bitmap): Triple<Bitmap, Bitmap, Bitmap> {
        val w = torsoSource.width
        val h = torsoSource.height
        val src = IntArray(w * h)
        torsoSource.getPixels(src, 0, w, 0, 0, w, h)
        val centerPx = IntArray(w * h)
        val leftPx = IntArray(w * h)
        val rightPx = IntArray(w * h)
        val invW = 1f / (w - 1).coerceAtLeast(1)

        for (x in 0 until w) {
            val xNorm = x * invW
            val cMask = torsoCoreBackdropMask(xNorm)
            val lMask = shoulderLeftMask(xNorm)
            val rMask = shoulderRightMask(xNorm)
            for (y in 0 until h) {
                val idx = y * w + x
                val p = src[idx]
                val a = (p ushr 24) and 0xFF
                if (a == 0) continue
                val rgb = p and 0x00FFFFFF
                if (cMask > 0.004f) {
                    val ca = (a * cMask).roundToInt().coerceIn(0, 255)
                    centerPx[idx] = (ca shl 24) or rgb
                }
                if (lMask > 0.004f) {
                    val la = (a * lMask).roundToInt().coerceIn(0, 255)
                    leftPx[idx] = (la shl 24) or rgb
                }
                if (rMask > 0.004f) {
                    val ra = (a * rMask).roundToInt().coerceIn(0, 255)
                    rightPx[idx] = (ra shl 24) or rgb
                }
            }
        }

        val centerBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { setPixels(centerPx, 0, w, 0, 0, w, h) }
        val leftBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { setPixels(leftPx, 0, w, 0, 0, w, h) }
        val rightBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { setPixels(rightPx, 0, w, 0, 0, w, h) }
        return Triple(centerBmp, leftBmp, rightBmp)
    }
}
