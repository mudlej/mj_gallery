#!/usr/bin/env python3
from __future__ import annotations

import importlib.util
import io
import random
import re
import struct
import subprocess
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

import bundle_content
import release_build
import zip_entries
from release_build import ABIS, BUILD_FILE, Version

SCRIPTS = Path(__file__).resolve().parent


def load(name: str):
    spec = importlib.util.spec_from_file_location(name.replace("-", "_"), SCRIPTS / f"{name}.py")
    module = importlib.util.module_from_spec(spec)
    sys.modules[spec.name] = module
    spec.loader.exec_module(module)
    return module


tag_check = load("check-release-tag")
notes = load("store-notes")
signing = load("sign-release")
staging = load("stage-unsigned")

BUILD_FILE_TEXT = '        versionCode = {code}\n        versionName = "{name}"\n'


class Unseekable(io.RawIOBase):
    def __init__(self) -> None:
        self.data = bytearray()

    def writable(self) -> bool:
        return True

    def write(self, chunk) -> int:
        self.data += chunk
        return len(chunk)


def zipped(files: list[tuple[str, bytes]], streamed: bool = False) -> bytes:
    target = Unseekable() if streamed else io.BytesIO()
    with zipfile.ZipFile(target, "w") as archive:
        for name, data in files:
            info = zipfile.ZipInfo(name, date_time=(2026, 1, 1, 0, 0, 0))
            info.compress_type = zipfile.ZIP_DEFLATED if name.endswith(".dex") else zipfile.ZIP_STORED
            archive.writestr(info, data)
    return bytes(target.data if streamed else target.getvalue())


def rebuilt(entries, end_record: bytes) -> bytes:
    body, directory = bytearray(), bytearray()
    for entry in entries:
        directory += entry.central[:42] + struct.pack("<I", len(body)) + entry.central[46:]
        body += entry.local
    return bytes(body + directory + end_record[:8] + struct.pack("<HHII", len(entries), len(entries),
                                                                   len(directory), len(body)) + end_record[20:])


def with_signing_block(data: bytes, added: list[tuple[str, bytes]], padding: bytes = b"") -> bytes:
    archive = zip_entries.read(zipped(added))
    entries = [*zip_entries.read(data).entries, *archive.entries]
    joined = rebuilt(entries, zip_entries.read(data).end_record)
    signed = zip_entries.read(joined)
    pairs = struct.pack("<Q", 12) + struct.pack("<I", 0x7109871A) + b"signature"[:8]
    size = len(pairs) + 8 + 16
    block = padding + struct.pack("<Q", size) + pairs + struct.pack("<Q", size) + b"APK Sig Block 42"
    directory = joined[signed.directory_start:]
    end = directory[-zip_entries.END_SIZE:]
    end = end[:16] + struct.pack("<I", signed.directory_start + len(block)) + end[20:]
    return joined[:signed.directory_start] + block + directory[:-zip_entries.END_SIZE] + end


class ReleaseBuildTest(unittest.TestCase):
    def test_reads_the_version(self):
        parsed = release_build.parse_version(BUILD_FILE_TEXT.format(code=30, name="1.2.0"))
        self.assertEqual(Version("1.2.0", 30), parsed)

    def test_refuses_a_build_file_without_one_version(self):
        with self.assertRaises(ValueError):
            release_build.parse_version("versionCode = 10\n")
        with self.assertRaises(ValueError):
            release_build.parse_version(BUILD_FILE_TEXT.format(code=10, name="1") * 2)

    def test_abi_codes_follow_the_base_code(self):
        self.assertEqual([21, 22, 23, 24], Version("1.0.1", 20).abi_codes)

    def test_abis_match_the_gradle_build(self):
        listed = re.search(r"val releaseAbis = listOf\(([^)]*)\)", BUILD_FILE.read_text(encoding="utf-8"))
        self.assertEqual(ABIS, tuple(re.findall(r'"([^"]+)"', listed.group(1))))

    def test_asset_names(self):
        names = list(release_build.unsigned_assets("1.0.1", Path("out")))
        self.assertEqual(["MJ-Gallery-v1.0.1-universal-unsigned.apk",
                          *[f"MJ-Gallery-v1.0.1-{abi}-unsigned.apk" for abi in ABIS],
                          "MJ-Gallery-v1.0.1-unsigned.aab"], names)


