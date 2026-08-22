#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 Mudlej
# SPDX-License-Identifier: GPL-3.0-or-later

from __future__ import annotations

import argparse
from pathlib import Path
import sys
import zipfile


def profile_lines(path: Path) -> set[str]:
    return {
        line.strip()
        for line in path.read_text(encoding="utf-8").splitlines()
        if line.strip() and not line.lstrip().startswith("#")
    }


def check_profile_inputs(source: Path, intermediates_root: Path, variant: str) -> None:
    lines = profile_lines(source)
    required = {
        "Lcom/mudlej/mjgallery/MjGalleryApplication;",
        "Lcom/mudlej/mjgallery/MainActivity;",
    }
    if not required.issubset(lines):
        raise ValueError(f"committed minimal baseline profile lacks required startup classes: {sorted(required - lines)}")
    text_stages = ("merged_art_profile", "combined_art_profile", "r8_art_profile")
    for stage in text_stages:
        candidates = sorted((intermediates_root / stage / variant).rglob("baseline-prof.txt"))
        if not candidates or not any(lines.issubset(profile_lines(candidate)) for candidate in candidates):
            raise ValueError(f"committed profile did not reach {stage} for {variant}")
    for stage, name in (
        ("binary_art_profile", "baseline.prof"),
        ("binary_art_profile_metadata", "baseline.profm"),
    ):
        candidates = sorted((intermediates_root / stage / variant).rglob(name))
        if not candidates or not all(candidate.stat().st_size > 0 for candidate in candidates):
            raise ValueError(f"compiled {stage} evidence is absent for {variant}")


def main() -> None:
    parser = argparse.ArgumentParser(description="Check native AGP baseline profile source and release APK consumption")
    parser.add_argument("--source", required=True, type=Path)
    parser.add_argument("--intermediates-root", required=True, type=Path)
    parser.add_argument("--search-root", required=True, type=Path)
    parser.add_argument("--variant", required=True)
    args = parser.parse_args()
    try:
        check_profile_inputs(args.source, args.intermediates_root, args.variant)
        apks = sorted(args.search_root.rglob("*.apk"))
        if not apks:
            raise ValueError(f"no release APK found below {args.search_root}")
        for apk in apks:
            with zipfile.ZipFile(apk) as archive:
                names = set(archive.namelist())
                if "assets/dexopt/baseline.prof" not in names or "assets/dexopt/baseline.profm" not in names:
                    raise ValueError(f"native AGP profile artifacts are absent from {apk}")
            print(f"baseline profile consumption passed: {apk}")
    except (OSError, ValueError, zipfile.BadZipFile) as error:
        print(f"baseline profile policy failed: {error}", file=sys.stderr)
        raise SystemExit(1)


if __name__ == "__main__":
    main()
