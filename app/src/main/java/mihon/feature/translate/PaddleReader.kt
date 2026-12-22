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
    private val session: OrtSession = environment.createSession(model, OrtSession.SessionOptions())

    // PaddleOCR's label order: a blank at index 0, then the dictionary, then a
    // space. The model emits 438 classes for a 436-entry dictionary, which is
    // what pins those two extras down
    private val labels: List<Char?> = listOf(null) + dictionary.map { it.singleOrNull() } + ' '
    private val classes = IntArray(labels.size) { it }

    /** Reads [pixels] (ARGB), one line already scaled to [HEIGHT] rows of [width]. */
    fun read(pixels: IntArray, width: Int): LineReading {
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
                CtcDecoder.decode(
                    steps = steps.size,
                    classes = classes,
                    logits = false,
                    value = { step, index -> steps[step][index] },
                    label = { labels[it] },
                )
            }
        }
    }

    companion object {
        // The model accepts height 48 only. Its own published config says 32,
        // which is wrong and throws at load — checked against the real file.
        const val HEIGHT = 48
        private const val MIN_WIDTH = 16
        private const val MAX_WIDTH = 1600

        /** How wide a [width] × [height] crop is scaled for the model. */
        fun widthFor(width: Int, height: Int): Int = (width * HEIGHT / height).coerceIn(MIN_WIDTH, MAX_WIDTH)
    }
}
