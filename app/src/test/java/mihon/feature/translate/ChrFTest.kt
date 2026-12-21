package mihon.feature.translate

import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode

/**
 * The port against sacrebleu's own expectations (`test/test_chrf.py` on
 * master, read 2026-12-21): corpus chrF with char order 6, word order 0 and
 * beta 3, in its three modes, and sentence chrF with beta 2. sacrebleu tests
 * no word order 2, so chrF++ is checked on values sacrebleu 2.4.3 computed.
 */
@Execution(ExecutionMode.CONCURRENT)
class ChrFTest {

    private fun corpus(metric: ChrF, hypotheses: List<String>, references: List<String>) =
        metric.corpus(hypotheses, references)

    @Nested
    inner class EpsSmoothing {
        // sacrebleu's test_cases: >= 2.0.0, eps smoothing as chrF++.py and NLTK
        private val chrf = ChrF(charOrder = 6, wordOrder = 0, beta = 3.0, epsSmoothing = true)

        @Test
        fun `nothing shared scores zero`() {
            corpus(chrf, listOf("abcdefg"), listOf("hijklmnop")) shouldBe (0.0 plusOrMinus 1e-4)
            corpus(chrf, listOf("a"), listOf("b")) shouldBe (0.0 plusOrMinus 1e-4)
            corpus(chrf, listOf(""), listOf("b")) shouldBe (0.0 plusOrMinus 1e-4)
            corpus(chrf, listOf(""), listOf("ref")) shouldBe (0.0 plusOrMinus 1e-4)
            corpus(chrf, listOf(""), listOf("reference")) shouldBe (0.0 plusOrMinus 1e-4)
        }

        @Test
        fun `short segments`() {
            corpus(chrf, listOf("aa"), listOf("ab")) shouldBe (8.3333 plusOrMinus 1e-4)
            corpus(chrf, listOf("a", "b"), listOf("a", "c")) shouldBe (8.3333 plusOrMinus 1e-4)
            corpus(chrf, listOf("a"), listOf("a")) shouldBe (16.6667 plusOrMinus 1e-4)
            corpus(chrf, listOf("a b c"), listOf("a b c")) shouldBe (50.0 plusOrMinus 1e-4)
            corpus(chrf, listOf("a b c"), listOf("abc")) shouldBe (50.0 plusOrMinus 1e-4)
        }

        @Test
        fun `whole sentences`() {
            corpus(
                chrf,
                listOf(
                    " risk assessment must be made of those who are qualified and expertise in the sector - these are the scientists .",
                ),
                listOf(
                    "risk assessment has to be undertaken by those who are qualified and expert in that area - that is the scientists .",
                ),
            ) shouldBe (63.361730 plusOrMinus 1e-4)
            corpus(
                chrf,
                listOf(" Die    Beziehung zwischen  Obama und Netanjahu ist nicht gerade  freundlich. "),
                listOf("Das Verhältnis zwischen Obama und Netanyahu ist nicht gerade freundschaftlich."),
            ) shouldBe (64.1302698 plusOrMinus 1e-4)
            corpus(
                chrf,
                listOf("Niemand hat die Absicht, eine Mauer zu errichten"),
                listOf("Niemand hat die Absicht, eine Mauer zu errichten"),
            ) shouldBe (100.0 plusOrMinus 1e-4)
        }
    }

    @Nested
    inner class EffectiveOrder {
        // sacrebleu's test_cases_effective_order: the default, and the mode this repo scores with
        private val chrf = ChrF(charOrder = 6, wordOrder = 0, beta = 3.0)

        @Test
        fun `sacrebleu's cases`() {
            corpus(chrf, listOf("a"), listOf("a")) shouldBe (100.0 plusOrMinus 1e-4)
            corpus(chrf, listOf(""), listOf("reference")) shouldBe (0.0 plusOrMinus 1e-4)
            corpus(chrf, listOf("a b c"), listOf("a b c")) shouldBe (100.0 plusOrMinus 1e-4)
            corpus(chrf, listOf("a b c"), listOf("abc")) shouldBe (100.0 plusOrMinus 1e-4)
            corpus(chrf, listOf(""), listOf("c")) shouldBe (0.0 plusOrMinus 1e-4)
            corpus(chrf, listOf("a", "b"), listOf("a", "c")) shouldBe (50.0 plusOrMinus 1e-4)
            corpus(chrf, listOf("aa"), listOf("ab")) shouldBe (25.0 plusOrMinus 1e-4)
        }
    }

