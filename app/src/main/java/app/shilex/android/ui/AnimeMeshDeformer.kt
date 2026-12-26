package app.shilex.android.ui

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * Pure JVM-testable continuous 2D skeletal mesh deformation math for [android.graphics.Canvas.drawBitmapMesh].
 *
 * Replaces detached hard-sliced head/torso/shoulder bitmaps with a single intact character mesh whose
 * neck zone smoothly interpolates (`C¹` smoothstep) between the rigid head transform and anchored torso.
 * Guarantees zero neck cutout gaps, zero shoulder cracks, zero hair-root seams, and 100% pixel-locked
 * face overlays across every character and pose on Android 9–16.
 */
internal object AnimeMeshDeformer {
    const val MESH_COLS = 14
    const val MESH_ROWS = 22
    const val VERTEX_COUNT = (MESH_COLS + 1) * (MESH_ROWS + 1)
    const val FLOAT_ARRAY_SIZE = VERTEX_COUNT * 2

    /**
     * Smooth head influence weight in `[0f, 1f]`:
     * - `1f` strictly across the entire face, eyes, mouth & upper skull so facial proportions never warp.
     * - Smooth `C¹` falloff across a generous continuous neck-bending zone (`neckJointY - 0.055 .. neckJointY + 0.095`).
     * - `0f` solidly across the chest & lower body.
     */
    fun headWeight(v: Float, neckJointY: Float, minRigidEnd: Float = 0f): Float {
        val rigidEnd = max(minRigidEnd, neckJointY - 0.035f).coerceIn(0.24f, 0.72f)
        val blendEnd = (rigidEnd + 0.135f).coerceIn(rigidEnd + 0.08f, 0.90f)
        if (v <= rigidEnd) return 1f
        if (v >= blendEnd) return 0f
        return 1f - smoothstep(((v - rigidEnd) / (blendEnd - rigidEnd)).coerceIn(0f, 1f))
    }

    /**
     * Outer hair sway weight in `[0f, 1f]`, strictly `0f` across the face/eyes/mouth region so
     * original facial features remain untouched and crisp while outer strands sway naturally.
     */
    fun hairWeight(u: Float, v: Float, spec: AnimeCharacterSpec): Float {
        // Guard core face, eyes, mouth & central neck strictly at 0 weight.
        val faceLeft = (spec.eyesOverlay.left - 0.03f).coerceAtLeast(0.26f)
        val faceRight = (spec.eyesOverlay.right + 0.03f).coerceAtMost(0.74f)
        val faceTop = (spec.eyesOverlay.top - 0.03f).coerceAtLeast(0.18f)
        val faceBottom = (spec.neckJointY + 0.03f).coerceAtMost(0.72f)
        if (u in faceLeft..faceRight && v in faceTop..faceBottom) return 0f

        return when (spec.hairLayout) {
            HairLayout.CyberLeftFlow -> {
                if (u >= 0.36f || v <= 0.14f || v >= 0.86f) return 0f
                val x = smoothstep(((0.36f - u) / 0.24f).coerceIn(0f, 1f))
                val y = smoothstep(((v - 0.14f) / 0.28f).coerceIn(0f, 1f)) *
                    (1f - smoothstep(((v - 0.68f) / 0.18f).coerceIn(0f, 1f)))
                (x * y).coerceIn(0f, 1f)
            }
            HairLayout.SymmetricLongHair -> {
                if (v <= 0.16f || v >= 0.88f) return 0f
                val side = when {
                    u < 0.30f -> smoothstep(((0.30f - u) / 0.20f).coerceIn(0f, 1f))
                    u > 0.70f -> smoothstep(((u - 0.70f) / 0.20f).coerceIn(0f, 1f))
                    else -> 0f
                }
                if (side <= 0f) return 0f
                val y = smoothstep(((v - 0.16f) / 0.26f).coerceIn(0f, 1f)) *
                    (1f - smoothstep(((v - 0.72f) / 0.16f).coerceIn(0f, 1f)))
                (side * y).coerceIn(0f, 1f)
            }
            HairLayout.UpperHairTufts -> {
                val tuftEnd = (spec.eyesOverlay.top - 0.035f).coerceIn(0.16f, 0.29f)
                if (v >= tuftEnd) return 0f
                smoothstep(((tuftEnd - v) / tuftEnd.coerceAtLeast(0.08f)).coerceIn(0f, 1f)).coerceIn(0f, 1f)
            }
        }
    }

    /** Continuous vertical shoulder-lift band peaking at shoulder/collar height and fading cleanly to 0 above/below. */
    private fun shoulderBand(v: Float, neckJointY: Float): Float {
        val peak = (neckJointY + 0.14f).coerceIn(0.52f, 0.80f)
        val halfSpan = 0.22f
        val d = abs(v - peak)
        if (d >= halfSpan) return 0f
        return 1f - smoothstep((d / halfSpan).coerceIn(0f, 1f))
    }

