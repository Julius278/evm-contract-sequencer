#!/usr/bin/env python3
"""Turns the [Unreleased] section of CHANGELOG.md into the section of a release.

    changelog-release.py <version> <date> <previous tag or ""> [CHANGELOG.md]

- "## [Unreleased] (anything)" becomes "## [<version>] - <date>", and a new empty "## [Unreleased]" is added above it.
- The links at the end: [Unreleased] compares v<version>...HEAD, [<version>] compares <previous tag>...v<version>
  (or links the release tag if there is no previous tag).
- Exit code 0 also if the section is empty (a warning is printed for the GitHub Actions log); 1 on a missing
  [Unreleased] section or an already existing section for <version>.
Used by .github/workflows/prepare-release.yml.
"""
import re
import sys

REPO = "https://github.com/Julius278/evm-contract-sequencer"


def main(version, date, previous_tag, path="CHANGELOG.md"):
    with open(path, encoding="utf-8") as f:
        text = f.read()
    if re.search(rf"^## \[{re.escape(version)}\]", text, re.M):
        print(f"::error::{path} already has a section for {version}")
        return 1
    heading = re.search(r"^## \[Unreleased\][^\n]*$", text, re.M)
    if not heading:
        print(f"::error::{path} has no '## [Unreleased]' section")
        return 1
    following = re.search(r"^## \[", text[heading.end():], re.M)
    body = text[heading.end(): heading.end() + following.start()] if following else text[heading.end():]
    body = re.sub(r"^\[[^\]]+\]: .*$", "", body, flags=re.M)  # link definitions at the end are not content
    if not body.strip():
        print(f"::warning::The [Unreleased] section of {path} is empty: release {version} has no changelog entries")

    text = text[:heading.start()] + f"## [Unreleased]\n\n## [{version}] - {date}" + text[heading.end():]

    unreleased_link = f"[Unreleased]: {REPO}/compare/v{version}...HEAD"
    version_link = (f"[{version}]: {REPO}/compare/{previous_tag}...v{version}" if previous_tag
                    else f"[{version}]: {REPO}/releases/tag/v{version}")
    if re.search(r"^\[Unreleased\]: .*$", text, re.M):
        text = re.sub(r"^\[Unreleased\]: .*$", unreleased_link + "\n" + version_link, text, count=1, flags=re.M)
    else:
        text = text.rstrip("\n") + "\n\n" + unreleased_link + "\n" + version_link + "\n"

    with open(path, "w", encoding="utf-8") as f:
        f.write(text)
    print(f"{path}: [Unreleased] -> [{version}] - {date}")
    return 0


if __name__ == "__main__":
    if len(sys.argv) not in (4, 5):
        print(__doc__)
        sys.exit(2)
    sys.exit(main(*sys.argv[1:]))
