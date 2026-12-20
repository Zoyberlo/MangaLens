---
name: sync-upstream
description: Sync the MangaLens fork with upstream Mihon. Use when the user asks whether Mihon has a new release, wants to merge or sync with Mihon or upstream (a release tag), or needs the conflicts of such a merge resolved. Drives fetch → pick the release → merge with the re-merge scripts → port API changes → gate → docs → local commit.
---

# Sync with upstream Mihon

This skill is the step order and the scripts. The knowledge is in `.agent/`; read it, do not
guess:

- `.agent/processes/sync-with-upstream.md`: why merges drift, how to resolve, and lessons from
  past merges (3a, 3b);
- `.agent/context/fork-vs-upstream.md`: which upstream files carry fork call-outs;
- `AGENTS.md` "Fork discipline", and `.agent/context/stack.md` for the JDK.

Run the commands from the repo root in Git Bash. `S=.claude/skills/sync-upstream/scripts`.

## 1. What is new

```bash
git fetch upstream --tags
gh release list --repo mihonapp/mihon --limit 10
git log -1 --merges --grep='^Merge Mihon' --format='%h %s'    # the last merged upstream point
```

Say which releases are newer than the last merged point. If none, stop here.

## 2. Pick the target

**Policy: the fork merges Mihon releases only.** Unreleased `main` was merged once, at
`e43293701`; do not merge `main` again unless the user asks for it in so many words. Take the
newest release unless the user names one, and confirm the tag with the user before merging.

```bash
git merge-base --is-ancestor <tag> upstream/main && echo "on main" || echo "on a release branch"
git merge-base --is-ancestor <last-point> <tag> && echo "descends from last point" || echo "drifted"
```

Report both. "Drifted" (a release branch with cherry-picks) is why step 3 always re-merges
against the last merged point instead of trusting git's merge base.

## 3. Merge

Start from a clean tree on the fork branch (`git status`). Then:

```bash
git merge --no-commit --no-ff <tag>
bash $S/remerge.sh <last-point> <tag>          # e.g. remerge.sh v0.21.3 v0.22.0
```

`<last-point>` is the tag or commit named in the last `Merge Mihon …` commit. `remerge.sh`:

- sets every file the fork never touched since that point to exactly `<tag>`'s version;
- 3-way merges the files it did touch;
- prints the `clean`, `conflict` and `manual` lists, and also writes them to `.git/remerge/`.

A non-zero exit with "untouched files still differing" means something it could not write:
read the message and rerun.

## 4. Resolve

- **`conflict` files.** They carry diff3 markers and stay unmerged until added.
  1. `python -I $S/resolve.py <file>` lists the hunks.
  2. Decide each hunk with section 3 of the sync process: keep upstream's structure,
     re-apply the fork's call-out.
  3. Then either `python -I $S/resolve.py <file> <spec>…` (`o`, `t`, `ot`, `to`, `@file`,
     `t:old=>new`, one spec per hunk), or edit the file.
  4. `git add <file>`.
- **`manual` files.**
  - `both-added`: `AGENTS.md` and `CLAUDE.md` stay ours (`git checkout --ours -- <file>`).
  - Delete/modify cases: decide each one. Ask the user when the fork's change would be lost.

## 5. Port and build

Compile with `:app:compileDebugKotlin` and fix what upstream changed under the fork. Keep the
fixes in fork code; in upstream files, call-outs only. Check upstream's new migrations (sync
process, 3a). Long Gradle runs go in the background, and only one Gradle run per folder at a
time.

Gate:

```bash
./gradlew spotlessApply :app:assembleDebug
./gradlew :app:testDebugUnitTest --tests "mihon.feature.*" :data:testDebugUnitTest
```

Look at what `spotlessApply` changed in upstream files; it should only drop unused imports.

## 6. Docs

Update `.agent/context/fork-vs-upstream.md` for every upstream file the fork now touches.
Add anything learned to the sync process. Fix any `.agent` doc the merge made wrong.

## 7. Commit; never push

Review `git status`, then `git add -A`. Commit as `Merge Mihon <tag>`, with a short body
listing what had to be ported. Do **not** push without asking.

Report:

- the build and test results;
- every fix (file and one-line why);
- what was not verified. No device testing; the reader needs paged and webtoon checks
  (sync process, section 5).
