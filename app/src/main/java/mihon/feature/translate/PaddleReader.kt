package mihon.feature.translate

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer

/**
 * The PP-OCRv5 English recognition model behind [PaddleTextRecognizer], with
 * no Android in it, so the regression set can read its page images on the JVM
 * with the code the app runs (`RereadPagesTest`).
 */
class PaddleReader(
    dictionary: List<String>,
    idleMs: () -> Long = { OnDemand.IDLE_MS },
    model: () -> ByteArray,
) {

    private val environment = OrtEnvironment.getEnvironment()

    // Four lines at once, a thread to each, take half the time of four threads on one after the
    // other; but a line by itself is read over twice as fast by four
    private val sideBySide = OnDemand(idleMs) { environment.createSession(model(), lineReaderOptions(threads = 1)) }
    private val oneByOne =
        OnDemand(idleMs) { environment.createSession(model(), lineReaderOptions(threads = SideBySide.THREADS)) }

    /** Whether the model could be loaded, as far as anybody tried. */
    val isUsable: Boolean get() = !sideBySide.hasFailed && !oneByOne.hasFailed

    /** Loads both sessions ahead of their use. */
    fun prepare() {
        sideBySide.prepare()
        oneByOne.prepare()
    }

    // PaddleOCR's label order: a blank at index 0, then the dictionary, then a
    // space. The model emits 438 classes for a 436-entry dictionary, which is
    // what pins those two extras down
    private val labels: List<Char?> = listOf(null) + dictionary.map { it.singleOrNull() } + ' '

    /** Where each of [LineScores]' classes stands among the model's; -1 for a character it does not know. */
    private val positions = intArrayOf(0) + LineScores.ALPHABET.map(labels::indexOf)

    /** Reads [lines], cut out of a page, in their order; null for one too small to hold a letter. */
    fun read(lines: List<Pixels>): List<LineScores?> {
        if (lines.isEmpty()) return emptyList()
        val widths = lines.map(::widthFor)
        if (widths.sum() < MOST_IN_ONE * widths.max()) return oneByOne.use { own -> lines.map { read(it, own) } }
        // The longest first, or the threads end up waiting for it
        val order = lines.indices.sortedByDescending(widths::get)
        val scores = sideBySide.use { own -> order.zip(SideBySide.map(order) { read(lines[it], own) }).toMap() }
        return lines.indices.map(scores::get)
    }

    private fun read(line: Pixels, session: OrtSession): LineScores? {
        if (!isUsable(line)) return null
        val width = widthFor(line)
        val pixels = line.resizedBilinear(width, HEIGHT).pixels
        // NCHW, pixels mapped to [-1, 1]: PaddleOCR's own recognition
        // normalization; anything else produces confident nonsense
        val filled = filledWidthFor(line)
        val plane = filled * HEIGHT
        val data = FloatArray(3 * plane)
        for (at in 0 until width * HEIGHT) {
            val pixel = pixels[at]
            val index = at / width * filled + at % width
            data[index] = (((pixel shr 16 and 0xFF) / 255f) - 0.5f) / 0.5f
            data[plane + index] = (((pixel shr 8 and 0xFF) / 255f) - 0.5f) / 0.5f
            data[2 * plane + index] = (((pixel and 0xFF) / 255f) - 0.5f) / 0.5f
        }
        val shape = longArrayOf(1, 3, HEIGHT.toLong(), filled.toLong())
        return OnnxTensor.createTensor(environment, FloatBuffer.wrap(data), shape).use { tensor ->
            session.run(mapOf(session.inputNames.first() to tensor)).use { result ->
                @Suppress("UNCHECKED_CAST")
                val steps = (result[0].value as Array<Array<FloatArray>>)[0]
                LineScores.fromProbabilities(steps.size) { step, index ->
                    positions[index].let { if (it < 0) 0f else steps[step][it] }
                }
            }
        }
    }

    internal companion object {
        /**
         * The widths the graphics chip has the model in ([ChipModels]). A line is filled up on its right to the
         * next of them here too, so that both read the same: with 0, the middle grey the model was trained with.
         * White, or the edge's own colour, is read much worse.
         */
        val FILLED = listOf(192, 320, 640, 1280)

        fun isUsable(line: Pixels) = line.width >= MIN_CROP_PX && line.height >= MIN_CROP_PX

        /** The width [line] is resized to; the model takes any. */
        private fun widthFor(line: Pixels) =
            (line.width * HEIGHT / line.height.coerceAtLeast(1)).coerceIn(MIN_WIDTH, MAX_WIDTH)

        /** And the one it is filled up to. */
        fun filledWidthFor(line: Pixels): Int = widthFor(line).let { width ->
            FILLED.firstOrNull { it >= width }
                ?: width
        }

        /** Writes [line] into [input] from [start] on, [filled] wide and with its channels last. */
        fun write(line: Pixels, filled: Int, input: FloatArray, start: Int) {
            val width = widthFor(line)
            val pixels = line.resizedBilinear(width, HEIGHT).pixels
            for (at in 0 until width * HEIGHT) {
                val pixel = pixels[at]
                val to = start + 3 * (at / width * filled + at % width)
                input[to] = (((pixel shr 16 and 0xFF) / 255f) - 0.5f) / 0.5f
                input[to + 1] = (((pixel shr 8 and 0xFF) / 255f) - 0.5f) / 0.5f
                input[to + 2] = (((pixel and 0xFF) / 255f) - 0.5f) / 0.5f
            }
        }

        // The model accepts height 48 only. Its own published config says 32,
        // which is wrong and throws at load — checked against the real file.
        const val HEIGHT = 48
        const val MIN_WIDTH = 16
        const val MAX_WIDTH = 1600
        const val MIN_CROP_PX = 4

        /** How many times faster four threads read a line than one does (the MI 9). */
        const val MOST_IN_ONE = 2.3
    }
}

/**
 * For both line recognizers. Every line has another width, so ONNX Runtime can
 * reuse neither a plan of its buffers nor the buffers: left on, its arena keeps
 * the largest of each it ever needed: 200 MB after a few pages, for at most 5%
 * less time (the MI 9, 2026-12-22). [threads] to one reading: four are as fast
 * as all eight.
 */
internal fun lineReaderOptions(threads: Int) = OrtSession.SessionOptions().apply {
    setCPUArenaAllocator(false)
    setMemoryPatternOptimization(false)
    setIntraOpNumThreads(threads)
}
