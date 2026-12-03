#!/usr/bin/env python3
from __future__ import annotations

import argparse
import hashlib
import shutil
import sys
from pathlib import Path

from release_build import OUTPUTS, current_version, unsigned_assets

SUMS = "SHA256SUMS-unsigned.txt"


def stage(target: Path, version_name: str, outputs: Path = OUTPUTS) -> list[str]:
    target.mkdir(parents=True, exist_ok=True)
    lines = []
    for name, source in unsigned_assets(version_name, outputs).items():
        if not source.is_file():
            raise FileNotFoundError(f"no {source}, run just build release all")
        shutil.copyfile(source, target / name)
        lines.append(f"{hashlib.sha256(source.read_bytes()).hexdigest()}  {name}\n")
    (target / SUMS).write_text("".join(lines), encoding="utf-8")
    return lines


def main() -> int:
    parser = argparse.ArgumentParser(
        prog="stage-unsigned.py",
        description="Copy the unsigned APKs and Play bundle from `just build release all` into a folder under the "
                    f"names the draft release and publish-release use, with a {SUMS} list.",
        epilog="Exit status: 0 staged, 1 a file is missing, 2 usage.",
    )
    parser.add_argument("target", type=Path)
    options = parser.parse_args()
    try:
        lines = stage(options.target, current_version().name)
    except (OSError, ValueError) as error:
        print(f"stage-unsigned: {error}", file=sys.stderr)
        return 1
    sys.stdout.write("".join(lines))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
