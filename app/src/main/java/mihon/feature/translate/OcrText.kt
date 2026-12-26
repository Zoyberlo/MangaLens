package mihon.feature.translate

/**
 * The pure text handling of the translation pipeline, kept apart from the
 * classes that own network clients, ML Kit and preferences so it can be tested
 * directly. Bugs hid in these rules repeatedly — apostrophes scored as damage,
 * digits never repaired, a vowel test applied to Japanese — each silently
 * trading correct text for garbled text with nothing to catch it.
 */
object OcrText {

    internal val TranslationSourceLanguage.isCjk: Boolean
        get() = this != TranslationSourceLanguage.ENGLISH

    /**
     * Repairs digits the on-device model produced where a letter belongs.
     *
     * Comic lettering is all-caps, and at that weight `O/0`, `I/1`, `S/5`,
     * `B/8` and `Z/2` are near-identical shapes — so "SW0RD5" comes back
     * instead of "SWORDS", and the translator then faithfully mangles it.
     *
     * Only digits *inside* a word are touched, and only when the word is
     * mostly letters already, so genuine numbers survive: "CHAPTER 12", "1999"
     * and "LEVEL 5" all pass through untouched.
     */
    fun repairDigitConfusions(text: String, isWord: ((String) -> Boolean)? = null): String {
        if (text.none { it.isDigit() }) return text
        return WORD_LIKE.replace(text) { match ->
            val token = match.value
            val letters = token.count { it.isLetter() }
            val digits = token.count { it.isDigit() }
            if (letters < 2 || digits == 0 || digits > letters) return@replace token

            // Punctuation misread as a digit: "HUNTER?" comes back as "HUNTER2".
            // Dropping the stray mark loses a question mark, which is a far
            // smaller error than inventing the word "HUNTERZ".
            val withoutTrailing = token.trimEnd { it.isDigit() }
            if (isWord != null && withoutTrailing != token && isWord(withoutTrailing)) {
                return@replace withoutTrailing
            }

            val upperCase = token.count { it.isUpperCase() } >= letters - 1
            val substituted = token.mapIndexed { index, char ->
                val replacement = DIGIT_LOOKALIKES[char]
                if (replacement != null && token.hasLetterBeside(index)) {
                    if (upperCase) replacement else replacement.lowercaseChar()
                } else {
                    char
                }
            }.joinToString("")

            // With a dictionary to hand, only take the swap when it produces a
            // real word — otherwise "HUNTER2" becomes "HUNTERZ", which reads
            // worse than the digit it replaced
            if (isWord != null && substituted != token && !isWord(substituted)) token else substituted
        }
    }

    /**
     * Repairs single-letter misreadings that only a dictionary can catch.
     *
     * This font's mistakes are systematic — every L comes back as V, every R as
     * Z — so both recognition passes make the same one and agree with each
     * other. "VEARN" is a perfectly plausible string; the only thing wrong with
     * it is that no such word exists.
     *
     * Deliberately narrow, because a general spell-corrector on OCR output does
     * more harm than good:
     * - only tokens [isWord] rejects are touched at all;
     * - only substitutions from [LETTER_LOOKALIKES], the shapes this lettering
     *   actually confuses, plus one dropped trailing letter;
     * - the result must itself be a word;
     * - and if two different repairs both produce words, neither is applied.
     *
     * So "VEARN" becomes "LEARN" and "ZEASON" becomes "REASON", while a name
     * the dictionary has never heard of is left exactly as it was.
     *
     * Never touched, because a word list of 370k entries has a "word" one
     * letter away from almost any short fragment (DEF-19):
     * - half of a word split across lines: one that ends in a hyphen and the
     *   one after it ("RELA- TION- SHIP" became "RELAY- STION- SHIP"); a later
     *   step rejoins them, and needs them as they were;
     * - a token with a hyphen inside ("KAMI-SAMA");
     * - a sound repeated in the block ("DORO, DORO, DORO" became "DORA…"): a
     *   misreading does not come back letter for letter three times, a sound
     *   effect does.
     *
     * One lost space is put back instead: "I AM" read as "IAM" (both
     * recognizers, the narrow pronoun close to the next word), which the
     * lookalike I/E had turned into the archaic word "EAM".
     */
    fun repairLetterConfusions(text: String, isWord: (String) -> Boolean): String {
        val repeated = WORD_LIKE.findAll(text)
            .map { match -> match.value.filter { it.isLetter() }.uppercase() }
            .filter { it.isNotEmpty() }
            .groupingBy { it }
            .eachCount()
            .filterValues { it > 1 }
            .keys
        var afterHyphen = false
        return WORD_LIKE.replace(text) { match ->
            val token = match.value
            val splitAcrossLines = afterHyphen || token.endsWith('-')
            afterHyphen = token.endsWith('-')
            if (splitAcrossLines) return@replace token
            // No letters means nothing to repair — and "12" or "--" would make
            // prefix and suffix both the whole token, and the substring below
            // throw. That took down every bubble with a number in it.
            if (token.none { it.isLetter() }) return@replace token
            val prefix = token.takeWhile { !it.isLetter() }
            val suffix = token.takeLastWhile { !it.isLetter() }
            val core = token.substring(prefix.length, token.length - suffix.length)
            // A word with punctuation *inside* it ("YOU'E", "KAMI-SAMA") is
            // left alone: the repair works on letters, and there is no safe way
            // to splice the punctuation back into a word that changed length
            if (core.length < MIN_REPAIRED_LENGTH || !core.all { it.isLetter() }) return@replace token
            if (core.uppercase() in repeated || isWord(core)) return@replace token

            splitAfterPronoun(core)?.let { return@replace prefix + it + suffix }
            val repaired = repairCandidates(core).firstNotNullOfOrNull { tier ->
                tier.filter(isWord).distinct().singleOrNull()
            } ?: return@replace token
            prefix + matchCase(repaired, core) + suffix
        }
    }

