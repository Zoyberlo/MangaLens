package mihon.feature.translate

import io.kotest.matchers.shouldBe
import mihon.feature.translate.DrawnText.page
import org.junit.jupiter.api.Test

/** On a page of 400 by 200; what the recognizers read of a region is made up. */
class RegionRowsTest {

    private fun line(
        text: String,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int = top + 20,
        cutFrom: FoundLine? = null,
    ) = TextBox(left, top, right, bottom).let {
        ReadLine(it, text, FoundLine(it, null, text, cutFrom = cutFrom), LineReading(text, 0.9f), null)
    }

    private fun region(left: Int, top: Int, right: Int, bottom: Int = top + 20): TextRegion {
        val room = (bottom - top) * 0.15f / 0.7f
        val (x0, x1) = left - room to right + room
        val (y0, y1) = top - room to bottom + room
        return TextRegion(listOf(x0, y0, x1, y0, x1, y1, x0, y1), score = 0.9f)
    }

    private var asked = 0

    /** [lines] once the regions, each with its text, were read where they do not go one to one. */
    private fun untangled(
        lines: List<ReadLine>,
        vararg regions: Pair<TextRegion, String>,
        confidence: Float = 0.97f,
    ): List<ReadLine> =
        RegionRows(page(emptyList()), RegressionSet.costs, regions.map { it.first }) { crops, _ ->
            asked += crops.size
            crops.map { crop ->
                val text = regions.first { (region, _) -> region.corners == crop.corners }.second
                CropReading(text, LineReading(text, confidence), LineReading(text, confidence))
            }
        }.untangled(lines)

    private fun texts(
        lines: List<ReadLine>,
        vararg regions: Pair<TextRegion, String>,
        confidence: Float = 0.97f,
    ) = untangled(lines, *regions, confidence = confidence).map { it.text }

    @Test
    fun `boxes over two rows are read as the regions have them`() {
        // "BE POPULAR | WITH THE", cut across
        val lines = listOf(line("BE PO", 100, 80, 160, 110), line("WITH TAR", 130, 84, 240, 124))
        texts(lines, region(100, 80, 240) to "BE POPULAR", region(100, 104, 220) to "WITH THE") shouldBe
            listOf("BE POPULAR", "WITH THE")
        // Neither worse words nor fewer letters are taken
        texts(lines, region(100, 80, 240) to "BE PQPUIAR", region(100, 104, 220) to "WITH TXE") shouldBe
            lines.map { it.text }
        texts(lines, region(100, 80, 240) to "BE", region(100, 104, 220) to "WITH", confidence = 0.9f) shouldBe
            lines.map { it.text }
        texts(
            lines,
            region(100, 80, 240) to "BE POPULAR",
            region(100, 104, 220) to "WITH THE",
            confidence = 0.5f,
        ) shouldBe
            lines.map { it.text }
    }

    @Test
    fun `one line to one region is not read again`() {
        val lines = listOf(line("ALBUMS FOR", 100, 80, 260), line("US", 100, 110, 140))
        untangled(lines, region(100, 80, 260) to "ALBUMS", region(100, 110, 140) to "IS") shouldBe lines
        // Nor a line without a region
        untangled(lines) shouldBe lines
        asked shouldBe 0
    }

    @Test
    fun `a scrap over its own line goes`() {
        val lines = listOf(line("MORE THAN", 100, 80, 260), line("HAN", 200, 82, 262, 104))
        texts(lines, region(100, 80, 260) to "MORE THAN") shouldBe listOf("MORE THAN")
    }

    @Test
    fun `a box that was right stays, and with it the size of the text`() {
        // Only the lower one reaches into the row above it
        val lines = listOf(line("BE POPULAR", 100, 80, 240), line("WITH TXE", 100, 92, 220, 124))
        val now = untangled(lines, region(103, 82, 237, 99) to "BE POPULAR", region(100, 104, 220) to "WITH THE")
        now.map { it.text } shouldBe listOf("BE POPULAR", "WITH THE")
        now.map { it.box } shouldBe listOf(TextBox(100, 80, 240, 100), TextBox(100, 104, 220, 124))
    }

    @Test
    fun `a stammer and a word said twice stay`() {
        val stammer = listOf(line("Y-", 100, 80, 124), line("YOU", 118, 80, 180))
        texts(stammer, region(100, 80, 180) to "YOU") shouldBe listOf("Y-", "YOU")
        val twice = listOf(line("bye", 100, 80, 150), line("bye", 156, 80, 206))
        texts(twice, region(100, 80, 206) to "bye") shouldBe listOf("bye", "bye")
    }

    @Test
    fun `regions that cut a row in two themselves are not taken`() {
        val lines = listOf(line("I mea if I get", 100, 80, 300))
        texts(lines, region(100, 80, 180) to "I mean", region(160, 80, 300) to "mean if I get") shouldBe
            lines.map { it.text }
        // Nor two halves of one line, whatever words they make
        val people = listOf(line("PEOPLESIES ILL", 100, 80, 300))
        texts(people, region(100, 80, 200) to "PEOPLE'S", region(210, 80, 300) to "ES ILL") shouldBe
            people.map { it.text }
    }

    @Test
    fun `letters read twice go when both recognizers are sure of the regions`() {
        val lines = listOf(line("ALBUMS F", 100, 80, 200), line("AS FOR", 180, 80, 260))
        val whole = region(100, 80, 260) to "ALBUMS FOR"
        texts(lines, whole) shouldBe listOf("ALBUMS FOR")
        texts(lines, whole, confidence = 0.8f) shouldBe lines.map { it.text }
    }

    @Test
    fun `one line that is two texts at two heights is parted, its words the same`() {
        val lines = listOf(line("SO... I WANT OF CEPHAS'", 60, 80, 320, 112))
        val (left, right) = region(60, 92, 170) to region(190, 80, 320)
        texts(lines, left to "SO... I WANT", right to "OF CEPHAS'") shouldBe listOf("SO... I WANT", "OF CEPHAS'")
        // The gap read as a dot
        val dotted = listOf(line("SO... I WANT.OF CEPHAS'", 60, 80, 320, 112))
        texts(dotted, left to "SO... I WANT", right to "OF CEPHAS'") shouldBe listOf("SO... I WANT", "OF CEPHAS'")
        // At one height they are words of one line
        texts(lines, region(60, 86, 170) to "SO... I WANT", region(190, 86, 320) to "OF CEPHAS'") shouldBe
            lines.map { it.text }
    }

    @Test
    fun `texts cut apart on purpose, and lines not read, are left alone`() {
        val whole = FoundLine(TextBox(100, 80, 260, 100), null, "HIS NAME")
        val cut = listOf(line("HIS", 100, 80, 150, cutFrom = whole), line("NAMF", 170, 80, 260, cutFrom = whole))
        untangled(cut, region(100, 80, 260) to "HIS NAME") shouldBe cut
        val box = TextBox(170, 80, 260, 100)
        val unread = listOf(line("HIS", 100, 80, 150), ReadLine(box, "NAMF", FoundLine(box, null, "NAMF"), null, null))
        untangled(unread, region(100, 80, 260) to "HIS NAME") shouldBe unread
        asked shouldBe 0
    }
}
