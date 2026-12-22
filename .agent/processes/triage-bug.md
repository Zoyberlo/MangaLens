# Process: Triage / reproduce a bug

## 1. Gather context

- Which **reading mode**? Paged and webtoon take different code paths through the
  fork (`PagerPageHolder` vs `WebtoonViewer.translateRegionAt`).
- Which **source / manga**? A downsampled long strip behaves differently from a
  single page — that is where coordinate bugs show up.
- Which **provider** is selected, and is there a DeepL key?
- Exact symptom wording: the two translation toasts mean different things —
  "No text recognized" = OCR found nothing; "Translation failed" = OCR worked, the
  provider did not.

## 2. Reproduce with logs

Read the **persistent log** first, if the install keeps one (Settings →
Advanced → Keep a debug log: on by default in the dev build, off by default in
release). It holds every day since the last clear, so the failure may already
be in it without reproducing anything (`processes/build-and-install.md`,
section 6). From the dev build:

```bash
adb shell run-as app.mangalens.dev ls files/devlog
```

From a release build there is no `run-as`: ask for **Share debug logs**. If the
log was off when it happened, turn it on and reproduce.

Otherwise, live:

```bash
adb logcat --pid $(adb shell pidof app.mangalens.dev)
```

Every "Translate area" ends in one INFO line, `Translate area: <outcome>, first
box <n> ms, <n> ms; <manga> - <chapter>, page <n>, selection <rect>`, so a
reported moment can be found by its time and the page opened again to
reproduce it. "first box" is when the overlay drew its first box; the panel
shows everything at once and has none. Before it, in order:

- `region read: ...` (DEBUG) — what recognition read, block by block; `(?)`
  marks a reading with words the dictionary does not know;
- `No text: <reason>` — which check produced a "No text recognized" toast,
  including what the recognizer saw around the selection;
- `Google translated <n> texts in one request` (DEBUG), then per block
  `Translated via <provider>: '<source>' -> '<result>'` (DEBUG), or
  `(cached)` when the answer came from the cache rather than a provider;
  `Google answered <n> lines for <m> texts: asking one by one` (WARN) when the
  batched answer could not be split back;
- `No translation for '<source>'` and `Area translation failed: <reason>` —
  what lies behind a "Translation failed" toast.

Around them, the user's side: `Selection started` / `drawn` / `cancelled`,
`Panel: ...` and `Panel hidden: <reason>`, `Dictation started`, and two lines
that record a misreading outright — `Corrected by the user: '<read>' -> '<fixed>'`
(the pencil) and `Cloud re-read of '<old>': '<new>'`. Android's own messages
for the process (ML Kit, ONNX, OkHttp) are in `system-<date>.log` beside it.

Provider and recognizer failures log at WARN with their own prefixes:
`OCR warm-up failed`, `Text recognition failed`, `Translation failed for block`,
`Lingva translation failed on <instance>: <kind>`, `Google translation failed:
<kind>`, `DeepL translation failed`, `MyMemory translation failed: <kind>`,
`MyMemory refused`, `<provider> returned the source untranslated`, `Speech
recognition error <code>`. `<kind>` is `HTTP <code>`, `timeout` or the
exception's name: `HTTP 429` from Google is the refusal others report from its
`client=gtx` endpoint (seen here once, 2026-12-21, on a word lookup).

**Noise to skip.** `E/ExtensionLoader: Extension package is not found (<pkg>)`
naming an app that is no extension (`com.google.android.apps.maps`,
`org.telegram.messenger`, …) is upstream's, not a failure: its
`ExtensionInstallReceiver` hears every app installed or updated on the phone
and hands it to `ExtensionLoader.loadExtensionFromPkgName`, which logs ERROR
when the package is not an extension. Left alone on purpose
([`deferred-work.md`](../context/deferred-work.md)); read past it with
`grep -v 'Extension package is not found'`.

## 3. Isolate by layer

