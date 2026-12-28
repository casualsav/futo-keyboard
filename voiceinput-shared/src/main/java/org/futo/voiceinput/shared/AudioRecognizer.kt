package org.futo.voiceinput.shared

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.SensorPrivacyManager
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.media.MicrophoneDirection
import android.media.audiofx.NoiseSuppressor
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.lifecycle.LifecycleCoroutineScope
import com.konovalov.vad.Vad
import com.konovalov.vad.config.FrameSize
import com.konovalov.vad.config.Mode
import com.konovalov.vad.config.Model
import com.konovalov.vad.config.SampleRate
import com.konovalov.vad.models.VadModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import org.futo.voiceinput.shared.ggml.InferenceCancelledException
import org.futo.voiceinput.shared.ggml.InvalidModelException
import org.futo.voiceinput.shared.live.LiveSegmenter
import org.futo.voiceinput.shared.live.VoiceEnergy
import org.futo.voiceinput.shared.types.AudioRecognizerListener
import org.futo.voiceinput.shared.types.InferenceState
import org.futo.voiceinput.shared.types.Language
import org.futo.voiceinput.shared.types.MagnitudeState
import org.futo.voiceinput.shared.types.ModelInferenceCallback
import org.futo.voiceinput.shared.types.ModelLoader
import org.futo.voiceinput.shared.ui.MicrophoneDeviceState
import org.futo.voiceinput.shared.whisper.DecodingConfiguration
import org.futo.voiceinput.shared.whisper.ModelManager
import org.futo.voiceinput.shared.whisper.MultiModelRunConfiguration
import org.futo.voiceinput.shared.whisper.MultiModelRunner
import org.futo.voiceinput.shared.whisper.isBlankResult
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

private fun getRecordingDeviceKind(type: Int): String {
    return when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "BUILTIN"
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> "BUILTIN"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "BLUETOOTH_SCO"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "BLUETOOTH_A2DP"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "WIRED_HEADSET"
        AudioDeviceInfo.TYPE_HDMI -> "HDMI"
        AudioDeviceInfo.TYPE_TELEPHONY -> "TELEPHONY"
        AudioDeviceInfo.TYPE_DOCK -> "DOCK"
        AudioDeviceInfo.TYPE_USB_ACCESSORY -> "USB_ACCESSORY"
        AudioDeviceInfo.TYPE_USB_DEVICE -> "USB_DEVICE"
        AudioDeviceInfo.TYPE_USB_HEADSET -> "USB_HEADSET"
        AudioDeviceInfo.TYPE_FM_TUNER -> "FM_TUNER"
        AudioDeviceInfo.TYPE_TV_TUNER -> "TV_TUNER"
        AudioDeviceInfo.TYPE_LINE_ANALOG -> "LINE_ANALOG"
        AudioDeviceInfo.TYPE_LINE_DIGITAL -> "LINE_DIGITAL"
        AudioDeviceInfo.TYPE_IP -> "IP"
        AudioDeviceInfo.TYPE_BUS -> "BUS"
        AudioDeviceInfo.TYPE_REMOTE_SUBMIX -> "REMOTE_SUBMIX"
        AudioDeviceInfo.TYPE_BLE_HEADSET -> "BLE_HEADSET"
        AudioDeviceInfo.TYPE_HDMI_ARC -> "HDMI_ARC"
        AudioDeviceInfo.TYPE_HDMI_EARC -> "HDMI_EARC"
        AudioDeviceInfo.TYPE_DOCK_ANALOG -> "DOCK_ANALOG"
        else -> "unknown@${type}"
    }
}

// In 30 ms VAD frames: about two seconds. One and a half cuts people off when they pause to think.
private const val AUTO_STOP_SILENCE_FRAMES = 66

// The rest of the silence is cut before transcribing: Whisper's encoder time grows with the audio's
// length, and in trailing silence it tends to invent words like "thank you".
private const val SILENCE_KEPT_AFTER_SPEECH_SAMPLES = 16000 / 2

