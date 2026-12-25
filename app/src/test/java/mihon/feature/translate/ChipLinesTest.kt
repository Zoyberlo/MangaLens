package mihon.feature.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class ChipLinesTest {

    private fun line(width: Int, height: Int = 48, colour: Int = 0xFFFFFF) =
        Pixels(IntArray(width * height) { colour }, width, height)

    /** Reads each line as one letter, by how bright its first pixel is: white "A", black "B". */
    private class Chip(private val together: Int, private val steps: Int) : ChipRun {
        val asked = mutableListOf<Pair<String, Int>>()

        override fun run(size: String, input: () -> FloatArray): FloatArray = answer(size, input())

        private fun answer(size: String, input: FloatArray): FloatArray {
            asked += size to input.size
            val each = input.size / together
            return FloatArray(together * steps * LineScores.CLASSES).also { scores ->
                for (place in 0 until together) {
                    val letter = when {
                        input[place * each] > 0.9f -> 'A'
                        input[place * each] < -0.9f -> 'B'
                        else -> '-'
                    }
                    scores[place * steps * LineScores.CLASSES + LineScores.indexOf(letter)] = 1f
                    for (step in 1 until steps) scores[(place * steps + step) * LineScores.CLASSES] = 1f
                }
            }
        }
    }

    @Test
    fun `lines go to the first reader four at once, by the width they are filled up to`() {
        val chip = Chip(together = 4, steps = 3)
        val lines = listOf(line(100), line(300, colour = 0), line(150), line(90), line(80), line(192, colour = 0))
        ChipLines.readFirst(lines, chip).map { it?.best?.text } shouldBe listOf("A", "B", "A", "A", "A", "B")
        chip.asked shouldBe listOf("w192" to 4 * 48 * 192 * 3, "w192" to 4 * 48 * 192 * 3, "w320" to 4 * 48 * 320 * 3)
    }

    @Test
    fun `a long line goes to the first reader alone`() {
        val chip = Chip(together = 1, steps = 3)
        ChipLines.readFirst(listOf(line(1300, 60), line(700, colour = 0)), chip).map { it?.best?.text } shouldBe
            listOf("A", "B")
        chip.asked shouldBe listOf("w1280" to 48 * 1280 * 3, "w1280" to 48 * 1280 * 3)
    }

    /** What the processor was given, a list of widths a time. It reads nothing. */
    private val left = mutableListOf<List<Int>>()

    private fun processor(lines: List<Pixels>): List<LineScores?> {
        left += lines.map(Pixels::width)
        return lines.map { null }
    }

    @Test
    fun `what the chip has no size for is left to the processor`() {
        val first = Chip(together = 4, steps = 3)
        val lines = listOf(line(1300), line(100), line(2), line(300))
        onChipOr(lines, ChipLines::fitsFirst, { ChipLines.readFirst(it, first) }, ::processor)
            .map { it?.best?.text } shouldBe listOf(null, "A", null, "A")
        // Twelve times as wide as high, and twice
        val second = Chip(together = 1, steps = 3)
        onChipOr(listOf(line(48 * 12), line(96)), ChipLines::fitsSecond, {
            ChipLines.readSecond(it, second)
        }, ::processor)
            .map { it?.best?.text } shouldBe listOf(null, "A")
        second.asked shouldBe listOf("w64" to 32 * 64 * 3)
        left shouldBe listOf(listOf(1300, 2), listOf(48 * 12))
    }

    @Test
    fun `without the chip, or when it stops in the middle of a page, the processor reads every line`() {
        val lines = listOf(line(100), line(1300))
        onChipOr(lines, ChipLines::fitsFirst, null, ::processor) shouldBe listOf(null, null)
        onChipOr(lines, ChipLines::fitsFirst, { ChipLines.readFirst(it, ChipRun.NONE) }, ::processor) shouldBe
            listOf(null, null)
        ChipLines.readSecond(listOf(line(100)), ChipRun.NONE) shouldBe listOf(null)
        left shouldBe listOf(listOf(100, 1300), listOf(1300), listOf(100))
    }
}
