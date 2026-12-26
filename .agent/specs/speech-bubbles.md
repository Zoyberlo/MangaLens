# Spec: speech bubbles: detect, group and draw by bubble

- **Status:** built 2026-12-21, text layout by shape, second search and split
  shapes 2026-12-22, awaiting owner review on the device
- **Date:** 2026-12-21
- **Touches:** [`features/translate.md`](../context/features/translate.md),
  [`defects.md`](../context/defects.md) (DEF-15),
  [`decisions.md`](../context/decisions.md) ("Speech bubbles are found by
  flood fill, before any model"),
  [`translation-regression-set.md`](./translation-regression-set.md) (the
  fixtures carry the bubble data)

## Problem / goal

Lines were grouped by growing a block's box and joining whatever it reached
(DEF-15): on page 6 one box swallowed eleven bubbles, and on Kaze page 8 three
bubbles became one sentence. The translation box then covered only the OCR'd
text (`8f6e26a11`), so in narrow lettering the text came out tiny and the
English showed through and round its edges. A bubble's white inside holds no
art: knowing the bubble lets the grouping stop at its outline, and lets the
translation use the whole inside, painted over.

## Scope

In:
- The classic readers (paged and long strip). The WebGPU reader passes no
  bubbles (`PageTranslator.translateRegion(..., bubbles = false)`).
- Detection by flood fill on the page's own pixels: no model, no OpenCV.
- Grouping: lines in one bubble are one block; lines outside bubbles join box to
  box.
- Drawing: the bubble painted opaque, the text laid out to its shape; outside
  bubbles an opaque box with a margin.
- The debug view draws each bubble and its inner rectangle.

Out: the hyphen rejoin, crop widening, a model that finds bubbles, the
recognizer A/B; text on art still gets a box, not inpainting (on a plain ground
the letters are painted out and there is no box, 2026-12-22).

## Requirements

1. Detection runs at recognition time on the padded region the recognizer
   read, as pure Kotlin over grey levels (`Luma`), so the JVM tests run it on
   the local page images and skip without them.
2. A line's bubble is the light area its box's background floods to. A fill that
   reaches the region's edge, passes 30 line sizes squared, covers more than 40
   times its text's box, or encloses art (over 5% of its inside neither fill nor
   near a line) has leaked. `BubbleSearch` then looks again (added 2026-12-22):
   letters erased, gaps in the outline closed by a growing ball, the first region
   that passes its tests is the shape. Its rules are in the code, each named; why
   in `decisions.md`. What neither finds is tried two more ways: the parts of a
   fill that a sound ties together (2026-12-25), and the outline alone, by rays
   from the text's middle (`OutlineRays`, 2026-12-26).
3. Lines whose fills meet share a bubble, unless the fill is two bubbles drawn
   joined: two groups of lines are cut apart when the widest path between them
   is under 0.88 of the narrower part's own width.
4. A bubble's text is near its centre (within 0.25 of its size) or it is a
   panel's background, not a bubble. Its rows fit inside it: text over 1.2×
   as tall as the shape's inner rectangle runs across the shape (the white of
   a sound effect's letter), not a bubble (added 2026-12-22).
5. Lines in different bubbles, or one in a bubble and one not, are never one
   block. Lines in one shape join down a column, then along a row: bubbles drawn
   joined are several blocks (2026-12-22), and each gets the part of the shape
   nearest to its text (`BubbleParts`).
6. Lines outside bubbles join pairwise (union-find over the original boxes, never
   a grown box) when heights are within 1.6×, they share an axis (left, centre
   or right within a line), the gap is under 0.9 of a line (or a word on one
   row), and no line of ink crosses the gap.
7. In a bubble the overlay paints the shape (pulled in 2 px) opaque, white or the
   colour of its ground (white text on a dark one, 2026-12-22), and
   lays the text out to the shape row by row, each line as wide as the shape
   at its height (2026-12-22; before that, in the inner rectangle), up to 1.8×
   the original's capitals or 10 sp. What is drawn in the shape stays, and the
   text keeps off it (`Drawings`). Outside bubbles: no box where the ground is
   plain (`PlainGrounds`), else the text's box, opaque, grown by 0.2 of a line, turned along a text that leans; a vertical column's text
   runs bottom to top like the original. No block covers another's text
   (`decisions.md`).
8. Selection (showing the original), hit testing and the ✕/+ buttons work on the
   drawn area.
