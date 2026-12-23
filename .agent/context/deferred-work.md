# Deferred work & known gaps

Things deliberately not done yet. Not a backlog of ideas — only work that has been
discussed and consciously postponed, plus known rough edges.

## Agreed queue (in order)

0. **The bottom translation panel's interaction is awkward.** Reported by the
   owner after v1.0.4 was verified working: recognition, dictation and the
   overlay all do the right thing, but *handling* the panel does not feel
   right. No specific defect was named, so the first job is to sit with it and
   write down what actually goes wrong — candidates seen while testing: it
   covers a third of the page with the keyboard up, the mic and Translate
   buttons sit far apart at the bottom-left, dismissing means finding a small
   ×, and nothing indicates the panel can be scrolled. **Do not start
   redesigning until the specific complaints are written down**; guessing here
   would produce a different panel, not a better one.

1. **Edit info**: per-manga custom title/cover/notes overrides.
2. **Merged series**: one library entry fed by several sources (largest, last).

Migration (`mihon.feature.migratefromapp`) now has two screens:
`MigrateFromAppScreen` (detect Mihon-family packages, optional all-files-access
storage scan, folder picker fallback) and `MigrateRestoreScreen` (decode the
backup, show new-vs-existing counts, skip-or-update overlapping entries by
restoring a filtered copy written to cacheDir, opt-in settings restore).

Shipped from the earlier queue: translator UX settings
(`translateResultDisplay` overlay/panel + `translateShowOriginalFirst` with
per-block on-demand translation) and More → Migrate from another app
(`mihon.feature.migratefromapp`, manifest `<queries>` for Mihon-family
packages, `.tachibk` folder scan → `RestoreBackupScreen`).

## Translation quality queue (agreed 2026-12-21)

The owner agreed this order after three web-research reports on DEF-14…16 and
on better models (2026-12-21; the reports are not in the repo, their key facts
are here). It follows DEF-14/16 (`32a8d3505`), faster page translation
(`4267279af`) and DEF-17…19 and DEF-12.

**Priorities** (the owner, 2026-12-21): accuracy first, then speed; APK size
matters little. A model is chosen by its accuracy on the regression set, and
speed only decides between options about equally accurate. An option that is
more accurate but makes a page clearly slower (about 1 s more) goes to the
owner. This undoes the size arguments below and in "Discussed, not built".

**Scope: classic readers only** (the owner, 2026-12-21). The WebGPU (high
quality) reader gets no new translation work, fixtures, debug view or device
checks until Mihon ships it in a release or makes it the default. Shared code
only has to keep compiling, with the gate green. DEF-8 and DEF-9 stay open
until then.

**Order since 2026-12-22** (the owner): layout has to be right before anything
is trained.

- **a.** Reading. In: the second reader (`bc2024d50`, item 5) and, with
  `674f0b9c6`, straightened lines, the word-by-word vote and the search for ink
  ML Kit's boxes miss. Still to come: a few small rules, and several lines read
  at once, one thread each (1.7 times as fast on a PC held to four cores).
- **b.** Layout and bubbles: text fits and isn't tiny, and a rectangle only
  where there is text and no bubble. Known causes: the fixed 3 dp margin eats
  small boxes; long words need item 6's soft hyphens; about one bubble in six
  is missed on new pages, and joined bubbles read as one block. All
  of them have a tested recipe: see "Measured on new pages" below.
- **c.** A reader bottom-bar button, in debug and, for now, release builds, that
  saves a page the recognizer got wrong: tap saves the page with its trace, a
  second tap removes it, a long press frames text that wasn't found. It counts
  saved pages and lines towards 1,000, a first target for fine-tuning the
  recognizer (item 8). The pages stay in the app's storage folder, never in
  the repo. They are for training; the regression set stays test-only.
