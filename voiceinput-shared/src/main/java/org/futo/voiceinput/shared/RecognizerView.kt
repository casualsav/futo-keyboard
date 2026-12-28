package org.futo.voiceinput.shared

import android.content.Context
import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.LifecycleCoroutineScope
import org.futo.voiceinput.shared.types.AudioRecognizerListener
import org.futo.voiceinput.shared.types.InferenceState
import org.futo.voiceinput.shared.types.Language
import org.futo.voiceinput.shared.types.MagnitudeState
import org.futo.voiceinput.shared.ui.BluetoothToggle
import org.futo.voiceinput.shared.ui.MicButton
import org.futo.voiceinput.shared.ui.MicrophoneDeviceState
import org.futo.voiceinput.shared.ui.VoiceStatus
import org.futo.voiceinput.shared.ui.listeningText
import org.futo.voiceinput.shared.whisper.DecodingConfiguration
import org.futo.voiceinput.shared.whisper.ModelManager
import org.futo.voiceinput.shared.whisper.MultiModelRunConfiguration

data class RecognizerViewSettings(
    val shouldShowVerboseFeedback: Boolean,
    val shouldAnimateBubble: Boolean,

    val modelRunConfiguration: MultiModelRunConfiguration,
    val decodingConfiguration: DecodingConfiguration,
    val recordingConfiguration: RecordingSettings,
    val liveTranscription: LiveTranscriptionSettings? = null
)

private val VerboseAnnotations = hashMapOf(
    InferenceState.ExtractingMel to R.string.extracting_features,
    InferenceState.LoadingModel to R.string.loading_model,
    InferenceState.Encoding to R.string.processing,
    InferenceState.DecodingLanguage to R.string.decoding,
    InferenceState.SwitchingModel to R.string.switching_model,
    InferenceState.DecodingStarted to R.string.decoding
)

private val DefaultAnnotations = hashMapOf(
    InferenceState.ExtractingMel to R.string.processing,
    InferenceState.LoadingModel to R.string.processing,
    InferenceState.Encoding to R.string.processing,
    InferenceState.DecodingLanguage to R.string.processing,
    InferenceState.SwitchingModel to R.string.switching_model,
    InferenceState.DecodingStarted to R.string.processing
)

interface RecognizerViewListener {
    fun cancelled()

    fun recordingStarted(device: MicrophoneDeviceState)

    fun finished(result: String)

    fun partialResult(result: String)

    fun liveText(display: String) {}

    fun listening() {}
    fun micTaken() {}

    fun stoppedListening() {}

    // Return true if a permission modal was shown, otherwise return false
    fun requestPermission(onGranted: () -> Unit, onRejected: () -> Unit): Boolean

    fun openSettings()
}

