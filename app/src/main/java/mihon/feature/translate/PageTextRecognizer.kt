package mihon.feature.translate

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * On-device OCR for manga pages via bundled ML Kit text recognition models.
 */
@Inject
class PageTextRecognizer {

    // Each takes 35 to 50 MB
    private val recognizers = TranslationSourceLanguage.entries.associateWith { language ->
        OnDemand { clientFor(language) }
    }

    /** Loads [language]'s model, and no other: [recognize] would, on a picture with nothing to read. */
    suspend fun preload(language: TranslationSourceLanguage) {
        if (recognizers.getValue(language).isMade) return
        val blank = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        try {
            blank.eraseColor(Color.WHITE)
            read(blank, language)
        } finally {
            blank.recycle()
        }
    }

    /**
     * Recognizes text using [language]'s model, then sanity-checks the script:
     * a CJK model fed Latin lettering returns plausible-looking nonsense
     * ("SWORDSMANSHIP" -> "swolos manshe"), so when its output holds no CJK
     * characters the page is re-read with the Latin model, and vice versa.
     * This keeps a mismatched language setting from silently ruining results.
     */
    suspend fun recognize(bitmap: Bitmap, language: TranslationSourceLanguage): RecognitionResult {
        val blocks = recognizeWith(bitmap, language)

        val fallback = OcrText.fallbackLanguageFor(language, blocks.map { it.text })
            ?: return RecognitionResult(blocks, language)

        val alternative = recognizeWith(bitmap, fallback)
        return if (alternative.isNotEmpty()) {
            RecognitionResult(alternative, fallback)
        } else {
            RecognitionResult(blocks, language)
        }
    }

    /**
     * Per-*line* boxes rather than per-block, for engines that read one line at
     * a time. ML Kit finds these accurately even where it reads them wrongly,
     * which is the whole reason a second recognizer can be bolted on top of it.
     */
    suspend fun recognizeLines(bitmap: Bitmap, language: TranslationSourceLanguage): List<RecognizedBlock> {
        val result = read(bitmap, language)
        return result.textBlocks
            .flatMap { it.lines }
            .mapNotNull { line ->
                val bounds = line.boundingBox ?: return@mapNotNull null
                val text = line.text.trim()
                if (text.isEmpty()) return@mapNotNull null
                val corners = line.cornerPoints?.takeIf { it.size == 4 }
                    ?.flatMap { listOf(it.x.toFloat(), it.y.toFloat()) }
                val words = line.elements.mapNotNull { word ->
                    word.boundingBox?.let { FoundWord(word.text, TextBox(it.left, it.top, it.right, it.bottom)) }
                }
                RecognizedBlock(text, Rect(bounds), corners = corners, words = words)
            }
    }

    private suspend fun read(bitmap: Bitmap, language: TranslationSourceLanguage): Text =
        recognizers.getValue(language).use { it.process(InputImage.fromBitmap(bitmap, 0)).await() }

    private fun clientFor(language: TranslationSourceLanguage): TextRecognizer = TextRecognition.getClient(
        when (language) {
            TranslationSourceLanguage.JAPANESE -> JapaneseTextRecognizerOptions.Builder().build()
            TranslationSourceLanguage.CHINESE -> ChineseTextRecognizerOptions.Builder().build()
            TranslationSourceLanguage.KOREAN -> KoreanTextRecognizerOptions.Builder().build()
            TranslationSourceLanguage.ENGLISH -> TextRecognizerOptions.DEFAULT_OPTIONS
        },
    )

    private suspend fun recognizeWith(
        bitmap: Bitmap,
        language: TranslationSourceLanguage,
    ): List<RecognizedBlock> {
        val result = read(bitmap, language)

        // CJK scripts don't use spaces between the lines of a speech bubble
        val lineSeparator = if (language == TranslationSourceLanguage.ENGLISH) " " else ""

        return result.textBlocks.mapNotNull { block ->
            val bounds = block.boundingBox ?: return@mapNotNull null
            val text = block.lines.joinToString(lineSeparator) { it.text }.trim()
            if (text.isEmpty()) return@mapNotNull null
            RecognizedBlock(text, Rect(bounds))
        }
    }

    private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { continuation ->
        addOnSuccessListener { continuation.resume(it) }
        addOnFailureListener { continuation.resumeWithException(it) }
        addOnCanceledListener { continuation.cancel() }
    }
}
