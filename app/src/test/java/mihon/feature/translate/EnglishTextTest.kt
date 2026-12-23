package mihon.feature.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/** On the app's own list of everyday words. */
class EnglishTextTest {

    private val english = EnglishText(RegressionSet.commonWords::contains)

    private fun joined(text: String) = english.joinBroken(text)

    private fun named(sentence: String) = english.withCapitals(sentence)

    @Test
    fun `a word broken at a line's end is whole again`() {
        joined("AN IMPRES- SION") shouldBe "AN IMPRESSION"
        // Broken twice, and a word no list knows
        joined("RESPON- SIBIL- ITY") shouldBe "RESPONSIBILITY"
        joined("KATSU- RAGI") shouldBe "KATSURAGI"
    }

    @Test
    fun `so is one whose hyphen was not read`() {
        joined("BY OVEREXERT ING?!") shouldBe "BY OVEREXERTING?!"
        joined("TOMOR ROW... YESTER DAY") shouldBe "TOMORROW... YESTERDAY"
        // Both are words, or the whole is none
        joined("MAY BE IT IS ALL WAYS SO") shouldBe "MAY BE IT IS ALL WAYS SO"
        joined("MIKA TANABE") shouldBe "MIKA TANABE"
        // The end of a number is no half of a word
        joined("ON MAY 5TH AT NOON") shouldBe "ON MAY 5TH AT NOON"
    }

    @Test
    fun `an honorific keeps its hyphen`() {
        joined("GOOD MORNING, MIKA- SAN!") shouldBe "GOOD MORNING, MIKA-SAN!"
        joined("KEIMA- SAMA") shouldBe "KEIMA-SAMA"
    }

    @Test
    fun `a stutter keeps its hyphen`() {
        joined("W- WHERE AM I?") shouldBe "W-WHERE AM I?"
        joined("I- I'M FINE") shouldBe "I-I'M FINE"
        // The article, and the start of a word
        joined("A- LONE") shouldBe "ALONE"
    }

    @Test
    fun `two words are one with a hyphen, or two parts of a sentence`() {
        joined("THE ROLE- REVERSAL") shouldBe "THE ROLE-REVERSAL"
        joined("TO THE CASTLE- HE RAN") shouldBe "TO THE CASTLE - HE RAN"
        joined("WAIT- I'M COMING") shouldBe "WAIT - I'M COMING"
    }

    @Test
    fun `I is a capital wherever it stands`() {
        named("yes, i know i'll win, i'm sure. am i?") shouldBe "yes, I know I'll win, I'm sure. am I?"
        named("I-i'm fine, i’ve won") shouldBe "I-I'm fine, I’ve won"
    }

    @Test
    fun `a likely name gets its capital`() {
        named("my name is keima katsuragi") shouldBe "my name is Keima Katsuragi"
        named("it is haqua's, not tsukimi’s") shouldBe "it is Haqua's, not Tsukimi’s"
        named("k-keima!") shouldBe "K-Keima!"
        // An everyday word, but nobody calls a rose so
        named("where is rose-san?") shouldBe "where is Rose-san?"
        named("where is the rose?") shouldBe "where is the rose?"
    }

    @Test
    fun `what only looks like a name stays small`() {
        // Two words written together, a misread one, a sound, no vowel
        named("a swordmaster") shouldBe "a swordmaster"
        named("how discusting") shouldBe "how discusting"
        named("aaargh, hmpf") shouldBe "aaargh, hmpf"
        // A translator's note on a sound
        named("Sfx: doro doro") shouldBe "Sfx: doro doro"
    }

    @Test
    fun `a capital inside a common word goes, in text that is not shouted`() {
        fun tidied(sentence: String) = english.withoutStrayCapitals(sentence)
        tidied("thank you for your sUPport") shouldBe "thank you for your support"
        tidied("COuld it be? \"YOu know.\" he sAId") shouldBe "Could it be? \"You know.\" he said"
        // One stressed word, an abbreviation, a name, and what no list knows
        tidied("it is MINE, McCoy, not the TVs, DeLuca") shouldBe "it is MINE, McCoy, not the TVs, DeLuca"
        tidied("so I'Ll go, he said") shouldBe "so I'll go, he said"
        // Letters that look the same in both cases
        tidied("it is SO late. IF you say") shouldBe "it is so late. If you say"
    }

    @Test
    fun `without the word list nothing is taken for a name, and broken words are joined as ever`() {
        val bare = EnglishText { false }
        bare.withCapitals("so i said to mika-san") shouldBe "so I said to Mika-san"
        bare.joinBroken("ROLE- REVERSAL") shouldBe "ROLEREVERSAL"
    }
}
