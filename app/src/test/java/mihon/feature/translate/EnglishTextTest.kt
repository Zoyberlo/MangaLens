package mihon.feature.translate

import io.kotest.assertions.withClue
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
        joined("OF HOSHIKAWA- KUN'S") shouldBe "OF HOSHIKAWA-KUN'S"
        joined("TORIKO- SAAAN!") shouldBe "TORIKO-SAAAN!"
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
        joined("MIEE- I TRIPPED") shouldBe "MIEE - I TRIPPED"
        joined("Uwah- Are you alright?") shouldBe "Uwah - Are you alright?"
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
        // Lettering that mixes both: words in capitals whole say no more there
        tidied("onE wiLL BE OUR heRO") shouldBe "One will be our hero"
    }

    @Test
    fun `the apostrophe comes back to words that are no other without it`() {
        fun given(text: String) = english.withApostrophes(text)
        given("I CANT SEE, IM BLIND") shouldBe "I CAN'T SEE, I'M BLIND"
        given("dont you think thats odd?") shouldBe "don't you think that's odd?"
        given("Theyre here. Whats up") shouldBe "They're here. What's up"
        given("IT WONT, IT DIDNT") shouldBe "IT WON'T, IT DIDN'T"
        // Other words, parts of one, and what has its apostrophe
        listOf(
            "ITS TAIL", "WERE WELL", "SHELL", "HELL", "I'M", "CAN'T",
            "PLANT", "AUNT", "SIGNIFICANT", "VACANT", "-IM", "RE- IM",
        )
            .forEach { withClue(it) { given(it) shouldBe it } }
    }

    @Test
    fun `ILL is I'LL before what one will do`() {
        fun given(text: String) = english.withApostrophes(text)
        given("ILL LEAVE") shouldBe "I'LL LEAVE"
        given("THEN ILL GO") shouldBe "THEN I'LL GO"
        given("AND ILL FIND YOU") shouldBe "AND I'LL FIND YOU"
        given("Ill be back") shouldBe "I'll be back"
        given("SO ILL WAIT") shouldBe "SO I'LL WAIT"
        given("ILL...") shouldBe "I'LL..."
        listOf(
            "SHE FEELS ILL", "HE IS ILL TODAY", "I'M SO ILL!", "THE ILL ONES", "SICK AND ILL.", "FELL ILL AGAIN",
            "ILL AND WEAK", "MENTALLY ILL PEOPLE", "OLD ILL MAN", "ILL-FATED", "ILL WILL", "SPEAK ILL OF ME",
            "SKILL", "ILLNESS",
        ).forEach { withClue(it) { given(it) shouldBe it } }
    }

    @Test
    fun `a long word nobody knows gets the letter in front that makes it one`() {
        fun given(text: String) = english.withFirstLetters(text)
        given("I NEED TO ONCENTRATE ON IT") shouldBe "I NEED TO CONCENTRATE ON IT"
        given("oncentrate!") shouldBe "concentrate!"
        // Known, too short, a part of a word, two words in one, and nothing that fits
        listOf("CONCENTRATE", "EALIZE", "CON- CENTRATED", "X-ONCENTRATE", "SOMETHINGELSE", "QORVATHIAN")
            .forEach { withClue(it) { given(it) shouldBe it } }
        EnglishText { false }.withFirstLetters("ONCENTRATE") shouldBe "ONCENTRATE"
    }

    @Test
    fun `without the word list nothing is taken for a name, and broken words are joined as ever`() {
        val bare = EnglishText { false }
        bare.withCapitals("so i said to mika-san") shouldBe "so I said to Mika-san"
        bare.joinBroken("ROLE- REVERSAL") shouldBe "ROLEREVERSAL"
    }
}
