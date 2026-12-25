package mihon.feature.translate

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The PP-OCRv6 small detection model behind [PaddleTextDetector]: where on a page
 * there are lines of text, whatever they say. It finds a few that ML Kit misses,
 * and misses a few that ML Kit finds, so it only helps (`decisions.md`). No
 * Android in it: `RegionPagesTest` runs it on the JVM.
 */
class RegionReader(idleMs: () -> Long = { OnDemand.IDLE_MS }, model: () -> ByteArray) {

    private val environment = OrtEnvironment.getEnvironment()
    private val session = OnDemand(idleMs) {
        environment.createSession(
            model(),
            OrtSession.SessionOptions().apply {
                // As for the lines ([lineReaderOptions]); a page's size comes again and again, so its plan is kept
                setCPUArenaAllocator(false)
                setIntraOpNumThreads(THREADS)
                // The numbers next to zero cost time and change nothing
                addConfigEntry("session.set_denormal_as_zero", "1")
            },
        )
    }

    /** Loads the session ahead of its use. */
    fun prepare() = session.prepare()

    /**
     * The lines of text on [page], in its pixels; their corners may lie past its
     * edges. [stripWidth]: when it is a piece of a long strip, how wide that is; then
     * it is asked for the [selection] and little more, which is where text counts. What
     * the [chip] can't is done by the processor.
     */
    fun find(
        page: Pixels,
        stripWidth: Int? = null,
        selection: TextBox? = null,
        chip: ChipRun = ChipRun.NONE,
    ): List<TextRegion> {
        if (stripWidth == null || selection == null) return regionsOf(page, stripWidth, chip)
        val more = (MORE_THAN_SELECTED * selection.height).toInt()
        val top = max(selection.top - more, 0)
        val bottom = min(selection.bottom + more, page.height)
        if (top >= bottom) return emptyList()
        return regionsOf(page.crop(TextBox(0, top, page.width, bottom)), stripWidth, chip).map { it.movedDown(top) }
    }

    private fun regionsOf(page: Pixels, stripWidth: Int?, chip: ChipRun): List<TextRegion> {
        val height = page.height
        // A page by its height, not its longer side: that keeps the small captions of a spread readable. A strip,
        // which has its lettering larger, by its width, whatever piece of it this is.
        // Never larger: it finds no more, and a few lines selected by hand would take as long as a page
        val scale = if (stripWidth != null) {
            min(1f, STRIP_WIDTH.toFloat() / stripWidth)
        } else {
            // A page a little wider than most is made a little smaller, one much wider is a spread
            val asHigh = min(1f, HEIGHT.toFloat() / height)
            val room = if (page.width * asHigh > A_LITTLE_WIDER * PAGE_WIDTH) SPREAD_WIDTH else PAGE_WIDTH
            min(asHigh, room.toFloat() / page.width)
        }
        val ownWidth = toStride(page.width * scale)
        val ownHeight = toStride(height * scale)
        val pixels = page.resizedBilinear(ownWidth, ownHeight).pixels
        // Filled up to the next size the graphics chip has the model in, on the processor too, so that both find
        // the same: with white, for a page is white at its edge. The grey of 0 loses twice as many lines.
        // A small piece, a few lines selected by hand or a text turned level, is done sooner as it is
        val size = sizes.firstOrNull { it.width >= ownWidth }
            ?.takeIf { ownHeight <= HEIGHT && ownWidth * ownHeight >= LEAST_FILLED * it.width * HEIGHT }
        val toWidth = size?.width ?: ownWidth
        val toHeight = if (size == null) ownHeight else HEIGHT
        val picture = Picture(pixels, ownWidth, ownHeight, toWidth, toHeight)
        val map = size?.let { chip.run(it.name, picture::channelsLast) } ?: onProcessor(picture)
        val regions = TextRegions.decode(
            map,
            toWidth,
            toHeight,
            scaleX = page.width.toFloat() / ownWidth,
            scaleY = height.toFloat() / ownHeight,
        )
        return TextRegions.withoutDoubles(regions)
    }

