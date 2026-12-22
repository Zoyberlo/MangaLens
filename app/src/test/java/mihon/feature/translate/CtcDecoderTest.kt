package mihon.feature.translate

import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode
import kotlin.math.ln

@Execution(ExecutionMode.CONCURRENT)
class CtcDecoderTest {

    private val labels = listOf(null, 'A', 'B', 'я')

    private fun decode(
        steps: List<List<Float>>,
        classes: IntArray = intArrayOf(0, 1, 2, 3),
        logits: Boolean = false,
    ) = CtcDecoder.decode(steps.size, classes, logits, { step, index -> steps[step][index] }, { labels[classes[it]] })

    @Test
    fun `drops blanks and repeats, and keeps a letter doubled across a blank`() {
        val reading = decode(
            listOf(
                listOf(0f, 1f, 0f, 0f),
                listOf(0f, 1f, 0f, 0f),
                listOf(1f, 0f, 0f, 0f),
                listOf(0f, 1f, 0f, 0f),
                listOf(0f, 0f, 1f, 0f),
            ),
        )
        reading shouldBe LineReading("AAB", 1f)
    }

    @Test
    fun `the confidence is the mean over the letters kept`() {
        val reading = decode(
            listOf(
                listOf(0.1f, 0.9f, 0f, 0f),
                // The same letter again: not counted
                listOf(0.4f, 0.6f, 0f, 0f),
                listOf(0.2f, 0.1f, 0.7f, 0f),
            ),
        )
        reading.text shouldBe "AB"
        reading.confidence shouldBe (0.8f plusOrMinus 0.0001f)
    }

    @Test
    fun `a class left out is never the answer, and raw scores become shares of the rest`() {
        // The model's best is a letter of another script
        val step = listOf(ln(1f), ln(3f), ln(1f), ln(20f))
        decode(listOf(step), logits = true).text shouldBe "я"
        val held = decode(listOf(step), classes = intArrayOf(0, 1, 2), logits = true)
        held.text shouldBe "A"
        held.confidence shouldBe (0.6f plusOrMinus 0.0001f)
    }

    @Test
    fun `nothing but blanks is an empty reading`() {
        decode(listOf(listOf(1f, 0f, 0f, 0f))) shouldBe LineReading("", 0f)
    }

    @Test
    fun `the second reader's characters and widths match its model`() {
        OpenOcrReader.LABELS.size shouldBe OpenOcrReader.CLASS_INDICES.size
        // ASCII stands at its code minus 32, the space last of all
        OpenOcrReader.CLASS_INDICES[OpenOcrReader.LABELS.indexOf('A')] shouldBe 33
        OpenOcrReader.CLASS_INDICES[OpenOcrReader.LABELS.indexOf('~')] shouldBe 94
        OpenOcrReader.CLASS_INDICES[OpenOcrReader.LABELS.indexOf(' ')] shouldBe 19_684
        OpenOcrReader.widthFor(20, 20) shouldBe 64
        // Halves round to even, as the model's own code does
        OpenOcrReader.widthFor(50, 20) shouldBe 64
        OpenOcrReader.widthFor(70, 20) shouldBe 128
        OpenOcrReader.widthFor(900, 20) shouldBe 640
        OpenOcrReader.batchFor(64) shouldBe 8
        OpenOcrReader.batchFor(640) shouldBe 1
    }
}
