package app.shilex.android.live

import app.shilex.android.Diag
import app.shilex.android.data.LiveModels
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString

/** One Gemini Live WebSocket session. Callbacks arrive on OkHttp's thread. */
class LiveClient(private val http: OkHttpClient) {

    interface Listener {
        fun onEvent(event: LiveEvent)

        /** [problem] is null when we closed it ourselves. */
        fun onClosed(problem: String?)

        /** Extended close callback indicating whether setup had completed and raw HTTP/WS code. */
        fun onClosed(problem: String?, wasReady: Boolean, code: Int) = onClosed(problem)
    }

    private val lock = Any()
    @Volatile private var socket: WebSocket? = null
    @Volatile private var ready = false
    private var generation = 0L

    val isReady: Boolean get() = ready && socket != null

    /**
     * Opens a new WebSocket connection. If [isStillWanted] returns false before socket creation
     * completes (e.g., user stopped while building setup payload), the call exits cleanly.
     */
    fun connect(
        apiKey: String,
        setup: LiveProtocol.Setup,
        listener: Listener,
        isStillWanted: () -> Boolean = { true },
    ) {
        val old: WebSocket?
        val myGen: Long
        synchronized(lock) {
            if (!isStillWanted()) return
            old = socket
            socket = null
            ready = false
            myGen = ++generation
        }
        old?.close(1000, null)

        // The key goes in a header, not the URL, so it never shows up in logs.
        val request = Request.Builder()
            .url(URL)
            .header("x-goog-api-key", apiKey)
            .build()

        var createdSocket: WebSocket? = null
        val ws = http.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val active = synchronized(lock) { generation == myGen && (socket === webSocket || socket == null) }
                if (!active) {
                    webSocket.cancel()
                    return
                }
                if (!webSocket.send(LiveProtocol.setupMessage(setup))) {
                    Diag.w("socket: failed to queue setup message")
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) = deliver(webSocket, text)

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) = deliver(webSocket, bytes.utf8())

            private fun deliver(webSocket: WebSocket, text: String) {
                val active = synchronized(lock) { generation == myGen && socket === webSocket }
                if (!active) return
                val events = LiveProtocol.parse(text)
                if (!ready && LiveEvent.SetupComplete in events) {
                    synchronized(lock) {
                        if (generation == myGen && socket === webSocket) ready = true
                    }
                    LiveModels.worked(setup.model)
                }
                events.forEach(listener::onEvent)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                val wasReady: Boolean
                val mine = synchronized(lock) {
                    if (generation != myGen || socket !== webSocket) return
                    wasReady = ready
                    socket = null
                    ready = false
                    true
                }
                if (!mine) return
                Diag.w("socket closed by server: code=$code ready=$wasReady reason=${Diag.clean(reason)}")
                if (!wasReady && shouldMarkModelBad(code, reason, setup.resumeHandle)) {
                    LiveModels.failed(setup.model)
                }
                listener.onClosed(LiveProtocol.describeClose(code, reason), wasReady, code)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val wasReady: Boolean
                val mine = synchronized(lock) {
                    if (generation != myGen || (socket !== webSocket && socket != null)) return
                    wasReady = ready
                    socket = null
                    ready = false
                    true
                }
                if (!mine) return
                val httpCode = response?.code ?: -1
                val bodySnippet = readErrorSnippet(response)
                val combinedReason = listOf(response?.message.orEmpty(), bodySnippet, t.message.orEmpty())
                    .filter { it.isNotBlank() }
                    .joinToString(" | ")
                Diag.w(
                    "socket failed: ${t.javaClass.simpleName} ready=$wasReady " +
                        "http=${if (httpCode > 0) httpCode else "-"} ${Diag.clean(combinedReason)}",
                )
                // Only permanent model refusal marks a model bad; never punish a working model on 429/network drops.
                if (!wasReady && httpCode in MODEL_REFUSED && shouldMarkModelBad(httpCode, combinedReason, setup.resumeHandle)) {
                    LiveModels.failed(setup.model)
                }
                listener.onClosed(LiveProtocol.describeClose(httpCode, combinedReason), wasReady, httpCode)
            }
        })
        createdSocket = ws
        val cancelled = synchronized(lock) {
            if (generation != myGen || !isStillWanted()) {
                true
            } else {
                socket = createdSocket
                false
            }
        }
        if (cancelled) {
            createdSocket.cancel()
        }
    }

    fun send(message: String): Boolean {
        val ws = activeReadySocket() ?: return false
        return ws.send(message)
    }

    fun sendAudio(pcm: ByteArray): Boolean {
        val ws = activeReadySocket() ?: return false
        // Shed stale mic audio if weak internet backs up the WebSocket queue instead of bloating RAM/latency.
        if (ws.queueSize() > MAX_AUDIO_QUEUE_BYTES) return false
        return ws.send(LiveProtocol.audioMessage(pcm))
    }

    fun sendAudioStreamEnd(): Boolean {
        val ws = activeReadySocket() ?: return false
        return ws.send(LiveProtocol.audioStreamEndMessage())
    }

    fun sendVideo(jpeg: ByteArray): Boolean {
        if (jpeg.isEmpty()) return false
        val ws = activeReadySocket() ?: return false
        // Always prioritize voice packets over video frames on congested links.
        if (ws.queueSize() > MAX_VIDEO_QUEUE_BYTES) return false
        return ws.send(LiveProtocol.videoMessage(jpeg))
    }

    /** Graceful close (invalidates current generation immediately so no stale callbacks fire). */
    fun close() {
        val current = synchronized(lock) {
            generation++
            ready = false
            socket.also { socket = null }
        }
        current?.close(1000, null)
    }

    /** Immediate abort for stuck handshakes, offline drops, or half-open network switches. */
    fun cancel() {
        val current = synchronized(lock) {
            generation++
            ready = false
            socket.also { socket = null }
        }
        current?.cancel()
    }

    private fun activeReadySocket(): WebSocket? = synchronized(lock) {
        if (ready) socket else null
    }

    private fun readErrorSnippet(response: Response?): String = runCatching {
        response?.peekBody(MAX_ERROR_BODY_BYTES)?.string()?.trim().orEmpty()
    }.getOrDefault("")

    private fun shouldMarkModelBad(code: Int, reason: String, resumeHandle: String?): Boolean {
        if (!resumeHandle.isNullOrBlank()) return false // expired resume handle is not a bad model
        val lower = reason.lowercase()
        if ("api key" in lower || "unauth" in lower || "quota" in lower || "rate" in lower) return false
        return code in MODEL_REFUSED || code == 1008 || ("not found" in lower && "model" in lower)
    }

    private companion object {
        val MODEL_REFUSED = setOf(400, 404)
        const val MAX_AUDIO_QUEUE_BYTES = 512L * 1024L
        const val MAX_VIDEO_QUEUE_BYTES = 128L * 1024L
        const val MAX_ERROR_BODY_BYTES = 1024L
        const val URL = "wss://generativelanguage.googleapis.com/ws/" +
            "google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
    }
}
