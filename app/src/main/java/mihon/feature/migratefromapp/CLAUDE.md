# mihon/feature/migratefromapp — migrate from another Mihon-family app (AI context)

> 🔁 **Changed files here? Update this doc in the SAME change**: the self-update rule in [`AGENTS.md`](../../../../../../../AGENTS.md). Non-obvious "why" → [`decisions.md`](../../../../../../../.agent/context/decisions.md). Map of everything: [`.agent/INDEX.md`](../../../../../../../.agent/INDEX.md).

Fork-only: edit freely. Reached from More → Migrate from another app. Another
app's database is sandboxed, so its `.tachibk` backups are the only way in.
Related background: [`deferred-work.md`](../../../../../../../.agent/context/deferred-work.md)
→ "Extension trust after migration", and the rebrand's old application ids in
[`fork-vs-upstream.md`](../../../../../../../.agent/context/fork-vs-upstream.md) →
"Rebrand".

| File | Main pieces | Responsibility |
|------|-------------|----------------|
| `MigrateFromAppScreen.kt` | `MigrateFromAppScreen`, `KNOWN_BACKUP_SOURCES` | Lists installed Mihon-family apps (the manifest's `<queries>`), finds their backups (an optional all-files storage scan, or a folder the user picks), names each backup's app from its file-name prefix, and opens the preview through `MigrateRestoreRoute`. |
| `MigrateRestoreScreen.kt` | `MigrateRestoreScreen(uri)` | Decodes the backup and shows new vs existing entries. "Only new entries" restores a filtered copy written to `cacheDir`, so nothing already in the library is touched; options for categories, app settings, source settings and extension repos; then upstream's `BackupRestoreWorker`. |
| `MigrateFromAppGraph.kt` | `MigrateFromAppGraph`, `Context.migrateFromAppGraph` | What these screens need from Mihon's Metro graph. |

Routes and entries are in [`../navigation/`](../navigation/CLAUDE.md).

## Rules here

- **Both old application ids stay.** `app.mihon.tl` and `app.mihon.tl.dev`
  (MangaLens before its rename) stay in `KNOWN_BACKUP_SOURCES`, the detection
  list and the manifest's `<queries>`, so those installs' backups are still found.
- **A package added here is added to `<queries>` too**, or Android 11+ hides
  the app from detection. That is an upstream file: record it in
  `fork-vs-upstream.md`.
- **"Only new" must not modify existing entries.** It works by restoring a
  filtered copy; don't pass the original backup with a flag instead.
- The extension-repos option exists because repos, not the trust list, decide
  which extensions are trusted after a restore; keep it separate from "Source
  settings".