| Symptom | Suspect | Look at |
|---------|---------|---------|
| Toast "No text recognized" on obvious text | OCR input: wrong region or wrong language | `PageTranslator.translateRegion` (padding, rescale), source-language preference |
| Toast "Translation failed" | Provider or network | `TextTranslator`, logcat for the provider line |
| Boxes drawn in the wrong place | Coordinate space mix-up | `viewToSourceRect`, `sourceWidth()`, `regionSpaceWidth` rescale, `sourceToViewCoord` in the overlay |
| Boxes drift when zooming | Missing invalidate | `ReaderPageImageView`'s `OnStateChangedListener` |
| Nothing happens after dragging | Selection routing, or the WebGPU viewer (`context/defects.md` → DEF-8) | `ReaderTranslationController.startSelection` / `translate` (`relativeTo`), `PagerViewer.currentPageHolder()`, `WebtoonViewer.translateRegionAt` |
| Page gestures dead after a translation | Overlay eating touches | `TranslationOverlayView.onTouchEvent` must return `false` on a miss |
| Garbled or truncated translation | Text pipeline | `OcrLayout.layOut`, `normalizeForTranslation` |
| Bubbles merged or split wrongly, a line or word missing | Grouping, or recognition never found the line | Capture the page as a fixture and turn on the debug view (below) |
| Text too small / clipped | Layout fitting | `TranslationOverlayView.drawBlock` |
| First translation very slow | Warm-up not running, or a dead instance not yet backed off | `ReaderTranslationController.start` (warm-up), `instanceBackoffUntil` |
| Translate button missing | Viewer null, the button hidden by the user, or bottom-bar wiring | `ReaderActivity` (`hasViewer`, `onClickTranslateSelection`), `ReaderBottomBar`, `ReaderBarAction` |
| Save button missing, or "Could not save" | The WebGPU reader (by design), hidden by the user; the storage folder gone or not writable | `ReaderTranslationController.savePageActions`, `saved/SavedPages` (`folder`, WARN lines) |

### Grouping and recognition: capture the page

In a dev build, Settings → Translation → **Developer**:

1. Turn on **Show recognition debug view** and translate the page again. Each
   line recognition found is boxed, each block has its colour and `block.line`
   numbers, each dropped block says why in red. A word with no box was never
   recognized; a box in the wrong block is grouping (`OcrLayout`).
2. Turn on **Save translation fixtures** and translate it once more. Pull the
   files (the image is other people's work: never into git):
   `adb shell run-as app.mangalens.dev ls files/translation-fixtures`, then
   `adb exec-out run-as app.mangalens.dev cat files/translation-fixtures/<name>.json > <name>.json`.
3. Put the JSON in `app/src/test/resources/translation-fixtures/` and the image
   in the gitignored `app/src/test/translation-pages/`. Write its `expected`
   blocks from the image (`specs/translation-regression-set.md`), with
   `knownFailure: "DEF-n"` on the ones the defect breaks. The fixture test then
   scores the fix.

## 4. Gotchas that look like bugs

- **Translations are cached in memory and on disk** (`TextTranslator`'s LRU and
  its `DiskLruCache` in `cacheDir/translations`), and a page's boxes in
  `PageTranslator`'s overlay cache. Re-testing a fix on the same bubble can return
  the old result: force-stop the app **and** clear its cache (Android's app info
  → Storage → Clear cache); force-stop alone leaves the disk layer.
- **`sWidth` is not the file width** for Coil-decoded long strips. See
  `context/decisions.md`.
- **A webtoon selection is split across strip images**: each image it covers
  translates its own part (`WebtoonViewer.translateRegionAt`), and a part
  smaller than 24dp on either side is dropped, so a sliver of the next image
  produces nothing.
- **Provider chosen ≠ provider used** in `AUTO` mode. The settings label shows the
  actual one.
- **A `DEEPL` selection without a key silently falls back to `AUTO`** — a "wrong"
  translation style may be that.
- **`Failed to bypass Cloudflare` from a source is not fork code.** Upstream's
  `CloudflareInterceptor` solves the challenge in a WebView and keeps the
  clearance in this app's own cookies, so "works in Mihon, not here" is each
  app's cookie state. Open the source in WebView once in MangaLens and pass
  the check there: on the manga screen the error's snackbar has an **Open in
  WebView** button for it (`mihon/feature/sourceerror/`), or use the globe or
  the source's WebView action. Then pull to refresh; if it fails again, update
  Android System WebView.

## 5. Confirm the fix

```bash
./gradlew spotlessApply :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Re-run the repro **in the same reading mode**, then sanity-check the other one.
The unit tests cover only the pure text and layout rules
([`verify.md`](./verify.md)) — state plainly what was verified and what was not.
