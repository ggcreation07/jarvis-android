package app.shilex.android.ui

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/** Normalized leg & hip joint kinematics for full-body stage animations (`W` = torso square width, `H = W * 1.88f`). */
internal data class LegPose(
    val hipX: Float,
    val hipY: Float,
    val kneeX: Float,
    val kneeY: Float,
    val ankleX: Float,
    val ankleY: Float,
    val footLiftNorm: Float,
    val shoeAngleDeg: Float,
)

internal data class LowerBodyPose(
    val torsoCenterXNorm: Float,
    val waistTopYNorm: Float,
    val pelvisYNorm: Float,
    val leftLeg: LegPose,
    val rightLeg: LegPose,
    val skirtFlareNorm: Float,
    val shadowWidthScale: Float,
)

/**
 * Pure JVM-testable articulated lower-body kinematics and stylized cel-shaded anime leg/garment renderer.
 * Seamlessly extends each character's torso square (`0..1.00 W`) down to shoes & ground contact (`1.88 W`)
 * so zoom-out stage actions reveal the complete character head-to-toe with grounded alternating strides.
 */
internal object AnimeFullBodyRig {
    const val FULL_BODY_HEIGHT_RATIO = 1.88f

    fun computePose(
        spec: AnimeCharacterSpec,
        motionStyle: StageMotionStyle,
        walkPhase: Float,
        intensity: Float,
        jumpArcNorm: Float = 0f,
    ): LowerBodyPose {
        val active = intensity.coerceIn(0f, 1f)
        val centerX = (spec.neckPivotX * 0.5f + 0.25f).coerceIn(0.45f, 0.55f)
        val stanceHalf = 0.068f
        val hipY = 1.01f
        val thighLen = 0.40f
        val shinLen = 0.41f
        val groundFootY = 1.82f - jumpArcNorm.coerceIn(0f, 0.24f)

        val lPhase = walkPhase
        val rPhase = walkPhase + PI.toFloat()

        fun buildLeg(sideSign: Float, phaseRad: Float): LegPose {
            val sinP = sin(phaseRad)
            val cosP = cos(phaseRad)
            val hipX = centerX + sideSign * stanceHalf

            return when (motionStyle) {
                StageMotionStyle.Walk -> {
                    val strideX = sinP * 0.095f * active
                    val lift = max(0f, -cosP) * 0.065f * active
                    val kneeFwd = (max(0f, sinP) * 0.048f + max(0f, -cosP) * 0.036f) * active
                    val kneeX = hipX + strideX * 0.55f + kneeFwd * 0.35f + sideSign * 0.008f
                    val kneeY = hipY + thighLen - lift * 0.58f
                    val ankleX = hipX + strideX
                    val ankleY = (groundFootY - lift).coerceAtMost(hipY + thighLen + shinLen)
                    LegPose(
                        hipX = hipX,
                        hipY = hipY,
                        kneeX = kneeX,
                        kneeY = kneeY,
                        ankleX = ankleX,
                        ankleY = ankleY,
                        footLiftNorm = lift,
                        shoeAngleDeg = (sinP * 11f * active),
                    )
                }
                StageMotionStyle.Groove -> {
                    val stepOut = sinP * 0.085f * active
                    val lift = max(0f, cosP) * 0.055f * active
                    val kneeBend = abs(sinP) * 0.035f * active
                    val kneeX = hipX + stepOut * 0.55f + sideSign * kneeBend
                    val kneeY = hipY + thighLen - kneeBend * 0.7f - lift * 0.45f
                    val ankleX = hipX + stepOut + sideSign * 0.014f
                    val ankleY = (groundFootY - lift).coerceAtMost(hipY + thighLen + shinLen)
                    LegPose(
                        hipX = hipX,
                        hipY = hipY,
                        kneeX = kneeX,
                        kneeY = kneeY,
                        ankleX = ankleX,
                        ankleY = ankleY,
                        footLiftNorm = lift,
                        shoeAngleDeg = (-cosP * 14f * active),
                    )
                }
                StageMotionStyle.Hop -> {
                    val tuck = jumpArcNorm.coerceIn(0f, 0.24f) * 0.55f
                    val spread = sideSign * (0.022f * active + tuck * 0.12f)
                    val kneeX = hipX + spread * 1.15f
                    val kneeY = hipY + thighLen - tuck * 0.75f
                    val ankleX = hipX + spread * 0.9f
                    val ankleY = (groundFootY - tuck * 0.55f).coerceAtMost(hipY + thighLen + shinLen)
                    LegPose(
                        hipX = hipX,
                        hipY = hipY,
                        kneeX = kneeX,
                        kneeY = kneeY,
                        ankleX = ankleX,
                        ankleY = ankleY,
                        footLiftNorm = tuck,
                        shoeAngleDeg = sideSign * 8f * active,
                    )
                }
                StageMotionStyle.Poise, StageMotionStyle.Calm -> {
                    val weightShift = sin(walkPhase * 0.5f) * 0.018f * active
                    val subtleStep = sinP * 0.024f * active
                    val lift = max(0f, -cosP) * 0.016f * active
                    val kneeX = hipX + subtleStep * 0.5f + weightShift * 0.6f
                    val kneeY = hipY + thighLen - lift * 0.5f
                    val ankleX = hipX + subtleStep + weightShift
                    val ankleY = (groundFootY - lift).coerceAtMost(hipY + thighLen + shinLen)
                    LegPose(
                        hipX = hipX,
                        hipY = hipY,
                        kneeX = kneeX,
                        kneeY = kneeY,
                        ankleX = ankleX,
                        ankleY = ankleY,
                        footLiftNorm = lift,
                        shoeAngleDeg = subtleStep * 90f,
                    )
                }
            }
        }

        val left = buildLeg(sideSign = -1f, phaseRad = lPhase)
        val right = buildLeg(sideSign = 1f, phaseRad = rPhase)
        val strideDiff = abs(left.ankleX - right.ankleX)
        return LowerBodyPose(
            torsoCenterXNorm = centerX,
            waistTopYNorm = 0.87f,
            pelvisYNorm = 1.04f,
            leftLeg = left,
            rightLeg = right,
            skirtFlareNorm = (0.012f + strideDiff * 0.45f).coerceIn(0.01f, 0.08f),
            shadowWidthScale = (0.86f + strideDiff * 1.4f - jumpArcNorm * 0.8f).coerceIn(0.55f, 1.25f),
        )
    }

