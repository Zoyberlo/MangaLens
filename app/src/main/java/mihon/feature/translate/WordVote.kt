package mihon.feature.translate

/**
 * How much a word costs a reading: nothing for a common one or a number, a
 * little for one only the big word list has, a lot for one nobody knows.
 *
 * Two lists, because the big one ([listed], 370,000 entries) holds "andi", "zo"
 * and "astone": it calls a garble a word. [common] is 79,000 everyday ones.
 * Both take a word in lower case.
 */
class WordCosts(private val common: (String) -> Boolean, private val listed: (String) -> Boolean) {

    /** The cost of [token], a word with any punctuation around or in it: its dearest part's. */
    fun of(token: String): Double {
        val parts = token.lowercase().replace('’', '\'').replace('‘', '\'')
            .split(NOT_WORD).map { it.trim('\'') }.filter { it.isNotEmpty() }
        return parts.maxOfOrNull { costOf(it, alone = parts.size == 1) } ?: 0.0
    }

    /** The cost of every word of [text], added up. */
    fun ofAll(text: String): Double = text.split(' ').sumOf { if (it.isEmpty()) 0.0 else of(it) }

    private fun costOf(part: String, alone: Boolean): Double = when {
        isCommon(part) || NUMBER.matches(part) -> 0.0
        // "W-WHAT": a stammer's letter
        part.length == 1 -> if (!alone && part[0].isLetter()) 0.0 else UNKNOWN
        '\'' in part -> {
            val stem = ENDINGS.firstOrNull(part::endsWith)?.let(part::removeSuffix).orEmpty()
            when {
                isCommon(stem) -> 0.0
                stem.length > 2 || listed(stem) -> RARE
                else -> UNKNOWN
            }
        }
        listed(part) -> RARE
        else -> UNKNOWN
    }

    private fun isCommon(word: String) = if (word.length > 1) common(word) else word in SINGLE_LETTER_WORDS

    companion object {
        const val RARE = 2.0
        const val UNKNOWN = 6.0

        private val NOT_WORD = Regex("[^a-z0-9']+")
        private val NUMBER = Regex("\\d+(st|nd|rd|th|s|cm|kg|km|m|d|x)?")
        private val SINGLE_LETTER_WORDS = setOf("a", "i", "o")
        private val ENDINGS = listOf("'s", "'d", "'ll", "'ve", "'re", "'m")
    }
}

/**
 * Decides word by word between the readers of one line. The second recognizer
 * is the better one, so its words are the start; a word that is not common, or
 * that another reader reads differently, has to win against the others' word,
 * itself with a lost space put back, and itself with a letter changed, dropped
 * or added where the model itself was in doubt.
 *
 * A candidate wins by the probability both recognizers give the whole line with
 * it, less what its words cost ([WordCosts]), and a bonus for each reader that
 * has the same word. The weights were set on the regression set and checked on
 * 53 pages of 20 other titles; they hardly matter (`decisions.md`).
 */
class WordVote(private val costs: WordCosts) {

    /**
     * Whether PaddleOCR's reading, [first], needs the second recognizer: ML Kit
     * read other words, or it holds a word that is not common, or a mark stuck
     * between two ("AS.WELL?"), which the translator takes for a sentence's end.
     */
    fun needsSecond(first: String, mlKit: String): Boolean =
        ReadWords.of(first) != ReadWords.of(mlKit) || STUCK_MARK.containsMatchIn(first) ||
            first.split(' ').any { costs.of(it) > 0 }

