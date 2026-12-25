package mihon.feature.translate

/**
 * What comic lettering loses and a translator needs back: whether the hyphen at
 * a line's end belongs to the word, and the capitals of names. [isCommon] tells
 * an everyday word, in lower case, from the rest; the word lists hold no names.
 * Android-free, covered by `EnglishTextTest`.
 */
class EnglishText(private val isCommon: (String) -> Boolean) {

    // Without its list every word would be a name
    private val hasList = isCommon("the")

    /**
     * [text] with the words broken at a line's end whole again: "IMPRES- SION" is
     * "IMPRESSION", but "MIKA- SAN" is "MIKA-SAN". So is "IMPRES SION", whose
     * hyphen was not read: only one half may be a word, and the whole must be.
     */
    fun joinBroken(text: String): String {
        var joined = text
        while (true) {
            val at = LINE_END.find(joined) ?: break
            joined = joined.replaceRange(at.range, join(at.groupValues[1], at.groupValues[2]))
        }
        var from = 0
        while (true) {
            val at = NEIGHBOURS.find(joined, from) ?: return joined
            val (first, second) = at.destructured
            val isBroken = isCommon(plain(first) + plain(second)) && !(isWord(plain(first)) && isWord(plain(second)))
            if (isBroken) joined = joined.replaceRange(at.range, first + second)
            from = if (isBroken) at.range.first else at.groups[2]!!.range.first
        }
    }

    private fun join(first: String, second: String): String {
        val start = plain(first)
        val end = plain(second)
        return when {
            isHonorific(end) -> "$first-$second"
            isCommon(start + end) -> first + second
            // A stutter
            start.length == 1 && end.startsWith(start) -> "$first-$second"
            // "MIEE- I TRIPPED", "Uwah- Are you alright?"
            (isI(end) && start.length > 1) || (isWord(end) && CRIES.areAll(start)) -> "$first - $second"
            // Said and broken off, or two words that are one with their hyphen
            isWord(start) && isWord(end) -> if (stem(end) in SMALL_WORDS) "$first - $second" else "$first-$second"
            else -> first + second
        }
    }

    /** [sentence], once written in capitals and now in lower case, with "I" and the likely names as they should be. */
    fun withCapitals(sentence: String): String {
        // No list knows the sounds either: "SFX: DORO"
        val isSound = SOUND_NOTE.containsMatchIn(sentence)
        return WORD.replace(sentence) { word ->
            val parts = word.value.split('-')
            val isCapital = parts.mapIndexed { index, part ->
                isI(part) || parts.getOrNull(index + 1)?.let(::plain) in HONORIFICS || (!isSound && isName(part))
            }
            parts.mapIndexed { index, part ->
                // "K-Keima"
                val isStutter = part.length == 1 && isCapital.getOrElse(index + 1) { false } &&
                    parts[index + 1].startsWith(part, ignoreCase = true)
                if (isCapital[index] || isStutter) part.replaceFirstChar(Char::uppercaseChar) else part
            }.joinToString("-")
        }
    }

    /** Whether [text], of up to three letters, is a word in capitals, "BUT,", "I'LL", "HMM...", and no name for a thing, "TV". */
    fun isShortShout(text: String): Boolean {
        val words = text.split(' ').map { word -> word.trim { !it.isLetter() } }.filter { it.isNotEmpty() }
        return words.isNotEmpty() && text.none { it.isLowerCase() || it.isDigit() } && text.count(Char::isLetter) > 1 &&
            words.all { it !in ABBREVIATIONS && (isWord(plain(it)) || CRIES.areAll(it) || HUMMED.matches(it)) }
    }

    /**
     * [sentence], which is not shouted, without the capitals inside its common
     * words: "sUPport", "He USes". Some letters look the same in both cases, and
     * the recognizers then give either; a translator takes such a word for a name.
     * Where many words are so, the lettering mixes both, and one in capitals whole says
     * no more: "onE WiLL BE OUR heRO".
     */
    fun withoutStrayCapitals(sentence: String): String {
        val long = WORD.findAll(sentence).map { it.value }.filter { it.length >= LONG_ENOUGH }.toList()
        val mixed = long.count { isMixed(it) && !PLURAL_OF_LETTERS.matches(it) && isWord(plain(it.lowercase())) }
        val isMixedAll = mixed >= MANY_MIXED && mixed * FEW_WORDS_EACH >= long.size
        return withoutStrayCapitals(sentence, isMixedAll)
    }

