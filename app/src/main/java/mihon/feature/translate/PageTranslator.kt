package mihon.feature.translate

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat

/**
 * Orchestrates the page auto-translate pipeline:
 * decode (downsampled) bitmap -> on-device OCR -> translate each block.
 *
 * Results are cached in memory so re-entering a page is instant.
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
    ): RegionTranslateResult = BitmapRegionPageImage(imageBytes).use { image ->
        translateRegion(image, region, regionSpaceWidth)
    }

    /**
     * [translateRegion] on any [PageImage], whose full-image pixels the
     * region is rescaled into. [display] decides original-first: it applies
     * only to the overlay, so a caller that always shows the panel (the WebGPU
     * reader) passes [TranslateResultDisplay.PANEL] whatever the setting says.
     */
    suspend fun translateRegion(
        image: PageImage,
        region: android.graphics.Rect,
        regionSpaceWidth: Int,
        display: TranslateResultDisplay = translationPreferences.translateResultDisplay.get(),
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

        val onPage = OcrLayout.dedupeOverlapping(
            recognized.map {
                TextItem(it.text, TextBox(it.bounds.left, it.bounds.top, it.bounds.right, it.bounds.bottom))
            },
        ).map { RecognizedBlock(it.text, android.graphics.Rect(it.box.left, it.box.top, it.box.right, it.box.bottom)) }

        // Merge first, filter second. The other way round drops a bubble's
        // first line whenever the selection starts just below it — the line is
        // discarded before merging can rejoin it, and the padded area that was
        // supposed to make selections forgiving never gets a say. That is why
        // "I KNEW IT" kept vanishing off the top of its own bubble.
        val merged = mergeBlocks(onPage, recognizedLanguage)
            .filter { android.graphics.Rect.intersects(it.bounds, clamped) }
            .filter { block -> block.text.length >= 2 && block.text.any { it.isLetter() } }
            .take(MAX_BLOCKS_PER_PAGE)
        if (merged.isEmpty()) {
            val seen = recognized.joinToString(" | ") { it.text }.ifEmpty { "nothing at all" }
            return noText("nothing with letters inside the selection; the recognizer saw: $seen")
        }

        // Second pass: each bubble is re-read on its own at full resolution.
        // Scaling by the whole selection means a generous selection shrinks the
        // lettering; per-block scaling gives every bubble the same glyph size.
        //
        // Skipped entirely when the first pass came from the cloud: that pass is
        // both billed and better, and refinement is on-device, so it could only
        // ever trade a paid reading for a free worse one.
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
            val blocks = candidates.map { TranslatedBlock(it.text, "", it.bounds, it.confident) }
            return RegionTranslateResult.Success(
                PageTranslation(imageWidth, imageHeight, blocks),
                requested,
                used,
            )
        }

        val translated = translateBlocks(candidates, recognizedLanguage, to)
        // No dictionary knows it and no provider could translate it: a
        // watermark ("ARVENSCANS.COM") or lettering in the art read as noise.
        // Shown, it only covers the page with the same garbage in a box.
        val blocks = translated.filterNot { block ->
            (!block.confident && OcrText.isUntranslated(block.sourceText, block.translatedText))
                .also { unreadable ->
                    if (unreadable) logcat(LogPriority.DEBUG) { "Dropped unreadable '${block.sourceText}'" }
                }
        }
        if (blocks.isEmpty() && translated.isNotEmpty()) return noText("only unreadable text in the selection")
        if (blocks.isEmpty()) return failed("no block could be translated")

        return RegionTranslateResult.Success(
            PageTranslation(imageWidth, imageHeight, blocks),
            requested,
            used,
        )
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
     * The crop is sent unmodified: the contrast/upscale treatment exists to
     * help ML Kit and only degrades what the cloud engines see.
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

        // Comic lettering is stylised and often small on the page; enlarging
        // and hardening the contrast before OCR is what turns "swolos manshe"
        // back into "swordsmanship"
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
     * Detection runs on the contrast-boosted [detection] bitmap, which is what
     * that treatment was built for, but the crop handed to PaddleOCR comes from
     * the untouched [source]. The same reasoning already applies to the cloud
     * engines: the grayscale-and-contrast pass exists to help ML Kit, and only
     * degrades a model trained on ordinary images.
     */
    private suspend fun recognizeWithPaddle(
        detection: android.graphics.Bitmap,
        source: android.graphics.Bitmap,
        upscale: Float,
        language: TranslationSourceLanguage,
    ): RecognitionResult {
        val lines = recognizer.recognizeLines(detection, language)
        if (lines.isEmpty()) return recognizer.recognize(detection, language)

        val read = lines.map { line ->
            // Boxes come from the enhanced bitmap; the crop is taken from the
            // untouched one, so the model sees the page as it was drawn
            val bounds = android.graphics.Rect(
                (line.bounds.left / upscale).toInt(),
                (line.bounds.top / upscale).toInt(),
                (line.bounds.right / upscale).toInt(),
                (line.bounds.bottom / upscale).toInt(),
            ).apply {
                // ML Kit's box hugs the glyphs it found, and the recognizer is
                // handed exactly that — so a box a few pixels tight costs a
                // whole letter: "SAID SHE" came back as "AID SHE", with the S
                // still visible on the page beside the overlay. The pixels were
                // never in the image the model was given.
                //
                // Sideways is where it matters, because that is where a line
                // begins and ends — and where the detector clips a letter, it
                // clips a whole one, so the margin must be letter-sized: 12%
                // of the height recovered only a sliver of a clipped S, which
                // the model then read as P. Vertically the margin stays small
                // so it cannot drag in the line above.
                val sideways = (height() * LINE_CROP_SIDE_PADDING).toInt().coerceAtLeast(MIN_LINE_CROP_PADDING_PX)
                val vertical = (height() * LINE_CROP_VERTICAL_PADDING).toInt().coerceAtLeast(MIN_LINE_CROP_PADDING_PX)
                inset(-sideways, -vertical)
            }
            val crop = cropSafely(source, bounds) ?: return@map line
            val text = try {
                paddle.recognize(crop)
            } finally {
                crop.recycle()
            }
            if (text.isNullOrBlank()) line else line.copy(text = text)
        }
        return RecognitionResult(read, language)
    }

    /** Crops [bounds] from [bitmap], clamped to it; null when nothing is left. */
    private fun cropSafely(
        bitmap: android.graphics.Bitmap,
        bounds: android.graphics.Rect,
    ): android.graphics.Bitmap? {
        val rect = android.graphics.Rect(bounds)
        if (!rect.intersect(android.graphics.Rect(0, 0, bitmap.width, bitmap.height))) return null
        if (rect.width() <= 0 || rect.height() <= 0) return null
        return try {
            android.graphics.Bitmap.createBitmap(bitmap, rect.left, rect.top, rect.width(), rect.height())
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Line crop failed" }
            null
        }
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

    /**
     * Rejoins the per-line boxes a recognizer returns into whole bubbles. The
     * rules are in [OcrLayout]; this only converts to and from `Rect`.
     */
    private fun mergeBlocks(
        blocks: List<RecognizedBlock>,
        from: TranslationSourceLanguage,
    ): List<RecognizedBlock> {
        val items = blocks.map { block ->
            TextItem(
                block.text,
                TextBox(block.bounds.left, block.bounds.top, block.bounds.right, block.bounds.bottom),
            )
        }
        return OcrLayout.merge(items, from).map { item ->
            RecognizedBlock(
                item.text,
                android.graphics.Rect(item.box.left, item.box.top, item.box.right, item.box.bottom),
            )
        }
    }

    private suspend fun translateBlocks(
        recognized: List<RecognizedBlock>,
        from: TranslationSourceLanguage,
        to: String,
    ): List<TranslatedBlock> = coroutineScope {
        val semaphore = Semaphore(MAX_PARALLEL_TRANSLATIONS)
        // The other blocks of the selection serve as translation context
        // (consumed by DeepL; harmless for the other providers)
        val pageContext = recognized.joinToString("\n") { it.text }.take(MAX_CONTEXT_CHARS)
        recognized
            .map { block ->
                async {
                    semaphore.withPermit {
                        val translated = try {
                            translator.translate(block.text, from.langCode, to, pageContext)
                        } catch (e: Exception) {
                            logcat(LogPriority.WARN, e) { "Translation failed for block" }
                            null
                        }
                        translated?.let { TranslatedBlock(block.text, it, block.bounds, block.confident) }
                    }
                }
            }
            .awaitAll()
            .filterNotNull()
    }

    // region Overlay restore cache

    private val overlayCache = android.util.LruCache<String, PageTranslation>(OVERLAY_CACHE_SIZE)

    /** Last shown overlay for a page, so re-entering the page restores it. */
    fun cachedOverlay(pageKey: String): PageTranslation? = overlayCache.get(pageKey)

    /**
     * Merges [translation] into the stored overlay for [pageKey] and returns
     * the merged result (several selections on one page accumulate).
     */
    fun storeOverlay(pageKey: String, translation: PageTranslation): PageTranslation {
        val existing = overlayCache.get(pageKey)
        val merged = if (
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
        overlayCache.put(pageKey, merged)
        return merged
    }

    private fun android.graphics.Rect.asTextBox() = TextBox(left, top, right, bottom)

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

        private const val MAX_BLOCKS_PER_PAGE = 24
        private const val MAX_PARALLEL_TRANSLATIONS = 4
        private const val MAX_CONTEXT_CHARS = 1500
        private const val OVERLAY_CACHE_SIZE = 30

        // Extra area around a manual selection so partially-selected text
        // blocks are still recognized in full
        private const val REGION_PADDING = 0.35f
        private const val MIN_REGION_PADDING_PX = 48

        // ML Kit accuracy degrades on very large inputs and huge bitmaps waste memory
        private const val MAX_OCR_DIMENSION = 2560

        // Second-pass settings: crop margin around a block, the height its
        // crop is scaled to, and the ceiling on that scaling
        private const val BLOCK_PADDING = 0.14f
        private const val TARGET_BLOCK_HEIGHT = 640f
        private const val MAX_BLOCK_UPSCALE = 4f

        /**
         * Margins around a detected line before it is handed to the
         * recognizer, as shares of the line's height. Comic capitals are
         * roughly 0.6 of their height wide, so the sideways margin fits about
         * one whole letter — the unit the detector clips in.
         */
        private const val LINE_CROP_SIDE_PADDING = 0.55f
        private const val LINE_CROP_VERTICAL_PADDING = 0.12f
        private const val MIN_LINE_CROP_PADDING_PX = 3
    }
}
