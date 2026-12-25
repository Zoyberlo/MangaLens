# INDEX — the map

Find your topic, read the `.agent` doc, then open the source files. Open only
what the task needs.

**Status:** ✅ written · 🚧 planned (file not created yet — go straight to source).

## Read these before changing anything non-trivial

| Doc | Why |
|-----|-----|
| ✅ [`context/decisions.md`](./context/decisions.md) | Deliberate, non-obvious choices. **They look like bugs if you don't know why.** Do not "clean them up". |
| ✅ [`context/deferred-work.md`](./context/deferred-work.md) | Weighed and deliberately not done, plus known rough edges. **Do not re-propose.** |
| ✅ [`context/defects.md`](./context/defects.md) | What is wrong now (DEF-n, with evidence and status), and «In progress»: which agent is changing which files. **Read before your first edit; add your line** (`AGENTS.md` → "Other agents in this checkout"). |
| ✅ [`context/pitfalls.md`](./context/pitfalls.md) | Traps in the work itself: Git Bash path conversion, files locked after a checkout, CRLF, JDK 17 vs 21, two Gradle runs in one folder, upstream's release branch, the read-only Injekt bridge. **Read before scripting an edit or starting Gradle.** |

## Start here

| Topic | `.agent` doc | Source of truth |
|-------|--------------|-----------------|
| What this fork changes vs upstream Mihon | ✅ `context/fork-vs-upstream.md` | `git diff upstream/main...HEAD` |
| Stack, build, SDK/JDK setup, commands | ✅ `context/stack.md` | `gradle/libs.versions.toml`, `gradle/mihon.versions.toml`, `app/build.gradle.kts` |
| Module layout & app architecture | ✅ `context/architecture.md` | `settings.gradle.kts`, `app/src/main/java/mihon/app/di/AppGraph.kt` |
| Code conventions | ✅ `context/conventions.md` | `.editorconfig`, spotless config in `build.gradle.kts` |
| Glossary | ✅ `context/glossary.md` | — |

## Features

| Topic | `.agent` doc | Source of truth |
|-------|--------------|-----------------|
| Translation (OCR → translate → overlay) | ✅ `context/features/translate.md` | `app/src/main/java/mihon/feature/translate/*` |
| Reader internals (viewers, holders, page images) | ✅ `context/features/reader.md` | `app/src/main/java/eu/kanade/tachiyomi/ui/reader/*` |
| Reader settings & preferences | ✅ `context/features/reader-settings.md` | `ui/reader/setting/ReaderPreferences.kt`, `eu/kanade/presentation/reader/settings/*` |
| Sources & extensions (upstream) | 🚧 planned | `app/src/main/java/eu/kanade/tachiyomi/extension/*`, `source-api/` |
| Library, downloads, tracking (upstream) | 🚧 planned | `app/src/main/java/eu/kanade/tachiyomi/data/*` |

## Folder docs (next to the code)

Each fork-only folder under `app/src/main/java/mihon/feature/` has a `CLAUDE.md`:
a file → responsibility table and the folder's local rules. Claude Code loads it
when working there; other agents open it from here.

| Folder | Doc |
|--------|-----|
| Translation: pipeline, reader glue, overlay, panel, preferences | ✅ [`translate/CLAUDE.md`](../app/src/main/java/mihon/feature/translate/CLAUDE.md) |
| Persistent debug log (debug by default, opt-in in release) | ✅ [`devlog/CLAUDE.md`](../app/src/main/java/mihon/feature/devlog/CLAUDE.md) |
| Source errors the user can act on (WebView on a Cloudflare failure) | ✅ [`sourceerror/CLAUDE.md`](../app/src/main/java/mihon/feature/sourceerror/CLAUDE.md) |
| Replacing extensions no repo can update | ✅ [`extensionswap/CLAUDE.md`](../app/src/main/java/mihon/feature/extensionswap/CLAUDE.md) |
| Migrate from another Mihon-family app | ✅ [`migratefromapp/CLAUDE.md`](../app/src/main/java/mihon/feature/migratefromapp/CLAUDE.md) |
| The fork's Navigation 3 routes | ✅ [`navigation/CLAUDE.md`](../app/src/main/java/mihon/feature/navigation/CLAUDE.md) |
| Reader additions outside translation (long-strip flash) | ✅ [`reader/CLAUDE.md`](../app/src/main/java/mihon/feature/reader/CLAUDE.md) |
| Running upstream's migrations for MangaLens versions | ✅ [`upstreamsync/CLAUDE.md`](../app/src/main/java/mihon/feature/upstreamsync/CLAUDE.md) |

## Fork feature index

One line per fork feature: what it does — where. Grep the words of your task
or a file name. The full description is in the feature's doc or folder
`CLAUDE.md` above; add a line here when the fork gains a feature, and nothing
more than a line.

