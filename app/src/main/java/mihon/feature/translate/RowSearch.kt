package mihon.feature.translate

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** A piece of the page as both recognizers read it, and the [text] decided on. */
class CropReading(val text: String, val first: LineReading?, val second: LineReading) {

    /** Whether both read the same words. */
    val isAgreed: Boolean get() = first != null && ReadWords.of(first.text) == ReadWords.of(second.text)
}

/**
 * Rows of text ML Kit did not find, or found a scrap of. It skips whole rows of
 * small captions, and [MissedInk] then brings back only scraps too, while both
 * recognizers read such a row without a mistake once they get all of it. So a
 * scrap is read again as wide as the lines above and below it.
 *
 * A row has to read well to be taken for text at all ([accepts]): the drawing
 * has letter-like ink as well.
 *
 * [read] reads boxes, with so much room at their ends. Android-free;
 * `RereadPagesTest` holds it to 85 pages.
 */
class RowSearch(
    private val grey: Luma,
    private val ink: MissedInk,
    private val costs: WordCosts,
    private val read: (boxes: List<TextBox>, sideRoom: Float) -> List<CropReading?>,
) {
    private val tried = HashSet<List<Int>>()

    /** [lines] and the rows found between them, which may take the place of lines that were scraps of them. */
    fun withMissedRows(lines: List<ReadLine>): List<ReadLine> {
        val all = lines.toMutableList()
        repeat(MAX_ROUNDS) {
            val rows = ink.find(all.map { it.box }).rows
                .sortedWith(compareBy({ it.box.top }, { it.box.left }))
                .filter { row -> tried.add(listOf(row.box.left / 4, row.box.top / 4)) }
            var isChanged = false
            for ((row, reading) in rows.zip(read(rows.map { it.box }, SIDE_ROOM))) {
                if (reading == null || all.any { it.found == null && it.box.isOver(row.box) }) continue
                val whole = wholeRow(row.box, reading.text, all)
                val text = when {
                    whole != null -> null
                    accepts(reading, row.isSingle) -> reading.text
                    else -> endOfBrokenWord(row.box, reading.text, all) ?: continue
                }
                if (whole != null) all -= whole.scraps.toSet()
                all += whole?.line ?: ReadLine(row.box, text!!, found = null, reading.first, reading.second)
                isChanged = true
            }
            // A row that stands may be a scrap as well, now that there are more lines round it
            for (row in all.filter { it.found == null }) {
                val whole = wholeRow(row.box, row.text, all - row) ?: continue
                all -= (whole.scraps + row).toSet()
                all += whole.line
                isChanged = true
                break
            }
            if (!isChanged) return all
        }
        return all
    }

    private class Whole(val line: ReadLine, val scraps: List<ReadLine>)

    /** The row [box], which reads as [text], over the width of the lines right above and below it, if that reads better. */
    private fun wholeRow(box: TextBox, text: String, others: List<ReadLine>): Whole? {
        val size = box.height
        val neighbours = others.map { it.box }.filter { other ->
            val gap = max(other.top - box.bottom, box.top - other.bottom)
            across(box, other) > 0 && gap < 1.1 * size && gap > -0.5 * size &&
                size > 0.55 * other.height && size < 1.5 * other.height
        }
        val band = box.asWideAs(neighbours)
        if (band.width <= box.width + 0.6 * size) return null
        if (!tried.add(with(band) { listOf(left / 4, top / 4, right / 4, bottom / 4) })) return null
        val scraps = others.filter { other ->
            along(other.box, band) > 0.5 * min(size, other.box.height) && across(other.box, band) > 0
        }
        if (scraps.any { it.box.width > 0.5 * band.width }) return null

        val whole = band.asWideAs(scraps.map { it.box })
        val reading = read(listOf(whole), SIDE_ROOM).single() ?: return null
        val isBetter = reading.isAgreed && accepts(reading) && lettersOf(reading.text) > lettersOf(text) &&
            scraps.all { plain(it.text) in plain(reading.text) }
        if (!isBetter) return null
        // The widest scrap stays known as what ML Kit found of the row
        val scrap = scraps.filter { it.found != null }.maxByOrNull { it.box.width }
        return Whole(reading.asRow(whole, scrap?.found), scraps)
    }

    /** ML Kit's corners are its scrap's, so the row goes without. */
    private fun CropReading.asRow(box: TextBox, scrap: FoundLine?) =
        ReadLine(box, text, scrap?.let { FoundLine(it.box, corners = null, it.mlKit) }, first, second)

    /**
     * [lines] with those that are a scrap of a row, "TRA" of "TRACK TEAM. WHAT",
     * made whole: there is ink beside them, as wide as the lines above and below
     * reach.
     */
    fun withWholeRows(lines: List<ReadLine>): List<ReadLine> {
        val all = lines.toMutableList()
        for (line in lines) {
            if (line !in all) continue
            val others = all - line
            val band = bandOf(line.box, others.map { it.box }) ?: continue
            val beside = others.filter { other ->
                along(other.box, band) > 0.3 * other.box.height && across(other.box, band) > 0
            }
            // A line of real words beside it is a text of its own
            val standsAlone = beside.any { other ->
                other.box.width > 0.5 * band.width || other.text.split(' ').all { costs.of(it) <= WordCosts.RARE }
            }
            if (standsAlone || !hasInkBeside(line.box, band)) continue

            val reading = read(listOf(band), OcrLayout.CROP_SIDE_PADDING).single() ?: continue
            val whole = plain(reading.text)
            val isBetter = reading.isAgreed && accepts(reading) &&
                lettersOf(reading.text) >= lettersOf(line.text) + 3 && plain(line.text).take(2) in whole &&
                beside.all { plain(it.text).take(3) in whole }
            if (!isBetter) continue
            all[all.indexOf(line)] = reading.asRow(band, line.found)
            all -= beside.toSet()
        }
        return all
    }

    /** How wide the row of the scrap [box] may be by the lines [others] round it; null when it is no scrap. */
    private fun bandOf(box: TextBox, others: List<TextBox>): TextBox? {
        val size = box.height
        if (size > 1.5 * box.width) return null
        val neighbours = others.filter { other ->
            val gap = max(other.top - box.bottom, box.top - other.bottom)
            across(box, other) > -size && gap > -0.9 * size && gap < 1.1 * size &&
                size > 0.3 * other.height && size < 1.8 * other.height
        }
        return box.asWideAs(neighbours).takeIf { it.width >= box.width + 1.5 * size && box.width <= 0.6 * it.width }
    }

    /** Whether over a quarter of [band]'s rows have an edge left or right of [box]. */
    private fun hasInkBeside(box: TextBox, band: TextBox): Boolean {
        val away = box.height / 3
        val sides = listOf(
            TextBox(band.left, band.top, max(band.left, box.left - away), band.bottom),
            TextBox(min(band.right, box.right + away), band.top, band.right, band.bottom),
        )
        return sides.filter { it.width > 0.5 * box.height }.mapNotNull(grey::clip).any { side ->
            val inked = (side.top until side.bottom).count { y ->
                (side.left + 1 until side.right).any { x -> abs(grey.at(x, y) - grey.at(x - 1, y)) > EDGE }
            }
            inked > 0.25 * side.height
        }
    }

    /**
     * [text] of the row [box] when it goes on with a word broken in the line
     * right above, "TION!!" after "PROVOCA-": that is proof enough. A space comes
     * back where the word ends and more follows.
     */
    private fun endOfBrokenWord(box: TextBox, text: String, others: List<ReadLine>): String? {
        val (ending, rest) = WORD_START.find(text.trim())?.destructured ?: return null
        if (ending.length < 2) return null
        val isEnd = others.any { line ->
            val gap = box.top - line.box.bottom
            val broken = BROKEN_WORD.find(line.text.trim())?.groupValues?.get(1) ?: return@any false
            gap > -0.5 * box.height && gap < 1.1 * box.height &&
                across(box, line.box) > 0.3 * min(box.width, line.box.width) && costs.of(broken + ending) == 0.0
        }
        if (!isEnd) return null
        return ending + (if (rest.firstOrNull()?.isLetterOrDigit() == true) " " else "") + rest
    }

    /**
     * Whether a row reads like text: surely, or by both recognizers alike, all
     * words known and one of them common. A word broken at the row's end counts
     * when a common one starts so. [isSingle]: one letter between two lines.
     */
    private fun accepts(reading: CropReading, isSingle: Boolean = false): Boolean {
        val text = reading.text
        val confidence = reading.second.confidence
        if (isSingle) return text.filter(Char::isLetterOrDigit) in SINGLE_LETTERS && confidence >= MIN_SINGLE_CONFIDENCE
        val isSame = reading.first != null && ReadWords.of(reading.first.text) == ReadWords.of(text)
        fun isBroken(word: String) = isSame && word.length > 3 && word.endsWith('-') &&
            costs.isStart(word.dropLast(1).lowercase())

        val words = text.split(' ').filter { word -> word.any(Char::isLetter) }
        return confidence >= (if (isSame) MIN_AGREED_CONFIDENCE else MIN_CONFIDENCE) &&
            text.count(Char::isLetter) >= 2 && words.isNotEmpty() &&
            words.all { costs.of(it) <= WordCosts.RARE || isBroken(it) } &&
            words.any { costs.of(it) == 0.0 || isBroken(it) }
    }

    private fun lettersOf(text: String) = text.count(Char::isLetterOrDigit)

    private fun plain(text: String) = text.filter(Char::isLetterOrDigit).lowercase()

    private fun along(a: TextBox, b: TextBox) = min(a.bottom, b.bottom) - max(a.top, b.top)

    private fun across(a: TextBox, b: TextBox) = min(a.right, b.right) - max(a.left, b.left)

    /** Whether this box covers over half of [other]'s width and height. */
    private fun TextBox.isOver(other: TextBox) =
        across(this, other) > 0.5 * other.width && along(this, other) > 0.5 * other.height

    /** This box, its height kept, reaching as far left and right as any of [others]. */
    private fun TextBox.asWideAs(others: List<TextBox>) =
        TextBox(
            min(left, others.minOfOrNull { it.left } ?: left),
            top,
            max(
                right,
                others.maxOfOrNull { it.right } ?: right,
            ),
            bottom,
        )

    companion object {
        /** Less room at the ends than a line gets: these boxes reach to their last letter. */
        const val SIDE_ROOM = 0.35f

        /** How sure the second recognizer has to be of ink beside a line. */
        const val MIN_CONFIDENCE = 0.85f
        private const val MIN_AGREED_CONFIDENCE = 0.6f
        private const val MIN_SINGLE_CONFIDENCE = 0.8f

        // A row is sometimes reached only from the one below it, found the round before
        private const val MAX_ROUNDS = 6

        /** Grey levels between two pixels side by side. */
        private const val EDGE = 40

        private val SINGLE_LETTERS = setOf("I", "A")
        private val BROKEN_WORD = Regex("([A-Za-z']+)-$")
        private val WORD_START = Regex("^([A-Za-z']+)(.*)$")
    }
}
