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
}
