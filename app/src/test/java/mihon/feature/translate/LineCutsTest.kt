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
    fun `not where all the words of a line stand as far apart`() {
        val spaced = line(
            75,
            "Jitsu" to 20..60,
            "ha" to 82..100,
            "dekiai" to 120..170,
            "sareteita" to 192..250,
            "nano" to 270..310,
        )
        cut(listOf(line(50, "SOME-" to 20..60), spaced)) shouldBe listOf("SOME-", "Jitsu ha dekiai sareteita nano")
        // One much wider than they are is between two texts all the same
        val across = line(75, "IT" to 20..40, "IS" to 46..66, "NOT" to 72..100, "ME" to 106..130, "WHO?" to 154..200)
        cut(listOf(line(50, "SO" to 40..110), across)) shouldBe listOf("SO", "IT IS NOT ME", "WHO?")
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

    /** Two pixels of every six of [box]. */
    private fun hatched(
        box: TextBox,
    ) = (box.left until box.right step 6).map { TextBox(it, box.top, it + 2, box.bottom) }

    /** With the words drawn as strokes, and [drawn] over them. */
    private fun cutDrawn(lines: List<FoundLine>, drawn: List<TextBox> = emptyList()) = cutLines(
        lines,
        strokes(lines) + drawn,
    )

    @Test
    fun `the parts of a line stand witness for the next one`() {
        val across = line(75, "THREE" to 20..100, "SEVEN" to 110..210)
        // Cut for its gap; under each half is the middle of a part
        val above = line(50, "ONE" to 40..80, "TWO" to 140..180)
        cutDrawn(listOf(above, across)).map { it.mlKit } shouldBe listOf("ONE", "TWO", "THREE", "SEVEN")
        cutDrawn(listOf(line(50, "ONE" to 60..105, "TWO" to 113..170), across)).map { it.mlKit } shouldBe
            listOf("ONE TWO", "THREE SEVEN")
    }

    @Test
    fun `two lines across the same two texts have each other's neighbours`() {
        val right = line(50, "WHO" to 140..180)
        val upper = line(75, "THREE" to 20..100, "SEVEN" to 110..210)
        val lower = line(100, "FIVES" to 25..95, "EIGHT" to 107..213)
        val left = line(125, "TEN" to 40..80)
        cutDrawn(listOf(right, upper, lower, left)).map { it.mlKit } shouldBe
            listOf("WHO", "THREE", "SEVEN", "FIVES", "EIGHT", "TEN")
        // One text in two wide rows, with a short one over it and under it
        cutDrawn(listOf(line(50, "WHO" to 95..135), upper, lower, line(125, "TEN" to 95..135))).map {
            it.mlKit
        } shouldBe
            listOf("WHO", "THREE SEVEN", "FIVES EIGHT", "TEN")
    }

    @Test
    fun `a seam no column shows is where the one text would end and the other begin`() {
        // ML Kit ran the words together, and a line is drawn across all of it
        val across = line(75, "OF" to 20..50, "ABCDEFGH" to 56..210)
        val drawn = listOf(TextBox(10, 84, 220, 86))
        val left = line(50, "WE" to 40..80)
        val right = line(100, "TWO" to 137..177)
        val parts = cutDrawn(listOf(left, across, right), drawn).filter { it.cutFrom != null }
        parts.map { it.mlKit } shouldBe listOf("OF AB", "CDEFGH")
        (parts[0].box.right in 98..106) shouldBe true
        // The left one's neighbour alone doesn't say it
        cutDrawn(listOf(left, across), drawn).map { it.mlKit } shouldBe listOf("WE", "OF ABCDEFGH")
        // Nor both, when a third has the whole line's middle
        cutDrawn(listOf(left, across, right, line(100, "ALL" to 90..128)), drawn).map { it.mlKit } shouldBe
            listOf("WE", "OF ABCDEFGH", "TWO", "ALL")
    }

    @Test
    fun `a gap with a drawing in it counts beside a text's own lines`() {
        val across = line(75, "THE" to 20..60, "PASSER" to 66..140, "ASK" to 170..200)
        val above = line(50, "EARLIER" to 30..130)
        val below = line(100, "DID HELP" to 40..120)
        val drawn = hatched(TextBox(142, 70, 170, 100))
        cutDrawn(listOf(above, across, below), drawn).map { it.mlKit } shouldBe
            listOf("EARLIER", "THE PASSER", "ASK", "DID HELP")
        // One line is not enough, and none when the whole stands on another's axis
        cutDrawn(listOf(above, across), drawn).map { it.mlKit } shouldBe listOf("EARLIER", "THE PASSER ASK")
        cutDrawn(listOf(above, across, line(100, "DID HELP" to 60..160)), drawn).map { it.mlKit } shouldBe
            listOf("EARLIER", "THE PASSER ASK", "DID HELP")
    }

    @Test
    fun `past a wide gap a line that runs over it too says nothing`() {
        val upper = line(75, "MAKE" to 10..70, "SAXI" to 110..210)
        val lower = line(100, "WATER" to 20..60, "HAVE" to 120..200)
        val below = line(125, "BOILED" to 110..210)
        val drawn = hatched(TextBox(62, 70, 118, 124))
        cutDrawn(listOf(upper, lower, below), drawn).map { it.mlKit } shouldBe
            listOf("MAKE", "SAXI", "WATER", "HAVE", "BOILED")
        // Without the one on the right alone they are rows of one text
        cutDrawn(listOf(upper, lower), drawn).map { it.mlKit } shouldBe listOf("MAKE SAXI", "WATER HAVE")
    }

    @Test
    fun `a line that leans across two rows goes to both`() {
        fun level(text: String, left: Int, top: Int, right: Int) = FoundLine(
            TextBox(left, top, right, top + 20),
            listOf(left, top, right, top, right, top + 20, left, top + 20).map { it.toFloat() },
            text,
        )
        val upper = level("I GOT", 20, 50, 100)
        val lower = level("PRINCE,", 185, 75, 275)
        // From the end of the upper row to the start of the lower one
        val across = FoundLine(
            TextBox(105, 48, 180, 97),
            listOf(106f, 48f, 185f, 73f, 179f, 97f, 100f, 72f),
            "IN THE",
            listOf(FoundWord("IN", TextBox(105, 48, 135, 72)), FoundWord("THE", TextBox(142, 70, 180, 97))),
        )
        val sorted = LineCuts.uncrossed(listOf(upper, across, lower))
        sorted.map { it.mlKit } shouldBe listOf("I GOT", "IN", "THE", "PRINCE,")
        sorted[1].box shouldBe TextBox(105, 50, 135, 70)
        sorted[2].box shouldBe TextBox(142, 75, 180, 95)
        // One that leans a lot begins well above its row, but its first word does not
        val steep = FoundLine(
            TextBox(20, 39, 206, 89),
            listOf(24f, 39f, 206f, 68f, 202f, 89f, 20f, 60f),
            "KNOWS 'T",
            listOf(FoundWord("KNOWS", TextBox(20, 39, 97, 71)), FoundWord("'T", TextBox(169, 63, 206, 89))),
        )
        val rows = listOf(level("TOO, IF", 129, 50, 204), level("NOT IT WOULD", 24, 72, 165))
        LineCuts.uncrossed(rows + steep).map { it.mlKit } shouldBe listOf("TOO, IF", "NOT IT WOULD", "KNOWS", "'T")
        // Lettering that leans by itself has no level row at both its ends
        LineCuts.uncrossed(listOf(upper, across)).map { it.mlKit } shouldBe listOf("I GOT", "IN THE")
        val leaning = FoundLine(lower.box, listOf(185f, 75f, 275f, 105f, 269f, 125f, 179f, 95f), "PRINCE,")
        LineCuts.uncrossed(listOf(upper, across, leaning)).map { it.mlKit } shouldBe
            listOf("I GOT", "IN THE", "PRINCE,")
    }

    @Test
    fun `half a row is no other text's line`() {
        // ML Kit made two lines of the row above, "IF YOU GO DOWN | TO"
        val across = line(75, "THE" to 20..60, "VALLEY" to 70..150, "BOTTOM" to 160..240)
        for (right in listOf(206..238, 224..236)) {
            val halves = listOf(line(50, "GO" to 21..60, "DOWN" to 70..200), line(50, "TO" to right))
            withClue(right) { cutDrawn(halves + across).last().mlKit shouldBe "THE VALLEY BOTTOM" }
        }
        // Further apart they may well be two
        val apart = listOf(line(50, "DOWN" to 30..140), line(50, "TO" to 185..215))
        cutDrawn(apart + across).takeLast(2).map { it.mlKit } shouldBe listOf("THE VALLEY", "BOTTOM")
    }

    @Test
    fun `a panel's edge between two texts is neither's`() {
        val across = line(75, "OVER" to 20..80, "I" to 90..94, "MANY" to 104..204)
        val parts = cutDrawn(listOf(line(50, "ALL" to 30..70), across, line(100, "HERE" to 114..194)))
        parts.map { it.mlKit } shouldBe listOf("ALL", "OVER", "MANY", "HERE")
        parts[1].box.right shouldBe 80
        parts[2].box.left shouldBe 104
    }

    @Test
    fun `a part is read up to the middle of the gap`() {
        val across = line(75, "THING" to 20..80, "HAIR?" to 120..180)
        val (left, right) = cutLines(listOf(across))
        val room = TextBox(0, 70, 400, 100)
        left.withinOwn(room) shouldBe TextBox(0, 70, 100, 100)
        right.withinOwn(room) shouldBe TextBox(100, 70, 400, 100)
        across.withinOwn(room) shouldBe room
        // The parts of a part are pieces of the first line, each with its own columns
        val three = line(75, "ONE" to 20..60, "TWO" to 110..150, "SIX" to 200..240)
        val pieces = cutLines(listOf(three))
        pieces.map { it.withinOwn(room) }.map { it.left to it.right } shouldBe listOf(0 to 85, 85 to 175, 175 to 400)
        pieces.forEach { it.cutFrom shouldBe three }
    }

    @Serializable
    private class Page(val lines: List<Line>)

    /** [el]: each word as its text and four edges. */
    @Serializable
    private class Line(val box: List<Int>, val mlKit: String, val el: List<JsonArray> = emptyList())

    /** ML Kit's lines and words on 215 pages, in `translation-pages/words/` (outside git); skipped without them. */
    @Test
    fun `cuts seventeen lines on the pages it was made for`() {
        val files = File(RegressionSet.pageFolder, "words").listFiles { file -> file.extension == "json" }.orEmpty()
        assumeTrue(files.isNotEmpty(), "no pages")
        val pages = files.sortedBy { it.name }.mapPages(atOnce = 3) { file ->
            val name = file.name.removePrefix("T-").substringBeforeLast(".json").substringBeforeLast('.')
            val image = sequenceOf("", "new/", "bubbles/", "words/")
                .flatMap { folder -> sequenceOf("png", "jpg", "jpeg").map { "$folder$name.$it" } }
                .map { File(RegressionSet.pageFolder, it) }
                .firstOrNull { it.exists() } ?: return@mapPages null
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
        }.filterNotNull()
        val cuts = pages.flatten()
        println("${pages.size} pages: $cuts")
        withClue(cuts) { cuts shouldHaveSize 35 }
    }

    @Test
    fun `two lines on one row stand apart when each is on the axis of its own text`() {
        val left = TextBox(100, 100, 180, 120)
        val right = TextBox(200, 100, 300, 120)
        fun apart(vararg others: TextBox) = LineCuts.standApart(left, right, others.toList())
        apart(TextBox(80, 76, 200, 96), TextBox(210, 124, 290, 144)) shouldBe true
        // Only one of them is, the two together are, and a line too far down to say anything
        apart(TextBox(80, 76, 200, 96)) shouldBe false
        apart(TextBox(80, 76, 200, 96), TextBox(210, 124, 290, 144), TextBox(90, 124, 310, 144)) shouldBe false
        apart(TextBox(80, 76, 200, 96), TextBox(210, 164, 290, 184)) shouldBe false
        // As close as words are
        val near = TextBox(185, 100, 285, 120)
        val others = listOf(TextBox(80, 76, 200, 96), TextBox(195, 124, 275, 144))
        LineCuts.standApart(left, near, others) shouldBe false
    }

    @Test
    fun `halves of one row stand at one height`() {
        fun box(left: Int, top: Int, right: Int) = TextBox(left, top, right, top + 20).let {
            val corners = listOf(it.left, it.top, it.right, it.top, it.right, it.bottom, it.left, it.bottom)
            FoundLine(it, corners.map(Int::toFloat), "ALLY A")
        }
        val left = box(100, 100, 160)
        LineCuts.otherHalf(left, listOf(left, box(170, 103, 240)), size = 20.0)?.box?.left shouldBe 170
        LineCuts.otherHalf(left, listOf(left, box(170, 109, 240)), size = 20.0) shouldBe null
    }
}
