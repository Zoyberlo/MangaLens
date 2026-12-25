package mihon.feature.translate

/**
 * Slips of the recognizers in comic lettering that the letters themselves give
 * away, whatever the models' odds say: a dot for "...", a comma that is a speck,
 * "ASI" for "AS I". Pure; covered by `TextSlipsTest`.
 */
internal object TextSlips {

    /** One line's [text] without them. [mlKit]: another reading of it, which may bear a mark out. */
    fun mended(text: String, mlKit: String, costs: WordCosts): String {
        val withI = withStammeredI(text.replace(SOUND, "SFX:").replace(COMMA_I, ", I"))
        val marked = withLostDots(withoutLooseMarks(withI, mlKit))
        val apart = GLUED.replace(marked) { match ->
            val at = BREAKS.getValue(match.value.lowercase())
            match.value.take(at) + " " + match.value.drop(at)
        }
        val words = NO_END.replace(QUOTE_END.replace(apart, "$1 "), " ").split(' ')
        return words.indices.joinToString(" ") { index ->
            withOwnLetters(words[index], words.getOrNull(index - 1), mlKit, costs)
        }
    }

    /**
     * Whether [mlKit] has a lone stroke more than [text]: the "I" of "AFTER ALL, I",
     * which it takes for "!" or "1" and the first recognizer passes over. It may also stand at the next
     * word: "/CAN DO", "(may sit".
     */
    fun hasLostStroke(text: String, mlKit: String): Boolean {
        fun strokes(of: String) = of.split(' ').count { it in STROKES || STROKE_AT_WORD.containsMatchIn(it) }
        return strokes(mlKit) > strokes(text)
    }

    /** [text] without a comma or an apostrophe alone between two spaces, unless [mlKit] has one too. */
    private fun withoutLooseMarks(text: String, mlKit: String): String =
        if (LOOSE_MARK.containsMatchIn(mlKit)) text else text.replace(LOOSE_MARK, " ").replace(SPACES, " ").trim()

    /** "I-I-I'M" for "1-1-I'M": a stammer's "I" read as a number. */
    private fun withStammeredI(text: String): String =
        STAMMERED_I.replace(text) { it.value.replace('1', 'I').replace('l', 'I') }.replace(STAMMERED_IM, "$1I'M")

    /** [text] with "..." for one dot where no sentence has one: before its first letter, after a space, before a "?". */
    private fun withLostDots(text: String): String = LONE_DOT.replace(text, "...")

    /** [word], after [before] in its line, with letters for the digits among them, or with its "I" apart. */
    private fun withOwnLetters(word: String, before: String?, mlKit: String, costs: WordCosts): String {
        val lettered = withoutDigits(word, costs)
        return when {
            // "7OOK" followers
            NUMBER_WITH_O.matches(word) -> word.replace('O', '0').replace('o', '0')
            lettered != word && costs.of(lettered) == 0.0 -> lettered
            // "0O0HH" and "S00000"
            word.none { it in '1'..'9' } && (('O' in word && '0' in word) || DRAWN_NOUGHTS.containsMatchIn(word)) ->
                word.replace('0', 'O')
            // Nothing else ends in it: "THE ZND LEGION"
            word == "ZND" -> "2ND"
            costs.of(word) == 0.0 || isName(word, before, mlKit) -> word
            else -> ENDS_IN_I.matchEntire(word)?.let { "${it.groupValues[1]} ${it.groupValues[2]}" }
                ?: AROUND_I.matchEntire(word)?.let { "${it.groupValues[1]} I ${it.groupValues[2]}" }
                ?: word
        }
    }

    /** [word] with the letters its digits look like: "S0" is "SO", and a 4 is how some lettering draws a Y. */
    private fun withoutDigits(word: String, costs: WordCosts): String = LETTERS_AND_DIGITS.replace(word) { run ->
        val isMixed = run.value.any(Char::isLetter) && run.value.any(Char::isDigit)
        if (!isMixed || isNumbered(run.value, costs)) run.value else lettered(run.value)
    }