// Live voice typing transcribes a piece at each pause of about a third of a second (in VAD frames).
// One that reaches the maximum without a spoken mark is kept whole, so that its audio isn't
// transcribed over and over.
private const val LIVE_PAUSE_FRAMES = 12
private const val LIVE_MIN_PIECE_SAMPLES = 16000
private const val LIVE_MAX_PIECE_SAMPLES = 16000 * 15
private const val LIVE_MIN_FINAL_SAMPLES = 16000 * 3 / 10

// A longer tail than this after the last piece is transcribed even when no voice was heard in it,
// in case it holds soft speech that the voice detection missed.
private const val LIVE_TRUSTED_TAIL_SAMPLES = 16000

// In 30 ms frames. A knock or a door is shorter, so it doesn't start the auto-stop countdown.
private const val MIN_VOICE_FRAMES = 4

private const val NOBODY_TALKED_SAMPLES = 16000 * 30

// Time for the recording loop to take in what the mic has already heard.
private const val STOP_WAIT_MS = 300L

/** [AudioRecognizerListener.finished] then gets text that [convert] was already applied to. */
data class LiveTranscriptionSettings(
    val convert: (String) -> String,
    val isOrdinaryWord: (String) -> Boolean? = { null }
)

data class RecordingSettings(
    val preferBluetoothMic: Boolean,
    val requestAudioFocus: Boolean,
    val canExpandSpace: Boolean,
    val useVADAutoStop: Boolean,
    // Often done by the phone's audio chip, so it costs little battery.
    val suppressNoise: Boolean = false
)

data class AudioRecognizerSettings(
    val modelRunConfiguration: MultiModelRunConfiguration,
    val decodingConfiguration: DecodingConfiguration,
    val recordingConfiguration: RecordingSettings,
    val liveTranscription: LiveTranscriptionSettings? = null
)

class ModelDoesNotExistException(val models: List<ModelLoader>) : Throwable()

