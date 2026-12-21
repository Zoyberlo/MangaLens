package mihon.feature.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode

/**
 * A page's blocks go to Google in one request and come back as one answer: a
 * wrong split would put one bubble's translation in another's box.
 */
@Execution(ExecutionMode.CONCURRENT)
class GoogleBatchTest {

    @Nested
    inner class JoinAndSplit {

        @Test
        fun `texts come back in their order`() {
            val texts = listOf("Heck?!", "Please be careful!!", "Girls.")
            GoogleBatch.join(texts) shouldBe "Heck?!\nPlease be careful!!\nGirls."
            GoogleBatch.split("Чорт?!\nБудь ласка, будьте обережні!!\nдівчата", 3) shouldBe
                listOf("Чорт?!", "Будь ласка, будьте обережні!!", "дівчата")
        }

        @Test
        fun `a different number of lines is no split at all`() {
            GoogleBatch.split("Чорт?! Будь ласка, будьте обережні!!\nдівчата", 3) shouldBe null
            GoogleBatch.split("Чорт?!\n\nБудь ласка\nдівчата", 3) shouldBe null
        }

        @Test
        fun `a blank line is no translation for its text`() {
            GoogleBatch.split("Чорт?!\n  \nдівчата", 3) shouldBe listOf("Чорт?!", null, "дівчата")
        }

        @Test
        fun `spaces Google leaves around a line are dropped`() {
            GoogleBatch.split(" Чорт?! \nдівчата ", 2) shouldBe listOf("Чорт?!", "дівчата")
        }

        @Test
        fun `one text is one line`() {
            GoogleBatch.split("Чорт?!", 1) shouldBe listOf("Чорт?!")
        }
    }

    @Nested
    inner class Chunks {

        @Test
        fun `a page that fits goes in one request`() {
            GoogleBatch.chunks(listOf("a", "bb", "ccc")) shouldBe listOf(listOf(0, 1, 2))
        }

        @Test
        fun `the character cap counts the separators`() {
            // 4 + 1 + 4 = 9 fits in 9; a third text would make 14
            GoogleBatch.chunks(listOf("aaaa", "bbbb", "cccc"), maxChars = 9) shouldBe
                listOf(listOf(0, 1), listOf(2))
        }

        @Test
        fun `a text too long on its own goes alone, in its place`() {
            GoogleBatch.chunks(listOf("a", "b".repeat(20), "c"), maxChars = 10) shouldBe
                listOf(listOf(0), listOf(1), listOf(2))
        }

        @Test
        fun `Japanese is capped by its encoded size before its characters`() {
            // Nine bytes a character once encoded: 100 characters are 900
            val line = "あ".repeat(100)
            GoogleBatch.chunks(List(3) { line }, maxChars = 1500, maxEncodedBytes = 2000) shouldBe
                listOf(listOf(0, 1), listOf(2))
        }

        @Test
        fun `no texts, no requests`() {
            GoogleBatch.chunks(emptyList()) shouldBe emptyList()
        }
    }

    @Nested
    inner class EncodedLength {

        @Test
        fun `unreserved ASCII is one byte, anything else three per UTF-8 byte`() {
            GoogleBatch.encodedLength("Ab1-._~") shouldBe 7
            GoogleBatch.encodedLength(" ") shouldBe 3
            GoogleBatch.encodedLength("\n") shouldBe 3
            GoogleBatch.encodedLength("é") shouldBe 6
            GoogleBatch.encodedLength("あ") shouldBe 9
        }
    }
}
