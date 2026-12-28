package org.futo.inputmethod.latin.uix.utils

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LeftFieldTest {
    private val launcher = FieldSnapshot("launcher", 0, 0, TextContext(null, null))

    private fun chat(before: String, after: String = "", id: Int = 7) =
        FieldSnapshot("chat", id, 1, TextContext(before, after))

    private fun left(field: FieldSnapshot, screenIsOff: Boolean = false) = LeftField(field, 0L, screenIsOff)

    private fun LeftField.start(field: FieldSnapshot, restarting: Boolean = false, now: Long = 1000L): Boolean {
        onStarted(field, restarting, now)
        return isBack
    }

    @Test
    fun aFieldWithTheSameTextIsTheOneLeft() {
        val left = left(chat("See you at"))
        assertFalse(left.start(launcher))
        assertTrue(left.start(chat("See you at")))
    }

    @Test
    fun itIsKnownWhereverItsCursorIs() {
        assertTrue(left(chat("See you at")).start(chat("", "See you at")))
    }

    @Test
    fun anotherTextOrAnotherFieldIsNotIt() {
        val left = left(chat("See you at"))
        left.start(launcher)
        assertFalse(left.start(chat("See you")))
        assertFalse(left.start(chat("See you at", id = 8)))
        assertTrue(left.start(chat("See you at")))
    }

    @Test
    fun goingToAnotherFieldEndsIt() {
        val left = left(chat("See you at"))
        assertTrue(left.start(chat("See you at")))
        assertFalse(left.start(launcher))
    }

    @Test
    fun anEmptyFieldIsItOnlyRightAfterComingBack() {
        val left = left(chat(""))
        left.start(launcher)
        assertTrue(left.start(chat("")))
        assertTrue(left.start(chat(""), restarting = true))
        assertFalse(left.start(chat("")))
    }

    @Test
    fun anEmptyFieldOfTheSameAppIsAnotherChatWhenTheAppWasNotLeft() {
        val left = left(chat(""))
        assertFalse(left.start(chat("")))
        left.start(launcher)
        assertFalse(left.start(chat("")))
    }

    @Test
    fun aScreenWithNoFieldInUseDoesNotCount() {
        val left = left(chat(""))
        left.start(launcher)
        assertFalse(left.start(FieldSnapshot("chat", 0, 0, TextContext("", ""))))
        assertTrue(left.start(chat(""), restarting = true))
    }

    @Test
    fun turningTheScreenOffLeavesTheApp() {
        assertTrue(left(chat(""), screenIsOff = true).start(chat("")))
    }

    @Test
    fun anEmptyFieldMuchLaterIsNotIt() {
        val left = left(chat(""))
        left.start(launcher)
        assertFalse(left.start(chat(""), now = 11 * 60 * 1000L))
    }
}
