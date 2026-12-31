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
import java.nio.ByteOrder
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
                    // APK AssetManager paths must be relative to assets/ (never prefixed with "assets/").
                    val rawAssetPath = o.optString("assetPath", "avatars/$id.vrm").trim().removePrefix("assets/")
                    val rawFallbackPath = o.optString("fallbackAssetPath", "avatars/$id.glb").trim().removePrefix("assets/")
                    map[id] = VrmManifestEntry(
                        id = id,
                        name = o.optString("name", id),
                        category = o.optString("category", "Female"),
                        isPilot = o.optBoolean("isPilot", false),
                        assetPath = rawAssetPath.ifEmpty { "avatars/$id.vrm" },
                        fallbackAssetPath = rawFallbackPath.ifEmpty { "avatars/$id.glb" },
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

    /** Strictly for diagnostic error reporting; never used to gate `openAsset`. */
    fun listAssets(dir: String): List<String> = emptyList()
}

/** Standard Android implementation backed strictly by `applicationContext.assets.open(...)` and `applicationContext.filesDir`. */
class AndroidVrmAssetAccess(context: Context) : VrmAssetAccess {
    private val appContext = context.applicationContext
    override val filesDir: File
        get() = appContext.filesDir

    override fun openAsset(assetPath: String): InputStream {
        val clean = assetPath.removePrefix("assets/")
        return appContext.assets.open(clean)
    }

    override fun assetLengthOrNull(assetPath: String): Long? {
        val clean = assetPath.removePrefix("assets/")
        return runCatching { appContext.assets.openFd(clean).use { it.length } }.getOrNull()
    }

    override fun listAssets(dir: String): List<String> {
        val clean = dir.removePrefix("assets/").trim('/')
        return runCatching { appContext.assets.list(clean)?.toList().orEmpty() }.getOrDefault(emptyList())
    }
}

/** Preflight checks enforced immediately before Filament receives any file or native buffer. */
object VrmAssetPreflight {
    private const val GLB_MAGIC = 0x46546C67 // "glTF" little-endian
    private const val GLB_VERSION_2 = 2

    fun verifyReadableFile(file: File, expectedByteSize: Long): Long {
        if (".tmp" in file.name) {
            throw IllegalStateException("[FILE_PREFLIGHT] Refusing temporary file: ${file.absolutePath}")
        }
        val exists = file.exists()
        val isFile = file.isFile
        val canRead = file.canRead()
        val len = if (exists && isFile) file.length() else -1L
        if (!exists || !isFile || !canRead) {
            throw IllegalStateException(
                "[FILE_PREFLIGHT] File inaccessible: ${file.absolutePath} (exists=$exists, isFile=$isFile, canRead=$canRead, len=$len)",
            )
        }
        if (len <= 20L || (expectedByteSize > 0L && len != expectedByteSize)) {
            throw IllegalStateException(
                "[SIZE_VERIFICATION] File size mismatch at ${file.absolutePath}: actual=$len bytes, expected=$expectedByteSize bytes",
            )
        }
        val hdr = ByteArray(12)
        val n = FileInputStream(file).use { it.read(hdr) }
        if (n < 12) {
            throw IllegalStateException("[HEADER_CHECK] Short header read ($n bytes) at ${file.absolutePath}")
        }
        val bb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
        val magic = bb.int
        val version = bb.int
        val declaredLen = bb.int
        if (magic != GLB_MAGIC || version != GLB_VERSION_2 || declaredLen < 20 || declaredLen.toLong() > len) {
            throw IllegalStateException(
                "[HEADER_CHECK] Invalid GLB/VRM header at ${file.absolutePath}: magic=0x${magic.toString(16)}, ver=$version, declared=$declaredLen, fileLen=$len",
            )
        }
        return len
    }

    fun verifyDirectGlbBuffer(buffer: ByteBuffer, expectedByteSize: Long): ByteBuffer {
        if (!buffer.isDirect) {
            throw IllegalStateException("[BUFFER_CHECK] GLB/VRM buffer must be native direct ByteBuffer")
        }
        buffer.rewind()
        val cap = buffer.remaining()
        if (cap < 20 || (expectedByteSize > 0L && cap.toLong() != expectedByteSize)) {
            throw IllegalStateException(
                "[BUFFER_CHECK] Direct buffer size mismatch: pos=${buffer.position()}, limit=${buffer.limit()}, cap=${buffer.capacity()}, remaining=$cap, expected=$expectedByteSize",
            )
        }
        val magic = buffer.order(ByteOrder.LITTLE_ENDIAN).getInt(0)
        val version = buffer.order(ByteOrder.LITTLE_ENDIAN).getInt(4)
        if (magic != GLB_MAGIC || version != GLB_VERSION_2) {
            throw IllegalStateException(
                "[BUFFER_CHECK] Direct buffer corrupt header: magic=0x${magic.toString(16)}, version=$version",
            )
        }
        buffer.rewind()
        return buffer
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
        shouldCancel: () -> Boolean = { false },
        onProgress: ((bytesRead: Long, totalBytes: Long) -> Unit)? = null,
    ): ByteBuffer

