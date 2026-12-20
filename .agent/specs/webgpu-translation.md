# Spec: Translation in the WebGPU reader

**Status:** Part 1 built 2026-12-20, device check pending; Part 2 is
deferred.
**Date:** 2026-12-20
**Related context:** `context/features/translate.md`, `context/features/reader.md`,
`context/fork-vs-upstream.md`, `processes/sync-with-upstream.md`

## Problem / goal

Mihon `main` ships an opt-in WebGPU reader (Settings → Advanced). With it on,
the translate button does nothing: there is no result and no message.
`ReaderTranslationController` routes only to `PagerViewer` and `WebtoonViewer`.
The GPU draws every page into one surface, so the fork's overlay has no page
view to live in.

The user decided on two parts:

- **Part 1 — basic, build now.** In the WebGPU reader, translation works in all
  three modes, and the result always goes to the **bottom panel**. Coordinates
  are computed once, when the selection is made. There are no boxes on the page.
- **Part 2 — full overlay, deferred** until Mihon ships the WebGPU renderer in a
  release. Boxes on the page that follow scroll, zoom and page turns, as in the
  classic readers. The design work is kept below so it does not have to be
  redone. Its formulas must be re-checked against the webgpuviewer version in
  that release.

## What was checked, and how

Shared by both parts. Everything here is from code; what was not verified says
so.

- **Public API** (names, visibility): `javap` on `webgpuviewer-60.aar` and
  `imagedecoder-18.aar` from the Gradle cache. These are the exact artifacts the
  app builds against (`gradle/libs.versions.toml`: `webgpuviewer = "60"`,
  `image-decoder = "18"`).
- **Library source**, webgpuviewer tag `60` = commit
  `10f716a2abc6f4d4e157a4a594bc6d71dd68556f`, raw base
  `https://raw.githubusercontent.com/mpreg-ca/webgpuviewer/10f716a2abc6f4d4e157a4a594bc6d71dd68556f/library/src/main/java/ca/mpreg/webgpuviewer/`:
  - `viewer/ImageViewerContinuousState.kt` and `viewer/ComposePageHost.kt`, read
    in full;
  - `renderer/Image.kt`, read in full;
  - `viewer/ImagePage.kt`, read up to ~80k of 93k characters (the tail holds the
    base `attach`/`homeScale`, which the mapping does not use).
- **imagedecoder source**, tag `18` = commit
  `3d6ed63415354a15a6f6d793e0d74028ec5f3664`: `src/exif.h`,
  `src/decoder_base.{h,cpp}`, `src/decoder_jpeg.cpp`, and
  `android/library/src/main/java/ca/mpreg/imagedecoder/ImageDecoder.kt`. The JNI
  glue (`android/jni/`) was **not** read.
- **Mihon** at the merged `e43293701`: `WebGpuViewer.kt`,
  `WebGpuViewerContinuous.kt`, `ReaderChromePages.kt`, `ReaderActivity.kt`,
  `ReadingMode.kt`.

What those reads established:

- **`ca.mpreg.imagedecoder`** does not downsample on its own:
  - `decodeNext()` takes no sample size. Over-large images throw instead of
    shrinking (`MAX_IMAGE_PIXELS = 2^28`, `OutOfMemoryException`).
  - `decodeNext()` is documented to apply EXIF orientation; a quarter turn swaps
    width and height.
  - `decode(rect, sampleSize)` and `decodeToBitmap(rect, sampleSize)` take `rect`
    in the same oriented coordinates.
  - In C++ the switch (`apply_orientation`) defaults to **false**. The Kotlin
    docs say it is applied, but the JNI that sets it was not read, so it is a
    device check (an EXIF-rotated JPEG).
  - In `open(input, complete = true)`, the Boolean `complete` is for streaming.
- **`BitmapRegionDecoder`** (the classic OCR path) reads the raw stored
  orientation. On an EXIF-rotated page its pixel space differs from what the GPU
  shows. It also cannot read AVIF, JXL, TIFF or JPEG 2000, which the WebGPU
  reader displays.
- **Mihon's WebGPU viewer** decodes `ReaderPage.stream` **unprocessed**
  (`decodeReaderPage` → `ImageDecoder.open(input)` →
  `Image(frame.width, frame.height, …)`):
  - there is no dual-page split and no rotate-to-fit;
  - the GPU image is the whole file, oriented, at full size.
- **Crop and trim.** Mihon sets
  `image.crop = trim && !isContinuous && cropInsteadOfZoom`. Trim is off for
  animated pages and in dual-page mode. Continuous mode sets `state.cropBorders`
  instead.
- **Page types.**
  - `ImagePage.Compose` extends `ImageSingle`. Mihon's progress, error and
    transition pages (`ReaderChromePages.kt`) are `Compose`.
  - `ImageSpread` also extends `ImageSingle`.
  - So "is this a real page" means: not `ImageSpread`, then
    `is ImageSingle && !is Compose`, `isDecoded`, and not `isPlaceholder`.
