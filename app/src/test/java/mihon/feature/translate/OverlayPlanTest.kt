package mihon.feature.translate

import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode

/** No translation may hide another: which block is drawn over which, and what that leaves the text. */
@Execution(ExecutionMode.CONCURRENT)
class OverlayPlanTest {

    // 200 × 200, from (100, 100)
    private val bubble = BlockPlace(TextBox(130, 150, 270, 250), 0, listOf(100, 100, 300, 100, 300, 300, 100, 300))

    private fun box(left: Int, top: Int, right: Int, bottom: Int) = BlockPlace(TextBox(left, top, right, bottom), 4)

    /** Whether the block at [index] may write at ([x], [y]) of the page. */
    private fun OverlayPlan.mayWrite(index: Int, x: Float, y: Float): Boolean {
        val (inX, inY) = blocks[index].frame.toFrame(x, y)
        return blocks[index].area.isFree(inX, inY)
    }

    @Test
    fun `a box with a tenth of its text in a bubble is cut out of it and drawn over it`() {
        // "JUST..." across the tail of a bubble (Kaze, page 8): 20 of its 100 pixels are inside
        val plan = OverlayPlan.of(listOf(bubble, box(20, 280, 120, 295)), scale = 1f)
        plan.order shouldBe listOf(0, 1)
        plan.blocks[1].cutBy.shouldBeEmpty()
        plan.mayWrite(1, 115f, 290f).shouldBeTrue()
        // The bubble's text keeps out of the box and its margin
        plan.mayWrite(0, 110f, 290f).shouldBeFalse()
        plan.mayWrite(0, 122f, 278f).shouldBeFalse()
        plan.mayWrite(0, 130f, 290f).shouldBeTrue()
        plan.mayWrite(0, 110f, 270f).shouldBeTrue()
    }

    @Test
    fun `a box that barely reaches into a bubble stays under it`() {
        // 6 of 100 pixels
        val plan = OverlayPlan.of(listOf(bubble, box(6, 200, 106, 220)), scale = 1f)
        plan.order shouldBe listOf(1, 0)
        plan.blocks[0].cutBy.shouldBeEmpty()
        plan.mayWrite(0, 103f, 210f).shouldBeTrue()
        // Nor does its text go under the bubble or its drawn outline
        plan.mayWrite(1, 101f, 210f).shouldBeFalse()
        plan.mayWrite(1, 96f, 210f).shouldBeFalse()
        plan.mayWrite(1, 90f, 210f).shouldBeTrue()
    }

    @Test
    fun `of two boxes the smaller is on top and the larger writes beside it`() {
        val plan = OverlayPlan.of(listOf(box(0, 0, 40, 20), box(30, 0, 200, 100)), scale = 1f)
        plan.order shouldBe listOf(1, 0)
        plan.mayWrite(1, 35f, 10f).shouldBeFalse()
        plan.mayWrite(1, 35f, 50f).shouldBeTrue()
        plan.mayWrite(0, 35f, 10f).shouldBeTrue()
    }

    @Test
    fun `halves of one bubble do not cut each other`() {
        val left = BlockPlace(TextBox(10, 10, 80, 80), 0, listOf(0, 0, 100, 0, 100, 100, 0, 100))
        val right = BlockPlace(TextBox(110, 10, 180, 80), 0, listOf(100, 0, 200, 0, 200, 100, 100, 100))
        OverlayPlan.of(listOf(left, right), scale = 1f).blocks.flatMap { it.cutBy }.shouldBeEmpty()
    }

    @Test
    fun `a button's shape inside a window's is cut out of it, whichever comes first`() {
        val button = BlockPlace(TextBox(190, 190, 210, 200), 0, listOf(180, 180, 220, 180, 220, 210, 180, 210))
        for (places in listOf(listOf(button, bubble), listOf(bubble, button))) {
            val plan = OverlayPlan.of(places, scale = 1f)
            val window = places.indexOf(bubble)
            plan.order shouldBe listOf(window, 1 - window)
            // Its drawn outline too
            plan.mayWrite(window, 175f, 195f).shouldBeFalse()
            plan.mayWrite(window, 170f, 195f).shouldBeTrue()
            plan.mayWrite(1 - window, 200f, 195f).shouldBeTrue()
        }
    }

    @Test
    fun `a turned box lies along its text`() {
        val turned = TurnedBox(100f, 100f, width = 80f, height = 20f, angle = 90f, ends = 8f, sides = 4f)
        val frame = OverlayPlan.of(
            listOf(BlockPlace(TextBox(90, 60, 110, 140), 4, turned = turned)),
            2f,
        ).blocks[0].frame
        frame.width shouldBe 192f
        frame.height shouldBe 56f
        // Read downwards: the text starts at the top
        val (x, y) = frame.toPage(0f, frame.height / 2)
        x shouldBe (200f plusOrMinus 0.01f)
        y shouldBe (104f plusOrMinus 0.01f)
        val (backX, backY) = frame.toFrame(x, y)
        backX shouldBe (0f plusOrMinus 0.01f)
        backY shouldBe (28f plusOrMinus 0.01f)
        // The close button stays at the top right of what is seen
        val (right, top) = frame.cornerAt(1)
        right shouldBe (228f plusOrMinus 0.01f)
        top shouldBe (104f plusOrMinus 0.01f)
    }

    @Test
    fun `a turned box keeps out of a bubble beside it`() {
        val turned = TurnedBox(90f, 200f, width = 100f, height = 20f, angle = -90f, ends = 4f, sides = 4f)
        val plan = OverlayPlan.of(listOf(bubble, BlockPlace(TextBox(80, 150, 100, 250), 4, turned = turned)), 1f)
        plan.order shouldBe listOf(1, 0)
        plan.mayWrite(1, 97f, 200f).shouldBeFalse()
        plan.mayWrite(1, 85f, 200f).shouldBeTrue()
    }
}
