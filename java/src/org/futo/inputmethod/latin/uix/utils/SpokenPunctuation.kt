package org.futo.inputmethod.latin.uix.utils

/**
 * Whisper punctuates on its own, so [apply] removes every mark it wrote before turning the spoken
 * words into marks and line breaks.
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
    )

    private val SPOKEN_RE = Regex(
        SPOKEN.joinToString("|", prefix = """\s*(?<![\p{L}\p{N}'])(""", postfix = """)(?![\p{L}\p{N}'])""") { (words, _) ->
            words.split(' ').joinToString("""\s+""")
        },
        RegexOption.IGNORE_CASE,
    )
    private val MARK_BY_WORDS = SPOKEN.associate { (words, mark) -> words to mark }

    fun markFor(words: String): String? =
        MARK_BY_WORDS[words.trim().lowercase().split(Regex("""\s+""")).joinToString(" ")]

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
        val marked = SPOKEN_RE.replace(stripped) { m ->
            val words = m.groupValues[1].lowercase().split(Regex("""\s+""")).joinToString(" ")
            if (isUsedAsAWord(stripped, m.range)) m.value
            else " " + MARK_BY_WORDS.getValue(words)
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

    private val WORD_RE = Regex("""[\p{L}\p{N}']+""")

    private fun isUsedAsAWord(text: String, range: IntRange): Boolean {
        val before = WORD_RE.findAll(text.substring(0, range.first)).lastOrNull()?.value?.lowercase()
        val after = WORD_RE.find(text, range.last + 1)?.value?.lowercase()
        return (before != null && before in WORD_BEFORE_A_NOUN) || after == "of"
    }

    private fun lowerUnlessKept(word: String): String {
        val core = word.trimEnd { !it.isLetterOrDigit() }
        if (core.isEmpty() || !core.first().isUpperCase()) return word
        if (PRONOUN_I_RE.matches(core)) return word
        if (core.length > 1 && core.none { it.isLowerCase() }) return word
        return word.replaceFirstChar { it.lowercaseChar() }
    }
}