- **Reachable from fork code:**
  - Public:
    - `WebGpuViewer.viewerState`, `currentPage`, `isContinuous`,
      `isDualPageMode()`;
    - `ViewerPage.next` / `prev` / `imagePage`;
    - `ViewerReaderPage.page` and `spreadPage`.
  - Kotlin `internal` (the fork is in the same `app` module): `spreadPosition`.
  - **Not** reachable: `viewerPageFor` (protected); `spreadPartner` and
    `getSpreadAnchor` (private).
- **Library public helpers:**
  - `pagePlacement(...)` and `screenToPageMatrix(...)` (top level in
    `ComposePageHost.kt`).
  - On `ImageViewerContinuousState`: `getPageHeight(p)`, `getPageSlotHeight(p)`,
    `scrollY`, `documentY`, `pagesBelow`, `pageGap`, `cropBorders`.
  - Internal to the library: `screenPlacement`, `Image.visibleTrim`,
    `cropRect`, `shownWidth` and `offsetX`. They are recomputed below from the
    public `Image.trim` and `Image.crop`.
- **No per-frame or per-transform callback.** The library's own overlay
  (`ComposePageHost`) polls with a `Choreographer` frame callback: every frame
  while a page needs it, otherwise every 200 ms. For **paged** placement it
  hides once `abs(pageOffset) >= SETTLED = 0.002f`. Continuous placement does not
  look at `pageOffset`.
- **The GPU surface** is a `SurfaceView` (`ViewerSurface`, through Compose's
  `SurfaceCoroutineScope`). Mihon gives the viewer
  `fillMaxSize().windowInsetsPadding(...)`, so the surface's position in the
  window depends on the fullscreen and cutout settings.
- **Threading.**
  - Reads under the state's `scrollLock`: `scrollY` and `documentY`.
  - Plain floats, written from gesture and animation code: `scale` and
    `offsetX` (continuous), and `ImagePage.x` / `y` / `scale`. Floats cannot
    tear, but a read can be one frame stale.
  - `WebGpuViewer.currentPage` is `@Volatile`. Mihon sets it in
    `onPageChange`, which the library calls from `scrollBy` while holding
    `scrollLock`, before it moves `scrollY` by the page height. Mihon's comment
    there says so.

## Coordinates

Shared. Part 1 evaluates these once per selection; Part 2 would evaluate them
every frame.

### Pixel spaces

There are three pixel spaces, and OCR must read the one the user saw:

| Space | What | Where it comes from |
|---|---|---|
| surface px | the GPU surface | `W`, `H` = `viewer.viewerState.width` / `height` |
| image px | the GPU image's decoded pixels | `ImageSingle.image.width` / `height` |
| OCR px | pixels OCR decodes | imagedecoder `width` / `height`, region via `decodeToBitmap` |

- **Decoded vs file size.** imagedecoder does not downsample, so image px = OCR
  px. The code still passes `regionSpaceWidth = image.width`, and
  `PageTranslator` rescales by `decoder.width / image.width` as it already does
  for classic long strips. A future downsample would therefore not shift the
  region. If the two widths differ, it logs once.
- **EXIF orientation.** Both the GPU image and the OCR decode come from
  imagedecoder (option D1), so both are oriented the same way. A mismatch is not
  possible by construction, as long as imagedecoder keeps applying the same
  orientation in `decodeNext()` and region decode (device check).
- **Crop and trim.** These are handled in the formulas below. Crop moves the
  origin by `(cl, ct)`. Trim without crop changes only home scale and pan
  bounds.
- **Insets.** The selection arrives in content-frame coordinates. The surface
  origin there, `(Sx, Sy)`, is `surfaceView.getLocationInWindow` minus the
  content frame's `getLocationInWindow`:
  - The surface is found by walking the content frame for a `SurfaceView` sized
    `W×H`.
  - If none is found, the selection is skipped with a log line.
  - Then `surface = selection − (Sx, Sy)`.
- **Renderer offsets.**
  - `oX`, `oY` = `WebGpuRenderer.offsetX` / `offsetY` (public companion). Mihon
    never writes them and they default to 0, but the code reads them anyway.
  - `Image.x` / `Image.y` are added by the library's `placement()`. Mihon never
    sets them, so the formulas assume 0; a page where they are not 0 is skipped
    with a log line.

### Paged, one page

The page is `p = (viewer.currentPage as ViewerReaderPage).imagePage`, an
`ImageSingle` that is neither `Compose` nor `ImageSpread`. In single mode, Mihon's
`fetchPage(0)` returns exactly that object.

```
s     = p.scale                      // screen px per image px (1 = 1:1, not "fit")
img   = p.image
crop  = if (img.crop && img.trim != null && !img.trim.isEmpty) img.trim else null
cl,ct = crop?.left ?: 0, crop?.top ?: 0
w, h  = p.width, p.height            // = crop size when cropping, else img.width/height
L     = W/2 + s*(W*(p.x + oX) - w/2) // == pagePlacement(W,H,w,h,p.x,p.y,s,oX,oY).left
T     = H/2 + s*(H*(p.y + oY) - h/2) // == pagePlacement(...).top

image → surface:  sx = L + s*(ix - cl)          sy = T + s*(iy - ct)
surface → image:  ix = cl + (sx - L)/s          iy = ct + (sy - T)/s
page on surface:  [L, T, L + s*w, T + s*h]
```

