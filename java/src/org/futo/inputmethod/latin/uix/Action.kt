package org.futo.inputmethod.latin.uix

import android.content.Context
import android.graphics.Typeface
import android.net.Uri
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.LifecycleCoroutineScope
import androidx.navigation.NavHostController
import org.futo.inputmethod.engine.IMEInterface
import org.futo.inputmethod.latin.LatinIME
import org.futo.inputmethod.latin.R
import org.futo.inputmethod.latin.SuggestionBlacklist
import org.futo.inputmethod.latin.uix.settings.NavigationItem
import org.futo.inputmethod.latin.uix.settings.NavigationItemStyle
import org.futo.inputmethod.latin.uix.settings.ScreenTitle
import org.futo.inputmethod.latin.uix.settings.SettingToggleDataStore
import org.futo.inputmethod.latin.uix.settings.SettingToggleSharedPrefs
import org.futo.inputmethod.latin.uix.settings.UserSettingsMenu
import org.futo.inputmethod.latin.uix.theme.ThemeOption
import org.futo.inputmethod.latin.uix.utils.TextContext
import org.futo.inputmethod.v2keyboard.KeyboardSizingCalculator
import java.util.Locale

interface ActionInputTransaction {
    val textContext: TextContext

    /** Null unless learning from voice edits is on. */
    val learningContext: TextContext? get() = null

    /** False when nothing was shown, as in number fields. */
    fun updatePartial(text: String): Boolean
    fun commit(text: String)
    fun cancel()

    /** Ends with the shown text left in the field and the cursor where the user has it. */
    fun leave() {}

    /** False once the keyboard's hold on the text field has ended; writes then do nothing. */
    val isActive: Boolean get() = true
}

data class DialogRequestItem(
    val option: String,
    val onClick: () -> Unit
)

enum class TutorialMode {
    None,
    ResizerTutorial
}

interface KeyboardManagerForAction {
    fun getContext(): Context
    fun getLifecycleScope(): LifecycleCoroutineScope

    fun createInputTransaction(): ActionInputTransaction

    /**
     * For text that is ready only after the action window has closed. Its commit does nothing if the
     * field has changed since. If the user has left the app, the text is written once they are back in
     * the field; that needs [rememberField] to have been on.
     */
    fun createLateInputTransaction(): ActionInputTransaction

    /** While on, keeps note of what the field holds, as it can't be read once the user leaves the app. */
    fun rememberField(on: Boolean)

    /** True when the user has left the app, so that writing to the field does nothing. Needs [rememberField]. */
    fun hasLeftField(): Boolean

    /** Up to [chars] characters on each side of the cursor; null for a side that can't be read. */
    fun readField(chars: Int): TextContext

    /** [listener] hears each touch outside the keyboard, until this is called with null. */
    fun setTouchOutsideListener(listener: (() -> Unit)?)

    /** [listener] hears each key press, swipe or picked suggestion before it types, until this is called with null. */
    fun setTypingListener(listener: (() -> Unit)?)

    fun typeText(v: String)
    fun typeTextSurroundedByWhitespace(v: String)
    fun typeUri(uri: Uri, mimeTypes: List<String>, ignoreConnectionOverride: Boolean = false): Boolean
    fun appSupportsImageInsertion(schema: String, ignoreConnectionOverride: Boolean): Boolean
    fun backspace(amount: Int)

    fun closeActionWindow()
    fun forceActionWindowAboveKeyboard(to: Boolean)

    fun triggerSystemVoiceInput()

    fun getThemeProvider(): DynamicThemeProvider

    fun sendCodePointEvent(codePoint: Int)
    fun sendKeyEvent(keyCode: Int, metaState: Int)

    fun isShifted(): Boolean

    fun cursorLeft(steps: Int, stepOverWords: Boolean, select: Boolean)
    fun cursorRight(steps: Int, stepOverWords: Boolean, select: Boolean)

    fun performHapticAndAudioFeedback(code: Int, view: View)
    fun announce(s: String)
    fun getActiveLocales(): List<Locale>

