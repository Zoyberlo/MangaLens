package mihon.feature.translate

import java.text.BreakIterator
import kotlin.math.ceil

/**
 * The pure sizing rules of a translation box (`TranslationOverlayView.drawBlock`):
 * the pieces a wrapped line keeps whole, and whether the widest fits a line.
 * Android-free; covered by `OverlayTextFitTest`.
 *
 * A piece wider than its line makes `StaticLayout` cut it at any letter:
 * "назива / ється", "елегантн / о". The box never grows past the text's
 * bounds (the owner's rule, `decisions.md`), so the text shrinks until its
 * widest piece fits instead.
 */
object OverlayTextFit {

    /**
     * The pieces of [text] between the places a line may break, without the
     * spaces that end them: words, a hyphenated word's halves ("темно-",
     * "синій"), and single ideographs in Japanese or Chinese.
     *
     * The breaks come from the platform's line-break rules, the ones
     * `StaticLayout` wraps by, so a script written without spaces (Thai,
     * Japanese) is not taken for one long word, which would shrink its text to
     * the floor.
     */
    fun unbreakablePieces(text: String): List<String> {
        val breaks = BreakIterator.getLineInstance()
        breaks.setText(text)
        val pieces = mutableListOf<String>()
        var start = breaks.first()
        var end = breaks.next()
        while (end != BreakIterator.DONE) {
            text.substring(start, end).trimEnd().takeIf { it.isNotEmpty() }?.let(pieces::add)
            start = end
            end = breaks.next()
        }
        return pieces
    }

    /**
     * Whether a piece [widestPiece] wide fits a line [lineWidth] whole pixels
     * wide. One pixel of slack keeps the line's rounding from cutting the
     * piece after all.
     */
    fun fitsLine(widestPiece: Float, lineWidth: Int): Boolean = ceil(widestPiece) + 1 <= lineWidth
}
