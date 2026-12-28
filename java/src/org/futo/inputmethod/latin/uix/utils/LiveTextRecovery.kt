package org.futo.inputmethod.latin.uix.utils

import java.lang.Character.UnicodeScript

/**
 * Some apps restart the text field while live voice typing writes into it. The words shown so far
 * stay as plain text and later writes go nowhere, so voice typing takes the field again and writes
 * only what isn't there yet.
 */
object LiveTextRecovery {
    private val WORD = Regex("""[\p{L}\p{N}'’]+""")

    private val UNSPACED_SCRIPTS = setOf(UnicodeScript.HAN, UnicodeScript.HIRAGANA,
        UnicodeScript.KATAKANA, UnicodeScript.THAI, UnicodeScript.LAO, UnicodeScript.KHMER,
        UnicodeScript.MYANMAR)

    private fun Char.isUnspaced() = UnicodeScript.of(code) in UNSPACED_SCRIPTS

    private fun Char.isInsideWord() = isLetterOrDigit() && !isUnspaced()

    /** Empty when the app cleared the field, so all of [shown] is written again. */
    fun leftInField(beforeCursor: String, afterCursor: String, shown: String): String {
        if (shown.isNotEmpty() && beforeCursor.endsWith(shown)) return shown
        val s = shown.trimEnd()
        if (s.isBlank()) return ""
        return if ((beforeCursor + afterCursor).contains(s)) s else ""
    }

    /** When the final pass reworded something, this skips as many words as [written] has. */
    fun remainder(written: String, target: String): String {
        if (written.isEmpty()) return target
        val cleanCut = target.startsWith(written) && (target.length == written.length ||
            !target[written.length].isInsideWord() || !written.last().isInsideWord())
        val rest = if (cleanCut) {
            target.substring(written.length)
        } else {
            val n = WORD.findAll(written).count()
            val match = WORD.findAll(target).drop((n - 1).coerceAtLeast(0)).firstOrNull()
            when {
                n == 0 -> target
                match == null -> ""
                else -> target.substring(match.range.last + 1)
            }
        }
        val trimmed = rest.trimStart { it.isWhitespace() && it != '\n' }
        if (trimmed.isEmpty()) return ""
        val needsSpace = trimmed.first() !in ".,;:!?)]}\"”'’\n" && !written.last().isWhitespace() &&
            !trimmed.first().isUnspaced()
        return if (needsSpace) " $trimmed" else trimmed
    }

    private val SENTENCE_END = Regex("""[.!?。！？]["”»)\]]*$""")

    /**
     * The words of [full] said after [settled], which the user has sent or gone on from with the keys.
     * They start a sentence of their own where [beforeCursor] calls for one; null when it can't be read.
     */
    fun newWords(settled: String, full: String, beforeCursor: String?): String {
        if (settled.isEmpty()) return full
        var rest = remainder(settled, full).trim(' ')
        if (beforeCursor == null) return rest
        if (beforeCursor.isBlank()) rest = rest.trimStart { it.isWhitespace() || it in ".,;:!?、。！？" }
        val line = beforeCursor.substringAfterLast('\n').trimEnd()
        val startsSentence = line.isEmpty() || SENTENCE_END.containsMatchIn(line)
        return if (startsSentence) rest.replaceFirstChar { it.uppercaseChar() } else rest
    }
}