    /** How likely each pixel of [picture] is text, reckoned by the processor. */
    private fun onProcessor(picture: Picture): FloatArray {
        val size = picture.width * picture.height
        val input = ByteBuffer.allocateDirect(
            3 * size * Float.SIZE_BYTES,
        ).order(ByteOrder.nativeOrder()).asFloatBuffer()
        for (channel in 0 until 3) input.put(picture.channel(channel))
        input.rewind()
        val shape = longArrayOf(1, 3, picture.height.toLong(), picture.width.toLong())
        return OnnxTensor.createTensor(environment, input, shape).use { tensor ->
            session.use { own ->
                own.run(mapOf(own.inputNames.first() to tensor)).use { result ->
                    FloatArray(size).also { (result[0] as OnnxTensor).floatBuffer.get(it) }
                }
            }
        }
    }

    /** A page's [pixels] as the model takes them, filled up with white to [width] x [height]. Blue is its channel 0. */
    private class Picture(
        private val pixels: IntArray,
        private val ownWidth: Int,
        private val ownHeight: Int,
        val width: Int,
        val height: Int,
    ) {
        private val levels = Array(3) { channel -> FloatArray(256) { (it / 255f - MEAN[channel]) / SPREAD[channel] } }

        fun channel(channel: Int): FloatArray {
            val own = levels[channel]
            val shift = 8 * channel
            val values = FloatArray(width * height) { own[255] }
            for (y in 0 until ownHeight) {
                for (x in 0 until ownWidth) values[y * width + x] = own[pixels[y * ownWidth + x] shr shift and 0xFF]
            }
            return values
        }

        fun channelsLast(): FloatArray {
            val (blue, green, red) = levels
            val values = FloatArray(3 * width * height)
            var at = 0
            for (y in 0 until height) {
                for (x in 0 until width) {
                    val pixel = if (x < ownWidth && y < ownHeight) pixels[y * ownWidth + x] else WHITE
                    values[at++] = blue[pixel and 0xFF]
                    values[at++] = green[pixel shr 8 and 0xFF]
                    values[at++] = red[pixel shr 16 and 0xFF]
                }
            }
            return values
        }
    }

    /** A size of the model; [stripWidth]: for strips of that width. */
    internal class Size(val name: String, val width: Int, val height: Int = HEIGHT, val stripWidth: Int? = null)

    companion object {
        private const val THREADS = 4
        private const val HEIGHT = 1280
        private const val STRIDE = 32

        /** Most text for the least that is none, of 320, 400, 480 and full size (`decisions.md`). */
        private const val STRIP_WIDTH = 400

        /** 86% of the pages are just that wide, 1280 high. */
        private const val PAGE_WIDTH = 896
        private const val SPREAD_WIDTH = 1792
        private const val A_LITTLE_WIDER = 1.15f

        /** The sizes the graphics chip has the model in ([ChipModels]), by width. */
        internal val sizes = listOf(
            Size("strip", 416, stripWidth = STRIP_WIDTH),
            Size("page", PAGE_WIDTH),
            Size("spread", SPREAD_WIDTH),
        )
        private const val WHITE = 0xFFFFFF

        /** How much of a size a picture takes up at least to be worth it: the chip does a full one in a fifth of the time. */
        private const val LEAST_FILLED = 0.2

        /** Above and below the selection, of its height: a block may begin or end out there. */
        private const val MORE_THAN_SELECTED = 0.1

        // ImageNet's, in the order the model was given them
        private val MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
        private val SPREAD = floatArrayOf(0.229f, 0.224f, 0.225f)

        private fun toStride(size: Float) = ((size / STRIDE).roundToInt() * STRIDE).coerceAtLeast(STRIDE)

        /** The width of a long strip of this size, for [find]; null for a page. */
        fun stripWidth(width: Int, height: Int): Int? = width.takeIf { height > 2 * width }
    }
}
