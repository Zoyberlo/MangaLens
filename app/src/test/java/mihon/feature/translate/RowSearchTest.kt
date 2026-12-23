package mihon.feature.translate

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import mihon.feature.translate.DrawnText.letters
import mihon.feature.translate.DrawnText.page
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode

/** With readings made up; `RereadPagesTest` has the models read real pages. */
@Execution(ExecutionMode.CONCURRENT)
class RowSearchTest {

    private fun line(text: String, left: Int, top: Int, right: Int): ReadLine {
        val box = TextBox(left, top, right, top + 20)
        return ReadLine(box, text, FoundLine(box, null, text), LineReading(text, 0.9f), null)
    }

    private fun reading(text: String, confidence: Float, first: String = text) =
        CropReading(text, LineReading(first, confidence), LineReading(text, confidence))

    private fun search(
        ink: List<TextBox>,
        regions: List<TextRegion> = emptyList(),
        read: (TextBox) -> CropReading?,
    ): RowSearch {
        val grey = page(ink)
        return RowSearch(grey, MissedInk(grey), RegressionSet.costs, regions) { crops, _ -> crops.map { read(it.box) } }
    }

    /** What the second finder makes of letters that fill [left] to [right] and [top] to [bottom]. */
    private fun region(left: Int, top: Int, right: Int, bottom: Int = top + 20): TextRegion {
        val room = (bottom - top) * 0.15f / 0.7f
        val (from, to) = left - room to right + room
        val (above, below) = top - room to bottom + room
        return TextRegion(listOf(from, above, to, above, to, below, from, below), score = 0.9f)
            .also { it.textBox shouldBe TextBox(left, top, right, bottom) }
    }

    private fun added(lines: List<ReadLine>) = lines.filter { it.found == null }.map { it.text }

    @Test
    fun `a row is read as wide as the line above it`() {
        val above = line("ALL OF IT IS", 100, 80, 292)
        val found = search(letters(100, 80, 12) + letters(132, 106, 3)) { box ->
            if (box.width > 100) reading("STANDING THERE", 0.95f) else reading("AND", 0.95f)
        }.withMissedRows(listOf(above))
        added(found) shouldBe listOf("STANDING THERE")
        found.last().box shouldBe TextBox(100, 106, 292, 126)
    }

    @Test
    fun `the wide reading counts only when both recognizers agree on it`() {
        val above = line("ALL OF IT IS", 100, 80, 292)
        val found = search(letters(100, 80, 12) + letters(132, 106, 3)) { box ->
            if (box.width > 100) reading("STANDING THERE", 0.95f, first = "STANDING THESE") else reading("AND", 0.95f)
        }.withMissedRows(listOf(above))
        added(found) shouldBe listOf("AND")
    }

    @Test
    fun `the end of a word broken in the line above is text, however strange`() {
        val broken = line("PROVOCA-", 100, 80, 224)
        fun after(text: String) = added(
            search(letters(100, 80, 8) + letters(116, 106, 5)) { reading(text, 0.7f, first = "?") }
                .withMissedRows(listOf(broken)),
        )
        after("TION!!") shouldBe listOf("TION!!")
        after("TION3D") shouldBe listOf("TION 3D")
        after("XQTI").shouldBeEmpty()
    }

    @Test
    fun `a word that looks like Korean is a sound effect when it stands alone`() {
        val place = region(100, 106, 160)
        fun found(text: String, lines: List<ReadLine> = emptyList()) =
            added(search(letters(100, 106, 4), listOf(place)) { reading(text, 0.95f) }.linesOfRegions(lines))
        found("OF").shouldBeEmpty()
        found("or").shouldBeEmpty()
        found("Of-").shouldBeEmpty()
        // Another word, a mark after it, or a line it goes on from
        found("OH") shouldBe listOf("OH")
        found("OR?") shouldBe listOf("OR?")
        found("OF", listOf(line("OUT", 90, 80, 180))) shouldBe listOf("OF")
    }

    @Test
    fun `a region the selection does not reach is not read`() {
        val grey = page(letters(100, 106, 4))
        val reach = SelectionReach(TextBox(0, 0, 400, 50), emptyList())
        var asked = 0
        val rows =
            RowSearch(grey, MissedInk(grey), RegressionSet.costs, listOf(region(100, 106, 160)), reach) { crops, _ ->
                asked += crops.size
                crops.map { reading("DROP", 0.95f) }
            }
        rows.linesOfRegions(emptyList()).shouldBeEmpty()
        asked shouldBe 0
    }

