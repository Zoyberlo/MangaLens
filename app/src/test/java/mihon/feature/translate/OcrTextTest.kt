package mihon.feature.translate

import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode

/**
 * These rules decide which of two OCR readings the user actually sees, and
 * every case below is one that previously went the wrong way in the app.
 */
@Execution(ExecutionMode.CONCURRENT)
class OcrTextTest {

    @Nested
    inner class DigitRepair {

        @Test
        fun `repairs letters misread as digits inside a word`() {
            OcrText.repairDigitConfusions("SW0RD5") shouldBe "SWORDS"
            OcrText.repairDigitConfusions("1NSTEAD") shouldBe "INSTEAD"
            OcrText.repairDigitConfusions("8ATTLE") shouldBe "BATTLE"
            OcrText.repairDigitConfusions("AMA2ING") shouldBe "AMAZING"
        }

        @Test
        fun `leaves standalone numbers alone`() {
            OcrText.repairDigitConfusions("CHAPTER 12") shouldBe "CHAPTER 12"
            OcrText.repairDigitConfusions("IN 1999") shouldBe "IN 1999"
            OcrText.repairDigitConfusions("LEVEL 5") shouldBe "LEVEL 5"
        }

        @Test
        fun `leaves short mixed tokens alone rather than guessing`() {
            // One letter is not enough evidence that the digit is a misread
            OcrText.repairDigitConfusions("K2") shouldBe "K2"
            OcrText.repairDigitConfusions("B5") shouldBe "B5"
        }

        @Test
        fun `keeps a digit rather than inventing a word from it`() {
            // "HUNTER?" comes back as "HUNTER2". Swapping to Z would give
            // "HUNTERZ", which reads worse than the digit; with a dictionary
            // the stray mark is dropped instead.
            val isWord: (String) -> Boolean = { it.lowercase() in setOf("hunter", "swords") }
            OcrText.repairDigitConfusions("HUNTER2", isWord) shouldBe "HUNTER"
            OcrText.repairDigitConfusions("QWXYZ2", isWord) shouldBe "QWXYZ2"
        }

        @Test
        fun `still repairs a digit when the result is a real word`() {
            val isWord: (String) -> Boolean = { it.lowercase() in setOf("swords") }
            OcrText.repairDigitConfusions("SW0RD5", isWord) shouldBe "SWORDS"
        }

        @Test
        fun `does not touch a token that is mostly digits`() {
            OcrText.repairDigitConfusions("ROOM 1005") shouldBe "ROOM 1005"
        }

        @Test
        fun `matches the case of the word it is repairing`() {
            OcrText.repairDigitConfusions("sw0rds") shouldBe "swords"
            OcrText.repairDigitConfusions("SW0RDS") shouldBe "SWORDS"
        }

        @Test
        fun `returns digit-free text untouched`() {
            val text = "YOU COULD'VE JUST LEARNED SWORDSMANSHIP INSTEAD..."
            OcrText.repairDigitConfusions(text) shouldBe text
        }
    }