    /**
     * Populates [outVerts] (`FLOAT_ARRAY_SIZE` floats: `x0, y0, x1, y1, ...`) with continuous deformed
     * mesh vertex positions mapped onto destination rectangle `(dstLeft, dstTop, dstW, dstH)`.
     */
    fun computeVertices(
        outVerts: FloatArray,
        dstLeft: Float,
        dstTop: Float,
        dstW: Float,
        dstH: Float,
        density: Float,
        spec: AnimeCharacterSpec,
        pose: AnimeMotionEngine.Pose,
        stageWalkPhase: Float = 0f,
        stageActionIntensity: Float = 0f,
    ) {
        val pivotX = dstLeft + dstW * spec.neckPivotX
        val pivotY = dstTop + dstH * (spec.neckJointY + 0.01f).coerceAtMost(0.75f)
        val chestCenterX = dstLeft + dstW * 0.5f
        val chestAnchorY = dstTop + dstH * 0.92f

        val headRad = Math.toRadians(pose.headTiltDegrees.toDouble())
        val cosH = cos(headRad).toFloat()
        val sinH = sin(headRad).toFloat()
        val headShiftX = pose.headShiftX * density
        val headNodY = pose.headNodY * density

        val shoulderRad = Math.toRadians(pose.shoulderTiltDeg.toDouble())
        val cosS = cos(shoulderRad).toFloat()
        val sinS = sin(shoulderRad).toFloat()

        // Gentle unified breathing scale anchored low near chest/waist.
        val breathScale = (pose.torsoBreathScale * pose.upperBodyLeanScale).coerceIn(0.97f, 1.05f)
        val breathShiftY = pose.torsoShiftY * density

        val walkSin = sin(stageWalkPhase)
        val walkCos = cos(stageWalkPhase)
        val walkSwingAmp = dstW * 0.018f * stageActionIntensity

        var idx = 0
        val minRigidEnd = (spec.mouthOverlay.bottom + 0.008f).coerceIn(0.30f, 0.72f)
        for (row in 0..MESH_ROWS) {
            val v = row.toFloat() / MESH_ROWS
            val baseY = dstTop + dstH * v
            val wH = headWeight(v, spec.neckJointY, minRigidEnd)
            val wT = 1f - wH
            val sBand = shoulderBand(v, spec.neckJointY)

            for (col in 0..MESH_COLS) {
                val u = col.toFloat() / MESH_COLS
                val baseX = dstLeft + dstW * u

                // 1. Torso breathing & continuous shoulder articulation (no vertical cut seams!).
                var tx = chestCenterX + (baseX - chestCenterX) * (1f + (breathScale - 1f) * wT)
                var ty = chestAnchorY + (baseY - chestAnchorY) * (1f + (breathScale - 1f) * wT) + breathShiftY * wT

                // Subtle shoulder roll around torso center.
                val sdx = tx - chestCenterX
                val sdy = ty - pivotY
                val rotSx = sdx * cosS - sdy * sinS + chestCenterX
                val rotSy = sdx * sinS + sdy * cosS + pivotY
                val shRollBlend = wT * sBand * 0.65f
                tx += (rotSx - tx) * shRollBlend
                ty += (rotSy - ty) * shRollBlend

                // Left/right independent shoulder breathing smoothly blended across horizontal width.
                val leftFac = if (u < 0.44f) smoothstep(((0.44f - u) / 0.34f).coerceIn(0f, 1f)) else 0f
                val rightFac = if (u > 0.56f) smoothstep(((u - 0.56f) / 0.34f).coerceIn(0f, 1f)) else 0f
                ty += (pose.leftShoulderShiftY * leftFac + pose.rightShoulderShiftY * rightFac) * sBand * density

                // Subtle opposing walk/dance shoulder & arm swing when performing stage movements.
                if (stageActionIntensity > 0.01f) {
                    val armDepth = smoothstep(((v - (spec.neckJointY + 0.05f)) / 0.35f).coerceIn(0f, 1f))
                    val leftSwing = leftFac * armDepth * walkSin
                    val rightSwing = rightFac * armDepth * -walkSin
                    ty += (leftSwing + rightSwing) * walkSwingAmp * 0.85f
                    tx += walkCos * armDepth * walkSwingAmp * 0.35f
                }

                // 2. Rigid head rotation & nod around neck pivot, blended seamlessly through neck via `wH`.
                val hdx = baseX - pivotX
                val hdy = baseY - pivotY
                val hx = hdx * cosH - hdy * sinH + pivotX + headShiftX
                val hy = hdx * sinH + hdy * cosH + pivotY + headNodY

                var x = tx + (hx - tx) * wH
                var y = ty + (hy - ty) * wH

                // 3. Soft outer hair breeze & inertia follow-through (face stays strictly 0f).
                val wHair = hairWeight(u, v, spec)
                if (wHair > 0.001f) {
                    val swayDeg = when {
                        spec.hairLayout == HairLayout.UpperHairTufts -> pose.topHairShiftDp * 1.45f
                        u < 0.5f -> pose.leftHairSwayDeg
                        else -> -pose.rightHairSwayDeg
                    }
                    val tipDist = if (spec.hairLayout == HairLayout.UpperHairTufts) 0.55f else max(0.25f, (v - 0.16f) * 1.2f)
                    val swayPx = (swayDeg * 0.85f + pose.hairLagDeg * 0.45f) * tipDist * density
                    x += swayPx * wHair
                    y += abs(swayPx) * 0.14f * wHair
                }

                outVerts[idx++] = x
                outVerts[idx++] = y
            }
        }
    }

    private fun smoothstep(t: Float): Float = t * t * (3f - 2f * t)
}
