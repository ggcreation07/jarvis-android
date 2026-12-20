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
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Transparent anime cutout frame paired with a soft silhouette alpha mask for contour side glow. */
internal data class AnimeCutoutAssets(
    val idle: ImageBitmap,
    val talk: ImageBitmap,
    val blink: ImageBitmap,
    val glowMask: ImageBitmap,
)

/**
 * Converts solid chroma-green (#00FF00) anime sprite JPGs into crisp, transparent floating
 * cutouts with smooth edge feathering, green-spill removal, soft bottom chest fade, and a
 * pre-blurred silhouette mask used for glowing side halos. Cached in memory once per drawable.
 */
internal object AnimeCutoutProcessor {
    private const val MAX_CUTOUT_PX = 480
    private val cache = LruCache<Int, AnimeCutoutAssets>(8)

    fun getOrProcess(
        context: Context,
        key: Int,
        @DrawableRes idleRes: Int,
        @DrawableRes talkRes: Int,
        @DrawableRes blinkRes: Int,
    ): AnimeCutoutAssets {
        cache.get(key)?.let { return it }
        val idleBmp = processCutout(context, idleRes)
        val talkBmp = processCutout(context, talkRes)
        val blinkBmp = processCutout(context, blinkRes)
        val glowBmp = buildSoftGlowMask(idleBmp)
        return AnimeCutoutAssets(
            idle = idleBmp.asImageBitmap(),
            talk = talkBmp.asImageBitmap(),
            blink = blinkBmp.asImageBitmap(),
            glowMask = glowBmp.asImageBitmap(),
        ).also { cache.put(key, it) }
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
        val distFromCenter = kotlin.math.abs(xNorm - 0.5f) * 2f // 0 at center, 1 at outer sides
        val organicWave = sin(xNorm * 9.5f) * 0.022f + cos(xNorm * 5.1f) * 0.018f
        // Fade begins just slightly below the chest (~0.62 center, ~0.42 outer sides) for ALL characters.
        val fadeStart = (0.62f - distFromCenter * distFromCenter * 0.20f + organicWave).coerceIn(0.38f, 0.68f)
        val fadeEnd = (fadeStart + 0.22f).coerceAtMost(0.88f)
        if (yNorm <= fadeStart) return 1f
        if (yNorm >= fadeEnd) return 0f
        val t = ((yNorm - fadeStart) / (fadeEnd - fadeStart)).coerceIn(0f, 1f)
        // Smoothstep S-curve for silky natural mist fade.
        return 1f - (t * t * (3f - 2f * t))
    }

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

        // First chroma-key the entire sprite cleanly.
        for (i in sharpPixels.indices) {
            sharpPixels[i] = chromaKeyPixel(sharpPixels[i])
        }

        val sharpOut = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        sharpOut.setPixels(sharpPixels, 0, w, 0, 0, w, h)

        // Create a softly blurred copy used to melt the lower chest/edges into a dreamy mist.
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
                    // Blend sharp → blurred progressively as the curved fade dissolves outward/downward.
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

    /** Builds a soft low-res blurred white silhouette mask for cheap GPU-tinted side rim glow. */
    private fun buildSoftGlowMask(source: Bitmap): Bitmap {
        val tinySize = 96
        val tiny = Bitmap.createScaledBitmap(source, tinySize, tinySize, true)
        val pixels = IntArray(tinySize * tinySize)
        tiny.getPixels(pixels, 0, tinySize, 0, 0, tinySize, tinySize)
        // Convert to pure white alpha silhouette so Compose can tint it cleanly per emotion.
        for (i in pixels.indices) {
            val a = (pixels[i] ushr 24) and 0xFF
            pixels[i] = if (a > 8) (a shl 24) or 0x00FFFFFF else 0
        }
        tiny.setPixels(pixels, 0, tinySize, 0, 0, tinySize, tinySize)

        // Multi-pass box blur via repeated downsample/upsample for tight cyber rim + soft outer halo.
        val passTight = Bitmap.createScaledBitmap(tiny, 64, 64, true)
        val passMid = Bitmap.createScaledBitmap(passTight, 36, 36, true)
        val passWide = Bitmap.createScaledBitmap(passMid, 128, 128, true)
        val passMidUp = Bitmap.createScaledBitmap(passMid, 128, 128, true)
        val passTightUp = Bitmap.createScaledBitmap(passTight, 128, 128, true)

        val result = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        // Outer dreamy aura mist.
        paint.alpha = 165
        canvas.drawBitmap(passWide, 0f, 0f, paint)
        // Mid silhouette halo.
        paint.alpha = 155
        canvas.drawBitmap(passMidUp, 0f, 0f, paint)
        // Tight luminous rim right along hair/headset/jacket edges.
        paint.alpha = 215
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