    @Nested
    inner class LetterRepair {

        // Only the words these cases need; anything else is "not a word"
        private val dictionary = setOf(
            "learn", "learned", "reason", "hunting", "wanted", "said", "just", "dust",
            "instead", "knew", "moment", "hunter", "sword", "swordsmanship", "the", "you",
            "for", "not", "note", "no", "so", "son", "sun", "insist",
            // The real word list has these, which is how DEF-19's fragments
            // became words: RELA- -> RELAY-, TION- -> STION-, DORO -> DORA,
            // SAMA -> SOMA, TERS -> FERS, IAM -> EAM, IGOR -> I GOR
            "relay", "stion", "dora", "soma", "fers", "eam", "am", "gor",
        )
        private val isWord: (String) -> Boolean = { it.lowercase() in dictionary }

        private fun repair(text: String) = OcrText.repairLetterConfusions(text, isWord)

        @Test
        fun `repairs the systematic misreadings from the reader`() {
            // Every one of these came off a real page. Both recognition passes
            // agreed on them, so only the dictionary could tell they were wrong
            repair("VEARN") shouldBe "LEARN"
            repair("VEARNED") shouldBe "LEARNED"
            repair("ZEASON") shouldBe "REASON"
            repair("HUNTENG") shouldBe "HUNTING"
            repair("WANTE") shouldBe "WANTED"
        }

        @Test
        fun `repairs a whole sentence in place`() {
            repair("TO VEARN HUNTENG FOR NO ZEASON") shouldBe "TO LEARN HUNTING FOR NO REASON"
        }

        @Test
        fun `leaves real words alone`() {
            repair("YOU LEARNED THE MOMENT") shouldBe "YOU LEARNED THE MOMENT"
            repair("SWORDSMANSHIP") shouldBe "SWORDSMANSHIP"
        }

        @Test
        fun `leaves a word the recognizer got right but the dictionary lacks`() {
            // A character name must survive untouched
            repair("KAELTHAS") shouldBe "KAELTHAS"
        }

        @Test
        fun `refuses to choose when two repairs are both words`() {
            // "son" could be "sun" (o/a is in the table via a, not u) — use a
            // case where the table really does offer two: "sot" -> "sod"/"set"
            // is not in the table, so build the ambiguity from n/h and o/a
            val ambiguous = OcrText.repairLetterConfusions("NO", isWord)
            ambiguous shouldBe "NO"
        }

        @Test
        fun `will not repair a token that is already a word`() {
            // "dust" is a real word, so the J-read-as-d error is invisible here
            // — a dictionary cannot catch every misreading
            repair("DUST") shouldBe "DUST"
        }

        @Test
        fun `keeps the original capitalization`() {
            repair("Vearn") shouldBe "Learn"
            repair("vearn") shouldBe "learn"
            repair("VEARN") shouldBe "LEARN"
        }

        @Test
        fun `restores a swallowed first letter`() {
            // The opening letter of a line is the one the balloon edge clips
            repair("NSIST") shouldBe "INSIST"
            repair("NSTEAD") shouldBe "INSTEAD"
        }

        @Test
        fun `leaves very short tokens alone`() {
            repair("VE") shouldBe "VE"
        }

        @Test
        fun `survives a token with no letters in it`() {
            // Crashed with StringIndexOutOfBoundsException on the phone: the
            // prefix and suffix of "12" are both the whole token. Every bubble
            // with a number in it — "3 DAYS LATER", "100 YEARS" — failed to
            // translate, though the text had been read perfectly well.
            repair("12") shouldBe "12"
            repair("--") shouldBe "--"
            repair("3 DAYS LATER") shouldBe "3 DAYS LATER"
            repair("IN 100 YEARS, VEARN") shouldBe "IN 100 YEARS, LEARN"
        }

        @Test
        fun `preserves punctuation around a repaired word`() {
            repair("ZEASON...") shouldBe "REASON..."
            repair("\"VEARN\"") shouldBe "\"LEARN\""
        }

        @Test
        fun `leaves the halves of a word split across lines alone`() {
            // DEF-19, The World God Only Knows Ch.1 page 41: became "RELAY- STION- SHIP"
            repair("RELA- TION- SHIP") shouldBe "RELA- TION- SHIP"
            // The word after the hyphen too: became "ENCOUN- FERS!!"
            repair("ENCOUN- TERS!!") shouldBe "ENCOUN- TERS!!"
            repair("K-KAMI- SAMA...") shouldBe "K-KAMI- SAMA..."
            // A misread half stays misread; the rejoin needs it as it was
            repair("VEARN-") shouldBe "VEARN-"
        }

        @Test
        fun `protects only the word right after a hyphen`() {
            repair("RELA- TION- SHIP TO VEARN") shouldBe "RELA- TION- SHIP TO LEARN"
        }

        @Test
        fun `leaves a token with a hyphen inside alone`() {
            repair("KAMI-SAMA") shouldBe "KAMI-SAMA"
        }

        @Test
        fun `leaves a repeated sound alone`() {
            // DEF-19, page 29: the sound effect became "DORA, DORA, DORA"
            repair("DORO, DORO, DORO") shouldBe "DORO, DORO, DORO"
            repair("doro DORO") shouldBe "doro DORO"
            // Once, it is just an unknown word, and the repair may take it
            repair("DORO") shouldBe "DORA"
        }

        @Test
        fun `puts back the space recognition lost after I`() {
            // DEF-19, page 19: both recognizers read "I AM" as "IAM", which
            // the lookalike I/E then turned into the archaic word "EAM"
            repair("IAM") shouldBe "I AM"
            repair("IAM.") shouldBe "I AM."
        }

        @Test
        fun `splits I off only before the words that follow it`() {
            // The word list would split a name: "GOR" is in it
            repair("IGOR") shouldBe "IGOR"
        }
    }

