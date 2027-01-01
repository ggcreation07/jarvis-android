package app.shilex.android.ui.vrm

/**
 * Standard 55-bone VRM 1.0 / VRM 0.x humanoid skeleton specification covering torso, head, eyes, jaw,
 * shoulders, arms, legs, feet, toes, and all 30 individual finger phalanx bones.
 */
enum class VrmBone(val vrmName: String, val required: Boolean = false) {
    // Core torso & head
    Hips("hips", required = true),
    Spine("spine", required = true),
    Chest("chest", required = true),
    UpperChest("upperChest"),
    Neck("neck", required = true),
    Head("head", required = true),
    LeftEye("leftEye"),
    RightEye("rightEye"),
    Jaw("jaw"),

    // Arms
    LeftShoulder("leftShoulder"),
    LeftUpperArm("leftUpperArm", required = true),
    LeftLowerArm("leftLowerArm", required = true),
    LeftHand("leftHand", required = true),

    RightShoulder("rightShoulder"),
    RightUpperArm("rightUpperArm", required = true),
    RightLowerArm("rightLowerArm", required = true),
    RightHand("rightHand", required = true),

    // Legs
    LeftUpperLeg("leftUpperLeg", required = true),
    LeftLowerLeg("leftLowerLeg", required = true),
    LeftFoot("leftFoot", required = true),
    LeftToes("leftToes"),

    RightUpperLeg("rightUpperLeg", required = true),
    RightLowerLeg("rightLowerLeg", required = true),
    RightFoot("rightFoot", required = true),
    RightToes("rightToes"),

    // Left fingers (15 bones)
    LeftThumbMetacarpal("leftThumbMetacarpal"),
    LeftThumbProximal("leftThumbProximal"),
    LeftThumbDistal("leftThumbDistal"),
    LeftIndexProximal("leftIndexProximal"),
    LeftIndexIntermediate("leftIndexIntermediate"),
    LeftIndexDistal("leftIndexDistal"),
    LeftMiddleProximal("leftMiddleProximal"),
    LeftMiddleIntermediate("leftMiddleIntermediate"),
    LeftMiddleDistal("leftMiddleDistal"),
    LeftRingProximal("leftRingProximal"),
    LeftRingIntermediate("leftRingIntermediate"),
    LeftRingDistal("leftRingDistal"),
    LeftLittleProximal("leftLittleProximal"),
    LeftLittleIntermediate("leftLittleIntermediate"),
    LeftLittleDistal("leftLittleDistal"),

    // Right fingers (15 bones)
    RightThumbMetacarpal("rightThumbMetacarpal"),
    RightThumbProximal("rightThumbProximal"),
    RightThumbDistal("rightThumbDistal"),
    RightIndexProximal("rightIndexProximal"),
    RightIndexIntermediate("rightIndexIntermediate"),
    RightIndexDistal("rightIndexDistal"),
    RightMiddleProximal("rightMiddleProximal"),
    RightMiddleIntermediate("rightMiddleIntermediate"),
    RightMiddleDistal("rightMiddleDistal"),
    RightRingProximal("rightRingProximal"),
    RightRingIntermediate("rightRingIntermediate"),
    RightRingDistal("rightRingDistal"),
    RightLittleProximal("rightLittleProximal"),
    RightLittleIntermediate("rightLittleIntermediate"),
    RightLittleDistal("rightLittleDistal");

    val isFinger: Boolean
        get() = name.contains("Thumb") ||
            name.contains("Index") ||
            name.contains("Middle") ||
            name.contains("Ring") ||
            name.contains("Little")

    companion object {
        private val byName: Map<String, VrmBone> = entries.associateBy { it.vrmName.lowercase() }
        val requiredBones: List<VrmBone> = entries.filter { it.required }
        val fingerBones: List<VrmBone> = entries.filter { it.isFinger }

        fun fromVrmName(raw: String): VrmBone? {
            val clean = raw.trim().lowercase().replace("_", "")
            byName[raw.trim().lowercase()]?.let { return it }
            // VRM 0.x thumb alias mapping & common Mixamo/Unity humanoid fallbacks.
            return when (clean) {
                "leftthumbintermediate" -> LeftThumbProximal
                "rightthumbintermediate" -> RightThumbProximal
                "mixamorig:hips", "pelvis", "root" -> Hips
                "mixamorig:spine" -> Spine
                "mixamorig:spine1" -> Chest
                "mixamorig:spine2", "upper_chest" -> UpperChest
                "mixamorig:neck" -> Neck
                "mixamorig:head" -> Head
                "mixamorig:leftshoulder", "lclavicle" -> LeftShoulder
                "mixamorig:leftarm", "lupperarm" -> LeftUpperArm
                "mixamorig:leftforearm", "llowerarm" -> LeftLowerArm
                "mixamorig:lefthand", "lhand" -> LeftHand
                "mixamorig:rightshoulder", "rclavicle" -> RightShoulder
                "mixamorig:rightarm", "rupperarm" -> RightUpperArm
                "mixamorig:rightforearm", "rlowerarm" -> RightLowerArm
                "mixamorig:righthand", "rhand" -> RightHand
                "mixamorig:leftupleg", "lupperleg", "lthigh" -> LeftUpperLeg
                "mixamorig:leftleg", "llowerleg", "lshin" -> LeftLowerLeg
                "mixamorig:leftfoot", "lfoot" -> LeftFoot
                "mixamorig:lefttoebase", "ltoes" -> LeftToes
                "mixamorig:rightupleg", "rupperleg", "rthigh" -> RightUpperLeg
                "mixamorig:rightleg", "rlowerleg", "rshin" -> RightLowerLeg
                "mixamorig:rightfoot", "rfoot" -> RightFoot
                "mixamorig:righttoebase", "rtoes" -> RightToes
                else -> entries.firstOrNull { it.vrmName.lowercase().replace("_", "") == clean }
            }
        }
    }
}

