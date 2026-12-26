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
        return RowSearch(grey, MissedInk(grey), RegressionSet.costs, regions) { crops, look ->
            crops.mapIndexed { index, crop -> read(crop.box).also { look(index, it?.first) } }
        }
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
    fun `marks alone under a line are read with their dots`() {
        val above = line("WHAT", 100, 80, 164)
        val ink = letters(100, 80, 4) + letters(116, 106, 2)
        fun marks(
            first: String,
            second: String,
            confidence: Float = 0.99f,
            strokes: String = "17",
        ) = search(ink) { box ->
            // The strokes by themselves pass for digits
            if (box.height > 20) reading(second, confidence, first) else reading(strokes, 0.5f)
        }.withMissedRows(listOf(above))
        val found = marks("!?", "!?")
        added(found) shouldBe listOf("!?")
        found.last().box shouldBe TextBox(116, 106, 144, 135)
        // Dots at one end only, or a mark more, are no other marks
        added(marks("!?", ".!?")) shouldBe listOf("!?")
        added(marks("!!!", "!!!!!")) shouldBe listOf("!!!")
        added(marks("!?", "17")).shouldBeEmpty()
        added(marks("!?", "?!")).shouldBeEmpty()
        added(marks("!?", "!?", confidence = 0.7f)).shouldBeEmpty()
        // What reads as one sign is art, and is not looked at again
        added(marks("!?", "!?", strokes = "1")).shouldBeEmpty()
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
        val found = search(letters(100, 80, 9) + letters(100, 106, 9)) { reading("VEARNQ", 0.9f) }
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

    private fun two(first: String, second: String, firstSure: Float, secondSure: Float = firstSure) =
        CropReading(second, LineReading(first, firstSure), LineReading(second, secondSure))

    /** The texts of a region right under a line, or with none near, as it is read there. */
    private fun ofRegion(reading: CropReading, isBeside: Boolean = true): List<String> {
        val lines =
            listOf(line("IT IS", if (isBeside) 100 else 300, if (isBeside) 80 else 20, if (isBeside) 176 else 376))
        return search(letters(100, 106, 5), listOf(region(100, 106, 176))) {
            reading
        }.linesOfRegions(lines).map { it.text }
    }

    @Test
    fun `a word both read alike and surely is one, though no list has it`() {
        ofRegion(two("Qorvath", "Qorvath", 0.95f)) shouldBe listOf("Qorvath")
        // Not by itself, by one of them only, less surely, a piece of a word, or more than one
        ofRegion(two("Qorvath", "Qorvath", 0.95f), isBeside = false).shouldBeEmpty()
        ofRegion(two("Qorvath", "Qorvoth", 0.95f)).shouldBeEmpty()
        ofRegion(two("Qorvath", "Qorvath", 0.95f, 0.9f)).shouldBeEmpty()
        ofRegion(two("prope", "prope", 0.95f)).shouldBeEmpty()
        ofRegion(two("Qor vath", "Qor vath", 0.95f)).shouldBeEmpty()
    }

    @Test
    fun `a word with other digits in it for each reader is that word`() {
        ofRegion(two("I5", "1S", 0.7f)) shouldBe listOf("IS")
        // Two that read the same bear each other out
        ofRegion(two("IT IS", "IT IS", 0.81f, 0.55f)) shouldBe listOf("IT IS")
        ofRegion(two("IT IS", "IT IS", 0.6f, 0.5f)).shouldBeEmpty()
        // Of two words too, as long as they have the same letters
        ofRegion(two("IT I5", "IT IS", 0.7f)) shouldBe listOf("IT IS")
        ofRegion(two("IT AT", "IT IS", 0.7f)).shouldBeEmpty()
        // A number, no common word, two words, and by itself
        ofRegion(two("15", "15", 0.9f)).shouldBeEmpty()
        ofRegion(two("Q5", "QS", 0.9f)).shouldBeEmpty()
        ofRegion(two("I5", "1T", 0.9f)).shouldBeEmpty()
        ofRegion(two("I5", "1S", 0.7f), isBeside = false).shouldBeEmpty()
    }

    @Test
    fun `a region that holds a line read already is that line`() {
        val saw = line("AH, I SAW", 100, 100, 244)
        fun found(region: TextRegion, text: String) =
            search(letters(100, 100, 9), listOf(region)) {
                reading(text, 0.95f)
            }.linesOfRegions(listOf(saw)).map { it.text }
        // A taller box round it, and one over two rows that says the same
        found(region(90, 60, 260, 122), "THAT MOVIE").shouldBeEmpty()
        found(region(80, 40, 390, 122), "AH, I SAW").shouldBeEmpty()
        found(region(80, 40, 390, 122), "THAT MOVIE") shouldBe listOf("THAT MOVIE")
    }

    @Test
    fun `a letter the line beside it was read with too goes`() {
        fun found(text: String, left: Int, right: Int, mlKit: String = text) = TextBox(left, 80, right, 100).let {
            ReadLine(it, text, FoundLine(it, null, mlKit), LineReading(text, 0.9f), null)
        }
        fun texts(
            vararg lines: ReadLine,
        ) = search(emptyList()) { null }.withoutDoubledLetters(lines.toList()).map { it.text }
        val alone = found("I", 100, 106)
        // The boxes touch, or ML Kit has it not in the line
        texts(alone, found("I WAS BETTER", 107, 300)) shouldBe listOf("I WAS BETTER")
        texts(alone, found("I WAS BETTER", 112, 300, mlKit = "WAS BETTER")) shouldBe listOf("I WAS BETTER")
        texts(found("SO DO I", 100, 200, mlKit = "SO DO"), found("I", 204, 210)) shouldBe listOf("SO DO I")
        texts(alone, found("I", 107, 113)) shouldBe listOf("I", "I")
        // Two real ones, one the line has not, a longer word, and one on another row
        texts(alone, found("I WAS BETTER", 112, 300)) shouldBe listOf("I", "I WAS BETTER")
        texts(alone, found("WAS BETTER", 107, 300)) shouldBe listOf("I", "WAS BETTER")
        texts(found("SO", 100, 124), found("SO WAS I", 125, 300)) shouldBe listOf("SO", "SO WAS I")
        texts(line("I", 100, 106, 106), found("I WAS BETTER", 107, 300)) shouldBe listOf("I", "I WAS BETTER")
    }

    @Test
    fun `a row of one letter that the line beside it has is none`() {
        // "I WAS" was read with the I its box does not reach
        val read = line("I WAS", 116, 80, 180)
        val place = region(100, 80, 112)
        fun of(text: String) = search(letters(100, 80, 5), listOf(place)) { reading(text, 0.97f) }
            .linesOfRegions(listOf(read, line("SO", 100, 54, 130), line("NOW", 90, 106, 130))).map { it.text }
        of("I").shouldBeEmpty()
        of("A") shouldBe listOf("A")
    }

    @Test
    fun `a cry that no list of words has is read where both recognizers have it`() {
        fun of(second: String, first: String = second, sure: Float = 0.95f, less: Float = sure): ReadLine? {
            val both = CropReading(second, LineReading(first, less), LineReading(second, sure))
            return search(letters(100, 80, 5), listOf(region(100, 80, 180))) { both }.linesOfRegions(emptyList())
                .singleOrNull()
        }
        fun isCry(line: ReadLine?) = line?.isCry
        // A sound, however many letters each saw, at 80% on the whole; that is text wherever it stands
        isCry(of("WAAA", sure = 1f, less = 0.88f)) shouldBe false
        isCry(of("EEEEEK!", first = "EEEK!", sure = 0.96f, less = 0.78f)) shouldBe false
        isCry(of("AAAH", sure = 0.7f)) shouldBe null
        isCry(of("AAAH", first = "AHOY")) shouldBe null
        // Any other word needs a mark and 90%, and a bubble round it: over the drawing it is none
        isCry(of("AHM!")) shouldBe true
        of("AHM!")!!.isDoubtful shouldBe true
        isCry(of("AHM")) shouldBe null
        isCry(of("AHM!", sure = 0.85f)) shouldBe null
        isCry(of("7000!")) shouldBe null
        isCry(of("Qx!")) shouldBe null
        // What the lists know is read as ever
        isCry(of("STOP!")) shouldBe false
    }

    @Test
    fun `ink over a line read already is no row`() {
        // ML Kit's box of it lies too low, so the letters look missed
        val low = TextBox(100, 118, 180, 132)
        val read = ReadLine(low, "AH, I", FoundLine(low, null, "AH, I"), LineReading("AH, I", 0.9f), null)
        val lines = listOf(line("THE FIRST", 100, 80, 244), read)
        fun rowsWith(lines: List<ReadLine>) =
            added(search(letters(100, 80, 9) + letters(100, 106, 5)) { reading("AH, I", 0.95f) }.withMissedRows(lines))
        rowsWith(lines).shouldBeEmpty()
        rowsWith(lines.take(1)) shouldBe listOf("AH, I")
    }

    @Test
    fun `an I is a text's first row by its ink too, with or without a comma`() {
        fun found(text: String, vararg lines: ReadLine, second: String = text) =
            added(
                search(letters(200, 80, 1)) { two(text, second, 0.95f) }.withMissedRows(lines.toList()),
            )
        found("I", line("DO!!", 166, 106, 246)) shouldBe listOf("I")
        // Only an I, that both have, and not under a line
        found("A", line("DO!!", 166, 106, 246)).shouldBeEmpty()
        found("I", line("DO!!", 166, 106, 246), second = "l").shouldBeEmpty()
        found("I", line("DO!!", 166, 54, 246)).shouldBeEmpty()
    }

    @Test
    fun `an I with its comma is one letter`() {
        val rows = letters(200, 80, 1) + TextBox(216, 92, 222, 104)
        added(search(rows) { reading("I,", 0.95f) }.withMissedRows(listOf(line("REIN,", 170, 106, 250)))) shouldBe
            listOf("I,")
        added(
            search(rows) {
                reading("Q,", 0.95f)
            }.withMissedRows(listOf(line("REIN,", 170, 106, 250))),
        ).shouldBeEmpty()
    }

    @Test
    fun `a wider reading that brings the words of the row above is none`() {
        val above = line("FOR A WHILE", 196, 92, 372)
        val umbrella = line("MY UMBREL", 60, 106, 180)
        val below = line("SO GO BACK HOME NOW", 60, 132, 372)
        val ink = letters(196, 92, 11) + letters(60, 106, 8) + letters(60, 132, 19)
        fun whole(
            text: String,
        ) = search(ink) { reading(text, 0.95f) }.withWholeRows(listOf(above, umbrella, below)).map { it.text }
        whole("MY UMBREL FOR A WHILE") shouldBe listOf("FOR A WHILE", "MY UMBREL", "SO GO BACK HOME NOW")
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
