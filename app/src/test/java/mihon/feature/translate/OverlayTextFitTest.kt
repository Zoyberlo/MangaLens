package mihon.feature.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode

/**
 * A translation box must never cut a word mid-letter: "назива / ється",
 * "елегантн / о" and "обережн / і!!" on one page. The box keeps the text's
 * bounds, so the text shrinks until its widest word fits a line.
 */
@Execution(ExecutionMode.CONCURRENT)
class OverlayTextFitTest {

    @Nested
    inner class Pieces {

        @Test
        fun `words keep their punctuation and lose their spaces`() {
            OverlayTextFit.unbreakablePieces("Будь ласка, будьте обережні!!") shouldBe
                listOf("Будь", "ласка,", "будьте", "обережні!!")
        }

        @Test
        fun `a line break and repeated spaces separate words too`() {
            OverlayTextFit.unbreakablePieces("Це справді\nелегантно...  так") shouldBe
                listOf("Це", "справді", "елегантно...", "так")
        }

        @Test
        fun `a hyphenated word may break after its hyphen`() {
            OverlayTextFit.unbreakablePieces("темно-синій") shouldBe listOf("темно-", "синій")
        }

        @Test
        fun `ideographs break between characters, not as one word`() {
            OverlayTextFit.unbreakablePieces("日本語").size shouldBe 3
        }

        @Test
        fun `blank text has no pieces`() {
            OverlayTextFit.unbreakablePieces("") shouldBe emptyList()
            OverlayTextFit.unbreakablePieces("   ") shouldBe emptyList()
        }
    }

    @Nested
    inner class FitsLine {

        @Test
        fun `a word fits with a pixel to spare`() {
            OverlayTextFit.fitsLine(80f, 81) shouldBe true
            OverlayTextFit.fitsLine(79.2f, 81) shouldBe true
        }

        @Test
        fun `a word as wide as the line does not fit, so the text shrinks`() {
            OverlayTextFit.fitsLine(80.2f, 81) shouldBe false
            OverlayTextFit.fitsLine(81f, 81) shouldBe false
        }
    }

    @Nested
    inner class LineBreaks {

        @Test
        fun `a line may end after a word and its space, or after a hyphen`() {
            OverlayTextFit.lineBreaks("Ти зробив темно-синій") shouldBe setOf(3, 10, 16, 21)
        }
    }

    @Nested
    inner class AlignedSpan {

        @Test
        fun `a line with room to spare centres on the axis`() {
            OverlayTextFit.alignedSpan(0f..100f, textWidth = 40f, axis = 40f) shouldBe 0f..80f
        }

        @Test
        fun `a line that cannot reach the axis stops at the edge of its row`() {
            // Its middle can stand anywhere from 80 to 100
            OverlayTextFit.alignedSpan(60f..120f, textWidth = 40f, axis = 50f) shouldBe 60f..100f
        }

        @Test
        fun `a line as wide as its row stays where it is`() {
            OverlayTextFit.alignedSpan(10f..50f, textWidth = 40f, axis = 0f) shouldBe 10f..50f
        }
    }

    @Nested
    inner class FreeSpan {

        // The bubble beside a box 100 wide: it reaches 30 in from the left, down to y 40
        private val bubble = floatArrayOf(-50f, -20f, 30f, -20f, 30f, 40f, -50f, 40f)

        @Test
        fun `a row beside the bubble gives what it leaves`() {
            OverlayTextFit.freeSpan(0f..100f, listOf(bubble), 10f, 30f) shouldBe 30f..100f
        }

        @Test
        fun `a row touching the bubble's end keeps clear of it`() {
            OverlayTextFit.freeSpan(0f..100f, listOf(bubble), 30f, 60f) shouldBe 30f..100f
        }

        @Test
        fun `a row past the bubble is whole`() {
            OverlayTextFit.freeSpan(0f..100f, listOf(bubble), 50f, 70f) shouldBe 0f..100f
        }

        @Test
        fun `a bubble inside a row leaves its wider side, and one over it nothing`() {
            val inside = floatArrayOf(20f, 0f, 40f, 0f, 40f, 90f, 20f, 90f)
            OverlayTextFit.freeSpan(0f..100f, listOf(inside), 10f, 30f) shouldBe 40f..100f
            val over = floatArrayOf(-10f, 0f, 110f, 0f, 110f, 90f, -10f, 90f)
            OverlayTextFit.freeSpan(0f..100f, listOf(over), 10f, 30f) shouldBe null
        }
    }

    @Nested
    inner class BandSpan {

        // A diamond: 100 wide at its middle row (y = 50), a point at the top and bottom
        private val diamond = floatArrayOf(50f, 0f, 100f, 50f, 50f, 100f, 0f, 50f)

        @Test
        fun `a band through the middle of a diamond gets its narrower edge`() {
            val span = OverlayTextFit.bandSpan(diamond, 40f, 60f)!!
            span.start shouldBe 10f
            span.endInclusive shouldBe 90f
        }

        @Test
        fun `a band near the top is narrower than one through the middle`() {
            val top = OverlayTextFit.bandSpan(diamond, 10f, 30f)!!
            (top.endInclusive - top.start) shouldBe 20f
        }

        @Test
        fun `a band outside the shape has no span`() {
            OverlayTextFit.bandSpan(diamond, 110f, 120f) shouldBe null
        }

        @Test
        fun `an L shape gives the widest stretch its rows share`() {
            // Upright arm 0..40 wide from y 0 to 100, a foot 0..120 wide from y 60 to 100
            val l = floatArrayOf(0f, 0f, 40f, 0f, 40f, 60f, 120f, 60f, 120f, 100f, 0f, 100f)
            OverlayTextFit.bandSpan(l, 70f, 90f) shouldBe 0f..120f
            OverlayTextFit.bandSpan(l, 10f, 30f) shouldBe 0f..40f
            // A band across the corner gets only the arm
            OverlayTextFit.bandSpan(l, 50f, 70f) shouldBe 0f..40f
        }

        @Test
        fun `a band across a notch takes the wider side`() {
            // A U: two arms 0..30 and 70..110 joined by a base from y 60 to 100
            val u = floatArrayOf(0f, 0f, 30f, 0f, 30f, 60f, 70f, 60f, 70f, 0f, 110f, 0f, 110f, 100f, 0f, 100f)
            OverlayTextFit.bandSpan(u, 10f, 40f) shouldBe 70f..110f
        }
    }
}
