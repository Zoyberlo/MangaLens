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
class PaddleReader(model: ByteArray, dictionary: List<String>) {

    private val environment = OrtEnvironment.getEnvironment()
    private val session: OrtSession = environment.createSession(model, lineReaderOptions())

    // PaddleOCR's label order: a blank at index 0, then the dictionary, then a
    // space. The model emits 438 classes for a 436-entry dictionary, which is
    // what pins those two extras down
    private val labels: List<Char?> = listOf(null) + dictionary.map { it.singleOrNull() } + ' '

    /** Where each of [LineScores]' classes stands among the model's; -1 for a character it does not know. */
    private val positions = intArrayOf(0) + LineScores.ALPHABET.map(labels::indexOf)

    /** Reads [line], cut out of a page; null for one too small to hold a letter. */
    fun read(line: Pixels): LineScores? {
        if (line.width < MIN_CROP_PX || line.height < MIN_CROP_PX) return null
        val width = (line.width * HEIGHT / line.height).coerceIn(MIN_WIDTH, MAX_WIDTH)
        val pixels = line.resizedBilinear(width, HEIGHT).pixels
        // NCHW, pixels mapped to [-1, 1]: PaddleOCR's own recognition
        // normalization; anything else produces confident nonsense
        val plane = width * HEIGHT
        val data = FloatArray(3 * plane)
        for (index in 0 until plane) {
            val pixel = pixels[index]
            data[index] = (((pixel shr 16 and 0xFF) / 255f) - 0.5f) / 0.5f
            data[plane + index] = (((pixel shr 8 and 0xFF) / 255f) - 0.5f) / 0.5f
            data[2 * plane + index] = (((pixel and 0xFF) / 255f) - 0.5f) / 0.5f
        }
        val shape = longArrayOf(1, 3, HEIGHT.toLong(), width.toLong())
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

    private companion object {
        // The model accepts height 48 only. Its own published config says 32,
        // which is wrong and throws at load — checked against the real file.
        const val HEIGHT = 48
        const val MIN_WIDTH = 16
        const val MAX_WIDTH = 1600
        const val MIN_CROP_PX = 4
    }
}

/**
 * For both line recognizers. Every line has another width, so ONNX Runtime can
 * reuse neither a plan of its buffers nor the buffers: left on, its arena keeps
 * the largest of each it ever needed: 200 MB after a few pages, for at most 5%
 * less time (the MI 9, 2026-12-22). Four threads instead of all eight: no gain.
 */
internal fun lineReaderOptions() = OrtSession.SessionOptions().apply {
    setCPUArenaAllocator(false)
    setMemoryPatternOptimization(false)
}
