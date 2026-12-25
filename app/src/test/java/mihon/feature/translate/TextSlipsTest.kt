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
            ". BY THE WAY" to "... BY THE WAY",
        )
        unchanged("THIS IS IT.", "WAIT. WHAT?", "WAIT . WHAT?", "...SO", "NO. 5", ".5 LITRES", "AT 3.30", "SITE.COM")
    }

    @Test
    fun `an O in a number is a nought`() {
        all("OVER 7OOK FOLLOWERS" to "OVER 700K FOLLOWERS", "OUT OF 70OK, JUST" to "OUT OF 700K, JUST", "3O%" to "30%")
        unchanged("H2O", "R2O", "80TH", "OOOH", "4 O'CLOCK")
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
    fun `noughts in a drawn out word are O's, and a Z is no Z before ND`() {
        all("I'M S00000 BORED!" to "I'M SOOOOO BORED!", "0O0HH" to "OOOHH", "THE ZND LEGION" to "THE 2ND LEGION")
        unchanged("A100", "2000", "ZONE")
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
        TextSlips.hasLostStroke("CAN DO", "/CAN DO") shouldBe true
        TextSlips.hasLostStroke("I CAN DO", "/CAN DO") shouldBe false
        TextSlips.hasLostStroke("(CAN DO)", "(CAN DO)") shouldBe false
    }

    @Test
    fun `a name that ends like am I is one word`() {
        unchanged("MISS AMI!", "DOI!?", "LADY ORI,", "DIDI")
        // ML Kit has the space, or the word before asks for it
        mended("SO AMI", mlKit = "SO AM I") shouldBe "SO AM I"
        mended("MISS AMI", mlKit = "MISS AM 1") shouldBe "MISS AM I"
        all("WHAT AMI?" to "WHAT AM I?", "WHERE DOI GO" to "WHERE DO I GO")
    }

    @Test
    fun `a stammered I is no number`() {
        all("1-1-I'M SORRY" to "I-I-I'M SORRY", "l-I" to "I-I", "1-I'LL" to "I-I'LL", "1-1-IM" to "I-I-I'M")
        unchanged("1-1", "1-1-2", "A 1-0 WIN", "11-IN", "1-IMAGE", "IM")
    }

    @Test
    fun `digits among letters are letters where that makes a common word`() {
        all("S0 NICE" to "SO NICE", "W0RD" to "WORD", "1S" to "IS", "5HE" to "SHE", "s0" to "so", "0O0HH" to "OOOHH")
        // A number with its unit, a word with its number, and what is written so
        unchanged(
            "80TH", "4AM", "8am", "50S", "1D", "PART5", "TOP5", "ROOM5", "DAY5", "R18", "CH15", "LV5", "A1", "B5",
            "MP3", "H2O", "100", "15",
        )
    }

    @Test
    fun `one dot before a question mark is an ellipsis`() {
        all("TODAY.?" to "TODAY...?", "ALL.!?" to "ALL...!?")
        unchanged("TODAY.", "TODAY...?", "3.?")
    }

    @Test
    fun `a translator's note on a sound is SFX`() {
        all("SEX:PEEHH" to "SFX:PEEHH", "SEXEDASH" to "SFX:DASH", "SEX : BAM" to "SFX: BAM")
        unchanged("SFX: DASH", "SEX", "SEXY!", "SAME SEX: NO", "SEX ED")
    }

    @Test
    fun `no sentence ends with an article or a preposition`() {
        all("INTO.THE WORLD" to "INTO THE WORLD", "IT IS A.RESPECTFUL WAY" to "IT IS A RESPECTFUL WAY")
        unchanged("IT IS.THE END", "INTO. THE", "OF...COURSE", "A.M.", "U.S.A.", "WHAT'S IT TO.")
    }

    @Test
    fun `a quotation's end and the next word are two`() {
        all("\"DONE FOR,\"MY FOOT!" to "\"DONE FOR,\" MY FOOT!", "\"BIG BROTHER.\"BUT" to "\"BIG BROTHER.\" BUT")
        unchanged("\"DONE FOR,\" HE SAID", "SAY \"HELLO\"", "...\"WAIT", "HE SAID: \"NO!\"")
    }
}
