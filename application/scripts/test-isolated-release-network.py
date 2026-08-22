#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 Mudlej
# SPDX-License-Identifier: GPL-3.0-or-later

from __future__ import annotations

import importlib.util
import os
from pathlib import Path
import sys
import tempfile


ROOT = Path(__file__).resolve().parents[1]


def load_release_verifier():
    path = ROOT / "scripts/verify-isolated-release.py"
    spec = importlib.util.spec_from_file_location("isolated_release", path)
    if spec is None or spec.loader is None:
        raise RuntimeError(f"cannot load {path}")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def require_passed(label: str, result: tuple[bool, str]) -> None:
    passed, output = result
    if not passed:
        raise AssertionError(f"{label} failed unexpectedly: {output}")


def require_rejected(label: str, result: tuple[bool, str]) -> None:
    passed, output = result
    if passed:
        raise AssertionError(f"controlled network-boundary mutation passed: {label}")
    if "network denial proof failed" not in output:
        raise AssertionError(f"{label} failed for an unrelated reason: {output}")


def main() -> None:
    release = load_release_verifier()
    with tempfile.TemporaryDirectory(prefix="mj-release-network-test-") as temporary:
        root = Path(temporary)
        guard = root / "network-guard.py"
        guard.write_text(release.NETWORK_GUARD_PYTHON, encoding="utf-8")
        guard.chmod(0o700)
        environment = {
            **{name: value for name, value in os.environ.items() if name != "LD_PRELOAD"},
            "PYTHON_EXECUTABLE": sys.executable,
            "TMPDIR": str(root),
        }

        boundary = release.Boundary(
            [],
            guard,
            "seccomp",
            environment,
            "test kernel seccomp boundary",
            release.install_socket_seccomp_filter,
        )
        require_passed(
            "kernel seccomp direct-syscall, AF_UNIX, and descendant probes",
            release.boundary_probe(boundary, root),
        )

        no_kernel_filter = release.Boundary(
            [],
            guard,
            "seccomp",
            environment,
            "mutated userspace-only boundary",
        )
        require_rejected(
            "removing the child pre-exec kernel filter",
            release.boundary_probe(no_kernel_filter, root),
        )

        preload_only_environment = {**environment, "LD_PRELOAD": str(guard)}
        preload_only = release.Boundary(
            [],
            guard,
            "seccomp",
            preload_only_environment,
            "mutated LD_PRELOAD-only boundary",
        )
        require_rejected(
            "substituting LD_PRELOAD for kernel enforcement",
            release.boundary_probe(preload_only, root),
        )

    print("isolated release network boundary mutations failed as required")


if __name__ == "__main__":
    main()
