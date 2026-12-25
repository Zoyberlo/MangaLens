package mihon.feature.translate

import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

class MasksTest {

    /** Pixel by pixel, from the first of each piece in the order they are read in; [byCorners]: touching there counts. */
    private fun piecesOf(
        mask: BooleanArray,
        width: Int,
        height: Int,
        byCorners: Boolean = true,
    ): Pair<List<Int>, List<TextBox>> {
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
                        if (!byCorners && x != at % width && y != at / width) continue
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

    /** On masks of all sizes, from nearly empty to nearly full. */
    private fun onMasks(check: (mask: BooleanArray, width: Int, height: Int) -> Unit) {
        val random = Random(7)
        repeat(1500) { round ->
            val width = random.nextInt(1, 40)
            val height = random.nextInt(1, 40)
            val share = random.nextDouble()
            val mask = BooleanArray(width * height) { random.nextDouble() < share }
            withClue("mask $round, $width x $height, $share of it set") { check(mask, width, height) }
        }
    }

    @Test
    fun `pieces are what touches, corners too, in the order they are read in`() {
        onMasks { mask, width, height ->
            val (of, boxes) = piecesOf(mask, width, height)
            val pieces = Masks.pieces(mask, width, height)
            (pieces.of.toList() == of) shouldBe true
            (pieces.boxes == boxes) shouldBe true
        }
        Masks.pieces(BooleanArray(12), 4, 3).boxes.shouldBeEmpty()
    }

    @Test
    fun `the largest piece is the first of those as large, and corners don't join it`() {
        onMasks { mask, width, height ->
            val (of, boxes) = piecesOf(mask, width, height, byCorners = false)
            val largest = boxes.indices.maxByOrNull { piece -> of.count { it == piece } }
            Masks.largestPiece(mask, width, height)?.toList() shouldBe largest?.let { best -> of.map { it == best } }
        }
    }

    @Test
    fun `holes are what the edge does not reach`() {
        onMasks { mask, width, height ->
            val gaps = BooleanArray(mask.size) { !mask[it] }
            val (of, boxes) = piecesOf(gaps, width, height, byCorners = false)
            val isHole = boxes.map { it.left > 0 && it.top > 0 && it.right < width && it.bottom < height }
            val filled = mask.indices.map { mask[it] || isHole[of[it]] }
            (Masks.filled(mask, width, height).toList() == filled) shouldBe true
        }
    }

    @Test
    fun `distances made in bands are right as far as they are asked for, and more beyond`() {
        onMasks { mask, width, height ->
            for (edgeCounts in listOf(false, true)) {
                val right = Masks.distances(mask, width, height, edgeCounts)
                for (most in listOf(0, 1400, 3000, 9000)) {
                    val banded = Masks.distancesUpTo(most, mask, width, height, edgeCounts)
                    right.indices.all { if (right[it] <= most) banded[it] == right[it] else banded[it] > most } shouldBe
                        true
                }
            }
        }
    }

    @Test
    fun `a mask grows to every side, corners too`() {
        onMasks { mask, width, height ->
            for (by in 1..3) {
                val grown = mask.indices.map { at ->
                    val (x, y) = at % width to at / width
                    (max(y - by, 0)..min(y + by, height - 1)).any { ny ->
                        (max(x - by, 0)..min(x + by, width - 1)).any { nx -> mask[ny * width + nx] }
                    }
                }
                (Masks.grown(mask, width, height, by).toList() == grown) shouldBe true
            }
        }
    }
}