class ReleaseTagTest(unittest.TestCase):
    def test_a_good_tag_has_no_problems(self):
        self.assertEqual([], tag_check.tag_problems("v1.0.1", Version("1.0.1", 20), {"v1.0.0": 10}))

    def test_the_first_tag_needs_no_earlier_one(self):
        self.assertEqual([], tag_check.tag_problems("v1.0.0", Version("1.0.0", 10), {}))

    def test_each_rule(self):
        self.assertIn("does not match", tag_check.tag_problems("v1.0.2", Version("1.0.1", 20), {})[0])
        self.assertIn("multiple of 10", tag_check.tag_problems("v1.0.1", Version("1.0.1", 11), {})[0])
        problems = tag_check.tag_problems("v1.1.0", Version("1.1.0", 20), {"v1.0.0": 10, "v1.0.1": 20})
        self.assertEqual(["the version code 20 is not above 20 of v1.0.1"], problems)

    def git(self, repository: Path, *arguments: str) -> None:
        subprocess.run(["git", "-C", str(repository), "-c", "user.name=t", "-c", "user.email=t@t", *arguments],
                       check=True, capture_output=True)

    def release(self, repository: Path, tag: str, text: str) -> None:
        build_file = repository / release_build.BUILD_FILE_IN_GIT
        build_file.parent.mkdir(parents=True, exist_ok=True)
        build_file.write_text(text, encoding="utf-8")
        self.git(repository, "add", "-A")
        self.git(repository, "commit", "-qm", tag)
        self.git(repository, "tag", tag)

    def test_reads_every_tag_including_other_branches(self):
        with tempfile.TemporaryDirectory() as directory:
            repository = Path(directory)
            self.git(repository, "init", "-q", "-b", "main")
            self.release(repository, "v1.0.0", BUILD_FILE_TEXT.format(code=10, name="1.0.0"))
            self.git(repository, "switch", "-qc", "maintenance")
            self.release(repository, "v1.0.1", BUILD_FILE_TEXT.format(code=20, name="1.0.1"))
            self.git(repository, "switch", "-q", "main")
            self.release(repository, "v1.1.0", BUILD_FILE_TEXT.format(code=20, name="1.1.0"))
            versions = release_build.released_versions(repository, besides="v1.1.0")
            self.assertEqual({"v1.0.0": Version("1.0.0", 10), "v1.0.1": Version("1.0.1", 20)}, versions)
            released = {tag: version.code for tag, version in versions.items()}
            self.assertTrue(tag_check.tag_problems("v1.1.0", Version("1.1.0", 20), released))

    def test_an_unreadable_tag_fails(self):
        with tempfile.TemporaryDirectory() as directory:
            repository = Path(directory)
            self.git(repository, "init", "-q", "-b", "main")
            self.release(repository, "v0.9.0", "no version here\n")
            with self.assertRaisesRegex(ValueError, "v0.9.0"):
                release_build.released_versions(repository, besides="v1.0.0")


class StoreNotesTest(unittest.TestCase):
    version = Version("1.0.1", 20)

    def setUp(self) -> None:
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.metadata = Path(temporary.name)

    def note(self, locale: str, code: int, data: bytes) -> Path:
        path = self.metadata / locale / "changelogs" / f"{code}.txt"
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(data)
        return path

    def test_copies_every_locale_then_passes(self):
        self.note("en-US", 20, b"New things\n")
        self.note("ar", 20, "جديد\n".encode())
        self.assertEqual(8, len(notes.copy_notes(self.version, self.metadata)))
        self.assertEqual([], notes.note_problems(self.version, self.metadata))
        self.assertEqual([], notes.copy_notes(self.version, self.metadata))

    def test_english_is_required(self):
        self.note("ar", 20, b"x")
        notes.copy_notes(self.version, self.metadata)
        self.assertEqual(["no en-US/changelogs/20.txt"], notes.note_problems(self.version, self.metadata))

    def test_length_limits(self):
        self.note("en-US", 20, b" \n")
        self.note("ar", 20, b"x" * 501)
        notes.copy_notes(self.version, self.metadata)
        problems = notes.note_problems(self.version, self.metadata)
        self.assertEqual(2, len(problems))
        self.assertTrue(all("the stores take 1 to 500" in problem for problem in problems))

    def test_a_copy_must_match_byte_for_byte(self):
        self.note("en-US", 20, b"Line\n")
        notes.copy_notes(self.version, self.metadata)
        self.note("en-US", 22, b"Line\r\n")
        self.assertEqual(["en-US/changelogs/22.txt is missing or differs from 20.txt"],
                         notes.note_problems(self.version, self.metadata))

    def test_a_copy_without_its_note_is_reported(self):
        self.note("en-US", 20, b"x")
        notes.copy_notes(self.version, self.metadata)
        self.note("ar", 23, b"old")
        self.assertEqual(["ar/changelogs/23.txt has no 20.txt to copy"],
                         notes.note_problems(self.version, self.metadata))


