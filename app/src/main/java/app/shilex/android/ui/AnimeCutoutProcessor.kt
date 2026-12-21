package app.shilex.android.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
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

/** Soft-feathered transparent cropped hair strip with zero sharp inner vertical seams. */
internal data class FeatheredHairStrip(
    val bitmap: ImageBitmap,
    val xStartFrac: Float,
    val xEndFrac: Float,
)

/** Transparent anime cutout frame + soft-feathered layers for seamless split-rig animation and side rim glow. */
internal data class AnimeCutoutAssets(
    val idle: ImageBitmap,
    val headFeathered: ImageBitmap,
    val torsoFeathered: ImageBitmap,
    val talkMouthFeathered: ImageBitmap,
    val talkMouthRect: MouthOverlayRect,
    val blinkEyesFeathered: ImageBitmap,
    val blinkEyesRect: EyesOverlayRect,
    val leftHair: FeatheredHairStrip,
    val rightHair: FeatheredHairStrip?,
    val glowMask: ImageBitmap,
)

/**
 * Converts solid chroma-green (#00FF00) anime sprite JPGs into crisp, transparent floating
 * cutouts with smooth edge feathering, green-spill removal, soft bottom chest fade, soft
 * elliptical mouth/eye overlays (zero rectangular clipping), feathered head/neck blend, and
 * a pre-blurred silhouette mask used for glowing side halos. Cached in memory once per spec.
 */
internal object AnimeCutoutProcessor {
    private const val MAX_CUTOUT_PX = 480
    private val cache = LruCache<String, AnimeCutoutAssets>(8)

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

        val mouthRect = paddedMouthBounds(spec)
        val mouthBmp = buildOvalFeatheredCrop(
            source = talkBmp,
            leftFrac = mouthRect.left,
            rightFrac = mouthRect.right,
            topFrac = mouthRect.top,
            bottomFrac = mouthRect.bottom,
            solidRadius = 0.46f,
        )

        val eyesRect = paddedEyesBounds(spec)
        val eyesBmp = buildOvalFeatheredCrop(
            source = blinkBmp,
            leftFrac = eyesRect.left,
            rightFrac = eyesRect.right,
            topFrac = eyesRect.top,
            bottomFrac = eyesRect.bottom,
            solidRadius = 0.56f,
        )

        val (leftHair, rightHair) = buildHairStrips(idleBmp, spec.hairLayout)
        val glowBmp = buildSoftGlowMask(idleBmp)

        talkBmp.recycle()
        blinkBmp.recycle()

