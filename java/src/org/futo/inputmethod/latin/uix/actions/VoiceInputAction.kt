package org.futo.inputmethod.latin.uix.actions

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.futo.inputmethod.latin.ATLCompat
import org.futo.inputmethod.latin.R
import org.futo.inputmethod.latin.common.Constants
import org.futo.inputmethod.latin.uix.ANIMATE_BUBBLE
import org.futo.inputmethod.latin.uix.AUDIO_FOCUS
import org.futo.inputmethod.latin.uix.Action
import org.futo.inputmethod.latin.uix.ActionWindow
import org.futo.inputmethod.latin.uix.CAN_EXPAND_SPACE
import org.futo.inputmethod.latin.uix.CloseResult
import org.futo.inputmethod.latin.uix.DISALLOW_SYMBOLS
import org.futo.inputmethod.latin.uix.SPOKEN_PUNCTUATION_ONLY
import org.futo.inputmethod.latin.uix.LIVE_VOICE_TYPING
import org.futo.inputmethod.latin.uix.BUZZ_WHEN_LISTENING
import org.futo.inputmethod.latin.uix.SUPPRESS_MIC_NOISE
import org.futo.inputmethod.latin.uix.utils.SpokenPunctuation
import org.futo.inputmethod.latin.uix.utils.LiveTextRecovery
import org.futo.voiceinput.shared.LiveTranscriptionSettings
import org.futo.inputmethod.latin.uix.VoiceEditTracker
import org.futo.inputmethod.latin.uix.ENABLE_SOUND
import org.futo.inputmethod.latin.uix.KeyboardManagerForAction
import org.futo.inputmethod.latin.uix.PREFER_BLUETOOTH
import org.futo.inputmethod.latin.uix.PersistentActionState
import org.futo.inputmethod.latin.uix.ResourceHelper
import org.futo.inputmethod.latin.uix.USE_PERSONAL_DICT
import org.futo.inputmethod.latin.uix.USE_VAD_AUTOSTOP
import org.futo.inputmethod.latin.uix.VERBOSE_PROGRESS
import org.futo.inputmethod.latin.uix.getSetting
import org.futo.inputmethod.latin.uix.setSetting
import org.futo.inputmethod.latin.uix.settings.SettingsActivity
import org.futo.inputmethod.latin.uix.utils.ModelOutputSanitizer
import org.futo.inputmethod.latin.uix.utils.TextContext
import org.futo.inputmethod.latin.uix.utils.VoiceGlossary
import org.futo.inputmethod.latin.xlm.UserDictionaryObserver
import org.futo.inputmethod.updates.openURI
import org.futo.voiceinput.shared.ModelDoesNotExistException
import org.futo.voiceinput.shared.RecognizerView
import org.futo.voiceinput.shared.RecognizerViewListener
import org.futo.voiceinput.shared.RecognizerViewSettings
import org.futo.voiceinput.shared.RecordingSettings
import org.futo.voiceinput.shared.SoundPlayer
import org.futo.voiceinput.shared.types.Language
import org.futo.voiceinput.shared.types.ModelLoader
import org.futo.voiceinput.shared.types.getLanguageFromWhisperString
import org.futo.voiceinput.shared.ui.MicrophoneDeviceState
import org.futo.voiceinput.shared.ui.VoiceStatus
import org.futo.voiceinput.shared.whisper.DecodingConfiguration
import org.futo.voiceinput.shared.whisper.ModelManager
import org.futo.voiceinput.shared.whisper.MultiModelRunConfiguration
import java.util.Locale

val SystemVoiceInputAction = Action(
    icon = R.drawable.mic_fill,
    name = R.string.action_system_voice_input_title,
    simplePressImpl = { it, _ ->
        it.triggerSystemVoiceInput()
    },
    persistentState = null,
    windowImpl = null,
    shownInEditor = false
)


@Composable
private fun noModelText(locale: Locale): String = stringResource(
    R.string.action_voice_input_no_model_for_language_x_installed, locale.getDisplayName(locale))

private fun Context.openVoiceModels() = openURI("https://keyboard.futo.tech/voice-input-models", true)

