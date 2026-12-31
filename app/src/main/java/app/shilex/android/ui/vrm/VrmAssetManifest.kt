package app.shilex.android.ui.vrm

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap

/** Single character entry inside `assets/avatars/avatar_manifest.json`. */
data class VrmManifestEntry(
    val id: String,
    val name: String,
    val category: String,
    val isPilot: Boolean,
    val assetPath: String,
    val fallbackAssetPath: String,
    val heightMeters: Float,
)

/** Parsed manifest covering Mina (`f_cloud`) pilot and all remaining 11 characters. */
data class VrmAvatarManifest(
    val schemaVersion: Int,
    val pilotCharacterId: String,
    val entries: Map<String, VrmManifestEntry>,
) {
    fun entryFor(characterId: String): VrmManifestEntry? = entries[characterId]

    companion object {
        fun parseJson(jsonText: String): VrmAvatarManifest {
            val root = JSONObject(jsonText)
            val arr = root.optJSONArray("characters")
            val map = LinkedHashMap<String, VrmManifestEntry>()
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id", "").trim()
                    if (id.isEmpty()) continue
                    map[id] = VrmManifestEntry(
                        id = id,
                        name = o.optString("name", id),
                        category = o.optString("category", "Female"),
                        isPilot = o.optBoolean("isPilot", false),
                        assetPath = o.optString("assetPath", "avatars/$id.vrm"),
                        fallbackAssetPath = o.optString("fallbackAssetPath", "avatars/$id.glb"),
                        heightMeters = o.optDouble("heightMeters", 1.62).toFloat().coerceIn(1.2f, 2.2f),
                    )
                }
            }
            return VrmAvatarManifest(
                schemaVersion = root.optInt("schemaVersion", 1),
                pilotCharacterId = root.optString("pilotCharacterId", "f_cloud"),
                entries = map,
            )
        }
    }
}

/**
 * Lazy byte-source reference so 40+ MB VRM models are NEVER pinned as `ByteArray`s inside
 * long-lived Compose state; native direct [ByteBuffer]s are streamed on demand for Filament.
 */
sealed class VrmAssetSource {
    abstract val byteSize: Long
    abstract fun readDirectBuffer(
        context: Context,
        onProgress: ((bytesRead: Long, totalBytes: Long) -> Unit)? = null,
    ): ByteBuffer

    data class BundledAsset(val assetPath: String, override val byteSize: Long) : VrmAssetSource() {
        override fun readDirectBuffer(
            context: Context,
            onProgress: ((bytesRead: Long, totalBytes: Long) -> Unit)?,
        ): ByteBuffer {
            val declaredLen = if (byteSize > 0L) byteSize else runCatching {
                context.assets.openFd(assetPath).use { it.length }
            }.getOrDefault(-1L)
            return context.assets.open(assetPath).use { input ->
                streamToDirectBuffer(input, declaredLen, onProgress)
            }
        }
    }

    data class SideloadedFile(val filePath: String, override val byteSize: Long) : VrmAssetSource() {
        override fun readDirectBuffer(
            context: Context,
            onProgress: ((bytesRead: Long, totalBytes: Long) -> Unit)?,
        ): ByteBuffer {
            val file = File(filePath)
            return FileInputStream(file).use { input ->
                streamToDirectBuffer(input, file.length(), onProgress)
            }
        }
    }

    companion object {
        private fun streamToDirectBuffer(
            input: java.io.InputStream,
            knownLength: Long,
            onProgress: ((bytesRead: Long, totalBytes: Long) -> Unit)?,
        ): ByteBuffer {
            if (knownLength in 1L..Int.MAX_VALUE.toLong()) {
                val len = knownLength.toInt()
                val direct = ByteBuffer.allocateDirect(len)
                val scratch = ByteArray(128 * 1024)
                var total = 0L
                var lastReport = 0L
                while (true) {
                    val read = input.read(scratch)
                    if (read <= 0) break
                    direct.put(scratch, 0, read)
                    total += read
                    if (onProgress != null && (total - lastReport >= 1024 * 1024 || total >= knownLength)) {
                        lastReport = total
                        onProgress(total, knownLength)
                    }
                }
                direct.flip()
                if (total > 0L) {
                    onProgress?.invoke(total, knownLength)
                    return direct
                }
            }
            val bytes = input.readBytes()
            onProgress?.invoke(bytes.size.toLong(), bytes.size.toLong())
            return ByteBuffer.allocateDirect(bytes.size).apply {
                put(bytes)
                rewind()
            }
        }
    }
}

/** Sealed resolution state returned to UI & telemetry so missing assets fall back honestly. */
sealed class VrmAssetResolution {
    data class Available(
        val characterId: String,
        val sourceLabel: String,
        val source: VrmAssetSource,
        val metadata: VrmModelMetadata,
        val heightMeters: Float,
    ) : VrmAssetResolution()

    data class MissingAsset(val characterId: String, val expectedPaths: List<String>) : VrmAssetResolution()

    data class InvalidAsset(val characterId: String, val sourceLabel: String, val reason: String) : VrmAssetResolution()
}

/** Lightweight cached manifest + VRM/GLB asset loader supporting bundled assets AND runtime sideloading. */
object VrmAssetRepository {
    private const val MANIFEST_PATH = "avatars/avatar_manifest.json"
    private const val SIDELOAD_DIR = "avatars"

