#!/usr/bin/env python3
from __future__ import annotations

import argparse
import sys
from pathlib import Path

from release_build import REPOSITORY_ROOT, Version, current_version

METADATA = REPOSITORY_ROOT / "fastlane/metadata/android"
REQUIRED_LOCALE = "en-US"
LIMIT = 500


def changelogs(metadata: Path) -> list[Path]:
    return sorted(path for path in metadata.glob("*/changelogs") if path.is_dir())


def copy_notes(version: Version, metadata: Path = METADATA) -> list[Path]:
    written = []
    for directory in changelogs(metadata):
        notes = directory / f"{version.code}.txt"
        if not notes.is_file():
            continue
        text = notes.read_bytes()
        for copy in (directory / f"{code}.txt" for code in version.abi_codes):
            if not copy.is_file() or copy.read_bytes() != text:
                copy.write_bytes(text)
                written.append(copy)
    return written


def note_problems(version: Version, metadata: Path = METADATA) -> list[str]:
    problems = []
    if not (metadata / REQUIRED_LOCALE / "changelogs" / f"{version.code}.txt").is_file():
        problems.append(f"no {REQUIRED_LOCALE}/changelogs/{version.code}.txt")
    for directory in changelogs(metadata):
        locale = directory.parent.name
        notes = directory / f"{version.code}.txt"
        copies = [directory / f"{code}.txt" for code in version.abi_codes]
        if not notes.is_file():
            problems += [f"{locale}/changelogs/{copy.name} has no {notes.name} to copy"
                         for copy in copies if copy.is_file()]
            continue
        text = notes.read_bytes()
        length = len(text.decode("utf-8").strip())
        if not 0 < length <= LIMIT:
            problems.append(f"{locale}/changelogs/{notes.name} has {length} characters, the stores take 1 to {LIMIT}")
        problems += [f"{locale}/changelogs/{copy.name} is missing or differs from {notes.name}"
                     for copy in copies if not copy.is_file() or copy.read_bytes() != text]
    return problems


def main() -> int:
    parser = argparse.ArgumentParser(
        prog="store-notes.py",
        description="Copy each language's store notes for the app's version code to the four ABI APK codes, which "
                    "F-Droid and IzzyOnDroid read; Play reads the version code's own file. Then check that every "
                    f"note has 1 to {LIMIT} characters and every copy matches. --check only checks.",
        epilog="Exit status: 0 notes ready, 1 a problem, 2 usage.",
    )
    parser.add_argument("--check", action="store_true", help="only check, write nothing")
    options = parser.parse_args()
    try:
        version = current_version()
        if not options.check:
            for path in copy_notes(version):
                print(f"wrote {path.relative_to(METADATA)}")
        problems = note_problems(version)
    except (OSError, UnicodeDecodeError, ValueError) as error:
        print(f"store-notes: {error}", file=sys.stderr)
        return 1
    for problem in problems:
        print(f"store-notes: {problem}", file=sys.stderr)
    return 1 if problems else 0


if __name__ == "__main__":
    raise SystemExit(main())
