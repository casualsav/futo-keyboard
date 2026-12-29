package org.futo.inputmethod.latin.uix.utils

/**
 * Whisper reads only the last 224 tokens of the hint, and whisper.cpp drops a hint of more than
 * 1024. So the hint stays inside a budget, with the words that must be heard at the end, nearest
 * the audio.
 */
object VoiceGlossary {
    /** 224 minus room for "(Glossary: " and ")" and some estimation slack. */
    const val TOKEN_BUDGET = 190

    /**
     * Hinted so that "comma" isn't heard as "Kama". Whisper hears "dash", "open quote" and "scratch
     * that" without a hint, and it can write a hinted word that nobody said.
     */
    val SPOKEN_PUNCTUATION_WORDS =
        listOf("unquote", "hyphen", "new paragraph", "new line", "exclamation point", "question mark", "colon", "period", "comma")

    /** Whisper averages about four characters a token on English and fewer on names; this assumes three. */
    fun estimateTokens(word: String): Int = 1 + (word.length + 2) / 3

    /** [dictionaryWords] come most used first; the result has the most used last. */
    fun select(
        dictionaryWords: List<String>,
        alwaysInclude: List<String> = emptyList(),
        budget: Int = TOKEN_BUDGET,
    ): List<String> {
        val seen = HashSet<String>()
        val required = alwaysInclude.filter { it.isNotBlank() && seen.add(it.lowercase()) }
        var remaining = budget - required.sumOf { estimateTokens(it) }

        val kept = ArrayList<String>()
        for (word in dictionaryWords) {
            val w = word.trim()
            if (w.isEmpty() || w.lowercase() in seen) continue
            val cost = estimateTokens(w)
            if (cost > remaining) continue
            seen.add(w.lowercase())
            kept.add(w)
            remaining -= cost
        }
        return kept.asReversed() + required
    }
}
