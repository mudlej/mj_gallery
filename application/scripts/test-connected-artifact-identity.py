#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 Mudlej
# SPDX-License-Identifier: GPL-3.0-or-later

from __future__ import annotations

import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
HELPERS = ROOT / "scripts/connected-artifact-identity.sh"

BASE_TREE = """N: android=http://schemas.android.com/apk/res/android
  E: manifest (line=2)
    A: package=\"com.mudlej.mjgallery.debug\" (Raw: \"com.mudlej.mjgallery.debug\")
      E: application (line=20)
"""

TEST_TREE = """N: android=http://schemas.android.com/apk/res/android
  E: manifest (line=2)
    A: package=\"com.mudlej.mjgallery.debug.test\" (Raw: \"com.mudlej.mjgallery.debug.test\")
      E: instrumentation (line=10)
        A: android:name(0x01010003)=\"androidx.test.runner.AndroidJUnitRunner\" (Raw: \"androidx.test.runner.AndroidJUnitRunner\")
        A: android:targetPackage(0x01010021)=\"com.mudlej.mjgallery.debug\" (Raw: \"com.mudlej.mjgallery.debug\")
      E: application (line=20)
"""

DIGEST = "0123456789abcdef" * 4


def shell(function: str, *arguments: str, path: str | None = None) -> subprocess.CompletedProcess[str]:
    environment = os.environ.copy()
    if path is not None:
        environment["PATH"] = path
    return subprocess.run(
        [
            "/usr/bin/bash",
            "-c",
            'source "$1"; function=$2; shift 2; "$function" "$@"',
            "identity-test",
            str(HELPERS),
            function,
            *arguments,
        ],
        cwd=ROOT,
        env=environment,
        check=False,
        capture_output=True,
        text=True,
    )


