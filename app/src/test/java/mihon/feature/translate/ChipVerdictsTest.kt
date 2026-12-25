package mihon.feature.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class ChipVerdictsTest {

    @TempDir
    lateinit var folder: File

    /** As the app has them at each new start. */
    private fun verdicts(phone: String = "106 fingerprint", day: Long = 20_000) =
        ChipVerdicts(File(folder, "chip/known.txt"), phone) { day }

    @Test
    fun `a model that passed is known to at the next start`() {
        verdicts().begin("LINES")
        verdicts().passed("LINES")
        verdicts().hasPassed("LINES") shouldBe true
        verdicts().refusal("LINES") shouldBe null
        verdicts().hasPassed("PAGE") shouldBe false
        verdicts().refusal("PAGE") shouldBe null
    }

    @Test
    fun `the third failure in a row is a refusal, and says why`() {
        repeat(2) {
            verdicts().begin("PAGE")
            verdicts().failed("PAGE", "slower than the processor")
            verdicts().refusal("PAGE") shouldBe null
        }
        verdicts().begin("PAGE")
        verdicts().failed("PAGE", "no OpenCL\nhere")
        verdicts().refusal("PAGE") shouldBe "no OpenCL here"
        verdicts().refusal("LINES") shouldBe null
    }

    @Test
    fun `failures before a pass do not count`() {
        repeat(2) { verdicts().failed("PAGE", "slower than the processor") }
        verdicts().passed("PAGE")
        verdicts().failed("PAGE", "slower than the processor")
        verdicts().refusal("PAGE") shouldBe null
        verdicts().hasPassed("PAGE") shouldBe false
    }

    @Test
    fun `another version of the app or of the phone's system tries again`() {
        repeat(3) { verdicts().failed("LINES", "no OpenCL") }
        verdicts("107 fingerprint").refusal("LINES") shouldBe null
    }

    @Test
    fun `an app that ended twice while a model was tried does not try it a third time`() {
        verdicts().passed("LINES")
        verdicts().begin("LINES")
        verdicts().refusal("LINES") shouldBe null
        verdicts().hasPassed("LINES") shouldBe true
        verdicts().begin("LINES")
        verdicts().refusal("LINES") shouldBe "the app ended while it was tried"
        verdicts(day = 20_002).refusal("LINES") shouldBe "the app ended while it was tried"
        // It may have been the user, both times: some days later once more, and no oftener
        verdicts(day = 20_003).refusal("LINES") shouldBe null
        verdicts(day = 20_003).begin("LINES")
        verdicts(day = 20_004).refusal("LINES") shouldBe "the app ended while it was tried"
    }

    @Test
    fun `a file cut short is no news`() {
        File(folder, "chip").mkdirs()
        File(folder, "chip/known.txt").writeText("106 fingerprint\nLINES true")
        verdicts().refusal("LINES") shouldBe null
        verdicts().hasPassed("LINES") shouldBe false
    }
}