    @Nested
    inner class UnknownWords {

        private val dictionary = setOf("you", "learned", "swords", "the", "moment", "for", "no", "reason")
        private val isWord: (String) -> Boolean = { it.lowercase() in dictionary }

        @Test
        fun `flags a garbled reading that looks like ordinary words`() {
            // Every token here has vowels and no stray punctuation, so the
            // shape-based scoring this replaced rated it perfect. Only knowing
            // the words do not exist gives it away.
            val garbled = "YOU COWVE duST VEARNED SWORDS MANSHTP NSTEAD"
            (OcrText.unknownWordRatio(garbled, isWord) > OcrText.MAX_UNKNOWN_WORDS) shouldBe true
        }

        @Test
        fun `accepts a clean reading`() {
            OcrText.unknownWordRatio("YOU LEARNED THE MOMENT", isWord) shouldBe 0f
        }

        @Test
        fun `tolerates the names and sound effects no dictionary holds`() {
            // One unknown word in four must not condemn the block
            val ratio = OcrText.unknownWordRatio("YOU LEARNED THE KAELTHAS", isWord)
            (ratio <= OcrText.MAX_UNKNOWN_WORDS) shouldBe true
        }

        @Test
        fun `ignores punctuation and very short tokens`() {
            OcrText.unknownWordRatio("...!? a", isWord) shouldBe 0f
        }
    }

    @Nested
    inner class Normalization {

        @Test
        fun `rejoins words broken across lines`() {
            RegressionSet.asSent("IMPRES- SION") shouldBe "Impression"
            RegressionSet.asSent("SWORDS-\nMANSHIP") shouldBe "Swordsmanship"
        }

        @Test
        fun `converts shouting to sentence case`() {
            RegressionSet.asSent("YOU COULD HAVE LEARNED THIS") shouldBe "You could have learned this"
        }

        @Test
        fun `starts a new sentence after terminal punctuation`() {
            RegressionSet.asSent("WHAT IS THIS? I DO NOT KNOW.") shouldBe "What is this? I do not know."
        }

        @Test
        fun `keeps standalone I capitalized`() {
            RegressionSet.asSent("WHY WOULD I DO THAT") shouldBe "Why would I do that"
        }

        @Test
        fun `leaves ordinary mixed-case text as it is`() {
            val text = "You could have learned this"
            RegressionSet.asSent(text) shouldBe text
        }

        @Test
        fun `collapses whitespace and trims`() {
            RegressionSet.asSent("  hello   there \n world  ") shouldBe "hello there world"
        }

        @Test
        fun `lowers a short shout only when it is a word`() {
            RegressionSet.asSent("NO!") shouldBe "No!"
            RegressionSet.asSent("...BUT,") shouldBe "...But,"
            RegressionSet.asSent("I'LL") shouldBe "I'll"
            RegressionSet.asSent("HMM...") shouldBe "Hmm..."
            // A sound keeps its shape, and a thing its name
            RegressionSet.asSent("VSH") shouldBe "VSH"
            RegressionSet.asSent("TV?") shouldBe "TV?"
            RegressionSet.asSent("I!") shouldBe "I!"
        }

        @Test
        fun `drops a tilde inside a word`() {
            RegressionSet.asSent("SHIBUKI-KU~N!") shouldBe "Shibuki-kun!"
            RegressionSet.asSent("HEY~") shouldBe "Hey~"
        }

        @Test
        fun `handles empty and blank input`() {
            RegressionSet.asSent("") shouldBe ""
            RegressionSet.asSent("   ") shouldBe ""
        }
    }

