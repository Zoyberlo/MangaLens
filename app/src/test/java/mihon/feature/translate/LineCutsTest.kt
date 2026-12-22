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

    @Serializable
    private class Page(val lines: List<Line>)

    /** [el]: each word as its text and four edges. */
    @Serializable
    private class Line(val box: List<Int>, val mlKit: String, val el: List<JsonArray> = emptyList())

    /** ML Kit's lines and words on 202 pages, in `translation-pages/words/` (outside git); skipped without them. */
    @Test
    fun `cuts three lines on the pages it was made for`() {
        val files = File(RegressionSet.pageFolder, "words").listFiles { file -> file.extension == "json" }.orEmpty()
        assumeTrue(files.isNotEmpty(), "no pages")
        var pages = 0
        val cuts = files.sortedBy { it.name }.flatMap { file ->
            val name = file.name.removePrefix("T-").substringBeforeLast(".json").substringBeforeLast('.')
            val image = sequenceOf("", "new/", "bubbles/")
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
        withClue(cuts) { cuts shouldHaveSize 6 }
    }
}
