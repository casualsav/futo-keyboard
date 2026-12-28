package org.futo.inputmethod.engine

import android.os.PowerManager
import android.os.SystemClock
import android.view.inputmethod.EditorInfo
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.futo.inputmethod.annotations.UsedForTesting
import org.futo.inputmethod.engine.general.ActionInputTransactionIME
import org.futo.inputmethod.engine.general.GeneralIME
import org.futo.inputmethod.engine.general.ChineseIME
import org.futo.inputmethod.engine.general.JapaneseIME
import org.futo.inputmethod.latin.LatinIME
import org.futo.inputmethod.latin.common.Constants
import org.futo.inputmethod.latin.settings.Settings
import org.futo.inputmethod.latin.settings.SettingsValues
import org.futo.inputmethod.latin.uix.ActionInputTransaction
import org.futo.inputmethod.latin.uix.SettingsKey
import org.futo.inputmethod.latin.uix.actions.throwIfDebug
import org.futo.inputmethod.latin.uix.dataStore
import org.futo.inputmethod.latin.uix.deferSetSetting
import org.futo.inputmethod.latin.uix.getSetting
import org.futo.inputmethod.latin.uix.isDirectBootUnlocked
import org.futo.inputmethod.latin.uix.VoiceEditTracker
import org.futo.inputmethod.latin.uix.utils.FieldSnapshot
import org.futo.inputmethod.latin.uix.utils.LeftField
import org.futo.inputmethod.latin.uix.utils.TextContext
import org.futo.inputmethod.v2keyboard.KeyboardLayoutSetV2

enum class IMEMessage {
    ReloadResources,
    ReloadPersonalDict,
}

val GlobalIMEMessage = MutableSharedFlow<IMEMessage>(
    replay = 0,
    extraBufferCapacity = 8
)

private val ImesEverUsedWithDictionaryPersonalization = SettingsKey(
    stringSetPreferencesKey("ImesEverUsedWithDictionaryPersonalization"),
    emptySet()
)

enum class IMEKind(val factory: (IMEHelper) -> IMEInterface) {
    General({ GeneralIME(it) }),
    Chinese({ ChineseIME(it) }),
    Japanese({ JapaneseIME(it) })
}

