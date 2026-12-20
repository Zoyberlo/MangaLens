#!/usr/bin/env bash
# Re-merge the fork onto an upstream ref, file by file, against the last merged upstream point.
#
# Usage (from anywhere in the repo, with the merge already started):
#   git merge --no-commit --no-ff <target-ref>
#   remerge.sh [<base-ref>] <target-ref> [report-dir]
#
#   base-ref    the last upstream point the fork merged (tag or commit). Omit it, or pass
#               "auto", for `git merge-base HEAD <target-ref>`. After a release-branch tag
#               that default is wrong (see .agent/processes/sync-with-upstream.md): pass it.
#   target-ref  what is being merged, e.g. v0.22.0. Must be the merge in progress.
#   report-dir  default: <git-dir>/remerge
#
# What it does:
#   - files the fork never changed since <base> (`git diff --name-only <base> HEAD` does not
#     list them) become exactly <target>'s version; ones <target> deleted are deleted;
#   - files the fork changed are 3-way merged with `git merge-file --diff3`
#     (base = <base>, ours = HEAD, theirs = <target>), so only the fork's own lines conflict.
#     A conflicted file keeps its markers and is put back in the index as unmerged
#     (stages base/HEAD/target), so `git commit` refuses it until it is resolved and added;
#   - prints the clean, conflict and manual lists, and writes them to <report-dir>.
#
# Conflict labels, which resolve.py relies on:
#   <<<<<<< fork / ||||||| base <base> / ======= / >>>>>>> upstream <target>
set -u
export MSYS_NO_PATHCONV=1          # Git Bash: keep "<ref>:<path>" arguments intact
export GIT_LITERAL_PATHSPECS=1     # paths are paths, never globs

die() { printf 'remerge: %s\n' "$*" >&2; exit 2; }

case $# in
  1) BASE_ARG=auto; TARGET=$1; OUT= ;;
  2) BASE_ARG=$1; TARGET=$2; OUT= ;;
  3) BASE_ARG=$1; TARGET=$2; OUT=$3 ;;
  *) die "usage: remerge.sh [<base-ref>] <target-ref> [report-dir]" ;;
esac

TOP=$(git rev-parse --show-toplevel) || die "not inside a git repository"
cd "$TOP" || die "cannot cd to $TOP"

TARGET_C=$(git rev-parse -q --verify "$TARGET^{commit}") || die "unknown target ref: $TARGET"
if [ "$BASE_ARG" = auto ]; then
  BASE_C=$(git merge-base HEAD "$TARGET_C") || die "no merge base between HEAD and $TARGET"
  BASE=$BASE_C
else
  BASE_C=$(git rev-parse -q --verify "$BASE_ARG^{commit}") || die "unknown base ref: $BASE_ARG"
  BASE=$BASE_ARG
fi

MERGE_HEAD_C=$(git rev-parse -q --verify MERGE_HEAD) ||
  die "no merge in progress: run 'git merge --no-commit --no-ff $TARGET' first"
[ "$MERGE_HEAD_C" = "$TARGET_C" ] ||
  die "the merge in progress is $(git rev-parse --short MERGE_HEAD), not $TARGET"