- `ImageSingle.width` is `image.shownWidth`, which is
  `cropRect?.width ?: image.width`.
- With crop on, the library shifts the image so the crop's centre sits where
  the whole image's centre would be
  (`Image.offsetX = x + width/2 − crop.exactCenterX`). So `L` is the crop's
  left edge, and `cl` maps image px into it.
- The cutout push is already inside `p.y`.
- **Page turns.** While `abs(viewerState.pageOffset) >= 0.002`, a turn is
  running and these values describe neither page.

### Spread

The shown page is `viewer.currentPage`, which in Mihon is always a spread anchor.
It is a spread when all of these hold:

- `isDualPageMode()`;
- the anchor's `spreadPage` is non-null;
- `spread.left` or `spread.right` is identical (`===`) to `anchor.imagePage`.

Otherwise use the single-page case. Side → page:

- the side `=== anchor.imagePage` → `anchor.page`;
- the side `=== (anchor.next as? ViewerReaderPage)?.imagePage` → that page.
  Mihon's partner is always `anchor.next`.
- anything else → unknown, skipped.

```
imgH(side) = if (side == null || side is ImagePage.Compose) 0 else side.height
tallest    = max(imgH(spread.left), imgH(spread.right))
ss(side)   = if (side.height > 0 && tallest > side.height) tallest / side.height else 1
s          = spread.scale
seamX      = W/2 + s*W*(spread.x + oX)       // x = 0 puts the seam at the centre (restingX = 0)
cy         = H/2 + s*H*(spread.y + oY)       // each side is centred on cy vertically
per side:  w, h, cl, ct as in the single-page case, from the side's own image
left  side:  sx = seamX - s*ss*w + s*ss*(ix - cl)      x ∈ [seamX - s*ss*w, seamX]
right side:  sx = seamX + s*ss*(ix - cl)               x ∈ [seamX, seamX + s*ss*w]
both:        sy = cy - s*ss*h/2 + s*ss*(iy - ct)
inverse:     ix = cl + (sx - sideLeft)/(s*ss),  iy = ct + (sy - (cy - s*ss*h/2))/(s*ss)
```

This equals the library's private `sideTransform` fed to `pagePlacement`, with
`x' = (x ∓ 0.5*w*ss/W + oX)/ss − oX`, `y' = (y + oY)/ss − oY` and
`scale' = s*ss`. A lone side still hangs off the seam. Mihon never trims in dual
mode, so `cl = ct = 0` in practice; the general form costs nothing.

### Continuous

```
st      = viewer.viewerState as ImageViewerContinuousState
s       = st.scale                   // 1 = page fills the viewport width
vt(p)   = if (p.image.crop && trimNonEmpty(p.image)) null else p.image.trim  // the library's internal visibleTrim
crop(p) = if (st.cropBorders && vt(p) nonEmpty) vt(p) else null
cl,ct   = crop?.left ?: 0, crop?.top ?: 0
k(p)    = W / (crop?.width ?: p.width)           // p.width == image.width here: Mihon never sets crop in continuous
pages   = page_0 = viewer.currentPage, page_n = page_{n-1}.next   (stop at null, n ≤ 24)
D_0 = 0;  D_n = D_{n-1} + st.getPageSlotHeight(page_{n-1}.imagePage)   // slot = page height + pageGap*H
left    = W/2 + s*W*(st.offsetX + oX) - s*W/2
top_n   = s*(D_n - st.scrollY) + s*oY*H

image → surface:  sx = left + s*k*(ix - cl)     sy = top_n + s*k*(iy - ct)
surface → image:  ix = cl + (sx - left)/(s*k)   iy = ct + (sy - top_n)/(s*k)
page n on surface: [left, top_n, left + s*W, top_n + s*st.getPageHeight(p)]   // the gap below it is not the page
walk stops once top_n >= H
```

- **Matches the library's `screenPlacement`, line by line:**
  - `top = anchorY + s*docTop`;
  - `anchorY = H/2 − s*cameraDocY + s*oY*H`;
  - `cameraDocY = anchorDocY − y0 + H/(2s)`;
  - `y0 = −scrollY + slideOffset`.

  The library rounds `left`/`top` to whole px; the ≤ 0.5 px difference is
  ignored. The crop shift matches `renderSnapshot` (`pageScale = W/crop.width`,
  shifted by `pageScale*(page.width/2 − crop.centerX)`).
- **`page_n` is what the library draws as `getPage(n)`.** Mihon's `fetchPage(n)`
  walks `nextPage()` (in non-dual mode that is `.next`) and returns
  `buildSpreadPage()` (in non-dual mode that is `.imagePage`). The walk only reads
  Mihon's cache for pages the library already fetched. `getPage()` is **not**
  called: it runs `attach()` on pages the render thread is using.
- **Self-check per page.** If
  `abs(getPageHeight(p) − (crop?.height ?: p.height) * k) > 1`, skip the page
  and log once. That catches a library change in layout semantics on upgrade.
