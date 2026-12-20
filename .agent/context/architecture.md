# Architecture

## Modules (`settings.gradle.kts`)

| Module | Namespace / source root | Contents |
|--------|------------------------|----------|
| `:app` | `app/src/main/java/{eu.kanade, mihon}` | All Android UI: reader, settings, DI modules, downloads, tracking, sources glue |
| `:core:common` | `tachiyomi.core.common`, `eu.kanade.tachiyomi.network` | `NetworkHelper`, OkHttp interceptors, `PreferenceStore`, `ImageUtil`, logging, coroutine helpers |
| `:core:archive` | `mihon.core.archive` | libarchive wrapper (CBZ/ZIP page loading) |
| `:core:viewmodel` | `mihon.core.viewmodel` | ViewModel plumbing |
| `:data` | `tachiyomi.data` + `src/main/sqldelight` | SQLDelight schema/queries, repository implementations |
| `:domain` | `tachiyomi.domain`, `mihon.domain` | Models, interactors, `*Preferences` holders |
| `:presentation-core` | `tachiyomi.presentation.core` | Shared Compose components (`SelectItem`, `SettingsChipRow`, `SliderItem`, `collectAsState` for `Preference`) |
| `:presentation-widget` | — | Glance app widget |
| `:source-api`, `:source-local`, `:core-metadata` | — | Extension API (`Page`, `HttpSource`), local source, ComicInfo |
| `:i18n` | `tachiyomi.i18n.MR` | **All user-facing strings** (`i18n/src/commonMain/moko-resources/base/strings.xml`) |

Two package roots coexist in `:app`: `eu.kanade.*` (legacy Tachiyomi lineage) and
`mihon.*` (newer code). **Fork code goes under `mihon.feature.*`.**

## Dependency injection — Metro

Since Mihon 0.21, [Metro](https://zacsweers.github.io/metro/) (compile-time,
Dagger-like). Classes declare `@Inject` constructors, singletons add
`@SingleIn(AppScope::class)`, and `mihon/app/di/AppGraph.kt` exposes what code
outside the graph needs (`context.appGraph.readerPreferences`). Activities and
workers use member injection (`graph.inject(this)` + `@Inject lateinit var`).

**The fork never edits `AppGraph`.** It contributes its own interfaces with
`@ContributesTo(AppScope::class)`, which Metro merges into the graph at compile
time: `mihon/feature/translate/TranslationGraph.kt` (`context.translationGraph`)
and `mihon/feature/migratefromapp/MigrateFromAppGraph.kt`. A migration joins
the migrator the same way, with `@ContributesIntoSet(AppScope::class)`.

**Injekt still exists, read-only**, for extensions:
`mihon/app/di/injekt/MetroInjektRegistrar.kt` hands out only Application,
Context, Json, ProtoBuf, XML, NetworkHelper and JavaScriptEngine. Anything else
through `Injekt.get<X>()` or `by injectLazy()` **compiles and then crashes at
runtime** — the compiler cannot catch it. Code with no Context at hand reaches
the graph as Mihon's own does: `Injekt.get<Context>().appGraph`.

## Preferences

`Preference<T>` from `PreferenceStore` (`core/common`). A preference is:

1. declared as a field in a `*Preferences` class (e.g. `ReaderPreferences`),
2. read with `.get()` / observed with `.changes()`, or in Compose with
   `.collectAsState()` (from `tachiyomi.presentation.core.util`),
3. surfaced in a settings screen.

Enums use `preferenceStore.getEnum(key, default)`.

## Reader (the part the fork extends)

Since the 2026-12 merge of Mihon `main` the reader is drawn through **Compose**:
`ReaderActivity` calls `setContent`, and its `ReaderViewer()` draws the current
`Viewer`'s `@Composable Content`, padded by the window insets. The paged and
webtoon viewers still host Views inside it (`AndroidView`); the WebGPU viewers
are Compose only. There is no layout XML.

```
android.R.id.content (the window's content frame)
├── Compose: ReaderActivity.setContent
│   ├── Viewer.Content()          PagerViewer | WebtoonViewer   (Views, in an AndroidView)
│   │   └── page holder           PagerPageHolder | WebtoonPageHolder
│   │       └── ReaderPageImageView (FrameLayout)
│   │           ├── SubsamplingScaleImageView (paged) | WebtoonStripImageView (long strip)
│   │           │   or PhotoView/AppCompatImageView (animated)
│   │           └── TranslationOverlayView     ← fork
│   │                                 or WebGpuViewer | WebGpuViewerContinuous (Compose; no holders)
│   └── app bars, dialogs, page indicator, brightness/colour overlay
└── TranslateSelectionView, WordInspectorView  ← fork, added by ReaderTranslationController
```

- `ReaderActivity` holds the current viewer (`viewerFlow`); `ReadingMode.toViewer`
  picks it, and returns the WebGPU viewers when Settings → Advanced → "Use high
  quality renderer" (`basePreferences.highQualityRenderer`) is on.
- `ReaderViewModel` holds `State(manga, viewerChapters, currentPage, dialog,
  menuVisible, …)`.
- A page is a `ReaderPage` with `stream: (() -> InputStream)?` — the page bytes can
  always be re-read from it, which is how the fork gets full-resolution pixels.
- Page bytes are transformed on an IO dispatcher inside each holder (dual-page
  split, rotate-to-fit: `processPagedImage` / `processStripImage` in
  `viewer/PageImageProcessing.kt`) before being handed to the image view.
- The fork maps page coordinates only through `mihon/feature/translate/PageCoordinates.kt`,
  which covers both page views: SSIV's `sourceToViewCoord` / `viewToSourceCoord`,
  and the strip view's position inside the zooming recycler.

Details: `context/features/reader.md`. The translation pipeline that hangs off it:
`context/features/translate.md`.
