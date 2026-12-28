package org.futo.inputmethod.latin.uix.utils

import org.junit.Assert.assertEquals
import org.junit.Test

class LiveTextRecoveryTest {
    @Test
    fun shownTextStillInTheFieldIsFound() {
        assertEquals("Hello there. How are",
            LiveTextRecovery.leftInField("Dear Sam, Hello there. How are", "", "Hello there. How are"))
    }

    @Test
    fun shownTextIsFoundWhereverTheCursorWent() {
        assertEquals("Hello there.", LiveTextRecovery.leftInField("Hello ", "there. Bye", "Hello there."))
    }

    @Test
    fun shownTextTheAppClearedIsNotFound() {
        assertEquals("", LiveTextRecovery.leftInField("Dear Sam, ", "", "Hello there. How are"))
    }

    @Test
    fun onlyTheNewWordsAreWritten() {
        assertEquals(" you doing?",
            LiveTextRecovery.remainder("Hello there. How are", "Hello there. How are you doing?"))
    }

    @Test
    fun aRewordedWordStillSkipsTheWordsAlreadyThere() {
        assertEquals(" and back.",
            LiveTextRecovery.remainder("I went to the stor", "I went to the store and back."))
    }

    @Test
    fun aMarkRightAfterIsWrittenWithoutASpace() {
        assertEquals(".", LiveTextRecovery.remainder("I went home", "I went home."))
    }

    @Test
    fun nothingLeftToWrite() {
        assertEquals("", LiveTextRecovery.remainder("I went home.", "I went home."))
        assertEquals("", LiveTextRecovery.remainder("one two three", "one two"))
    }

    @Test
    fun nothingWrittenMeansAllOfIt() {
        assertEquals("Hello.", LiveTextRecovery.remainder("", "Hello."))
    }

    @Test
    fun whatWasSentIsNotTypedAgain() {
        assertEquals("", LiveTextRecovery.newWords("On my way.", "On my way.", ""))
        assertEquals("", LiveTextRecovery.newWords("On my way", "On my way.", ""))
    }

    @Test
    fun wordsSaidAfterASendStartANewMessage() {
        assertEquals("See you soon.", LiveTextRecovery.newWords("On my way.", "On my way. See you soon.", ""))
        assertEquals("And bring milk", LiveTextRecovery.newWords("On my way", "On my way, and bring milk", ""))
        assertEquals("Bye", LiveTextRecovery.newWords("On my way.", "On my way.\nBye ", ""))
    }

    @Test
    fun languagesWrittenWithoutSpacesKeepTheirNewWords() {
        assertEquals("元気ですか", LiveTextRecovery.remainder("こんにちは", "こんにちは元気ですか"))
        assertEquals("元気ですか", LiveTextRecovery.newWords("こんにちは", "こんにちは。元気ですか", ""))
    }

    @Test
    fun aNewLineIsNeitherLostNorTypedTwice() {
        assertEquals("\nBye", LiveTextRecovery.remainder("Hello", "Hello\nBye"))
        val left = LiveTextRecovery.leftInField("Hello\n", "", "Hello\n")
        assertEquals("Bye", LiveTextRecovery.remainder(left, "Hello\nBye"))
    }

    @Test
    fun wordsSaidAfterTypingGoOnFromWhatWasTyped() {
        assertEquals("and bring milk",
            LiveTextRecovery.newWords("On my way", "On my way and bring milk", "On my way home "))
        assertEquals("And bring milk",
            LiveTextRecovery.newWords("On my way", "On my way and bring milk", "On my way. "))
        assertEquals("And bring milk",
            LiveTextRecovery.newWords("On my way", "On my way and bring milk", "On my way\n"))
    }

    @Test
    fun aMarkSaidAfterTypingIsKept() {
        assertEquals(", and bring milk",
            LiveTextRecovery.newWords("On my way", "On my way, and bring milk", "On my way home"))
    }

    @Test
    fun deletedWordsDoNotComeBack() {
        assertEquals("tomorrow", LiveTextRecovery.newWords("See you to night", "See you to night tomorrow", "See you "))
    }
}
