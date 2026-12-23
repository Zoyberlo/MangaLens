package mihon.feature.translate

import io.kotest.matchers.shouldBe
import mihon.feature.translate.DrawnText.page
import org.junit.jupiter.api.Test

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
