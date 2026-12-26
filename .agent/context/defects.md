# Known defects, and who is working on what

Two lists. They let agents working at the same time in one checkout see each
other's work and stay out of each other's files. The short rule is in
[`AGENTS.md`](../../AGENTS.md) → "Other agents in this checkout".

- **In progress:** every task someone is doing right now, of any kind (a defect,
  a feature, a doc pass, an upstream sync), with the files it touches.
- **Known defects:** what is wrong now. Either the code does the wrong thing, or
  a doc states something false.

Something deliberately not built is not a defect: it goes to
[`deferred-work.md`](./deferred-work.md). A non-obvious "why" goes to
[`decisions.md`](./decisions.md). A trap in doing the work, which nothing needs
to fix, goes to [`pitfalls.md`](./pitfalls.md).

## How to use it

1. **Before your first edit,** read «In progress».
   - If a line lists a file you need, don't edit that file. Pick other work, wait,
     or ask the owner.
   - A line more than a day old may belong to work that stopped, or to a session
     waiting for the owner. Don't take over its files without asking.
   - A line only protects a file in the same folder. An agent in its own git
     worktree edits its own copy; the clash comes later, at the merge. Still add
     your line, so the merge is not a surprise.
2. **Taking a task:** add your line before your first edit.
   - **Since:** the date.
   - **Who:** the session's name and id, or "terminal" for a run by hand.
   - **Task:** the task; for a defect, its ID.
   - **Files:** the files or folders you will change.

   For a defect, also set its status to `taken`, with who and when.
3. **While you work,** change only the files on your line. If you need another
   one, add it to your line first, after checking that nobody else has it.
4. **When you finish, or stop:**
   - Remove your line.
   - For a defect, set its status: `fixed (<commit>)` once committed, then delete
     the entry on the next pass (the commit keeps the record); or `open` again,
     with what is left, if you stopped.
5. **Found a defect?** Add it under «Known defects» with the next number. Give
   what is wrong, the evidence (a file and line, a device, a log, the date), the
   files a fix would touch, and the status `open`. A fix needs the owner's OK like
   any other change (`AGENTS.md` → "Ask before you build").
6. **Give it a harm and a frequency** before work starts on it ("What to mend first"),
   and count its row again after the mend.

## In progress

| Since | Who | Task | Files |
|---|---|---|---|

## Known defects

### What to mend first (counted three times on 2026-12-26)

The owner, 2026-12-26: the common errors first, then the single ones, and a rare error that spoils the meaning goes before a
common trifle. So each kind of error has a harm and a frequency, and the work goes by harm x frequency. A new defect gets
both before anyone starts on it; after a mend its row is counted again.

Harm: **10** the reader is misled or cannot read it, **3** it gets in the way, **1** it only looks bad.
Counted on 100 screens of titles nothing was tuned on (35 manga pages, 45 screens of Korean strips, 20 of Chinese; 446 texts),
translated by Gemini 3.5 Flash-Lite and drawn on the PC by the app's code with see-through bubbles found already (`OutlineRays`, a form a little earlier than the committed one); two reviewers
looked at each beside its original. Finds they were sure of; 24 screens had none at all.
**Counted again the same day** with `14a0a03d0`, on 100 screens of 49 titles nobody had seen (35, 45 and 20; 491 texts), the same way: 31 had none.
**And a third time** with `6da95c344`, on the second 100 screens again, only what is drawn and not what the translation says, by finds the reviewer was sure of: 64 screens
have no fault of the drawing, 60 had none in the second count.
The first screens have been tuned on since, and in part the second ones too. The score goes by the last count a row has.

| # | Error | Harm | Per 100 screens, first count -> second -> third | Score | State |
|---|---|---|---|---|---|
| 1 | The translation says something else | 10 | 25 -> 16, some 3 since | 30 | with the user's own Gemini key; without one Google's share stays. **Mended 2026-12-26, awaiting owner review:** Gemini is asked at temperature 0.2. Both counts were at the API's own 1.0; of the second one's texts, judged blind, 11 said something else at 1.0 and 2 at 0.2, so some three of the 16 are left. On 254 other texts: 31 of Google's, 2 of Gemini's (`decisions.md`). Pictures of the page were tried with the owner's leave and bring nothing |
| 2 | Text clearly smaller than the original with room left | 3 | 19 -> 7 -> 4 | 12 | nearly all in narrow manga bubbles, where one long Ukrainian word sets the size. Mended in part 2026-12-26 by narrower letters, awaiting owner review: smaller than the original 4.7% of 979 bubble texts, was 7.7; and by room round the texts on smooth ground (`SmoothGrounds.roomOf`), 32 of 60 larger |
| 3 | Wrong gender, "ти" and "ви" mixed | 1 | 18 -> 20 | 20 | harm 1 and not 3 since 2026-12-26: the owner says it matters little, it is the limit of a language without genders. **Nothing is to be built for it alone.** The texts alone don't tell who speaks; on the 254 texts 28 of Google's, 2 of Gemini's. Two wordings of Gemini's request that ask for no gender where it is not known mended 6 to 8 of 26, and are not taken |
| 4 | Text off its place: out of the bubble's middle, lines out of line, over a face or the page's edge | 3 | 11 -> 7 -> 3 | 9 | mended in part 2026-12-26: lines on one axis, texts beside a face or a fist, and after the second count texts in the middle of their place; awaiting owner review |
| 5 | Two texts in one, or one in two | 10 | 3 -> 5 -> 3 | 30 | open, single cases: 19 on 1,064 pages, no two that count have one cause (DEF-51). In the second count a list of names run together (*sja06* p5), "ARM" and "PITS!" on both sides of a face, a thought and the note under it. Lists that run together were looked for on all pages: rare, and no rule for them (DEF-51, "Lists in one paragraph") |
| 6 | A text or a part of it is not there | 10 | 3 -> 4 -> 2 | 20 | open: logos half read. Rows of dots stay, and marks alone in a row are read (DEF-51), awaiting owner review. A letter by itself, "I...", "Y-", "C,", is not read on 7 of 1,165 pages, for several reasons |
| 7 | A drawing wiped beside the text | 1 | 14 -> 15 -> 22 | - | **accepted as it is by the owner, 2026-12-26:** no more work on it. The third number is higher for a reviewer who noted small marks too. Mended in part the same day (DEF-51). What is left is the ground round a text: a screen, a swirl, hair, and small signs beside it. Its causes one by one: DEF-51, "Rows 7 and 8" |
| 8 | Bits of the original's letters | 1 | 9 -> 10 -> 14 | - | **accepted as it is by the owner, 2026-12-26:** no more work on it. The third number as in row 7. Dots beside a box, and a whole row of letters that stands on the outline, go since 2026-12-26 (DEF-51). Left: single letters that touch the outline, tops of letters, logos, drawn sounds (DEF-51, "Rows 7 and 8") |
| 9 | A box in a bubble or on plain ground | 1 | 7 -> 3 -> 3 | 3 | four of them are a translator's notes "Sfx: glance" |
| 10 | A misread letter that changes the word | 10 | 0.4 of 100 texts | ~7 | half of them in the art; a rule by the dictionary would mend six texts of 7,148 and spoil one |
| 11 | A drawn sound translated, or a cry left | 1 | 3 -> 20 -> 13 | 13 | other teams letter other words; with the wider list of 2026-12-26 10 of the 20 stay as they are drawn, awaiting owner review. The rest stand in a shape taken for a bubble (GULP, TREMBLE, DOOM, Pour), are cut in two (Ex-cited, Wo-bble, Beam) or are in no list (KOOCHIE, fufufu) |
| 12 | A size over a tenth larger or smaller when a strip is translated again a few pixels on | 1 | 8 of 100 texts (50 screens at six places each) | - | was 25; mended 2026-12-26 (DEF-51), what is left is mostly boxes on art |
| - | Speech not found at all | 10 | none seen | - | one case would go near the top |
| 13 | A word broken though there is room | 1 | 1 -> 4 -> 5 | 5 | open |

### DEF-1 — The merge of Mihon `main` has not been checked on a device (2026-12-20)

- **What:** `e142e1e2d` ("Merge Mihon main (e43293701)") moved the fork onto
  Mihon's unreleased `main`: Navigation 3 instead of Voyager, Metro with a
  read-only Injekt, and a reader drawn through Compose. Every fork call-out in
  the reader and in the screens was re-ported by hand. Nobody has run the result
  on a phone yet.
- **What to check** (the full list is [`processes/verify.md`](../processes/verify.md)
  → section 3):
  - selection lands on the right bubble in paged **and** webtoon mode: the
    selector now sits in `android.R.id.content` and `ReaderTranslationController`
    moves the rect into the inset-padded viewer (`relativeTo`);
  - overlay boxes stay pinned through zoom and pan in both modes, and come back
    after leaving and re-entering a page;
  - the bottom panel and its editor with the keyboard up; dictation;
  - full-page translate (long-press on the translate button);
  - webtoon auto-detection on a fresh series;
  - tap zones (`ViewerNavigation` now works on a Compose `Rect`) and the e-ink
    long-strip flash option;
  - the fork's Navigation 3 screens: What's new, migrate-from-app and its restore
    preview, Settings → Translation and → Text recognition, both found through
    settings search;
  - the update check in About and in More, and the update itself;
  - an upgrade from a 1.0.x install keeps its downloads (`Mihon021Migration`).
- **Checked on the MI 9** (2026-12-25, debug build), right but for the defects named:
  - selection by hand, at home zoom and zoomed in; full-page translate; paged and long strip;
  - boxes through zoom and pan, after leaving the page and coming back, and when it was left before they were ready (DEF-45: a zoomed page couldn't
    be dragged by a bubble; DEF-20: a tap on one in a side zone turned the page; both mended since);
  - "Crop borders" (DEF-44, mended); a paged series shown as a long strip, three pages on one screen;
  - the panel, a word's variants, the editor above the keyboard, the panel gone on a page turn; original first, "+" on one block, ✕;
  - left to right, right to left and vertical: swipes, and tap zones in the first two; the page's own menu by a long press; the end of a chapter in a strip;
  - What's new, Migrate from another app (its first screen: this phone gives no access to files), Settings → Translation and → Text recognition,
    and both by the settings' search;
  - the e-ink flash, on recordings of the screen: one black moment of 0.12 s for every page turned, none while a long strip is scrolled over its
    seams, one for each seam with "Also flash in long strip" (an ordinary screen: how e-ink takes it is not seen);
  - webtoon auto-detection on four made-up series the app had never seen: eight tall pages open as a strip; ordinary ones, one tall among
    ordinary, and tall ones with a wide one stay paged; a mode chosen by hand afterwards stays;
  - the high quality renderer: pages show and turn, translation does not work (DEF-46).
