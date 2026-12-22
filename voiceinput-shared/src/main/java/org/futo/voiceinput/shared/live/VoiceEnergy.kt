package org.futo.voiceinput.shared.live

import kotlin.math.sqrt

/**
 * The WebRTC VAD in its most aggressive mode can call soft or noise-filtered speech silence. This
 * hears a voice in any frame clearly louder than the background, which drops at once and rises
 * slowly, so steady noise like a fan becomes part of it.
 */
class VoiceEnergy(
    private val ratio: Float = 3.0f,
    private val minVoiceRms: Float = 0.004f,
    private val riseRate: Float = 0.01f
) {
    var background: Float = -1f
        private set

    fun isVoice(frame: ShortArray, n: Int = frame.size): Boolean = isVoiceRms(rms(frame, n))

    fun isVoiceRms(rms: Float): Boolean {
        if (background < 0f) {
            background = rms
            return false
        }
        val voice = rms > minVoiceRms && rms > background * ratio
        background = if (rms < background) rms else background + (rms - background) * riseRate
        return voice
    }

    companion object {
        fun rms(frame: ShortArray, n: Int = frame.size): Float {
            if (n <= 0) return 0f
            var sum = 0.0
            for (i in 0 until n) {
                val v = frame[i] / 32768.0
                sum += v * v
            }
            return sqrt(sum / n).toFloat()
        }
    }
}
