package org.futo.voiceinput.shared.live

/**
 * Decides which words are final while the user is still talking: those up to the last spoken mark.
 * The words after it are a preview, transcribed again with the next piece.
 *
 * Where in the audio a mark was said isn't known. When it falls inside a piece the audio start
 * stays put, and the marks already kept are skipped in the next transcript.
 */
class LiveSegmenter(
    private val isOrdinaryWord: (String) -> Boolean? = { null },
    private val convert: (String) -> String
) {
    var committed: String = ""
        private set

    /** Shown, not yet final. */
    var pending: String = ""
        private set

    /** Kept from the audio since the current audio start; skipped in the next transcript. */
    private var keptFromCurrentAudio = ""

    /**
     * [keptShown]: the transcript was too poor to use, so words said after the shown text are still
     * only in the audio.
     */
    data class Result(val advanceAudioStart: Boolean, val keptShown: Boolean = false)

    /** [final]: the last piece, or one grown too long; everything in it is kept. */
    fun onPiece(rawText: String, final: Boolean = false): Result {
        val text = skipKept(convert(rawText).trimSpaces(), keptFromCurrentAudio)

        if (final) {
            // Whisper sometimes drops most of a long piece, or returns a stray "Thank you.", so the
            // words already shown win over a much shorter final pass.
            if (pending.isNotEmpty() && lostMostOf(pending, text)) {
                keepPending()
                return Result(advanceAudioStart = true, keptShown = true)
            }
            committed = join(isOrdinaryWord, committed, text)
            pending = ""
            keptFromCurrentAudio = ""
            return Result(advanceAudioStart = true)
        }

        // Noise, or Whisper returning nothing: the preview stays.
        if (text.isEmpty()) return Result(advanceAudioStart = false)

        val lastMarkEnd = lastMarkEnd(text)
        if (lastMarkEnd < 0) {
            pending = text
            return Result(advanceAudioStart = false)
        }

        val kept = text.substring(0, lastMarkEnd).trimSpaces()
        val rest = text.substring(lastMarkEnd).trimSpaces()
        committed = join(isOrdinaryWord, committed, kept)
        pending = rest

        return if (rest.isEmpty()) {
            keptFromCurrentAudio = ""
            Result(advanceAudioStart = true)
        } else {
            keptFromCurrentAudio = join(isOrdinaryWord, keptFromCurrentAudio, kept)
            Result(advanceAudioStart = false)
        }
    }

    /** For when no new speech followed the latest transcript, so it stands as it is. */
    fun keepPending() {
        committed = join(isOrdinaryWord, committed, pending)
        pending = ""
        keptFromCurrentAudio = ""
    }

    fun display(): String = join(isOrdinaryWord, committed, pending)

    companion object {
        /** A spoken new line counts as a mark. */
        private const val MARKS = ".,;:!?\n"
        private val SENTENCE_END = Regex("""([.!?]["”»)\]]*|\n)$""")

        /** Lowercased mid-sentence without looking them up. */
        val COMMON_WORDS = setOf(
            "a", "about", "above", "actually", "after", "again", "against", "all", "almost",
            "already", "also", "although", "always", "am", "an", "and", "another", "any",
            "anybody", "anyone", "anything", "anyway", "are", "around", "as", "ask", "asked", "at",
            "away", "back", "be", "because", "been", "before", "being", "below", "better",
            "between", "both", "bought", "but", "buy", "by", "call", "called", "came", "can",
            "can't", "cause", "come", "could", "couldn't", "day", "did", "didn't", "do", "does",
            "doesn't", "doing", "don't", "done", "down", "during", "each", "either", "else",
            "even", "ever", "every", "everyone", "everything", "few", "find", "first", "for",
            "from", "get", "gets", "getting", "give", "go", "goes", "going", "gone", "good", "got",
            "great", "had", "has", "hasn't", "have", "haven't", "having", "he", "he's", "her",
            "here", "hers", "him", "his", "how", "however", "if", "in", "into", "is", "isn't",
            "it", "it's", "its", "just", "keep", "know", "last", "later", "least", "less", "let",
            "let's", "like", "little", "look", "lot", "made", "make", "many", "may", "maybe", "me",
            "might", "mine", "more", "most", "much", "must", "my", "need", "never", "new", "next",
            "no", "nobody", "none", "nor", "not", "nothing", "now", "of", "off", "often", "oh",
            "ok", "okay", "on", "once", "one", "only", "or", "other", "others", "our", "ours",
            "out", "over", "own", "please", "plus", "pretty", "put", "quite", "rather", "really",
            "right", "said", "same", "saw", "say", "says", "see", "seem", "she", "she's", "should",
            "shouldn't", "since", "so", "some", "someone", "something", "sometimes", "soon",
            "still", "such", "sure", "take", "tell", "than", "thank", "thanks", "that", "that's",
            "the", "their", "theirs", "them", "then", "there", "there's", "these", "they",
            "they're", "thing", "things", "think", "this", "those", "though", "thought", "through",
            "time", "to", "today", "together", "tomorrow", "too", "took", "two", "under", "until",
            "up", "us", "very", "was", "wasn't", "way", "we", "we're", "well", "went", "were",
            "weren't", "what", "what's", "when", "where", "whether", "which", "while", "who",
            "whom", "whose", "why", "will", "with", "without", "won't", "would", "wouldn't",
            "yeah", "yes", "yesterday", "yet", "you", "you're", "your", "yours"
        )
        private val FIRST_WORD = Regex("""^[\p{L}'’]+""")
        private val PRONOUN_I = Regex("""^I(?:'(?:m|ll|ve|d))?\b""")

        /** `.`, `,` and `:` between two digits are no marks (3.5, 6,000, 6:30). */
        private fun isMarkAt(text: String, i: Int): Boolean {
            val c = text[i]
            if (c !in MARKS) return false
            if (c == '.' || c == ',' || c == ':') {
                val digitBefore = i > 0 && text[i - 1].isDigit()
                val digitAfter = i + 1 < text.length && text[i + 1].isDigit()
                if (digitBefore && digitAfter) return false
            }
            return true
        }

        fun countMarks(text: String): Int = text.indices.count { isMarkAt(text, it) }

        fun lastMarkEnd(text: String): Int {
            val i = text.indices.lastOrNull { isMarkAt(text, it) } ?: return -1
            return i + 1
        }

        private val WORD = Regex("""[\p{L}\p{N}'’]+""")

        fun wordCount(text: String): Int = WORD.findAll(text).count()

        fun lostMostOf(shown: String, replacement: String): Boolean {
            val shownWords = wordCount(shown)
            if (shownWords == 0) return false
            val newWords = wordCount(replacement)
            if (newWords == 0) return true
            return shownWords >= 3 && newWords * 10 < shownWords * 6
        }

        /**
         * When the new transcript heard a spoken mark differently, its marks no longer line up with
         * [kept], so this skips as many words as [kept] has instead.
         */
        fun skipKept(text: String, kept: String): String {
            if (kept.isEmpty()) return text
            val keptWords = WORD.findAll(kept).count()
            val n = countMarks(kept)
            val byMarks = markIndex(text, n)
            if (byMarks >= 0) {
                val wordsBefore = WORD.findAll(text.substring(0, byMarks)).count()
                if (kotlin.math.abs(wordsBefore - keptWords) <= 2) return text.substring(byMarks + 1).trimSpaces()
            }
            if (keptWords == 0) return text
            val match = WORD.findAll(text).drop(keptWords - 1).firstOrNull() ?: return ""
            var end = match.range.last + 1
            while (end < text.length && isMarkAt(text, end)) end++
            return text.substring(end).trimSpaces()
        }

        private fun markIndex(text: String, n: Int): Int {
            if (n <= 0) return -1
            var seen = 0
            for (i in text.indices) {
                if (isMarkAt(text, i)) {
                    seen++
                    if (seen == n) return i
                }
            }
            return -1
        }

        private fun String.trimSpaces(): String = trim { it.isWhitespace() && it != '\n' }

        /**
         * Whisper capitalizes the start of every piece. [lowercaseUnknown] decides when there is no
         * dictionary to ask and [isOrdinaryWord] returns null.
         */
        fun continueSentence(
            text: String,
            isOrdinaryWord: (String) -> Boolean?,
            lowercaseUnknown: Boolean
        ): String {
            if (PRONOUN_I.containsMatchIn(text)) return text
            val word = FIRST_WORD.find(text)?.value?.replace('’', '\'') ?: return text
            if (word.drop(1).any { it.isUpperCase() }) return text
            val ordinary = word.lowercase() in COMMON_WORDS || isOrdinaryWord(word) ?: lowercaseUnknown
            return if (ordinary) text.replaceFirstChar { it.lowercaseChar() } else text
        }

        fun join(previous: String, next: String): String = join({ null }, previous, next)

        fun join(isOrdinaryWord: (String) -> Boolean?, previous: String, next: String): String {
            val a = previous.trimSpaces()
            val b = next.trimSpaces()
            if (a.isEmpty()) return b
            if (b.isEmpty()) return a
            val fixed = if (SENTENCE_END.containsMatchIn(a)) {
                b.replaceFirstChar { it.uppercaseChar() }
            } else {
                continueSentence(b, isOrdinaryWord, lowercaseUnknown = false)
            }
            return if (fixed.first() in MARKS || a.last() == '\n') a + fixed else "$a $fixed"
        }
    }
}
