# Design decisions — the "why"

Intentional, non-obvious choices in the fork. They look like bugs or clutter if you
don't know the reason — **do not "clean them up"** without understanding the
trade-off. If you change one, update this file.

## Manual selection instead of automatic page translation

**What:** There is no "translate every page" toggle. The user drags a rect and only
that area is translated.
**Why:** The first implementation did translate every page automatically. In
practice it burned network and battery on pages the reader never looked at, and
whole-page OCR on a downsampled image was *less* accurate than region OCR at full
resolution. The user asked for it to be removed.
**Don't:** Re-add a background per-page pipeline without agreeing it first. The
plumbing that made it possible (page cache, per-page keys) was deleted deliberately.

## Vocabulary saving was built, then removed

**What:** There is no way to save words. `VocabularyStore`, the Saved words
screen, known-word highlighting and the words-app deep-link bridge all existed
and were deleted (see `git log -- app/src/main/java/mihon/feature/translate`).
**Why:** The owner's call after using it: people reach for this app to *read*
with easy translation, not to build a study deck, and nobody revisits saved
words. Keeping a half-used feature meant extra buttons on every bubble.
**Don't:** Re-add saving without agreeing it first — the panel is intentionally
a read-only lookup. The code is recoverable from git history if that changes.

## Per-ABI release APKs, ARM only

**What:** `ndk.abiFilters` keeps `arm64-v8a` + `armeabi-v7a` only. ABI splits
are **off by default** and turned on by `-Psplit-abis`, which the tag workflow
passes; a universal APK is always built alongside the per-ABI ones.

Measured on this branch, signed release build (**not** what the v1.0.2 tag
shipped — that predates PaddleOCR and its arm64 APK was 39 MB):

| APK | size |
| --- | --- |
| `arm64-v8a` | 65.0 MB |
| `armeabi-v7a` | 52.8 MB |
| universal | 93.5 MB |

**Why:** Splitting was not worth it while the app was 55 MB, but ONNX Runtime
took the native payload to 69 MB across the two ABIs — over 70% of the APK —
and every phone was downloading the half it cannot run. The updater already
picked assets per ABI (`ReleaseServiceImpl.downloadLinkFor`), so this cost
nothing on the client. Splits stay off for the dev loop and for a local release
smoke test, where a second and third APK are pure packaging time.

The universal build is still published: it is the one to hand someone directly,
and it is what `downloadLinkFor` falls back to for an ABI no split was built
for. **No per-ABI `versionCode` offset** — that exists for Play's multi-APK
ordering, and distinct codes would only make sideloading between ABIs refuse.

32-bit ARM is kept deliberately: the owner values old-phone support, and now it
costs those users nothing.

**Don't:** Drop `armeabi-v7a` to save size, or rename release assets without
running `:data:testDebugUnitTest` — `ReleaseAssetSelectionTest` is the only
thing tying the workflow's file names to the updater's matcher. Use `-Pall-abis`
when an x86 emulator is genuinely needed (it implies `-Psplit-abis`).

## A fork, not a Mihon extension

**What:** The feature is compiled into the app.
**Why:** Mihon extensions are *content sources* — they implement a catalog API and
have no hooks into the reader UI. There is no way for an extension to draw over a
page or intercept rendering.
**Don't:** Try to repackage this as an extension; it would require inventing a UI
plugin system first.

## `applicationId` changed, package names untouched

**What:** `applicationId = "app.mihon.tl"`, but the namespace stays
`eu.kanade.tachiyomi`.
**Why:** A different `applicationId` lets the fork install alongside official Mihon.
Renaming packages would touch every file in the repo and conflict with every
upstream merge, for no user-visible benefit.

## OCR runs on a padded region, results filtered by the original selection

**What:** `PageTranslator.translateRegion()` insets the selection by −35% before
decoding, then keeps blocks that intersect the *unpadded* rect.
**Why:** Users select bubbles roughly. Without padding, a selection cutting through
a line makes ML Kit see half-words; without the filter afterwards, a padded region
would pull in neighbouring bubbles.
**Don't:** Drop either half — they only work as a pair.

**One band for a screen of a strip** (2026-12-25): a screen at 720 px wide is 1560 rows, and with 35% more above and below 2652, just over the
2560 of a band. The second band began below the selection: ML Kit and the decoder ran twice for nothing. So where the
padded region would be too high for one band and the selection is not, the padding above and below shrinks to what fits, but not under 48 px.

## What is off the selection is not read

**What** (2026-12-23, `SelectionReach`): in the padding round a selection only those lines
are read that may belong to a block it touches: from a line in the selection to any
within two and a half line heights above or below it, or beside it, and so on. The others keep
ML Kit's reading. The second, slower bubble search leaves them out too.
**Why:** "Translate whole screen" in a long strip selects the screen, and 35% above and
below is read with it. On 485 screens of 107 strips that is 28% of all lines, whose blocks are
then dropped as outside the selection.
**The lines stay in the list,** unread, for the bubbles and the layout to see all that is
there. So the blocks shown are the same to the pixel on all 485 screens. **Don't** drop them:
their letters would count as ink, and a bubble they share with a line on the screen
would keep them as a drawing.
**2.5 line heights,** as the layout joins rows of one bubble up to 2.2 apart.

## 60 blocks a selection, not 24

**What** (2026-12-23): `OcrLayout.MAX_BLOCKS_PER_SELECTION` was 24. A manhua page with 27
texts lost three of them, without a word to the user.
**Why it was 24:** each block was a request of its own to Google then. They go in
batches now, so 60 cost a request or two more. The cap stays against a page of noise.
**Price:** when Google fails, each block is asked of Lingva and MyMemory alone, and more
of them take longer.

## Adjacent OCR lines are grouped before translating, line to line

**What:** `OcrLayout.cluster` (through `layOut`) groups the recognized lines
into blocks and joins their text. Lines in one speech bubble are one block;
lines in different bubbles never join. Lines outside bubbles join by
union-find over pairs of the original line boxes (`canJoin`: heights within
1.6×, a shared axis, under 0.9 of a line apart, no ink between).
**Why:** ML Kit returns one block per *line* for comic lettering. Translating lines
separately produced garbage ("HE DIDN'T" → "ВІН НІ"). One bubble must reach the
translator as one sentence. The joining used to compare growing block boxes,
with a tolerance from the block's height (`shouldMerge`). A block two lines
tall then reached a column 38 px away, and one box swallowed eleven bubbles
on page 6 (DEF-15). Pairs of lines can't snowball: a block is only as wide as
its lines' own reach.
**Three rows evenly spaced** on one axis are one text whatever their gaps
(2026-12-23, `evenRows`): ML Kit's boxes of one lettering may be 12 px tall and 20,
which cut a caption of eight rows, 24 px from each to the next, into four blocks
(*Mieruko-chan* p8). The rows' middles are not misled.
**On one row, half a line or more apart,** two pieces are joined only when one of them
has no rows of its own above or below; else they are two columns. Of 74 recorded
pages of other titles the two rules change that caption only, on the 179 they join
one sentence that was in two blocks, and the set gains one block (186 of 191).
**In a bubble** a word alone beside a column is no piece of its row when the column's
other rows stand on the axis of its own row and not on that of the two together
(2026-12-23, `standsBeside`): "SEE?" beside "SHE'S CRYING, JUST AS I EXPECTED".
**A sentence goes on in the block under it** (2026-12-23, `goingOn`) when the upper block
ends without a mark and the lower starts right below, on its axis or edge. The rows were
left apart for one box that was far too tall ("IS THE | BEST!!") or in a false bubble
("danger- | ous."). Over a bubble's edge or ink only after a hyphen or a word no English
sentence ends with (`OcrText.isUnfinished`); never between two bubbles, and not in
Japanese or Chinese, where the marks are others and columns run down. Such a block has
no bubble of its own any more (`BlockGrounds`): painting the shape left the row outside
it on the page.
**Don't:** compare a grown union box again. Don't assume block order equals
reading order: a block's lines are put in reading order by row, and Japanese
columns run right to left.

## The regression set replays the app's own layout step, and holds no pixels

**What:** `OcrLayout.layOut` is the whole pure step from recognized lines to the
blocks translated (dedupe, merge, the selection and letters filters, the cap).
`PageTranslator` calls it, and `TranslationFixtureTest` replays it on captured
pages (`specs/translation-regression-set.md`). The fixtures in
`app/src/test/resources/translation-fixtures/` hold boxes and text only; the
page images stay in `app/src/test/translation-pages/`, ignored by its own
`.gitignore`.
**Why:** a replay that copied the pipeline would score code the app no longer
runs the moment either side changed. The repo is public and the pages are other
people's work. The folder's own `.gitignore` keeps upstream's root one untouched.
**Don't:** inline the filters back into `PageTranslator` (the replay stops
covering them), or commit a page image. A `knownFailure` block the report says
passes now has had its defect fixed: remove the marker, don't ignore it.

## The translation score: references outside git, live runs only through an init script

**What:** the regression set also scores the Ukrainian (chrF++, `TranslationScore`,
`specs/translation-regression-set.md`). The references and the stored provider
answers sit in the gitignored `app/src/test/translation-pages/`. Both sides are
lowercased before scoring. `LiveTranslationRun` asks the network only when the
system property `translation.live` is set, and only
`app/src/test/translation-live.init.gradle.kts` sets it.
**Why:** the references translate other people's text, like the images. The app
sends caps lettering in sentence case, so case would score the reference's
spelling, not the translation. Unit tests get no `-D` from the Gradle command
line, and forwarding one means editing upstream's `gradle/build-logic`; the init
script keeps the switch out of the build, so neither the gate nor CI can reach
the network by accident.
**Don't:** forward `translation.live` from the build scripts, make the live run
part of the gate, or fail the build on a chrF++ threshold before the owner has
reviewed the references. The init script's action must refer to nothing of the
script itself: the build runs with isolated projects and the configuration
cache, which refuse `allprojects` and cannot store a script reference.

## In the translation pipeline, accuracy comes first, then speed; size matters little

**What:** the owner's rule (2026-12-21). A model or method is chosen by its
accuracy on the regression set (`specs/translation-regression-set.md`); speed
decides only between options about equally accurate. One that is more
accurate but makes a page clearly slower (about 1 s more) goes to the owner.
APK size counts for little.
**Why:** the owner's priority for this feature. It undoes the size argument
against a PaddleOCR detector ("Three times the size for the privilege",
`deferred-work.md`): size now ranks last.
**Don't:** turn down a more accurate model for its size, pick a faster one
without the set's score, or ship a change that adds about a second to a page
without asking the owner.

## The dictionary repair leaves split halves, hyphens and repeated sounds alone

