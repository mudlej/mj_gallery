#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 Mudlej
# SPDX-License-Identifier: GPL-3.0-or-later

from __future__ import annotations

from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[1]
IGNORED_NAMES = {
    ".cxx",
    ".git",
    ".gradle",
    ".kotlin",
    "__pycache__",
    "build",
}


def ignored_entries(_directory: str, names: list[str]) -> set[str]:
    return {name for name in names if name in IGNORED_NAMES}


def main() -> None:
    if len(sys.argv) != 2:
        raise SystemExit(f"usage: {Path(sys.argv[0]).name} <external-lock-file>")

    destination = Path(sys.argv[1]).resolve()
    if destination == ROOT or ROOT in destination.parents:
        raise SystemExit("release-control dependency lock must remain outside the repository")
    destination.parent.mkdir(parents=True, exist_ok=True)
    workspace = Path(
        tempfile.mkdtemp(prefix="release-lock-project-", dir=destination.parent),
    )
    project = workspace / "project"
    try:
        shutil.copytree(ROOT, project, ignore=ignored_entries)
        seed = (project / "src" / "app" / "gradle.lockfile").read_text(encoding="utf-8")
        destination.write_text(
            seed.replace("debugAndroidTest", "releaseAndroidTest"),
            encoding="utf-8",
        )
        result = subprocess.run(
            [
                str(project / "gradlew"),
                "-p",
                str(project),
                "--no-configuration-cache",
                "--dependency-verification=strict",
                "--write-locks",
                "--no-daemon",
                "--console=plain",
                "-PmjTestBuildType=release",
                f"-PmjReleaseControlLockFile={destination}",
                ":app:hiltAggregateDepsReleaseAndroidTest",
                ":app:dependencies",
                "--configuration",
                "releaseAndroidTestRuntimeClasspath",
            ],
            cwd=project,
            check=False,
        )
        if result.returncode != 0:
            destination.unlink(missing_ok=True)
            raise SystemExit(result.returncode)
        if destination.stat().st_size == 0:
            destination.unlink(missing_ok=True)
            raise SystemExit("generated release-control dependency lock is empty")
    finally:
        shutil.rmtree(workspace, ignore_errors=True)


if __name__ == "__main__":
    main()
