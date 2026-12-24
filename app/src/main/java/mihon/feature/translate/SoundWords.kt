package mihon.feature.translate

/**
 * Tells a sound or a cry lettered over the drawing from something said. [list]:
 * what comics letter as sounds, in lower case (`assets/sound_words.txt`), read when
 * it is first needed. What is done with them is in `OcrLayout.layOut` and
 * `RowSearch`. Pure; covered by `SoundWordsTest`.
 */
class SoundWords(list: () -> Set<String> = { emptySet() }) {

    private val words by lazy(list)

    /**
     * Whether [text] is nothing but sounds: "CLICK", "WHEEZE!", "CLICK CLACK", "HA, HA, HA!",
     * but not "HEY!" nor a translator's note, "SFX: DASH".
     */
    fun areAll(text: String): Boolean {
        val said = text.lowercase().split(' ', ':').map(::lettersOf).filter { it.isNotEmpty() }
        if (said.isEmpty() || said.any { word -> word.any(Char::isDigit) }) return false
        return LAUGHTER.matches(said.joinToString("")) || (said.distinct().size <= MAX_WORDS && said.all(::isSound))
    }

    private fun lettersOf(word: String) = word.filter(Char::isLetterOrDigit)

    private fun isSound(word: String): Boolean =
        isListed(word) || CRY.matches(word) || LAUGHTER.matches(word) ||
            (THRICE.containsMatchIn(word) && isDrawnOut(word)) ||
            REPEATED.matchEntire(word)?.let { isListed(it.groupValues[1]) } == true

    /** "CREEEAK" and "SHHHH", but not "NOOOO" nor "Heeeey": those are said. */
    private fun isDrawnOut(word: String): Boolean =
        (word.none { it in VOWELS } && !HUMMED.matches(word)) ||
            isListed(word.replace(THRICE, "$1")) || isListed(word.replace(THRICE, "$1$1"))

    /** Whether the list has [word], or what it is a form of: "RATTLING", "GLANCES", "SLAMMED". */
    private fun isListed(word: String): Boolean = word in words || ENDINGS.any { ending ->
        val stem = word.removeSuffix(ending)
        stem.length < word.length && stem.length > 1 &&
            (
                stem in words || stem + "e" in words || (
                    stem.last() == stem[stem.length - 2] && stem.dropLast(
                        1,
                    ) in words
                    )
                )
    }

    companion object {
        /** One word a line, for the most part from the pages the rules were tried on. */
        const val ASSET = "sound_words.txt"

        private const val MAX_WORDS = 2

        /** A "y" says no more than a vowel does whether a word can be spoken: "WHYYY". */
        private const val VOWELS = "aeiouy"
        private val ENDINGS = listOf("ing", "ed", "s")
        private val THRICE = Regex("""(\p{L})\1{2,}""")
        private val REPEATED = Regex("""(\p{L}{3,}?)\1+""")
        private val HUMMED = Regex("hm+")

        /**
         * "KYA", "WAAAH", "WOAAAH", "OHHH", "UOOOH", "EEEEK", "UUUGH". A word that is
         * said as well has to be drawn out: "OH" and "AH" are speech, and so is "NAAAH".
         */
        private val CRY = Regex(
            "[kgh]ya+h*|uwa+h*|(u|fu|gu)?wa{2,}h*|[ghbf]?a{2,}h*|a+h{3,}|(bw|gw|mw)a+h*|wh?oa{2,}h*|wh?oa+h{2,}|" +
                "(u|gu|ku|w)?o{3,}h*|o+h{3,}|([kgh]y|[wfk]|[fhw]u)?e{3,}h*|e+h{3,}|k?y?e{2,}k+|" +
                "([kgfmv]|[kg]y)?u{3,}h*|[au]{2,}r*g+h+|[au]+r+g+h+|[pkg]i{3,}|mi{2,}n+",
        )
        private val LAUGHTER = Regex("(ga|gya|ba|bwa|mwa|wa|nya|ue|[aeou])?(h[aeiou]+h?){2,}|te+he+|(fu|ku|mu){2,}")
    }
}