    /** Null when no dictionary is loaded. */
    fun isUsuallyLowercase(word: String): Boolean?

    fun overrideInputConnection(inputConnection: InputConnection, editorInfo: EditorInfo)
    fun unsetInputConnection(): Boolean

    fun requestDialog(text: String, options: List<DialogRequestItem>, onCancel: () -> Unit)
    fun openInputMethodPicker()
    fun activateAction(action: Action)
    fun showActionEditor()

    fun getLatinIMEForDebug(): LatinIME
    fun isDeviceLocked(): Boolean

    fun getSizingCalculator(): KeyboardSizingCalculator
    fun showResizer()

    fun getTutorialMode(): TutorialMode
    fun setTutorialArrowPosition(coordinates: LayoutCoordinates)
    fun markTutorialCompleted()

    fun overrideKeyboardTypeface(typeface: Typeface?)

    fun copyToClipboard(cut: Boolean = false)
    fun pasteFromClipboard()

    // Returns null if the current IME is not of this kind.
    // TODO: In the future make an IMEActionInterface for correctness
    fun getCurrentIME(): IMEInterface
}

enum class CloseResult {
    Default,

    /** Return this to prevent closing. This is not guaranteed, it may be closed anyway,
     * e.g. if the keyboard is being closed */
    PreventClosing
}

abstract class ActionWindow {
    open val onlyShowAboveKeyboard: Boolean
        get() = false

    open val positionIsUserManagable: Boolean
        get() = onlyShowAboveKeyboard == false

    open val showCloseButton: Boolean
        get() = true

    /**
     * Takes the action bar's place, with the keys below it as they were: [WindowTitleBar] fills the
     * middle and [WindowContents] stands at the end.
     */
    open val replacesActionBar: Boolean
        get() = false

    /** For a window that [replacesActionBar]: whether suggestions may cover its [WindowTitleBar]. */
    open val showsSuggestions: Boolean
        get() = false

    /** True when this handled a press of its own action, which else closes and reopens the window. */
    open fun onActionPressedAgain(): Boolean = false

    open val fixedWindowHeight: Dp?
        get() = null

    @Composable
    abstract fun windowName(): String

    @Composable
    abstract fun WindowContents(keyboardShown: Boolean)

    @Composable
    open fun WindowTitleBar(rowScope: RowScope) {
        with(rowScope) {
            Text(windowName(), modifier = Modifier.align(Alignment.CenterVertically))
            Spacer(modifier = Modifier.weight(1.0f))
        }
    }

    open fun close(): CloseResult {
        return CloseResult.Default
    }
}

interface PersistentActionState {
    /**
     * When called, the device may be on low memory and is requesting the action to clean up its
     * state. You can close any resources that may not be necessary anymore. This will never be
     * called when the action window is currently open. The PersistentActionState will stick around
     * after this.
     */
    suspend fun cleanUp()

    /**
     * When called, this action state is being removed. It may be recreated later from scratch. Close
     * any resources and unregister any listeners.
     */
    fun close()


    suspend fun onDeviceUnlocked() { }
}

enum class PersistentStateInitialization {
    OnActionTrigger,
    OnKeyboardLoad
}

data class Action(
    @DrawableRes val icon: Int,
    @StringRes val name: Int,
    val canShowKeyboard: Boolean = false,
    val keepScreenAwake: Boolean = false,

    val windowImpl: ((KeyboardManagerForAction, PersistentActionState?) -> ActionWindow)?,
    val simplePressImpl: ((KeyboardManagerForAction, PersistentActionState?) -> Unit)?,
    val persistentState: ((KeyboardManagerForAction) -> PersistentActionState)? = null,
    val persistentStateInitialization: PersistentStateInitialization = PersistentStateInitialization.OnActionTrigger,
    val altPressImpl: ((KeyboardManagerForAction, PersistentActionState?) -> Unit)? = null,

    val shownInEditor: Boolean = true,

    val settingsMenu: UserSettingsMenu? = null,
)

data class LangSpecAction(
    val action: Action,
    val langRequired: Set<String>
)
