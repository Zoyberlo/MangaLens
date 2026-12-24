package mihon.feature.translate

/**
 * How much a word costs a reading: nothing for a common one or a number, a
 * little for one only the big word list has, a lot for one nobody knows.
 *
 * Two lists, because the big one ([listed], 370,000 entries) holds "andi", "zo"
 * and "astone": it calls a garble a word. [common] is 79,000 everyday ones,
 * [frequent] the 39,000 of them met most. All take a word in lower case, and
 * [startsCommon] the start of one. [sounds]: what no list has for a word.
 */
class WordCosts(
    private val common: (String) -> Boolean,
    private val listed: (String) -> Boolean,
    private val frequent: (String) -> Boolean = common,
    private val startsCommon: (String) -> Boolean = { false },
    val sounds: SoundWords = SoundWords(),
) {

    /** Whether a common word, two letters longer at least, starts with [part], which is in lower case. */
    fun isStart(part: String): Boolean = part.length > 1 && startsCommon(part)

    /** The cost of [token], a word with any punctuation around or in it: its dearest part's. */
    fun of(token: String): Double {
        // Or a dot is dearer to nobody than the M
        if (BROKEN_OFF.matches(token)) return 0.0
        val parts = token.lowercase().replace('’', '\'').replace('‘', '\'')
            .split(NOT_WORD).map { it.trim('\'') }.filter { it.isNotEmpty() }
        return parts.maxOfOrNull { costOf(it, alone = parts.size == 1) } ?: 0.0
    }

    /** The cost of every word of [text], added up. */
    fun ofAll(text: String): Double = text.split(' ').sumOf { if (it.isEmpty()) 0.0 else of(it) }

    /**
     * [token] as two to four frequent words that lost their spaces, every way
     * there is: "OFAJOB" as "OF A JOB". Punctuation round it stays.
     */
    fun splits(token: String): List<String> {
        val start = token.indexOfFirst(Char::isLetterOrDigit)
        val end = token.indexOfLast(Char::isLetterOrDigit) + 1
        if (end - start < 4) return emptyList()
        val word = token.substring(start, end).replace('’', '\'')
        if (word.any { it != '\'' && it !in 'a'..'z' && it !in 'A'..'Z' }) return emptyList()
        val found = mutableListOf<String>()
        fun split(from: Int, words: List<String>) {
            if (from == word.length) {
                if (words.size > 1) found += token.take(start) + words.joinToString(" ") + token.drop(end)
                return
            }
            if (words.size == MAX_SPLIT) return
            for (to in from + 1..word.length) {
                val part = word.substring(from, to)
                if (standsAlone(part.lowercase())) split(to, words + part)
            }
        }
        split(0, emptyList())
        return found
    }

    /** Whether [token] is no word anybody knows well, but likely frequent ones without their spaces: "GOHOME", "IWAS". */
    fun isGlued(token: String): Boolean = of(token) > 0 &&
        splits(token).any { split -> token.count(Char::isLetter) >= MIN_GLUED || STARTS_WITH_I.matches(split) }

    private fun standsAlone(word: String) = when {
        word.length == 1 -> word == "i" || word == "a"
        '\'' in word -> word in SPLIT_CONTRACTIONS
        else -> frequent(word)
    }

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
        private const val MAX_SPLIT = 4

        /** A word broken off after its first letter: "M-..." */
        private val BROKEN_OFF = Regex("""\W*\p{L}[-—]\W*""")

        // Shorter ones fall into words by chance: "HOWE" is "HO WE"
        private const val MIN_GLUED = 6

        // But an "I" stands before a verb: one frequent word, long enough to be no chance
        private val STARTS_WITH_I = Regex("[^\\p{L}]*I \\p{L}{3,}[^\\p{L}]*", RegexOption.IGNORE_CASE)

        private val SPLIT_CONTRACTIONS = setOf(
            "i'm", "i'll", "i've", "i'd", "it's", "don't", "can't", "that's", "you're", "he's", "she's", "what's",
            "let's", "won't", "didn't", "isn't",
        )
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
     * read other words, or it holds a mark stuck between two ("AS.WELL?"), which
     * the translator takes for a sentence's end, or two words without their space,
     * or a word that is not common and is not quite sure of it. Of the 122 lines it
     * was sure of on 85 pages the second changed not one word, and it takes ten
     * times as long.
     */
    fun needsSecond(first: LineReading, mlKit: String): Boolean =
        ReadWords.of(first.text) != ReadWords.of(mlKit) || hasStuckMark(first.text) ||
            isLikeWord(first.text) ||
            first.text.split(' ').any { costs.isGlued(it) || (first.confidence < SURE && costs.of(it) > 0) }

    /** Whether [text] is a number that some lettering has for a word: "15", "50". */
    private fun isLikeWord(text: String): Boolean {
        val digits = text.filter(Char::isLetterOrDigit)
        val word = TextSlips.lettered(digits)
        return digits.length >= 2 && digits.all(Char::isDigit) && word.all(Char::isLetter) && costs.of(word) == 0.0
    }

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
            // "IS" alone on its line, a slanted 15 to the other two: a number would be one to the second as well
            if (words.size == 1 && cost == 0.0 && second.best.confidence >= SURE_OF_WORD &&
                others.all { readsAsDigits(word.text, it) } && word.text.none(Char::isDigit)
            ) {
                continue
            }
            val digits = fromMlKit[index].orEmpty().firstOrNull { readsAsDigits(word.text, it) }
            if (cost > 0 && digits != null) {
                chosen[index] = digits
                continue
            }
            val contraction = others.firstOrNull { readsAsContraction(word.text, it) }
            if (contraction != null) {
                chosen[index] = contraction
                continue
            }

            wordForNumber(word.text, others)?.let {
                chosen[index] = it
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
            // The step that joins a word broken at a line's end needs its hyphen
            if (word.text == chosen[index] + "-") chosen[index] = word.text
            if (' ' !in chosen[index] && costs.of(chosen[index]) == WordCosts.UNKNOWN) {
                chosen[index] = withSpaces(chosen, index, first, second)
            }
        }
        return chosen.joinToString(" ")
    }

    /**
     * The common word among [others] that [word], a number no other reader has,
     * was read for: "IS" for "15".
     */
    private fun wordForNumber(word: String, others: List<String>): String? {
        fun digitsOf(text: String) = text.uppercase().filter(Char::isLetterOrDigit)
        val number = digitsOf(word)
        if (number.length < 2 || !number.all(Char::isDigit) || others.size < 2) return null
        if (others.any { digitsOf(it).all(Char::isDigit) }) return null
        return others.firstOrNull { other ->
            val letters = digitsOf(other)
            letters.all(Char::isLetter) && costs.of(other) == 0.0 &&
                letters.map { LOOK_ALIKES[it] ?: it }.joinToString("") == number
        }
    }

    /**
     * The word at [index] of [line], which nobody knows, as the common words it
     * is made of when neither recognizer minds the spaces much: at a real one
     * the line loses under 6 of its log-probability, inside a word 7 and more.
     */
    private fun withSpaces(line: List<String>, index: Int, first: LineScores, second: LineScores): String {
        fun score(word: String): Double {
            val text = line.toMutableList().also { it[index] = word }.joinToString(" ")
            return second.logProbability(text) +
                FIRST_WEIGHT * first.logProbability(text).coerceAtLeast(FIRST_FLOOR)
        }
        // "DON'TDO": no name has an apostrophe inside, so the odds of the space don't matter
        costs.splits(line[index])
            .singleOrNull { split -> split.count { it == ' ' } == 1 && INNER_APOSTROPHE.containsMatchIn(split) }
            ?.let { return it }
        val whole = score(line[index])
        return costs.splits(line[index])
            .map { split ->
                val spaces = split.count { it == ' ' }
                Triple(spaces, (whole - score(split)) / spaces, split)
            }
            .filter { (_, price, split) ->
                val long = split.split(' ').all { word -> word.count(Char::isLetterOrDigit) >= 4 }
                price <= if (long) LONG_SPACE_PRICE else SPACE_PRICE
            }
            .minWithOrNull(compareBy({ it.first }, { it.second }))
            ?.third ?: line[index]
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

    /** "PM" where another read "I'M": the apostrophe closes the I to a P. */
    private fun readsAsContraction(word: String, other: String): Boolean {
        val ending = CONTRACTION_OF_I.matchEntire(other)?.groupValues?.get(1) ?: return false
        return ReadWords.of(word) == listOf("P" + ending.uppercase())
    }

    internal companion object {
        /** How sure the first recognizer is of a line that the second is not needed for. */
        const val SURE = 0.985f

        /** And the second of a word the others take for a number. */
        const val SURE_OF_WORD = 0.95f

        /** Whether a mark stands between two letters with no space. */
        fun hasStuckMark(text: String) = STUCK_MARK.containsMatchIn(text)

        const val FIRST_WEIGHT = 0.4
        const val FIRST_FLOOR = -40.0
        const val VOTE = 1.5

        private val INNER_APOSTROPHE = Regex("""\p{L}['’]\p{L}""")

        // What a space put back may cost the line, the second between words of four letters and more
        const val SPACE_PRICE = 6.0
        const val LONG_SPACE_PRICE = 11.0

        // Log-probabilities: a space at 5%, a letter at 0.7%
        const val SPACE_CHANCE = -3f
        const val LETTER_CHANCE = -5f

        // How far past a word's first and last letter another may stand, in steps
        const val AROUND_WORD = 4

        val CONTRACTION_OF_I = Regex("[^\\p{L}]*I['’‘](m|ll|ve|d)[^\\p{L}]*", RegexOption.IGNORE_CASE)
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