### Translation: selecting and routing

- Translate and manual-translate (keyboard) buttons in the reader bottom bar — `ReaderBottomBar.kt`, `ReaderBarAction.kt`
- Choosing which bottom-bar buttons show — `ReaderBarActionsSetting.kt`, `ReaderBarAction.kt`
- Save a misread page, or text framed on it, from the bottom bar — `saved/` (`SavePageButton.kt`, `PageSaver.kt`, `SavedPages.kt`)
- Rubber-band area selection; a tap or tiny drag cancels — `TranslateSelectionView.kt`, `ReaderTranslationController.kt` (`startSelection`)
- A selection is moved from the content frame into the page view before OCR — `ReaderTranslationController.kt` (`relativeTo`)
- Paged mode translates on the current page — `PagerViewer.kt` (`currentPageHolder`)
- Webtoon mode splits a selection across every strip image it covers — `WebtoonViewer.kt` (`translateRegionAt`)
- Long-press the translate button to translate the whole screen — `ReaderTranslationController.kt` (`translateFullPage`)
- A page holder's translation work (region, block actions, restore) — `PageTranslationBinder.kt`, `PagerPageHolder.kt`, `WebtoonPageHolder.kt`
- View ↔ image coordinates for paged and long-strip pages — `PageCoordinates.kt`, `ReaderPageImageView.kt` (`viewToSourceRect`, `sourceWidth`)
- A selection rescaled to the original file's pixels (downsampled strips) — `PageTranslator.kt` (`translateRegion`)
- WebGPU reader (high-quality renderer): a selection cut by page, results in the panel only — `webgpu/WebGpuPanelTranslation.kt`, `ReaderTranslationController.kt`
- WebGPU reader: pages on the GPU surface, read from the live viewer — `webgpu/WebGpuLayout.kt`; the pure mapping — `webgpu/WebGpuGeometry.kt`

### Translation: recognizing text

- Region padded, decoded at full resolution, tall regions split into overlapping bands — `PageTranslator.kt` (`translateRegion`), `OcrLayout.kt` (`splitIntoBands`, `dedupeOverlapping`)
- Which decoder supplies the pixels: `BitmapRegionDecoder` (classic) or the WebGPU reader's own — `PageImage.kt`
- Speech bubbles found by flood fill on the region read; lines grouped by bubble, else line to line, in reading order, then filtered and capped — `BubbleDetector.kt`, `BubbleSearch.kt`, `BubbleParts.kt` (`detect`), `OcrLayout.kt` (`layOut`, `cluster`, `canJoin`); spec `specs/speech-bubbles.md`
- On-device OCR with ML Kit; a wrong-script reading retried with another model — `PageTextRecognizer.kt`, `OcrText.kt` (`fallbackLanguageFor`)
- PaddleOCR English recognition, the default engine, and its self-test — `PaddleTextRecognizer.kt`, `PaddleReader.kt`, `PaddleSelfTest.kt`
- How an English line is found and read: ML Kit and a second finder, straightened, two models and ML Kit, a vote word by word, ink the boxes miss — `PaddleTextDetector.kt`, `RegionReader.kt`, `TextRegions.kt`, `LineReader.kt`, `WordVote.kt`, `MissedInk.kt`, `RowSearch.kt`, `LineScores.kt`, `Pixels.kt`, `OpenOcrReader.kt`
- The models on the phone's graphics chip, the processor where it can't — `ChipModels.kt`, `ChipLines.kt`, `ChipVerdicts.kt`; their files are made by `tools/chip-models/convert.py`
- Cloud OCR on the user's own keys (Google Vision, Azure, Gemini) — `CloudTextRecognizer.kt`
- Which engine reads, per-language overrides, fallback to on-device — `PageTranslator.kt` (`primaryEngineFor`), `TranslationModels.kt` (`OcrEngine`, `ocrOverrideFor`)
- Re-read one block with the cloud engine (↻) — `PageTranslator.kt` (`retryBlockWithCloud`), `PageTranslationBinder.kt`
- Misread digits and letters repaired against a dictionary — `OcrText.kt` (`repairDigitConfusions`, `repairLetterConfusions`), `EnglishLexicon.kt`, `WordFilter.kt`
- OCR model loaded and providers probed when the reader opens — `PageTranslator.kt` (`warmUp`), `ReaderTranslationController.kt` (`start`)

### Translation: translating

