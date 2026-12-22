package mihon.feature.translate

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.maps.shouldBeEmpty
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode

/** On a drawn page: letters are H-shaped, 12 wide and 20 tall in strokes of 3, 4 apart. */
@Execution(ExecutionMode.CONCURRENT)
class MissedInkTest {

    private fun letters(left: Int, top: Int, count: Int) =
        List(count) { TextBox(left + it * 16, top, left + it * 16 + 12, top + 20) }

    private fun page(ink: List<TextBox>, ground: Int = 255, level: Int = 0): Luma {
        val values = ByteArray(400 * 200) { index ->
            val x = index % 400
            val y = index / 400
            val drawn = ink.any {
                val middle = (it.top + it.bottom) / 2
                x in it.left until it.right && y in it.top until it.bottom &&
                    (x < it.left + 3 || x >= it.right - 3 || y in middle - 1..middle + 1)
            }
            (if (drawn) level else ground).toByte()
        }
        return Luma(0, 0, 400, 200, values)
    }

    @Test
    fun `a letter the box cuts through and one just before it widen the line`() {
        // "INVOLVED" found from the middle of its N on
        val found = MissedInk.find(page(letters(100, 80, 8)), listOf(TextBox(122, 80, 224, 100)))
        found.widened shouldBe mapOf(0 to TextBox(100, 80, 224, 100))
        found.rows.shouldBeEmpty()
    }

    @Test
    fun `the same for light text on a dark ground`() {
        val found = MissedInk.find(
            page(letters(100, 80, 8), ground = 20, level = 250),
            listOf(TextBox(122, 80, 224, 100)),
        )
        found.widened shouldBe mapOf(0 to TextBox(100, 80, 224, 100))
    }

    @Test
    fun `a line whose box holds all its letters stays as it is`() {
        val found = MissedInk.find(page(letters(100, 80, 8)), listOf(TextBox(100, 80, 224, 100)))
        found.widened.shouldBeEmpty()
        found.rows.shouldBeEmpty()
    }

    @Test
    fun `a word far along the row is another text`() {
        val ink = letters(100, 80, 4) + letters(200, 80, 3)
        MissedInk.find(page(ink), listOf(TextBox(100, 80, 160, 100))).widened.shouldBeEmpty()
    }

    @Test
    fun `a row right under a line is a line of its own`() {
        val ink = letters(100, 80, 6) + letters(116, 106, 3)
        val found = MissedInk.find(page(ink), listOf(TextBox(100, 80, 192, 100)))
        found.widened.shouldBeEmpty()
        found.rows shouldBe listOf(TextBox(116, 106, 160, 126))
    }

    @Test
    fun `ink on an uneven ground is a drawing`() {
        // The same row, with hatching right up to it
        val row = letters(116, 106, 3)
        val hatching = (100..200 step 2).map { TextBox(it, 104, it + 1, 129) }
        MissedInk.find(
            page(letters(100, 80, 6) + row + hatching),
            listOf(TextBox(100, 80, 192, 100)),
        ).rows.shouldBeEmpty()
    }
}
