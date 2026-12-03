#!/usr/bin/env python3
from __future__ import annotations

import argparse
import subprocess
import sys
from pathlib import Path

from release_build import BUILD_FILE_IN_GIT, REPOSITORY_ROOT, RELEASE_STEP, Version, current_version, parse_version


class TagError(RuntimeError):
    pass


def git(repository: Path, *arguments: str) -> str:
    result = subprocess.run(["git", "-C", str(repository), *arguments], capture_output=True, text=True)
    if result.returncode != 0:
        raise TagError(f"git {' '.join(arguments)} failed: {result.stderr.strip()}")
    return result.stdout


def released_codes(tag: str, repository: Path = REPOSITORY_ROOT) -> dict[str, int]:
    codes = {}
    for other in git(repository, "tag", "--list", "v*").split():
        if other == tag:
            continue
        try:
            codes[other] = parse_version(git(repository, "show", f"{other}:{BUILD_FILE_IN_GIT}")).code
        except (TagError, ValueError) as error:
            raise TagError(f"cannot read the version code of {other}: {error}") from error
    return codes


def tag_problems(tag: str, version: Version, released: dict[str, int]) -> list[str]:
    problems = []
    if tag != version.tag:
        problems.append(f"the tag {tag} does not match the app version {version.name}")
    if version.code % RELEASE_STEP:
        problems.append(f"the version code {version.code} is not a multiple of {RELEASE_STEP}")
    if released:
        highest = max(released, key=released.get)
        if version.code <= released[highest]:
            problems.append(f"the version code {version.code} is not above {released[highest]} of {highest}")
    return problems


def main() -> int:
    parser = argparse.ArgumentParser(
        prog="check-release-tag.py",
        description="Check a release tag against the app version: the tag is v<versionName>, and the version code "
                    f"is a multiple of {RELEASE_STEP} and above the code of every other v* tag, since store "
                    "version codes can never be reused. Prints tag=, version= and code= lines for GitHub Actions.",
        epilog="Exit status: 0 the tag can be released, 1 a problem, 2 usage.",
    )
    parser.add_argument("tag")
    options = parser.parse_args()
    try:
        version = current_version()
        problems = tag_problems(options.tag, version, released_codes(options.tag))
    except (OSError, TagError, ValueError) as error:
        problems = [str(error)]
    for problem in problems:
        print(f"check-release-tag: {problem}", file=sys.stderr)
    if problems:
        return 1
    print(f"tag={options.tag}\nversion={version.name}\ncode={version.code}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