    /**
     * "I" and the word after it, when recognition lost the space between them
     * ("IAM"). Only before the words that commonly follow the pronoun: the
     * word list would also split a name, "IGOR" into "I GOR".
     */
    private fun splitAfterPronoun(core: String): String? {
        if (core.first() != 'I') return null
        val rest = core.substring(1)
        return if (rest.lowercase() in WORDS_AFTER_I) "I $rest" else null
    }

    /**
     * Candidate repairs in order of how likely they are, most likely first.
     * Only the best tier that yields exactly one word is used.
     *
     * Swapping one letter for a shape it is genuinely confused with beats
     * inventing a letter the recognizer never reported, and treating the two as
     * equals let a spurious "WVEARN" block the obvious "LEARN".
     */
    private fun repairCandidates(letters: String): List<List<String>> {
        val lower = letters.lowercase()
        val substitutions = lower.indices.flatMap { index ->
            LETTER_LOOKALIKES[lower[index]].orEmpty().map { replacement ->
                lower.substring(0, index) + replacement + lower.substring(index + 1)
            }
        }
        // A swallowed final stroke: "WANTE" for "WANTED", "SAI" for "SAID".
        // Or a swallowed first one: "NSIST" for "INSIST" — the opening letter
        // of a line is the one the speech balloon's edge tends to clip.
        val inserted = TRAILING_LETTERS.map { lower + it } + LEADING_LETTERS.map { it + lower }
        return listOf(substitutions, inserted)
    }

    /** Keeps the repaired word looking like the one it replaced. */
    private fun matchCase(repaired: String, original: String): String = when {
        original.all { it.isUpperCase() } -> repaired.uppercase()
        original.first().isUpperCase() -> repaired.replaceFirstChar { it.uppercase() }
        else -> repaired
    }

    /**
     * Share of tokens that are not English words — the only signal that sees a
     * systematic misreading, since those produce agreeing passes and tokens
     * full of perfectly ordinary vowels.
     */
    fun unknownWordRatio(text: String, isWord: (String) -> Boolean): Float {
        val tokens = text.split(WHITESPACE)
            .map { it.filter(Char::isLetter) }
            .filter { it.length >= MIN_REPAIRED_LENGTH }
        if (tokens.isEmpty()) return 0f
        return tokens.count { !isWord(it) }.toFloat() / tokens.size
    }

    /**
     * Above this share of unrecognised words the reading is not trustworthy.
     * Comic dialogue carries names and sound effects that no dictionary holds,
     * so a third being unknown is normal; half is not.
     */
    const val MAX_UNKNOWN_WORDS = 0.5f

    /**
     * Whether [reading] can stand for ML Kit's when nothing else speaks for it:
     * under half as many characters is a line read in part, or a column of
     * vertical lettering answered with one letter (DEF-18).
     */
    fun isLongEnough(reading: String, mlKit: String): Boolean =
        reading.count { !it.isWhitespace() } * 2 >= mlKit.count { !it.isWhitespace() }

    /** Whether [text] names a web site: a scanlator's mark on the page, not something to read. */
    fun holdsSiteAddress(text: String): Boolean =
        SITE_ADDRESS.containsMatchIn(text) || SITE_OF_WORDS.matches(text.trim())

