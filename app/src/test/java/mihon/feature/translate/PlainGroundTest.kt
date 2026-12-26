package mihon.feature.translate

import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Six letters 20 pixels tall from (150, 90) on a page of 400 by 200, and what they stand on. */
class PlainGroundTest {

    private val line = TextBox(150, 90, 242, 110)
    private val letters = DrawnText.letters(150, 90, 6)
    private val block = PlainGrounds.Block(TextBox(146, 86, 246, 114), listOf(0), lettering = 20)

    /** [under] is what is there besides the letters. */
    private fun page(ink: List<TextBox> = letters, under: (x: Int, y: Int) -> Int = { _, _ -> WHITE }): Pixels {
        val drawn = DrawnText.page(ink)
        return Pixels(
            IntArray(400 * 200) { if (drawn.atIndex(it) == 0) BLACK else under(it % 400, it / 400) },
            400,
            200,
        )
    }

    private fun grounds(
        page: Pixels,
        blocks: List<PlainGrounds.Block> = listOf(block),
        lines: List<TextBox?> = listOf(line),
        shapes: List<List<Int>> = emptyList(),
    ) = PlainGrounds.of(blocks, lines, shapes, TextBox(0, 0, 400, 200), read = page::crop)

    @Test
    fun `letters on one colour are painted out in it`() {
        val pink = 0xFFFADCE6.toInt()
        val ground = grounds(page { _, _ -> pink }).single().shouldNotBeNull()
        ground.colour shouldBe pink
        ground.isDark.shouldBeFalse()
        letters.forEach { ground.letters.at(it.left + 1, it.top + 5).shouldBeTrue() }
        ground.letters.at(140, 100).shouldBeFalse()
        // The text may stand where the letters did, and beside them
        ground.free.at(151, 95).shouldBeTrue()
        ground.free.at(120, 100).shouldBeTrue()
    }

    @Test
    fun `white letters on black get white text`() {
        val negative = page().pixels.map { if (it == BLACK) WHITE else BLACK }.toIntArray()
        grounds(Pixels(negative, 400, 200)).single().shouldNotBeNull().isDark.shouldBeTrue()
    }

    @Test
    fun `not plain when only a rim round the letters is`() {
        // Dots every four pixels, further than five from the letters
        val rim = TextBox(145, 85, 247, 115)
        val tone = page { x, y ->
            val isRim = x in rim.left until rim.right && y in rim.top until rim.bottom
            if (!isRim && x % 4 < 2 && y % 4 < 3) GREY else WHITE
        }
        grounds(tone).single().shouldBeNull()
    }

    @Test
    fun `a rim nearly of the ground's colour is told`() {
        val rim = TextBox(146, 86, 246, 114)
        fun on(grey: Int) = grounds(
            page { x, y ->
                val isRim = x in rim.left until rim.right && y in rim.top until rim.bottom
                if (isRim) WHITE else 0xFF shl 24 or (grey * 0x010101)
            },
        ).single()
        on(grey = 232).shouldNotBeNull().isRimmed.shouldBeTrue()
        // A shade nobody sees is none
        on(grey = 250).shouldNotBeNull().isRimmed.shouldBeFalse()
    }

    @Test
    fun `not plain with lines drawn across the letters' room`() {
        val hatched = page { x, _ -> if (x % 16 == 14) GREY else WHITE }
        grounds(hatched).single().shouldBeNull()
    }

    @Test
    fun `a drawing near the letters stays, and the text keeps off it`() {
        val ground = grounds(page(letters + TextBox(200, 125, 240, 165))).single().shouldNotBeNull()
        ground.letters.at(201, 130).shouldBeFalse()
        ground.free.at(201, 130).shouldBeFalse()
        ground.free.at(180, 130).shouldBeTrue()
    }

    @Test
    fun `the text keeps off a line one pixel thin, but not off a speck of the scan`() {
        val thin = TextBox(180, 126, 230, 127)
        val speck = TextBox(160, 126, 162, 128)
        val ground = grounds(page(letters + thin + speck)).single().shouldNotBeNull()
        ground.free.at(200, 126).shouldBeFalse()
        ground.free.at(160, 126).shouldBeTrue()
    }