        return AnimeCutoutAssets(
            idle = idleBmp.asImageBitmap(),
            headFeathered = headBmp.asImageBitmap(),
            torsoFeathered = torsoBmp.asImageBitmap(),
            talkMouthFeathered = mouthBmp.asImageBitmap(),
            talkMouthRect = mouthRect,
            blinkEyesFeathered = eyesBmp.asImageBitmap(),
            blinkEyesRect = eyesRect,
            leftHair = leftHair,
            rightHair = rightHair,
            glowMask = glowBmp.asImageBitmap(),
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
     * Smooth head/neck bottom feather (`1f` across entire face, chin, jaw & upper neck -> `0f` into collar).
     * Eliminates hard horizontal neck/jaw seams when the head tilts or nods independently.
     */
    internal fun headNeckFeatherAlpha(yNorm: Float, neckJointY: Float): Float {
        val fadeStart = (neckJointY + 0.020f).coerceIn(0.30f, 0.85f)
        val fadeEnd = (neckJointY + 0.095f).coerceIn(fadeStart + 0.02f, 0.96f)
        if (yNorm <= fadeStart) return 1f
        if (yNorm >= fadeEnd) return 0f
        val t = ((yNorm - fadeStart) / (fadeEnd - fadeStart)).coerceIn(0f, 1f)
        return 1f - smoothstep(t)
    }

    /**
     * Smooth torso top feather (`0f` above collar -> `1f` below neck base) so anchored torso sits
     * seamlessly beneath the rotating feathered neck without ever clipping the jaw/chin.
     */
    internal fun torsoTopFeatherAlpha(yNorm: Float, neckJointY: Float): Float {
        val fadeStart = (neckJointY - 0.015f).coerceIn(0.20f, 0.80f)
        val fadeEnd = (neckJointY + 0.030f).coerceIn(fadeStart + 0.01f, 0.90f)
        if (yNorm <= fadeStart) return 0f
        if (yNorm >= fadeEnd) return 1f
        val t = ((yNorm - fadeStart) / (fadeEnd - fadeStart)).coerceIn(0f, 1f)
        return smoothstep(t)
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

    private fun buildHairStrips(source: Bitmap, layout: HairLayout): Pair<FeatheredHairStrip, FeatheredHairStrip?> {
        return when (layout) {
            HairLayout.CyberLeftFlow -> {
                val left = buildFeatheredHairStrip(source, xStartFrac = 0f, xEndFrac = 0.34f, featherLeft = false, featherRight = true)
                left to null
            }
            HairLayout.SymmetricLongHair -> {
                val left = buildFeatheredHairStrip(source, xStartFrac = 0f, xEndFrac = 0.30f, featherLeft = false, featherRight = true)
                val right = buildFeatheredHairStrip(source, xStartFrac = 0.70f, xEndFrac = 1f, featherLeft = true, featherRight = false)
                left to right
            }
            HairLayout.UpperHairTufts -> {
                val left = buildFeatheredHairStrip(source, xStartFrac = 0f, xEndFrac = 0.33f, featherLeft = false, featherRight = true)
                val right = buildFeatheredHairStrip(source, xStartFrac = 0.67f, xEndFrac = 1f, featherLeft = true, featherRight = false)
                left to right
            }
        }
    }

    private fun buildFeatheredHairStrip(
        source: Bitmap,
        xStartFrac: Float,
        xEndFrac: Float,
        featherLeft: Boolean,
        featherRight: Boolean,
    ): FeatheredHairStrip {
        val sx = (source.width * xStartFrac).roundToInt().coerceIn(0, source.width - 1)
        val sxEnd = (source.width * xEndFrac).roundToInt().coerceIn(sx + 1, source.width)
        val cw = (sxEnd - sx).coerceAtLeast(1)
        val ch = source.height
        val pixels = IntArray(cw * ch)
        source.getPixels(pixels, 0, cw, sx, 0, cw, ch)
        val featherZone = 0.28f
        val invW = 1f / (cw - 1).coerceAtLeast(1)
        for (x in 0 until cw) {
            val u = x * invW
            val mask = when {
                featherRight && u > (1f - featherZone) -> {
                    1f - smoothstep(((u - (1f - featherZone)) / featherZone).coerceIn(0f, 1f))
                }
                featherLeft && u < featherZone -> {
                    smoothstep((u / featherZone).coerceIn(0f, 1f))
                }
                else -> 1f
            }
            if (mask >= 0.999f) continue
            for (y in 0 until ch) {
                val idx = y * cw + x
                val p = pixels[idx]
                val a = (p ushr 24) and 0xFF
                if (a == 0) continue
                val outA = (a * mask).roundToInt().coerceIn(0, 255)
                pixels[idx] = (outA shl 24) or (p and 0x00FFFFFF)
            }
        }
        val bmp = Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, cw, 0, 0, cw, ch)
        }
        return FeatheredHairStrip(bitmap = bmp.asImageBitmap(), xStartFrac = xStartFrac, xEndFrac = xEndFrac)
    }

    /** Builds a soft low-res blurred white silhouette mask for cheap GPU-tinted side rim glow. */
    private fun buildSoftGlowMask(source: Bitmap): Bitmap {
        val tinySize = 96
        val tiny = Bitmap.createScaledBitmap(source, tinySize, tinySize, true)
        val pixels = IntArray(tinySize * tinySize)
        tiny.getPixels(pixels, 0, tinySize, 0, 0, tinySize, tinySize)
        for (i in pixels.indices) {
            val a = (pixels[i] ushr 24) and 0xFF
            pixels[i] = if (a > 8) (a shl 24) or 0x00FFFFFF else 0
        }
        tiny.setPixels(pixels, 0, tinySize, 0, 0, tinySize, tinySize)

        val passTight = Bitmap.createScaledBitmap(tiny, 64, 64, true)
        val passMid = Bitmap.createScaledBitmap(passTight, 36, 36, true)
        val passWide = Bitmap.createScaledBitmap(passMid, 128, 128, true)
        val passMidUp = Bitmap.createScaledBitmap(passMid, 128, 128, true)
        val passTightUp = Bitmap.createScaledBitmap(passTight, 128, 128, true)

        val result = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        paint.alpha = 155
        canvas.drawBitmap(passWide, 0f, 0f, paint)
        paint.alpha = 145
        canvas.drawBitmap(passMidUp, 0f, 0f, paint)
        paint.alpha = 200
        canvas.drawBitmap(passTightUp, 0f, 0f, paint)
        passTight.recycle()
        passMid.recycle()
        passWide.recycle()
        passMidUp.recycle()
        passTightUp.recycle()
        tiny.recycle()
        return result
    }
}