    /** The line's text, out of both recognizers' scores and ML Kit's reading. */
    fun decide(first: LineScores, second: LineScores, mlKit: String): String {
        val words = wordsOf(second)
        val firstWords = first.best.text.split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return firstWords.joinToString(" ")

        val chosen = words.map { it.text }.toMutableList()
        val read = chosen.toList()
        val fromFirst = standingFor(read, firstWords)
        val fromMlKit = standingFor(read, mlKit.split(WHITESPACE).filter { it.isNotEmpty() })
        for ((index, word) in words.withIndex()) {
            val others = fromFirst[index].orEmpty() + fromMlKit[index].orEmpty()
            val cost = costs.ofAll(word.text)
            if (cost == 0.0 && others.all { sameWord(it, word.text) }) continue
            val digits = fromMlKit[index].orEmpty().firstOrNull { readsAsDigits(word.text, it) }
            if (cost > 0 && digits != null) {
                chosen[index] = digits
                continue
            }

            val candidates = LinkedHashSet<String>()
            candidates += word.text
            if (cost > 0) candidates += variants(word, second)
            candidates += others
            // A reader whose line lost or gained words has no word standing here;
            // it does not count against anyone
            val votes = (fromFirst[index] ?: listOf(word.text)) + (fromMlKit[index] ?: listOf(word.text))
            chosen[index] = candidates
                .filter { candidate ->
                    val price = costs.ofAll(candidate)
                    candidate == word.text || price < cost || (candidate in others && price <= cost)
                }
                .maxBy { candidate ->
                    val line = chosen.toMutableList().also { it[index] = candidate }.joinToString(" ")
                    second.logProbability(line) +
                        FIRST_WEIGHT * first.logProbability(line).coerceAtLeast(FIRST_FLOOR) -
                        costs.ofAll(line) +
                        VOTE * votes.count { sameWord(it, candidate) }
                }
        }
        return chosen.joinToString(" ")
    }

    private class Word(val characters: List<LineScores.Kept>) {
        val text = characters.joinToString("") { it.char.toString() }
    }

    private fun wordsOf(scores: LineScores): List<Word> {
        val words = mutableListOf<MutableList<LineScores.Kept>>()
        var open = false
        for (character in scores.kept) {
            if (character.char == ' ') {
                open = false
                continue
            }
            if (!open) words += mutableListOf<LineScores.Kept>()
            open = true
            words.last() += character
        }
        return words.map(::Word)
    }

    /** [word] with one thing other where [scores] gave it a chance: a space, a letter. */
    private fun variants(word: Word, scores: LineScores): Set<String> {
        val text = word.text
        val at = word.characters.map { it.step }
        val variants = LinkedHashSet<String>()
        val space = LineScores.indexOf(' ')
        for (cut in 1 until text.length) {
            // At a real space the model gives one 16% or more, inside a word 1.5% at most
            if ((at[cut - 1]..at[cut]).any { scores[it, space] > SPACE_CHANCE }) {
                variants += text.take(cut) + ' ' + text.drop(cut)
            }
        }
        fun eachLetter(action: (index: Int, char: Char) -> Unit) =
            LineScores.ALPHABET.forEachIndexed { index, char -> if (char != ' ') action(index + 1, char) }
        for ((place, step) in at.withIndex()) {
            eachLetter { index, char ->
                if (scores[step, index] > LETTER_CHANCE && char != text[place]) {
                    variants += text.replaceRange(place, place + 1, char.toString())
                }
            }
            if (scores[step, LineScores.BLANK] > LETTER_CHANCE) variants += text.removeRange(place, place + 1)
        }
        for (place in 0..text.length) {
            val from = if (place > 0) at[place - 1] + 1 else (at.first() - AROUND_WORD).coerceAtLeast(0)
            val until = if (place < text.length) at[place] else (at.last() + AROUND_WORD + 1).coerceAtMost(scores.steps)
            eachLetter { index, char ->
                if ((from until until).any { scores[it, index] > LETTER_CHANCE }) {
                    variants += text.take(place) + char + text.drop(place)
                }
            }
        }
        return variants.filterTo(LinkedHashSet()) { it.isNotBlank() }
    }

