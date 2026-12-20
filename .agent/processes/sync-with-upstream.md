# Process: Sync the fork with upstream Mihon

Read `context/fork-vs-upstream.md` first — it lists exactly which files can
conflict.

## 1. Fetch

```bash
git fetch upstream
git log --oneline HEAD..upstream/main | head -50
```

If `upstream` is missing:
`git remote add upstream https://github.com/mihonapp/mihon.git`.

## 2. Choose merge or rebase

**Merge** (`git merge upstream/main`) is the default: the fork branch is published,
and a merge keeps the shared history honest.

**Rebase** only for a branch nobody has pulled. It replays every fork commit, so a
conflict in a hot file (e.g. `ReaderActivity.kt`) can resurface once per commit.

### Where upstream's releases live

Mihon tagged 0.20.x on `main`, but 0.21.x on a release branch (`upstream/0.21.0`,
cut from `main` with fixes cherry-picked onto it). A cherry-pick is a different
commit with the same change, so after merging a tag from a release branch,
merging `main` conflicts in dozens of files the fork never touched. Since
2026-12 the fork follows `main` (merged at `e43293701`). Check before each sync:
`git merge-base --is-ancestor <tag> upstream/main` tells whether a release
sits on `main`.

When the histories have drifted like that, do not resolve file by file. Let the
last merged upstream point be the base:

- a file the fork never changed since that point
  (`git diff --name-only <last-tag> HEAD` does not list it) becomes exactly
  `upstream/main`'s version;
- a file the fork changed is re-merged with `git merge-file` using
  `<last-tag>:file` as the base, `HEAD:file` as ours and `upstream/main:file`
  as theirs, so only the fork's own lines can conflict.

In Git Bash, set `MSYS_NO_PATHCONV=1` for any command with a `rev:path`
argument: path conversion turns `upstream/main:.github/...` into a Windows path
list, and the object then looks missing.

## 3. Resolve conflicts

Expect them only in the files listed in `context/fork-vs-upstream.md`. For each:

- **Keep upstream's structure, re-apply the fork's call-out.** Our edits are small
  additions (a method call, a parameter, one `when` branch) — port them onto the new
  upstream code rather than restoring our version of the whole block.
- Nothing under `mihon/feature/translate/` should ever conflict. If it does,
  someone edited fork-only code on both sides — check the history before resolving.
- Watch for renamed or resized upstream APIs the fork depends on:
  `ReaderPageImageView.pageView`, `SubsamplingScaleImageView` coordinate methods,
  `ReaderBottomBar`'s parameter list, `ReaderSettingsDialog`'s tab indices,
  `PagerViewer`'s page tracker (`tracker.currentPage`), `WebtoonRecyclerView`'s zoom matrix.

## 3a. What the 0.21 merge taught

- **Dependency injection moved to Metro.** Port fork classes with `@Inject` /
  `@SingleIn(AppScope::class)` and expose them through a fork
  `@ContributesTo(AppScope::class)` interface — never by editing `AppGraph`.
  Then scan for `Injekt.get<X>()` / `injectLazy()` of anything the read-only
  bridge does not hand out: those compile and crash at runtime
  (`context/architecture.md`).
- **Icons come from `:icons:*`**, generated from SVGs; Material icons are gone.
  A missing icon is a new SVG (Material Symbols Rounded, Apache 2.0) in
  `icons/material-symbols/src/main/valkyrieResources/rounded/`.
- **Upstream migrations are numbered by upstream version codes**, and the
  migrator runs those between the previous and current code. MangaLens codes
  start at 100, so an upstream migration numbered below that never runs for our
  users. For every upstream migration the merge brings in, decide whether our
  users need it and, if so, run it from a fork migration numbered with the
  release that ships the merge — `mihon/feature/upstreamsync/Mihon021Migration.kt`
  is the pattern. Database schema migrations (`data/.../migrations/*.sqm`) go by
  schema version and are not affected.
- **JDK** requirements follow upstream's `.github/.java-version`.

## 3b. What the 2026-12 merge of `main` taught

- **Voyager is gone; screens are Navigation 3 routes.** Upstream routes live in
  `core/navigation/.../AppRoutes.kt` and their entries in
  `app/.../mihon/core/navigation/AppNavGraph.kt`. Fork routes and entries go in
  `mihon/feature/navigation/ForkNavigation.kt`; `appEntries()` calls
  `forkEntries()` once. A settings screen is a `SearchableSettings`, which is
  itself a `NavKey`, so it needs an `entry<…>` there too. `LocalNavigator.current`
  comes from `mihon.core.navigation`.
- **Injekt only serves the extension API now.** `MetroInjektRegistrar` hands out
  `Application`/`Context`, `Json`, `ProtoBuf`, `XML`, `NetworkHelper` and
  `JavaScriptEngine`; anything else throws at runtime. Fork code still calls
  `Injekt.get<Context>()` in a few places, which works, but new code takes the
  context from `LocalContext.current` or a constructor.
- **`main` carries the WebGPU reader** (`ui/reader/viewer/webgpu/`), opt-in under
  Settings → Advanced. The 0.21.x releases had it removed; `main` never did.
- **Upstream ships its own `AGENTS.md` and `CLAUDE.md`.** Keep ours.

## 4. Re-check the version catalog

Upstream churns `gradle/libs.versions.toml` constantly (Renovate). Keep both sides:
their version bumps **and** our `mlkit-text` entries plus the `mlkit-text` bundle.

## 5. Verify

```bash
./gradlew spotlessApply :app:assembleDebug
```

A green build is not enough — the reader is where the fork lives:

- translate button appears in both paged and webtoon modes;
- selection overlay draws and dismisses;
- boxes stay pinned while zooming;
- Translation tab is still the 4th tab and shows the right controls;
- webtoon auto-detection still switches a long-strip series.

## 6. Record it

If upstream moved code such that the fork had to touch a **new** file, add a row to
`context/fork-vs-upstream.md`. If an upstream change invalidated something in
`context/features/reader.md`, fix it in the same commit.
