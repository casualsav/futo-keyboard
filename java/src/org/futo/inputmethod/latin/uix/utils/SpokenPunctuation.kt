package org.futo.inputmethod.latin.uix.utils

import org.futo.voiceinput.shared.live.LiveSegmenter

/**
 * Whisper punctuates on its own, so [apply] removes every mark it wrote before turning the spoken
 * words into marks and line breaks. [finish] then does what needs all the text said so far: quotes
 * can close, and "scratch that" can reach back, across the pieces of live voice typing.
 */
object SpokenPunctuation {
    private val SPOKEN = listOf(
        "new paragraph" to "\n\n",
        "exclamation point" to "!",
        "exclamation mark" to "!",
        "question mark" to "?",
        "full stop" to ".",
        "new line" to "\n",
        "newline" to "\n",
        "semicolon" to ";",
        "period" to ".",
        "comma" to ",",
        // Whisper often hears "comma" as "Kama". "coma" and "karma" are real words, so they stay.
        "kama" to ",",
        "kamma" to ",",
        "colon" to ":",
        "dash" to "–",
    ) + pairs(listOf("open", "begin"), "“", "(", "[") + pairs(listOf("close", "closed", "end"), "”", ")", "]") +
        ("unquote" to "”")

    /** Curly until [finish], to tell an opening quote from a closing one. */
    private fun pairs(verbs: List<String>, quote: String, parenthesis: String, bracket: String) =
        verbs.flatMap { verb ->
            listOf("quote", "quotes", "quotation mark", "quotation marks").map { "$verb $it" to quote } +
                // "parent" is how Whisper hears "paren".
                listOf("parenthesis", "parentheses", "paren", "parens", "parent").map { "$verb $it" to parenthesis } +
                listOf("bracket", "brackets").map { "$verb $it" to bracket }
        }

    /** Whisper joins some spoken marks to the word before them, as in "great-dash". */
    private const val GAP = """(?:\s|(?<=[\p{L}\p{N}])-)"""
    private const val WORD_START = """(?<![\p{L}\p{N}'])"""
    private const val WORD_END = """(?![\p{L}\p{N}'])"""

    private val SPOKEN_RE = Regex(
        SPOKEN.joinToString("|", prefix = "$GAP*$WORD_START(", postfix = ")$WORD_END") { (words, _) ->
            words.split(' ').joinToString("$GAP+")
        },
        RegexOption.IGNORE_CASE,
    )
    private val MARK_BY_WORDS = SPOKEN.associate { (words, mark) -> words to mark }

    private val HYPHEN_RE = Regex("""$GAP*${WORD_START}hyphen$WORD_END[\s-]*""", RegexOption.IGNORE_CASE)

    private fun normalize(words: String) = words.trim().lowercase().split(Regex("""[\s-]+""")).joinToString(" ")

    /** Null for the marks that only the words around them can place, such as quotes. */
    fun markFor(words: String): String? = MARK_BY_WORDS[normalize(words)]?.takeIf { wordFor(it) != null }

    fun wordFor(mark: String): String? = when (mark.trim()) {
        "," -> "comma"
        "." -> "period"
        "?" -> "question mark"
        "!" -> "exclamation mark"
        ";" -> "semicolon"
        ":" -> "colon"
        else -> null
    }

    private val MODEL_SENTENCE_END_RE = Regex("""[.!?…]+["”»]*\s+(\S+)""")

    /** `.`, `,` and `:` between two digits are kept (3.5, 6,000, 6:30). */
    private val MODEL_PUNCTUATION_RE =
        Regex("""(?<!\d)[.,:]|[.,:](?!\d)|[;!?¿¡…"“”„«»]|(?<=\s)[-–—]+(?=\s|$)|^[-–—]+(?=\s)""")

    private val WHITESPACE_RE = Regex("""\s+""")
    private val SPACES_AROUND_NEW_LINE_RE = Regex("""[^\S\n]*\n[^\S\n]*""")
    private val SPACE_BEFORE_MARK_RE = Regex("""[^\S\n]+([.,;:!?])""")
    private val SENTENCE_START_RE = Regex("""([.!?]\s+|\n)(\p{Ll})""")
    private val PRONOUN_I_RE = Regex("""^I(?:'(?:m|ll|ve|d))?$""")