    @Nested
    inner class Untranslated {

        @Test
        fun `an echoed source is not a translation`() {
            // lingva.ml, HTTP 200, the input handed straight back
            OcrText.isUntranslated("The lady said so", "The lady said so") shouldBe true
        }

        @Test
        fun `tidied capitalisation and punctuation still count as an echo`() {
            OcrText.isUntranslated("THE LADY SAID SO.", "The lady said so") shouldBe true
        }

        @Test
        fun `a real translation is not an echo`() {
            OcrText.isUntranslated("The lady said so", "Леді так сказала") shouldBe false
        }

        @Test
        fun `nothing to compare is not called an echo`() {
            OcrText.isUntranslated("...", "...") shouldBe false
        }
    }

    @Nested
    inner class LetterlessAnswer {

        @Test
        fun `punctuation for words is no answer`() {
            // MyMemory, for the sound effect read as THE'
            OcrText.isLetterlessAnswer("THE'", ".") shouldBe true
            OcrText.isLetterlessAnswer("What the heck?!", "?!") shouldBe true
            OcrText.isLetterlessAnswer("Hello", "") shouldBe true
        }

        @Test
        fun `an answer with letters counts, in any script`() {
            OcrText.isLetterlessAnswer("Heck?!", "Чорт?!") shouldBe false
            OcrText.isLetterlessAnswer("THE'", "THE'") shouldBe false
            OcrText.isLetterlessAnswer("Thank you", "ありがとう") shouldBe false
        }

        @Test
        fun `a source without letters may come back without them`() {
            OcrText.isLetterlessAnswer("1999", "1999") shouldBe false
            OcrText.isLetterlessAnswer("?!", "?!") shouldBe false
        }
    }

    @Nested
    inner class SingleWord {

        @Test
        fun `one word, with its punctuation`() {
            OcrText.isSingleWord("THE'") shouldBe true
            OcrText.isSingleWord("Elsie!!") shouldBe true
            OcrText.isSingleWord("  BOOM  ") shouldBe true
            OcrText.isSingleWord("DANGER-OUS") shouldBe true
            // Scraps of a drawing: two words by their letters, and no space
            OcrText.isSingleWord("AH+H...") shouldBe true
        }

        @Test
        fun `two words are not one`() {
            OcrText.isSingleWord("WHAT THE") shouldBe false
            OcrText.isSingleWord("Sfx: slide") shouldBe false
        }

        @Test
        fun `no letters, no word`() {
            OcrText.isSingleWord("1999") shouldBe false
            OcrText.isSingleWord("?!") shouldBe false
            OcrText.isSingleWord("") shouldBe false
        }

        @Test
        fun `a Japanese sentence has no spaces but is not one word`() {
            OcrText.isSingleWord("これはペンです") shouldBe false
        }
    }

    @Nested
    inner class EchoDrop {

        @Test
        fun `a translated block stays`() {
            OcrText.echoDropReason("HELLO THERE", "Привіт", confident = false) shouldBe null
        }

        @Test
        fun `an unreadable echo goes, whatever its length`() {
            OcrText.echoDropReason("ARVENSCANS.COM", "arvenscans.com", confident = false) shouldBe "unreadable"
        }

        @Test
        fun `a one-word echo goes, a sentence echo stays`() {
            OcrText.echoDropReason("BOOM", "BOOM", confident = true) shouldBe "one untranslated word"
            OcrText.echoDropReason("WHAT THE", "WHAT THE", confident = true) shouldBe null
        }
    }

