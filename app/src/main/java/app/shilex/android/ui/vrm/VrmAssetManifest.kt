package app.shilex.android.ui.vrm

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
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
    val expectedSizeBytes: Long = -1L,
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
                    val sizeBytes = o.optLong("sizeBytes", -1L).let { if (it > 0L) it else -1L }
                    map[id] = VrmManifestEntry(
                        id = id,
                        name = o.optString("name", id),
                        category = o.optString("category", "Female"),
                        isPilot = o.optBoolean("isPilot", false),
                        assetPath = o.optString("assetPath", "avatars/$id.vrm"),
                        fallbackAssetPath = o.optString("fallbackAssetPath", "avatars/$id.glb"),
                        heightMeters = o.optDouble("heightMeters", 1.62).toFloat().coerceIn(1.2f, 2.2f),
                        expectedSizeBytes = sizeBytes,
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
 * Abstraction over Android [android.content.res.AssetManager] and app `filesDir` so the APK asset
 * discovery, streaming extraction, and validation pipeline is identically testable on JVM and device.
 */
interface VrmAssetAccess {
    val filesDir: File

    @Throws(IOException::class)
    fun openAsset(assetPath: String): InputStream

    fun assetLengthOrNull(assetPath: String): Long?
}

/** Standard Android implementation backed directly by `context.assets.open(...)` and `context.filesDir`. */
class AndroidVrmAssetAccess(context: Context) : VrmAssetAccess {
    private val appContext = context.applicationContext
    override val filesDir: File
        get() = appContext.filesDir

    override fun openAsset(assetPath: String): InputStream = appContext.assets.open(assetPath)

    override fun assetLengthOrNull(assetPath: String): Long? =
        runCatching { appContext.assets.openFd(assetPath).use { it.length } }.getOrNull()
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
            return readDirectBufferFromFile(onProgress)
        }

        fun readDirectBufferFromFile(
            onProgress: ((bytesRead: Long, totalBytes: Long) -> Unit)? = null,
        ): ByteBuffer {
            val file = File(filePath)
            if (!file.isFile) {
                throw FileNotFoundException("Extracted VRM file does not exist: ${file.absolutePath}")
            }
            val expected = if (byteSize > 0L) byteSize else file.length()
            return FileInputStream(file).use { input ->
                streamToDirectBuffer(input, expected, onProgress)
            }
        }
    }

    companion object {
        private fun streamToDirectBuffer(
            input: InputStream,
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
                    val remaining = len - total.toInt()
                    if (remaining <= 0) break
                    val read = input.read(scratch, 0, minOf(scratch.size, remaining))
                    if (read <= 0) break
                    direct.put(scratch, 0, read)
                    total += read
                    if (onProgress != null && (total - lastReport >= 1024 * 1024 || total >= knownLength)) {
                        lastReport = total
                        onProgress(total, knownLength)
                    }
                }
                if (total != knownLength) {
                    throw IOException("Incomplete VRM stream read: expected $knownLength bytes, read $total bytes")
                }
                direct.flip()
                onProgress?.invoke(total, knownLength)
                return direct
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

/**
 * Cached manifest + VRM/GLB asset loader using Android `AssetManager.open(...)` directly
 * (never treating APK `assets/` as a filesystem directory), extracting large VRM assets cleanly
 * into `context.filesDir/avatars/` with exact byte-size verification and atomic replacement.
 */
object VrmAssetRepository {
    private const val MANIFEST_PATH = "avatars/avatar_manifest.json"
    private const val AVATARS_DIR = "avatars"
    const val MINA_CHARACTER_ID = "f_cloud"
    const val MINA_ASSET_PATH = "avatars/f_cloud.vrm"
    const val MINA_EXPECTED_BYTES = 45_269_136L

    @Volatile private var cachedManifest: VrmAvatarManifest? = null
    private val availabilityCache = ConcurrentHashMap<String, Boolean>()
    private val characterLocks = ConcurrentHashMap<String, Any>()

    fun loadManifest(context: Context): VrmAvatarManifest =
        loadManifestWithAccess(AndroidVrmAssetAccess(context))

    fun loadManifestWithAccess(access: VrmAssetAccess): VrmAvatarManifest {
        cachedManifest?.let { return it }
        val loaded = try {
            access.openAsset(MANIFEST_PATH).bufferedReader().use {
                VrmAvatarManifest.parseJson(it.readText())
            }
        } catch (t: Throwable) {
            VrmDiagnosticLog.error("Failed opening $MANIFEST_PATH via AssetManager.open", t)
            null
        }
        if (loaded != null && loaded.entries.isNotEmpty()) {
            VrmDiagnosticLog.info("Loaded avatar manifest (${loaded.entries.size} entries, pilot=${loaded.pilotCharacterId})")
            cachedManifest = loaded
            return loaded
        }
        // Fallback pilot entry so f_cloud still resolves to AssetManager("avatars/f_cloud.vrm") even if JSON fails.
        return VrmAvatarManifest(
            schemaVersion = 1,
            pilotCharacterId = MINA_CHARACTER_ID,
            entries = mapOf(
                MINA_CHARACTER_ID to VrmManifestEntry(
                    id = MINA_CHARACTER_ID,
                    name = "Mina",
                    category = "Female",
                    isPilot = true,
                    assetPath = MINA_ASSET_PATH,
                    fallbackAssetPath = "avatars/f_cloud.glb",
                    heightMeters = 1.64f,
                    expectedSizeBytes = MINA_EXPECTED_BYTES,
                ),
            ),
        )
    }

    /** Fast check used by compact lists/badges (probes `filesDir` cache + `AssetManager.open`). */
    fun hasReal3DModel(context: Context, characterId: String): Boolean =
        hasReal3DModelWithAccess(AndroidVrmAssetAccess(context), characterId)

    fun hasReal3DModelWithAccess(access: VrmAssetAccess, characterId: String): Boolean {
        availabilityCache[characterId]?.let { return it }
        val manifest = loadManifestWithAccess(access)
        val entry = manifest.entryFor(characterId)
        val primary = entry?.assetPath ?: "avatars/$characterId.vrm"
        val secondary = entry?.fallbackAssetPath ?: "avatars/$characterId.glb"
        val expectedBytes = resolveExpectedBytes(characterId, entry)

        val sideloadDir = File(access.filesDir, AVATARS_DIR)
        val foundCached = listOf("$characterId.vrm", "$characterId.glb").any { name ->
            val f = File(sideloadDir, name)
            f.isFile && f.length() > 20L && (expectedBytes <= 0L || name.endsWith(".glb") || f.length() == expectedBytes)
        }
        val foundBundled = if (foundCached) {
            true
        } else {
            listOf(primary, secondary).any { path -> bundledAssetCanOpen(access, path) }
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
     * Resolves, extracts (when bundled in APK assets), and validates a character's 3D VRM/GLB asset.
     * Should always be invoked from a background IO dispatcher.
     */
    fun loadAndValidate(context: Context, characterId: String): VrmAssetResolution =
        loadAndValidateWithAccess(AndroidVrmAssetAccess(context), characterId)

    fun loadAndValidateWithAccess(access: VrmAssetAccess, characterId: String): VrmAssetResolution {
        val lock = characterLocks.getOrPut(characterId) { Any() }
        synchronized(lock) {
            val manifest = loadManifestWithAccess(access)
            val entry = manifest.entryFor(characterId)
            val height = entry?.heightMeters ?: if (characterId == MINA_CHARACTER_ID) 1.64f else 1.62f
            val primary = entry?.assetPath ?: if (characterId == MINA_CHARACTER_ID) MINA_ASSET_PATH else "avatars/$characterId.vrm"
            val secondary = entry?.fallbackAssetPath ?: "avatars/$characterId.glb"
            val expectedBytes = resolveExpectedBytes(characterId, entry)

            val avatarsDir = File(access.filesDir, AVATARS_DIR)
            val candidates = listOf(primary, secondary).distinct()

            // 1. Check already-extracted / cached physical file in context.filesDir/avatars/.
            val primaryExt = primary.substringAfterLast('.', "vrm")
            val primaryCacheFile = File(avatarsDir, "$characterId.$primaryExt")
            val secondaryCacheFile = File(avatarsDir, "$characterId.glb")

            for (cachedFile in listOf(primaryCacheFile, secondaryCacheFile).distinctBy { it.name }) {
                if (!cachedFile.isFile) continue
                val actualLen = cachedFile.length()
                val enforcesExactSize = expectedBytes > 0L && cachedFile.name == primaryCacheFile.name
                if (enforcesExactSize && actualLen != expectedBytes) {
                    VrmDiagnosticLog.warn(
                        "Cached VRM size mismatch for $characterId at ${cachedFile.absolutePath}: " +
                            "found=$actualLen bytes, expected=$expectedBytes bytes. Re-extracting from APK assets if available.",
                    )
                    continue
                }
                if (actualLen <= 20L) {
                    VrmDiagnosticLog.warn("Cached file too small ($actualLen bytes) at ${cachedFile.absolutePath}")
                    continue
                }

                val meta = try {
                    FileInputStream(cachedFile).use { GlbVrmParser.parseAndValidate(it, actualLen) }
                } catch (t: Throwable) {
                    VrmDiagnosticLog.error("Failed parsing cached VRM ${cachedFile.absolutePath}", t)
                    null
                }
                if (meta != null && meta.validation.isValid) {
                    VrmDiagnosticLog.info(
                        "Asset cache hit for $characterId: ${cachedFile.absolutePath} ($actualLen bytes, ${meta.format})",
                    )
                    return buildResolution(
                        characterId = characterId,
                        sourceLabel = cachedFile.absolutePath,
                        source = VrmAssetSource.SideloadedFile(cachedFile.absolutePath, actualLen),
                        meta = meta,
                        heightMeters = height,
                    )
                }

                // Cached file was corrupted. If no bundled asset exists to overwrite it, fail cleanly as InvalidAsset.
                val hasBundledReplacement = candidates.any { bundledAssetCanOpen(access, it) }
                if (!hasBundledReplacement && meta != null) {
                    return buildResolution(
                        characterId = characterId,
                        sourceLabel = cachedFile.absolutePath,
                        source = VrmAssetSource.SideloadedFile(cachedFile.absolutePath, actualLen),
                        meta = meta,
                        heightMeters = height,
                    )
                }
                VrmDiagnosticLog.warn(
                    "Cached VRM ${cachedFile.absolutePath} failed validation (${meta?.validation?.errorMessage ?: "IO error"}); refreshing from APK assets.",
                )
            }

            // 2. Discover bundled APK asset using AssetManager.open(...) directly and extract atomically to filesDir.
            var lastInvalidReason: String? = null
            var lastInvalidSource: String? = null
            val attemptNotes = mutableListOf<String>()

            for (assetPath in candidates) {
                val fdLen = access.assetLengthOrNull(assetPath)
                val targetBytes = when {
                    expectedBytes > 0L && assetPath == primary -> expectedBytes
                    fdLen != null && fdLen > 0L -> fdLen
                    else -> -1L
                }

                val openedStream = try {
                    access.openAsset(assetPath)
                } catch (fnf: FileNotFoundException) {
                    attemptNotes += "AssetManager.open('$assetPath') -> not bundled (${fnf.message})"
                    null
                } catch (t: Throwable) {
                    val msg = "AssetManager.open('$assetPath') failed: ${t.javaClass.simpleName}: ${t.message}"
                    VrmDiagnosticLog.error(msg, t)
                    attemptNotes += msg
                    null
                } ?: continue

                VrmDiagnosticLog.info(
                    "Discovered bundled APK asset '$assetPath' via AssetManager.open (declared=${fdLen ?: -1} bytes, expected=$targetBytes bytes)",
                )

                val fileName = "$characterId.${assetPath.substringAfterLast('.', "vrm")}"
                val destFile = File(avatarsDir, fileName)
                val extraction = extractAtomicallyAndValidate(
                    assetPath = assetPath,
                    input = openedStream,
                    destFile = destFile,
                    expectedBytes = targetBytes,
                )

                when (extraction) {
                    is ExtractionResult.Success -> {
                        return buildResolution(
                            characterId = characterId,
                            sourceLabel = destFile.absolutePath,
                            source = VrmAssetSource.SideloadedFile(destFile.absolutePath, extraction.byteCount),
                            meta = extraction.metadata,
                            heightMeters = height,
                        )
                    }
                    is ExtractionResult.InvalidModel -> {
                        lastInvalidReason = extraction.reason
                        lastInvalidSource = "assets/$assetPath"
                        VrmDiagnosticLog.error("Bundled asset 'assets/$assetPath' failed verification: ${extraction.reason}")
                    }
                    is ExtractionResult.StorageWriteFailed -> {
                        VrmDiagnosticLog.warn(
                            "Could not extract '$assetPath' to ${destFile.absolutePath} (${extraction.reason}); falling back to direct AssetManager streaming.",
                        )
                        val directMeta = runCatching {
                            access.openAsset(assetPath).use { GlbVrmParser.parseAndValidate(it, targetBytes) }
                        }.getOrNull()
                        if (directMeta != null) {
                            return buildResolution(
                                characterId = characterId,
                                sourceLabel = "assets/$assetPath",
                                source = VrmAssetSource.BundledAsset(assetPath, targetBytes),
                                meta = directMeta,
                                heightMeters = height,
                            )
                        }
                        lastInvalidReason = extraction.reason
                        lastInvalidSource = "assets/$assetPath"
                    }
                }
            }

            availabilityCache[characterId] = false
            if (lastInvalidReason != null && lastInvalidSource != null) {
                return VrmAssetResolution.InvalidAsset(characterId, lastInvalidSource, lastInvalidReason)
            }

            val expectedPaths = listOf(primaryCacheFile.absolutePath) + candidates.map { "assets/$it" }
            VrmDiagnosticLog.error(
                "VRM asset missing for $characterId. Attempts: ${attemptNotes.joinToString(" | ")}",
            )
            return VrmAssetResolution.MissingAsset(characterId, expectedPaths)
        }
    }

    private sealed class ExtractionResult {
        data class Success(val byteCount: Long, val metadata: VrmModelMetadata) : ExtractionResult()
        data class InvalidModel(val reason: String) : ExtractionResult()
        data class StorageWriteFailed(val reason: String) : ExtractionResult()
    }

    private fun extractAtomicallyAndValidate(
        assetPath: String,
        input: InputStream,
        destFile: File,
        expectedBytes: Long,
    ): ExtractionResult {
        val parent = destFile.parentFile
        if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.isDirectory) {
            runCatching { input.close() }
            return ExtractionResult.StorageWriteFailed("Unable to create cache directory ${parent.absolutePath}")
        }
        val tmpFile = File(parent, "${destFile.name}.tmp.${System.nanoTime()}")
        var copiedBytes = 0L
        try {
            input.use { src ->
                FileOutputStream(tmpFile).use { out ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        val read = src.read(buffer)
                        if (read <= 0) break
                        out.write(buffer, 0, read)
                        copiedBytes += read
                    }
                    out.fd.sync()
                }
            }
        } catch (t: Throwable) {
            tmpFile.delete()
            return ExtractionResult.StorageWriteFailed("Stream copy failed after $copiedBytes bytes: ${t.message}")
        }

        val actualLen = tmpFile.length()
        if (actualLen != copiedBytes || actualLen <= 20L) {
            tmpFile.delete()
            return ExtractionResult.InvalidModel("Extracted file truncated: copied=$copiedBytes, onDisk=$actualLen")
        }
        if (expectedBytes > 0L && actualLen != expectedBytes) {
            tmpFile.delete()
            return ExtractionResult.InvalidModel(
                "Extracted VRM byte-size mismatch for $assetPath: got $actualLen bytes, expected $expectedBytes bytes",
            )
        }

        val meta = try {
            FileInputStream(tmpFile).use { GlbVrmParser.parseAndValidate(it, actualLen) }
        } catch (t: Throwable) {
            tmpFile.delete()
            return ExtractionResult.InvalidModel("Extracted VRM parse failed: ${t.message}")
        }
        if (!meta.validation.isValid) {
            tmpFile.delete()
            return ExtractionResult.InvalidModel(meta.validation.errorMessage ?: "Extracted VRM failed humanoid validation")
        }

        val moved = try {
            Files.move(
                tmpFile.toPath(),
                destFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
            true
        } catch (_: Throwable) {
            if (destFile.exists()) destFile.delete()
            tmpFile.renameTo(destFile)
        }

        if (!moved || !destFile.isFile || destFile.length() != actualLen) {
            tmpFile.delete()
            return ExtractionResult.StorageWriteFailed("Atomic replace into ${destFile.absolutePath} failed")
        }

        VrmDiagnosticLog.info(
            "Extracted & verified '$assetPath' -> ${destFile.absolutePath} ($actualLen bytes, ${meta.format}, bones=${meta.validation.totalMappedBones}, fingers=${meta.validation.fingerBoneCount}, exprs=${meta.validation.mappedExpressionCount}, springs=${meta.springChains.size})",
        )
        return ExtractionResult.Success(byteCount = actualLen, metadata = meta)
    }

    private fun resolveExpectedBytes(characterId: String, entry: VrmManifestEntry?): Long =
        entry?.expectedSizeBytes?.takeIf { it > 0L }
            ?: if (characterId == MINA_CHARACTER_ID) MINA_EXPECTED_BYTES else -1L

    private fun bundledAssetCanOpen(access: VrmAssetAccess, assetPath: String): Boolean {
        return try {
            access.openAsset(assetPath).use { true }
        } catch (_: Throwable) {
            false
        }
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
                .format(Locale.US, sizeMb),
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
}
