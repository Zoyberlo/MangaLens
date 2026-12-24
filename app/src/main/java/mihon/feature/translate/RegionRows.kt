package mihon.feature.translate

import kotlin.math.abs
import kotlin.math.min

/**
 * Where the lines so far and the second finder's [regions] do not go one to one,
 * ML Kit has cut a text badly: a box over two rows, half a row and a scrap of the
 * next. There the rows are read as the regions have them, and the better half stays.
 *
 * [read] as [RowSearch]'s. Android-free.
 */
class RegionRows(
    private val grey: Luma,
    private val costs: WordCosts,
    regions: List<TextRegion>,
    private val read: (List<RowCrop>, look: (Int, LineReading?) -> Look) -> List<CropReading?>,
) {
    private val level = regions.filter { abs(LineReader.angleOf(it.corners)) < MAX_ANGLE }
    private val judge = RowJudge(costs)

    private class Tangle(val lines: Set<Int>, val regions: Set<Int>)

    fun untangled(lines: List<ReadLine>): List<ReadLine> {
        val tangles = tanglesOf(lines)
        if (tangles.isEmpty()) return lines
        val places = tangles.flatMap { it.regions }
        val crops = places.map { RowCrop.of(level[it], grey) }
        val readings = read(crops.filterNotNull()) { _, first -> judge.lookAt(first, SURE) }.iterator()
        val readAs = places.zip(crops.map { crop -> crop?.let { readings.next() } }).toMap()

        val gone = mutableSetOf<Int>()
        val added = mutableListOf<ReadLine>()
        for (tangle in tangles) {
            val rows = tangle.regions.mapNotNull { index ->
                readAs[index]?.let { rowOf(level[index], it, tangle, lines) }
            }
            if (rows.size < tangle.regions.size || rows.any { sureness(it) < MIN_CONFIDENCE }) continue
            val before = tangle.lines.map(lines::get)
            // The regions may cut a row in two as well: "I mea" and "ean if I get"
            if (areDoubled(rows)) continue
            val (now, was) = rows.map { it.text } to before.map { it.text }
            // One line's row is one to the regions too, whatever words its halves make: "PEOPLE'S | ES ILL"
            val isOneRow = before.size == 1 && rows.all { along(it.box, rows.first().box) > 0.4 * it.box.height }
            val isBetter = (!isOneRow && judge.isBetter(now, was)) || (areOver(before) && judge.isTidier(now, was)) ||
                (areDoubled(before) && rows.all(::isSure)) || areTwoTexts(before, rows)
            if (!isBetter) continue
            gone += tangle.lines
            added += rows
        }
        return lines.filterIndexed { index, _ -> index !in gone } + added
    }

    private fun rowOf(region: TextRegion, reading: CropReading, tangle: Tangle, lines: List<ReadLine>): ReadLine? {
        val box = region.textBox.within(grey.right, grey.bottom) ?: return null
        val line = tangle.lines.map(lines::get).filter { shared(it.box, box) > 0 }.maxByOrNull { shared(it.box, box) }
        // A box that was right but for a little stays, and with it how large the text is
        if (line != null && tangle.lines.size == tangle.regions.size && line.box.height < 1.5 * box.height &&
            shared(line.box, box) > 0.7 * line.box.width * line.box.height
        ) {
            return ReadLine(line.box, reading.text, line.found, reading.first, reading.second, line.region)
        }
        val found = line?.found
            ?.let { FoundLine(it.box, region.textCorners, it.mlKit) }
        return ReadLine(box, reading.text, found, reading.first, reading.second, region.takeIf { found == null })
    }

    /**
     * Whether two of [lines] on one row lie over each other: letters between them were
     * read twice, "ALBUMS F" and "AS FOR".
     */
    private fun areDoubled(lines: List<ReadLine>) = lines.indices.any { i ->
        (i + 1 until lines.size).any { j ->
            val (a, b) = lines[i].box to lines[j].box
            along(a, b) > 0.6 * min(a.height, b.height) && across(a, b) > 0.3 * min(a.height, b.height)
        }
    }

    private fun sureness(row: ReadLine) = (row.second ?: row.first)?.confidence ?: 0f

    /** Whether one of [lines] lies over another: a second "bye" stands beside the first. */
    private fun areOver(lines: List<ReadLine>) = lines.indices.any { i ->
        lines.indices.any { j ->
            val (a, b) = lines[i].box to lines[j].box
            i != j && shared(a, b) > 0.25 * a.width * a.height
        }
    }

    private fun isSure(row: ReadLine) = row.text.split(' ').all { costs.of(it) == 0.0 } &&
        listOfNotNull(row.first, row.second).all { it.confidence >= SURE }

    /**
     * Whether the [rows] say the same as [lines], but part one of them that is two texts
     * at two heights: "SO... I WANT | OF CEPHAS'".
     */
    private fun areTwoTexts(lines: List<ReadLine>, rows: List<ReadLine>): Boolean {
        // A mark may have been read for the gap between them: "I WANT.OF CEPHAS'"
        fun wordsOf(all: List<ReadLine>) =
            all.flatMap { it.text.split(BETWEEN_WORDS) }.map(::plain).filter { it.isNotEmpty() }.sorted()
        if (wordsOf(lines) != wordsOf(rows)) return false
        return lines.any { line ->
            val parts = rows.map { it.box }.sortedBy { it.left }
                .filter { shared(it, line.box) > 0.6 * it.width * it.height }
            parts.zipWithNext().any { (a, b) ->
                val size = min(a.height, b.height)
                val step = abs(a.top + a.bottom - b.top - b.bottom) / 2.0
                b.left - a.right > 0.3 * size && along(a, b) > 0.3 * size && step > MIN_STEP * size
            }
        }
    }

    /** Lines and regions that lie over each other, but not one over one. */
    private fun tanglesOf(lines: List<ReadLine>): List<Tangle> {
        val left = lines.indices.toMutableSet()
        val tangles = mutableListOf<Tangle>()
        while (left.isNotEmpty()) {
            val ofLines = mutableSetOf(left.first())
            val ofRegions = mutableSetOf<Int>()
            while (true) {
                val moreRegions = level.indices.filter { r ->
                    r !in ofRegions &&
                        ofLines.any { isOver(lines[it].box, level[r].textBox) }
                }
                ofRegions += moreRegions
                val moreLines = left.filter { l ->
                    l !in ofLines &&
                        ofRegions.any { isOver(lines[l].box, level[it].textBox) }
                }
                ofLines += moreLines
                if (moreRegions.isEmpty() && moreLines.isEmpty()) break
            }
            left -= ofLines
            if (ofRegions.isEmpty() || (ofLines.size == 1 && ofRegions.size == 1)) continue
            if (mayBeRead(ofLines.map(lines::get), ofRegions.map(level::get))) tangles += Tangle(ofLines, ofRegions)
        }
        return tangles
    }

    private fun mayBeRead(lines: List<ReadLine>, regions: List<TextRegion>): Boolean {
        // One region over two texts, which were cut apart on purpose
        val cuts = lines.mapNotNull { it.found?.cutFrom }
        if (regions.size == 1 && cuts.size > cuts.distinct().size) return false
        // Nothing that a region does not have may be lost, nor anything that was not read
        return lines.all { line ->
            line.isRead &&
                regions.sumOf { shared(line.box, it.textBox) } > MIN_COVERED * line.box.width * line.box.height
        }
    }

    private fun isOver(line: TextBox, region: TextBox): Boolean {
        val least = min(line.width.toLong() * line.height, region.width.toLong() * region.height)
        return shared(line, region) > MIN_SHARED * least
    }

    private fun shared(a: TextBox, b: TextBox): Double =
        across(a, b).coerceAtLeast(0).toDouble() * along(a, b).coerceAtLeast(0)

    private companion object {
        const val MAX_ANGLE = 5f

        /** Of the smaller of the two. */
        const val MIN_SHARED = 0.3
        const val MIN_COVERED = 0.5

        /** Between two texts on one row, in the height of the smaller one's letters. */
        const val MIN_STEP = 0.3
        const val SURE = 0.95f
        val BETWEEN_WORDS = Regex("""[^\p{L}\p{N}'’-]+""")
        const val MIN_CONFIDENCE = 0.6f
    }
}
