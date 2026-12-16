package app.shilex.android.audio

import android.os.Bundle
import android.speech.tts.TextToSpeech

/**
 * How loud JARVIS's own voice is, as a share of the phone's volume (Gemini's voice, on-phone
 * replies and read-out messages). Only JARVIS gets quieter; videos and music keep their volume.
 */
object VoiceVolume {
    const val LEVEL = 0.85f

    /** Pass to [TextToSpeech.speak] so the phone's built-in voice uses [LEVEL]. */
    fun ttsParams(): Bundle = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, LEVEL) }
}