    data class BundledAsset(val assetPath: String, override val byteSize: Long) : VrmAssetSource() {
        override fun readDirectBuffer(
            context: Context,
            shouldCancel: () -> Boolean,
            onProgress: ((bytesRead: Long, totalBytes: Long) -> Unit)?,
        ): ByteBuffer {
            val appCtx = context.applicationContext
            val cleanPath = assetPath.removePrefix("assets/")
            val declaredLen = if (byteSize > 0L) byteSize else runCatching {
                appCtx.assets.openFd(cleanPath).use { it.length }
            }.getOrDefault(-1L)
            val direct = appCtx.assets.open(cleanPath).use { input ->
                streamToDirectBuffer(input, declaredLen, shouldCancel, onProgress)
            }
            return VrmAssetPreflight.verifyDirectGlbBuffer(direct, declaredLen)
        }
    }

    data class SideloadedFile(val filePath: String, override val byteSize: Long) : VrmAssetSource() {
        override fun readDirectBuffer(
            context: Context,
            shouldCancel: () -> Boolean,
            onProgress: ((bytesRead: Long, totalBytes: Long) -> Unit)?,
        ): ByteBuffer {
            return readDirectBufferFromFile(shouldCancel, onProgress)
        }

        fun readDirectBufferFromFile(
            shouldCancel: () -> Boolean = { false },
            onProgress: ((bytesRead: Long, totalBytes: Long) -> Unit)? = null,
        ): ByteBuffer {
            val file = File(filePath)
            val verifiedLen = VrmAssetPreflight.verifyReadableFile(file, byteSize)
            val direct = FileInputStream(file).use { input ->
                streamToDirectBuffer(input, verifiedLen, shouldCancel, onProgress)
            }
            return VrmAssetPreflight.verifyDirectGlbBuffer(direct, verifiedLen)
        }
    }

    companion object {
        fun streamToDirectBuffer(
            input: InputStream,
            knownLength: Long,
            shouldCancel: () -> Boolean = { false },
            onProgress: ((bytesRead: Long, totalBytes: Long) -> Unit)? = null,
        ): ByteBuffer {
            if (knownLength in 1L..Int.MAX_VALUE.toLong()) {
                val len = knownLength.toInt()
                val direct = ByteBuffer.allocateDirect(len)
                val scratch = ByteArray(128 * 1024)
                var total = 0L
                var lastReport = 0L
                while (true) {
                    if (shouldCancel()) {
                        throw java.util.concurrent.CancellationException("VRM stream read cancelled after $total/$knownLength bytes")
                    }
                    val remaining = len - total.toInt()
                    if (remaining <= 0) break
                    val read = input.read(scratch, 0, minOf(scratch.size, remaining))
                    if (read < 0) break
                    if (read == 0) continue
                    direct.put(scratch, 0, read)
                    total += read
                    if (onProgress != null && (total - lastReport >= 512 * 1024 || total >= knownLength)) {
                        lastReport = total
                        onProgress(total, knownLength)
                    }
                }
                if (total != knownLength) {
                    throw IOException("[BUFFER_READ] Incomplete VRM stream read: expected $knownLength bytes, read $total bytes")
                }
                direct.flip()
                if (direct.position() != 0 || direct.limit() != len || direct.remaining() != len) {
                    throw IllegalStateException(
                        "[BUFFER_READ] Direct buffer bounds invalid after flip: pos=${direct.position()}, limit=${direct.limit()}, expected=$len",
                    )
                }
                onProgress?.invoke(total, knownLength)
                return direct
            }
            val scratch = ByteArray(128 * 1024)
            val baos = java.io.ByteArrayOutputStream()
            var total = 0L
            while (true) {
                if (shouldCancel()) {
                    throw java.util.concurrent.CancellationException("VRM un-sized stream read cancelled after $total bytes")
                }
                val read = input.read(scratch)
                if (read < 0) break
                if (read == 0) continue
                baos.write(scratch, 0, read)
                total += read
                onProgress?.invoke(total, total)
            }
            val bytes = baos.toByteArray()
            onProgress?.invoke(bytes.size.toLong(), bytes.size.toLong())
            return ByteBuffer.allocateDirect(bytes.size).apply {
                put(bytes)
                flip()
            }
        }
    }
}

