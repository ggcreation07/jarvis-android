package app.shilex.android.ui.vrm

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * Pure JVM binary GLB 2.0 / VRM 1.0 / VRM 0.x header + JSON chunk parser and humanoid validator.
 * Rejects truncated, non-GLB, or missing-core-bone models cleanly so production never crashes
 * or pretends a flattened image is a 3D rigged character.
 */
object GlbVrmParser {
    private const val GLB_MAGIC = 0x46546C67 // "glTF" little-endian
    private const val GLB_VERSION_2 = 2
    private const val CHUNK_JSON = 0x4E4F534A // "JSON" little-endian
    private const val MAX_JSON_CHUNK_BYTES = 32 * 1024 * 1024

    /**
     * Streams ONLY the 20-byte GLB header and JSON chunk from [input], avoiding large binary
     * buffer/texture heap allocations for 40+ MB VRM assets during validation.
     */
    fun parseAndValidate(input: InputStream, totalByteSizeHint: Long = -1L): VrmModelMetadata {
        val header = ByteArray(20)
        if (!readFully(input, header, 20)) {
            return invalid("GLB/VRM file too small (< 20 bytes)")
        }
        val buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        val magic = buf.int
        val version = buf.int
        val declaredLength = buf.int
        val chunkLen = buf.int
        val chunkType = buf.int

        if (magic != GLB_MAGIC) {
            return invalid("Not a valid binary glTF/VRM container (bad magic header)")
        }
        if (version != GLB_VERSION_2) {
            return invalid("Unsupported glTF binary version: $version (expected 2)")
        }
        if (declaredLength < 20 || (totalByteSizeHint > 0L && declaredLength > totalByteSizeHint)) {
            return invalid("Truncated GLB/VRM file (declared $declaredLength bytes)")
        }
        if (chunkType != CHUNK_JSON || chunkLen <= 0 || chunkLen > MAX_JSON_CHUNK_BYTES) {
            return invalid("Missing or corrupted JSON chunk in GLB/VRM")
        }
        if (totalByteSizeHint > 0L && 20L + chunkLen > totalByteSizeHint) {
            return invalid("Truncated JSON chunk in GLB/VRM")
        }

        val jsonBytes = ByteArray(chunkLen)
        if (!readFully(input, jsonBytes, chunkLen)) {
            return invalid("Truncated JSON chunk while streaming GLB/VRM")
        }
        val jsonText = String(jsonBytes, StandardCharsets.UTF_8)
        return parseAndValidateJsonText(jsonText)
    }

    fun parseAndValidate(glbBytes: ByteArray): VrmModelMetadata {
        if (glbBytes.size < 20) {
            return invalid("GLB/VRM file too small (${glbBytes.size} bytes)")
        }
        val buf = ByteBuffer.wrap(glbBytes).order(ByteOrder.LITTLE_ENDIAN)
        val magic = buf.int
        val version = buf.int
        val declaredLength = buf.int
        if (magic != GLB_MAGIC) {
            return invalid("Not a valid binary glTF/VRM container (bad magic header)")
        }
        if (version != GLB_VERSION_2) {
            return invalid("Unsupported glTF binary version: $version (expected 2)")
        }
        if (declaredLength > glbBytes.size || declaredLength < 20) {
            return invalid("Truncated GLB/VRM file (declared $declaredLength, actual ${glbBytes.size} bytes)")
        }
        val chunkLen = buf.int
        val chunkType = buf.int
        if (chunkType != CHUNK_JSON || chunkLen <= 0 || 20 + chunkLen > glbBytes.size) {
            return invalid("Missing or corrupted JSON chunk in GLB/VRM")
        }

        val jsonText = String(glbBytes, 20, chunkLen, StandardCharsets.UTF_8)
        return parseAndValidateJsonText(jsonText)
    }

