package mihon.feature.translate

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode

/** The word costs on the app's own lists, and the vote on made-up scores. */
@Execution(ExecutionMode.CONCURRENT)
class WordVoteTest {

    private val costs = RegressionSet.costs
    private val vote = WordVote(costs)

    @Nested
    inner class Costs {

        @Test
        fun `common words, numbers and stammers cost nothing`() {
            listOf(
                "INVOLVED.", "don't", "WE'RE", "I'LL", "W-WHAT?!", "11:29:35.",
                "6TH", "I", "...", "senpai", "M-...", "I-I'LL", "W-W-WHAT",
            )
                .filter { costs.of(it) != 0.0 }.shouldBeEmpty()
        }

        @Test
        fun `every way a word falls into frequent ones`() {
            costs.splits("OFAJOB!") shouldContain "OF A JOB!"
            costs.splits("BUTI'M") shouldContain "BUT I'M"
            costs.splits("ABC").shouldBeEmpty()
            costs.splits("22ND-OF").shouldBeEmpty()
        }

        @Test
        fun `a word only the big list has costs a little, a garble a lot`() {
            costs.of("ANDI") shouldBe WordCosts.RARE
            costs.of("VVOLVED.") shouldBe WordCosts.UNKNOWN
            costs.of("HAIJI'S") shouldBe WordCosts.RARE
            costs.of("K") shouldBe WordCosts.UNKNOWN
            costs.ofAll("ANDI VVOLVED. AND") shouldBe WordCosts.RARE + WordCosts.UNKNOWN
        }
    }

    /**
     * A recognizer sure of [text], one step a letter with a blank after each,
     * but for the [doubts]: at a letter's index, other characters (null: none at
     * all) and their chances; at index + 0.5, the step after it.
     */
    private fun scores(text: String, doubts: Map<Double, Map<Char?, Float>> = emptyMap()): LineScores {
        val steps = text.flatMapIndexed { index, char ->
            listOf(char to doubts[index.toDouble()].orEmpty(), null to doubts[index + 0.5].orEmpty())
        }
        return LineScores.fromProbabilities(steps.size) { step, index ->
            val (main, others) = steps[step]
            val char = if (index == 0) null else LineScores.ALPHABET[index - 1]
            others[char] ?: if (char == main) 1f - others.values.sum() else 0f
        }
    }

    @Nested
    inner class NeedsSecond {

        @Test
        fun `not when both read the same common words, case and punctuation aside`() {
            vote.needsSecond(LineReading("Go home!", 0.95f), "GO HOME") shouldBe false
        }

        @Test
        fun `when they differ, or a word is not common`() {
            vote.needsSecond(LineReading("GO HOME", 0.95f), "GO HONE") shouldBe true
            vote.needsSecond(LineReading("GO HOWE", 0.95f), "GO HOWE") shouldBe true
            // Sure of it, and ML Kit says the same: a name
            vote.needsSecond(LineReading("GO HOWE", 0.99f), "GO HOWE") shouldBe false
            // Sure of it as well, but the space is lost
            vote.needsSecond(LineReading("GOHOME!", 0.99f), "GOHOME!") shouldBe true
            // So short only after an "I": "HOWE" above falls into "HO WE" too
            vote.needsSecond(LineReading("IWAS HOME", 0.99f), "IWAS HOME") shouldBe true
            vote.needsSecond(LineReading("AS.WELL?", 0.95f), "AS.WELL?") shouldBe true
            vote.needsSecond(LineReading("AS... WELL?", 0.95f), "AS... WELL?") shouldBe false
        }

        @Test
        fun `a number that some lettering has for a word`() {
            vote.needsSecond(LineReading("15", 0.99f), "15") shouldBe true
            vote.needsSecond(LineReading("50.", 0.99f), "50.") shouldBe true
            listOf("12", "22", "95", "5", "15 MEN", "100")
                .filter { vote.needsSecond(LineReading(it, 0.99f), it) }.shouldBeEmpty()
        }
    }

