# .agent

Working knowledge for **any AI coding agent** on this repo. The goal: answer
"where is X" and "how do I do Y" **without scanning the codebase**, which costs
context, tokens and wrong guesses.

This repo is a **fork of [Mihon](https://github.com/mihonapp/mihon)** that adds
on-device translation of manga pages. Most of the code is upstream's; the fork's
own parts are small and marked. Knowing which is which is the most useful thing
an agent can learn here: [`context/fork-vs-upstream.md`](./context/fork-vs-upstream.md).

## How to use this folder

1. **Start at [`INDEX.md`](./INDEX.md).** It maps every topic to its doc and to
   the real source files.
2. **Load only what the task needs.** Read the matching index row, open that doc,
   then the named sources. Do not pre-load everything.
3. **Code wins.** If a doc disagrees with the code, the code is right: fix the
   doc as part of your task, or log it in [`context/defects.md`](./context/defects.md)
   if it is not yours to fix.
4. **Before "fixing" code that looks odd, read
   [`context/decisions.md`](./context/decisions.md).** Much of what looks like a
   bug or clutter in the fork is deliberate and was paid for.
5. **Before proposing work, check
   [`context/deferred-work.md`](./context/deferred-work.md).** Several
   obvious-looking ideas were already weighed and declined.
6. **Before your first edit, read «In progress» in
   [`context/defects.md`](./context/defects.md)** and add your line: other agents
   may be changing files in this same folder. Its other list is what is wrong now.
7. **Before scripting an edit or starting Gradle, read
   [`context/pitfalls.md`](./context/pitfalls.md):** the traps of this machine,
   git and upstream's history.
8. **Follow `processes/` step by step** for repeatable tasks, and
   [`processes/verify.md`](./processes/verify.md) before saying you are done.

## Folders

| Folder | Answers | Contents |
|--------|---------|----------|
| `context/` | "What must I know?" | Durable reference: architecture, stack, conventions, glossary, the fork's delta, per-feature explainers, decisions, deferred work, known defects and work in progress, pitfalls. |
| `processes/` | "How do I do X?" | Step-by-step playbooks: verify a change, build and install, add a translation provider or a reader setting, sync with upstream, triage a bug. |
| `specs/` | "What am I building?" | One spec per feature being built; finished ones move to `specs/_archive/`. See [`specs/README.md`](./specs/README.md). |
| `templates/` | "What does a new ___ look like?" | Scaffolds to copy: spec, PR description. |

Per-folder detail stays **next to the code**, in a `CLAUDE.md` inside each
fork-only folder under `app/src/main/java/mihon/feature/` (`translate/`,
`devlog/`, `extensionswap/`, `migratefromapp/`, `navigation/`, `reader/`,
`upstreamsync/`): a file → responsibility table and the folder's local rules.
Claude Code loads one automatically when it works in that folder; other agents
find them through `INDEX.md`. This folder must not repeat them. They exist only
in fork-only folders: a file in an upstream folder would be one more file to
conflict with Mihon.

## Maintenance

The rule is [`AGENTS.md`](../AGENTS.md) → "Self-update rule": which doc a change
must update, in the same change. In addition:

- Documentation, not code: keep it short and current. Link to paths; don't paste
  code.
- Extend the closest existing doc rather than adding a file for one sentence.
  Every new doc gets a row in `INDEX.md`, or nobody will find it; every new fork
  feature gets one line in its "Fork feature index".
- `AGENTS.md` and the folder `CLAUDE.md` files are loaded into every session and
  have a size limit (`AGENTS.md` → "Size limit for always-loaded files"): the
  detail lives here.
- **Touching an upstream file is a documented event.** Every edit outside the
  fork's own files widens the merge surface: record it in
  `context/fork-vs-upstream.md` in the same change.
- **Close knowledge gaps.** If a task made you ask a human (or dig through code)
  for something these docs did not explain, fold the durable part of the answer
  into the closest doc in the same task. Skip one-off, conversation-specific
  details.
- History lives in git (`git log -- .agent/`). Do not add a changelog file; it
  would only drift.

## Relationship to the rule files

[`AGENTS.md`](../AGENTS.md) at the repo root holds the behavioural rules, for
every agent that reads it. [`CLAUDE.md`](../CLAUDE.md) is the single line
`@AGENTS.md`, which makes Claude Code load the same file (upstream Mihon does
the same). Neither holds the knowledge: that is here.