@Composable
fun NoModelInstalled(locale: Locale) {
    val context = LocalContext.current
    Box(modifier = Modifier
        .fillMaxSize()
        .clickable(
            enabled = true,
            onClickLabel = null,
            onClick = { context.openVoiceModels() },
            role = null,
            indication = null,
            interactionSource = remember { MutableInteractionSource() })) {
        Text(
            noModelText(locale), modifier = Modifier
                .align(Alignment.Center)
                .padding(8.dp), textAlign = TextAlign.Center)
    }
}

class VoiceInputPersistentState(val manager: KeyboardManagerForAction) : PersistentActionState {
    val modelManager = ModelManager(manager.getContext())
    val soundPlayer: SoundPlayer? = if(ATLCompat.IsATL) null else SoundPlayer(manager.getContext())
    val userDictionaryObserver = UserDictionaryObserver(manager.getContext())

    override suspend fun cleanUp() {
        modelManager.cleanUp()
    }

    override fun close() {
        runBlocking { modelManager.cleanUp() }
        userDictionaryObserver.unregister()
    }
}

/** Some apps empty the field only once their server has the message, seconds after the press. */
private const val SLOW_SEND_MS = 3000L

/** Words that are ready while the user types wait for a pause this long, so they don't land inside a word. */
private const val TYPING_PAUSE_MS = 1000L

/** Less than what is read of a field, as a long dictation can be longer than that. */
private const val SHOWN_CHARS_CHECKED = 500

/** From a finger touching Send to the app having read the field. */
private const val TAP_MS = 250L

