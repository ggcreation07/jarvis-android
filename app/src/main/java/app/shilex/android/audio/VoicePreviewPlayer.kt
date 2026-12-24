package app.shilex.android.audio

import android.content.Context
import android.os.Handler
import android.os.Looper
import app.shilex.android.Diag
import app.shilex.android.assistant.Languages
import app.shilex.android.data.AssistantCatalog
import app.shilex.android.data.AssistantCategory
import app.shilex.android.data.KeyVault
import app.shilex.android.data.Network
import app.shilex.android.data.Settings
import app.shilex.android.live.LiveClient
import app.shilex.android.live.LiveEvent
import app.shilex.android.live.LiveProtocol
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

enum class PreviewStatus {
    Idle,
    Loading,
    Playing,
    Error,
}

data class VoicePreviewState(
    val voiceId: String? = null,
    val status: PreviewStatus = PreviewStatus.Idle,
    val message: String? = null,
) {
    fun isLoading(id: String): Boolean =
        status == PreviewStatus.Loading && voiceId.equals(id, ignoreCase = true)

    fun isPlaying(id: String): Boolean =
        status == PreviewStatus.Playing && voiceId.equals(id, ignoreCase = true)
}

/** Pure helpers for voice preview prompts, cache keys, and toggle rules (JVM unit-testable). */
object VoicePreviewScript {
    const val MAX_PREVIEW_BYTES = 24_000 * 2 * 8 // ~8 s of 24 kHz mono 16-bit PCM

    fun cacheKey(
        voiceId: String,
        language: String,
        category: AssistantCategory,
        assistantName: String,
    ): String {
        val cleanName = AssistantCatalog.normalizeName(assistantName, category).lowercase()
        val lang = Languages.normalize(language)
        return "${voiceId.trim().lowercase()}|$lang|${category.id}|$cleanName"
    }

    fun shouldToggleOff(
        current: VoicePreviewState,
        requestedVoiceId: String,
    ): Boolean =
        (current.status == PreviewStatus.Loading || current.status == PreviewStatus.Playing) &&
            current.voiceId.equals(requestedVoiceId, ignoreCase = true)

    fun sampleLine(
        category: AssistantCategory,
        assistantName: String,
        language: String,
    ): String {
        val name = AssistantCatalog.normalizeName(assistantName, category)
        return when (Languages.normalize(language)) {
            Languages.GAVTHI_MARATHI -> if (category == AssistantCategory.Female) {
                "राम राम! मी $name बोलतेय. ही माझी आवाज आहे, कशी वाटली?"
            } else {
                "राम राम! मी $name बोलतोय. ही माझी आवाज आहे, कशी वाटली?"
            }
            "mr" -> if (category == AssistantCategory.Female) {
                "नमस्कार! मी $name बोलतेय. हा माझा आवाज आहे."
            } else {
                "नमस्कार! मी $name बोलतोय. हा माझा आवाज आहे."
            }
            Languages.HINGLISH -> "Hey! Main $name hoon, yeh meri awaaz hai — kaisi lagi?"
            "hi" -> if (category == AssistantCategory.Female) {
                "नमस्ते! मैं $name बोल रही हूँ। यह मेरी आवाज़ है, कैसी लगी?"
            } else {
                "नमस्ते! मैं $name बोल रहा हूँ। यह मेरी आवाज़ है, कैसी लगी?"
            }
            "gu" -> "નમસ્તે! હું $name છું. આ મારો અવાજ છે, કેવો લાગ્યો?"
            else -> "Hi! I'm $name. This is how my voice sounds."
        }
    }

    fun systemInstruction(
        category: AssistantCategory,
        assistantName: String,
        language: String,
    ): String {
        val name = AssistantCatalog.normalizeName(assistantName, category)
        return if (Languages.normalize(language) == Languages.GAVTHI_MARATHI) {
            "You are $name (${category.label}), speaking warm, natural Deshi/Gavthi Marathi (ग्रामीण/देशी मराठी). " +
                "Read ONLY the user's exact short greeting aloud once, with zero extra words or commentary."
        } else {
            "You are $name (${category.label}). " +
                "Read ONLY the user's exact short greeting aloud once in a natural tone, with zero extra words or commentary."
        }
    }

    fun promptText(
        category: AssistantCategory,
        assistantName: String,
        language: String,
    ): String {
        val line = sampleLine(category, assistantName, language)
        return "Speak this exact short greeting aloud once, with no extra words before or after: \"$line\""
    }
}

