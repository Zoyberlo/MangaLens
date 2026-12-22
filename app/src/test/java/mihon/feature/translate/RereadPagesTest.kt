package mihon.feature.translate

import io.kotest.matchers.shouldBe
import mihon.feature.translate.debug.FixtureJson
import mihon.feature.translate.debug.TranslationTrace
import mihon.feature.translate.debug.toFixtureJson
import mihon.feature.translate.debug.toTextBox
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfSystemProperty
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.floor

/**
 * Reads every line of the regression set again from the local page images,
 * with the app's models, crops and decoding, and writes both recognizers'
 * readings into the fixtures. ML Kit's boxes and readings stay as captured: it
 * has no JVM version. On demand only (`-PtranslationReread` with the init
 * script `translation-live.init.gradle.kts`, which also brings the desktop ONNX
 * Runtime); how to run it: `.agent/processes/verify.md`.
 */
@EnabledIfSystemProperty(named = "translation.reread", matches = "true")
class RereadPagesTest {

    @Test
    fun `read the page images again and store the readings`() {
        val assets = File("src/main/assets")
        val paddle = PaddleReader(
            File(assets, "paddle_rec_en.onnx").readBytes(),
            File(assets, "paddle_rec_en_dict.txt").readLines(),
        )
        val second = OpenOcrReader(File(assets, "openocr_rec.onnx").readBytes())
        var paddleMs = 0L
        var secondMs = 0L
        var changed = 0
        val pages = RegressionSet.storedFixtures.mapNotNull { (name, trace) ->
            RegressionSet.pageImage(name)?.let { Triple(name, trace, ImageIO.read(it)) }
        }
        assumeTrue(pages.isNotEmpty(), "no page images in ${RegressionSet.pageFolder.path}")
        pages.forEach { (name, trace, image) ->
            val crops = trace.lines.map { line ->
                checkNotNull(OcrLayout.lineCrop(line.box.toTextBox(), image.width, image.height)).let {
                    LinePixels(
                        image.getRGB(it.left, it.top, it.width, it.height, null, 0, it.width),
                        it.width,
                        it.height,
                    )
                }
            }
            var started = System.nanoTime()
            val firsts = crops.map { crop ->
                val width = PaddleReader.widthFor(crop.width, crop.height)
                paddle.read(crop.resizedBilinear(width, PaddleReader.HEIGHT), width).takeIf { it.text.isNotBlank() }
            }
            paddleMs += (System.nanoTime() - started) / 1_000_000
            started = System.nanoTime()
            // The doubtful lines together, as the app reads them: a line's
            // neighbours in a batch can change it a little. Then the others
            val (doubtful, sure) = crops.indices.partition { index ->
                val reading = firsts[index]
                reading != null &&
                    trace.lines[index].copy(paddle = reading.text, confidence = reading.confidence)
                        .isDoubtful(RegressionSet.words::contains)
            }
            val seconds = listOf(doubtful, sure)
                .flatMap { group -> group.zip(second.read(group.map(crops::get))) }.toMap()
            secondMs += (System.nanoTime() - started) / 1_000_000
            val lines = trace.lines.mapIndexed { index, line ->
                if (line.paddle != firsts[index]?.text) {
                    changed++
                    println("$name line $index: PaddleOCR '${line.paddle}' as stored, '${firsts[index]?.text}' now")
                }
                line.copy(
                    paddle = firsts[index]?.text,
                    confidence = firsts[index]?.confidence,
                    second = seconds[index]?.text?.takeIf { it.isNotBlank() },
                )
            }
            val read = trace.copy(readingsVersion = CtcDecoder.READINGS_VERSION, lines = lines)
            FixtureJson.decodeFromString(TranslationTrace.serializer(), read.toFixtureJson()) shouldBe read
            File(RegressionSet.fixtureFolder, "$name.json").writeText(read.toFixtureJson())
        }
        val count = pages.sumOf { it.second.lines.size }
        println(
            "Read $count lines on ${pages.size} pages: PaddleOCR ${paddleMs / count} ms a line, " +
                "the second reader ${secondMs / count}; $changed PaddleOCR readings differ from those stored",
        )
    }

    /** As `Bitmap.scale` does it on the phone: each pixel from the nearest four. */
    private fun LinePixels.resizedBilinear(toWidth: Int, toHeight: Int): IntArray {
        fun weight(index: Int, from: Int, to: Int): Triple<Int, Int, Float> {
            val at = (index + 0.5f) * from / to - 0.5f
            val low = floor(at).toInt()
            return Triple(low.coerceIn(0, from - 1), (low + 1).coerceIn(0, from - 1), at - low)
        }
        return IntArray(toWidth * toHeight) { index ->
            val (left, right, across) = weight(index % toWidth, width, toWidth)
            val (top, bottom, down) = weight(index / toWidth, height, toHeight)
            fun level(shift: Int): Int {
                fun at(x: Int, y: Int) = (pixels[y * width + x] shr shift and 0xFF).toFloat()
                val upper = at(left, top) * (1 - across) + at(right, top) * across
                val lower = at(left, bottom) * (1 - across) + at(right, bottom) * across
                return (upper * (1 - down) + lower * down + 0.5f).toInt().coerceIn(0, 255)
            }
            (0xFF shl 24) or (level(16) shl 16) or (level(8) shl 8) or level(0)
        }
    }
}