    /**
     * Renders the articulated waist hem, hips/skirt/trousers, legs, and shoes inside a full-body box
     * where `unitW` equals the upper torso square width and `totalH = unitW * FULL_BODY_HEIGHT_RATIO`.
     */
    fun DrawScope.drawLowerBody(
        spec: AnimeCharacterSpec,
        pose: LowerBodyPose,
        unitW: Float,
        offsetX: Float = 0f,
        offsetY: Float = 0f,
    ) {
        val outfit = spec.outfit
        val cx = offsetX + pose.torsoCenterXNorm * unitW
        val waistTopY = offsetY + pose.waistTopYNorm * unitW
        val pelvisY = offsetY + pose.pelvisYNorm * unitW

        // 1. Draw back leg first based on ankle elevation / stride depth, then front leg.
        val leftBack = pose.leftLeg.footLiftNorm <= pose.rightLeg.footLiftNorm
        val firstLeg = if (leftBack) pose.leftLeg to -1f else pose.rightLeg to 1f
        val secondLeg = if (leftBack) pose.rightLeg to 1f else pose.leftLeg to -1f

        drawArticulatedLeg(spec, firstLeg.first, firstLeg.second, unitW, offsetX, offsetY, isBack = true)
        drawArticulatedLeg(spec, secondLeg.first, secondLeg.second, unitW, offsetX, offsetY, isBack = false)

        // 2. Pelvis / skirt / jacket lower hem bridging smoothly beneath torso square bottom (`0.87..1.16 W`).
        val outlineColor = Color(0xFF0B0F19).copy(alpha = 0.72f)
        val outlineW = max(1.6f, unitW * 0.008f)
        val waistHalfW = when (spec.lowerStyle) {
            LowerBodyStyle.PleatedSkirt -> unitW * 0.145f
            LowerBodyStyle.FantasyTunic -> unitW * 0.165f
            LowerBodyStyle.StreetJoggers -> unitW * 0.155f
            LowerBodyStyle.CyberSuit, LowerBodyStyle.CasualDenim -> unitW * 0.142f
        }
        val hemHalfW = when (spec.lowerStyle) {
            LowerBodyStyle.PleatedSkirt -> unitW * (0.205f + pose.skirtFlareNorm)
            LowerBodyStyle.FantasyTunic -> unitW * (0.220f + pose.skirtFlareNorm * 0.9f)
            LowerBodyStyle.StreetJoggers -> unitW * 0.170f
            LowerBodyStyle.CyberSuit, LowerBodyStyle.CasualDenim -> unitW * 0.155f
        }
        val hemBottomY = when (spec.lowerStyle) {
            LowerBodyStyle.PleatedSkirt -> offsetY + unitW * 1.24f
            LowerBodyStyle.FantasyTunic -> offsetY + unitW * 1.28f
            LowerBodyStyle.StreetJoggers, LowerBodyStyle.CyberSuit, LowerBodyStyle.CasualDenim ->
                offsetY + unitW * 1.13f
        }

        val garmentColor = outfit.lowerGarmentColor
        val highlightColor = lerp(garmentColor, Color.White, 0.18f)
        val shadowColor = lerp(garmentColor, Color.Black, 0.34f)

        val garmentPath = Path().apply {
            moveTo(cx - waistHalfW, waistTopY)
            lineTo(cx + waistHalfW, waistTopY)
            quadraticTo(cx + waistHalfW * 1.06f, pelvisY, cx + hemHalfW, hemBottomY)
            lineTo(cx - hemHalfW, hemBottomY)
            quadraticTo(cx - waistHalfW * 1.06f, pelvisY, cx - waistHalfW, waistTopY)
            close()
        }
        drawPath(
            path = garmentPath,
            brush = Brush.verticalGradient(
                colors = listOf(outfit.waistHemColor, garmentColor, shadowColor),
                startY = waistTopY,
                endY = hemBottomY,
            ),
        )
        drawPath(path = garmentPath, color = outlineColor, style = Stroke(width = outlineW, join = StrokeJoin.Round))

        // Pleat folds or cyber/cargo seam lines for authentic anime character depth.
        when (spec.lowerStyle) {
            LowerBodyStyle.PleatedSkirt -> {
                for (i in -2..2) {
                    val t = i / 2.5f
                    val topX = cx + waistHalfW * 0.78f * t
                    val botX = cx + hemHalfW * 0.82f * t
                    drawLine(
                        color = shadowColor.copy(alpha = 0.78f),
                        start = Offset(topX, offsetY + unitW * 1.01f),
                        end = Offset(botX, hemBottomY - unitW * 0.01f),
                        strokeWidth = max(1.5f, unitW * 0.007f),
                        cap = StrokeCap.Round,
                    )
                }
                // Crisp accent ribbon/stripe along skirt hem
                drawLine(
                    color = outfit.trimColor.copy(alpha = 0.88f),
                    start = Offset(cx - hemHalfW * 0.92f, hemBottomY - unitW * 0.025f),
                    end = Offset(cx + hemHalfW * 0.92f, hemBottomY - unitW * 0.025f),
                    strokeWidth = max(1.8f, unitW * 0.009f),
                    cap = StrokeCap.Round,
                )
            }
            LowerBodyStyle.CyberSuit -> {
                drawLine(
                    color = outfit.trimColor.copy(alpha = 0.85f),
                    start = Offset(cx - waistHalfW * 0.88f, offsetY + unitW * 1.01f),
                    end = Offset(cx + waistHalfW * 0.88f, offsetY + unitW * 1.01f),
                    strokeWidth = max(2.2f, unitW * 0.011f),
                    cap = StrokeCap.Round,
                )
            }
            LowerBodyStyle.FantasyTunic -> {
                drawLine(
                    color = outfit.trimColor.copy(alpha = 0.88f),
                    start = Offset(cx, offsetY + unitW * 0.99f),
                    end = Offset(cx, hemBottomY - unitW * 0.01f),
                    strokeWidth = max(2f, unitW * 0.010f),
                    cap = StrokeCap.Round,
                )
                drawLine(
                    color = highlightColor.copy(alpha = 0.45f),
                    start = Offset(cx - hemHalfW * 0.88f, hemBottomY - unitW * 0.02f),
                    end = Offset(cx + hemHalfW * 0.88f, hemBottomY - unitW * 0.02f),
                    strokeWidth = max(2f, unitW * 0.010f),
                    cap = StrokeCap.Round,
                )
            }
            LowerBodyStyle.StreetJoggers, LowerBodyStyle.CasualDenim -> {
                drawLine(
                    color = outfit.trimColor.copy(alpha = 0.78f),
                    start = Offset(cx - waistHalfW * 0.86f, offsetY + unitW * 0.995f),
                    end = Offset(cx + waistHalfW * 0.86f, offsetY + unitW * 0.995f),
                    strokeWidth = max(2.2f, unitW * 0.011f),
                    cap = StrokeCap.Round,
                )
            }
        }
    }

