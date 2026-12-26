package mihon.feature.translate

import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * [BubbleDetector] on drawn pages: ovals with an outline and striped "text"
 * (letters with gaps, as lettering has), so each case is known exactly. The
 * same detector on the real pages: `BubblePagesTest`.
 */
class BubbleDetectorTest {

    private val white = 255
    private val black = 0
    private val grey = 128

    private class Oval(val cx: Int, val cy: Int, val a: Int, val b: Int) {
        fun inside(x: Int, y: Int, grow: Int = 0): Boolean {
            val dx = (x - cx).toDouble() / (a + grow)
            val dy = (y - cy).toDouble() / (b + grow)
            return dx * dx + dy * dy <= 1.0
        }
    }

    /** A page [background] coloured, with [ovals] white inside a 3-pixel black outline, and [text] striped. */
    private fun page(
        width: Int = 300,
        height: Int = 260,
        background: Int = grey,
        ovals: List<Oval> = emptyList(),
        text: List<TextBox> = emptyList(),
        extra: (x: Int, y: Int) -> Int? = { _, _ -> null },
    ): Luma {
        val values = ByteArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val level = extra(x, y) ?: when {
                    text.any { x in it.left until it.right && y in it.top until it.bottom && (x / 3) % 2 == 0 } -> black
                    ovals.any { it.inside(x, y) } -> white
                    ovals.any { it.inside(x, y, 3) } -> black
                    else -> background
                }
                values[y * width + x] = level.toByte()
            }
        }
        return Luma(0, 0, width, height, values)
    }

    @Test
    fun `finds the oval around its lines and keeps its shape inside it`() {
        val oval = Oval(150, 130, 90, 60)
        val lines = listOf(TextBox(110, 112, 190, 124), TextBox(118, 131, 182, 143))
        val ink = BubbleDetector.detect(page(ovals = listOf(oval), text = lines), lines)
        ink.bubbleOf shouldBe listOf(0, 0)
        val bubble = ink.bubbles.single()
        bubble.outline.chunked(2).filterNot { (x, y) -> oval.inside(x, y) }.shouldBeEmpty()
        bubble.outline.size / 2 shouldBeLessThan 80
        // The inner rectangle stays in the oval, corners and all
        with(bubble.inner) {
            listOf(left to top, right - 1 to top, left to bottom - 1, right - 1 to bottom - 1)
                .filterNot { (x, y) -> oval.inside(x, y) }.shouldBeEmpty()
        }
    }

    @Test
    fun `letters that touch the outline are in the shape too`() {
        val oval = Oval(150, 130, 24, 60)
        val lines = listOf(TextBox(126, 110, 174, 127), TextBox(138, 133, 162, 145))
        // Letters grown together and into the outline on the left; the bubble goes on beside them on the right
        val grownIn = { x: Int, y: Int ->
            if (x in 120..162 && y in 110..126 && oval.inside(x, y, 3)) {
                if (y < 113 || y > 123 || x % 9 < 2) black else white
            } else {
                null
            }
        }
        val ink = BubbleDetector.detect(page(ovals = listOf(oval), text = lines.drop(1), extra = grownIn), lines)
        ink.bubbleOf shouldBe listOf(0, 0)
        val shape = Masks.ofPolygon(ink.bubbles.single().outline, 0, 0, 300, 260)
        (132..160).filterNot { x -> (112..124).all { y -> shape[y * 300 + x] } }.shouldBeEmpty()
    }

    @Test
    fun `text on an open page is in no bubble`() {
        val lines = listOf(TextBox(110, 112, 190, 124))
        val ink = BubbleDetector.detect(page(background = white, text = lines), lines)
        ink.bubbleOf shouldBe listOf(null)
        ink.bubbles.shouldBeEmpty()
    }

    @Test
    fun `light text on an even dark box is in a shape of its own, found by the second search`() {
        val lines = listOf(TextBox(110, 112, 190, 124))
        val box = TextBox(90, 100, 210, 140)
        val luma = page(background = white) { x, y ->
            when {
                x !in box.left until box.right || y !in box.top until box.bottom -> null
                x in 110 until 190 && y in 112 until 124 && (x / 3) % 2 == 0 -> white
                else -> black
            }
        }
        val ink = BubbleDetector.detect(luma, lines)
        ink.bubbleOf shouldBe listOf(0)
        ink.bubbles[0].second shouldBe true
        ink.bubbles[0].box.let {
            it.left >= box.left && it.right <= box.right && it.top >= box.top &&
                it.bottom <= box.bottom
        } shouldBe
            true
    }

    @Test
    fun `lines in two bubbles are in two`() {
        val ovals = listOf(Oval(70, 130, 55, 50), Oval(230, 130, 55, 50))
        val lines = listOf(TextBox(40, 124, 100, 136), TextBox(200, 124, 260, 136))
        val ink = BubbleDetector.detect(page(ovals = ovals, text = lines), lines)
        ink.bubbleOf shouldBe listOf(0, 1)
    }

    @Test
    fun `two bubbles drawn joined are cut at the neck`() {
        val ovals = listOf(Oval(90, 130, 60, 50), Oval(205, 130, 60, 50))
        val lines = listOf(TextBox(65, 124, 115, 136), TextBox(180, 124, 230, 136))
        val ink = BubbleDetector.detect(page(ovals = ovals, text = lines), lines)
        ink.bubbleOf shouldBe listOf(0, 1)
    }

    @Test
    fun `a sound lettered across an outline doesn't tie two bubbles to the panel, wherever its box ends`() {
        val ovals = listOf(Oval(120, 90, 70, 42), Oval(235, 115, 80, 45))
        val speech = listOf(TextBox(90, 84, 150, 96), TextBox(200, 109, 270, 121))
        for (top in 142..156 step 2) {
            val sound = TextBox(215, top, 260, 178)
            val luma = page(width = 420, height = 340, ovals = ovals, text = speech + sound) { x, y ->
                val isLetter = x in 215 until 260 && y in 150 until 176 && (x / 3) % 2 == 0
                val isIn = ovals.any { it.inside(x, y) }
                when {
                    speech.any { x in it.left until it.right && y in it.top until it.bottom } -> null
                    isLetter -> black
                    // Its rim breaks the outline
                    x in 210 until 265 && y in 146 until 180 -> white
                    isIn || ovals.any { it.inside(x, y, 3) } -> null
                    x in 20 until 400 && y in 110 until 320 -> white
                    else -> null
                }
            }
            val ink = BubbleDetector.detect(luma, speech + sound)
            withClue("from $top") {
                ink.bubbleOf[0].shouldNotBeNull()
                ink.bubbleOf[1].shouldNotBeNull()
                (ink.bubbleOf[0] == ink.bubbleOf[1]) shouldBe false
            }
        }
    }

    @Test
    fun `two paragraphs of one tall bubble stay one`() {
        val oval = Oval(150, 130, 60, 110)
        val lines = listOf(TextBox(120, 60, 180, 72), TextBox(120, 180, 180, 192))
        val ink = BubbleDetector.detect(page(ovals = listOf(oval), text = lines), lines)
        ink.bubbleOf shouldBe listOf(0, 0)
    }

    @Test
    fun `a line too dark around to fill from joins the bubble enclosing it`() {
        val oval = Oval(150, 130, 90, 70)
        // The middle line's ring falls on its neighbours' letters and a heavy underline
        val lines = listOf(TextBox(110, 105, 190, 117), TextBox(110, 119, 190, 131), TextBox(110, 133, 190, 145))
        val luma = page(ovals = listOf(oval), text = lines) { x, y ->
            if (y in 116..134 && (x == 107 || x == 108 || x == 192 || x == 193)) black else null
        }
        BubbleDetector.detect(luma, lines).bubbleOf shouldBe listOf(0, 0, 0)
    }

    @Test
    fun `a spiky bubble's shape stays inside its spikes`() {
        val center = 150 to 130

        // A star: radius 70 at the points, 45 between them
        fun inside(x: Int, y: Int, grow: Double = 0.0): Boolean {
            val dx = (x - center.first).toDouble()
            val dy = (y - center.second).toDouble()
            val angle = kotlin.math.atan2(dy, dx)
            val radius = 57.5 + 12.5 * kotlin.math.cos(angle * 9) + grow
            return dx * dx + dy * dy <= radius * radius
        }
        val lines = listOf(TextBox(125, 122, 175, 134))
        val luma = page(text = lines) { x, y ->
            when {
                lines.any { x in it.left until it.right && y in it.top until it.bottom && (x / 3) % 2 == 0 } -> black
                inside(x, y) -> white
                inside(x, y, 3.0) -> black
                else -> null
            }
        }
        val bubble = BubbleDetector.detect(luma, lines).bubbles.single()
        bubble.outline.chunked(2).filterNot { (x, y) -> inside(x, y) }.shouldBeEmpty()
    }

    @Test
    fun `text running across a slanted white stroke is in no bubble`() {
        // The white inside a sound effect's slanted letter, outlined like a
        // bubble: two lines cross it, taller than any upright rectangle in it
        fun axis(y: Int) = 80 + (y - 40) * 3 / 4
        val stroke = { x: Int, y: Int ->
            val off = kotlin.math.abs(x - axis(y))
            when {
                y in 40..200 && off <= 40 -> white
                y in 37..203 && off <= 43 -> black
                else -> null
            }
        }
        val lines = listOf(TextBox(110, 83, 170, 117), TextBox(110, 123, 170, 157))
        val notes = mutableListOf<String>()
        BubbleDetector.debug = { notes += it }
        val ink = try {
            BubbleDetector.detect(page(extra = stroke), lines)
        } finally {
            BubbleDetector.debug = null
        }
        ink.bubbleOf shouldBe listOf(null, null)
        // Turned down by this rule, not by another one
        notes.filter { "text overflows" in it }.shouldNotBeEmpty()
    }

    @Test
    fun `text overflow is measured across the rows`() {
        val horizontal = listOf(TextBox(0, 0, 100, 20), TextBox(0, 25, 100, 45))
        BubbleDetector.textOverflow(horizontal, TextBox(0, 0, 100, 45), TextBox(0, 0, 60, 50)) shouldBe 0.9
        val vertical = listOf(TextBox(0, 0, 20, 100), TextBox(25, 0, 45, 100))
        BubbleDetector.textOverflow(vertical, TextBox(0, 0, 45, 100), TextBox(0, 0, 30, 60)) shouldBe 1.5
    }

    @Test
    fun `a panel's background holding art is no bubble`() {
        // A white panel with the text in its corner and a figure in the middle
        val lines = listOf(TextBox(20, 20, 90, 32))
        val luma = page(text = lines) { x, y ->
            when {
                x < 5 || y < 5 || x >= 295 || y >= 255 -> grey
                x < 8 || y < 8 || x >= 292 || y >= 252 -> black
                lines.any { x in it.left until it.right && y in it.top until it.bottom && (x / 3) % 2 == 0 } -> black
                (x - 180) * (x - 180) + (y - 150) * (y - 150) < 50 * 50 -> if ((x + y) % 4 == 0) white else black
                else -> white
            }
        }
        BubbleDetector.detect(luma, lines).bubbleOf shouldBe listOf(null)
    }

    @Test
    fun `sees ink between two lines outside bubbles`() {
        val lines = listOf(TextBox(110, 100, 190, 112), TextBox(110, 122, 190, 134))
        val plain = page(background = white, text = lines)
        BubbleDetector.inkBetween(plain, lines[0], lines[1]) shouldBe false
        val ruled = page(background = white, text = lines) { _, y -> if (y == 117) black else null }
        BubbleDetector.inkBetween(ruled, lines[0], lines[1]) shouldBe true
        val detected = BubbleDetector.detect(ruled, lines)
        detected.bubbleOf shouldBe listOf(null, null)
        detected.hasInkBetween(1, 0) shouldBe true
    }

    @Test
    fun `measures nothing between lines too far apart to join`() {
        val lines = listOf(TextBox(110, 20, 190, 32), TextBox(110, 200, 190, 212))
        BubbleDetector.inkBetween(page(background = white, text = lines), lines[0], lines[1]) shouldBe null
    }

    @Test
    fun `reads a region placed anywhere in the image`() {
        val oval = Oval(150, 130, 90, 60)
        val lines = listOf(TextBox(110, 112, 190, 124))
        val local = page(ovals = listOf(oval), text = lines)
        // The same pixels, as the region (1000, 2000) of a larger image
        val values = ByteArray(local.width * local.height) { local.at(it % local.width, it / local.width).toByte() }
        val placed = Luma(1000, 2000, local.width, local.height, values)
        val ink = BubbleDetector.detect(
            placed,
            lines.map {
                TextBox(
                    it.left + 1000,
                    it.top + 2000,
                    it.right + 1000,
                    it.bottom + 2000,
                )
            },
        )
        ink.bubbleOf shouldBe listOf(0)
        val bubble = ink.bubbles.single().shouldNotBeNull()
        bubble.box.left shouldBe BubbleDetector.detect(local, lines).bubbles.single().box.left + 1000
    }

    @Test
    fun `converts ARGB to grey levels`() {
        Luma.of(0xFFFFFFFF.toInt()) shouldBe 255
        Luma.of(0xFF000000.toInt()) shouldBe 0
        Luma.of(0xFF808080.toInt()) shouldBe 128
    }

    @Test
    fun `a shape that lies in another is the same bubble found again`() {
        fun shape(left: Int, top: Int, right: Int, bottom: Int) =
            BubbleShape(listOf(left, top, right, top, right, bottom, left, bottom), TextBox(left, top, right, bottom))
        val known = shape(100, 100, 300, 200)
        BubbleDetector.liesIn(shape(100, 100, 300, 200), known) shouldBe true
        BubbleDetector.liesIn(shape(150, 120, 250, 180), known) shouldBe true
        // Round it, beside it, and only partly in it
        BubbleDetector.liesIn(shape(80, 80, 400, 300), known) shouldBe false
        BubbleDetector.liesIn(shape(320, 100, 420, 200), known) shouldBe false
        BubbleDetector.liesIn(shape(260, 100, 360, 200), known) shouldBe false
    }

    @Test
    fun `a line without a bubble between two of one is in it`() {
        val lines = listOf(TextBox(10, 0, 110, 20), TextBox(0, 24, 120, 44), TextBox(10, 48, 110, 68))
        fun bubbles(vararg bubbleOf: Int?, boxes: List<TextBox> = lines): List<Int?> {
            val found = arrayOf(*bubbleOf)
            BubbleDetector.withLinesBetween(boxes, found)
            return found.toList()
        }
        bubbles(0, null, 0) shouldBe listOf(0, 0, 0)
        // Between two bubbles, under the last line of one, far from the next, and much larger lettering
        bubbles(0, null, 1) shouldBe listOf(0, null, 1)
        bubbles(0, 0, null) shouldBe listOf(0, 0, null)
        bubbles(0, null, 0, boxes = lines.take(2) + TextBox(10, 90, 110, 110)) shouldBe listOf(0, null, 0)
        val large = listOf(TextBox(10, 0, 110, 20), TextBox(0, 24, 120, 60), TextBox(10, 64, 110, 84))
        bubbles(0, null, 0, boxes = large) shouldBe listOf(0, null, 0)
    }
}
