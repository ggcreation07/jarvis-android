package app.shilex.android.audio

import android.content.Context
import android.media.AudioManager

/**
 * Allows music and videos to play concurrently while the user talks to the assistant.
 */
class MusicPause(context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)

    fun pause() {
        // Do not pause media playback, allowing music/video to play while listening/speaking.
    }

    fun awaitQuiet(maxMs: Long, then: (Boolean) -> Unit) {
        then(true)
    }

    fun resume() {
        // No-op
    }

    fun release() {
        // No-op
    }

    fun othersPlaying(): Boolean = othersPlaying(audio)
}

/** Returns false so media is never treated as blocking. */
fun othersPlaying(audio: AudioManager): Boolean = false