(Only for the ML Kit engine since 2026-12-22; see "English lines: three
readers".)

**What:** `OcrText.repairLetterConfusions` skips a token ending in a hyphen,
the token after one, a token with a hyphen inside, and a token repeated in the
block. It splits "I" off only before a closed list of words (`WORDS_AFTER_I`).
**Why:** the word list holds ~370k entries, with a "word" one letter away
from almost any short fragment: "RELA- TION-" became "RELAY- STION-", "DORO"
became "DORA", "IAM" became "EAM" (DEF-19). The halves must stay as read for a
later rejoin. A misreading does not repeat letter for letter in one bubble; a
sound effect does. Splitting "I" off any lexicon word would turn "IGOR" into
"I GOR".
**Don't:** check the word list for the split instead of `WORDS_AFTER_I`, or
narrow the repeat rule to adjacent tokens: any repeat in the block is the rule
agreed for DEF-19.

## English lines: three readers, and a vote word by word

**What:** `LineReader` reads every line PaddleOCR's and ML Kit's way, asks a
second model (OpenOCRv2, CTC int8) about a line where the two differ or a word
is not common, and `WordVote` then chooses each word: by the exact probability
both models give the whole line with it, less what the words cost, plus a bonus
per reader that has the same word.
**Why:** no reader is right everywhere, and none is wrong everywhere in the same
line. On the regression set's 191 blocks, every word right (2026-12-22, the
app's own code): PaddleOCR alone 149; OpenOCRv2's whole line in place of the
doubtful ones 166; this 179, 186 with the rows ML Kit misses, and 187 with the
second finder (below). On 53 pages of 20 titles nothing was tuned on: 1,366 of
1,373 hand-checked lines. The weights hardly matter: on the PC every variant tried
stayed within 3 blocks and 2 lines.
- **Two word lists.** `english_words.txt` holds "andi", "zo" and "astone", so it
  calls a garble a word. `common_words.txt` (SCOWL to size 60) costs nothing, a
  word only the big list has a little, an unknown one a lot. A name all readers
  agree on still wins.
- **Lost spaces** come back where the model gave one 5% or more: at a real one
  it gives 16 to 45%, inside a word at most 1.5%.
- **Lines that lean** by 3° or more are cut out along ML Kit's corner points and
  laid flat. That covers columns too, which PaddleOCR used to answer with "1"
  (DEF-18); the rule that kept ML Kit's reading of them is gone.
- **A line ML Kit cut in two is joined first** (`joinHalves`): two boxes on one
  row that overlap. Read apart, each crop takes in letters of the other ("DIDN'T
  DN'T HE" on *Kaze* p11, only on the MI 9). Boxes that merely stand close are two
  lines.
- **A mark stuck between two words** ("AS.WELL?") sends a line to the second
  model: the words count as common, but the translator takes the stop for a
  sentence's end.
- **Ink a box misses** (`MissedInk`): ML Kit cuts ends off ("INVOLVED" →
  "OLVED"), drops a lone "I" and passes over short rows. Letter-sized pieces on an
  even ground beside a line widen it, or make a line of their own. Dark ones are
  looked for twice, the second time on coloured grounds. Letters the crop already
  reached were read without it: the box takes them in all the same, or the bubble
  search takes them for ink and draws the shape round them (a line's first "A"
  stayed visible beside its translation). It runs before the
  bubbles and the grouping, which then see the whole line.
- **Marks alone in a row** (2026-12-26, `RowSearch.marksOf`): "!?" under "WHAT". ML Kit finds four such rows of five; the fifth
  stood beside the answer, which had no question in it. `MissedInk` has the strokes but not the dots, too small for letters, and
  without them both models read "17" or "12". So a short row under a line that reads as no word is read once more with 0.45 of its height below
  it, and taken when both see the same marks and the first is 90% sure. On 1,064 pages 8 rows, all right, and no other line changed.
  **Only a row that reads as two signs or more** is asked about again: all 8 did, and of the 205 rows once asked 181 did not; asking took 40 ms on a page that had one.
- **Where the second model is not asked:** a line PaddleOCR is 99% sure of (98.5% until 2026-12-25) when
  ML Kit reads the same words, a new row it is as sure of when all words are known,
  a piece of the page it can make nothing of, a line about to be read again wider.
  Of 122 such lines ML Kit agreed on, the second changed no word; of 48 sure rows it
  changed 4, two of them for the worse. Under 98.5% it still repairs spaces and "l"
  for "I" (6 of 75), so don't lower it. A line with an unknown word that falls into
  frequent ones ("GOHOME") is asked about however sure PaddleOCR is: both
  models read it as one word, and only the vote, which needs both, puts the space
  back. Six letters or more: shorter names fall apart by chance ("HO WE"), but for
  an "I" and one frequent word ("IWAS").
- **"PM" gives way to one reader's "I'M"** ("PLL", "PVE" and "PD" likewise): the
  apostrophe closes the I to a P for two readers of three, and "PM" is a word.
- **A new row has to prove it is text** (`RowSearch.accepts`): 85% sure, or 60%
  when both models read the same words; no unknown word and a common one. One
  letter alone counts only between two lines and only as "I" or "a", whether its ink
  or the second finder brought it.
- **A scrap of a row is read again as wide as its neighbours** (`RowSearch`).
  ML Kit skips whole rows of small captions, and the ink search brings back
  scraps ("THE", "OF TI") that look like noise. Both models read such a row
  without a mistake once they get all of it, so the wide reading is taken only
  when they agree. A line of real words on the same row is left alone.
- **"TION!!" is a word after "PROVOCA-":** a row that ends a word broken in the
  line above needs no other proof.
- **Ink of the drawing** still reads as words now and then ("LOAD / SAVE" on a
  charm on *World God* page 9). A block outside bubbles is dropped when on every
  one of its lines no two of the three readers have the same letters and neither
  model is 80% sure (`ReadLine.isDoubtful`). All three conditions are needed: a
  strange line in a block with better ones is usually real.
- **The dictionary repair is off for these lines.** After the vote it helped no
  block and would have broken 18 right lines of the new pages, all names and
  sounds ("SAMA" → "SOMA", "EIN" → "EEN"). It stays for the ML Kit engine.

**The second model:**
- Its answer is held to English characters before the best is picked: it knows
  19,685, and a doubtful letter would come out as a look-alike.
- The resize copies Pillow's bicubic filter to the bit (`Pixels`): the model was
  measured on it. `Bitmap.scale` skips pixels when it shrinks.
- Up to 8 lines go through together, up to a third faster. The int8 model scales
  its numbers by the whole batch, so a line can read a little differently with
  other neighbours (5 of 638).
- On the processor it loads when a page's reading starts and only if that page needs it there: a line too long for the
  graphics chip (151 of 847 pages have one), or no chip.

**Cost** (the times since are under "A second finder of lines helps ML Kit") on
the MI 9, debug build, median page against the build before the second model:
*World God* p6 2.7 → 4.6 s, p25 2.3 → 3.2 s, *Kaze* p8 1.6 → 2.1 s, p10 2.0 → 2.8 s.
Nearly all of it is the two models; the vote takes 6 ms and
the ink search 50 to 200. The APK grew by 20 MB. The rows ML Kit misses add 45 to
700 ms a page, 1.5 s on the cover (page 2) with its many scraps.
**ONNX Runtime's memory arena is off** for both models (`lineReaderOptions`):
every line has another width, and the arena kept the largest buffer of each. Off,
the app holds about 440 MB after four pages instead of 650, for at most 5% more
time. Four threads instead of eight gained nothing.
**Threads,** measured on the MI 9 (2026-12-22), ms a line at widths 128 / 256 / 640:
PaddleOCR with four threads on one line 19 / 34 / 86, four lines at once with one
each 10 / 19 / 50. So a page's lines are read four at once, the longest first, and
a single line by a second session with four threads (`PaddleReader`). OpenOCRv2
gains nothing from it: its time goes into attention over 1,280 tokens. Cutting its
19,685 characters to our 102 gains 3 to 7%. Turning off the threads' spinning made a
page 10% slower, ONNX Runtime's dynamic block size gained nothing.
**Don't:** go back to taking one reader's whole line, or trust a word because the
big list has it. Don't let unmasked characters in, or read the second model's
scores through `OnnxTensor.value`: a batch has 20 MB of them, and the pinned
buffer is there to avoid two copies. Don't turn the repair back on after the
vote without scoring it on the new pages.

## A second finder of lines helps ML Kit, and does not replace it

**What** (2026-12-22): PP-OCRv6's small detector runs beside ML Kit on English pages
(`PaddleTextDetector`). A region of it with less than 30% under ML Kit's lines is
read, and becomes a line if it passes the same test as a row found by its ink. A
region that reaches further than a scrap says how far to read it again.
**Why a helper:** on 126 fresh pages with 2,408 lines it finds 17 that ML Kit with
our ink search misses, and misses 5 that those find. Alone it gives 166 of the
set's 191 blocks against 186: it melts tight rows into one and cuts narrow
columns into words. It is what found "WHAT" of an outlined "WHAT THE" (*World God*
p25), and the whole third row of the caption on p2.
**Why not the one tuned on manga** (`Kellenok/PP-OCRv6_manga`): better alone, but
beside ML Kit it adds 12 lines, not 17, and takes Korean and Japanese sound
effects for words. The tiny official one adds 15 at half the time.
- **The region is not the line's box.** It reaches past the letters by 0.15 of its
  height on every side. `textBox`, without that, is what the grouping, the bubble
  search and the 30% rule get: measured on the region itself, "IS" on *World God*
  p36 lay 29% under its own line, and came out double.
- **Pieces the detector has as one line may be joined** though each is real words
  ("HIS" and "NAME IS KEIMA KATSURAGI…"), which the row search otherwise takes for two
  texts side by side. Names no list knows pass when the whole has exactly the
  letters of the pieces.
- **A scrap is cut out as its region leans,** and the row's box ends where the
  region's letters do. As wide as the lines round it, the box took a piece of the
  bubble's outline, and the bubble lost its shape (DEF-24).
- **Nothing is enlarged for it** (`RegionReader`). Scaled up to 1280 px of height, a
  few lines selected by hand took 0.9 s, as long as a page, and found nothing more;
  now 0.1 s.
- **On long strips it looks at 400 px of width** (2026-12-23, `RegionReader.STRIP_WIDTH`; an
  image over twice as high as wide). It was left off there after 36 strips, where it
  added one line; on 103 it adds some 25 texts ML Kit misses, among them whole bubbles
  ("HOW DO YOU FEEL?", "HEY!", "PHEW") and English sound effects, which are left alone
  (below). (Counted on whole strips on the PC. On the phone's screens ML Kit finds some
  of these by itself, "HOW DO YOU FEEL?" among them.) Of 320, 400, 480 px and full size
  400 finds the most text and the least that is none, at a quarter of the time of full size. The scale is the strip's,
  whatever piece of it is read, and only the selection and a tenth of its height above
  and below are looked at. A strip cut into slices is no strip to it, but pages.
- **"of" and "or" alone are Korean** (`RowSearch.isOtherScript`): so both recognizers read
  a circle with a stroke or two. Not taken from the finder where no line is above or
  below and no mark follows. **Don't** go by the number of letters instead, nor add
  "oh": that lost "HI", "TAP" and "OH" on pages.
- **On a strip a sound effect stays on the drawing** (2026-12-23,
  `OcrLayout.SOUND_ON_THE_DRAWING`): one word, said once or more, outside a bubble, with
  no mark after it, that only the second finder has. Before the finder looked at strips
  nothing was painted there either. "GRIT", "DROP" and "GLOW" are lettered over
  coloured art, and a white box hid more than it told; "GRIT" also came back as "a grain
  of sand". "PHEW" in its bubble, "HEY!" and what ML Kit finds are translated. Since
  2026-12-24 this is only a part of "Sounds drawn over the art stay" (below).
- **It says where ML Kit's lines end** (2026-12-23, `RegionFit`, before the missed rows):
  - A box that cuts through a letter is read again as wide as its region, where that goes
    0.3 of a line further: "ne..." was "me...", ".-..." was "M-...". Taken when both
    recognizers agree and no word gets dearer.
  - One line that is two regions at two heights, at two slants or each on the axis of its
    own text is two, if the letters stay the same: "CLICK | OF SIGHT...", "BONK! | earth-",
    "THERE | PEOPLE".
  - A box 1.4 times as tall as its letters is trimmed where it nearly touches the next
    row, which it then seemed to share; also one ML Kit leans up to 8° whose region is
    level. **Don't** trim every tall box: letters 9 px tall
    have a region 3 px off, and *World God* p2 lost a block.
  - **Cost:** nothing on most of 386 pages. The cut lines of a page are read all at once:
    one by one they took 0.12 s for three. MI 9, a debug build, medians before → after, old
    and new build by turns: *Kagurabachi* p9 2.07 → 2.15 s, *SPY x FAMILY* p7 1.65 → 1.72,
    *Inkya Joshi* p7, one of the dearest, 4.60 → 4.76, the page with the most cut lines
    (ten) 5.67 both. The phone gets slower as it warms up: the same build differed by
    0.3 s from one hour to the next, so compare builds only by turns, and in mirrored order.
- **An "I" or "A" alone over the middle of a text's first line is a row** (`mayBeSingle`):
  "I | KNOW." was the most frequent mistake on 128 unseen pages of 32 titles. Under the
  last line it isn't taken: there a stroke of the drawing is as likely. By its ink alone,
  with no region, only an "I" both recognizers have.
- **A row both recognizers read alike is taken without the word lists** (2026-12-23): four
  letters and more, 93% and more from each, right above or below a line: "Miinya", "pitch".
  On 650 pages no drawing was read so. Not the start of a longer word: "prope" is a piece of
  "properly". "I5" and "1S" are the same reading, "IS" (`TextSlips.lettered`), and two that
  agree are judged by the mean of both, 81% and 55% for "IS".
- **A leaning text of several rows is turned level and read once more** (2026-12-23,
  `LeaningTexts`, `LevelPiece`): the boxes of leaning rows lie over each other, and both
  finders mix them up. Two lines or more that lean alike by 5 to 60 degrees and touch, or a
  region 1.7 times as tall as the line under it, are turned level by the longest one, their
  letters enlarged to 40 px, and the second finder and the recognizers go over the piece.
  - **Taken only where it reads better** (`RowJudge.isBetter`: two more letters of known
    words, hardly any gone, none new that no word explains), or where the words are the same
    and only their order was wrong. Of 118 such texts on 752 pages 11 were better.
  - **It costs little where nothing is to be won.** Where both finders have the same rows of
    known words it isn't tried at all, a third of them; otherwise the second recognizer is
    asked only when the first has more on the level piece than the lines had, and then not
    for rows of common words the first is 93% sure of. A page without leaning texts pays
    nothing. On the MI 9 a page of eleven handwritten rows and a leaning note paid 1.5 s of
    8, half of it the second recognizer's; its log line says how long the finder took.
  - **How much of a line lies under a level row is measured by its own length and height,**
    not by a box round its turned corners: one that leans 8 degrees less than its text was
    under its row by 0.44 where 0.45 is wanted, and "minute ago" stayed "minute".
  - **A level box may be a scrap of the leaning text itself:** "I had you" of "awesome because
    I had you", or "My i doe", which no two readers read alike. Taken for level speech beside
    it, they cost a whole handwritten page its first two rows. So may a box ML Kit laid across two rows
    (2026-12-25): both readers were sure of "And let us too!", and under the rows "And let us write | in yours
    too!" lay less than half of it. A line whose words are all in the rows under it, in their order, gives way.
  - Not taken: a row of which level speech beside it has a part, a row no line had unless both
    are sure of it, and one that is flat and at the piece's upper or lower edge. "BUT Y" was half
    of "BUT YOU'RE" beyond it.
  - **A smaller lean, from 2.5 degrees, counts only where it lays two rows' boxes over each
    other** (2026-12-24), and after the larger ones, whose crooked boxes may look like it. Such
    boxes are nearly right and so are their words: every word of four letters or more has to be
    there still (`RowJudge.keepsWords`), or "Miinya" became "inya". One text of 847 pages is
    tried, and it is better: "a with 100 straw- chocolate" is "a chocolate cake with 100 straw-".
  - **The hyphen at a row's end stays from the line that had it** where the words are the same:
    on the level piece both recognizers read "100 straw", surely, and "straw-berries" is two words.
- **Where lines and regions do not go one to one, the regions are read** (2026-12-23,
  `RegionRows`): ML Kit had a box over two rows, or half a row and a scrap, "BE PO | WITH TAR".
  The better half stays, by the same measure; or the same words without the scraps that lay over
  other lines, "THAN | HAN"; or what both are sure of where letters were read twice; or one line
  parted that was two texts at two heights. **Not** where the regions cut a row in two
  themselves, "I mea | ean", nor a stammer's "Y-" or a second "bye": those stand beside
  their word, not on it.
- **What was read once is not a row** (`isLineOf`, `holdsLineOf`, `isTwiceRead`): a region or ink a
  little off a line's box brought "AH I | AH, I SAW". And a wider reading that has the words
  of the row above took in its feet: "MY UMBREL-FOR A WHILE" (`repeats`).
- **A letter read twice goes** (2026-12-24, `RowSearch.withoutDoubledLetters`): ML Kit had "I" as a
  line of its own, and the line beside it was cut out with that "I" in its margin: "I THOUGHT I |
  I WAS BETTER NOW". It goes when the two boxes touch, or when ML Kit has it not in the longer
  line, and what regions and ink bring beside a line is held to that line's ends the same way.
  Two real ones have a space between them. Of two lines of one letter each, both stay.
- **The ends of a row say what is between them** when a region runs over both, "MA" and
  "TH?" of "MACBETH?", whatever the word lists say. But not where the two are texts side by
  side, each on the axis of its own lines (`LineCuts.standApart`): one region ran over
  "IT'S FINE | THIS ON OUR", and we joined them ourselves.
- **It is paid for by what is no longer read** ("What is off the selection is not read").
  MI 9, a debug build, median of six, before and after: a screen
  with 17 lines 1.46 → 1.68 s (the selection is nearly the whole strip, so nothing is
  spared), one with 9 lines 1.33 → 1.06 s, an ordinary page 2.08 → 2.10 s.
- **How much of a leaning region lies under known lines is measured by their shapes,**
  not their boxes (`RowSearch.shareUnder`): the boxes of the lines above and below a
  leaning row cover all of it, and it was never read.
- **Two pieces of a line that was cut between two columns are never joined again**
  (`FoundLine.cutFrom`): the region runs across the gap just as ML Kit's line did.
- **Regions are read after the widening** (`MissedInk`), or a word a line was about
  to take in becomes a line of its own.
- **No old rule is gone yet.** Of the rows the ink search used to add, the detector
  now finds all but two ("HE" on *World God* p19, "HOW'D I PULL" on *Hero* p18).
- **On the regression set:** 187 of 191 blocks read right (186 before), 183 grouped
  (182), the fresh pages the same 1,366 of 1,373 lines, no new false block on the 31
  pages looked at on the phone.
- **Cost:** 0.65 s a page alone on the MI 9 (four threads, plain CPU), but it runs
  beside ML Kit and the first reading and is hardly ever waited for. Whole pages of
  the set, together with the threads above, before → after in seconds: *World God* p2
  10.0 → 9.0, p6 6.6 → 5.1, p9 5.2 → 4.6, p14 5.8 → 3.9, p20 6.7 → 5.1, p23 2.0 → 2.1,
  p25 5.2 → 3.6, the *Kaze* p10 spread 7.0 → 6.3. The APK grew by 10 MB, the
  app's memory after four pages by 35 MB (478 → 512).
**Don't:** cut a page into tiles (lines double at the seams), resize by the longer
side (a spread's small captions vanish), or put `box` where `textBox` goes.

## The models run on the graphics chip

**What** (2026-12-25, `ChipModels`, `ChipLines`, `ChipVerdicts`): the second finder and both line readers
run on the phone's graphics chip through LiteRT 2.5.0 (OpenCL, half precision), with the same weights as
the ONNX files, converted by `tools/chip-models/`. ONNX Runtime stays: it reads until a model is loaded,
on phones whose chip can't, and what has no size there.
**Why:** the owner's goal is 1.5 to 2 s a page, up to 5 for one full of text, and four fifths of a page's time
was these models on the processor. On the MI 9 (Adreno 640), ms:

| | ONNX Runtime, four threads | the chip |
|---|---|---|
| finder, a page | 480 to 580 | 90 to 110 |
| first reader, 4 lines of 192 / 320 / 640 | 60 / 95 / 190 | 14 / 27 / 42; one of 1280: 21 |
| second reader, a line of 64 / 128 / 256 | 56 / 82 / 150 | 15 / 21 / 44 |

Whole pages, the app's build without the debuggable flag, warm, screen lit, translation cached, medians of mirrored
rounds, before → after in ms (reading alone in brackets). The last column is the same evening's end (`14c7b9c56`), with the faster loops
and the ink looked for beside the reader:

| Page | Processor | The chip | And after |
|---|---|---|---|
| *cja00* p3, 158 lines | 7935 (6285) | 3688 (2590) | 3472 (2299) |
| *cja14* p3, handwriting, leaning | 6774 (5529) | 2940 (1976) | 2589 (1783) |
| *World God* p2, the cover, long small lines | 8858 (7913) | 5844 (4774) | 5256 (4271) |
| *aja16* p6 | 3625 (2589) | 1626 (872) | 1530 (772) |
| *INKYA* p7, a spread | 2649 (2121) | 1188 (732) | 854 (422) |
| *Kagura* p10 | 2061 (1480) | 854 (437) | 743 (386) |
| *SPY* p11 | 1807 (1353) | 778 (456) | 662 (344) |

A page Google is asked about takes about 60 ms more with the connection open.

The first page after the app's start is no faster yet when it is asked for at once: the chip's models take some 3 s
to load, and until then the processor reads. The very first time, with the driver's programs to make and the trial against the
processor, it is 12 s, and a page read meanwhile takes twice as long.
**Tried and worse:** XNNPACK and NNAPI in ONNX Runtime, its WebGPU (1.28), LiteRT on the processor. ONNX Runtime 1.28
is a fifth quicker on the second reader only, and from 1.29 on it has telemetry on Android: stay at 1.20.
**Fixed sizes, on the processor too,** so that both read the same and the fixtures hold what the phone reads
(OpenCL takes no open ones):
- **A line** of the first reader is filled up on its right to 192, 320, 640 or 1280 with 0, the middle grey the model was trained with.
  White, or the edge's own colour, is read much worse. A line filled up is read more surely, so
  `WordVote.SURE` went from 0.985 to 0.99 ("IAM").
- **A page** is filled up to 896 x 1280 with white (86% of the pages are just that wide), a spread to 1792, a strip to 416. Of 995
  regions 7 went missing and 8 came new; with grey 18 and 10. A page a little wider than 896 is made a little smaller. A
  picture that fills less than a fifth of its size is done by the processor as it is, which is sooner: a
  few lines selected by hand, a text turned level.
- On 847 pages 200 texts change in a mark, a space or a capital, and about 55 in their letters, as many for the better as for the
  worse. The set stays at 188 of 191 blocks read right and 186 grouped, the checked lines at 1,367 of 1,373.
- A line filled up loses a lone "I" at its start a little more often. ML Kit has it as a mark at the next word, "/CAN DO": then the
  second reader is asked too (`TextSlips.hasLostStroke`).
- A phone without a usable chip pays 7 to 13% more time a page than before for the filling.
**What goes to the processor in any case:** lines over 1280 wide (one in 1,500) and, for the second reader, over 256 (4%). They are
read while the chip reads the rest (`onChipOr`). A whole
strip 690 to 760 wide asked for in one go has pieces of 2560 rows, twice what the size holds; what a screen shows of one fits.
**Wider sizes, tried on 2026-12-25:** the first reader has 1280 since, the second has nothing over 256. Of 881 pages 79 have a line of
641 to 1280, 71 one of 384 for the second reader, 27 one of 512. On the MI 9, whole pages in mirrored rounds, the loading in a program
of its own:

| | as before | first reader to 1280 | and the second to 512 |
|---|---|---|---|
| *World God* p2, the cover | 5350 ms | 4516 | 3878 |
| the six other pages above | 0.66 to 3.3 s | the same | the same |
| the chip's memory, the spread's finder loaded | 421 MB | 427 | 557 |
| `lines` loaded, programs kept / made anew | 0.35 / 3.0 s | 0.5 / 5.6 | the same |
| `second_lines`, the same | 1.5 / 5.1 s | the same | 2.5 / 6.9 |

The first costs next to nothing; the second 130 MB and a second at every load for all, for 0.4 s or more on about 21 pages of the 881 (counted from the
lines' widths, not timed). With 384
alone it is 57 MB. LiteRT's `constantTensorSharing` saves 9 MB of the 259 this model then takes. The readings: one text of 6,590
changes, in its capitals. The longest go one at a time: four at once take as long as one after the other (78 ms, 21 each).
**It is trusted only after a trial** (`Trial`): a drawn word, or a page with one line, has to be read right each time a
model is loaded, for a driver may answer nonsense without failing. The first time in a version it also has to be quicker than the
processor. Three failures in a row, and it is left alone until the app's version or the phone's system changes: one may be a hot
phone, or one with its screen off, when the chip is half as fast. A driver that takes the app down leaves no failure behind, only a
trial begun: after two of those it is left alone for three days and then tried once more. For good would be wrong, for
the user may have closed the app both times while the first, slow load ran.
**Memory:** see the next section. The programs the driver makes are kept in `cacheDir/chip` (126 MB): with them a model
loads in 0.03 to 1.8 s, without in 0.6 to 5. Never on a phone under 4 GB.
**The models are loaded on a thread of the usual priority** (`ChipModels.loader`): the driver's own threads are made there and
take it over. On a thread of low priority every third answer came 25 to 30 ms late, whatever its size, a second on a page of 158
lines; nothing else brought it down, not one thread for all runs, an urgent one, nor LiteRT's priorities.
**Page turning** while a page is read: 4 to 6% of the frames come late, 2 to 3% when the processor reads; 15% while the models load. LiteRT's priority `LOW` cures
that, but reading then takes a third to a half longer, with nothing else on the screen too: not set.
**Don't:** measure with the screen off; move the sizes without converting anew (`MODELS_VERSION`); pad with another
colour; or run onnx2tf on a file in the repository: it overwrites its input.

## Models are loaded when wanted, and let go of

**What** (2026-12-25): opening the reader loads no model. They load when its bars come up, for the translate button is on them
(`ReaderTranslationController.start`, only for someone who translated in the last two weeks), and when the button is pressed. The
processor's sessions are made when it is asked for something the chip can't do (`OnDemand`). Whatever nobody asks for goes: a
finder with the end of the page's reading (`ChipModels.readingPage`), the chip's two readers after two minutes, ML Kit after five,
a session of the processor after one where the chip does the work, else five. Of the page's and the spread's finder one is held.
**Why:** the owner feared the gigabyte while translating (2026-12-25). What each takes, loaded by itself on the MI 9, in MB:

| the chip's second reader | spread finder | page finder | first reader | strip finder | ML Kit Latin | Japanese | processor: first reader, two sessions | second | finder |
|---|---|---|---|---|---|---|---|---|---|
| 166 | 188 | 100 | 68 | 52 | 47 | 35 | 50 | 33 | 9 |

- The Japanese one was loaded for nothing: a blank picture has no English to read, and `recognize` then tries Japanese.
- **The finder waits for the chip** (`Model.waitMs`) up to a second for a page, three for a spread, where the chip did well
  before: the processor takes 370 MB more for a spread while it works, and a second longer.
- A finder let go of is loaded again in 0.03 to 0.14 s, without a second trial in the same process: with the bars, the one the last
  page needed (`ChipModels.finder`). Loaded only as the page's reading starts, it cost 0.05 to 0.1 s a page.
- The bubble search has two bytes for a pixel's fill, a ring for its queue, and no second copy of the grey page: 60 MB less on
  a spread, the same shapes on 847 pages.

On the MI 9, total PSS by `dumpsys meminfo` in MB, nothing in swap, builds without the debuggable flag, their profile compiled,
medians of 3 to 9 samples of warm processes:

| | plain Mihon | before | since | no chip, before | no chip, since |
|---|---|---|---|---|---|
| library on screen | 70 | 106 | 111 | 92 | 90 |
| reader open, nothing translated | 160 | 633 | 211 | 323 | 173 |
| after one page | | 729 | 548 | 389 | 342 |
| after four | | 742 | 577 | 419 | 396 |
| after a spread | | 860 | 542 | 366 | 339 |
| six minutes later | | 458 | 187 | | |
| the most while a page is read | | 840 | 840 on the first, later 720 to 790 | 690 | 670 |
| the same on a spread | | 1430 | 900 | 910 | 860 |

**Times** there, one page after another in the reader with the bars open for some seconds, before → since: the first 1.42 → 1.34 s, the
next three 0.82 → 0.88, 1.32 → 1.44, 1.05 → 1.11, a spread 3.8 → 3.1. The finder's trial as it loads, added after that, took about
half of the difference off again (one round, without the spread). The owner finds a tenth of a second no matter. After three minutes
without a translation, bars and button at once: 0.86 → 1.33 and 1.35 → 2.0 s.
**Not done, a trade for the owner:** without the second reader's model on the chip 166 MB less, and 0.25 to 0.5 s more on
most pages, 2.4 s on the longest three.
**Price:** the whole page asked for by a long press 0.6 s after the bars came up, with nothing loaded, takes 2.0 s and not 1.5: the
second reader's model needs 1.5 s. A frame is as quick as before, for it takes longer to draw. The owner's choice, both numbers
before them (2026-12-25), so there is no switch for it: loaded at the opening, the models took 420 MB all the time somebody read.
**Tried and dropped:** loading the second reader's model beside the others: they wait for each other in the library, and the page
came after 2.6 to 3.2 s. LiteRT's `constantTensorSharing`, `preferTextureWeights`, buffers for textures, the model from a file: at the
most 10 MB of the 166 (it holds its 34 MB of weights once for each of its three sizes), or slower.
**Don't:** load anything in the reader's `onCreate`; call `recognize` to warm ML Kit up; or keep a finder for the next page.

## A letter any recognizer read as a capital is a capital

**What:** a line's chosen text keeps every capital another reading of it has, when
both have the same letters (`OcrText.withCapitalsOf`).
**Why:** PaddleOCR reads some of a comic font's capitals as lower case. *World
God* page 26's "YOU / MIGHT" came out as "you MIGHT": 5 capitals of 8, under
the 80% that makes text shouting, so it skipped the sentence-case step and was
translated as "ти МОЖЕШ", in wide capitals that also shrank the text. In the
regression set 27 of 633 lines differ only in case: PaddleOCR lost a capital in
24, ML Kit in 3 ("YOu"), and in none was the lower case the page's own. The
translation cache's key keeps the text's case for the same reason: in lower case
it handed "He's fast!!" the shouted answer stored for a misread "He's FAST!!".
Entries from before (2026-12-22) miss once and are translated again.
**Don't:** lower the 80% instead: it also guards mixed-case text with one
stressed word. Don't merge the case when the letters differ: the readings then
don't line up.

## All-caps text is converted to sentence case before translating

**What:** `OcrText.normalizeForTranslation()`.
**Why:** Comic lettering is all-caps, and every machine-translation backend degrades
badly on it — words get dropped or invented. Sentence case fixed a translation that
had lost an adjective and produced a non-word.
**Don't:** Remove it, and keep the standalone-"I" re-capitalization: lowercasing
English "I" is a real quality loss.

## Small slips of comic fonts, each with its rule

**A full stop, not a comma, at a text's end** (2026-12-25, `LineReader.withFullStops`): many fonts draw both
slanted, and the recognizers then say ",". ML Kit's "." is taken where no line of the text follows. Of 74 such lines
on 847 pages the 37 last ones change, by eye 34 rightly; in the middle of a text the comma is right as a rule.
**Words evenly far apart are one line** (2026-12-25, `LineCuts.isUsual`): a gap is between two texts only when 1.5
times as wide as the line's others, if there are four. "Jitsu ha dekiai sareteita" was five texts.
**A font that mixes capitals** (2026-12-25, `EnglishText.withoutStrayCapitals`): with two common words or more that
have capitals inside, a fifth of the longer ones, words in capitals whole become small too: "onE WiLL BE OUR heRO".
Elsewhere a word in capitals is stressed, and stays.
**Marks of sites and groups are left alone** outside speech (`OcrText.holdsSiteAddress`, `isGroupMark`): also
".bid", ".cc", ".jp", "http:"; ".today" or ".me" only after a long name by itself, for "HELP.ME" lacks a space; and
"ZERO SCANS", but not "THE SCANS".

## Names get their capitals back, and some hyphens at a line's end stay

**What** (2026-12-22, `EnglishText`): in text turned to sentence case, a word gets a
capital if an honorific follows its hyphen or if it is likely a name: three letters
or more, not in `common_words.txt`, not two of its words together, not a long one
with a slip in it. A hyphen at a line's end stays before an honorific, in a stutter
and between two common words; the rest are joined as before. Two pieces with no
hyphen read between them ("YESTER DAY") are joined if the whole is a common word and
one of them is not.
**Why:** a name in lower case is translated as a word or not at all ("elsesa de lute
irma" came back in Latin letters), and the dropped hyphen made "Haijisan" of
"HAIJI-SAN". On 1,204 blocks of 179 pages of other titles the two rules change the
English of 131. The set's score rose from 48.8 to 50.0 (mean of the pages).
- **The small word list, not the big one:** `english_words.txt` holds names and junk.
- **Known limits, accepted:** a name that is an everyday word ("Robin") stays small
  without an honorific, and an everyday word of the story ("golem", "mana") gets a
  capital. Google translates both all the same.
- **"SFX: DORO" stays small:** no list knows a sound either.
- **A dash and a hyphen look alike at a line's end.** Between two common words, a
  second one that starts a sentence or goes on with it ("he", "but") makes it a dash.
- **The word list may not be loaded yet:** then nothing counts as a name, or every
  word would.
- **In text that is not shouted, a capital inside a common word goes** ("sUPport",
  `withoutStrayCapitals`): "u" and "p" look alike in both cases, and the translator
  takes the word for a name. A word all in capitals is stressed, and stays.
**Don't:** give a capital to every unknown word: a misread one would be taken for a
name and left as it is. Don't join "A- B" without asking the list, nor two pieces
that are both words ("MAY BE"), nor one that ends a number ("5TH AT").

## A new reader button shows for those who had chosen theirs

**What** (2026-12-22): beside the ids of the buttons shown, a second preference keeps
the ids they were chosen from. A button shows if it is in the first set or not in the
second (`ReaderBarAction.shown`).
**Why:** the stored set cannot hold the id of a button that did not exist, so the save
button would have stayed hidden from exactly those who had set up their bar.
**Don't:** add an id to `ReaderBarAction.FIRST`: it stands for the time before the
second preference, and an id there stays hidden for those people.

## A saved page is named by its address, and its line count is in the name

**What** (2026-12-22, `saved/SavedPageNames`): `0f3a…-7l.t1.26.json` is the left half of
page 7, with 26 lines; the hash is of source id, manga URL and chapter URL.
**Why:** the button shows the count whenever the reader opens, and through the storage
framework opening some hundred files takes seconds; one listing of the folder does not.
The folder is the only record, so files deleted by hand are simply gone from the count.
It outlives the installation, and a debug and a release build can share it, so a chapter
id, which means something in one database only, would mark other pages as saved.
**Don't:** keep the count in a preference: it would drift from the folder. Don't name
the files by the overlay cache's key: that one has the chapter id, and may.

## A page without its borders is read through the reader's decoder

**What** (2026-12-25, `CroppedPageImage`): with "Crop borders" on, the paged reader's page is decoded for translation by the very class the
image view shows it with (`Decoder(cropBorders = true)` of the SSIV library), and the boxes have a cache key of their own.
**Why:** the view's coordinates are of the cropped image, and where it was cropped only that decoder knows. The whole page was read instead, so
every box was off by the borders' width, and a selection read what stood beside the one meant.
**A strip is never cropped:** nothing of Mihon's strip decoder looks at the setting (`ReaderPageImageView.isCropped`). With the setting off nothing
is different.
**Don't:** work the borders out ourselves; a pixel more or less puts every box off.

## Region coordinates are rescaled through `sourceWidth`

**What:** Holders pass `ReaderPageImageView.sourceWidth()` into
`translateRegion(...)`, which scales the rect by
`originalWidth / displayedSourceWidth`.
**Why:** Long webtoon strips are decoded through Coil at a reduced size, so SSIV's
source coordinates are **not** the file's pixel coordinates. Without the rescale,
OCR reads the wrong part of the image on exactly the content the feature is most
used for.
**Don't:** Assume `sWidth` equals the file width.

## The overlay is a sibling View, not a Compose layer

**What:** `TranslationOverlayView` is added as a child of `ReaderPageImageView`,
next to the image view.
**Why:** Boxes must be pinned to *image* coordinates through pan and zoom, which
takes the page view's own mapping (`PageCoordinates`: SSIV's
`sourceToViewCoord()` and its state-changed callback, or the strip view's place
inside the zooming recycler). The Compose layers drawn over the reader are
screen-space and sit above the whole viewer — fine for dialogs and the app bars,
useless for per-page geometry.
**Don't:** Move it to Compose without solving the coordinate mapping.

## The overlay declines touches it does not use

**What:** `onTouchEvent` returns `false` when the down event misses every box.
**Why:** The overlay covers the whole page. Consuming all touches would break page
turns, zoom and the menu toggle.
**A drag is always the page's, a tap on a block only the block's** (2026-12-25, the owner's yes to DEF-20 and DEF-45):
- A finger down on a block is kept (`downEvent`). Past the touch slop, or with a second finger, `viewBehind`, the page's image view,
  gets the touch whole, from that DOWN on. Paged mode only: a strip pans and zooms as a list, which takes the touch over by itself.
- At the DOWN the overlay forbids the pager to take the touch, as the image view does on one of its own: a quick flick would else
  turn a zoomed page before anyone has seen it move.
- `isMotionEventSplittingEnabled` is off on a page with an overlay: Android would give a second finger that comes down on a block to the
  overlay as a touch of its own, and the image view would see one finger.
- The pager's detector sees every touch, also a taken one, and confirms a tap 0.3 s later with the same `downTime`: `hasTakenTap`
  compares that. So `Pager.kt` stays upstream's, and the long press and the double tap with it.
**Don't:** Return `true` unconditionally, and do not make the view `clickable`.

## A box covers only its text, and the text shrinks to fit

**What:** a block outside a speech bubble is drawn over its OCR bounds plus a
fifth of a line, never more; a block in a bubble paints the bubble (next
section). The text takes the largest size at which it fits, up to 1.8× the
original's capitals, or 10 sp where that is less. Both are opaque. On a plain
ground there is no box at all ("No box where the ground is plain", below).
**Why:** the owner's rule (2026-12-21): the picture comes first. The fifth of a
line came with the bubbles (same day, the owner's brief): boxes cut tight to
the OCR bounds let the original's letter edges show round the translation, and
at 95% white the letters showed through it too. Until then boxes widened and
grew for their text (DEF-14, DEF-17) and covered the art around the bubble. The
owner zooms in to read small text instead.
Growing to fill stays: the first version only shrank text, so large bubbles got
tiny text floating in the middle. The cap is 1.8× because a "Hm" filling a big
bubble shouts. The 10 sp under it (2026-12-22) is only for the cap: lettering of
3 to 5 sp in a roomy bubble stayed unreadable at 1.8×.
**Don't:** widen, grow or move a box past its text's area and margin, or bring
back a readable-size floor (it was 11sp): either trades the picture for text
the owner can zoom into. A box as big as several bubbles comes from the grouping
(DEF-15): fix it there, not here.

## The text's lines are broken by our own code, at one width of the page

**What** (2026-12-22): `TextFitter` picks the size and breaks the lines itself,
row by row through the free area (`FitArea`), and the overlay draws the lines
one by one. Everything is laid out once, with the page as wide as the screen,
and drawn larger when the reader zooms in.
**Why not `StaticLayout`:** it cuts a word wider than its line at any letter
("назива / ється", DEF-14), breaks after a hyphen only sometimes, and needs a
whole new layout for every try of a width per line. **Why not again at each
zoom:** the lines broke differently at every step of a pinch, and the text
jumped. **Not on the main thread** (2026-12-22): it took up to 0.32 s there, and
held up a page turn. The plan before stays on screen until the next is ready; the
originals are laid out after it, for a tap on a block.
**Several texts at once, each searched for only as far as it is of use** (2026-12-26). The rules below ask for a text's size up to six times over, and
each search began from nothing: laying a page out took 97 ms on the MI 9, and 58 before these rules. Now the pieces of a text are measured once, a later search begins at
the size it has to reach and ends at once when nothing fits there, and the texts of a page are laid out side by side (`TranslationOverlayView.planOf`),
**not** on `SideBySide`'s threads, where they would wait for the next page's lines to be read. 2.7% of 2,382 texts came out in another size, for they lay
within a hair of a rule's threshold.
**The rules**, each measured on 979 bubbles and 212 boxes of 62 titles with a
tested Python version (`TextFitPagesTest` holds the Kotlin to it):
- margin 3.5% of the shorter side in a bubble, 6% in a box (it has a border), at
  most 3 dp; line height 1.05, not Roboto's 1.17: capitals need no more;
- centred on the shape's own middle (its centre of mass: a tail pulls the bounds
  aside), on another row only for a size 10% larger. **Tried and dropped** (2026-12-26): the middle of the original's
  letters instead, where it is over 0.7 of a letter away and the size stays. The two are over a letter apart for 357 of 5,809 bubble
  texts, and the original's is the better place by eye; but drawn on 50 pages the texts look alike, some a little better, some worse,
  for a grown translation fills most of its bubble;
- **and then brought back to the middle** (2026-12-25, `movedBack`, `NEARER`): a text has often fewer
  lines than rows were kept for it, and the empty ones were all below, so it hung at the top of its
  bubble. It moves down as far as its lines go; if it is still off by 3% of the height, other line breaks
  at 97.5% of the size are tried round the middle. Off by over 5%: 264 of 979 bubbles before, 106 now;
- **all lines on one axis** where one goes through all rows (2026-12-26, `Words.onOneAxis`, `centresIn`): when a layout's lines
  stand apart by more than half a capital, one on a common axis is taken if it is at least 0.9 of the size. A line that stands aside looks like
  another text. Where there is none, each line moves towards the axis as far as its row allows. An axis at an edge, to get past a corner of the
  next frame, looks pushed aside: the text is laid out once more round the middle of its place, and that is taken at 0.9 of the size. On 200
  screens 20 change, some 14 for the better by eye, none for the worse; 11 are smaller, by 5% on average;
- **a word is broken with a hyphen** only when the text would be under 10 sp and
  under 1.3× the original's capitals, only for a size at least 22% larger, and
  once a word ("темно-синій" counts as one word). `Hyphenation` breaks between
  syllables, by rules, not a dictionary;
- **as few words as can be** (2026-12-25, `Words.wrap`): of all ways into the same rows the one with the
  fewest broken, "Ти | досить | обіз- | наний", not "Ти до- | сить | обізна- | ний": 137 words → 113.
  A text that has one broken anyway may be as large as it gets with no more of them, not 10 sp;
- **narrower letters where the text would be small** (2026-12-26, `NARROW`): English words are short, and one long Ukrainian word sets the
  size of a narrow bubble. Letters 0.85 of the font's width are taken when the font's own come out smaller than the original's, or under
  10 sp, or break a word, and only for 3% more size. The originals in such bubbles are lettered narrow themselves. **Not less than
  0.85:** it would be seen as another font;
- **whole words before large ones** (2026-12-26, `WORTH_WHOLE`): where the font's letters need a word broken and the narrower ones don't,
  these are taken once they are easily read, or at 0.9 of the size. But not under 0.75 of it (`STILL_LARGE`): "Вона ж не помітила..." stood
  at 6.6 sp in an empty caption (*nja12* p18), 9.6 with a word broken;
- **a break may leave two letters behind it** where the word has no other place: "Дідь-ко".
**How it compares:** 3.6% of the bubble texts came out under 7 sp, 18.7% under
9 sp, 9.5% with a broken word; the Python has 3.2, 17.7 and 9.4. The sizes are
the same but for 0.2% (the median); the rest is texts that sit right at 7 or 9 sp.
With the 10 sp cap it is 3.4, 16.5 and 9.4%: the test's limits sit just above, and
are not to be raised without the owner. Since 2026-12-25: 3.1, 15.4 and 9.3%.
Since 2026-12-26: 1.5, 10.1 and 6.4%; smaller than the original 4.7% of the bubble texts, not 7.7; under 9 sp 27.8% of the
box texts, not 37.7. On 100 screens lines out of line in 5 texts, not 31; every third text is narrowed.
**Looked at blind** (2026-12-26): 100 screens as of `3122a2e5c` and of `5bb623dc6`, 76 of them not the same: better 34, alike 31, a little worse 11.
**Tried and useless:** letting "..." go to a line of its own.
**Line ends come from `BreakIterator`, filtered** (`LineBreaks`): only after a
space, a hyphen or a dash, and between letters of a script without spaces. The
JVM's own rules also break "...|ТАК?" and "сором’|язливим".
**Don't:** find the pieces by splitting at spaces: Thai and Japanese have none.
Don't fit again on zoom.

## Translations are written in a comic font, lettered after the original

**What** (2026-12-24, the owner's choice from samples): `Balsamiq Sans`, bold for
shouting, italic for thoughts, both for both, and a switch back to the phone's font
(`translationFont`). It has all Ukrainian letters, and is as wide as Roboto: the sizes
stay (`TextFitPagesTest`: 2 to 4% of texts are over 4% smaller; of the 11 of 1,191 that are over
10% smaller, ten have a word whole that Roboto had to break). Each block is measured and drawn in its own typeface.
**How a style is told** (`LetterStyles`, on the widest lines of a block: four, or on a page of
many blocks two, which give the same style as often):
- **Weight** is twice the distance to the ground along the middles of the strokes, over the
  letters' height, the line 64 px tall. Area over perimeter and the length of runs
  found 14 of 39 heavy texts at best.
- **Slant** is the shear, 0 to 24 degrees in steps of 4, at which the columns stand out
  sharpest. A line that leans is laid flat first: that is no slant.
- **Bold** from 1.35 times what is usual on the page, **italic** from 12 degrees and 8 more
  than usual. Usual is the median of the bubbles with more than eight letters, when there are
  four, else 0.157 and none. Some titles are lettered in heavy or slanted capitals all
  through, and there that is plain speech. Lower limits were wrong every second time.
- About 9 in 10 are right by eye (42 of each). A mistake costs only a look: "HEAVY" is mostly
  slanted strokes, and came out italic. **A text with fewer than two letters that have an upright stroke is
  never italic** (2026-12-25, `WITH_STEM`): "YES.", "WOW", "MOM," lean in upright letters too. 44 of 5,866
  blocks. A selection of one or two bubbles doesn't know its page,
  and may be styled otherwise than the whole page is.
- **It takes** 13 to 25 ms a page on the MI 9 (11 to 33 blocks, debug build), up to 75 on the first
  page after a start; it may take 30. That is why a full page has two lines a block measured.
**Which letters the font has is a list** (`ComicLetters`, checked against the files by its
test). `Paint.hasGlyph` looks into the phone's other fonts too (as Android has it; not tried
here), so by it a Thai text would pass. One with a letter the font lacks (Vietnamese, Thai) is
written in the phone's font whole. A mark may come from there by itself: "№" does on the MI 9.
The word panel and the saved spots keep the app's font.

## How tall the original's letters are is told by their ink, not by their box

**What** (2026-12-25, `LetterHeights`): the size of an answer, the room round a line and what is a letter's size all go by
how tall the original's lettering is. That was ML Kit's box, and its box round one and the same line differs when a strip
is scrolled by a pixel or two: on 50 screens, each at six places (0, 2, 5, 11, 23 and 60 pixels on), by 17% in the
middle and by over a quarter for 85 lines of 283. The ink is the same wherever the screen begins: 0% in the
middle, over a twentieth for 9 lines.
**How:** the line parted in ink and ground, the pieces that stand in its row on one foot, and of these the height that a
quarter reach: of small letters as many are as tall as capitals. Too few pieces, a line on its side, letters run
together with one another or with art, so that those left fill less than 0.35 of the line's width (one line of a hundred;
0.82 is the middle): then the box, as before.
**In the box's measure** (`boxOf`): every number that goes by a line's size was found with ML Kit's boxes, so the height is
turned into what they are in the mean, 1.09 of a capital, 1.2 for small letters, 1.41 for those with tails (24,447 lines
of 1,071 pages). The middle size of an answer stays 11.7 sp; 132 of 7,140 texts are over a tenth larger and 319 smaller,
and by eye the new height fits the letters better.
**It gives:** of 142 texts wholly on the screen at all six places 35 changed their size by over a tenth, now 11.
**Cost:** 2 to 6 ms a screen on the MI 9 (11 screens and pages, debug build; 35 ms once, on the first page after a start).
**Don't:** use it for what lines are one text (`OcrLayout.canJoin`) without measuring that again.

## Sounds drawn over the art stay, those in bubbles are translated

**What** (2026-12-24, the owner's decision, for pages and strips alike): a block outside every
bubble that is nothing but sounds or cries is left as it is drawn
(`OcrLayout.SOUND_ON_THE_DRAWING`), and counts as part of the drawing for the blocks beside it.
On 847 pages 323 texts that had a box have none now.
- **What a sound is** (`SoundWords`): at most two different words, each in `sound_words.txt` (569
  words: those of ten page sets, and since 2026-12-26 what scanlations letter in general), with "-ing", "-ed" or "-s" or drawn out as well;
  or a cry, "WAAAH", "KYA", "EEEEK", "SHHHH"; or laughter, "HA, HA, HA!". An end mark says nothing.
- **What somebody does or feels is a sound only without an end mark** (2026-12-25): "SHY", "JERK", "GLOOM...",
  "puts on~". These words have a `*` in `sound_words.txt`, for they are said as well: "JERK!", "RUN!" and "MOVE."
  are translated. Dots and a tilde are no end mark. A word like "extremely" may stand before one, and "up", "on" or
  "away" after one in "-s" or "-ing" only: "SNEAKS AWAY", but "STEP BACK" may be an order. On 1,071 pages this and
  eight more plain sounds leave some 45 drawn words alone, and by eye no speech. **Not in the list: what people write or
  call out in one word**, "run", "hide", "move", "stand", "empty": "Run" on a scrap of paper (*zinkya* p27) is the story, and its
  look doesn't tell it from a mood. Eight drawn ones are translated for that. Their other forms are in it: "WALKING", "puts on".
  Nor what people or animals say in bubbles: "doom", "looks", "hurry", "happy", "woof".
- **Other teams letter other words** (2026-12-26): of 49 titles nobody had seen 20 of 100 screens had a drawn one translated, "SMILE", "LEAN",
  "INSERT". The wider list leaves 19 more alone on 1,165 pages, each looked at. A word without the `*` needs its name in `sounds_uk.txt`.
- **What is said is translated wherever it stands:** "HEY!", "Phew", "AH!", "HMMM...", and drawn
  out too, "NOOOO!", "Heeeey". So **don't** take every word with a letter three times. A
  translator's note, "SFX: DASH", is plain print and is translated.
- **Since 2026-12-25** also one "HA" or "HEH" without a mark, of many drawn about a laughing head, and what growls:
  k, r, g or z four times, "GURRRR", "ERKKKK". Not every letter: "STOPPPP" is said.
- **In a bubble cries are read more** (`RowSearch.isSound`, `isCry`): both recognizers know "WAAA",
  but no list of words does. A sound counts at 80% on the mean of both, and when they differ in how
  long it is drawn out. Any other word needs a "!" or "?" and 90%, "AHM!", and a bubble round it
  (`ReadLine.isCry`). None with digits: a Japanese sound is "70000" to both.
- **In a small bubble of its own it is translated** (`SoundFrame`): the bubble searches pass over a
  shape hardly larger than its letters. Light ground that ends all round in one bulging shape, 0.5 to
  2.6 times the text's box. It brings back 8 of the 16 such sounds and one drawn one,
  "CLENCH" on *dja14* p10. **Tried first and no good:** plain ground, level letters, up to 1.5 times
  the usual size: none of the 16 and 17 of the others, for sounds in bubbles are large and lean.
  Nor does closing gaps in the outline help: with one pixel three drawn ones come back, with two six.
- **A bubble round a sound must be one** (2026-12-25, `SoundFrame.isBubble`): the art's own light ground, a
  panel's sky, a sleeve, a hand, passes for a bubble, and "glance" stood there five times as large, over
  a face painted white. Not one the second search had to look for, unless it is laughter, which is said;
  nor one that fills under 0.815 of its hull (its own part of it, where several texts share it). Of 78
  sounds alone in a shape 45 were on the art, 37 of them are left alone now, and none of the 33 in bubbles.
  On 847 pages 48 blocks. "PHEW" and "stare" on a panel's even ground can't be told, and stay translated.
- **Not in the WebGPU reader:** it looks for no bubbles, so it can't tell the two apart.
- **On the MI 9** (2026-12-25): *wja04* p18 keeps its six CLICKs, "Sway..." and CRACK, and the bubble CRACK
  touches is whole again; *wja09* p16 keeps four WHEEZE!; *dja16* p14 keeps TREMBLE and BRUSH, and STARE,
  "WAAA" and "AAAH" in their bubbles are translated.

## Nothing drawn hides another block's text

**What** (2026-12-22): `OverlayPlan` decides who is on top, and the text of a
block keeps out of whatever is drawn over it. From the bottom: boxes, bubble
shapes, then boxes with a tenth or more of their text inside a shape.
**Why:** a shape is known to the pixel and a box is only its text's bounds, so a
shape goes over a box it touches. But lettering that runs across a bubble's tail
vanished under the shape (*Kaze* p08, "просто…"), so such a box goes over it, and
its place, margin included, is cut out of the shape before the shape's own text
is fitted. Of 212 boxes on the 179 pages seven reach into a shape: six by 13% to
41%, one by 6%, hence a tenth. The same tenth cuts a shape inside another out of
it (the "Reply" button in a window on *World God* p06); two halves of one bubble
share less and don't cut each other. A box cut by a shape also keeps 6 page
pixels off it, the bubble's drawn outline.
**A leaning text's box may reach over the page's edge** (2026-12-25): its text keeps to the part on the page
(`PlannedBlock`, `page`). "Жорстокі люди" on *nzh17* p7 ran out of the picture. A level box doesn't get there.
**Don't:** draw boxes over shapes in general: half of *World God* p25's "Отже,
сьогодні четвер." was covered that way.

## No box where the ground is plain

**What** (2026-12-22): a block outside bubbles whose letters stand on one colour
gets no box. The letters are painted out in that colour and the translation is
written on the page (`PlainGrounds`, `BlockWriter`).
**Why:** the owner's rule, "no frames on a plain ground either". The free ground
round the block may be used too, so small captions grow: on the 212 blocks
outside bubbles of the 179 pages 60 lose their box, and their median goes from 10.0
to 12.4 sp.
**When it is plain:** 85% of a thin ring round the letters has the ground's colour,
75% of a wider one, and at most 7% of the lines' room is neither ground nor
letters. Two rings, because many letters on a screentone have a white rim, and
painting them out would leave a white patch.
**Nor is it plain with a rim nearly of its colour** (2026-12-26, `RIM_LEVELS`): a white rim on a light grey ground, a glow on a
dark one. Both count as the ground, which is anything within 28 levels, so the letters were painted out in one colour and the rims stayed
as blots. Now the middle colours of the two rings may be 10 levels apart at the most. Of all texts on 1,165 pages 15 on 14 pages lose their plain
ground, 10 of them for a smooth one, where the letters go in the colours round them; 5 get a box. By eye some seven have lost their blots (*mko26* p6 and p8,
*zhero* p2 and p3, *sja12* p22). The free ground found round such a text is still its own (`isRimmed`, `GroundPatch.room`), so it is no smaller for it.
**What is a letter:** a piece of ink with 80% of it in the lines' own room. The
rest is drawing: never painted over, never written on. A leaning line's room leans
with it: its straight box holds the picture above and below, and on *World God* p9
half a drawn heart counted as letters and was painted over.
**Painted first, under every box and shape:** the paint of one block must not reach
what another one shows.
**When the box stays:** the text on the ground would be smaller than 0.85 of its
size in the box, or it would meet a block of another selection. An unsure reading
loses its box as well but keeps the thin orange outline.
**Two such blocks side by side** each get the half of the ground nearer to them;
otherwise both would write in the same gap.
**Never written on:** a drawn line of a pixel or two as well. Such gaps in the ground
are closed, for the specks of a scan, but not a piece 0.4 of a letter long.
**Nothing is too small to show** (2026-12-23): blocks under 8 dp of room used to be
left out, and with them every single low line: on *Mieruko-chan* p8 two lines of a
sentence were missing. The rule came with the first overlay (`ec76a1c70`), whose
text was never under 9 sp and would have been cut off in such a box; the fitter has
no such floor. It never had to do with neighbours. Small text can be zoomed, a
missing one is not even noticed. **Don't** bring the limit back.
**On smooth ground neither** (2026-12-25, the owner's choice: «Так, прибери»; `SmoothGrounds`): a night sky, a glowing
window, a gradient. Only the letters go, each pixel in the colours round it, and the answer stands on the picture. 52 of the
711 texts in boxes on 1,071 pages, each looked at by eye.
- **Smooth** is a mean step of 11.5 levels at most between places half a letter apart, up to half a letter round the
  text. Wider, and the frame of its window counts too; `UnevenGround`'s way to paint it is the bubbles'.
- **Only letters may go.** What is taken away beside the box that would be there is a panel's edge, an outline, a
  stroke of the art: over 0.035 of a letter's square of it, and the box stays. So it does when what is made up has
  clear steps in it: a smear. Without these two a fifth of them were worse than the box.
- **The answer is light or dark as the original was,** where that can be read: light at a contrast of 3 on the middle
  of the ground and 2.5 on its lightest places, dark at 4.5 on its darkest. Else the other, else the box. Not one number for
  both: dark on a middling blue is as good by the formula, and to the eye it is not.
- **Texts near each other on one ground go the same way,** in the box and in the colour: one without beside one with a
  box looks like a mistake (*azh22* p29). One may be as rough as 18 when the other is smooth.
- **Another text's letters are never painted out,** nor a sound that stays on the drawing.
- **The answer may leave its box's place to be larger** (2026-12-26, `SmoothGrounds.roomOf`): no box is drawn there or beside it, and Ukrainian is longer. It may go
  where the ground goes on as smooth, no place over 20 levels off the mean half a letter round it, and as easy to read on, and keeps off all that a text on plain
  ground does. Of 60 such texts on 1,165 pages 32 are 6 to 51% larger, none worse by eye but a little moved. Smaller than 0.9 of the original were 38, and 26 are
  (counted without the next limit).
  **Only for 5% more** (`WORTH_LEAVING`): "Hmm..." (*ako21* p8) moved by most of a letter for 1%, and a dot of the original came out beside it. Eight texts stay for it.
- **It takes** some 35 ms a screen on the MI 9 (6 to 84 on seven screens of strips, debug build).
**Don't:** inpaint art with lines, faces or a texture to get rid of more boxes: that was not asked. Don't
judge plainness by the box's average colour: thin hatching passes.

## A dark box where the lettering is light on dark

**What** (2026-12-23): a block outside bubbles that needs a box gets it in the colour
of the ground close round its letters, with white text, when that ground is dark (grey
level under 115) and the letters are lighter by 80 or more. All other boxes are white.
**Why:** a white box in a night scene is the brightest thing on the page. 7 of 12
titles had such boxes.
**Dark letters with a white rim** on a dark ground look the same by the amount of
light. They keep the white box: their rim shuts in at least half as much dark as
there is light, the counters of light letters at most a third.
**Measured close to the letters** (0.1 to 0.35 of a letter): captions stand on narrow
black strips, and further off is the white page.
**Checked** by eye on every block outside bubbles of 55 pages of 12 titles and of the
179 pages: 19 of the latter's 212 get a dark box, none with dark lettering.

## No bits of letters beside a translation

**What** (2026-12-23): two things the lines' boxes leave out are taken for the text's.
- **Letters a box's end cuts through** (`CutLetters`): the box over the block widens to
  hold them whole. A letter counts with 15% of it in the line, of a letter's size, and
  ink of the line's own kind, 60 grey levels off its ground. The owner's rule "a box
  covers only its text" holds: half a letter is still its text. Not when the wider box
  would reach another line. `MissedInk` doesn't do it: it needs black or white
  letters on a plain light or dark ground, for reading.
- **Dots at a line's ends** (`EndLetters.dotsOf`; on plain ground, and since 2026-12-26 beside a box, `CutLetters`): ML Kit boxes
  "CONTENT." and leaves the other two dots. Two or more alike on the line's foot, each
  within 0.6 of a letter of the last; small ones run together into one piece
  (*Kagurabachi* p1). One alone is a speck of the scan.
- **Between two texts of one bubble** (`BubbleParts`): each part of the shape reaches
  two pixels over the other. Parts that only touched left a slit, and in it slices of
  the letters that stood on the joint (*Put Your Hands* p31).
- **Letters beside a line's end that its box leaves out whole** (2026-12-25, `EndLetters`): "A" of "A FEW", "I"
  of "I SHOULD". The reader has them, for a line is cut out with room, and they stayed beside the answer. On plain
  ground: a piece as tall as a letter, on the line's foot, up to 0.75 of a line away, two at the most, with nothing
  drawn over or under it and no outline between. Of 26 such on 847 pages 16 go, and no drawing.
- **The same beside a box on art** (2026-12-25, `CutLetters` with the rule of `EndLetters`): the "O" of "OR GET LOST"
  stood beside its box, which now widens to take it in. A letter the line's end only touches, under 15% of it, counts
  when it has a letter's height, foot and ink (`EndLetters.isLetterOf`): between the two rules that "O" fell through on
  the phone, whose box for the line was a little taller than the PC's. 8 of 565 boxes, six rightly and two by a speck.
- **Letters outside the shape found for their bubble** (2026-12-25, `UnevenGround.outsideOf`): one that touches the
  drawn outline cuts itself off, and a shape may end before its text does. Each is painted out in what is round it.
  Nothing that goes on past the line's room: that is the outline, or art. By eye on all 60 places it changes.
  **Tried and dropped:** letters merged with the outline, a bay in the shape ("STUDYING"): two pages of 847, half
  mended, and without a least width it ate every spiky outline.
**On a tone or a drawing** (2026-12-26) dots count when the reading has them on that side as well ("CLATTER..." on *SPY x
FAMILY* p5), or when nothing like them is right over or under: else a screen's own dots would. 21 of 630 boxes widen for them.

## Drawings in a bubble stay

**What** (2026-12-22): painting a shape leaves out what is drawn in it: a small
head, a heart, a button's frame (`Drawings`). The text keeps 2 dp off it.
**Where that leaves little room** (2026-12-23), as in a see-through bubble, the text
goes where the original's letters were, which hid the picture already, and no
further; only the rows under its lines are painted. It does so when beside the
drawing it would be under 85% of its size there. Until then it went across the
whole bubble, up to three times the original's size: *Mieruko-chan* p8 lost half
an eye, *Inkya Joshi* p7 a small figure. The owner's rule: the picture comes
first. The price, of 38 bubbles with a drawing and one text: four go from full size
to 70-84% of it, the smallest to 7.8 sp. **Don't** bring back "never under 85% of its
full size": that rule is what sent the text over the drawing.
**What is a drawing:** a piece of ink at least 0.6 of a letter long that is not
lettering, that is, neither half in the room of any line of the page nor inside its
own block and letter-sized. Lines dropped as "ink of the drawing" are not counted as
lines, or a face read as "oo" would be painted out.
**What of a drawing goes with the letters written across it** is 0.25 of a line beside them and 0.2 over and under
(2026-12-25; it was a whole line, and a small head lost half its hair). The text near it gets smaller for that: at
the least 0.57 of its size alone, which is still the original's.
**Of 905 shapes** 49 hold one; a tested Python version kept something in 67. The
difference is slivers of the bubble's own outline, which here lie outside the painted
shape anyway.
**Not in the fixtures:** a drawing's mask is a copy of the art, and the pages are
not ours to publish. The replay doesn't need it: grouping is the same without.
**Don't:** drop the test against all the page's lines: a letter ML Kit cut off its
line is a "drawing" otherwise, and stays on the page beside the translation.

## In a bubble of more than one colour only the letters go

**What** (2026-12-25, `UnevenGround`): where the inside of a shape is not one colour, it is not painted
over. Each line's letters are, with a rim, in the colours of what is left round them (`GroundPatch`, a small
picture kept with the block); all else stays as it is.
**Why:** 60 pages looked at on the phone. Art shows through many bubbles, or fades into them, and was
painted flat. Worse, one shape in eighty is no bubble but the light ground of a drawing: a panel's
sky with its stones, a dog behind a fence, the clouds of a sigh went white. No rule tells those from
bubbles by their shape alone; this way it does no harm to take one for the other.
**When:** more than 4% of the shape's pixels, away from its texts, outline and drawings, are over 6 levels
from its middle colour, or as many as 0.6 of a letter's height squared; or the ground close round a line is over 48 from it, a word on brown earth in a
shape that is mostly sky. Of 4,425 shapes on 847 pages 237, and by eye all of them rightly. With 10
levels it was 189, and pale clouds went.
**The second limit** is of 2026-12-26: a share alone lets a large bubble lose a face. On 100 new screens eleven of the sixteen
drawings wiped were in shapes painted over whole: a fist, a wreath's flowers, sleeves seen through. Of 5,453 bubbles 392 more
keep what is in them; for half of all bubbles the paint takes 0.01 of a letter's height squared, for one in twenty 0.6.
**What the flat paint had hidden** then came to light, and is seen to: a row of letters nobody read, "?!" under "WHAT", right over a line or
under it, goes with that line (`unreadRows`); so do a letter and dots beside a line's end that its box leaves out (`withEnds`); and four
dots and more in a row, somebody's silence, stay as a drawing the translation keeps off (`Drawings.rowsOfDots`), some run together too, and
right over a line (*mko08* p17). Before, they were painted over. A drawing that stays is no ground either: its colours smeared under the letters.
**Don't loosen `unreadRows`:** a row needs two marks at least half the line tall, or a wide one that is letters run together, and only the second limit leaves it out
of the art. Without that the dots of a screen and folds of cloth were rows too: they were painted out, and three drawings went flat again.
**Tried and dropped:** not to count small dark pieces as art, so as to hide the unread ones: the burst's strokes, the flowers
and the fist are such pieces too.
**What is a letter's:** what is over 48 levels from the ground beside the line, but for strokes of the art
that go on past the line's room (1.2 of its height to the sides, 0.3 above and below); a rim of 0.18 of its
height; and in a rim twice as wide what is over 16 levels: many letters have a glow. What is a little off by
itself is another tone of the ground and stays: taking it all left the line's square on a grave.
On a screen of dots no pixel tells a letter: there the whole line goes, in the dots' mean.
**The gaps are filled** from a picture halved again and again until every square has some ground, and
evenly in between. No model, no texture: a line of the art that ran under a letter ends there.
**The text stays where the original was** (`BlockPlace.isAnchored`), on each row in the free stretch
round it, and moves only when it could not be read there. In a real bubble that is the middle anyway;
in a drawing it went across the panel.
**And off the art that shows** (2026-12-26, `UnevenGround.artIn`, `BlockWriter.besideArt`): since the letters alone are painted out, more art
stays in a bubble, and the answer was written over a fist, a face or a drop of sweat. What is clearly art there (over 48 levels
from the shape's middle colour, a quarter of a letter long and more) is gone round where the text keeps 0.9 of its size; else it stays
as it was, for on a screen or a sky full of lines there is no way round. 31 of 748 such texts move: by eye some twelve for the better, the others alike, none worse.
**Not further than a quarter of a letter from the original's place:** a cry of the art went into the bubble above it (*cja00* p8). **Not in
see-through bubbles:** what shows there is behind the text wherever it stands, and it only lost its middle (*mko00* p8).
**Leaning letters are measured along their line,** in a bubble too: "PHEW" was as tall as its box, and
its answer ten times too large.
**It takes** 0.4 ms a shape on the PC, the patches included. A page that has any (one in seven) keeps
0.2 MB of patches with its overlay, 3.3 at the most.
**Don't** paint a missed letter out by guess: an "I" far off its line stays, where the flat paint hid it.

## Text outside bubbles is turned the way the original leans

**What** (2026-12-22): a block outside bubbles whose lines lean 5° to 80° (within
15° of each other) gets a box along them (`OcrLayout.turnedBox`), its translation
turned the same way. A vertical column turns 90° counter-clockwise.
**Why:** an upright box round a slanted sound effect hides twice as much of the
picture. Ends 0.4 of a line, sides 0.2: with a fifth at the ends the first and
last letters stuck out. Lines leaning more than 15° apart are not joined at all:
a number on a sign beside speech. Only with three or more letters each: short
readings lean by chance. In a bubble the text stays level, but a slanted note and
level speech in one are two texts (2026-12-23); where both lean, each its own way, it is
handwriting and one text.
**A line without a bubble between two of one is in it** (2026-12-23,
`BubbleDetector.withLinesBetween`): one that touches the outline on both sides is found in
none. And outside bubbles "an" between
"What" and "idiot..." counts as tall as they are: it has no tall letter (`tallBox`).
**Two level lines at two heights are no halves of one row** (`LineCuts.HALVES_STEP`): "ALLY A" and
"TOLD ME" kept two texts of one bubble together.
**A word of up to five letters shows no small lean** (2026-12-23): under a line that leans by less
than 9 degrees it may be level, "very | reliable...".
**Lines that lean alike are compared laid level** (`canJoinLeaning`), by the longer one's
angle: their boxes on the page are far taller than the letters.
**Columns run bottom to top:** page 6's side columns are lettered on their side,
22 px wide, so flat text in them was about 1 sp. A block whose every line stands
at least 3× taller than wide with three or more letters turns like the original
(the owner's choice: "the translation runs along the column, like the original").
One letter or a "!" is that narrow too, which is why letters are counted. The
direction is one constant (`VERTICAL_TURN`): ML Kit gives a column's corners now
upright, now along it.

## Speech bubbles are found by flood fill, before any model

**What:** `BubbleDetector` finds the bubble around each line by flood-filling
the light background of its box, at recognition time, on the region already
decoded for OCR (classic readers only). In a bubble the overlay paints the
bubble's shape opaque white, pulled in 2 px, and lays the text out in the
largest rectangle inside it.
**Why flood fill first:** no model to download or license, no native library,
and every decision has a reason a test can state. It runs as pure Kotlin, so
the JVM tests replay it on the local page images. A model detector
(ascon-bubble, ogkalu) is the next step only if the misses below justify it;
the owner decides that A/B on the data, accuracy first.
**Thresholds** (tuned on the regression set's 23 pages, 112 hand-marked bubble
blocks, 2026-12-21):
- light = grey ≥ 200. A line's ring (a quarter of its height outside its box)
  must be ≥ 45% light, or the line has no fill: light text on dark art.
- leaked = touches the region's edge, passes 30 line sizes squared, or covers
  over 40× its text's box. Real bubbles in the set fill up to 21× their
  text's box; 40× leaves room for a short line in a big bubble.
- art share > 5%: a fill that encloses art is a panel's sky, not a bubble
  (Kaze page 11).
- the fill must surround its line (contain its centre, reach 80% of its width
  and height). A fill beside the text is a gap in the art (Hero strips b, g).
- text within 0.25 of the shape's centre: text off to one side lies on a
  panel's white corner.
- text at most 1.2× as tall as the shape's inner rectangle (as wide, for
  vertical text): a bubble is drawn round its rows. Real bubbles reach 1.05;
  the white inside the "Z" on *World God* page 25 measured 1.32, with the
  narration's "A / MAN OF" across it (2026-12-22). Text wider than the inner
  rectangle is normal (an oval trades width for height: up to 2.0×), and
  solidity can't separate it either: a real "I AM" bubble measured 0.49, the
  Z 0.75.
- neck 0.88: two parts of one fill stay one bubble only where the widest
  path between them is at least 0.88 of the narrower part's own width.
  Separate bubbles drawn touching measured 0.03 to 0.87; parts of one bubble
  0.99 to 1.0. Three pairs marked as two bubbles share one shape with no
  neck at all (1.0): the grouping tells those apart, next section but one.

**Where it departs from the brief**, each time because the set said so:
- heights within 1.6×, not 1.3×: same-paragraph lines measured up to 1.55×;
- a shared axis within one line, not tighter;
- "ink between" is a chain of unlike pixels crossing the gap, not "anything
  dark": text over art has dark pixels between every pair of its lines;
- a line's background compared with its neighbour's was dropped: touching
  lines in one box differed.

**Opaque, pulled in 2 px:** at 95% white the English showed through (page 25's
"HECK?!" under "Чорт?!"). The brief asked for a pixel or two inside the
outline so the bubble keeps its shape; at 2 px the outline still shows on the
phone, paged, zoomed and in the long strip.
**Row by row through the shape, not one rectangle** (2026-12-22, the owner's
pick of options the coordinator laid out): an oval's bounding box has its
corners on the outline and the art outside it, and its largest inner rectangle
gets only about 0.7 of each axis, picked for area, not for the text. On Kaze
p08 a 112 px wide text got a 73 px rectangle in one arm of an L-shaped fill.
Each line now gets the shape's width at its own height ("The text's lines are
broken by our own code", above). The inner rectangle is left for one test: text
taller than it runs across the shape.
**Cost:** 20–50 ms a page on the JVM, warm. On the phone (debug build): 133–161
ms a full page warm, about 700 ms on the first call after the app starts; on
the MI 9 80–110 and 200–300 ms.
**The fixtures' copy is a cache:** CI replays the grouping from the stored
bubble data, since it has no images. So the data carries `bubbleVersion`, the
replay refuses another version, and a machine with the images scores the
recomputed data and fails if the stored copy differs (the coordinator's
conditions, 2026-12-21). Shapes are stored as polygons: spans would take
2.7× the numbers even on a 4× downscaled grid (`specs/speech-bubbles.md`).
**Don't:** take a bigger fill for a better bubble: an open shape floods the
page, and the caps are what stop it. Don't paint a leaked fill. Don't drop the
fixtures' bubble data, or change the detector without bumping
`BubbleDetector.VERSION` and rewriting it in the same commit.

## A second search closes the gaps the flood fill leaks through

**What:** for each line the flood fill leaves without a bubble, `BubbleSearch`
erases the letters, closes the gaps in the outline with a ball of growing radius
(0 to 1 line height), and takes the first region that passes every test: compact,
centred on its text, ink along its border, room round the text, no block torn.
**Why:** the regression set hid the need for it, with 4 leaks among 112 bubbles.
On 179 pages of 62 other titles the fill alone found about 80% of the blocks in
bubbles, and with the search about 98% (a tested Python version, thresholds held
on 66 pages they were not tuned on; the Kotlin gives the same shapes but for a
handful). Outlines are dashed, fluffy, burst, open at a panel's edge, or stand on
pink, grey or black.
- It also finds caption boxes, plates and message windows: 8 blocks the set marks
  as outside bubbles. That is wanted: painted in their own colour (`BubbleGround`)
  they look better than a white box on top.
- The ball is measured against the text a region holds, not only the line it was
  sought for (2026-12-22): on *World God* p6 a junk line three times as tall lay
  across a note, a ball large for the note passed as small, and a leaky shape
  painted over the art.
- A shape may leave out one line of five or more in a block, never one of four
  (the Python allowed a quarter): "AND / THE MOTHER WHO…" on *Kaze* p10 lost its
  first line.
- **Speed:** the picture is prepared once per ground level, not per line; one
  flood from the largest ball down gives every radius; a region is grown back only
  if its hull allows it, and not again when nearly the same one was ragged. All of
  it checked to change nothing on the 179 pages. A smaller picture (lines 10 to 20
  px tall) was faster and gave other shapes: not done.
- **Cost** on the MI 9, debug build, the whole bubble step, before → after: ordinary
  pages 60–80 → 230–460 ms, large scans and strips 220–330 → 550–900 ms, *World
  God*'s cover 0.12 → 1.3 s, the *Kaze* p10 spread 0.07 → 1.8 s (two dozen captions
  on one black ground).
- **On four threads** (2026-12-22): up to eight lines are searched at once and their
  results taken in one by one, in the old order, since one search spares lines after
  it; the shapes are the same to the point on all 179 pages. 0.1 s less on
  a page with many of them, on the MI 9.
  What a search tells the later ones is settled for each when it is prepared (2026-12-25): it is what those taken
  in by then had found out. A list they shared, added to while some ran, failed now and then (DEF-38) and
  then hung on which of them was quicker.
- **Not beside the reading:** on 19 of the set's 23 pages the reading widens, adds or
  joins lines, and the shapes depend on the lines' boxes. It would be done twice.
**Don't:** loosen a test for one missed bubble without the 179 pages
(`BubbleSearchPagesTest`): text over a drawing passes most of them.
**Bubbles that a sound ties together are taken one by one** (2026-12-25, version 9, `Lobe.parts`): lettering across an
outline breaks it, and by where its line's box ends, a pixel up or down, it counted to the bubble or to the panel. Then the
whole was no bubble, and none of its parts either (*mko17* p7, "LET'S..." and "HUR...RY!"). Now each part is tried by itself, last
of all, where the second search has found nothing too: up to 0.45 of its edge may border on another part, and it must
bulge (`SoundFrame.isBubble`). Such a shape counts as one of the second search's, or drawn sounds in it are
translated. **Tried and worse:** the parts before the second search (it finds many of them whole, the parts have a
straight cut), and to grow the parts from the middle of the lines, not from their boxes.

**See-through and hatched bubbles are found by their outline alone** (2026-12-26, version 10, `OutlineRays`, the coordinator's
draft): both searches look for a ground of one level, and a bubble through which a panel's edge or the art shows has none.
Last of all, for texts still without a bubble, 96 rays go out from the text's middle, and the best closed way along dark
lines and along edges from light to dark is the outline, if at 0.85 of the rays there is one, no gap is over 0.15 of the
way round, and it is 1.2 times as strong as what is drawn inside.
**What tells it from a panel** is how it runs: taken apart into waves from its own middle, all but the first eight leave 0.003 to
0.0095 of its mean distance in a bubble, 0.0096 in the smoothest panel. One without a gap and with the text right in its middle may
have 0.0112: the first panel like that has 0.0122. The draft went by the bends from ray to ray in heights of a line: a pixel's
step in small lettering is as large, and it took 28, three of them wrong.
**The edges matter:** where the outline crosses into dark art there is often no line at all, only the inside's end
(*nzh23* p5, both of *mko00* p8). Without them those stay out, with them no wrong one comes in.
**A bubble found is not yet a better page.** With the outline alone a third of them looked worse than before: black letters on
a dark hatch without their white rim (*cja03* p7, *mko02* p16), the text pushed aside by what shows through, taken for a drawing
(*nzh22* p5, *zlevel* p3), the outline and a sound across it nibbled at by the paint (*xko15* p15, *cko19* p15). So: the
ground round the text is light all over or dark all over (its darkest twentieth 140 or more, or its lightest 130 or less; the bad
ones have 82 to 124), or the text keeps its box; and in such a bubble (`BubbleShape.isSeeThrough`) nothing counts as a
drawing and only the letters are painted out.
**Steady:** with every line's box moved by up to 0.18 of its height, as ML Kit does from one scroll place to the next, 27 of 32 are
found 13 times of 16 or more. For that the lines of other blocks that lie in the outline whole count to the text (one text's
lines come apart for a box too low), and the outline is measured from its own middle, not from the text's.
**It gives:** 32 bubbles on 1,071 pages, each looked at before and after; no text elsewhere changed.
**Left:** eight whose ground is light and dark; some 13 drawn with corners or a burst (*mko01* p4, *vko02* p53), hatched as strongly
as outlined (*zspy* p61, *azh24* p7), or tied to a sound. **Don't** loosen the roughness for them: panels come in at once.
A note written across the outline gets a box now, where it had none (*czh22* p5 and p8, *xko15* p15).

**A letter that touches the outline is no part of it** (2026-12-23, version 8, `OutlineDents`):
the two are one piece of ink, the shape ran round the letter, and an "F" stayed on the page
beside the translation. The dent is closed with a straight line when the way round it is long
for its neck, the outline is smooth on both sides and goes on the same way, a third of it is
ink, and it is in a line's box at one of its ends. Small letters grow together, so it may be a
few of them: "THE" of "THEN LET'S". **Or a whole row** (2026-12-26, version 11, `rowOf`): "UNACCEPTABLE" on the edge of the panel under its
bubble stood in the middle of the answer. The same signs, a straight line over 0.6 of the row's width, and a quarter of the row's ink in it. On 1,165
pages it closes 2, both letters, one of them half; three more, in a corner or on a round outline, stay. **Tried and dropped:** the line laid along the drawn outline
between the letters; no better. On 652 pages the first kind closes 18, all of them letters. **Don't**
drop one of the conditions: with the neck alone it took 79, most of them hair, spikes and
halftone, and a spike cut off is a hole in the outline.
**A shape found inside a known bubble is that bubble** (`BubbleDetector.liesIn`, nine tenths of it):
the second search found the bubble of "He's totally" once more for "fine!", and its text was
lost. One that is larger than the known bubble and takes it in stays as it was.
**One ground only** (2026-12-23, version 7): a shape is rejected, and the search for that
line ends, when more than 28% of
it, its lines aside, is 16 to 70 grey levels off the ground next to the text: neither
that ground nor ink. On *SPY x FAMILY* p1 a see-through caption lay in a panel 22 levels
darker, and the search took the panel, then a part of it, and painted over the drawing.
Of the 169 shapes of this search on 234 pages the rule rejects that one, a scanlator's
mark and a sound effect; the next has 22%. Without a shape the caption counts as plain
ground. **Don't** compare the middle level far from the text instead: a shape that
holds the caption and a part of the panel passes.
**Its loops are written for speed** (2026-12-24, `BubbleSearch`, `Masks`), all shapes, masks and
colours of 847 pages the same to the pixel before and after:
- **No call for each pixel.** A lambda `(Int) -> Unit` of a local function, `in 16.0..70.0`, a list's
  iterator: each makes an object a pixel. Plain loops, or `inline`, in whatever goes over a mask.
- **Runs, not pixels** (`Masks.Runs`), for pieces, the largest piece and holes: there are far
  fewer of them.
- **What all wait for is made on all threads.** Every search for one ground needs the distances over the
  whole page; one thread made them while three waited. Now four do, a band of rows each
  (`Masks.distancesUpTo`): right as far as the largest ball reaches, which is all that is compared.
- **A middle level is counted, not sorted** (2026-12-25): 256 counters. A box is marked in a mask row by row, not asked of
  each pixel; the bitmap is read once for a bubble, not pixel by pixel (`BubbleGround.of` asked up to 44,000 times).
- **What one block's window can't reach is left out before its pixels are gone over** (`PlainGround`): the other blocks further
  off than its corners, the shapes that are nowhere near.
- **What a bubble needs is looked at block by block, for all bubbles at once** (2026-12-26, `BlockGrounds`, `looks`): what goes from under each
  text, what stands outside the shape, the art beside it. By the bubble, three threads waited for the largest one.
- **Colours are made up only where something is painted** (2026-12-26, `UnevenGround.filled`), not for the whole box, and its middle colour is
  counted in one go. The patches of 1,165 pages are the same to the pixel.
- **What the mends of the night before had cost, and what came back** (2026-12-26, the MI 9, builds without the debuggable flag and compiled whole, medians of
  two or three rounds by turns, no network). Seven paged pages, the evening before -> after the night -> with these: whole 1,121 -> 1,214 -> 1,176 ms, of it grounds 59 -> 93 -> 65;
  the layout, which comes after, 58 -> 97 -> 63. The most on one page: 242 ms more, now 87. Three strips: 820 -> 836 -> 806.
  Again with `6da95c344`, the phone on its battery, where a page takes a fifth longer and two runs of one build differ by up to 0.24 s: 42 ms more than that evening in the mean of the seven pages, on six of
  them under 60. *sja00* p3 has 106 (ten runs each): a row read once more and the search for see-through bubbles.
- **The border of a region is counted once** for all twelve balls (`Reached.borderOf`): a pixel leaves it when
  the last of the four beside it is taken in, and that is known from the order they were.

## One shape may hold several utterances

**What:** lines in one shape join down a column (`OcrLayout.sameColumn`), then the
pieces of a row, instead of all becoming one block. `BubbleParts` then gives each
block the part of the shape nearest to its text.
**Why:** bubbles drawn joined read "THE ONLY YOU'RE PERSON SO THAT'S ABLE STUPID!!"
row by row, and no neck tells them apart. On one axis a gap of 2.2 lines still
joins: an utterance often misses a line in its middle, while joined bubbles stand
askew.

## Before the grouping: cut lines, lost spaces, addresses, twins

- **A line ML Kit ran across two columns is cut before it is read** (`LineCuts`):
  the gap is measured on the pixels, because its word boxes are often shifted, and
  the lines above and below have to agree. On 202 pages it cuts three lines, all
  rightly; `LineCutsTest` holds it to that.
- **Where the gap is as narrow as a word's, the axes decide** (2026-12-23,
  `AxisCut`): a line is cut when each part is centred, to a third of a letter, over
  or under a line of its own, and none is centred on the whole. The gap must still be
  a third of a letter wide, or the parts at two heights: *Put Your Hands* p5 has two
  pixels between "WHAT'S" and the "IS" of another speaker. Closer than that only where
  every part is on its axis to a quarter of a letter and the whole on nobody's.
  **Don't** loosen the gap alone instead: spaces between ordinary words are as wide.
- **What may say so, and what may not:** the parts of a line cut in an earlier pass
  ("SUN'S | CHIHIRO." under "THE | AT THAT,"), and the neighbours of a line that runs
  across the same two texts ("I TOLD YOU | ORDERED A" over "NOT TO ORDER | BENTO!?"); such
  a line itself says nothing of the whole. **Half a row says nothing alone:** where ML Kit
  made two lines of one, "INCIDENT AND | SO, HE", up to a letter and a half apart, they
  count as the row. Without that rule three whole captions were cut in mid-word.
- **On a drawing** no column is free of ink. A gap ML Kit saw counts when the words on
  one side stand on the axis of the lines above and below (`gapBesideText`). Where it ran
  two words into one, the seam is where the one text would end by its axis and the other
  begin, moved to the least ink near by. One narrow thing between two texts, a panel's
  edge, is dropped; never two.
- **A piece of a cut line** is read up to the middle of the gap only
  (`FoundLine.columns`): the usual margin took in the other text's first letter
  ("HER FATHER'SK"). And no two pieces of one line are joined again, by the row search
  or in the layout (`TextItem.cutFrom`, kept in the fixtures).
- **Checked** (2026-12-23) on 294 pages, 279 with text: 12 of them change, all
  for the better. `LineCutsTest` holds the cuts on 215 pages: 17 lines. Not cut:
  *Witch* p8, "I'll change jobs." beside "That's right.", whose words ML Kit ran together
  on a drawing. Nothing but the step between "change" and "That's" tells them apart, and
  the one other leaning line with such a gap, a "KEEP OUT" tape, is one text.
- **A number only one reader has gives way to a common word** (2026-12-23,
  `WordVote.wordForNumber`): numbers cost nothing in the vote, so "MY INTEREST 15...
  GIRLS." on *World God* p14 stood against "IS" and "I5". Where the other two have
  letters there, and one of them is a common word that looks like the number, the word
  is taken. A number that a second reader has as well stays. 188 of the set's 191
  blocks are read right with it (187 before), and no other line changes.
- **A line that leans across two rows is parted** (2026-12-23, `LineCuts.uncrossed`): on
  one page ML Kit made one of the end of a row and the start of the next, and it read "THE
  CROWLVED WITH". Its words go to the rows they stand in, when a level line stands in the
  row it begins in and another in that where it ends. It acts on one line of 382 pages. Where the line's ends stand
  in no row its first and last words are asked (2026-12-25): one that leans much begins above the row of its first
  word (*nzh17* p7, a bubble that was two blocks and had lost letters). The ends come first: the other way round
  *cja01* p10 is mixed up.
- **Two lines alone in one shape stand no more than three lines apart** (2026-12-25, `MOST_USUAL_GAP`): of only two
  their own gap is the usual one, whatever it is, and "SORRY." and "I—" of two bubbles found as one were one text. It
  parts six texts on 1,071 pages, all rightly.
- **A site's address alone stays, in a frame too** (2026-12-25, `OcrText.isSiteAddress`): a thin frame round one is a
  bubble to the search. With words round it, "GO TO …", in a bubble, it is speech.
- **A long text without English stays** (2026-12-25, `OcrText.isNoEnglish`): outside bubbles, six words at least and at
  most 15% of them in the word list. A letter in an invented script (*mko02* p13) got a large box of nonsense over the
  hand that holds it. Names are shorter. Without the list the rule is off, or every long text would be left out.
- **A scrap inside the whole line's box is that line** (`OcrLayout.isSameLine`), from three
  letters on: a band's edge left "STU" beside "STUFF LIKE THIS.".
- **Two dots are three** (`OcrText.mended`, on a block's text): the
  recognizers run close dots together, in about one ellipsis of four. Nothing else
  on these pages is written with two.
- **Slips the letters give away** (2026-12-23, `TextSlips`, on each line as it is read; the
  models' odds don't tell these): one dot before the first letter or after a space is "...",
  and so is one by itself at the start of a line, ". BY THE WAY";
  a comma between two spaces goes, unless ML Kit has it too; "!" after a comma is an "I"
  ("AFTER ALL, I"), and where only ML Kit has such a stroke the second reader is asked;
  "ASI" and "AMIA" are "AS I" and "AM I A", the I in capitals only, for "Andi" is a name;
  "B4" and "THE4" are "BY" and "THEY"; eleven pairs like "TOOMUCH" come apart by a list.
- **"AMI" is a name** (2026-12-23): "MISS AMI" became "MISS AM I" in six texts of one title. After am,
  do, or, did and had an I stands apart only if ML Kit has the space too, or a word before asks
  for it: "WHAT AM I".
- **Digits among letters are letters when a common word comes of it**: "S0", "1S", "W0RD", and
  "0O0HH" whatever it is. **Not a number with its unit, nor a word with its number**
  (`TextSlips.isNumbered`): without that "80TH" was "BOTH", "4AM" "YAM", "PART5" "PARTS", "R18" "RIB",
  on no page we have. **An O in a number is a nought** (2026-12-25): "7OOK" followers became "70 тисяч".
  "15" alone on its line is asked of the second reader, and is "IS" when that
  one is 95% sure.
- **Rows read more go through `TextSlips` too** (2026-12-23), as every line does: "1-I'LL" had
  stayed. "SEX:" and "SEXEDASH" are a translator's "SFX:", and a dot after a word no sentence ends
  with is none ("INTO.THE").
  "IF 1 | MAY" is mended on the block (`OcrText.mended`), its words being on two lines.
- **A bracket without its other one, and a "/" or "|" in front, go before translating**
  (`OcrText.withoutOutline`): a bubble's outline beside the text was read so.
- **"DON'TDO" comes apart whatever the space costs** (`WordVote.withSpaces`): no name has an
  apostrophe inside. And "M-..." costs nothing: the M was changed for a dot.
- **Apostrophes comics leave out come back before translating** (`EnglishText.withApostrophes`):
  "CANT", "IM", "THATS". "ILL" is "I'LL" unless the word before or after says otherwise ("FEEL
  ILL", "ILL WILL") or the sentence ends with it. "ITS", "WERE", "WELL" and "SHELL" are words of
  their own and stay.
- **A long word nobody knows gets its first letter back** (`withFirstLetters`), eight letters and
  more, when just one letter makes a common word of it: "ONCENTRATE", its C on the drawing.
- **"OCLOCK" is "O'CLOCK"** (`OcrText.mended`): no recognizer sees that apostrophe, and there
  is no such word.
- **"SO", "IF", "IS", "OF", "OR" and "AS" get small letters in text that isn't
  shouted** (`EnglishText.withoutStrayCapitals`): their letters look alike in both
  cases. Longer words stay, as they may be stressed ("it is MINE").
- **A word nobody knows is taken apart into frequent words** when both models mind
  the spaces little (`WordVote.withSpaces`): "OFAJOB". "Frequent" is the "+" in
  `common_words.txt` (SCOWL to size 35): with all common words "ANDI" and the like
  fall apart.
- **A site's address outside a bubble is skipped** (`holdsSiteAddress`): 15
  watermarks on the 179 pages, nothing else. Endings that are also words (`.me`,
  `.to`, `.tv`) are left out: "HELP.ME" is a sentence without its space.
- **A page over 3000 px tall is read at half its size** (2026-12-23, `OcrLayout.shrinkOf`,
  `HalfPageImage`), in every language and by every engine; not a long strip, whose width counts.
  A page of 4320x6102 did not run out of memory on the MI 9, since it is read in bands, but
  took 14.6 s, 6 of them looking for bubbles; now 5.8. On 23 such pages of 6 titles,
  English only, 165 of 167 texts have the same letters; one sound effect and one "!?" differ.
  **Everything found is in the halved pixels,** and `PageTranslation`'s size says so to the
  overlay: scaling the masks and shapes back would be one more thing to go wrong. Only a
  cloud retry of one block goes back to the full size. It is decoded whole and averaged, as
  the 23 pages were; `inSampleSize` would take less memory, but whether it averages a PNG or
  skips pixels, and what that does to thin letters, was not tried.
- **A line read twice in two bands** counts as one when one reading holds the
  other (`isSameLine`); the longer stays.

## An echo walks the Auto chain, unless Google echoes one word

**What:** In the Auto chain (`TextTranslator.translateAutomatically`) a
translation that is the source handed back (`OcrText.isUntranslated`) is not an
answer: the next provider is asked, and an echo stands only if every provider
returns one. Refinement (2026-12-21): when **Google** hands back a text of **one
word** (`OcrText.isSingleWord`), that echo is taken at once. An answer with no
letters for a source with letters (`OcrText.isLetterlessAnswer`) is no answer
from any provider, the user's chosen one included, and is never cached; one
already cached counts as a miss. `PageTranslator` then drops every block whose
translation is an echo of one word, whatever its confidence, as it drops
uncertain echoes.
**Why:** The chain once stopped at lingva.ml's echo while Google stumbled, so
bubbles stayed English and MyMemory, which worked, was never asked: hence walking
on. But one word Google hands back is a name or a sound effect, and walking on
costs time and finds junk: on one page the SFX read as `THE'` waited out Lingva's
timeouts and ended in MyMemory's ".", so a box with a dot sat on the page and the
whole page took 12.8 s instead of about 5 (DEF-16). A box that repeats the word
under it adds nothing and hides the art.
**A text without a space is one word** (2026-12-23), whatever its letters are parted by:
"AH+H..." off a drawing walked the chain for 8 s and was then dropped as unreadable.
**Don't:** Take a sentence's echo at once: that is the stumble the chain exists
for. Don't count a Japanese sentence as one word: it has no spaces, so
`isSingleWord` is never true for CJK text.

## DeepL is gated behind an API key

**What:** The chip is disabled without a key, the option is hidden from the global
list, and a stale `DEEPL` selection silently falls back to `AUTO`.
**Why:** DeepL has no keyless tier. Selecting it without a key made every
translation fail while the UI blamed OCR ("no text recognized").

## `NoText`, `Unread` and `Failed` are different results

**What:** `RegionTranslateResult` distinguishes "OCR found nothing" from "the page could not be read" (its picture
could not be decoded, or the recognizer broke down) and from "translation failed", with different toasts. A request
on a screen of a strip takes in several pictures; `PagesAsked` tells once how it went, and "no text" only when none
of them had any.
**Why:** One shared error message sent debugging in the wrong direction — a broken
provider looked like an OCR problem, and an AVIF page nobody could decode looked like one without words (DEF-53). A
strip cut into many short pictures nearly always has one without words on screen.
**Don't:** Collapse them back into a nullable return.

## A short OkHttp call timeout and per-instance backoff

**What:** 8s call timeout on the translator's client; a failing Lingva instance is
skipped for 5 minutes.
**Why:** The shared `NetworkHelper` client allows 2 minutes per call. With several
blocks per selection, one dead public instance made the whole feature feel broken.

Refinement (2026-12-21): Lingva and MyMemory time out after **2.5 s**
(`fallbackClient`); Google and DeepL keep 8 s. The fallbacks are asked one block
at a time, only after Google failed that block, while the page waits on them:
lingva.ml's 8 s timeout was most of a 12.8 s page (DEF-16). Google keeps 8 s
because it now carries the whole page in one request.
**Don't:** Ask the fallbacks in parallel or hedge them with a second request to
save more time. MyMemory's anonymous daily quota is small, and spending it on
races would leave nothing for the blocks that need it.

## Google's 429 rests that client, and the request moves to the next

**What:** every `translate_a/single` call (the page batch, a text alone,
`lookupVariants`'s `dt=bd`) goes through `GoogleClients`: `client=gtx`, then
`at`, then `dict-chrome-ex`. A client that answers HTTP 429 rests for 10
minutes and is not asked again until then; the same request goes on to the
next. With all three resting, Google counts as failed and the Auto chain goes
on to Lingva and MyMemory as before. A timeout or any other error is not a 429:
no rest, no other client.
**Why:** reports since about 2026-09 say `gtx` answers 429 to many users
(seen here on 2026-12-21). The three clients take the same parameters and
return byte-identical JSON (`dt=t` one line and a two-line batch, `dt=bd`,
Japanese and English sources, checked against the real endpoint on
2026-12-21), so switching costs nothing. Ten minutes keeps a refused client
from being hammered on every bubble and lets it back in once Google relents.
**It is a patch, not a fix:** all three are the same unofficial keyless
endpoint, and Google can refuse them together or retire one. The real answer
is an official API or another provider, which this does not choose.
**Don't:** retry a resting client sooner, or treat a timeout as a 429 (a slow
network would rest all three for ten minutes). Re-check the three clients
against the real endpoint when Google's answers change shape.

## A page's texts go to Google in one request

**What:** `TextTranslator.translateAll` sends every block of a selection that is
not cached to Google together: joined with a newline, split back by it
(`GoogleBatch`), one request per 1500 source characters or 8000 URL-encoded
bytes. Each block is then judged alone by the Auto chain's rules: an answer
with no letters, no answer, or a sentence handed back sends that block on to
Lingva and MyMemory by itself; one word handed back stands. An answer with the
wrong number of lines sends every block of that request one by one, as before.
Each block is cached under its own key. DeepL, Lingva and MyMemory stay one
request per block.
**Why:** One request per block, four at a time, cost page 25 of the test manga
ten requests in three waves, about 0.6 s a wave on the owner's network. One
request carries the page in ~0.1–0.3 s. Checked against the real endpoint on
2026-12-21: ten blocks came back as ten lines, word for word the translations
they got one by one, including a sentence cut across two blocks, and `THE'` was
echoed as it is alone. The endpoint took a 14 KB request and answered HTTP 400
to a 19 KB one, so the byte cap keeps Japanese (nine bytes a character) well
inside it; 1500 characters is the size others send to the same endpoint.
**Don't:** Change the separator without checking the new one against the
endpoint: the newline is the one that was checked, and a marker that Google
translates, moves or drops would put one bubble's text in another's box. Don't
retry Google one by one after the batch request itself failed: every block
would fail the same way. They go straight on down the chain.
Reports say `translate_a/single?client=gtx` has answered HTTP 429 to many users
since about 2026-09. It answered this phone with 429 once on 2026-12-21 (a word
lookup) and normally three minutes later. A Google failure logs its kind (`HTTP
429`, `timeout`); switching clients or backing off on 429 waits for that data.

## Gemini is asked beside Google, and Google's answer waits 3.5 s for it

**What** (2026-12-25, `askBeside`, `TextTranslator.translateAll`): with Auto and the user's own key a page goes to both at once. What
Gemini answers within 3.5 s is shown in its words, the rest in Google's, which by then is there.
**Why:** the owner's design said 5 s and Google only after that (`deferred-work.md`, 2026-12-21); since then a page is to take 1.5 to
2 s in all. Asked beside, a late or refused Gemini costs a page at most 2 s more than Google alone, and an answer in time
nothing. Google's requests cost nothing.
**Its cache entries are its own:** else every text Google translated before the key was added would keep Google's words.
**The model is not the recognizer's choice:** reading a picture wants the best Flash, a page of texts the quickest, Flash-Lite, and as
little thinking as it takes, for each second is waited for.
**The next model is asked when the first is late or refuses** (2026-12-26, `GeminiTranslator.askInTurn`): in two hours of a night 3.5
Flash-Lite answered "high demand" (503) on 3 of some 95 pages and took over 3 s on 4 of 31. So the next Flash-Lite is asked once the first
has refused, or said nothing for 1.8 s, and whichever answers first is heard. Then 31 of 31 pages were answered within 2.8 s, two
later runs had 2 and 3 over 3 s and none over 3.8; for that the wait went from 3 s to 3.5. A refusal rests one model, for each has
an allowance of its own; a refused key rests all. One that answers 404 rests for a day: "no longer available to new users" and on the list
all the same.
**The series' title goes along** (the owner's idea, 2026-12-26): it may tell who the people are. And where nothing tells a gender one is
to be chosen, or it writes "впевнений(-а)".
**An answer with a slip is Google's** (`GeminiPage.hasSlips`): a word part Latin, part Cyrillic, a letter Ukrainian does not have, two forms
for one; 3 of 254 texts.
**Measured** (2026-12-26, on the owner's key; 254 texts of 31 pages of 13 titles no rule was tuned on, judged blind): another meaning in 31 of
Google's, 5 of Gemini's before these three, 2 after; the wrong gender or "ти" and "ви" mixed in 28, 3 and 2; a clumsy phrase or a form that is none
in 62, 22 and 14. A page takes 1.5 s in the middle, 0.8 to 2.8.
**The temperature is 0.2, not the API's 1.0** (2026-12-26, `GeminiPage.TEMPERATURE`): a page is asked for once, and much of what was wrong in one
answer was right when the same page was asked again. Judged blind on 937 texts of 200 screens, one answer each: another meaning in 27 at 1.0 and
12 at 0.2 (16 and 10 on the first 100 screens, 11 and 2 on the second), any fault in 89 and 62. No answer went round in circles, which is what
Google warns of below 1.0. As quick as before.
**Pictures do not go along** (2026-12-26, ten reduced pages with the owner's leave): seven wrong meanings were right with the page's picture, and as
right in two repeats without it. An answer took 2.6 s in the middle and 4.6 at the most, without a picture 0.9 to 1.5.
**Tried and no better:** two wordings that ask for no gender where nothing tells it (6 to 8 of 26 mended; the owner: a wrong gender matters
little); more thinking ("low"), and later more often; Gemma 4 as the last to fall back on: 15 refusals, and of 8 pages 4
without an answer in five tries.
**The key is the owner's:** they enter it in the app, never in a chat, and no agent looks for one.
**Don't:** show Google's answer first and change it when Gemini's comes: the text would jump under the reader's eyes.

## A sentence handed back, or a stand-in's answer, is not kept

**What** (2026-12-25, `TextTranslator.keep`): the disk gets what Google, or the provider the user chose, answered. An echo of more
than one word is not stored at all, and what Lingva or MyMemory said under Auto only in memory.
**Why:** both were stored for good. A bubble that all three handed back during an outage stayed English on every later visit, and
one that MyMemory had put badly stayed bad long after Google was there again.

## A translation is drawn on whichever holder shows its page

**What** (2026-12-25, `PageTranslationBinder.showOn`): the binders that show a page are known (`bound`, held weakly, main thread only), and
whatever comes back for a page is drawn on those that show that page now.
**Why:** a holder is not the page's for good. A strip hands its holders on, so a single block translated or read again in the cloud
while the reader scrolled was drawn over another page. A paged reader makes a new holder when one comes back to a page, and
a translation finished meanwhile was stored but not shown until the page was left again.

## What does not wait for something is done beside it

**What** (2026-12-24, `PageTranslator.translateRegion`):
- **The texts go to Google as soon as they are blocks.** What the blocks stand on and how they
  are lettered (`placed`: `BlockGrounds`, `LetterStyles`) is worked out meanwhile, and only the first
  box waits for both. Google takes 0.4 to 2.5 s, for one text as for eleven. Cached texts are handed
  over beside the requests (`TextTranslator.translateAll`): handed over before them, they
  held every request up until the colours were there.
- **The ink the lines' boxes miss is looked for beside the first reader** (2026-12-25, `SideBySide.startApart`): it needs the boxes and
  the grey, not what the lines say, and with the reader on the graphics chip the processor has nothing else to do. On a thread of its own
  and not in the pool, over which it shares its own looks out: it would wait for itself. "ink" in the log is what is still waited for.
- **A region read in one piece is decoded once,** for the recognizers and for the bubble search
  (`RegionPixels`), and its grey is made beside the reading: neither depends on the lines. A
  long strip is still decoded twice: a band cut out of a larger bitmap may not be to the last bit
  what the decoder gives for the band, and this was to change no result.
- **What it brought** with the loops above, on the MI 9: whole pages from the app's build without the
  debuggable flag, screen lit, translation cached, medians of two mirrored rounds, before → after in ms.
  What is left is nearly all reading.

  | Page | All | Bubbles, with decoding and grey | Colours and lettering |
  |---|---|---|---|
  | *cja00* p3, 47 lines | 8462 → 7584 | 1251 → 634 | 286 → 87 |
  | *cja14* p3 | 6576 → 6150 | 849 → 519 | 184 → 58 |
  | *aja16* p6 | 3706 → 3316 | 579 → 311 | 194 → 56 |
  | *INKYA* p7 | 2695 → 2488 | 218 → 63 | 97 → 35 |
  | *Kagura* p10 | 1980 → 1995 | 185 → 130 | 37 → 26 |
  | *SPY* p11 | 1809 → 1743 | 182 → 80 | 23 → 10 |

  The reading itself loses 0 to 4% to the grey made beside it, which is less than the grey took by itself.
**Not done:** beginning the bubble search on ML Kit's lines. Its first step erases the letters of all
lines, and the boxes of most change while they are read; what it had found would have to be checked
line by line to give the same shapes.

## Boxes appear as each block is final

**What:** In overlay display, `PageTranslationBinder` draws the boxes ready so
far each time one more block is final (`PageTranslator.translateRegion`'s
`onShown`, merged through `previewOverlay`); the overlay cache gets only the
final set. The panel, the WebGPU panel and original-first mode still show once,
at the end.
**Why:** The owner chose this over drawing every box with the original text
first and swapping in translations: a slow block (a Lingva fallback) no longer
holds up the page, and no box shows text that is about to change. The filters
(unreadable, one-word echo, no letters) decide per block before it is drawn, so a
dropped block never flashes on screen.
**Don't:** Draw on the view without checking the holder's page key: a holder is
recycled for another page while a translation is still running, and a late
result would draw over the wrong page. The final result is stored for its page
either way.

## The grayscale and contrast pass was removed: unproven, and measured harmful

The grayscale + 1.6 contrast + upscale pass (`enhanceForOcr`) was credited with turning "swolos
manshe" into "swordsmanship". That credit is unsafe: the same change shipped
alongside the script-mismatch fallback (a CJK model reading Latin lettering),
and nobody isolated which one did the work.

Measured against PP-OCRv5 on rendered handwritten text, it never helps and
sometimes hurts:

| Condition | Raw | Grayscale + 1.6 contrast + 3x |
|---|---|---|
| faded grey on grey | 1.000 | 1.000 |
| blurred | 1.000 | 0.989 |
| jpeg q20 | 1.000 | 1.000 |
| all three | 0.968 | 0.925 |

So the grayscale and contrast went (`fa9802724`, 2026-08). Only the
enlargement stays, as `upscaleForOcr` in `PageTranslator`: more pixels per glyph
is the one part with a mechanism behind it. It applies to every engine in the
automatic pass; PaddleOCR then crops its lines from the unenlarged region, and a
cloud re-read of one block gets that block at the original resolution.

**Don't:** bring the contrast back without measuring it on real pages first.

The wider lesson, raised by the repo's owner and worth keeping: this feature has
accumulated compensating machinery — a second recognition pass, a quality
heuristic to choose between passes, digit repair, dictionary repair — much of it
built to work around one weak recognizer. If a stronger recognizer proves out on
real pages, the right move is to **switch that machinery off for it**, not to
keep stacking. Removing an unmeasured step is as legitimate as adding one.

## The WebGPU reader shows translations in the panel only

**What:** In the WebGPU reader (Settings → Advanced → the high-quality
renderer) a selection's result always goes to the bottom panel, whatever
"Translation display" says, and original-first does not apply there.
`ReaderTranslationController` routes `WebGpuViewer` to
`webgpu/WebGpuPanelTranslation`; a hint under the display setting says so while
that renderer is on.
**Why:** The GPU draws every page into one surface, so there is no page view to
hang `TranslationOverlayView` on, and boxes would have to be re-placed every
frame from the library's state. The owner chose a panel-only Part 1 now and the
overlay (Part 2 of `specs/webgpu-translation.md`) only once Mihon ships the
WebGPU renderer in a release: until then the library's internals may still move
under us.
**Don't:** Route WebGPU results to the overlay, or remove the hint, without
Part 2. When Part 2 ships, remove the hint in the same change.

## WebGPU OCR reads the page through the reader's own decoder

**What:** For the WebGPU reader, `PageTranslator` reads pixels through
`GpuDecoderPageImage` (`ca.mpreg.imagedecoder`), from the page's raw stream.
The classic readers keep `BitmapRegionPageImage` (`BitmapRegionDecoder`) on the
bytes their holders process, and take the reader's decoder only for what that
one can't cut regions out of (`pageImageOf`, DEF-53).
**Why:** The selection is mapped into the image the GPU shows, and only the same
decoder guarantees the same pixel space: it applies EXIF orientation, which
`BitmapRegionDecoder` does not, and it reads AVIF and JPEG XL, which the system
decoder cannot. Mihon decodes WebGPU pages from the unprocessed stream (no split,
no rotate), so the holders' processed bytes would be the wrong image.
**Don't:** Feed WebGPU selections to the byte-array `translateRegion`, or read
the bytes from anywhere but `ReaderPage.stream`. Whether the classic readers
should move to imagedecoder too is an open follow-up
(`specs/webgpu-translation.md`, Part 1 question 7), not an accident.

## The debug log is opt-in in release, off by default

**What:** `PersistentLog` runs in every build, but only while Settings →
Advanced → **Keep a debug log** is on (`DevLogPreferences.keepLog`). Its
default is `BuildConfig.DEBUG`: on in the dev build, off in release. The key is
an app-state key (`Preference.appStateKey`), so backups never carry it.
**Why:** The owner reads in the release app, and when a title failed there
(works in Mihon, not in MangaLens) nothing was left to diagnose; the dev app,
which always kept a log, is rarely used for reading. But the release is
installed by other people too, and a log of what they read must not start
growing on their phone unless they ask for it, so release stays off until its
user turns it on. Kept out of backups for the same reason: the owner's backup
restored on someone else's phone must not switch it on there.
It should work the same in a release build, from code and docs (not seen on a
release install, which must not be overwritten without the owner):
- the `logcat --pid` child: logd (`LogReader.cpp`, `LogPermissions.cpp`) checks
  no debuggable flag, and lets a reader without log credentials in because,
  in its own comment, such a reader "can only access its own log data anyway";
  upstream's "Dump crash logs" runs `logcat -d` in release on the same basis.
  The uid filter itself was not read in the source;
- the `PreviousExit` lines: `getHistoricalProcessExitReasons` needs `DUMP` only
  for another uid's package, and neither it nor `getTraceInputStream` mentions
  debuggable. Native-crash tombstones come from API 31 on and may be null
  (a circular buffer).
**Don't:** Default it to on in release, make it a backed-up key, or delete
files when it is turned off (only Clear deletes, as before).

## Webtoon auto-detection takes two tall pages and no wide one

**What:** A series with no reading mode of its own switches to webtoon only
when, of pages 1–5 of the chapter being opened, at least two are ≥ 2.5 × taller
than wide and none is wider than tall (`WebtoonDetection.kt`). It decides once
every one of those pages has loaded or failed; page 0 never votes. A chapter of
one or two pages never switches.
**Why:** The first version (`42aacbc4b`) switched on a single tall page, and the
switch is saved for the series. Manga chapters carry long credits pages,
recruitment banners and illustrations, so over many chapters a manga with
plainly wide pages was all but sure to end up read as a webtoon (DEF-13). A
false switch costs every later chapter; a missed one costs one tap in Reading
mode. A wide page is a spread, which a webtoon never has, so it vetoes, and
waiting for every voter lets one that loads last still veto. Page 0 is a cover
or a credits page of any shape.
**Trade-off, accepted by the owner (2026-12-20):** sources that stitch a whole
webtoon chapter into one giant image used to be caught by the single-page rule
and no longer are; such a series needs its reading mode set by hand once.
Series already switched by mistake look the same as a manual choice, so they are
not migrated; the owner resets them by hand.
**One source is switched by its host, unmeasured** (2026-12-23, DEF-34): webtoons.com and
its subdomains (`WebtoonDetection.isStripSource`). WEBTOON has strips only, and cuts
them into slices of 800x665 to 800x1280, so none is tall and every series of it opened as
pages. Told by the address, not by the source's name, which an extension may change;
before the reader learns of the series, so that no page flashes in paged mode. The
owner's choice (2026-12-23): this source alone. Lowering 2.5 for all would switch manga:
a common page is 1.4 to 1.5 times taller than wide, and WEBTOON's slices are 0.8 to 1.6.
**Don't:** Switch on one page, let page 0 vote, decide before every voter has
reported, or bring back the single-page rule without a second signal.
