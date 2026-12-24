package mihon.feature.translate

import io.kotest.matchers.shouldBe
import mihon.feature.translate.DrawnText.page
import org.junit.jupiter.api.Test
import kotlin.math.cos
import kotlin.math.sin

/** On a page of 400 by 200; what the recognizers read is made up. */
class RegionFitTest {

    private fun line(text: String, box: TextBox, corners: List<Float>? = null) =
        ReadLine(box, text, FoundLine(box, corners, text), LineReading(text, 0.9f), null)

    /** What the second finder makes of letters that fill [box]. */
    private fun region(box: TextBox): TextRegion {
        val room = box.height * 0.15f / 0.7f
        val (left, right) = box.left - room to box.right + room
        val (top, bottom) = box.top - room to box.bottom + room
        return TextRegion(listOf(left, top, right, top, right, bottom, left, bottom), score = 0.9f)
    }

    private fun fitted(lines: List<ReadLine>, vararg regions: TextRegion, read: (TextBox) -> String?): List<ReadLine> =
        RegionFit(page(emptyList()), RegressionSet.costs, regions.toList()) { crops, _ ->
            crops.map { crop ->
                read(crop.box)?.let { CropReading(it, LineReading(it, 0.95f), LineReading(it, 0.95f)) }
            }
        }.fitted(lines)

    @Test
    fun `a line that cuts through a letter is read as wide as its region`() {
        val cut = line("NE...", TextBox(110, 80, 160, 100))
        fun now(text: String, letters: TextBox = TextBox(100, 80, 160, 100), others: List<ReadLine> = emptyList()) =
            fitted(others + cut, region(letters)) { text }.last()
        now("ME...").let {
            it.text shouldBe "ME..."
            it.box shouldBe TextBox(100, 80, 160, 100)
        }
        // A word nobody knows, fewer letters, and a stroke after the sentence's end
        now("MNE...").text shouldBe "NE..."
        now("N...").text shouldBe "NE..."
        now("NE.I").text shouldBe "NE..."
        // Hardly further than the box, and over another line
        now("ME...", TextBox(106, 80, 160, 100)).text shouldBe "NE..."
        now("ME...", others = listOf(line("SO", TextBox(80, 80, 105, 100)))).text shouldBe "NE..."
    }

    @Test
    fun `cut lines are read together, and each judged by its own letters`() {
        val lines = listOf(
            line("NE...", TextBox(110, 80, 160, 100)),
            line("OF THE", TextBox(210, 80, 290, 100)),
        )
        val regions = listOf(region(TextBox(100, 80, 160, 100)), region(TextBox(200, 80, 290, 100)))
        val asked = mutableListOf<List<Look>>()
        RegionFit(page(emptyList()), RegressionSet.costs, regions) { crops, look ->
            asked += crops.indices.map { look(it, LineReading("OF THE", 0.95f)) }
            crops.map { null }
        }.fitted(lines).map { it.text } shouldBe listOf("NE...", "OF THE")
        // One time for both; to the second line it is nothing new
        asked shouldBe listOf(listOf(Look.ASK, Look.DROP))
    }

    @Test
    fun `one line over two texts at two heights is two, its letters the same`() {
        val both = line("CLICK OF SIGHT...", TextBox(20, 78, 240, 112))
        val left = TextBox(20, 78, 90, 98)
        val right = TextBox(110, 92, 240, 112)
        fun texts(right: TextBox, second: String = "OF SIGHT...") =
            fitted(listOf(both), region(left), region(right)) { if (it.left < 60) "CLICK" else second }.map { it.text }
        texts(right) shouldBe listOf("CLICK", "OF SIGHT...")
        // At one height they are words of one line; and what was not there is made up
        texts(TextBox(110, 80, 240, 100)) shouldBe listOf("CLICK OF SIGHT...")
        texts(right, second = "OF LIGHT...") shouldBe listOf("CLICK OF SIGHT...")
    }

    /** The four corners of [box], laid [degrees] aslant round its middle. */
    private fun aslant(box: TextBox, degrees: Double): List<Float> {
        val turn = Math.toRadians(degrees)
        val (x, y) = (box.left + box.right) / 2.0 to (box.top + box.bottom) / 2.0
        return listOf(
            box.left to box.top,
            box.right to box.top,
            box.right to box.bottom,
            box.left to box.bottom,
        ).flatMap { (a, b) ->
            listOf(
                (x + (a - x) * cos(turn) - (b - y) * sin(turn)).toFloat(),
                (y + (a - x) * sin(turn) + (b - y) * cos(turn)).toFloat(),
            )
        }
    }

