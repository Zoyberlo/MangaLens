# AGENTS.md

Rule file for AI coding agents working in this repository. **Behavioural rules
only.** Claude Code loads it through `CLAUDE.md` (`@AGENTS.md`).

This is a **fork of [Mihon](https://github.com/mihonapp/mihon)** (Kotlin Android
manga reader) that adds on-device translation of manga pages.

**Knowledge lives in [`.agent/`](./.agent/), not here.** Before exploring the
codebase, open **[`.agent/INDEX.md`](./.agent/INDEX.md)**: it maps every topic to
its doc and its source files, so you can answer "where is X" and "how do I do Y"
without scanning the repo. This file must not duplicate what `.agent` documents.

## Read first, in this order

| When | Read |
|------|------|
| Before you start any task | [`.agent/context/defects.md`](./.agent/context/defects.md) → «In progress»: who is changing which files now · [`.agent/context/pitfalls.md`](./.agent/context/pitfalls.md): the traps of this machine, git, Gradle and upstream |
| Any non-trivial change | [`.agent/INDEX.md`](./.agent/INDEX.md) → the rows that match your task · [`.agent/context/fork-vs-upstream.md`](./.agent/context/fork-vs-upstream.md) before touching any file outside the fork's own |
| Something looks wrong and you want to "fix" it | [`.agent/context/decisions.md`](./.agent/context/decisions.md): it is probably deliberate |
| About to propose or start new work | [`.agent/context/deferred-work.md`](./.agent/context/deferred-work.md): it may already be decided |
| Before saying you're done | [`.agent/processes/verify.md`](./.agent/processes/verify.md) |

## Self-update rule — mandatory

**A change is not done until the docs match it.** This is part of every task's
definition of done, in a fresh chat too: if you changed code, you update the
docs **in the same change**. Never rely on memory or on the owner to remember.

| You… | Update |
|------|--------|
| touched an upstream file (a reader call-out, a settings row, a dependency) | [`.agent/context/fork-vs-upstream.md`](./.agent/context/fork-vs-upstream.md) → its table row |
| changed the translation feature | [`.agent/context/features/translate.md`](./.agent/context/features/translate.md) + [`mihon/feature/translate/CLAUDE.md`](./app/src/main/java/mihon/feature/translate/CLAUDE.md) (its file table) |
| changed another fork-only folder under `mihon/feature/` | that folder's `CLAUDE.md` |
| changed reader internals (viewers, holders, page images) | [`.agent/context/features/reader.md`](./.agent/context/features/reader.md) |
| added or changed a preference or its settings UI | [`.agent/context/features/reader-settings.md`](./.agent/context/features/reader-settings.md) |
| made a non-obvious choice a future agent would "clean up" | [`.agent/context/decisions.md`](./.agent/context/decisions.md): the highest-value doc here |
| deliberately did not do something | [`.agent/context/deferred-work.md`](./.agent/context/deferred-work.md), with what would unblock it |
| found a defect, or a doc that states something false | [`.agent/context/defects.md`](./.agent/context/defects.md) → «Known defects», with the evidence; fixed one → its status |
| hit a trap that cost you time | [`.agent/context/pitfalls.md`](./.agent/context/pitfalls.md), dated, with how to avoid it |
| coined or leaned on a term of art | [`.agent/context/glossary.md`](./.agent/context/glossary.md) |
| gave the fork a feature, or dropped one | [`NOTICE`](./NOTICE) (Apache 2.0 §4(b), see `fork-vs-upstream.md` → "Licensing") |
| created a doc | a row in [`.agent/INDEX.md`](./.agent/INDEX.md), or nobody will find it |

Self-check before you finish: *"I changed code: which doc is now wrong?"* A doc
that contradicts the code is a bug; fix it. A small fact extends the closest
existing doc; don't create a file for one sentence.

## Size limit for always-loaded files

This file is loaded in full into every session (`CLAUDE.md` imports it), and a
folder's `CLAUDE.md` into every session that works in that folder. Every line
there costs context in every task.

