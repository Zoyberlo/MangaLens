package mihon.feature.translate

/**
 * Which letters the comic font has (Balsamiq Sans, `res/font`). `Paint.hasGlyph`
 * can't tell: it looks into the phone's other fonts too, and a text half in one
 * font and half in another is worse than one in the phone's own.
 * Covered by `ComicLettersTest`, which reads the font files.
 */
object ComicLetters {

    /** Whether the font has all letters of [text]. A digit or a mark it lacks, "№" or "₴", may come from another. */
    fun has(text: String): Boolean = text.all { char ->
        when (Character.getType(char).toByte()) {
            Character.UPPERCASE_LETTER, Character.LOWERCASE_LETTER, Character.TITLECASE_LETTER,
            Character.MODIFIER_LETTER, Character.OTHER_LETTER, Character.NON_SPACING_MARK,
            Character.COMBINING_SPACING_MARK, Character.ENCLOSING_MARK,
            -> RANGES.any { char in it }
            else -> true
        }
    }

    /** Of the languages one can translate into: Latin but for Vietnamese, and Cyrillic. */
    private val RANGES = listOf(
        'A'..'\u01FF',
        '\u0218'..'\u021B',
        '\u02BC'..'\u02BC',
        '\u0300'..'\u0304',
        '\u0306'..'\u0308',
        '\u030A'..'\u030C',
        '\u0400'..'\u045F',
        '\u0490'..'\u0493',
        '\u0496'..'\u049D',
        '\u04A0'..'\u04A5',
        '\u04AA'..'\u04C2',
        '\u04CF'..'\u04F9',
    )
}
