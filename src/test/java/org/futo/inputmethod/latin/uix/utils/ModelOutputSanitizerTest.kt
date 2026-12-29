package org.futo.inputmethod.latin.uix.utils

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class ModelOutputSanitizerTest {
    private fun fit(text: String, before: String, after: String = "", ordinary: (String) -> Boolean? = { null }) =
        ModelOutputSanitizer.fit(text, TextContext(before, after), Locale.ENGLISH, spokenPunctuationOnly = true, ordinary)

    @Test
    fun iAndItsContractionsKeepTheirCapitalMidSentence() {
        assertEquals("I've been there", fit("I've been there", "and "))
        assertEquals("I'm late", fit("I'm late", "and "))
    }

    @Test
    fun resumingWithASpokenMarkAddsNoSpace() {
        assertEquals(", and then we left", fit(", and then we left", "I went home"))
    }

    @Test
    fun aNameKeepsItsCapitalWhenResuming() {
        val ordinary = { word: String -> word.lowercase() == "running" }
        assertEquals("Sal will send it", fit("Sal will send it", "Thanks, ", ordinary = ordinary))
        assertEquals("running late", fit("Running late", "Thanks, ", ordinary = ordinary))
        assertEquals("then we left", fit("Then we left", "Yes, ", ordinary = ordinary))
    }

    @Test
    fun withoutADictionaryTheFirstWordIsLowercased() {
        assertEquals("running late", fit("Running late", "Thanks, "))
    }

    @Test
    fun aSpokenNewLineSurvivesAtEitherEnd() {
        assertEquals("\nSee you", fit("\nSee you", "Thanks."))
        assertEquals("Thanks.\n", fit("Thanks.\n", ""))
    }

    @Test
    fun resumingWithAClosingMarkOrHyphenAddsNoSpace() {
        assertEquals("\" and left", fit("\" and left", "leaving"))
        assertEquals(") and left", fit(") and left", "leaving"))
        assertEquals("-known", fit("-known", "well"))
        assertEquals(" \"hello\"", fit("\"hello\"", "said"))
        assertEquals("known", fit("known", "well-"))
        assertEquals(" -5 degrees", fit("-5 degrees", "it's"))
    }

    @Test
    fun aQuoteThatStartsTheTextStartsWithACapital() {
        assertEquals("\"See you soon\" he wrote", fit("\"see you soon\" he wrote", ""))
        assertEquals(" \"see you soon\"", fit("\"see you soon\"", "ote"))
    }

    @Test
    fun wordsAfterAClosedQuoteGetASpace() {
        assertEquals(" and left", fit("And left", "ng\""))
        assertEquals("I am", fit("I am", "d \""))
        assertEquals("I am", fit("I am", "e=\""))
        assertEquals("I am", fit("I am", "d—\""))
        assertEquals(" Then he left", fit("Then he left", "o.\""))
    }
}