    /** Whether [text] is a site's address and nothing else: nobody says that, whatever frame is round it. */
    fun isSiteAddress(text: String): Boolean = SITE_ALONE.matches(text.trim()) && holdsSiteAddress(text)

    /**
     * Whether [text] is long and hardly one of its words is English, by [isWord]: a letter in an invented script, a
     * title in Japanese with Latin letters. A name or a cry is shorter.
     */
    fun isNoEnglish(text: String, isWord: (String) -> Boolean): Boolean {
        val words = LONGER_WORD.findAll(text).map { it.value.lowercase() }.toList()
        return words.size >= MANY_WORDS && words.count(isWord) <= words.size * HARDLY_ANY
    }

    /** Whether [text] is but the name of a group of scanlators: "ZERO SCANS". */
    fun isGroupMark(text: String): Boolean = GROUP_MARK.matches(text.trim())

    /** Whether [line] ends as a sentence does: with a mark, a quotation closed after it or not. */
    fun endsSentence(line: String): Boolean = ENDS_SENTENCE.containsMatchIn(line.trim())

    /** Whether [line] ends in the middle of one: in a broken word, or one no English sentence ends with. */
    fun isUnfinished(line: String): Boolean = SENTENCE_GOES_ON.containsMatchIn(line.trim())

    private val ENDS_SENTENCE = Regex("""[.!?…)\]"”*~:]['"”]?$""")
    private val SENTENCE_GOES_ON = Regex(
        """\p{L}-$|\b(the|a|an|of|to|my|your|his|her|our|their|and|or|but|in|on|at|for|with|is|are|was|were|""" +
            """has|have|had|will|would|can|could|should|must|you|i|we|they|that|as|by|from|if)$""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * [text] without slips no recognizer is above: "..." where two dots were read, as
     * they run close ones together, "O'CLOCK" without its apostrophe, and "IF 1 | MAY",
     * whose words are on two lines. Marks on a line of their own, "WHAT | ?!", get no space before them.
     */
    fun mended(text: String): String =
        OCLOCK.replace(TWO_DOTS.replace(text, "...").replace(LONE_ONE, "I").replace(BEFORE_MARKS, "")) {
            "${it.groupValues[1]}'${it.groupValues[2]}"
        }

    private val BEFORE_MARKS = Regex("""(?<=\S)\s+(?=[.…]*[!?][!?.…]*(?:\s|$))""")

    /** A 1 between two words that nobody counts between. */
    private val LONE_ONE = Regex(
        """(?<=\b(?:if|when|because|as|do|did|should|can)\s)1""" +
            """(?=\s(?:may|might|must|would|could|should|can|don't|know|think|want)\b)""",
        RegexOption.IGNORE_CASE,
    )
    private val OCLOCK = Regex("""\b(o)(clock)\b""", RegexOption.IGNORE_CASE)
    private val TWO_DOTS = Regex("""(?<!\.)\.\.(?!\.)""")

    /** A line at least this many times taller than wide is set on its side. */
    const val VERTICAL_LINE_ASPECT = 3

    /**
     * [text] with every capital [other], another reading of the line, has, when
     * the two have the same letters. The recognizers return some of a comic
     * font's capitals in lower case ("you" for "YOU", "ThE" for "THE"), and ML
     * Kit now and then too ("YOu"), so a letter any of them read as a capital is
     * one. Without it "you MIGHT" had too few capitals to be taken for shouting,
     * stayed as it was ([normalizeForTranslation]) and came back as "ти МОЖЕШ".
     */
    fun withCapitalsOf(other: String, text: String): String {
        val letters = other.filter(Char::isLetter)
        if (!letters.equals(text.filter(Char::isLetter), ignoreCase = true)) return text
        var next = 0
        return buildString(text.length) {
            for (c in text) {
                append(if (c.isLetter() && letters[next++].isUpperCase()) c.uppercaseChar() else c)
            }
        }
    }

    /**
     * [text] without what a bubble's outline beside it was read as: "(Can I throw (this
     * away?", "/IT'S A FAIRY TALE". A bracket that is one has another.
     */
    private fun withoutOutline(text: String): String {
        var clean = text.trimStart().removePrefix("/").removePrefix("|")
        for ((open, close) in listOf('(' to ')', '[' to ']')) {
            if (SMILEY.containsMatchIn(clean) || (open in clean) == (close in clean)) continue
            clean = clean.replace(open, ' ').replace(close, ' ')
        }
        return clean
    }

    private val INNER_TILDE = Regex("""(?<=\p{L})~+(?=\p{L})""")

    private val SMILEY = Regex("""[:;=]['-]?[()\[\]]|\d\)""")

    /**
     * Comic lettering is typically all-caps and hard-wrapped, both of which
     * badly degrade machine translation. Rejoin hyphenated line breaks, give
     * words the apostrophe or the first letter they lost, collapse whitespace,
     * and convert shouty text to sentence case, names with their capitals, or in
     * other text lower the capitals inside words ([EnglishText]). [isCommon]: is
     * this lower-case word an everyday one?
     */
    fun normalizeForTranslation(text: String, isCommon: (String) -> Boolean): String {
        val english = EnglishText(isCommon)
        val joined = english.withApostrophes(english.withFirstLetters(english.joinBroken(withoutOutline(text))))
            .replace(WHITESPACE, " ")
            // "KU~N"
            .replace(INNER_TILDE, "")
            .trim()
        if (joined.isEmpty()) return joined

        val letters = joined.filter { it.isLetter() }
        val isShouting = if (letters.length >= 4) {
            letters.count { it.isUpperCase() } > letters.length * 0.8
        } else {
            english.isShortShout(joined)
        }
        if (!isShouting) return english.withoutStrayCapitals(joined)

        val builder = StringBuilder(joined.lowercase())
        var startOfSentence = true
        for (i in builder.indices) {
            val c = builder[i]
            when {
                startOfSentence && c.isLetter() -> {
                    builder[i] = c.uppercaseChar()
                    startOfSentence = false
                }
                c in SENTENCE_END -> startOfSentence = true
            }
        }
        return english.withCapitals(builder.toString())
    }

    /**
     * Which language's model to re-read with, or null to keep what was read.
     *
     * A CJK model fed Latin lettering returns plausible-looking nonsense —
     * "SWORDSMANSHIP" comes back as "swolos manshe" — so output from a CJK
     * model holding no CJK characters means the wrong model ran. The reverse
     * case is quieter: the Latin model simply finds nothing in Japanese.
     * Without this, a mismatched language setting silently ruins every result
     * with no error anywhere.
     */
    fun fallbackLanguageFor(
        language: TranslationSourceLanguage,
        recognized: List<String>,
    ): TranslationSourceLanguage? = when {
        language.isCjk && recognized.isNotEmpty() && recognized.none(::hasCjk) ->
            TranslationSourceLanguage.ENGLISH
        !language.isCjk && recognized.isEmpty() -> TranslationSourceLanguage.JAPANESE
        else -> null
    }

    /**
     * True when a "translation" is just the source handed back.
     *
     * A provider can answer HTTP 200 with the input unchanged — lingva.ml did
     * exactly that while the fallback chain counted it as success, so the
     * moment Google stumbled the bubble filled with the original English and
     * the working provider further down the chain was never asked.
     *
     * Compared on letters and digits only, case-insensitively, so punctuation
     * and capitalisation a provider tidies up do not hide an echo.
     */
    fun isUntranslated(source: String, result: String): Boolean {
        val a = source.filter(Char::isLetterOrDigit).lowercase()
        val b = result.filter(Char::isLetterOrDigit).lowercase()
        return a.isNotEmpty() && a == b
    }

    /**
     * True when [result] cannot be a translation of [source]: the source has
     * letters and the answer has none.
     *
     * MyMemory answered "." for the sound effect `THE'`, and the page got a box
     * holding a dot. No language turns words into bare punctuation, so such an
     * answer counts as no answer, and is never cached.
     */
    fun isLetterlessAnswer(source: String, result: String): Boolean =
        source.any(Char::isLetter) && result.none(Char::isLetter)

    /**
     * True when the text is one word: a name or a sound effect when a provider
     * hands it back unchanged, while a sentence handed back is a provider that
     * stumbled. Without a space it is one too, whatever is in it: "AH+H...".
     *
     * Never true for CJK text, which has no spaces: a whole Japanese sentence
     * would count as one word.
     */
    fun isSingleWord(text: String): Boolean {
        val word = text.trim().takeIf { it.none(Char::isWhitespace) }
            ?: WORD_LIKE.findAll(text).singleOrNull()?.value
            ?: return false
        return word.any(Char::isLetter) && !hasCjk(word)
    }

    /**
     * Why a translated block is not worth a box, or null when it is. A block
     * that comes back as itself is dropped in two cases. No dictionary knows it
     * ([confident] false) and no provider could translate it: a watermark
     * ("ARVENSCANS.COM") or lettering in the art read as noise. Or it is one
     * word, a name or a sound effect, whatever its confidence: a box that
     * repeats the word under it adds nothing and hides the art.
     */
    fun echoDropReason(source: String, translation: String, confident: Boolean): String? = when {
        !isUntranslated(source, translation) -> null
        !confident -> "unreadable"
        isSingleWord(source) -> "one untranslated word"
        else -> null
    }

    /** True when the text holds Han, kana or Hangul characters. */
    fun hasCjk(text: String): Boolean = text.any { it.isCjk() }

    /** A digit flanked by a letter is a misread glyph, not a number. */
    private fun String.hasLetterBeside(index: Int): Boolean =
        (index > 0 && this[index - 1].isLetter()) ||
            (index + 1 < length && this[index + 1].isLetter())

    /** Han, kana and hangul — the scripts with no vowel letters. */
    private fun Char.isCjk(): Boolean = when (Character.UnicodeScript.of(code)) {
        Character.UnicodeScript.HAN,
        Character.UnicodeScript.HIRAGANA,
        Character.UnicodeScript.KATAKANA,
        Character.UnicodeScript.HANGUL,
        -> true
        else -> false
    }

    private val WORD_LIKE = Regex("""[\p{L}\p{Nd}'’-]+""")
    private val SITE_ADDRESS =
        Regex(
            """(?i)\b[\w-]{2,}\.(?:com|net|org|xyz|gg|io|co|info|moe|site|club|online|bid|cc|tv|jp|kr|ru|app)\b|""" +
                """\bhttps?:/|\bwww\.""",
        )

    /** With an ending that is a word too: only a long name by itself, for a full stop may lack its space. */
    private val SITE_OF_WORDS =
        Regex("""(?i)(?:\S+\s+)?[\w-]{8,}\.(?:today|me|to|in|live|top|fun|vip|link|wiki)\W*""")
    private val SITE_ALONE = Regex("""(?:https?:/+)?[\w-]+(?:\.[\w-]+)+/?""")
    private val LONGER_WORD = Regex("""\p{L}[\p{L}'’]{2,}""")
    private const val MANY_WORDS = 6
    private const val HARDLY_ANY = 0.15
    private val GROUP_MARK = Regex(
        """(?i)(?!(?:the|a|my|your|his|her|our|their|more|no|these|those|brain|body)\b)\W*""" +
            """(?:[\w'’-]+\s+){0,2}[\w'’-]*(?:scans|scanlations?|scanlators?)\W*""",
    )
    private val WHITESPACE = Regex("""\s+""")
    private val SENTENCE_END = charArrayOf('.', '!', '?', '…')

    // Only the pairs that are genuinely ambiguous in heavy all-caps lettering.
    // 4/A and 6/G are a stretch and stay out.
    private val DIGIT_LOOKALIKES = mapOf('0' to 'O', '1' to 'I', '5' to 'S', '8' to 'B', '2' to 'Z')

    // Letter pairs this hand-lettered comic face actually confuses, observed
    // from real pages: LEARN read as VEARN, REASON as ZEASON, HUNTING as
    // HUNTENG. Kept short on purpose — every extra pair is another chance to
    // rewrite a word that was right.
    private val LETTER_LOOKALIKES: Map<Char, List<Char>> = buildMap {
        listOf(
            'l' to 'v', 'r' to 'z', 'i' to 'e', 'c' to 'e', 'n' to 'h',
            'u' to 'v', 'o' to 'a', 't' to 'f', 's' to 'g', 'j' to 'd',
        ).forEach { (a, b) ->
            merge(a, listOf(b)) { old, new -> old + new }
            merge(b, listOf(a)) { old, new -> old + new }
        }
    }

    private val TRAILING_LETTERS = listOf('d', 's', 'e', 't', 'y', 'r')
    private val LEADING_LETTERS = listOf('i', 'l', 't', 'a', 's', 'b', 'w', 'h')

    private const val MIN_REPAIRED_LENGTH = 3

    // Auxiliaries and the commonest verbs after "I": a closed list, so the
    // split cannot reach a name
    private val WORDS_AFTER_I = setOf(
        "am", "was", "will", "can", "could", "would", "should", "shall", "must", "may", "might",
        "have", "had", "did", "dont", "didnt", "cant", "wont", "wasnt", "know", "knew", "think",
        "thought", "said", "see", "saw", "got", "want", "need", "guess", "mean", "just", "never",
        "also", "really", "love", "like", "feel", "told", "heard", "hope",
    )

    // Latin only, on purpose. Every source language is Latin or CJK
    // (`TranslationSourceLanguage`), and ML Kit ships no Cyrillic model, so
    // Cyrillic text never reaches this.
}
