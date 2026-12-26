# Feature: Translation

Manual, user-triggered translation of a selected area of a manga page:
**select area → OCR on device → translate → show the result** (overlay boxes on
the page, or the bottom panel).

Two deliberate non-goals — see `context/decisions.md`:

- **no automatic whole-page translation** (there is an explicit long-press
  "translate everything on screen" instead);
- **no vocabulary/word-saving.** It existed and was removed: the app is a reader
  with convenient translation, not a study tool. The inspector panel is pure
  lookup; nothing is persisted except the translation caches and the misread
  pages the reader saves ("Saved misread pages" below).

## Files (all fork-only)

Every file in `app/src/main/java/mihon/feature/translate/`, with what it does,
is in that folder's
[`CLAUDE.md`](../../../app/src/main/java/mihon/feature/translate/CLAUDE.md);
keep the table there, not here. The feature's UI outside that folder, under
`app/src/main/java/eu/kanade/presentation/`:

| File | Role |
|------|------|
| `more/settings/screen/SettingsTranslationScreen.kt` | Settings → Translation: language pair, provider, result display, DeepL key and limit; in debug builds only, a Developer group (fixtures, debug view) |
| `more/settings/screen/SettingsRecognitionScreen.kt` | Settings → Translation → Text recognition: the engine picker, per-language overrides and every key/limit |
| `more/settings/screen/ApiKeyGuideDialog.kt` | The **?** button's steps for obtaining each key |
| `more/settings/screen/EngineReportDialog.kt` | Shows a recognition service's reply verbatim |
| `reader/settings/TranslationSettingsPage.kt` | The reader dialog's Translation tab |
| `reader/settings/ReaderBarActionsSetting.kt` | Which reader bottom-bar buttons are shown |
| `more/onboarding/TranslationStep.kt` | The first-run step that sets the language pair |

Upstream call-outs are listed in `context/fork-vs-upstream.md`.

## Flow

1. **Button** — `ReaderBottomBar` shows a translate icon;
   `ReaderTranslationController.startSelection()` hides the menu and adds a
   `TranslateSelectionView` to the window's content frame (`android.R.id.content`),
   on top of the Compose reader. The bottom panel lives there too. It is a plain
   `FrameLayout`, so touches the panel does not take fall through to the reader;
   a full-screen `AndroidView` over the Compose tree would swallow them all.
2. **Selection** — the user drags a rect (view coordinates). A tap, or a drag
   smaller than 24dp, cancels.
3. **Routing** — the rect is first moved from the content frame into the target
   view (`relativeTo`): the viewer is padded by the system bars, so the two do not
   share an origin.
   - pager: `PagerViewer.currentPageHolder()?.translation.translateRegion(rect)`
   - webtoon: `WebtoonViewer.translateRegionAt(rect)`, in the recycler's parent's
     coordinates, maps the rect through the recycler's zoom matrix, finds the
     children under it, and converts to each holder's coordinates.
   - WebGPU reader: `webgpu/WebGpuPanelTranslation`, with no holder; see
     "WebGPU reader" below. Steps 4, 6 and 9 do not apply there.
4. **Coordinates** — the holder converts view → *displayed source* coordinates with
   `ReaderPageImageView.viewToSourceRect()` (through `PageCoordinates`, which
   covers both page views — see `features/reader.md`), and passes
   `sourceWidth()` so `PageTranslator` can rescale into *full-image* space (a long
   strip displayed through Coil is downsampled; the region decoder needs original
   pixels).