    private fun parseAndValidateJsonText(jsonText: String): VrmModelMetadata {
        val root = try {
            JSONObject(jsonText)
        } catch (e: Exception) {
            return invalid("Malformed glTF JSON metadata: ${e.message}")
        }

        val nodes = root.optJSONArray("nodes") ?: JSONArray()
        val rawNodeNames = List(nodes.length()) { i ->
            nodes.optJSONObject(i)?.optString("name", "")?.trim().orEmpty()
        }
        val nodeNames = List(nodes.length()) { i ->
            rawNodeNames[i].ifEmpty { "node_$i" }
        }
        val meshes = root.optJSONArray("meshes") ?: JSONArray()
        val materials = root.optJSONArray("materials") ?: JSONArray()
        val textures = root.optJSONArray("textures") ?: JSONArray()
        val extensionsRequired = root.optJSONArray("extensionsRequired") ?: JSONArray()
        val extensions = root.optJSONObject("extensions")
        val vrm1 = extensions?.optJSONObject("VRMC_vrm")
        val vrm0 = extensions?.optJSONObject("VRM")
        val vrm1Spring = extensions?.optJSONObject("VRMC_springBone")

        val format = when {
            vrm1 != null -> VrmModelFormat.Vrm1
            vrm0 != null -> VrmModelFormat.Vrm0
            else -> VrmModelFormat.Glb
        }
        val title = when {
            vrm1 != null -> vrm1.optJSONObject("meta")?.optString("name", "").orEmpty()
            vrm0 != null -> vrm0.optJSONObject("meta")?.optString("title", "").orEmpty()
            else -> root.optJSONObject("asset")?.optString("generator", "").orEmpty()
        }

        val boneMap = LinkedHashMap<VrmBone, Int>()
        when (format) {
            VrmModelFormat.Vrm1 -> parseVrm1Bones(vrm1!!, boneMap)
            VrmModelFormat.Vrm0 -> parseVrm0Bones(vrm0!!, boneMap)
            VrmModelFormat.Glb, VrmModelFormat.Invalid -> Unit
        }
        // Fill any missing humanoid bones by name (covers standard GLB / Mixamo / Unity rigs).
        nodeNames.forEachIndexed { idx, name ->
            val bone = VrmBone.fromVrmName(name)
            if (bone != null && bone !in boneMap) {
                boneMap[bone] = idx
            }
        }

        val expressions = LinkedHashMap<VrmExpression, MutableList<VrmMorphBinding>>()
        val unmappedGroups = mutableListOf<String>()
        when (format) {
            VrmModelFormat.Vrm1 -> parseVrm1Expressions(vrm1!!, nodes, expressions, unmappedGroups)
            VrmModelFormat.Vrm0 -> parseVrm0Expressions(vrm0!!, meshes, nodes, expressions, unmappedGroups)
            VrmModelFormat.Glb, VrmModelFormat.Invalid -> Unit
        }
        // Always supplement from mesh extras.targetNames for GLB / unmapped presets / Japanese VRoid morph names.
        val meshMorphTargets = parseMorphTargetNamesFallback(meshes, nodes, expressions)

        val facesNegativeZ = detectFacesNegativeZ(nodes, boneMap, format)

        val springChains = when (format) {
            VrmModelFormat.Vrm1 -> if (vrm1Spring != null) parseVrm1SpringBones(vrm1Spring, nodes, facesNegativeZ) else emptyList()
            VrmModelFormat.Vrm0 -> parseVrm0SpringBones(vrm0!!, nodes, boneMap.values.toSet(), facesNegativeZ)
            else -> emptyList()
        }

        val missingRequired = VrmBone.requiredBones.filter { it !in boneMap }
        val missingRecommended = VrmBone.entries.filter { !it.required && !it.isFinger && it !in boneMap }
        val missingFingers = VrmBone.fingerBones.filter { it !in boneMap }
        val fingerCount = boneMap.keys.count { it.isFinger }
        val missingExpressions = VrmExpression.entries.filter { it !in expressions }

        // Filament gltfio resolves entities via asset.getFirstEntityByName(nodeName):
        // unnamed or duplicate node names on bones, morph meshes, or spring joints break binding.
        val nodeNameCounts = rawNodeNames.filter { it.isNotEmpty() }.groupingBy { it }.eachCount()
        val nodeWarnings = mutableListOf<String>()
        val referencedIndices = LinkedHashSet<Int>().apply {
            addAll(boneMap.values)
            expressions.values.flatten().forEach { add(it.nodeIndex) }
            springChains.forEach { addAll(it.jointNodeIndices) }
        }
        referencedIndices.forEach { idx ->
            val raw = rawNodeNames.getOrNull(idx).orEmpty()
            if (raw.isEmpty()) {
                nodeWarnings += "Referenced glTF node[$idx] has an empty name; Filament gltfio requires non-empty unique node names."
            } else if ((nodeNameCounts[raw] ?: 0) > 1) {
                nodeWarnings += "Referenced glTF node[$idx] ('$raw') is duplicated; Filament gltfio getFirstEntityByName may bind the wrong joint."
            }
        }

        val filamentWarnings = mutableListOf<String>()
        if (meshes.length() == 0) {
            filamentWarnings += "glTF contains 0 meshes."
        }
        for (ei in 0 until extensionsRequired.length()) {
            val ext = extensionsRequired.optString(ei, "")
            if (ext == "KHR_draco_mesh_compression") {
                filamentWarnings += "KHR_draco_mesh_compression is in extensionsRequired; export uncompressed glTF/VRM for Android Filament gltfio."
            }
        }
        if (materials.length() == 0) {
            filamentWarnings += "glTF contains 0 materials."
        } else {
            var pbrCount = 0
            for (mi in 0 until materials.length()) {
                if (materials.optJSONObject(mi)?.has("pbrMetallicRoughness") == true) {
                    pbrCount++
                }
            }
            if (pbrCount == 0) {
                filamentWarnings += "No materials include glTF pbrMetallicRoughness; assign PBR baseColorTexture alongside MToon for rich Filament Ubershader rendering."
            }
        }

        val hasDracoBlocker = filamentWarnings.any { "KHR_draco_mesh_compression" in it }
        val isValid = missingRequired.isEmpty() && !hasDracoBlocker
        val visemesReady = listOf(
            VrmExpression.Aa, VrmExpression.Ih, VrmExpression.Ou, VrmExpression.Ee, VrmExpression.Oh,
        ).all { it in expressions }
        val emotionsReady = listOf(
            VrmExpression.Blink, VrmExpression.Happy, VrmExpression.Angry,
            VrmExpression.Sad, VrmExpression.Relaxed, VrmExpression.Surprised,
        ).all { it in expressions }

        val errorMsg = when {
            missingRequired.isNotEmpty() ->
                "Missing required humanoid bones: ${missingRequired.joinToString { it.vrmName }}"
            hasDracoBlocker ->
                "Unsupported required glTF extension: KHR_draco_mesh_compression (export uncompressed VRM/GLB)"
            else -> null
        }

        val report = VrmValidationReport(
            isValid = isValid,
            format = format,
            missingRequiredBones = missingRequired,
            totalMappedBones = boneMap.size,
            fingerBoneCount = fingerCount,
            mappedExpressionCount = expressions.size,
            springChainCount = springChains.size,
            errorMessage = errorMsg,
            missingRecommendedBones = missingRecommended,
            missingFingerBones = missingFingers,
            missingExpressions = missingExpressions,
            unnamedOrDuplicateNodeWarnings = nodeWarnings,
            filamentCompatibilityWarnings = filamentWarnings,
            supportsLocomotionAndPoses = isValid && nodeWarnings.none { "bone" in it || "node[" in it },
            supportsFullFingerGestures = isValid && missingFingers.isEmpty(),
            supportsLipSyncVisemes = visemesReady,
            supportsEmotionalFacialRig = emotionsReady,
            supportsSpringPhysics = springChains.isNotEmpty(),
        )
        return VrmModelMetadata(
            format = format,
            title = title,
            nodeNames = nodeNames,
            boneToNodeIndex = boneMap,
            expressionBindings = expressions.mapValues { it.value.toList() },
            springChains = springChains,
            validation = report,
            facesNegativeZ = facesNegativeZ,
            meshMorphTargetNames = meshMorphTargets,
            unmappedBlendShapeGroups = unmappedGroups,
            materialCount = materials.length(),
            textureCount = textures.length(),
        )
    }