    private fun isMixed(word: String) = word.any(Char::isLowerCase) && word.drop(1).any(Char::isUpperCase)

    private fun withoutStrayCapitals(sentence: String, isMixedAll: Boolean) = WORD.replace(sentence) { match ->
        val word = match.value
        val small = word.lowercase()
        val isStray = isMixed(word) || word in SMALL_AS_CAPITALS ||
            (isMixedAll && word.length > 1 && word.none(Char::isLowerCase))
        if (!isStray || PLURAL_OF_LETTERS.matches(word) || !isWord(plain(small))) return@replace word
        val before = sentence.take(match.range.first).lastOrNull { it.isLetterOrDigit() || it in SENTENCE_END }
        val isCapital = before == null || before in SENTENCE_END || isI(small)
        if (isCapital) small.replaceFirstChar(Char::uppercaseChar) else small
    }

    /**
     * [text] with the one letter in front of a long word nobody knows that makes a
     * common one of it: "ONCENTRATE", its C on the drawing.
     */
    fun withFirstLetters(text: String): String = LONG_WORD.replace(text) { match ->
        val small = match.value.lowercase()
        if (!hasList || isWord(small) || isTwoWords(small)) return@replace match.value
        val letter = ('a'..'z').singleOrNull { isCommon(it + small) } ?: return@replace match.value
        (if (match.value[0].isUpperCase()) letter.uppercaseChar() else letter) + match.value
    }

    /** [text] with the apostrophes comics leave out, or draw too close to the letters: "CANT", "ILL LEAVE". */
    fun withApostrophes(text: String): String = WITHOUT_APOSTROPHE.replace(text) { match ->
        val word = match.value
        val small = word.lowercase()
        if (small == "ill" && isIll(text.take(match.range.first), text.drop(match.range.last + 1))) return@replace word
        val at = APOSTROPHE_AT[small] ?: (word.length - 1)
        word.take(at) + "'" + word.drop(at)
    }

    /** Whether "ill" between [before] and [after] is the word, and not "I'll". */
    private fun isIll(before: String, after: String): Boolean {
        val last = plain(before.trimEnd().takeLastWhile { it.isLetter() || it == '\'' || it == '’' })
        val next = plain(after.trimStart().takeWhile { it.isLetter() || it == '\'' || it == '’' })
        // "I'll" is always "I'll" something
        val isLast = next.isEmpty() || !after.startsWith(' ')
        return last in BEFORE_ILL || (last.isNotEmpty() && isLast) || next in AFTER_ILL
    }

    /** "san", and "san's" or "saaan" as well. */
    private fun isHonorific(word: String) = word.removeSuffix("'s").replace(DRAWN_OUT, "$1") in HONORIFICS

    private fun isI(word: String) = plain(word) in FORMS_OF_I

    /**
     * Whether [word] is likely a name: no everyday word, nor two written
     * together, nor a long one misread by a letter, nor a sound.
     */
    private fun isName(word: String): Boolean {
        val name = stem(plain(word))
        return hasList && name.length >= 3 && name.all(Char::isLetter) && name.any { it in VOWELS } &&
            !LONG_SOUND.containsMatchIn(name) && !isCommon(name) && !isTwoWords(name) && !isMisread(name)
    }

    private fun isWord(word: String) = word == "a" || isI(word) || isCommon(word) || isCommon(stem(word))

    private fun isTwoWords(word: String) =
        (3..word.length - 3).any { isCommon(word.take(it)) && isCommon(word.drop(it)) }

    /** Whether [word] is one letter more, less, other or swapped away from an everyday one. */
    private fun isMisread(word: String): Boolean {
        if (word.length < MIN_MISREAD) return false
        return word.indices.any { i ->
            val before = word.take(i)
            val after = word.drop(i + 1)
            isCommon(before + after) ||
                (after.isNotEmpty() && isCommon(before + after[0] + word[i] + after.drop(1))) ||
                ('a'..'z').any { isCommon(before + it + after) || isCommon(before + it + word[i] + after) }
        } || ('a'..'z').any { isCommon(word + it) }
    }

    private fun plain(word: String) = word.lowercase().replace('’', '\'').trim('\'')

    /** A plain word without what is written together with it: "keima's", "i'll". */
    private fun stem(word: String) = ENDING.replace(word, "")

