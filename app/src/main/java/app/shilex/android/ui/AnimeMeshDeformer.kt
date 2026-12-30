package app.shilex.android.ui

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin

/**
 * Pure JVM-testable continuous 2D skeletal mesh deformation math for [android.graphics.Canvas.drawBitmapMesh].
 *
 * Deforms the portrait smoothly across neck/shoulders/hair AND directly animates the character's
 * **REAL painted eyes & mouth** (local blink squish, subtle gaze shift, lip-sync opening & smile)
 * with zero fake painted overlays anywhere on Floating Orb, Home, Assist Dock, or Character Picker.
 */
internal object AnimeMeshDeformer {
    const val MESH_COLS = 20
    const val MESH_ROWS = 36
    const val VERTEX_COUNT = (MESH_COLS + 1) * (MESH_ROWS + 1)
    const val FLOAT_ARRAY_SIZE = VERTEX_COUNT * 2

    /**
     * Smooth head influence weight in `[0f, 1f]`:
     * - `1f` strictly across the entire face, eyes, mouth & upper skull.
     * - Smooth `C¹` falloff across the continuous neck-bending zone.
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
     * mesh vertex positions mapped onto destination rectangle `(dstLeft, dstTop, dstW, dstH)`,
     * directly animating the real painted eyes & mouth when [blink] / [mouthOpen] are supplied.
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
        blink: Float = 0f,
        mouthOpen: Float = 0f,
        mouthWidth: Float = 1f,
        viseme: AnimeViseme = AnimeViseme.Rest,
        emotion: AnimeEmotion = AnimeEmotion.Neutral,
        bodyLeanX: Float = 0f,
        bodyLeanY: Float = 0f,
        shoulderPopL: Float = 0f,
        shoulderPopR: Float = 0f,
        bodyTurnYaw: Float = 0f,
    ) {
        val pivotX = dstLeft + dstW * spec.neckPivotX
        val pivotY = dstTop + dstH * (spec.neckJointY + 0.01f).coerceAtMost(0.75f)
        val chestCenterX = dstLeft + dstW * 0.5f
        val chestAnchorY = dstTop + dstH * 0.92f

        val leanX = bodyLeanX.coerceIn(-1f, 1f)
        val leanY = bodyLeanY.coerceIn(-0.5f, 1f)
        val popL = shoulderPopL.coerceIn(-1f, 1f)
        val popR = shoulderPopR.coerceIn(-1f, 1f)
        val yaw = bodyTurnYaw.coerceIn(-1f, 1f)

        val headRad = Math.toRadians((pose.headTiltDegrees + leanX * 2.2f).toDouble())
        val cosH = cos(headRad).toFloat()
        val sinH = sin(headRad).toFloat()
        val headShiftX = pose.headShiftX * density + leanX * dstW * 0.012f
        val headNodY = pose.headNodY * density + leanY * dstH * 0.014f

        val shoulderRad = Math.toRadians((pose.shoulderTiltDeg + leanX * 1.4f).toDouble())
        val cosS = cos(shoulderRad).toFloat()
        val sinS = sin(shoulderRad).toFloat()

        val breathScale = (pose.torsoBreathScale * pose.upperBodyLeanScale * (1f + leanY * 0.018f)).coerceIn(0.96f, 1.06f)
        val breathShiftY = pose.torsoShiftY * density + leanY * dstH * 0.008f

        val walkSin = sin(stageWalkPhase)
        val walkCos = cos(stageWalkPhase)
        val walkSwingAmp = dstW * 0.018f * stageActionIntensity

        // Local real-artwork eye & mouth landmarks in portrait UV coordinates.
        val eyeSpan = abs(spec.rightEyeX - spec.leftEyeX).coerceAtLeast(0.10f)
        val eyeCenterX = (spec.leftEyeX + spec.rightEyeX) * 0.5f
        val eyeHalfX = eyeSpan * 0.44f
        val eyeHalfY = 0.068f
        val browCenterV = spec.eyeY - 0.052f
        val browHalfY = 0.042f
        val leftBlink = blink.coerceIn(0f, 1f)
        val rightBlink = max(blink, pose.winkAmount).coerceIn(0f, 1f)
        val mouthXNorm = (spec.mouthOverlay.left + spec.mouthOverlay.right) * 0.5f
        val mouthYNorm = (spec.mouthOverlay.top + spec.mouthOverlay.bottom) * 0.5f
        val mouthHalfX = (spec.mouthOverlay.right - spec.mouthOverlay.left).coerceAtLeast(0.10f) * 0.55f
        val mouthHalfY = 0.048f
        val mOpen = mouthOpen.coerceIn(0f, 1f)

        val visemeWidthDelta = when (viseme) {
            AnimeViseme.OO -> -0.20f
            AnimeViseme.OH, AnimeViseme.Surprised -> -0.12f
            AnimeViseme.EE, AnimeViseme.Laugh -> 0.16f
            AnimeViseme.MM -> -0.04f
            else -> 0.02f * (mouthWidth - 1f) * 8f
        }
        val visemeOpenMul = when (viseme) {
            AnimeViseme.OO -> 1.12f
            AnimeViseme.OH, AnimeViseme.Surprised -> 1.24f
            AnimeViseme.EE -> 0.78f
            AnimeViseme.Laugh -> 1.18f
            AnimeViseme.MM -> 0.25f
            else -> 1.0f
        }
        val smileCornerNorm = when {
            emotion == AnimeEmotion.Sad || emotion == AnimeEmotion.Crying -> -0.32f
            emotion == AnimeEmotion.Happy || emotion == AnimeEmotion.Excited || emotion == AnimeEmotion.Funny -> 0.54f
            emotion == AnimeEmotion.Playful -> 0.38f
            else -> pose.smileBias.coerceIn(-0.4f, 0.6f) * 0.42f
        }
        val happyArchFactor = (max(0f, smileCornerNorm) * 1.1f + pose.eyeSquint * 0.75f).coerceIn(0f, 1f)

        val cols = MESH_COLS + 1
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

                // 1. Torso breathing, subtle 3/4 yaw perspective & continuous shoulder articulation.
                val yawCompress = 1f - abs(yaw) * 0.045f * wT
                var tx = chestCenterX + (baseX - chestCenterX) * (1f + (breathScale - 1f) * wT) * yawCompress +
                    yaw * dstW * 0.014f * wT * sBand
                var ty = chestAnchorY + (baseY - chestAnchorY) * (1f + (breathScale - 1f) * wT) + breathShiftY * wT

                val sdx = tx - chestCenterX
                val sdy = ty - pivotY
                val rotSx = sdx * cosS - sdy * sinS + chestCenterX
                val rotSy = sdx * sinS + sdy * cosS + pivotY
                val shRollBlend = wT * sBand * 0.65f
                tx += (rotSx - tx) * shRollBlend
                ty += (rotSy - ty) * shRollBlend

                val leftFac = if (u < 0.44f) smoothstep(((0.44f - u) / 0.34f).coerceIn(0f, 1f)) else 0f
                val rightFac = if (u > 0.56f) smoothstep(((u - 0.56f) / 0.34f).coerceIn(0f, 1f)) else 0f
                ty += (pose.leftShoulderShiftY * leftFac + pose.rightShoulderShiftY * rightFac) * sBand * density
                ty -= (popL * leftFac + popR * rightFac) * sBand * dstH * 0.012f

                if (stageActionIntensity > 0.01f) {
                    val armDepth = smoothstep(((v - (spec.neckJointY + 0.05f)) / 0.35f).coerceIn(0f, 1f))
                    val leftSwing = leftFac * armDepth * walkSin
                    val rightSwing = rightFac * armDepth * -walkSin
                    ty += (leftSwing + rightSwing) * walkSwingAmp * 0.85f
                    tx += walkCos * armDepth * walkSwingAmp * 0.35f
                }

                // 2. Rigid head rotation & nod around neck pivot.
                val hdx = baseX - pivotX
                val hdy = baseY - pivotY
                val hx = hdx * cosH - hdy * sinH + pivotX + headShiftX
                val hy = hdx * sinH + hdy * cosH + pivotY + headNodY

                var x = tx + (hx - tx) * wH
                var y = ty + (hy - ty) * wH

                // 3. Direct REAL painted eye blink/happy-arch/gaze, real eyebrows & REAL painted mouth lip-sync/smile!
                if (wH > 0.92f) {
                    val bridgeClearance = smoothstep(((abs(u - eyeCenterX) - 0.012f) / 0.032f).coerceIn(0f, 1f))
                    val dlx = (u - spec.leftEyeX) / eyeHalfX
                    val drx = (u - spec.rightEyeX) / eyeHalfX
                    val dyEye = (v - spec.eyeY) / eyeHalfY
                    if (bridgeClearance > 0.001f && abs(dyEye) < 1.35f) {
                        val lBell = exp(-(dlx * dlx + dyEye * dyEye) * 1.45f) * bridgeClearance
                        val rBell = exp(-(drx * drx + dyEye * dyEye) * 1.45f) * bridgeClearance
                        val eyePinchY = (spec.eyeY - v) * dstH
                        if (leftBlink > 0.02f && abs(dlx) < 1.35f) {
                            y += eyePinchY * leftBlink * 0.72f * lBell
                            if (happyArchFactor > 0.08f) {
                                val archProfile = (1f - 1.45f * dlx * dlx).coerceIn(-0.4f, 1f)
                                y -= archProfile * dstH * 0.0055f * leftBlink * happyArchFactor * lBell
                            }
                        }
                        if (rightBlink > 0.02f && abs(drx) < 1.35f) {
                            y += eyePinchY * rightBlink * 0.72f * rBell
                            if (happyArchFactor > 0.08f || pose.winkAmount > 0.25f) {
                                val archProfile = (1f - 1.45f * drx * drx).coerceIn(-0.4f, 1f)
                                val archAmp = max(happyArchFactor, pose.winkAmount * 0.85f)
                                y -= archProfile * dstH * 0.0055f * rightBlink * archAmp * rBell
                            }
                        }
                        if (pose.eyeSquint > 0.05f && v > spec.eyeY) {
                            y -= pose.eyeSquint * dstH * 0.0055f * max(lBell, rBell)
                        }
                        val gazeBell = max(lBell, rBell)
                        if (gazeBell > 0.04f) {
                            x += pose.eyeGazeX * dstW * 0.0085f * gazeBell
                            y += pose.eyeGazeY * dstH * 0.0052f * gazeBell
                        }
                    }

                    // REAL painted eyebrow articulation
                    val dyBrow = (v - browCenterV) / browHalfY
                    if (bridgeClearance > 0.001f && abs(dyBrow) < 1.35f) {
                        if (abs(pose.leftBrowLift) > 0.04f && abs(dlx) < 1.25f) {
                            val lBrowBell = exp(-(dlx * dlx + dyBrow * dyBrow) * 1.55f) * bridgeClearance
                            val innerTilt = (u - spec.leftEyeX) / eyeHalfX * pose.browAsymmetryDeg * 0.22f
                            y -= (pose.leftBrowLift + innerTilt) * dstH * 0.011f * lBrowBell
                        }
                        if (abs(pose.rightBrowLift) > 0.04f && abs(drx) < 1.25f) {
                            val rBrowBell = exp(-(drx * drx + dyBrow * dyBrow) * 1.55f) * bridgeClearance
                            val innerTilt = -(u - spec.rightEyeX) / eyeHalfX * pose.browAsymmetryDeg * 0.22f
                            y -= (pose.rightBrowLift + innerTilt) * dstH * 0.011f * rBrowBell
                        }
                    }

                    val dmx = (u - mouthXNorm) / mouthHalfX
                    val dmy = (v - mouthYNorm) / mouthHalfY
                    if (abs(dmx) < 1.45f && abs(dmy) < 1.75f) {
                        val mBell = exp(-(dmx * dmx * 1.25f + dmy * dmy * 1.35f))
                        if (mOpen > 0.02f) {
                            val verticalSign = when {
                                v > mouthYNorm + 0.003f -> 1.0f
                                v < mouthYNorm - 0.003f -> -0.35f
                                else -> 0.0f
                            }
                            y += verticalSign * mOpen * visemeOpenMul * dstH * 0.017f * mBell
                            x += (u - mouthXNorm) * dstW * visemeWidthDelta * mOpen * mBell * 0.45f
                        }
                        if (abs(smileCornerNorm) > 0.05f) {
                            val cornerWeight = smoothstep((abs(dmx) / 0.95f).coerceIn(0f, 1f)) * mBell
                            y -= smileCornerNorm * dstH * 0.0095f * cornerWeight
                        }
                    }
                }

                // 4. Soft outer hair breeze & inertia follow-through.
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

        // Guarantee strict vertical monotonicity so real-face eye/mouth deformation never folds triangles.
        val minGapY = max(0.5f, (dstH / MESH_ROWS) * 0.22f)
        for (col in 0..MESH_COLS) {
            for (row in 1..MESH_ROWS) {
                val prevIdx = ((row - 1) * cols + col) * 2 + 1
                val currIdx = (row * cols + col) * 2 + 1
                if (outVerts[currIdx] <= outVerts[prevIdx] + minGapY) {
                    outVerts[currIdx] = outVerts[prevIdx] + minGapY
                }
            }
        }
    }

    private fun smoothstep(t: Float): Float = t * t * (3f - 2f * t)
}
