# Feature: Reader (upstream)

Upstream Mihon code. Documented here only to the depth the fork needs — the source
is the truth, and this file should stay a map, not a copy.

## Entry point

`ui/reader/ReaderActivity.kt` — the only reader Activity. Since the 2026-12 merge
of Mihon `main` it has no layout XML: `setContent` builds the whole screen in
Compose.

- `ReaderViewer()` draws the current viewer's `Content(modifier)`, padded by the
  window insets (system bars or the display cutout, by the fullscreen settings).
  The activity holds the viewer itself (`viewerFlow`).
- On top, as composables: `ReaderContentOverlay` (brightness and colour
  overlays), the page indicator, `ReaderNavigationOverlay` (tap-zone hints), the
  app bars and the dialogs.
- The fork's area selector and bottom panel are Views in `android.R.id.content`,
  above the whole Compose tree (`mihon/feature/translate/ReaderTranslationController.kt`).

`ReaderViewModel` owns state and chapter loading; `ReaderSettingsViewModel` backs
the settings dialog.

## Viewers

| Reading mode | Class | Notes |
|--------------|-------|-------|
| Paged (L2R / R2L / vertical) | `viewer/pager/PagerViewer.kt` (+ `PagerViewers.kt`) | `DirectionalViewPager` in an `AndroidView`, one `PagerPageHolder` per page |
| Webtoon / continuous vertical | `viewer/webtoon/WebtoonViewer.kt` | `WebtoonRecyclerView` (zoomable RecyclerView) in an `AndroidView`, with `WebtoonPageHolder`s |
| Any mode, with the high-quality renderer | `viewer/webgpu/WebGpuViewer.kt`, `WebGpuViewerContinuous.kt` | Compose `ImageViewer` from the `ca.mpreg:webgpuviewer` library, rendered with WebGPU. No page holders and no `ReaderPageImageView`, so the fork's translation does not reach it (`context/defects.md` → DEF-8) |

`ReadingMode.toViewer` picks the class: the WebGPU ones when Settings → Advanced →
"Use high quality renderer" (`basePreferences.highQualityRenderer`, off by default)
is on, the classic ones otherwise. `ReadingMode.isPagerType(flag)` distinguishes
paged from continuous. The per-manga mode is stored as
a viewer flag on the manga (`ReaderViewModel.getMangaReadingMode()` /
`setMangaReadingMode()`); `ReadingMode.DEFAULT` means "use the global default".

With **Settings → Advanced → the high-quality renderer** on
(`BasePreferences.highQualityRenderer`), `ReadingMode.toViewer` builds the
WebGPU viewers instead (`viewer/webgpu/`, library `ca.mpreg:webgpuviewer`):
`WebGpuViewer` for L2R, R2L and vertical (one page, or a two-page spread in
dual-page mode) and `WebGpuViewerContinuous` for webtoon and continuous
vertical. Every page is drawn into one GPU `SurfaceView` in Compose, so there
are no page holders or page views. What the fork reads from them:

- `currentPage` (`@Volatile`): in paged mode the shown page, a spread's anchor;
  in the strip, the page at the top of the viewport. Its `.next` / `.prev` walk
  the pages as the library fetches them, and create a page that is not cached.
- `viewerState` (`ImageViewerState`, or `ImageViewerContinuousState` in the
  strip): surface size, `pageOffset` during a page turn, and in the strip
  `scale`, `offsetX`, `scrollY` and the page heights.
- Pages are decoded from the raw `ReaderPage.stream` with
  `ca.mpreg.imagedecoder`: no split, no rotate.

The translation that uses this is in `features/translate.md` → "WebGPU
reader"; the placement formulas are in `specs/webgpu-translation.md` →
"Coordinates".

**Fork addition:** webtoon auto-detection. A series from webtoons.com, told by its
source's host, switches to webtoon mode in `ReaderViewModel.init()`, before the
viewer is chosen (`switchedBySource`): no page of it is measured or shown in paged
mode. For every other source, after a chapter loads,
`ReaderViewModel.maybeAutoDetectWebtoon()` waits for pages 1–5 to load or fail,
bounds-decodes each, and asks `mihon/feature/reader/WebtoonDetection.kt`: the
series switches to webtoon mode, for good, only when at least two of them are
≥2.5× taller than wide and none is wider than tall (a spread vetoes). Page 0
never votes, so a chapter of one or two pages never switches. One INFO line
(`I/WebtoonDetection: <outcome>; <title>; pages <index>: <w>x<h> …`) records
every decision (`…; source <address>` for the first kind), and a toast announces a
switch. Both only while the manga has no
explicit per-series mode and the resolved mode is a pager type, so a manual
choice always wins; once per reader session. Why it votes:
[`decisions.md`](../decisions.md) → "Webtoon auto-detection takes two tall
pages and no wide one".

## Page holders & images

Both holders follow the same shape:

1. `loadPageAndProcessStatus()` collects `page.statusFlow`
   (`Queue → LoadPage → DownloadImage → Ready`).
2. On `Ready`, `setImage()` reads `page.stream!!` on IO, passes the bytes through
   `processPagedImage` / `processStripImage` (`viewer/PageImageProcessing.kt`:
   dual-page split / rotate-to-fit via `ImageUtil`), and hands a
   `BufferedSource` to `ReaderPageImageView.setImage(...)`.
3. `ReaderPageImageView` picks `SubsamplingScaleImageView` (static, paged),
   `WebtoonStripImageView` (static, long strip — since Mihon 0.21) or
   `PhotoView`/`AppCompatImageView` (animated), and reports back through
   `onImageLoaded` / `onImageLoadError` / `onScaleChanged` / `onViewClicked`.

   `WebtoonStripImageView` draws the decoded strips at its own width, top-left
   aligned, and does no zooming of its own — the recycler's matrix does. The
   fork's `mihon/feature/translate/PageCoordinates.kt` is the one place that
   knows how each view maps to its image; code that assumes SSIV silently does
   nothing in long-strip mode, which is how 0.21 first broke translation there.

Useful properties of `SubsamplingScaleImageView` (SSIV):

- `sWidth`/`sHeight` — dimensions of the **displayed source** image, which may be
  downsampled relative to the original file (long strips go through Coil).
- `sourceToViewCoord()` / `viewToSourceCoord()` — the mapping overlays need.
- `setOnStateChangedListener` — fires on scale and center changes.

`page.stream` can be re-read at any time; that is how the fork obtains
full-resolution pixels for OCR (`processes`-free path via `BitmapRegionDecoder`).

## Gestures

- `viewer/GestureDetectorWithLongTap.kt` → `Listener.onLongTapConfirmed`
- pager: `pager.longTapListener` → `ReaderActivity.onPageLongTap(page)` →
  `ReaderPageActionsDialog`
- tap zones: `viewer/ViewerNavigation.kt` + `viewer/navigation/*`

A View added on top of the page (like the fork's overlay) must return `false` from
`onTouchEvent` for touches it does not consume, or it will swallow page navigation.
The translation overlay gives a drag or a pinch that began on a block to the page's image view, and says which taps
it took (`TranslationOverlayView.handOver`, `hasTakenTap`).

## Settings dialog

`presentation/reader/settings/ReaderSettingsDialog.kt` — a `TabbedDialog` whose tab
titles and `when (page)` branches must stay in sync. Tabs: Reading mode, General,
Color filter, **Translation** (fork).
