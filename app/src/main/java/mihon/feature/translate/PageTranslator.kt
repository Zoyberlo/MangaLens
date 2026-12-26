package mihon.feature.translate

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import logcat.LogPriority
import mihon.feature.translate.debug.TraceCluster
import mihon.feature.translate.debug.TraceLine
import mihon.feature.translate.debug.TraceRecorder
import mihon.feature.translate.debug.toTextBox
import mihon.feature.translate.debug.toTrace
import tachiyomi.core.common.util.system.logcat
import kotlin.coroutines.cancellation.CancellationException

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
    private val chip: ChipModels,
    private val detector: PaddleTextDetector,
) {

    /** The engine the user asked for, before availability is considered. */
    fun requestedEngineFor(language: TranslationSourceLanguage): OcrEngine =
        translationPreferences.ocrEngineOverrides.get().ocrOverrideFor(language)
            ?: translationPreferences.ocrEngine.get()

    /**
     * The engine that will actually read a fresh selection, for [language]. A
     * per-language override wins over the global setting; an engine that is not
     * set up, or cannot produce block geometry, falls back to those on the
     * device so the automatic path never stops working. The reader reports that fallback, so
     * it is not mistaken for the chosen engine doing nothing.
     */
    fun primaryEngineFor(language: TranslationSourceLanguage): OcrEngine {
        val engine = requestedEngineFor(language)
        return when {
            engine == OcrEngine.ON_DEVICE -> engine
            engine.isCloud && engine.canDetectLayout && cloudRecognizer.isConfigured(engine) -> engine
            else -> onDeviceEngineFor(language)
        }
    }

    /**
     * What reads [language] without the net: our own models where they can. They
     * read English only. Pointing them at Japanese would return confident
     * gibberish, so the language decides this, not the user.
     */
    private fun onDeviceEngineFor(language: TranslationSourceLanguage): OcrEngine =
        if (paddle.isAvailable && language == TranslationSourceLanguage.ENGLISH) {
            OcrEngine.ON_DEVICE_PADDLE
        } else {
            OcrEngine.ON_DEVICE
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

    /** Whether someone translated a page lately, and so may well do it again. */
    fun wasUsedLately(): Boolean = chip.wasUsedLately()

    /**
     * Warms up the slow-to-start pieces of the pipeline so that a translation
     * about to be asked for is fast: loads the ML Kit model for the configured
     * source language and ours, and finds out which Gemini model there is, with
     * a key for it. Safe to call repeatedly. Not for one who only reads: it
     * takes half a gigabyte.
     */
    suspend fun warmUp() = coroutineScope {
        val from = translationPreferences.autoTranslateSourceLanguage.get()
        val to = translationPreferences.autoTranslateTargetLanguage.get()

        launch(Dispatchers.IO) {
            if (primaryEngineFor(from) != OcrEngine.ON_DEVICE_PADDLE) return@launch
            chip.prepare()
            // Beside the chip each is made only when it is wanted
            if (!chip.isTrusted()) {
                paddle.preload()
                detector.preload()
            }
        }
        // Building the word filter takes a moment; do it here rather than
        // on the first bubble the user is waiting for
        launch(Dispatchers.IO) { lexicon.preload() }

        try {
            recognizer.preload(from)
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "OCR warm-up failed" }
        }

        if (from.langCode != to) {
            try {
                translator.prepare()
            } catch (e: Exception) {
                logcat(LogPriority.WARN, e) { "Translator warm-up failed" }
            }
        }
    }

    /**
     * Translates a user-selected region of a page. [region] is in the
     * coordinate space of the *displayed* source image, whose width is
     * [regionSpaceWidth] — it may be downsampled relative to [page]
     * (long strips decoded through Coil), so coordinates are rescaled, for a very large page into
     * half as many pixels each way ([HalfPageImage]). Returned block bounds are in
     * displayed-source space via the returned [PageTranslation] dimensions.
     *
     * [display] decides original-first: it applies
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
     *
     * [series]: any name for it, under which Gemini's last pages and names are remembered
     * ([SeriesMemory]). It is sent nowhere. [title]: what the series is called, which Gemini is told.
     */
    suspend fun translateRegion(
        page: PageImage,
        region: android.graphics.Rect,
        regionSpaceWidth: Int,
        display: TranslateResultDisplay = translationPreferences.translateResultDisplay.get(),
        trace: TraceRecorder? = null,
        bubbles: Boolean = false,
        series: String? = null,
        title: String? = null,
        onShown: (suspend (PageTranslation) -> Unit)? = null,
    ): RegionTranslateResult {
        translator.connect()
        if (regionSpaceWidth <= 0) return noText("the page has no measured width yet")
        val from = translationPreferences.autoTranslateSourceLanguage.get()
        val to = translationPreferences.autoTranslateTargetLanguage.get()
        if (from.langCode == to) return failed("source and target language are both $to")

        if (page.width <= 0 || page.height <= 0) return unread("the page image could not be decoded")
        val image = if (OcrLayout.shrinkOf(page.width, page.height) > 1) HalfPageImage(page) else page
        val imageWidth = image.width
        val imageHeight = image.height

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
        val beside = (clamped.width() * REGION_PADDING).toInt().coerceAtLeast(MIN_REGION_PADDING_PX)
        val usual = (clamped.height() * REGION_PADDING).toInt().coerceAtLeast(MIN_REGION_PADDING_PX)
        fun padded(above: Int) = android.graphics.Rect(clamped).apply {
            inset(-beside, -above)
            intersect(imageRect)
        }
        // A screen of a strip fits in one band, and with all of this a second one began past the selection:
        // read for nothing, and everything decoded twice for it
        val most = (MAX_OCR_DIMENSION - clamped.height()) / 2
        val padded = padded(usual).takeIf { it.height() <= MAX_OCR_DIMENSION || most < MIN_REGION_PADDING_PX }
            ?: padded(most)

        // A tall selection used to be downsampled to fit the recognizer's
        // input, which shrank the lettering and lost the smaller lines — so
        // selecting more of a bubble read it worse. Bands keep every part of
        // the selection at the resolution a small selection would have got.
        val bands = OcrLayout.splitIntoBands(
            TextBox(padded.left, padded.top, padded.right, padded.bottom),
            MAX_OCR_DIMENSION,
            BAND_OVERLAP_PX,
        )

        // The bubble search needs the pixels in grey, whatever the lines are: made beside the reading, and from the
        // same bitmap when the region is read in one piece
        val whole = if (bubbles && bands.size == 1) decoded(image, padded) else null
        var grey: RegionPixels? = null
        var used = primaryEngineFor(from)
        val recognition = try {
            coroutineScope {
                if (bubbles) launch(Dispatchers.Default) { grey = greyOf(image, padded, whole) }
                try {
                    val engine = used
                    val perBand = bands.map { band ->
                        val rect = android.graphics.Rect(band.left, band.top, band.right, band.bottom)
                        recognizeBand(image, rect, clamped, engine, from, whole) { used = it }
                    }
                    val blocks = perBand.flatMap { it.blocks }
                    val language = perBand.firstOrNull { it.blocks.isNotEmpty() }?.language ?: from
                    RecognitionResult(blocks, language)
                } catch (e: Exception) {
                    logcat(LogPriority.WARN, e) { "Text recognition failed" }
                    null
                }
            }
        } catch (e: Throwable) {
            // The page was left. The scope has waited for both, so nobody reads the bitmap any more
            grey?.close()
            whole?.recycle()
            throw e
        }
        val pixels = grey
        if (pixels == null) whole?.recycle()
        if (recognition == null) {
            pixels?.close()
            return unread("recognition failed, see above")
        }

        // The recognizer may have fallen back to another script's model; the
        // translation has to follow it, not the configured setting
        val recognizedLanguage = recognition.language
        val recognized = recognition.blocks
        if (recognizedLanguage.langCode == to) {
            pixels?.close()
            return failed("the text was read as ${recognizedLanguage.langCode}, which is the target language")
        }

        val lineBoxes = recognized.map { it.bounds.asTextBox() }
        val selection = clamped.asTextBox()
        val seen = pixels?.let { findBubbles(it, lineBoxes, SelectionReach(selection, lineBoxes)) }
        val ink = seen?.ink ?: PageInk.NONE

        // Dedupe, group by bubble, then filter by the selection: the order
        // matters, see OcrLayout.layOut
        val items = recognized.map {
            TextItem(
                it.text,
                it.bounds.asTextBox(),
                it.corners,
                isDoubtful = it.trace?.doubtful == true,
                cutFrom = it.trace?.cutFrom?.toTextBox(),
                isByRegion = it.trace?.detector == true,
            )
        }
        val framed = mutableSetOf<TextBox>()
        val layout = OcrLayout.layOut(
            items,
            recognizedLanguage,
            selection,
            ink,
            isStrip = RegionReader.stripWidth(imageWidth, imageHeight) != null,
            // Without the bubbles nobody knows what is drawn and what is said
            sounds = if (seen == null) SoundWords() else lexicon.costs.sounds,
            isFramed = { box ->
                (seen != null && SoundFrame.isRound(box, seen.luma)).also { if (it) framed += box }
            },
            isWord = lexicon.check,
        )
        val keptClusters = layout.kept

        trace?.let { recorder ->
            recorder.engine = used.name
            recorder.language = recognizedLanguage.name
            recorder.repair = translationPreferences.repairRecognizedWords.get() &&
                recognizedLanguage == TranslationSourceLanguage.ENGLISH &&
                recognized.none { it.trace?.read != null }
            recorder.imageWidth = imageWidth
            recorder.imageHeight = imageHeight
            recorder.selection = selection
            recorder.lines = recognized.map { line ->
                line.trace ?: TraceLine(box = line.bounds.asTextBox().toTrace(), mlKit = line.text)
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
                        framed = true.takeIf { cluster.box in framed },
                    )
                },
            )
        }

        if (keptClusters.isEmpty()) {
            seen?.close()
            val read = recognized.joinToString(" | ") { it.text }.ifEmpty { "nothing at all" }
            return noText("nothing with letters inside the selection; the recognizer saw: $read")
        }

        // The dictionary only knows English, so it only gets a say when English
        // is what was read
        val checkWord = lexicon::contains.takeIf {
            translationPreferences.repairRecognizedWords.get() &&
                recognizedLanguage == TranslationSourceLanguage.ENGLISH
        }
        val candidates = keptClusters.map { index ->
            val text = layout.blocks[index].text
            // Not after LineReader: it has weighed every word against both models,
            // and what it left unknown is names ("SAMA" would become "SOMA")
            val repaired = checkWord
                ?.takeIf { recognized.none { line -> line.trace?.read != null } }
                ?.let { OcrText.repairLetterConfusions(OcrText.repairDigitConfusions(text, it), it) }
                ?: text
            // Words no dictionary knows are the remaining signal that a reading
            // is a guess. Loose on purpose: comic dialogue is full of names and
            // sound effects no dictionary holds.
            val confident = checkWord == null ||
                OcrText.unknownWordRatio(repaired, checkWord) <= OcrText.MAX_UNKNOWN_WORDS
            RecognizedBlock(repaired, layout.blocks[index].box.toRect(), confident)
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
        val shown = onShown.takeIf { display == TranslateResultDisplay.OVERLAY }
        val translated = seen.use {
            coroutineScope {
                // What the blocks stand on takes as long as the answer at times, and the request needs only their texts
                val placed = async(Dispatchers.Default) {
                    // Nothing asks for the page's pixels after that, and the answer may take seconds
                    placed(candidates, items, layout, seen).also { seen?.close() }
                }
                if (originalFirst) {
                    TranslatedBlocks(placed.await().map { it.translated("") }, translatedCount = 0)
                } else {
                    translateBlocks(
                        candidates,
                        placed,
                        recognizedLanguage,
                        to,
                        TextTranslator.PagePlace(
                            series,
                            candidates.map { it.bounds.asTextBox() },
                            imageWidth,
                            imageHeight,
                            // Strips are Korean and Chinese for the most part, pages Japanese
                            rightToLeft = RegionReader.stripWidth(imageWidth, imageHeight) == null,
                            title = title,
                        ),
                        onFinal = { position, translation, dropped ->
                            trace?.updateCluster(keptClusters[position]) {
                                it.copy(
                                    translation = translation,
                                    dropped = dropped ?: "not translated".takeIf { translation == null },
                                )
                            }
                        },
                    ) { ready ->
                        shown?.invoke(PageTranslation(imageWidth, imageHeight, ready))
                    }
                }
            }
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
     * [blocks], which are those [layout] keeps of [items], with what each stands on and how it is lettered. On any
     * failure as they are, in plain boxes: their translations are on the way.
     */
    private fun placed(
        blocks: List<RecognizedBlock>,
        items: List<TextItem>,
        layout: SelectionLayout,
        seen: SeenRegion?,
    ): List<RecognizedBlock> = try {
        onTheirGrounds(blocks, items, layout, seen)
    } catch (e: Throwable) {
        logcat(LogPriority.WARN, e) { "What the blocks stand on could not be told" }
        blocks
    }

    private fun onTheirGrounds(
        blocks: List<RecognizedBlock>,
        items: List<TextItem>,
        layout: SelectionLayout,
        seen: SeenRegion?,
    ): List<RecognizedBlock> {
        val ink = seen?.ink ?: PageInk.NONE
        val started = System.nanoTime()
        val grounds = BlockGrounds.of(items, layout, ink, seen)
        val known = System.nanoTime()
        val styles = seen?.let { LetterStyles.of(items, layout, grounds, it) }
        logcat(LogPriority.DEBUG) {
            "Grounds of ${grounds.size} blocks: ${(known - started) / 1_000_000} ms, " +
                "their lettering ${(System.nanoTime() - known) / 1_000_000} ms: " +
                styles?.groupingBy { it }?.eachCount()?.entries?.joinToString { "${it.value} ${it.key}" }
        }
        return blocks.mapIndexed { position, block ->
            val ground = grounds[position]
            block.copy(
                bounds = ground.box.toRect(),
                bubble = ground.bubble,
                lettering = ground.lettering,
                ground = if (ground.bubble == null) {
                    ground.boxColour
                } else {
                    ink.bubble(layout.blocks[ground.index].members.first())?.let { seen?.grounds?.get(it) }
                },
                turned = ground.turned,
                plain = ground.plain,
                patch = ground.patch,
                outside = ground.outside,
                style = styles?.get(position) ?: LetterStyle.REGULAR,
            )
        }
    }

    /**
     * The [region] of [image] for the bubble search, from [whole] if that is decoded already. Null on any
     * failure, the memory running out on a long strip among them: the lines are grouped by their boxes alone.
     */
    private fun greyOf(
        image: PageImage,
        region: android.graphics.Rect,
        whole: android.graphics.Bitmap?,
    ): RegionPixels? {
        val bitmap = whole ?: decoded(image, region) ?: return null
        return try {
            RegionPixels(region, bitmap)
        } catch (e: Throwable) {
            logcat(LogPriority.WARN, e) { "Bubbles: the region could not be made grey" }
            // Another may still be reading the one given
            if (whole == null) bitmap.recycle()
            null
        }
    }

    /** [region] of [image], null when it can't be decoded. */
    private fun decoded(image: PageImage, region: android.graphics.Rect): android.graphics.Bitmap? = try {
        image.decodeRegion(region)
    } catch (e: Exception) {
        logcat(LogPriority.WARN, e) { "The region could not be decoded" }
        null
    }

    /**
     * The speech bubbles around [lines] (`BubbleDetector`), in [pixels], which this
     * closes when there are none to be had. Null then, as on any failure: the
     * lines are grouped by their boxes alone. The caller closes what it gets.
     */
    private fun findBubbles(pixels: RegionPixels, lines: List<TextBox>, reach: SelectionReach): SeenRegion? = try {
        if (lines.isEmpty()) {
            pixels.close()
            null
        } else {
            val started = System.nanoTime()
            val ink = BubbleDetector.detect(pixels.luma, lines, reach::contains)
            val filled = System.nanoTime()
            val grounds = ink.bubbles.mapIndexed { index, bubble ->
                // Read at once: asking the bitmap for each pixel takes longer than all the rest
                val area = pixels.luma.clip(bubble.box) ?: return@mapIndexed null
                val own = pixels.read(area)
                BubbleGround.of(bubble, lines.filterIndexed { line, _ -> ink.bubble(line) == index }) { x, y ->
                    val row = y.coerceIn(area.top, area.bottom - 1) - area.top
                    own.pixels[row * own.width + x.coerceIn(area.left, area.right - 1) - area.left]
                }
            }
            logcat(LogPriority.DEBUG) {
                "Bubbles: ${ink.bubbles.size} for ${ink.bubbleOf.count { it != null }} of ${lines.size} lines " +
                    "in ${pixels.luma.width}x${pixels.luma.height}, " +
                    "${ink.bubbles.count { it.second }} by the second search, " +
                    "${grounds.count { it != null }} not white, ${(System.nanoTime() - started) / 1_000_000} ms " +
                    "(find ${(filled - started) / 1_000_000}); grey beside the reading, ${pixels.took} ms"
            }
            SeenRegion(pixels, ink, grounds)
        }
    } catch (e: Exception) {
        logcat(LogPriority.WARN, e) { "Bubbles: detection failed" }
        pixels.close()
        null
    }

    /** The [region] of a page in [bitmap], which it holds until closed: in grey, and in colour where asked. */
    private class RegionPixels(region: android.graphics.Rect, private val bitmap: android.graphics.Bitmap) :
        AutoCloseable {

        private val started = System.nanoTime()

        // A decoder may hand back a smaller bitmap than asked; read what came
        private val width = minOf(bitmap.width, region.width())
        private val height = minOf(bitmap.height, region.height())
        val luma = Luma.fromRows(region.left, region.top, width, height) { y, row ->
            bitmap.getPixels(row, 0, width, 0, y, width, 1)
        }

        /** How long the grey took, in ms. */
        val took = (System.nanoTime() - started) / 1_000_000

        fun colour(x: Int, y: Int): Int =
            bitmap.getPixel((x - luma.left).coerceIn(0, width - 1), (y - luma.top).coerceIn(0, height - 1))

        fun read(box: TextBox): Pixels {
            val pixels = IntArray(box.width * box.height)
            bitmap.getPixels(pixels, 0, box.width, box.left - luma.left, box.top - luma.top, box.width, box.height)
            return Pixels(pixels, box.width, box.height)
        }

        override fun close() = bitmap.recycle()
    }

    /** The region read, [pixels], with its bubbles, whose [grounds] are their colours. */
    private class SeenRegion(private val pixels: RegionPixels, val ink: PageInk, val grounds: List<Int?>) :
        BlockGrounds.Page, AutoCloseable by pixels {
        override val luma: Luma get() = pixels.luma
        override fun read(box: TextBox): Pixels = pixels.read(box)
    }

    private fun RecognizedBlock.translated(translation: String) = TranslatedBlock(
        sourceText = text,
        translatedText = translation,
        bounds = bounds,
        confident = confident,
        bubble = bubble,
        lettering = lettering,
        ground = ground,
        turned = turned,
        plain = plain,
        patch = patch,
        outside = outside,
        style = style,
    )

    /**
     * Every "No text recognized" toast leaves a line saying which check
     * produced it. Without one, a report like "it said no text at 14:32"
     * finds nothing in the log at all.
     */
    private fun noText(reason: String): RegionTranslateResult {
        logcat(LogPriority.INFO) { "No text: $reason" }
        return RegionTranslateResult.NoText
    }

    private fun unread(reason: String): RegionTranslateResult {
        logcat(LogPriority.WARN) { "The page could not be read: $reason" }
        return RegionTranslateResult.Unread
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
     * without the enlargement the automatic pass gives small regions. [block] is in
     * the pixels the page was read in.
     */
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
            val shrink = OcrLayout.shrinkOf(image.width, image.height)
            val crop = android.graphics.Rect(bounds).apply {
                inset(-padX, -padY)
                set(left * shrink, top * shrink, right * shrink, bottom * shrink)
            }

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
     * **full-image** coordinates, in which the [selection] is too. [given]: the
     * band when it was decoded already, whoever did that recycles it.
     * [onFallback] gets the engine that read it when [engine] gave nothing.
     */
    private suspend fun recognizeBand(
        image: PageImage,
        band: android.graphics.Rect,
        selection: android.graphics.Rect,
        engine: OcrEngine,
        language: TranslationSourceLanguage,
        given: android.graphics.Bitmap?,
        onFallback: (OcrEngine) -> Unit,
    ): RecognitionResult {
        val decoded = given ?: image.decodeRegion(band) ?: return RecognitionResult(emptyList(), language)

        // Comic lettering is stylised and often small on the page; enlarging a
        // small region gives each glyph more pixels to be read from
        val upscale = ocrUpscaleFor(decoded)
        val bitmap = if (upscale > 1f) upscaleForOcr(decoded, upscale) else decoded

        val result = try {
            val byCloud = if (engine.isCloud) {
                cloudRecognizer.recognize(engine, bitmap, language)?.takeIf { it.isNotEmpty() }
            } else {
                null
            }
            val onDevice = if (engine.isCloud) onDeviceEngineFor(language) else engine
            if (engine.isCloud && byCloud == null) onFallback(onDevice)
            when {
                byCloud != null -> RecognitionResult(byCloud, language).shrunkBy(upscale)
                onDevice == OcrEngine.ON_DEVICE_PADDLE -> chip.readingPage {
                    recognizeWithPaddle(
                        bitmap,
                        decoded,
                        upscale,
                        language,
                        selection = android.graphics.Rect(selection)
                            .apply { offset(-band.left, -band.top) }.asTextBox(),
                        stripWidth = RegionReader.stripWidth(image.width, image.height),
                    )
                }
                else -> recognizer.recognize(bitmap, language).shrunkBy(upscale)
            }
        } finally {
            if (bitmap !== decoded) bitmap.recycle()
            if (decoded !== given) decoded.recycle()
        }

        val moved = result.blocks.map { block ->
            block.copy(
                bounds = android.graphics.Rect(block.bounds).apply { offset(band.left, band.top) },
                corners = block.corners?.mapIndexed { i, at -> at + if (i % 2 == 0) band.left else band.top },
                trace = block.trace?.movedBy(band.left, band.top),
            )
        }
        return RecognitionResult(moved, result.language)
    }

    /** This result, read on a picture enlarged [scale] times, in the original's pixels. */
    private fun RecognitionResult.shrunkBy(scale: Float): RecognitionResult = RecognitionResult(
        blocks.map { block ->
            block.copy(
                bounds = android.graphics.Rect(
                    (block.bounds.left / scale).toInt(),
                    (block.bounds.top / scale).toInt(),
                    (block.bounds.right / scale).toInt(),
                    (block.bounds.bottom / scale).toInt(),
                ),
                corners = block.corners?.map { it / scale },
                words = block.words.map { word -> FoundWord(word.text, word.box.map { (it / scale).toInt() }) },
            )
        },
        language,
    )

    /**
     * ML Kit finds the lines, and [LineReader] reads them: PaddleOCR, a second
     * recognizer where the two disagree, and the ink ML Kit's boxes miss. Boxes
     * come back in [source]'s pixels.
     *
     * The layout ML Kit produces is accurate even on lettering it cannot read,
     * so only the reading is replaced. Detection runs on the enlarged
     * [detection] bitmap, but the lines are cut out of the untouched [source],
     * so the models read the lettering at the page's own resolution. What is far
     * from the [selection], in the same pixels, is not read. [stripWidth]: when
     * this is a piece of a long strip.
     *
     * Only for English ([primaryEngineFor]): both models are.
     */
    private suspend fun recognizeWithPaddle(
        detection: android.graphics.Bitmap,
        source: android.graphics.Bitmap,
        upscale: Float,
        language: TranslationSourceLanguage,
        selection: TextBox,
        stripWidth: Int?,
    ): RecognitionResult = coroutineScope {
        val began = System.nanoTime()
        val page = source.toPixels()
        fun sinceBegan() = (System.nanoTime() - began) / 1_000_000
        // Until the chip is ready: made while ML Kit looks for the lines
        launch(Dispatchers.IO) {
            paddle.preload()
            openOcr.preload()
        }
        val regions = async(Dispatchers.Default) {
            detector.find(page, stripWidth, selection).also {
                logcat(LogPriority.DEBUG) { "Detector: ${it.size} regions after ${sinceBegan()} ms" }
            }
        }
        val lines = recognizer.recognizeLines(detection, language)
        logcat(LogPriority.DEBUG) { "ML Kit: ${lines.size} lines after ${sinceBegan()} ms" }
        // Loads beside the first reading, which takes longer
        val found = RecognitionResult(lines, language).shrunkBy(upscale).blocks
        launch(Dispatchers.IO) {
            openOcr.preloadFor(
                found.mapNotNull { OcrLayout.lineCrop(it.bounds.asTextBox(), page.width, page.height) },
            )
        }
        val started = System.nanoTime()
        val read = try {
            lineReader.read(
                page,
                found.map { FoundLine(it.bounds.asTextBox(), it.corners, it.text, it.words) },
                selection,
                find = { piece -> detector.find(piece) },
                // Not waited for before the first look at the lines, which takes longer
                regions = { runBlocking { regions.await() } },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // Out of memory too. ML Kit's own reading is worse than theirs, and better than none
            logcat(LogPriority.WARN, e) { "Reading the lines failed: ML Kit's readings stay" }
            return@coroutineScope RecognitionResult(found, language)
        }
        logcat(LogPriority.DEBUG) {
            val added = read.lines.count { it.found == null }
            val wider = read.lines.count { line -> line.found?.let { it.box != line.box } == true }
            "Read ${found.size} lines, ${read.readTwice} of them twice, in " +
                "${(System.nanoTime() - started) / 1_000_000} ms (${read.times}); $wider boxes widened, " +
                "$added lines added, ${found.size + added - read.lines.size} halves joined"
        }
        if (read.lines.isEmpty()) {
            // Neither finder has a line; ML Kit may know the page for another script's
            recognizer.recognize(detection, language).shrunkBy(upscale)
        } else {
            RecognitionResult(read.lines.map { it.toBlock() }, language)
        }
    }

    private val lineReader = LineReader(lexicon.costs, paddle::recognize, openOcr::recognize)

    private fun ReadLine.toBlock() =
        RecognizedBlock(text = text, bounds = box.toRect(), corners = corners, trace = TraceLine.of(this))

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
     * dropped, for the debug trace. [placed]: the same blocks with all the overlay
     * needs, which the first one shown has to wait for.
     */
    private suspend fun translateBlocks(
        recognized: List<RecognizedBlock>,
        placed: Deferred<List<RecognizedBlock>>,
        from: TranslationSourceLanguage,
        to: String,
        place: TextTranslator.PagePlace,
        onFinal: (index: Int, translation: String?, dropped: String?) -> Unit = { _, _, _ -> },
        onReady: suspend (List<TranslatedBlock>) -> Unit,
    ): TranslatedBlocks {
        // The other blocks of the selection serve as translation context
        // (consumed by DeepL; harmless for the other providers)
        val pageContext = recognized.joinToString("\n") { it.text }.take(MAX_CONTEXT_CHARS)
        val kept = arrayOfNulls<TranslatedBlock>(recognized.size)
        var translatedCount = 0
        val lock = Mutex()
        val texts = recognized.map { it.text }
        translator.translateAll(texts, from.langCode, to, pageContext, place) { index, translation ->
            if (translation == null) {
                onFinal(index, null, null)
                return@translateAll
            }
            val block = placed.await()[index].translated(translation)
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

        private const val MIN_REGION_PADDING_PX = 48

        // ML Kit accuracy degrades on very large inputs and huge bitmaps waste memory
        private const val MAX_OCR_DIMENSION = 2560

        // Round a block that the cloud reads again
        private const val BLOCK_PADDING = 0.14f
    }
}