    @Test
    fun `the dots at a line's ends go with it, a lone speck does not`() {
        fun dot(x: Int, y: Int = 107) = TextBox(x, y, x + 3, y + 3)
        val after = listOf(dot(250), dot(258), dot(266))
        val ground = grounds(page(letters + after + dot(136))).single().shouldNotBeNull()
        after.forEach { ground.letters.at(it.left + 1, it.top + 1).shouldBeTrue() }
        ground.letters.at(137, 108).shouldBeFalse()
        // Two run together
        grounds(page(letters + TextBox(250, 106, 258, 110))).single().shouldNotBeNull()
            .letters.at(256, 107).shouldBeTrue()
        // Nor what stands over the line's foot
        val over = listOf(dot(250, 92), dot(258, 92))
        grounds(page(letters + over)).single().shouldNotBeNull().letters.at(251, 93).shouldBeFalse()
    }

    @Test
    fun `of a leaning line only what lies along it is lettering`() {
        // 200 long and 20 tall, 20 degrees down to the right; its box holds the picture over it too
        val (along, down) = cos(PI / 9) to sin(PI / 9)
        fun at(u: Int, v: Int) = listOf((100 + u * along - v * down).toFloat(), (60 + u * down + v * along).toFloat())
        val corners = at(0, 0) + at(200, 0) + at(200, 20) + at(0, 20)
        val picture = TextBox(240, 64, 280, 90)
        val page = page(ink = emptyList()) { x, y ->
            val u = (x - 100) * along + (y - 60) * down
            val v = (y - 60) * along - (x - 100) * down
            val isLetter = u in 0.0..200.0 && v in 0.0..20.0 && (u % 16 < 3 || u % 16 in 9.0..12.0)
            if (isLetter ||
                (x in picture.left until picture.right && y in picture.top until picture.bottom)
            ) {
                BLACK
            } else {
                WHITE
            }
        }
        val box = TextBox(93, 60, 288, 147)
        val leaning = PlainGrounds.Block(box, listOf(0), lettering = 20, leaning = listOf(corners))
        val ground = grounds(page, listOf(leaning), listOf(box)).single().shouldNotBeNull()
        ground.letters.at(260, 75).shouldBeFalse()
        ground.free.at(260, 75).shouldBeFalse()
        at(97, 10).let { (x, y) -> ground.letters.at(x.toInt(), y.toInt()).shouldBeTrue() }
    }

    @Test
    fun `the text keeps off other lines and bubbles, but not off what is no text`() {
        val other = TextBox(150, 130, 242, 150)
        val bubble = listOf(260, 0, 399, 0, 399, 199, 260, 199)
        val ground = grounds(page(), lines = listOf(line, other), shapes = listOf(bubble)).single().shouldNotBeNull()
        ground.free.at(200, 125).shouldBeFalse()
        ground.free.at(200, 119).shouldBeTrue()
        ground.free.at(258, 100).shouldBeFalse()
        ground.free.at(252, 100).shouldBeTrue()
        grounds(page(), lines = listOf(line, null)).single().shouldNotBeNull().free.at(200, 125).shouldBeTrue()
    }

    @Test
    fun `two blocks share the ground between them`() {
        val second = TextBox(150, 150, 242, 170)
        val blocks = listOf(block, PlainGrounds.Block(TextBox(146, 146, 246, 174), listOf(1), lettering = 20))
        val (upper, lower) = grounds(
            page(letters + DrawnText.letters(150, 150, 6)),
            blocks,
            lines = listOf(line, second),
        )
        // The middle is at 129.5
        upper.shouldNotBeNull().free.at(200, 120).shouldBeTrue()
        upper.free.at(110, 131).shouldBeFalse()
        lower.shouldNotBeNull().free.at(200, 140).shouldBeTrue()
        lower.free.at(110, 128).shouldBeFalse()
    }

    private companion object {
        const val WHITE = -1
        const val BLACK = 0xFF shl 24
        const val GREY = 0xFF808080.toInt()
    }
}