    @Test
    fun `letter-like ink that reads as no word is the drawing`() {
        val above = line("ALL OF IT", 100, 80, 244)
        val found = search(letters(100, 80, 9) + letters(100, 106, 9)) { reading("VEARNQ", 0.95f) }
            .withMissedRows(listOf(above))
        added(found).shouldBeEmpty()
    }

    @Test
    fun `a scrap ML Kit found is read again with the ink beside it`() {
        val lines = listOf(
            line("THE FIRST ROW", 100, 80, 308),
            line("TRA", 100, 106, 144),
            line("THE THIRD ROW", 100, 132, 308),
        )
        val ink = letters(100, 80, 13) + letters(100, 106, 13) + letters(100, 132, 13)
        val whole = search(ink) { reading("TRACK TEAM. WHAT", 0.95f) }.withWholeRows(lines)
        whole.map { it.text } shouldBe listOf("THE FIRST ROW", "TRACK TEAM. WHAT", "THE THIRD ROW")
        whole[1].box shouldBe TextBox(100, 106, 308, 126)
        whole[1].found?.box shouldBe lines[1].box

        // Nothing drawn beside it: a short line of its own
        val alone = letters(100, 80, 13) + letters(100, 106, 3) + letters(100, 132, 13)
        search(alone) { reading("TRACK TEAM. WHAT", 0.95f) }.withWholeRows(lines) shouldBe lines
    }

    @Test
    fun `a region of the second finder with no line in it is one, if it reads as text`() {
        val above = line("ALL OF IT", 100, 80, 244)
        val ink = letters(100, 80, 9) + letters(100, 106, 4)
        val missed = region(100, 106, 164)
        fun linesOf(region: TextRegion, text: String) =
            search(ink, listOf(region)) { reading(text, 0.9f) }.linesOfRegions(listOf(above))

        val found = linesOf(missed, "WHAT").single()
        found.text shouldBe "WHAT"
        found.box shouldBe TextBox(100, 106, 164, 126)
        found.region shouldBe missed
        linesOf(missed, "VEARNQ").shouldBeEmpty()
        // Over a third of it lies under the line above; and one upright, as sounds are drawn
        linesOf(region(200, 80, 300), "WHAT").shouldBeEmpty()
        linesOf(region(100, 106, 120, 166), "WHAT").shouldBeEmpty()
    }

    @Test
    fun `a region with one letter is a row between two lines, not by itself`() {
        val above = line("IT WAS", 100, 80, 196)
        val below = line("DREAM, AFTER", 100, 132, 292)
        val ink = letters(100, 80, 6) + letters(140, 106, 1) + letters(100, 132, 12)
        fun linesOf(text: String, vararg lines: ReadLine) =
            search(ink, listOf(region(140, 106, 152))) { reading(text, 0.97f) }.linesOfRegions(lines.toList())
        linesOf("a", above, below).map { it.text } shouldBe listOf("a")
        linesOf("I", above, below).map { it.text } shouldBe listOf("I")
        linesOf("x", above, below).shouldBeEmpty()
        linesOf("a", above).shouldBeEmpty()
    }

    @Test
    fun `an I may stand alone over the middle of a text's first line`() {
        val place = region(200, 80, 212)
        fun found(text: String, vararg lines: ReadLine, confidence: Float = 0.97f) =
            added(
                search(letters(200, 80, 1), listOf(place)) {
                    reading(text, confidence)
                }.linesOfRegions(lines.toList()),
            )
        found("I", line("KNOW.", 166, 106, 246)) shouldBe listOf("I")
        found("A", line("TRAITOR", 150, 106, 262)) shouldBe listOf("A")
        // Over the line's end, too far up, over far larger letters, another letter, and one hardly read
        found("I", line("KNOW.", 206, 106, 286)).shouldBeEmpty()
        found("I", line("KNOW.", 166, 126, 246)).shouldBeEmpty()
        val large = TextBox(126, 104, 286, 154)
        found(
            "I",
            ReadLine(large, "KNOW.", FoundLine(large, null, "KNOW."), LineReading("KNOW.", 0.9f), null),
        ).shouldBeEmpty()
        found("L", line("KNOW.", 166, 106, 246)).shouldBeEmpty()
        found("I", line("KNOW.", 166, 106, 246), confidence = 0.7f).shouldBeEmpty()
        // And under the last line, where a stroke of the drawing is as likely
        found("I", line("KNOW.", 166, 54, 246)).shouldBeEmpty()
    }