    fun apply(text: String): String {
        // A capital the model wrote only because it ended a sentence there goes with that mark.
        val unCapitalised = MODEL_SENTENCE_END_RE.replace(text) { m ->
            val word = m.groupValues[1]
            m.value.dropLast(word.length) + lowerUnlessKept(word)
        }
        val stripped = MODEL_PUNCTUATION_RE.replace(unCapitalised, "").replace(WHITESPACE_RE, " ").trim()
        val hyphenated = HYPHEN_RE.replace(stripped) { m ->
            if (wordBefore(stripped, m.range) in DETERMINERS) m.value else "-"
        }
        val marked = SPOKEN_RE.replace(hyphenated) { m ->
            val words = normalize(m.groupValues[1])
            val mark = MARK_BY_WORDS.getValue(words)
            if (isUsedAsAWord(words, mark, hyphenated, m.range)) m.value else " $mark"
        }
        return marked
            .replace(SPACES_AROUND_NEW_LINE_RE, "\n")
            .replace(SPACE_BEFORE_MARK_RE, "$1")
            .trim(' ')
            .replace(SENTENCE_START_RE) { it.groupValues[1] + it.groupValues[2].uppercase() }
    }

    /** Right before a punctuation word, these show it is meant as a noun ("add the comma"). */
    private val WORD_BEFORE_A_NOUN = setOf(
        "a", "an", "the", "this", "that", "these", "those", "each", "every", "any", "no", "one",
        "my", "your", "his", "her", "its", "our", "their", "whose", "which", "what", "per",
        // "trial period", "grace period" and the like.
        "trial", "grace", "waiting", "billing", "notice", "cooling", "probation", "probationary", "free",
    )

    /** Unlike "this" or "her", none of these can be the last word before a dash or a quote. */
    private val DETERMINERS = setOf("a", "an", "the", "each", "every", "my", "your", "our", "their")

    private val WORD_BEFORE_DASH = DETERMINERS + setOf("to", "i'll", "we'll", "gonna", "gotta", "must", "quick", "mad", "door")
    private val WORD_AFTER_DASH = setOf("of", "cam", "cams", "camera", "board", "light", "lights", "off")

    private val WORD_RE = Regex("""[\p{L}\p{N}']+""")

    private fun wordBefore(text: String, range: IntRange): String? =
        WORD_RE.findAll(text.substring(0, range.first)).lastOrNull()?.value?.lowercase()

    private fun wordAfter(text: String, range: IntRange): String? =
        WORD_RE.find(text, range.last + 1)?.value?.lowercase()

    private fun isUsedAsAWord(words: String, mark: String, text: String, range: IntRange): Boolean {
        val before = wordBefore(text, range)
        return when (mark) {
            "”", ")", "]" -> words == "unquote" && before == "quote"
            "“", "(", "[" -> before in DETERMINERS
            "–" -> before in WORD_BEFORE_DASH || wordAfter(text, range) in WORD_AFTER_DASH
            else -> before in WORD_BEFORE_A_NOUN || wordAfter(text, range) == "of"
        }
    }

    private val SPACE_BEFORE_CLOSING_RE = Regex("""[^\S\n]+([”)\]])""")
    private val SPACE_AFTER_OPENING_RE = Regex("""([“(\[])[^\S\n]+""")
    private val SENTENCE_START_AT_BRACKET_RE = Regex("""((?:[.!?]\s+|\n)[“(\[]+|\.[”)\]]+\s+)(\p{Ll})""")

    /** [text] is all that was said, already through [apply]. */
    fun finish(text: String, isOrdinaryWord: (String) -> Boolean? = { null }): String =
        openQuotes(takeBack(text, isOrdinaryWord))
            .replace(SPACE_BEFORE_CLOSING_RE, "$1")
            .replace(SPACE_AFTER_OPENING_RE, "$1")
            .replace(SENTENCE_START_AT_BRACKET_RE) { it.groupValues[1] + it.groupValues[2].uppercase() }
            .replace('“', '"').replace('”', '"')

    private val QUOTE_WORD_RE = Regex("""(?<![\p{L}\p{N}'-])quote(?![\p{L}\p{N}'-])""", RegexOption.IGNORE_CASE)
    private val WORD_BEFORE_A_QUOTE_NOUN = DETERMINERS + setOf("to", "his", "her", "no", "any", "price")