    @Volatile private var cachedManifest: VrmAvatarManifest? = null
    private val availabilityCache = ConcurrentHashMap<String, Boolean>()

    fun loadManifest(context: Context): VrmAvatarManifest {
        cachedManifest?.let { return it }
        val loaded = try {
            context.assets.open(MANIFEST_PATH).bufferedReader().use {
                VrmAvatarManifest.parseJson(it.readText())
            }
        } catch (_: Exception) {
            VrmAvatarManifest(schemaVersion = 1, pilotCharacterId = "f_cloud", entries = emptyMap())
        }
        cachedManifest = loaded
        return loaded
    }

    /** Fast non-allocating check used by compact lists/badges (never loads whole mesh bytes twice). */
    fun hasReal3DModel(context: Context, characterId: String): Boolean {
        availabilityCache[characterId]?.let { return it }
        val manifest = loadManifest(context)
        val entry = manifest.entryFor(characterId)
        val primary = entry?.assetPath ?: "avatars/$characterId.vrm"
        val secondary = entry?.fallbackAssetPath ?: "avatars/$characterId.glb"

        val foundSideload = listOf("$characterId.vrm", "$characterId.glb").any { name ->
            val f = File(File(context.filesDir, SIDELOAD_DIR), name)
            f.isFile && f.length() > 20L
        }
        val foundBundled = if (foundSideload) {
            true
        } else {
            listOf(primary, secondary).any { path -> assetExists(context, path) }
        }
        availabilityCache[characterId] = foundBundled
        return foundBundled
    }

    fun invalidateCache(characterId: String? = null) {
        if (characterId == null) {
            availabilityCache.clear()
            cachedManifest = null
        } else {
            availabilityCache.remove(characterId)
        }
    }

    /**
     * Streams ONLY the GLB header + JSON metadata chunk on a background dispatcher for validation
     * (never pins 40+ MB mesh/texture arrays in JVM heap).
     */
    fun loadAndValidate(context: Context, characterId: String): VrmAssetResolution {
        val manifest = loadManifest(context)
        val entry = manifest.entryFor(characterId)
        val height = entry?.heightMeters ?: 1.62f
        val primary = entry?.assetPath ?: "avatars/$characterId.vrm"
        val secondary = entry?.fallbackAssetPath ?: "avatars/$characterId.glb"
        val expected = listOf("filesDir/avatars/$characterId.vrm", "assets/$primary", "assets/$secondary")

        // 1. Prefer runtime-sideloaded model so Mina (or any character) can be swapped without rebuild.
        val sideloadDir = File(context.filesDir, SIDELOAD_DIR)
        for (fileName in listOf("$characterId.vrm", "$characterId.glb")) {
            val f = File(sideloadDir, fileName)
            if (f.isFile && f.length() > 20L) {
                val len = f.length()
                val meta = FileInputStream(f).use { GlbVrmParser.parseAndValidate(it, len) }
                return buildResolution(
                    characterId = characterId,
                    sourceLabel = f.absolutePath,
                    source = VrmAssetSource.SideloadedFile(f.absolutePath, len),
                    meta = meta,
                    heightMeters = height,
                )
            }
        }

        // 2. Fallback to bundled APK assets.
        for (path in listOf(primary, secondary)) {
            if (!assetExists(context, path)) continue
            val fdLen = runCatching { context.assets.openFd(path).use { it.length } }.getOrDefault(-1L)
            val meta = runCatching {
                context.assets.open(path).use { GlbVrmParser.parseAndValidate(it, fdLen) }
            }.getOrNull() ?: continue
            return buildResolution(
                characterId = characterId,
                sourceLabel = "assets/$path",
                source = VrmAssetSource.BundledAsset(path, fdLen),
                meta = meta,
                heightMeters = height,
            )
        }

        availabilityCache[characterId] = false
        return VrmAssetResolution.MissingAsset(characterId, expected)
    }

    private fun buildResolution(
        characterId: String,
        sourceLabel: String,
        source: VrmAssetSource,
        meta: VrmModelMetadata,
        heightMeters: Float,
    ): VrmAssetResolution {
        if (!meta.validation.isValid) {
            availabilityCache[characterId] = false
            val reason = meta.validation.errorMessage ?: "Invalid VRM/GLB humanoid rig"
            VrmDiagnosticLog.error("VRM validation failed for $characterId ($sourceLabel): $reason")
            return VrmAssetResolution.InvalidAsset(
                characterId = characterId,
                sourceLabel = sourceLabel,
                reason = reason,
            )
        }
        val sizeMb = source.byteSize / (1024f * 1024f)
        VrmDiagnosticLog.info(
            "Validated $characterId ($sourceLabel, %.2f MB, ${meta.format}, bones=${meta.validation.totalMappedBones}, fingers=${meta.validation.fingerBoneCount}, exprs=${meta.validation.mappedExpressionCount}, springs=${meta.springChains.size})"
                .format(java.util.Locale.US, sizeMb),
        )
        availabilityCache[characterId] = true
        return VrmAssetResolution.Available(
            characterId = characterId,
            sourceLabel = sourceLabel,
            source = source,
            metadata = meta,
            heightMeters = heightMeters,
        )
    }

    private fun assetExists(context: Context, path: String): Boolean {
        val dir = path.substringBeforeLast('/', "")
        val name = path.substringAfterLast('/')
        return try {
            context.assets.list(dir)?.contains(name) == true
        } catch (_: Exception) {
            false
        }
    }
}
