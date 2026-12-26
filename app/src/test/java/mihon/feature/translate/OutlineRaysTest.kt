package mihon.feature.translate

import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

/** On drawn pages of 400 by 400: two lines of text in the middle of an oval, 120 pixels to each side and 90 up and down. */
class OutlineRaysTest {

    private val lines = listOf(TextBox(160, 178, 240, 196), TextBox(150, 202, 250, 220))

    /** [levelOf] is what is drawn at a place, by how far out it is (1 is on the oval) and at which angle. */
    private fun page(levelOf: (x: Int, y: Int, out: Double, angle: Double) -> Int) = Luma(
        0,
        0,
        400,
        400,
        ByteArray(400 * 400) { index ->
            val (x, y) = index % 400 to index / 400
            val letter = lines.any { x in it.left until it.right && y in it.top until it.bottom && (x / 3) % 2 == 0 }
            val out = hypot((x - 200) / 120.0, (y - 200) / 90.0)
            val angle = (atan2(y - 200.0, x - 200.0) * 180 / PI + 360) % 360
            (if (letter) 0 else levelOf(x, y, out, angle)).toByte()
        },
    )

    private fun find(luma: Luma, text: List<TextBox> = lines) =
        OutlineRays.find(luma, text, text.indices.toList(), emptyList())?.shape

    private fun isBubble(shape: BubbleShape?) {
        val box = shape.shouldNotBeNull().box
        withClue("$box") {
            (box.left in 78..88 && box.right in 312..322) shouldBe true
            (box.top in 108..118 && box.bottom in 282..292) shouldBe true
        }
        shape.second shouldBe true
    }

    /** Behind it a white panel ends and a dark one begins, and both show through. */
    private val seeThrough = page { x, _, out, _ ->
        when {
            out in 0.98..1.01 -> 40
            out < 1 -> if (x < 230) 255 else 150
            else -> if (x < 230) 255 else 90
        }
    }

    @Test
    fun `finds the outline where the ground changes inside it`() {
        isBubble(find(seeThrough))
        // Neither the flood fill nor the second search does
        BubbleSearch.find(seeThrough, lines, listOf(0, 1), listOf(listOf(0, 1))) shouldBe emptyList()
        val ink = BubbleDetector.detect(seeThrough, lines)
        ink.bubbleOf shouldBe listOf(0, 0)
        isBubble(ink.bubbles.single())
        // Not looked for where nobody asks
        BubbleDetector.detect(seeThrough, lines) { false }.bubbleOf shouldBe listOf(null, null)
    }

    @Test
    fun `a line that was taken for another text is in the bubble as well`() {
        for (alone in lines.indices) {
            val found = OutlineRays.find(
                seeThrough,
                lines,
                listOf(alone),
                listOf(listOf(0), listOf(1)),
            ).shouldNotBeNull()
            found.lines shouldBe listOf(0, 1)
            isBubble(found.shape)
        }
    }

    @Test
    fun `a note across the outline is not`() {
        val note = TextBox(260, 240, 360, 258)
        val found = OutlineRays.find(seeThrough, lines + note, listOf(0, 1), listOf(listOf(0, 1), listOf(2)))
        found.shouldNotBeNull().lines shouldBe listOf(0, 1)
    }

    @Test
    fun `where the ground round the text is light and dark nothing could be read`() {
        fun halves(left: Int, right: Int) = page { x, _, out, _ ->
            if (out in 0.98..1.01) {
                0
            } else if (x < 200) {
                left
            } else {
                right
            }
        }
        isBubble(find(halves(255, 170)))
        find(halves(255, 90)).shouldBeNull()
        // White on dark can be, whatever shows through
        isBubble(find(halves(60, 110)))
    }

    @Test
    fun `an edge from light to dark will do for a line`() {
        isBubble(find(page { x, _, out, _ -> if (out < 1) (if (x < 230) 220 else 160) else 30 }))
    }

    @Test
    fun `small gaps don't matter, large ones do`() {
        fun open(from: Double, to: Double) = page { _, _, out, angle ->
            if (out in 0.98..1.01 && angle !in from..to) 40 else 230
        }
        isBubble(find(open(35.0, 55.0)))
        find(open(30.0, 120.0)).shouldBeNull()
    }

    @Test
    fun `a bubble the page cuts off is one`() {
        val shape = find(page { _, _, out, _ -> if (out in 0.98..1.01) 40 else 230 }.cutAt(260))
        shape.shouldNotBeNull().box.bottom shouldBe 259
    }

    @Test
    fun `a panel is no bubble, nor is a pattern`() {
        fun isFrame(x: Int, y: Int) = abs(x - 200) in 118..121 || abs(y - 200) in 88..91
        find(page { x, y, _, _ -> if (isFrame(x, y)) 40 else 230 }).shouldBeNull()
        find(page { x, y, _, _ -> if ((x + y) % 14 < 3) 40 else 230 }).shouldBeNull()
        find(page { _, _, _, _ -> 230 }).shouldBeNull()
    }

    @Test
    fun `text beside the middle is not in it`() {
        val aside = lines.map { it.copy(left = it.left + 40, right = it.right + 40) }
        find(page { _, _, out, _ -> if (out in 0.98..1.01) 40 else 230 }, aside).shouldBeNull()
    }

    private fun Luma.cutAt(bottom: Int) = Luma(0, 0, width, bottom, ByteArray(width * bottom) { atIndex(it).toByte() })
}