    @Test
    fun `a leaning row between two leaning lines is missed, though their boxes cover it`() {
        // 160 long and 20 tall, falling by a quarter to the right
        fun shape(top: Float) = listOf(100f, top, 260f, top + 40, 255f, top + 60, 95f, top + 20)
        fun leaning(text: String, top: Float) = TextBox(95, top.toInt(), 260, top.toInt() + 60).let {
            ReadLine(it, text, FoundLine(it, shape(top), text), LineReading(text, 0.9f), null)
        }
        val lines = listOf(leaning("AND DO THEY", 100f), leaning("STAY AWAKE?", 152f))
        val row = TextRegion(shape(126f), score = 0.9f)
        fun linesOf(
            region: TextRegion,
        ) = search(letters(100, 80, 3), listOf(region)) { reading("REALLY WANT TO", 0.95f) }
            .linesOfRegions(lines).map { it.text }
        linesOf(row) shouldBe listOf("REALLY WANT TO")
        // One of the lines itself
        linesOf(TextRegion(shape(102f), score = 0.9f)).shouldBeEmpty()
    }

    @Test
    fun `a region may be the end of a word broken above it`() {
        val broken = line("PROVOCA-", 100, 80, 224)
        fun after(text: String) =
            search(letters(100, 80, 8) + letters(116, 106, 5), listOf(region(116, 106, 192))) {
                reading(text, 0.7f, first = "?")
            }.linesOfRegions(listOf(broken)).map { it.text }
        after("TION!!") shouldBe listOf("TION!!")
        after("XQTI").shouldBeEmpty()
    }

    @Test
    fun `a scrap goes as far as the region round it, not as the lines above and below`() {
        val lines = listOf(
            line("THE FIRST ROW", 100, 80, 308),
            line("TRA", 100, 106, 144),
            line("THE THIRD ROW", 100, 132, 308),
        )
        val ink = letters(100, 80, 13) + letters(100, 106, 10) + letters(100, 132, 13)
        val whole = search(ink, listOf(region(100, 106, 260))) { reading("TRACK TEAM", 0.95f) }.withWholeRows(lines)
        whole.map { it.text } shouldBe listOf("THE FIRST ROW", "TRACK TEAM", "THE THIRD ROW")
        whole[1].box shouldBe TextBox(100, 106, 260, 126)
    }

    @Test
    fun `the row of a scrap is cut out as its region leans, and its box ends where the letters do`() {
        val lines = listOf(
            line("THE FIRST ROW OF THESE", 60, 80, 412),
            line("TRA", 100, 106, 144),
            line("THE THIRD ROW OF THESE", 60, 132, 412),
        )
        // Higher on the right, over more rows than the scrap has
        val leaning = TextRegion(listOf(94f, 106f, 266f, 98f, 268f, 124f, 96f, 132f), score = 0.9f)
        val grey = page(letters(60, 80, 22) + letters(100, 106, 10) + letters(60, 132, 22))
        val cut = mutableListOf<RowCrop>()
        val whole = RowSearch(grey, MissedInk(grey), RegressionSet.costs, listOf(leaning)) { crops, _ ->
            cut += crops
            crops.map { reading("TRACK TEAM", 0.95f) }
        }.withWholeRows(lines)

        whole[1].text shouldBe "TRACK TEAM"
        whole[1].box shouldBe lines[1].box.union(leaning.textBox)
        cut.first().corners shouldBe leaning.corners
    }

