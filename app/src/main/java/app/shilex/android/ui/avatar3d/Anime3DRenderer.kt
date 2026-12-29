package app.shilex.android.ui.avatar3d

import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.os.SystemClock
import app.shilex.android.assistant.Phase
import app.shilex.android.ui.AnimeEmotion
import app.shilex.android.ui.AnimeMotionEngine
import app.shilex.android.ui.StageMotionStyle
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** Camera framing mode for the 3D anime avatar viewport. */
internal enum class Camera3DMode {
    FullBody,
    PortraitBust,
}

/** Thread-safe snapshot pushed from Compose into the OpenGL render thread at 60 FPS. */
internal data class Anime3DRenderState(
    val profile: Anime3DProfile,
    val phase: Phase,
    val emotion: AnimeEmotion,
    val motionStyle: StageMotionStyle,
    val actionPhase: Float,
    val actionIntensity: Float,
    val blink: Float,
    val winkAmount: Float,
    val gazeX: Float,
    val gazeY: Float,
    val mouthOpen: Float,
    val mouthWidth: Float,
    val browLiftL: Float,
    val browLiftR: Float,
    val voiceLevel: Float,
    val targetYawDeg: Float,
    val autoSpinActive: Boolean,
    val cameraMode: Camera3DMode = Camera3DMode.FullBody,
    val bgTop: Rgb3 = Rgb3(0.03f, 0.05f, 0.12f),
    val bgMid: Rgb3 = Rgb3(0.08f, 0.12f, 0.28f),
    val bgBottom: Rgb3 = Rgb3(0.05f, 0.14f, 0.24f),
)

/** Uploaded OpenGL vertex/index buffer pair for one rigid bone mesh. */
private class GlMesh(data: MeshData) {
    val vbo: Int
    val ibo: Int
    val indexCount: Int = data.indices.size

    init {
        val ids = IntArray(2)
        GLES20.glGenBuffers(2, ids, 0)
        vbo = ids[0]
        ibo = ids[1]

        val vb: FloatBuffer = ByteBuffer.allocateDirect(data.vertices.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply { put(data.vertices); position(0) }
        val ib: ShortBuffer = ByteBuffer.allocateDirect(data.indices.size * 2)
            .order(ByteOrder.nativeOrder())
            .asShortBuffer()
            .apply { put(data.indices); position(0) }

        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo)
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, data.vertices.size * 4, vb, GLES20.GL_STATIC_DRAW)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, ibo)
        GLES20.glBufferData(GLES20.GL_ELEMENT_ARRAY_BUFFER, data.indices.size * 2, ib, GLES20.GL_STATIC_DRAW)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0)
    }

    fun release() {
        GLES20.glDeleteBuffers(2, intArrayOf(vbo, ibo), 0)
    }
}

private class GlCharacterBundle(meshes: Anime3DCharacterMeshes) {
    val headSkin = GlMesh(meshes.headSkin)
    val hairMain = GlMesh(meshes.hairMain)
    val hairBack = GlMesh(meshes.hairBack)
    val eyesSclera = GlMesh(meshes.eyesSclera)
    val eyesIrisL = GlMesh(meshes.eyesIrisL)
    val eyesIrisR = GlMesh(meshes.eyesIrisR)
    val eyesCatch = GlMesh(meshes.eyesCatch)
    val eyelashes = GlMesh(meshes.eyelashes)
    val eyelidL = GlMesh(meshes.eyelidL)
    val eyelidR = GlMesh(meshes.eyelidR)
    val brows = GlMesh(meshes.brows)
    val mouthCavity = GlMesh(meshes.mouthCavity)
    val mouthLips = GlMesh(meshes.mouthLips)
    val accessoriesHead = GlMesh(meshes.accessoriesHead)
    val torsoPrimary = GlMesh(meshes.torsoPrimary)
    val torsoSecondary = GlMesh(meshes.torsoSecondary)
    val torsoTrim = GlMesh(meshes.torsoTrim)
    val pelvis = GlMesh(meshes.pelvis)
    val skirt = meshes.skirt?.let { GlMesh(it) }
    val upperArm = GlMesh(meshes.upperArm)
    val forearm = GlMesh(meshes.forearm)
    val hand = GlMesh(meshes.hand)
    val thigh = GlMesh(meshes.thigh)
    val shin = GlMesh(meshes.shin)
    val shoeBase = GlMesh(meshes.shoeBase)
    val shoeAccent = GlMesh(meshes.shoeAccent)
    val stageRing = GlMesh(meshes.stageRing)
    val floorDisc = GlMesh(meshes.floorDisc)

