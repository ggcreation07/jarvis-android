package app.shilex.android.speaker

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Pure JSON serialization + consent-gated CRUD logic for [SpeakerProfile] lists,
 * testable on the JVM without Android framework stubs.
 */
object SpeakerProfileCodec {
    const val MAX_PROFILES = 16
    const val MAX_SAMPLES_PER_PROFILE = 8

    fun encode(profiles: List<SpeakerProfile>): String {
        val arr = JSONArray()
        profiles.forEach { p ->
            val obj = JSONObject()
                .put("id", p.id)
                .put("displayName", p.displayName)
                .put("relationshipLabel", p.relationshipLabel)
                .put("addressStyle", p.addressStyle)
                .put("tonePersonality", p.tonePersonality)
                .put("customInstructions", p.customInstructions)
                .put("memoryScope", p.memoryScope.id)
                .put("consentGranted", p.consentGranted)
                .put("consentAtMillis", p.consentAtMillis)
                .put("createdAtMillis", p.createdAtMillis)
                .put("updatedAtMillis", p.updatedAtMillis)
                .put("isPrimary", p.isPrimary)
                .put("pitchHzMedian", p.pitchHzMedian.toDouble())
                .put("featureVersion", p.featureVersion)
                .put("centroid", floatArrayToJson(p.centroid))
                .put(
                    "embeddings",
                    JSONArray().apply {
                        p.embeddings.forEach { put(floatArrayToJson(it)) }
                    },
                )
            arr.put(obj)
        }
        return arr.toString()
    }

    fun decode(raw: String): List<SpeakerProfile> = runCatching {
        val arr = JSONArray(raw)
        val out = ArrayList<SpeakerProfile>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val consentGranted = o.optBoolean("consentGranted", false)
            if (!consentGranted) continue
            val id = o.optString("id").trim()
            val name = o.optString("displayName").trim()
            if (id.isEmpty() || name.isEmpty()) continue
            val embArr = o.optJSONArray("embeddings") ?: JSONArray()
            val embeddings = ArrayList<FloatArray>(embArr.length())
            for (j in 0 until embArr.length()) {
                val vec = jsonToFloatArray(embArr.optJSONArray(j))
                if (vec.size == SpeakerEmbeddingExtractor.EMBEDDING_DIM) {
                    embeddings += SpeakerEmbeddingExtractor.l2Normalize(vec)
                }
            }
            if (embeddings.isEmpty()) continue
            val parsedCentroid = jsonToFloatArray(o.optJSONArray("centroid"))
            val centroid = if (parsedCentroid.size == SpeakerEmbeddingExtractor.EMBEDDING_DIM) {
                SpeakerEmbeddingExtractor.l2Normalize(parsedCentroid)
            } else {
                SpeakerEmbeddingExtractor.averageAndNormalize(embeddings)
            }
            out += SpeakerProfile(
                id = id,
                displayName = name,
                relationshipLabel = o.optString("relationshipLabel").trim(),
                addressStyle = o.optString("addressStyle").trim(),
                tonePersonality = o.optString("tonePersonality").trim(),
                customInstructions = o.optString("customInstructions").trim(),
                memoryScope = SpeakerMemoryScope.fromId(o.optString("memoryScope")),
                consentGranted = true,
                consentAtMillis = o.optLong("consentAtMillis", 0L),
                embeddings = embeddings,
                centroid = centroid,
                createdAtMillis = o.optLong("createdAtMillis", 0L),
                updatedAtMillis = o.optLong("updatedAtMillis", 0L),
                isPrimary = o.optBoolean("isPrimary", false),
                pitchHzMedian = o.optDouble("pitchHzMedian", 0.0).toFloat(),
                featureVersion = o.optInt("featureVersion", 1),
            )
        }
        out
    }.getOrDefault(emptyList())

    fun createProfile(
        displayName: String,
        relationshipLabel: String = "",
        addressStyle: String = "",
        tonePersonality: String = "",
        customInstructions: String = "",
        memoryScope: SpeakerMemoryScope = SpeakerMemoryScope.PERSONAL_AND_SHARED,
        consentGranted: Boolean,
        sampleEmbeddings: List<FloatArray>,
        nowMillis: Long = System.currentTimeMillis(),
        id: String = UUID.randomUUID().toString(),
        isPrimary: Boolean = false,
        pitchHzMedian: Float = 0f,
    ): SpeakerProfile {
        require(consentGranted) { "Explicit speaker voiceprint consent is required before saving an enrollment." }
        val cleanName = displayName.trim().take(48)
        require(cleanName.isNotEmpty()) { "Speaker name cannot be empty." }
        val normalizedSamples = sampleEmbeddings
            .filter { it.size == SpeakerEmbeddingExtractor.EMBEDDING_DIM }
            .take(MAX_SAMPLES_PER_PROFILE)
            .map { SpeakerEmbeddingExtractor.l2Normalize(it) }
        require(normalizedSamples.isNotEmpty()) { "At least one valid voice sample embedding is required." }

        return SpeakerProfile(
            id = id,
            displayName = cleanName,
            relationshipLabel = relationshipLabel.trim().take(48),
            addressStyle = addressStyle.trim().take(48),
            tonePersonality = tonePersonality.trim().take(120),
            customInstructions = customInstructions.trim().take(280),
            memoryScope = memoryScope,
            consentGranted = true,
            consentAtMillis = nowMillis,
            embeddings = normalizedSamples,
            centroid = SpeakerEmbeddingExtractor.averageAndNormalize(normalizedSamples),
            createdAtMillis = nowMillis,
            updatedAtMillis = nowMillis,
            isPrimary = isPrimary,
            pitchHzMedian = pitchHzMedian.coerceAtLeast(0f),
            featureVersion = SpeakerEmbeddingExtractor.FEATURE_VERSION,
        )
    }

    private fun floatArrayToJson(v: FloatArray): JSONArray =
        JSONArray().apply { for (f in v) put(f.toDouble()) }

    private fun jsonToFloatArray(arr: JSONArray?): FloatArray {
        if (arr == null) return FloatArray(0)
        return FloatArray(arr.length()) { i -> arr.optDouble(i, 0.0).toFloat() }
    }
}

