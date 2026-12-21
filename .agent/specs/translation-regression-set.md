# Spec: translation regression set and debug view

- **Status:** built 2026-12-21
- **Date:** 2026-12-21
- **Touches:** [`features/translate.md`](../context/features/translate.md),
  [`defects.md`](../context/defects.md) (DEF-15, DEF-18, DEF-19),
  [`deferred-work.md`](../context/deferred-work.md) ("Translation quality
  queue", its regression set item)

## Problem / goal

Grouping lines into bubbles (`OcrLayout`) is tuned by eye on whichever page
broke last, so a fix for one page can quietly break another: DEF-15 merged four
texts into one block and lost "OUS 3D", and nothing tells a fix for it from a
regression elsewhere. This gives the grouping a fixed set of real pages to be
scored against, and a way to see on the device what recognition found and why
a block was merged or dropped.

## Scope

In:
- Dev builds only (`BuildConfig.DEBUG`): two switches under Settings →
  Translation → Developer, hidden in release.
- The classic readers (paged and long strip). The WebGPU reader is out until
  Mihon ships it (`deferred-work.md`, the queue's scope note): no capture, no
  debug view and no device check there.
- Fixtures: geometry and text only, in `app/src/test/resources/translation-fixtures/`.
- JVM replay of the pure steps and a score per page.

Out:
- Page images in git. The repo is public and the pages are other people's
  work (requirement 3).
- Changing the grouping itself: that is DEF-15 (its own item in the queue),
  which this prepares.
- Replaying recognition or translation: the fixture holds their output.
- The ML Kit engine's line structure: it returns paragraph blocks, not lines,
  and the fixture records them as they come. The set was captured with
  `ON_DEVICE_PADDLE`, the dev app's engine.

## Requirements

1. **Capture.** With "Save translation fixtures" on, every area translation
   writes, per page, `files/translation-fixtures/<chapterId>-<page>-<time>.json`
   in the dev app, and the raw page beside it under the same name, with the
   extension its first bytes give (`.jpg`, `.png`, `.webp`, `.gif`, else
   `.img`). The JSON holds: the page key and title, the engine, the language,
   whether the dictionary repair ran, the image size and the selection; every
   line recognition returned (box, ML Kit's text, PaddleOCR's text); the lines
   the dedupe kept; the blocks with their lines in reading order; each block's
   fate (kept, or dropped with its reason), its repaired text, confidence and
   translation.
2. **Explicit trigger.** Nothing is written unless the switch is on.
3. **No pixels in git.** The `.json` goes into
   `app/src/test/resources/translation-fixtures/`; the image into the
   gitignored `app/src/test/translation-pages/` (its `.gitignore` ignores all
   but itself). A later agent gets an image back by opening the same page in
   the dev app with the switch on, long-pressing Translate, and pulling the
   file the log names (`Saved translation fixture <name>.json`):
   `adb exec-out run-as app.mangalens.dev cat files/translation-fixtures/<name>.<ext> > <name>.<ext>`.
   The fixture's `page` is `chapterId:pageIndex` (0-based) and its `title`
   names the manga, chapter and page.
4. **The set.** 20–30 pages from the dev app's library covering narrow
   bubbles, narration columns next to bubbles (page 25 of *The World God Only
   Knows* Vol.1 Ch.1), sound effects and outlined lettering, a hyphen split
   across lines, a two-page spread, a long webtoon strip, and small or
   low-resolution lettering. Each page's expected blocks are written by hand
   from the page image: which lines belong together, in reading order, and the
   text.
5. **Replay and score.** A JVM test replays `OcrLayout.layOut` (dedupe,
   merge, the selection and letters filters, the block cap), the dictionary
   repair and the echo filter on each fixture, and compares the result with
   the expected blocks. It reports a score per page and in total
   (`app/build/reports/translation-fixtures.txt` and the test output).
6. **Known failures.** An expected block that fails today carries the defect
   id that covers it. Only an unexpected failure fails the build; a known
   failure that starts passing is reported.
7. **Debug view.** With "Show recognition debug view" on, the overlay draws,
   instead of the translation boxes: every recognized line's box, each merged
   block in its own colour, the reading order as `block.line`, and each
   dropped block with its reason. Touches still fall through to the page.

## Design

Pure (Android-free, tested):

```kotlin
// OcrLayout: the whole step from lines to the blocks translated, run by the
// app and replayed by the test, so the two cannot drift apart
data class Cluster(val members: List<Int>, val text: String, val box: TextBox)
data class SelectionLayout(val deduped: List<Int>, val blocks: List<Cluster>, val skipped: List<String?>)
fun layOut(lines: List<TextItem>, language: TranslationSourceLanguage, selection: TextBox): SelectionLayout
fun cluster(items: List<TextItem>, language: TranslationSourceLanguage): List<Cluster> // merge() = cluster().map
fun dedupeIndices(items: List<TextItem>): List<Int>
fun skipReason(item: TextItem, selection: TextBox): String? // outside / no letters
const val MAX_BLOCKS_PER_SELECTION = 24

// OcrText: the echo rule, shared by PageTranslator and the replay
fun echoDropReason(source: String, translation: String, confident: Boolean): String?

// debug/TranslationTrace.kt, @Serializable, read by the test as is
data class TranslationTrace(
    val version: Int = 1,
    val page: String, val title: String, val engine: String, val language: String,
    val repair: Boolean, val imageWidth: Int, val imageHeight: Int,
    val selection: List<Int>,          // [left, top, right, bottom], full-image px
    val lines: List<TraceLine>,        // box, mlKit, paddle
    val deduped: List<Int>,
    val clusters: List<TraceCluster>,  // lines (indices into lines), box, text, repaired, confident, translation, dropped
    val expected: List<ExpectedBlock> = emptyList(), // written by hand
)
data class ExpectedBlock(val lines: List<Int>, val text: String, val knownFailure: String? = null)
```

Android:
- `PageTranslator.translateRegion(…, trace: TraceRecorder?)` fills a recorder
  as it goes; `RecognizedBlock.mlKitText` and `paddleText` keep both
  readings, and `TraceLine.text` picks between them with the app's own rule
  (`OcrText.prefersPaddleReading`, DEF-18), so old fixtures replay it.
- `PageTranslationBinder` creates the recorder when a switch is on, writes the
  fixture (`debug/FixtureWriter`), and hands the trace to the overlay inside
  `PageTranslation.debug`, so `ReaderPageImageView` (upstream) is not edited.
  Under the debug view it draws no translation boxes, only the trace.
- `TranslationOverlayView` draws a trace through `debug/TraceOverlayPainter`
  in place of the boxes, and keeps no hit areas, so every touch falls through.
- Preferences `translate_debug_fixtures`, `translate_debug_view` (app-state
  keys, never in a backup); five strings in `base/strings_mangalens.xml`; the
  Developer group in the fork-only `SettingsTranslationScreen`.

Upstream files edited: none.

### The score

`TranslationFixtureTest` (`FixtureReplay`), per expected block:
- **grouped**: a replayed block that the layout did not skip has exactly the
  expected lines in the expected order. A block dropped as an echo still
  counts: that depends on the provider's answer, not on the grouping.
- **text**: letter-and-digit similarity (edit distance) between the expected
  text and the closest replayed block sharing a line. Text recognition never
  returned has no line to name, so it shows only here ("OUS 3D" on page 25,
  "IF YOU" on *Kaze* page 1).

Per page: **extra**, the kept blocks made only of lines no expected block
names (noise a reader would see), and whether the replay rebuilt exactly the
blocks the device made (a page where it does not says so in the report).

## The set

Captured 2026-12-21 in the dev app, engine `ON_DEVICE_PADDLE`, English, a
whole-screen translation each (long-press Translate). File names are the
fixture names; "p" is the page number shown in the reader.

| Fixture | Covers |
|---------|--------|
| `wgok-c1-p02-cover-spread` | Two-page colour spread (2560 × 1210): blurbs, names, logos |
| `wgok-c1-p06-vertical-side-text` | Vertical side text that bridges the page into one block (DEF-15, DEF-18), SFX, translator's note |
| `wgok-c1-p09-color-spread-slanted` | Colour spread with slanted lettering, PaddleOCR silent on slanted lines |
| `wgok-c1-p14-hyphen-and-boxes` | Hyphen splits, narration boxes, a profile list |
| `wgok-c1-p19-small-and-outlined` | Small lettering, outlined shouts, a word the repair rewrites (DEF-19) |
| `wgok-c1-p20-message-and-hyphen` | Text-message screen, hyphen split; mostly right |
| `wgok-c1-p23-clean` | Plain bubbles: everything right (guards against regressions) |
| `wgok-c1-p25-narration-columns` | Narration columns beside bubbles, "OUS 3D" lost, "INVOLVED" clipped (DEF-15) |
| `wgok-c1-p29-narrow-bubbles` | Narrow tall bubbles, SFX "DORO" repaired into "DORA" (DEF-19) |
| `wgok-c1-p34-split-word` | One word split over four lines (MISUN-DER-STAND-ING) |
| `wgok-c1-p36-hyphens-and-thoughts` | Hyphen splits, thought bubbles, adjacent bubbles |
| `wgok-c1-p41-many-hyphens` | Many hyphen splits and stuttered names (DEF-19) |
| `kaze-c6-p01-title-page` | Title page, chapter caption, scanlation credits, lettering ML Kit misses |
| `kaze-c6-p08-split-words-mixed` | OVER-/EXTEND-/ING, small bubbles over art |
| `kaze-c6-p10-two-page-spread` | Story spread (1680 × 1200): all 54 lines become one block (DEF-15) |
| `kaze-c6-p11-clean` | Big and small bubbles: everything right |
| `hero-c1-p18-strip-a-game-captions` | Long strip: big game captions ("PARRY", "BASIC ATTACK") |
| `hero-c1-p18-strip-b-narration-boxes` | Long strip: narration boxes far apart |
| `hero-c1-p18-strip-c-korean-sfx` | Long strip: a bubble beside a vertical Korean sound effect ML Kit does not read |
| `hero-c1-p18-strip-d-dialogue-cut-line` | Long strip: two bubbles; a line cut at the padded edge, outside the selection |
| `hero-c1-p18-strip-e-speech-bubble` | Long strip: one small speech bubble |
| `hero-c1-p18-strip-f-name-caption` | Long strip: a name caption over a bubble |
| `hero-c1-p18-strip-g-two-boxes-merged` | Long strip: two narration boxes merged into one block (DEF-15) |

*The World God Only Knows* Vol.1 Ch.1 is chapter 5328 in the dev app (`wgok`),
*Kaze ga Tsuyoku Fuiteiru* Vol.1 Ch.6 is chapter 1406 (`kaze`), both read
paged. *The Hero Cannot Rest* Chapter 1 is chapter 5369 (`hero`), read in long
strip: its page 18 is one 900 × 16000 image, and each `strip-` fixture is one
screen of it (a different selection), so a line near a screen's edge can be in
two of them. Japanese and other source languages are not in the set.

Capturing a run of pages with swipes: stop before the chapter's last page.
Reading past it marks the chapter read and opens the next one in History, in
the owner's dev app (it happened with *World God* Ch.1 and Ch.2 on 2026-12-21).

**Baseline** (23 pages, before any DEF-15 work): 113 of 191 blocks grouped
(59%), text 66%, 3 extra blocks, 78 known failures (all DEF-15), 0 unexpected.
Every page's replay matches its capture.

## Acceptance criteria

- [x] Gate: `spotlessApply :app:assembleDebug`, `:app:testDebugUnitTest --tests "mihon.feature.*"`.
- [x] The fixtures load in the JVM test and the score report is written.
- [x] Device: the debug view on page 25 in paged mode and in long strip.
- [x] DEF-15's entry says where "OUS 3D" is lost, and whether ML Kit's box
      clips the slanted "INVOLVED" (crop kept locally).
- [ ] No switch and no file written in a release build: by construction
      (`BuildConfig.DEBUG` gates the group and both switches), not checked on
      a release build.

## Open questions

None blocking.