- **d.** Text for the translator, then a check on 10–12 other titles. Two
  faults are measured: `normalizeForTranslation` drops every hyphen at a
  line's end ("LUSICA- SAMA" → "Lusicasama") and writes names in lower case,
  which Google takes for ordinary words. Fixing both changed the Ukrainian of
  65 of 1,204 blocks on new pages, about 25 of them clearly for the better.

**Measured on new pages** (2026-12-22, on a PC, outside the app). Three samples
from 62 titles the set doesn't have; pages, texts and scripts stay outside git.

| | Before | With the recipe |
|---|---|---|
| Lines read right, 53 pages used for tuning | not measured | 1,366 of 1,373 |
| Lines read right, 60 control pages | 1,159 of 1,186 with PaddleOCR alone | 1,178 of 1,186 |
| Blocks in a bubble found, first 113 pages (misses marked by eye, close estimates) | about 83%, at `bc2024d50` | about 98% |
| The same, third sample of 66 pages | about 75% | about 98% |
| Regression set: bubbles found | 108 of 112 | 110 of 112 |
| Regression set: blocks grouped right | 173 of 191 | 177 of 191 |
| Translations in bubbles under 9 sp, 979 blocks, page at screen width | 26% | 18% |
| The same, smaller than the original's line height | 15% | 8% |
| Translations outside bubbles under 9 sp, 212 blocks | 52% | 38% |

- The 60 control pages were not used to tune reading. The bubble thresholds
  were chosen on the first 113 pages; unchanged, they found about 96% on the
  third sample. The last few rules came from that sample's own misses.
- On the third sample reading was checked by eye only where the readers
  disagreed or a word was unknown: about 8 misread lines of 1,460.
- The app's own reader (`674f0b9c6`), run on the JVM from a separate checkout,
  read the control pages just as the recipe did: 1,178 of 1,186.
- The regression set hides the bubble problem: it has only 4 misses.
- 143 of the 979 blocks in bubbles share a shape with another one (joined
  bubbles). Each needs its own part of the shape, or their texts overlap: every
  pixel goes to the nearest text.
- The text sizes come from a copy of the overlay's fit on a PC. Breaking long
  words at syllables helps most; thinner margins and tighter lines help less.
  It is a last resort, for a text under 10 sp (9% of the blocks).
- Outside bubbles 30% of the blocks lean by 5° or more, mostly sound effects.
  Their boxes are to turn along the text: all boxes together then cover 18%
  less of the page.
- 99 of those 212 boxes stand on one plain colour. Filled with it and without a
  border, the translation looks like the page's own lettering. Shown to the
  owner on 2026-12-22, no answer yet: not to be built before a yes.
- `sans-serif-condensed` would bring the 18% down to 14%. It changes how the app
  looks: the owner was asked on 2026-12-22, no answer yet.
- Reading both readers' lines costs a second read for 19% of the lines.
- Bubbles are missed mostly because the outline is dashed, fluffy, open or cut
  off by the image's edge, so the fill leaks out. The fix is a second search
  that closes gaps, only for lines left without a bubble.
- Still unsolved: rings of pale dots, text drawn over its own outline,
  see-through bubbles, and one sentence outside bubbles whose lines differ in
  size.

1. **Done (`c85785f61`, 2026-12-21): a regression set and a debug view.**
   23 pages (`specs/translation-regression-set.md`), page images outside git.
   Baseline: 113 of 191 expected blocks grouped right, every failure a known
   DEF-15 case. Its findings changed the DEF-15 item: "OUS 3D" is never recognized by
   ML Kit, so grouping cannot bring it back, and ML Kit's box for "INVOLVED"
   starts at the V, which explains "WOLVED" (see DEF-15).
