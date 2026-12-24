package mihon.feature.translate

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.maps.shouldBeEmpty
import io.kotest.matchers.shouldBe
import mihon.feature.translate.DrawnText.letters
import mihon.feature.translate.DrawnText.page
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode

/** On drawn pages ([DrawnText]). */
@Execution(ExecutionMode.CONCURRENT)
class MissedInkTest {

    @Test
    fun `a letter the box cuts through and one just before it widen the line`() {
        // "INVOLVED" found from the middle of its N on
        val found = MissedInk(page(letters(100, 80, 8))).find(listOf(TextBox(122, 80, 224, 100)))
        found.widened shouldBe mapOf(0 to TextBox(100, 80, 224, 100))
        found.rows.shouldBeEmpty()
    }

    @Test
    fun `the same for light text on a dark ground`() {
        val found = MissedInk(page(letters(100, 80, 8), ground = 20, level = 250))
            .find(listOf(TextBox(122, 80, 224, 100)))
        found.widened shouldBe mapOf(0 to TextBox(100, 80, 224, 100))
    }

    @Test
    fun `a line whose box holds all its letters stays as it is`() {
        val found = MissedInk(page(letters(100, 80, 8))).find(listOf(TextBox(100, 80, 224, 100)))
        found.widened.shouldBeEmpty()
        found.rows.shouldBeEmpty()
    }

    @Test
    fun `a word far along the row is another text`() {
        val ink = letters(100, 80, 4) + letters(200, 80, 3)
        MissedInk(page(ink)).find(listOf(TextBox(100, 80, 160, 100))).widened.shouldBeEmpty()
    }

    @Test
    fun `a row right under a line is a line of its own`() {
        val ink = letters(100, 80, 6) + letters(116, 106, 3)
        val found = MissedInk(page(ink)).find(listOf(TextBox(100, 80, 192, 100)))
        found.widened.shouldBeEmpty()
        found.rows.map { it.box } shouldBe listOf(TextBox(116, 106, 160, 126))
        found.rows.single().isSingle shouldBe false
    }

    @Test
    fun `dark letters on a coloured ground are found, on a dark one not`() {
        val ink = letters(100, 80, 6) + letters(116, 106, 3)
        val line = listOf(TextBox(100, 80, 192, 100))
        MissedInk(page(ink, ground = 140, level = 30)).find(line).rows.map { it.box } shouldBe
            listOf(TextBox(116, 106, 160, 126))
        MissedInk(page(ink, ground = 115, level = 30)).find(line).rows.shouldBeEmpty()
    }

    @Test
    fun `one letter is a line only between two others`() {
        val above = letters(100, 80, 6)
        val letter = letters(140, 106, 1)
        val below = letters(100, 132, 6)
        val lines = listOf(TextBox(100, 80, 192, 100), TextBox(100, 132, 192, 152))
        val found = MissedInk(page(above + letter + below)).find(lines).rows.single()
        found.box shouldBe TextBox(140, 106, 152, 126)
        found.isSingle shouldBe true
        MissedInk(page(above + letter)).find(lines.take(1)).rows.shouldBeEmpty()
    }

    @Test
    fun `one letter over the middle of a line with none above may be its first`() {
        val line = TextBox(100, 106, 192, 126)
        fun rowsWith(left: Int) = MissedInk(page(letters(left, 80, 1) + letters(100, 106, 6))).find(listOf(line)).rows
        rowsWith(140).single().isFirst shouldBe true
        // Over its end
        rowsWith(172).shouldBeEmpty()
        // A little smaller than those below, but not a speck
        fun rowsOf(height: Int): List<MissedInk.Row> {
            val small = TextBox(142, 100 - height, 150, 100)
            return MissedInk(page(letters(100, 106, 6) + small)).find(listOf(line)).rows
        }
        rowsOf(12).single().isFirst shouldBe true
        rowsOf(8).shouldBeEmpty()
    }

    @Test
    fun `a letter grown into the next row leaves the row its height`() {
        // The second of four hangs 11 px further down
        val row = letters(116, 106, 4).mapIndexed { index, box ->
            if (index ==
                1
            ) {
                box.copy(bottom = box.bottom + 11)
            } else {
                box
            }
        }
        val found = MissedInk(page(letters(100, 80, 6) + row)).find(listOf(TextBox(100, 80, 192, 100)))
        found.rows.map { it.box } shouldBe listOf(TextBox(116, 106, 176, 126))
    }

    @Test
    fun `ink on an uneven ground is a drawing`() {
        // The same row, with hatching right up to it
        val row = letters(116, 106, 3)
        val hatching = (100..200 step 2).map { TextBox(it, 104, it + 1, 129) }
        MissedInk(page(letters(100, 80, 6) + row + hatching))
            .find(listOf(TextBox(100, 80, 192, 100))).rows.shouldBeEmpty()
    }
}
