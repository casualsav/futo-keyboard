package org.futo.inputmethod.latin.uix.utils

import org.futo.voiceinput.shared.live.LiveSegmenter

/** [before] and [after] are the field's text around [text] when it was typed. */
data class VoiceCommit(val text: String, val before: String, val after: String)

data class VoiceEditOutcome(
    val words: Int,
    /** Of those, words the user changed or removed, plus words they added inside it. */
    val changedWords: Int,
    /** (typed, corrected) phrases. */
    val fixes: List<Pair<String, String>>,
    /** Lowercased. */
    val keptWords: List<String>,
)

object VoiceEditDiff {
    const val ANCHOR_LENGTH = 24

    const val MAX_FIX_WORDS = 3

    /** Comparing more words than this is too slow, and rarely finds a fix. */
    const val MAX_WORDS = 300

    private val WORD = Regex("""[\p{L}\p{N}][\p{L}\p{N}'’\-]*""")

    data class Token(val raw: String, val key: String, val start: Int = 0, val end: Int = 0)

    fun tokens(text: String): List<Token> =
        WORD.findAll(text).map { Token(it.value, it.value.lowercase(), it.range.first, it.range.last + 1) }.toList()

    private const val MARKS = ".,;:!?"

    /** Null unless [edited] has more of exactly one kind of mark. */
    private fun addedMark(typed: String, edited: String): String? {
        val added = MARKS.filter { m -> edited.count { it == m } > typed.count { it == m } }
        return if (added.length == 1) added else null
    }

    /** Null when the surrounding text is gone: the user scrolled far away or cleared the field. */
    fun locate(commit: VoiceCommit, snapshot: String): String? {
        val pre = commit.before.takeLast(ANCHOR_LENGTH)
        val start = if (pre.isEmpty()) {
            0
        } else {
            val i = snapshot.indexOf(pre)
            if (i < 0) return null
            i + pre.length
        }

        val post = commit.after.take(ANCHOR_LENGTH)
        val end = if (post.isEmpty()) {
            snapshot.length
        } else {
            val i = snapshot.indexOf(post, start)
            if (i < 0) return null
            i
        }

        val region = snapshot.substring(start, end)
        // Far longer than what was typed means the anchors matched the wrong place, or the user
        // wrote a lot more after it; either way it can't be compared word for word.
        if (region.length > commit.text.length * 3 + 200) return null
        return region
    }

    /** Null when they have too little in common to be the same text. */
    fun compare(typed: String, edited: String): VoiceEditOutcome? {
        val a = tokens(typed)
        val b = tokens(edited)
        if (a.isEmpty() || a.size > MAX_WORDS || b.size > MAX_WORDS * 2) return null

        val matches = lcs(a, b)
        if (matches.isEmpty()) return null

        val fixes = ArrayList<Pair<String, String>>()
        val kept = ArrayList<String>()
        var changed = 0

        fun gap(aFrom: Int, aTo: Int, bFrom: Int, bTo: Int, interior: Boolean, trailing: Boolean) {
            val aLen = aTo - aFrom
            var bLen = bTo - bFrom
            if (aLen == 0) {
                // Words before the voice text or after it are the user's own typing, not a fix;
                // words added inside it are words the model missed.
                if (interior) changed += bLen
                return
            }
            changed += aLen
            if (bLen == 0) {
                // The user said a mark and Whisper heard a word ("Donald" -> ",").
                if (aLen <= MAX_FIX_WORDS && (interior || trailing)) {
                    val typedGap = typed.substring(
                        if (aFrom > 0) a[aFrom - 1].end else 0,
                        if (aTo < a.size) a[aTo].start else typed.length)
                    val editedGap = edited.substring(
                        if (bFrom > 0) b[bFrom - 1].end else 0,
                        if (bTo < b.size) b[bTo].start else edited.length)
                    addedMark(typedGap, editedGap)?.let { mark ->
                        fixes.add(a.subList(aFrom, aTo).joinToString(" ") { it.raw } to mark)
                    }
                }
                return
            }
            if (trailing && bLen > aLen) bLen = aLen // The rest is likely the user typing on.
            if (aLen <= MAX_FIX_WORDS && bLen <= MAX_FIX_WORDS) {
                val from = a.subList(aFrom, aTo).joinToString(" ") { it.raw }
                val to = b.subList(bFrom, bFrom + bLen).joinToString(" ") { it.raw }
                fixes.add(from to to)
            }
        }

        val (fa, fb) = matches.first()
        gap(0, fa, 0, fb, interior = false, trailing = false)
        for (k in matches.indices) {
            val (i, j) = matches[k]
            if (a[i].raw == b[j].raw) {
                kept.add(a[i].key)
            } else {
                // Same word, different case or apostrophe: "sal" -> "Sal".
                changed += 1
                fixes.add(a[i].raw to b[j].raw)
            }
            if (k + 1 < matches.size) {
                val (ni, nj) = matches[k + 1]
                gap(i + 1, ni, j + 1, nj, interior = true, trailing = false)
            }
        }
        val (la, lb) = matches.last()
        gap(la + 1, a.size, lb + 1, b.size, interior = false, trailing = true)

        // Most words changed means a rewrite, which teaches nothing. One small fix in a short text
        // (two words of three) is still a fix.
        val learnable = matches.size * 2 >= a.size || a.size - matches.size <= 2
        return VoiceEditOutcome(
            words = a.size,
            changedWords = changed.coerceAtMost(a.size),
            fixes = if (learnable) fixes else emptyList(),
            keptWords = kept,
        )
    }

