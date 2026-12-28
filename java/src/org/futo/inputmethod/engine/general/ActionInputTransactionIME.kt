package org.futo.inputmethod.engine.general

import android.view.inputmethod.EditorInfo
import org.futo.inputmethod.engine.IMEHelper
import org.futo.inputmethod.engine.IMEInterface
import org.futo.inputmethod.event.Event
import org.futo.inputmethod.latin.InputConnectionInternalComposingWrapper
import org.futo.inputmethod.latin.SupportsNonComposing
import org.futo.inputmethod.latin.VoiceInputAlternativeIC
import org.futo.inputmethod.latin.VoiceInputAlternativeICComposing
import org.futo.inputmethod.latin.common.Constants
import org.futo.inputmethod.latin.common.InputPointers
import org.futo.inputmethod.latin.settings.Settings
import org.futo.inputmethod.latin.uix.ActionInputTransaction
import org.futo.inputmethod.latin.uix.VoiceEditTracker
import org.futo.inputmethod.latin.uix.getSetting
import org.futo.inputmethod.latin.uix.utils.TextContext
import org.futo.inputmethod.latin.utils.CapsModeUtils
import org.futo.inputmethod.v2keyboard.KeyboardLayoutSetV2

/** [typingIme] is the one that types once this has ended. */
class ActionInputTransactionIME(val helper: IMEHelper, private val typingIme: IMEInterface) : IMEInterface, ActionInputTransaction {
    val useComposingMode = run {
        val inputType = helper.getCurrentEditorInfo()?.inputType ?: 0
        val inputClass = inputType and EditorInfo.TYPE_MASK_CLASS
        inputClass == EditorInfo.TYPE_CLASS_TEXT
    }

    private val target = helper.getCurrentInputConnection()

    /** False once the app has restarted the field; what is written here then goes nowhere. */
    fun isConnected(): Boolean = helper.getCurrentInputConnection() === target

    val ic = if(helper.context.getSetting(VoiceInputAlternativeIC) && SupportsNonComposing && useComposingMode) {
        InputConnectionInternalComposingWrapper(
            helper.context.getSetting(VoiceInputAlternativeICComposing),
            true,
            target)
    } else {
        target
    }

    override fun onCreate() {}
    override fun onDestroy() {}
    override fun onDeviceUnlocked() {}
    override fun onStartInput() {}
    override fun onOrientationChanged() {}
    override fun onFinishInput() {}
    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        composingSpanStart: Int,
        composingSpanEnd: Int
    ) {
        if(ic is InputConnectionInternalComposingWrapper) {
            if(!ic.mightBeBelated(oldSelStart, oldSelEnd, newSelStart, newSelEnd)) {
                ic.cursorUpdated(oldSelStart, oldSelEnd, newSelStart, newSelEnd)
            }
        }
    }

    override fun isGestureHandlingAvailable(): Boolean = typingIme.isGestureHandlingAvailable()
    override fun getStateHint(imeHint: String?) = typingIme.getStateHint(imeHint)

    private fun endsInWord(): Boolean = partialText.isNotEmpty() && !partialText.last().isWhitespace()

    /** For the word that would be typed after the shown ones. */
    override fun getCurrentAutoCapsState(): Int {
        if (!Settings.getInstance().current.mAutoCap) return Constants.TextUtils.CAP_MODE_OFF
        val inputType = helper.getCurrentEditorInfo()?.inputType ?: return Constants.TextUtils.CAP_MODE_OFF
        val before = ic?.getTextBeforeCursor(Constants.VOICE_INPUT_CONTEXT_SIZE, 0)
            ?: return Constants.TextUtils.CAP_MODE_OFF
        return CapsModeUtils.getCapsMode(
            before, inputType, Settings.getInstance().current.mSpacingAndPunctuations, endsInWord())
    }

    /** Typing ends this before it gets here, so only the keys that run an action are left. */
    override fun onEvent(event: Event) {
        when (val code = event.mKeyCode) {
            in Constants.CODE_ACTION_0..Constants.CODE_ACTION_MAX ->
                helper.triggerAction(code - Constants.CODE_ACTION_0, false)
            in Constants.CODE_ALT_ACTION_0..Constants.CODE_ALT_ACTION_MAX ->
                helper.triggerAction(code - Constants.CODE_ALT_ACTION_0, true)
        }
    }
    override fun onStartBatchInput() {}
    override fun onUpdateBatchInput(batchPointers: InputPointers?) {}
    override fun onEndBatchInput(batchPointers: InputPointers?) {}
    override fun onCancelBatchInput() {}
    override fun onCancelInput() {}
    override fun onFinishSlidingInput() {}
    override fun onCustomRequest(requestCode: Int): Boolean = false
    override fun onMovePointer(steps: Int, stepOverWords: Boolean, select: Boolean?) {}
    override fun onMoveDeletePointer(steps: Int) {}
    override fun onUpWithDeletePointerActive() {}
    override fun onUpWithPointerActive() {}
    override fun onSwipeLanguage(direction: Int) {}
    override fun onMovingCursorLockEvent(canMoveCursor: Boolean) {}
    override fun clearUserHistoryDictionaries() {}
    override fun requestSuggestionRefresh() {}
    override fun onLayoutUpdated(layout: KeyboardLayoutSetV2) { }

    override val textContext: TextContext = TextContext(
        beforeCursor = ic?.getTextBeforeCursor(Constants.VOICE_INPUT_CONTEXT_SIZE, 0),
        afterCursor = ic?.getTextAfterCursor(Constants.VOICE_INPUT_CONTEXT_SIZE, 0)
    )

    override val learningContext: TextContext? =
        if (VoiceEditTracker.isEnabled(helper.context)) TextContext(
            beforeCursor = ic?.getTextBeforeCursor(VoiceEditTracker.CONTEXT_CHARS, 0),
            afterCursor = ic?.getTextAfterCursor(VoiceEditTracker.CONTEXT_CHARS, 0)
        ) else null

    private var isFinished = false
    override val isActive: Boolean get() = !isFinished
    private var partialText = ""
    override fun updatePartial(text: String): Boolean {
        if (isFinished || !useComposingMode) return false
        helper.requestCursorUpdate()
        partialText = text
        ic?.setComposingText(
            partialText,
            1
        )

        (ic as? InputConnectionInternalComposingWrapper)?.send()
        helper.keyboardSwitcher.requestUpdatingShiftState(getCurrentAutoCapsState())
        return true
    }

    override fun leave() {
        if (isFinished) return
        helper.requestCursorUpdate()
        isFinished = true
        ic?.finishComposingText()
        target?.finishComposingText()
        helper.endInputTransaction(this)
        if (endsInWord()) typingIme.onWordsBeforeCursor()
    }

    override fun commit(text: String) {
        if (isFinished) return
        helper.requestCursorUpdate()
        isFinished = true
        ic?.commitText(
            text,
            1
        )
        helper.endInputTransaction(this)
        (ic as? InputConnectionInternalComposingWrapper)?.send()
    }

    override fun cancel() {
        helper.requestCursorUpdate()
        commit(partialText)
        (ic as? InputConnectionInternalComposingWrapper)?.send()
    }

    fun ensureFinished() {
        isFinished = true
    }
}