class ConnectedArtifactIdentityMutationTest(unittest.TestCase):
    def assert_passes(self, function: str, *arguments: str, path: str | None = None) -> str:
        result = shell(function, *arguments, path=path)
        self.assertEqual(0, result.returncode, result.stderr)
        return result.stdout

    def assert_rejected(self, label: str, function: str, *arguments: str) -> None:
        result = shell(function, *arguments)
        self.assertNotEqual(0, result.returncode, f"controlled mutation passed: {label}")

    def test_exact_application_and_test_manifest_contracts_pass(self) -> None:
        self.assert_passes(
            "connected_require_manifest_contract",
            BASE_TREE,
            "com.mudlej.mjgallery.debug",
            "",
            "",
        )
        self.assert_passes(
            "connected_require_manifest_contract",
            TEST_TREE,
            "com.mudlej.mjgallery.debug.test",
            "androidx.test.runner.AndroidJUnitRunner",
            "com.mudlej.mjgallery.debug",
        )

    def test_wrong_or_ambiguous_manifest_identity_is_rejected(self) -> None:
        mutations = {
            "wrong applicationId": TEST_TREE.replace(
                "com.mudlej.mjgallery.debug.test", "com.attacker.control", 1
            ),
            "wrong instrumentation target": TEST_TREE.replace(
                'android:targetPackage(0x01010021)=\"com.mudlej.mjgallery.debug\"',
                'android:targetPackage(0x01010021)=\"com.attacker.target\"',
            ),
            "wrong runner": TEST_TREE.replace(
                "androidx.test.runner.AndroidJUnitRunner", "com.attacker.Runner"
            ),
            "duplicate instrumentation": TEST_TREE.replace(
                "      E: application (line=20)",
                "      E: instrumentation (line=19)\n"
                '        A: android:name(0x01010003)=\"com.attacker.Runner\"\n'
                '        A: android:targetPackage(0x01010021)=\"com.mudlej.mjgallery.debug\"\n'
                "      E: application (line=20)",
            ),
            "duplicate package": TEST_TREE.replace(
                "      E: instrumentation (line=10)",
                '    A: package=\"com.attacker.second\"\n      E: instrumentation (line=10)',
            ),
            "missing target": TEST_TREE.replace(
                '        A: android:targetPackage(0x01010021)=\"com.mudlej.mjgallery.debug\" (Raw: \"com.mudlej.mjgallery.debug\")\n',
                "",
            ),
        }
        for label, tree in mutations.items():
            with self.subTest(label=label):
                self.assert_rejected(
                    label,
                    "connected_require_manifest_contract",
                    tree,
                    "com.mudlej.mjgallery.debug.test",
                    "androidx.test.runner.AndroidJUnitRunner",
                    "com.mudlej.mjgallery.debug",
                )

    def test_signer_parser_rejects_wrong_malformed_and_multiple_certificates(self) -> None:
        valid = f"Signer #1 certificate SHA-256 digest: {DIGEST}"
        output = self.assert_passes(
            "connected_parse_signer_digest", valid, "parsed"
        )
        self.assertEqual("", output)
        self.assert_passes("connected_require_signer_contract", valid, DIGEST)
        self.assert_rejected(
            "wrong expected signer",
            "connected_require_signer_contract",
            valid,
            "f" * 64,
        )
        for label, mutation in {
            "short digest": "Signer #1 certificate SHA-256 digest: 0123",
            "missing digest": "Verified",
            "multiple signers": valid + "\n" + valid.replace("#1", "#2"),
            "non-hex digest": valid[:-1] + "z",
        }.items():
            with self.subTest(label=label):
                self.assert_rejected(
                    label, "connected_parse_signer_digest", mutation, "parsed"
                )

    def test_installed_source_parser_requires_one_absolute_base_path(self) -> None:
        self.assert_passes(
            "connected_parse_pm_path",
            "package:/data/app/~~token==/com.mudlej.mjgallery.debug-token==/base.apk",
            "parsed",
        )
        for label, mutation in {
            "missing source": "",
            "relative source": "package:data/app/base.apk",
            "split source": "package:/data/app/base.apk\npackage:/data/app/split.apk",
            "shell text": "package:/data/app/base.apk;id",
        }.items():
            with self.subTest(label=label):
                self.assert_rejected(label, "connected_parse_pm_path", mutation, "parsed")

    def test_package_inventory_rejects_malformed_or_duplicate_actual_identities(self) -> None:
        self.assert_passes(
            "connected_parse_package_list",
            "package:com.mudlej.mjgallery.debug\npackage:com.mudlej.mjgallery.debug.test",
            "parsed",
        )
        for label, mutation in {
            "unparseable row": "warning\npackage:com.mudlej.mjgallery.debug",
            "duplicate actual identity": "package:com.attacker.app\npackage:com.attacker.app",
            "shell metacharacter": "package:com.attacker.app;id",
        }.items():
            with self.subTest(label=label):
                self.assert_rejected(
                    label, "connected_parse_package_list", mutation, "parsed"
                )
        before = "package:com.vendor.existing"
        self.assert_passes(
            "connected_install_delta",
            before,
            before + "\npackage:com.mudlej.mjgallery.debug",
            "com.mudlej.mjgallery.debug",
            "additions",
        )
        self.assert_passes(
            "connected_install_delta",
            before,
            before,
            "com.mudlej.mjgallery.debug",
            "additions",
        )
        self.assert_rejected(
            "unexpected installed package",
            "connected_install_delta",
            before,
            before + "\npackage:com.attacker.unintended",
            "com.mudlej.mjgallery.debug",
            "additions",
        )

    def test_sdk_tool_resolution_ignores_path_shims_and_rejects_nonabsolute_roots(self) -> None:
        with tempfile.TemporaryDirectory(prefix="mj-identity-tools-") as temporary:
            root = Path(temporary)
            sdk_adb = root / "sdk/platform-tools/adb"
            shim_adb = root / "shim/adb"
            sdk_adb.parent.mkdir(parents=True)
            shim_adb.parent.mkdir()
            sdk_adb.write_text("#!/bin/sh\nexit 0\n", encoding="utf-8")
            shim_adb.write_text("#!/bin/sh\nexit 99\n", encoding="utf-8")
            sdk_adb.chmod(0o700)
            shim_adb.chmod(0o700)
            resolved = self.assert_passes(
                "connected_resolve_sdk_tool",
                str(root / "sdk"),
                "platform-tools/adb",
                path=str(shim_adb.parent),
            )
            self.assertEqual(f"{sdk_adb}\n", resolved)
            self.assert_rejected(
                "relative SDK root",
                "connected_resolve_sdk_tool",
                "sdk",
                "platform-tools/adb",
            )
            self.assert_rejected(
                "traversal outside SDK",
                "connected_resolve_sdk_tool",
                str(root / "sdk"),
                "../shim/adb",
            )


if __name__ == "__main__":
    unittest.main()