class IMEManager(
    private val service: LatinIME,
) {
    private val helper = IMEHelper(service)
    private val settings = Settings.getInstance()
    private val imes: MutableMap<IMEKind, IMEInterface> = mutableMapOf()
    private var activeIme by mutableStateOf<IMEInterface?>(null)

    @Composable fun isImeLoading(): Boolean = activeIme?.getLoadingState()?.value == true

    private fun getActiveIMEKind(settingsValues: SettingsValues): IMEKind =
        when(settingsValues.mLocale.language) {
            "zh" -> IMEKind.Chinese
            "ja" -> IMEKind.Japanese
            else -> IMEKind.General
        }

    private fun onImeChanged(old: IMEInterface?, new: IMEInterface) {
        if(old != null && inInput) {
            activeIme?.onFinishInput()
            startIme(new)
        }

        helper.setPreedit(null)

        service.latinIMELegacy.mKeyboardSwitcher?.mainKeyboardView?.setImeAllowsGestureInput(
            new.isGestureHandlingAvailable())
    }

    fun getActiveIME(
        settingsValues: SettingsValues,
    ): IMEInterface {
        currentActionInputTransactionIME?.let { return it }

        val kind = getActiveIMEKind(settingsValues)

        if(
            settingsValues.isPersonalizationEnabled
                && !service.getSetting(ImesEverUsedWithDictionaryPersonalization).contains(kind.name)
        ) {
            service.lifecycleScope.launch(Dispatchers.IO) {
                service.dataStore.edit {
                    it[ImesEverUsedWithDictionaryPersonalization.key] =
                        (it[ImesEverUsedWithDictionaryPersonalization.key] ?: emptySet()) +
                                setOf(kind.name)
                }
            }
        }

        return imes.getOrPut(kind) {
            kind.factory(helper).also {
                if(created) it.onCreate()
            }
        }.also {
            if(activeIme != it) {
                onImeChanged(activeIme, it)
            }
            activeIme = it
        }
    }

    /** Hears of each input from the user's fingers before it types. */
    var typingListener: (() -> Unit)? = null

    fun getActiveIMEForTyping(settingsValues: SettingsValues): IMEInterface {
        typingListener?.invoke()
        return getActiveIME(settingsValues)
    }

    private var created = false
    fun onCreate() {
        created = true
        imes.forEach { it.value.onCreate() }
    }

    fun onDestroy() {
        created = false
        imes.forEach { it.value.onDestroy() }
    }

    fun onDeviceUnlocked() {
        imes.forEach { it.value.onDeviceUnlocked() }
    }

    private var inInput = false
    fun onStartInput() {
        currentActionInputTransactionIME?.takeIf { !it.isConnected() }?.let {
            it.ensureFinished()
            currentActionInputTransactionIME = null
        }

        val ime = getActiveIME(settings.current)
        inInput = true
        startIme(ime)
        prevSelection = null
    }

    fun onFinishInput() {
        val ime = getActiveIME(settings.current)
        inInput = false
        ime.onFinishInput()
        VoiceEditTracker.finish(helper.context, service.lifecycleScope)

        currentActionInputTransactionIME?.let { endInputTransaction(it) }
    }

    fun clearUserHistoryDictionaries() {
        if(!created) {
            throwIfDebug(IllegalStateException("Cannot clear user history dictionaries before being created."))
            return
        }

        if(!helper.context.isDirectBootUnlocked) return

        val imesToClear = service.getSetting(ImesEverUsedWithDictionaryPersonalization)
        IMEKind.entries.forEach { kind ->
            if(imesToClear.contains(kind.name)) {
                imes.getOrPut(kind) {
                    kind.factory(helper).also {
                        if (created) it.onCreate()
                    }
                }.clearUserHistoryDictionaries()
            }
        }
        service.deferSetSetting(service, ImesEverUsedWithDictionaryPersonalization.key, emptySet())
    }

    fun isUsuallyLowercase(word: String): Boolean? =
        (imes[IMEKind.General] as? GeneralIME)?.isUsuallyLowercase(word)

    private var currentActionInputTransactionIME: ActionInputTransactionIME? = null
    fun createInputTransaction(): ActionInputTransaction {
        if(currentActionInputTransactionIME != null) {
            throwIfDebug(IllegalStateException("Cannot create an input transaction while one is already active."))
            endInputTransaction(currentActionInputTransactionIME!!)
        }
        if(!inInput) {
            throwIfDebug(IllegalStateException("Cannot create an input transaction while outside of input."))
        }

        val existingIme = getActiveIME(settings.current)
        val ime = ActionInputTransactionIME(helper, existingIme)
        currentActionInputTransactionIME = ime

        var selectionUpdated = false
        prevSelection?.apply {
            if(currHash() == hash) {
                ime.onUpdateSelection(
                    -1, -1,
                    newSelStart,
                    newSelEnd,
                    composingSpanStart,
                    composingSpanEnd
                )
                selectionUpdated = true
            }
        }

        if(!selectionUpdated) {
            ime.onUpdateSelection(
                -1, -1,
                helper.getCurrentEditorInfo()?.initialSelStart ?: -1,
                helper.getCurrentEditorInfo()?.initialSelEnd ?: -1,
                -1, -1
            )
        }

        existingIme.onFinishInput()

        return ime
    }

    fun readField(chars: Int): TextContext {
        val connection = helper.getCurrentInputConnection()
        return TextContext(
            beforeCursor = connection?.getTextBeforeCursor(chars, 0)?.toString(),
            afterCursor = connection?.getTextAfterCursor(chars, 0)?.toString()
        )
    }

    private fun snapshot(info: EditorInfo?, text: TextContext) = FieldSnapshot(
        app = info?.packageName,
        fieldId = info?.fieldId ?: 0,
        inputType = info?.inputType ?: 0,
        text = text
    )

    private fun readSnapshot(): FieldSnapshot =
        snapshot(helper.getCurrentEditorInfo(), readField(Constants.EDITOR_CONTENTS_CACHE_SIZE))

    /** As of its last change. Once the user leaves the app it can't be read any more. */
    private var rememberedField: FieldSnapshot? = null
    private var remembersField = false

    fun rememberField(on: Boolean) {
        remembersField = on
        rememberedField = null
        if (on) updateRememberedField()
    }

    private fun updateRememberedField() {
        if (!remembersField) return
        readSnapshot().takeIf { it.isReadable }?.let { rememberedField = it }
    }

    fun hasLeftField(): Boolean = rememberedField != null && readField(1).beforeCursor == null

    private val lateTransactions = mutableListOf<LateInputTransaction>()

    fun createLateInputTransaction(): ActionInputTransaction {
        val transaction = LateInputTransaction(rememberedField?.takeIf { hasLeftField() } ?: readSnapshot())
        lateTransactions.removeAll { it.field.isSameAs(transaction.field) }
        lateTransactions.add(transaction)
        return transaction
    }

    fun onFieldStarted(info: EditorInfo?, restarting: Boolean) {
        if (lateTransactions.isEmpty()) return
        val isAppLeft = lateTransactions.any { it.field.app == info?.packageName }
        val started = snapshot(info,
            if (isAppLeft) readField(Constants.EDITOR_CONTENTS_CACHE_SIZE) else TextContext(null, null))
        lateTransactions.forEach { it.leftField.onStarted(started, restarting, SystemClock.elapsedRealtime()) }
        // After onStartInputView, so that the typing engine knows the field by then.
        service.lifecycleScope.launch(Dispatchers.Main) {
            lateTransactions.toList().forEach { it.writeIfBack() }
        }
    }

    private inner class LateInputTransaction(val field: FieldSnapshot) : ActionInputTransaction {
        private val connection = helper.getCurrentInputConnection()
        private var words = ""

        val leftField = LeftField(field, SystemClock.elapsedRealtime(),
            screenIsOff = helper.context.getSystemService(PowerManager::class.java)?.isInteractive == false)

        override val textContext get() = field.text
        override fun updatePartial(text: String) = false

        /** Words already committed still wait for their field. */
        override fun cancel() {
            if (words.isEmpty()) lateTransactions.remove(this)
        }

        override fun commit(text: String) {
            words = text
            if (text.isEmpty() || field.text.beforeCursor == null) {
                lateTransactions.remove(this)
                return
            }
            val now = readField(Constants.EDITOR_CONTENTS_CACHE_SIZE)
            if (helper.getCurrentInputConnection() !== connection || now.beforeCursor == null) {
                writeIfBack()
                return
            }
            lateTransactions.remove(this)
            if (now == field.text) write()
        }

        fun writeIfBack() {
            if (words.isEmpty() || !leftField.isBack) return
            val now = readSnapshot()
            if (!now.isReadable || !now.isSameAs(field)) return
            lateTransactions.remove(this)
            if (now.text != field.text) {
                helper.getCurrentInputConnection()?.let {
                    val end = field.text.beforeCursor?.length ?: 0
                    it.setSelection(end, end)
                }
            }
            write()
        }

        private fun write() {
            if (inInput && currentActionInputTransactionIME == null) {
                createInputTransaction().commit(words)
            } else {
                helper.getCurrentInputConnection()?.commitText(words, 1)
            }
        }
    }

    private fun startIme(ime: IMEInterface) {
        ime.onStartInput()

        // We need to apply previous selection in the event of a switch, because IC.requestCursorUpdates isn't always reliable
        prevSelection?.apply {
            if(currHash() == hash) {
                ime.onUpdateSelection(
                    oldSelStart,
                    oldSelEnd,
                    newSelStart,
                    newSelEnd,
                    composingSpanStart,
                    composingSpanEnd
                )
            }
        }
    }

    fun endInputTransaction(inputTransactionIME: ActionInputTransactionIME) {
        if(inputTransactionIME == currentActionInputTransactionIME) {
            currentActionInputTransactionIME = null

            inputTransactionIME.ensureFinished()

            if (inInput) {
                val existingIme = getActiveIME(settings.current)
                startIme(existingIme)
            }
        }
    }

    data class Selection(
        val oldSelStart: Int,
        val oldSelEnd: Int,
        val newSelStart: Int,
        val newSelEnd: Int,
        val composingSpanStart: Int,
        val composingSpanEnd: Int,
        val hash: Int
    )

    private var prevSelection: Selection? = null

    private fun currHash(): Int {
        return (helper.getCurrentEditorInfo()?.hashCode() ?: 0) xor (helper.getCurrentInputConnection()?.hashCode() ?: 0)
    }

    private var pendingUpdateSelection: Pair<Job, Selection>? = null
    fun ensureUpdateSelectionFinished() {
        pendingUpdateSelection?.let {
            it.first.cancel()

            val s = it.second
            getActiveIME(settings.current).onUpdateSelection(
                s.oldSelStart, s.oldSelEnd,
                s.newSelStart, s.newSelEnd,
                s.composingSpanStart, s.composingSpanEnd
            )
        }
        pendingUpdateSelection = null
    }

    fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        composingSpanStart: Int,
        composingSpanEnd: Int
    ) {
        val sel = Selection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, composingSpanStart, composingSpanEnd, currHash())
        VoiceEditTracker.onSelectionChanged(helper.context, service.lifecycleScope) { helper.getCurrentInputConnection() }
        pendingUpdateSelection?.first?.cancel()
        pendingUpdateSelection = service.lifecycleScope.launch {
            delay(20L)
            withContext(Dispatchers.Main) {
                prevSelection = sel
                getActiveIME(settings.current).onUpdateSelection(
                    oldSelStart, oldSelEnd,
                    newSelStart, newSelEnd,
                    composingSpanStart, composingSpanEnd
                )
                pendingUpdateSelection = null
                updateRememberedField()
            }
        } to sel
    }

    fun setLayout(layout: KeyboardLayoutSetV2) {
        imes.values.forEach { it.onLayoutUpdated(layout) }
    }

    @UsedForTesting
    fun recycle() {
        imes.values.forEach { it.recycle() }
    }
}