    companion object {
        /** How a translator's note on a sound starts; each of the 45 in the test pages is a text of its own. */
        internal val SOUND_NOTE = Regex("^SFX ?:", RegexOption.IGNORE_CASE)

        private val HONORIFICS = setOf(
            "san", "sama", "chan", "kun", "tan", "senpai", "sensei", "dono",
            "nim", "ssi", "hyung", "noona", "nuna", "oppa", "unnie",
        )

        /** Short words in capitals that are said letter by letter, though the list may have them. */
        private val ABBREVIATIONS =
            setOf("OK", "TV", "ID", "PC", "AI", "US", "IT", "UK", "EU", "UN", "VR", "AC", "HP", "MP", "PE")
        private val HUMMED = Regex("H+M+|MM+")
        private val DRAWN_OUT = Regex("""(\p{L})\1{2,}""")

        /** Knows only what a cry looks like. */
        private val CRIES = SoundWords()

        /** What a sentence starts or goes on with after a dash, and no word is made of. */
        private val SMALL_WORDS = setOf(
            "i", "he", "she", "it", "we", "they", "you", "this", "that",
            "but", "and", "no", "so", "if", "or", "then", "what",
        )
        private val FORMS_OF_I = setOf("i", "i'm", "i'll", "i've", "i'd")

        /** Where the apostrophe was in words that are no other without it, and in "ill"; in "cant" it is before the T. */
        private val APOSTROPHE_AT = mapOf(
            "ill" to 1, "im" to 1, "ive" to 1, "youre" to 3, "youve" to 3, "youll" to 3, "theyre" to 4, "theyve" to 4,
            "theyll" to 4, "weve" to 2, "thats" to 4, "whats" to 4, "theres" to 5, "heres" to 4, "hes" to 2,
            "shes" to 3,
        )
        private val WITHOUT_APOSTROPHE = Regex(
            """(?<![\p{L}\p{N}'’-])(?<!- )(""" + APOSTROPHE_AT.keys.joinToString("|") +
                """|(ca|wo|do|did|does|is|was|are|were|could|would|should|have|has|had|ai)nt)(?![\p{L}\p{N}'’-])""",
            RegexOption.IGNORE_CASE,
        )

        /** What "ill" as a word of its own stands after, and before. */
        private val BEFORE_ILL = setOf(
            "am", "is", "are", "was", "were", "be", "been", "being", "i'm", "you're", "he's", "she's", "it's",
            "they're", "we're", "feel", "feels", "feeling", "felt", "fall", "falls", "falling", "fell", "fallen",
            "look", "looks", "looked", "get", "gets", "getting", "got", "become", "became", "very", "too", "not",
            "really", "seriously", "mentally", "terminally", "critically", "gravely", "chronically", "the", "an", "any",
            "no", "of", "speak", "bode", "bodes", "take", "taken", "wish",
        )
        private val AFTER_ILL = setOf(
            "and", "or", "but", "in", "at", "from", "with", "because", "since", "when", "effects", "will", "omen",
            "health", "people", "person", "man", "woman", "men", "women", "child", "children", "patient", "patients",
            "mother", "father", "brother", "sister", "wife", "husband",
        )

        /** Eight letters and more, by itself: shorter ones are a letter away from too many. */
        private val LONG_WORD = Regex("""(?<![\p{L}\p{N}'’-])(?<!- )\p{L}{8,}(?![\p{L}\p{N}'’-])""")

        private const val VOWELS = "aeiouy"

        /** Shorter ones are a letter away from some word whatever they are. */
        private const val MIN_MISREAD = 7

        private val LINE_END = Regex("""([\p{L}'’]+)-\s+([\p{L}'’]+)""")
        private val NEIGHBOURS = Regex("""(?<![\p{L}\p{N}'’-])([\p{L}'’]{2,})\s+([\p{L}'’]{2,})(?![\p{L}\p{N}'’-])""")
        private const val SENTENCE_END = ".!?…"

        /** Everyday words whose letters look the same in both cases, or nearly; nobody stresses them. */
        // Words with capitals inside: so many of them, and one in so many of the longer words
        private const val LONG_ENOUGH = 3
        private const val MANY_MIXED = 2
        private const val FEW_WORDS_EACH = 5

        private val SMALL_AS_CAPITALS = setOf("SO", "IF", "IS", "OF", "OR", "AS")

        /** "TVs" */
        private val PLURAL_OF_LETTERS = Regex("\\p{Lu}{2,}s")
        private val WORD = Regex("""\p{L}[\p{L}'’-]*""")
        private val ENDING = Regex("'(s|ll|d|re|ve|m)$")
        private val LONG_SOUND = Regex("""(.)\1\1""")
    }
}