[ -n "$OUT" ] || OUT=$(git rev-parse --git-path remerge)
mkdir -p "$OUT/blobs" || die "cannot create $OUT"
rm -f "$OUT"/blobs/* "$OUT"/*.txt "$OUT"/*.lst
: > "$OUT/clean.txt"; : > "$OUT/conflict.txt"; : > "$OUT/manual.txt"

echo "base:   $BASE ($(git rev-parse --short "$BASE_C"))"
echo "target: $TARGET ($(git rev-parse --short "$TARGET_C"))"
echo "report: $OUT"

# Windows sometimes refuses a write for a moment (antivirus, indexer): retry those only.
retry() {
  local attempt=1 err
  while :; do
    if err=$("$@" 2>&1 >/dev/null); then return 0; fi
    case $err in
      *"Permission denied"*) ;;
      *) printf '%s\n' "$err" >&2; return 1 ;;
    esac
    [ $attempt -ge 5 ] && { printf '%s\n' "$err" >&2; return 1; }
    sleep "$attempt"
    attempt=$((attempt + 1))
  done
}

blob() { git rev-parse -q --verify "$1:$2" 2>/dev/null; }
mode() { git ls-tree "$1" -- "$2" | cut -d' ' -f1; }
note() { printf '%s\t%s\n' "$2" "$3" >> "$OUT/$1.txt"; }

# Writes [blob or file] to [path], creating its directory.
put_file() {
  mkdir -p "$(dirname "$2")" && retry cp "$1" "$2"
}

# Marks [path] unmerged with the three versions, so the conflict cannot be committed by accident.
index_info() { git update-index --index-info < "$1"; }
mark_unmerged() {
  local p=$1 b=$2 o=$3 t=$4
  {
    printf '0 0000000000000000000000000000000000000000\t%s\n' "$p"
    printf '%s %s 1\t%s\n' "$(mode "$BASE_C" "$p")" "$b" "$p"
    printf '%s %s 2\t%s\n' "$(mode HEAD "$p")" "$o" "$p"
    printf '%s %s 3\t%s\n' "$(mode "$TARGET_C" "$p")" "$t" "$p"
  } > "$OUT/index-info"
  retry index_info "$OUT/index-info"
}

# --- Files the fork touched -----------------------------------------------------------------
git diff --name-only --no-renames -z "$BASE_C" HEAD > "$OUT/touched.lst"
declare -A TOUCHED=()
while IFS= read -r -d '' p; do TOUCHED["$p"]=1; done < "$OUT/touched.lst"

# --- Untouched files: exactly the target's version -----------------------------------------
# Only the ones that differ from it now (index or work tree), so this stays fast.
untouched_differing() {
  {
    git diff --name-only --no-renames -z "$TARGET_C"
    git diff --cached --name-only --no-renames -z "$TARGET_C"
    git diff --name-only -z --diff-filter=U
  } | sort -zu | while IFS= read -r -d '' p; do
    [ -n "${TOUCHED[$p]+x}" ] || printf '%s\0' "$p"
  done
}

: > "$OUT/restore.lst"; : > "$OUT/remove.lst"
while IFS= read -r -d '' p; do
  if git cat-file -e "$TARGET_C:$p" 2>/dev/null; then
    printf '%s\0' "$p" >> "$OUT/restore.lst"
  else
    printf '%s\0' "$p" >> "$OUT/remove.lst"
  fi
done < <(untouched_differing)

if [ -s "$OUT/restore.lst" ]; then
  retry git checkout "$TARGET_C" --pathspec-from-file="$OUT/restore.lst" --pathspec-file-nul ||
    die "could not check out the target's untouched files"
fi
if [ -s "$OUT/remove.lst" ]; then
  retry git rm -q -f --ignore-unmatch --pathspec-from-file="$OUT/remove.lst" --pathspec-file-nul ||
    die "could not delete the untouched files the target deleted"
  while IFS= read -r -d '' p; do [ -e "$p" ] && retry rm -f -- "$p"; done < "$OUT/remove.lst"
fi
TAKEN=$(tr -cd '\0' < "$OUT/restore.lst" | wc -c)
DROPPED=$(tr -cd '\0' < "$OUT/remove.lst" | wc -c)

# --- Touched files: 3-way merge against the base -------------------------------------------
n=0
while IFS= read -r -d '' p; do
  n=$((n + 1))
  b=$(blob "$BASE_C" "$p"); o=$(blob HEAD "$p"); t=$(blob "$TARGET_C" "$p")
  failed() { note manual "$p" "could not write: $1"; }
  if [ -n "$o" ] && [ -n "$t" ]; then
    if [ "$o" = "$t" ]; then
      { retry git checkout HEAD -- "$p" && note clean "$p" same; } || failed same
    elif [ -z "$b" ]; then
      note manual "$p" both-added
    elif [ "$o" = "$b" ]; then
      { retry git checkout "$TARGET_C" -- "$p" && note clean "$p" theirs; } || failed theirs
    elif [ "$t" = "$b" ]; then
      { retry git checkout HEAD -- "$p" && note clean "$p" ours; } || failed ours
    else
      key="$n.$(basename "$p")"
      git cat-file blob "$o" > "$OUT/blobs/$key.ours"
      git cat-file blob "$b" > "$OUT/blobs/$key.base"
      git cat-file blob "$t" > "$OUT/blobs/$key.theirs"
      git merge-file --diff3 -L fork -L "base $BASE" -L "upstream $TARGET" \
        "$OUT/blobs/$key.ours" "$OUT/blobs/$key.base" "$OUT/blobs/$key.theirs" >/dev/null 2>&1
      rc=$?
      if [ $rc -eq 0 ]; then
        { put_file "$OUT/blobs/$key.ours" "$p" && retry git add -- "$p" && note clean "$p" merged; } ||
          failed merged
      elif [ $rc -ge 128 ]; then
        note manual "$p" "merge-file failed (binary?)"
      else
        { put_file "$OUT/blobs/$key.ours" "$p" && mark_unmerged "$p" "$b" "$o" "$t" &&
          printf '%s\n' "$p" >> "$OUT/conflict.txt"; } || failed conflict
      fi
    fi
  elif [ -n "$o" ]; then
    # The target has no such file
    if [ -z "$b" ]; then
      { retry git checkout HEAD -- "$p" && note clean "$p" fork-only; } || failed fork-only
    else
      note manual "$p" target-deleted-fork-modified
    fi
  elif [ -n "$t" ]; then
    # The fork deleted it
    if [ -n "$b" ] && [ "$t" = "$b" ]; then
      { retry git rm -q -f --ignore-unmatch -- "$p" && note clean "$p" fork-deleted; } || failed fork-deleted
    else
      note manual "$p" fork-deleted-target-changed
    fi
  else
    { retry git rm -q -f --ignore-unmatch -- "$p" && note clean "$p" both-deleted; } || failed both-deleted
  fi
done < "$OUT/touched.lst"

# --- Self-check: nothing untouched may still differ from the target ------------------------
untouched_differing | tr '\0' '\n' > "$OUT/untouched-mismatch.txt"

count() { grep -c . "$1" || true; }
echo
echo "untouched: $TAKEN set to target, $DROPPED deleted"
echo "touched:   $n  ->  clean $(count "$OUT/clean.txt")  conflict $(count "$OUT/conflict.txt")  manual $(count "$OUT/manual.txt")"
if [ -s "$OUT/conflict.txt" ]; then echo; echo "conflict (resolve, then git add):"; sed 's/^/  /' "$OUT/conflict.txt"; fi
if [ -s "$OUT/manual.txt" ]; then echo; echo "manual (decide by hand):"; sed 's/^/  /' "$OUT/manual.txt"; fi
if [ -s "$OUT/untouched-mismatch.txt" ]; then
  echo; echo "WARNING: untouched files still differing from $TARGET:"; sed 's/^/  /' "$OUT/untouched-mismatch.txt"
  exit 1
fi
exit 0
