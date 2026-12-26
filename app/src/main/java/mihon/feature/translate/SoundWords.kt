package mihon.feature.translate

/**
 * Tells a sound or a cry lettered over the drawing from something said. [list]:
 * what comics letter as sounds, in lower case (`assets/sound_words.txt`), read when
 * it is first needed. Those with a [STATE] mark are what somebody does or feels, "SHY", "reach":
 * they are said as well, and with an end mark they are, "JERK!". What is done with them is in `OcrLayout.layOut` and
 * `RowSearch`. Pure; covered by `SoundWordsTest`.
 */
class SoundWords(list: () -> Set<String> = { emptySet() }) {

    private val listed by lazy(list)
    private val words by lazy { listed.filterNot { it.endsWith(STATE) }.toSet() }
    private val states by lazy { listed.filter { it.endsWith(STATE) }.map { it.removeSuffix(STATE) }.toSet() }

    /**
     * Whether [text] is nothing but sounds: "CLICK", "WHEEZE!", "CLICK CLACK", "HA, HA, HA!",
     * but not "HEY!" nor a translator's note, "SFX: DASH".
     */
    fun areAll(text: String): Boolean {
        val said = text.lowercase().split(' ', ':').map(::lettersOf).filter { it.isNotEmpty() }
        if (said.isEmpty() || said.any { word -> word.any(Char::isDigit) }) return false
        // One "HA" of many; with a mark, "HA!", it is said
        val hasEnd = SAID_MARK.containsMatchIn(text)
        if (!hasEnd && (said.all(HA::matches) || isTorn(said))) return true
        if (isLaughter(text)) return true
        return said.distinct().size <= MAX_WORDS && (said.all(::isSound) || (!hasEnd && areStates(said)))
    }

    /** "NAA AAA", what was left of "SHWAAAA": a cry drawn so wide that it is read as two words. */
    private fun isTorn(said: List<String>): Boolean =
        said.size == 2 && DRAWN_OUT.matches(said[1]) && said[0].endsWith(said[1].take(2))

    /** "SHY", "puts on", "EXTREMELY CONFUSED". A bare verb before "up" or "away" may be an order, "STEP BACK". */
    private fun areStates(said: List<String>): Boolean {
        fun isAct(word: String) = isSound(word) || word in states || formsOf(word).any(states::contains)
        return said.any(::isAct) && said.withIndex().all { (index, word) ->
            isAct(word) || (index == 0 && said.size > 1 && word.length > 4 && word.endsWith("ly")) ||
                (index > 0 && word in WHERE && said[index - 1].let { it.endsWith("s") || it.endsWith("ing") })
        }
    }

    /** Whether [text] is but laughter, "HEH- HEH- HEH": somebody says that, a thing doesn't. */
    fun isLaughter(text: String): Boolean = LAUGHTER.matches(lettersOf(text.lowercase()))

    /**
     * [text], nothing but listed sounds, with each as [names] has it, in the letters' size and with the marks it
     * has: "PANT... PANT" as "ХЕКАЄ... ХЕКАЄ". Null when one is not among them.
     */
    fun named(text: String, names: Map<String, String>): String? {
        if (!areAll(text.replace(SOUND_NOTE, ""))) return null
        var isWhole = true
        val named = SOUND.replace(text) { match ->
            if (match.range.first == 0 && SOUND_NOTE.containsMatchIn(text)) return@replace match.value
            val word = lettersOf(match.value.lowercase())
            val name = (listOf(word) + formsOf(word) + undrawn(word)).firstNotNullOfOrNull(names::get)
            if (name == null) isWhole = false
            when {
                name == null -> match.value
                match.value.all { it.isUpperCase() || !it.isLetter() } -> name.uppercase()
                match.value[0].isUpperCase() -> name.replaceFirstChar(Char::uppercaseChar)
                else -> name
            }
        }
        return named.takeIf { isWhole }
    }

    private fun undrawn(word: String): List<String> = listOf("$1", "$1$1").map { word.replace(THRICE, it) } +
        listOfNotNull(REPEATED.matchEntire(word)?.groupValues?.get(1))

    /** What [word] may be a form of: "RATTLING" of "rattl" and "rattle", "SLAMMED" of "slamm" and "slam". */
    private fun formsOf(word: String): List<String> = ENDINGS.flatMap { ending ->
        val stem = word.removeSuffix(ending)
        when {
            stem.length == word.length || stem.length < 2 -> emptyList()
            stem.last() == stem[stem.length - 2] -> listOf(stem, stem + "e", stem.dropLast(1))
            else -> listOf(stem, stem + "e")
        }
    }

    private fun lettersOf(word: String) = word.filter(Char::isLetterOrDigit)

    private fun isSound(word: String): Boolean =
        isListed(word) || CRY.matches(word) || LAUGHTER.matches(word) || GROWL.matches(word) ||
            (THRICE.containsMatchIn(word) && isDrawnOut(word)) ||
            REPEATED.matchEntire(word)?.let { isListed(it.groupValues[1]) } == true

    /** "CREEEAK" and "SHHHH", but not "NOOOO" nor "Heeeey": those are said. */
    private fun isDrawnOut(word: String): Boolean =
        (word.none { it in VOWELS } && !HUMMED.matches(word)) ||
            isListed(word.replace(THRICE, "$1")) || isListed(word.replace(THRICE, "$1$1"))

    /** Whether the list has [word], or what it is a form of: "RATTLING", "GLANCES", "SLAMMED". */
    private fun isListed(word: String): Boolean = word in words || formsOf(word).any(words::contains)

    companion object {
        /** One word a line, for the most part from the pages the rules were tried on. */
        const val ASSET = "sound_words.txt"

        /** The Ukrainian word for each: "word, a tab, its name" a line. */
        const val UKRAINIAN_ASSET = "sounds_uk.txt"

        private const val MAX_WORDS = 2
        private val SOUND = Regex("""\p{L}+(-\p{L}+)*""")
        private val SOUND_NOTE = EnglishText.SOUND_NOTE

        /** A "y" says no more than a vowel does whether a word can be spoken: "WHYYY". */
        private const val VOWELS = "aeiouy"
        private val ENDINGS = listOf("ing", "ed", "s")
        private val THRICE = Regex("""(\p{L})\1{2,}""")
        private val REPEATED = Regex("""(\p{L}{3,}?)\1+""")
        private val DRAWN_OUT = Regex("""([aeiou])\1+h*""")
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

        /** "GURRRR", "ERKKKK". Not every letter: "YESSSS", "NOOOO" and "STOPPPP" are said. */
        private val GROWL = Regex("""\p{L}{0,3}?([krgz])\1{3,}h*""")
        private val HA = Regex("hah?|heh")

        /** Marks the words of the list that are states. */
        private const val STATE = "*"
        private val WHERE = setOf("up", "down", "on", "off", "in", "out", "away", "back", "over")

        /** Dots and a tilde are drawn as well: "GLOOM...", "Humid~". */
        private val SAID_MARK = Regex("""[!?,]|(?<!\.)\.(?!\.)""")
        private val LAUGHTER = Regex("(ga|gya|ba|bwa|mwa|wa|nya|ue|[aeou])?(h[aeiou]+h?){2,}|te+he+|(fu|ku|mu){2,}")
    }
}