- **Consistent read.**
  1. Read `c1 = viewer.currentPage`.
  2. Read `st.scrollY` (under `scrollLock`).
  3. Read `c2 = viewer.currentPage`.
  4. If `c1 !== c2`, read again on the next frame.

  This is safe because Mihon swaps `currentPage` inside `onPageChange`. The
  library calls that from `scrollBy` while holding `scrollLock`, before it moves
  `scrollY`.
- **Unknown `slideOffset`.** Pages above page 0 are on screen only during
  `animateSlideIn` (a jump), where the private `slideOffset` is unknown.
- **Mapping to the reader page.** `ViewerReaderPage.page` gives the `ReaderPage`.
  Pages that are not ready (see "Page types" above) are skipped.

### Pure geometry

`WebGpuGeometry` takes plain numbers and returns plain numbers, so it is
JVM-tested (`WebGpuGeometryTest`):

- identity at `s = 1` when centred;
- crop offsets;
- a spread seam with sides of unequal height;
- the continuous walk with gap and crop;
- a round trip image → surface → image.

`WebGpuLayout` reads the live viewer (page walk, consistent read, surface
lookup) and feeds the geometry.

---

# Part 1 — Basic: results in the panel (build now)

## Scope

- In scope, all three modes, implemented in this order:
  1. long strip and continuous vertical (`WebGpuViewerContinuous`);
  2. paged, one page (`WebGpuViewer`: L2R, R2L, vertical);
  3. two-page spread (the left and/or right image of `ImageSpread`).
- In every mode:
  - drag-select → the panel shows the original and the translation;
  - a selection across two strip pages translates both, into one panel;
  - long-press on the translate button translates the visible part of the
    current page (paged), or of the visible pages (strip, and both sides of a
    spread; see the Part 1 open questions).
- The panel offers what it offers in classic panel mode: tap a word or phrase for
  variants, the pencil to edit and re-translate, swipe-down and Cancel. It hides
  on page change (`ReaderActivity` already watches `viewModel.state.currentPage`,
  for every viewer).
- Out of scope:
  - boxes on the page;
  - per-frame tracking;
  - page-turn handling;
  - the overlay cache (panel mode never writes it, in classic either);
  - per-block ✕, + and ↻ (those live on overlay boxes);
  - animated pages, and pages still loading: a no-op, as in classic;
  - any upstream edit;
  - switching the classic readers' OCR to imagedecoder.

## Requirements

1. In a WebGPU mode the result always goes to the panel, whatever
   `translateResultDisplay` says. The original-first setting does not apply,
   because the panel needs translations.
2. The OCR region is exactly the part of the image the user selected, in every
   mode, at any zoom or pan. That includes crop borders, page gap, insets and
   cutout, and EXIF-rotated pages. In practice the panel text should equal what
   the classic reader gives for the same page and selection.
3. A selection is cut by page:
   - each page it covers is translated;
   - slivers under 24 dp are ignored, as in `WebtoonViewer.translateRegionAt`;
   - gaps, transition pages and loading pages are skipped;
   - results are joined into one panel in reading order: strip top → bottom,
     spread left → right (or right → left when `isReversed`).
4. Partial success is shown. The "no text" or "failed" toast appears only when no
   page produced anything. The engine-fallback toast appears at most once per
   selection.
5. If the geometry is not readable at selection time, try again on the next
   frame, for up to ~0.5 s, then give up with a log line. That covers a page turn
   still running (`|pageOffset| >= 0.002`), an inconsistent continuous read, or
   no surface found.
6. The classic paged and webtoon paths behave exactly as before, in both display
   modes.
7. Zero edits to upstream files. No new dependency: `ca.mpreg:imagedecoder` is
   already on the app classpath.

## Design

```
TranslateSelectionView ── rect (content frame) ──► ReaderTranslationController.translate()
   is WebGpuViewer ──► WebGpuPanelTranslation.translate(viewer, rect)
       WebGpuLayout.capture(viewer, contentFrame)       // once; retried next frame if not readable
       → visible pages with their surface rects + mapping (Coordinates)
       → per page: rect ∩ page → image px region (≥ 24 dp)
       → IO: GpuDecoderPageImage(page.stream bytes) → PageTranslator.translateRegion(..., PANEL)
       → Main: join blocks in reading order → ReaderTranslationController.showTranslationResult()
```

```kotlin
// mihon/feature/translate/PageImage.kt (new)
/** The pixels OCR reads, in the same space the page is shown in. */
interface PageImage : Closeable {
    val width: Int
    val height: Int
    fun decodeRegion(rect: Rect): Bitmap?   // always ARGB_8888 (imagedecoder gives RGBA_F16 for HDR: convert)
}
class BitmapRegionPageImage(bytes: ByteArray) : PageImage   // today's behaviour: BitmapFactory bounds + BitmapRegionDecoder
class GpuDecoderPageImage(bytes: ByteArray) : PageImage {   // ca.mpreg.imagedecoder: open(bytes.inputStream()),
    val isAnimated: Boolean                                 // width/height, decodeToBitmap(rect, 1), isAnimated
}
// As built, isAnimated is on GpuDecoderPageImage only: the classic readers never
// reach OCR with an animated page (PageCoordinates is null for one).
```