    @Nested
    inner class Decide {

        @Test
        fun `a word alone on its line is no number when the second reader is sure of it`() {
            fun second(chance: Float) = scores(
                "IS",
                mapOf(0.0 to mapOf<Char?, Float>('1' to chance), 1.0 to mapOf<Char?, Float>('5' to chance)),
            )
            vote.decide(scores("15"), second(0.03f), mlKit = "15") shouldBe "IS"
            vote.decide(scores("15"), second(0.2f), mlKit = "15") shouldBe "15"
            vote.decide(scores("15"), scores("15"), mlKit = "15") shouldBe "15"
        }

        @Test
        fun `a lost space comes back where the model gave it a chance`() {
            val scores = scores("BUTI DID", mapOf(2.5 to mapOf(' ' to 0.2f)))
            vote.decide(scores, scores, mlKit = "BUTI DID") shouldBe "BUT I DID"
        }

        @Test
        fun `a garble gives way to the word another reader has`() {
            val doubt = mapOf(0.0 to mapOf<Char?, Float>('G' to 0.1f))
            vote.decide(scores("GOD OF"), scores("COD OF", doubt), mlKit = "GOD OF") shouldBe "GOD OF"
        }

        @Test
        fun `a letter the model was in doubt of makes a word`() {
            val scores = scores("STRUCGLES", mapOf(4.0 to mapOf('G' to 0.2f)))
            vote.decide(scores, scores, mlKit = "STRUCGLES") shouldBe "STRUGGLES"
        }

        @Test
        fun `a name all three read alike stays`() {
            val second = scores("HAIJI?", mapOf(1.0 to mapOf('O' to 0.02f)))
            vote.decide(scores("HAIJI?"), second, mlKit = "HAIJI?") shouldBe "HAIJI?"
        }

        @Test
        fun `a word nobody knows is taken apart where the readers mind the spaces little`() {
            // 2% for each: too little to be offered letter by letter
            val spaces = mapOf(1.5 to mapOf<Char?, Float>(' ' to 0.02f), 2.5 to mapOf<Char?, Float>(' ' to 0.02f))
            val scores = scores("OFAJOB", spaces)
            vote.decide(scores, scores, mlKit = "OFAJOB") shouldBe "OF A JOB"
            // No chance of a space anywhere: a name
            vote.decide(scores("OFAJOB"), scores("OFAJOB"), mlKit = "OFAJOB") shouldBe "OFAJOB"
        }

        @Test
        fun `a word with an apostrophe inside ends where the next begins`() {
            // No chance of a space anywhere, and no name either
            vote.decide(scores("DON'TDO"), scores("DON'TDO"), mlKit = "DON'TDO") shouldBe "DON'T DO"
            vote.decide(scores("QORVA'S"), scores("QORVA'S"), mlKit = "QORVA'S") shouldBe "QORVA'S"
        }

        @Test
        fun `one reader with an I and its apostrophe wins over two with a P`() {
            vote.decide(scores("I'M HOME"), scores("PM HOME"), mlKit = "PM HOME") shouldBe "I'M HOME"
            vote.decide(scores("SO I’LL GO"), scores("SO PLL GO"), mlKit = "SO PLL GO") shouldBe "SO I’LL GO"
            vote.decide(scores("AT 9 PM"), scores("AT 9 PM"), mlKit = "AT 9 PN") shouldBe "AT 9 PM"
        }

        @Test
        fun `the hyphen of a broken word stays`() {
            val second = scores("PROVOCA-", mapOf(7.0 to mapOf(null to 0.3f)))
            vote.decide(scores("PROVOCA"), second, mlKit = "PROVOCA") shouldBe "PROVOCA-"
        }

        @Test
        fun `digits ML Kit saw win over look-alike letters`() {
            vote.decide(scores("ZZ"), scores("ZZ"), mlKit = "22") shouldBe "22"
        }

        @Test
        fun `a number only one reader has gives way to the common word it looks like`() {
            vote.decide(scores("IS IT"), scores("15 IT"), mlKit = "I5 IT") shouldBe "IS IT"
        }

        @Test
        fun `a number stays when another reader has it, or it looks like no word`() {
            vote.decide(scores("15 MEN"), scores("15 MEN"), mlKit = "IS MEN") shouldBe "15 MEN"
            vote.decide(scores("IS MEN"), scores("15 MEN"), mlKit = "15 MEN") shouldBe "15 MEN"
            vote.decide(scores("IS MEN"), scores("47 MEN"), mlKit = "I5 MEN") shouldBe "47 MEN"
        }

        @Test
        fun `nothing from the second reader leaves the first`() {
            vote.decide(scores("RUN"), scores(""), mlKit = "RUNI") shouldBe "RUN"
        }
    }
}
