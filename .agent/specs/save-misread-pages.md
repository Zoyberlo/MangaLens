# Spec: A reader button that saves a misread page

**Status:** built 2026-12-22, awaiting owner review
**Date:** 2026-12-22
**Related context:** `context/features/translate.md`, `context/features/reader-settings.md`,
`context/fork-vs-upstream.md`, `specs/translation-regression-set.md` (the file format),
`context/deferred-work.md` (item c, and item 8: fine-tuning the recognizer)

## Problem / goal

The recognizer still misreads some lines and misses others, and the owner meets
those pages while reading, not while testing. Today there is no way to keep one:
the "Save translation fixtures" switch exists only in dev builds and saves every
translation, good or bad. One tap should keep the page with everything the
recognizer saw, towards a first 1,000 lines for fine-tuning it.

## Scope

- **In:** a button in the reader's bottom bar, in debug and release builds; saving and
  removing a page; framing text that was not found; a count of what is saved.
- **Out:** the WebGPU reader (its pages have no holder: the button is hidden there);
  uploading or exporting anything; writing the correct text; showing the saved pages or
  frames; fine-tuning itself; the "Save translation fixtures" switch, which stays.

## Requirements

1. **Tap** on a page translated since the app started: the page image and its trace are
   saved, the button turns filled, and a toast says `Saved. Pages: 12. Lines: 310 of 1000`.
2. **Second tap** removes everything saved of that page, frames too:
   `Removed. Pages: 11. Lines: 284 of 1000`.
3. **Tap on a page not translated yet:** nothing is saved; the toast says to translate it
   first, and that holding the button frames text that was not found.
4. **Long press:** the translate button's selector opens. The frame drawn is saved with the
   page, which is saved with it if it was not, translated or not. More frames add up.
5. The button is filled whenever the page in front is saved, after a restart too. It
   carries the number of saved pages.
6. **Lines counted:** those kept after dedupe, plus one for each frame. 1,000 is one named
   constant and no limit: saving goes on past it.
7. It can be hidden like the other buttons, and it **shows for people who had already
   chosen their buttons**, whose stored set cannot hold its id.
8. Everything stays in the app's storage folder. Nothing is uploaded or logged with text,
   and nothing goes into the repo.
9. The reader never waits for it: files are read and written off the main thread, and a
   failure is a toast.

## Design / approach

**Current page.** The one the reader's own page number shows, in both modes. In a long
strip a frame goes to the page or pages under it, as a translation does.

**The trace.** `TraceRecorder` now runs for every translation in the classic readers, not
only under the Developer switches: it keeps references to what the pipeline has built
anyway. The last traces stay in memory beside the overlays. A page can have several (one
bubble selected, then another): a new one replaces those whose selection it covers.

**Files**, in `<storage folder>/translation-errors/` with a `.nomedia`. The folder outlives
the installation and its database, and two builds may share it, so a page goes by a hash
of source id, manga URL and chapter URL, then the page index, then `l` or `r` for half of a
double page:

| File | What |
|---|---|
| `0f3a…-7.jpg` | the page as recognition got it (a split page: its half) |
| `0f3a…-7.t1.26.json`, `0f3a…-7.t2.3.json` | one trace each, in the fixtures' format, 26 and 3 lines |
| `0f3a…-7.f.2.json` | the frames, two of them, in full-image pixels |

The number of lines stands in the name so that the count needs one listing of the
folder and no file opened. The image is written first and removed last; a page counts as
saved when it has a `.json`. The folder is made at the first save, not before.

```kotlin
/** Pure: names and counts. Covered by a test. */
object SavedPageNames {
    fun page(manga: Manga, chapter: Chapter, index: Int, half: PageHalf?): String
    fun image(page: String, extension: String): String   // and trace(…), frames(…)
    fun linesByPage(names: List<String>): Map<String, Int>
}

@Serializable
data class SavedFrames(val page: String, val title: String, val imageWidth: Int, val imageHeight: Int, val frames: List<List<Int>>)

@Inject @SingleIn(AppScope::class)
class SavedPages(context: Context, storagePreferences: StoragePreferences) {
    val linesByPage: StateFlow<Map<String, Int>>
    fun remember(page: String, trace: TranslationTrace)
    suspend fun refresh()
    suspend fun save(page: String, image: ByteArray): Boolean
    suspend fun addFrame(frames: SavedFrames, image: ByteArray): Boolean
    suspend fun remove(page: String): Boolean
}

/** The reader's half: what a tap and a frame do. */
class PageSaver(activity: ReaderActivity, scope: CoroutineScope) {
    fun toggle(holder: PageTranslationBinder)
    fun saveFrame(holder: PageTranslationBinder, viewRect: RectF)
}
```

**The bar.** `ReaderBarAction.SAVE_PAGE("save_page")`, an exclamation mark in a circle,
outlined or filled. A second preference, `pref_reader_bar_actions_known`, holds the ids
that existed when the user last chose, and starts as the five of today. A button is shown
if it is in the chosen set or not among the known ones. Choosing writes both.

- **New files** (`mihon/feature/translate/saved/`): `SavedPages.kt`, `SavedPageNames.kt`,
  `SavePageButton.kt` (the composable), `PageSaver.kt`.
- **Upstream files:** `ReaderBottomBar.kt` (one call), `ReaderAppBars.kt` and
  `ReaderActivity.kt` (one parameter each), `PagerPageHolder.kt` and
  `WebtoonPageHolder.kt` (their binder is no longer private), `WebtoonViewer.kt` (the
  fork's `translateRegionAt` takes what to do with each page).
- **Preferences:** `pref_reader_bar_actions_known`.
- **Strings:** the button's name, saved, removed, translate first, the frame's hint, the
  failure. No plurals: "Pages: 12" needs none.
- **Dependencies, permissions:** none.

## Acceptance criteria

- [x] Paged and long strip, on the phone: requirements 1 to 5 one by one, and the files
      they leave
- [x] A frame's rectangle, cut out of the saved image, shows the framed text, in both modes
      and zoomed in
- [x] With a customised bar stored before the update, the button shows, and stays hidden
      once hidden
- [x] Page turns, zoom and the translate button work as before; page times unchanged
- [x] The trace survives R8: the minified build keeps the serializers (checked in its dex;
      release builds are not installed by adb). Saving in an installed release is still to be
      seen by the owner
- [x] The gate in `processes/verify.md` passes; docs and `NOTICE` updated

## Open questions

None that blocks. Later, if wanted: marking a page by editing a block's text, since the
corrected text is exactly what the training needs.