private class VoiceInputActionWindow(
    val manager: KeyboardManagerForAction, val state: VoiceInputPersistentState,
    val model: ModelLoader, val locales: List<Locale>
) : ActionWindow(), RecognizerViewListener {
    val context = manager.getContext()

    private var shouldPlaySounds: Boolean = false
    private val spokenPunctuationOnly: Boolean = context.getSetting(SPOKEN_PUNCTUATION_ONLY)
    private val liveTyping: Boolean = context.getSetting(LIVE_VOICE_TYPING)
    private val buzzWhenListening: Boolean = context.getSetting(BUZZ_WHEN_LISTENING)

    private var liveDisplay = ""

    // Live pieces already had the fixes applied, in loadSettings.
    private fun sanitizeForInput(text: String, around: TextContext): String {
        return ModelOutputSanitizer.sanitize(
            if (liveTyping) text else VoiceEditTracker.applyFixes(context, text, spokenPunctuationOnly),
            around, spokenPunctuationOnly, alreadyConverted = liveTyping,
            isOrdinaryWord = manager::isUsuallyLowercase)
    }

    private fun loadSettings(): RecognizerViewSettings {
        val enableSound = context.getSetting(ENABLE_SOUND)
        val verboseFeedback = false//context.getSetting(VERBOSE_PROGRESS)
        val disallowSymbols = context.getSetting(DISALLOW_SYMBOLS)
        val useBluetoothAudio = context.getSetting(PREFER_BLUETOOTH)
        val requestAudioFocus = context.getSetting(AUDIO_FOCUS)
        val canExpandSpace = context.getSetting(CAN_EXPAND_SPACE)
        val useVAD = context.getSetting(USE_VAD_AUTOSTOP)
        val animateBubble = context.getSetting(ANIMATE_BUBBLE)

        val primaryModel = model
        val languageSpecificModels = mutableMapOf<Language, ModelLoader>()
        val allowedLanguages = locales.mapNotNull { getLanguageFromWhisperString(it.language) }.toSet()

        shouldPlaySounds = enableSound

        return RecognizerViewSettings(
            shouldShowVerboseFeedback = verboseFeedback,
            shouldAnimateBubble = animateBubble,
            modelRunConfiguration = MultiModelRunConfiguration(
                primaryModel = primaryModel,
                languageSpecificModels = languageSpecificModels
            ),
            decodingConfiguration = DecodingConfiguration(
                // Built once the mic is open (see buildGlossary), so it doesn't delay recording.
                glossary = emptyList(),
                languages = allowedLanguages,
                suppressSymbols = disallowSymbols
            ),
            recordingConfiguration = RecordingSettings(
                preferBluetoothMic = useBluetoothAudio,
                requestAudioFocus = requestAudioFocus,
                canExpandSpace = canExpandSpace,
                useVADAutoStop = useVAD,
                suppressNoise = context.getSetting(SUPPRESS_MIC_NOISE)
            ),
            liveTranscription = if (liveTyping) LiveTranscriptionSettings(
                convert = {
                    val fixed = VoiceEditTracker.applyFixes(context, it, spokenPunctuationOnly)
                    if (spokenPunctuationOnly) SpokenPunctuation.apply(fixed) else fixed
                },
                isOrdinaryWord = manager::isUsuallyLowercase
            ) else null
        )
    }

    private fun buildGlossary(): List<String> {
        val dictionaryWords = if(context.getSetting(USE_PERSONAL_DICT)) {
            state.userDictionaryObserver.getWords(locales).filter { it.shortcut.isNullOrEmpty() }.map { it.word }
        } else {
            emptyList()
        }
        // First in line, as these are the words Whisper gets wrong.
        val learnedWords = VoiceEditTracker.learnedWords(context)
        return VoiceGlossary.select(
            dictionaryWords = learnedWords + dictionaryWords,
            alwaysInclude = if(spokenPunctuationOnly) VoiceGlossary.SPOKEN_PUNCTUATION_WORDS else emptyList()
        )
    }

    private var recognizerView: MutableState<RecognizerView?> = mutableStateOf(null)
    private var modelException: MutableState<ModelDoesNotExistException?> = mutableStateOf(null)

    private val initJob = manager.getLifecycleScope().launch(Dispatchers.Default) {
        yield()
        val settings = loadSettings()

        yield()
        val recognizerView = try {
            RecognizerView(
                context = manager.getContext(),
                listener = this@VoiceInputActionWindow,
                settings = settings,
                lifecycleScope = manager.getLifecycleScope(),
                modelManager = state.modelManager
            )
        } catch(e: ModelDoesNotExistException) {
            modelException.value = e
            return@launch
        }

        this@VoiceInputActionWindow.recognizerView.value = recognizerView

        //yield()
        recognizerView.reset()

        //yield()
        recognizerView.start()

        recognizerView.setGlossary(buildGlossary())
    }

    private var inputTransaction = manager.createInputTransaction()
    init { manager.rememberField(true) }

    // From before the first words were written: taking the field back must not change it.
    private var startContext = inputTransaction.textContext

    private var liveShown = ""
    private var liveLeftInField = ""

    /** [saidAndShown] from when [liveLeftInField] was found. */
    private var saidAndLeft = ""

    /** All that was said up to what the field shows, as it came from the recognizer. */
    private var saidAndShown = ""

    /** The part of it that is no longer voice typing's to change: the user sent it, or typed after it. */
    private var settled = ""

    private var lastShownAt = 0L
    private var lastTouchOutside: Long? = null

    /** What an app that empties the field late has sent: [saidAndShown] from when Send was pressed. */
    private var saidAtTouch: String? = null

    private var touchJob: Job? = null
    init {
        manager.setTouchOutsideListener {
            lastTouchOutside = SystemClock.uptimeMillis()
            saidAtTouch = null
            touchJob?.cancel()
            touchJob = manager.getLifecycleScope().launch(Dispatchers.Main) {
                delay(TAP_MS)
                saidAtTouch = saidAndShown
                // The field may be emptied, or its replacement arrive, only after a while.
                while (SystemClock.uptimeMillis() - (lastTouchOutside ?: 0) < SLOW_SEND_MS) {
                    settleIfSent()
                    delay(TAP_MS)
                }
            }
        }
    }

    private var lastTypedAt = 0L
    private var typedLast by mutableStateOf(false)
    private var waitingToShow: Job? = null
    init {
        manager.setTypingListener {
            lastTypedAt = SystemClock.uptimeMillis()
            typedLast = true
            recognizerView.value?.keepListening()
            leaveShownText()
        }
    }

    /** So that the keys work on the shown words as on any other text. */
    private fun leaveShownText() {
        settleIfSent()
        if (!inputTransaction.isActive) return
        if (liveShown.isNotEmpty()) {
            settled = saidAndShown
            recognizerView.value?.settleShownText()
            followEdits(liveShown)
        }
        letGoOfField()
    }

    private fun letGoOfField() {
        liveShown = ""
        liveLeftInField = ""
        seenInField = false
        inputTransaction.leave()
    }

    private fun followEdits(typed: String) {
        val around = inputTransaction.learningContext ?: return
        VoiceEditTracker.onVoiceTyped(context, manager.getLifecycleScope(), typed,
            before = around.beforeCursor?.toString() ?: "", after = around.afterCursor?.toString() ?: "")
    }

    /** Some editors never say what they hold, and must not be taken for emptied ones. */
    private var seenInField = false

    /**
     * An app empties the field when the user presses its Send, and what was sent must not be typed
     * again. Without a recent touch, the app lost the text by itself and it is written again.
     * True when all that was shown has been sent.
     */
    private fun noticeEmptiedField(): Boolean {
        if (liveShown.isBlank() || !seenInField) return false
        val field = manager.readField(liveShown.length + 1)
        if (field.beforeCursor?.isBlank() != true || field.afterCursor?.isBlank() != true) return false
        val touchedAt = lastTouchOutside
        val isSend = touchedAt != null && touchedAt >= lastShownAt - SLOW_SEND_MS
        if (isSend) settled = saidAtTouch ?: saidAndShown
        letGoOfField()
        return isSend && settled == saidAndShown
    }

    /** Not for when new words have arrived: their audio would count as sent too. */
    private fun settleIfSent() {
        if (noticeEmptiedField()) recognizerView.value?.settleShownText()
    }

    /** Takes the field back first if the app restarted it; see [LiveTextRecovery]. */
    private fun writeLive(said: String, final: Boolean): String {
        // Once closed, the field in use may be another app's.
        if (!closed) noticeEmptiedField()
        if (liveShown.isEmpty()) {
            startContext = if (closed) inputTransaction.textContext
                else manager.readField(Constants.VOICE_INPUT_CONTEXT_SIZE)
        }
        val message = messageAfter(settled, said, startContext)
        if (message.isEmpty() && liveShown.isEmpty()) {
            if (final) letGoOfField()
            return ""
        }
        if (!inputTransaction.isActive) {
            val newTransaction = try { manager.createInputTransaction() } catch (e: Exception) { null }
            if (newTransaction != null) {
                inputTransaction = newTransaction
                liveLeftInField = findLeftInField()
                saidAndLeft = saidAndShown
            }
        }
        // Words left as plain text can't be taken back, so "scratch that" works on those after them.
        val keepsLeftText = liveLeftInField.isNotEmpty() && spokenPunctuationOnly &&
            SpokenPunctuation.takesBack(LiveTextRecovery.newWords(settled, said, null))
        val toWrite = if (keepsLeftText) {
            messageAfter(saidAndLeft, said, inputTransaction.textContext)
        } else {
            LiveTextRecovery.remainder(liveLeftInField, message)
        }
        val shown = if (keepsLeftText) liveLeftInField + toWrite else message
        if (final) {
            inputTransaction.commit(toWrite)
        } else if (inputTransaction.updatePartial(toWrite)) {
            liveShown = shown
            saidAndShown = said
            typedLast = false
            lastShownAt = SystemClock.uptimeMillis()
            seenInField = manager.readField(shown.length + 1).beforeCursor?.isNotBlank() == true
        }
        return shown
    }

    private fun messageAfter(settled: String, said: String, around: TextContext): String = sanitizeForInput(
        LiveTextRecovery.newWords(settled, said, around.beforeCursor?.toString()), around)

    private fun findLeftInField(): String {
        if (!seenInField) return liveShown
        val field = manager.readField(liveShown.length + Constants.EDITOR_CONTENTS_CACHE_SIZE)
        return LiveTextRecovery.leftInField(
            field.beforeCursor?.toString() ?: "", field.afterCursor?.toString() ?: "", liveShown)
    }

    /** Late words are safe to add only right after the shown ones. */
    private fun followsShownText(beforeCursor: CharSequence?): Boolean = liveShown.isBlank() || seenInField &&
        beforeCursor?.trimEnd()?.endsWith(liveShown.trimEnd().takeLast(SHOWN_CHARS_CHECKED)) == true

    @Composable
    override fun windowName(): String {
        return stringResource(R.string.action_voice_input_title)
    }

    @Composable
    override fun WindowContents(keyboardShown: Boolean) {
        recognizerView.value?.Buttons(R.drawable.mic_fill)
    }

    @Composable
    override fun WindowTitleBar(rowScope: RowScope) {
        with(rowScope) {
            val recognizer = recognizerView.value
            when {
                modelException.value != null -> VoiceStatus(
                    noModelText(locales.firstOrNull() ?: Locale.ROOT)
                ) { context.openVoiceModels() }
                recognizer != null -> recognizer.Status(this)
                else -> Spacer(Modifier.weight(1.0f))
            }
        }
    }

    override val replacesActionBar: Boolean get() = true
    override val showsSuggestions: Boolean get() = typedLast

    override fun onActionPressedAgain(): Boolean {
        val recognizer = recognizerView.value ?: return false
        if (recognizer.hasFailed) return false
        recognizer.finish()
        return true
    }

    private var closed = false
    private var finalWritten = false
    private var typesLate = false
    override fun close(): CloseResult {
        manager.setTouchOutsideListener(null)
        manager.setTypingListener(null)
        touchJob?.cancel()
        val hasWordsToShow = waitingToShow?.isActive == true
        val hasLeftField = manager.hasLeftField()
        waitingToShow?.cancel()
        if (hasWordsToShow && !hasLeftField) writeLive(liveDisplay, final = false)
        settleIfSent()
        inputTransaction.cancel()
        runBlocking { initJob.cancelAndJoin() }

        closed = true

        if (liveTyping && !finalWritten) {
            val late = manager.createLateInputTransaction()
            manager.rememberField(false)
            if (followsShownText(late.textContext.beforeCursor)) {
                typesLate = true
                inputTransaction = late
                liveLeftInField = liveShown
                saidAndLeft = saidAndShown
                if (recognizerView.value?.finishAfterClosing() == true) return CloseResult.Default
                if (hasWordsToShow && hasLeftField) writeLive(liveDisplay, final = true)
            }
            late.cancel()
        }
        manager.rememberField(false)

        recognizerView.value?.cancel()
        return CloseResult.Default
    }

    private var wasFinished = false
    private var cancelPlayed = false
    override fun cancelled() {
        if (!wasFinished) {
            if (shouldPlaySounds && !cancelPlayed) {
                state.soundPlayer?.playCancelSound()
                cancelPlayed = true
            }
            // Live text already shown stays in the field.
            inputTransaction.cancel()
        }
    }

    override fun recordingStarted(device: MicrophoneDeviceState) {
        // The start sound plays before the mic is ready, so the buzz replaces it.
        if (shouldPlaySounds && !buzzWhenListening) {
            state.soundPlayer?.playStartSound()
        }

        // Only set the setting if bluetooth is available, else it would reset the setting
        // every time it's used without a bluetooth device connected.
        if(device.bluetoothAvailable) {
            manager.getLifecycleScope().launch {
                context.setSetting(PREFER_BLUETOOTH, device.bluetoothActive)
            }
        }
    }

    override fun finished(result: String) {
        wasFinished = true

        manager.getLifecycleScope().launch(Dispatchers.Main) {
            if (closed && !typesLate) return@launch
            // A blank final pass must not take back what was shown.
            val text = if (liveTyping && result.isBlank() && liveDisplay.isNotBlank()) liveDisplay else result
            waitingToShow?.cancel()
            val typed = writeLive(text, final = true)
            finalWritten = true
            if (closed) return@launch
            if (typed.isNotEmpty()) followEdits(typed)
            manager.announce(typed.trim())
            manager.closeActionWindow()
        }
    }

    override fun partialResult(result: String) {
        if (liveTyping) return
        manager.getLifecycleScope().launch(Dispatchers.Main) {
            if (wasFinished || closed) return@launch
            writeLive(result, final = false)
        }
    }

    override fun liveText(display: String) {
        manager.getLifecycleScope().launch(Dispatchers.Main) {
            if (wasFinished) return@launch
            liveDisplay = display
            if (closed) return@launch
            showOncePaused()
        }
    }

    private fun showOncePaused() {
        if (waitingToShow?.isActive == true) return
        waitingToShow = manager.getLifecycleScope().launch(Dispatchers.Main.immediate) {
            while (true) {
                val wait = lastTypedAt + TYPING_PAUSE_MS - SystemClock.uptimeMillis()
                if (wait <= 0) break
                delay(wait)
            }
            writeLive(liveDisplay, final = false)
        }
    }

    private fun vibrator(): Vibrator? = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }?.takeIf { it.hasVibrator() }
    } catch (_: Exception) {
        null
    }

    private var buzzed = false
    override fun micTaken() {
        // So it buzzes again once the mic is back.
        buzzed = false
    }

    override fun listening() {
        if (!buzzWhenListening || buzzed) return
        buzzed = true
        try {
            val vibrator = vibrator() ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createOneShot(40, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(40)
            }
        } catch (_: Exception) {
        }
    }

    // Two light taps, unlike the single start buzz, so a stop while still talking is noticed.
    override fun stoppedListening() {
        if (!buzzWhenListening) return
        try {
            val vibrator = vibrator() ?: return
            val timings = longArrayOf(0, 20, 90, 20)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (vibrator.hasAmplitudeControl()) {
                    vibrator.vibrate(VibrationEffect.createWaveform(timings, intArrayOf(0, 90, 0, 90), -1))
                } else {
                    vibrator.vibrate(VibrationEffect.createWaveform(timings, -1))
                }
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(timings, -1)
            }
        } catch (_: Exception) {
        }
    }

    override fun requestPermission(onGranted: () -> Unit, onRejected: () -> Unit): Boolean {
        return false
    }

    override fun openSettings() {
        SettingsActivity.openToNavDest(context, "languages")
    }
}

