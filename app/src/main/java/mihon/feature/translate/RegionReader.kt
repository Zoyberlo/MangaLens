package mihon.feature.translate

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The PP-OCRv6 small detection model behind [PaddleTextDetector]: where on a page
 * there are lines of text, whatever they say. It finds a few that ML Kit misses,
 * and misses a few that ML Kit finds, so it only helps (`decisions.md`). No
 * Android in it: `RegionPagesTest` runs it on the JVM.
 */
class RegionReader(model: ByteArray) {

    private val environment = OrtEnvironment.getEnvironment()
    private val session: OrtSession = environment.createSession(
        model,
        OrtSession.SessionOptions().apply {
            // As for the lines ([lineReaderOptions]); a page's size comes again and again, so its plan is kept
            setCPUArenaAllocator(false)
            setIntraOpNumThreads(THREADS)
            // The numbers next to zero cost time and change nothing
            addConfigEntry("session.set_denormal_as_zero", "1")
        },
    )

    /** The lines of text on [page], in its pixels; their corners may lie past its edges. */
    fun find(page: Pixels): List<TextRegion> =
        TextRegions.withoutDoubles(piecesOf(page.width, page.height).flatMap { read(page, it) })

    private fun read(page: Pixels, rows: IntRange): List<TextRegion> {
        val height = rows.last - rows.first + 1
        // By its height, not its longer side: that keeps the small captions of a spread readable.
        // Never larger: it finds no more, and a few lines selected by hand would take as long as a page
        val scale = minOf(1f, HEIGHT.toFloat() / height, MAX_WIDTH.toFloat() / page.width)
        val toHeight = toStride(height * scale)
        val toWidth = toStride(page.width * scale)
        val input = ByteBuffer.allocateDirect(3 * toWidth * toHeight * Float.SIZE_BYTES)
            .order(ByteOrder.nativeOrder()).asFloatBuffer()
        val piece = if (height == page.height) {
            page
        } else {
            page.crop(TextBox(0, rows.first, page.width, rows.last + 1))
        }
        val pixels = piece.resizedBilinear(toWidth, toHeight).pixels
        for (channel in 0 until 3) {
            // Blue first
            val shift = 8 * channel
            val levels = FloatArray(256) { (it / 255f - MEAN[channel]) / SPREAD[channel] }
            for (pixel in pixels) input.put(levels[pixel shr shift and 0xFF])
        }
        input.rewind()
        val shape = longArrayOf(1, 3, toHeight.toLong(), toWidth.toLong())
        val map = OnnxTensor.createTensor(environment, input, shape).use { tensor ->
            session.run(mapOf(session.inputNames.first() to tensor)).use { result ->
                FloatArray(toWidth * toHeight).also { (result[0] as OnnxTensor).floatBuffer.get(it) }
            }
        }
        val regions = TextRegions.decode(
            map,
            toWidth,
            toHeight,
            scaleX = page.width.toFloat() / toWidth,
            scaleY = height.toFloat() / toHeight,
        )
        if (rows.first == 0) return regions
        return regions.map { region ->
            TextRegion(region.corners.mapIndexed { i, at -> if (i % 2 == 0) at else at + rows.first }, region.score)
        }
    }

    companion object {
        private const val THREADS = 4
        private const val HEIGHT = 1280
        private const val MAX_WIDTH = 2048
        private const val STRIDE = 32
        private const val MIN_PIECE_PX = 2560
        private const val OVERLAP_PX = 200

        // ImageNet's, in the order the model was given them
        private val MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
        private val SPREAD = floatArrayOf(0.229f, 0.224f, 0.225f)

        private fun toStride(size: Float) = ((size / STRIDE).roundToInt() * STRIDE).coerceAtLeast(STRIDE)

        /**
         * The rows of each piece a [width] × [height] picture is read in. A page
         * goes in whole: at a seam lines come out double and words split. Only a
         * long strip is cut, and not by the app, which reads it in bands no higher.
         */
        internal fun piecesOf(width: Int, height: Int): List<IntRange> {
            val largest = max(MIN_PIECE_PX, (1.5 * width).toInt())
            if (height <= 2 * width || height <= largest) return listOf(0 until height)
            val count = ceil((height - OVERLAP_PX).toDouble() / (largest - OVERLAP_PX)).toInt()
            val step = (height - largest).toDouble() / (count - 1)
            return List(count) { (it * step).toInt().let { top -> top until top + largest } }
        }
    }
}