9. The fixtures record the detector's output, so CI replays the grouping
   without the images. That data is a cache of the detector, not truth
   (the coordinator's conditions, 2026-12-21):
   - it carries `bubbleVersion`, and the replay refuses any other than
     `BubbleDetector.VERSION`;
   - a change to the detector bumps the version and rewrites the data from the
     local images (`-PtranslationRefresh`) in the same commit;
   - where a page image is here, the scores use the data recomputed from it,
     and a test fails if the stored data differs from that recompute;
   - shapes stay compact: polygons, not spans (see Design).

## Design

```kotlin
// BubbleDetector.kt (pure)
class Luma(left, top, width, height, values: ByteArray)  // grey levels, full-image coordinates
data class BubbleShape(val outline: List<Int>, val inner: TextBox, val second: Boolean)  // x,y pairs; text rectangle
data class PageInk(val bubbles: List<BubbleShape>, val bubbleOf: List<Int?>, val inkBetween: Set<Pair<Int, Int>>)
object BubbleDetector { fun detect(luma: Luma, lines: List<TextBox>): PageInk }

// OcrLayout.kt
fun layOut(lines, language, selection, ink: PageInk = PageInk.NONE): SelectionLayout
fun canJoin(a: TextBox, b: TextBox): Boolean   // requirement 6 without the ink

// TranslationModels.kt: carried from recognition to the overlay
data class TranslatedBlock(..., val bubble: BubbleShape? = null, val lettering: Int = 0, val ground: Int? = null)
```

The steps of `detect`:
- binarize at grey 200;
- seed from each line box's light pixels when the ring just outside the box
  (other boxes skipped) is at least 45% light;
- fill 4-connected;
- drop leaks (requirement 2);
- fill each kept fill's enclosed holes into a solid;
- give a line with no fill of its own to the solid enclosing its centre;
- split joined bubbles with a 3-4 chamfer distance transform and a widest-path
  union-find;
- erode by 2 px and keep the largest piece;
- take in the letters of its own lines that touch the bubble's outline: the fill
  goes round them, and they would stay on the page beside the translation. Only
  pixels with the piece above and below them, at least a quarter of the line's box,
  and mostly light (a drawing in the way is dark);
- trace the outline (Moore) and simplify it (Douglas-Peucker, 1 px);
- take the largest rectangle of the mask (histogram stack);
- test the ink between line pairs outside bubbles: a chain of pixels unlike the
  lines' backgrounds crossing the facing gap.

Device: `PageTranslator` decodes the padded region once more after recognition
(`Bitmap.getPixels` row by row into `Luma`), runs the detector, logs
`Bubbles: n for m lines, x ms`, and hands the `PageInk` to `layOut` and the
trace.

Fixtures: `TranslationTrace` gains `bubbleVersion`, `bubbles`, `bubbleOf`,
`inkBetween` (written by `withInk`, on the device and in the tests alike), and
`ExpectedBlock` a hand-written `bubble` marker (in a speech bubble or a closed
light box). `BubblePagesTest` reports the detector against the markers.
`RegressionSet.fixtures` swaps in the bubble data recomputed from each local
page image (`recomputedInk`), and the report's first line says on how many
pages it did.

Size: the 23 fixtures grew from 106.8 to 140.3 KiB, 32.2 KiB of it bubble
data: 110 polygons of 27 points on average (5,894 numbers). The same shapes as
spans would take 62,568 numbers at full size and 15,926 on a 4× downscaled
grid, so the polygon stays. Simplifying the stored polygons at 2 px instead of
1 px would cut them to 3,962 numbers; not done, since the replay reads only
`bubbleOf` and `inkBetween`, and one shape for the app and the fixture keeps
the stale check exact.

Upstream files: none. Preferences, strings, dependencies: none.

## Acceptance criteria

- [x] `BubbleDetectorTest` (drawn pages) and `BubblePagesTest` (local pages) pass
- [x] Grouping on the set: 113/191 before, 173/191 after; no block fails without
      a marker
- [ ] Before and after screenshots on the device: page 25 paged, long strip and
      zoomed; page 6; a Kaze page; a Hero strip piece
- [ ] Fill time per page on the device reported; stop if clearly over 1 s
- [ ] The gate in `processes/verify.md` passes

## Open questions

- The owner judges the look on the device (white bubble, text in the inner
  rectangle).
- Misses: see the detector report in `defects.md` DEF-15. With 111 of 112 found, a
  model detector (ascon-bubble, ogkalu) has little left to win.
