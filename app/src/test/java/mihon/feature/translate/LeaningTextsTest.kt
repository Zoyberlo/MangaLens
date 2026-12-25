package mihon.feature.translate

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** On an empty page: what the second finder and the recognizers see on it is made up. */
class LeaningTextsTest {

    private val page = Pixels(IntArray(400 * 300) { -1 }, 400, 300)

    /** The corners of a row from ([left], [top]) to ([right], [bottom]) once the page is turned back by [degrees]. */
    private fun corners(left: Int, top: Int, right: Int, bottom: Int, degrees: Double = LEAN): List<Float> {
        val turn = Math.toRadians(degrees)
        return listOf(left to top, right to top, right to bottom, left to bottom).flatMap { (u, v) ->
            listOf((u * cos(turn) - v * sin(turn)).toFloat(), (v * cos(turn) + u * sin(turn)).toFloat())
        }
    }

    private fun line(text: String, corners: List<Float>, isRead: Boolean = true): ReadLine {
        val box = TextRegion.boxAround(corners)
        return ReadLine(box, text, FoundLine(box, corners, text), LineReading(text, 0.9f).takeIf { isRead }, null)
    }

    // Two rows 20 tall, that lean by 20 degrees up to the right
    private val upper = corners(0, 160, 160, 180)
    private val lower = corners(20, 186, 140, 206)
    private val leaning = listOf(line("And let us", upper), line("too!", lower))

    /** What was looked at while [lines] were read level: how many pieces, and what the second recognizer was asked. */
    private class Seen {
        var pieces = 0
        val asked = mutableListOf<String>()
    }

    /**
     * [lines] once a finder that has these [rows], by their place on the page once it is
     * level, and recognizers that read them so were asked.
     */
    private fun straightened(
        lines: List<ReadLine>,
        rows: Map<TextBox, String>,
        regions: List<TextRegion> = emptyList(),
        confidence: Float = 0.9f,
        seen: Seen = Seen(),
    ): List<ReadLine> {
        val texts = rows.values.toList()
        return LeaningTexts(
            page,
            RegressionSet.costs,
            find = { piece ->
                seen.pieces++
                // 20 px letters are enlarged twice; the piece begins 0.7 of a row before the text
                val all = (lines.mapNotNull { it.corners } + regions.map { it.textCorners }).filter(::isLean)
                val points = all.flatMap { it.chunked(2) }.map { (x, y) -> level(x, y) }
                val (left, top) = points.minOf { it.first } - 14 to points.minOf { it.second } - 14
                (piece.width > 0) shouldBe true
                rows.keys.map { box ->
                    val room = 0.15f / 0.7f * box.height
                    val (x0, y0) = 2 * (box.left - room - left) to 2 * (box.top - room - top)
                    val (x1, y1) = 2 * (box.right + room - left) to 2 * (box.bottom + room - top)
                    TextRegion(listOf(x0, y0, x1, y0, x1, y1, x0, y1).map(Double::toFloat), 0.9f)
                }
            },
            read = { _, crops, isWorthIt, look ->
                crops.size shouldBe texts.size
                if (!isWorthIt(texts)) {
                    crops.map { null }
                } else {
                    texts.map { text ->
                        if (look(LineReading(text, 0.9f)) == Look.ASK) seen.asked += text
                        CropReading(text, LineReading(text, confidence), LineReading(text, confidence))
                    }
                }
            },
        ).straightened(lines, regions)
    }

    private fun isLean(corners: List<Float>) = abs(LineReader.angleOf(corners)) in 2.5f..60f

    private fun level(x: Float, y: Float): Pair<Double, Double> {
        val turn = Math.toRadians(LEAN)
        return (x * cos(turn) + y * sin(turn)) to (y * cos(turn) - x * sin(turn))
    }

    private val better = mapOf(
        TextBox(0, 160, 160, 180) to "And let us write",
        TextBox(20, 186, 140, 206) to "in yours too!",
    )

    @Test
    fun `a leaning text of two rows is taken as it reads level, in its place on the page`() {
        val now = straightened(leaning, better)
        now.map { it.text } shouldBe listOf("And let us write", "in yours too!")
        // What ML Kit had there stays known, and the shape leans as before
        now.map { it.found?.mlKit } shouldBe listOf("And let us", "too!")
        now.zip(listOf(upper, lower)).forEach { (line, corners) ->
            line.corners!!.zip(corners).maxOf { (a, b) -> abs(a - b).toInt() } shouldBeLessThanOrEqual 3
        }
    }