```kotlin
// PageTranslator (changed): the ByteArray overload stays and wraps BitmapRegionPageImage,
// so PageTranslationBinder and the classic holders do not change
suspend fun translateRegion(
    image: PageImage,
    region: Rect,
    regionSpaceWidth: Int,
    display: TranslateResultDisplay = translationPreferences.translateResultDisplay.get(),
): RegionTranslateResult
// originalFirst = translateShowOriginalFirst && display == OVERLAY   (WebGPU passes PANEL)
// recognizeBand(image, band, …) decodes through image.decodeRegion
```

```kotlin
// mihon/feature/translate/webgpu/WebGpuPanelTranslation.kt (new) — sketch
internal class WebGpuPanelTranslation(
    private val activity: ReaderActivity,
    private val contentFrame: () -> FrameLayout,
    private val scope: CoroutineScope,
    private val showResult: (PageTranslation) -> Unit,   // ReaderTranslationController.showTranslationResult
) {
    fun translate(viewer: WebGpuViewer, rect: RectF, attempt: Int = 0) {
        val layout = WebGpuLayout.capture(viewer, contentFrame())
        if (layout == null) {                             // turn running, inconsistent read, no surface
            if (attempt < MAX_ATTEMPTS) contentFrame().postOnAnimation { translate(viewer, rect, attempt + 1) }
            return
        }
        val regions = layout.regionsFor(rect, minPx = 24.dp)   // reading order; image px + regionSpaceWidth
        if (regions.isEmpty()) return
        scope.launch(Dispatchers.IO) {
            val results = regions.map { region ->
                val bytes = region.readerPage.stream?.invoke()?.use { it.readBytes() }
                    ?: return@map RegionTranslateResult.Failed
                GpuDecoderPageImage(bytes).use { image ->
                    if (image.isAnimated) return@map RegionTranslateResult.NoText
                    pageTranslator.translateRegion(image, region.imageRect, region.imageWidth, TranslateResultDisplay.PANEL)
                }
            }
            withContext(Dispatchers.Main) { show(results) }   // join successes; toasts per requirement 4
        }
    }
}

internal data class PageRegion(
    val readerPage: ReaderPage,
    val imageRect: Rect,     // GPU image px
    val imageWidth: Int,     // GPU image width = regionSpaceWidth
)
```

- `ReaderTranslationController`:
  - `translate()` and `translateFullPage()` get an
    `is WebGpuViewer -> webGpu.translate(viewer, rect)` branch;
  - long-press uses the whole surface rect, cut to the visible pages;
  - the `WebGpuViewer` branch goes before the classic ones. `WebGpuViewer`
    shares no type with `PagerViewer` or `WebtoonViewer`, so the order is for
    clarity only.
- **Toast and log text** (engine fallback, no text, failed) are already in
  `PageTranslationBinder`:
  - `describe()`, the page description and the fallback toast move into one
    small shared file (as built: `RegionResultText.kt`), so both paths say the
    same thing;
  - the WebGPU log line adds the mode, the page key or keys, the GPU image size
    and the decoder size, so a downsample or orientation surprise shows up in the
    dev log.
- **Logging is the only verification aid.** No overlay means nothing on screen
  shows where the region landed. Dev builds log the image-px region per page; a
  wrong region shows up as wrong text plus a region that does not match the
  bubble.

### Files

- New files:
  - in `mihon/feature/translate/`: `PageImage.kt`, `RegionResultText.kt`;
  - in `mihon/feature/translate/webgpu/`: `WebGpuPanelTranslation.kt`,
    `WebGpuLayout.kt`, `WebGpuGeometry.kt`;
  - test `app/src/test/java/mihon/feature/translate/webgpu/WebGpuGeometryTest.kt`.
- Changed fork files:
  - `PageTranslator.kt` (`PageImage`, `display` parameter);
  - `ReaderTranslationController.kt` (the branch);
  - `PageTranslationBinder.kt` (shared result messages only).
- **Upstream files this forces us to edit:** none.
- Preferences: none.
- Strings: one, the settings hint (Part 1 open question 3),
  `translate_webgpu_panel_only` in the fork's `strings_mangalens.xml`, shown in
  `SettingsTranslationScreen.kt` and `TranslationSettingsPage.kt` (both
  fork-only) while `BasePreferences.highQualityRenderer` is on. No
  `translate_webgpu_unsupported`: the modes shipped together.
- Dependencies: none.
- `.agent` docs, in the same change:
  - `features/translate.md`: WebGPU routing, panel-only, `PageImage`;
  - `features/reader.md`: a short WebGPU section (surface, `currentPage`,
    page walk). This file still describes the XML layout that the 2026-12 merge
    deleted; that fix was left to its own defect (`defects.md` → DEF-3), by the
    coordinating session's instruction;
  - `processes/sync-with-upstream.md`: the re-check list at the end of this
    spec;
  - `fork-vs-upstream.md`: the new fork-only files;
  - `decisions.md`: why panel-only for now (option D, and the deferral).

## Acceptance criteria — Part 1

Common:

- [ ] `./gradlew spotlessApply :app:assembleDebug` passes, and so do
  `WebGpuGeometryTest` and the existing `mihon.feature.*` tests.