    fun release() {
        listOf(
            headSkin, hairMain, hairBack, eyesSclera, eyesIrisL, eyesIrisR, eyesCatch,
            eyelashes, eyelidL, eyelidR, brows, mouthCavity, mouthLips, accessoriesHead,
            torsoPrimary, torsoSecondary, torsoTrim, pelvis, upperArm, forearm, hand,
            thigh, shin, shoeBase, shoeAccent, stageRing, floorDisc,
        ).forEach { it.release() }
        skirt?.release()
    }
}

/**
 * Real-time OpenGL ES 2.0 cel-shaded/toon 3D anime renderer with:
 * - True 360° Front, Side, and Back geometry (zero image stretching!)
 * - Crisp inverted-hull anime ink outlines
 * - Dual-tone Fresnel rim glow matching each character's studio gradient palette
 * - Anisotropic hair highlight band ("angel ring")
 * - Soft emissive accents on headsets, ribbons, waist cores & glowing floor ring
 */
internal class Anime3DRenderer(
    initialState: Anime3DRenderState,
) : GLSurfaceView.Renderer {
    @Volatile
    private var state: Anime3DRenderState = initialState
    private var loadedProfileId: String? = null
    private var bundle: GlCharacterBundle? = null

    private var toonProgram = 0
    private var outlineProgram = 0
    private var bgProgram = 0
    private var bgPos = 0
    private var bgTopLoc = 0
    private var bgMidLoc = 0
    private var bgBotLoc = 0
    private var bgGlowTopLoc = 0
    private var bgGlowBotLoc = 0
    private var bgTimeLoc = 0
    private var bgQuadBuffer: FloatBuffer? = null

    // Uniform & attribute locations (toon shader).
    private var tPos = 0
    private var tNorm = 0
    private var tUv = 0
    private var tMvp = 0
    private var tModel = 0
    private var tColor = 0
    private var tShadowColor = 0
    private var tRimTop = 0
    private var tRimBot = 0
    private var tLightDir = 0
    private var tEyePos = 0
    private var tHighlight = 0
    private var tEmissive = 0
    private var tAlpha = 0

    // Uniform & attribute locations (inverted-hull outline shader).
    private var oPos = 0
    private var oNorm = 0
    private var oMvp = 0
    private var oThickness = 0
    private var oColor = 0

    private val proj = Mat4.identity()
    private val view = Mat4.identity()
    private val vp = Mat4.identity()
    private val mvp = Mat4.identity()
    private var eyeVec = Vec3(0f, 1.05f, 3.05f)
    private var lastNs = 0L
    private var clockSec = 0f
    private var smoothYaw = 0f
    private var spinAngle = 0f
    private var aspect = 9f / 16f

    fun updateState(next: Anime3DRenderState) {
        state = next
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0f, 0f, 0f, 0f)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthFunc(GLES20.GL_LEQUAL)
        GLES20.glEnable(GLES20.GL_CULL_FACE)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)

        toonProgram = linkProgram(TOON_VERTEX_SHADER, TOON_FRAGMENT_SHADER)
        tPos = GLES20.glGetAttribLocation(toonProgram, "aPos")
        tNorm = GLES20.glGetAttribLocation(toonProgram, "aNorm")
        tUv = GLES20.glGetAttribLocation(toonProgram, "aUv")
        tMvp = GLES20.glGetUniformLocation(toonProgram, "uMvp")
        tModel = GLES20.glGetUniformLocation(toonProgram, "uModel")
        tColor = GLES20.glGetUniformLocation(toonProgram, "uBaseColor")
        tShadowColor = GLES20.glGetUniformLocation(toonProgram, "uShadowColor")
        tRimTop = GLES20.glGetUniformLocation(toonProgram, "uRimTop")
        tRimBot = GLES20.glGetUniformLocation(toonProgram, "uRimBot")
        tLightDir = GLES20.glGetUniformLocation(toonProgram, "uLightDir")
        tEyePos = GLES20.glGetUniformLocation(toonProgram, "uEyePos")
        tHighlight = GLES20.glGetUniformLocation(toonProgram, "uHighlight")
        tEmissive = GLES20.glGetUniformLocation(toonProgram, "uEmissive")
        tAlpha = GLES20.glGetUniformLocation(toonProgram, "uAlpha")

        outlineProgram = linkProgram(OUTLINE_VERTEX_SHADER, OUTLINE_FRAGMENT_SHADER)
        oPos = GLES20.glGetAttribLocation(outlineProgram, "aPos")
        oNorm = GLES20.glGetAttribLocation(outlineProgram, "aNorm")
        oMvp = GLES20.glGetUniformLocation(outlineProgram, "uMvp")
        oThickness = GLES20.glGetUniformLocation(outlineProgram, "uThickness")
        oColor = GLES20.glGetUniformLocation(outlineProgram, "uInkColor")

        bgProgram = linkProgram(BG_VERTEX_SHADER, BG_FRAGMENT_SHADER)
        bgPos = GLES20.glGetAttribLocation(bgProgram, "aPos")
        bgTopLoc = GLES20.glGetUniformLocation(bgProgram, "uTop")
        bgMidLoc = GLES20.glGetUniformLocation(bgProgram, "uMid")
        bgBotLoc = GLES20.glGetUniformLocation(bgProgram, "uBottom")
        bgGlowTopLoc = GLES20.glGetUniformLocation(bgProgram, "uGlowTop")
        bgGlowBotLoc = GLES20.glGetUniformLocation(bgProgram, "uGlowBot")
        bgTimeLoc = GLES20.glGetUniformLocation(bgProgram, "uTime")
        val quadCoords = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
        bgQuadBuffer = ByteBuffer.allocateDirect(quadCoords.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply { put(quadCoords); position(0) }

        loadedProfileId = null
        bundle = null
        lastNs = SystemClock.elapsedRealtimeNanos()
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES20.glViewport(0, 0, width.coerceAtLeast(1), height.coerceAtLeast(1))
        aspect = width.toFloat() / height.coerceAtLeast(1).toFloat()
        updateCamera(state.cameraMode, state.profile)
    }

    private fun updateCamera(mode: Camera3DMode, p: Anime3DProfile) {
        if (mode == Camera3DMode.PortraitBust) {
            val headCenterY = p.standingPelvisY + p.torsoLen + 0.14f
            eyeVec = Vec3(0f, headCenterY - 0.02f, 1.05f)
            Mat4.perspective(proj, 34f, aspect, 0.1f, 20f)
            Mat4.lookAt(view, eyeVec, Vec3(0f, headCenterY - 0.05f, 0f), Vec3(0f, 1f, 0f))
        } else {
            val bodyMidY = (p.standingPelvisY + p.torsoLen + 0.34f) * 0.50f
            val dist = if (aspect < 0.7f) 3.15f else 2.75f
            eyeVec = Vec3(0f, bodyMidY + 0.14f, dist)
            Mat4.perspective(proj, 38f, aspect, 0.1f, 25f)
            Mat4.lookAt(view, eyeVec, Vec3(0f, bodyMidY - 0.04f, 0f), Vec3(0f, 1f, 0f))
        }
        Mat4.multiply(vp, proj, view)
    }

    override fun onDrawFrame(gl: GL10?) {
        val nowNs = SystemClock.elapsedRealtimeNanos()
        val dt = ((nowNs - lastNs) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
        lastNs = nowNs
        clockSec = (clockSec + dt) % 10_000f

        val s = state
        val p = s.profile
        if (loadedProfileId != p.id || bundle == null) {
            bundle?.release()
            bundle = GlCharacterBundle(Anime3DMeshBuilder.buildCharacter(p))
            loadedProfileId = p.id
        }
        val b = bundle ?: return
        updateCamera(s.cameraMode, p)

        // Smooth 360° yaw rotation from touch drag OR gentle auto-spin!
        if (s.autoSpinActive) {
            spinAngle = (spinAngle + dt * 62f) % 360f
            smoothYaw = Mat4.dampAngleDeg(smoothYaw, s.targetYawDeg + spinAngle, 12f, dt)
        } else {
            spinAngle = 0f
            smoothYaw = Mat4.dampAngleDeg(smoothYaw, s.targetYawDeg, 10f, dt)
        }

        val pose = Anime3DPoseEngine.evaluate(
            profile = p,
            requestedStyle = s.motionStyle,
            actionPhase = s.actionPhase,
            actionIntensity = s.actionIntensity,
            clockSeconds = clockSec,
            phase = s.phase,
            emotion = s.emotion,
            blink = s.blink,
            winkAmount = s.winkAmount,
            gazeX = s.gazeX,
            gazeY = s.gazeY,
            mouthOpen = s.mouthOpen,
            mouthWidth = s.mouthWidth,
            browLiftL = s.browLiftL,
            browLiftR = s.browLiftR,
            turnSpinDeg = smoothYaw,
        )

        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)

        // Draw animated dual-tone studio gradient backdrop directly in GL (always visible under Compose HUD!).
        bgQuadBuffer?.let { qb ->
            GLES20.glDisable(GLES20.GL_DEPTH_TEST)
            GLES20.glDisable(GLES20.GL_CULL_FACE)
            GLES20.glUseProgram(bgProgram)
            qb.position(0)
            GLES20.glEnableVertexAttribArray(bgPos)
            GLES20.glVertexAttribPointer(bgPos, 2, GLES20.GL_FLOAT, false, 0, qb)
            GLES20.glUniform3f(bgTopLoc, s.bgTop.r, s.bgTop.g, s.bgTop.b)
            GLES20.glUniform3f(bgMidLoc, s.bgMid.r, s.bgMid.g, s.bgMid.b)
            GLES20.glUniform3f(bgBotLoc, s.bgBottom.r, s.bgBottom.g, s.bgBottom.b)
            GLES20.glUniform3f(bgGlowTopLoc, p.glowTop.r, p.glowTop.g, p.glowTop.b)
            GLES20.glUniform3f(bgGlowBotLoc, p.glowBottom.r, p.glowBottom.g, p.glowBottom.b)
            GLES20.glUniform1f(bgTimeLoc, clockSec)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisableVertexAttribArray(bgPos)
            GLES20.glEnable(GLES20.GL_DEPTH_TEST)
            GLES20.glEnable(GLES20.GL_CULL_FACE)
        }

        // Subtle studio floor shadow disc & glowing futuristic ring (FullBody only).
        if (s.cameraMode == Camera3DMode.FullBody) {
            val floorM = Mat4.identity()
            Mat4.translate(floorM, pose.rootX, 0f, pose.rootZ)
            drawPart(b.floorDisc, floorM, Rgb3(0.03f, 0.04f, 0.09f), Rgb3(0.02f, 0.03f, 0.06f), p, emissive = 0.0f, outline = 0f, alpha = 0.42f)
            val pulse = 0.65f + 0.35f * sin(clockSec * 2.1f) + s.voiceLevel * 0.4f
            drawPart(b.stageRing, floorM, p.glowTop, p.glowBottom, p, emissive = (0.72f * pulse).coerceAtMost(1.2f), outline = 0f, alpha = 0.85f)
        }

        // Hierarchical 3D Bone Transform Chain (Zero stretching — true rigid joint matrices!).
        val pelvisM = Mat4.identity()
        Mat4.translate(pelvisM, pose.rootX + pose.pelvisOffsetX, pose.pelvisY, pose.rootZ)
        Mat4.rotateY(pelvisM, pose.rootYawDeg)
        Mat4.rotateX(pelvisM, pose.pelvisRot.rx)
        Mat4.rotateY(pelvisM, pose.pelvisRot.ry)
        Mat4.rotateZ(pelvisM, pose.pelvisRot.rz)

        // 1. Pelvis & Optional Pleated 3D Skirt (females).
        drawPart(b.pelvis, pelvisM, p.outfitPrimary, p.outfitPrimary.darkened(0.68f), p, outline = 0.0045f)
        b.skirt?.let { sk ->
            val skirtM = Mat4.identity().also { Mat4.copy(it, pelvisM) }
            Mat4.rotateX(skirtM, pose.skirtPitchDeg)
            Mat4.rotateZ(skirtM, pose.skirtRollDeg)
            drawPart(sk, skirtM, p.outfitSecondary, p.outfitSecondary.darkened(0.66f), p, outline = 0.0040f)
        }

        // 2. Left & Right Articulated Legs (Hip → Thigh → Knee → Shin → Ankle → Shoe).
        fun drawLeg(side: Float, hip: JointRot, knee: JointRot, ankle: JointRot) {
            val legColor = if (p.isFemale) p.skin else p.outfitPrimary
            val legShadow = if (p.isFemale) p.skinShadow else p.outfitPrimary.darkened(0.65f)
            val hipM = Mat4.identity().also { Mat4.copy(it, pelvisM) }
            Mat4.translate(hipM, side * p.hipHalfWidth * 0.62f, -0.02f, 0f)
            Mat4.rotateX(hipM, hip.rx); Mat4.rotateY(hipM, hip.ry); Mat4.rotateZ(hipM, hip.rz)
            drawPart(b.thigh, hipM, legColor, legShadow, p, outline = 0.0042f)

            val kneeM = Mat4.identity().also { Mat4.copy(it, hipM) }
            Mat4.translate(kneeM, 0f, -p.thighLen, 0f)
            Mat4.rotateX(kneeM, knee.rx); Mat4.rotateY(kneeM, knee.ry); Mat4.rotateZ(kneeM, knee.rz)
            // Cute knee-high socks/boots for females, tailored trousers for males.
            val shinColor = if (p.isFemale) p.outfitPrimary.tinted(p.outfitSecondary, 0.25f) else p.outfitPrimary
            drawPart(b.shin, kneeM, shinColor, shinColor.darkened(0.66f), p, outline = 0.0042f)

            val ankleM = Mat4.identity().also { Mat4.copy(it, kneeM) }
            Mat4.translate(ankleM, 0f, -p.shinLen, 0f)
            Mat4.rotateX(ankleM, ankle.rx); Mat4.rotateY(ankleM, ankle.ry); Mat4.rotateZ(ankleM, ankle.rz)
            drawPart(b.shoeBase, ankleM, p.shoePrimary, p.shoePrimary.darkened(0.68f), p, outline = 0.0040f)
            drawPart(b.shoeAccent, ankleM, p.shoeAccent, p.shoeAccent.darkened(0.75f), p, emissive = 0.38f, outline = 0.002f)
        }
        drawLeg(-1f, pose.hipL, pose.kneeL, pose.ankleL)
        drawLeg(1f, pose.hipR, pose.kneeR, pose.ankleR)

        // 3. Spine / Upper Torso (with breathing chest expansion & back cyber core / bow!).
        val spineM = Mat4.identity().also { Mat4.copy(it, pelvisM) }
        Mat4.translate(spineM, 0f, 0.045f, 0f)
        Mat4.rotateX(spineM, pose.spineRot.rx)
        Mat4.rotateY(spineM, pose.spineRot.ry)
        Mat4.rotateZ(spineM, pose.spineRot.rz)
        val chestScaled = Mat4.identity().also { Mat4.copy(it, spineM) }
        Mat4.scale(chestScaled, pose.breathScaleXZ, 1f, pose.breathScaleXZ)
        drawPart(b.torsoPrimary, chestScaled, p.outfitPrimary, p.outfitPrimary.darkened(0.66f), p, outline = 0.0046f)
        drawPart(b.torsoSecondary, chestScaled, p.outfitSecondary, p.outfitSecondary.darkened(0.68f), p, outline = 0.0038f)
        drawPart(b.torsoTrim, chestScaled, p.outfitTrim, p.outfitTrim.darkened(0.72f), p, emissive = 0.42f, outline = 0.0028f)

        // 4. Left & Right Articulated Arms (Shoulder → UpperArm → Elbow → Forearm → Hand).
        fun drawArm(side: Float, sh: JointRot, el: JointRot) {
            val shM = Mat4.identity().also { Mat4.copy(it, spineM) }
            Mat4.translate(shM, side * p.shoulderHalfWidth, p.torsoLen - 0.032f, 0f)
            Mat4.rotateX(shM, sh.rx); Mat4.rotateY(shM, sh.ry); Mat4.rotateZ(shM, sh.rz)
            drawPart(b.upperArm, shM, p.outfitPrimary, p.outfitPrimary.darkened(0.66f), p, outline = 0.0040f)

            val elM = Mat4.identity().also { Mat4.copy(it, shM) }
            Mat4.translate(elM, 0f, -0.25f, 0f)
            Mat4.rotateX(elM, el.rx); Mat4.rotateY(elM, el.ry); Mat4.rotateZ(elM, el.rz)
            val sleeveCol = if (p.outfitStyle == OutfitStyle3D.StreetCropSkirt || p.outfitStyle == OutfitStyle3D.DesiFusionSkirt) p.skin else p.outfitSecondary
            drawPart(b.forearm, elM, sleeveCol, sleeveCol.darkened(0.72f), p, outline = 0.0038f)

            val wristM = Mat4.identity().also { Mat4.copy(it, elM) }
            Mat4.translate(wristM, 0f, -0.22f, 0f)
            drawPart(b.hand, wristM, p.skin, p.skinShadow, p, outline = 0.0034f)
        }
        drawArm(-1f, pose.shoulderL, pose.elbowL)
        drawArm(1f, pose.shoulderR, pose.elbowR)

        // 5. Articulated Head, Full 360° Hair, Expressive 3D Eyes & Real 3D Lip-Sync Mouth!
        val headM = Mat4.identity().also { Mat4.copy(it, spineM) }
        Mat4.translate(headM, 0f, p.torsoLen + 0.035f, 0f)
        Mat4.rotateX(headM, pose.headRot.rx)
        Mat4.rotateY(headM, pose.headRot.ry)
        Mat4.rotateZ(headM, pose.headRot.rz)

        drawPart(b.headSkin, headM, p.skin, p.skinShadow, p, outline = 0.0040f)
        drawPart(b.hairMain, headM, p.hairBase, p.hairBase.darkened(0.62f), p, highlight = 0.65f, outline = 0.0042f)

        // Dynamic Back Hair swaying smoothly behind the skull on Turn/Walk/Catwalk/HipHop!
        val backHairM = Mat4.identity().also { Mat4.copy(it, headM) }
        Mat4.rotateX(backHairM, pose.backHairPitchDeg)
        Mat4.rotateZ(backHairM, pose.backHairRollDeg)
        drawPart(b.hairBack, backHairM, p.hairBase, p.hairBase.darkened(0.60f), p, highlight = 0.72f, outline = 0.0040f)

        // 3D Head accessories (cat-ear headset, halo, bow, headphones, visor).
        drawPart(b.accessoriesHead, headM, p.outfitTrim, p.outfitTrim.darkened(0.75f), p, emissive = 0.55f, outline = 0.0028f)

        // Expressive 3D Eyes (sclera + gaze-shifted iris + catchlights + animated 3D skin eyelids + brows!).
        drawPart(b.eyesSclera, headM, Rgb3(0.99f, 0.99f, 1.0f), Rgb3(0.84f, 0.87f, 0.95f), p, emissive = 0.28f, outline = 0f)
        val irisM = Mat4.identity().also { Mat4.copy(it, headM) }
        Mat4.translate(irisM, pose.gazeX * 0.007f, pose.gazeY * 0.004f, 0f)
        drawPart(b.eyesIrisL, irisM, p.irisTop, p.irisBottom, p, emissive = 0.42f, outline = 0f)
        drawPart(b.eyesIrisR, irisM, p.irisTop, p.irisBottom, p, emissive = 0.42f, outline = 0f)
        drawPart(b.eyesCatch, irisM, Rgb3(1f, 1f, 1f), Rgb3(1f, 1f, 1f), p, emissive = 0.95f, outline = 0f)

        // Real 3D upper eyelid blink shells smoothly covering L/R eyes when blinking or winking!
        if (pose.blinkL > 0.04f) {
            val lidLM = Mat4.identity().also { Mat4.copy(it, headM) }
            val eyeY = 0.138f * p.headScale
            Mat4.translate(lidLM, 0f, eyeY + (1f - pose.blinkL) * 0.028f * p.headScale, 0f)
            Mat4.scale(lidLM, 1f, pose.blinkL.coerceIn(0.08f, 1f), 1f)
            Mat4.translate(lidLM, 0f, -eyeY, 0f)
            drawPart(b.eyelidL, lidLM, p.skin, p.skinShadow, p, outline = 0f)
        }
        if (pose.blinkR > 0.04f) {
            val lidRM = Mat4.identity().also { Mat4.copy(it, headM) }
            val eyeY = 0.138f * p.headScale
            Mat4.translate(lidRM, 0f, eyeY + (1f - pose.blinkR) * 0.028f * p.headScale, 0f)
            Mat4.scale(lidRM, 1f, pose.blinkR.coerceIn(0.08f, 1f), 1f)
            Mat4.translate(lidRM, 0f, -eyeY, 0f)
            drawPart(b.eyelidR, lidRM, p.skin, p.skinShadow, p, outline = 0f)
        }

        drawPart(b.eyelashes, headM, p.inkColor, p.inkColor, p, outline = 0f)

        val browM = Mat4.identity().also { Mat4.copy(it, headM) }
        Mat4.translate(browM, 0f, ((pose.browLiftL + pose.browLiftR) * 0.5f) * 0.010f, 0f)
        drawPart(b.brows, browM, p.hairBase.darkened(0.65f), p.inkColor, p, outline = 0f)

        // Real 3D Mouth cavity & lips synced to live Gemini / TTS voice envelope!
        if (pose.mouthOpen > 0.06f) {
            val mY = 0.068f * p.headScale
            val mouthM = Mat4.identity().also { Mat4.copy(it, headM) }
            Mat4.translate(mouthM, 0f, mY, 0f)
            Mat4.scale(mouthM, pose.mouthWidth.coerceIn(0.75f, 1.3f), (0.28f + pose.mouthOpen * 1.15f), 1f)
            Mat4.translate(mouthM, 0f, -mY, 0f)
            drawPart(b.mouthCavity, mouthM, Rgb3(0.78f, 0.28f, 0.36f), Rgb3(0.45f, 0.14f, 0.20f), p, emissive = 0.18f, outline = 0f)
        } else {
            val lipM = Mat4.identity().also { Mat4.copy(it, headM) }
            val mY = 0.068f * p.headScale
            Mat4.translate(lipM, 0f, mY, 0f)
            Mat4.scale(lipM, 1f + abs(pose.smile) * 0.25f, 1f, 1f)
            if (pose.smile < -0.2f) Mat4.rotateZ(lipM, 180f) // subtle frown curvature when sad
            Mat4.translate(lipM, 0f, -mY, 0f)
            drawPart(b.mouthLips, lipM, Rgb3(0.72f, 0.32f, 0.36f), Rgb3(0.55f, 0.22f, 0.26f), p, outline = 0f)
        }
    }

    private fun drawPart(
        mesh: GlMesh,
        model: FloatArray,
        base: Rgb3,
        shadow: Rgb3,
        p: Anime3DProfile,
        highlight: Float = 0f,
        emissive: Float = 0f,
        outline: Float = 0.0042f,
        alpha: Float = 1f,
    ) {
        Mat4.multiply(mvp, vp, model)
        val stride = 8 * 4

        // Pass 1: Inverted-hull crisp anime ink outline.
        if (outline > 0f && alpha >= 0.99f) {
            GLES20.glUseProgram(outlineProgram)
            GLES20.glCullFace(GLES20.GL_FRONT)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, mesh.vbo)
            GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, mesh.ibo)
            GLES20.glEnableVertexAttribArray(oPos)
            GLES20.glVertexAttribPointer(oPos, 3, GLES20.GL_FLOAT, false, stride, 0)
            GLES20.glEnableVertexAttribArray(oNorm)
            GLES20.glVertexAttribPointer(oNorm, 3, GLES20.GL_FLOAT, false, stride, 3 * 4)
            GLES20.glUniformMatrix4fv(oMvp, 1, false, mvp, 0)
            GLES20.glUniform1f(oThickness, outline)
            GLES20.glUniform3f(oColor, p.inkColor.r, p.inkColor.g, p.inkColor.b)
            GLES20.glDrawElements(GLES20.GL_TRIANGLES, mesh.indexCount, GLES20.GL_UNSIGNED_SHORT, 0)
            GLES20.glDisableVertexAttribArray(oPos)
            GLES20.glDisableVertexAttribArray(oNorm)
        }

        // Pass 2: Anime Toon / Cel Shader with dual-tone Fresnel rim glow & hair angel-ring sheen.
        GLES20.glUseProgram(toonProgram)
        GLES20.glCullFace(GLES20.GL_BACK)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, mesh.vbo)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, mesh.ibo)
        GLES20.glEnableVertexAttribArray(tPos)
        GLES20.glVertexAttribPointer(tPos, 3, GLES20.GL_FLOAT, false, stride, 0)
        GLES20.glEnableVertexAttribArray(tNorm)
        GLES20.glVertexAttribPointer(tNorm, 3, GLES20.GL_FLOAT, false, stride, 3 * 4)
        GLES20.glEnableVertexAttribArray(tUv)
        GLES20.glVertexAttribPointer(tUv, 2, GLES20.GL_FLOAT, false, stride, 6 * 4)

        GLES20.glUniformMatrix4fv(tMvp, 1, false, mvp, 0)
        GLES20.glUniformMatrix4fv(tModel, 1, false, model, 0)
        GLES20.glUniform3f(tColor, base.r, base.g, base.b)
        GLES20.glUniform3f(tShadowColor, shadow.r, shadow.g, shadow.b)
        GLES20.glUniform3f(tRimTop, p.glowTop.r, p.glowTop.g, p.glowTop.b)
        GLES20.glUniform3f(tRimBot, p.glowBottom.r, p.glowBottom.g, p.glowBottom.b)
        GLES20.glUniform3f(tLightDir, 0.45f, 0.72f, 0.56f)
        GLES20.glUniform3f(tEyePos, eyeVec.x, eyeVec.y, eyeVec.z)
        GLES20.glUniform1f(tHighlight, highlight)
        GLES20.glUniform1f(tEmissive, emissive)
        GLES20.glUniform1f(tAlpha, alpha)

        GLES20.glDrawElements(GLES20.GL_TRIANGLES, mesh.indexCount, GLES20.GL_UNSIGNED_SHORT, 0)
        GLES20.glDisableVertexAttribArray(tPos)
        GLES20.glDisableVertexAttribArray(tNorm)
        GLES20.glDisableVertexAttribArray(tUv)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0)
    }

    private fun linkProgram(vsSrc: String, fsSrc: String): Int {
        val vs = compileShader(GLES20.GL_VERTEX_SHADER, vsSrc)
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fsSrc)
        val prog = GLES20.glCreateProgram()
        GLES20.glAttachShader(prog, vs)
        GLES20.glAttachShader(prog, fs)
        GLES20.glLinkProgram(prog)
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        return prog
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, src)
        GLES20.glCompileShader(shader)
        return shader
    }

    companion object {
        private const val TOON_VERTEX_SHADER = """
            attribute vec3 aPos;
            attribute vec3 aNorm;
            attribute vec2 aUv;
            uniform mat4 uMvp;
            uniform mat4 uModel;
            varying vec3 vWorldPos;
            varying vec3 vWorldNorm;
            varying vec2 vUv;
            void main() {
                vec4 wp = uModel * vec4(aPos, 1.0);
                vWorldPos = wp.xyz;
                vWorldNorm = normalize((uModel * vec4(aNorm, 0.0)).xyz);
                vUv = aUv;
                gl_Position = uMvp * vec4(aPos, 1.0);
            }
        """

        private const val TOON_FRAGMENT_SHADER = """
            precision mediump float;
            varying vec3 vWorldPos;
            varying vec3 vWorldNorm;
            varying vec2 vUv;
            uniform vec3 uBaseColor;
            uniform vec3 uShadowColor;
            uniform vec3 uRimTop;
            uniform vec3 uRimBot;
            uniform vec3 uLightDir;
            uniform vec3 uEyePos;
            uniform float uHighlight;
            uniform float uEmissive;
            uniform float uAlpha;
            void main() {
                vec3 N = normalize(vWorldNorm);
                vec3 L = normalize(uLightDir);
                vec3 V = normalize(uEyePos - vWorldPos);
                float ndl = dot(N, L) * 0.5 + 0.5;
                // Smooth stepped anime cel ramp (crisp modern studio toon shading!).
                float toon = smoothstep(0.42, 0.56, ndl);
                vec3 shaded = mix(uShadowColor, uBaseColor, toon);
                // Soft warm specular sheen & anime hair angel-ring highlight band.
                vec3 H = normalize(L + V);
                float spec = pow(max(dot(N, H), 0.0), 26.0) * smoothstep(0.35, 0.52, ndl);
                float angelRing = uHighlight * smoothstep(0.30, 0.42, vUv.y) * smoothstep(0.62, 0.48, vUv.y) * max(N.y * 0.5 + 0.5, 0.0);
                shaded += (uRimTop * 0.55 + vec3(0.45)) * (spec * 0.28 + angelRing * 0.42);
                // Dual-tone silhouette Fresnel rim glow matching character's unique palette!
                float fres = pow(1.0 - max(dot(N, V), 0.0), 2.8);
                vec3 rimCol = mix(uRimBot, uRimTop, clamp(vWorldPos.y * 0.65, 0.0, 1.0));
                shaded += rimCol * fres * 0.58;
                // Subtle emissive pop on glowing trims, irises, headset & floor ring.
                shaded = mix(shaded, uBaseColor * 1.15, clamp(uEmissive, 0.0, 1.0));
                gl_FragColor = vec4(shaded, uAlpha);
            }
        """

        private const val OUTLINE_VERTEX_SHADER = """
            attribute vec3 aPos;
            attribute vec3 aNorm;
            uniform mat4 uMvp;
            uniform float uThickness;
            void main() {
                vec3 inflated = aPos + normalize(aNorm) * uThickness;
                gl_Position = uMvp * vec4(inflated, 1.0);
            }
        """

        private const val OUTLINE_FRAGMENT_SHADER = """
            precision mediump float;
            uniform vec3 uInkColor;
            void main() {
                gl_FragColor = vec4(uInkColor, 1.0);
            }
        """

        private const val BG_VERTEX_SHADER = """
            attribute vec2 aPos;
            varying vec2 vUv;
            void main() {
                vUv = aPos * 0.5 + 0.5;
                gl_Position = vec4(aPos, 0.999, 1.0);
            }
        """

        private const val BG_FRAGMENT_SHADER = """
            precision mediump float;
            varying vec2 vUv;
            uniform vec3 uTop;
            uniform vec3 uMid;
            uniform vec3 uBottom;
            uniform vec3 uGlowTop;
            uniform vec3 uGlowBot;
            uniform float uTime;
            void main() {
                vec3 grad = vUv.y > 0.5
                    ? mix(uMid, uTop, (vUv.y - 0.5) * 2.0)
                    : mix(uBottom, uMid, vUv.y * 2.0);
                vec2 p1 = vec2(0.75 + sin(uTime * 0.30) * 0.08, 0.80 + cos(uTime * 0.22) * 0.05);
                vec2 p2 = vec2(0.25 - sin(uTime * 0.26) * 0.08, 0.22 - cos(uTime * 0.24) * 0.05);
                float g1 = exp(-dot(vUv - p1, vUv - p1) * 5.2);
                float g2 = exp(-dot(vUv - p2, vUv - p2) * 5.0);
                vec3 col = grad + uGlowTop * (g1 * 0.24) + uGlowBot * (g2 * 0.22);
                gl_FragColor = vec4(col, 1.0);
            }
        """
    }
}
