# mihon/feature/upstreamsync — upstream's migrations for MangaLens versions (AI context)

> 🔁 **Changed files here? Update this doc in the SAME change**: the self-update rule in [`AGENTS.md`](../../../../../../../AGENTS.md). Non-obvious "why" → [`decisions.md`](../../../../../../../.agent/context/decisions.md). Map of everything: [`.agent/INDEX.md`](../../../../../../../.agent/INDEX.md).

Fork-only: edit freely. Mihon numbers its data migrations by **its** version
codes, and the migrator runs those between the previous and the current code.
MangaLens version codes start at 100, so an upgrade between two MangaLens
versions never crosses Mihon's numbers and upstream's migrations would silently
never run. This folder runs them for MangaLens users.

| File | Main pieces | Responsibility |
|------|-------------|----------------|
| `Mihon021Migration.kt` | `Mihon021Migration` (version 105) | For users coming from MangaLens 100–104 (built on Mihon 0.20.x): runs Mihon 0.21's `ChapterNameSuffixMigration` and `ContentWarningMigration` as if upgrading from Mihon 0.20.4 (code 29). Without the first, every existing download reads as missing. Joins the migrator through `@ContributesIntoSet(AppScope::class)`. |

## Rules here

- **On every upstream sync, read the migrations it added**
  (`mihon/core/migration/migrations/`). Each one keyed to a Mihon version code
  needs a fork migration here, keyed to the MangaLens code that ships it; see
  [`sync-with-upstream.md`](../../../../../../../.agent/processes/sync-with-upstream.md).
- **Call upstream's migration classes, don't copy them**: the logic stays
  theirs, only the version they see is ours.
- **Gate on the range of MangaLens codes that need it**, so a fresh install or a
  later upgrade does not run it again.
- `version` is a MangaLens `versionCode` (`app/build.gradle.kts`): the
  migration runs on the upgrade that reaches it.
