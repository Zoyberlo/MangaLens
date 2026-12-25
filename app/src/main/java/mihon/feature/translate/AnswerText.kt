package mihon.feature.translate

/**
 * Tidies what a translator sent back, by the text it was sent: everyday phrases
 * come back in small letters and without their mark ("What's going on?" as "що
 * відбувається"), and cries not at all ("Kyaa!!"). Android-free, covered by
 * `AnswerTextTest`.
 */
internal object AnswerText {

    /** [answer] to [source], as that was sent, in the language [to], with the capital, the marks and the cries it lacks. */
    fun tidy(source: String, answer: String, to: String): String {
        val written = if (to == UKRAINIAN) withCall(source, withCries(source, answer)) else answer
        val isSmall = startsSmall(source, written)
        val parted = if (isSmall) withFirstMark(source, written) else written
        val marked = withEndMark(source, parted)
        return if (isSmall) capitalized(marked) else marked
    }

    /** Whether [answer] starts with a small letter and [source] with a capital. After "..." a sentence goes on. */
    private fun startsSmall(source: String, answer: String): Boolean {
        val first = source.firstOrNull(Char::isLetter) ?: return false
        val own = answer.firstOrNull(Char::isLetter) ?: return false
        return first.isUpperCase() && own.isLowerCase() && !GOES_ON.containsMatchIn(source)
    }

    private fun capitalized(text: String): String {
        val at = text.indexOfFirst(Char::isLetter)
        return text.replaceRange(at, at + 1, text[at].uppercase())
    }

    /**
     * [answer] with the mark after its first sentence: "I don't know. We've been friends" comes back as "не
     * знаю Ми дружимо". The next sentence is told by its capital, so not where the first one has a name in it.
     */
    private fun withFirstMark(source: String, answer: String): String {
        val first = FIRST_SENTENCE.find(source) ?: return answer
        val words = first.groupValues[1].split(' ').drop(1).map { it.trim { char -> !char.isLetter() } }
        if (words.any { it.firstOrNull()?.isUpperCase() == true && !it.startsWith("I") }) return answer
        val end = NEXT_SENTENCE.find(answer)?.takeIf { answer.take(it.range.first).none { char -> char in MARKS } }
            ?: return answer
        return answer.replaceRange(end.range.first + 1, end.range.first + 1, first.groupValues[2])
    }

    /** [answer] with the mark at the end of [source], when it has none at all. */
    private fun withEndMark(source: String, answer: String): String {
        val mark = END_MARK.find(source)?.groupValues?.get(1) ?: return answer
        return if (answer.lastOrNull()?.isLetterOrDigit() == true) answer + mark else answer
    }

    /**
     * [answer] with the cries that came back as they are in [source] in Ukrainian letters: "Uwaa-" as "Уваа-". Not in a
     * sentence nobody translated, which has to be known for one: the "ha" of a line of Japanese in Latin letters.
     */
    private fun withCries(source: String, answer: String): String {
        val words = LATIN.findAll(answer).map { it.value }.toList()
        if (answer.none { it in CYRILLIC } && !words.all(CRIES::areAll)) return answer
        return LATIN.replace(answer) { word ->
            val isKept = Regex("(?i)(?<!\\p{L})" + Regex.escape(word.value) + "(?!\\p{L})").containsMatchIn(source)
            if (isKept && CRIES.areAll(word.value)) inUkrainian(word.value) else word.value
        }
    }

    /** [answer] with "Ей" for the "Привіт" that a "Hey!" alone comes back as: on a page it calls somebody, and greets nobody. */
    private fun withCall(source: String, answer: String): String {
        val greeting = GREETING.find(answer)?.takeIf { CALL.containsMatchIn(source) } ?: return answer
        return answer.replaceRange(greeting.range, if (greeting.value[0].isUpperCase()) "Ей" else "ей")
    }

    private fun inUkrainian(cry: String): String {
        var left = cry.lowercase()
        // The H at the end only draws it out
        if (left.length > 3) left = left.replace(SILENT_H, "")
        // "Teehee", but "EEEEK" for as long as it is
        left =
            LONG_E.replace(left) { "і".repeat(if (it.value.length == 2 && it.range.first > 0) 1 else it.value.length) }
        val written = StringBuilder()
        while (left.isNotEmpty()) {
            val letter = LETTERS.firstOrNull { (latin, _) -> left.startsWith(latin) }
            written.append(letter?.second ?: left.take(1))
            left = left.drop(letter?.first?.length ?: 1)
        }
        return when {
            cry.length > 1 && cry.all(Char::isUpperCase) -> written.toString().uppercase()
            cry[0].isUpperCase() -> written.toString().replaceFirstChar(Char::uppercaseChar)
            else -> written.toString()
        }
    }

    private const val UKRAINIAN = "uk"
    private const val MARKS = ".!?…"
    private val CYRILLIC = '\u0400'..'\u04FF'
    private val CALL = Regex("""^\W*hey(?=\W*$|[!.?…~])""", RegexOption.IGNORE_CASE)
    private val GREETING = Regex("""(?<=^\W{0,3})привіт(?!\p{L})""", RegexOption.IGNORE_CASE)
    private val GOES_ON = Regex("""^\W*(\.\.|…)""")
    private val FIRST_SENTENCE = Regex("""^([^.!?…]+)([.!?…]+) \S""")
    private val NEXT_SENTENCE = Regex("""\p{Ll} (?=\p{Lu})""")
    private val END_MARK = Regex("""([.!?…~]+)['"”’)]*$""")
    private val LATIN = Regex("""(?<![\p{L}\p{N}.@/])[A-Za-z]{2,}(?![\p{L}\p{N}@/]|\.\p{L})""")
    private val SILENT_H = Regex("(?<=[aou])h+$")
    private val LONG_E = Regex("e{2,}")

    /** Knows only what a cry looks like: a word of the sounds' list was translated. */
    private val CRIES = SoundWords()

    /** The longer first. */
    private val LETTERS = listOf(
        "sh" to "ш", "ch" to "ч", "wh" to "в", "ya" to "я", "yu" to "ю", "ye" to "є", "yo" to "йо",
        "a" to "а", "b" to "б", "c" to "к", "d" to "д", "e" to "е", "f" to "ф", "g" to "ґ", "h" to "х", "i" to "і",
        "j" to "дж", "k" to "к", "l" to "л", "m" to "м", "n" to "н", "o" to "о", "p" to "п", "q" to "к", "r" to "р",
        "s" to "с", "t" to "т", "u" to "у", "v" to "в", "w" to "в", "x" to "кс", "y" to "й", "z" to "з",
    )
}
