package mihon.feature.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode
import java.util.zip.CRC32

/**
 * The bicubic resize is held against Pillow 13's own output for the same made-up
 * pictures (`Image.resize(size, Image.Resampling.BICUBIC)`, CRC-32 of its RGB
 * bytes): one enlarged, one shrunk, one stretched.
 */
@Execution(ExecutionMode.CONCURRENT)
class PixelsTest {

    private fun picture(width: Int, height: Int): Pixels {
        val pixels = IntArray(width * height) { index ->
            val x = index % width
            val y = index / width
            val r = (x * 37 + y * 11) % 256
            val g = (x * x + y * 29) % 256
            val b = (x * 5 + y * y * 7 + 90) % 256
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        return Pixels(pixels, width, height)
    }

    private fun crcOf(width: Int, height: Int, toWidth: Int): Long {
        val resized = picture(width, height).resizedBicubic(toWidth, 32)
        val bytes = resized.pixels.flatMap { listOf((it shr 16).toByte(), (it shr 8).toByte(), it.toByte()) }
        return CRC32().apply { update(bytes.toByteArray()) }.value
    }

    @Test
    fun `cuts out a box`() {
        val cut = picture(23, 9).crop(TextBox(4, 2, 7, 4))
        cut.width shouldBe 3
        cut.height shouldBe 2
        cut.pixels.toList() shouldBe (2..3).flatMap { y -> (4..6).map { x -> picture(23, 9).pixels[y * 23 + x] } }
    }

    @Test
    fun `lays a column read from the bottom up flat`() {
        // Black, but for the pixel the text starts at, at the column's foot
        val page = IntArray(60 * 200).also { it[150 * 60 + 22] = 0xFFFFFF }
        // Its text's top left is the column's bottom left: 20 px tall, 120 long
        val flat = Pixels(page, 60, 200).straightened(listOf(20f, 160f, 20f, 40f, 40f, 40f, 40f, 160f))!!
        flat.width shouldBe 120 + 2 * 11
        flat.height shouldBe 20 + 2 * 3
        val brightest = flat.pixels.indices.maxBy { flat.pixels[it] and 0xFF }
        // 10 up from the foot is 10 along the line, 2 in from its left is 2 down
        brightest % flat.width shouldBe 11 + 10
        brightest / flat.width shouldBe 3 + 2
    }

    @Test
    fun `corners on one spot give nothing`() {
        picture(23, 9).straightened(listOf(5f, 5f, 5f, 5f, 5f, 5f, 5f, 5f)) shouldBe null
    }

    @Test
    fun `resizes as Pillow does, to the last bit`() {
        crcOf(23, 9, toWidth = 64) shouldBe 1932779097L
        crcOf(200, 40, toWidth = 64) shouldBe 1016859260L
        crcOf(90, 21, toWidth = 128) shouldBe 740312128L
    }
}
