package mihon.feature.translate

import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class TextSlipsTest {

    private fun mended(text: String, mlKit: String = text.filterNot { it in ",.!?" }) =
        TextSlips.mended(text, mlKit, RegressionSet.costs)

    private fun all(vararg cases: Pair<String, String>) =
        cases.forEach { (text, expected) -> withClue(text) { mended(text) shouldBe expected } }

    private fun unchanged(vararg texts: String) = texts.forEach { withClue(it) { mended(it) shouldBe it } }

    @Test
    fun `one dot where no sentence has one is an ellipsis`() {
        all(
            ".IT'LL TAKE LONG" to "...IT'LL TAKE LONG",
            "WHAT IS THIS ." to "WHAT IS THIS ...",
            "ARE WE .?" to "ARE WE ...?",
            "TWO TAKES .AND SUCH" to "TWO TAKES ...AND SUCH",
        )
        unchanged("THIS IS IT.", "WAIT. WHAT?", "...SO", "NO. 5", ".5 LITRES", "AT 3.30", "SITE.COM")
    }

    @Test
    fun `a comma by itself is a speck, unless ML Kit has it too`() {
        all(
            "GOING , TO GO" to "GOING TO GO",
            ",THING TO ME?" to "THING TO ME?",
            "FINE WITH THIS, ," to "FINE WITH THIS,",
        )
        unchanged("WAIT, WHAT", "ONE,TWO", "'TIS", "ROCK 'N' ROLL")
        mended("GOING , TO GO", mlKit = "GOING , TO GO") shouldBe "GOING , TO GO"
    }

    @Test
    fun `nothing is shouted after a comma, so that is an I`() {
        all("AFTER ALL, !" to "AFTER ALL, I", "AFTER ALL,!" to "AFTER ALL, I")
        unchanged("AFTER ALL!", "AFTER ALL, I", "WHAT,!?")
    }

    @Test
    fun `an I at a word's end or in its middle stands alone`() {
        all("ASI THOUGHT," to "AS I THOUGHT,", "AMIA BEGGAR?!" to "AM I A BEGGAR?!", "\"ANDI" to "\"AND I")
        // Words, a name in small letters, and what isn't one of the few before an I
        unchanged("SKI", "TAXI", "Andi", "HAIJI", "KOI", "MARIA")
    }

    @Test
    fun `a four is a Y where that makes a common word`() {
        all("B4 SUDDENLY" to "BY SUDDENLY", "THE4 RAN" to "THEY RAN")
        unchanged("4", "24", "A4", "MP4", "ROOM 4B", "B44")
    }

    @Test
    fun `a few words are never one`() {
        all("TOOMUCH." to "TOO MUCH.", "Ofcourse!" to "Of course!", "ALOT OF" to "A LOT OF")
        unchanged("ALLOT", "ALSO", "INTO", "WELCOME")
    }

    @Test
    fun `a stroke only ML Kit has may be an I`() {
        TextSlips.hasLostStroke("AFTER ALL,", "AFTER ALL, !") shouldBe true
        TextSlips.hasLostStroke("AFTER ALL,", "AFTER ALL, 1") shouldBe true
        TextSlips.hasLostStroke("AFTER ALL, I", "AFTER ALL, !") shouldBe false
        TextSlips.hasLostStroke("AFTER ALL!", "AFTER ALL!") shouldBe false
        TextSlips.hasLostStroke("AFTER ALL,", "AFTER ALL, X") shouldBe false
    }
}