class RecognizerView(
    private val context: Context,
    private val listener: RecognizerViewListener,
    private val settings: RecognizerViewSettings,
    lifecycleScope: LifecycleCoroutineScope,
    modelManager: ModelManager
) {
    private val magnitudeState = mutableFloatStateOf(0.0f)
    private val statusState = mutableStateOf(MagnitudeState.NOT_TALKED_YET)

    enum class CurrentView {
        Busy, Listening, PermissionError, ModelError
    }

    private val busyText = mutableStateOf("")
    private val currentViewState = mutableStateOf(CurrentView.Busy)

    private val currentDeviceState = mutableStateOf(MicrophoneDeviceState(
        bluetoothAvailable = false,
        bluetoothActive = false,
        setBluetooth = { },
        deviceName = "",
        bluetoothPreferredByUser = false
    ))

    /** What is going on, in words. A tap stops listening, or helps with what went wrong. */
    @Composable
    fun Status(rowScope: RowScope) {
        with(rowScope) {
            when (currentViewState.value) {
                CurrentView.Busy -> VoiceStatus(busyText.value) { }
                CurrentView.Listening ->
                    VoiceStatus(listeningText(statusState.value, currentDeviceState.value)) { finish() }
                CurrentView.PermissionError ->
                    VoiceStatus(stringResource(R.string.grant_microphone_permission_to_use_voice_input)) {
                        recognizer.openPermissionSettings()
                    }
                CurrentView.ModelError ->
                    VoiceStatus(stringResource(R.string.model_load_error)) { listener.openSettings() }
            }
        }
    }

    @Composable
    fun Buttons(@DrawableRes micIcon: Int) {
        val listening = currentViewState.value == CurrentView.Listening
        Row {
            if (listening && currentDeviceState.value.bluetoothAvailable) BluetoothToggle(currentDeviceState.value)
            MicButton(micIcon, magnitudeState, onStop = if (listening) ({ finish() }) else null)
        }
    }

    val hasFailed: Boolean
        get() = currentViewState.value == CurrentView.PermissionError || currentViewState.value == CurrentView.ModelError

    fun finish() {
        recognizer.finish()
    }

    fun settleShownText() {
        recognizer.settleShownText()
    }

    fun keepListening() {
        recognizer.keepListening()
    }

    fun finishAfterClosing(): Boolean = recognizer.finishAfterClosing()

    fun cancel() {
        recognizer.cancel()
    }

    private val audioRecognizerListener = object : AudioRecognizerListener {
        override fun cancelled() {
            listener.cancelled()
        }

        override fun finished(result: String) {
            listener.finished(result)
        }

        override fun languageDetected(language: Language) {
            // TODO
        }

        override fun modelLoadingFailed() {
            listener.cancelled()
            currentViewState.value = CurrentView.ModelError
        }

        override fun partialResult(result: String) {
            listener.partialResult(result)
        }


        override fun liveText(display: String) {
            listener.liveText(display)
        }

        override fun micTaken() {
            listener.micTaken()
        }

        override fun listening() {
            listener.listening()
        }

        override fun stoppedListening() {
            listener.stoppedListening()
        }

        override fun decodingStatus(status: InferenceState) {
            val text = context.getString(
                when (settings.shouldShowVerboseFeedback) {
                    true -> VerboseAnnotations[status]!!
                    false -> DefaultAnnotations[status]!!
                }
            )

            busyText.value = text
            currentViewState.value = CurrentView.Busy
        }

        override fun loading() {
            busyText.value = context.getString(R.string.initializing)
            currentViewState.value = CurrentView.Busy
        }

        override fun needPermission(onResult: (Boolean) -> Unit) {
            val shown = listener.requestPermission(
                onGranted = {
                    onResult(true)
                },
                onRejected = {
                    onResult(false)
                    currentViewState.value = CurrentView.PermissionError
                }
            )

            if(!shown) {
                currentViewState.value = CurrentView.PermissionError
            }
        }

        override fun recordingStarted(device: MicrophoneDeviceState) {
            updateMagnitude(0.0f, MagnitudeState.NOT_TALKED_YET)
            currentDeviceState.value = device
            listener.recordingStarted(device)
        }

        override fun updateMagnitude(magnitude: Float, state: MagnitudeState) {
            if(settings.shouldAnimateBubble) magnitudeState.floatValue = magnitude
            statusState.value = state
            currentViewState.value = CurrentView.Listening
        }

        override fun processing() {
            busyText.value = context.getString(R.string.processing)
            currentViewState.value = CurrentView.Busy
        }
    }

    private val recognizer: AudioRecognizer = AudioRecognizer(
        context = context,
        lifecycleScope = lifecycleScope,
        modelManager = modelManager,
        listener = audioRecognizerListener,
        settings = AudioRecognizerSettings(
            modelRunConfiguration = settings.modelRunConfiguration,
            decodingConfiguration = settings.decodingConfiguration,
            recordingConfiguration = settings.recordingConfiguration,
            liveTranscription = settings.liveTranscription
        )
    )

    fun reset() {
        recognizer.reset()
    }

    fun start() {
        recognizer.start()
    }

    fun setGlossary(glossary: List<String>) {
        recognizer.setGlossary(glossary)
    }
}