    @Test
    fun `a line that leans a little less than the text is still under its row`() {
        // 150 by 22 about the middle of the lower row, by 12 degrees and not 20
        val turn = Math.toRadians(8.0)
        val askew = listOf(-75 to -11, 75 to -11, 75 to 11, -75 to 11).flatMap { (x, y) ->
            val u = 90 + x * cos(turn) - y * sin(turn)
            val v = 196 + y * cos(turn) + x * sin(turn)
            val lean = Math.toRadians(LEAN)
            listOf((u * cos(lean) - v * sin(lean)).toFloat(), (v * cos(lean) + u * sin(lean)).toFloat())
        }
        val rows = mapOf(
            TextBox(0, 160, 160, 180) to "And let us write",
            TextBox(15, 190, 165, 202) to "in yours too!",
        )
        straightened(listOf(leaning[0], line("too!", askew)), rows).map { it.text } shouldBe
            listOf("And let us write", "in yours too!")
    }

    @Test
    fun `where it reads no better the second recognizer is not asked`() {
        val seen = Seen()
        val same = mapOf(TextBox(0, 160, 160, 180) to "And let us", TextBox(20, 186, 140, 206) to "too!")
        straightened(leaning, same, seen = seen) shouldBe leaning
        seen.pieces shouldBe 1
        seen.asked.shouldBeEmpty()
        // More letters, but of no word
        val garbled = mapOf(TextBox(0, 160, 160, 180) to "And qorv xx", TextBox(20, 186, 140, 206) to "too!")
        straightened(leaning, garbled) shouldBe leaning
    }

    @Test
    fun `one row by itself, a level text and one that runs up the page are not looked at`() {
        val seen = Seen()
        straightened(leaning.take(1), better, seen = seen) shouldBe leaning.take(1)
        val level =
            listOf(line("AND LET US", corners(20, 60, 180, 80, 2.0)), line("TOO!", corners(40, 86, 160, 106, 2.0)))
        straightened(level, better, seen = seen) shouldBe level
        val steep =
            listOf(
                line("AND LET US", corners(100, -80, 260, -60, 75.0)),
                line("TOO!", corners(100, -54, 220, -34, 75.0)),
            )
        straightened(steep, better, seen = seen) shouldBe steep
        seen.pieces shouldBe 0
    }

    @Test
    fun `a region over two rows of which one line is known is looked at`() {
        val room = 0.15f / 0.7f * 46
        val both = corners((0 - room).toInt(), (160 - room).toInt(), (160 + room).toInt(), (206 + room).toInt())
        val region = TextRegion(both, 0.9f)
        // The lower row had no line, so both have to be sure of it
        straightened(leaning.take(1), better, listOf(region), confidence = 0.97f).map { it.text } shouldBe
            listOf("And let us write", "in yours too!")
    }

    @Test
    fun `a line read across two rows gives way when its words are all in them`() {
        // ML Kit's one box runs between the rows, longer than both, so less than half of it lies under them
        fun between(text: String) = listOf(line(text, corners(0, 173, 240, 193)))
        val both = listOf(region(TextBox(0, 160, 160, 206)))
        straightened(between("And let us too!"), better, both, confidence = 0.97f).map { it.text } shouldBe
            listOf("And let us write", "in yours too!")
        // One that has a word of its own may be a third row's too, of which only a part is here
        straightened(between("And let us go too!"), better, both, confidence = 0.97f).map { it.text } shouldBe
            listOf("And let us go too!")
    }

    /** The second finder's region of letters that fill the row [box]. */
    private fun region(box: TextBox): TextRegion {
        val room = (0.15f / 0.7f * box.height).toInt()
        return TextRegion(corners(box.left - room, box.top - room, box.right + room, box.bottom + room), 0.9f)
    }

    @Test
    fun `where both finders have the same rows of known words there is nothing to win`() {
        val seen = Seen()
        val regions = listOf(region(TextBox(0, 160, 160, 180)), region(TextBox(20, 186, 140, 206)))
        straightened(leaning, better, regions, seen = seen) shouldBe leaning
        seen.pieces shouldBe 0
        // A region less, a word nobody knows, and a row hardly read
        straightened(leaning, better, regions.take(1), seen = seen)
        straightened(listOf(line("Qorv let", upper), leaning[1]), better, regions, seen = seen)
        val unsure = ReadLine(leaning[1].box, "too!", leaning[1].found, LineReading("too!", 0.7f), null)
        straightened(listOf(leaning[0], unsure), better, regions, seen = seen)
        seen.pieces shouldBe 3
    }

    @Test
    fun `half a row at the edge of the piece is not taken`() {
        // The piece ends some 20 px below the lower row
        fun with(top: Int, bottom: Int) = straightened(
            leaning,
            better + (TextBox(40, top, 120, bottom) to "again"),
            confidence = 0.97f,
        ).map { it.text }
        with(207, 217) shouldBe listOf("And let us write", "in yours too!", "again")
        with(216, 226) shouldBe listOf("And let us write", "in yours too!")
        // As tall as the rest it is no half
        with(207, 226) shouldBe listOf("And let us write", "in yours too!", "again")
    }