2. **Done (`8efcd96f5`, 2026-12-21): a guard against Google's 429.** When `client=gtx` answers HTTP 429, stop
   using it for 10 minutes and send through `client=at`, then
   `client=dict-chrome-ex`; never retry the same request. Reports say `gtx`
   has answered 429 to many users since about 2026-09 (eeeXun/gtt issue #43);
   we saw one on 2026-12-21. A patch on an unofficial endpoint: the offline
   translator under "Later" is the lasting answer.
3. **A translation score** (the owner, 2026-12-21). Until now the set measures
   only grouping and the recognized English text; whether the Ukrainian is
   right was judged by eye.
   - Reference translations for every expected block of the set (191 today).
     An agent drafts them with the whole page's text in reading order as
     context; the owner reviews and corrects them as a native speaker (about an
     hour).
   - The set reports a translation score next to grouping and text: chrF++ of
     our translation against the reference, per page and in total, plus a list
     of the worst blocks (source, ours, reference).
   - Each run's translations are stored with their provider, so the score
     replays without the network. A live mode re-translates through a chosen
     provider, for the Gemini and offline-translator comparisons.
   - The reference translations stay outside git, next to the page images,
     until the owner decides. Open question for the owner: should the English
     text already in the fixtures leave git too? The repo is public, and the
     text is from other people's scanlations.
   - It comes before DEF-15, so DEF-15's effect on the translation is measured.
4. **DEF-15 and the recognition gaps.** First step done in `041054abc`
   (2026-12-21, agreed with the owner; awaiting the owner's review of the
   before/after shots): the bubble itself is detected by flood fill, painted
   opaque in its own shape, and the text laid out in the largest rectangle
   inside it. Lines in one bubble form a block; lines outside bubbles merge
   pairwise. Measured: whole blocks 113 → 173 of 191; the fill finds 102 of
   112 hand-marked bubble blocks (misses: three pairs of utterances in one
   shape, four leaks through open, see-through or outline-less bubbles); one
   false positive, the white inside a "Z" sound effect on World God p25;
   133–161 ms a page warm. Second step `366329cb0` (2026-12-22, awaiting the
   owner's review too): text laid out to the bubble's shape, side columns
   turned, the false "Z" bubble gone. Still small there: a long word in a
   narrow oval (Kaze p08), which item 6's soft hyphens would help. Under way:
   the second reader of item 5. The 9% miss share is what the model A/B below
   is weighed against.
   - First teach the set to re-run recognition on the local page images on the
     JVM, so every model below is compared by measurement.
   - Always: merge pairs of the original line boxes (union-find), never the
     grown union box (line heights within 1.3×, a shared axis, a vertical gap
     under 0.9 of a line, nothing dark between); rejoin a hyphenated word
     ("DANGER-" + "OUS") when the joined word is in the dictionary; widen a
     line's crop before PaddleOCR reads it (ML Kit's box cut "IN" off
     "INVOLVED").
   - Bubble regions, chosen by the set's score among:
     - a flood fill of the white inside a bubble (own BFS, no OpenCV);
     - `drmzero/ascon-bubble`: YOLOX-tiny, static int8 ONNX, 5,591,095 bytes,
       Apache-2.0, classes bubble / text_bubble / text_free. Labels came from
       the ogkalu model below on about 3,200 pages; about 55 ms per 448 px
       piece on a MediaTek MT6877. Measured only against that teacher, author
       little known: keep our own copy and check its sha256
       (`50801cf1f07cb3bdb72ef5cef946f7107004d1cddf099c3b08902e95f4038d64`);
     - `ogkalu/comic-text-and-bubble-detector`: RT-DETR-v2, Apache-2.0, same
       classes, training data unpublished. `detector-v4-s_int8.onnx` is
       11,120,765 bytes; a larger file if it is more accurate. Speed measured
       only on an emulator, 64–92 ms a page (Yomu ADR-0020).
   - Lines ML Kit never finds ("OUS 3D"): a second detector over the gaps and
     the text_free regions, PP-OCRv6 det (official ONNX, Apache-2.0; tiny
     1,780,590 bytes, small about 9.9 MB and better on artistic text, Hmean
     65.3 against 60.1). It needs DB post-processing: binarize, then unclip.
     **Measured on a PC, 2026-12-22**, long side 1280 px, the model's own
     settings (0.2 / 0.45, tiny 0.4 / unclip 1.4), nothing built in. Of 2,408
     readable lines on 126 new pages, "misses" are lines the app finds today
     (ML Kit plus `MissedInk`) and it does not; "extra" the reverse, about half
     of them speech ("IT!", "SORRY", "UGH!!"), the rest sound effects and signs:

     | Detector | Misses | Extra | Page, PC | Page, ORT 1.20 |
     |---|---|---|---|---|
     | small, 9.9 MB | 5 | 17 | 0.23 s | loads and runs |
     | tiny, 1.8 MB | 5 | 15 | 0.11 s | loads and runs |

     - Alone, instead of ML Kit, small gives 166 of the set's 191 blocks
       (168 at 2048 px, tiny 171) against 181 with ML Kit: it melts rows of
       tight lettering into one box (Kaze p8) and cuts narrow columns into
       words. So it is a candidate to add to ML Kit, not to replace it.
     - It sees "WHAT" on World God p25, which ML Kit does not.
     - As the only helper of ML Kit's raw lines, without `MissedInk` and
       `RowSearch`, small gives 182 of 191, against 181 with the first
       `MissedInk` and 186 with today's rules. It also finds all 14 rows the
       ink search added on the new pages. So it could take over much of the
       slow row search; measure that on the phone before dropping any rule.
     - Phone speed unknown. Give it whole pages: cutting a page into tiles
       doubled lines at the seams.
     - `Kellenok/PP-OCRv6_manga`, the same network tuned on manga (Apache-2.0,
       training data partly web-crawled), measured the same day. Its small
       version is better alone (178 of 191; 1,156 of 1,186 checked fresh lines
       against 1,178 for ML Kit with `MissedInk`) but adds less next to ML Kit
       (12 extra lines) and takes sound effects for words. The reason to look
       at it again: replacing ML Kit, or tuning a detector on our own pages.
       It runs twice as slow on x86 unless `session.set_denormal_as_zero` = 1.
     - **Decided, 2026-12-22 (the owner):** the official small one joins the app
       as ML Kit's helper; being built.
5. **The recognizer, A/B.** PP-OCRv6 small and medium recognition against our
   `paddle_rec_en.onnx` (PP-OCRv5 English mobile), with the output masked to
   Latin. On the paper's English benchmark: ours 86.0, v6 small 86.3, v6
   medium 88.4 (arXiv 2606.13108, Table 11). Take the most accurate on the
   set, the stylised lines above all.
   **Measured on a PC, 2026-12-22** (the set's 23 pages, 191 checked blocks;
   a block counts when every word is right, punctuation and case aside; the
   app's own line crops unless noted; nothing built in, phone speed unknown):

   | Reader | Blocks right |
   |---|---|
   | ours, PP-OCRv5 English | 149 |
   | PP-OCRv6 small / medium | 155 / 151 |
   | OpenOCRv2 CTC int8 / AR int8 (`Yesianrohn/OpenOCRv2-CPU`, Apache-2.0) | 166 / 167 |
   | ours, OpenOCRv2 CTC re-reading only lines with an unknown word or confidence under 0.90 (27% of lines) | 167 |
   | the same, plus the OpenOCRv2 detector for text ML Kit missed or cut | 170 |
   | Poneglyph (PP-OCRv6 medium tuned on French One Piece): line by line / a bubble's lines joined | 126 / 140 |
   | Hayai OCR v2.7, whole block, int8 / fp32 | 124 / 123 |

   - The thresholds were picked on the same 23 pages, so check them on others.
   - CTC int8 is a 23.7 MB ONNX file, runs on the app's ONNX Runtime 1.20.0 and
     takes 3 to 5 times as long per line as ours. AR gains one block and needs
     its decoder loop written by hand, so CTC is the candidate.
   - The detector (15 MB int8, 37 MB fp32; fp32 measured) needs ONNX Runtime
     1.25+ for DeformConv. It found "WHAT", "OUS 3D", "MAIL? IT", "TION!!",
     "IF YOU" and "I'LL". Used alone, without ML Kit's lines, it scored 160.
     On 179 new pages (4,076 lines) it was looked at again, 2026-12-22: about
     ten spoken lines there have no ML Kit line at all ("AH...", "UGH!!",
     "HEY!", "LOOK..."); the rest of what it adds is sound effects and
     Japanese or Korean lettering. It takes 1.6 s a page on a PC, so it is not
     worth its time for now.
   - OpenOCRv2 still drops spaces ("BETHE", "BUTI") and misread "IS" as "I5".
6. **Ukrainian hyphenation with soft hyphens.** Matters more since the owner's
   rule of 2026-12-21: a box never grows past its text area, so a long word
   now shrinks the whole block's text. Insert U+00AD with a Liang
   hyphenator over `hyph-uk.pat.txt` from AOSP
   `external/hyphenation-patterns/TeX/uk`: words over 5 letters, at least 2
   letters on each side. The system's own `hyph-uk` is most likely missing on
   API 26–28. Verify first:
   - the licence: reported MIT in AOSP, while upstream ukrhyph on CTAN is LPPL;
   - whether `StaticLayout` breaks at soft hyphens with hyphenation frequency
     NONE (the two reports disagree).
7. **Gemini translation on the user's own key** (the owner agreed the design
   and the place in the queue, 2026-12-21):
   - The Gemini key that already exists (`pref_gemini_api_key`, used today
     for the recognition retry) also turns on translation. With a key, Auto
     translates through Gemini; without one, through free Google as now. There
     is no separate service choice.
   - The whole page goes in one request, on top of the per-page batch, so
     Gemini sees the context: names, gender, a sentence split across bubbles.
   - It falls back to Google silently when Gemini fails, gives no answer in
     about 5 s, or hits its daily quota.
   - The model is chosen automatically, by the recognition path's logic. No
     counters or limits on screen.
   - Settings: Translation shows only Language, "Better translation: add a
     Gemini key", Display, and "Advanced", which holds services, DeepL, limits
     and recognition. The key dialog has one line ("Free, needs a Google
     account"), an "Open AI Studio" button and a paste field. The key is
     checked at once, with "Works" or what is wrong.
   - Text only at first. Sending the block's image, so Gemini also fixes
     misreads like WOLVED, is a later step: slower, and more quota.
   - Facts as of 2026-12-21, from the aistudio.google.com docs:
     - Free Flash-Lite models, no card needed, Ukraine supported.
     - Daily limits per project; the numbers are only on the live dashboard.
     - On the unpaid tier, Google may use the content to improve its products,
       and human reviewers may read it. The app already says so.
     - The terms allow only paid services for API clients made available to
       users in the EEA, Switzerland or the UK. The app cannot check this; the
       key's owner carries it.
8. **Later, decided by the set's results:**
   - **An offline translator**, compared on quality first: ML Kit Translation
     (~30 MB per language, downloaded on demand, proprietary) against Firefox
     Translations / Bergamot en→uk (33.9 MB, MPL-2.0, needs a native build).
   - **SymSpellKt (MIT)** with the confusions of our own recognizer and
     bigrams, on low-confidence lines only. WOLVED → INVOLVED is edit
     distance 3, past SymSpell's default of 2.
   - **Fine-tuning the recognizer** (PP-OCRv6 small), only if stylised lines
     stay clearly worse than plain ones after the DEF-15 and recognizer items. Data from the app's
     own fixture capture; synthetic lines only in OFL fonts.

Not taken:

- **Hedged or parallel fallback requests.** Public Lingva is dead (our log of
  2026-12-20 and its issue tracker), and anonymous MyMemory allows 5000
  characters a day. There is nothing to hedge with until there is an offline
  translator.
- **Super-resolution before OCR** (realesr-animevideov3). No measured OCR gain
  on Latin comic lettering, and the contrast pass already measured harmful.
- **GPL code and models** (comic-text-detector, manga-image-translator,
  BallonsTranslator, kitsumed yolov8m-seg): their ideas only.
- **Licences we can't ship:** every Ultralytics YOLO model (Ultralytics says
  AGPL-3.0 covers the trained weights too), Magi and NLLB (non-commercial),
  models trained on the full Manga109 (academic only).
- **LLM post-correction of OCR:** published studies show it adds errors.

## Discussed, not built

- **Replacing ML Kit entirely — decided against.** PaddleOCR shipped and is the
  default English reader, but ML Kit stays, for two reasons that are not going
  away cheaply:

  - **It finds the text.** PaddleOCR here is recognition only; the line boxes
    come from ML Kit and have been right on every page examined. Dropping it
    means PP-OCR's DB detection *and* its post-processing — binarisation,
    contour finding, polygon unclipping — the hardest numeric code in the
    feature and the least verifiable without a device. The detection model in
    the repo we use is **83 MB**, against the 21.2 MB of ML Kit models it would
    replace. Three times the size for the privilege. (2026-12-21: no longer so. PP-OCRv6
    det is 1.8–9.9 MB, size now ranks last, and a second detector next to ML Kit
    is queued and measured in the "Translation quality queue", step 4.)
  - **It reads Japanese.** PaddleOCR ships rec models for English, Chinese,
    Korean, Latin, Arabic, Greek, Hindi, Thai, Tamil, Telugu and East Slavic —
    **no Japanese**. A general PP-OCRv5 model covering zh/en/ja exists at 15 MB,
    but that is another unverified bet for a language we already read.

- **Cyrillic recognition — decided against.** PaddleOCR's `eslav` model would
  add something the app cannot do at all today: ML Kit has no Cyrillic model, so
  Russian and Ukrainian scans are unreadable. It is +12 MB down an already
  working code path, so the work is nearly free. It was still declined, on the
  owner's reasoning: readers of those languages overwhelmingly read the
  original, English, or another widely-scanlated language, so the audience is a
  narrow slice of a narrow slice, and everyone else pays the megabytes.

- **manga-ocr — dropped.** Best-in-class for Japanese manga and reads a whole
  multi-line bubble in one pass, but it is **Japanese only**, so it does nothing
  for the stylised Latin lettering that drove this. At ~110M parameters
  (~100 MB+ quantized) it buys a narrow audience a marginal gain over engines
  already present. Do not resurrect without a concrete Japanese-raws use case.

  Worth remembering *why* recognition kept getting the investment: nearly every
  "the translation is bad" report traced back to OCR. A faithful translation of
  garbled text reads as a translation bug. Fix recognition and the translation
  complaints mostly disappear on their own.

- **Gemini doing OCR and translation in one call.** It currently only
  transcribes, so the user's chosen translation provider still applies. Letting
  it translate directly would read for context (onomatopoeia, ALL-CAPS, split
  bubbles) but breaks the uniform "engine returns source text" contract and
  bypasses the translation cache. Worth revisiting once the transcription path
  has been used in anger. Gemini translating recognized *text* is queued
  ("Translation quality queue", the Gemini item); sending it the image stays here.

- **CI signing secrets — done, no longer pending.** `STORE_FILE_BASE64` /
  `STORE_PASSWORD` / `KEY_ALIAS` / `KEY_PASSWORD` were uploaded 2026-08-03 and
  CI signed the v1.0.2 release with them. They come from
  `A:\Projects\.keys\set-github-secrets.ps1` (outside the repo), which reads
  `keystore.properties` and `mangalens.jks`; re-run it only if the key changes.
  The CI key and the local one are the same: a locally built release APK
  installs over the CI-published one without a signature conflict.

## Extension trust after migration

**The trust list can never be migrated.** `SourcePreferences.trustedExtensions`
uses `Preference.appStateKey`, and `PreferenceBackupCreator` strips every
`__APP_STATE_` key from backups — in Mihon, in Tachiyomi, in every fork. No
`.tachibk` from any of them contains it, so there is nothing to import.

What actually removes the prompts is **extension repos**. Extensions are
device-wide packages, so a fresh app sees every extension already installed and
finds none of them in its own empty trust set. `TrustExtension.isTrusted` also
passes anything whose signature matches a repo's `signingKey`, and repos *are*
in backups (`BackupExtensionStore`, proto 106). Restore those and the prompts go
away for everything those repos signed. Sideloaded extensions still need a
manual decision, correctly.

Two fixes shipped for this:

- `ExtensionManager.revalidateUntrustedExtensions()` re-runs the load (and so the
  signature check) for each untrusted extension after a restore brings repos
  back. Without it they stayed untrusted until the process restarted, because
  trust is evaluated once at `initExtensions()`. It grants nothing a fresh
  install would not have granted — anything failing the check stays untrusted.
- Extension repos got their own checkbox on the migrate screen. They used to
  ride on "Source settings", whose label gives no clue that it decides this.

## Known rough edges

- **A block's first "I" is sometimes not read** (2026-12-23), though one the second
  finder has a region for is read now (`RowSearch.mayBeSingle`). On *The Hero ... Retires as
  a Baker* p3 it is an outlined letter on the drawing, which neither finder nor the
  search for missed ink sees; a rule for a lone "I" over a first line only brought in
  a scrap of a cut bubble. On p5 PaddleOCR reads "HAD", and is sure, where OpenOCRv2
  reads "I HAD". **Unblock:** a finder that sees such a letter, or more examples of
  the second kind to weigh the two readers by.
- **Upstream logs every non-extension app install as an error.**
  `E/ExtensionLoader: Extension package is not found (<pkg>)` appears whenever
  any app on the phone is installed or updated: `ExtensionInstallReceiver`
  passes every package to `ExtensionLoader.loadExtensionFromPkgName`, which
  logs ERROR when it is not an extension. The fix is one line in upstream's
  `ExtensionLoader.kt` (skip or lower the log for such packages); not made,
  because the owner (2026-12-20) won't widen the merge surface for log noise,
  nor send Mihon a PR for now. `triage-bug.md` says to filter it out.
  **Unblock:** Mihon fixes it, or the noise starts hiding real errors.

- **Translation quality is provider-bound.** After normalization and block merging,
  remaining awkwardness comes from the backend itself: Google gtx translates short
  context-free lines literally. DeepL is noticeably better and is wired up — it only
  needs a user API key.
- **The boxes live in memory only.** Re-entering a page restores its boxes from
  `PageTranslator`'s overlay cache, but that holds 30 pages in memory: older
  pages, or any page after the app process dies, come back without boxes and the
  user re-selects. The translations themselves persist on disk
  (`TextTranslator`'s DiskLruCache), so re-selecting is instant.
- **Test coverage stops at the device boundary.** `OcrText` and `OcrLayout`
  are covered (53 cases in `app/src/test`). What is not, and cannot be without
  Robolectric or an instrumented run: the coordinate rescaling in
  `translateRegion` (view -> displayed-source -> full-image), region padding and
  `inSampleSize`, and everything in `TranslationOverlayView`. Those touch
  `Rect`, `Bitmap` and `Canvas` directly.
- **`foss` flavor and ML Kit.** Bundled ML Kit needs no Play Services but is still a
  Google library; if the flavor's policy matters, the feature needs flavor-gating.
- **Stale preference keys.** `pref_auto_translate_source_lang` /
  `..._target_lang` are named after the removed auto-translate feature. Kept so
  users keep their language pair; rename only with a migration.