- [ ] Classic paged **and** webtoon still work on a device, in overlay mode and
  in panel mode, including cloud retry. This covers the `PageTranslator`
  refactor.
- [ ] With the display setting on OVERLAY and original-first on, WebGPU still
  shows translations in the panel.
- [ ] The panel's word variants, pencil edit, swipe-down and Cancel work. It
  hides on page change.
- [ ] Zero diff in upstream files. `.agent` docs updated as listed.

**Long strip** (WebGPU Webtoon and Continuous vertical):

- [ ] Select a bubble at 100%, zoomed in to about 200% and panned sideways, and
  at min width 50%. The panel text matches the classic webtoon reader for the
  same bubble.
- [ ] A selection across a page seam gives both pages' text, the top one first.
- [ ] A selection partly in the page gap gives only the page's text. Entirely in
  the gap gives nothing (or "no text").
- [ ] Crop borders on and off, on a page with white margins: right text.
- [ ] Long-press: the visible pages' text.
- [ ] Fullscreen off, each cutout mode, and landscape: right region.
- [ ] A chapter transition page in view is ignored. A selection over the last page
  of one chapter and the first of the next gives both.
- [ ] Select right after a fling stops, and right after a slider jump: right text,
  or one retry frame and then right text.
- [ ] EXIF-rotated JPEG (Orientation 6) test page: right text.
- [ ] An AVIF or JXL page, if a source has one: OCR works.
- [ ] A page still loading: nothing happens, no crash.

**Paged, one page** (WebGPU L2R, R2L, vertical):

- [ ] Select at home zoom, then pinched in and panned, then double-tap zoomed:
  right text.
- [ ] Crop borders on/off × "crop instead of zoom" on/off: right text.
- [ ] Landscape zoom on a wide page, at home and after panning across: right text.
- [ ] Scale types fit width, fit height and original; zoom start left, right and
  centre.
- [ ] Cutout avoid and shift; fullscreen off.
- [ ] Select immediately after a page turn with a slow transition (cube, flip):
  the new page's text.
- [ ] Long-press: the visible part of the page only.
- [ ] Dual-page mode on, on a page that stands alone (wide or tagged single):
  the single-page path works.

**Two-page spread:**

- [ ] Left side only, right side only, and across the seam: the right page or
  pages, in reading order for L2R and for R2L.
- [ ] Sides of different heights (the shorter side scaled up): right text on both.
- [ ] A lone page at chapter start or end, hanging off the seam: right text.
- [ ] A zoomed and panned spread: right text.
- [ ] Long-press: both sides, in reading order.

## Open questions — Part 1 (all decided 2026-12-20)

The owner answered these in the coordinating session.

1. **OCR decoder (option D): decided, D1.** `ca.mpreg.imagedecoder` through
   `PageImage`. The refactor of `PageTranslator` lands first, with classic
   behaviour unchanged.
2. **Spread selection across the seam: decided, translate both sides**, in
   reading order (the same rule as the strip).
3. **Settings hint: decided, add it.** A one-line note, through `MR.strings`,
   in Settings → Translation, and in the reader's Translation tab if it fits
   there without clutter. It must be removed when Part 2 ships (see Part 2).
4. **Panel dismissal in the strip: decided, on page change only.** No polling.
5. **Ship together: decided.** All three modes ship together, so no
   `translate_webgpu_unsupported` toast is needed.
6. **`PageImage` refactor as its own commit first: decided, yes.** Classic paged
   and webtoon behaviour stays unchanged.
7. **Follow-up, not this spec:** switch the classic readers' OCR to `PageImage`
   on imagedecoder as well. Whether classic is wrong on EXIF-rotated or AVIF/JXL
   pages was **not** checked.

---

# Part 2 — Full overlay (deferred)

**Deferred until Mihon ships the WebGPU renderer in a release.** Nothing here is
to be built now.

When it is picked up:

- Re-check every formula in "Coordinates" and every fact in "What was checked"
  against the webgpuviewer version that release pins. It was 60 at the time of
  writing, and 61 already exists. Start with the re-check list at the end.
- Part 1's `WebGpuGeometry`, `WebGpuLayout` and `PageImage` are the base. Part 2
  adds tracking and drawing on top of them.
- **Remove Part 1's settings hint** ("in the WebGPU reader results always
  appear in the panel") in the same change that ships the overlay: once the
  display setting is honoured again, the hint is false.

## Scope (Part 2)

- Stage order, each stage shippable and device-checked on its own:
  1. long strip and continuous vertical;
  2. paged, one page;
  3. two-page spreads.
- The classic overlay UX in every stage:
  - boxes that follow pan, zoom and scroll, and hide during page turns;
  - tap a box for the original text;
  - word pick → panel;
  - edit, cloud retry, translate-in-place, ✕;
  - overlays restored from the shared cache `chapterId:index`, including the
    ones made in a classic reader, when the pixel spaces match;
  - the display setting honoured again (overlay or panel).

## Requirements (Part 2)

1. Boxes stay on the text through scroll, fling, pinch, double-tap zoom, pan,
   navigate-to-pan animations, crop-borders changes, rotation and inset changes.
   While moving, they lag the GPU by at most one frame.
