#!/usr/bin/env python3
"""Replaces texts in several files at once: every edit of the input applies, or none does.

usage: dev-tools/agent/edit.py <<'EDITS'
@@ path/from/the/root.kt
<<<<<<<
the old text, which occurs exactly once
=======
the new text
>>>>>>>
EDITS

A file takes any number of edits, each sees the ones before it. `<<<<<<< all` replaces every occurrence. An edit without an old text
creates a file, and one without a new text removes whole lines.
"""
import difflib
import os
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]


class BadInput(Exception):
    pass


def parse(text):
    edits, path, old, new, part, everywhere = [], None, [], [], None, False
    for number, line in enumerate(text.splitlines(), 1):
        if part is None:
            if line.startswith("@@ "):
                path = line[3:].strip()
            elif line in ("<<<<<<<", "<<<<<<< all"):
                if path is None:
                    raise BadInput(f"line {number}: an edit before the first @@ path")
                old, new, part, everywhere = [], [], "old", line.endswith("all")
            elif line.strip():
                raise BadInput(f"line {number}: expected @@ path or <<<<<<<, found {line[:60]!r}")
        elif part == "old" and line == "=======":
            part = "new"
        elif part == "new" and line == ">>>>>>>":
            edits.append((path, "\n".join(old), "\n".join(new), everywhere))
            part = None
        else:
            (old if part == "old" else new).append(line)
    if part is not None:
        raise BadInput("the last edit has no >>>>>>>")
    if not edits:
        raise BadInput("no edit in the input")
    return edits


def nearest(text, old):
    first = next((line for line in old.splitlines() if line.strip()), "")
    lines = text.splitlines()
    close = difflib.get_close_matches(first, lines, n=1, cutoff=0.6)
    return f", the nearest to its first line is line {lines.index(close[0]) + 1}: {close[0].strip()[:120]}" if close else ""


def replaced(text, old, new, everywhere):
    """The text after the edit, or why it does not apply."""
    count = text.count(old)
    if count == 0:
        return None, f"not found{nearest(text, old)}"
    if count > 1 and not everywhere:
        return None, f"found {count} times"
    whole_lines = f"\n{text}".count(f"\n{old}\n") == count
    if not new and whole_lines:
        return f"\n{text}".replace(f"\n{old}\n", "\n")[1:], None
    return text.replace(old, new), None


def apply(edits, root):
    before, after, problems = {}, {}, []
    for number, (name, old, new, everywhere) in enumerate(edits, 1):
        path = root / name
        if path not in after and path.is_file():
            before[path] = after[path] = path.read_bytes().decode("utf-8")
        if not old:
            if path in after:
                problems.append(f"edit {number}, {name}: the file exists, so the edit needs an old text")
            else:
                after[path] = f"{new}\n"
            continue
        if path not in after:
            problems.append(f"edit {number}, {name}: no such file")
            continue
        text, problem = replaced(after[path], old, new, everywhere)
        if problem:
            problems.append(f"edit {number}, {name}: {problem}")
        else:
            after[path] = text
    if problems:
        return None, problems
    changed = {path: text for path, text in after.items() if before.get(path) != text}
    write(changed)
    return [os.path.relpath(path, root) for path in changed], []


def write(files):
    ready = []
    try:
        for path, text in files.items():
            path.parent.mkdir(parents=True, exist_ok=True)
            descriptor, temporary = tempfile.mkstemp(dir=path.parent, prefix=f".{path.name}.")
            ready.append((Path(temporary), path))
            with os.fdopen(descriptor, "wb") as file:
                file.write(text.encode("utf-8"))
            os.chmod(temporary, path.stat().st_mode & 0o777 if path.exists() else 0o644)
        for temporary, path in ready:
            temporary.replace(path.resolve())
    finally:
        for temporary, _ in ready:
            temporary.unlink(missing_ok=True)


def main(text, root=ROOT):
    try:
        edits = parse(text)
    except BadInput as error:
        sys.exit(f"Nothing changed: {error}")
    changed, problems = apply(edits, root)
    if problems:
        sys.exit("\n".join(["Nothing changed:", *problems]))
    print(f"{len(edits)} edits in {len(changed)} files: {', '.join(changed)}")


if __name__ == "__main__":
    if sys.stdin.isatty() or len(sys.argv) > 1:
        sys.exit(__doc__)
    main(sys.stdin.read())
