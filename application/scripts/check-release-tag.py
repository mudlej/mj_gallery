#!/usr/bin/env python3
from __future__ import annotations

import argparse
import sys

from release_build import RELEASE_STEP, Version, current_version, released_versions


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
        released = {tag: other.code for tag, other in released_versions(besides=options.tag).items()}
        problems = tag_problems(options.tag, version, released)
    except (OSError, ValueError) as error:
        problems = [str(error)]
    for problem in problems:
        print(f"check-release-tag: {problem}", file=sys.stderr)
    if problems:
        return 1
    print(f"tag={options.tag}\nversion={version.name}\ncode={version.code}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