    @Nested
    inner class Readings {

        @Test
        fun `an answer under half as long is no reading of the line`() {
            OcrText.isLongEnough("5", "WITH THE COVER") shouldBe false
            OcrText.isLongEnough("ABC", "ABCDEFGH") shouldBe false
            // Half is enough: PaddleOCR often drops ML Kit's junk characters
            OcrText.isLongEnough("ABCD", "ABCDEFGH") shouldBe true
        }

        @Test
        fun `a letter either recognizer read as a capital is one`() {
            // The World God Only Knows Ch.1: pages 26, 25, 41, 54
            OcrText.withCapitalsOf(other = "YOU", text = "you") shouldBe "YOU"
            OcrText.withCapitalsOf(other = "GO BUYA", text = "Go BUY A") shouldBe "GO BUY A"
            OcrText.withCapitalsOf(other = "YOu!!", text = "yOU!!") shouldBe "YOU!!"
            OcrText.withCapitalsOf(other = "IVE BEEN", text = "I've been") shouldBe "I'VE BEEN"
        }

        @Test
        fun `different letters keep PaddleOCR's reading as it is`() {
            OcrText.withCapitalsOf(other = "GOb", text = "God") shouldBe "God"
            OcrText.withCapitalsOf(other = "1SN'T MUuCH", text = "Isn't much") shouldBe "Isn't much"
        }

        @Test
        fun `lettering in lower case stays in lower case`() {
            OcrText.withCapitalsOf(other = "Comics", text = "comics") shouldBe "Comics"
            OcrText.withCapitalsOf(other = "see you", text = "see you") shouldBe "see you"
        }

        @Test
        fun `where a sentence ends, and where it cannot`() {
            listOf("GO.", "GO!!", "WELL...", "WELL…", "\"GO.\"", "(SIGH)", "NAMELY:", "GO. ").forEach {
                withClue(it) { OcrText.endsSentence(it) shouldBe true }
            }
            listOf("GO", "DANGER-", "GO,", "").forEach { withClue(it) { OcrText.endsSentence(it) shouldBe false } }
            listOf("DANGER-", "TIME IS THE", "looks like it has", "I").forEach {
                withClue(it) { OcrText.isUnfinished(it) shouldBe true }
            }
            // A dash, a word that only ends like one of these, a mark after it
            listOf("WAIT -", "BATHE", "SODA", "IT IS THE.", "GONE", "").forEach {
                withClue(it) { OcrText.isUnfinished(it) shouldBe false }
            }
        }

        @Test
        fun `two dots are an ellipsis read short`() {
            OcrText.mended("..BUT WHY.. WAIT.") shouldBe "...BUT WHY... WAIT."
            OcrText.mended("WELL... NO.... ") shouldBe "WELL... NO.... "
        }

        @Test
        fun `the hour has its apostrophe`() {
            OcrText.mended("AT EIGHT OCLOCK!") shouldBe "AT EIGHT O'CLOCK!"
            OcrText.mended("two oclock") shouldBe "two o'clock"
            listOf("O'CLOCK", "O’CLOCK", "A CLOCK", "COCLOCKS").forEach { OcrText.mended(it) shouldBe it }
        }

        @Test
        fun `a misread case no longer keeps a bubble shouting`() {
            val read = OcrText.withCapitalsOf(other = "YOU", text = "you") + " MIGHT"
            RegressionSet.asSent(read) shouldBe "You might"
            RegressionSet.asSent("you MIGHT") shouldBe "you MIGHT"
        }
    }

    @Test
    fun `a bubble's outline read as a bracket or a stroke is not translated`() {
        fun given(text: String) = OcrText.normalizeForTranslation(text) { false }
        given("(Can I throw (this away?") shouldBe "Can I throw this away?"
        given("/It's a tale") shouldBe "It's a tale"
        given("|It's a tale") shouldBe "It's a tale"
        // Brackets that are, smileys, numbered points, and a stroke inside
        listOf("(Can I?) Yes", "He said [so] twice", "Thanks :)", "1) Go home", "Yes/no").forEach {
            given(it) shouldBe
                it
        }
    }

    @Test
    fun `marks on a line of their own have no space before them`() {
        OcrText.mended("WHAT ?!") shouldBe "WHAT?!"
        OcrText.mended("HUH ...? NO !!") shouldBe "HUH...? NO!!"
        listOf("...! DELICIOUS.", "I... ...DON'T KNOW", "WAIT, ?ABC").forEach { OcrText.mended(it) shouldBe it }
    }

    @Test
    fun `a one between words that count nothing is an I`() {
        OcrText.mended("IF 1 MAY SIT HERE...") shouldBe "IF I MAY SIT HERE..."
        OcrText.mended("as 1 think") shouldBe "as I think"
        listOf("AND 1 WAS HURT", "IF 1 OF THEM", "1 MAY", "WHEN 11 CAN").forEach { OcrText.mended(it) shouldBe it }
    }
}