    /**
     * Detects whether the asset's rest T-pose faces `-Z` (standard VRM 1.0 & VRoid VRM 0.x glTF)
     * or `+Z` by checking actual eye-vs-head and toe-vs-foot rest Z positions.
     */
    private fun detectFacesNegativeZ(
        nodes: JSONArray,
        boneMap: Map<VrmBone, Int>,
        format: VrmModelFormat,
    ): Boolean {
        val count = nodes.length()
        if (count == 0) return format == VrmModelFormat.Vrm1
        val parent = IntArray(count) { -1 }
        for (pi in 0 until count) {
            val ch = nodes.optJSONObject(pi)?.optJSONArray("children") ?: continue
            for (ci in 0 until ch.length()) {
                val cIdx = ch.optInt(ci, -1)
                if (cIdx in 0 until count) parent[cIdx] = pi
            }
        }
        fun worldZ(nodeIdx: Int): Float {
            var z = 0f
            var cur = nodeIdx
            var guard = 0
            while (cur in 0 until count && guard++ < count) {
                val t = nodes.optJSONObject(cur)?.optJSONArray("translation")
                if (t != null && t.length() >= 3) {
                    z += t.optDouble(2, 0.0).toFloat()
                }
                cur = parent[cur]
            }
            return z
        }

        val headIdx = boneMap[VrmBone.Head]
        val eyeIdx = boneMap[VrmBone.LeftEye] ?: boneMap[VrmBone.RightEye]
        if (headIdx != null && eyeIdx != null) {
            val dz = worldZ(eyeIdx) - worldZ(headIdx)
            if (kotlin.math.abs(dz) > 0.005f) return dz < 0f
        }
        val footIdx = boneMap[VrmBone.LeftFoot] ?: boneMap[VrmBone.RightFoot]
        val toesIdx = boneMap[VrmBone.LeftToes] ?: boneMap[VrmBone.RightToes]
        if (footIdx != null && toesIdx != null) {
            val dz = worldZ(toesIdx) - worldZ(footIdx)
            if (kotlin.math.abs(dz) > 0.005f) return dz < 0f
        }
        return format == VrmModelFormat.Vrm1
    }

