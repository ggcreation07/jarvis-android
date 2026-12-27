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
    }

    @Volatile private var socket: WebSocket? = null
    @Volatile private var ready = false

    val isReady: Boolean get() = ready && socket != null

    fun connect(apiKey: String, setup: LiveProtocol.Setup, listener: Listener) {
        close()
        LiveModels.refreshIfDue(http, apiKey)
        ready = false
        // The key goes in a header, not the URL, so it never shows up in logs.
        val request = Request.Builder()
            .url(URL)
            .header("x-goog-api-key", apiKey)
            .build()
        socket = http.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (socket !== webSocket) return
                webSocket.send(LiveProtocol.setupMessage(setup))
            }

            override fun onMessage(webSocket: WebSocket, text: String) = deliver(webSocket, text)

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) = deliver(webSocket, bytes.utf8())

            private fun deliver(webSocket: WebSocket, text: String) {
                if (socket !== webSocket) return
                val events = LiveProtocol.parse(text)
                if (!ready && LiveEvent.SetupComplete in events) {
                    ready = true
                    LiveModels.worked(setup.model)
                }
                events.forEach(listener::onEvent)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (socket !== webSocket) return
                val wasReady = ready
                socket = null
                ready = false
                Diag.w("socket closed by server: code=$code reason=${Diag.clean(reason)}")
                if (!wasReady && code != 1000) LiveModels.failed(setup.model)
                listener.onClosed(LiveProtocol.describeClose(code, reason))
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (socket !== webSocket) return
                val wasReady = ready
                socket = null
                ready = false
                Diag.w(
                    "socket failed: ${t.javaClass.simpleName} ${Diag.clean(t.message)} " +
                        "http=${response?.code ?: "-"} ${Diag.clean(response?.message)}",
                )
                // A refused model (HTTP 4xx) moves to the next one; a network drop doesn't.
                if (!wasReady && response?.code in MODEL_REFUSED) LiveModels.failed(setup.model)
                listener.onClosed(LiveProtocol.describeClose(response?.code ?: -1, response?.message.orEmpty()))
            }
        })
    }

    fun send(message: String) {
        if (!ready) return
        socket?.send(message)
    }

    fun sendAudio(pcm: ByteArray) {
        if (!ready) return
        socket?.send(LiveProtocol.audioMessage(pcm))
    }

    fun sendAudioStreamEnd() {
        if (!ready) return
        socket?.send(LiveProtocol.audioStreamEndMessage())
    }

    fun sendVideo(jpeg: ByteArray) {
        if (!ready || jpeg.isEmpty()) return
        socket?.send(LiveProtocol.videoMessage(jpeg))
    }

    fun close() {
        val current = socket ?: return
        socket = null
        ready = false
        current.close(1000, null)
    }

    private companion object {
        val MODEL_REFUSED = setOf(400, 403, 404, 429)
        const val URL = "wss://generativelanguage.googleapis.com/ws/" +
            "google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
    }
}