5. **OCR** — `PageTranslator.translateRegion()` pads the region by 35% (min 48px)
   and decodes just that area through a `PageImage`: `BitmapRegionDecoder` on the
   raw image for the classic readers (`pageImageOf`; the app's own decoder where
   the system can't cut that format, AVIF and JPEG XL), the WebGPU
   reader's own decoder for that reader. A picture nothing can decode, or one the
   recognizer breaks down on, is `Unread`, not "no text". A region taller than
   `MAX_OCR_DIMENSION` is **split into overlapping bands** (a page over 3000 px tall is
   first halved, `HalfPageImage`) rather than
   downsampled to fit: downsampling shrinks the lettering, and a small selection
   gets upscaled 3x while a large one got nothing, so **selecting more of a
   bubble used to read it worse** and lose the smaller lines outright. Bands
   overlap by `BAND_OVERLAP_PX` so no line sits on a seam, and
   `OcrLayout.dedupeOverlapping` drops the lines two bands both caught.
   Blocks are merged first and filtered against the selection after, so a
   sloppy selection still captures a whole bubble.
6. **Bubbles** (classic readers only) — `BubbleDetector.detect` finds the speech
   bubble around each line by flood fill (see "Speech bubbles" below), in the padded
   region's grey (`RegionPixels`), which was made beside the reading. The log
   gives `Bubbles: 12 for 56 of 62 lines in 899x1300, 2 by the second search, 1 not
   white, 404 ms (find …); grey beside the reading, … ms`. Any failure means no bubbles, and the lines group by their
   boxes alone. The WebGPU reader skips this step.
7. **Group** — `OcrLayout.layOut()` is the whole pure step: it drops the band
   repeats and groups the lines (`cluster`), so a multi-line bubble is
   translated as one sentence. Lines in one bubble's shape join down each column,
   and lines in different bubbles never join. Lines outside bubbles join pairwise
   (union-find over the original line boxes, never a grown block box):
   - heights within 1.6×;
   - on one row a word apart, or under 0.9 of a line apart sharing a left,
     centre or right axis;
   - no line of ink crossing the gap (`OcrLayout.canJoin`).

   A block's lines are in reading order: rows top to bottom, right to left for
   Japanese. Then it skips the blocks outside the selection, without letters,
   or past 24 (`skipReason`). The regression set replays this same function
   (see "Regression fixtures and the debug view").
8. **Translate** — while `PageTranslator.placed` works out what each block stands on and how
   it is lettered, `TextTranslator.translateAll()` normalizes each block's text
   and checks the caches. With Auto or Google, the blocks not cached go to
   Google in **one request** (`GoogleBatch`: joined with a newline, at most 1500
   characters or 8000 URL-encoded bytes a request). A block Google does not
   settle, and every block of the other providers, is translated on its own,
   4 at a time (`Semaphore`). Each block is reported the moment it is final, tidied
   (`AnswerText`), and written to the disk only after that. With Auto and a Gemini key the
   page goes to Gemini at the same time (see "Gemini" below). The way to Google is opened as the
   page's reading begins (`TextTranslator.connect`).
9. **Draw** — `ReaderPageImageView.setTranslation()` attaches/updates a
   `TranslationOverlayView`, invalidated on every scale/center change. In
   overlay display the binder draws the boxes ready so far each time another
   block is final (`PageTranslator.previewOverlay`), on whichever holder shows that page
   by then (`PageTranslationBinder.showOn`), a new one too; the overlay cache gets only the final set. The
   panel and original-first mode show once, at the end. The INFO line gives the
   time to the first box and the total: `Translate area: 10 blocks, …, first box
   1838 ms, 1930 ms`.

## WebGPU reader (panel only)

With the high-quality renderer on (Settings → Advanced), Mihon's
`WebGpuViewer` / `WebGpuViewerContinuous` draw every page into one GPU
`SurfaceView`. There is no page view for the overlay, so in Part 1 of
[`specs/webgpu-translation.md`](../../specs/webgpu-translation.md) the result
**always goes to the bottom panel**, whatever "Translation display" says, and
original-first does not apply. A hint under that setting (Settings →
Translation, and the reader's Translation tab) says so while the renderer is on;
it goes when Part 2 brings the overlay. Why: `decisions.md`.

All three WebGPU modes work: the strip (webtoon and continuous vertical), one
page (L2R, R2L, vertical) and a two-page spread.

1. **Capture** — `WebGpuLayout.capture` reads the viewer once, on the main
   thread: the surface's origin in the content frame (a `SurfaceView` of the
   viewer's size), then the pages on screen. Paged: `currentPage`, or the
   spread it anchors (both sides, the shorter scaled to the taller). Strip: a
   walk of `.next` from `currentPage` that stops before asking for a page below
   the surface, with `currentPage` read before and after `scrollY` so both
   describe one position. A page turn still running, a scroll between the two
   reads, or no surface yet → try again next frame, for up to 0.5 s.
2. **Geometry** — `WebGpuGeometry` (pure, `WebGpuGeometryTest`) maps each page's
   image onto the surface: crop borders, "crop instead of zoom", the strip's
   gap, zoom and pan are all in it. Only real, fully decoded pages count:
   progress, error and transition pages and a streaming preview are skipped.
3. **Regions** — the selection (or, on long-press, the whole surface) is cut by
   page; a part under 24 dp is ignored, as in the webtoon reader. The order is
   reading order: top to bottom, a spread left to right (right to left when the
   reader is).
4. **OCR** — each page is read on IO from its raw `ReaderPage.stream` through
   `GpuDecoderPageImage` (`ca.mpreg.imagedecoder`, the decoder that reader draws
   with: same size, EXIF orientation and formats), then
   `PageTranslator.translateRegion(image, region, imageWidth, PANEL)`. Animated
   pages are skipped, as in the classic readers.
5. **Show** — every page's blocks go into one panel. One page's failure does not
   hide another's text; "no text", "could not be read" or "failed" is toasted only when nothing was
   read, the engine-fallback toast at most once. Each page writes the usual
   INFO `Translate area: …` line, with the mode, the GPU image size and the
   decoded size.

The panel hides on page change only (the strip has no `onReaderScrolled`).
Nothing is cached: panel mode never writes the overlay cache. Per-block ✕, +
and ↻ live on overlay boxes and so are not available here.

On every bump of `webgpuviewer` or `imagedecoder`, or a Mihon merge that touches
`ui/reader/viewer/webgpu/`, re-check the mapping:
[`processes/sync-with-upstream.md`](../../processes/sync-with-upstream.md).

## Providers (`TranslationProvider`)

| Value | Notes |
|-------|-------|
| `AUTO` | Google → Lingva → MyMemory, first real answer wins. A page's blocks go to Google in one request, and only the blocks it fails go on to Lingva and MyMemory, one by one. Records which one worked in `TextTranslator.lastAutoProvider`, shown in settings as "Auto (Google)". The source handed back (`OcrText.isUntranslated`) walks on down the chain and stands only if every provider echoes, except **one word echoed by Google**, taken at once as a name or a sound effect (`OcrText.isSingleWord`). An answer with no letters (`OcrText.isLetterlessAnswer`) is skipped. Why: `decisions.md`. |
| `GOOGLE` | Keyless `translate.googleapis.com/translate_a/single`, unofficial: `client=gtx`, then `at`, then `dict-chrome-ex` (`GoogleClients`). A client that answers HTTP 429 rests 10 minutes and the same request goes to the next; with all three resting Google counts as failed. Why: `decisions.md`. |
| `DEEPL` | Needs `TranslationPreferences.deeplApiKey`. Host is `api-free.deepl.com` when the key ends in `:fx`, else `api.deepl.com`. Disabled in the UI until a key exists, and falls back to `AUTO` if selected without one. |
| `LINGVA` | Public Lingva instances; a failing instance is skipped for 5 minutes. |
| `MYMEMORY` | Slow but keyless fallback. |

The OkHttp client is `NetworkHelper.client` with an **8s call timeout** for
Google and DeepL, and **2.5 s** for Lingva and MyMemory (`fallbackClient`), which
are asked only after Google failed a block, so a dead instance costs the page
little. A failure logs its kind: `HTTP 429`, `timeout`, or the exception's name.
A Google client starting its rest logs at INFO (`Google client=gtx answered
HTTP 429: resting it for 10 min`), and so does an answer through another client
than `gtx` (`Google answered through client=at`).

An answer with no letters for a source with letters is no translation from any
provider, the one the user chose included: MyMemory answered "." for the sound
effect `THE'`, and the page got a box with a dot.

**Answers are tidied** (`AnswerText.tidy`, cached ones too): Google sends everyday phrases back in small
letters and without their mark ("What's going on?" as "що відбувається"), and cries not at all ("Kyaa!!").
They get the capital, the end mark and the first sentence's mark of the source, and cries that came back in Latin letters
are written in Ukrainian ones. A text that is nothing but sounds of the list never goes to a provider when the
target is Ukrainian: `sounds_uk.txt` has them (`EnglishLexicon.soundsIn`); "Pant..." came back as trousers.

### Gemini (`GeminiTranslator`)

With Auto and a key (`pref_gemini_api_key`, the one recognition uses too) a page's texts go to Gemini as well, all in
one request to the Interactions API, in reading order (`ReadingOrder`), each with its place on the page, with the names and last
twenty texts of the series (`SeriesMemory`, in memory only; the series' id is sent nowhere) and its title. So names stay the same, and a sentence
cut between bubbles makes sense. Who speaks, a man or a woman, it often guesses.

- **Google is asked at the same time** (`askBeside`). Its answers are held until Gemini has answered or 3.5 s are over
  (`GEMINI_WAIT_MS`); a text Gemini has is shown in its words, any other in Google's. Whatever goes wrong is only the log's to know.
- **The model** is the newest Flash-Lite the key may call (`GeminiModels.forTranslation`), told to think as little as it can; dev builds can
  name another in the settings. When it refuses, or has said nothing for 1.8 s (`SLOW_MS`), the next one is asked, up to three, and
  whichever answers first is heard.
- **After a refusal the model rests** (`restAfter`): a minute for "too many", until midnight Pacific time for a spent day, a day when it is
  closed to the key. All rest until the key changes for a wrong key or a country without the free tier. A page it refuses for its content costs only that page.
- **The answer** has to have one item for each number asked (`GeminiPage.read`); an echo, an essay or one without letters is left to Google,
  and so is one with a slip: letters of two alphabets in a word, a letter Ukrainian has not, two forms for one (`hasSlips`).
- Its answers have cache entries of their own (`gemini:from:to:text`): with a key, a text only Google has translated is asked again.
- `store` is off, so Google keeps no copy of the request; on the free tier it may still use the texts, and the dialog says so.
- The key is entered in Settings → Translation → "Better translation" (`GeminiKeyDialog`) and tried at once on one word.

## Text normalization (quality-critical)

`OcrText.normalizeForTranslation()` runs before every request:

- rejoins words broken at a line's end (`IMPRES- SION` → `IMPRESSION`), but keeps a
  hyphen that belongs there: `MIKA- SAN` → `MIKA-SAN`, `W- WHAT` → `W-WHAT`
  (`EnglishText.joinBroken`); two pieces whose hyphen was not read are joined if
  they make a common word (`YESTER DAY`),
- gives a long unknown word the one letter in front that makes it a common one, and
  words like `CANT` and `ILL LEAVE` their apostrophe (`withFirstLetters`,
  `withApostrophes`),
- collapses whitespace,
- converts SHOUTY ALL-CAPS lettering to sentence case (>80% uppercase letters),
  with capitals for "I" and for likely names (`EnglishText.withCapitals`); in other
  text lowers the capitals inside common words (`withoutStrayCapitals`).
  Lower-case misreadings ("you MIGHT") are put right before this: a letter any
  of the recognizers read as a capital stays one (`OcrText.withCapitalsOf`).

Comic lettering is all-caps, and machine translation of all-caps text drops or
invents words. Do not remove this step.

## Digit repair (`PageTranslator`, on-device only)

`OcrText.repairDigitConfusions()` rewrites digits that are really misread
letters. At all-caps comic weight `O/0`, `I/1`, `S/5`, `B/8` and `Z/2` are
near-identical shapes, so "SW0RD5" comes back and the translator faithfully
mangles it. Only digits *inside* a mostly-alphabetic word are touched, so
"CHAPTER 12", "1999" and "LEVEL 5" survive. With the dictionary available a swap
is only taken when it produces a real word, and a trailing digit that is really
punctuation ("HUNTER?" as "HUNTER2") is dropped rather than turned into
"HUNTERZ".

## Removed: the second recognition pass

There used to be a second pass — each merged block re-cropped and re-read — with
a shape-based `textQuality` score choosing between the two readings, and a
`agreementRatio` between them serving as a confidence signal. All of it is gone.

It was built to work around one weakness of one recognizer and never
demonstrated a gain, while causing a real regression: the score counted
apostrophes and hyphens as damage, so "COULD'VE" rated below "COLDVE" and the
garbled pass won on exactly the text it should have lost. Its remaining purpose
— re-reading a block at full resolution — was superseded by band splitting,
which keeps the whole selection at full resolution to begin with. And with
PaddleOCR reading English, the pass only ever ran as ML Kit second-guessing a
stronger engine.

Confidence now comes from `unknownWordRatio` alone: words no dictionary knows.

## Dictionary repair (`EnglishLexicon`, the ML Kit engine only)

Lines read by `LineReader`, the default for English, are not repaired: the vote
has weighed every word already (`decisions.md`). What follows applies when
*On-device (ML Kit)* is chosen.

The recognizer's mistakes on hand-lettered comic fonts are **systematic**: this
face turns every L into a V and every R into a Z, the same way on every read,
so reading the bubble again repeats the mistake, and the tokens are full of
ordinary vowels, so no test of their shape sees it either. Nothing about the
shape of "VEARN" is wrong — only that no such word exists.

`OcrText.repairLetterConfusions(text, isWord)` fixes that, deliberately
narrowly, because a general spell-corrector on OCR output does more harm than
good (see `context/deferred-work.md`):

- only tokens the dictionary rejects are touched;
- only substitutions from `LETTER_LOOKALIKES` — the shapes this lettering
  actually confuses, observed from real pages — plus one dropped trailing letter;
- the result must itself be a word;
- **two candidate repairs that are both words means neither is applied**;
- candidates are **tiered**: a substitution from the confusion table is tried
  before an inserted letter, and only the best tier that yields exactly one word
  is used. Treating them as equals let a Bloom false positive ("WVEARN") tie
  with the obvious "LEARN" and block the repair entirely;
- **never touched** (DEF-19): the halves of a word split across lines, the one
  ending in a hyphen and the one after it ("RELA- TION- SHIP" had become
  "RELAY- STION- SHIP"), a token with a hyphen inside ("KAMI-SAMA"), and a
  sound repeated in the block ("DORO, DORO, DORO" had become "DORA…"). The
  word list has a "word" one letter away from almost any short fragment.

One lost space is put back instead of repaired: "IAM", where both recognizers
ran the narrow pronoun into the next word, becomes "I AM", only before a short
closed list of words that follow "I" (so "IGOR" never becomes "I GOR"). Before,
the lookalike I/E made it the archaic word "EAM".

So "TO VEARN HUNTENG FOR NO ZEASON" becomes "TO LEARN HUNTING FOR NO REASON",
while an invented name stays exactly as it was. It cannot catch everything, and the limits are worth knowing:

- a misreading that lands on a **real word** is invisible — JUST as "DUST",
  YOU'RE as "YOUZE", SAID as "SAI", LEARN as "EARN";
- a word with **two** errors is out of reach — "BECONTNG" for "BECOMING" —
  because the repair is single-edit by design, and trying harder is how a
  corrector starts inventing words that were never on the page;
- a word with punctuation **inside** it ("YOU'E") is skipped, since there is no
  safe way to splice an apostrophe back into a word that changed length.

`unknownWordRatio` is the matching confidence signal, and the only one that sees
a systematic misreading. Its threshold is loose (`MAX_UNKNOWN_WORDS = 0.5`)
because comic dialogue is full of names and sound effects no dictionary holds.

The lexicon is ~370k public-domain words (see `NOTICE`) in a **plain text**
asset, loaded into a Bloom filter — ~1.1 MB of heap against tens of megabytes
for a `HashSet`.

Plain text on purpose: **AGP silently unpacks `.gz` assets at build time**, so
shipping `english_words.txt.gz` puts `english_words.txt` in the APK while the
code still asks for the `.gz`, and the lexicon fails to open. The APK deflates
it anyway (4.2 MB to 1.4 MB), so the gzip layer bought nothing. `WordFilterTest`
builds from `EnglishLexicon.ASSET` itself, so the file and the name the app opens
cannot drift apart again. Its false positives fail safe: an unrecognised garble is left alone,
never rewritten into something wrong. Built during `warmUp()`, off the path the
user waits on. Turned off by `repairRecognizedWords` for pages full of invented
names.

**Confidence.** Where the dictionary applies (English was read, and
`repairRecognizedWords` is on), a block whose repaired text has an
`unknownWordRatio` over `MAX_UNKNOWN_WORDS` is marked `confident = false`
(`PageTranslator.translateRegion`): an amber border, and an amber retry button
to say this is where a cloud request is worth spending. The log marks such a
reading with `(?)`. Elsewhere every block counts as confident. A confident
translation of an unreadable bubble is worse than none — "COWVE duST VEARNED"
became a fluent, wrong Ukrainian sentence before this signal existed.

**Echoes are dropped.** As each block's translation is final, and before it is
drawn, `PageTranslator` drops a block whose translation is its own text handed back when the block is
not confident (a watermark, lettering in the art read as noise) or when it is
one word, whatever its confidence (a name or a sound effect: the box would only
repeat the word under it). The log says `Dropped unreadable '…'` or `Dropped one
untranslated word '…'`. A selection with nothing else left is "No text".

## Speech bubbles (`BubbleDetector`)

Spec: [`specs/speech-bubbles.md`](../../specs/speech-bubbles.md); the
thresholds and why they are what they are: `decisions.md` ("Speech bubbles are
found by flood fill, before any model").

- Pure Kotlin over a byte of grey a pixel (`Luma`), so the JVM tests run it on
  the local page images. A pixel is light at grey 200 or more.
- A line's fill starts from the light pixels of its box, when at least 45% of
  the ring just outside the box is light. It is 4-connected, so it goes round
  the letters up to the bubble's outline.
- **Leaks:** a fill has leaked, so that text is in no bubble, when it:
  - touches the region's edge;
  - passes 30 line sizes squared;
  - covers over 40× its text's box;
  - encloses art: over 5% of what it surrounds is neither fill nor near a line.
- Lines whose fills meet share a bubble. A line with no fill of its own (bold
  letters, a neighbour too close) joins the bubble enclosing its centre.
- Two bubbles drawn joined are cut at the neck. The groups of lines inside one
  fill are cut apart where the widest path between them is under 0.88 of the
  narrower part's own width (a distance transform and a widest-path union-find).
- A bubble's text sits near its centre (within 0.25 of its size); text off to
  the side is on a panel's background.
- The shape: the bubble eroded by 2 px (so its outline stays visible when
  painted), traced and simplified to a polygon, plus its largest upright
  inner rectangle (for the text-overflow test below).
- Its text's rows fit inside it: text over 1.2× as tall as the inner
  rectangle runs across the shape, as over the white of a sound effect's
  letter, and is in no bubble.
- Between two lines outside bubbles, **ink** is a chain of pixels unlike both
  lines' backgrounds crossing the gap from side to side: a panel border or a
  bubble's outline.
- Cost on the phone: `decisions.md` ("A second search closes the gaps…").

- **The second search** (`BubbleSearch`): lines the fill leaves out are looked at
  again, with the letters erased and the gaps in the outline closed by a growing
  ball. It finds dashed, burst and open bubbles, pink and black ones, and caption
  boxes. Its shapes are marked `second`.
- **Bubbles tied together** by a sound lettered across their outline: where the whole is no bubble and the second
  search finds none, each part is tried by itself (`Lobe.parts`).
- **See-through and hatched bubbles** (`OutlineRays`), last: by the outline alone, along rays from the text's middle.
  They are marked `second` too, and `isSeeThrough`: only their letters are painted out, and nothing in them is a drawing.
- **Several utterances in one shape** become several blocks, each with the part of
  the shape nearest to its text (`BubbleParts`).
- **The ground's colour** (`BubbleGround`) goes along when it is not white, for the
  overlay to paint with.

On the regression set 111 of the 112 hand-marked bubble blocks are in a shape and
grouped right; `BubblePagesTest` fails under that, and `BubbleSearchPagesTest` holds
the search to 179 pages of other titles (outside git).

## Overlay behavior

- Box positions come from `PageCoordinates.sourceToView`, so they track pan/zoom.
- **In a bubble, the bubble is painted:** its shape, opaque, white or the colour of
  its ground (`TranslatedBlock.ground`; white text on a dark one). The text fills
  the shape **row by row**: each line is as wide as the bubble is there. The
  bubble's own outline frames it; only an uncertain reading gets the amber border.
- **Not where its inside is more than one colour** (`UnevenGround`, `TranslatedBlock.patch`): there
  only the letters are painted out, in the colours round them, and the text goes round the
  original's place. See-through bubbles keep what shows in them, and a drawing taken for a
  bubble loses nothing. Letters that stand outside the shape found are painted out the same way
  (`TranslatedBlock.outside`).
- **What is drawn in a bubble stays** (`Drawings`): a small head, a heart, a
  button's frame, the row of dots somebody is silent in. The text keeps 2 dp off it. Where that makes it much
  smaller than the original's letters' own place does, it goes there, and only the
  rows under its lines are painted. Other art that shows in a bubble is gone round where
  that costs a tenth of the size at the most (`BlockWriter.besideArt`).
- **Every translated block is drawn**, however low its place is. One that other
  blocks cover whole is written under them, and the log says so.
- **On a plain ground there is no box** (`PlainGrounds`): the original's letters are
  painted out in the ground's colour and the text stands on the page, black or
  white, whichever shows better. It may use the free ground round the block, up to
  1.42× the original's capitals, and keeps off other lines, blocks, bubbles and all
  that is drawn. An unsure reading keeps the thin orange outline, a selected block
  its tinted box.
- **Nor on smooth ground** (`SmoothGrounds`), a night sky or a glowing window: the letters are painted out in the colours
  round them, and the text stands there, light or dark as the original was if that can be read. Like one on plain ground it
  may use the ground round its place, as far as that goes on as smooth, where it gets clearly larger (`GroundPatch.room`).
- **Elsewhere outside a bubble a box covers the text:** the block's OCR bounds plus
  a fifth of a line (`TranslatedBlock.margin`), opaque, with a thin border. White,
  or where the original is light lettering on a dark ground that ground's colour,
  with white text (`BoxGround`). It takes in the whole of a first or last
  letter that the recognizer's box cuts or leaves out (`CutLetters`). Otherwise it never widens, grows or moves further (the owner's rule, 2026-12-21: the
  picture comes first).
- **A leaning text gets a leaning box** (`OcrLayout.turnedBox`,
  `TranslatedBlock.turned`): along its lines when they lean 5° to 80°, and 90°
  counter-clockwise for a column lettered on its side. Touches are turned back
  the same way (`BlockFrame.toFrame`). Where it reaches over the page's edge its text doesn't.
- **What is over what** (`OverlayPlan`): bubble shapes over boxes; a box with a
  tenth or more of its text inside a shape over that shape. A block's text keeps
  out of everything drawn over it, so no block hides another's text.
- **The font** (`TranslationFonts`) is a comic one, `Balsamiq Sans`, in the original's
  style: bold for shouting, italic for thoughts (`LetterStyles`, `TranslatedBlock.style`). Told once,
  when the page is read, and kept with the block, so a restored overlay has it. A text with a letter the
  font lacks is in the phone's own, and so is all with **Translation font: System**; a page
  on screen changes at once.
- **Text size** (`TextFitter`): the largest at which every line fits its row, up to
  1.8× the original's capitals, or 10 sp if that is more. Small text (under 10 sp)
  may break a word between
  syllables with a hyphen (`Hyphenation`), once a word and as few as can be, if that makes it 22%
  larger. No word is cut otherwise. Where it would be small or a word broken, its letters are drawn at 0.85
  of their width (`FittedText.narrow`). The lines stand on one axis, round the bubble's middle, or as near it as
  they fit.
- **Laid out once,** with the page as wide as the view, kept until the blocks
  change (`currentPlan`), and only drawn larger on zoom: the lines stay as they
  are. It takes up to 0.15 s a page on the MI 9 (compiled; a debug build takes up to three times that), several texts at once on background
  threads; the plan before it stays on screen until then.
- Taps, selection and the corner buttons use the drawn area: the bubble's shape,
  the box as it is turned, or the text where there is no box.
- A box as big as several bubbles or the whole page comes from the grouping
  (DEF-15), not from the overlay. Boxes outside bubbles hold the smallest text:
  Ukrainian runs longer than the English it replaces, and they may not grow.
- Tap a box → selected: the box turns warm-tinted and **shows the original text**,
  plus up to four corner buttons:

  | Corner | Button | Shown when |
  |--------|--------|------------|
  | top-right | grey ✕ — remove this block | always |
  | top-left | green + — translate in place | block is untranslated (original-first mode) |
  | bottom-left | blue pencil — open the text in the editor | always |
  | bottom-right | purple ↻ — re-read with the cloud engine | a cloud key is set |

  The corner glyphs are `AppCompatResources` vector drawables drawn into the
  circle, not strokes composed on the canvas — hand-drawn paths read as a
  scribble and a letter C at 24dp. While a cloud read is in flight the ↻ button
  becomes a spinner (`setBusyBlock`) and stops accepting taps, so a slow request
  cannot be billed twice by an impatient double tap.
- **Word/phrase pick:** tapping words inside the selected block's original text
  picks a word and extends to a phrase (blue highlight); the pick is sent to
  `ReaderActivity` which shows variants in the inspector panel. Word boundaries
  come from the drawn lines (`wordRangeAt()`), not OCR boxes, so they match the
  rendered text. A tap that misses a word toggles back to the
  translation. Taps outside any box return `false` from `onTouchEvent`, so page
  gestures still work.
- **Panel dismissal:** the inspector hides on page change, after webtoon
  scrolling of about a third of a screen (`ReaderActivity.onReaderScrolled`),
  on swipe-down, and via its Cancel button.
- **Full-page translate:** long-pressing the bottom-bar translate button routes a
  screen-sized rect through the normal selection path
  (`ReaderActivity.translateFullPage`).
- **Overlay restore:** every shown result is merged into
  `PageTranslator`'s per-page overlay cache (30 pages, key
  `chapterId:pageIndex`); holders restore it after the image loads, and
  dismissals sync back via `onBlocksChanged` → `replaceOverlay`.

## Saved misread pages

Spec: [`specs/save-misread-pages.md`](../../specs/save-misread-pages.md). The bar's
save button (`saved/SavePageButton`, every build, not in the WebGPU reader) keeps the
page in front for fine-tuning the recognizer later:

- **Tap:** the image and the `TranslationTrace` of each translation of the page since
  the app started; a second tap removes all of it. Not translated yet: a hint.
- **Long press:** the selector opens, and the frame drawn is saved as text that was
  not found, with its page. In a long strip, with every page under it.
- **Shown:** filled while the page in front is saved, with the number of saved pages;
  the toast adds the lines, those kept after dedupe plus one a frame, of 1000
  (`SavedPages.TARGET_LINES`, no limit).

The binder records a trace on every translation (`SavedPages.remember`; the last 30
pages stay in memory). The files are in `translation-errors/` in the storage folder,
`<hash>-<page>.jpg`, `….t<n>.<lines>.json` and `….f.<frames>.json`: the count is
read from the names alone. The hash is of the source, the manga's URL and the
chapter's; half of a double page adds `l` or `r`. Nothing is uploaded, and they never
go into the repo.

## Regression fixtures and the debug view (dev builds)

Spec: [`specs/translation-regression-set.md`](../../specs/translation-regression-set.md).
Two switches under Settings → Translation → **Developer**, shown only when
`BuildConfig.DEBUG` (app-state keys, never backed up):

- **Save translation fixtures.** Every area translation writes
  `files/translation-fixtures/<chapterId>-<page>-<time>.json` and the page image
  beside it (`debug/FixtureWriter`). The JSON is a `TranslationTrace`: the page
  and title, engine, language, image size, selection; every line (box, ML Kit's
  reading, PaddleOCR's); the lines the dedupe kept; every block with its lines in
  reading order, its repaired text, translation and why it was dropped.
  `PageTranslator.translateRegion(trace = …)` fills it, also when the result is
  "no text".
- **Show recognition debug view.** The overlay draws the trace instead of the
  boxes (`debug/TraceOverlayPainter`): the selection (dashed cyan), every line,
  each kept block in its own colour with its lines numbered `block.line`, each
  dropped block in red with its reason, and each speech bubble found: its
  outline in blue, its inner rectangle dashed magenta, labelled `b1`, `b2`…. It
  replaces the boxes until the page is translated again or re-entered; touches
  fall through to the page.

Each line has the three readings, the text chosen (`read`), its corners if it
leans, and the box it grew to (`wide`); a line ML Kit did not find has no `mlKit`.
Like the bubble data this is a cache (`readingsVersion`): `RereadPagesTest` reads
the local page images again on the JVM and rewrites it, and CI replays from it.

The trace also holds what `BubbleDetector` found (`bubbleVersion`, `bubbles`,
`bubbleOf`, `inkBetween`), so the grouping replays without the image. It is a
cache: the replay refuses another `BubbleDetector.VERSION`, and where the page
image is here the tests use the data recomputed from it and fail if the stored
copy differs.

The JSON goes into `app/src/test/resources/translation-fixtures/` with the
expected blocks written by hand (`expected`: lines in reading order, the true
text, `bubble` for a block in a speech bubble or closed light box, and
`knownFailure` with a defect id where it fails today). `BubblePagesTest`
reruns the detector on the local page images and reports it against the
`bubble` marks (`app/build/reports/translation-bubbles.txt`, pictures in
`app/build/reports/bubbles/`); run through the init script with
`-PtranslationRefresh`, it rewrites the fixtures' bubble data
(`processes/verify.md`).
`TranslationFixtureTest` replays `OcrLayout.layOut`, the dictionary repair and
the echo filter (with the captured translation) on each, and writes the score
to `app/build/reports/translation-fixtures.txt`. **Images never go into git**:
the repo is public and the pages are other people's work. They go to the
gitignored `app/src/test/translation-pages/`; to get one back, open the page in
the dev app with the switch on, translate it, and pull the image.

With the references there too (`references-uk.txt`, one Ukrainian reference per
expected block, outside git), the same report scores the translations: chrF++
(`ChrF.kt`) of what a reader sees against the references, per page (joined in
reading order, so indifferent to grouping), per exactly grouped block (the 15
worst listed), and the mean of pages. Sources: the translations captured with
the fixtures, and each provider in `translations.json` (outside git), replayed
over today's layout and repair. `LiveTranslationRun` fills that file through
Google, a page per request as `translateAll` does, only when run through
`app/src/test/translation-live.init.gradle.kts` (`processes/verify.md`). It asks
Google alone, not the Auto chain's fallbacks.

## Caching

Two layers in `TextTranslator`: an in-memory LRU (1000 entries) and a 4 MB
`DiskLruCache` in `cacheDir/translations` (key = SHA-1 of `from:to:text`, the
text as sent, case included). The disk
layer makes re-reading a chapter instant and offline. Region OCR itself is not
cached — only text→translation pairs, as the provider worded them: `AnswerText` goes over them each time.
Never stored: an answer with no letters, and a sentence handed back as it was, or the bubble would stay English
long after the provider works again. Stored before those rules, they count as a miss (log: `Ignored cached '…'
for '…'`). What Lingva or MyMemory gave under Auto stays in memory only, until Google answers again.

## Text editor and manual input

The bottom panel has a second mode: the text becomes an `EditText` with a mic
button and a Translate button. It is reached three ways:

- **pencil on a selected overlay block** — the recognized text opens in the
  editor, and the result of translating it replaces that block in place
  (`PageTranslator.updateOverlayBlock(…, sourceText = …)`);
- **pencil in the panel itself** — panel display mode, correcting the text that
  was just recognized;
- **keyboard button in the reader's bottom bar** — an empty editor, for text
  that is not on the page at all.

Dictation runs **in-process** via `SpeechRecognizer` with partial results
streaming into the editor, in the configured source language. It deliberately
does not use `startActivityForResult` with `ACTION_RECOGNIZE_SPEECH`: the system
speech dialog covers the middle of the screen, which is exactly the bubble the
user is reading the text off. The mic turns red and a "listening" label appears;
tapping it again stops. Speech is appended after whatever was already typed.

This needs `RECORD_AUDIO` (requested at first use) and a `<queries>` entry for
`android.speech.RecognitionService`, without which binding fails on API 30+.

The panel raises the keyboard itself and pads for
`WindowInsetsCompat.Type.ime()`. `ReaderActivity` sets `SOFT_INPUT_ADJUST_RESIZE`
purely so the IME reports insets below API 30 — layout is inset-driven, not
resize-driven. Swipe-to-dismiss and the webtoon scroll-dismissal are both
disabled while editing (`isEditingText`), so nothing yanks the panel away
mid-sentence.

## Recognition engines (`OcrEngine`)

| Engine | Where it runs | Notes |
|--------|---------------|-------|
| `ON_DEVICE_PADDLE` | PP-OCRv5 English rec via ONNX Runtime, offline | **The default.** ML Kit finds the lines, this reads them. English only; other languages fall back on their own |
| `ON_DEVICE` | ML Kit, offline | The fallback whenever anything else cannot run, and the reader for every non-English script |
| `GOOGLE_VISION` | `vision.googleapis.com/v1/images:annotate` | `DOCUMENT_TEXT_DETECTION`; blocks from `fullTextAnnotation.pages[].blocks[]` |
| `AZURE_READ` | `{endpoint}/computervision/imageanalysis:analyze?features=read` | Image Analysis 4.0 — synchronous, posts raw bytes; returns **lines**, which merge into bubbles downstream like ML Kit's |
| `GEMINI` | `generativelanguage.googleapis.com/…:generateContent` | Reads for meaning, so it handles stylised lettering best — but returns no usable geometry |

`OcrEngine.canDetectLayout` is false for Gemini, which is why it is offered for
block retries only: the automatic pass needs per-bubble boxes, and Gemini's
result is one block spanning the whole crop.

Two settings decide who runs, each with a per-source-language override stored as
`LANGUAGE=ENGINE` entries in a string set (`ocrOverrideFor` / `withOcrOverride`):

- **`ocrEngine`** — the automatic pass, i.e. every area the user selects.
  Default `ON_DEVICE_PADDLE` (on-device, free), because a cloud engine here
  bills on every selection.
  `PageTranslator.primaryEngineFor()` drops back to on-device when the
  chosen engine is unconfigured or cannot do layout, and `recognizeBand` when a
  cloud engine fails or finds nothing: to our own readers for English, to ML Kit
  for the rest. The result names the engine that read (`usedEngine`), and a toast
  says so.
- **`ocrRetryEngine`** — the purple ↻ button on a selected block. Default
  `GEMINI`. `retryBlockWithCloud()` crops that one block from the original
  image, re-reads it, re-translates and writes **both** back. The crop is sent
  **unmodified**, at the original resolution, without the enlargement
  (`upscaleForOcr`) the automatic pass gives small regions. Gemini requests set
  `thinkingConfig.thinkingBudget = 0`: flash models reason before answering by
  default, which costs seconds on a request the user is watching, and there is
  nothing to reason about in "copy out this text". Models predating the field
  reject it, so a `HTTP 400` retries once without it. On failure or spent
  quota the on-device result is left alone.

  If recognition succeeds but the translation fails, the result is
  `RecognizedOnly`: the request was already billed, so the better text is kept
  and the block goes back to showing it untranslated, with the green + to
  translate in place. Never throw away something the user paid for.

The ↻ button is hidden entirely when no language resolves to a configured cloud
engine (`isRetryEngineUsable`), so it never appears as a dead control.

Everything lives in **Settings → Translation → Text recognition**
(`SettingsRecognitionScreen`).

Every engine group has a **Test key** row that makes one real request and shows
the service's own reply verbatim.

**Gemini model ids are never hardcoded.** `geminiModel` defaults to empty,
meaning "resolve it": `resolveGeminiModel()` lists what the key can call and
`preferredGeminiModel()` ranks by substring — flash, then flash-lite, then pro;
newest generation first; stable over preview — so a generation Google has not
shipped yet still sorts correctly. The result is stored so the extra round trip
happens once. A `HTTP 404` at request time clears it and re-resolves, because
that is how Google reports a retired id ("no longer available to new users"),
and it must self-heal rather than dead-end. **Available models** exposes the same
list for a manual pick; clearing the field returns to automatic.

This exists because `awaitSuccess()` closes the response and throws bare
`HttpException(code)`, discarding the JSON body that says *why* — a disabled
Generative Language API, a retired model, a wrong endpoint. `CloudTextRecognizer`
uses its own `awaitBody()` that reads the body first and puts `error.message`
into the exception, keeps it in `lastError(engine)`, and shows it as the Test
key row's subtitle. Never swallow an error only the user can fix.

Every key field carries a **?** button (`EditTextPreference.onHelpClick` →
`ApiKeyGuideDialog`) with the steps to obtain that key and a button that opens
the right console. `ApiKeyGuide` holds one entry per service, including DeepL's,
which lives on the reader screen. The guides deliberately spell out the parts
people trip over: Vision needs a billing account even for its free tier, DeepL
free keys must keep their `:fx` suffix, Azure needs the endpoint as well as the
key, and Gemini's free tier is not private.

### How an English line is read (`LineReader`)

The default engine, *On-device (PaddleOCR)*, reads each line up to three times:

1. ML Kit finds the lines (`PageTextRecognizer.recognizeLines`): box, corner
   points, its own reading. At the same time PP-OCRv6's small detector looks for
   lines (`PaddleTextDetector`), to be used in step 5; on a long strip at 400 px of
   its width, and only in the selection. Lines too far from the selection to belong to
   a block it touches are not read at all (`SelectionReach`).
2. A line ML Kit cut in two is joined, and one it ran across two columns or two
   speakers' texts is cut (`LineCuts`, `AxisCut`: by a wide gap, or where each part stands on
   the axis of lines of its own; again after each pass that cut one). Each line is cut out (`OcrLayout.lineCrop`), laid flat along the corners if it
   leans by 3° or more (`Pixels.straightened`), and read by PaddleOCR.
3. Where that differs from ML Kit's reading, or a word is not common and PaddleOCR
   is under 99% sure of the line, or a word looks like two that lost their space,
   OpenOCRv2 reads the line too and `WordVote` decides word by word. `TextSlips` then
   mends what the letters give away: a lone dot, "ASI", "S0".
4. `MissedInk` looks for letters beside each line that its box misses. A box that
   grew past what was read is read again (OpenOCRv2 waits for that reading).
5. `LeaningTexts` turns a leaning text of several rows level, has the detector and the
   recognizers go over it once more, and keeps what reads better. One that leans under 5°
   only where its rows' boxes lie over each other.
   `RegionFit` fits the lines to the detector's regions of them: one that ends in the
   middle of a letter, two texts in one line, a box far too tall.
   `RowSearch` takes what only the detector has and reads it: a region with less
   than 30% of it under lines is a line of its own if it reads as text. Then a line
   that is a scrap of its row is read again as far as the detector's region
   reaches, or as wide as the lines around it. Then the rows of letters above
   and below the lines, up to six rounds until nothing new turns up. A wider
   reading counts only when both models agree on it or PaddleOCR is sure.
   Last, where lines and regions still do not go one to one, `RegionRows` reads the
   regions and keeps the better half, and a letter two lines were read with goes from one.

Where ML Kit finds no line at all, the detector's are read all the same.

A block outside bubbles that no reader is sure of is dropped later, in
`OcrLayout.layOut`, as "ink of the drawing"; and so are sounds and cries lettered over the art
(`SoundWords`; `decisions.md`, "Sounds drawn over the art stay"), unless a small bubble of their
own is round them, and those in a shape that is none (`SoundFrame`). So are a site's address, framed or not, a group's
mark, and a long text with hardly an English word in it. A selection of nothing else says there is no text.

The log gives the count and the time of each part: `Read 45 lines, 13 of them
twice, in 2742 ms (crops 1, first reader 1514, second 992, vote 6, ink 47, its
reading 171, waiting 0, leaning 0, fitting 30, regions 40, rows 90, tangles 20); 1 boxes widened, 0 lines added, 0
halves joined`; before it `ML Kit: 45 lines after 320 ms` and `Detector: 47
regions after 900 ms`. Why it is done this way and what it costs: `decisions.md`
("English lines: three readers", "A second finder of lines helps ML Kit"). If the second model
does not load, PaddleOCR's reading stands, or ML Kit's when it is over twice as
long. The dictionary repair does not run on these lines.

All of it is free of Android (`Pixels`, `LineScores`, `WordVote`, `MissedInk`, `RowSearch`,
`PaddleReader`, `OpenOcrReader`, `RegionReader`, `TextRegions`), so `RereadPagesTest` runs it on page images.

### PaddleOCR (`PaddleTextRecognizer`)

Recognition **only**: ML Kit's line boxes are accurate even on lettering it
cannot read. The few lines it misses come from PP-OCRv6's detector (below).

The contract was verified against the real model on a desktop before any Kotlin
was written, which is worth repeating for any future model:

- input is `(1, 3, 48, width)`, RGB, **height 48** — the model's own published
  config says 32, and 32 throws; the line is filled up on its right with 0 to a width of 192, 320, 640
  or 1280 (`PaddleReader.FILLED`), a longer one goes as it is;
- pixels normalized to `[-1, 1]` as `(x/255 - 0.5) / 0.5`;
- output is 438 classes for a 436-entry dictionary, i.e. `[blank] + dict + [" "]`,
  decoded greedily with blanks and repeats dropped.

Rendered text in a handwritten face came back exactly right, apostrophe and all,
where ML Kit mangles it — the reason to think this helps at all.

**PaddleOCR is the default because it earned it**: on the pages that drove all
of this it reads the lettering correctly where ML Kit misread it
systematically. The bundled model is **English-only**, so a non-English source
language falls back to ML Kit regardless of the setting — enforced in
`onDeviceEngineFor`, not left to configuration: pointing an English model at
Japanese returns confident gibberish.

**Verify it before trusting it.** Settings → Translation → Text recognition →
*On-device (PaddleOCR)* → **Test on-device recognition** renders a line, finds it
and reads it back, showing exactly what came out. `PaddleSelfTest` exists because
this feature shipped silently doing nothing twice, and because the development
device's ROM blocks instrumentation tests — `PaddleTextRecognizerTest` in
`app/src/androidTest` is written and correct but has never run on that hardware
(ColorOS refuses `grantRuntimePermission` and reports an instrumentation ABI
mismatch). Desktop agreement proves the model; only the self-test proves the
app.

**Cost: ~38 MB of APK** — 30 MB of ONNX Runtime native libraries across two ABIs
and 7.5 MB of model. OpenOCRv2 adds 20 MB, the detector 10. Per-ABI splits mean a phone downloads only its half; see
`context/decisions.md`. If the accuracy does not justify the rest, the levers
are downloading the model on demand, or `onnxruntime-mobile` with an ORT-format
model.

**R8 will silently break this.** ONNX Runtime's JNI builds its result types
(`TensorInfo`, `OnnxTensor`, `OrtSession$Result`) with `NewObject`, so no Java
code references those constructors and R8 removes them while keeping the
classes. The release build then aborts the entire process — SIGABRT, no Java
stack trace, the app just disappears — on the first line it recognizes:

```
JNI DETECTED ERROR IN APPLICATION: mid == null
    in call to NewObject
    from ai.onnxruntime.OrtSession.run(...)
```

`-keep class ai.onnxruntime.** { *; }` in `app/proguard-rules.pro` is what
prevents it; the AAR ships no consumer rules. ML Kit needed the same treatment
for the same reason.

LiteRT has consumer rules, but they go by an annotation on each member, so it has a keep rule as well.

**So a debug build proves nothing here.** Debug is not minified, and PaddleOCR
read as working for weeks while every release build was broken. `mapping.txt`
is no help either — R8 omits members whose names did not change, so a stripped
constructor and a kept one look identical there. Run the in-app self-test
on the **published release**, after updating through the in-app updater, every
time (never an adb-installed release APK: `build-and-install.md`).

### PP-OCRv6's detector (`PaddleTextDetector`)

- Input: `(1, 3, height, width)`, BGR, ImageNet's mean and deviation, the page
  resized bilinearly to 1280 px of height (at most 1792 of width) but never
  enlarged, both sides multiples of 32, and filled up with white to 896 x 1280, a spread to 1792 x 1280,
  a strip, which is resized to 400 px of width, to 416 x 1280 (`RegionReader.sizes`). A page goes in whole.
- Output: `(1, 1, height, width)`, how likely each pixel is a line's core.
  `TextRegions.decode` does what PaddleOCR's own code does: over 0.2, the smallest
  turned rectangle round each piece, a mean of 0.45 or more, grown by 1.4.
- The region reaches past its letters by 0.15 of its height on every side, so
  `textBox` is what goes in the place of an ML Kit line's box.

### OpenOCRv2 (`OpenOcrTextRecognizer`)

- Input: `(lines, 3, 32, width)`, RGB, `(x/255 - 0.5) / 0.5`, resized with
  Pillow's bicubic filter to one of the model's own widths (64 to 640) whatever
  the line's shape.
- Output: `(lines, width / 4, 19685)` raw scores, the blank first; ASCII stands
  at its code minus 32, the space last. Only `LineScores.ALPHABET` is taken.

On 56 lines from four pages the phone and the PC read the same, letter for
letter. `PaddleSelfTest` reads its line with this model too.

### On the graphics chip (`ChipModels`)

The three models above run on the phone's graphics chip where they can (LiteRT; why, how fast, what it costs:
`decisions.md`, "The models run on the graphics chip"). Nothing above the three wrappers knows of it:

- `PaddleTextRecognizer`, `OpenOcrTextRecognizer` and `PaddleTextDetector` hand their work to `ChipModels.run`, and what comes back
  null to ONNX Runtime. `ChipLines` puts the lines into the sizes the models have, `RegionReader` the page.
- Models: `lines.tflite` (signatures `w192`, `w320`, `w640`, four lines at once, `w1280`, one), `second_lines.tflite` (`w64`, `w128`, `w256`, one line),
  `regions_page.tflite`, `regions_spread.tflite`, `regions_strip.tflite`. Channels last; out come the 102 classes of
  `LineScores.CLASSES`. Made by `tools/chip-models/convert.py`.
- Log: `Graphics chip: lines.tflite loaded in 236 ms, tried in 38 ms: in use`, or why not. In the app: Settings → Translation →
  Text recognition → *Test on-device recognition* says where pages are read.
- `cacheDir/chip/known.txt` holds what was found out about the chip, model by model: `LINES true 0 0 20812`, passed, failures,
  trials begun, the day of the last. Delete it to have the chip tried anew.

### Not implemented: other on-device neural engines

manga-ocr would beat ML Kit on Japanese offline, but its model files are too big
to bundle, so it needs a download-and-manage story first. See
`context/deferred-work.md`.

## Quotas

Every paid service is metered so a user cannot silently run up a bill. One
`QuotaTracker` per service holds the whole mechanic — nobody re-implements
rollover or the warning thresholds:

| | Google Vision | Azure | Gemini | DeepL |
|---|---|---|---|---|
| Billed by | requests | requests | requests | characters |
| Free tier | 1 000/month | 5 000/month | resets **daily** | 500 000/month |
| Limit default | 900 | 4 500 | 3 000 | 450 000 |
| `QuotaKind` | `CLOUD_OCR` | `AZURE_OCR` | `GEMINI_OCR` | `DEEPL` |

Gemini's free tier is per-day, so its monthly number is only a backstop against
an attached billing account rather than a real match for the free tier.

- The period is `"YYYY-MM"` from `currentQuotaPeriod()`; a mismatch on read
  resets the counter (rollover happens lazily, no scheduler).
- A limit of `0` means **no limit** — the check is skipped entirely.
- Crossing `QUOTA_APPROACHING_RATIO` (90%) emits `APPROACHING`; a call refused
  for being over the limit emits `REACHED`. `ReaderActivity` collects
  `QuotaNotifier.events` and toasts the matching string.
- Over the limit, a cloud OCR call is refused (the on-device result stays) and
  DeepL falls back to the `AUTO` provider chain, so translation keeps working —
  it just stops costing money.

Usage is recorded **after** a successful response only, so failed calls are not
counted against the user.

## Settings

Everything lives in `TranslationPreferences` (moved out of upstream's
`ReaderPreferences` with its keys unchanged) and is edited from **Settings → Translation**
(`SettingsTranslationScreen`), a top-level entry: languages, "Better translation" with the Gemini key, display, and
"Advanced" with the service, DeepL, the limits and, one level deeper, engines and keys under **Text recognition**. The reader's own Translation dialog tab
(`TranslationSettingsPage`) keeps only what is worth changing mid-chapter:
language pair, provider, display mode, font. Limit sliders show live usage in their
subtitle once the matching key is set. See
`context/features/reader-settings.md`.

## Warm-up

`PageTranslator.warmUp()` runs on IO when the reader's bars come up, for the translate button is on them, and when the
button is pressed; at the first only for someone who translated a page in the last two weeks. It loads the ML Kit model
for the current source language, the word lists and the chip's models, and finds out which Gemini model the key may call.
Opening the reader loads nothing: one who only reads pays for no model. Until the chip's models are there the processor
reads. What is loaded goes again when nobody asks for it: the finders with the end of a page's reading, the chip's readers
after two minutes, ML Kit and the processor's sessions after five, or one where the chip does the work (`OnDemand`).
See `decisions.md`, "Models are loaded when wanted, and let go of".