    /** "Quote" alone is too common a word to open a quote unless one is closed after it. */
    private fun openQuotes(text: String): String {
        val out = StringBuilder(text)
        var start = 0
        while (true) {
            val end = out.indexOf("”", start)
            if (end < 0) return out.toString()
            val part = out.substring(start, end)
            val opening = if ('“' in part) null else QUOTE_WORD_RE.findAll(part)
                .lastOrNull { wordBefore(part, it.range) !in WORD_BEFORE_A_QUOTE_NOUN }
            if (opening != null) {
                out.replace(start + opening.range.first, start + opening.range.last + 1, "“")
            }
            start = out.indexOf("”", start) + 1
        }
    }

    private val SCRATCH_THAT_RE = Regex("""${WORD_START}scratch$GAP+that$WORD_END""", RegexOption.IGNORE_CASE)
    private val WORDS_RIGHT_BEFORE_RE = Regex("""(?:([\p{L}'’]+)\s+)?([\p{L}'’]+)\s+$""")
    private val WORD_RIGHT_AFTER_RE = Regex("""^\s+([\p{L}'’]+)""")

    /** Before "scratch that", these make it part of the sentence ("we should scratch that"). */
    private val WORD_BEFORE_A_VERB = setOf(
        "to", "can", "could", "should", "would", "will", "shall", "must", "might", "may", "let's", "lets",
        "don't", "didn't", "won't", "can't", "not", "never", "just", "i", "we", "they",
        "i'll", "we'll", "you'll", "they'll", "he'll", "she'll", "i'd", "we'd",
    )
    private val WORD_BEFORE_YOU_ASKED = setOf("can", "could", "would", "will", "should", "did", "do", "if", "when")
    private val WORD_AFTER_A_VERB = setOf("off", "itch", "idea", "plan", "part")

    private fun isCommand(text: String, scratchThat: IntRange): Boolean {
        val before = WORDS_RIGHT_BEFORE_RE.find(text.substring(0, scratchThat.first))
        val (secondLast, last) = before?.destructured?.toList().orEmpty()
            .map { it.lowercase().replace('’', '\'') }.ifEmpty { listOf("", "") }
        val next = WORD_RIGHT_AFTER_RE.find(text.substring(scratchThat.last + 1))?.groupValues?.get(1)?.lowercase()
        return last !in WORD_BEFORE_A_VERB && !(last == "you" && secondLast in WORD_BEFORE_YOU_ASKED) &&
            next !in WORD_AFTER_A_VERB
    }

    private fun findScratchThat(text: String, from: Int = 0): IntRange? =
        SCRATCH_THAT_RE.findAll(text, from).firstOrNull { isCommand(text, it.range) }?.range

    fun takesBack(text: String): Boolean = findScratchThat(text) != null

    private const val CLOSING = "”)]"

    /** "Scratch that" removes what was said since the last mark, or that mark's words if nothing was. */
    private fun takeBack(text: String, isOrdinaryWord: (String) -> Boolean?): String {
        var out = text
        var from = 0
        while (true) {
            val command = findScratchThat(out, from) ?: return out
            val kept = out.substring(0, lastSaidStart(out.substring(0, command.first).trimEnd(' '))).trimEnd(' ')
            val rest = out.substring(command.last + 1).trimStart { it == ' ' || it in ".,;:!?" }
            val startsWithCapital = kept.isEmpty() && out.first().isUpperCase()
            out = LiveSegmenter.join(isOrdinaryWord, kept,
                if (startsWithCapital) rest.replaceFirstChar { it.uppercaseChar() } else rest)
            from = kept.length
        }
    }

    private fun lastSaidStart(said: String): Int {
        if (said.endsWith('\n')) return said.trimEnd('\n').length
        val words = said.trimEnd { it in ".,;:!?" || it in CLOSING }
        var start = LiveSegmenter.lastMarkEnd(words).coerceAtLeast(0)
        while (start in 1 until words.length && words[start] in CLOSING) start++
        return start
    }

    private fun lowerUnlessKept(word: String): String {
        val core = word.trimEnd { !it.isLetterOrDigit() }
        if (core.isEmpty() || !core.first().isUpperCase()) return word
        if (PRONOUN_I_RE.matches(core)) return word
        if (core.length > 1 && core.none { it.isLowerCase() }) return word
        return word.replaceFirstChar { it.lowercaseChar() }
    }
}