class ZipEntriesTest(unittest.TestCase):
    files = [("a.txt", b"a" * 40), ("classes.dex", b"dex" * 100), ("b/c.bin", b"c")]

    def test_reads_entries_with_and_without_data_descriptors(self):
        for streamed in (False, True):
            data = zipped(self.files, streamed)
            archive = zip_entries.read(data)
            self.assertEqual(["a.txt", "classes.dex", "b/c.bin"], [entry.name for entry in archive.entries])
            self.assertEqual(archive.directory_start, archive.entries_end)
            self.assertEqual(data, rebuilt(archive.entries, archive.end_record))

    def test_refuses_data_that_is_not_a_zip(self):
        with self.assertRaises(ValueError):
            zip_entries.read(b"not a zip")


class SignatureOnlyTest(unittest.TestCase):
    unsigned = zipped([("AndroidManifest.xml", b"manifest"), ("classes.dex", b"dex" * 50), ("res/a.png", b"png")])
    signature = [("META-INF/KEY0.SF", b"sf"), ("META-INF/KEY0.RSA", b"rsa"), ("META-INF/MANIFEST.MF", b"mf")]

    def test_accepts_the_unsigned_apk_plus_its_signature(self):
        self.assertTrue(signing.only_signature_added(self.unsigned, with_signing_block(self.unsigned, self.signature)))

    def test_accepts_zero_padding_before_the_block(self):
        signed = with_signing_block(self.unsigned, self.signature, bytes(808))
        self.assertTrue(signing.only_signature_added(self.unsigned, signed))

    def test_refuses_other_bytes_before_the_block(self):
        signed = with_signing_block(self.unsigned, self.signature, b"x" * 8)
        self.assertFalse(signing.only_signature_added(self.unsigned, signed))

    def test_refuses_a_changed_entry(self):
        changed = zipped([("AndroidManifest.xml", b"manifest"), ("classes.dex", b"dex" * 51), ("res/a.png", b"png")])
        self.assertFalse(signing.only_signature_added(self.unsigned, with_signing_block(changed, self.signature)))

    def test_refuses_an_added_file_outside_meta_inf(self):
        signed = with_signing_block(self.unsigned, [*self.signature, ("assets/extra", b"x")])
        self.assertFalse(signing.only_signature_added(self.unsigned, signed))

    def test_refuses_a_file_without_a_signing_block(self):
        self.assertFalse(signing.only_signature_added(self.unsigned, self.unsigned))


class BundleCheckTest(unittest.TestCase):
    payload = [("classes.dex", b"dex"), *[(f"lib/{abi}/libx.so", abi.encode()) for abi in ABIS],
               ("assets/notes.txt", b"notes"), ("assets/dexopt/baseline.prof", b"profile"),
               ("DebugProbesKt.bin", b"probes"), ("META-INF/x.version", b"1")]

    def setUp(self) -> None:
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.folder = Path(temporary.name)
        self.universal = self.folder / "universal.apk"
        self.universal.write_bytes(zipped([*self.payload, ("AndroidManifest.xml", b"binary xml"),
                                           ("resources.arsc", b"table"), ("res/a.png", b"shrunk name")]))

    def bundle(self, changes: dict[str, bytes | None] | None = None) -> Path:
        files = dict(self.payload) | (changes or {})
        renamed = {"classes.dex": "base/dex/classes.dex", "assets/dexopt/baseline.prof":
                   "BUNDLE-METADATA/com.android.tools.build.profiles/baseline.prof"}
        folder = lambda name: "base/" if name.startswith(("lib/", "assets/")) else "base/root/"
        entries = [(renamed.get(name) or folder(name) + name, data) for name, data in files.items() if data is not None]
        path = self.folder / "app.aab"
        path.write_bytes(zipped([*entries, ("base/manifest/AndroidManifest.xml", b"proto xml"),
                                 ("base/res/other-name.png", b"original name"), ("BundleConfig.pb", b"config")]))
        return path

    def test_accepts_the_same_payload(self):
        self.assertEqual([], bundle_content.payload_differences(self.universal, self.bundle()))

    def test_refuses_any_differing_part(self):
        for changes in ({"classes.dex": b"other"}, {"lib/x86/libx.so": b"old native code"},
                        {"lib/arm64-v8a/libx.so": None}, {"assets/notes.txt": b"old"},
                        {"assets/dexopt/baseline.prof": b"old"}, {"DebugProbesKt.bin": None}):
            with self.subTest(changes=changes):
                self.assertTrue(bundle_content.payload_differences(self.universal, self.bundle(changes)))


