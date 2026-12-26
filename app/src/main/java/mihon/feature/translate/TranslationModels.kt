package mihon.feature.translate

import android.graphics.Rect
import dev.icerock.moko.resources.StringResource
import tachiyomi.i18n.MR

/**
 * Source language of the manga being read. Determines which on-device
 * ML Kit text recognizer is used and the source language sent to the
 * translation backends.
 */
enum class TranslationSourceLanguage(val langCode: String) {
    JAPANESE("ja"),
    CHINESE("zh"),
    KOREAN("ko"),
    ENGLISH("en"),
}

/**
 * Which engine reads text off the page.
 *
 * [ON_DEVICE_PADDLE] and [ON_DEVICE] are free and offline: PaddleOCR is the
 * default for the automatic pass, and ML Kit reads every language PaddleOCR
 * cannot. The rest are the user's own paid accounts, metered against a monthly
 * limit they set.
 */
enum class OcrEngine(val displayName: String) {
    ON_DEVICE("On-device (ML Kit)"),
    ON_DEVICE_PADDLE("On-device (PaddleOCR)"),
    GOOGLE_VISION("Google Cloud Vision"),
    AZURE_READ("Azure AI Vision"),
    GEMINI("Gemini"),
    ;

    /**
     * Whether the engine returns per-bubble boxes. Gemini transcribes what it
     * is given but cannot be trusted for layout, so it can only re-read a
     * block whose bounds are already known — never drive the automatic pass.
     */
    val canDetectLayout: Boolean get() = this != GEMINI

    val isCloud: Boolean get() = this != ON_DEVICE && this != ON_DEVICE_PADDLE
}

/**
 * Per-source-language engine overrides, stored as `LANGUAGE=ENGINE` entries so
 * a plain string set covers the whole mapping. A missing entry means "use the
 * global setting".
 */
fun Set<String>.ocrOverrideFor(language: TranslationSourceLanguage): OcrEngine? =
    firstOrNull { it.startsWith("${language.name}=") }
        ?.substringAfter('=')
        ?.let { name -> OcrEngine.entries.firstOrNull { it.name == name } }

fun Set<String>.withOcrOverride(language: TranslationSourceLanguage, engine: OcrEngine?): Set<String> {
    val rest = filterNot { it.startsWith("${language.name}=") }.toSet()
    return if (engine == null) rest else rest + "${language.name}=${engine.name}"
}

/**
 * Which backend performs the translation. AUTO tries Google, then Lingva,
 * then MyMemory. DEEPL requires an API key set in reader settings.
 */
enum class TranslationProvider(val displayName: String) {
    AUTO("Auto"),
    GOOGLE("Google"),
    DEEPL("DeepL"),
    LINGVA("Lingva"),
    MYMEMORY("MyMemory"),
}

/**
 * Where translate-area results are presented: boxes drawn over the page, or
 * the bottom panel (keeps the artwork unobstructed).
 */
enum class TranslateResultDisplay {
    OVERLAY,
    PANEL,
}

/** What the translations on the page are written in: a comic font lettered after the original, or the phone's own. */
enum class TranslationFont(val label: StringResource) {
    COMIC(MR.strings.translation_font_comic),
    SYSTEM(MR.strings.translation_font_system),
}

/**
 * Display label for a provider; AUTO shows which backend it last used,
 * e.g. "Auto (Google)".
 */
fun TranslationProvider.labelWithAutoHint(lastAuto: TranslationProvider?): String =
    if (this == TranslationProvider.AUTO && lastAuto != null) {
        "$displayName (${lastAuto.displayName})"
    } else {
        displayName
    }

/**
 * Target languages offered in the translation settings.
 */
val TARGET_LANGUAGES = listOf("en", "uk", "de", "fr", "es", "it", "pl", "pt", "ru", "tr", "vi", "id", "th")

/**
 * A block of text recognized on a page, in the coordinate space of the
 * bitmap that was fed to the recognizer.
 */
data class RecognizedBlock(
    val text: String,
    val bounds: Rect,
    /**
     * False when the two recognition passes disagreed about this text, i.e.
     * the model was guessing. Shown to the user rather than hidden — a
     * confident translation of an unreadable bubble is worse than none.
     */
    val confident: Boolean = true,
    /**
     * Where a line's text stands, as ML Kit gives it: x, y of its top left, top
     * right, bottom right and bottom left corner, the first where the text
     * starts. [bounds] only holds it; a line that leans, or runs up the page,
     * is cut out along these.
     */
    val corners: List<Float>? = null,
    /** A line's words, as ML Kit boxed them. */
    val words: List<FoundWord> = emptyList(),
    /** How the line was read, for the regression fixtures. */
    val trace: mihon.feature.translate.debug.TraceLine? = null,
    /** See [TranslatedBlock.bubble]. */
    val bubble: BubbleShape? = null,
    /** See [TranslatedBlock.lettering]. */
    val lettering: Int = 0,
    /** See [TranslatedBlock.ground]. */
    val ground: Int? = null,
    /** See [TranslatedBlock.turned]. */
    val turned: TurnedBox? = null,
    /** See [TranslatedBlock.plain]. */
    val plain: PlainGround? = null,
    /** See [TranslatedBlock.patch]. */
    val patch: GroundPatch? = null,
    /** See [TranslatedBlock.outside]. */
    val outside: GroundPatch? = null,
    /** See [TranslatedBlock.style]. */
    val style: LetterStyle = LetterStyle.REGULAR,
)

