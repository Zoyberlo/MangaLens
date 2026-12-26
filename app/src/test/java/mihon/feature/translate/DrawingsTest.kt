package mihon.feature.translate

import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import org.junit.jupiter.api.Test

/** A bubble from (50, 30) to (350, 170) with six letters 20 pixels tall from (100, 90), and what else is drawn in it. */
class DrawingsTest {

    private val bubble = listOf(50, 30, 350, 30, 350, 170, 50, 170)
    private val letters = DrawnText.letters(100, 90, 6)
    private val line = TextBox(100, 90, 192, 110)

    private fun drawings(
        vararg drawn: TextBox,
        lines: List<TextBox> = listOf(line),
        level: Int = 0,
        page: Luma = DrawnText.page(letters + drawn, level = level),
    ) = Drawings.of(page, bubble, lines, lines.take(1), lettering = 20)

    @Test
    fun `a head beside the text stays, the letters do not`() {
        val head = TextBox(280, 50, 310, 90)
        val kept = drawings(head).shouldNotBeNull()
        kept.at(281, 60).shouldBeTrue()
        kept.at(101, 95).shouldBeFalse()
        // Its own ink and a pixel round it, not the ground inside
        kept.at(279, 60).shouldBeTrue()
        kept.at(290, 60).shouldBeFalse()
    }

    @Test
    fun `text alone leaves nothing, nor does a letter its line's box cut off`() {
        drawings().shouldBeNull()
        drawings(lines = listOf(TextBox(100, 90, 176, 110))).shouldBeNull()
    }

    @Test
    fun `a speck and a pale stain are not drawings`() {
        drawings(TextBox(280, 50, 288, 58)).shouldBeNull()
        val stain = TextBox(280, 50, 310, 90)
        drawings(stain, level = 200).shouldBeNull()
    }

    @Test
    fun `a row of dots somebody is silent in stays`() {
        fun dots(count: Int) = Array(count) { TextBox(300, 50 + 12 * it, 305, 55 + 12 * it) }
        drawings(*dots(6)).shouldNotBeNull().at(302, 52).shouldBeTrue()
        // Fewer are specks, and more on all sides a screen
        drawings(*dots(3)).shouldBeNull()
        val screen = (0 until 10).flatMap { x -> (0 until 8).map { y -> x to y } }
            .map { (x, y) -> TextBox(210 + 12 * x, 40 + 12 * y, 215 + 12 * x, 45 + 12 * y) }
        drawings(*screen.toTypedArray()).shouldBeNull()
        // Some run together, and right over a line; at its height they are its own
        fun row(top: Int) = arrayOf(110, 118, 126, 150, 158).map { TextBox(it, top, it + 5, top + 5) } +
            TextBox(134, top, 147, top + 5)
        drawings(*row(82).toTypedArray()).shouldNotBeNull().at(152, 84).shouldBeTrue()
        drawings(*Array(6) { TextBox(196 + 8 * it, 104, 201 + 8 * it, 109) }).shouldBeNull()
    }

    @Test
    fun `where a line runs over a drawing all is painted, but not further beside it`() {
        // From above the line to below it, at its end
        val doodle = TextBox(194, 40, 260, 160)
        val kept = drawings(doodle).shouldNotBeNull()
        kept.at(195, 60).shouldBeTrue()
        kept.at(195, 100).shouldBeFalse()
        drawings(TextBox(203, 40, 260, 160)).shouldNotBeNull().at(204, 100).shouldBeTrue()
    }

    @Test
    fun `white on black as well`() {
        val head = TextBox(280, 50, 310, 90)
        drawings(page = DrawnText.page(letters + head, ground = 10, level = 250)).shouldNotBeNull()
            .at(281, 60).shouldBeTrue()
    }
}
