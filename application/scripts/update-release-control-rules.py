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
RULES = ROOT / "src/app/release-control-rules.pro"


def main() -> int:
    subprocess.run(["bash", str(ROOT.parent / "harness/scripts/check-android-environment.sh"), "build"], check=True)
    workspace = Path(tempfile.mkdtemp(prefix="mj-release-control-rules-"))
    try:
        lock = workspace / "release-control.lockfile"
        subprocess.run([sys.executable, str(ROOT / "scripts/generate-release-control-lock.py"), str(lock)], check=True)
        before = RULES.read_bytes() if RULES.is_file() else b""
        subprocess.run([
            str(ROOT / "gradlew"), "-p", str(ROOT), ":app:checkReleaseControlRules",
            "-PmjTestBuildType=release", f"-PmjReleaseControlLockFile={lock}", "-PmjUpdateReleaseControlRules",
            "--no-configuration-cache", "--dependency-verification", "strict", "--stacktrace",
        ], check=True, stdin=subprocess.DEVNULL)
        changed = RULES.read_bytes() != before
        print(f"{RULES.relative_to(ROOT.parent)} {'updated; build the release again' if changed else 'already current'}")
        return 0
    except subprocess.CalledProcessError as error:
        print(f"release-control-rules: {Path(str(error.cmd[0])).name} failed with exit status {error.returncode}", file=sys.stderr)
        return 1
    finally:
        shutil.rmtree(workspace, ignore_errors=True)


if __name__ == "__main__":
    raise SystemExit(main())