    /**
     * Whether the digits of [run] are a number, "80TH", "4AM", "R18", "PART5", though a
     * common word has letters like them: "BOTH", "PARTS". But "THE4" and "B4" are "THEY"
     * and "BY": nobody counts these.
     */
    private fun isNumbered(run: String, costs: WordCosts): Boolean {
        if (NUMBER_WITH_UNIT.matches(run)) return true
        val (letters, digits) = WORD_WITH_NUMBER.matchEntire(run)?.destructured ?: return false
        val isSingleFour = digits == "4" && (letters.length == 1 || letters.lowercase() in NEVER_COUNTED)
        return !isSingleFour &&
            (letters.length == 1 || digits.length > 1 || letters.lowercase() in COUNTED || costs.of(letters) == 0.0)
    }

    /** [word] with a letter for every digit that looks like one, "50." is "SO.", a small one among small ones. */
    fun lettered(word: String): String {
        val isSmall = word.any(Char::isLowerCase) && word.none(Char::isUpperCase)
        return word.map { char ->
            val letter = LETTER_LIKE[char]
            if (letter != null && isSmall && char != '1') letter.lowercaseChar() else letter ?: char
        }.joinToString("")
    }

    /**
     * Whether [word] is rather "Ami" or "Doi" than two words without their space: ML Kit
     * saw none either, and no word before it asks for "am I".
     */
    private fun isName(word: String, before: String?, mlKit: String): Boolean {
        val start = NAME_LIKE.matchEntire(word)?.groupValues?.get(1) ?: return false
        val isApart = Regex("(?i)\\b" + start + "\\s+[I1l|!]").containsMatchIn(mlKit)
        return !isApart && before?.let(::plain) !in BEFORE_AM_I
    }

    private val SPACES = Regex("\\s+")

    /** A translator's note on a sound, "SFX: DASH", and a dot after a word no sentence ends with: "INTO.THE". */
    private val SOUND = Regex("""^S[EF]X(?:\s?:|E(?=\p{Lu}{3}))""")
    private val NO_END = Regex("""(?<=\b(?i:the|a|an|into|of|to|and|from|with|my|your|our))\.(?=\p{L}{2})""")

    /** An "I" at a line's end, read as a mark: nothing is shouted after a comma. */
    private val COMMA_I = Regex(""",\s?!(?=\s|$)""")

    private val STAMMERED_I = Regex("""(?<![\p{L}\p{N}])([1l]-)+(?=I(['’]|M\b|\b))""")
    private val STAMMERED_IM = Regex("""\b((?:I-)+)IM\b""")
    private val LOOSE_MARK = Regex("""(?<=^|\s)[,;'’`]+(?=\s|$)|^[,;](?=\p{L})""")
    private val LONE_DOT = Regex("""^\.(?=\s)|(?<=^|\s)\.(?=\p{L}|[?!]|$)|(?<=\p{L})\.(?=[?!])""")
    private val LETTER_LIKE = mapOf('0' to 'O', '1' to 'I', '4' to 'Y', '5' to 'S', '8' to 'B')

    /** A quotation's end and the next word: "DONE FOR,"MY. One begins after a space. */
    private val QUOTE_END = Regex("""(\p{L}[.,!?…]{1,3}["”])(?=\p{L}{2})""")
    private val DRAWN_NOUGHTS = Regex("""\p{Lu}0{2,}""")
    private val LETTERS_AND_DIGITS = Regex("""[\p{L}\p{N}]+""")
    private val NUMBER_WITH_O = Regex("""\W*[1-9]\d*[Oo][\dOo]*[Kk%]?\W*""")
    private val NUMBER_WITH_UNIT = Regex("""[1-9]\d+\p{L}+|[1-9](?i:am|pm|st|nd|rd|th|d|k|x)""")
    private val WORD_WITH_NUMBER = Regex("""(\p{L}+)(\d*[1-9]\d*)""")
    private val COUNTED = setOf("ch", "ep", "lv", "lvl", "vol", "pt", "ps", "no")
    private val NEVER_COUNTED = setOf("the", "an")
    private val NAME_LIKE = Regex("""\W*(?i:(am|do|or|did|had))I\W*""")
    private val BEFORE_AM_I =
        setOf("what", "where", "why", "when", "how", "who", "which", "so", "nor", "neither", "than", "as", "if")
    private val STROKES = setOf("I", "l", "1", "!", "|", "/", "I.", "1.")
    private val STROKE_AT_WORD = Regex("""^[/(\[|!\\]\p{L}""")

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