class BundleManifestTest(unittest.TestCase):
    def test_resource_paths_do_not_count(self):
        apk = "package: name='a' versionCode='20'\napplication: label='MJ' icon='res/NL.xml'\n"
        bundled = apk.replace("res/NL.xml", "res/mipmap-anydpi-v33/mj_launcher.xml")
        self.assertEqual(bundle_content.comparable_badging(apk), bundle_content.comparable_badging(bundled))
        other_version = bundle_content.comparable_badging(bundled.replace("20", "30"))
        self.assertNotEqual(bundle_content.comparable_badging(apk), other_version)

    def test_the_base_module_is_laid_out_as_an_apk(self):
        with tempfile.TemporaryDirectory() as directory:
            candidate = Path(directory) / "app.aab"
            candidate.write_bytes(zipped([("base/manifest/AndroidManifest.xml", b"m"), ("base/resources.pb", b"r"),
                                          ("base/dex/classes.dex", b"d"), ("BundleConfig.pb", b"c")]))
            module = bundle_content.base_module_apk(candidate, Path(directory) / "base.apk")
            with zipfile.ZipFile(module) as archive:
                self.assertEqual(["AndroidManifest.xml", "resources.pb", "dex/classes.dex"], archive.namelist())


class BundleDifferencesTest(unittest.TestCase):
    header = [b"# compiler: R8", b"# pg_map_id: 1"]

    def setUp(self) -> None:
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.folder = Path(temporary.name)

    def bundle(self, name: str, mapping: list[bytes], resources: bytes = b"table", extra: bytes = b"x") -> Path:
        path = self.folder / name
        path.write_bytes(zipped([("base/dex/classes.dex", b"dex"), ("base/assets/a", extra),
                                 (bundle_content.RESOURCE_TABLE, resources),
                                 (bundle_content.MAPPING, b"\n".join(mapping))]))
        return path

    def table(self, bundle: Path) -> str:
        with zipfile.ZipFile(bundle) as archive:
            return re.sub(r" src=\S+", "", archive.read(bundle_content.RESOURCE_TABLE).decode())

    def test_machine_dependent_metadata_does_not_count(self):
        first = self.bundle("one.aab", [*self.header, b"# pg_map_hash: SHA-256 aa", b"A -> a:", b"B -> b:"],
                            b"string x src=/home/one/.gradle/a.xml")
        second = self.bundle("two.aab", [*self.header, b"# pg_map_hash: SHA-256 bb", b"B -> b:", b"A -> a:"],
                             b"string x src=/opt/gradle-home/a.xml")
        self.assertEqual([], bundle_content.bundle_differences(first, second, self.table))

    def test_reports_real_differences(self):
        mapping = [*self.header, b"A -> a:"]
        first = self.bundle("one.aab", mapping)
        changed_asset = self.bundle("two.aab", mapping, extra=b"y")
        self.assertEqual(["base/assets/a"], bundle_content.bundle_differences(first, changed_asset, self.table))
        self.assertEqual([bundle_content.MAPPING],
                         bundle_content.bundle_differences(first, self.bundle("three.aab", [*self.header, b"A -> b:"]),
                                                           self.table))
        changed_table = self.bundle("four.aab", mapping, b"other")
        self.assertEqual([bundle_content.RESOURCE_TABLE],
                         bundle_content.bundle_differences(first, changed_table, self.table))


class JarSignersTest(unittest.TestCase):
    certificate = "Certificate #{n}:\nOwner: CN={n}\nCertificate fingerprints:\n\t SHA1: AA\n\t SHA256: {digest}\n"

    def fingerprint(self, byte: str) -> str:
        return ":".join([byte] * 32)

    def test_reads_the_leaf_of_a_chain_as_one_signer(self):
        output = ("Signer #1:\n" + self.certificate.format(n=1, digest=self.fingerprint("AB"))
                  + self.certificate.format(n=2, digest=self.fingerprint("CD")))
        self.assertEqual(["ab" * 32], signing.jar_signers(output))

    def test_counts_every_signer(self):
        output = "".join(f"Signer #{n}:\n" + self.certificate.format(n=1, digest=self.fingerprint(byte))
                         for n, byte in ((1, "AB"), (2, "CD")))
        self.assertEqual(["ab" * 32, "cd" * 32], signing.jar_signers(output))

    def test_an_unsigned_jar_has_no_signers(self):
        self.assertEqual([], signing.jar_signers("Not a signed jar file\n"))


class StageTest(unittest.TestCase):
    def test_stages_every_file_with_sums(self):
        with tempfile.TemporaryDirectory() as directory:
            outputs, target = Path(directory) / "outputs", Path(directory) / "dist"
            for name, path in release_build.unsigned_assets("1.0.1", outputs).items():
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_bytes(name.encode())
            lines = staging.stage(target, "1.0.1", outputs)
            self.assertEqual(6, len(lines))
            self.assertEqual(sorted([*release_build.unsigned_assets("1.0.1", outputs), staging.SUMS]),
                             sorted(path.name for path in target.iterdir()))

    def test_a_missing_file_fails(self):
        with tempfile.TemporaryDirectory() as directory:
            with self.assertRaises(FileNotFoundError):
                staging.stage(Path(directory) / "dist", "1.0.1", Path(directory) / "outputs")


if __name__ == "__main__":
    unittest.main()