    @Test
    fun `the same words are taken when only their order on the page was wrong`() {
        // The long lower row reaches higher up the page than the short one over its start
        val lines = listOf(line("change jobs", corners(0, 186, 280, 206)), line("I'll", corners(0, 160, 60, 180)))
        val rows = mapOf(TextBox(0, 160, 60, 180) to "I'll", TextBox(0, 186, 280, 206) to "change jobs")
        val now = straightened(lines, rows)
        now.map { it.text } shouldBe listOf("I'll", "change jobs")
        // In the right order already
        val level = listOf(line("I'll", upper), line("go", lower))
        straightened(level, mapOf(TextBox(0, 160, 160, 180) to "I'll", TextBox(20, 186, 140, 206) to "go")) shouldBe
            level
    }

    @Test
    fun `level speech beside it is not read in part`() {
        // A third of it lies under the upper row's end
        val speech = with(TextRegion.boxAround(corners(130, 160, 160, 180))) { TextBox(left, top, right + 20, bottom) }
        val level = ReadLine(speech, "NO", FoundLine(speech, null, "NO"), LineReading("NO", 0.9f), null)
        // So that row is not taken, and what stood there stays
        straightened(leaning + level, better).map { it.text } shouldBe listOf("And let us", "NO", "in yours too!")
    }

    @Test
    fun `a level box round some of its own words is no speech beside it`() {
        // As the speech above, but the words are the row's
        val box = with(TextRegion.boxAround(corners(130, 160, 160, 180))) { TextBox(left, top, right + 20, bottom) }
        fun level(text: String) = ReadLine(box, text, FoundLine(box, null, text), LineReading(text, 0.9f), null)
        straightened(leaning + level("us write"), better).map { it.text } shouldBe
            listOf("And let us write", "in yours too!")
        // Nor is what each reader read otherwise, and none was sure of
        val garble =
            ReadLine(
                box,
                "My i doe",
                FoundLine(box, null, "Mu"),
                LineReading("My i doe", 0.4f),
                LineReading("My", 0.45f),
            )
        straightened(leaning + garble, better).map { it.text } shouldBe listOf("And let us write", "in yours too!")
        // Letters of a word are not words
        straightened(leaning + level("rite"), better).map { it.text } shouldBe
            listOf("And let us", "rite", "in yours too!")
    }

    @Test
    fun `a hyphen at a row's end is kept from the line that had it`() {
        fun now(first: String, vararg texts: String) =
            straightened(listOf(line(first, upper), line("too!", lower)), better.keys.zip(texts).toMap()).map {
                it.text
            }
        now("And let us-", "And let us", "in yours too!") shouldBe listOf("And let us-", "in yours too!")
        // Not where the row has more words than the line, nor where there was none
        now("And let-", "And let us", "in yours too!") shouldBe listOf("And let us", "in yours too!")
        now("And let us", "And let us", "in yours too!") shouldBe listOf("And let us", "in yours too!")
    }

    /** Two rows as [upper] and [lower], but all leaning by [degrees], which lays their boxes over each other or not. */
    private fun little(degrees: Double, first: String, second: String): List<ReadLine> {
        fun row(top: Int, right: Int) = corners(0, top, right, top + 20, degrees)
        return listOf(line(first, row(160, 380)), line(second, row(182, 380)))
    }

    @Test
    fun `a small lean counts where it lays the rows' boxes over each other`() {
        fun pieces(lines: List<ReadLine>) = Seen().also { seen -> straightened(lines, emptyMap(), seen = seen) }.pieces
        pieces(little(-4.0, "dessert is with 100", "chocolate Berries")) shouldBe 1
        // Of short rows the boxes hardly touch, and with less of a lean nothing is wrong
        val short = listOf(line("And let", corners(0, 160, 60, 180, -4.0)), line("us", corners(0, 182, 60, 202, -4.0)))
        pieces(short) shouldBe 0
        pieces(little(-1.5, "dessert is with 100", "chocolate Berries")) shouldBe 0
    }

    @Test
    fun `a row no line had is taken only when both are sure of it, or it is an I`() {
        fun with(text: String, confidence: Float = 0.97f) =
            straightened(leaning, better + (TextBox(40, 208, 120, 217) to text), confidence = confidence).map {
                it.text
            }
        with("again") shouldBe listOf("And let us write", "in yours too!", "again")
        with("I'll", confidence = 0.8f) shouldBe listOf("And let us write", "in yours too!", "I'll")
        with("again", confidence = 0.8f) shouldBe listOf("And let us write", "in yours too!")
        with("qorva") shouldBe listOf("And let us write", "in yours too!")
    }

    @Test
    fun `a line that was not read, or of which only a part is found, leaves the text as it is`() {
        val unread = leaning.take(1) + line("then", corners(0, 136, 160, 156)) + line("too!", lower, isRead = false)
        straightened(unread, better) shouldBe unread
        val half = mapOf(TextBox(0, 160, 160, 180) to "And let us write", TextBox(20, 186, 60, 206) to "in yours")
        straightened(leaning, half) shouldBe leaning
    }

    private companion object {
        const val LEAN = -20.0
    }
}
