package mihon.feature.translate

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** On drawn pages: a round bubble of radius 80 round two lines, its outline broken in ways a flood fill leaks through. */
class BubbleSearchTest {

    private val lines = listOf(TextBox(170, 178, 230, 196), TextBox(165, 202, 235, 220))

    /** The bubble's middle is at (200, 200); [outline] says where its three pixels of ink are drawn, by angle. */
    private fun page(ground: Int = 255, outline: (degrees: Double) -> Boolean): Luma {
        val values = ByteArray(400 * 400) { index ->
            val x = index % 400
            val y = index / 400
            val away = hypot(x - 200.0, y - 200.0)
            val angle = (atan2(y - 200.0, x - 200.0) * 180 / PI + 360) % 360
            val letter = lines.any { x in it.left until it.right && y in it.top until it.bottom && (x / 3) % 2 == 0 }
            val level = when {
                letter || (away in 80.0..83.0 && outline(angle)) -> 0
                away < 80 -> ground
                else -> 255
            }
            level.toByte()
        }
        return Luma(0, 0, 400, 400, values)
    }

    private fun search(luma: Luma) = BubbleSearch.find(luma, lines, listOf(0, 1), listOf(listOf(0, 1)))

    @Test
    fun `closes a gap in the outline`() {
        val open = page { it !in 40.0..46.0 }
        // The flood fill runs out of it
        val found = search(open)
        found shouldHaveSize 1
        found[0].lines shouldBe listOf(0, 1)
        found[0].shape.second shouldBe true
        val box = found[0].shape.box
        (box.left in 118..128 && box.right in 272..282) shouldBe true
        BubbleDetector.detect(open, lines).bubbleOf shouldBe listOf(0, 0)
        // Not searched for lines nobody asks about
        BubbleDetector.detect(open, lines) { false }.bubbleOf shouldBe listOf(null, null)
    }

    @Test
    fun `finds a dashed outline`() {
        search(page { it % 12 < 8 }) shouldHaveSize 1
    }

    @Test
    fun `a caption let into a picture is no bubble of the picture's size`() {
        // Within its box 243, round it 221: a step the search takes for one ground
        fun caption(further: Int) = page(ground = 243) { it !in 40.0..46.0 }.let { drawn ->
            val levels = ByteArray(400 * 400) { index ->
                val level = drawn.atIndex(index)
                val isIn = index % 400 in 155..245 && index / 400 in 168..230
                (if (level == 243 && !isIn) further else level).toByte()
            }
            Luma(0, 0, 400, 400, levels)
        }
        search(caption(further = 221)).shouldBeEmpty()
        search(caption(further = 235)) shouldHaveSize 1
    }

    @Test
    fun `text on an open page has none`() {
        search(page { false }).shouldBeEmpty()
        // Nor beside a mere arc
        search(page { it < 120 }).shouldBeEmpty()
    }

    @Test
    fun `junk read over the text does not make a leaky shape a bubble`() {
        // White with three corners bitten off, and 20 pixels of its outline missing: a ball that closes the gap
        // is large for the rows, but not for a line three times their size found across them
        fun inside(x: Int, y: Int) = x in 120 until 280 && y in 120 until 280 &&
            !(x >= 230 && y < 170) && !(y >= 230 && (x < 170 || x >= 230))
        val rows = List(4) { TextBox(170, 173 + it * 14, 230, 183 + it * 14) }
        val values = ByteArray(400 * 400) { index ->
            val x = index % 400
            val y = index / 400
            val letter = rows.any { x in it.left until it.right && y in it.top until it.bottom && (x / 3) % 2 == 0 }
            val isGap = x < 120 && y in 140 until 160
            // Three pixels round the white
            val isWall = !inside(x, y) &&
                listOf(-3, 0, 3).any { dy -> listOf(-3, 0, 3).any { dx -> inside(x + dx, y + dy) } }
            (if (letter || (isWall && !isGap)) 0 else 255).toByte()
        }
        val page = Luma(0, 0, 400, 400, values)
        val junk = rows + TextBox(185, 172, 215, 226)
        BubbleSearch.find(page, junk, listOf(4, 0, 1, 2, 3), listOf(listOf(0, 1, 2, 3))).shouldBeEmpty()
    }

    @Test
    fun `never takes a part of a block`() {
        val below = lines + listOf(TextBox(165, 300, 235, 318))
        BubbleSearch.find(page { it !in 40.0..46.0 }, below, listOf(0, 1, 2), listOf(listOf(0, 1, 2))).shouldBeEmpty()
    }

    @Test
    fun `searches running at once do not disturb each other`() {
        // Captions in white crosses on black: too ragged for a bubble, which the lines after each are told
        val across = 10
        val cell = 90
        val captions = List(across * across) { index ->
            val x = index % across * cell + cell / 2
            val y = index / across * cell + cell / 2
            TextBox(x - 12, y - 5, x + 12, y + 5)
        }
        val side = across * cell
        val values = ByteArray(side * side) { index ->
            val x = abs(index % side % cell - cell / 2)
            val y = abs(index / side % cell - cell / 2)
            val isLetter = x < 12 && y < 5 && (x / 3) % 2 == 0
            (if (min(x, y) < 14 && max(x, y) < 42 && !isLetter) 255 else 0).toByte()
        }
        val luma = Luma(0, 0, side, side, values)
        // A matter of timing, so more than once
        repeat(20) {
            BubbleSearch.find(luma, captions, captions.indices.toList(), captions.map { emptyList() }).shouldBeEmpty()
        }
    }
}
