package mihon.feature.translate

/**
 * Slips of the recognizers in comic lettering that the letters themselves give
 * away, whatever the models' odds say: a dot for "...", a comma that is a speck,
 * "ASI" for "AS I". Pure; covered by `TextSlipsTest`.
 */
internal object TextSlips {

    /** One line's [text] without them. [mlKit]: another reading of it, which may bear a mark out. */
    fun mended(text: String, mlKit: String, costs: WordCosts): String {
        val marked = withLostDots(withoutLooseMarks(text.replace(COMMA_I, ", I"), mlKit))
        val apart = GLUED.replace(marked) { match ->
            val at = BREAKS.getValue(match.value.lowercase())
            match.value.take(at) + " " + match.value.drop(at)
        }
        return apart.split(' ').joinToString(" ") { withOwnLetters(it, costs) }
    }

    /**
     * Whether [mlKit] has a lone stroke more than [text]: the "I" of "AFTER ALL, I",
     * which it takes for "!" or "1" and the first recognizer passes over.
     */
    fun hasLostStroke(text: String, mlKit: String): Boolean {
        fun strokes(of: String) = of.split(' ').count { it in STROKES }
        return strokes(mlKit) > strokes(text)
    }

    /** [text] without a comma or an apostrophe alone between two spaces, unless [mlKit] has one too. */
    private fun withoutLooseMarks(text: String, mlKit: String): String =
        if (LOOSE_MARK.containsMatchIn(mlKit)) text else text.replace(LOOSE_MARK, " ").replace(SPACES, " ").trim()

    /** [text] with "..." for one dot where no sentence has one: before its first letter, or after a space. */
    private fun withLostDots(text: String): String = LONE_DOT.replace(text, "...")

    /** [word] with a Y for a 4, as some lettering draws it, or with its "I" apart. */
    private fun withOwnLetters(word: String, costs: WordCosts): String {
        val withY = word.replace('4', 'Y')
        val isOneFour = withY != word && word.count(Char::isDigit) == 1 && word.any(Char::isLetter)
        return when {
            isOneFour && costs.of(withY) == 0.0 -> withY
            costs.of(word) == 0.0 -> word
            else -> ENDS_IN_I.matchEntire(word)?.let { "${it.groupValues[1]} ${it.groupValues[2]}" }
                ?: AROUND_I.matchEntire(word)?.let { "${it.groupValues[1]} I ${it.groupValues[2]}" }
                ?: word
        }
    }

    private val SPACES = Regex("\\s+")

    /** An "I" at a line's end, read as a mark: nothing is shouted after a comma. */
    private val COMMA_I = Regex(""",\s?!(?=\s|$)""")
    private val LOOSE_MARK = Regex("""(?<=^|\s)[,;'’`]+(?=\s|$)|^[,;](?=\p{L})""")
    private val LONE_DOT = Regex("""(?<=^|\s)\.(?=\p{L}|[?!]|$)""")
    private val STROKES = setOf("I", "l", "1", "!", "|", "/", "I.", "1.")

    // The I in capitals: "Andi" is a name
    private val ENDS_IN_I = Regex(
        """(\W*(?i:as|so|if|do|am|is|or|was|can|did|and|but|had|have|that|what|when|then|think|because))(I\W*)""",
    )
    private val AROUND_I = Regex(
        """(\W*(?i:am|was|do|did|can|should|could|must|will|have|had))I((?i:a|an|the|not|to|have|be)\W*)""",
    )

    /** Two words comics often letter without a space, and where the second begins; no list's odds are needed. */
    private val BREAKS = mapOf(
        "toomuch" to 3, "somuch" to 2, "alot" to 1, "atleast" to 2, "infront" to 2, "aswell" to 2,
        "ofcourse" to 2, "eachother" to 4, "goodmorning" to 4, "thankyou" to 5, "eventhough" to 4,
    )
    private val GLUED = Regex(BREAKS.keys.joinToString("|", """\b(?:""", """)\b"""), RegexOption.IGNORE_CASE)
}