    /**
     * Draws a crisp matching belt/jacket-hem accent bridging the `y = 0.985 * unitW` join line
     * AFTER the upper torso bitmap mesh renders, concealing any horizontal bitmap termination cleanly.
     */
    fun DrawScope.drawWaistJoinBridge(
        spec: AnimeCharacterSpec,
        pose: LowerBodyPose,
        unitW: Float,
        offsetX: Float = 0f,
        offsetY: Float = 0f,
    ) {
        val cx = offsetX + pose.torsoCenterXNorm * unitW
        val joinY = offsetY + unitW * 0.995f
        val halfW = when (spec.lowerStyle) {
            LowerBodyStyle.FantasyTunic -> unitW * 0.165f
            LowerBodyStyle.StreetJoggers -> unitW * 0.155f
            else -> unitW * 0.145f
        }
        val beltH = unitW * 0.044f

        // Soft upper shadow blend above the join so chest fabric merges smoothly into waistband.
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(Color.Transparent, spec.outfit.waistHemColor.copy(alpha = 0.82f)),
                startY = joinY - beltH * 1.4f,
                endY = joinY + beltH * 0.15f,
            ),
            topLeft = Offset(cx - halfW * 1.06f, joinY - beltH * 1.4f),
            size = Size(halfW * 2.12f, beltH * 1.55f),
        )

        drawRoundRect(
            color = spec.outfit.waistHemColor,
            topLeft = Offset(cx - halfW, joinY - beltH * 0.45f),
            size = Size(halfW * 2f, beltH),
            cornerRadius = CornerRadius(beltH * 0.35f, beltH * 0.35f),
        )
        drawRoundRect(
            color = spec.outfit.trimColor.copy(alpha = 0.90f),
            topLeft = Offset(cx - unitW * 0.022f, joinY - beltH * 0.35f),
            size = Size(unitW * 0.044f, beltH * 0.80f),
            cornerRadius = CornerRadius(unitW * 0.01f, unitW * 0.01f),
        )
    }

    private fun DrawScope.drawArticulatedLeg(
        spec: AnimeCharacterSpec,
        leg: LegPose,
        sideSign: Float,
        unitW: Float,
        offsetX: Float,
        offsetY: Float,
        isBack: Boolean,
    ) {
        val outfit = spec.outfit
        val depthDarken = if (isBack) 0.24f else 0f
        val hx = offsetX + leg.hipX * unitW
        val hy = offsetY + leg.hipY * unitW
        val kx = offsetX + leg.kneeX * unitW
        val ky = offsetY + leg.kneeY * unitW
        val ax = offsetX + leg.ankleX * unitW
        val ay = offsetY + leg.ankleY * unitW

        val bareUpperThigh = spec.lowerStyle == LowerBodyStyle.PleatedSkirt
        val thighBase = if (bareUpperThigh) outfit.skinTone else outfit.lowerGarmentColor
        val shinBase = when (spec.lowerStyle) {
            LowerBodyStyle.PleatedSkirt -> lerp(outfit.lowerGarmentColor, Color.Black, 0.15f)
            else -> outfit.lowerGarmentColor
        }
        val thighColor = lerp(thighBase, Color.Black, depthDarken)
        val shinColor = lerp(shinBase, Color.Black, depthDarken)
        val outline = Color(0xFF0A0F1A).copy(alpha = if (isBack) 0.82f else 0.72f)

        val thighW = when (spec.lowerStyle) {
            LowerBodyStyle.StreetJoggers -> unitW * 0.098f
            LowerBodyStyle.PleatedSkirt -> unitW * 0.072f
            else -> unitW * 0.088f
        }
        val shinW = when (spec.lowerStyle) {
            LowerBodyStyle.StreetJoggers -> unitW * 0.080f
            LowerBodyStyle.PleatedSkirt -> unitW * 0.058f
            else -> unitW * 0.072f
        }

        // Thigh segment
        drawLine(color = outline, start = Offset(hx, hy), end = Offset(kx, ky), strokeWidth = thighW + unitW * 0.014f, cap = StrokeCap.Round)
        drawLine(color = thighColor, start = Offset(hx, hy), end = Offset(kx, ky), strokeWidth = thighW, cap = StrokeCap.Round)

        // Shin segment
        drawLine(color = outline, start = Offset(kx, ky), end = Offset(ax, ay), strokeWidth = shinW + unitW * 0.014f, cap = StrokeCap.Round)
        drawLine(color = shinColor, start = Offset(kx, ky), end = Offset(ax, ay), strokeWidth = shinW, cap = StrokeCap.Round)

        // Glowing tech / athletic trim stripe on CyberSuit & StreetJoggers
        if (spec.lowerStyle == LowerBodyStyle.CyberSuit || spec.lowerStyle == LowerBodyStyle.StreetJoggers) {
            val trimAlpha = if (isBack) 0.45f else 0.85f
            val stripeOffX = sideSign * shinW * 0.28f
            drawLine(
                color = outfit.trimColor.copy(alpha = trimAlpha),
                start = Offset(kx + stripeOffX, ky + unitW * 0.04f),
                end = Offset(ax + stripeOffX, ay - unitW * 0.03f),
                strokeWidth = max(1.6f, unitW * 0.0085f),
                cap = StrokeCap.Round,
            )
        }

        // Shoe / boot foot shape grounded cleanly at ankle bottom (`ay .. ay + shoeH`)
        val shoeColor = lerp(outfit.shoeColor, Color.Black, depthDarken)
        val soleColor = lerp(outfit.trimColor, Color.White, 0.35f).copy(alpha = if (isBack) 0.7f else 0.92f)
        val shoeW = unitW * 0.095f
        val shoeH = unitW * 0.056f
        val toeShift = sideSign * unitW * 0.018f
        val footLeft = ax - shoeW * 0.45f + toeShift * 0.5f
        val footTop = ay - shoeH * 0.20f

        drawRoundRect(
            color = outline,
            topLeft = Offset(footLeft - unitW * 0.006f, footTop - unitW * 0.006f),
            size = Size(shoeW + unitW * 0.012f, shoeH + unitW * 0.012f),
            cornerRadius = CornerRadius(shoeH * 0.45f, shoeH * 0.45f),
        )
        drawRoundRect(
            color = shoeColor,
            topLeft = Offset(footLeft, footTop),
            size = Size(shoeW, shoeH),
            cornerRadius = CornerRadius(shoeH * 0.42f, shoeH * 0.42f),
        )
        drawRoundRect(
            color = soleColor,
            topLeft = Offset(footLeft + unitW * 0.004f, footTop + shoeH * 0.74f),
            size = Size(shoeW - unitW * 0.008f, shoeH * 0.26f),
            cornerRadius = CornerRadius(shoeH * 0.18f, shoeH * 0.18f),
        )
    }
}
