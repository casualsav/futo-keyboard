package org.futo.voiceinput.shared.live

import kotlin.math.sqrt

/**
 * The WebRTC VAD in its most aggressive mode can call soft or noise-filtered speech silence. This
 * hears a voice where several frames close together are clearly louder than the background, so a
 * click or a tap is not one. The background is the level of the quietest tenth of the last few
 * seconds: steady noise like a fan becomes part of it, and the short dips that a noise filter makes
 * don't pull it down.
 */
class VoiceEnergy(
    private val ratio: Float = 3.0f,
    private val minVoiceRms: Float = 0.004f
) {
    private val recent = FloatArray(BACKGROUND_FRAMES)
    private var framesHeard = 0
    private var lastLoud = 0

    fun isVoice(frame: ShortArray, n: Int = frame.size): Boolean = isVoiceRms(rms(frame, n))

    fun isVoiceRms(rms: Float): Boolean {
        // A mic that is warming up gives zeros, which say nothing about the room.
        if (framesHeard == 0 && rms == 0f) return false

        val isLoud = framesHeard > 0 && rms > minVoiceRms && rms > background() * ratio
        recent[framesHeard % BACKGROUND_FRAMES] = rms
        framesHeard++

        // One bit for each of the last frames.
        lastLoud = ((lastLoud shl 1) or (if (isLoud) 1 else 0)) and ((1 shl VOICE_WINDOW_FRAMES) - 1)
        return isLoud && lastLoud.countOneBits() >= MIN_LOUD_FRAMES
    }

    private fun background(): Float {
        val n = framesHeard.coerceAtMost(BACKGROUND_FRAMES)
        return recent.copyOf(n).apply { sort() }[n / 10]
    }

    companion object {
        // In 30 ms frames.
        private const val BACKGROUND_FRAMES = 100
        private const val VOICE_WINDOW_FRAMES = 6
        private const val MIN_LOUD_FRAMES = 3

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
