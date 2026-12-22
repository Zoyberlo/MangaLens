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

    private fun search(ink: List<TextBox>, read: (TextBox) -> CropReading?): RowSearch {
        val grey = page(ink)
        return RowSearch(grey, MissedInk(grey), RegressionSet.costs) { boxes, _ -> boxes.map(read) }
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
}
