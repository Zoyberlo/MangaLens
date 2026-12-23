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
            end in HONORIFICS -> "$first-$second"
            isCommon(start + end) -> first + second
            // A stutter
            start.length == 1 && end.startsWith(start) -> "$first-$second"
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

    /**
     * [sentence], which is not shouted, without the capitals inside its common
     * words: "sUPport", "He USes". Some letters look the same in both cases, and
     * the recognizers then give either; a translator takes such a word for a name.
     */
    fun withoutStrayCapitals(sentence: String): String = WORD.replace(sentence) { match ->
        val word = match.value
        val small = word.lowercase()
        val isStray = (word.any(Char::isLowerCase) && word.drop(1).any(Char::isUpperCase)) || word in SMALL_AS_CAPITALS
        if (!isStray || PLURAL_OF_LETTERS.matches(word) || !isWord(plain(small))) return@replace word
        val before = sentence.take(match.range.first).lastOrNull { it.isLetterOrDigit() || it in SENTENCE_END }
        val isCapital = before == null || before in SENTENCE_END || isI(small)
        if (isCapital) small.replaceFirstChar(Char::uppercaseChar) else small
    }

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

        /** What a sentence starts or goes on with after a dash, and no word is made of. */
        private val SMALL_WORDS = setOf(
            "i", "he", "she", "it", "we", "they", "you", "this", "that",
            "but", "and", "no", "so", "if", "or", "then", "what",
        )
        private val FORMS_OF_I = setOf("i", "i'm", "i'll", "i've", "i'd")

        private const val VOWELS = "aeiouy"

        /** Shorter ones are a letter away from some word whatever they are. */
        private const val MIN_MISREAD = 7

        private val LINE_END = Regex("""([\p{L}'’]+)-\s+([\p{L}'’]+)""")
        private val NEIGHBOURS = Regex("""(?<![\p{L}\p{N}'’-])([\p{L}'’]{2,})\s+([\p{L}'’]{2,})(?![\p{L}\p{N}'’-])""")
        private const val SENTENCE_END = ".!?…"

        /** Everyday words whose letters look the same in both cases, or nearly; nobody stresses them. */
        private val SMALL_AS_CAPITALS = setOf("SO", "IF", "IS", "OF", "OR", "AS")

        /** "TVs" */
        private val PLURAL_OF_LETTERS = Regex("\\p{Lu}{2,}s")
        private val WORD = Regex("""\p{L}[\p{L}'’-]*""")
        private val ENDING = Regex("'(s|ll|d|re|ve|m)$")
        private val LONG_SOUND = Regex("""(.)\1\1""")
    }
}
