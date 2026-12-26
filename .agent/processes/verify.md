# Process: verify a change before handoff

Do this before you say a change is done. A docs-only change needs none of it;
say so instead.

## 1. The gate (always, when you touched code)

From the repo root in PowerShell, with `JAVA_HOME` set to JDK 21
([`context/stack.md`](../context/stack.md) → "Local toolchain (Windows)"; the
system `java` is 17, see [`context/pitfalls.md`](../context/pitfalls.md)):

```powershell
.\gradlew.bat spotlessApply :app:assembleDebug
.\gradlew.bat :app:testDebugUnitTest --tests "mihon.feature.*"
.\gradlew.bat :data:testDebugUnitTest --tests "*ReleaseAssetSelectionTest"
```

- The first formats and builds. Run `spotlessApply` in the same invocation:
  ktlint is the most common reason a build breaks after an edit. For a quick
  compile check while iterating, `:app:compileDebugKotlin`.
- The second runs the fork's unit tests (`app/src/test/java/mihon/feature/`:
  OCR text and layout rules, the word filter built from the real asset, the
  WebGPU reader's page geometry, the log redactor, extension replacement).
- The third holds the contract between the release workflow's APK names and the
  updater's asset matcher. Run it whenever you touch either.
- **Changed how lines become blocks** (`OcrLayout`, the text filters, the
  dictionary repair)? The second run also scores the regression set
  (`TranslationFixtureTest`). Keep `app/build/reports/translation-fixtures.txt`
  from before your change and compare: report both totals, and remove the
  `knownFailure` marker of any block the report says passes now.
- **The translation score.** Changed what is sent for translation or what
  happens to an answer (normalization, the repair, the echo rules, a
  provider)? The same report has a translation section: chrF++ per page for the
  captured translations and each stored provider, and the worst blocks. It
  needs the references (`app/src/test/translation-pages/references-uk.txt`,
  outside git); without them it says so. To score today's code through a
  provider, refresh its stored answers first. That asks the network once and is
  never part of the gate:

  ```powershell
  .\gradlew.bat --init-script app/src/test/translation-live.init.gradle.kts :app:testDebugUnitTest --tests "mihon.feature.translate.LiveTranslationRun"
  ```

  Then run the second gate command again and compare the columns. After a
  change to a few blocks add `-PtranslationMissing`: it asks only for the texts
  with no stored answer (the report counts them), so the provider's day-to-day
  variation stays out of the comparison.
  `-PtranslationLive=<provider>` picks another provider once one exists (Google
  only so far).
- **Recognition.** Changed how a line is cut out, read or decided? Bump
  `LineScores.READINGS_VERSION` and read the page images again with the app's
  code, in the same commit. The run fails under 183 of 191 blocks read right, and
  with the pages in `translation-pages/new/` (outside git) under 1,364 of 1,373
  lines; its output names every line that differs. The boxes may have changed, so
  refresh the bubble data next (below). The desktop ONNX Runtime is downloaded
  for this run only. The stored boxes are one phone's: another's ML Kit cuts some
  lines otherwise, so capture the pages on the test phone too ("Save translation
  fixtures") and compare its `read` lines with the stored ones.

  ```powershell
  .\gradlew.bat --init-script app/src/test/translation-live.init.gradle.kts -PtranslationReread :app:testDebugUnitTest --tests "mihon.feature.translate.RereadPagesTest"
  ```
- **The second finder.** Changed `RegionReader` or `TextRegions`? Run
  `RegionPagesTest` the same way (it needs `translation-pages/regions/`, outside
  git): 95% of the Python's regions must be found at the same place (98.6% are).
- **Pages of other titles** sit in `translation-pages/new/`, `bubbles/`, `words/`
  and `fit/`, outside git. With them `BubbleSearchPagesTest` compares shapes and
  blocks on 179 pages, `LineCutsTest` the cuts on 202, and `TextFitPagesTest` the
  text sizes of 979 bubbles and 212 boxes; without them they skip.
  They read several pages at once (`mapPages`, `Pages.kt`); a new test over page images does the same, or the gate takes
  minutes longer. What it does with a page must not set `BubbleDetector.debug`, which all threads share.
- **How good it is, by kind** (2026-12-25, before what these pages led to), to compare a later look with: the
  PC with `7d7932e6c`, the phone with `a0a9c5a64`. Pages nothing had been tuned on, each looked at beside its original.

  | | Manga | Manhwa | Manhua |
  |---|---|---|---|
  | 120 texts of each on the PC: wrong letters | 0 | 1 | 3 |
  | the same: a wrong mark or capital | 9 | 4 | 6 |
  | Screens on the MI 9 with something to mend: pages | 13 of 20 | 1 of 3 | 0 of 3 |
  | the same: long strips | none taken | 5 of 27 | 4 of 7 |

  On 100 random pieces of art no speech was missed. What is found on such pages, and what is left of it, is in
  [`context/defects.md`](../context/defects.md), DEF-47 to DEF-51. A box on smooth
  ground or in a see-through bubble counts as something to mend, a small one on drawn art doesn't.
- **The overlay's text.** Changed `TextFitter`, `OverlayPlan` or what they draw?
  Translate the set's pages on a debug build and read the log's `Text fit:` line of
  each: every block as `ratio|sp|flags|text`, the ratio being its capitals against
  the original's. `cut`, `out`, `covered` and `none` must not appear. `broken` is a
  word broken with a hyphen, `narrow` a text in narrower letters, `ground` one without a box, `across` one on
  the original's letters in a bubble with drawings: these are allowed. `under` is a
  block with no room of its own (logged too): look at it. Then look at the page: no letters of the
  original beside a text without a box, and no drawing gone.
- **Bubble detection.** Changed `BubbleDetector`? `BubblePagesTest` (in the
  second gate command) reports it against the fixtures' `bubble` marks in
  `app/build/reports/translation-bubbles.txt`, when the page images are in
  `app/src/test/translation-pages/`. The fixtures keep a cache of the
  detector's output: bump `BubbleDetector.VERSION`, rewrite the cache from the
  images, then run the gate's test command again (the fixtures are read once
  per run), all in the same commit. Without that, the gate fails here (stale
  data) and in CI (wrong version). Scores from a machine with the images use
  the recomputed data; the report's first line says on how many pages:

  ```powershell
  .\gradlew.bat --init-script app/src/test/translation-live.init.gradle.kts -PtranslationRefresh :app:testDebugUnitTest --tests "mihon.feature.translate.BubblePagesTest"
  ```