private class VoiceInputNoModelWindow(val locale: Locale) : ActionWindow() {
    @Composable
    override fun windowName(): String {
        return stringResource(R.string.action_voice_input_title)
    }

    @Composable
    override fun WindowContents(keyboardShown: Boolean) {
        NoModelInstalled(locale)
    }
}

val VoiceInputAction = Action(icon = R.drawable.mic_fill,
    name = R.string.action_voice_input_title,
    simplePressImpl = null,
    keepScreenAwake = true,
    persistentState = { VoiceInputPersistentState(it) },
    windowImpl = { manager, persistentState ->
        val locales = manager.getActiveLocales()

        val model = ResourceHelper.tryFindingVoiceInputModelForLocale(manager.getContext(), locales.firstOrNull() ?: Locale.ROOT)

        if(model == null) {
            VoiceInputNoModelWindow(locales.firstOrNull() ?: Locale.ROOT)
        } else {
            VoiceInputActionWindow(
                manager = manager, state = persistentState as VoiceInputPersistentState,
                locales = locales, model = model
            )
        }
    }
)
/** The mic buzzes once it is listening, so its key-press buzz is skipped to leave only one. */
object VoiceInputPressFeedback {
    @JvmStatic
    fun skipPressBuzz(context: Context, action: Action): Boolean =
        action == VoiceInputAction &&
                ActionRegistry.getActionOverride(context, action) == VoiceInputAction &&
                context.getSetting(BUZZ_WHEN_LISTENING)

    @JvmStatic
    fun skipPressBuzzForCode(context: Context, code: Int): Boolean =
        code == VoiceInputAction.keyCode && skipPressBuzz(context, VoiceInputAction)
}
