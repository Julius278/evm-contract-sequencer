#!/usr/bin/env python3
"""Prints the CHANGELOG.md section of a version (without its heading) as release notes.

    changelog-notes.py <version> [CHANGELOG.md]

Prints nothing if the file or the section does not exist or the section is empty.
Used by .github/workflows/release.yml for the GitHub release.
"""
import re
import sys


def main(version, path="CHANGELOG.md"):
    try:
        with open(path, encoding="utf-8") as f:
            text = f.read()
    except FileNotFoundError:
        return 0
    heading = re.search(rf"^## \[{re.escape(version)}\][^\n]*$", text, re.M)
    if not heading:
        return 0
    following = re.search(r"^## \[", text[heading.end():], re.M)
    body = text[heading.end(): heading.end() + following.start()] if following else text[heading.end():]
    body = re.sub(r"^\[[^\]]+\]: .*$", "", body, flags=re.M).strip()  # link definitions belong to the whole file
    if body:
        print(body)
    return 0


if __name__ == "__main__":
    if len(sys.argv) not in (2, 3):
        print(__doc__)
        sys.exit(2)
    sys.exit(main(*sys.argv[1:]))
