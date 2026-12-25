package mihon.feature.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/** A line 20 pixels tall from (100, 100) to (200, 120), and pieces of ink beside it. */
class EndLettersTest {

    private val line = TextBox(100, 100, 200, 120)

    /** [pieces] filled by a third, as letters are. */
    private fun atEnds(vararg pieces: TextBox, lines: List<TextBox> = listOf(line), filled: Double = 0.35) =
        EndLetters.of(
            pieces.toList(),
            IntArray(pieces.size) {
                (pieces[it].width * pieces[it].height * filled).toInt()
            },
            lines,
        )
            .map { pieces[it] }

    @Test
    fun `a letter before the line or after it is the line's, and one next to that`() {
        val a = TextBox(76, 101, 90, 119)
        val s = TextBox(204, 101, 216, 119)
        val more = TextBox(220, 101, 232, 119)
        atEnds(a, s, more) shouldBe listOf(a, s, more)
    }

    @Test
    fun `not one too far, too high or too large, nor a thin stroke`() {
        atEnds(TextBox(60, 101, 74, 119)) shouldBe emptyList()
        atEnds(TextBox(76, 88, 90, 106)) shouldBe emptyList()
        atEnds(TextBox(60, 90, 98, 120)) shouldBe emptyList()
        atEnds(TextBox(76, 101, 96, 119), filled = 0.1) shouldBe emptyList()
    }

    @Test
    fun `nor among other strokes, or past a bubble's outline`() {
        val a = TextBox(76, 101, 90, 119)
        atEnds(a, TextBox(78, 90, 92, 100)) shouldBe emptyList()
        atEnds(a, TextBox(93, 60, 96, 160)) shouldBe emptyList()
        // The letters of the line over it are no strokes
        atEnds(a, TextBox(78, 90, 92, 100), lines = listOf(line, TextBox(70, 80, 200, 100))) shouldBe listOf(a)
    }
}