- All-caps lettering turned to sentence case before translating, names with their capitals, words broken at a line's end — `OcrText.kt` (`normalizeForTranslation`), `EnglishText.kt`
- Providers: the Auto chain (Google → Lingva → MyMemory), DeepL, dead-instance backoff — `TextTranslator.kt`
- Google's HTTP 429: a refusing `client=` rests 10 min, the request goes to the next client — `GoogleClients.kt`, `TextTranslator.kt` (`googleGet`)
- Translations cached in memory and on disk — `TextTranslator.kt`
- A page as a whole through Gemini on the user's key, beside Google — `GeminiTranslator.kt`, `GeminiPage.kt`, `GeminiModels.kt`, `SeriesMemory.kt`, `ReadingOrder.kt`, `AskBeside.kt`, `GeminiKeyDialog.kt`
- Answers get the capital, the marks and the cries they lack; sounds alone from a list — `AnswerText.kt`, `EnglishLexicon.kt` (`soundsIn`), `assets/sounds_uk.txt`
- Monthly limits and warnings for paid services — `TranslationQuota.kt`, `ReaderTranslationController.kt` (`quotaMessage`)

### Translation: showing results

- No box on a plain ground: the letters painted out, the text on the page — `PlainGround.kt`, `BlockGrounds.kt`, `BlockWriter.kt`
- What is drawn in a bubble stays when it is painted — `Drawings.kt`, `BlockWriter.kt`
- Sounds and cries drawn over the art left as they are, those in bubbles translated — `SoundWords.kt`, `SoundFrame.kt`, `OcrLayout.kt` (`layOut`), `RowSearch.kt`
- Translations in a comic font, bold for shouting and italic for thoughts, or in the phone's own — `LetterStyles.kt`, `ComicLetters.kt`, `TranslationFonts.kt`, `TranslationPreferences.kt` (`translationFont`)
- Overlay boxes stay pinned while zooming — `PageCoordinates.kt`, `TranslationOverlayView.kt`
- Selected box's buttons: ✕ remove, + translate in place, pencil edit, ↻ cloud re-read — `TranslationOverlayView.kt`, `PageTranslationBinder.kt`
- Taps outside the boxes reach the page — `TranslationOverlayView.kt` (`onTouchEvent`)
- Boxes restored when returning to a page — `PageTranslator.kt` (`cachedOverlay`, `storeOverlay`), `PageTranslationBinder.kt` (`restoreCached`)
- The result in the bottom panel instead of boxes — `TranslationModels.kt` (`TranslateResultDisplay`), `PageTranslationBinder.kt`
- One INFO line and the same toasts for every selection, classic or WebGPU — `RegionResultText.kt`
- Bottom panel: variants for a picked word, the text editor — `WordInspectorView.kt`, `ReaderTranslationController.kt`
- Panel hides on page change and after webtoon scrolling — `ReaderTranslationController.kt` (`hidePanel`, `onReaderScrolled`)
- Dictation into the editor — `ReaderDictation.kt`

### Translation: settings

- Every translation preference — `TranslationPreferences.kt`
- Settings → Translation — `SettingsTranslationScreen.kt`
- Hint that the WebGPU reader shows the panel only (remove with its overlay) — `SettingsTranslationScreen.kt`, `TranslationSettingsPage.kt`
- Settings → Translation → Text recognition, and a service's verbatim reply — `SettingsRecognitionScreen.kt`, `EngineReportDialog.kt`
- The **?** guide to getting an API key — `ApiKeyGuideDialog.kt`, `Preference.kt` (`onHelpClick`)
- The reader dialog's Translation tab — `TranslationSettingsPage.kt`, `ReaderSettingsDialog.kt`
- First-run step for the language pair — `TranslationStep.kt`, `OnboardingScreen.kt`
- The feature's singletons for code outside the DI graph — `TranslationGraph.kt`

### Translation: dev builds

- Save each area translation as a regression fixture (lines, blocks, drops; image kept out of git) — `debug/TranslationTrace.kt`, `debug/FixtureWriter.kt`, `PageTranslationBinder.kt`
- Recognition debug view: lines, blocks in colour, reading order, drop reasons — `debug/TraceOverlayPainter.kt`, `TranslationOverlayView.kt`
- The regression set's JVM replay and score — `TranslationFixtureTest.kt`, `FixtureReplay.kt`, `app/src/test/resources/translation-fixtures/`

### Reader call-outs

- Webtoon mode chosen automatically: two tall pages among 1–5 and no wide one — `WebtoonDetection.kt`, `ReaderViewModel.kt` (`maybeAutoDetectWebtoon`)
- Smaller page-turn tap zones, sized per axis — `ViewerNavigation.kt`, `ReaderPreferences.kt` (`navigationTapZoneWidth`, `navigationTapZoneHeight`), `SettingsReaderScreen.kt`
- No e-ink flash at long-strip seams unless turned on — `LongStripFlash.kt`, `ReaderActivity.kt`

### Rebrand and licence

