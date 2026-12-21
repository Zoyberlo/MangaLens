package mihon.feature.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode

/**
 * A translation box must never cut a word mid-letter while the screen has room
 * for it: "назива / ється", "елегантн / о" and "обережн / і!!" on one page.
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
    inner class Width {

        @Test
        fun `a box its widest word fits stays as it is`() {
            OverlayTextFit.widthForWidestPiece(100f, 80f, 3f, 1000f) shouldBe 100f
        }

        @Test
        fun `a box too narrow widens to the word, its padding and a pixel of slack`() {
            OverlayTextFit.widthForWidestPiece(60f, 80.2f, 3f, 1000f) shouldBe 88f
        }

        @Test
        fun `widening stops at the screen`() {
            OverlayTextFit.widthForWidestPiece(60f, 500f, 3f, 300f) shouldBe 300f
        }

        @Test
        fun `a box wider than the screen is never narrowed`() {
            OverlayTextFit.widthForWidestPiece(400f, 500f, 3f, 300f) shouldBe 400f
        }
    }

    @Nested
    inner class Placement {

        @Test
        fun `a widened box stays centred on its bubble`() {
            OverlayTextFit.keptOnScreen(500f, 100f, 1000f, 4f) shouldBe 450f
        }

        @Test
        fun `near an edge it moves back on screen`() {
            OverlayTextFit.keptOnScreen(20f, 100f, 1000f, 4f) shouldBe 4f
            OverlayTextFit.keptOnScreen(980f, 100f, 1000f, 4f) shouldBe 896f
        }

        @Test
        fun `wider than the screen, it keeps its right edge on screen`() {
            OverlayTextFit.keptOnScreen(500f, 1200f, 1000f, 4f) shouldBe -204f
        }

        @Test
        fun `a grown box near the bottom of its strip page moves up onto it`() {
            // DEF-17: the page spans 2000..3000 in the strip; a 300 tall box
            // centred at 2950 would reach 3100, under the next page
            OverlayTextFit.keptWithin(2950f, 300f, 2000f, 3000f, 4f) shouldBe 2696f
        }

        @Test
        fun `near the top of its page it moves down`() {
            OverlayTextFit.keptWithin(2050f, 300f, 2000f, 3000f, 4f) shouldBe 2004f
        }

        @Test
        fun `inside its page it stays centred`() {
            OverlayTextFit.keptWithin(2500f, 300f, 2000f, 3000f, 4f) shouldBe 2350f
        }
    }
}