class AudioRecognizer(
    private val context: Context,
    private val lifecycleScope: LifecycleCoroutineScope,
    private val modelManager: ModelManager,
    private val listener: AudioRecognizerListener,
    private val settings: AudioRecognizerSettings
) {
    @Volatile private var isRecording = false
    private var recorder: AudioRecord? = null
    private var noiseSuppressor: NoiseSuppressor? = null

    // The glossary can arrive after recording has started.
    @Volatile private var decodingConfiguration: DecodingConfiguration = settings.decodingConfiguration

    fun setGlossary(glossary: List<String>) {
        decodingConfiguration = decodingConfiguration.copy(glossary = glossary)
    }

    private val modelRunner = MultiModelRunner(modelManager)

    private val canExpandSpace = settings.recordingConfiguration.canExpandSpace
    private val useVAD = settings.recordingConfiguration.useVADAutoStop

    private var floatSamples: FloatBuffer = FloatBuffer.allocate(16000 * 30)

    @Volatile private var lastSpeechEndSample = 0
    private var stoppedOnSilence = false
    @Volatile private var hasTalked = false
    private var recorderJob: Job? = null

    /** Waits for the recording on the old mic to end, then opens the new one. */
    private var micSwitchJob: Job? = null
    private val isSwitchingMic get() = micSwitchJob?.isActive == true

    private var modelJob: Job? = null
    private var loadModelJob: Job? = null

    private var focusRequest: AudioFocusRequest? = null

    // Android silences a recording while an app with priority uses the mic (a call, say), and gives it
    // audio again by itself once that app lets go.
    @Volatile private var micSilenced = false
    private var recordingCallback: Any? = null

    // The live positions are written only by the live pieces and the final run, which never overlap;
    // the recording loop reads them.
    private val liveSettings = settings.liveTranscription
    private var segmenter: LiveSegmenter? = liveSettings?.let { LiveSegmenter(it.isOrdinaryWord, it.convert) }
    @Volatile private var liveAudioStart = 0
    @Volatile private var lastLiveRunEnd = -1
    private var liveJob: Job? = null
    @Volatile private var livePauseHandled = false

    private var communicationDevice = "unknown"

    private fun focusAudio() {
        unfocusAudio()

        if(!settings.recordingConfiguration.requestAudioFocus) return

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                focusRequest =
                    AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                        .build()
                audioManager.requestAudioFocus(focusRequest!!)
            }
        }catch(e: Exception) {
            e.printStackTrace()
        }
    }

    private fun unfocusAudio() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                if (focusRequest != null) {
                    audioManager.abandonAudioFocusRequest(focusRequest!!)
                }
                focusRequest = null
            }
        }catch(e: Exception) {
            e.printStackTrace()
        }
    }

    private fun isBluetoothAvailable(): Boolean {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                val devices = audioManager.availableCommunicationDevices

                return devices.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                } != null
            }
        } catch(_: Exception) {}

        return false
    }

    private fun setCommunicationDevice(preferBluetoothMic: Boolean): Pair<Boolean, String> {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                val devices = audioManager.availableCommunicationDevices
                val tgtDevice =
                    devices.firstOrNull { preferBluetoothMic && it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO } ?:
                    devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC } ?:
                    devices.firstOrNull { it.type != AudioDeviceInfo.TYPE_BLUETOOTH_SCO  } ?:
                    devices.first()

                if (!audioManager.setCommunicationDevice(tgtDevice)) {
                    audioManager.clearCommunicationDevice()
                    return Pair(false, "")
                } else {
                    return Pair(tgtDevice.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO, tgtDevice.productName.toString())
                }
            }
        } catch(_: Exception) {}
        return Pair(false, "")
    }

    private fun clearCommunicationDevice() {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            audioManager.clearCommunicationDevice()
        }
    }

    @Throws(ModelDoesNotExistException::class)
    private fun verifyModelsExist() {
        val modelsThatDoNotExist = mutableListOf<ModelLoader>()

        if (!settings.modelRunConfiguration.primaryModel.exists(context)) {
            modelsThatDoNotExist.add(settings.modelRunConfiguration.primaryModel)
        }

        for (model in settings.modelRunConfiguration.languageSpecificModels.values) {
            if (!model.exists(context)) {
                modelsThatDoNotExist.add(model)
            }
        }

        if (modelsThatDoNotExist.isNotEmpty()) {
            throw ModelDoesNotExistException(modelsThatDoNotExist)
        }
    }

    init {
        verifyModelsExist()
    }

    fun reset() {
        stopWatchingForSilencing()
        recorder?.stop()
        micSwitchJob?.cancel()
        recorderJob?.cancel()
        releaseMic()

        // The model is shared, and a dictation whose window has closed may still be finishing on it.
        if (modelManager.finishingJob?.isActive != true) modelRunner.cancelAll()
        modelJob?.cancel()
        liveJob?.cancel()
        isRecording = false
    }

    private fun releaseMic() {
        stopWatchingForSilencing()
        recorder?.release()
        recorder = null
        releaseNoiseSuppressor()
        unfocusAudio()
        clearCommunicationDevice()
    }

    fun finish() {
        if(!isRecording && !isSwitchingMic) return
        onFinishRecording()
    }

    /**
     * Lets go of the mic at once and transcribes what was said since the shown text, then calls
     * [AudioRecognizerListener.finished]. False when there is nothing to add.
     */
    fun finishAfterClosing(): Boolean {
        if (isRecording || isSwitchingMic) {
            val allShown = lastSpeechEndSample <= max(liveAudioStart, lastLiveRunEnd) && liveJob?.isActive != true
            if (!hasTalked || allShown) return false
            onFinishRecording()
        }
        modelManager.finishingJob = modelJob?.takeIf { it.isActive } ?: return false
        lifecycleScope.launch {
            try {
                recorderJob?.join()
            } finally {
                releaseMic()
            }
        }
        return true
    }

    fun cancel() {
        reset()
        listener.cancelled()
    }

    fun openPermissionSettings() {
        val packageName = context.packageName
        val micPermissionRequester = Intent()
        micPermissionRequester.setClassName(context, "org.futo.inputmethod.latin.MicPermissionActivity")
        micPermissionRequester.setFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        )
        context.startActivity(micPermissionRequester)

        cancel()
    }

    fun start() {
        listener.loading()

        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermission()
        } else {
            startRecording()
        }
    }

    private fun requestPermission() {
        listener.needPermission { wasGranted ->
            if(wasGranted) {
                startRecording()
            }
        }
    }


    @Throws(SecurityException::class)
    private fun createAudioRecorder(): AudioRecord {
        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            16000,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            16000 * 2 * 5
        )

        this.recorder = recorder

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            recorder.setPreferredMicrophoneDirection(MicrophoneDirection.MIC_DIRECTION_TOWARDS_USER)
        }

        // Before recording starts: attaching it to a running recording makes auto-stop come early.
        attachNoiseSuppressor(recorder)

        return recorder
    }

    private fun attachNoiseSuppressor(recorder: AudioRecord) {
        releaseNoiseSuppressor()
        if (!settings.recordingConfiguration.suppressNoise) return
        try {
            if (!NoiseSuppressor.isAvailable()) return
            noiseSuppressor = NoiseSuppressor.create(recorder.audioSessionId)?.also {
                it.enabled = true
            }
        } catch (e: Exception) {
            // Some phones list the effect but refuse it; record without it.
            Log.w("AudioRecognizer", "Noise suppressor not available: $e")
            noiseSuppressor = null
        }
    }

    private fun releaseNoiseSuppressor() {
        try {
            noiseSuppressor?.release()
        } catch (_: Exception) {}
        noiseSuppressor = null
    }

    private suspend fun preloadModels() {
        modelRunner.preload(settings.modelRunConfiguration)
    }

    private fun expandSpaceIfAllowed(): Boolean {
        if(canExpandSpace) {
            // Allocate an extra 30 seconds
            val newSampleBuffer = FloatBuffer.allocate(floatSamples.capacity() + 16000 * 30)
            //Log.d("AudioRecognizer", "Allocating extra space: ${floatSamples.capacity() / 16000} -> ${newSampleBuffer.capacity() / 16000}")
            newSampleBuffer.put(floatSamples.array(), 0, floatSamples.capacity() - floatSamples.remaining())
            floatSamples = newSampleBuffer
            return true
        }
        return false
    }

    private suspend fun recordingJob(recorder: AudioRecord, vad: VadModel?) {
        hasTalked = false
        var anyNoiseAtAll = false

        val canMicBeBlocked = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (context.getSystemService(SensorPrivacyManager::class.java) as SensorPrivacyManager).supportsSensorToggle(
                SensorPrivacyManager.Sensors.MICROPHONE
            )
        } else {
            false
        }
        var isMicBlocked = false

        val vadSampleBuffer = ShortBuffer.allocate(480)
        var numConsecutiveNonSpeech = 0
        var numConsecutiveSpeech = 0
        // The VAD alone misses soft or noise-filtered speech, so auto-stop also asks the loudness check.
        val voiceEnergy = VoiceEnergy()
        var framesSinceVoice = 0
        var voiceFrames = 0

        val samples = ShortArray(1600)
        // Some mics give silent (all zero) buffers while they warm up.
        var heardRealAudio = false
        var chunksSinceSilencingCheck = 0
        // Not 0 when the user switched to another mic while dictating.
        var startPosition = floatSamples.position()

        fun takeIn(n: Int) {
            var hadVoice = vad == null
            for (i in 0 until n) {
                if (vad != null) {
                    vadSampleBuffer.put(samples[i])
                    if (!vadSampleBuffer.hasRemaining()) {
                        val isSpeech = vad.isSpeech(vadSampleBuffer.array())
                        val isLoudVoice = voiceEnergy.isVoice(vadSampleBuffer.array())
                        vadSampleBuffer.clear()

                        if (!isSpeech) {
                            numConsecutiveNonSpeech++
                            numConsecutiveSpeech = 0
                        } else {
                            numConsecutiveNonSpeech = 0
                            numConsecutiveSpeech++
                        }

                        if (isSpeech || isLoudVoice) {
                            framesSinceVoice = 0
                            voiceFrames++
                            hadVoice = true
                        } else {
                            framesSinceVoice++
                        }
                    }
                }
                floatSamples.put(samples[i].toFloat() / Short.MAX_VALUE.toFloat())
            }
            if (hadVoice) lastSpeechEndSample = floatSamples.position()
        }

        fun hasRoomFor(n: Int) = floatSamples.remaining() >= n || expandSpaceIfAllowed()

        while (isRecording) {
            yield()
            val nRead = recorder.read(samples, 0, 1600, AudioRecord.READ_BLOCKING)
            if (nRead <= 0) {
                // The mic failed mid-dictation: type what was said so far.
                stopByItself()
                return
            }
            yield()

            // Another app has the mic and Android sends silence, which must not count toward auto-stop.
            if (++chunksSinceSilencingCheck >= 10) {
                chunksSinceSilencingCheck = 0
                micSilenced = isSilencedNow(recorder)
            }
            if (micSilenced) {
                val wasHearing = heardRealAudio
                heardRealAudio = false
                framesSinceVoice = 0
                withContext(Dispatchers.Main) {
                    if (isRecording) {
                        if (wasHearing) listener.micTaken()
                        listener.updateMagnitude(0.0f, MagnitudeState.MIC_IN_USE)
                    }
                }
                continue
            }

            if (keepListeningAsked) {
                keepListeningAsked = false
                framesSinceVoice = 0
                startPosition = floatSamples.position()
            }

            val isRunningOutOfSpace = !hasRoomFor(nRead.coerceAtLeast(1600))

            val hasNotTalkedRecently = useVAD && if (hasTalked) {
                framesSinceVoice > AUTO_STOP_SILENCE_FRAMES
            } else {
                floatSamples.position() - startPosition > NOBODY_TALKED_SAMPLES
            }
            if (isRunningOutOfSpace || (hasNotTalkedRecently && isRecording)) {
                stoppedOnSilence = !isRunningOutOfSpace
                stopByItself()
                return
            }

            takeIn(nRead)
            if (!isRecording) break

            if (!heardRealAudio && hasRealAudio(samples, nRead)) {
                heardRealAudio = true
                withContext(Dispatchers.Main) {
                    listener.listening()
                }
            }

            // Don't set hasTalked if the start sound may still be playing, otherwise on some
            // devices the rms just explodes and `hasTalked` is always true
            val startSoundPassed = (floatSamples.position() > 16000 * 0.6)
            if (!startSoundPassed) {
                numConsecutiveSpeech = 0
                numConsecutiveNonSpeech = 0
                framesSinceVoice = 0
                voiceFrames = 0
            }

            val rms = sqrt(samples.sumOf { (it.toFloat() / Short.MAX_VALUE.toFloat()).pow(2).toDouble() } / samples.size).toFloat()

            val heardVoice = vad == null || voiceFrames >= MIN_VOICE_FRAMES
            if (startSoundPassed && ((rms > 0.01 && heardVoice) || (numConsecutiveSpeech > 8))) {
                hasTalked = true
            }

            if (segmenter != null && vad != null) {
                if (numConsecutiveNonSpeech == 0) livePauseHandled = false
                if (hasTalked && startSoundPassed && numConsecutiveNonSpeech >= LIVE_PAUSE_FRAMES) {
                    maybeStartLivePiece()
                }
            }

            if (rms > 0.0001) {
                anyNoiseAtAll = true
                isMicBlocked = false
            }

            // Check if mic is blocked
            val blockCheckTimePassed = (floatSamples.position() > 2 * 16000) // two seconds
            if (!anyNoiseAtAll && canMicBeBlocked && blockCheckTimePassed) {
                isMicBlocked = true
            }

            val magnitude = (1.0f - 0.1f.pow(24.0f * rms))

            val state = if (hasTalked) {
                MagnitudeState.TALKING
            } else if (isMicBlocked) {
                MagnitudeState.MIC_MAY_BE_BLOCKED
            } else {
                MagnitudeState.NOT_TALKED_YET
            }

            yield()
            withContext(Dispatchers.Main) {
                if (isRecording) listener.updateMagnitude(magnitude, state)
            }

            // Skip ahead as much as possible, in case we are behind (taking more than
            // 100ms to process 100ms)
            while (true) {
                yield()
                val nRead2 = recorder.read(
                    samples, 0, 1600, AudioRecord.READ_NON_BLOCKING
                )
                if (nRead2 <= 0) break
                if (!hasRoomFor(nRead2)) {
                    stopByItself()
                    return
                }
                takeIn(nRead2)
            }
        }

        // Stopped by hand: also take in what the mic had already heard, so the last word is whole.
        while (!micSilenced) {
            val n = recorder.read(samples, 0, 1600, AudioRecord.READ_NON_BLOCKING)
            if (n <= 0 || !hasRoomFor(n)) break
            takeIn(n)
        }
    }

    private suspend fun stopByItself() {
        yield()
        withContext(Dispatchers.Main) {
            if (isRecording) {
                listener.stoppedListening()
                finish()
            }
        }
    }

    private fun isSilencedNow(recorder: AudioRecord): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        return try {
            recorder.activeRecordingConfiguration?.isClientSilenced == true
        } catch (_: Exception) {
            false
        }
    }

    private fun watchForSilencing(recorder: AudioRecord) {
        stopWatchingForSilencing()
        micSilenced = isSilencedNow(recorder)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        try {
            val callback = object : AudioManager.AudioRecordingCallback() {
                override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>?) {
                    micSilenced = isSilencedNow(recorder)
                }
            }
            recorder.registerAudioRecordingCallback(context.mainExecutor, callback)
            recordingCallback = callback to recorder
        } catch (_: Exception) {}
    }

    private fun stopWatchingForSilencing() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            @Suppress("UNCHECKED_CAST")
            (recordingCallback as? Pair<AudioManager.AudioRecordingCallback, AudioRecord>)?.let { (cb, rec) ->
                try { rec.unregisterAudioRecordingCallback(cb) } catch (_: Exception) {}
            }
        }
        recordingCallback = null
        micSilenced = false
    }

    private fun hasRealAudio(samples: ShortArray, n: Int): Boolean {
        for (i in 0 until n) {
            if (samples[i].toInt() != 0) return true
        }
        return false
    }

    private fun createVad(): VadModel {
        return Vad.builder().setModel(Model.WEB_RTC_GMM).setMode(Mode.VERY_AGGRESSIVE)
            .setFrameSize(FrameSize.FRAME_SIZE_480).setSampleRate(SampleRate.SAMPLE_RATE_16K)
            .setSpeechDurationMs(150).setSilenceDurationMs(300).build()
    }

    @Throws(SecurityException::class)
    private fun createRecorderAndJob(preferBluetoothMic: Boolean): MicrophoneDeviceState {
        isRecording = false
        recorder?.stop()

        val bluetoothInfo = setCommunicationDevice(preferBluetoothMic)

        val task = {
            recorder?.release()

            val recorder = createAudioRecorder()

            recorder.startRecording()
            this.recorder = recorder
            watchForSilencing(recorder)

            isRecording = true

            recorderJob = lifecycleScope.launch {
                withContext(Dispatchers.Default) {
                    if(useVAD || liveSettings != null) {
                        createVad().use { vad ->
                            recordingJob(recorder, vad)
                        }
                    } else {
                        recordingJob(recorder, null)
                    }
                }
            }
        }

        micSwitchJob?.cancel()
        if(recorderJob != null) {
            micSwitchJob = lifecycleScope.launch {
                recorderJob?.cancelAndJoin()
                task()
            }
        } else {
            task()
        }


        return MicrophoneDeviceState(
            bluetoothAvailable = bluetoothInfo.first || isBluetoothAvailable(),
            bluetoothActive = bluetoothInfo.first,
            deviceName = bluetoothInfo.second,
            bluetoothPreferredByUser = settings.recordingConfiguration.preferBluetoothMic,
            setBluetooth = {
                listener.recordingStarted(createRecorderAndJob(it))
            }
        )
    }

    private fun startRecording() {
        segmenter = liveSettings?.let { LiveSegmenter(it.isOrdinaryWord, it.convert) }
        liveAudioStart = 0
        lastLiveRunEnd = -1
        livePauseHandled = false
        settleAsked = false
        settledAt = -1

        val device = try {
            createRecorderAndJob(settings.recordingConfiguration.preferBluetoothMic)
        } catch (e: SecurityException) {
            // It's possible we may have lost permission, so let's just ask for permission again
            clearCommunicationDevice()
            requestPermission()
            return
        }

        focusAudio()

        listener.recordingStarted(device)

        loadModelJob = lifecycleScope.launch {
            withContext(Dispatchers.Default) {
                try {
                    preloadModels()
                } catch(_: InvalidModelException) {
                    withContext(Dispatchers.Main) {
                        reset()
                        listener.modelLoadingFailed()
                    }
                }
            }
        }
    }

    private val runnerCallback: ModelInferenceCallback = object : ModelInferenceCallback {
        override fun updateStatus(state: InferenceState) {
            listener.decodingStatus(state)
        }

        override fun languageDetected(language: Language) {
            listener.languageDetected(language)
        }

        override fun partialResult(string: String) {
            if(isBlankResult(string)) return
            listener.partialResult(string)
        }
    }

    // Pieces transcribed while recording leave the recording screen as it is; their result goes
    // through liveText.
    private val quietCallback: ModelInferenceCallback = object : ModelInferenceCallback {
        override fun updateStatus(state: InferenceState) {}
        override fun languageDetected(language: Language) {}
        override fun partialResult(string: String) {}
    }

    @Volatile private var keepListeningAsked = false

    /** Starts the auto-stop countdown over, for while the user is busy with the keys. */
    fun keepListening() {
        keepListeningAsked = true
    }

    @Volatile private var settleAsked = false
    private var settledAt = -1

    /** Makes the shown text final: the audio behind it isn't transcribed again. */
    fun settleShownText() {
        settleAsked = true
    }

    private fun settleIfAsked(): Boolean {
        if (!settleAsked) return false
        settleAsked = false
        val alreadySettled = lastLiveRunEnd <= liveAudioStart
        if (!alreadySettled) {
            segmenter?.keepPending()
            liveAudioStart = lastLiveRunEnd
        }
        settledAt = liveAudioStart
        return !alreadySettled
    }

    private fun maybeStartLivePiece() {
        if (livePauseHandled) return
        if (liveJob?.isActive == true) return
        settleIfAsked()
        val start = liveAudioStart
        val end = floatSamples.position()
        if (lastSpeechEndSample <= max(start, lastLiveRunEnd)) return
        if (end - start < LIVE_MIN_PIECE_SAMPLES) return

        livePauseHandled = true
        val samples = floatSamples.array().sliceArray(start until end)
        val tooLong = end - start >= LIVE_MAX_PIECE_SAMPLES
        liveJob = lifecycleScope.launch(Dispatchers.Default) {
            runLivePiece(samples, end, tooLong)
        }
    }

    private suspend fun runLivePiece(samples: FloatArray, end: Int, keepAll: Boolean) {
        loadModelJob?.join()
        // The next piece or the final pass covers this audio again.
        val raw = transcribeOrNull(samples, quietCallback) ?: return
        if (raw.isEmpty() && !keepAll) return
        // This piece began with audio that is settled now; the next one starts after it.
        if (settleIfAsked()) {
            livePauseHandled = false
            return
        }
        val seg = segmenter ?: return
        val result = seg.onPiece(raw, final = keepAll)
        if (result.keptShown && lastLiveRunEnd > liveAudioStart) {
            // Only the audio behind the text already shown is settled; the rest is still to do.
            liveAudioStart = lastLiveRunEnd
        } else {
            lastLiveRunEnd = end
            if (result.advanceAudioStart) liveAudioStart = end
        }

        val display = seg.display()
        withContext(Dispatchers.Main) {
            listener.liveText(display)
        }
    }

    /** "" when Whisper heard nothing, null when it failed. */
    private suspend fun transcribeOrNull(samples: FloatArray, callback: ModelInferenceCallback): String? {
        val raw = try {
            modelRunner.run(
                samples,
                settings.modelRunConfiguration,
                decodingConfiguration,
                callback
            ).trim()
        } catch (e: InferenceCancelledException) {
            throw CancellationException("Transcribing was cancelled")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("AudioRecognizer", "Transcribing failed", e)
            return null
        }
        return if (isBlankResult(raw)) "" else raw
    }

    private fun speechEnd(): Int {
        // Auto-stop heard only silence at the end, so cutting it can't lose speech. A recording the
        // user stopped by hand is sent whole.
        val recordedSamples = floatSamples.position()
        return if (stoppedOnSilence && lastSpeechEndSample > 0) {
            min(recordedSamples, lastSpeechEndSample + SILENCE_KEPT_AFTER_SPEECH_SAMPLES)
        } else {
            recordedSamples
        }
    }

    private suspend fun runLiveFinal(seg: LiveSegmenter) {
        liveJob?.join()
        loadModelJob?.join()
        settleIfAsked()

        val start = liveAudioStart
        val endSample = speechEnd()
        val settledEnd = max(start, lastLiveRunEnd)
        val noNewSpeech = lastSpeechEndSample <= settledEnd
        val pieceCoversIt = lastLiveRunEnd >= start &&
                (stoppedOnSilence || endSample - lastLiveRunEnd < LIVE_TRUSTED_TAIL_SAMPLES)
        val nothingSaid = stoppedOnSilence && lastSpeechEndSample == 0

        // From silence alone, Whisper makes words up.
        val silentSinceSettled = noNewSpeech && start == settledAt

        if (nothingSaid || silentSinceSettled || (noNewSpeech && pieceCoversIt)) {
            seg.keepPending()
        } else if (endSample - start < LIVE_MIN_FINAL_SAMPLES) {
            seg.keepPending()
        } else {
            val raw = transcribeOrNull(floatSamples.array().sliceArray(start until endSample), finalCallback)
            val keptShown = if (raw == null) {
                seg.keepPending()
                true
            } else {
                seg.onPiece(raw, final = true).keptShown
            }
            // The shown text ends where the last piece did, so words said since are only in the audio.
            if (keptShown && settledEnd > start && endSample - settledEnd >= LIVE_MIN_FINAL_SAMPLES) {
                transcribeOrNull(floatSamples.array().sliceArray(settledEnd until endSample), finalCallback)
                    ?.let { seg.onPiece(it, final = true) }
            }
        }

        finishWith(seg.committed)
    }

    // Whisper's token-by-token partials start over with each piece, so showing them would make the
    // preview shrink and grow back.
    private val finalCallback: ModelInferenceCallback = object : ModelInferenceCallback {
        override fun updateStatus(state: InferenceState) = runnerCallback.updateStatus(state)
        override fun languageDetected(language: Language) = runnerCallback.languageDetected(language)
        override fun partialResult(string: String) {}
    }

    private suspend fun finishWith(text: String) {
        yield()
        lifecycleScope.launch {
            withContext(Dispatchers.Main) {
                yield()
                listener.finished(text)
            }
        }
    }

    private suspend fun runModel() {
        segmenter?.let {
            runLiveFinal(it)
            return
        }

        loadModelJob?.let {
            if (it.isActive) {
                println("Model was not finished loading...")
                it.join()
            }
        }

        val floatArray = floatSamples.array().sliceArray(0 until speechEnd())

        yield()
        val outputText = try {
             modelRunner.run(
                floatArray,
                settings.modelRunConfiguration,
                decodingConfiguration,
                runnerCallback
            ).trim()
        }catch(e: InferenceCancelledException) {
            yield()
            return
        }

        finishWith(if (isBlankResult(outputText)) "" else outputText)
    }

    private fun onFinishRecording() {
        if (!isRecording && !isSwitchingMic) {
            throw IllegalStateException("Should not call onFinishRecording when not recording")
        }
        micSwitchJob?.cancel()

        // The recording loop sees this, takes in what the mic has already heard, and ends.
        isRecording = false

        listener.processing()

        modelJob = lifecycleScope.launch {
            withTimeoutOrNull(STOP_WAIT_MS) { recorderJob?.join() }
            recorder?.stop()
            recorderJob?.join()
            withContext(Dispatchers.Default) {
                runModel()
            }
        }
    }
}