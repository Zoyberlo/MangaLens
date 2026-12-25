package mihon.feature.translate

import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode

/** The parts of [LineReader] that need no model; `RereadPagesTest` runs the rest. */
@Execution(ExecutionMode.CONCURRENT)
class LineReaderTest {

    private fun line(box: TextBox, text: String, corners: List<Float>? = null) = FoundLine(box, corners, text)

    @Test
    fun `a line ML Kit cut in two is one`() {
        // Kaze Ch.6 page 11 on the MI 9
        val left = line(TextBox(113, 149, 145, 175), "DIDN", listOf(113f, 151f, 145f, 149f, 145f, 174f, 113f, 175f))
        val right = line(TextBox(130, 149, 188, 174), "T-HE", listOf(130f, 151f, 188f, 149f, 188f, 173f, 130f, 175f))
        // Whichever ML Kit gives first
        for (lines in listOf(listOf(left, right), listOf(right, left))) {
            val joined = LineReader.joinHalves(lines)
            joined shouldHaveSize 1
            joined[0].box shouldBe TextBox(113, 149, 188, 175)
            joined[0].mlKit shouldBe "DIDN T-HE"
            joined[0].corners shouldBe listOf(113f, 151f, 188f, 149f, 188f, 173f, 113f, 175f)
        }
    }

    @Test
    fun `words apart, rows one under the other and doubled boxes stay as they are`() {
        val to = line(TextBox(335, 1053, 368, 1087), "TO")
        val get = line(TextBox(400, 1053, 450, 1087), "GET")
        val below = line(TextBox(335, 1080, 440, 1114), "INVOLVED.")
        val again = line(TextBox(336, 1053, 369, 1087), "TO")
        LineReader.joinHalves(listOf(to, get, below)) shouldHaveSize 3
        LineReader.joinHalves(listOf(get, line(TextBox(401, 1053, 451, 1087), "GET"))) shouldHaveSize 2
        LineReader.joinHalves(listOf(below, again)) shouldHaveSize 2
    }

    @Test
    fun `what the selection does not reach keeps ML Kit's reading`() {
        val lines = listOf("NEAR", "NEXT", "FAR").zip(listOf(20, 45, 150)).map { (text, top) ->
            line(TextBox(50, top, 130, top + 20), text)
        }
        val asked = mutableListOf<Int>()
        val reader = LineReader(
            RegressionSet.costs,
            first = { crops -> crops.map { null }.also { asked += crops.size } },
            second = { crops -> crops.map { null } },
        )
        val page = Pixels(IntArray(400 * 200) { -1 }, 400, 200)
        fun read(selection: TextBox?) = reader.read(page, lines, selection, find = null).lines.map { it.text }
        read(TextBox(0, 0, 400, 40)) shouldBe listOf("NEAR", "NEXT", "FAR")
        asked.first() shouldBe 2
        asked.clear()
        read(selection = null) shouldBe listOf("NEAR", "NEXT", "FAR")
        asked.first() shouldBe 3
    }

    @Test
    fun `a comma at a text's end is the full stop ML Kit read, but not in the middle of a text`() {
        fun read(text: String) = LineScores.fromProbabilities(text.length * 2) { step, index ->
            val char = if (index == 0) null else LineScores.ALPHABET[index - 1]
            if ((if (step % 2 == 0) text[step / 2] else null) == char) 0.97f else 0f
        }
        val answers = mapOf(120 to read("WAIT,"), 121 to read("STOP,"))
        val reader = LineReader(
            RegressionSet.costs,
            first = { crops -> crops.map { answers[it.pixels[0] and 0xFF] } },
            second = { crops -> crops.map { answers[it.pixels[0] and 0xFF] } },
        )
        // The upper half of the page says which line a crop is of
        val page = Pixels(IntArray(400 * 200) { if (it / 400 < 41) 0x787878 else 0x797979 }, 400, 200)
        val lines = listOf(
            line(TextBox(50, 20, 130, 40), "WAIT."),
            line(TextBox(50, 45, 130, 65), "STOP."),
        )
        reader.read(page, lines, null, find = null).lines.map { it.text } shouldBe listOf("WAIT,", "STOP.")
    }

    @Test
    fun `which way a line runs`() {
        LineReader.angleOf(listOf(0f, 0f, 100f, 0f, 100f, 20f, 0f, 20f)) shouldBe 0f
        // From the foot of a column up
        LineReader.angleOf(listOf(5f, 1280f, 5f, 514f, 27f, 514f, 27f, 1280f)) shouldBe -90f
    }

    @Test
    fun `a line is doubtful when no two readers agree and neither recognizer is sure`() {
        fun isDoubtful(mlKit: String, first: LineReading?, second: LineReading?) =
            ReadLine(TextBox(0, 0, 80, 20), "", line(TextBox(0, 0, 80, 20), mlKit), first, second).isDoubtful

        isDoubtful("OLDA", LineReading("OLD AT", 0.6f), LineReading("OLDATO", 0.7f)) shouldBe true
        isDoubtful("OLDA", LineReading("OLD AT", 0.6f), LineReading("OLDATO", 0.8f)) shouldBe false
        isDoubtful("OLDA", LineReading("OLD AT", 0.6f), LineReading("old-at!", 0.7f)) shouldBe false
        // The same word with digits for its letters
        isDoubtful("OLDA", LineReading("I5", 0.6f), LineReading("1S", 0.7f)) shouldBe false
        // Nothing read agrees with nothing
        isDoubtful("", LineReading("", 0f), LineReading("OLDATO", 0.7f)) shouldBe true
        // Read once: PaddleOCR and ML Kit agreed
        isDoubtful("OLDA", LineReading("OLDA", 0.6f), null) shouldBe false
    }

    @Test
    fun `what only the second finder has is read, also where ML Kit found nothing`() {
        fun surely(text: String): LineScores {
            val steps = text.flatMap { listOf(it, null) }
            return LineScores.fromProbabilities(steps.size) { step, index ->
                val char = if (index == 0) null else LineScores.ALPHABET[index - 1]
                if (steps[step] == char) 0.97f else 0f
            }
        }
        val page = Pixels(IntArray(400 * 200) { -1 }, 400, 200)
        val region = TextRegion(listOf(96f, 76f, 200f, 76f, 200f, 104f, 96f, 104f), score = 0.9f)
        fun linesReadAs(text: String) = LineReader(
            RegressionSet.costs,
            first = { crops -> crops.map { surely(text) } },
            second = { crops -> crops.map { surely(text) } },
        ).read(page, emptyList(), find = null) { listOf(region) }.lines

        val line = linesReadAs("WHAT").single()
        line.text shouldBe "WHAT"
        line.found shouldBe null
        line.corners shouldBe region.textCorners
        linesReadAs("VEARNQ") shouldHaveSize 0
        // Mended as any line is
        linesReadAs("1-I'LL").single().text shouldBe "I-I'LL"
    }
}
