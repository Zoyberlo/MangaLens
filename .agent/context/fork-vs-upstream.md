# Fork vs upstream Mihon

This repo is a fork of [mihonapp/mihon](https://github.com/mihonapp/mihon). Almost
everything is upstream code; the fork adds an on-device **translation** feature and
a small rebrand. Read this before editing anything — it tells you which files are
"ours" and which are shared with upstream.

## Remotes & branch

| Remote | Points at |
|--------|-----------|
| `origin` | the fork (`Zoyberlo/MangaLens`) |
| `upstream` | `mihonapp/mihon` |

Work happens on `feature/auto-translate`. The base commit the fork branched from is
the parent of the first fork commit; `git log upstream/main..HEAD` lists everything
we added.

## Licensing

Upstream is Apache 2.0, so this fork and everything derived from it stays Apache
2.0 — `LICENSE` is upstream's and must not be replaced. Apache 2.0 §4(b) requires
distributed modifications to be stated: that is what `NOTICE` and the fork banner
at the top of `README.md` are for. **Keep `NOTICE` current when the fork gains or
drops a feature.** The license grants no trademark rights: the Mihon name and
logo belong to the Mihon project.

## Rebrand

| What | Value | Where |
|------|-------|-------|
| App name | `MangaLens` (ex `Mihon TL`) | `i18n/.../base/strings.xml` → `app_name` |
| Application id | `app.mangalens` (ex `app.mihon.tl`) | `app/build.gradle.kts` → `defaultConfig.applicationId` |
| Launcher icon | own page-and-bubble mark, no Mihon branding | `app/src/main/res/drawable/ic_launcher_*.xml`, `values/colors.xml` |

The changed `applicationId` is what lets the fork be installed **alongside** the
official Mihon. Debug builds add `.dev` on top of it (upstream behavior). Package
names (`eu.kanade.tachiyomi`) and the namespace were deliberately **not** renamed —
that would cause a merge conflict in every file for no user-visible gain.

The id changed once already (`app.mihon.tl` → `app.mangalens`, 2026-08), so older
builds live on devices as a separate app; both ids stay listed in the
migrate-from-app screen and its manifest `<queries>` so their backups are still
found. Changing it again would orphan installs the same way — avoid.

## Fork-only code (safe to edit freely)

`app/src/main/java/mihon/feature/translate/` — the whole feature, including
`webgpu/` (translation in Mihon's WebGPU reader, which it only reads: no
upstream edit); its files are listed in that folder's `CLAUDE.md`. See
`context/features/translate.md`.

Plus fork-only files outside that package. Under
`app/src/main/java/eu/kanade/presentation/` (the fork's screens that sit beside
upstream's):

- `reader/settings/TranslationSettingsPage.kt` — the reader dialog's
  Translation tab
- `reader/settings/ReaderBarActionsSetting.kt` — which bottom-bar buttons show
- `more/settings/screen/SettingsTranslationScreen.kt`,
  `SettingsRecognitionScreen.kt`, `ApiKeyGuideDialog.kt`, `GeminiKeyDialog.kt`,
  `EngineReportDialog.kt` — Settings → Translation and → Text recognition
- `more/onboarding/TranslationStep.kt` — the first-run language-pair step
- `more/AppUpdateCheck.kt` — the update check shared by About and More
- `more/settings/screen/about/WhatsNewScreen.kt` — the bundled changelog
- `components/UpstreamDocsNotice.kt` — the warning before a link to Mihon's docs

`git diff --diff-filter=A --name-only upstream/main HEAD -- app/src/main/java/eu`
lists them; keep this list in step with it. Elsewhere:

- `i18n/src/commonMain/moko-resources/base/strings_mangalens.xml` — every string
  the fork adds, kept out of upstream's `strings.xml` so appends never conflict
- `app/src/main/java/mihon/feature/devlog/` — the persistent debug log (on by
  default in debug, opt-in in release) and its Settings → Advanced entries
- `app/src/main/java/mihon/feature/reader/WebtoonDetection.kt` — whether a
  series' first pages make it a webtoon (the rule behind `maybeAutoDetectWebtoon`)
- `app/src/main/java/mihon/feature/reader/LongStripFlash.kt` — the e-ink page
  flash is skipped in long strips (the classic webtoon reader and the WebGPU
  one's continuous modes) unless the user opts in: there a "page change"
  happens wherever two images meet, and scrolling over a seam flashed the whole
  screen black again and again
- `app/src/main/java/mihon/feature/sourceerror/` — the manga screen's "Open in
  WebView" action when a refresh fails on a Cloudflare check the app could not
  pass
- `app/src/main/java/mihon/feature/extensionswap/` — finds installed extensions
  no configured repo can update (installed from a repo the user no longer has)
  and replaces them from one that can: uninstall, then install, after checking
  the library's source ids survive the swap
- `app/src/main/java/mihon/feature/upstreamsync/` — fork migrations that run
  upstream's version-numbered migrations for MangaLens version codes
- `app/src/main/java/mihon/feature/navigation/ForkNavigation.kt` — the fork's
  Navigation 3 routes (`WhatsNewRoute`, `MigrateFromAppRoute`,
  `MigrateRestoreRoute`) and `forkEntries()`, which also registers the
  translation and recognition settings screens
- `app/src/main/java/mihon/feature/migratefromapp/` — the migrate-from-app
  screens (find another Mihon-family app's backups, preview, restore only new
  entries)
- `.github/workflows/build-fork.yml` — CI building signed release APKs (upstream's
  own workflows are untouched). It and `release-fork.yml` pin each action to a
  commit SHA with the version in a comment, as upstream's workflows do; after
  an upstream sync, bring them to at least upstream's pins (`build.yml`,
  `release.yml`), so GitHub's runtime deprecations hit both at once

## Releases and the in-app updater

Tagging `v<version>` runs `.github/workflows/release-fork.yml`, which builds
signed APKs with `-Penable-updater -Psplit-abis`, renames them to
`mangalens-<tag>-<abi>.apk` plus `mangalens-<tag>-universal.apk`, checks all
three exist, and publishes a GitHub release. `ReleaseServiceImpl.downloadLinkFor`
matches an asset by `-<abi>` and falls back to the one naming no ABI, which is
why the universal build must keep a name the ABI list does not match —
`ReleaseAssetSelectionTest` in `:data` is what holds that contract.
`versionName`/`versionCode` in `app/build.gradle.kts` are the fork's own —
`GetApplicationRelease` compares the running `versionName` against the release
tag, so the two must move together. Upstream's `release.yml` is untouched; it is
gated on `github.repository == 'mihonapp/mihon'` and never fires here.

## Signing

`keystore.properties` (gitignored) points at the owner's keystore
`A:\Projects\.keys\mihon-tl.jks`; with it present Gradle signs release builds via
the same mechanism upstream uses for its GitHub releases. CI gets the keystore from
repo secrets (`STORE_FILE_BASE64` etc., uploaded by
`A:\Projects\.keys\set-github-secrets.ps1`). Losing the keystore means existing
installs cannot be updated — never commit it, never regenerate it casually.

## Upstream files the fork touches (merge-conflict surface)

Keep these edits **small and localized** — every line here is a line that can
conflict when syncing with upstream.

| File | Fork change |
|------|-------------|
| `app/build.gradle.kts` | `applicationId`, fork `versionName`/`versionCode`, ABI filters and splits, the fork's ProGuard file; ML Kit, ONNX Runtime, LiteRT and `disklrucache` dependencies; at the end the folder of licences that belong to no dependency (`app/licences/`, the comic font's) |
| `app/proguard-rules.pro` | ML Kit keep rules (R8 strips its reflectively-loaded components in release builds) |
| `app/src/main/AndroidManifest.xml` | `<queries>` for Mihon-family packages (migrate-from-app detection) |
| `presentation/more/MoreScreen.kt`, `ui/more/MoreTab.kt` | Migrate from another app row |
| `ui/reader/viewer/ViewerNavigation.kt` | per-axis tap-zone scaling (`navigationTapZoneWidth` 65%, `navigationTapZoneHeight` 50%) |
| `data/updater/AppUpdateChecker.kt` | `GITHUB_REPO` points at this fork; upstream builds are signed with another key and cannot install over ours |
| `res/drawable/ic_mangalens.xml`, `ic_mangalens_splash.xml`, `ic_launcher_*` | our mark and launcher artwork; they replace upstream's `ic_mihon.xml` / `ic_mihon_splash.xml`, which the fork deleted, so every reference reads `ic_mangalens` (see the "Rebrand in passing" row) |
| `presentation/more/onboarding/OnboardingScreen.kt` | adds `TranslationStep` (fork-only file) to first-run setup |
| `res/values/colors.xml`, `res/drawable/ic_launcher_*.xml` | the debug-flavor icon palette applied to all build types |
| `gradle/libs.versions.toml` | `mlkit-text` version, 4 libraries, `mlkit-text` bundle; `onnxruntime`; `litert`, 2 libraries; `disklrucache` (the translation disk cache — upstream dropped it in favour of `TtlDiskCache`, which is bounded by age, not size, and would orphan the cache users already have) |
| `i18n/.../moko-resources/base/strings.xml` | `app_name` + translation strings |
| `ui/reader/setting/ReaderPreferences.kt` | the two tap-zone preferences (`navigationTapZoneWidth`, `navigationTapZoneHeight`); the translation preferences moved out to `mihon/feature/translate/TranslationPreferences.kt` |
| `ui/reader/ReaderActivity.kt` | `translation.start()`, selection overlay, translate and save button wiring; `PageChanged` flash gated by `shouldFlashOnPageChange` |
| `ui/reader/ReaderViewModel.kt` | webtoon auto-detection: `init` passes the manga through `switchedBySource`; `maybeAutoDetectWebtoon` waits for pages 1–5 and measures them; `WebtoonDetection` decides, `announceWebtoonSwitch` toasts |
| `ui/reader/viewer/ReaderPageImageView.kt` | hosts the overlay; `viewToSourceRect`, `sourceWidth`, `isCropped`, `setTranslation` (mapping itself lives in `PageCoordinates`; in paged mode the overlay gets the image view for drags, and touches are not split), `isTapOnTranslation` |
| `ui/reader/viewer/pager/PagerPageHolder.kt` | `translation`, its `PageTranslationBinder`; `isSplit`, set where the image is split |
| `ui/reader/viewer/pager/PagerViewer.kt` | `currentPageHolder()`; the tap listener returns when a block took the tap |
| `ui/reader/viewer/webtoon/WebtoonPageHolder.kt` | `translation`, its `PageTranslationBinder` |
| `ui/reader/viewer/webtoon/WebtoonViewer.kt` | `translateRegionAt` (routes a selection, or a frame to save, to the holders under it) |
| `presentation/reader/appbars/ReaderAppBars.kt`, `ReaderBottomBar.kt` | translate, manual-translate and save buttons; which ones show |
| `presentation/reader/settings/ReaderSettingsDialog.kt` | 4th tab |
| `presentation/more/settings/screen/SettingsReaderScreen.kt` | tap-zone sliders; `longStripFlashPreference` in the E-Ink group |
| `presentation/browse/ExtensionsScreen.kt` | one line: `extensionReplacementItem()` before the list sections |
| `ui/manga/MangaViewModel.kt` | `sourceErrorSnackbar` property; the failed-refresh snackbar in `fetchAllFromSource` goes through `sourceErrorSnackbar.show` (WebView action on a Cloudflare failure) |
| `ui/manga/MangaScreen.kt` | one line: `sourceErrorSnackbar.OpenWebViewOnRequest { openMangaInWebView(…) }` before the screen |
| `presentation/reader/settings/GeneralSettingsPage.kt` | `LongStripFlashCheckbox()` under the flash options; `ReaderBarActionsSetting()` at the end |
| `App.kt` | one line after the logcat install: `PersistentLog.start(this, minLogPriority)`, in every build (the log decides from its own switch) |
| `icons/material-symbols/src/main/valkyrieResources/rounded/` | added SVGs: translate, keyboard, move_down, update, coffee, restore, archive (new files only; Valkyrie generates `MaterialSymbols.Rounded.*`) |
| `ui/main/MainActivity.kt` | upstream's donation campaign sheet removed (call and function) — it asks for money on Mihon's behalf inside an app that collects none |
| `presentation/more/settings/screen/SettingsAdvancedScreen.kt` | one spread line `*devLogPreferences()` after "Dump crash logs" (the keep-a-log switch, share, clear) |
| `mihon/core/navigation/AppNavGraph.kt` | one line: `forkEntries()` at the end of `appEntries()` |
| `presentation/more/settings/screen/SettingsMainScreen.kt`, `SettingsSearchScreen.kt` | the Translation entry; translation and recognition screens in settings search |
| `presentation/more/settings/screen/about/AboutScreen.kt` | update check through `AppUpdateCheck`, bundled What's new (`WhatsNewRoute`), fork notice and links instead of Mihon's socials and privacy policy |
| `mihon/feature/support/SupportUsScreen.kt` | fork version: repo and issues, credit to Mihon, donations point at Mihon |
| `presentation/more/LogoHeader.kt` | full-colour artwork instead of the silhouette |
| `presentation/more/settings/Preference.kt`, `PreferenceItem.kt`, `widget/EditTextPreferenceWidget.kt` | `onHelpClick`: a help button on edit-text rows (where to get an API key) |
| `util/CrashLogUtil.kt`, `util/system/IntentExtensions.kt` | the crash log share is pre-addressed to the developer (`recipient`, `subject`) |
| `util/view/ViewExtensions.kt` | `UpstreamDocsNotice` wraps every activity's content |
| Rebrand in passing: tracker `*Interceptor.kt`, `KomgaApi.kt`, `MangaBakaApi.kt` (User-Agent); `BackupNotifier.kt`, `LibraryUpdateNotifier.kt`, `ExtensionInstallService.kt` (`ic_mangalens`); `BackupRestorer.kt`, `LibraryUpdateWorker.kt`, `SettingsDataScreen.kt` (`mangalens_*` file names); `values/themes.xml` (splash icon) | one string or resource name each |
| `core/common/.../Constants.kt` | `URL_DISCORD` removed (the fork has no Discord); comment on why the donation URLs stay Mihon's |
| `data/release/ReleaseServiceImpl.kt` | `downloadLinkFor`: picks the fork's release asset by ABI |
| `.gitattributes` | model weights (`*.onnx`, `*.tflite`, `*.ort`) marked binary |
| `.github/workflows/update_website.yml` | gated to `mihonapp/mihon`; it failed on every fork release |

**Rule:** prefer adding a method to a fork-only class over adding logic to an
upstream file. When an upstream file must change, keep it to a call-out (one
method call, one parameter) and put the body in `mihon/feature/translate/`.

Adding a row to this table is part of the change that touches a new upstream file.

## Syncing

See `processes/sync-with-upstream.md`.
