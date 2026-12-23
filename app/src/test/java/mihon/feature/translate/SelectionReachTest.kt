package mihon.feature.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/** Lines 100 wide and 20 tall; the selection is what lies between 100 and 200 down the page. */
class SelectionReachTest {

    private val selection = TextBox(0, 100, 400, 200)

    private fun line(top: Int, left: Int = 50) = TextBox(left, top, left + 100, top + 20)

    private fun reached(vararg lines: TextBox) = SelectionReach(selection, lines.toList()).let { reach ->
        lines.indices.filter { it in reach }
    }

    @Test
    fun `from line to line past the selection's edge`() {
        // A block that begins inside, its rows up to two and a half lines apart
        reached(line(150), line(190), line(230), line(300), line(370)) shouldBe listOf(0, 1, 2, 3, 4)
        // The next block begins further off
        reached(line(190), line(230), line(301)) shouldBe listOf(0, 1)
        // Whichever way they are listed, and above the selection too
        reached(line(20), line(60), line(110)) shouldBe listOf(0, 1, 2)
    }

    @Test
    fun `pieces of a row, but not what stands beside further down`() {
        reached(line(185, left = 0), line(185, left = 140)) shouldBe listOf(0, 1)
        reached(line(185, left = 0), line(230, left = 140)) shouldBe listOf(0)
        // Columns of letters, side by side
        val columns = listOf(TextBox(50, 150, 70, 260), TextBox(80, 210, 100, 320), TextBox(200, 210, 220, 320))
        reached(*columns.toTypedArray()) shouldBe listOf(0, 1)
    }

    @Test
    fun `a place without a line is reached like one`() {
        val reach = SelectionReach(selection, listOf(line(190), line(400)))
        reach.reaches(line(120)) shouldBe true
        reach.reaches(line(235)) shouldBe true
        reach.reaches(line(300)) shouldBe false
        // Next to a line that is not read itself
        reach.reaches(line(425)) shouldBe false
    }

    @Test
    fun `without a selection all is`() {
        val reach = SelectionReach(selection = null, listOf(line(0), line(5000)))
        (0 in reach && 1 in reach) shouldBe true
        SelectionReach(selection = null, emptyList()).reaches(line(900)) shouldBe true
    }
}
