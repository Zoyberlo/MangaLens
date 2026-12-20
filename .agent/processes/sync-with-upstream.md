# Process: Sync the fork with upstream Mihon

Read `context/fork-vs-upstream.md` first — it lists exactly which files can
conflict. The step order and its scripts are also a Claude Code skill,
`.claude/skills/sync-upstream/`.

**Policy: the fork merges Mihon releases only.** Unreleased `main` was merged
once, at `e43293701` (2026-12), to get onto `main`'s lineage; do not merge `main`
again unless the user asks for it.

## 1. Fetch

```bash
git fetch upstream --tags
gh release list --repo mihonapp/mihon --limit 10
git log -1 --merges --grep='^Merge Mihon' --format='%h %s'   # last merged upstream point
```

If `upstream` is missing:
`git remote add upstream https://github.com/mihonapp/mihon.git`.

## 2. Choose merge or rebase

**Merge** (`git merge <tag>`) is the default: the fork branch is published, and a
merge keeps the shared history honest.

**Rebase** only for a branch nobody has pulled. It replays every fork commit, so a
conflict in a hot file (e.g. `ReaderActivity.kt`) can resurface once per commit.

### Where upstream's releases live

Mihon tagged 0.20.x on `main`, but 0.21.x on a release branch (`upstream/0.21.0`,
cut from `main` with fixes cherry-picked onto it). A cherry-pick is a different
commit with the same change. So once a release-branch tag is merged, the next
merge from a different line (`main`, or a later release branch) conflicts in
dozens of files the fork never touched: git's merge base sits before the
cherry-picks. Check before each sync:

- `git merge-base --is-ancestor <tag> upstream/main` tells whether a release
  sits on `main`;
- `git merge-base --is-ancestor <last-point> <tag>` tells whether the target
  descends from what the fork last merged.

**Do not resolve such a merge file by file.** Make the last merged upstream
point the base. A file the fork never changed since then takes the target's
version as it is. A file the fork did change is 3-way merged against that point,
so only the fork's own lines can conflict. This is correct when nothing drifted
too, so it is the standard procedure:

```bash
git merge --no-commit --no-ff <tag>
bash .claude/skills/sync-upstream/scripts/remerge.sh <last-point> <tag>
python -I .claude/skills/sync-upstream/scripts/resolve.py <file> [<spec>…]  # per conflicted file
```

`remerge.sh` prints and saves (`.git/remerge/`) the clean, conflict and manual
lists. It leaves conflicted files unmerged in the index, so they cannot be
committed by accident. Both scripts document themselves in their headers.

Pass `<last-point>` explicitly. The default, `git merge-base HEAD <tag>`, is the
drifted base itself. Replaying the 2026-12 merge with it gave 55 conflicts
instead of 16.

In Git Bash, set `MSYS_NO_PATHCONV=1` for any hand-typed command with a
`rev:path` argument. Path conversion turns `upstream/main:.github/...` into a
Windows path list, and the object then looks missing. The script sets it itself.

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

### When `webgpuviewer` or `imagedecoder` moves

Translation in the WebGPU reader maps a selection onto pages with arithmetic
copied from the library (`mihon/feature/translate/webgpu/`), and nothing fails
to compile when the library changes its layout: the panel just reads the wrong
place. On any bump of either library in `gradle/libs.versions.toml`, or a Mihon
merge that touches `ui/reader/viewer/webgpu/`:

- go through the re-check list at the end of
  [`specs/webgpu-translation.md`](../specs/webgpu-translation.md) ("What to
  re-check on every webgpuviewer or imagedecoder bump"): public API with `javap`
  on the new AAR, the placement semantics, the `SurfaceView`, Mihon's spread and
  page-walk rules, imagedecoder's orientation;
- run `WebGpuGeometryTest`, then the WebGPU translation checklist in
  [`verify.md`](./verify.md).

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
