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
| **Bubble** (detected) | A speech bubble or closed light box `BubbleDetector` found around a line: the light area the line's background floods to, inside a dark outline. A `BubbleShape`: an outline polygon and an **inner rectangle**, the largest upright rectangle inside it. The translation is laid out to the polygon row by row; the inner rectangle only serves the text-overflow test. A fixture's `bubble` mark is the hand-written truth to score it against. |
| **Leak** | A bubble fill that ran out of an open or broken outline: it reached the region's edge, grew past its caps, or enclosed art. A leaked fill means the line is in no bubble. |
| **Neck** | Where two bubbles drawn touching meet inside one fill. The detector cuts a fill in two where the widest path between its groups of lines is under 0.88 of the narrower group's own width. |
| **Second reader** | OpenOCRv2, the model asked about a line where PaddleOCR and ML Kit read different words, or a word is not common and PaddleOCR is not quite sure (`WordVote.needsSecond`). |
| **The chip** | The phone's graphics chip, on which the two readers and the second finder run (`ChipModels`). "The processor" is ONNX Runtime with the same models, for what the chip can't. |
| **Second finder** | PP-OCRv6's small detector (`PaddleTextDetector`), which looks for lines of text beside ML Kit. What it finds is a **region** (`TextRegion`), a turned box that reaches past its letters: `textBox` is the letters' own. Not the user's *Region* above, and not the *second search*, which is for bubbles. |
| **Word vote** | Choosing a line's text word by word between the three readings, by both models' probability of the whole line, the words' cost and who agrees (`WordVote`). |
| **Word cost** | 0 for a common word (`common_words.txt`) or a number, 2 for one only the big list has, 6 for an unknown one (`WordCosts`). |
| **Missed ink** | Letters beside a line that ML Kit's box leaves out, found by their pixels (`MissedInk`). They widen the line or make a new one. |
| **Scrap** | A piece of a row of text, all that ML Kit or the ink search found of it. `RowSearch` reads the row again as wide as the lines around it. |
| **Read right** | The recognition score: an expected block whose lines, joined, have every word right, punctuation and case aside (`ReadingScore`). Says nothing about grouping. |
| **Second search** | `BubbleSearch`: finds the bubbles whose outline the flood fill leaks through, by closing its gaps with a growing ball. Its shapes carry `second`. |
| **Part** (of a shape) | What one utterance gets of a shape it shares: the pixels nearest to its text (`BubbleParts`). |
| **Lettering** | How tall a block's original capitals are, in image pixels: its middle line's size (`TranslatedBlock.lettering`). Text sizes are measured against it. |
| **Text overflow** | How many times taller a bubble's text is than the shape's inner rectangle (wider, for vertical text). Over 1.2, the text runs across the shape and it is not a bubble. |
| **Plan** (of the overlay) | Where each block of a page is drawn, who is over whom, and what of a block's place is left for its text (`OverlayPlan`). In view pixels with the page as wide as the view; zoom only scales the drawing. |
| **Free area** | The cells of a block's place its text may use (`FitArea`): the bubble or box minus whatever is drawn over it. |
| **Drawing** (in a bubble) | Ink inside a shape that is no lettering: a small head, a heart, a button's frame (`Drawings`, a `PixelMask`). It is not painted over. |
| **Plain ground** | One colour behind and round a block outside bubbles, so its letters can be painted out and it needs no box (`PlainGround`). |
| **Uneven ground** | A bubble's inside of more than one colour: art shows through, or the shape is no bubble. Only the letters are painted out there, with a **patch**: the page made up under them (`UnevenGround`, `GroundPatch`). The same for letters outside the bubble's shape. |
| **Turned box** | A box outside bubbles that leans with its text, or runs up a column (`TurnedBox`). |
| **Ink between** | Between two lines outside bubbles: a chain of pixels unlike both lines' backgrounds crossing the gap from side to side (a panel border, a bubble's outline). Such lines never join. |
| **Page translation** | `PageTranslation` — the block list plus the image dimensions its bounds are relative to. The overlay needs both to scale correctly. |
| **Provider** | A translation backend (`TranslationProvider`): Auto, Google, DeepL, Lingva, MyMemory. |
| **chrF++** | The translation score's metric: character 6-gram and word 2-gram F-score (β = 2) of a translation against a reference, 0–100 (`ChrF.kt`, a port of sacrebleu's). Robust to word order and inflection, which suits Ukrainian. |
| **Instance** | A specific public Lingva server URL. Instances fail independently, hence the per-instance backoff. |
| **Warm-up** | `PageTranslator.warmUp()` — loads the models and probes providers when the reader's bars come up or the button is pressed, so the first real translation is not the slow one. |
| **Reading mode** | `ReadingMode` enum + per-manga viewer flag. `DEFAULT` means "fall back to the global preference", which is what webtoon auto-detection checks before overriding. |
| **Preference** | `Preference<T>` from `PreferenceStore`. Its string key is persisted — renaming a key resets that setting for existing users. |
| **MR** | moko-resources generated accessor: `MR.strings.foo` resolves a string from `i18n/`. |
| **Flavor `foss`** | Build flavor that excludes Google libraries. Relevant to ML Kit — see `context/stack.md`. |