    @Test
    fun `one line over two texts, each on its own axis, is two`() {
        val both = line("THERE PEOPLE", TextBox(20, 80, 240, 100))
        fun texts(vararg others: ReadLine) =
            fitted(others.toList() + both, region(TextBox(20, 80, 90, 100)), region(TextBox(140, 80, 240, 100))) {
                if (it.left < 60) "THERE" else "PEOPLE"
            }.drop(others.size).map { it.text }
        texts(line("SINCE", TextBox(25, 104, 85, 124)), line("THERE'S NO", TextBox(145, 56, 235, 76))) shouldBe
            listOf("THERE", "PEOPLE")
        texts() shouldBe listOf("THERE PEOPLE")
        // Over the middle of both, they are one line
        texts(line("THERE ARE NO", TextBox(30, 56, 230, 76))) shouldBe listOf("THERE PEOPLE")
    }

    @Test
    fun `one line over a level text and a slanted one is two`() {
        val both = line("EARTH OH!", TextBox(20, 72, 180, 108))
        val slanted = TextBox(130, 80, 170, 100)
        fun texts(degrees: Double) =
            fitted(listOf(both), region(TextBox(20, 80, 110, 100)), TextRegion(aslant(slanted, degrees), 0.9f)) {
                if (it.left < 60) "EARTH" else "OH!"
            }.map { it.text }
        texts(12.0) shouldBe listOf("EARTH", "OH!")
        texts(4.0) shouldBe listOf("EARTH OH!")
        // Though it was read without a space, when ML Kit has two words there
        fun ofWords(vararg words: String): List<String> {
            val found = FoundLine(both.box, null, "EARTH OH!", words.map { FoundWord(it, both.box) })
            val glued = ReadLine(both.box, "EARTHOH!", found, LineReading("EARTHOH!", 0.9f), null)
            return fitted(listOf(glued), region(TextBox(20, 80, 110, 100)), TextRegion(aslant(slanted, 12.0), 0.9f)) {
                if (it.left < 60) "EARTH" else "OH!"
            }.map { it.text }
        }
        ofWords("EARTH", "OH!") shouldBe listOf("EARTH", "OH!")
        ofWords("EARTHOH!") shouldBe listOf("EARTHOH!")
    }

    @Test
    fun `a leaning line is read as wide as a region that leans alike, and has its shape`() {
        val box = TextBox(120, 80, 200, 100)
        val leaning = line("ALSO", box, aslant(box, -5.0))
        val letters = aslant(TextBox(96, 76, 206, 104), -5.0)
        fun now(corners: List<Float>) = fitted(listOf(leaning), TextRegion(corners, 0.9f)) { "I ALSO" }.single()
        now(letters).text shouldBe "I ALSO"
        now(letters).corners shouldBe TextRegion(letters, 0.9f).textCorners
        now(aslant(TextBox(96, 76, 206, 104), 6.0)).text shouldBe "ALSO"
    }

    @Test
    fun `a box ML Kit leans a little is trimmed when its region is level`() {
        val box = TextBox(100, 70, 240, 104)
        val next = line("INTERVIEW", TextBox(110, 105, 230, 127))
        val letters = region(TextBox(100, 74, 240, 94))
        fun now(degrees: Double, region: TextRegion = letters) =
            fitted(listOf(line("HERE IT COMES", box, aslant(box, degrees)), next), region) { null }.first().box
        now(5.0) shouldBe TextBox(100, 72, 240, 96)
        now(12.0) shouldBe box
        now(5.0, TextRegion(aslant(TextBox(98, 72, 242, 96), 5.0), 0.9f)) shouldBe box
    }

    @Test
    fun `a line that leans has its texts at two heights too`() {
        val corners = listOf(20f, 78f, 240f, 100f, 238f, 122f, 18f, 100f)
        val leaning = line("CLICK OF SIGHT...", TextBox(18, 78, 240, 122), corners)
        fitted(listOf(leaning), region(TextBox(20, 80, 90, 100)), region(TextBox(110, 91, 240, 111))) {
            if (it.left < 60) "CLICK" else "OF SIGHT..."
        }.size shouldBe 1
    }

    @Test
    fun `a box far too tall is trimmed where it touches the next row`() {
        val tall = line("HERE IT COMES", TextBox(100, 70, 240, 104))
        val letters = region(TextBox(100, 74, 240, 94))
        val next = line("INTERVIEW", TextBox(110, 105, 230, 127))
        fitted(listOf(tall, next), letters) { null }.map { it.box } shouldBe listOf(TextBox(100, 72, 240, 96), next.box)
        // With room to the next row, and in small print, it stays
        val far = line("INTERVIEW", TextBox(110, 116, 230, 138))
        fitted(listOf(tall, far), letters) { null }.first().box shouldBe tall.box
        val small = line("HERE IT COMES", TextBox(100, 70, 180, 90))
        fitted(listOf(small, line("INTERVIEW", TextBox(110, 91, 170, 103))), region(TextBox(100, 72, 180, 84))) { null }
            .first().box shouldBe small.box
    }

    @Test
    fun `lines that were not read are left as they are`() {
        val box = TextBox(110, 80, 160, 100)
        val unread = ReadLine(box, "NE...", FoundLine(box, null, "NE..."), first = null, second = null)
        fitted(listOf(unread), region(TextBox(100, 80, 160, 100))) { "ME..." }.single().text shouldBe "NE..."
    }
}
