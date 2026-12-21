# Glossary

Terms that mean something specific in this repo. Ambiguous ones are marked.

| Term | Meaning |
|------|---------|
| **Upstream** | `mihonapp/mihon`, the repo this is forked from. "Upstream file" = a file the fork edits but does not own. |
| **Viewer** | The reader's page-display strategy: `PagerViewer` (paged) or `WebtoonViewer` (continuous strip); with the high-quality renderer on, `WebGpuViewer` / `WebGpuViewerContinuous`. Not a UI widget. |
| **Holder** | Per-page view object: `PagerPageHolder` (a View in the pager) or `WebtoonPageHolder` (a RecyclerView holder). Where page bytes are available. |
| **SSIV** | `SubsamplingScaleImageView` — tiled zoomable image view used for static pages. Source of the coordinate mapping the overlay depends on. |
| **Source coordinates** | Coordinates in the image SSIV is displaying (`sWidth`/`sHeight`). ⚠️ **Not** necessarily the original file's pixels — long strips are downsampled by Coil. |
| **Full-image coordinates** | Coordinates in the original decoded file, what `BitmapRegionDecoder` expects. Conversion factor: `outWidth / regionSpaceWidth`. |
| **View coordinates** | Pixels of the on-screen View, what a `MotionEvent` carries. |
| **Surface pixels** | The WebGPU reader's coordinate space: its one GPU `SurfaceView`, which every page is drawn into. A selection is moved here from the content frame, then mapped per page into GPU-image pixels (`webgpu/WebGpuGeometry`). |
| **Spread anchor** | In the WebGPU reader's dual-page mode, the page a two-page spread belongs to (`ViewerReaderPage.spreadPage`); its partner is the anchor's `next`. `currentPage` is normally the anchor. |
| **Region** | The user's selection rectangle, in whichever space the surrounding code documents. Always check which. |
| **Block** | One unit of recognized text. `RecognizedBlock` (source text + bounds) → `TranslatedBlock` (adds the translation). ML Kit usually emits one per *line*, which is why `OcrLayout.merge()` exists. |
| **Page translation** | `PageTranslation` — the block list plus the image dimensions its bounds are relative to. The overlay needs both to scale correctly. |
| **Provider** | A translation backend (`TranslationProvider`): Auto, Google, DeepL, Lingva, MyMemory. |
| **chrF++** | The translation score's metric: character 6-gram and word 2-gram F-score (β = 2) of a translation against a reference, 0–100 (`ChrF.kt`, a port of sacrebleu's). Robust to word order and inflection, which suits Ukrainian. |
| **Instance** | A specific public Lingva server URL. Instances fail independently, hence the per-instance backoff. |
| **Warm-up** | `PageTranslator.warmUp()` — loads the OCR model and probes providers when the reader opens, so the first real translation is not the slow one. |
| **Reading mode** | `ReadingMode` enum + per-manga viewer flag. `DEFAULT` means "fall back to the global preference", which is what webtoon auto-detection checks before overriding. |
| **Preference** | `Preference<T>` from `PreferenceStore`. Its string key is persisted — renaming a key resets that setting for existing users. |
| **MR** | moko-resources generated accessor: `MR.strings.foo` resolves a string from `i18n/`. |
| **Flavor `foss`** | Build flavor that excludes Google libraries. Relevant to ML Kit — see `context/stack.md`. |
