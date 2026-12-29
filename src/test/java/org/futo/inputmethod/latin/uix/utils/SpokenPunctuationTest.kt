package org.futo.inputmethod.latin.uix.utils

import org.junit.Assert.assertEquals
import org.junit.Test

class SpokenPunctuationTest {

    @Test
    fun spokenPunctuationBecomesMarks() {
        assertEquals("hi, how are you?", SpokenPunctuation.apply("hi comma how are you question mark"))
    }

    @Test
    fun modelPunctuationAroundSpokenWordsIsDropped() {
        assertEquals("Hi, how are you?", SpokenPunctuation.apply("Hi, comma, how are you? Question mark."))
    }

    @Test
    fun plainSpeechGetsNoPunctuation() {
        assertEquals(
            "So I was thinking we could meet up around 6 if you are not too tired",
            SpokenPunctuation.apply("So I was thinking we could meet up around 6, if you are not too tired."),
        )
    }

    @Test
    fun capitalLeftByARemovedFullStopIsLowered() {
        assertEquals(
            "Make sure the feature to remove it is a setting",
            SpokenPunctuation.apply("Make sure the. Feature to remove it is a setting."),
        )
    }

    @Test
    fun spokenPeriodStartsASentence() {
        assertEquals("Pick up milk. Also grab bread", SpokenPunctuation.apply("Pick up milk period. Also grab bread."))
    }

    @Test
    fun pronounIAndAcronymsKeepTheirCapitals() {
        assertEquals("It works I think NASA said so", SpokenPunctuation.apply("It works. I think. NASA said so."))
    }

    @Test
    fun numbersContractionsAndHyphensKeepTheirMarks() {
        assertEquals(
            "It's 3.5 km at 6:30 a well-known route",
            SpokenPunctuation.apply("It's 3.5 km, at 6:30 - a well-known route."),
        )
    }

    @Test
    fun commaHeardAsKamaBecomesAComma() {
        assertEquals(
            "it starts transcribing, and we shortened it, how long",
            SpokenPunctuation.apply("it starts transcribing Kama and we shortened it kama how long"),
        )
    }

    @Test
    fun comaAndKarmaStayWords() {
        assertEquals("good karma after the coma", SpokenPunctuation.apply("good karma after the coma"))
    }

    @Test
    fun punctuationWordsUsedAsNounsStayWords() {
        assertEquals("It was a period of time", SpokenPunctuation.apply("It was a period of time."))
        assertEquals("The free trial period ends Monday", SpokenPunctuation.apply("The free trial period ends Monday."))
        assertEquals("My colon is fine", SpokenPunctuation.apply("My colon is fine."))
        assertEquals("Is there a question mark at the end", SpokenPunctuation.apply("Is there a question mark at the end?"))
        assertEquals("A comma goes here", SpokenPunctuation.apply("A comma goes here."))
    }

    @Test
    fun punctuationWordsSaidAsCommandsStillBecomeMarks() {
        assertEquals("see you then. Bye", SpokenPunctuation.apply("see you then period bye"))
        assertEquals("first, second", SpokenPunctuation.apply("first comma second"))
        assertEquals("Are you coming?", SpokenPunctuation.apply("Are you coming question mark"))
    }

    @Test
    fun spokenNewLinesAndParagraphs() {
        assertEquals(
            "Hi Sam,\nThanks for the note.\n\nSee you soon",
            SpokenPunctuation.apply("Hi Sam, comma, new line. Thanks for the note period. New paragraph. See you soon."),
        )
        assertEquals("Milk\nEggs", SpokenPunctuation.apply("Milk newline eggs"))
        assertEquals("They have a new line of shoes", SpokenPunctuation.apply("They have a new line of shoes."))
    }

    private fun typed(heard: String) = SpokenPunctuation.finish(SpokenPunctuation.apply(heard))

    @Test
    fun spokenDashAndHyphen() {
        assertEquals("The food was great – the service was not.", typed("The food was great-dash, the service was not period."))
        assertEquals("It's a well-known problem.", typed("It's a well hyphen known problem period."))
        assertEquals("The report is up-to-date", typed("The report is up, hyphen, to hyphen date."))
    }

    @Test
    fun dashAndHyphenUsedAsWordsStayWords() {
        assertEquals("Add a dash of salt", typed("Add a dash of salt."))
        assertEquals("I have to dash", typed("I have to dash."))
        assertEquals("My new dash cam and the hyphen key", typed("My new dash cam and the hyphen key."))
    }

    @Test
    fun spokenQuotes() {
        assertEquals("He said \"I am leaving\" and walked out.",
            typed("He said, open quote, I am leaving close quote and walked out period."))
        assertEquals("She said \"we are done\" and hung up.",
            typed("She said, quote, we are done, unquote, and hung up period."))
        assertEquals("He told me, \"I will call you.\" Then he left",
            typed("He told me comma open quotes. I will call you period close quotes. then he left"))
        assertEquals("\"see you soon\" is what he wrote", typed("Open quote. See you soon, close quote, is what he wrote."))
    }

    @Test
    fun aQuoteThatIsNeverClosedStaysAWord() {
        assertEquals("I got a quote from the plumber", typed("I got a quote from the plumber."))
        assertEquals("He asked for a quote and said \"no\"", typed("He asked for a quote and said quote no unquote."))
        assertEquals("She is a close parent", typed("She is a close parent."))
        assertEquals("Look at the end bracket", typed("Look at the end bracket."))
        assertEquals("The quote unquote healthy option", typed("The quote unquote healthy option."))
    }

    @Test
    fun spokenBrackets() {
        assertEquals("Add a note [see below] at the end.",
            typed("Add a note, open bracket, see below, close bracket at the end period."))
        assertEquals("Bring snacks (chips or fruit) and water.",
            typed("Bring snacks open parenthesis chips or fruit-close parenthesis and water period."))
        assertEquals("The price (with tax) is $10.00.",
            typed("The price-open parent with tax-close-parent is $10.00 period."))
        assertEquals("Thanks. (See below)", typed("Thanks period open parenthesis see below close parenthesis."))
    }

    @Test
    fun scratchThatTakesBackWhatWasSaidSinceTheLastMark() {
        assertEquals("I'll be there at 6.", typed("I'll be there at 5 Scratch that I'll be there at 6 period."))
        assertEquals("Hi Sam, I can come Wednesday.",
            typed("Hi, Sam, comma. I can come Tuesday, scratch that I can come Wednesday, period."))
        assertEquals("Thanks. See you at 6:30", typed("Thanks period. Come at 5:30, scratch that, see you at 6:30."))
    }

    @Test
    fun scratchThatRightAfterAMarkTakesTheMarkToo() {
        assertEquals("", typed("The meeting is on Friday, period, scratch that."))
        assertEquals("Hello.", typed("Hello period. The meeting is on Friday period. Scratch that."))
        assertEquals("", typed("Hello period. The meeting is on Friday period. Scratch that. Scratch that."))
        assertEquals("Milk", typed("Milk new line scratch that"))
        assertEquals("", typed("Scratch that."))
    }

    @Test
    fun scratchThatUsedAsWordsErasesNothing() {
        assertEquals("We should scratch that idea and start over", typed("We should scratch that idea and start over."))
        assertEquals("Can you scratch that for me", typed("Can you scratch that for me?"))
        assertEquals("Scratch that off the list", typed("Scratch that off the list."))
        assertEquals("I will see them", typed("I'll see you scratch that I will see them."))
    }
}
