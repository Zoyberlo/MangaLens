package mihon.feature.translate

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import logcat.LogPriority
import mihon.feature.translate.debug.TraceCluster
import mihon.feature.translate.debug.TraceLine
import mihon.feature.translate.debug.TraceRecorder
import mihon.feature.translate.debug.toTrace
import tachiyomi.core.common.util.system.logcat

/**
 * Translates an area the user selected: rescale the selection to the original
 * image, decode just that region at full resolution (in bands when it is tall),
 * recognize, repair, merge the lines into bubbles, then translate each block.
 *
 * Also keeps the last pages' overlays in memory, so a page's boxes come back
 * when the reader returns to it.
 */
@Inject
@SingleIn(AppScope::class)
class PageTranslator(
    private val recognizer: PageTextRecognizer,
    private val cloudRecognizer: CloudTextRecognizer,
    private val translator: TextTranslator,
    private val translationPreferences: TranslationPreferences,
    private val lexicon: EnglishLexicon,
    private val paddle: PaddleTextRecognizer,
    private val openOcr: OpenOcrTextRecognizer,
) {

    /** The engine the user asked for, before availability is considered. */
    fun requestedEngineFor(language: TranslationSourceLanguage): OcrEngine =
        translationPreferences.ocrEngineOverrides.get().ocrOverrideFor(language)
            ?: translationPreferences.ocrEngine.get()

    /**
     * The engine that will actually read a fresh selection, for [language]. A
     * per-language override wins over the global setting; an engine that is not
     * set up, or cannot produce block geometry, falls back to ML Kit so the
     * automatic path never stops working. The reader reports that fallback, so
     * it is not mistaken for the chosen engine doing nothing.
     */
    fun primaryEngineFor(language: TranslationSourceLanguage): OcrEngine {
        val engine = requestedEngineFor(language)
        val usable = when {
            // The bundled PP-OCR model reads English only. Pointing it at
            // Japanese would return confident gibberish, so the language
            // decides this, not the user.
            engine == OcrEngine.ON_DEVICE_PADDLE ->
                paddle.isAvailable && language == TranslationSourceLanguage.ENGLISH
            engine.isCloud -> cloudRecognizer.isConfigured(engine)
            else -> true
        }
        return engine.takeIf { it.canDetectLayout && usable } ?: OcrEngine.ON_DEVICE
    }

    /** The engine the retry button on a block runs, for [language]. */
    fun retryEngineFor(language: TranslationSourceLanguage): OcrEngine =
        translationPreferences.ocrRetryEngineOverrides.get().ocrOverrideFor(language)
            ?: translationPreferences.ocrRetryEngine.get()

    /**
     * Whether the retry button is worth offering at all: it is not, when the
     * configured retry engine would just re-run the on-device model that
     * already produced the text.
     */
    val isRetryEngineUsable: Boolean
        get() = TranslationSourceLanguage.entries.any { language ->
            val engine = retryEngineFor(language)
            engine.isCloud && cloudRecognizer.isConfigured(engine)
        }

    /**
     * The backend that served the most recent AUTO-mode translation.
     */
    val lastAutoProvider: kotlinx.coroutines.flow.StateFlow<TranslationProvider?>
        get() = translator.lastAutoProvider

    /**
     * Warms up the slow-to-start pieces of the pipeline so the first real
     * translation is fast: loads the ML Kit model for the configured source
     * language and fires a throwaway translation (which also probes and
     * backs off dead Lingva instances). Safe to call repeatedly.
     */
    suspend fun warmUp() {
        val from = translationPreferences.autoTranslateSourceLanguage.get()
        val to = translationPreferences.autoTranslateTargetLanguage.get()

        try {
            val bitmap = android.graphics.Bitmap.createBitmap(64, 64, android.graphics.Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(android.graphics.Color.WHITE)
            try {
                recognizer.recognize(bitmap, from)
            } finally {
                bitmap.recycle()
            }
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "OCR warm-up failed" }
        }

        // Building the word filter and the ONNX session takes a moment; do it
        // here rather than on the first bubble the user is waiting for
        try {
            lexicon.preload()
            if (primaryEngineFor(from) == OcrEngine.ON_DEVICE_PADDLE) paddle.preload()
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Lexicon warm-up failed" }
        }

        if (from.langCode != to) {
            try {
                translator.translate("hello", from.langCode, to)
            } catch (e: Exception) {
                logcat(LogPriority.WARN, e) { "Translator warm-up failed" }
            }
        }
    }

    /**
     * Translates a user-selected region of a page. [region] is in the
     * coordinate space of the *displayed* source image, whose width is
     * [regionSpaceWidth] — it may be downsampled relative to [imageBytes]
     * (long strips decoded through Coil), so coordinates are rescaled.
     * Returned block bounds are in displayed-source space via the returned
     * [PageTranslation] dimensions.
     *
     * The classic readers' entry point: the raw image through
     * [BitmapRegionPageImage].
     */
    suspend fun translateRegion(
        imageBytes: ByteArray,
        region: android.graphics.Rect,
        regionSpaceWidth: Int,
        trace: TraceRecorder? = null,
        onShown: (suspend (PageTranslation) -> Unit)? = null,
    ): RegionTranslateResult = BitmapRegionPageImage(imageBytes).use { image ->
        translateRegion(image, region, regionSpaceWidth, trace = trace, bubbles = true, onShown = onShown)
    }

    /**
     * [translateRegion] on any [PageImage], whose full-image pixels the
     * region is rescaled into. [display] decides original-first: it applies
     * only to the overlay, so a caller that always shows the panel (the WebGPU
     * reader) passes [TranslateResultDisplay.PANEL] whatever the setting says.
     *
     * [onShown] gets the blocks ready so far, in reading order, each time one
     * more is final, so the overlay can draw a box without waiting for the
     * slowest. Only for the overlay with translations shown at once: the panel
     * and original-first mode show the result once, at the end. A block the
     * filters drop is never in it.
     *
     * [trace] (dev builds) records every step: the lines, what was merged, what
     * was dropped and why. It is filled even when the result is no text.
     *
     * [bubbles] (the classic readers): find the speech bubble around each line
     * (`BubbleDetector`) to group the lines by and to draw in. Off for the
     * WebGPU reader, whose panel has no shapes to draw.
     */
    suspend fun translateRegion(
        image: PageImage,
        region: android.graphics.Rect,
        regionSpaceWidth: Int,
        display: TranslateResultDisplay = translationPreferences.translateResultDisplay.get(),
        trace: TraceRecorder? = null,
        bubbles: Boolean = false,
        onShown: (suspend (PageTranslation) -> Unit)? = null,
    ): RegionTranslateResult {
        if (regionSpaceWidth <= 0) return noText("the page has no measured width yet")
        val from = translationPreferences.autoTranslateSourceLanguage.get()
        val to = translationPreferences.autoTranslateTargetLanguage.get()
        if (from.langCode == to) return failed("source and target language are both $to")

        val imageWidth = image.width
        val imageHeight = image.height
        if (imageWidth <= 0 || imageHeight <= 0) return noText("the page image could not be decoded")

        val scale = imageWidth.toFloat() / regionSpaceWidth
        val imageRect = android.graphics.Rect(0, 0, imageWidth, imageHeight)
        val clamped = android.graphics.Rect(
            (region.left * scale).toInt(),
            (region.top * scale).toInt(),
            (region.right * scale).toInt(),
            (region.bottom * scale).toInt(),
        )
        if (!clamped.intersect(imageRect)) return noText("the selection is outside the page image")

        // OCR a padded area so a partial selection still catches the whole
        // text block; blocks are then filtered by the original selection.
        val padded = android.graphics.Rect(clamped).apply {
            inset(
                -(clamped.width() * REGION_PADDING).toInt().coerceAtLeast(MIN_REGION_PADDING_PX),
                -(clamped.height() * REGION_PADDING).toInt().coerceAtLeast(MIN_REGION_PADDING_PX),
            )
        }
        padded.intersect(imageRect)

        // A tall selection used to be downsampled to fit the recognizer's
        // input, which shrank the lettering and lost the smaller lines — so
        // selecting more of a bubble read it worse. Bands keep every part of
        // the selection at the resolution a small selection would have got.
        val bands = OcrLayout.splitIntoBands(
            TextBox(padded.left, padded.top, padded.right, padded.bottom),
            MAX_OCR_DIMENSION,
            BAND_OVERLAP_PX,
        )

        val recognition = try {
            val engine = primaryEngineFor(from)
            val perBand = bands.map { band ->
                val rect = android.graphics.Rect(band.left, band.top, band.right, band.bottom)
                recognizeBand(image, rect, engine, from)
            }
            val blocks = perBand.flatMap { it.blocks }
            val language = perBand.firstOrNull { it.blocks.isNotEmpty() }?.language ?: from
            RecognitionResult(blocks, language)
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Text recognition failed" }
            return RegionTranslateResult.NoText
        }

        // The recognizer may have fallen back to another script's model; the
        // translation has to follow it, not the configured setting
        val recognizedLanguage = recognition.language
        val recognized = recognition.blocks
        if (recognizedLanguage.langCode == to) {
            return failed("the text was read as ${recognizedLanguage.langCode}, which is the target language")
        }

        val lineBoxes = recognized.map { it.bounds.asTextBox() }
        val ink = if (bubbles) findBubbles(image, padded, lineBoxes) else PageInk.NONE

        // Dedupe, group by bubble, then filter by the selection: the order
        // matters, see OcrLayout.layOut
        val selection = clamped.asTextBox()
        val layout = OcrLayout.layOut(
            recognized.map { TextItem(it.text, it.bounds.asTextBox()) },
            recognizedLanguage,
            selection,
            ink,
        )
        val keptClusters = layout.kept
        val merged = keptClusters.map { index ->
            val cluster = layout.blocks[index]
            val bubble = ink.bubble(cluster.members.first())?.let(ink.bubbles::getOrNull)
            RecognizedBlock(
                text = cluster.text,
                bounds = cluster.box.toRect(),
                bubble = bubble,
                margin = if (bubble != null) 0 else marginFor(cluster.members.map(lineBoxes::get)),
                vertical = OcrLayout.isVerticalLettering(
                    cluster.members.map { TextItem(recognized[it].text, lineBoxes[it]) },
                ),
            )
        }

        trace?.let { recorder ->
            recorder.engine = primaryEngineFor(from).name
            recorder.language = recognizedLanguage.name
            recorder.repair = translationPreferences.repairRecognizedWords.get() &&
                recognizedLanguage == TranslationSourceLanguage.ENGLISH
            recorder.imageWidth = imageWidth
            recorder.imageHeight = imageHeight
            recorder.selection = selection
            recorder.lines = recognized.map { line ->
                TraceLine(
                    box = line.bounds.asTextBox().toTrace(),
                    mlKit = line.mlKitText ?: line.text,
                    paddle = line.paddleText,
                    confidence = line.paddleConfidence,
                    second = line.secondText,
                )
            }
            recorder.deduped = layout.deduped
            if (bubbles) recorder.ink = ink
            recorder.setClusters(
                layout.blocks.mapIndexed { index, cluster ->
                    TraceCluster(
                        lines = cluster.members,
                        box = cluster.box.toTrace(),
                        text = cluster.text,
                        dropped = layout.skipped[index],
                    )
                },
            )
        }

        if (merged.isEmpty()) {
            val seen = recognized.joinToString(" | ") { it.text }.ifEmpty { "nothing at all" }
            return noText("nothing with letters inside the selection; the recognizer saw: $seen")
        }

        // The dictionary only knows English, so it only gets a say when English
        // is what was read
        val checkWord = lexicon::contains.takeIf {
            translationPreferences.repairRecognizedWords.get() &&
                recognizedLanguage == TranslationSourceLanguage.ENGLISH
        }
        val candidates = merged.map { block ->
            val repaired = checkWord
                ?.let { OcrText.repairLetterConfusions(OcrText.repairDigitConfusions(block.text, it), it) }
                ?: block.text
            // Words no dictionary knows are the remaining signal that a reading
            // is a guess. Loose on purpose: comic dialogue is full of names and
            // sound effects no dictionary holds.
            val confident = checkWord == null ||
                OcrText.unknownWordRatio(repaired, checkWord) <= OcrText.MAX_UNKNOWN_WORDS
            block.copy(text = repaired, confident = confident)
        }
        candidates.forEachIndexed { position, block ->
            trace?.updateCluster(keptClusters[position]) {
                it.copy(repaired = block.text.takeIf { text -> text != it.text }, confident = block.confident)
            }
        }

        // The failure mode here is probabilistic — the detector's box lands a
        // few pixels differently per selection, and one drag in a dozen clips
        // a letter. A single good read proves nothing, so leave a trace that a
        // jittered stress run can count. DEBUG: dev builds only.
        // "(?)" marks a reading with words no dictionary knows: the app's own
        // guess that recognition went wrong
        logcat(LogPriority.DEBUG) {
            "region read: " + candidates.joinToString(" | ") { if (it.confident) it.text else "${it.text} (?)" }
        }

        // Original-first mode (overlay display only): show the recognized text
        // untranslated; each block is translated on demand via translateSingle
        val originalFirst = translationPreferences.translateShowOriginalFirst.get() &&
            display == TranslateResultDisplay.OVERLAY
        val requested = requestedEngineFor(from)
        val used = primaryEngineFor(from)
        if (originalFirst) {
            val blocks = candidates.map {
                TranslatedBlock(it.text, "", it.bounds, it.confident, it.bubble, it.margin, it.vertical)
            }
            return RegionTranslateResult.Success(
                PageTranslation(imageWidth, imageHeight, blocks),
                requested,
                used,
            )
        }

        val shown = onShown.takeIf { display == TranslateResultDisplay.OVERLAY }
        val translated = translateBlocks(
            candidates,
            recognizedLanguage,
            to,
            onFinal = { position, translation, dropped ->
                trace?.updateCluster(keptClusters[position]) {
                    it.copy(
                        translation = translation,
                        dropped =
                        dropped ?: "not translated".takeIf { translation == null },
                    )
                }
            },
        ) { ready ->
            shown?.invoke(PageTranslation(imageWidth, imageHeight, ready))
        }
        val blocks = translated.kept
        if (blocks.isEmpty() && translated.translatedCount > 0) {
            return noText("only text that came back untranslated in the selection")
        }
        if (blocks.isEmpty()) return failed("no block could be translated")

        return RegionTranslateResult.Success(
            PageTranslation(imageWidth, imageHeight, blocks),
            requested,
            used,
        )
    }

    /**
     * The speech bubbles around [lines] (`BubbleDetector`), read from [region]
     * decoded once more: the recognizer's bands are recycled by now, and they
     * were upscaled. Nothing on any failure: the lines are then grouped by
     * their boxes alone.
     */
    private fun findBubbles(image: PageImage, region: android.graphics.Rect, lines: List<TextBox>): PageInk {
        if (lines.isEmpty()) return PageInk.NONE
        val started = System.nanoTime()
        val bitmap = try {
            image.decodeRegion(region)
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Bubbles: the region could not be decoded" }
            null
        } ?: return PageInk.NONE
        return try {
            val decoded = System.nanoTime()
            // A decoder may hand back a smaller bitmap than asked; read what came
            val width = minOf(bitmap.width, region.width())
            val height = minOf(bitmap.height, region.height())
            val luma = Luma.fromRows(region.left, region.top, width, height) { y, row ->
                bitmap.getPixels(row, 0, width, 0, y, width, 1)
            }
            val read = System.nanoTime()
            BubbleDetector.detect(luma, lines).also { ink ->
                logcat(LogPriority.DEBUG) {
                    "Bubbles: ${ink.bubbles.size} for ${ink.bubbleOf.count { it != null }} of ${lines.size} lines " +
                        "in ${width}x$height, ${(System.nanoTime() - started) / 1_000_000} ms " +
                        "(decode ${(decoded - started) / 1_000_000}, grey ${(read - decoded) / 1_000_000}, " +
                        "fill ${(System.nanoTime() - read) / 1_000_000})"
                }
            }
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Bubbles: detection failed" }
            PageInk.NONE
        } finally {
            bitmap.recycle()
        }
    }

    /** How far a block outside bubbles is drawn past its text: a fifth of its middle line's size. */
    private fun marginFor(lines: List<TextBox>): Int {
        val sizes = lines.map { minOf(it.width, it.height) }.sorted()
        return (sizes[sizes.size / 2] * OUTSIDE_MARGIN).toInt().coerceAtLeast(1)
    }

    /**
     * Every "No text recognized" toast leaves a line saying which check
     * produced it. Without one, a report like "it said no text at 14:32"
     * finds nothing in the log at all.
     */
    private fun noText(reason: String): RegionTranslateResult {
        logcat(LogPriority.INFO) { "No text: $reason" }
        return RegionTranslateResult.NoText
    }

    private fun failed(reason: String): RegionTranslateResult {
        logcat(LogPriority.WARN) { "Area translation failed: $reason" }
        return RegionTranslateResult.Failed
    }

    /**
     * How much to enlarge a region before OCR. Small selections carry too few
     * pixels per glyph for stylised lettering; the cap keeps the bitmap within
     * what ML Kit handles well.
     */
    private fun ocrUpscaleFor(bitmap: android.graphics.Bitmap): Float {
        val maxDim = maxOf(bitmap.width, bitmap.height)
        if (maxDim <= 0) return 1f
        val wanted = when {
            maxDim < 700 -> 3f
            maxDim < 1200 -> 2f
            maxDim < 1800 -> 1.5f
            else -> 1f
        }
        return minOf(wanted, MAX_OCR_DIMENSION.toFloat() / maxDim).coerceAtLeast(1f)
    }

    /**
     * Returns an enlarged copy. More pixels per glyph is the one part of the
     * old preprocessing with a mechanism behind it.
     *
     * The grayscale and 1.6 contrast that used to come with it are gone: they
     * were credited with a fix that a different change in the same commit had
     * actually made, and when finally measured they never helped and made
     * blurred or compression-damaged text worse. See `context/decisions.md`.
     */
    private fun upscaleForOcr(source: android.graphics.Bitmap, scale: Float): android.graphics.Bitmap {
        val width = (source.width * scale).toInt().coerceAtLeast(1)
        val height = (source.height * scale).toInt().coerceAtLeast(1)
        val result = android.graphics.Bitmap.createBitmap(
            width,
            height,
            android.graphics.Bitmap.Config.ARGB_8888,
        )
        android.graphics.Canvas(result).drawBitmap(
            source,
            null,
            android.graphics.Rect(0, 0, width, height),
            android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG),
        )
        return result
    }

    /**
     * Re-reads one block with the configured retry engine and re-translates
     * it. Every other path defaults to on-device precisely because the cloud
     * engines are billed per request, so this only spends quota when the user
     * taps retry on a block the cheap recognizer garbled.
     *
     * The crop is decoded at the original resolution and sent as it is,
     * without the enlargement the automatic pass gives small regions.
     */
    suspend fun retryBlockWithCloud(imageBytes: ByteArray, block: TranslatedBlock): CloudRetryResult =
        BitmapRegionPageImage(imageBytes).use { retryBlockWithCloud(it, block) }

    /** [retryBlockWithCloud] on any [PageImage]; [block] is in its full-image pixels. */
    suspend fun retryBlockWithCloud(image: PageImage, block: TranslatedBlock): CloudRetryResult {
        val from = translationPreferences.autoTranslateSourceLanguage.get()
        val to = translationPreferences.autoTranslateTargetLanguage.get()
        val engine = retryEngineFor(from)
        if (!engine.isCloud || !cloudRecognizer.isConfigured(engine)) return CloudRetryResult.NotConfigured

        val bounds = block.bounds
        if (bounds.width() <= 0 || bounds.height() <= 0) return CloudRetryResult.NoText

        val text = try {
            val padX = (bounds.width() * BLOCK_PADDING).toInt().coerceAtLeast(6)
            val padY = (bounds.height() * BLOCK_PADDING).toInt().coerceAtLeast(6)
            val crop = android.graphics.Rect(bounds).apply { inset(-padX, -padY) }

            if (!crop.intersect(android.graphics.Rect(0, 0, image.width, image.height))) {
                return CloudRetryResult.NoText
            }

            val decoded = image.decodeRegion(crop) ?: return CloudRetryResult.NoText

            try {
                cloudRecognizer.recognize(engine, decoded, from)?.joinToString(" ") { it.text }?.trim()
            } finally {
                decoded.recycle()
            }
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Cloud re-recognition failed" }
            null
        } ?: return CloudRetryResult.Failed

        if (text.isBlank()) return CloudRetryResult.NoText
        val translated = try {
            translator.translate(text, from.langCode, to)
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Translation failed after cloud re-recognition" }
            null
        } ?: return CloudRetryResult.RecognizedOnly(text)
        return CloudRetryResult.Success(text, translated)
    }

    /**
     * Decodes one band, upscales it and recognizes it, returning blocks in
     * **full-image** coordinates.
     */
    private suspend fun recognizeBand(
        image: PageImage,
        band: android.graphics.Rect,
        engine: OcrEngine,
        language: TranslationSourceLanguage,
    ): RecognitionResult {
        val decoded = image.decodeRegion(band) ?: return RecognitionResult(emptyList(), language)

        // Comic lettering is stylised and often small on the page; enlarging a
        // small region gives each glyph more pixels to be read from
        val upscale = ocrUpscaleFor(decoded)
        val bitmap = if (upscale > 1f) upscaleForOcr(decoded, upscale) else decoded

        val result = try {
            when (engine) {
                OcrEngine.ON_DEVICE_PADDLE -> recognizeWithPaddle(bitmap, decoded, upscale, language)
                else ->
                    cloudRecognizer.recognize(engine, bitmap, language)
                        ?.takeIf { it.isNotEmpty() }
                        ?.let { RecognitionResult(it, language) }
                        ?: recognizer.recognize(bitmap, language)
            }
        } finally {
            if (bitmap !== decoded) bitmap.recycle()
            decoded.recycle()
        }

        val toImage = 1f / upscale
        val moved = result.blocks.map { block ->
            block.copy(
                bounds = android.graphics.Rect(
                    band.left + (block.bounds.left * toImage).toInt(),
                    band.top + (block.bounds.top * toImage).toInt(),
                    band.left + (block.bounds.right * toImage).toInt(),
                    band.top + (block.bounds.bottom * toImage).toInt(),
                ),
            )
        }
        return RecognitionResult(moved, result.language)
    }

    /**
     * ML Kit finds the lines, PaddleOCR reads them.
     *
     * The layout ML Kit produces is accurate even on lettering it cannot read,
     * so only the reading is replaced. A line PaddleOCR declines is kept as ML
     * Kit had it, which means the worst case is what we had before.
     *
     * Detection runs on the enlarged [detection] bitmap, but the crop handed
     * to PaddleOCR comes from the untouched [source], so the model reads the
     * lettering at the page's own resolution.
     */
    private suspend fun recognizeWithPaddle(
        detection: android.graphics.Bitmap,
        source: android.graphics.Bitmap,
        upscale: Float,
        language: TranslationSourceLanguage,
    ): RecognitionResult {
        val lines = recognizer.recognizeLines(detection, language)
        if (lines.isEmpty()) return recognizer.recognize(detection, language)

        val english = language == TranslationSourceLanguage.ENGLISH
        return coroutineScope {
            // Loads beside the first reading, which takes longer
            if (english) launch(Dispatchers.IO) { openOcr.preload() }
            RecognitionResult(readLines(lines, source, upscale, readTwice = english), language)
        }
    }

    /**
     * PaddleOCR's readings of [lines], cut out of [source], and with [readTwice]
     * the second reader's of those PaddleOCR was unsure of.
     */
    private fun readLines(
        lines: List<RecognizedBlock>,
        source: android.graphics.Bitmap,
        upscale: Float,
        readTwice: Boolean,
    ): List<RecognizedBlock> {
        val isWord = (lexicon::contains).takeIf { lexicon.isAvailable }
        val doubtful = mutableMapOf<Int, LinePixels>()
        val read = lines.mapIndexed { index, line ->
            // Boxes come from the enlarged bitmap; the crop is taken from the
            // untouched one, so the model sees the page as it was drawn
            val box = TextBox(
                (line.bounds.left / upscale).toInt(),
                (line.bounds.top / upscale).toInt(),
                (line.bounds.right / upscale).toInt(),
                (line.bounds.bottom / upscale).toInt(),
            )
            val crop = OcrLayout.lineCrop(box, source.width, source.height)?.let { cropSafely(source, it) }
                ?: return@mapIndexed line
            try {
                val reading = paddle.recognize(crop) ?: return@mapIndexed line
                val chosen = chosenReading(line, reading.text, second = null)
                if (!OcrText.prefersPaddleReading(line.text, reading.text, box.width, box.height)) {
                    logcat(LogPriority.DEBUG) {
                        "Kept ML Kit's reading '${line.text}' over PaddleOCR's '${reading.text}'"
                    }
                }
                if (readTwice &&
                    line.bounds.height() < line.bounds.width() * OcrText.VERTICAL_LINE_ASPECT &&
                    OcrText.isDoubtful(reading.text, reading.confidence, isWord)
                ) {
                    doubtful[index] = crop.toLinePixels()
                }
                line.copy(
                    text = chosen,
                    mlKitText = line.text,
                    paddleText = reading.text,
                    paddleConfidence = reading.confidence,
                )
            } finally {
                crop.recycle()
            }
        }
        return readAgain(read, doubtful)
    }

    /**
     * [lines] with those in [doubtful] (by index, with their crops) read by the
     * second recognizer; a line it does not read stays as it is.
     */
    private fun readAgain(lines: List<RecognizedBlock>, doubtful: Map<Int, LinePixels>): List<RecognizedBlock> {
        if (doubtful.isEmpty()) return lines
        val started = System.nanoTime()
        val readings = doubtful.keys.zip(openOcr.recognize(doubtful.values.toList())).toMap()
        logcat(LogPriority.DEBUG) {
            val ms = (System.nanoTime() - started) / 1_000_000
            "Second reader: ${doubtful.size} of ${lines.size} lines in $ms ms, ${ms / doubtful.size} ms a line"
        }
        return lines.mapIndexed { index, line ->
            val second = readings[index]?.text?.takeIf { it.isNotBlank() } ?: return@mapIndexed line
            val mlKit = line.copy(text = line.mlKitText ?: line.text)
            line.copy(text = chosenReading(mlKit, line.paddleText, second), secondText = second)
        }
    }

    private fun chosenReading(mlKit: RecognizedBlock, paddle: String?, second: String?): String =
        OcrText.chosenReading(mlKit.text, paddle, second, mlKit.bounds.width(), mlKit.bounds.height())

    private fun android.graphics.Bitmap.toLinePixels(): LinePixels {
        val pixels = IntArray(width * height)
        getPixels(pixels, 0, width, 0, 0, width, height)
        return LinePixels(pixels, width, height)
    }

    /** Copies [box], which lies inside it, out of [bitmap]; null when that fails. */
    private fun cropSafely(bitmap: android.graphics.Bitmap, box: TextBox): android.graphics.Bitmap? =
        try {
            android.graphics.Bitmap.createBitmap(bitmap, box.left, box.top, box.width, box.height)
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Line crop failed" }
            null
        }

    /**
     * Translates one block's text with the configured language pair; used by
     * the on-demand path of original-first mode.
     */
    suspend fun translateSingle(text: String): String? {
        val from = translationPreferences.autoTranslateSourceLanguage.get()
        val to = translationPreferences.autoTranslateTargetLanguage.get()
        val result = try {
            translator.translate(text, from.langCode, to)
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Translation failed for block" }
            null
        }
        return result
    }

    /**
     * Writes a block's translation into the stored overlay for [pageKey] and
     * returns the updated overlay. [sourceText] differs from the block's own
     * when the user corrected the recognized text before re-translating.
     */
    fun updateOverlayBlock(
        pageKey: String,
        block: TranslatedBlock,
        translation: String,
        sourceText: String = block.sourceText,
    ): PageTranslation? {
        val existing = overlayCache.get(pageKey) ?: return null
        val updated = existing.blocks.map {
            if (it === block || (it.sourceText == block.sourceText && it.bounds == block.bounds)) {
                it.copy(sourceText = sourceText, translatedText = translation)
            } else {
                it
            }
        }
        return PageTranslation(existing.imageWidth, existing.imageHeight, updated)
            .also { overlayCache.put(pageKey, it) }
    }

    /** The blocks worth showing, in reading order, and how many got any translation. */
    private class TranslatedBlocks(val kept: List<TranslatedBlock>, val translatedCount: Int)

    /**
     * Translates the blocks through [TextTranslator.translateAll] and filters
     * each as soon as its translation is final; [onReady] gets the kept blocks
     * so far, in reading order, after each one kept. Calls to it never overlap,
     * so a later set never arrives before an earlier one. [onFinal] hears every
     * block's outcome: its translation (null when none came) and why it was
     * dropped, for the debug trace.
     */
    private suspend fun translateBlocks(
        recognized: List<RecognizedBlock>,
        from: TranslationSourceLanguage,
        to: String,
        onFinal: (index: Int, translation: String?, dropped: String?) -> Unit = { _, _, _ -> },
        onReady: suspend (List<TranslatedBlock>) -> Unit,
    ): TranslatedBlocks {
        // The other blocks of the selection serve as translation context
        // (consumed by DeepL; harmless for the other providers)
        val pageContext = recognized.joinToString("\n") { it.text }.take(MAX_CONTEXT_CHARS)
        val kept = arrayOfNulls<TranslatedBlock>(recognized.size)
        var translatedCount = 0
        val lock = Mutex()
        translator.translateAll(recognized.map { it.text }, from.langCode, to, pageContext) { index, translation ->
            if (translation == null) {
                onFinal(index, null, null)
                return@translateAll
            }
            val source = recognized[index]
            val block =
                TranslatedBlock(
                    source.text,
                    translation,
                    source.bounds,
                    source.confident,
                    source.bubble,
                    source.margin,
                    source.vertical,
                )
            lock.withLock {
                translatedCount++
                val dropped = dropReason(block)
                onFinal(index, translation, dropped)
                if (dropped == null) {
                    kept[index] = block
                    onReady(kept.filterNotNull())
                }
            }
        }
        return TranslatedBlocks(kept.filterNotNull(), translatedCount)
    }

    /** [OcrText.echoDropReason], logged. */
    private fun dropReason(block: TranslatedBlock): String? {
        val why = OcrText.echoDropReason(block.sourceText, block.translatedText, block.confident) ?: return null
        logcat(LogPriority.DEBUG) { "Dropped $why '${block.sourceText}'" }
        return why
    }

    // region Overlay restore cache

    private val overlayCache = android.util.LruCache<String, PageTranslation>(OVERLAY_CACHE_SIZE)

    /** Last shown overlay for a page, so re-entering the page restores it. */
    fun cachedOverlay(pageKey: String): PageTranslation? = overlayCache.get(pageKey)

    /**
     * Merges [translation] into the stored overlay for [pageKey] and returns
     * the merged result (several selections on one page accumulate).
     */
    fun storeOverlay(pageKey: String, translation: PageTranslation): PageTranslation =
        mergedOverlay(pageKey, translation).also { overlayCache.put(pageKey, it) }

    /**
     * What [storeOverlay] would return, without storing it: the boxes drawn
     * while a selection's blocks are still arriving. Only the final set is
     * stored.
     */
    fun previewOverlay(pageKey: String, translation: PageTranslation): PageTranslation =
        mergedOverlay(pageKey, translation)

    private fun mergedOverlay(pageKey: String, translation: PageTranslation): PageTranslation {
        val existing = overlayCache.get(pageKey)
        return if (
            existing != null &&
            existing.imageWidth == translation.imageWidth &&
            existing.imageHeight == translation.imageHeight
        ) {
            // Selections accumulate, but an old block a new one substantially
            // covers is a re-translation of the same text and yields. This
            // used to be distinct(), and a repeat read never comes back
            // byte-identical — so retrying a bubble stacked a fresh copy over
            // the previous attempt every time, the old text ghosting through.
            val incoming = translation.blocks.map { it.bounds.asTextBox() }
            val survivors = existing.blocks.filter { old ->
                incoming.none { OcrLayout.replacedBy(old.bounds.asTextBox(), it) }
            }
            PageTranslation(
                translation.imageWidth,
                translation.imageHeight,
                survivors + translation.blocks,
            )
        } else {
            translation
        }
    }

    private fun android.graphics.Rect.asTextBox() = TextBox(left, top, right, bottom)

    private fun TextBox.toRect() = android.graphics.Rect(left, top, right, bottom)

    /** Replaces the stored overlay blocks after the user dismissed some. */
    fun replaceOverlay(pageKey: String, blocks: List<TranslatedBlock>) {
        val existing = overlayCache.get(pageKey) ?: return
        if (blocks.isEmpty()) {
            overlayCache.remove(pageKey)
        } else {
            overlayCache.put(pageKey, PageTranslation(existing.imageWidth, existing.imageHeight, blocks))
        }
    }

    // endregion

    companion object {

        // Bands overlap so a line of text never falls on a seam
        private const val BAND_OVERLAP_PX = 160

        private const val MAX_CONTEXT_CHARS = 1500
        private const val OVERLAY_CACHE_SIZE = 30

        // Extra area around a manual selection so partially-selected text
        // blocks are still recognized in full
        private const val REGION_PADDING = 0.35f

        /** A block outside bubbles is drawn this share of a line past its text. */
        private const val OUTSIDE_MARGIN = 0.2f
        private const val MIN_REGION_PADDING_PX = 48

        // ML Kit accuracy degrades on very large inputs and huge bitmaps waste memory
        private const val MAX_OCR_DIMENSION = 2560

        // Second-pass settings: crop margin around a block, the height its
        // crop is scaled to, and the ceiling on that scaling
        private const val BLOCK_PADDING = 0.14f
        private const val TARGET_BLOCK_HEIGHT = 640f
        private const val MAX_BLOCK_UPSCALE = 4f
    }
}