/**
 * Plays a real audio sample of a selected Gemini Live prebuilt voice using the app's existing
 * [LiveClient] + [Speaker] stack and caches decoded PCM clips in memory for instant replay.
 */
class VoicePreviewPlayer(private val context: Context) {
    private data class PcmChunk(val pcm: ByteArray, val sampleRate: Int)

    private val appContext = context.applicationContext
    private val vault = KeyVault(appContext)
    private val settings = Settings(appContext)
    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()
    private val client = LiveClient(http)
    private val speaker = Speaker()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val tokenGen = AtomicInteger(0)

    private val cacheLock = Any()
    private val chunksLock = Any()
    private val cache = object : LinkedHashMap<String, List<PcmChunk>>(MAX_CACHE_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<PcmChunk>>?): Boolean =
            size > MAX_CACHE_ENTRIES
    }

    private val _state = MutableStateFlow(VoicePreviewState())
    val state: StateFlow<VoicePreviewState> = _state.asStateFlow()

    @Volatile private var activeToken = 0
    @Volatile private var closingIntentionally = false
    private val activeChunks = ArrayList<PcmChunk>()
    private var activeBytes = 0
    @Volatile private var activeCacheKey: String? = null
    @Volatile private var activeVoiceId: String? = null
    @Volatile private var gotFirstAudio = false

    private val timeoutRunnable = Runnable {
        val token = activeToken
        if (token == 0 || gotFirstAudio) return@Runnable
        val voice = activeVoiceId
        Diag.w("voicePreview: timeout waiting for $voice")
        abortSocketAndSpeaker()
        _state.value = VoicePreviewState(
            voiceId = voice,
            status = PreviewStatus.Error,
            message = "Preview timed out. Check your internet and try again.",
        )
    }

    private val playbackWatcher = object : Runnable {
        override fun run() {
            val token = activeToken
            if (token == 0) return
            if (speaker.isAudible(120L)) {
                mainHandler.postDelayed(this, POLL_INTERVAL_MS)
            } else {
                activeToken = 0
                _state.value = VoicePreviewState()
            }
        }
    }

    /**
     * Plays a real sample of [voiceId]. If [toggleIfActive] is true and the same voice is already
     * loading or playing, playback stops instead.
     */
    fun preview(
        voiceId: String,
        category: AssistantCategory,
        assistantName: String,
        toggleIfActive: Boolean = true,
    ) {
        val validVoice = AssistantCatalog.validVoiceFor(category, voiceId)
        if (toggleIfActive && VoicePreviewScript.shouldToggleOff(_state.value, validVoice)) {
            stop()
            return
        }

        val language = settings.replyLanguage
        val keyStr = VoicePreviewScript.cacheKey(validVoice, language, category, assistantName)
        val cached = synchronized(cacheLock) { cache[keyStr] }
        if (!cached.isNullOrEmpty()) {
            stop()
            val token = tokenGen.incrementAndGet()
            activeToken = token
            activeVoiceId = validVoice
            gotFirstAudio = true
            _state.value = VoicePreviewState(voiceId = validVoice, status = PreviewStatus.Playing)
            cached.forEach { speaker.play(it.pcm, it.sampleRate) }
            speaker.endReply()
            mainHandler.postDelayed(playbackWatcher, POLL_INTERVAL_MS)
            return
        }

        val apiKey = vault.read(KeyVault.GEMINI_KEY)
        if (apiKey.isNullOrBlank()) {
            stop()
            _state.value = VoicePreviewState(
                voiceId = validVoice,
                status = PreviewStatus.Error,
                message = "Add a Gemini API key in Settings to preview voices.",
            )
            return
        }
        if (!Network.online(appContext)) {
            stop()
            _state.value = VoicePreviewState(
                voiceId = validVoice,
                status = PreviewStatus.Error,
                message = "No internet connection for voice preview.",
            )
            return
        }

        stop()
        val token = tokenGen.incrementAndGet()
        activeToken = token
        activeVoiceId = validVoice
        activeCacheKey = keyStr
        synchronized(chunksLock) {
            activeChunks.clear()
            activeBytes = 0
        }
        gotFirstAudio = false
        closingIntentionally = false

        _state.value = VoicePreviewState(voiceId = validVoice, status = PreviewStatus.Loading)
        mainHandler.postDelayed(timeoutRunnable, TIMEOUT_MS)

        val setup = LiveProtocol.Setup(
            model = settings.model,
            systemInstruction = VoicePreviewScript.systemInstruction(category, assistantName, language),
            voice = validVoice,
            languages = settings.speechLanguages,
            resumeHandle = null,
        )
        val prompt = VoicePreviewScript.promptText(category, assistantName, language)

        Diag.i("voicePreview: connecting voice=$validVoice lang=$language model=${setup.model}")
        client.connect(
            apiKey = apiKey,
            setup = setup,
            listener = object : LiveClient.Listener {
                override fun onEvent(event: LiveEvent) {
                    if (activeToken != token) return
                    when (event) {
                        LiveEvent.SetupComplete -> {
                            client.send(LiveProtocol.userTextMessage(prompt))
                        }
                        is LiveEvent.Audio -> {
                            if (!gotFirstAudio) {
                                gotFirstAudio = true
                                mainHandler.removeCallbacks(timeoutRunnable)
                                _state.value = VoicePreviewState(
                                    voiceId = validVoice,
                                    status = PreviewStatus.Playing,
                                )
                            }
                            val hitLimit: Boolean
                            val sliceToPlay: ByteArray?
                            synchronized(chunksLock) {
                                if (activeBytes < VoicePreviewScript.MAX_PREVIEW_BYTES) {
                                    val remaining = VoicePreviewScript.MAX_PREVIEW_BYTES - activeBytes
                                    val slice = if (event.pcm.size <= remaining) event.pcm else event.pcm.copyOf(remaining)
                                    activeChunks.add(PcmChunk(slice, event.sampleRate))
                                    activeBytes += slice.size
                                    sliceToPlay = slice
                                    hitLimit = activeBytes >= VoicePreviewScript.MAX_PREVIEW_BYTES
                                } else {
                                    sliceToPlay = null
                                    hitLimit = true
                                }
                            }
                            if (sliceToPlay != null) {
                                speaker.play(sliceToPlay, event.sampleRate)
                            }
                            if (hitLimit) {
                                finishStream(token, saveCache = true)
                            }
                        }
                        LiveEvent.TurnComplete -> {
                            finishStream(token, saveCache = gotFirstAudio)
                        }
                        else -> Unit
                    }
                }

                override fun onClosed(problem: String?) {
                    if (activeToken != token || closingIntentionally) return
                    mainHandler.removeCallbacks(timeoutRunnable)
                    if (gotFirstAudio) {
                        speaker.endReply()
                        saveActiveClipToCache()
                        mainHandler.removeCallbacks(playbackWatcher)
                        mainHandler.postDelayed(playbackWatcher, POLL_INTERVAL_MS)
                    } else {
                        activeToken = 0
                        _state.value = VoicePreviewState(
                            voiceId = validVoice,
                            status = PreviewStatus.Error,
                            message = problem ?: "Could not load voice preview.",
                        )
                    }
                }
            },
        )
    }

    private fun finishStream(token: Int, saveCache: Boolean) {
        if (activeToken != token) return
        mainHandler.removeCallbacks(timeoutRunnable)
        closingIntentionally = true
        client.close()
        speaker.endReply()
        if (saveCache) saveActiveClipToCache()
        mainHandler.removeCallbacks(playbackWatcher)
        mainHandler.postDelayed(playbackWatcher, POLL_INTERVAL_MS)
    }

    private fun saveActiveClipToCache() {
        val key = activeCacheKey ?: return
        val copy = synchronized(chunksLock) {
            if (activeChunks.isEmpty()) return
            ArrayList(activeChunks)
        }
        synchronized(cacheLock) {
            cache[key] = copy
        }
    }

    private fun abortSocketAndSpeaker() {
        activeToken = 0
        closingIntentionally = true
        mainHandler.removeCallbacks(timeoutRunnable)
        mainHandler.removeCallbacks(playbackWatcher)
        client.close()
        speaker.flush()
    }

    fun stop() {
        val hadWork = activeToken != 0 || _state.value.status != PreviewStatus.Idle
        abortSocketAndSpeaker()
        synchronized(chunksLock) {
            activeChunks.clear()
            activeBytes = 0
        }
        activeCacheKey = null
        activeVoiceId = null
        gotFirstAudio = false
        if (hadWork) {
            _state.value = VoicePreviewState()
        }
    }

    fun release() {
        stop()
        speaker.release()
    }

    private companion object {
        const val MAX_CACHE_ENTRIES = 16
        const val TIMEOUT_MS = 10_000L
        const val POLL_INTERVAL_MS = 120L
    }
}
