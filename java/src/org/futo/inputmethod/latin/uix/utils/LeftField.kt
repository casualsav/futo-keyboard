package org.futo.inputmethod.latin.uix.utils

/** Empty fields all look alike, so one is taken for the field the user left only this soon after. */
private const val EMPTY_FIELD_MS = 10 * 60 * 1000L

data class FieldSnapshot(val app: String?, val fieldId: Int, val inputType: Int, val text: TextContext) {
    val isBlank: Boolean get() = text.beforeCursor.isNullOrBlank() && text.afterCursor.isNullOrBlank()

    /** False for a screen with no text field in use, and for a field that can't be read. */
    val isReadable: Boolean get() = inputType != 0 && text.beforeCursor != null

    /** The same field with the same text, wherever the cursor is now. */
    fun isSameAs(other: FieldSnapshot): Boolean = app == other.app && fieldId == other.fieldId &&
        inputType == other.inputType && text.whole() == other.text.whole()

    private fun TextContext.whole() = "${beforeCursor ?: ""}${afterCursor ?: ""}"
}

/**
 * Tells when the user is back in [field]. Leaving an app ends the keyboard's connection to its field,
 * and coming back makes a new one, so the field is known only by its app, its kind and its text.
 */
class LeftField(val field: FieldSnapshot, private val leftAt: Long, screenIsOff: Boolean) {
    var isBack = false
        private set

    private var leftApp = screenIsOff
    private var wentToAnother = false

    /** For each field that starts, in any app. */
    fun onStarted(started: FieldSnapshot, restarting: Boolean, now: Long) {
        val wasBack = isBack
        isBack = false
        if (started.app != field.app) {
            leftApp = true
            return
        }
        if (!started.isReadable) return
        val isSame = started.isSameAs(field)
        if (!field.isBlank) {
            isBack = isSame
        } else if (restarting && !leftApp) {
            isBack = isSame && wasBack
        } else {
            // Only the first field after coming back: a later one may be another chat.
            isBack = isSame && leftApp && !wentToAnother && now - leftAt < EMPTY_FIELD_MS
            wentToAnother = !isBack
            leftApp = false
        }
    }
}
