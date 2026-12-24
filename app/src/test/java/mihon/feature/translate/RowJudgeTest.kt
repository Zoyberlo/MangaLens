package mihon.feature.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class RowJudgeTest {

    private val judge = RowJudge(RegressionSet.costs)

    private fun isBetter(now: String, before: String) = judge.isBetter(now.split(" | "), before.split(" | "))

    @Test
    fun `better is more letters of known words, with hardly any gone and none unexplained`() {
        isBetter("BE POPULAR | WITH THE", "BE PO | WITH TAR") shouldBe true
        isBetter("And let us write | in yours too!", "And let us | too!") shouldBe true
        // The same, one letter more, a new garble, and half the text gone
        isBetter("WITH THE", "WITH THE") shouldBe false
        isBetter("NO, A", "NO,") shouldBe false
        isBetter("BE POPULAR QVXZ", "BE PO") shouldBe false
        isBetter("POPULAR", "QORVATH SAID SO | PO") shouldBe false
    }

    @Test
    fun `a glance has more to win already with more letters`() {
        fun mayBe(now: String, before: String) = judge.mayBeBetter(now.split(" | "), before.split(" | "))
        mayBe("BE POPULQR", "BE PO") shouldBe true
        mayBe("WITH THE", "WITH TXX") shouldBe true
        mayBe("WITH THE", "WITH THE") shouldBe false
        mayBe("WITH", "WITH THE") shouldBe false
    }

    @Test
    fun `tidier is the same without scraps of words still there`() {
        fun isTidier(now: String, before: String) = judge.isTidier(now.split(" | "), before.split(" | "))
        isTidier("MORE THAN", "MORE THAN | HAN") shouldBe true
        // Something new, nothing gone, a word that is nowhere else, an I, and a stammer
        isTidier("MORE THEN", "MORE THAN | HAN") shouldBe false
        isTidier("MORE THAN", "MORE THAN") shouldBe false
        isTidier("MORE THAN", "MORE THAN | YES") shouldBe false
        isTidier("SAID", "SAID | I") shouldBe false
        isTidier("YOU", "Y- | YOU") shouldBe false
    }

    @Test
    fun `of common words the first recognizer may be a little less sure`() {
        fun look(text: String, confidence: Float) = judge.lookAt(LineReading(text, confidence), nearlySure = 0.93f)
        look("WITH THE", 0.94f) shouldBe Look.TAKE
        look("WITH THE", 0.92f) shouldBe Look.ASK
        // One that only the big list has, and no list
        look("YOU FON BEING", 0.94f) shouldBe Look.ASK
        look("QORVATH", 0.99f) shouldBe Look.ASK
        // Otherwise it has to be quite sure
        judge.lookAt(LineReading("WITH THE", 0.94f)) shouldBe Look.ASK
        judge.lookAt(LineReading("WITH THE", 0.99f)) shouldBe Look.TAKE
    }

    @Test
    fun `the longer words are all still there`() {
        judge.keepsWords(
            listOf("a chocolate cake", "with 100 straw-"),
            listOf("chocolate", "is a", "100 straw-"),
        ) shouldBe
            true
        judge.keepsWords(listOf("inya will come"), listOf("Miinya will come")) shouldBe false
    }
}