    private fun parseVrm1Bones(vrm1: JSONObject, out: MutableMap<VrmBone, Int>) {
        val humanBones = vrm1.optJSONObject("humanoid")?.optJSONObject("humanBones") ?: return
        val keys = humanBones.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val bone = VrmBone.fromVrmName(key) ?: continue
            val nodeIdx = humanBones.optJSONObject(key)?.optInt("node", -1) ?: -1
            if (nodeIdx >= 0) out[bone] = nodeIdx
        }
    }

    private fun parseVrm0Bones(vrm0: JSONObject, out: MutableMap<VrmBone, Int>) {
        val humanBones = vrm0.optJSONObject("humanoid")?.optJSONArray("humanBones") ?: return
        // VRM 0.x names the 3 thumb segments (Proximal, Intermediate, Distal) whereas VRM 1.0 uses
        // (Metacarpal, Proximal, Distal). Detect VRM 0.x thumb naming to map all 30/30 finger bones.
        var usesVrm0ThumbNaming = false
        for (i in 0 until humanBones.length()) {
            val rawName = humanBones.optJSONObject(i)?.optString("bone", "")?.trim()?.lowercase().orEmpty()
            if (rawName == "leftthumbintermediate" || rawName == "rightthumbintermediate") {
                usesVrm0ThumbNaming = true
                break
            }
        }
        for (i in 0 until humanBones.length()) {
            val entry = humanBones.optJSONObject(i) ?: continue
            val rawName = entry.optString("bone", "").trim()
            val bone = when {
                usesVrm0ThumbNaming && rawName.equals("leftThumbProximal", ignoreCase = true) -> VrmBone.LeftThumbMetacarpal
                usesVrm0ThumbNaming && rawName.equals("leftThumbIntermediate", ignoreCase = true) -> VrmBone.LeftThumbProximal
                usesVrm0ThumbNaming && rawName.equals("rightThumbProximal", ignoreCase = true) -> VrmBone.RightThumbMetacarpal
                usesVrm0ThumbNaming && rawName.equals("rightThumbIntermediate", ignoreCase = true) -> VrmBone.RightThumbProximal
                else -> VrmBone.fromVrmName(rawName)
            } ?: continue
            val nodeIdx = entry.optInt("node", -1)
            if (nodeIdx >= 0) out[bone] = nodeIdx
        }
    }

    private fun parseVrm1Expressions(
        vrm1: JSONObject,
        nodes: JSONArray,
        out: MutableMap<VrmExpression, MutableList<VrmMorphBinding>>,
        unmappedOut: MutableList<String>,
    ) {
        val presets = vrm1.optJSONObject("expressions")?.optJSONObject("preset") ?: return
        val keys = presets.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val expr = VrmExpression.fromPresetName(key)
            if (expr == null) {
                unmappedOut += key
                continue
            }
            val binds = presets.optJSONObject(key)?.optJSONArray("morphTargetBinds") ?: continue
            val list = out.getOrPut(expr) { mutableListOf() }
            for (i in 0 until binds.length()) {
                val b = binds.optJSONObject(i) ?: continue
                val nodeIdx = b.optInt("node", -1)
                val morphIdx = b.optInt("index", -1)
                val weight = b.optDouble("weight", 1.0).toFloat()
                if (nodeIdx in 0 until nodes.length() && morphIdx >= 0) {
                    list += VrmMorphBinding(nodeIdx, morphIdx, weight)
                }
            }
        }
    }

    private fun parseVrm0Expressions(
        vrm0: JSONObject,
        meshes: JSONArray,
        nodes: JSONArray,
        out: MutableMap<VrmExpression, MutableList<VrmMorphBinding>>,
        unmappedOut: MutableList<String>,
    ) {
        val groups = vrm0.optJSONObject("blendShapeMaster")?.optJSONArray("blendShapeGroups") ?: return
        val meshToNodes = HashMap<Int, MutableList<Int>>()
        for (ni in 0 until nodes.length()) {
            val mIdx = nodes.optJSONObject(ni)?.optInt("mesh", -1) ?: -1
            if (mIdx >= 0) meshToNodes.getOrPut(mIdx) { mutableListOf() }.add(ni)
        }
        val targetNamesByMesh = HashMap<Int, JSONArray>()
        for (mi in 0 until meshes.length()) {
            meshes.optJSONObject(mi)?.optJSONObject("extras")?.optJSONArray("targetNames")?.let {
                targetNamesByMesh[mi] = it
            }
        }
        for (gi in 0 until groups.length()) {
            val g = groups.optJSONObject(gi) ?: continue
            val rawPreset = g.optString("presetName", "").trim()
            val rawName = g.optString("name", "").trim()
            val exprName = if (rawPreset.isBlank() || rawPreset.equals("unknown", ignoreCase = true)) rawName else rawPreset
            val expr = VrmExpression.fromPresetName(exprName)
            if (expr == null) {
                if (exprName.isNotEmpty()) unmappedOut += exprName
                continue
            }
            val binds = g.optJSONArray("binds") ?: continue
            // Neutral in VRM 0.x legitimately has 0 binds (rest pose = weights 0).
            if (binds.length() == 0 && expr != VrmExpression.Neutral) {
                unmappedOut += "$exprName (0 binds)"
                continue
            }
            val list = out.getOrPut(expr) { mutableListOf() }
            val hasMultipleBinds = binds.length() > 1
            for (bi in 0 until binds.length()) {
                val b = binds.optJSONObject(bi) ?: continue
                val meshIdx = b.optInt("mesh", -1)
                val morphIdx = b.optInt("index", -1)
                var weight = (b.optDouble("weight", 100.0) / 100.0).toFloat().coerceIn(0f, 1f)
                // VRoid VRM 0.x "joy" bundles both mouth smile (にやり) and full eye-shut laugh (笑い).
                // Soften 笑い when paired with other binds so joyful speech keeps eyes open and visible.
                if (expr == VrmExpression.Happy && hasMultipleBinds) {
                    val targetName = targetNamesByMesh[meshIdx]?.optString(morphIdx, "").orEmpty()
                    if (targetName == "笑い" || targetName.equals("joy_eye_close", ignoreCase = true)) {
                        weight = minOf(weight, 0.34f)
                    }
                }
                if (meshIdx in 0 until meshes.length() && morphIdx >= 0) {
                    meshToNodes[meshIdx]?.forEach { nodeIdx ->
                        list += VrmMorphBinding(nodeIdx, morphIdx, weight)
                    }
                }
            }
        }
    }

    private fun parseMorphTargetNamesFallback(
        meshes: JSONArray,
        nodes: JSONArray,
        out: MutableMap<VrmExpression, MutableList<VrmMorphBinding>>,
    ): List<String> {
        val meshToNodes = HashMap<Int, MutableList<Int>>()
        for (ni in 0 until nodes.length()) {
            val mIdx = nodes.optJSONObject(ni)?.optInt("mesh", -1) ?: -1
            if (mIdx >= 0) meshToNodes.getOrPut(mIdx) { mutableListOf() }.add(ni)
        }
        val allNames = mutableListOf<String>()
        for (mi in 0 until meshes.length()) {
            val targetNames = meshes.optJSONObject(mi)?.optJSONObject("extras")?.optJSONArray("targetNames") ?: continue
            val refNodes = meshToNodes[mi]
            for (ti in 0 until targetNames.length()) {
                val rawTarget = targetNames.optString(ti, "").trim()
                if (rawTarget.isNotEmpty()) allNames += rawTarget
                val expr = VrmExpression.fromPresetName(rawTarget) ?: continue
                if (out.containsKey(expr)) continue
                if (refNodes != null) {
                    val list = out.getOrPut(expr) { mutableListOf() }
                    refNodes.forEach { ni -> list += VrmMorphBinding(ni, ti, 1f) }
                }
            }
        }
        return allNames
    }

    private fun radialDirForRoot(
        rootIdx: Int,
        nodes: JSONArray,
        facesNegativeZ: Boolean,
    ): Pair<Float, Float> {
        val tr = nodes.optJSONObject(rootIdx)?.optJSONArray("translation") ?: return 0f to 0f
        if (tr.length() < 3) return 0f to 0f
        val x = tr.optDouble(0, 0.0).toFloat()
        val rawZ = tr.optDouble(2, 0.0).toFloat()
        // Controller frame faces +Z; VRM 0.x models face -Z, so flip Z (and X via 180° Y root).
        val rx = if (facesNegativeZ) -x else x
        val rz = if (facesNegativeZ) -rawZ else rawZ
        val len = kotlin.math.sqrt(rx * rx + rz * rz)
        return if (len > 0.01f) (rx / len) to (rz / len) else 0f to 0f
    }

    private fun parseVrm1SpringBones(
        springExt: JSONObject,
        nodes: JSONArray,
        facesNegativeZ: Boolean,
    ): List<VrmSpringChain> {
        val springs = springExt.optJSONArray("springs") ?: return emptyList()
        val result = ArrayList<VrmSpringChain>(springs.length())
        for (i in 0 until springs.length()) {
            val s = springs.optJSONObject(i) ?: continue
            val joints = s.optJSONArray("joints") ?: continue
            val nodesList = mutableListOf<Int>()
            var stiffness = 1.0f
            var gravity = 0.25f
            var drag = 0.40f
            var radius = 0.02f
            for (ji in 0 until joints.length()) {
                val j = joints.optJSONObject(ji) ?: continue
                val nodeIdx = j.optInt("node", -1)
                if (nodeIdx >= 0) nodesList += nodeIdx
                if (ji == 0) {
                    stiffness = j.optDouble("stiffness", 1.0).toFloat()
                    gravity = j.optDouble("gravityPower", 0.25).toFloat()
                    drag = j.optDouble("dragForce", 0.40).toFloat()
                    radius = j.optDouble("hitRadius", 0.02).toFloat()
                }
            }
            if (nodesList.size >= 2) {
                val chainName = s.optString("name", "spring_$i")
                val role = VrmSpringChain.inferRole(chainName)
                val (radX, radZ) = radialDirForRoot(nodesList.first(), nodes, facesNegativeZ)
                result += VrmSpringChain(
                    name = chainName,
                    jointNodeIndices = nodesList,
                    stiffness = stiffness.coerceIn(0.05f, 4.0f),
                    gravityPower = gravity.coerceIn(0f, 2.0f),
                    dragForce = drag.coerceIn(0.05f, 0.98f),
                    hitRadius = radius.coerceIn(0.005f, 0.2f),
                    role = role,
                    radialDirX = radX,
                    radialDirZ = radZ,
                )
            }
        }
        return result
    }

    /**
     * In VRM 0.x `secondaryAnimation.boneGroups`, `bones` lists ONLY the root node index of each
     * hair/skirt/accessory strand. Child joints live recursively in glTF `nodes[i].children`.
     * Expands each root strand cleanly so every segment (not just roots) receives SpringBone physics.
     */
    private fun parseVrm0SpringBones(
        vrm0: JSONObject,
        nodes: JSONArray,
        humanoidNodeIndices: Set<Int>,
        facesNegativeZ: Boolean,
    ): List<VrmSpringChain> {
        val groups = vrm0.optJSONObject("secondaryAnimation")?.optJSONArray("boneGroups") ?: return emptyList()
        val result = ArrayList<VrmSpringChain>(groups.length() * 2)
        val nodeCount = nodes.length()

        fun collectStrand(rootIdx: Int, visited: HashSet<Int>, outChain: MutableList<Int>) {
            var cur = rootIdx
            while (cur in 0 until nodeCount && visited.add(cur)) {
                outChain += cur
                val children = nodes.optJSONObject(cur)?.optJSONArray("children") ?: break
                if (children.length() == 0) break
                var nextMain = -1
                for (ci in 0 until children.length()) {
                    val childIdx = children.optInt(ci, -1)
                    if (childIdx in 0 until nodeCount && childIdx !in humanoidNodeIndices) {
                        if (nextMain < 0) nextMain = childIdx
                    }
                }
                cur = nextMain
            }
        }

        for (i in 0 until groups.length()) {
            val g = groups.optJSONObject(i) ?: continue
            val bones = g.optJSONArray("bones") ?: continue
            val groupName = g.optString("comment", "boneGroup_$i").ifBlank { "boneGroup_$i" }
            val stiffness = g.optDouble("stiffiness", g.optDouble("stiffness", 1.0)).toFloat().coerceIn(0.05f, 4.0f)
            val gravity = g.optDouble("gravityPower", 0.25).toFloat().coerceIn(0f, 2.0f)
            val drag = g.optDouble("dragForce", 0.40).toFloat().coerceIn(0.05f, 0.98f)
            val radius = g.optDouble("hitRadius", 0.02).toFloat().coerceIn(0.005f, 0.2f)

            val visited = HashSet<Int>()
            for (bi in 0 until bones.length()) {
                val rootIdx = bones.optInt(bi, -1)
                if (rootIdx !in 0 until nodeCount) continue
                val strandNodes = mutableListOf<Int>()
                collectStrand(rootIdx, visited, strandNodes)
                if (strandNodes.isNotEmpty()) {
                    val chainName = if (bones.length() > 1) "${groupName}_${bi}" else groupName
                    val role = VrmSpringChain.inferRole(chainName)
                    val (radX, radZ) = radialDirForRoot(rootIdx, nodes, facesNegativeZ)
                    result += VrmSpringChain(
                        name = chainName,
                        jointNodeIndices = strandNodes,
                        stiffness = stiffness,
                        gravityPower = gravity,
                        dragForce = drag,
                        hitRadius = radius,
                        role = role,
                        radialDirX = radX,
                        radialDirZ = radZ,
                    )
                }
            }
        }
        return result
    }

    private fun readFully(input: InputStream, dst: ByteArray, length: Int): Boolean {
        var offset = 0
        while (offset < length) {
            val read = input.read(dst, offset, length - offset)
            if (read <= 0) return false
            offset += read
        }
        return true
    }

    private fun invalid(reason: String): VrmModelMetadata = VrmModelMetadata(
        format = VrmModelFormat.Invalid,
        title = "",
        nodeNames = emptyList(),
        boneToNodeIndex = emptyMap(),
        expressionBindings = emptyMap(),
        springChains = emptyList(),
        validation = VrmValidationReport(
            isValid = false,
            format = VrmModelFormat.Invalid,
            missingRequiredBones = VrmBone.requiredBones,
            totalMappedBones = 0,
            fingerBoneCount = 0,
            mappedExpressionCount = 0,
            springChainCount = 0,
            errorMessage = reason,
        ),
    )
}
