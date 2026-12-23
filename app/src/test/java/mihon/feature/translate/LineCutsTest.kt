package mihon.feature.translate

import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import mihon.feature.translate.debug.FixtureJson
import mihon.feature.translate.debug.toTextBox
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File

/** Words are boxes full of ink, 20 px tall. */
class LineCutsTest {

    private fun line(top: Int, vararg words: Pair<String, IntRange>): FoundLine {
        val found = words.map { (text, x) -> FoundWord(text, TextBox(x.first, top, x.last, top + 20)) }
        return FoundLine(found.map { it.box }.reduce(TextBox::union), null, words.joinToString(" ") { it.first }, found)
    }

    private fun cut(lines: List<FoundLine>, ink: List<TextBox> = lines.flatMap { it.words }.map { it.box }) =
        cutLines(lines, ink).map { it.mlKit }

    private fun cutLines(lines: List<FoundLine>, ink: List<TextBox> = lines.flatMap { it.words }.map { it.box }) =
        LineCuts.cut(lines) {
            val levels = ByteArray(400 * 200) { index ->
                val inked = ink.any { index % 400 in it.left until it.right && index / 400 in it.top until it.bottom }
                (if (inked) 0 else 255).toByte()
            }
            Luma(0, 0, 400, 200, levels)
        }

    @Test
    fun `a line across two columns is cut where the one above has room`() {
        val above = line(50, "SOME-" to 20..80)
        val across = line(75, "THING" to 20..80, "HAIR?" to 104..160)
        cut(listOf(above, across)) shouldBe listOf("SOME-", "THING", "HAIR?")
        val parts = LineCuts.cut(listOf(above, across)) { Luma(0, 0, 400, 200, ByteArray(400 * 200) { -1 }) }
        // No ink at all: nothing to measure the gap by
        parts shouldHaveSize 2
        parts.last().cutFrom shouldBe null
    }

    @Test
    fun `the pieces know the line they were cut from`() {
        val across = line(75, "THING" to 20..80, "HAIR?" to 120..180)
        val pieces = cutLines(listOf(across))
        pieces.map { it.mlKit } shouldBe listOf("THING", "HAIR?")
        pieces.forEach { it.cutFrom shouldBe across }
    }

    @Test
    fun `not where a neighbour crosses the gap, nor without one, unless it is nearly two lines wide`() {
        val across = line(75, "THING" to 20..80, "HAIR?" to 104..160)
        cut(listOf(line(50, "SOMETHING" to 20..150), across)) shouldBe listOf("SOMETHING", "THING HAIR?")
        cut(listOf(across)) shouldBe listOf("THING HAIR?")
        cut(listOf(line(75, "THING" to 20..80, "HAIR?" to 120..180))) shouldBe listOf("THING", "HAIR?")
    }

    @Test
    fun `not where the ink says ML Kit's boxes are off`() {
        val above = line(50, "SOME-" to 20..80)
        val across = line(75, "THING" to 20..80, "HAIR?" to 104..160)
        val drawn = listOf(TextBox(20, 50, 80, 70), TextBox(20, 75, 95, 95), TextBox(100, 75, 160, 95))
        cut(listOf(above, across), drawn) shouldBe listOf("SOME-", "THING HAIR?")
    }

    /** Two pixels of every six, and each word's last two: the ground shows between them. */
    private fun strokes(lines: List<FoundLine>) = lines.flatMap { it.words }.map { it.box }.flatMap { box ->
        ((box.left until box.right - 2 step 6) + (box.right - 2)).map { TextBox(it, box.top, it + 2, box.bottom) }
    }

    @Test
    fun `columns close together are cut where each word has its own line above or below`() {
        val above = listOf(line(50, "NOW" to 35..75), line(50, "OLD" to 125..165), line(50, "SEA" to 215..255))
        val across = line(75, "THESE" to 20..90, "THREE" to 100..190, "WORDS" to 200..270)
        cut(above + across, strokes(above + across)) shouldBe listOf("NOW", "OLD", "SEA", "THESE", "THREE", "WORDS")
        // A line of one text has its neighbours in its middle, or at its edge
        fun isWhole(vararg near: FoundLine) =
            cut(near.toList() + across, strokes(near.toList() + across)).last() shouldBe
                "THESE THREE WORDS"
        isWhole(line(50, "NOW" to 105..185))
        isWhole(line(50, "NOW" to 20..60), line(100, "OLD" to 20..80))
        // One that crosses the seam speaks for neither side
        isWhole(line(50, "A LONG ONE" to 0..130), line(100, "OLD" to 215..255))
    }

    @Test
    fun `two texts at different heights are cut however close they stand`() {
        val above = line(50, "RIGHT" to 110..170)
        val below = line(112, "LEFT" to 30..70)
        val across = FoundLine(
            TextBox(10, 72, 186, 106),
            null,
            "LOW HIGH",
            listOf(FoundWord("LOW", TextBox(10, 84, 92, 106)), FoundWord("HIGH", TextBox(94, 72, 186, 94))),
        )
        val pieces = cutLines(listOf(above, below, across), strokes(listOf(above, below, across))).takeLast(2)
        pieces.map { it.mlKit } shouldBe listOf("LOW", "HIGH")
        pieces.map { it.box } shouldBe listOf(TextBox(10, 83, 92, 106), TextBox(94, 72, 186, 95))
    }

    @Serializable
    private class Page(val lines: List<Line>)

    /** [el]: each word as its text and four edges. */
    @Serializable
    private class Line(val box: List<Int>, val mlKit: String, val el: List<JsonArray> = emptyList())

    /** ML Kit's lines and words on 205 pages, in `translation-pages/words/` (outside git); skipped without them. */
    @Test
    fun `cuts six lines on the pages it was made for`() {
        val files = File(RegressionSet.pageFolder, "words").listFiles { file -> file.extension == "json" }.orEmpty()
        assumeTrue(files.isNotEmpty(), "no pages")
        var pages = 0
        val cuts = files.sortedBy { it.name }.flatMap { file ->
            val name = file.name.removePrefix("T-").substringBeforeLast(".json").substringBeforeLast('.')
            val image = sequenceOf("", "new/", "bubbles/", "words/")
                .flatMap { folder -> sequenceOf("png", "jpg", "jpeg").map { "$folder$name.$it" } }
                .map { File(RegressionSet.pageFolder, it) }
                .firstOrNull { it.exists() } ?: return@flatMap emptyList()
            pages++
            val page = FixtureJson.decodeFromString(Page.serializer(), file.readText())
            val lines = page.lines.map { line ->
                FoundLine(
                    line.box.toTextBox(),
                    null,
                    line.mlKit,
                    line.el.map { word ->
                        FoundWord(word[0].jsonPrimitive.content, word.drop(1).map { it.jsonPrimitive.int }.toTextBox())
                    },
                )
            }
            val luma by lazy {
                val read = RegressionSet.read(image)
                val pixels = read.getRGB(0, 0, read.width, read.height, null, 0, read.width)
                Luma.of(Pixels(pixels, read.width, read.height))
            }
            LineCuts.cut(lines) { luma }.filter { it !in lines }.map { "$name: ${it.mlKit}" }
        }
        println("$pages pages: $cuts")
        withClue(cuts) { cuts shouldHaveSize 13 }
    }
}