    /** Index pairs of the longest common subsequence, by lowercase key. */
    private fun lcs(a: List<Token>, b: List<Token>): List<Pair<Int, Int>> {
        val n = a.size
        val m = b.size
        val dp = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) {
            for (j in m - 1 downTo 0) {
                dp[i][j] = if (a[i].key == b[j].key) dp[i + 1][j + 1] + 1
                else maxOf(dp[i + 1][j], dp[i][j + 1])
            }
        }
        val out = ArrayList<Pair<Int, Int>>()
        var i = 0
        var j = 0
        while (i < n && j < m) {
            when {
                a[i].key == b[j].key -> { out.add(i to j); i++; j++ }
                dp[i + 1][j] >= dp[i][j + 1] -> i++
                else -> j++
            }
        }
        return out
    }
}

class CorrectionBook {
    companion object {
        const val MIN_TIMES = 2

        const val MAX_PHRASES = 500

        /** Pieces of voice text kept for the edit rate. */
        const val HISTORY = 200

        const val MAX_GLOSSARY_WORDS = 30

        fun parse(text: String): CorrectionBook {
            val book = CorrectionBook()
            for (line in text.lineSequence()) {
                val f = line.split('\t')
                when (f.firstOrNull()) {
                    "F" -> if (f.size == 4) {
                        val n = f[3].toIntOrNull() ?: continue
                        book.fixes.getOrPut(f[1]) { HashMap() }[f[2]] = n
                    }
                    "K" -> if (f.size == 3) {
                        book.kept[f[1]] = f[2].toIntOrNull() ?: continue
                    }
                    "H" -> if (f.size == 3) {
                        val w = f[1].toIntOrNull() ?: continue
                        val c = f[2].toIntOrNull() ?: continue
                        book.history.addLast(w to c)
                    }
                }
            }
            while (book.history.size > HISTORY) book.history.removeFirst()
            return book
        }

        private fun key(phrase: String) = phrase.lowercase()
        private fun clean(s: String) = s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim()
    }

    /** Typed phrase (lowercase) -> corrected phrase -> times the user made that fix. */
    private val fixes = HashMap<String, HashMap<String, Int>>()

    /** Typed phrase (lowercase) -> times it was typed and left alone. */
    private val kept = HashMap<String, Int>()

    /** (words, changed words) for each recent piece of voice text. */
    private val history = ArrayDeque<Pair<Int, Int>>()

    fun learn(outcome: VoiceEditOutcome) {
        history.addLast(outcome.words to outcome.changedWords)
        while (history.size > HISTORY) history.removeFirst()

        for ((from, to) in outcome.fixes) {
            val f = clean(from)
            val t = clean(to)
            if (f.isEmpty() || t.isEmpty() || f == t || f.length > 60 || t.length > 60) continue
            // Turning a learned fix back means it was wrong: forget it before counting this one.
            fixes[key(t)]?.remove(f)
            fixes.getOrPut(key(f)) { HashMap() }.merge(t, 1, Int::plus)
        }

        // Words that have been fixed before but were left alone this time count against the fix.
        for (word in outcome.keptWords) {
            if (fixes.containsKey(word)) kept.merge(word, 1, Int::plus)
        }

        prune()
    }