2. Boxes are hidden during page-turn transitions (`|pageOffset| >= 0.002`) and
   during a continuous jump slide-in.
3. Touches that miss every box reach the reader unchanged. A drag or pinch that
   **starts** on a box still scrolls or zooms. In classic, the pager or recycler
   intercepts it.
4. An overlay is drawn only on a page whose pixel space matches it: the same
   aspect ratio within 1%, in both directions (classic ↔ WebGPU). For example, a
   classic half-page split is never stretched over a whole WebGPU page.
   - The check lives in `TranslationOverlayView.onDraw`, the one place that knows
     both sizes.
   - `ReaderPageImageView` exposes no source height (its `pageView` is private),
     so checking any earlier would mean editing that upstream file.
5. No per-frame cost while no WebGPU viewer is active, or nothing is cached for
   its chapters. Every frame only while an overlay with blocks is on screen;
   otherwise at most every 200 ms.
6. Zero upstream edits; fallbacks only with the user's approval.

## Design (Part 2)

```
android.R.id.content (FrameLayout)
├─ ComposeView (Mihon's reader; the WebGPU SurfaceView is inside)
├─ WebGpuOverlayHost  ← fork; MATCH_PARENT; just above the ComposeView
│   ├─ TranslationOverlayView (page A)  ← existing class, one per visible page
│   └─ TranslationOverlayView (page B)
├─ TranslateSelectionView (existing)
└─ WordInspectorView (existing panel)
```

- **Per visible page:** a `TranslationOverlayView` and a `PageTranslationBinder`
  (both reused), wired through:
  - a new `TranslationSurface` interface, which the binder takes instead of
    `ReaderPageImageView`. A fork adapter wraps the existing call-outs; a
    secondary constructor keeps the holders' call sites byte-for-byte;
  - a new `WebGpuPageCoordinates` in package `mihon.feature.translate`.
    `PageCoordinates` is `sealed`, so implementations must share its package.
- **Frame loop:** `Choreographer`, every frame while needed, else 200 ms.
  - It applies the "Coordinates" formulas, with the consistent continuous read.
  - It reconciles pooled overlays (at most 8) and restores cached overlays.
  - In the strip it feeds `onReaderScrolled` from the change in `documentY`.
- **`TranslationOverlayView.onDraw`:** the aspect guard (requirement 4).
  - Performance: today it re-fits text for every block on every draw. Here that
    happens on every scroll frame. If the stage 1 frame-time check shows jank,
    cache a `StaticLayout` per block, keyed by text, box size and selection.
    Measure first.

```kotlin
// option C1 — handoff of a gesture that started on a box
internal class WebGpuOverlayHost(context: Context) : FrameLayout(context) {
    var reader: () -> View? = { null }               // the content frame's ComposeView
    private var down: MotionEvent? = null
    private var handedOff = false
    override fun onInterceptTouchEvent(e: MotionEvent): Boolean = when (e.actionMasked) {
        MotionEvent.ACTION_DOWN -> { down?.recycle(); down = MotionEvent.obtain(e); handedOff = false; false }
        MotionEvent.ACTION_POINTER_DOWN -> true                          // pinch started on a box
        MotionEvent.ACTION_MOVE -> beyondTouchSlop(e)                    // drag started on a box
        else -> false
    }
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) return false      // no box claimed it: falls through
        val target = reader() ?: return false
        if (!handedOff) { down?.let(target::dispatchTouchEvent); handedOff = true }
        target.dispatchTouchEvent(e)
        return true
    }
}

class WebGpuPageCoordinates(private val info: PagePlacementInfo, private val origin: PointF) : PageCoordinates {
    override val sourceWidth get() = info.imageWidth
    override val sourceHeight get() = info.imageHeight
    override fun sourceToView(x: Float, y: Float) = PointF(
        origin.x + info.left + info.pxPerImagePx * (x - info.cropLeft),
        origin.y + info.top + info.pxPerImagePx * (y - info.cropTop),
    )
    override fun viewToSource(x: Float, y: Float) = PointF(
        info.cropLeft + (x - origin.x - info.left) / info.pxPerImagePx,
        info.cropTop + (y - origin.y - info.top) / info.pxPerImagePx,
    )
}
```

### Options (Part 2), to decide when it is picked up

- **A. Overlay structure.**
  - **A1 (recommended):** one view per visible page. It reuses the overlay and
    binder unchanged, with the same code paths as classic.
  - **A2:** one view drawing every page's blocks. That means rewriting
    `TranslationOverlayView`'s hit-testing and callbacks for N pages, which risks
    classic.
- **B. Sync loop.**
  - **B1 (recommended):** `Choreographer`. It is the library's own pattern, and
    plain View code.
  - **B2:** a Compose `withFrameNanos` loop in a second ComposeView over the
    reader. Whether unconsumed touches fall through to the sibling depends on
    Compose internals.
  - **B3:** wrap `onViewport` / `onInvalidate`. Rejected: `onViewport` fires only
    while flinging or panning, `attach()` replaces `onInvalidate`, and Mihon owns
    both.
