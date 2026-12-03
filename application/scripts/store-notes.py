#!/usr/bin/env python3
from __future__ import annotations

import argparse
import re
import sys
from pathlib import Path

APPLICATION_ROOT = Path(__file__).resolve().parent.parent
REPOSITORY_ROOT = APPLICATION_ROOT.parent
BUILD_FILE = APPLICATION_ROOT / "src/app/build.gradle.kts"
METADATA = REPOSITORY_ROOT / "fastlane/metadata/android"
ABI_CODES = 4
LIMIT = 500
DEFAULT_LOCALE = "en-US"


def version_code() -> int:
    codes = re.findall(r"^\s*versionCode = (\d+)\s*$", BUILD_FILE.read_text(encoding="utf-8"), re.MULTILINE)
    if len(codes) != 1:
        raise RuntimeError(f"{BUILD_FILE.name} must hold one versionCode line")
    return int(codes[0])


def problems(code: int, write: bool) -> list[str]:
    found = []
    if not (METADATA / DEFAULT_LOCALE / "changelogs" / f"{code}.txt").is_file():
        found.append(f"no {DEFAULT_LOCALE}/changelogs/{code}.txt")
    for notes in sorted(METADATA.glob(f"*/changelogs/{code}.txt")):
        locale = notes.parent.parent.name
        text = notes.read_text(encoding="utf-8")
        length = len(text.strip())
        if length == 0 or length > LIMIT:
            found.append(f"{locale}/changelogs/{code}.txt has {length} characters, the stores take 1 to {LIMIT}")
        for copy in (notes.with_name(f"{code + offset}.txt") for offset in range(1, ABI_CODES + 1)):
            if copy.is_file() and copy.read_text(encoding="utf-8") == text:
                continue
            if write:
                copy.write_text(text, encoding="utf-8")
                print(f"wrote {locale}/changelogs/{copy.name}")
            else:
                found.append(f"{locale}/changelogs/{copy.name} is missing or differs from {code}.txt")
    return found


def main() -> int:
    parser = argparse.ArgumentParser(
        prog="store-notes.py",
        description="Copy each language's store notes for the app's version code to the four ABI APK codes, which "
                    "F-Droid and IzzyOnDroid read; Play reads the version code's own file. --check changes nothing "
                    f"and fails when a copy is missing or differs, or a note is empty or over {LIMIT} characters.",
        epilog="Exit status: 0 notes ready, 1 a problem, 2 usage.",
    )
    parser.add_argument("--check", action="store_true", help="only check, write nothing")
    options = parser.parse_args()
    try:
        found = problems(version_code(), write=not options.check)
    except (OSError, RuntimeError) as error:
        print(f"store-notes: {error}", file=sys.stderr)
        return 1
    for problem in found:
        print(f"store-notes: {problem}", file=sys.stderr)
    return 1 if found else 0


if __name__ == "__main__":
    raise SystemExit(main())
