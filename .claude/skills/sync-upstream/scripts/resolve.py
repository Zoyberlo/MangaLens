"""Resolve the diff3 conflict hunks remerge.sh left in a file, hunk by hunk, in order.

usage:
  python -I resolve.py <file>                    list the hunks, change nothing
  python -I resolve.py <file> <spec> [<spec> ...]  one spec per hunk, in order

spec per hunk:
  o              the fork's side          t              the upstream side
  ot / to        both, in that order      @<path>        the literal text of a file
  t:<old>=><new> the upstream side with one literal substring replaced (must occur)

The markers are the ones remerge.sh writes (labels "fork", "base <ref>", "upstream <ref>"):
  <<<<<<< fork / ||||||| base ... / ======= / >>>>>>> upstream ...
The base section is dropped in every case. Run `git add <file>` after checking the result.
"""
import sys

OPEN = "<<<<<<< fork"
BASE = "||||||| base"
SEP = "======="
CLOSE = ">>>>>>> upstream"


def parse(lines):
    """Yields ("text", line) and ("hunk", ours, base, theirs) in file order."""
    i = 0
    while i < len(lines):
        line = lines[i]
        if not line.startswith(OPEN):
            yield ("text", line)
            i += 1
            continue
        ours, base, theirs, part = [], [], [], "o"
        i += 1
        while i < len(lines) and not lines[i].startswith(CLOSE):
            current = lines[i]
            if part == "o" and current.startswith(BASE):
                part = "b"
            elif part == "b" and current.rstrip("\r\n") == SEP:
                part = "t"
            else:
                {"o": ours, "b": base, "t": theirs}[part].append(current)
            i += 1
        if i >= len(lines) or part != "t":
            sys.exit(f"unterminated or malformed hunk near line {i}: not a remerge.sh diff3 hunk")
        i += 1
        yield ("hunk", ours, base, theirs)


def show(hunks):
    for number, (ours, base, theirs) in enumerate(hunks, 1):
        print(f"--- hunk {number}: fork ({len(ours)} lines) / base ({len(base)}) / upstream ({len(theirs)})")
        print("".join("  o| " + l for l in ours), end="")
        print("".join("  t| " + l for l in theirs), end="")


def main():
    # A Windows console may not take every character of a hunk; never die printing one
    sys.stdout.reconfigure(errors="replace")
    if len(sys.argv) < 2:
        sys.exit(__doc__)
    path, specs = sys.argv[1], sys.argv[2:]
    with open(path, encoding="utf-8", newline="") as f:
        items = list(parse(f.read().splitlines(keepends=True)))
    hunks = [item[1:] for item in items if item[0] == "hunk"]

    if not specs:
        show(hunks)
        print(f"{len(hunks)} hunk(s) in {path}; nothing changed")
        return
    if len(hunks) != len(specs):
        sys.exit(f"{path}: {len(hunks)} hunk(s) but {len(specs)} spec(s)")

    out, n = [], 0
    for item in items:
        if item[0] == "text":
            out.append(item[1])
            continue
        ours, _, theirs = item[1:]
        spec = specs[n]
        n += 1
        if spec.startswith("@"):
            with open(spec[1:], encoding="utf-8", newline="") as f:
                out.append(f.read())
        elif spec.startswith("t:"):
            old, new = spec[2:].split("=>", 1)
            text = "".join(theirs)
            if old not in text:
                sys.exit(f"{path}: hunk {n}: '{old}' not in the upstream side")
            out.append(text.replace(old, new))
        elif spec and set(spec) <= {"o", "t"}:
            for side in spec:
                out.extend(ours if side == "o" else theirs)
        else:
            sys.exit(f"{path}: hunk {n}: unknown spec '{spec}'")

    with open(path, "w", encoding="utf-8", newline="") as f:
        f.write("".join(out))
    print(f"resolved {n} hunk(s) in {path}")


if __name__ == "__main__":
    main()