- **Left:** dictation; the restore preview of a migration; the update check and the update, which only a release build has; an upgrade from
  1.0.x keeping its downloads.
- **Files a fix would touch:** whatever the check finds.
- **Status:** open.

### DEF-2 — `PageTranslationBinder` was undocumented (2026-12-20)

- **What:** the class both page holders delegate all translation work to was
  named in no `.agent` doc, so an agent reading the docs went looking for
  translation code inside `PagerPageHolder` / `WebtoonPageHolder`.
- **Status:** fixed (`f0b109b92`): it is described in
  [`mihon/feature/translate/CLAUDE.md`](../../app/src/main/java/mihon/feature/translate/CLAUDE.md).
  Delete this entry on the next pass.

### DEF-3 — The reader docs describe the reader as it was before the merge (2026-12-20)

- **What:** since `e142e1e2d` Mihon draws the reader through Compose and
  `app/src/main/res/layout/` no longer exists, but these lines still describe a
  View reader with `reader_activity.xml`, `viewer_container` and `compose_overlay`:
  - [`architecture.md`](./architecture.md) → "Reader (the part the fork extends)":
    "The reader is **Views, not Compose**", and its tree;
  - [`features/reader.md`](./features/reader.md) → "Entry point";
  - [`stack.md`](./stack.md) → the UI row ("everywhere **except the reader**");
  - [`decisions.md`](./decisions.md) → "The overlay is a sibling View, not a
    Compose layer" (its reason names `compose_overlay`).

  Neither reader doc mentions the WebGPU viewers (`ui/reader/viewer/webgpu/`,
  chosen by `basePreferences.highQualityRenderer`).
- **Evidence:** the merge commit's message ("The reader is drawn by Compose");
  `ls app/src/main/res/layout` fails; `ReadingMode.toViewer`.
- **Files a fix would touch:** the four above.
- **Status:** fixed (`9356b31fe`): the four describe the Compose
  reader, and `reader.md` lists the WebGPU viewers.

### DEF-4 — Docs say the translation preferences live in `ReaderPreferences` (2026-12-20)

- **What:** they moved to
  `app/src/main/java/mihon/feature/translate/TranslationPreferences.kt` (same keys).
  The fork's only lines left in `ReaderPreferences.kt` are the two tap-zone
  preferences. Still false:
  - [`fork-vs-upstream.md`](./fork-vs-upstream.md), the row
    `ui/reader/setting/ReaderPreferences.kt` → "translation preferences block";
  - [`features/translate.md`](./features/translate.md) → "Settings" and the
    `DEEPL` provider row (`ReaderPreferences.deeplApiKey`);
  - [`features/reader-settings.md`](./features/reader-settings.md), the
    paragraphs on where the translation preferences live;
  - [`processes/add-translation-provider.md`](../processes/add-translation-provider.md)
    → "Add a `Preference<String>` in `ReaderPreferences.kt`".
- **Evidence:** `git diff upstream/main HEAD -- app/src/main/java/eu/kanade/tachiyomi/ui/reader/setting/ReaderPreferences.kt`
  (11 lines, tap zones only); the KDoc of `TranslationPreferences`.
- **Status:** fixed (`9356b31fe`). `add-translation-provider.md` also
  named `SettingsReaderScreen.kt` for the provider list; it is
  `SettingsTranslationScreen.kt`.

### DEF-5 — "Fork-only code" misses the fork's files under `eu/kanade/` (2026-12-20)

- **What:** [`fork-vs-upstream.md`](./fork-vs-upstream.md) → "Fork-only code"
  names only `TranslationSettingsPage.kt` outside `mihon/feature/`. The fork also
  added, under `app/src/main/java/eu/kanade/presentation/`:
  `components/UpstreamDocsNotice.kt`, `more/AppUpdateCheck.kt`,
  `more/onboarding/TranslationStep.kt`,
  `more/settings/screen/ApiKeyGuideDialog.kt`,
  `more/settings/screen/EngineReportDialog.kt`,
  `more/settings/screen/SettingsRecognitionScreen.kt`,
  `more/settings/screen/SettingsTranslationScreen.kt`,
  `more/settings/screen/about/WhatsNewScreen.kt`,
  `reader/settings/ReaderBarActionsSetting.kt`.
- **Evidence:** `git diff --diff-filter=A --name-only upstream/main HEAD -- app/src/main/java/eu`.
- **Status:** fixed (`9356b31fe`).

### DEF-6 — Stale lines in the translation docs (2026-12-20)