    /** Times each correction (lowercase) was typed in by hand, whatever it replaced. */
    private fun timesByTarget(): Map<String, Int> {
        val out = HashMap<String, Int>()
        for (targets in fixes.values) for ((to, n) in targets) out.merge(key(to), n, Int::plus)
        return out
    }

    private fun isActive(from: String, to: String, times: Int, byTarget: Map<String, Int>): Boolean {
        // One everyday word for another ("there" -> "their") depends on the sentence, so it is
        // never replaced everywhere, however often it was fixed by hand.
        if (from in LiveSegmenter.COMMON_WORDS) return false
        val keptTimes = kept[from] ?: 0
        if (times >= MIN_TIMES && times > keptTimes) return true
        // Whisper hears "comma" as "Donald" once and "Donna" the next time, so mishearings of the
        // same correction count together.
        if (times < 1 || keptTimes > 0) return false
        if ((byTarget[key(to)] ?: 0) < MIN_TIMES) return false
        return from.split(' ').any { it.isNotEmpty() && it !in LiveSegmenter.COMMON_WORDS }
    }

    /** Typed phrase (lowercase) -> the correction applied to it. */
    fun activeFixes(): Map<String, String> {
        val byTarget = timesByTarget()
        val out = HashMap<String, String>()
        for ((from, targets) in fixes) {
            val best = targets.maxByOrNull { it.value } ?: continue
            if (isActive(from, best.key, best.value, byTarget)) out[from] = best.key
        }
        return out
    }

    data class LearnedFix(val heard: String, val correction: String, val times: Int, val active: Boolean)

    fun learnedFixes(): List<LearnedFix> {
        val byTarget = timesByTarget()
        val out = ArrayList<LearnedFix>()
        for ((from, targets) in fixes) for ((to, n) in targets) {
            val best = targets.maxByOrNull { it.value }?.key
            out.add(LearnedFix(from, to, n, to == best && isActive(from, to, n, byTarget)))
        }
        return out.sortedWith(compareByDescending<LearnedFix> { byTarget[key(it.correction)] ?: 0 }
            .thenBy { key(it.correction) }.thenByDescending { it.times })
    }

    fun remove(heard: String, correction: String) {
        fixes[key(heard)]?.remove(correction)
        prune()
    }

    /** Runs before spoken punctuation is turned into marks; see [FixText.replace]. */
    fun apply(text: String, spokenPunctuation: Boolean = false): String {
        val active = activeFixes()
        if (active.isEmpty()) return text
        var out = text
        for ((from, to) in active.entries.sortedByDescending { it.key.length }) {
            out = FixText.replace(out, from, to, spokenPunctuation)
        }
        return out
    }

    fun learnedWords(): List<String> {
        val active = activeFixes()
        val counts = HashMap<String, Int>()
        for ((from, to) in active) {
            val n = fixes[from]?.get(to) ?: 0
            for (w in to.split(' ')) if (w.any { it.isLetterOrDigit() }) counts.merge(w, n, ::maxOf)
        }
        return counts.entries.sortedByDescending { it.value }.map { it.key }.take(MAX_GLOSSARY_WORDS)
    }

    val learnedFixCount: Int get() = activeFixes().size

    /** (changed words, words) */
    fun editRate(): Pair<Int, Int> = history.sumOf { it.second } to history.sumOf { it.first }

    val trackedCount: Int get() = history.size

    fun serialize(): String = buildString {
        for ((from, targets) in fixes) for ((to, n) in targets) append("F\t$from\t$to\t$n\n")
        for ((from, n) in kept) append("K\t$from\t$n\n")
        for ((w, c) in history) append("H\t$w\t$c\n")
    }