    @Nested
    inner class KeepWhitespace {
        // sacrebleu's test_cases_keep_whitespace (remove_whitespace=False)
        private val chrf = ChrF(charOrder = 6, wordOrder = 0, beta = 3.0, whitespace = true)

        @Test
        fun `sacrebleu's cases`() {
            corpus(
                chrf,
                listOf("Die Beziehung zwischen Obama und Netanjahu ist nicht gerade freundlich."),
                listOf("Das Verhältnis zwischen Obama und Netanyahu ist nicht gerade freundschaftlich."),
            ) shouldBe (67.3481606 plusOrMinus 1e-4)
            corpus(
                chrf,
                listOf(
                    "risk assessment must be made of those who are qualified and expertise in the sector - these are the scientists .",
                ),
                listOf(
                    "risk assessment has to be undertaken by those who are qualified and expert in that area - that is the scientists .",
                ),
            ) shouldBe (65.2414427 plusOrMinus 1e-4)
        }
    }

    @Nested
    inner class SentenceLevel {
        // sacrebleu's test_chrf_sentence_level: sentence_chrf's defaults
        // (word order 0, beta 2) with eps smoothing
        private val chrf = ChrF(charOrder = 6, wordOrder = 0, beta = 2.0, epsSmoothing = true)

        @Test
        fun `sacrebleu's cases`() {
            chrf.sentence(
                "Co nás nejvíc trápí, protože lékaři si vybírají, kdo bude žít a kdo zemře.",
                "Nejvíce smutní jsme z toho, že musíme rozhodovat o tom, kdo bude žít a kdo zemře.",
            ) shouldBe (39.14078509 plusOrMinus 1e-4)
            chrf.sentence(
                "Nebo prostě nemají vybavení, které by jim pomohlo, uvedli lékaři.",
                "A někdy nemáme ani potřebný materiál, abychom jim pomohli, popsali lékaři.",
            ) shouldBe (31.22557079 plusOrMinus 1e-4)
            chrf.sentence(
                "Lapali po dechu, jejich životy skončily dřív, než skutečně začaly.",
                "Lapali po dechu a pak jejich život skončil - dřív, než skutečně mohl začít, připomněli.",
            ) shouldBe (57.15704367 plusOrMinus 1e-4)
        }
    }

    @Nested
    inner class ChrFPlusPlus {
        // The defaults: char order 6, word order 2, beta 2. Expected values
        // from sacrebleu 2.4.3, CHRF(word_order=2).sentence_score / corpus_score
        private val chrf = ChrF()

        @Test
        fun `Ukrainian sentences`() {
            chrf.sentence(
                "Дякую, що погодилися на контракт, Камі-сама!!",
                "Дякую, що уклали контракт, Камі-сама!!",
            ) shouldBe (73.27477617134589 plusOrMinus 1e-9)
            chrf.sentence("Треба піти купити гру.", "Мені варто піти купити гру.") shouldBe
                (61.67041499958531 plusOrMinus 1e-9)
        }

        @Test
        fun `word n-grams tell apart texts the characters cannot`() {
            ChrF(wordOrder = 0).sentence("ab c", "a bc") shouldBe (100.0 plusOrMinus 1e-9)
            chrf.sentence("ab c", "a bc") shouldBe (60.0 plusOrMinus 1e-9)
        }

        @Test
        fun `a word loses one punctuation mark, the last first`() {
            chrf.sentence("hi!", "hi !") shouldBe (100.0 plusOrMinus 1e-9)
            // sacrebleu issue 124: "(hi)" becomes "(hi" and ")"
            chrf.sentence("(hi)", "( hi )") shouldBe (72.76119402985076 plusOrMinus 1e-9)
        }

        @Test
        fun `a corpus sums its segments' counts`() {
            chrf.corpus(
                listOf(
                    "Дякую, що погодилися на контракт, Камі-сама!!",
                    "Треба піти купити гру.",
                    "ab c",
                    "(hi)",
                    "The cat sat on the mat.",
                ),
                listOf(
                    "Дякую, що уклали контракт, Камі-сама!!",
                    "Мені варто піти купити гру.",
                    "a bc",
                    "( hi )",
                    "The cat is on the mat.",
                ),
            ) shouldBe (67.18739027417885 plusOrMinus 1e-9)
            chrf.sentence("The cat sat on the mat.", "The cat is on the mat.") shouldBe
                (69.43695278069349 plusOrMinus 1e-9)
        }

        @Test
        fun `case counts unless lowercased`() {
            chrf.sentence("ДЯКУЮ, КАМІ-САМА!!", "Дякую, Камі-сама!!") shouldBe (12.224264705882353 plusOrMinus 1e-9)
            ChrF(lowercase = true).sentence("ДЯКУЮ, КАМІ-САМА!!", "Дякую, Камі-сама!!") shouldBe
                (100.0 plusOrMinus 1e-9)
        }

        @Test
        fun `the same text scores 100, nothing shared 0`() {
            chrf.sentence("Привіт, світе!", "Привіт, світе!") shouldBe (100.0 plusOrMinus 1e-9)
            chrf.sentence("абв", "где") shouldBe (0.0 plusOrMinus 1e-9)
            chrf.sentence("", "що") shouldBe (0.0 plusOrMinus 1e-9)
        }
    }
}
