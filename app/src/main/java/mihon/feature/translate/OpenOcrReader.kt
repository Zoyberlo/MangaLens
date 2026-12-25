package mihon.feature.translate

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.round

/**
 * The OpenOCRv2 recognition model (CTC, int8) behind [OpenOcrTextRecognizer],
 * with no Android in it: the regression set reads its page images on the JVM
 * with the code the app runs (`RereadPagesTest`).
 *
 * The model knows 19,685 characters, most of them Chinese. Only the scores of
 * [LineScores.ALPHABET] are taken: unmasked, a doubtful letter comes out as a
 * look-alike from another script.
 */
class OpenOcrReader(idleMs: () -> Long = { OnDemand.IDLE_MS }, model: () -> ByteArray) {

    private val environment = OrtEnvironment.getEnvironment()
    private val session = OnDemand(idleMs) { environment.createSession(model(), lineReaderOptions(threads = 4)) }

    /** Loads the session ahead of its use. */
    fun prepare() = session.prepare()

    /**
     * Reads [lines], in their order; null for one too small to hold a letter.
     * Lines the model takes at the same width go through together, up to a
     * quarter faster on the phone. The int8 model scales its numbers by the
     * whole batch, so now and then a line reads a little differently with other
     * neighbours: 5 of the regression set's 638 did.
     */
    @Synchronized
    fun read(lines: List<Pixels>): List<LineScores?> {
        val readings = arrayOfNulls<LineScores>(lines.size)
        val batches = lines.indices
            .filter { isUsable(lines[it]) }
            .groupBy { widthFor(lines[it].width, lines[it].height) }
            .flatMap { (width, indices) -> indices.chunked(batchFor(width)).map { width to it } }
        if (batches.isEmpty()) return readings.toList()

        // The scores land in one native buffer shared by the batches: a line
        // 256 px wide has 5 MB of them, and ONNX Runtime's own result would be
        // copied once more to be read
        val largest = batches.maxOf { (width, indices) -> indices.size * stepsFor(width) }
        val scores = ByteBuffer.allocateDirect(largest * CLASSES * Float.SIZE_BYTES).order(ByteOrder.nativeOrder())
        session.use { own ->
            for ((width, indices) in batches) {
                readBatch(own, indices.map(lines::get), width, scores).forEachIndexed { position, reading ->
                    readings[indices[position]] = reading
                }
            }
        }
        return readings.toList()
    }

    private fun readBatch(
        session: OrtSession,
        lines: List<Pixels>,
        width: Int,
        scores: ByteBuffer,
    ): List<LineScores> {
        val plane = width * HEIGHT
        val data = FloatArray(lines.size * 3 * plane)
        lines.forEachIndexed { index, line ->
            val pixels = line.resizedBicubic(width, HEIGHT).pixels
            val start = index * 3 * plane
            for (i in 0 until plane) {
                data[start + i] = ((pixels[i] shr 16 and 0xFF) / 255f - 0.5f) / 0.5f
                data[start + plane + i] = ((pixels[i] shr 8 and 0xFF) / 255f - 0.5f) / 0.5f
                data[start + 2 * plane + i] = ((pixels[i] and 0xFF) / 255f - 0.5f) / 0.5f
            }
        }
        val steps = stepsFor(width)
        val inputShape = longArrayOf(lines.size.toLong(), 3, HEIGHT.toLong(), width.toLong())
        val outputShape = longArrayOf(lines.size.toLong(), steps.toLong(), CLASSES.toLong())
        scores.clear().limit(lines.size * steps * CLASSES * Float.SIZE_BYTES)
        OnnxTensor.createTensor(environment, FloatBuffer.wrap(data), inputShape).use { input ->
            OnnxTensor.createTensor(environment, scores, outputShape, OnnxJavaType.FLOAT).use { output ->
                session.run(mapOf(INPUT to input), mapOf(OUTPUT to output)).close()
            }
        }
        val values = scores.asFloatBuffer()
        return lines.indices.map { index ->
            val start = index * steps * CLASSES
            LineScores.fromLogits(steps) { step, index -> values.get(start + step * CLASSES + POSITIONS[index]) }
        }
    }

    companion object {
        private const val INPUT = "images"
        private const val OUTPUT = "logits"
        private const val HEIGHT = 32
        private const val CLASSES = 19_685
        private const val MIN_CROP_PX = 2

        // Lines in one batch, and time steps: 256 of them are 20 MB of scores
        private const val MAX_BATCH = 8
        private const val MAX_BATCH_STEPS = 256

        // By width-to-height ratio, 1 to 20, from the model's config.json
        private val WIDTHS = intArrayOf(
            64, 64, 128, 128, 128, 256, 256, 256, 256, 256,
            384, 384, 384, 512, 512, 512, 512, 512, 640, 640,
        )

        /**
         * Where the blank and [LineScores.ALPHABET] stand among the model's
         * classes (`preprocess.json`, `characters`): ASCII from "!" on in
         * order, the space last of all, the rest by hand.
         */
        internal val POSITIONS: IntArray =
            intArrayOf(0) + IntArray(94) { it + 1 } + intArrayOf(19_684, 1560, 1561, 1556, 1557, 1553, 1552)

        internal fun isUsable(line: Pixels) = line.width >= MIN_CROP_PX && line.height >= MIN_CROP_PX

        /** [line] as the model takes it, [width] wide, but with its channels last ([ChipModels]). */
        internal fun channelsLast(line: Pixels, width: Int): FloatArray {
            val pixels = line.resizedBicubic(width, HEIGHT).pixels
            val input = FloatArray(3 * pixels.size)
            for (at in pixels.indices) {
                val pixel = pixels[at]
                input[3 * at] = ((pixel shr 16 and 0xFF) / 255f - 0.5f) / 0.5f
                input[3 * at + 1] = ((pixel shr 8 and 0xFF) / 255f - 0.5f) / 0.5f
                input[3 * at + 2] = ((pixel and 0xFF) / 255f - 0.5f) / 0.5f
            }
            return input
        }

        /** The width a [width] × [height] line is resized to, its aspect ratio ignored. */
        internal fun widthFor(width: Int, height: Int): Int =
            WIDTHS[round(width.toDouble() / height).toInt().coerceIn(1, WIDTHS.size) - 1]

        /** The model answers once every 4 pixels. */
        private fun stepsFor(width: Int) = width / 4

        internal fun batchFor(width: Int): Int = (MAX_BATCH_STEPS / stepsFor(width)).coerceIn(1, MAX_BATCH)
    }
}