    private fun prune() {
        fixes.values.removeAll { targets -> targets.values.removeAll { it <= 0 }; targets.isEmpty() }
        kept.keys.retainAll(fixes.keys)
        if (fixes.size <= MAX_PHRASES) return
        val drop = fixes.entries.sortedBy { e -> e.value.values.sum() }
            .take(fixes.size - MAX_PHRASES).map { it.key }
        drop.forEach { fixes.remove(it); kept.remove(it) }
    }

}

object FixText {
    private const val MARKS = ".,;:!?"

    /**
     * With [spokenPunctuation] on, a mark goes in as its spoken word, because the marks already in
     * the text are about to be dropped.
     */
    fun replace(text: String, from: String, to: String, spokenPunctuation: Boolean): String {
        val words = from.split(Regex("""\s+""")).filter { it.isNotEmpty() }
        if (words.isEmpty() || to.isBlank()) return text
        val core = words.joinToString("\\s+") { Regex.escape(it) }
        val isMark = to.length == 1 && to[0] in MARKS
        val spoken = if (isMark && spokenPunctuation) SpokenPunctuation.wordFor(to) else null
        val pattern = Regex(
            (if (isMark && spoken == null) "\\s*" else "") +
                "(?<![\\p{L}\\p{N}'’\\-])" + core + "(?![\\p{L}\\p{N}'’\\-])",
            RegexOption.IGNORE_CASE,
        )
        return pattern.replace(text) { m ->
            when {
                spoken != null -> spoken
                isMark -> to
                else -> matchCase(m.value, to)
            }
        }
    }

    private fun matchCase(typed: String, to: String): String =
        if (typed.firstOrNull()?.isUpperCase() == true && to == to.lowercase()) {
            to.replaceFirstChar { it.uppercaseChar() }
        } else {
            to
        }
}

/** The user's own fixes. [Fix.heard] is how Whisper mishears [Fix.correction]. */
class MyFixes(val fixes: List<Fix> = emptyList()) {
    data class Fix(val correction: String, val heard: List<String>)

    companion object {
        /** "comma" is kept as ",". */
        fun normalizeCorrection(text: String): String {
            val t = text.trim().replace(Regex("""\s+"""), " ")
            return SpokenPunctuation.markFor(t) ?: t
        }

        fun splitHeard(text: String): List<String> =
            text.split(',', ';', '\n').map { it.trim().replace(Regex("""\s+"""), " ") }
                .filter { it.isNotEmpty() && it.length <= 60 }.distinctBy { it.lowercase() }

        fun parse(text: String): MyFixes = MyFixes(text.lineSequence().mapNotNull { line ->
            val f = line.split('\t')
            if (f.size >= 3 && f[0] == "M" && f[1].isNotBlank()) {
                Fix(f[1], f.drop(2).filter { it.isNotBlank() })
            } else null
        }.filter { it.heard.isNotEmpty() }.toList())

        private fun clean(s: String) = s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim()
    }

    fun serialize(): String = buildString {
        for (fix in fixes) {
            append("M\t").append(clean(fix.correction))
            for (h in fix.heard) append('\t').append(clean(h))
            append('\n')
        }
    }

    /** A fix with nothing heard removes the one for the same correction. */
    fun with(fix: Fix, replacing: String? = null): MyFixes {
        val drop = setOfNotNull(fix.correction.lowercase(), replacing?.lowercase())
        val rest = fixes.filter { it.correction.lowercase() !in drop }
        return MyFixes(if (fix.heard.isEmpty()) rest else rest + fix)
    }

    fun without(correction: String): MyFixes =
        MyFixes(fixes.filter { !it.correction.equals(correction, ignoreCase = true) })

    fun apply(text: String, spokenPunctuation: Boolean = false): String {
        if (fixes.isEmpty()) return text
        var out = text
        val pairs = fixes.flatMap { fix -> fix.heard.map { it to fix.correction } }
            .sortedByDescending { it.first.length }
        for ((heard, to) in pairs) {
            if (heard.equals(to, ignoreCase = true)) continue
            out = FixText.replace(out, heard, to, spokenPunctuation)
        }
        return out
    }

    /** Without the marks, whose spoken words [VoiceGlossary] already hints. */
    fun glossaryWords(): List<String> = fixes.map { it.correction }
        .filter { !(it.length == 1 && it[0] in ".,;:!?") }
}
