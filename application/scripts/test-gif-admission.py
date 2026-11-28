#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 Mudlej
# SPDX-License-Identifier: GPL-3.0-or-later


import copy
import importlib.util
import json
from pathlib import Path
import shutil
import struct
import tempfile
import unittest
import zipfile

ROOT = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location("gif_admission", ROOT / "scripts/check-gif-admission.py")
if spec is None or spec.loader is None:
    raise RuntimeError("cannot load GIF admission checker")
admission = importlib.util.module_from_spec(spec)
spec.loader.exec_module(admission)
supply = admission.supply


class GifAdmissionTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory(prefix="mj-gif-policy-")
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        for relative in (
            "supply-chain/native-sources.json", "supply-chain/native-runtime-allowlist.txt",
            "supply-chain/license-policy.tsv",
            "supply-chain/android-gif-drawable/BUILDING.md", "supply-chain/license-texts/android-gif-drawable.txt",
            "gradle/verification-metadata.xml", "gradle/libs.versions.toml",
        ):
            target = self.root / relative
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(ROOT / relative, target)
        self.gif = next(item for item in json.loads(
            (self.root / "supply-chain/native-sources.json").read_text()
        )["components"] if item["name"] == "android-gif-drawable")

    def test_reviewed_pins_pass(self):
        supply.check_catalog(self.root)
        supply.check_gif_source(self.root, self.gif)

    def test_source_and_build_mutations_fail(self):
        for field, value in (
            ("version", "1.2.33"), ("sourceRevision", "0" * 40), ("sha256", "0" * 64),
            ("sourceUrl", "https://example.invalid/source"), ("patches", ["unreviewed.patch"]),
            ("android", {**self.gif["android"], "ndk": "28.2.13676358"}),
            ("android", {**self.gif["android"], "abis": ["arm64-v8a"]}),
            ("android", {**self.gif["android"], "maxPageSize": 4096}),
            ("runtimeDependency", {**self.gif["runtimeDependency"], "sha256": "0" * 64}),
            ("nativeLibraries", {}),
            ("artifactSha256", "0" * 64),
        ):
            with self.subTest(field=field, value=value):
                changed = copy.deepcopy(self.gif)
                changed[field] = value
                with self.assertRaises(supply.PolicyError):
                    supply.check_gif_source(self.root, changed)

    def test_bundled_license_body_is_required(self):
        (self.root / self.gif["copying"]).write_text("MIT\nGIFLIB\n")
        with self.assertRaisesRegex(supply.PolicyError, "license/notice"):
            supply.check_gif_source(self.root, self.gif)

    def test_native_allowlist_must_match_provenance(self):
        path = self.root / "supply-chain/native-runtime-allowlist.txt"
        digest = next(iter(self.gif["nativeLibraries"].values()))
        path.write_text(path.read_text().replace(digest, "0" * 64))
        with self.assertRaisesRegex(supply.PolicyError, "allowlist/provenance"):
            supply.check_gif_source(self.root, self.gif)

    def test_generic_mit_text_cannot_replace_bundled_notices(self):
        path = self.root / "supply-chain/license-policy.tsv"
        path.write_text(path.read_text().replace("supply-chain/license-texts/android-gif-drawable.txt", "supply-chain/license-texts/MIT.txt"))
        with self.assertRaisesRegex(supply.PolicyError, "notice routing"):
            supply.check_gif_source(self.root, self.gif)

    def test_bootstrap_does_not_require_generated_checksums(self):
        (self.root / "gradle/verification-metadata.xml").unlink()
        supply.check_gif_source(self.root, self.gif, require_generated=False)

    def test_missing_aar_verification_fails(self):
        path = self.root / "gradle/verification-metadata.xml"
        path.write_text(path.read_text().replace(self.gif["artifactSha256"], "0" * 64))
        with self.assertRaisesRegex(supply.PolicyError, "AAR verification"):
            supply.check_gif_source(self.root, self.gif)

    def test_duplicate_gif_and_network_decoders_are_rejected(self):
        path = self.root / "gradle/libs.versions.toml"
        original = path.read_text()
        for artifact in ("coil-gif", "coil-network-okhttp"):
            with self.subTest(artifact=artifact):
                path.write_text(original.replace(
                    "[libraries]", f'[libraries]\nforbidden = {{ module = "io.coil-kt.coil3:{artifact}", version.ref = "coil" }}'
                ))
                with self.assertRaisesRegex(supply.PolicyError, "prohibited"):
                    supply.check_catalog(self.root)

    def test_missing_native_payload_fails(self):
        path = self.root / "missing.aar"
        with zipfile.ZipFile(path, "w") as archive:
            archive.writestr("AndroidManifest.xml", "<manifest><uses-sdk/></manifest>")
        with self.assertRaisesRegex(supply.PolicyError, "missing GIF ABI"):
            admission.inspect_payload(path, self.gif)

    def test_payload_rejects_wrong_hash_unexpected_elf_and_permissions(self):
        path = self.root / "bad.aar"
        cases = (
            ("jni/arm64-v8a/libpl_droidsonroids_gif.so", b"bad", self.gif, "checksum"),
            ("assets/hidden", b"\x7fELFbad", self.gif, "unexpected"),
            ("AndroidManifest.xml", b"<manifest><uses-sdk/><uses-permission/></manifest>", {}, "manifest"),
        )
        for name, data, component, error in cases:
            with self.subTest(name=name):
                with zipfile.ZipFile(path, "w") as archive:
                    archive.writestr(name, data)
                with self.assertRaisesRegex(supply.PolicyError, error):
                    admission.inspect_payload(path, component)

    def test_all_four_elf_abis_and_16k_alignment(self):
        for abi, elf_class, machine in (("arm64-v8a", 2, 183), ("armeabi-v7a", 1, 40), ("x86", 1, 3), ("x86_64", 2, 62)):
            with self.subTest(abi=abi):
                data = bytearray(128)
                data[:7] = b"\x7fELF" + bytes((elf_class, 1, 1))
                struct.pack_into("<H", data, 18, machine)
                struct.pack_into("<Q" if elf_class == 2 else "<I", data, 32 if elf_class == 2 else 28, 64)
                struct.pack_into("<H", data, 54 if elf_class == 2 else 42, 56 if elf_class == 2 else 32)
                struct.pack_into("<H", data, 56 if elf_class == 2 else 44, 1)
                struct.pack_into("<I", data, 64, 1)
                fmt, offset = ("<Q", 112) if elf_class == 2 else ("<I", 92)
                struct.pack_into(fmt, data, offset, 16384)
                name = f"lib/{abi}/libpl_droidsonroids_gif.so"
                admission.apk.inspect_elf(name, data)
                struct.pack_into(fmt, data, offset, 4096)
                with self.assertRaisesRegex(admission.apk.ApkPolicyError, "16-KiB"):
                    admission.apk.inspect_elf(name, data)
                struct.pack_into(fmt, data, offset, 16384)
                struct.pack_into("<H", data, 18, 0)
                with self.assertRaisesRegex(admission.apk.ApkPolicyError, "class/machine"):
                    admission.apk.inspect_elf(name, data)


if __name__ == "__main__":
    unittest.main()