- **`AGENTS.md` stays under ~160 lines.** That fits the read-first table, the
  self-update map and the rules here, with room for a few one-line additions
  and none for a paragraph. Past it, descriptions are leaking in.
- **A folder `CLAUDE.md` stays under ~100 lines:** one table row per file, plus
  the folder's rules.
- A new feature or rule gets its full text in the matching `.agent` doc, and at
  most **one line** in `AGENTS.md`, a folder `CLAUDE.md` or `INDEX.md` (its
  "Fork feature index"). Never a long description in an always-loaded file.
- Over the limit, move text out to `.agent`; don't raise the limit.

## Other agents in this checkout

Several agents may work at once: in the main checkout on `feature/auto-translate`,
and in git worktrees. Nothing stops one from overwriting another's edits in the
same folder, or two Gradle runs from colliding. The owner's rule (2026-12-20),
with the details in [`.agent/context/defects.md`](./.agent/context/defects.md):

- **Before your first edit,** read its «In progress» list. Don't edit a file
  another line lists: pick other work, wait, or ask the owner.
- **Taking a task:** add your line: the date, who you are (the session's name
  and id), the task, the files you will change. Change only those files, and add
  a file to your line before you touch it.
- **When you finish or stop,** remove your line and set the defect's status. A
  line more than a day old may belong to stopped work; don't take its files over
  without asking the owner.

## Fork discipline

- Feature code belongs in `app/src/main/java/mihon/feature/<name>/`. Prefer adding
  a method there over adding logic to an upstream file.
- Every edit to an upstream file widens the merge surface. Keep it to a call-out
  (one method call, one parameter, one branch) and record newly touched files in
  `.agent/context/fork-vs-upstream.md` in the same change.
- Do not rename packages, reformat upstream files, or "tidy" upstream code. A diff
  that is not ours is a conflict waiting to happen.
- Folder-level `CLAUDE.md` files go only in fork-only folders, never in upstream
  ones.

## Ask before you build

- **Anything that touches an existing reader flow → ask first.** People read in
  this app; a regression in page turning or zoom is worse than a missing feature.
- **Any new feature → agree on a plan first**, regardless of size.
- When a design has **more than one sane option**, present the options rather
  than shipping your pick.
- **Dropping or replacing a capability** is the owner's trade-off to accept,
  never something folded in silently.

## How much planning

| Work | Artifact |
|------|----------|
| New feature, or anything touching upstream files | Agree a plan first; write a spec in `.agent/specs/` if it spans several files |
| Change confined to `mihon/feature/translate/` | Just build it |
| Small fix | Just build it |
| Can't judge the size | Ask |

## Environment & safety

- Never create or modify environment variables unless explicitly asked.
- Never assume secrets, API keys, tokens, or credentials, and never commit a
  keystore or a `local.properties` with machine-specific paths beyond what is
  already there.
- Never modify CI, signing, or release configuration unless asked.
- Do not change the database schema or add migrations unless asked.
- Do not edit files outside the scope of the request; change only the relevant
  part of a file.
- If configuration or other required information is missing, **ask**: do not
  invent values or guess.

## Code standards

See `.agent/context/conventions.md`. In short: match surrounding upstream style,
spotless/ktlint clean, coroutines with the project's dispatcher helpers, `logcat`
for logging, strings only through `MR.strings`, dependencies only through the
version catalog. Code, comments, commit messages and every doc an agent reads
are in English.

## Response style

- Concise and direct. No restating the question, no unrequested summaries.
- Bullets over paragraphs; code over prose when code answers it.
- Do not explain Kotlin or Android basics.

## Verification before handoff

Follow [`.agent/processes/verify.md`](./.agent/processes/verify.md): the Gradle
gate, then the device checklist for the areas you touched. Reader changes are
checked in **both** paged and webtoon mode. "Tests pass" is not "it works": say
plainly what you did and did not check, and never claim a behaviour works because
the code looks right.