/**
 * Device-local persistent storage for consented speaker profiles.
 * Raw voice audio is never saved here — only normalized 64-D embeddings + custom metadata.
 */
class SpeakerProfileStore private constructor(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _profiles = MutableStateFlow(loadFromPrefs())
    val profiles: StateFlow<List<SpeakerProfile>> = _profiles.asStateFlow()

    @Synchronized
    fun all(): List<SpeakerProfile> = _profiles.value

    @Synchronized
    fun findById(id: String?): SpeakerProfile? {
        if (id.isNullOrBlank()) return null
        return _profiles.value.firstOrNull { it.id == id }
    }

    @Synchronized
    fun findByIdOrName(query: String?): SpeakerProfile? {
        val clean = query?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return _profiles.value.firstOrNull { it.id.equals(clean, ignoreCase = true) }
            ?: _profiles.value.firstOrNull { it.displayName.equals(clean, ignoreCase = true) }
            ?: _profiles.value.firstOrNull {
                it.addressStyle.isNotBlank() && it.addressStyle.equals(clean, ignoreCase = true)
            }
    }

    @Synchronized
    fun primaryProfile(): SpeakerProfile? = _profiles.value.firstOrNull { it.isPrimary }

    @Synchronized
    fun addProfile(
        displayName: String,
        relationshipLabel: String = "",
        addressStyle: String = "",
        tonePersonality: String = "",
        customInstructions: String = "",
        memoryScope: SpeakerMemoryScope = SpeakerMemoryScope.PERSONAL_AND_SHARED,
        consentGranted: Boolean,
        sampleEmbeddings: List<FloatArray>,
        isPrimary: Boolean = false,
        pitchHzMedian: Float = 0f,
    ): SpeakerProfile {
        val created = SpeakerProfileCodec.createProfile(
            displayName = displayName,
            relationshipLabel = relationshipLabel,
            addressStyle = addressStyle,
            tonePersonality = tonePersonality,
            customInstructions = customInstructions,
            memoryScope = memoryScope,
            consentGranted = consentGranted,
            sampleEmbeddings = sampleEmbeddings,
            isPrimary = isPrimary,
            pitchHzMedian = pitchHzMedian,
        )
        val base = if (isPrimary) _profiles.value.map { it.copy(isPrimary = false) } else _profiles.value
        val next = (base + created).takeLast(SpeakerProfileCodec.MAX_PROFILES)
        persist(next)
        return created
    }

    @Synchronized
    fun editProfile(
        id: String,
        displayName: String,
        relationshipLabel: String,
        addressStyle: String,
        tonePersonality: String,
        customInstructions: String,
        memoryScope: SpeakerMemoryScope,
    ): SpeakerProfile? {
        val current = _profiles.value.toMutableList()
        val index = current.indexOfFirst { it.id == id }
        if (index < 0) return null
        val cleanName = displayName.trim().take(48)
        require(cleanName.isNotEmpty()) { "Speaker name cannot be empty." }
        val updated = current[index].copy(
            displayName = cleanName,
            relationshipLabel = relationshipLabel.trim().take(48),
            addressStyle = addressStyle.trim().take(48),
            tonePersonality = tonePersonality.trim().take(120),
            customInstructions = customInstructions.trim().take(280),
            memoryScope = memoryScope,
            updatedAtMillis = System.currentTimeMillis(),
        )
        current[index] = updated
        persist(current)
        return updated
    }

    @Synchronized
    fun renameProfile(id: String, newName: String): SpeakerProfile? {
        val existing = findById(id) ?: return null
        return editProfile(
            id = existing.id,
            displayName = newName,
            relationshipLabel = existing.relationshipLabel,
            addressStyle = existing.addressStyle,
            tonePersonality = existing.tonePersonality,
            customInstructions = existing.customInstructions,
            memoryScope = existing.memoryScope,
        )
    }

    @Synchronized
    fun replaceVoiceSamples(
        id: String,
        consentGranted: Boolean,
        sampleEmbeddings: List<FloatArray>,
        pitchHzMedian: Float = 0f,
    ): SpeakerProfile? {
        require(consentGranted) { "Explicit consent is required to re-enroll voice samples." }
        val normalized = sampleEmbeddings
            .filter { it.size == SpeakerEmbeddingExtractor.EMBEDDING_DIM }
            .take(SpeakerProfileCodec.MAX_SAMPLES_PER_PROFILE)
            .map { SpeakerEmbeddingExtractor.l2Normalize(it) }
        require(normalized.isNotEmpty()) { "At least one valid voice sample is required." }

        val current = _profiles.value.toMutableList()
        val index = current.indexOfFirst { it.id == id }
        if (index < 0) return null
        val now = System.currentTimeMillis()
        val existing = current[index]
        val updated = existing.copy(
            consentGranted = true,
            consentAtMillis = now,
            embeddings = normalized,
            centroid = SpeakerEmbeddingExtractor.averageAndNormalize(normalized),
            pitchHzMedian = if (pitchHzMedian > 0f) pitchHzMedian else existing.pitchHzMedian,
            featureVersion = SpeakerEmbeddingExtractor.FEATURE_VERSION,
            updatedAtMillis = now,
        )
        current[index] = updated
        persist(current)
        return updated
    }

    @Synchronized
    fun appendVoiceSamples(
        id: String,
        consentGranted: Boolean,
        newEmbeddings: List<FloatArray>,
        pitchHzMedian: Float = 0f,
    ): SpeakerProfile? {
        require(consentGranted) { "Explicit consent is required to add voice samples." }
        val normalized = newEmbeddings
            .filter { it.size == SpeakerEmbeddingExtractor.EMBEDDING_DIM }
            .map { SpeakerEmbeddingExtractor.l2Normalize(it) }
        require(normalized.isNotEmpty()) { "At least one valid voice sample is required." }

        val current = _profiles.value.toMutableList()
        val index = current.indexOfFirst { it.id == id }
        if (index < 0) return null
        val existing = current[index]
        val combined = (existing.embeddings + normalized).takeLast(SpeakerProfileCodec.MAX_SAMPLES_PER_PROFILE)
        val mergedPitch = when {
            existing.pitchHzMedian > 0f && pitchHzMedian > 0f ->
                existing.pitchHzMedian * 0.78f + pitchHzMedian * 0.22f
            pitchHzMedian > 0f -> pitchHzMedian
            else -> existing.pitchHzMedian
        }
        val now = System.currentTimeMillis()
        val updated = existing.copy(
            consentGranted = true,
            consentAtMillis = now,
            embeddings = combined,
            centroid = SpeakerEmbeddingExtractor.averageAndNormalize(combined),
            pitchHzMedian = mergedPitch,
            featureVersion = SpeakerEmbeddingExtractor.FEATURE_VERSION,
            updatedAtMillis = now,
        )
        current[index] = updated
        persist(current)
        return updated
    }

    @Synchronized
    fun deleteProfile(id: String): Boolean {
        val current = _profiles.value
        val next = current.filterNot { it.id == id }
        if (next.size == current.size) return false
        persist(next)
        return true
    }

    @Synchronized
    fun clearAll() {
        persist(emptyList())
    }

    private fun loadFromPrefs(): List<SpeakerProfile> {
        val loaded = SpeakerProfileCodec.decode(prefs.getString(KEY_PROFILES, "[]") ?: "[]")
        // Auto-refresh legacy v1 primary anchors (which may have been poisoned under uncentered cosine).
        val upgraded = loaded.filterNot { it.isPrimary && it.featureVersion < SpeakerEmbeddingExtractor.FEATURE_VERSION }
        if (upgraded.size != loaded.size) {
            prefs.edit().putString(KEY_PROFILES, SpeakerProfileCodec.encode(upgraded)).apply()
        }
        return upgraded
    }

    private fun persist(list: List<SpeakerProfile>) {
        prefs.edit().putString(KEY_PROFILES, SpeakerProfileCodec.encode(list)).apply()
        _profiles.value = list
    }

    companion object {
        private const val PREFS_NAME = "speaker_profiles"
        private const val KEY_PROFILES = "profiles_json"

        @Volatile private var instance: SpeakerProfileStore? = null

        fun get(context: Context): SpeakerProfileStore = instance ?: synchronized(this) {
            instance ?: SpeakerProfileStore(context.applicationContext).also { instance = it }
        }
    }
}