/** Standard VRM 1.0 facial expression presets (also auto-mapped from VRM 0.x blendShapeGroups). */
enum class VrmExpression(val presetName: String) {
    // Lip-sync visemes (Hindi / Marathi / Hinglish / English audio)
    Aa("aa"),
    Ih("ih"),
    Ou("ou"),
    Ee("ee"),
    Oh("oh"),

    // Blinks & gaze
    Blink("blink"),
    BlinkLeft("blinkLeft"),
    BlinkRight("blinkRight"),
    LookUp("lookUp"),
    LookDown("lookDown"),
    LookLeft("lookLeft"),
    LookRight("lookRight"),

    // Emotional expressions
    Neutral("neutral"),
    Happy("happy"),
    Angry("angry"),
    Sad("sad"),
    Relaxed("relaxed"),
    Surprised("surprised");

    companion object {
        fun fromPresetName(raw: String): VrmExpression? {
            return when (raw.trim().lowercase()) {
                "aa", "a", "mouth_a", "viseme_aa" -> Aa
                "ih", "i", "mouth_i", "viseme_ih" -> Ih
                "ou", "u", "oo", "mouth_u", "viseme_ou" -> Ou
                "ee", "e", "mouth_e", "viseme_ee" -> Ee
                "oh", "o", "mouth_o", "viseme_oh" -> Oh
                "blink", "blink_all" -> Blink
                "blinkleft", "blink_l", "wink_l" -> BlinkLeft
                "blinkright", "blink_r", "wink_r" -> BlinkRight
                "lookup" -> LookUp
                "lookdown" -> LookDown
                "lookleft" -> LookLeft
                "lookright" -> LookRight
                "neutral" -> Neutral
                "happy", "joy", "smile", "fun" -> Happy
                "angry", "mad" -> Angry
                "sad", "sorrow", "cry" -> Sad
                "relaxed", "calm", "なごみ" -> Relaxed
                "surprised", "surprise", "shock", "びっくり" -> Surprised
                else -> null
            }
        }
    }
}

/** Describes a single glTF morph-target binding driven by a [VrmExpression]. */
data class VrmMorphBinding(
    val nodeIndex: Int,
    val morphIndex: Int,
    val weightMultiplier: Float = 1.0f,
)

/** Classifies a secondary spring chain so garments (skirt) and hair react accurately without fighting body joints. */
enum class VrmSpringRole {
    Hair,
    Fringe,
    Skirt,
    Accessory,
}

/** Describes a secondary physics spring chain (hair, braids, ribbons, hoodie cords, skirt). */
data class VrmSpringChain(
    val name: String,
    val jointNodeIndices: List<Int>,
    val stiffness: Float = 1.0f,
    val gravityPower: Float = 0.25f,
    val dragForce: Float = 0.40f,
    val hitRadius: Float = 0.02f,
    val role: VrmSpringRole = inferRole(name),
    /** Unit outward radial X direction in controller frame (`-X` left, `+X` right). */
    val radialDirX: Float = 0f,
    /** Unit outward radial Z direction in controller frame (`+Z` forward, `-Z` back). */
    val radialDirZ: Float = 0f,
) {
    companion object {
        fun inferRole(name: String): VrmSpringRole {
            val low = name.trim().lowercase()
            return when {
                "skirt" in low || "dress" in low || "coat" in low || "robe" in low || "スカート" in low -> VrmSpringRole.Skirt
                "fringe" in low || "bang" in low -> VrmSpringRole.Fringe
                "ear" in low || "ribbon" in low || "cord" in low || "tie" in low || "cape" in low -> VrmSpringRole.Accessory
                else -> VrmSpringRole.Hair
            }
        }
    }
}

/** Detected model format inside a binary glTF 2.0 container. */
enum class VrmModelFormat {
    Vrm1,
    Vrm0,
    Glb,
    Invalid,
}

/** Full pure-JVM parsed metadata & validation report for a real `.vrm` / `.glb` file. */
data class VrmModelMetadata(
    val format: VrmModelFormat,
    val title: String,
    val nodeNames: List<String>,
    val boneToNodeIndex: Map<VrmBone, Int>,
    val expressionBindings: Map<VrmExpression, List<VrmMorphBinding>>,
    val springChains: List<VrmSpringChain>,
    val validation: VrmValidationReport,
    val facesNegativeZ: Boolean = true,
    val meshMorphTargetNames: List<String> = emptyList(),
    val unmappedBlendShapeGroups: List<String> = emptyList(),
    val materialCount: Int = 0,
    val textureCount: Int = 0,
)

/** Explicit validation verdict ensuring missing/corrupt/unrigged models fail cleanly to 2D fallback. */
data class VrmValidationReport(
    val isValid: Boolean,
    val format: VrmModelFormat,
    val missingRequiredBones: List<VrmBone>,
    val totalMappedBones: Int,
    val fingerBoneCount: Int,
    val mappedExpressionCount: Int,
    val springChainCount: Int,
    val errorMessage: String? = null,
    val missingRecommendedBones: List<VrmBone> = emptyList(),
    val missingFingerBones: List<VrmBone> = emptyList(),
    val missingExpressions: List<VrmExpression> = emptyList(),
    val unnamedOrDuplicateNodeWarnings: List<String> = emptyList(),
    val filamentCompatibilityWarnings: List<String> = emptyList(),
    val supportsLocomotionAndPoses: Boolean = false,
    val supportsFullFingerGestures: Boolean = false,
    val supportsLipSyncVisemes: Boolean = false,
    val supportsEmotionalFacialRig: Boolean = false,
    val supportsSpringPhysics: Boolean = false,
)