- **C. A gesture that starts on a box.**
  - **C1 (recommended):** handoff (sketch above).
  - **C2:** accept that a drag on a box does nothing.
  - **C3:** wrap Mihon's `onTap`. Rejected: taps would wait for the double-tap
    timeout, and it replaces a lambda Mihon assigns.
- **E. Noticing a viewer change.**
  - **E1 (recommended):** check `currentViewer()` each tick, and tick every
    500 ms while anything is cached for the loaded chapters.
  - **E2:** one call-out in `ReaderActivity.updateViewer()`. Upstream edit;
    fallback only.
- **F. Continuous jump slide-in** (`slideOffset` is private).
  - **F1 (recommended):** hide overlays for about 350 ms when `currentPage`
    changes to anything other than the old page's `next` or `prev`. Measure the
    value.
  - **F2:** accept it.
- **G. Dev-only geometry outline.** A debug toggle in the fork's devlog section
  that outlines every mapped page rect. It makes the post-upgrade re-check take
  seconds. Recommended.
- **Upstream fallbacks**, each needing approval first:
  - E2;
  - `WebGpuViewer.viewerPageFor` `protected` → `internal`, if the `.next` walk
    turns out not to match what the library draws.

### Acceptance criteria (Part 2), per stage

Besides Part 1's checks (which keep passing):

- **Stage 1, strip:**
  - boxes stay pinned through slow and fast scroll and fling across 10+
    screens, pinch (including min width 50%), and horizontal pan;
  - crop borders toggled with an overlay showing;
  - the gap never holds a box;
  - no misplaced boxes during a slider jump;
  - tap box, word pick, edit, ↻, ✕ (and ✕ persists after scrolling away and
    back);
  - drag and pinch starting on a box scroll and zoom;
  - the panel hides after about a third of a screen of scrolling;
  - a classic-made overlay appears in WebGPU and the reverse, but a split
    half's does not;
  - rotation re-aligns;
  - about 10 boxes while flinging: no visible jank.
- **Stage 2, paged:**
  - pinned through zoom, pan, navigate-to-pan and landscape zoom;
  - hidden during every transition type and restored on settle;
  - crop × crop-instead-of-zoom; R2L and vertical; cutout modes.
- **Stage 3, spreads:**
  - pinned on both sides, including unequal heights;
  - a lone side off the seam;
  - the partner decoding late (spread rebuilt);
  - dual "wide" while rotating portrait ↔ landscape;
  - hidden during turns between spreads.

---

## What to re-check on every webgpuviewer or imagedecoder bump

This applies to Part 1 already, since its selection mapping uses the same
formulas. The Part 1 change adds the list to `processes/sync-with-upstream.md`.
Re-run `WebGpuGeometryTest`, then the device checklists. The formulas match the
library only if everything below still holds.

1. **Public API still public:**
   - `ImageViewerState`: `width`, `height`, `pageOffset`;
   - `ImageViewerContinuousState`: `scale`, `offsetX`, `scrollY`,
     `getPageHeight`, `getPageSlotHeight`, `cropBorders`, `pageGap`;
   - `ImagePage`: `x`, `y`, `scale`, `width`, `height`, `isDecoded`,
     `isPlaceholder`;
   - `ImageSingle.image`;
   - `Image`: `width`, `height`, `trim`, `crop`, `x`, `y`;
   - `ImageSpread.left` / `right`;
   - `pagePlacement()`;
   - `WebGpuRenderer.offsetX` / `offsetY`.

   Quick check: `javap` on the new AAR from the Gradle cache.
2. **Semantics:**
   - the `pagePlacement` formula;
   - `screenPlacement` (continuous: anchor, slot walk, rounding, pages ≥ 0
     only);
   - crop centring (`Image.offsetX`);
   - `sideScale` / `sideTransform`;
   - `ComposePageHost.SETTLED = 0.002`;
   - `Compose` still a subclass of `ImageSingle`;
   - `getPage(0)` is the page at the viewport top;
   - `onPageChange` is still called under `scrollLock`;
   - `Image.x` / `y` are still 0 for Mihon.

   Read `ComposePageHost.kt` first: the library's own overlay solves the same
   problem, and whatever change it needed, we need too.
3. **Surface:** still a `SurfaceView` sized `W×H`. A move to `TextureView`
   breaks the lookup.
4. **Mihon side** (`WebGpuViewer.kt`, on each Mihon merge):
   - `currentPage` is public and the spread anchor. A partner can be current
     after a rotation into dual mode; `WebGpuLayout` then takes `prev` as the
     anchor, under the same test as `getSpreadAnchor`, which needs the
     `internal` `ViewerReaderPage.spreadPosition` and `SpreadPosition`;
   - `fetchPage(n)` is a walk of `.next`;
   - the partner is `anchor.next`;
   - crop/trim rules: crop only when paged and not dual; no trim for dual or
     animated;
   - pages are decoded from the raw stream (no split or rotate);
   - the viewer content is padded by window insets.
5. **imagedecoder:**
   - EXIF orientation is still applied to `decodeNext()`, and region decode is
     in the same space;
   - still no automatic downsampling.

   Device check: the EXIF test page.