    @Test
    fun `pieces the second finder has as one line are one, with a name no list knows`() {
        val above = line("THE FIRST ROW IS HERE", 100, 80, 436)
        val pieces = listOf(line("HIS", 100, 106, 144), line("NAME IS QORVAT", 164, 106, 384))
        val ink = letters(100, 80, 21) + letters(100, 106, 3) + letters(164, 106, 14)
        fun joined(regions: List<TextRegion>, text: String) =
            search(ink, regions) { reading(text, 0.95f) }.withWholeRows(pieces + above)

        val row = joined(listOf(region(100, 106, 384)), "HIS NAME IS QORVAT").first()
        row.text shouldBe "HIS NAME IS QORVAT"
        row.box shouldBe TextBox(100, 106, 384, 126)
        row.found?.mlKit shouldBe "HIS NAME IS QORVAT"
        // Without the region they are two texts side by side; and what neither piece said is made up
        joined(emptyList(), "HIS NAME IS QORVAT") shouldBe pieces + above
        joined(listOf(region(100, 106, 384)), "HIS GAME IS QORVATS") shouldBe pieces + above
    }

    @Test
    fun `the ends of a row are one with what is between them, whatever its word`() {
        val above = line("WHO PLAYED LADY", 100, 80, 340)
        val ends = listOf(line("QO", 140, 106, 172), line("TH?", 252, 106, 300))
        val ink = letters(100, 80, 15) + letters(140, 106, 10)
        fun joined(text: String) = search(ink, listOf(region(140, 106, 300))) { reading(text, 0.95f) }
            .withWholeRows(ends + above).map { it.text }
        joined("QORVATH?") shouldBe listOf("QORVATH?", above.text)
        // Another word altogether
        joined("KORVATH?") shouldBe listOf("QO", "TH?", above.text)
    }

    @Test
    fun `two texts on one row are not one, though a region runs over both`() {
        val pieces = listOf(line("HIS", 100, 106, 148), line("NAME IS KNOWN", 164, 106, 364))
        val ink = letters(100, 80, 3) + letters(100, 106, 3) + letters(164, 106, 13) + letters(160, 80, 13)
        fun joined(vararg others: ReadLine) =
            search(ink, listOf(region(100, 106, 364))) { reading("HIS NAME IS KNOWN", 0.95f) }
                .withWholeRows(pieces + others).size - others.size
        // Each under the middle of a line of its own, the right one's reaching close to the left
        joined(line("SEE", 100, 80, 148), line("DO YOU KNOW IF", 160, 80, 368)) shouldBe 2
        joined(line("THE FIRST ROW HERE", 100, 80, 364)) shouldBe 1
    }

    @Test
    fun `the pieces of a line cut between two columns stay apart, whatever the second finder has`() {
        val above = line("THE FIRST ROW IS HERE", 100, 80, 436)
        val ink = letters(100, 80, 21) + letters(100, 106, 3) + letters(164, 106, 14)
        fun wholeOf(cutFrom: FoundLine?): List<String> {
            fun piece(text: String, left: Int, right: Int) = TextBox(left, 106, right, 126).let {
                ReadLine(it, text, FoundLine(it, null, text, cutFrom = cutFrom), LineReading(text, 0.9f), null)
            }
            val lines = listOf(piece("HIS", 100, 144), piece("NAME IS KNOWN", 164, 384), above)
            return search(ink, listOf(region(100, 106, 384))) { reading("HIS NAME IS KNOWN", 0.95f) }
                .withWholeRows(lines).map { it.text }
        }
        wholeOf(cutFrom = null) shouldBe listOf("HIS NAME IS KNOWN", above.text)
        val whole = FoundLine(TextBox(100, 106, 384, 126), null, "HIS NAME IS KNOWN")
        wholeOf(cutFrom = whole) shouldBe listOf("HIS", "NAME IS KNOWN", above.text)
    }

    @Test
    fun `the second recognizer is spared what the first makes nothing of, or is sure of`() {
        val looks = mutableListOf<(Int, LineReading?) -> Look>()
        val grey = page(letters(100, 80, 4))
        RowSearch(grey, MissedInk(grey), RegressionSet.costs, listOf(region(100, 80, 164))) { crops, look ->
            looks += look
            crops.map { null }
        }.linesOfRegions(emptyList())
        val look = looks.single()
        look(0, LineReading("cYnm", 0.45f)) shouldBe Look.DROP
        look(0, LineReading("WHAT", 0.6f)) shouldBe Look.ASK
        look(0, LineReading("WHAT", 0.99f)) shouldBe Look.TAKE
        look(0, LineReading("QORVAT", 0.99f)) shouldBe Look.ASK
        look(0, LineReading("AS.WELL?", 0.99f)) shouldBe Look.ASK
        look(0, null) shouldBe Look.ASK
    }
}