- Don't add compiler warnings. The unused-return-value warnings already in fork
  code are known ([`context/pitfalls.md`](../context/pitfalls.md) #8).
- One Gradle run per folder at a time.

## 2. Tests passing ≠ it works

The unit tests stop at the device boundary: nothing in them touches a `Bitmap`,
a `Rect`, a recognizer or a view. This feature has shipped broken while every
check was green:

- the English lexicon failed to open in the APK while its test passed against a
  fake dictionary (`WordFilterTest` now builds from the real asset);
- PaddleOCR shipped silently doing nothing, twice;
- R8 stripped constructors only JNI calls, and every **release** build died on
  the first recognized line while debug builds worked for weeks.

So a green gate means "it compiles and the pure rules hold". Whether the reader
still reads and translation still translates is section 3, on a device.

## Times

Take them from a build that is **not debuggable**: ART runs the Kotlin loops of a debuggable app
without what it does for any other, and a step may look dear that is not. Keep this in a file
outside the repository, and add `--init-script <file>` to `:app:assembleDebug`:

```groovy
gradle.lifecycle.beforeProject { p ->
    p.plugins.withId('com.android.application') {
        p.extensions.getByName('android').buildTypes.getByName('debug').debuggable = false
    }
}
```

It is still the `.dev` app with the debug key and the debug log; only `run-as` no longer works.
Then have all of it compiled, so that every build is treated alike, and look that it was (`status=speed`; a debuggable one stays at `quicken`):
`adb shell cmd package compile -m speed -f app.mangalens.dev`, `adb shell dumpsys package dexopt`.
**Never** put the flag into `build.gradle.kts`. The two builds are compared by turns, warm
([`pitfalls.md`](../context/pitfalls.md) #13), and with the screen lit: with it off the phone slows its chips.

## 3. On a device

**First, keep the phone awake and dim** for the whole batch of device work
([`build-and-install.md`](./build-and-install.md) → "Install" has the
commands): stay-awake on, brightness noted and set to its minimum. Leave both
so between tests; put them back only when all the device work is done, even
if it failed. **Never unlock a PIN screen:** if the phone is locked, ask the
owner to unlock it. Another session may already have done this: then leave
both settings to it.

Build and install the **debug** build: [`build-and-install.md`](./build-and-install.md)
(environment, which variant, `adb install`, logs). Check the areas your change
can reach, and say which you checked.

**Anything the owner can see: before and after** (the owner's rule,
2026-12-21). The owner decides whether a visible change got better, so:

- Take the **before** screenshot on the device before you change the code
  (with the build on the phone, before you install yours).
- Take the **after** screenshot at the same page, mode, zoom and scroll
  position, and put both paths in your report. If they come out identical
  (byte for byte, or to the eye), say so and why.
- A text-only change (a translation, a repair): a table of before → after per
  block instead.
- Never set a defect to "fixed" on your own judgement: set it to "fixed,
  awaiting owner review"; it moves to "fixed" once the owner has looked.

### Reader

Every reader change in **paged and webtoon** mode, at least:

- **Paged** (left-to-right, right-to-left, vertical): page turns by tap zone and
  by swipe; the tap zones' size (Settings → Reader sliders); zoom and pan;
  long-press opens the page actions; chapter transitions.
- **Webtoon / continuous vertical:** scroll across image seams, zoom, chapter
  transitions; on an e-ink setting, no flash at seams unless "flash in long
  strip" is on.
- **WebGPU** (Settings → Advanced → the high-quality renderer): both of the
  above open and read in it, and translation works there (panel only, see
  "Translation" below).

### Translation

Run it in **both** paged and webtoon mode:

- **Selection:** translate button → drag over a bubble → the right bubble is
  read. Also at a screen edge, and after zooming in. A tap or a tiny drag
  cancels.
- **Overlay:** the boxes sit on their bubbles and stay there through zoom and
  pan; tap a box to select it, then its corner buttons (✕ remove, + translate in
  place, pencil edit, ↻ cloud re-read when a key is set); leave the page and
  come back: the boxes are restored.
- **Panel:** with result display set to the panel, the result shows there; tap
  words in the original to pick a phrase and see variants; the pencil opens the
  editor, the keyboard does not cover it, dictation writes into it; swipe down
  or page change hides it; webtoon scrolling hides it, except while editing.
- **Full page:** long-press on the translate button translates what is on
  screen.
- **WebGPU reader** (the high-quality renderer on): results always go to the
  panel, even with display set to "On the page" and original-first on. In the
  strip, paged and a two-page spread: a bubble at home zoom and zoomed in reads
  right; a selection across two pages (or across a spread's seam) reads both,
  in reading order; long-press reads what is on screen; a loading page does
  nothing. The full per-mode list, for a change in `webgpu/` or a library bump:
  `specs/webgpu-translation.md` → "Acceptance criteria — Part 1".
- **Translation tab** in the reader's settings dialog: language pair, provider
  and display mode change and take effect.
- **Webtoon auto-detection:** a series with no reading mode set switches to
  webtoon, with a toast, when its pages are long strips (two of pages 1–5 at
  least 2.5× taller than wide, none wider than tall); a manga with normal or
  wide pages stays paged across several chapters; a series with a mode chosen
  by hand keeps it. A series from WEBTOON switches at once, whatever its pages
  measure. Each decision is an INFO line, `I/WebtoonDetection: …`. To
  re-run it, set the series back to Default in Reading mode and reopen.

Translation logs one INFO line per area (`Translate area: <outcome>, …`); read
it instead of guessing ([`triage-bug.md`](./triage-bug.md) → section 2).

### The fork's Navigation 3 screens

Each opens, works, and Back returns where it came from:

- **What's new:** More → About → What's new shows the bundled changelog.
- **Migrate from another app:** More → Migrate from another app finds the
  backups, opens the restore preview, and "only new entries" restores.
- **Settings → Translation** and **→ Text recognition**, also reached through
  settings search; Test key / Test on-device recognition answer, and the latter says "Pages are read on
  the graphics chip" (on the MI 9; elsewhere it says why not).
- **Update check** in About and in More: the button checks and reports a result.

### Updater

Only with a build that has the updater (`-Penable-updater`, what the release
workflow builds): the check finds the newest release of this fork, the download
picks the APK for the phone's ABI, and it installs over the current app. The
owner checks this on every published release, by updating through it: a
release never reaches the owner's phone by `adb install`
([`build-and-install.md`](./build-and-install.md) → "Before tagging a
release", which also has the recognition self-test to run after updating).

### Manga screen source errors (`mihon/feature/sourceerror/`)

A refresh that fails for any other reason (airplane mode, a 404) still shows a
plain snackbar. A real Cloudflare challenge can't be raised on demand: when a
source shows one, the snackbar has **Open in WebView**, which opens the same
page as the globe; after passing the check, pulling to refresh works. Say which
of the two you saw.

### Debug log (`mihon/feature/devlog/`)

On the dev app (`adb shell run-as app.mangalens.dev ls -la files/devlog`):
Settings → Advanced → "Keep a debug log" is on by default; off stops new lines
in `mangalens-<date>.log` and `system-<date>.log` at once, on resumes them, no
restart either way; earlier days' files stay; Share and Clear show while files
exist even with it off. On a release build it starts off, and nothing is in
`files/devlog` until it is turned on; check that only on a phone where
overwriting the release install is agreed.

## 4. Report honestly

State what you verified and what you did **not**: "the gate passed", "checked in
paged, not in webtoon", "not run on a device". Never claim a behaviour works
because the code looks right.
