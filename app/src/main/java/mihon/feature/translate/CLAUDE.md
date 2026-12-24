# mihon/feature/translate — the translation feature (AI context)

> 🔁 **Changed files here? Update this table and [`.agent/context/features/translate.md`](../../../../../../../.agent/context/features/translate.md) in the SAME change**: the self-update rule in [`AGENTS.md`](../../../../../../../AGENTS.md). Non-obvious "why" → [`decisions.md`](../../../../../../../.agent/context/decisions.md). Map of everything: [`.agent/INDEX.md`](../../../../../../../.agent/INDEX.md).

Fork-only: edit freely. How the feature behaves (the flow, engines, providers,
quotas, caching, the overlay's buttons) is in
[`features/translate.md`](../../../../../../../.agent/context/features/translate.md);
this file says which file does what, and the rules for working here. Its UI
outside this folder (settings screens, the reader dialog's Translation tab) is
listed there under "Files".

| File | Main pieces | Responsibility |
|------|-------------|----------------|
| **Reader glue** | | |
| `ReaderTranslationController.kt` | `start`, `startSelection`, `translateFullPage`, `startManualTranslate`, `onPhraseSelected`, `showTranslationResult`, `openTextEditor`, `savePageActions`, `onReaderScrolled`, `hidePanel`, `quotaMessage` | The reader's half, kept out of `ReaderActivity` (which holds one and forwards to it). `start` runs `PageTranslator.warmUp` and turns quota events into toasts. Adds the selector and the bottom panel to `android.R.id.content`, over the Compose reader, and routes a finished selection to the current viewer: `relativeTo` moves the rect from the content frame into the inset-padded viewer. Knows `PagerViewer` and `WebtoonViewer`, and hands `WebGpuViewer` to `webgpu/WebGpuPanelTranslation`. |
| `PageTranslationBinder.kt` | `bind`, `recycle`, `restoreCached`, `translateRegion`, `page` / `image` / `toSource` | Everything a page holder does for translation; `PagerPageHolder` and `WebtoonPageHolder` each own one and supply the image view, the page key (`chapterId:pageIndex`) and the processed page bytes. Wires the overlay's callbacks, runs a selection through `PageTranslator` on IO, draws each box as its block is final (overlay display, only while the holder still shows that page), shows the final result (overlay, or panel in panel mode; toasts for no text, failure and engine fallback), translates / edits / cloud-retries a single block, and restores the cached overlay once the image is on screen. Writes the one INFO `Translate area: …` line per selection, with the time to the first box. Records the trace of each translation for the save button; dev builds: saves the fixture, draws the debug view. |
| `RegionResultText.kt` | `describe`, `describePage`, `toastEngineFallback` | What a selection's result says: the INFO line's wording, the "Manga - Chapter, page" place, the engine-fallback toast. Shared by the binder and the WebGPU path so both report alike. |
| `PageCoordinates.kt` | `PageCoordinates.of(view)`, `viewToSource`, `sourceToView`, `sourceWidth` | The only place that knows how a page view maps to its image: `SubsamplingScaleImageView` (paged) or `WebtoonStripImageView` (long strip, top-left aligned, zoomed by the recycler). Null for animated images and unlaid views. Used by `ReaderPageImageView.viewToSourceRect` / `sourceWidth` and by the overlay. |
| `TranslationGraph.kt` | `Context.translationGraph` | Metro `@ContributesTo(AppScope::class)` interface: how code outside the graph (reader, holders, settings screens) reaches the feature's singletons without a line in `AppGraph`. |
| **WebGPU reader** (`webgpu/`) | | |
| `webgpu/WebGpuPanelTranslation.kt` | `translate(viewer, rect)` | A selection in the WebGPU reader: captures the layout (retrying next frame for up to 0.5 s), cuts the selection by page (24 dp minimum), reads each page's raw stream through `GpuDecoderPageImage`, translates with display PANEL, joins the pages into one panel in reading order. Toasts only when no page read anything. |
| `webgpu/WebGpuLayout.kt` | `WebGpuLayout.capture`, `VisiblePage` | Reads the live viewer once: the `SurfaceView`'s origin in the content frame, then the pages on screen (paged, spread sides, or the strip walk with a consistent `currentPage`/`scrollY` read). Skips what is not a real decoded page. Mihon's state only, never `getPage()`. |
| `webgpu/WebGpuGeometry.kt` | `WebGpuGeometry.single` / `spreadSide` / `strip`, `PageMapping`, `SurfaceBox`, `ImageBox`, `ShownImage`, `StripSlot` | Pure math: where the WebGPU reader draws a page on its surface, and surface ↔ image pixels. The formulas are the spec's "Coordinates" (`.agent/specs/webgpu-translation.md`); covered by `WebGpuGeometryTest`. |
| **Pipeline** | | |
| `PageTranslator.kt` | `translateRegion` (bytes, or a `PageImage` + `display` + `bubbles`), `findBubbles`, `warmUp`, `requestedEngineFor` / `primaryEngineFor` / `retryEngineFor`, `isRetryEngineUsable`, `retryBlockWithCloud`, `translateSingle`, `cachedOverlay` / `storeOverlay` / `previewOverlay` / `replaceOverlay` / `updateOverlayBlock` | Orchestration: rescale the selection to full-image pixels, pad it, decode just that region through a `PageImage`, split it into bands, recognize, find the bubbles (classic readers), repair, group and filter the blocks, translate them, and report each kept block as it is final (`onShown`). Fills a `TraceRecorder` when given one. The byte-array overloads are the classic readers' and wrap `BitmapRegionPageImage`. Chooses the engine and falls back to on-device when the chosen one cannot run. Owns the per-page overlay cache. |
| `PageImage.kt` | `PageImage`, `BitmapRegionPageImage`, `HalfPageImage`, `GpuDecoderPageImage` | The pixels OCR reads: size and region decode, in full-image pixels, always ARGB_8888. Classic readers: `BitmapFactory` + `BitmapRegionDecoder` on the raw image. WebGPU reader: `ca.mpreg.imagedecoder`, the decoder that reader draws with (its size, orientation and formats). |
| `PageTextRecognizer.kt` | `recognize`, `recognizeLines` | ML Kit, one cached recognizer per source language; retries with another script's model when the text looks like the wrong script (`OcrText.fallbackLanguageFor`). `recognizeLines` gives the line boxes PaddleOCR reads. |
| `PaddleTextRecognizer.kt`, `PaddleReader.kt`, `OpenOcrTextRecognizer.kt`, `OpenOcrReader.kt` | `preload`, `recognize(lines)`; `PaddleReader.read`, `OpenOcrReader.read` | The two English line recognizers, through ONNX Runtime, giving each step's probabilities: PP-OCRv5 (several lines at once) and OpenOCRv2 (in batches, held to English characters). Models from assets. The readers have no Android in them, so the JVM tests run them. |
| `PaddleTextDetector.kt`, `RegionReader.kt`, `TextRegions.kt` | `find`; `RegionReader.find` / `stripWidth`; `TextRegions.decode` / `withoutDoubles`, `TextRegion` | The second finder of lines beside ML Kit: PP-OCRv6's small detector, how it is run, and (pure) from its map to turned boxes. Same split. Covered by `TextRegionsTest`, `RegionReaderTest` and `RegionPagesTest`. |
| `LineReader.kt`, `SelectionReach.kt`, `LineCuts.kt`, `AxisCut.kt`, `SideBySide.kt` | `LineReader.read`, `FoundLine`, `ReadLine`; `SelectionReach.reaches`; `LineCuts.cut` / `uncrossed`; `SideBySide.map` / `start` | Pure: reads a page's English lines, but for those too far from the selection (`SelectionReach.kt`). Cuts a line that runs across two texts (`LineCuts.kt`: by gaps; `AxisCut.kt`: by the axes of the lines round it), takes each out of the page (flat if it leans), PaddleOCR first, the second model where needed, the vote, then the missed ink and the second finder's regions. Run by the phone and by `RereadPagesTest`. `SideBySide`: the four threads the page's work is spread over. |
| `WordVote.kt`, `LineScores.kt` | `WordVote.decide` / `needsSecond`, `WordCosts`, `ReadWords`; `LineScores.best` / `logProbability` / `READINGS_VERSION` | Pure: the choice between readings word by word, on the models' probabilities for each step of a line. Bump the version with any change to how a line is read. |
| `MissedInk.kt`, `RowSearch.kt`, `RegionFit.kt`, `LeaningTexts.kt`, `RegionRows.kt`, `Rows.kt`, `Pixels.kt` | `MissedInk.find`; `RowSearch.linesOfRegions` / `withWholeRows` / `withMissedRows`; `RegionFit.fitted`; `LeaningTexts.straightened`; `RegionRows.untangled`; `RowJudge`, `RowCrop`, `Look`; `Pixels.crop` / `straightened` / `resizedBicubic` / `resizedBilinear` | Pure: letters beside a line that ML Kit's box misses; rows it missed or found a scrap of, from the second finder's regions and from ink, and whether they are text; lines fitted to their regions; leaning texts read level; tangles of lines read as the regions have them; what they share; a page's or line's pixels and what is done to them. |
| `PaddleSelfTest.kt` | `PaddleSelfTest` | Renders a line, finds it and reads it back: the "Test on-device recognition" row. |
| `CloudTextRecognizer.kt` | `recognize`, `isConfigured`, `testEngine`, `listGeminiModels`, `lastError`, `usedThisMonth` / `monthlyLimit` | Google Vision, Azure Read and Gemini on the user's own keys, each metered by a `QuotaTracker`. Returns null on any failure and keeps the service's own error text for the settings screen. |
| `TextTranslator.kt` | `translate`, `translateAll`, `lookupVariants`, `lastAutoProvider`, `deeplUsedThisMonth` | The providers (the Auto chain, Google, DeepL, Lingva, MyMemory), the in-memory LRU and the `DiskLruCache`, Lingva instance backoff, the call timeouts (8 s; 2.5 s for Lingva and MyMemory). Every Google call goes through `GoogleClients`. `translateAll` sends a page's blocks to Google in one request and reports each as it is final. Refuses and never caches an answer with no letters; the chain's echo rules are in `decisions.md`. |
| `GoogleClients.kt` | `call`, `isResting`, `CLIENTS`, `COOLDOWN_MS` | Pure, clock injected: which `client=` of Google's keyless endpoint a request goes through (`gtx`, `at`, `dict-chrome-ex`), each resting 10 min after an HTTP 429. Covered by `GoogleClientsTest`. |
| `GoogleBatch.kt` | `chunks`, `join`, `split`, `encodedLength` | Pure: how a page's texts share one Google request (newline-joined, 1500 characters or 8000 encoded bytes a request) and come back apart. Android-free, covered by `GoogleBatchTest`. |
| `OcrText.kt`, `EnglishText.kt`, `TextSlips.kt` | `normalizeForTranslation`, `repairDigitConfusions`, `repairLetterConfusions`, `unknownWordRatio`, `fallbackLanguageFor`, `isUntranslated`, `isLetterlessAnswer`, `isSingleWord`, `echoDropReason`, `withCapitalsOf`, `isLongEnough`, `holdsSiteAddress`; `EnglishText.joinBroken` / `withCapitals` / `withoutStrayCapitals` / `withApostrophes`; `TextSlips.mended` | Pure text rules, Android-free, covered by `OcrTextTest`, `EnglishTextTest` and `TextSlipsTest`. `EnglishText`: which hyphens at a line's end stay, and the capitals of "I" and of likely names, by the list of everyday words. `withCapitalsOf`: a line's text keeps the capitals another reading of it has. |
| `OcrLayout.kt` | `TextBox`, `TextItem`, `Cluster`, `SelectionLayout`, `OcrLayout.layOut` / `cluster` / `merge` / `canJoin` / `isVerticalLettering` / `turnedBox` / `lineCrop` / `orderForReading` / `skipReason` / `splitIntoBands` / `dedupeOverlapping` / `dedupeIndices` | Pure geometry: `layOut` is the whole step from lines to the blocks translated (dedupe, grouping by bubble and line to line, selection and letters filters, cap), the one the app runs and the regression set replays; covered by `OcrLayoutTest` and `TranslationFixtureTest`. |
| `BubbleDetector.kt` | `BubbleDetector.detect` / `VERSION`, `Luma`, `BubbleShape`, `PageInk` | Pure: the speech bubble around each line by flood fill over grey levels, its outline polygon and inner rectangle, and the ink between lines outside bubbles. Bump `VERSION` on any change and rewrite the fixtures' cache in the same commit. Spec: `.agent/specs/speech-bubbles.md`. Covered by `BubbleDetectorTest` (drawn pages) and `BubblePagesTest` (the local page images, skipped without them). |
| `BubbleSearch.kt`, `OutlineDents.kt`, `Masks.kt` | `BubbleSearch.find`; `OutlineDents.closed`; `Masks` | Pure: the second search, for lines the flood fill leaves without a bubble; the letters that touch the outline, taken in; and the arithmetic on pixel masks (`PixelMask`). Called by `BubbleDetector`; same `VERSION`. Covered by `BubbleSearchTest` and `BubbleSearchPagesTest`. |
| `BubbleParts.kt` | `BubbleParts.split`, `BubbleGround.of` | Pure: each utterance's part of a shape they share, and the colour of a shape's inside. |
| `BlockGrounds.kt`, `PlainGround.kt`, `BoxGround.kt`, `CutLetters.kt`, `Drawings.kt` | `BlockGrounds.of`; `PlainGrounds.of`, `PlainGround`; `BoxGround.of`; `CutLetters.takeIn`; `Drawings.of` | Pure: what each block stands on. One plain colour (no box: its letters are painted out), the colour of its box and the letters it cuts, and what is drawn in a bubble and must stay. Covered by `BlockGroundsTest`, `PlainGroundTest`, `BoxGroundTest`, `CutLettersTest`, `DrawingsTest` and `BlockGroundsPagesTest` (skipped without the local data). |
| `WordFilter.kt`, `EnglishLexicon.kt` | `WordFilter`; `contains`, `isCommon`, `costs` | Bloom filter "is this a word?", Android-free, `WordFilterTest` builds it from the real asset; the lexicon feeds it the two word lists (`ASSET`, `COMMON_ASSET`). |
| `TranslationModels.kt` | `TranslationSourceLanguage`, `OcrEngine` (+ `ocrOverrideFor` / `withOcrOverride`), `TranslationProvider`, `TranslateResultDisplay`, `TARGET_LANGUAGES`, `RecognizedBlock`, `RecognitionResult`, `TranslatedBlock`, `PageTranslation`, `RegionTranslateResult`, `CloudRetryResult` | The feature's enums and data types. |
| `TranslationQuota.kt` | `QuotaKind`, `QuotaLevel`, `QuotaEvent`, `QuotaNotifier`, `QuotaTracker` | Monthly budgets for the paid services and the event stream the reader listens to. |
| `TranslationPreferences.kt`, `ScaledIntPreference.kt` | `TranslationPreferences`, `ScaledIntPreference` | Every preference the feature owns; they moved here out of upstream's `ReaderPreferences` with their keys unchanged. `ScaledIntPreference` shows one in other units (DeepL's character budget in thousands) for Mihon's slider. |
| **Views** | | |
| `TranslationOverlayView.kt` | `setTranslation`, `setBusyBlock`, the `on…` callbacks | Draws the translations over a page through `PageCoordinates`: the plan and the fitted lines, laid out once on a background thread with the page as wide as the view and scaled on zoom; the selected block's corner buttons, word and phrase picking; or, in dev builds, a debug trace instead. A sibling of the page view inside `ReaderPageImageView`, which creates it in `setTranslation`. |
| `OverlayPlan.kt` | `OverlayPlan.of`, `PlannedBlock`, `BlockFrame`, `BlockPlace`, `TurnedBox` | Pure: where each block of a page is drawn, turned or not, which goes over which, and what of its place is left for its text. Covered by `OverlayPlanTest`. |
| `BlockWriter.kt`, `TextFitter.kt` | `BlockWriter.write` / `needingBoxes`, `WrittenText`; `TextFitter.inBubble` / `inBox` / `onGround`, `FitArea`, `FittedText`, `LineBreaks`, `Hyphenation` | Pure. The writer picks the place: a bubble beside its drawings or on the original's letters, plain ground or a box. The fitter gives the size and the lines, each as wide as its place is there; where a line may end and a word may break. Covered by `BlockWriterTest`, `TextFitterTest` and `TextFitPagesTest` (skipped without the local data). |
| `TranslateSelectionView.kt` | `onSelectionFinished` | The full-screen rubber band; null means cancel. |
| **Dev builds** (`debug/`) | | Spec: `.agent/specs/translation-regression-set.md` |
| `debug/TranslationTrace.kt` | `TranslationTrace`, `TraceLine`, `TraceCluster`, `TraceBubble`, `ExpectedBlock`, `TraceRecorder`, `toFixtureJson` | Pure: what one area translation saw and decided (bubbles included), as the regression fixtures store it and the JVM test reads it. |
| `debug/FixtureWriter.kt` | `write` | Writes a trace and its page image to `files/translation-fixtures/` ("Save translation fixtures"). |
| `debug/TextFitReport.kt` | `took`, `log` | Debug builds: one log line `Text fit:` per page, each translation's text size against the original's and what is wrong with it. |
| `debug/TraceOverlayPainter.kt` | `draw` | The recognition debug view: lines, blocks in colour with `block.line` order, drops in red, each bubble's outline and inner rectangle. Drawn by `TranslationOverlayView` when `PageTranslation.debug` is set. |
| `WordInspectorView.kt` | `showLoading`, `showResult`, `showVariantsFor`, `startEditing`, `showTranslating`, `isEditingText` | The bottom panel: reading mode (word-tappable original, variant chips) and editing mode (an `EditText`, mic, Translate); pads itself for the keyboard. |
| `ReaderDictation.kt` | `toggle`, `stop`, `onPermissionResult` | In-process `SpeechRecognizer` writing into the panel's editor. |
| `ReaderBarAction.kt` | `ReaderBarAction`, `shown` | The reader bottom-bar buttons the user can hide, and which of them show. Covered by `ReaderBarActionTest`. |
| `saved/` | `SavePageButton`; `PageSaver.toggle` / `saveFrame`; `SavedPages.remember` / `save` / `addFrame` / `remove`; `SavedPageNames` | The bar's button that keeps a misread page: the composable, what a tap and a frame do, the folder and what is in it, and (pure, `SavedPageNamesTest`) the file names. Spec: `.agent/specs/save-misread-pages.md`. |

## Rules here

- **Reach the feature through `context.translationGraph`**, never
  `Injekt.get<…>()`: Injekt binds none of these and fails only at runtime
  ([`pitfalls.md`](../../../../../../../.agent/context/pitfalls.md) #7). A new
  singleton is `@Inject @SingleIn(AppScope::class)`, and goes into
  `TranslationGraph` only if code outside the graph needs it.
- **Keep the reader's files thin.** A new reader hook goes into
  `ReaderTranslationController` or `PageTranslationBinder`, with a one-line
  call-out in the upstream file, recorded in
  [`fork-vs-upstream.md`](../../../../../../../.agent/context/fork-vs-upstream.md).
  These two classes exist to keep ~140 lines out of each holder and the panel
  logic out of `ReaderActivity`.
- **Know your coordinate space**: view, displayed source or full image
  ([`glossary.md`](../../../../../../../.agent/context/glossary.md)). Map a page
  view only through `PageCoordinates`; code that assumes SSIV silently does
  nothing in long-strip mode.
- **`webgpu/` copies the library's placement arithmetic.** Change it only against
  the spec's "Coordinates" (`.agent/specs/webgpu-translation.md`), and re-check it
  on every `webgpuviewer` / `imagedecoder` bump
  ([`sync-with-upstream.md`](../../../../../../../.agent/processes/sync-with-upstream.md)):
  nothing fails to compile when the library moves a page, the panel just reads
  the wrong place.
- **Persisted ids never change.** A key in `TranslationPreferences` or an `id` in
  `ReaderBarAction` is what users' settings are stored under; renaming one
  silently resets the setting or hides the button.
- **Pure logic goes in `OcrText`, `OcrLayout`, `BubbleDetector`, `OverlayPlan`, `TextFitter`, `GoogleBatch`, `GoogleClients` or `WordFilter`, with a test** in
  `app/src/test/java/mihon/feature/translate/`. The Android classes only convert
  to and from `Rect` / `Bitmap` and call them.
- **A view on top of the page returns `false` from `onTouchEvent`** for touches it
  does not use, or page turns and zoom die.
- **Paid results are never thrown away**, usage is recorded only after a success,
  and a service's own error text reaches the user.
- **A debug build proves nothing about R8.** ONNX Runtime and ML Kit live on keep
  rules in `app/proguard-rules.pro`; the owner runs the on-device recognition self-test
  on each published release, after updating through the app
  ([`build-and-install.md`](../../../../../../../.agent/processes/build-and-install.md)).
- Tests: `.\gradlew.bat :app:testDebugUnitTest --tests "mihon.feature.translate.*"`.