    /**
     * For each of [words], those of [others] standing in its place: the two
     * lines are laid over each other by the words they share, and where one
     * differs, the words between are matched up in order.
     */
    private fun standingFor(words: List<String>, others: List<String>): Map<Int, List<String>> {
        val standing = mutableMapOf<Int, List<String>>()
        var word = 0
        var other = 0
        val shared = sharedRuns(words.map(String::uppercase), others.map(String::uppercase))
        for ((atWord, atOther, length) in shared + Triple(words.size, others.size, 0)) {
            if (word < atWord && other < atOther) {
                if (atWord - word == atOther - other) {
                    for (step in 0 until atWord - word) standing[word + step] = listOf(others[other + step])
                } else if (atWord - word == 1) {
                    standing[word] = listOf(others.subList(other, atOther).joinToString(" "))
                }
            }
            word = atWord + length
            other = atOther + length
        }
        return standing
    }

    /** The runs [a] and [b] share, longest first, then to its left and right: Python's `difflib`, on words. */
    private fun sharedRuns(a: List<String>, b: List<String>): List<Triple<Int, Int, Int>> {
        fun between(aFrom: Int, aTo: Int, bFrom: Int, bTo: Int): List<Triple<Int, Int, Int>> {
            var bestA = aFrom
            var bestB = bFrom
            var length = 0
            for (i in aFrom until aTo) {
                for (j in bFrom until bTo) {
                    var run = 0
                    while (i + run < aTo && j + run < bTo && a[i + run] == b[j + run]) run++
                    if (run > length) {
                        bestA = i
                        bestB = j
                        length = run
                    }
                }
            }
            if (length == 0) return emptyList()
            return between(aFrom, bestA, bFrom, bestB) + Triple(bestA, bestB, length) +
                between(bestA + length, aTo, bestB + length, bTo)
        }
        return between(0, a.size, 0, b.size)
    }

    private fun sameWord(a: String, b: String) =
        a.replace(NOT_LETTER, "").equals(b.replace(NOT_LETTER, ""), ignoreCase = true)

    /** "ZZ" where ML Kit read "22": the letters [word] has are the look-alikes of [other]'s digits. */
    private fun readsAsDigits(word: String, other: String): Boolean {
        val letters = word.uppercase().replace(NOT_LETTER, "")
        val digits = other.replace(NOT_LETTER, "")
        return digits.isNotEmpty() && letters.length == digits.length && digits.all(Char::isDigit) &&
            letters.zip(digits).all { (letter, digit) -> letter == digit || LOOK_ALIKES[letter] == digit }
    }

    private companion object {
        const val FIRST_WEIGHT = 0.4
        const val FIRST_FLOOR = -40.0
        const val VOTE = 1.5

        // Log-probabilities: a space at 5%, a letter at 0.7%
        const val SPACE_CHANCE = -3f
        const val LETTER_CHANCE = -5f

        // How far past a word's first and last letter another may stand, in steps
        const val AROUND_WORD = 4

        val WHITESPACE = Regex("\\s+")
        val STUCK_MARK = Regex("\\p{L}[.,:;/]\\p{L}")
        val NOT_LETTER = Regex("[^\\p{L}\\p{Nd}_]")
        val LOOK_ALIKES = mapOf(
            'Z' to '2',
            'O' to '0',
            'I' to '1',
            'S' to '5',
            'B' to '8',
            'L' to '1',
            'G' to '6',
            'Q' to '0',
        )
    }
}

/** A reading's words as compared: upper case, no punctuation, a word broken at a line's end joined. */
object ReadWords {

    fun of(text: String): List<String> = text
        .replace(NOT_LATIN, " ")
        .replace(HYPHEN, "")
        .replace(APOSTROPHE, "")
        .replace(PUNCTUATION, " ")
        .uppercase()
        .replace('É', 'E')
        .split(' ')
        .filter { it.isNotEmpty() }

    private val NOT_LATIN = Regex("[\\u3000-\\u30ff\\u3400-\\u9fff\\uac00-\\ud7af\\uff00-\\uffef·]")
    private val HYPHEN = Regex("[-—–]\\s*")
    private val APOSTROPHE = Regex("['’‘´`]")
    private val PUNCTUATION = Regex("[^\\p{L}\\p{Nd}_]+")
}
