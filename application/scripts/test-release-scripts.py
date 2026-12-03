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
order = load("order-bundle-entries")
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


def with_signing_block(data: bytes, added: list[tuple[str, bytes]], padding: bytes = b"") -> bytes:
    archive = zip_entries.read(zipped(added))
    entries = [*zip_entries.read(data).entries, *archive.entries]
    joined = zip_entries.write(entries, zip_entries.read(data).end_record)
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
        self.assertEqual(Version("1.2.0", 30), release_build.parse_version(BUILD_FILE_TEXT.format(code=30, name="1.2.0")))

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
            released = tag_check.released_codes("v1.1.0", repository)
            self.assertEqual({"v1.0.0": 10, "v1.0.1": 20}, released)
            self.assertTrue(tag_check.tag_problems("v1.1.0", Version("1.1.0", 20), released))

    def test_an_unreadable_tag_fails(self):
        with tempfile.TemporaryDirectory() as directory:
            repository = Path(directory)
            self.git(repository, "init", "-q", "-b", "main")
            self.release(repository, "v0.9.0", "no version here\n")
            with self.assertRaises(tag_check.TagError):
                tag_check.released_codes("v1.0.0", repository)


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


class OrderBundleEntriesTest(unittest.TestCase):
    symbols = [f"{order.DEBUG_SYMBOLS}{abi}/lib{name}.so.sym" for abi in ABIS for name in ("a", "b")]

    def bundle(self, symbols: list[str], streamed: bool = False) -> bytes:
        files = [("BundleConfig.pb", b"config"), *[(name, name.encode()) for name in symbols],
                 ("base/dex/classes.dex", b"dex" * 100)]
        return zipped(files, streamed)

    def test_two_listing_orders_give_the_same_bytes(self):
        for streamed in (False, True):
            shuffled = self.symbols.copy()
            random.Random(7).shuffle(shuffled)
            first, second = order.ordered(self.bundle(self.symbols, streamed)), order.ordered(self.bundle(shuffled, streamed))
            self.assertEqual(first, second)
            self.assertEqual(first, order.ordered(first))

    def test_keeps_the_other_entries_and_every_byte(self):
        shuffled = list(reversed(self.symbols))
        result = order.ordered(self.bundle(shuffled, streamed=True))
        with zipfile.ZipFile(io.BytesIO(result)) as archive:
            self.assertIsNone(archive.testzip())
            names = archive.namelist()
            self.assertEqual(["BundleConfig.pb", *sorted(self.symbols), "base/dex/classes.dex"], names)
            self.assertEqual(b"dex" * 100, archive.read("base/dex/classes.dex"))

    def test_refuses_data_between_entries_and_directory(self):
        archive = zip_entries.read(self.bundle(self.symbols))
        data = self.bundle(self.symbols)
        gap = data[:archive.directory_start] + b"junk" + data[archive.directory_start:]
        gap = gap[:-zip_entries.END_SIZE + 16] + struct.pack("<I", archive.directory_start + 4) + gap[-2:]
        with self.assertRaises(ValueError):
            order.ordered(gap)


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
        entries = [(renamed.get(name) or ("base/" if name.startswith(("lib/", "assets/")) else "base/root/") + name, data)
                   for name, data in files.items() if data is not None]
        path = self.folder / "app.aab"
        path.write_bytes(zipped([*entries, ("base/manifest/AndroidManifest.xml", b"proto xml"),
                                 ("base/res/other-name.png", b"original name"), ("BundleConfig.pb", b"config")]))
        return path

    def test_accepts_the_same_payload(self):
        signing.check_bundle(self.universal, self.bundle())

    def test_refuses_any_differing_part(self):
        for changes in ({"classes.dex": b"other"}, {"lib/x86/libx.so": b"old native code"},
                        {"lib/arm64-v8a/libx.so": None}, {"assets/notes.txt": b"old"},
                        {"assets/dexopt/baseline.prof": b"old"}, {"DebugProbesKt.bin": None}):
            with self.subTest(changes=changes), self.assertRaises(signing.SigningError):
                signing.check_bundle(self.universal, self.bundle(changes))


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
