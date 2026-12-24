package mihon.feature.translate

import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import kotlin.random.Random

class MasksTest {

    /** Pixel by pixel, from the first of each piece in the order they are read in. */
    private fun piecesOf(mask: BooleanArray, width: Int, height: Int): Pair<List<Int>, List<TextBox>> {
        val of = MutableList(mask.size) { -1 }
        val boxes = mutableListOf<TextBox>()
        for (start in mask.indices) {
            if (!mask[start] || of[start] >= 0) continue
            val piece = mutableListOf(start)
            of[start] = boxes.size
            var next = 0
            while (next < piece.size) {
                val at = piece[next++]
                for (y in at / width - 1..at / width + 1) {
                    for (x in at % width - 1..at % width + 1) {
                        if (x !in 0 until width || y !in 0 until height) continue
                        val other = y * width + x
                        if (!mask[other] || of[other] >= 0) continue
                        of[other] = boxes.size
                        piece += other
                    }
                }
            }
            boxes += TextBox(
                piece.minOf { it % width },
                piece.minOf { it / width },
                piece.maxOf { it % width } + 1,
                piece.maxOf { it / width } + 1,
            )
        }
        return of to boxes
    }

    @Test
    fun `pieces are what touches, corners too, in the order they are read in`() {
        val random = Random(7)
        repeat(1500) { round ->
            val width = random.nextInt(1, 40)
            val height = random.nextInt(1, 40)
            val share = random.nextDouble()
            val mask = BooleanArray(width * height) { random.nextDouble() < share }
            val (of, boxes) = piecesOf(mask, width, height)
            withClue("mask $round, $width x $height, $share of it set") {
                val pieces = Masks.pieces(mask, width, height)
                (pieces.of.toList() == of) shouldBe true
                (pieces.boxes == boxes) shouldBe true
            }
        }
        Masks.pieces(BooleanArray(12), 4, 3).boxes.shouldBeEmpty()
    }
}
