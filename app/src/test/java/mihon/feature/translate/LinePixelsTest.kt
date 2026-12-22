package mihon.feature.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode
import java.util.zip.CRC32

/**
 * The bicubic resize against Pillow 13's own output for the same made-up
 * pictures (`Image.resize(size, Image.Resampling.BICUBIC)`, CRC-32 of its RGB
 * bytes): one enlarged, one shrunk, one stretched.
 */
@Execution(ExecutionMode.CONCURRENT)
class LinePixelsTest {

    private fun picture(width: Int, height: Int): LinePixels {
        val pixels = IntArray(width * height) { index ->
            val x = index % width
            val y = index / width
            val r = (x * 37 + y * 11) % 256
            val g = (x * x + y * 29) % 256
            val b = (x * 5 + y * y * 7 + 90) % 256
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        return LinePixels(pixels, width, height)
    }

    private fun crcOf(width: Int, height: Int, toWidth: Int): Long {
        val resized = picture(width, height).resizedBicubic(toWidth, 32)
        val bytes = resized.pixels.flatMap { listOf((it shr 16).toByte(), (it shr 8).toByte(), it.toByte()) }
        return CRC32().apply { update(bytes.toByteArray()) }.value
    }

    @Test
    fun `resizes as Pillow does, to the last bit`() {
        crcOf(23, 9, toWidth = 64) shouldBe 1932779097L
        crcOf(200, 40, toWidth = 64) shouldBe 1016859260L
        crcOf(90, 21, toWidth = 128) shouldBe 740312128L
    }
}
