#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 Mudlej
# SPDX-License-Identifier: GPL-3.0-or-later

import importlib.util
import io
from pathlib import Path
import shutil
import tarfile
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location("libwebp_source", ROOT / "scripts/libwebp-source.py")
if spec is None or spec.loader is None:
    raise RuntimeError("cannot load the libwebp source script")
source = importlib.util.module_from_spec(spec)
spec.loader.exec_module(source)

FILES = {
    "src/webp/decode.h": (b"decode\n", 0o644),
    "build.gradle": (b"repositories {}\n", 0o644),
    "gradlew": (b"#!/bin/sh\n", 0o755),
    "gradlew.bat": (b"@echo off\n", 0o644),
    "gradle/wrapper/gradle-wrapper.jar": (b"PK\x03\x04", 0o644),
}


class LibwebpSourceTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory(prefix="mj-libwebp-test-")
        self.addCleanup(temporary.cleanup)
        self.work = Path(temporary.name)
        self.archive = self.work / "libwebp-1.6.0.tar.gz"
        with tarfile.open(self.archive, "w:gz") as archive:
            for name, (data, mode) in FILES.items():
                member = tarfile.TarInfo(f"{source.ROOT}/{name}")
                member.size = len(data)
                member.mode = mode
                archive.addfile(member, io.BytesIO(data))
        original = source.SHA256
        source.SHA256 = source.digest(self.archive)
        self.addCleanup(setattr, source, "SHA256", original)
        self.tree = self.work / source.ROOT
        source.extract(self.archive, self.tree)

    def verify(self):
        source.verify(self.archive, self.tree)

    def test_unmodified_tree_passes(self):
        self.verify()

    def test_files_the_fdroid_scanner_deletes_may_be_missing(self):
        for name in ("gradlew", "gradlew.bat", "gradle/wrapper/gradle-wrapper.jar"):
            (self.tree / name).unlink()
        self.verify()

    def test_missing_source_file_fails(self):
        (self.tree / "src/webp/decode.h").unlink()
        with self.assertRaisesRegex(SystemExit, "missing=\\['src/webp/decode.h'\\]"):
            self.verify()

    def test_changed_wrapper_fails(self):
        (self.tree / "gradlew").write_bytes(b"#!/bin/sh\necho changed\n")
        with self.assertRaisesRegex(SystemExit, "changed=\\['gradlew'\\]"):
            self.verify()

    def test_added_file_fails(self):
        (self.tree / "gradle/wrapper/gradlew").write_bytes(b"extra")
        with self.assertRaisesRegex(SystemExit, "added=\\['gradle/wrapper/gradlew'\\]"):
            self.verify()

    def test_missing_directory_fails(self):
        shutil.rmtree(self.tree / "gradle")
        with self.assertRaisesRegex(SystemExit, "missing=\\['gradle', 'gradle/wrapper'\\]"):
            self.verify()


if __name__ == "__main__":
    unittest.main()