/** Sealed resolution state returned to UI & telemetry so missing/corrupted assets report exact stage & cause. */
sealed class VrmAssetResolution {
    data class Available(
        val characterId: String,
        val sourceLabel: String,
        val source: VrmAssetSource,
        val metadata: VrmModelMetadata,
        val heightMeters: Float,
    ) : VrmAssetResolution()

    data class MissingAsset(
        val characterId: String,
        val expectedPaths: List<String>,
        val failedStage: String = "ASSET_MANAGER_OPEN",
        val diagnosticDetail: String? = null,
    ) : VrmAssetResolution()

    data class InvalidAsset(
        val characterId: String,
        val sourceLabel: String,
        val reason: String,
        val failedStage: String = "VRM_VALIDATION",
    ) : VrmAssetResolution()
}

/**
 * Cached manifest + VRM/GLB asset loader using Android `AssetManager.open("avatars/<id>.vrm")` directly
 * (never treating APK `assets/` as a filesystem directory), extracting large VRM assets cleanly
 * into `context.applicationContext.filesDir/avatars/` with exact byte-size & header verification and
 * atomic replacement.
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
            VrmDiagnosticLog.error("Stage=MANIFEST_LOAD: failed opening '$MANIFEST_PATH' via AssetManager.open", t)
            null
        }
        if (loaded != null && loaded.entries.isNotEmpty()) {
            VrmDiagnosticLog.info("Stage=MANIFEST_LOAD: loaded ${loaded.entries.size} entries (pilot=${loaded.pilotCharacterId})")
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
        val primary = (entry?.assetPath ?: "avatars/$characterId.vrm").removePrefix("assets/")
        val secondary = (entry?.fallbackAssetPath ?: "avatars/$characterId.glb").removePrefix("assets/")
        val expectedBytes = resolveExpectedBytes(characterId, entry)

        val sideloadDir = File(access.filesDir, AVATARS_DIR)
        val foundCached = listOf("$characterId.vrm", "$characterId.glb").any { name ->
            val f = File(sideloadDir, name)
            f.isFile && f.canRead() && f.length() > 20L && (expectedBytes <= 0L || name.endsWith(".glb") || f.length() == expectedBytes)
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
     * Resolves, extracts (when bundled in APK assets via `AssetManager.open("avatars/<id>.vrm")`),
     * verifies readability + byte size + VRM header/rig, and returns the ready-to-render asset source.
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
            val primary = (entry?.assetPath ?: if (characterId == MINA_CHARACTER_ID) MINA_ASSET_PATH else "avatars/$characterId.vrm")
                .removePrefix("assets/")
            val secondary = (entry?.fallbackAssetPath ?: "avatars/$characterId.glb")
                .removePrefix("assets/")
            val expectedBytes = resolveExpectedBytes(characterId, entry)

            val avatarsDir = File(access.filesDir, AVATARS_DIR)
            val candidates = listOf(primary, secondary).distinct()

            var lastInvalidStage: String? = null
            var lastInvalidReason: String? = null
            var lastInvalidSource: String? = null

            // 1. Check already-extracted / verified physical file in context.filesDir/avatars/.
            val primaryExt = primary.substringAfterLast('.', "vrm")
            val primaryCacheFile = File(avatarsDir, "$characterId.$primaryExt")
            val secondaryCacheFile = File(avatarsDir, "$characterId.glb")

            for (cachedFile in listOf(primaryCacheFile, secondaryCacheFile).distinctBy { it.name }) {
                if (!cachedFile.exists()) continue
                val actualLen = if (cachedFile.isFile) cachedFile.length() else -1L
                val enforcesExactSize = expectedBytes > 0L && cachedFile.name == primaryCacheFile.name
                val expectedForCheck = if (enforcesExactSize) expectedBytes else -1L

                val preflightOk = runCatching {
                    VrmAssetPreflight.verifyReadableFile(cachedFile, expectedForCheck)
                }
                if (preflightOk.isFailure) {
                    val preflightReason = preflightOk.exceptionOrNull()?.message ?: "Cached file failed preflight check"
                    VrmDiagnosticLog.warn(
                        "Stage=CACHE_CHECK: cached file ${cachedFile.absolutePath} invalid ($preflightReason); refreshing if bundled.",
                    )
                    lastInvalidStage = "CACHE_PREFLIGHT"
                    lastInvalidReason = preflightReason
                    lastInvalidSource = cachedFile.absolutePath
                    continue
                }

                val meta = try {
                    FileInputStream(cachedFile).use { GlbVrmParser.parseAndValidate(it, actualLen) }
                } catch (t: Throwable) {
                    VrmDiagnosticLog.error("Stage=CACHE_PARSE: failed parsing ${cachedFile.absolutePath}", t)
                    null
                }
                if (meta != null && meta.validation.isValid) {
                    VrmDiagnosticLog.info(
                        "Stage=CACHE_HIT: verified ${cachedFile.absolutePath} ($actualLen bytes, canRead=${cachedFile.canRead()}, ${meta.format})",
                    )
                    return buildResolution(
                        characterId = characterId,
                        sourceLabel = cachedFile.absolutePath,
                        source = VrmAssetSource.SideloadedFile(cachedFile.absolutePath, actualLen),
                        meta = meta,
                        heightMeters = height,
                    )
                }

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
                    "Stage=CACHE_CHECK: ${cachedFile.absolutePath} failed rig validation (${meta?.validation?.errorMessage ?: "IO error"}); refreshing from APK assets.",
                )
            }

            // 2. Discover bundled APK asset via AssetManager.open("avatars/<id>.vrm") and extract atomically to filesDir.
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
                    attemptNotes += "AssetManager.open('$assetPath') -> FileNotFoundException(${fnf.message})"
                    null
                } catch (t: Throwable) {
                    val msg = "AssetManager.open('$assetPath') -> ${t.javaClass.simpleName}(${t.message})"
                    VrmDiagnosticLog.error("Stage=ASSET_MANAGER_OPEN: $msg", t)
                    attemptNotes += msg
                    null
                } ?: continue

                VrmDiagnosticLog.info(
                    "Stage=ASSET_MANAGER_OPEN: opened '$assetPath' (openFd=${fdLen ?: -1} bytes, expected=$targetBytes bytes)",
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
                        lastInvalidStage = extraction.stage
                        lastInvalidReason = extraction.reason
                        lastInvalidSource = assetPath
                        VrmDiagnosticLog.error("Stage=${extraction.stage}: bundled '$assetPath' rejected: ${extraction.reason}")
                    }
                    is ExtractionResult.StorageWriteFailed -> {
                        VrmDiagnosticLog.warn(
                            "Stage=${extraction.stage}: could not extract '$assetPath' to ${destFile.absolutePath} (${extraction.reason}); attempting direct AssetManager buffer stream.",
                        )
                        val directMeta = runCatching {
                            access.openAsset(assetPath).use { GlbVrmParser.parseAndValidate(it, targetBytes) }
                        }.getOrNull()
                        if (directMeta != null && directMeta.validation.isValid) {
                            return buildResolution(
                                characterId = characterId,
                                sourceLabel = assetPath,
                                source = VrmAssetSource.BundledAsset(assetPath, targetBytes),
                                meta = directMeta,
                                heightMeters = height,
                            )
                        }
                        lastInvalidStage = extraction.stage
                        lastInvalidReason = extraction.reason
                        lastInvalidSource = assetPath
                    }
                }
            }

            availabilityCache[characterId] = false
            if (lastInvalidReason != null && lastInvalidSource != null) {
                return VrmAssetResolution.InvalidAsset(
                    characterId = characterId,
                    sourceLabel = lastInvalidSource,
                    reason = lastInvalidReason,
                    failedStage = lastInvalidStage ?: "VRM_VALIDATION",
                )
            }

            val apkAvatarsListing = access.listAssets(AVATARS_DIR)
            val cacheStatus = "filesDir=${primaryCacheFile.absolutePath} (exists=${primaryCacheFile.exists()}, isFile=${primaryCacheFile.isFile}, canRead=${primaryCacheFile.canRead()}, len=${if (primaryCacheFile.isFile) primaryCacheFile.length() else -1L})"
            val diag = "Stage=ASSET_MANAGER_OPEN failed for '$characterId' | $cacheStatus | ${attemptNotes.joinToString("; ")} | APK assets/avatars=${apkAvatarsListing.ifEmpty { listOf("<empty>") }}"
            VrmDiagnosticLog.error(diag)
            return VrmAssetResolution.MissingAsset(
                characterId = characterId,
                expectedPaths = listOf(primaryCacheFile.absolutePath) + candidates,
                failedStage = "ASSET_MANAGER_OPEN",
                diagnosticDetail = diag,
            )
        }
    }

    private sealed class ExtractionResult {
        data class Success(val byteCount: Long, val metadata: VrmModelMetadata) : ExtractionResult()
        data class InvalidModel(val stage: String, val reason: String) : ExtractionResult()
        data class StorageWriteFailed(val stage: String, val reason: String) : ExtractionResult()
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
            return ExtractionResult.StorageWriteFailed("EXTRACTION_DIR", "Unable to create directory ${parent.absolutePath}")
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
            return ExtractionResult.StorageWriteFailed("EXTRACTION_IO", "Stream copy failed after $copiedBytes bytes: ${t.javaClass.simpleName}: ${t.message}")
        }

        val actualLen = tmpFile.length()
        if (actualLen != copiedBytes || actualLen <= 20L) {
            tmpFile.delete()
            return ExtractionResult.InvalidModel("SIZE_VERIFICATION", "Extracted file truncated: copied=$copiedBytes, onDisk=$actualLen")
        }
        if (expectedBytes > 0L && actualLen != expectedBytes) {
            tmpFile.delete()
            return ExtractionResult.InvalidModel(
                "SIZE_VERIFICATION",
                "Extracted VRM byte-size mismatch for '$assetPath': got $actualLen bytes, expected $expectedBytes bytes",
            )
        }

        val meta = try {
            FileInputStream(tmpFile).use { GlbVrmParser.parseAndValidate(it, actualLen) }
        } catch (t: Throwable) {
            tmpFile.delete()
            return ExtractionResult.InvalidModel("VRM_PARSE", "Extracted VRM parse failed: ${t.javaClass.simpleName}: ${t.message}")
        }
        if (!meta.validation.isValid) {
            tmpFile.delete()
            return ExtractionResult.InvalidModel("VRM_VALIDATION", meta.validation.errorMessage ?: "Extracted VRM failed humanoid validation")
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

        if (!moved) {
            tmpFile.delete()
            return ExtractionResult.StorageWriteFailed("ATOMIC_REPLACE", "Atomic move to ${destFile.absolutePath} returned false")
        }

        val postVerify = runCatching { VrmAssetPreflight.verifyReadableFile(destFile, actualLen) }
        if (postVerify.isFailure) {
            return ExtractionResult.StorageWriteFailed(
                "POST_EXTRACT_PREFLIGHT",
                postVerify.exceptionOrNull()?.message ?: "Post-extract preflight failed",
            )
        }

        VrmDiagnosticLog.info(
            "Stage=EXTRACTED_AND_VERIFIED: '$assetPath' -> ${destFile.absolutePath} ($actualLen bytes, readable=${destFile.canRead()}, ${meta.format}, bones=${meta.validation.totalMappedBones}, fingers=${meta.validation.fingerBoneCount}, exprs=${meta.validation.mappedExpressionCount}, springs=${meta.springChains.size})",
        )
        return ExtractionResult.Success(byteCount = actualLen, metadata = meta)
    }

    private fun resolveExpectedBytes(characterId: String, entry: VrmManifestEntry?): Long =
        entry?.expectedSizeBytes?.takeIf { it > 0L }
            ?: if (characterId == MINA_CHARACTER_ID) MINA_EXPECTED_BYTES else -1L

    private fun bundledAssetCanOpen(access: VrmAssetAccess, assetPath: String): Boolean {
        return try {
            access.openAsset(assetPath.removePrefix("assets/")).use { true }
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
            VrmDiagnosticLog.error("Stage=VRM_VALIDATION: failed for $characterId ($sourceLabel): $reason")
            return VrmAssetResolution.InvalidAsset(
                characterId = characterId,
                sourceLabel = sourceLabel,
                reason = reason,
                failedStage = "VRM_VALIDATION",
            )
        }
        val sizeMb = source.byteSize / (1024f * 1024f)
        VrmDiagnosticLog.info(
            "Stage=VALIDATED: $characterId ($sourceLabel, %.2f MB, ${meta.format}, bones=${meta.validation.totalMappedBones}, fingers=${meta.validation.fingerBoneCount}, exprs=${meta.validation.mappedExpressionCount}, springs=${meta.springChains.size})"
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