- App name — `i18n/src/commonMain/moko-resources/base/strings.xml` (`app_name`)
- Application id, version name and code — `app/build.gradle.kts`
- Launcher icon and logo — `res/drawable/ic_launcher_*.xml`, `ic_mangalens.xml`, `LogoHeader.kt`
- About: fork notice and links instead of Mihon's socials — `AboutScreen.kt`
- Support us: credit to Mihon, donations go to Mihon — `SupportUsScreen.kt`
- Warning before a help link opens Mihon's docs — `UpstreamDocsNotice.kt`, `ViewExtensions.kt`
- Crash log share addressed to the developer — `CrashLogUtil.kt`
- The fork's modifications stated (Apache 2.0 §4(b)) — `NOTICE`

### Updates and What's new

- Update check in About and in More — `AppUpdateCheck.kt`, `AboutScreen.kt`, `MoreTab.kt`
- Updates come from this fork's GitHub releases — `AppUpdateChecker.kt` (`GITHUB_REPO`)
- The release APK picked by the phone's ABI — `ReleaseServiceImpl.kt` (`downloadLinkFor`), `ReleaseAssetSelectionTest.kt`
- Bundled What's new — `WhatsNewScreen.kt`, `app/src/main/assets/CHANGELOG.md`
- Signed release APKs built on a tag — `.github/workflows/release-fork.yml`

### Migration, extensions, source errors, dev log, navigation

- Find another Mihon-family app's backups — `MigrateFromAppScreen.kt`, `AndroidManifest.xml` (`<queries>`)
- Restore only the new entries from a backup — `MigrateRestoreScreen.kt`
- More → Migrate from another app — `MoreScreen.kt`, `MoreTab.kt`
- Replace extensions no repo can update — `ExtensionReplacement.kt`, `ExtensionReplacer.kt`, `ExtensionReplacementBanner.kt`, `ExtensionsScreen.kt`
- "Open in WebView" on the manga screen's Cloudflare failure snackbar — `CloudflareFailure.kt`, `SourceErrorSnackbar.kt`, `MangaViewModel.kt`, `MangaScreen.kt`
- The persistent debug log, a "keep a debug log" switch (on in debug, off in release) with share and clear — `PersistentLog.kt`, `DevLogPreferences.kt`, `DevLogSettings.kt`, `App.kt`, `SettingsAdvancedScreen.kt`
- The fork screens' Navigation 3 routes — `ForkNavigation.kt`, `AppNavGraph.kt` (`forkEntries`)
- Mihon 0.21's migrations run for MangaLens upgrades — `Mihon021Migration.kt`

## Processes (how-to playbooks)

| Task | `.agent` doc |
|------|--------------|
| Verify a change before handoff: the gate, the device checklist | ✅ `processes/verify.md` |
| Build the app and install it on a device | ✅ `processes/build-and-install.md` |
| Add a translation provider | ✅ `processes/add-translation-provider.md` |
| Add a reader preference + its UI | ✅ `processes/add-reader-setting.md` |
| Sync the fork with upstream Mihon | ✅ `processes/sync-with-upstream.md` |
| Triage / reproduce a bug | ✅ `processes/triage-bug.md` |

The upstream sync is also a Claude Code skill, `.claude/skills/sync-upstream/`
(step order plus `remerge.sh` and `resolve.py`).

## Templates (scaffolds to copy)

| Scaffold | `.agent` path |
|----------|---------------|
| Feature spec document | ✅ `templates/spec.md` |
| PR description | ✅ `templates/pr-description.md` |

## Specs

| Spec | Status |
|------|--------|
| `specs/translation-regression-set.md` — translation fixtures captured in dev builds, a JVM score on real pages, and a debug view of lines, clusters and drops (the quality queue's regression set item, prepares DEF-15); a chrF++ translation score against references kept outside git (its translation score item) | Built (23 pages) |
| `specs/webgpu-translation.md` — translation in the WebGPU reader: Part 1 panel-only (all modes), Part 2 overlay (deferred until WebGPU is in a Mihon release) | Part 1 built, device check pending |
| `specs/speech-bubbles.md` — DEF-15's first step: speech bubbles found by flood fill, lines grouped by bubble (box-to-box union-find outside them), the bubble painted with the text laid out to its shape | Built, awaiting owner review |
| `specs/save-misread-pages.md` — the reader button that keeps a misread page and what the recognizer saw, towards 1,000 lines for fine-tuning it | Built, awaiting owner review |

New work goes in `specs/<feature-name>.md` (structure: `specs/README.md`,
scaffold: `templates/spec.md`). Add a row here when you start one, flip it when
it ships, and move the file to `specs/_archive/`.

---

When you create a planned (🚧) doc, flip its marker to ✅ in this file.