/**
 * Recognized blocks plus the language whose model actually produced them,
 * which is not always the configured one — see [PageTextRecognizer.recognize].
 */
data class RecognitionResult(
    val blocks: List<RecognizedBlock>,
    val language: TranslationSourceLanguage,
)

/**
 * A recognized block together with its translation.
 */
data class TranslatedBlock(
    val sourceText: String,
    val translatedText: String,
    val bounds: Rect,
    /** See [RecognizedBlock.confident]. */
    val confident: Boolean = true,
    /**
     * The speech bubble the block sits in, in the same pixels as [bounds]
     * (`BubbleDetector`): the overlay paints its shape and lays the text out
     * in its inner rectangle. Null outside bubbles, and in the WebGPU reader.
     */
    val bubble: BubbleShape? = null,
    /** How tall the original's capitals are, in the pixels of [bounds]: its middle line's size. */
    val lettering: Int = 0,
    /**
     * The colour the bubble's inside is, to paint it in: a pink bubble stays
     * pink, a black caption black. Outside bubbles the colour of the box, dark
     * where the lettering is light on dark (`BoxGround`). Null: white.
     */
    val ground: Int? = null,
    /**
     * Outside a bubble, when the original leans or is lettered on its side
     * (`OcrLayout.turnedBox`): the translation runs along it.
     */
    val turned: TurnedBox? = null,
    /**
     * Outside a bubble, when the letters stand on one plain colour: the
     * translation is written there without a box, if it fits.
     */
    val plain: PlainGround? = null,
    /**
     * The page without the original's letters, in a bubble whose inside is not one
     * colour: they are painted out with it, not the whole bubble (`UnevenGround`). Outside
     * bubbles on smooth ground: the translation stands there without a box (`SmoothGrounds`).
     */
    val patch: GroundPatch? = null,
    /** The same for those of its letters that stand outside the [bubble]'s shape. */
    val outside: GroundPatch? = null,
    /** How the original is lettered, for the comic font: shouting in bold, thoughts in italic. */
    val style: LetterStyle = LetterStyle.REGULAR,
) {
    /** How far the drawn box reaches past [bounds]. */
    val margin: Int get() = if (bubble != null) 0 else boxMargin(lettering)

    companion object {
        /** Outside a bubble the box is a fifth of a line larger than the text on each side. */
        fun boxMargin(lettering: Int): Int = (lettering * OUTSIDE_MARGIN).toInt().coerceAtLeast(1)

        private const val OUTSIDE_MARGIN = 0.2f
    }
}

/**
 * Full translation result for a single page. [imageWidth]/[imageHeight]
 * are the dimensions of the (possibly downsampled) bitmap the OCR ran on;
 * block bounds are relative to them.
 */
data class PageTranslation(
    val imageWidth: Int,
    val imageHeight: Int,
    val blocks: List<TranslatedBlock>,
    /**
     * Dev builds with the recognition debug view on: the overlay draws this
     * selection's lines, blocks and drops instead of [blocks]. Never cached.
     */
    val debug: mihon.feature.translate.debug.TranslationTrace? = null,
)

/**
 * Outcome of a translate-area request, so the UI can tell "nothing was
 * recognized" apart from "recognition worked but translation failed".
 */
sealed interface RegionTranslateResult {
    /**
     * [usedEngine] is the engine that actually read the page, which is not
     * always [requestedEngine]: one whose model failed to load falls back to ML
     * Kit, and one in the cloud that gave nothing to those on the device. That fallback used to be silent, so "I see no difference"
     * could equally mean "the engine you picked never ran".
     */
    data class Success(
        val translation: PageTranslation,
        val requestedEngine: OcrEngine = OcrEngine.ON_DEVICE,
        val usedEngine: OcrEngine = OcrEngine.ON_DEVICE,
    ) : RegionTranslateResult {
        val fellBack: Boolean get() = requestedEngine != usedEngine
    }
    data object NoText : RegionTranslateResult

    /** The page's picture could not be decoded, or the recognizer broke down on it: nobody knows what it says. */
    data object Unread : RegionTranslateResult
    data object Failed : RegionTranslateResult
}

/**
 * Outcome of re-reading one block through the paid cloud recognizer, which
 * additionally has to report "the user never set a key up".
 */
sealed interface CloudRetryResult {
    data class Success(val sourceText: String, val translation: String) : CloudRetryResult

    /**
     * Recognition worked but translating it did not. The request has already
     * been billed, so the better text is kept rather than thrown away — the
     * block shows it untranslated, with the usual + to translate in place.
     */
    data class RecognizedOnly(val sourceText: String) : CloudRetryResult

    data object NoText : CloudRetryResult
    data object NotConfigured : CloudRetryResult
    data object Failed : CloudRetryResult
}
