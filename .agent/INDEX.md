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
| Dev build's persistent log | ✅ [`devlog/CLAUDE.md`](../app/src/main/java/mihon/feature/devlog/CLAUDE.md) |
| Replacing extensions no repo can update | ✅ [`extensionswap/CLAUDE.md`](../app/src/main/java/mihon/feature/extensionswap/CLAUDE.md) |
| Migrate from another Mihon-family app | ✅ [`migratefromapp/CLAUDE.md`](../app/src/main/java/mihon/feature/migratefromapp/CLAUDE.md) |
| The fork's Navigation 3 routes | ✅ [`navigation/CLAUDE.md`](../app/src/main/java/mihon/feature/navigation/CLAUDE.md) |
| Reader additions outside translation (long-strip flash) | ✅ [`reader/CLAUDE.md`](../app/src/main/java/mihon/feature/reader/CLAUDE.md) |
| Running upstream's migrations for MangaLens versions | ✅ [`upstreamsync/CLAUDE.md`](../app/src/main/java/mihon/feature/upstreamsync/CLAUDE.md) |

## Processes (how-to playbooks)

| Task | `.agent` doc |
|------|--------------|
| Verify a change before handoff: the gate, the device checklist | ✅ `processes/verify.md` |
| Build the app and install it on a device | ✅ `processes/build-and-install.md` |
| Add a translation provider | ✅ `processes/add-translation-provider.md` |
| Add a reader preference + its UI | ✅ `processes/add-reader-setting.md` |
| Sync the fork with upstream Mihon | ✅ `processes/sync-with-upstream.md` |
| Triage / reproduce a bug | ✅ `processes/triage-bug.md` |

## Templates (scaffolds to copy)

| Scaffold | `.agent` path |
|----------|---------------|
| Feature spec document | ✅ `templates/spec.md` |
| PR description | ✅ `templates/pr-description.md` |

## Specs

| Spec | Status |
|------|--------|
| _none active_ | — |

New work goes in `specs/<feature-name>.md` (structure: `specs/README.md`,
scaffold: `templates/spec.md`). Add a row here when you start one, flip it when
it ships, and move the file to `specs/_archive/`.

---

When you create a planned (🚧) doc, flip its marker to ✅ in this file.
