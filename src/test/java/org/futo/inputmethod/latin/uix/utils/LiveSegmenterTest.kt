package org.futo.inputmethod.latin.uix.utils

import org.futo.voiceinput.shared.whisper.isBlankResult
import org.futo.voiceinput.shared.live.LiveSegmenter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveSegmenterTest {
    private fun spoken() = LiveSegmenter { SpokenPunctuation.apply(it) }

    @Test
    fun pieceEndingOnASpokenMarkIsKeptAndTheAudioMovesOn() {
        val s = spoken()
        val r = s.onPiece("I went to the store, period.")
        assertTrue(r.advanceAudioStart)
        assertEquals("I went to the store.", s.committed)
        assertEquals("", s.pending)
    }

    @Test
    fun pieceWithoutAMarkIsOnlyAPreview() {
        val s = spoken()
        val r = s.onPiece("I went to the store")
        assertFalse(r.advanceAudioStart)
        assertEquals("", s.committed)
        assertEquals("I went to the store", s.pending)
        assertEquals("I went to the store", s.display())
    }

    @Test
    fun wordsAfterTheLastMarkWaitAndAreNotTypedTwice() {
        val s = spoken()
        // First pause: the user said one sentence and started the next.
        assertFalse(s.onPiece("Hello there period. How are").advanceAudioStart)
        assertEquals("Hello there.", s.committed)
        assertEquals("How are", s.pending)
        assertEquals("Hello there. How are", s.display())

        // Second pause: the same audio again plus the rest. The kept mark is skipped.
        assertTrue(s.onPiece("Hello there period. How are you question mark?").advanceAudioStart)
        assertEquals("Hello there. How are you?", s.committed)
        assertEquals("", s.pending)
    }

    @Test
    fun aPieceAfterACommaContinuesTheSentenceInLowercase() {
        val s = spoken()
        s.onPiece("I went to the store comma")
        s.onPiece("And bought milk period")
        assertEquals("I went to the store, and bought milk.", s.committed)
    }

    @Test
    fun aPieceAfterASentenceEndStartsWithACapital() {
        val s = spoken()
        s.onPiece("Done period")
        s.onPiece("next thing period")
        assertEquals("Done. Next thing.", s.committed)
    }

    @Test
    fun iAndAcronymsKeepTheirCapitals() {
        val s = spoken()
        s.onPiece("Well comma")
        s.onPiece("I think so comma")
        s.onPiece("NASA said period")
        assertEquals("Well, I think so, NASA said.", s.committed)
    }

    @Test
    fun aNameAfterACommaKeepsItsCapital() {
        val s = spoken()
        s.onPiece("Thanks comma")
        s.onPiece("Sal will send it period")
        assertEquals("Thanks, Sal will send it.", s.committed)
    }

    @Test
    fun commonWordsAfterACommaAreLowercased() {
        assertEquals("Yes, then we left", LiveSegmenter.join("Yes,", "Then we left"))
        assertEquals("Yes, it's fine", LiveSegmenter.join("Yes,", "It's fine"))
        assertEquals("Yes, Moto said", LiveSegmenter.join("Yes,", "Moto said"))
    }

    @Test
    fun finalPieceKeepsEverything() {
        val s = spoken()
        s.onPiece("First part period. Second")
        s.onPiece("First part period. Second part without a mark", final = true)
        assertEquals("First part. Second part without a mark", s.committed)
    }

    @Test
    fun keepPendingUsesTheLatestTranscriptWithoutRunningAgain() {
        val s = spoken()
        s.onPiece("Thanks period. See you soon")
        s.keepPending()
        assertEquals("Thanks. See you soon", s.committed)
        assertEquals("", s.pending)
    }

    @Test
    fun numbersAreNotMarks() {
        assertEquals(-1, LiveSegmenter.lastMarkEnd("it costs 3.50 at 6:30"))
        assertEquals(0, LiveSegmenter.countMarks("6,000 people"))
    }

    @Test
    fun skipKeptUsesMarksThenWords() {
        assertEquals("b c", LiveSegmenter.skipKept("a, b c", "a,"))
        // The rerun heard the spoken comma as a word: skip by word count instead. The misheard
        // word comes through, but nothing said after it is lost.
        assertEquals("come and bought milk.", LiveSegmenter.skipKept("I went to the store come and bought milk.", "I went to the store,"))
        assertEquals("", LiveSegmenter.skipKept("one two", "one, two, three,"))
    }

    @Test
    fun aRerunThatLosesAMarkStillTypesTheRest() {
        val s = spoken()
        s.onPiece("I went to the store comma and")
        assertEquals("I went to the store,", s.committed)
        assertTrue(s.onPiece("I went to the store come and bought milk period").advanceAudioStart)
        assertEquals("I went to the store, come and bought milk.", s.committed)
    }

    @Test
    fun anEmptyPieceKeepsThePreview() {
        val s = spoken()
        s.onPiece("Hello there period. How are")
        assertFalse(s.onPiece("").advanceAudioStart)
        assertEquals("Hello there. How are", s.display())
    }

    @Test
    fun withoutSpokenPunctuationWhispersOwnMarksAreUsed() {
        val s = LiveSegmenter { it }
        assertTrue(s.onPiece("Hello there.").advanceAudioStart)
        assertFalse(s.onPiece("How are you").advanceAudioStart)
        assertEquals("Hello there. How are you", s.display())
    }

    @Test
    fun aMarkAtTheStartOfAPieceJoinsWithoutASpace() {
        assertEquals("hello,", LiveSegmenter.join("hello", ","))
    }

    @Test
    fun anEmptyFinalPassKeepsWhatWasShown() {
        val s = LiveSegmenter { it }
        s.onPiece("I went to the store and then I came back home")
        assertTrue(s.onPiece("", final = true).advanceAudioStart)
        assertEquals("I went to the store and then I came back home", s.committed)
        assertEquals("", s.pending)
    }

    @Test
    fun aFinalPassThatDropsMostWordsKeepsWhatWasShown() {
        val s = LiveSegmenter { it }
        s.onPiece("First part. I went to the store and then I came back home")
        s.onPiece("Thank you.", final = true)
        assertEquals("First part. I went to the store and then I came back home", s.committed)
    }

    @Test
    fun aFinalPassWithTheSameWordsOrMoreReplacesThePreview() {
        val s = LiveSegmenter { it }
        s.onPiece("I went to the stor and then")
        s.onPiece("I went to the store and then I came back.", final = true)
        assertEquals("I went to the store and then I came back.", s.committed)
    }

    @Test
    fun aShortPreviewCanBeCorrectedByAShorterFinalPass() {
        val s = LiveSegmenter { it }
        s.onPiece("Okay so")
        s.onPiece("Okay.", final = true)
        assertEquals("Okay.", s.committed)
    }

    @Test
    fun lostMostOfCountsWords() {
        assertTrue(LiveSegmenter.lostMostOf("one two three four five", "one two"))
        assertFalse(LiveSegmenter.lostMostOf("one two three four five", "one two three"))
        assertTrue(LiveSegmenter.lostMostOf("one", ""))
        assertFalse(LiveSegmenter.lostMostOf("", "anything"))
    }

    @Test
    fun aMarkSaidFirstIsTypedOnce() {
        val s = spoken()
        s.onPiece("Comma and then")
        s.onPiece("Comma and then we left", final = true)
        assertEquals(", and then we left", s.committed)
    }

    @Test
    fun theDictionarySaysWhichWordsLoseTheirCapital() {
        val ordinary = { word: String -> word.lowercase() == "running" }
        val s = LiveSegmenter(ordinary) { SpokenPunctuation.apply(it) }
        s.onPiece("Thanks comma")
        s.onPiece("Running late comma")
        s.onPiece("Sal will send it")
        assertEquals("Thanks, running late, Sal will send it", s.display())
    }

    @Test
    fun aSpokenNewLineIsKeptAndTypedOnce() {
        val s = spoken()
        assertTrue(s.onPiece("Thanks new line").advanceAudioStart)
        s.onPiece("New line see you")
        s.onPiece("New line see you soon", final = true)
        assertEquals("Thanks\n\nSee you soon", s.committed)
    }

    @Test
    fun aRejectedFinalPassSaysSo() {
        val s = LiveSegmenter { it }
        s.onPiece("I went to the store and then I came back home")
        assertTrue(s.onPiece("Thank you.", final = true).keptShown)
        assertFalse(s.onPiece("And then I slept.", final = true).keptShown)
        assertEquals("I went to the store and then I came back home and then I slept.", s.committed)
    }

    @Test
    fun whispersOwnBlankMarkersAreBlankInAnyCase() {
        assertTrue(isBlankResult("[BLANK_AUDIO]"))
        assertFalse(isBlankResult("You"))
    }

    @Test
    fun scratchThatReachesBackIntoAnEarlierPiece() {
        val s = spoken()
        s.onPiece("I can come Tuesday period")
        s.onPiece("Scratch that")
        assertEquals("", SpokenPunctuation.finish(s.display()))
        s.onPiece("Scratch that I can come Wednesday period")
        assertEquals("I can come Wednesday.", SpokenPunctuation.finish(s.committed))
    }

    @Test
    fun aQuoteOpenedBeforeAPauseClosesInALaterPiece() {
        val s = spoken()
        s.onPiece("He said quote I'm leaving comma")
        s.onPiece("Unquote")
        s.onPiece("Unquote and walked out", final = true)
        assertEquals("He said \"I'm leaving,\" and walked out", SpokenPunctuation.finish(s.committed))
    }
}
