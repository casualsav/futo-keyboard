package org.futo.voiceinput.shared.whisper

private fun createBlankResultPermutations(blankResults: List<String>): HashSet<String> {
    val blankResultsResult = blankResults.map { it.lowercase() }.toMutableList()

    blankResultsResult += blankResultsResult.map {
        it.replace("(", "[").replace(")", "]")
    }
    blankResultsResult += blankResultsResult.map {
        it.replace(" ", "_")
    }

    return blankResultsResult.map { it.lowercase() }.toHashSet()
}

private val EMPTY_RESULTS = createBlankResultPermutations(
    listOf(
        "you", "(bell dings)", "(blank audio)", "(beep)", "(bell)", "(music)", "(music playing)",

        // TODO: These should be filtered out by suppressNonSpeechTokens but aren't
        "♪", "♪♪"
    )
)

fun isBlankResult(result: String): Boolean {
    // Whisper writes its markers in any case ("[BLANK_AUDIO]"), but a capital "You" is the user's.
    val isMarker = result.startsWith('[') || result.startsWith('(')
    return EMPTY_RESULTS.contains(if (isMarker) result.lowercase() else result)
}