- **What:**
  - [`features/translate.md`](./features/translate.md) says the second
    recognition pass was removed, then still describes it: the "Confidence"
    paragraph (`OcrText.MIN_PASS_AGREEMENT`), the `textQuality` paragraphs, and
    "the second recognition pass is skipped" under PaddleOCR. None of
    `MIN_PASS_AGREEMENT`, `agreementRatio` or `textQuality` exists in the code.
  - [`processes/triage-bug.md`](../processes/triage-bug.md) → "Isolate by layer"
    names `ReaderActivity.startTranslateSelection` and `ReaderActivity.onCreate`
    warm-up; both moved to `ReaderTranslationController` (`startSelection`,
    `start`).
  - [`deferred-work.md`](./deferred-work.md) → "Known rough edges": "the boxes
    themselves are not restored when re-entering a page". They are:
    `PageTranslator.cachedOverlay` / `PageTranslationBinder.restoreCached`.
  - `features/translate.md` → "Recognition engines" says `ocrEngine` defaults
    to `ON_DEVICE`; `TranslationPreferences.ocrEngine` defaults to
    `ON_DEVICE_PADDLE` (the same doc's engine table has it right).
  - Found while fixing the above: [`decisions.md`](./decisions.md) and
    `features/translate.md` described `enhanceForOcr` (grayscale + contrast) as
    still running on the ML Kit path; `fa9802724` deleted it and kept only the
    upscale. `triage-bug.md` said force-stop clears the translation cache (the
    disk layer survives it), that a webtoon selection over two images translates
    only one (`translateRegionAt` translates each), and that there are no
    automated tests, as did both `templates/`.
- **Evidence:** `grep -rn "MIN_PASS_AGREEMENT\|textQuality\|startTranslateSelection\|enhanceForOcr" app/src/main/java`
  finds nothing.
- **Status:** fixed (`9356b31fe`). The stale code comments are
  DEF-11.

### DEF-7 — [`stack.md`](./stack.md) says Kotlin 2.4 (2026-12-20)

- **What:** `gradle/libs.versions.toml` has `kotlin-gradle = "2.5.0"`. The same
  table also had Gradle 9.6 / AGP 9.3 (the wrapper is 9.9.4, AGP 9.5.3), compile
  SDK 37 (37.2), an OCR row naming ML Kit only, and a test list missing
  `RedactorTest` and `ExtensionReplacementTest`.
- **Status:** fixed (`9356b31fe`).

### DEF-8 — With the high-quality (WebGPU) renderer, the translate buttons do nothing (2026-12-20)

- **What:** Settings → Advanced → the high-quality renderer
  (`basePreferences.highQualityRenderer`) makes `ReadingMode.toViewer` return
  `WebGpuViewer` / `WebGpuViewerContinuous`. The reader still shows the translate
  and manual-translate buttons (`hasViewer` is true), but
  `ReaderTranslationController.translate` and `translateFullPage` only handle
  `PagerViewer` and `WebtoonViewer`: any other viewer falls into `else -> {}`.
  The selector opens, the user drags, nothing happens.
- **Evidence:** reading the code, not seen on a device.
- **Note:** another session is writing a spec for translation in the WebGPU
  viewer; check «In progress» and `.agent/specs/` before starting on this.
- **Status:** fixed in code 2026-12-20 (Part 1 of
  `.agent/specs/webgpu-translation.md`: selection and long-press work in all
  three WebGPU modes, results in the panel only). Tried on the MI 9 on
  2026-12-25, paged: nothing comes, see DEF-46. **Not checked on another
  device:** the per-mode list in the spec's "Acceptance criteria — Part 1".
  Close this once that list passes.

### DEF-9 — The WebGPU long strip may still flash on e-ink (2026-12-20)

- **What:** `shouldFlashOnPageChange` (`mihon/feature/reader/LongStripFlash.kt`)
  skips the flash only for `viewer !is WebtoonViewer`. `WebGpuViewerContinuous`
  extends `WebGpuViewer`, not `WebtoonViewer`, so a long strip under the
  high-quality renderer flashes at every image seam, the very thing the option
  exists to prevent.
- **Evidence:** reading the code, not seen on a device.
- **Files a fix would touch:** `mihon/feature/reader/LongStripFlash.kt`.
- **Status:** fixed in code 2026-12-20: `shouldFlashOnPageChange` now treats a
  `WebGpuViewer` with `isContinuous` (webtoon and continuous vertical under the
  high-quality renderer) as a long strip. The path was confirmed in code:
  `WebGpuViewerContinuous.select` → `ReaderActivity.onPageSelected` →
  `ReaderViewModel` `Event.PageChanged` → the flash check. Checked on the MI 9
  on 2026-12-25 on recordings of the screen: no flash over the seams of the
  WebGPU strip, one for each with "Also flash in long strip" on. **Awaiting
  owner review;** not seen on an e-ink device.

### DEF-10 — `fork-vs-upstream.md` says the `ic_mihon` drawables were kept (2026-12-20)

- **What:** the upstream-files table has a row for `res/drawable/ic_mihon.xml`
  and `ic_mihon_splash.xml`, saying "the `ic_mihon` file names are kept". They
  are gone: the fork's mark is `ic_mangalens.xml` / `ic_mangalens_splash.xml`,
  and the code references `R.drawable.ic_mangalens` (`BackupNotifier.kt`).
- **Evidence:** `ls app/src/main/res/drawable/ic_mihon*` finds nothing;
  `upstream/main` still has `ic_mihon.xml`.
- **Files a fix would touch:** [`fork-vs-upstream.md`](./fork-vs-upstream.md).
- **Status:** fixed (`9356b31fe`).

### DEF-11 — Code comments in the translation package describe removed designs (2026-12-20)

- **What:** comments an agent reads before the docs, all in
  `app/src/main/java/mihon/feature/translate/`:
  - `PageTranslator`'s class KDoc: "the page auto-translate pipeline: decode
    (downsampled) bitmap" (the feature is manual, region-based, full resolution);
  - in `PageTranslator`: the comment before the upscale ("enlarging and
    hardening the contrast"), the `recognizeWithPaddle` KDoc ("contrast-boosted
    bitmap", "the grayscale-and-contrast pass"), the `retryBlockWithCloud` KDoc
    ("the contrast/upscale treatment"), and the comment above `checkWord` about
    skipping "refinement" (the second pass is gone);
  - `TextTranslator`'s class KDoc: "Lingva instances first, MyMemory as
    fallback" (Auto starts with Google; DeepL exists);
  - `OcrEngine`'s KDoc in `TranslationModels.kt`: "[ON_DEVICE] is … the
    default everywhere" (the default is `ON_DEVICE_PADDLE`).
- **Evidence:** `fa9802724` removed the contrast pass and the second pass;
  `TranslationPreferences.ocrEngine`; `TextTranslator.translate`.
- **Files a fix would touch:** `PageTranslator.kt`, `TextTranslator.kt`,
  `TranslationModels.kt`. Comments only, but `.kt` files: run the gate
  ([`verify.md`](../processes/verify.md)).
- **Status:** fixed (`77c27e662`). The same pass corrected one
  claim the doc fix had made: in the automatic pass the cloud engines do get
  the enlarged region; only a cloud re-read of one block is sent unenlarged.

### DEF-12 — `pref_translate_original_first_summary` is defined twice (2026-12-20)

- **What:** `i18n/src/commonMain/moko-resources/base/strings_mangalens.xml`
  has two `<string name="pref_translate_original_first_summary">` entries with
  different text ("Recognized blocks appear untranslated; tap + on one…" and
  "Selections show recognized text untranslated; tap a block's +…"). Which one
  the settings screen shows depends on how moko-resources merges duplicates.
- **Evidence:** `grep -n pref_translate_original_first_summary
  i18n/src/commonMain/moko-resources/base/strings_mangalens.xml` gives lines 129
  and 130. Found in passing by the WebGPU translation work; not checked which
  text the app shows.
- **Files a fix would touch:** `strings_mangalens.xml` (keep one entry).
- **Fix:** kept the shorter, accurate "Recognized blocks appear untranslated;
  tap + on one to translate it" (word lookup is not specific to this mode).
  The generated resources showed the build had been using the other, the last
  one.
- **Status:** fixed (2026-12-21). Settings → Translation on the dev app shows
  the kept text under "Show original text first".

### DEF-13 — Webtoon auto-detection switches manga with wide pages to webtoon (2026-12-20)

- **What:** reported by the owner: manga whose pages are plainly wide end up
  in webtoon mode, like manhwa. `ReaderViewModel.maybeAutoDetectWebtoon`
  (`42aacbc4b`) switches the series to WEBTOON for good on **one** tall page
  (height ≥ 2.5 × width) at index 1–5, or on the only page of a one-page
  chapter, and runs again each time the reader opens while the series mode is
  DEFAULT. One long credits page, recruitment banner or illustration in any
  chapter flips the whole series; over many chapters that is near certain.
- **Evidence:** the function's `conclusive = isTall && (page.index > 0 ||
  singlePageChapter)` and the first `compareAndSet` winning; it never looks at
  the other pages.
- **Files a fix would touch:** `ReaderViewModel.kt` (the function), a fork
  file for the decision.
- **Status:** fixed (commit "Webtoon auto-detection votes on several pages
  and logs why"), checked on the dev app 2026-12-20: two manga stayed paged
  across three chapters each (one vetoed by real 1680×1200 spreads), a webtoon
  switched with the toast. Series already switched by mistake can't be told
  apart from a manual choice, so they are not migrated: the owner resets them
  by hand. Delete this entry on the next pass.

Evidence for DEF-14…16: the owner's whole-screen translation of *The World God
Only Knows* Vol.1 Ch.1 page 25 (830×1300 PNG, English → Ukrainian, PaddleOCR,
Auto provider) on the dev app, 2026-12-20 21:59. The dev log
`mangalens-2026-12-20.log`, lines 474–587, has the region read and every
translation. The page came from the app's `cache/chapter_cache/images`.

### DEF-14 — Translations break words mid-word in narrow bubbles (2026-12-20)

- **What:** `TranslationOverlayView.drawBlock` picks the largest text size whose
  layout fits the box's **height**. A word wider than the box is then split by
  `StaticLayout` at any letter: "назива / ється", "елегантн / о", "обережн /
  і!!". A box grows only when the height overflows at the minimum size. English
  bubbles in a scanlation are narrow, and Ukrainian words are longer.
- **Evidence:** three of the page's eleven boxes, in the owner's screenshots.
- **Files a fix would touch:** `TranslationOverlayView.kt` (`drawBlock`,
  `buildLayout`).
- **Status:** fixed (commit "Keep words whole in translation boxes, and drop
  junk and one-word echoes"), checked on the dev app 2026-12-21 on page 25 with
  a whole-screen long-press in paged mode and in long strip: no word is cut
  ("обережні!!", "елегантно...", "називається?" whole on their lines). Not
  checked: a word wider than the screen, Thai or Japanese target text on a
  device (the unit test covers ideographs only).
- **Superseded approach** (2026-12-21): the owner's rule "a box covers only its
  text" replaces the widening. Words still stay whole, now by shrinking the
  text until the widest fits the box (down to a 1sp floor). Awaiting owner
  review (`decisions.md`, "A box covers only its text").
- **Since 2026-12-22** the overlay breaks its own lines (`TextFitter`): a word is
  never cut without a hyphen, and with one only between syllables, in small text,
  for a clear gain. On the set's 23 pages on the MI 9: no word cut, 29 of 171
  blocks with a hyphen. Fixed, awaiting owner review.

### DEF-15 — Separate bubbles merge into one box, and a split word loses its end (2026-12-20)

- **What:** the page's last panel has four texts: the narration "IT'S BEST NOT
  TO GET INVOLVED.", the bubbles "I SHOULD GO BUY A GAME." and "NOW THEN, TODAY
  IS THURSDAY.", and the narration "A MAN OF WISDOM AVOIDS DANGER- / OUS 3D /
  GIRLS.". They came out as one block covering the panel, "…MAN/OF A WISDOM
  AVOIDS DANGER", and a separate "GIRLS.". "OUS 3D" was lost, so the sentence
  became "avoids danger" plus "girls".
- **Evidence:** the region read in the log; the original page next to the
  overlay. Since 2026-12-21 the page is a fixture,
  `app/src/test/resources/translation-fixtures/wgok-c1-p25-narration-columns.json`,
  and the regression set marks every block this defect breaks with
  `knownFailure: "DEF-15"` (`specs/translation-regression-set.md`).
- **Where it goes wrong** (2026-12-21, the fixtures and the debug view):
  - **"OUS 3D" is never recognized.** ML Kit returns no line between "DANGER"
    (line 43) and "GIRLS." (line 44): not for the whole page (read at 1.5×),
    and not for a selection of just that narration column (3×). The dedupe
    keeps all 45 lines and no merge or filter touches it, so no grouping fix
    can bring it back. It needs a second detection pass over the gap or
    another detector (both in the queue's DEF-15 item). The tight selection
    also showed ML Kit joining a bubble's "TODAY IS" and the narration's "A"
    into one line.
  - **The four texts join through block boxes, not lines.** `shouldMerge`
    compares two blocks' union boxes and sizes its tolerance by the smaller
    box's height. Once "I SHOULD / GO BUY A" was one block, its box was 28 px
    tall, so the narration column joined it across a 38 px gap (allowed: 1.5 ×
    28 = 42; the 12 px lines alone allow 18). The blob then took "NOW THEN, /
    TODAY IS" (25 px gap) and "MAN OF" (24 px), so the second narration too.
    Page 6 shows the same through vertical side text: two boxes ~22 × 700 px
    stretch the left column's box over most of the page, every line beside it
    then passes the vertical test, and 57 of 60 lines become one block.
  - **"MAN/OF A WISDOM":** a block's lines are ordered by joining whole blocks
    top-first. "MAN OF" joined the blob (top 968) before "A" (top 993), so "A"
    came after it. The cover spread (page 2) has the same: "HIS" after "URAGI,
    HIS".
  - **"INVOLVED." read as "WOLVED.":** ML Kit's box starts at the "V". It
    leaves out "IN", two whole letters drawn over the screentone, not a sliver
    of the slant. PaddleOCR's crop margin (0.55 of the line height, about one
    letter) reaches only into the "N". The crop is kept locally, never in git.
  - **Split words:** the dictionary repair rewrites the halves before anything
    rejoins them (DEF-19), so a rejoin has to come before the repair.
- **How far it reaches:** the regression set's baseline (23 pages) groups 113
  of 191 expected blocks; all 78 failures are this defect. Clean pages pass
  whole (*World God* page 23, *Kaze* Ch.6 pages 1 and 11, six of seven
  long-strip screens). The worst is a story spread (*Kaze* Ch.6 page 10):
  floating narration, a thought bubble and the caption across the seam chain
  into one block of all 54 lines. A webtoon has it too: two narration boxes
  166 px apart join because each box is ~190 px tall (`hero-c1-p18-strip-g`).
- **Page 6 after DEF-18** (2026-12-21): the vertical blurb is now read right,
  and its translation sits inside this defect's one block, in the middle of the
  PR NOTE text, with "8S|" and "кольорі62сторінки" beside it (DEF-18). Splitting
  the block is what makes DEF-18's fix visible; check those two artifacts then.
- **First step: grouping by speech bubble** (2026-12-21,
  `specs/speech-bubbles.md`):
  - `BubbleDetector` finds the bubble around each line. Lines in one bubble are
    one block; other lines join line to line, never through a grown box.
    `shouldMerge` is gone. A block's lines are put in reading order by row.
    Whether that settles "MAN/OF A WISDOM" is not shown yet: that block is
    split by the false positive below.
  - In a bubble the overlay paints the bubble white and fits the text in its
    largest inner rectangle; other boxes are opaque with a fifth-of-a-line
    margin.
  - **Grouping:** 113 → 173 of 191 blocks (59% → 90%); text 66% → 92%.
    Page 6: 2 → 17 of 17; Kaze page 10: 0 → 12 of 12.
  - **Translation (chrF++, Google, `translations.json` refreshed):** the page
    mean is 46.2 → 45.9. A page's score is blind to grouping: it compares the
    page's text as a whole. Page 9 dropped 60.1 → 51.7 because the junk line
    "LOADDAVY" now gets its own block and a translation. Per exactly grouped
    block: 42.2 over 113 blocks → 46.1 over 173.
  - **Detector against the hand marks** (since 2026-12-22, detector version 3,
    with the second search and split shapes): 111 of the 112 blocks in a bubble
    are in a shape and grouped right; 102 before. Left: *Kaze* p01 #3, a
    see-through bubble over art, whose ring is dark. Painting it would hide the
    drawing, so it stays a box. On 85 bubble blocks of other titles that the fill
    alone misses it finds 74.
    - Nine blocks marked as outside bubbles are in a shape too: caption boxes,
      plates, a message window. As it should be.
    - The white of the "Z" sound effect on *World God* p25, once taken for a
      bubble, stays rejected.
  - **Grouped right:** 186 of 191 blocks (173 before). The other five, marked
    `knownFailure: "DEF-15"`, are text on art or over colour, outside bubbles:
    Kaze p01 #2 and #4 (title, credits), *World God* p09 #2, #3 (slanted
    spread) and p34 #15 (a sound effect). Since 2026-12-22 a line that
    starts with "SFX:" goes on with no line above it (`OcrLayout.startsNote`):
    p29's page title and the note under it were one block.
  - **On the phone** (debug build, before/after screenshots of p25 paged,
    zoomed and long strip, p6, Kaze p8, a Hero strip): bubbles keep their
    outline and no English shows through.
    - Narrow bubbles got small text, and page 6's side columns tiny text.
      **Since 2026-12-22** text is laid out to the bubble row by row and side
      columns are turned (`decisions.md`): larger text in most bubbles of the
      four pages shot, the columns readable. A long word still sets the size in
      a narrow bubble ("хлопець,": soft hyphens are the queue's item).
    - Page 25's narration, one block without the false "Z" bubble, covered the
      bubble beside it. Bubbles are drawn over boxes now and the box's text
      keeps clear.
    - **Text sizes on the MI 9** (2026-12-22, the set's 23 pages, before →
      after the new layout): the translation's capitals against the original's,
      median 0.65 → 0.86; under 0.6 in 73 of 167 → 24 of 171 blocks; none cut,
      covered or outside its place. Most of the 24 are boxes outside bubbles,
      which may not grow. Awaiting owner review.
  - **Not done here:** rejoining split words (DEF-19), the second detector.
  - **Reading** (2026-12-22, `decisions.md`, "English lines: three readers"):
    "INVOLVED." now reads whole, and on the MI 9 so does "A MAN OF WISDOM AVOIDS
    DANGEROUS 3D GIRLS.": its ML Kit finds "OUS 3D", which the earlier phone's
    never did. Rows ML Kit skips or finds a scrap of are read too (`RowSearch`):
    "TION!!" on page 20, "OUS 3D" in the fixture, both small captions on page 2.
    Still unread: "WHAT THE" (outlined letters over the hair).
- **Status:** partly addressed (the bubble grouping), awaiting owner review.
  Open: the parts listed under "Not done here".

### DEF-18 — PaddleOCR replaces ML Kit's reading of a vertical line with a digit (2026-12-21)

- **What:** page 6 of *The World God Only Knows* Ch.1 has side text written
  top to bottom ("A NOTICE FOR THOSE WHO ARE TROUBLED BY LOVE… A BRAND NEW
  SERIES."). ML Kit reads both columns right; PaddleOCR, handed the 22 × 700 px
  crop, answers "1" and "5", and its answer replaces ML Kit's. On the colour
  spread (page 9) it gave no answer for five slanted lines, so those kept ML
  Kit's reading.
- **Evidence:** fixture `wgok-c1-p06-vertical-side-text.json`, lines 12 and 13
  (`mlKit` against `paddle`).
- **Files a fix would touch:** `PageTranslator.recognizeWithPaddle` (keep ML
  Kit's reading for a box much taller than wide, or when PaddleOCR's answer is
  far shorter than ML Kit's).
- **Superseded** (2026-12-22): columns are laid flat along ML Kit's corner points
  before they are read, so PaddleOCR reads them whole.
- **Fix:** `OcrText.prefersPaddleReading`, called by `recognizeWithPaddle` and
  by the replay (`TraceLine.text`): ML Kit's reading stays for a box at least
  3× taller than wide, or when PaddleOCR's answer has under half of ML Kit's
  characters. Thresholds from the set: `decisions.md`.
- **Score:** page 6's text score went from 18% to 17%, accepted as an artifact
  of the measure. Lines 12 and 13 now read right, but they sit inside DEF-15's
  57-line block, and the text score compares each expected block with the
  whole block that holds its lines: a longer block scores lower for every text
  it swallowed. DEF-15's regrouping settles it.
- **Status:** fixed (2026-12-21). Dev app, page 6 in paged mode: the log shows
  `Kept ML Kit's reading 'A NOTICE FOR THOSE WHO ARE TROUBLED BY LOVE…' over
  PaddleOCR's '1'` and the same for "WITH THE COVER…" over '5'; the text is now
  translated, inside DEF-15's one block.
- **For a reader, page 6 is not better yet** (the coordinator's review,
  2026-12-21): the blurb's translation now lands in the middle of the PR NOTE
  text inside DEF-15's one block ("…для тих, кого турбує любов до нових серій.
  8S| … кольорі62сторінки!! Кандзі для кооперативної особи"). The fix shows
  only once DEF-15 splits that block. "8S|" (a junk line read beside the blurb)
  and "кольорі62сторінки" (the "62 PAGES" line run together with its
  neighbours) are new artifacts to look at then. Awaiting owner review.

### DEF-19 — The dictionary repair turns sound effects, names and word halves into other words (2026-12-21)

- **What:** `repairLetterConfusions` "corrects" text it doesn't know into a word
  it does: the sound effect "DORO, DORO, DORO" became "DORA, DORA, DORA" (page
  29), "KAMI-SAMA" became "K-KAMI- … SOMA" (page 41), the narration "I AM"
  became "EAM" (page 19, then dropped as an untranslated word), and the halves
  of "RELA- / TION- / SHIP" became "RELAY- STION- SHIP" (page 41).
- **Evidence:** the `repaired` field of those blocks in the fixtures
  `wgok-c1-p29-narrow-bubbles`, `wgok-c1-p41-many-hyphens`,
  `wgok-c1-p19-small-and-outlined`. The regression set's text score shows it.
- **Cause of "EAM":** both recognizers read "I AM" as one token "IAM" (the
  narrow pronoun close to the next word). Not a word, so the repair tried its
  lookalikes; I/E is one (from "HUNTENG"), and the 370k-word list holds the
  archaic "EAM", the only candidate. "SAMA" and "TERS" were the halves after a
  hyphen ("K-KAMI- SAMA", "ENCOUN- TERS"), not a token with a hyphen inside,
  which was already left alone.
- **Fix:** `OcrText.repairLetterConfusions` leaves alone a token ending in a
  hyphen and the one after it, a token with a hyphen inside, and a token
  repeated in the block; "IAM" becomes "I AM" (the split happens only before
  a closed list of words, `decisions.md`). Cases in `OcrTextTest`.
- **Not fixed by this** (out of the agreed rules, seen in the set): "KAKE" →
  "KAKI" (PaddleOCR dropped the hyphen of "KAKE- / RU"), "YOO" → "YAO", "YUR" →
  "YURT", "CRET" → "CRIT" (*Kaze* Ch.6 pages 8 and 10, *World God* page 2):
  misreadings repaired into other words. They need a decision on how far the
  repair should go on 3–4 letter tokens.
- **Status:** fixed (2026-12-21, JVM tests and the regression set: text on
  pages 19, 29 and 41 up, the halves on pages 8, 14 and 41 kept).

### DEF-20 — A tap on a translated block also turns the page (2026-12-22)

- **What:** in paged mode a tap on a bubble or box in a side tap zone turns the
  page, so the block can't be selected there; in the middle it selects the
  block and opens the reader menu too. Long strip not checked.
- **Evidence:** the MI 9, *World God* page 6, tap zones at Default: a tap on
  "Вааа, але без цього…" and on a side column went to the next page. With tap
  zones Disabled the same tap selects.
- **Where it goes wrong:** `Pager.dispatchTouchEvent` (upstream) hands every
  event to its gesture detector, also one the overlay consumed.
- **Mended** (2026-12-25, the owner's yes): the overlay keeps when the tap it took went down, and `PagerViewer`'s tap listener asks
  it. See `decisions.md`, "The overlay declines touches it does not use". A long strip never had it: its list's detector
  does not see a touch a block took.
- **Seen on the MI 9:** right to left, left to right, vertical and long strip; blocks in both side zones and the middle, a word,
  the ✕ and the pencil. Beside the blocks everything as before.
- **Status:** fixed, awaiting owner review.

### DEF-23 — A finished translation sometimes does not show until a touch (2026-12-22)

- **What:** the translation is done, but the page stays as it was until the reader
  is touched. `ReaderPageImageView.setTranslation` adds the overlay view to a page
  already on screen; the layout pass this asks for is now and then lost, probably
  in the Compose holder the reader has sat in since the Mihon `main` merge (not
  traced further). The view stays 0×0 and draws nothing.
- **Evidence:** the MI 9, paged, 2 of about 14 translations of one page, each time
  the first on that page; `dumpsys activity top` shows `TranslationOverlayView`
  at `0,0-0,0` in its holder. The build from before the new layout did not do it
  in 11 tries; the call that adds the view is the same in both.
- **Fix:** given a translation, the view takes its parent's size itself
  (`TranslationOverlayView.fillParent`).
- **Status:** fixed, awaiting owner review.

### DEF-22 — A word of the drawing gets a translation box (2026-12-22)

- **What:** `MissedInk` reads lettering that belongs to the drawing. On *World
  God* page 9 the charms' "LOAD / SAVE" became "OAD DAY" and a box "Поганий
  день"; on the cover (page 2) "WHAT", "OF TI", "THE" and "FA" of a tiny blurb.
- **Evidence:** the MI 9 (page 9) and the regression set (page 2).
- **Where:** a new row was taken at 85% confidence with no unknown word, and
  short words are easily known.
- **Fix** (2026-12-22): a block outside bubbles is dropped when no two of the
  three readers agree on any of its lines and neither model is 80% sure
  (`ReadLine.isDoubtful`, `OcrLayout.layOut`). The words on page 2 were no noise
  but scraps of two captions, which are read whole now (`RowSearch`). Seen on the
  MI 9: no "Поганий день", both captions translated.
- **Status:** fixed, awaiting owner review.

### DEF-24 — A row found beside a bubble can cost the bubble its shape (2026-12-22)

- **What:** `RowSearch` gives a new row the width of the lines round it, though its
  letters may fill half of that. On a page of another title such a row, a side
  remark across the bubble's outline, reached 45 px past its letters. The bubble
  search erases the ink in a line's box, took a piece of the outline with it, and
  the bubble's text got a box, joined with the remark.
- **Evidence:** the MI 9, before and after `702f2913c`, and the page's trace
  replayed on the PC.
- **Fix** (2026-12-22): the second finder knows where the row's letters end and how
  it leans, so the row is read and boxed by its region (`RowSearch`). Seen on the
  MI 9: the bubble has its shape again, and the remark is one block of its own.
  Where the finder has no region of a row, the old width still holds.
- **Status:** fixed, awaiting owner review.

### DEF-26 — One half of a split double page shows the other's translation (2026-12-22)

- **What:** with "Split wide pages" on, both halves had one key in the overlay cache
  (`InsertPage` takes its parent's index): the second half translated also drew the
  first one's boxes, in the first one's places.
- **Evidence:** *World God* page 2 split, on the MI 9.
- **Fix** (2026-12-22): the key ends with the half (`PageTranslationBinder.pageKey`).
- **Status:** fixed, awaiting owner review.

### DEF-25 — A word stays in its bubble when it touches the outline (2026-12-22)

- **What:** letters that touch a bubble's outline on both sides are one with it, so
  the bubble's shape goes round them and they are not painted out. *World God*
  page 41 showed "RELA-" with its translation below it.
- **Evidence:** the page on the MI 9; the only such line of 1,036 shapes on 202 pages.
- **Fix** (2026-12-22): `BubbleDetector.takeIn` puts such letters into the shape.
- **Status:** fixed, awaiting owner review.

### DEF-21 — Sentence case takes the capital off names (2026-12-22)

- **What:** `OcrText.normalizeForTranslation` lowers every word but a
  sentence's first: "MY NAME IS ELSEA DE LUTE IRMA" is sent as "…elsea de lute
  irma", and Google returns "elsesa de lute irma" in Latin letters; "WHO THE
  HELL IS HAIJI" gives "хайдзі".
- **Evidence:** *World God* page 25, *Kaze* Ch.6 page 8, on the MI 9.
- **Fix** (2026-12-22): `EnglishText` gives likely names their capitals and keeps the
  hyphen before "-san" and in "W-what" (`decisions.md`, "Names get their capitals
  back"). The set's score: 48.8 → 50.0.
- **Status:** fixed, awaiting owner review.

### DEF-27 — A translated block is not drawn (2026-12-23)

- **What:** the overlay left out every block with less than 8 dp of room, meant for
  specks. A single low line has less: on *Mieruko-chan* p8 "ARE ALWAYS" and "GONE
  WHEN" were translated and never shown; also one block each on *Inkya Joshi* p6 and
  *Kagurabachi* p1.
- **Fix** (2026-12-23): no such limit; a block without room of its own is written
  under the ones that cover it, and logged (`BlockWriter.write`).
- **Status:** fixed, awaiting owner review.

### DEF-28 — A translation covers a drawing in its bubble (2026-12-23)

- **What:** in a see-through bubble the text went across the whole of it, larger than
  the original: half an eye on *Mieruko-chan* p8, a small figure on *Inkya Joshi* p7.
- **Fix** (2026-12-23): over a drawing only where the original's letters were
  (`decisions.md`, "Drawings in a bubble stay"); on plain ground the text keeps off
  thin drawn lines too.
- **Status:** fixed, awaiting owner review.

### DEF-29 — Separate texts are read as one (2026-12-23)

- **What:** *Kagurabachi* p1: three columns of light text on dark were read across,
  line by line. *Kagurabachi* p9 and *Put Your Hands* p5: two utterances joined. And
  the reverse, *Mieruko-chan* p8: one caption cut into four blocks.
- **Cause:** ML Kit runs one line across texts 9 to 14 pixels apart, and its boxes of
  one lettering differ in height by up to 1.7 times.
- **Fix** (2026-12-23): such a line is cut by the axes of the lines round it, and rows
  evenly spaced are joined (`decisions.md`, "One bubble, one block" and the reading
  rules).
- **Status:** fixed, awaiting owner review.

### DEF-30 — A white box on dark or coloured ground (2026-12-23)

- **What:** light lettering on a dark ground that is not plain gets a white box with
  black text. 7 of 12 titles, about 20 blocks.
- **Fix** (2026-12-23): such a box has the ground's colour and white text
  (`BoxGround`; `decisions.md`, "A dark box where the lettering is light on dark").
- **Status:** fixed, awaiting owner review; not yet looked at on the phone. Dark
  lettering on a coloured ground keeps its white box.

### DEF-31 — Slips in reading single words (2026-12-23)

- **What:** "..." is read as ".." (8 of 12 titles, 18 blocks); a block's first "I" or
  "THE" is not read (3 titles, 4 blocks: *Baker* p3 and p5, *Mieruko-chan* p8, *Put Your
  Hands* p3); look-alike letters make capitals of "So" and "If" (3 titles, 5 blocks:
  *Witch* p2 and p7, *Baker* p3); a dash alone on a line (*Put Your Hands* p3,
  *Inkya Joshi* p2).
- **Fix** (2026-12-23): rules for the dots, for "SO", "IF" and four like them, and for
  the dash, which now ends the line before (`LineBreaks`). The first "I" has no safe
  rule: `deferred-work.md`.
- **Status:** fixed but for the first "I", awaiting owner review. DEF-37 brought it back in
  six blocks on other pages, not in these four.

### DEF-32 — Bits of letters stay, and paint runs out of a bubble (2026-12-23)

- **What:** bits of the original's letters beside the translation (6 of 12 titles, 8
  blocks); on *SPY x FAMILY* p1 the paint of a see-through box ran out of it, over the
  drawing.
- **The leaked paint:** the second search took the whole panel for the bubble, not the
  see-through caption in it, whose ground is 22 grey levels lighter.
- **Fix for the paint** (2026-12-23): `BubbleSearch` rejects a shape of two grounds
  (`decisions.md`, "A second search closes the gaps").
- **The bits, found so far:** the joint of two bubbles (*Kagurabachi* p9) is right since
  DEF-29. Left are dots at a line's end outside its box (*Kagurabachi* p1, *SPY x FAMILY*
  p5) and first letters that reach past the box (*Inkya Joshi* p2, "NEW").
- **Fix for the bits** (2026-12-23): `CutLetters` and `PlainGrounds.dotsAtEnds`
  (`decisions.md`, "No bits of letters beside a translation"). Dots on a tone or a
  drawing stay.
- **Files a fix would touch:** `PlainGround.kt`, `BubbleDetector.kt`, `BubbleSearch.kt`.
- **Status:** fixed, awaiting owner review.

### DEF-33 — Slow large pages, and very small text (2026-12-23)

- **What:** pages of 9 s and more (*Put Your Hands* p3 and p5, up to 3688x2623; *Baker*
  p1; *Inkya Joshi* p5, once 17 s). Text under 7 sp in 35 blocks of 5 titles.
- **Fix for the time** (2026-12-23): the search for missed ink went over every speck of
  the page's tones again for each word it took in, and the blocks' grounds were
  looked at one after another. On the MI 9, a debug build: *Put Your Hands* p5 10.7 to
  12.6 s before, 7.2 to 9.3 after; p3 9.8 and 6.7. The 17 s were a scrap that Google
  handed back, which went on to Lingva and MyMemory: `decisions.md`, "An echo walks the
  Auto chain".
- **What takes the time still,** on p5: reading 3.4 s, bubbles 1.1, grounds 1.5.
- **The small text is left as it is:** on the 55 pages of 12 titles 41 blocks are under
  0.62 of the original's size, and their box or bubble holds no more: Ukrainian is
  longer, and a box does not grow (the owner's rule). The place of the original's own
  lines would give clearly more in four: "Get her out of here!" on *Put Your Hands* p5
  (4.3 to 6.1 sp), a caption and a leaning line on *Inkya Joshi* p6 (7.3 to 9.6, 4.6 to
  6.7) and a banner that is large anyway. Too few for a rule.
- **Status:** the time: fixed, awaiting owner review. The small text: nothing to fix
  without a larger box, which is the owner's call.

### DEF-43 — Sounds in some small bubbles are not translated (2026-12-24)

- **What:** the bubble searches don't find a bubble hardly larger than its letters, and since
  sounds outside bubbles stay on the drawing, the sound in it stays too. 16 on 847 pages;
  `SoundFrame` knows 8 of them.
- **Left:** "WHEEZE!" four times on *wja09* p16 (letters over the outline), "GYA!" on *uja09* p4 (a
  black burst), "THUD" on *zinkya* p24, "VSH" and "KRAK" on *zspy* p42.
- **What would do:** the bubble search itself finding such shapes, `BubbleSearch`.
- **Status:** open.

### DEF-42 — A small lean mixes rows up, and a letter is read twice (2026-12-24)

- **What:** on 100 unseen pages of 25 titles 8 to 10 of 739 texts were wrong. Three kinds had a
  cheap cure: "a with 100 straw- chocolate Berries" of a text that leans 4 degrees, "I THOUGHT I I
  WAS BETTER NOW", and ". BY THE WAY" for "... BY THE WAY".
- **Fix** (2026-12-24): `decisions.md`, the second finder ("A smaller lean", "A letter read twice
  goes") and the reading rules ("Slips the letters give away").
- **Checked:** 847 pages on the PC, six texts change and all for the better; one has the small lean
  and one the doubled letter, so both rules rest on one page each. On the MI 9 the dessert and
  "... BY THE WAY" read right; "I THOUGHT I WAS BETTER NOW" did before too, ML Kit has no
  second "I" there. No times: the small lean is tried on one page of 847.
- **Status:** fixed, awaiting owner review.

### DEF-41 — Leaning texts and rows close together are mixed up (2026-12-23)

- **What:** on 100 unseen pages of 25 titles about 31 texts were wrong, nearly all by ML Kit's
  boxes: where a text leans or its rows stand close, they lie over each other. "And let us
  too!" for "And let us write in yours too!", "BE PO WITH TAR MASSES", "change That's jobs.right".
- **Fix** (2026-12-23): `decisions.md`, the second finder ("A leaning text of several rows" and
  "Where lines and regions do not go one to one") and the reading rules ("Rows read more go
  through `TextSlips` too").
- **On the MI 9** (2026-12-24, `c8d4ec1f5` against this, by turns, in seconds): *cja14* p3, *cja00* p8,
  *cja01* p10 and *zwitch* p7 read what the PC does. Ordinary pages take as long as before: inkya 4.85
  and 4.73, kagura 2.31 and 2.28, spy 1.74 and 1.86. Handwriting pays: *cja14* p3 6.5 and 8.6, 1.6 of
  it the leaning step; *cja00* p3 9.3 and 9.6. That is over the 0.5 s the owner allows a hard page
  since; part of making pages faster.
- **Left:** a row that runs into the bubble beside it, words no finder has, lettering that
  runs up the page, and uncial letters, where a d is an s to both recognizers.
- **Status:** fixed, awaiting owner review.

### DEF-40 — A letter stays in its bubble, a bubble is found twice, and huge pages are slow (2026-12-23)

- **What:** an "F" grown together with the outline stood before the translation (*wja00* p8);
  "fine!" was lost, its bubble found a second time for it alone (*wja09* p16); and a page of
  4320x6102 took 14.6 s on the MI 9. It did not run out of memory there, as it did in a test
  that read it in one piece with 512 MB.
- **Fix** (2026-12-23): `decisions.md`, the bubbles ("A letter that touches the outline" and on)
  and the reading ("A page over 3000 px tall is read at half its size").
- **Left:** letters that touch halftone or a drawing instead of a clean outline.
- **Status:** fixed, awaiting owner review.

### DEF-39 — "MISS AMI" is read "MISS AM I", and rows read right are thrown away (2026-12-23)

- **What:** our own rule for "ASI" took names apart. On 178 more unseen pages of 47 titles rows
  were read right by both recognizers and then dropped ("IS", "pitch", "Miinya"), two texts were
  one ("IS ACTU- | SOMEONE"), and a line that touches its bubble on both sides was a block of
  its own.
- **Fix** (2026-12-23): `decisions.md`, the second finder ("A row both recognizers read alike" and
  on), the grouping ("A line without a bubble between two of one") and the reading rules
  ("\"AMI\" is a name" and on).
- **Left:** "THE TIME LIMIT IS | 5 MINUTES" on a halftone, which no finder has; "one" read as
  "lone" beside an outline; words drawn cut in two.
- **Status:** fixed, awaiting owner review.

### DEF-38 — A page is now and then drawn without its bubbles (2026-12-23)

- **What:** `BubbleSearch` fails with a `ConcurrentModificationException`, so the page gets
  boxes instead of text in its bubbles (`PageTranslator.findBubbles` catches it and logs
  "Bubbles: detection failed"). A matter of timing: the next try mostly works.
- **Cause:** up to eight lines are searched at once since `c3111a6a5`. `learn` adds to
  `Field.ragged` on the calling thread while `Field.wasRagged` of a search still running
  goes through the same `ArrayList`. "It changes nothing of the picture's" holds for the
  searches, not for what is taken in between them.
- **Evidence:** the stack trace of `BubblePagesTest` (`wasRagged`, `BubbleSearch.kt`), once in
  a run of the tests on 2026-12-23 and once on 2026-12-22; `LiveTranslationRun` once. Not
  yet seen in a log of the phone.
- **How often:** seldom. The old code went through 478 pages once without it.
- **Fix** (2026-12-23): the list is a `CopyOnWriteArrayList`. The outlines on the 478 pages
  are the same to the point with it and without. `BubbleSearchTest` ("searches running at
  once do not disturb each other") failed each time with the plain list.
- **Status:** fixed, awaiting owner review.

### DEF-37 — Letters and marks are lost, two texts are joined (2026-12-23)

- **What:** on 128 pages of 32 unseen titles about 21 texts were wrong: an "I" alone over the
  first line was not read (the most frequent), boxes cut through a letter, two texts in
  one bubble were joined by our own rule, "..." was read as one dot, "ILL" and "CANT" went
  to the translator so. And since DEF-36 a lone "OH" on a page was taken for Korean, and
  sound effects on strips got a white box.
- **Fix** (2026-12-23): `decisions.md`, the second finder ("It says where ML Kit's lines end"
  and on) and the reading rules ("Slips the letters give away" and on).
- **Left:** sound effects drawn over text, text cut by a panel, a slanted caption whose
  end the finder has and ML Kit hasn't. And "AFTER ALL, I" where ML Kit and PaddleOCR both
  read "ALL!", as the MI 9 did on the page the rule was made on: nothing hints at the I.
- **Status:** fixed, awaiting owner review.

### DEF-36 — Text on long strips is not found, and a page's 25th text is dropped (2026-12-23)

- **What:** on 103 strips some 25 texts had no translation, whole bubbles among them:
  the second finder was off there. On a manhua page with 27 texts the last three were
  dropped by the limit of 24. A line leaning across two rows was read as nonsense, and
  scraps at a band's edge were said twice.
- **Fix** (2026-12-23): `decisions.md`, "It looks at 400 px of width" under the second
  finder, "What is off the selection is not read", "60 blocks a selection".
- **Left:** Korean lettering in a row, which ML Kit itself reads as "OF OF".
- **Status:** fixed, awaiting owner review.

### DEF-44 — With "Crop borders" on, every box is off by the borders' width (2026-12-25)

- **What:** the paged reader with "Crop borders" on: the boxes lie to the left of and above their bubbles by what was cropped, and
  a selection reads what stands beside the one meant.
- **Evidence:** the MI 9, *wja09* p16, before and after with the setting on and off.
- **Fix:** `CroppedPageImage`: the page is read through the image view's own decoder (`decisions.md`, "A page without its borders").
- **Status:** fixed (2026-12-25), awaiting owner review.

### DEF-45 — A zoomed page can't be panned from a translated bubble (2026-12-25)

- **What:** in the paged reader a drag that begins on a translated bubble or box does not move a zoomed page; beside it it does.
  Pinching with a finger on one is likely the same (not tried). Turning the page from one works, and so does scrolling a strip.
- **Evidence:** the MI 9, *World God* p2 zoomed by a double tap.
- **Where it goes wrong:** `TranslationOverlayView.onTouchEvent` takes the touch when it goes down on a block, to select it by a tap, and
  the image view behind never sees the rest.
- **Mended** (2026-12-25, the owner's yes): past the touch slop, or with a second finger, the page's view gets the whole touch from its
  start (`TranslationOverlayView.handOver`). See `decisions.md`, "The overlay declines touches it does not use".
- **Seen on the MI 9,** begun on a block: slow drags and flicks of 40 to 80 ms on a zoomed page, which stays; a swipe on from its edge,
  which turns it; a pinch with the first and with the second finger on a block; swipes of a page that is not zoomed; a long press; in a
  long strip scrolling, and moving it sideways zoomed.
- **Not seen:** a pinch in the long strip. The tool that makes two fingers only scrolls there, beside a block too; nothing in that path changed.
- **Status:** fixed, awaiting owner review.

### DEF-46 — No translation in the high quality renderer on the MI 9 (2026-12-25)

- **What:** with "Use high quality renderer" on, a selection gives nothing; the log says `Translate area: gave up, no 1080x2340 surface in the
  window`. Pages show and turn as they should.
- **Evidence:** the MI 9 (Android 10, a notch), *World God* p2, paged, twice.
- **Where it goes wrong:** `WebGpuLayout.findSurface` looks for a `SurfaceView` as large as the viewer says it is, and finds none that is shown.
  Not traced further.
- **Files a fix would touch:** `webgpu/WebGpuLayout.kt`.
- **Status:** open. The owner set this renderer aside until Mihon makes it the default.

### DEF-47 — A white box on coloured ground (2026-12-25)

- **What:** outside bubbles a text on a gradient, a glowing window or art gets a white box, where the original
  was light letters or had a rim.
- **Evidence:** looked at on the MI 9: *azh22* p29 (two on a blue window, one over the other), *vzh17* p11 (a purple
  band), *xzh18* p13 (orange art), *czh23* p3 ("Stands up" on red), *dja10* p4 (a line on brown).
- **Fix** (2026-12-25, the owner's yes: «Так, прибери»): on smooth ground the letters are painted out and the text stands there
  without a box (`SmoothGrounds`; `decisions.md`, "No box where the ground is plain"). 52 of the 711 texts in a box on 1,071
  pages. Two texts on one ground go the same way, and one that could not be read keeps its box.
- **Left as it was, by the owner's choice:** boxes on art with lines, faces or a texture; so *vzh17* p11, whose purple "GARBAGE" is
  drawn over the band, and *xzh18* p13. "Stands up" on *czh23* p3 is a drawn mood now and stays in English.
- **Seen on the MI 9:** 12 screens. On *mko26* p10 "Hello" keeps its box there, and loses it on the PC: the reader's box for it is
  another one. "TAKE MY HEART..." on *zhero* p2 goes by the older rule for plain ground, in one colour, and its red glow leaves a
  faint patch: as it was before.
- **Status:** fixed, awaiting owner review.

### DEF-48 — Letters of the original stay, or art beside them goes (2026-12-25)

- **Mended the same day, awaiting owner review:** a letter the reader's box left out beside a line ("A" of "All" on *qja04*
  p17) and letters outside the shape found for their bubble (`EndLetters`, `UnevenGround.outsideOf`; `decisions.md`, "No
  bits of letters"); a small head over a bubble's edge that lost half its hair (*dja03* p7, `Drawings`).
- **Left:** on a sparse screen of dots, taken for plain ground, the dots and hair in the lines' own room go with the
  letters, and a white patch as large as the text stays (*aja02* p8, *czh24* p3). Kept, the dots would count as art, and
  the text would get a white box, which is no better. The "..." under two captions of *xja10* p10 stay. "UBB" on brown earth
  is still painted in the sky's colour (*dja10* p4). Letters merged with a bubble's outline stay ("STUDYING", *aja13* p7).
- **Files a fix would touch:** `PlainGround.kt`.
- **Status:** open for what is left, no safe rule.

### DEF-49 — Texts in pieces, joined, or misread (2026-12-25)

- **Mended the same day, awaiting owner review:** full stops read as commas at a text's end (37 texts on 847 pages); words
  evenly far apart cut into several texts (*dja13* p6); a font that mixes capitals (*czh24* p3) (`decisions.md`, "Small
  slips of comic fonts").
- **Left, each seen once:** the title "Character | Design" set wide apart is two texts (*dja13* p6); "Miinya will come too!" is two
  on the phone, whose ML Kit finds other lines there than on the PC (*aja05* p21); "GARBAGE" and "NOT DANGEROUS..." are one
  (*vzh17* p11); "SHUT UP." is "SHUT HP." on the phone, "UP" on the PC (*aja03* p5); "Ngh..." is not found on the phone
  (*cko18* p14, as DEF-43); the heaviest shout of a page is not bold, for its bubbles are too few to compare with (*uja13* p7).
  "Добре!" in a bubble 13 pixels wider than it is smaller than the original (*t1201* p0): broken as "до-бре" it would be larger,
  but on 979 bubbles that rule mends next to nothing.
- **Status:** open for what is left.

### DEF-53 — AVIF and JPEG XL pages say "no text" (2026-12-26)

- **What:** the readers show such a page, and translating it says "No text recognized in the selected area", whatever is on it.
- **Evidence:** a screenshot from the owner of a strip in `v1.0.7`: four bubbles of plain lettering, nothing translated, that toast. The same screen
  on the MI 9 as three JPEGs is translated; as three AVIFs it gives the owner's screen, and the log says "the page image could not be decoded". Which
  format the owner's source sends is not known yet.
- **Cause:** the classic readers' OCR reads through Android's `BitmapFactory` and `BitmapRegionDecoder`, which can't cut regions out of these formats,
  while the readers themselves fall back to the app's own decoder. A failure to decode, and one of the recognizer, were both told as "no text".
- **Fix** (2026-12-26): `pageImageOf` falls back to the same decoder. The two failures are a result of their own, `Unread`, "This page could not be read".
- **Beside it:** each picture of a strip on screen told its own result, so one without words said "no text" while its neighbours were being translated.
  Now one request tells one thing (`PagesAsked`, `PagesAskedTest`).
- **And:** "SHWAAAA", drawn over the art of that screen, was read as "NAA AAA" and got a box. A drawn-out cry read as two words is now a sound
  (`SoundWords.isTorn`). Seen where the strip is cut into short pictures; in one long picture it was left alone before too.
- **Status:** fixed, awaiting owner review.

### DEF-52 — Leaving the app from the translation settings crashes it (2026-12-26)

- **What:** with Settings → Translation or → Text recognition open, the app crashed when it was left (Home, or the browser that "Where do I get
  this?" and "Open AI Studio" open) and when the phone was turned. `v1.0.6` has it too, since the merge that brought Navigation 3 (`e142e1e2d`).
- **Evidence:** on the MI 9, in the ordinary debug build and in one shrunk as the release is: "SerializationException: Serializer for class
  'SettingsTranslationScreen' is not found", from `NavKeySerializer.serialize` in `ComponentActivity.onSaveInstanceState`. The other eighteen screens left that way live through it.
- **Cause:** the two were plain `object`s. Navigation 3 saves the back stack by its screens' serializers, and every screen of Mihon is a `@Serializable data object`.
- **Fix** (2026-12-26): so are these two. `ForkNavigationTest` asks it of every screen the fork registers.
- **Status:** fixed, awaiting owner review.

### DEF-51 — What 60 more pages showed (2026-12-25)

- **What:** 20 manga pages, 30 screens of Korean strips and pages and 10 of Chinese ones, of titles nothing was tuned on, looked
  at on the MI 9 beside their originals (`7d7932e6c` and `a0a9c5a64`). 23 of 60 had something to mend; of the first 60 pages it
  was 44. By kind: `processes/verify.md`, "How good it is, by kind".
- **Mended the same day, awaiting owner review:** drawn sounds and moods translated (*nja00* p9 and p14, *nja06* p10, *nja08* p12,
  *nja10* p3, *mko17* p7, *nzh21* p12, *nzh22* p5); two texts in one (*nja10* p3); a letter beside its box (*nja07* p13); a bubble cut in two
  that lost letters, and a text past the page's edge (*nzh17* p7); an invented script (*mko02* p13); "7OOK" (*mko23* p5); a site's
  address in a frame (*nzh20* p5, on the PC). The rules are in `decisions.md`, each with its date.
- **Left, each seen once in some 1,070 pages, no safe rule:** "...WAIT." and "SOMETHING" of two bubbles side by side in one line, ML Kit
  having put a "|" inside a word (*nja04* p7); a leaning text whose "this" lies in a false bubble and falls out (*nja09* p10);
  "PRODUCT..." parted from the rest of its bubble's text, and white dots left by a dark box (*nja01* p17); a leaning hand-written line
  on a neck, small and moved, with a white patch (*nja02* p11); "KURURU!" in a small box, its large spiky bubble not found
  (*mko27* p6); "I'll help you." on a plain sky, moved aside where it can be
  larger than the tiny original, and too far (*mko08* p39); "CHEW" on a hand taken for a
  bubble (*nja08* p12); "Kyaha~" left in English (*mko26* p10); "Music Artist | Levi" one text in one of two shots (*mko23* p5).
- **Left, small slips of the reading:** "...RAN," on a coloured ground loses its leading dots; "(Hate)A" has a letter too many.
- **A strip's result depended on where it is scrolled to** (mended 2026-12-26, awaiting owner review). Two pixels further "О, пані Чу."
  was 20.7 sp and not 24.5 (*nzh22* p5), and five pixels further two bubbles were not found (*mko17* p7). Measured on 50 screens of 15
  strips at six places each: of 142 texts 89 were not quite the same everywhere, now 27; the size differed by over a tenth
  for 35, now 11. The size goes by the ink now (`decisions.md`, "How tall the original's letters are"), and bubbles that a sound
  lettered across an outline ties to the panel are taken one by one (`BubbleDetector`, `Lobe.parts`). On the MI 9 at two places
  five pixels apart: "О, пані Чу." 21.6 at both, was 19.8 and 20.7; four texts of *mko19* p5 13.3 at both, were 12.3 to 20.3.
- **Left of it:** lettering of the art, signs and names of groups that ML Kit finds at one place and not at another (10 of the 27);
  boxes on art, up to 15% larger or smaller with their lines' boxes; a line read otherwise (*mko23* p5, "Music Artist | Levi").
- **See-through bubbles** (mended 2026-12-26, awaiting owner review): where the art behind one changed at a panel's edge its outline
  was not found (*nzh23* p5, *mko00* p8, *vko10* p23), and the answer kept to the original's lines, smaller than it could be.
  `OutlineRays` finds 32 on 1,071 pages and leaves some 21; which and why is in `decisions.md`.
- **Drawings wiped in a bubble, dots and letters left** (rows 6, 7 and 8; mended 2026-12-26, awaiting owner review): a fist (*nja14* p8), a
  wreath's flowers (*nzh22* p7), a dress seen through (*mko00* p10), ice (*mko05* p13), the arrow of a phone's screen (*nja02* p5) stay; so do rows of
  dots somebody is silent in (*nja07* p9). The dots of "Ah..." beside its box go (*nja09* p7). 392 more of 5,453 bubbles keep what is in them, seen
  on 247 screens before and after. `decisions.md`, "The second limit".
- **A little worse for it, each once:** "GULP" now stands on a drawn mark (*cja00* p8), a grey smear at a window (*cja15* p22), the dashed ring of
  two bubbles is back and the text goes over it (*vko00* p5).
- **Texts over a drawing in their bubble** (row 4; mended 2026-12-26, awaiting owner review): a small face (*nja06* p8), a fist (*nja14* p8), a drop
  of sweat (*nzh23* p4) are gone round (`BlockWriter.besideArt`). **Left of row 4:** two texts of one bubble whose lines stand side by
  side (*nja00* p26); a text on the neck of a double bubble, where a long word has the most room (*nja07* p9, *nja08* p8); a leaning box
  over a panel's edge (*mko15* p19); a bubble the screen cuts (*mko04* p11); a box over a bubble's edge (*nzh17* p3); pale petals (*nzh22* p7).
- **Left of rows 7 and 8:** the screen or the swirl round a text is wiped in a ragged patch (*mko20* p45, *mko24* p23, *nja02* p8), a grey smear on a banner
  (*nja00* p26); white patches in hair, and "KY" and "!!" of "KYAAA!!" (*nja06* p4); the top of a breath cloud (*nja14* p5); white rims on
  hair (*mko26* p4); tops of letters (*nzh25* p30); two dots of a dotted row under a caption (*nja01* p11);
  "I" before a leaning line (*nja02* p5); "~!" of "PHEW~!" (*nja06* p6); and white rims of letters that stand on two grounds, holes in the
  darker one (the black sleeve of *nja14* p8, "K-KNIGHTS" of *mko00* p8).
- **The wrong letters left** (row 10; 2026-12-26, on 1,071 pages, every line of 218 that ML Kit read otherwise and every word no list knows, by eye): "NASI" for "WAS I" (*nja02* p8), "Hs just" for "It's just" (*nzh23* p5),
  "ENOUGH 3" (*nja13* p11), "(Hate)A" (*mko17* p8), "AUTHORI" for "AUTHOR!" (*mko17* p3), "DION'T" (*qja10* p7), "heast" for "heart" (*cja08* p7),
  "OYAJ!" (*zhands* p10), "Ischool" and "fromithat", whose "i" is a drawn line (*zinkya* p17, p10), "CHARAGTIERS" (*cja09* p7), and "s" for
  the "d" of one lettering: "sussenly", "wantes", "unprecesentes" (*czh24* p7, p8). **No safe rule:** asked how likely the nearest common
  word is, both readers put the true ones 1.6 to 11 below what they read, and "HMMM", "HEYO", "BOOP", "SOLEY", "friggin" 4 to 9.
- **Texts parted or joined** (row 5; the same day, 1,071 pages, every pair that looks parted, 111, and every text that looks joined, 83, by eye): parted "I'M | GONNA" (*cja11* p10), "I got so | many requests." (*cja14* p3), "more |
  different..." (*cja14* p4), "SAW | IT." (*wja01* p3), "died...?!" (*zwitch* p12), "...STRIKE HIM | BEFORE HE..." (*mko19* p9), two captions of
  *vzh17* p7 and *yko15* p49, *nja01* p17; joined two bubbles of *nja13* p7, three columns of *t1201-0*, *nja04* p7.
- **Looked for again by what gives them away** (rows 5 and 6; 2026-12-26, 1,064 pages, 8,131 blocks, every candidate by eye but for the texts left out: those by their words, 57 by eye): a line over two bubbles
  (61), a wide gap (44) or another size (61) inside a text, a text that breaks off with another one under it (160), ML Kit's lines no text holds
  (10), letters in a bubble nobody read (144), texts left out (about 700). **Parted 15**, six more than above: "CIPHER | C, | THEN?" (*zspy* p11), "YOU LIKE ME | DON'T YOU?" (*aja02* p8),
  "TOTALLY | EMPTYYY" (*uja15* p12), "THAT'S JUST | IMPOSSIBLE." (*cja11* p7), "...WHO THE HELL | IS THIS BRAT?" (*t655-4*), "stick close to | me." (*wja12* p7).
  **Joined 4:** the three above and *t655-4*. **Marks not read 10**, 8 of them mended (`RowSearch.marksOf`), awaiting owner review; left "♪?" (*qja10* p3) and tiny ones (*aja15* p8). **Words not read 2:** "aww,
  ... pure of" in an odd hand (*cja08* p7), "C," of *zspy* p11. **Nothing wrong:** all of ML Kit's 10, cut rightly across two texts.
- **Letters left where they stand on the outline** (second count: *szh43* p6, *sko23* p28, *sja02* p7; 5 whole rows and some 8 single letters on 1,165 pages):
  "UNACCEPTABLE" goes now (`OutlineDents.rowOf`), awaiting owner review; "REWARD..." on a round outline half, "STUDYING" in a corner (*aja13* p7) and a single "T" or "D" stay.
- **Rows 7 and 8, cause by cause** (the finds of the second count that hold when looked at again, 2026-12-26). The owner looked at examples the same day and accepted what is left as it is:
  - **Drawings wiped, 15.** Nine: the screen, swirl or hair under the letters goes flat (*sja12* p22 twice, for one). It is the way the ground is made up, from the colours
    round the letters and without any texture, and it happens in each of the kinds (a patch, a plain ground, a shape's own edge), so no one rule mends it.
    Three on two screens: small signs right at a line's end, tick boxes, stars and drops of sweat, taken for its last letters (`EndLetters`). One each: a logo, a box
    over a drawn flower, and "INSERT", which the wider list of sounds leaves alone now.
  - **Letters left, 11.** Four touch the bubble's outline, one of them mended (`OutlineDents.rowOf`); two are a lone "I" nobody read; three belong to drawn sounds; one is cut
    by the picture's lower edge; one is so faint that only one of two would call it.
  - **Mended:** a rim or a glow nearly of the ground's colour left blots on a plain ground (`PlainGround`, `RIM_LEVELS`), 15 texts on 14 of 1,165 pages, though one of the 15 finds
    only; awaiting owner review. Texts it had made smaller ("Гм", *mko26* p8, 9.7 sp and not 13.7 on the MI 9) have the ground round them again: 13.7 there too.
    A faint trace of a white rim stays round that one.
  - **Tried and dropped,** each on all 1,165 pages: single letters that lean on the outline (5 mended, 2 small harms on *aja12* p22); the letters with their rims in place of the
    whole line on a screen of dots (36 parts on 48 pages, hardly to be seen, the dots of "..." left and some boxes back); a shorter reach for a line's last letters (0.35 for 0.75 of
    a letter would save the tick boxes: one screen; of 38 pieces taken from so far some three are letters); rims of one colour on another ground, painted by the letter (29 texts, hardly to be seen, one box back).
  - **Measured, not built** (2026-12-26): filling the letters' place from the texture beside it, by copying patches that go together, 10 to 100 ms a text on the PC. It looks better on
    screens of dots, some 36 of 891 such texts, and worse on coloured art, where it leaves stray bits.
- **Two rows read as one leaning line, on the MI 9 only** (row 5; seen 2026-12-26, open): "She probably / thinks I'm mad / right?" (*mko26* p6) comes as "She probably thinks | right? mad", two or three
  boxes over each other, one of them leaning, and a dot of the original beside them. At two of three places a few pixels apart it did, at the third, as on the PC, it is one text. ML Kit takes "mad" and "right?" of
  two rows for one line there, and the search for such lines leaves it. Older than the mends of that night: it was so with `57a9be6e9`. It counts with row 12's kind: the same strip, another place.
- **Lists in one paragraph** (row 5; 2026-12-26, all 7,803 blocks of 1,165 pages, 6,030 of them of two rows and more): items that are a row each run on as one text, "C." at the end of a line
  (*nzh22* p7). Eleven pages have such a list in the story, 22 blocks, nearly each made another way: marks (*nzh22* p7), a name with its description and a quote (*sja06* p5), a card or a window
  of a game (*vzh18* p22, *cko17* p7, *mko02* p16, *zshutin* p133), a glossary (*zinkya* p29), a heading over its text (*mko04* p8, *dko17* p8, *zlevel* p1 and p4). Some more are credits. Most can still be read, for a label or a capital begins each item.
  **What might tell them, and why it is no rule:**
  - Two rows and more that begin with a mark ("A.", "1)", "-") or a label ("NAME:"): 13 blocks on 6 pages, all of them lists, but 6 are credits; of the story *nzh22* p7, *vzh18* p22 and a part of *cko17* p7. Not *sja06* p5.
    This is the one to build if such lists turn out more common, and it needs the two rows: with a mark in front of one only there are 34 blocks, nearly all "-SAN", "NO." and notes with a "*".
  - Letters of another height, or another weight, from one row on: 133 and 150 blocks, about ten true ones in all. The others are plain sentences: capitals mixed with small letters measure differently. *sja06* p5 is lettered alike throughout.
  - Rows flush left of which one ends though the next word had room: 60 blocks are flush left, 13 have such a row, 5 of these in the middle of a sentence; of the four names on *sja06* p5 it finds two.
- **No common cause for the parted ones:** two were cut where a bubble narrows (*cja11* p10, *cja14* p4), two stand on art, the others have wide gaps, ink between, a line's box too tall.
  Tried twice: joining what stands one under the other on one axis mends 2 texts of 7,145.
- **Left, the look:** words broken in a narrow bubble, "Мага-зин-тримай!" (*nja14* p15); "ти СВОЛОТА!" with the original's odd
  capitals (*nja06* p10); a small answer beside a large original (*nja15* p6); boxes on smooth ground and in see-through bubbles (*nja03* p24, *nja09* p13,
  *nja15* p3, *nzh23* p5: DEF-47).
- **Status:** open for what is left.

### DEF-50 — Marks and cries on the art are translated (2026-12-25)

- **Mended the same day, awaiting owner review:** sites' addresses and groups' names (`OcrText.holdsSiteAddress`,
  `isGroupMark`); one "HA" of many and "GURRRR", "ERKKKK" (`SoundWords`).
- **Left:** a copyright line, whose "©" is not read (*dja10* p4), the end of an address the screen cuts (*yzh20* p15), and "BREATHE"
  (*dko17* p3), which is said as well.
- **Status:** open for what is left.

### DEF-35 — Texts side by side are mixed, sentences are cut in two (2026-12-23)

- **What:** on 139 unseen pages of the 12 titles eight blocks mixed two texts that stand
  side by side (*Kagurabachi* p5, *Put Your Hands* p31 twice and p35, *Baker* p23 and
  p53, *Witch* p8, p16 and p31), and four sentences were two blocks (*Baker* p23, *Hero*
  p7, *SPY x FAMILY* p62, *Witch* p34). Page numbers as the reader shows them.
- **Fix** (2026-12-23): `LineCuts`, `AxisCut` and `OcrLayout` (`decisions.md`:
  "Adjacent OCR lines are grouped before translating" and the reading rules).
- **Status:** fixed but for *Witch* p8, for which there is no safe rule; awaiting owner
  review.

### DEF-34 — A WEBTOON chapter opens as pages (2026-12-23)

- **What:** the site cuts its strips into slices of 800x665 to 800x1280, and none
  reaches `WebtoonDetection.TALL_RATIO` (2.5), so the long strip mode is not chosen.
- **Fix** (2026-12-23, the owner's choice): a series from webtoons.com with no reading
  mode of its own opens as a long strip (`decisions.md`, "Webtoon auto-detection").
- **Status:** fixed, awaiting owner review.

### DEF-16 — One junk block shows "." and holds up the whole page for ~10 s (2026-12-20)

- **What:** the outlined SFX "WHAT THE" was read as `THE'`. The dictionary knows
  "THE", so the block counted as confident and was not dropped. In the Auto
  chain, Google handed it back unchanged, Lingva timed out (8 s on lingva.ml,
  then plausibility.cloud failed), and MyMemory answered `.`. Nothing rejects a
  translation without letters, so the page got a box with a dot. The page shows
  only after every block is done, so the whole translation took 12.8 s. The
  owner long-pressed again in the meantime and started a second run.
- **Evidence:** log lines 498–587: "Google returned the source untranslated",
  the Lingva timeout, "Translated via MyMemory: 'THE'' -> '.'", and two
  "Translate area" lines (4842 ms and 12816 ms).
- **Files a fix would touch:** `TextTranslator.kt` (`translateAutomatically`:
  a result with no letters is not an answer), `PageTranslator.kt` (the block
  filter), possibly the reader's double-start guard.
- **Status:** fixed (same commit), checked on the dev app 2026-12-21 on page 25,
  paged and long strip: the disk cache's "." for `THE'` was ignored ("Ignored
  cached '.' for 'THE'': no letters"), Google's echo was taken at once and the
  block dropped ("Dropped one untranslated word 'THE''"), so no "." box and no
  box over "WHAT THE"; the other ten boxes as before. "Translate area: 10
  blocks, … 2150 ms" paged, 2048 ms in long strip (the owner's runs: 4842 and
  12816 ms). Not checked: a letterless answer from a provider chosen on its
  own, and MyMemory reached past a Lingva failure. The reader's double-start
  guard is unchanged.

### DEF-17 — In long strip, a grown translation box is cut off by the next page (2026-12-21)

- **What:** a box whose text does not fit at 11sp grows taller than its bubble
  (`TranslationOverlayView.drawBlock`). Near the bottom of a page in long strip,
  the part below the page's edge is hidden under the next page: on *The World
  God Only Knows* Vol.1 Ch.1 page 25 the "PR NOTE" box lost its last line
  ("біса»."). The overlay belongs to its page in the strip, so what reaches
  past the page's edge ends up under the next page (or clipped at the edge; not
  told apart). In paged mode the same box shows whole. The growth itself
  predates DEF-14's fix, which only widens a box and keeps its height.
- **Evidence:** dev app, 2026-12-21, whole-screen translation in long strip
  next to the same run in paged mode.
- **Files a fix would touch:** `TranslationOverlayView.kt` (keep a grown box
  inside the page, e.g. move it up instead of centring it past the edge).
- **Fix:** `PageCoordinates.boxLimit` is the page's rect in the long strip
  (null in paged); `drawBlock` moves a grown box inside it with
  `keptWithin`, up near the page's bottom, down near its top.
  Paged mode places boxes as before (`decisions.md`).
- **Status:** fixed (2026-12-21). Dev app, page 25: in long strip the "PR
  NOTE" box ends just above page 26 with its last line ("біса»."), for the
  restored boxes and a fresh translation; in paged mode it shows whole, where
  it was.
- **Superseded approach** (2026-12-21): under the owner's rule "a box covers
  only its text", a box no longer grows at all, so nothing reaches under the
  next page; `PageCoordinates.boxLimit` and `keptWithin` are gone. The text
  shrinks to fit instead. Awaiting owner review.
