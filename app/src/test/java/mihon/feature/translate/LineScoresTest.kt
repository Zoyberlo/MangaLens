package mihon.feature.translate

import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode
import kotlin.math.ln

@Execution(ExecutionMode.CONCURRENT)
class LineScoresTest {

    /** One step for each map: the chance of a character, null for the blank. */
    private fun scores(vararg steps: Map<Char?, Float>) = LineScores.fromProbabilities(steps.size) { step, index ->
        steps[step][if (index == 0) null else LineScores.ALPHABET[index - 1]] ?: 0f
    }

    @Test
    fun `drops blanks and repeats, and keeps a letter doubled across a blank`() {
        val best = scores(
            mapOf('A' to 1f),
            mapOf('A' to 1f),
            mapOf(null to 1f),
            mapOf('A' to 1f),
            mapOf('B' to 1f),
        ).best
        best.text shouldBe "AAB"
        best.confidence shouldBe (1f plusOrMinus 0.0001f)
    }

    @Test
    fun `the confidence is the mean over the letters kept`() {
        // The second A is the first one going on: not counted
        val best = scores(
            mapOf(null to 0.1f, 'A' to 0.9f),
            mapOf(null to 0.4f, 'A' to 0.6f),
            mapOf(null to 0.2f, 'A' to 0.1f, 'B' to 0.7f),
        ).best
        best.text shouldBe "AB"
        best.confidence shouldBe (0.8f plusOrMinus 0.0001f)
    }

    @Test
    fun `nothing but blanks is an empty reading`() {
        scores(mapOf(null to 1f)).best shouldBe LineReading("", 0f)
    }

    @Test
    fun `a text's probability adds up every way to write it`() {
        val scores = scores(mapOf(null to 0.4f, 'A' to 0.6f), mapOf(null to 0.5f, 'A' to 0.3f, 'B' to 0.2f))
        // A: "A-", "-A", "AA"; AB one way; nothing: "--"
        scores.logProbability("A") shouldBe (ln(0.6 * 0.5 + 0.4 * 0.3 + 0.6 * 0.3) plusOrMinus 1e-4)
        scores.logProbability("AB") shouldBe (ln(0.6 * 0.2) plusOrMinus 1e-4)
        scores.logProbability("") shouldBe (ln(0.4 * 0.5) plusOrMinus 1e-4)
        // Doubled, a letter needs a blank between: three steps
        scores.logProbability("AA") shouldBe Double.NEGATIVE_INFINITY
    }

    @Test
    fun `characters outside the alphabet do not count`() {
        val scores = scores(mapOf('A' to 1f), mapOf(null to 1f))
        scores.logProbability("Aя") shouldBe scores.logProbability("A")
    }

    @Test
    fun `raw scores become shares of the alphabet`() {
        val scores = LineScores.fromLogits(1) { _, index ->
            when (index) {
                LineScores.indexOf('A') -> ln(3f)
                0 -> ln(1f)
                else -> -100f
            }
        }
        scores.best.confidence shouldBe (0.75f plusOrMinus 0.0001f)
    }

    @Test
    fun `the second reader's characters and widths match its model`() {
        OpenOcrReader.POSITIONS.size shouldBe LineScores.CLASSES
        // ASCII stands at its code minus 32, the space last of all
        OpenOcrReader.POSITIONS[LineScores.indexOf('A')] shouldBe 33
        OpenOcrReader.POSITIONS[LineScores.indexOf('~')] shouldBe 94
        OpenOcrReader.POSITIONS[LineScores.indexOf(' ')] shouldBe 19_684
        OpenOcrReader.widthFor(20, 20) shouldBe 64
        // Halves round to even, as the model's own code does
        OpenOcrReader.widthFor(50, 20) shouldBe 64
        OpenOcrReader.widthFor(70, 20) shouldBe 128
        OpenOcrReader.widthFor(900, 20) shouldBe 640
        OpenOcrReader.batchFor(64) shouldBe 8
        OpenOcrReader.batchFor(640) shouldBe 1
    }
}
