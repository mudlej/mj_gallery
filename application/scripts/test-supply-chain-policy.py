#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 Mudlej
# SPDX-License-Identifier: GPL-3.0-or-later

from __future__ import annotations

import argparse
import importlib.util
import json
import os
from pathlib import Path
import shutil
import re
import struct
import subprocess
import sys
import tempfile
import textwrap
import zipfile
from unittest import mock

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "scripts"))


def load(name: str, path: Path):
    spec = importlib.util.spec_from_file_location(name, path)
    if spec is None or spec.loader is None:
        raise RuntimeError(f"cannot load {path}")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


supply = load("supply_policy", ROOT / "scripts/check-supply-chain-policy.py")
manifest = load("manifest_policy", ROOT / "scripts/check_merged_manifest_policy.py")
apk_policy = load("apk_policy", ROOT / "scripts/check-apk-policy.py")
profile = load("profile_policy", ROOT / "scripts/check-baseline-profile.py")
release_verifier = load("isolated_release_policy", ROOT / "scripts/verify-isolated-release.py")
toolchain = load("toolchain_manifest", ROOT / "scripts/update-toolchain-manifest.py")


def must_fail(label: str, action, expected, message: str | None = None) -> None:
    try:
        action()
    except expected as error:
        if message is not None and message not in str(error):
            raise AssertionError(f"{label} failed with wrong policy error: {error}") from error
        return
    raise AssertionError(f"controlled mutation unexpectedly passed: {label}")

DEPENDENCY_INPUT_TASKS = (
    ":app:assembleDebug",
    ":app:assembleDebugAndroidTest",
    ":app:assembleBenchmark",
    ":app:assembleRelease",
    ":benchmark:assembleBenchmark",
    ":preferences:assembleDebugAndroidTest",
    ":diagnostics:assembleDebugAndroidTest",
    ":library:assembleDebugAndroidTest",
    ":media:assembleDebugAndroidTest",
    ":feature:browse:assembleDebugAndroidTest",
    ":feature:settings:assembleDebugAndroidTest",
    ":app:testDebugUnitTest",
    ":domain:testDebugUnitTest",
    ":preferences:testDebugUnitTest",
    ":diagnostics:testDebugUnitTest",
    ":library:testDebugUnitTest",
    ":media:testDebugUnitTest",
    ":design:testDebugUnitTest",
    ":feature:browse:testDebugUnitTest",
    ":feature:viewer:testDebugUnitTest",
    ":feature:memories:testDebugUnitTest",
    ":feature:editor:testDebugUnitTest",
    ":feature:settings:testDebugUnitTest",
    ":app:lintDebug",
    ":domain:lintDebug",
    ":preferences:lintDebug",
    ":diagnostics:lintDebug",
    ":library:lintDebug",
    ":media:lintDebug",
    ":design:lintDebug",
    ":feature:browse:lintDebug",
    ":feature:viewer:lintDebug",
    ":feature:memories:lintDebug",
    ":feature:editor:lintDebug",
    ":feature:settings:lintDebug",
)


def run_strict_lifecycle(project_root: Path) -> subprocess.CompletedProcess[str]:
    return subprocess.run(
        [
            str(project_root / "gradlew"),
            "-p",
            str(project_root),
            *DEPENDENCY_INPUT_TASKS,
            f"-Pmj.libwebp.inputs={ROOT.parent / 'source-inputs'}",
            "--dependency-verification",
            "strict",
            "--no-daemon",
            "--console=plain",
        ],
        cwd=project_root,
        check=False,
        capture_output=True,
        text=True,
    )


def require_process_passed(label: str, result: subprocess.CompletedProcess[str]) -> None:
    if result.returncode != 0:
        output = result.stdout + result.stderr
        raise AssertionError(f"{label} failed unexpectedly:\n{output[-8000:]}")


def require_process_failed(
    label: str,
    result: subprocess.CompletedProcess[str],
    expected_messages: tuple[str, ...],
) -> None:
    output = result.stdout + result.stderr
    if result.returncode == 0:
        raise AssertionError(f"controlled mutation unexpectedly passed: {label}")
    lowered = output.lower()
    missing = [message for message in expected_messages if message.lower() not in lowered]
    if missing:
        raise AssertionError(
            f"{label} failed for the wrong reason; missing {missing}:\n{output[-8000:]}"
        )


def copy_project_for_resolution(destination: Path) -> None:
    ignored = shutil.ignore_patterns(".git", ".gradle", ".cxx", "build", "archived", "__pycache__")
    shutil.copytree(ROOT, destination, ignore=ignored)


def mutate_kgp_verification_metadata(path: Path, *, remove_hashes: bool) -> None:
    text = path.read_text(encoding="utf-8")
    component_pattern = re.compile(
        r'(?P<indent>[ \t]*)<component group="org\.jetbrains\.kotlin" '
        r'name="kotlin-gradle-plugin" version="2\.4\.0">.*?'
        r'(?P=indent)</component>',
        re.DOTALL,
    )
    matches = list(component_pattern.finditer(text))
    if len(matches) != 1:
        raise AssertionError("real verification metadata lacks one exact KGP component")
    match = matches[0]
    block = match.group(0)
    checksum_pattern = re.compile(r'[ \t]*<sha256 value="[0-9a-f]{64}"[^>]*/>\n')
    checksums = checksum_pattern.findall(block)
    if not checksums:
        raise AssertionError("real KGP verification metadata has no SHA-256 rows")
    if remove_hashes:
        mutated = checksum_pattern.sub("", block)
    else:
        mutated = re.sub(
            r'(<sha256 value=")[0-9a-f]{64}(")',
            lambda checksum: f'{checksum.group(1)}{"0" * 64}{checksum.group(2)}',
            block,
        )
    if mutated == block:
        raise AssertionError("KGP verification metadata mutation made no change")
    path.write_text(text[: match.start()] + mutated + text[match.end() :], encoding="utf-8")


PROVIDER = '<provider android:name="com.mudlej.mjgallery.diagnostics.DiagnosticFileProvider" android:authorities="com.mudlej.mjgallery.diagnostics" android:exported="false" android:grantUriPermissions="true"><meta-data android:name="android.support.FILE_PROVIDER_PATHS" android:resource="@xml/mj_diagnostic_file_paths"/></provider>'


EDIT_ENTRY = '<activity android:name="com.mudlej.mjgallery.EditIntentActivity" android:exported="true" android:taskAffinity=""><intent-filter><action android:name="android.intent.action.EDIT"/><category android:name="android.intent.category.DEFAULT"/><data android:scheme="content"/><data android:mimeType="image/*"/><data android:mimeType="video/*"/></intent-filter></activity>'


def valid_manifest() -> str:
    return f'''<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.mudlej.mjgallery"><application android:allowBackup="false" android:fullBackupContent="@xml/mj_backup_rules" android:dataExtractionRules="@xml/mj_data_extraction_rules"><activity android:name="com.mudlej.mjgallery.MainActivity" android:exported="true"><intent-filter><action android:name="android.intent.action.MAIN"/><category android:name="android.intent.category.LAUNCHER"/></intent-filter></activity>{PROVIDER}</application></manifest>'''

BACKUP_RULES = """<full-backup-content>
<exclude domain="root" path="."/><exclude domain="file" path="."/>
<exclude domain="database" path="."/><exclude domain="sharedpref" path="."/>
<exclude domain="external" path="."/><exclude domain="device_root" path="."/>
<exclude domain="device_file" path="."/><exclude domain="device_database" path="."/>
<exclude domain="device_sharedpref" path="."/>
</full-backup-content>"""

EXTRACTION_RULES = """<data-extraction-rules><cloud-backup>
<exclude domain="root" path="."/><exclude domain="file" path="."/>
<exclude domain="database" path="."/><exclude domain="sharedpref" path="."/>
<exclude domain="external" path="."/><exclude domain="device_root" path="."/>
<exclude domain="device_file" path="."/><exclude domain="device_database" path="."/>
<exclude domain="device_sharedpref" path="."/>
</cloud-backup><device-transfer>
<exclude domain="root" path="."/><exclude domain="file" path="."/>
<exclude domain="database" path="."/><exclude domain="sharedpref" path="."/>
<exclude domain="external" path="."/><exclude domain="device_root" path="."/>
<exclude domain="device_file" path="."/><exclude domain="device_database" path="."/>
<exclude domain="device_sharedpref" path="."/>
</device-transfer></data-extraction-rules>"""


def insert_after_nth(text: str, needle: str, insertion: str, occurrence: int) -> str:
    index = -1
    for _ in range(occurrence):
        index = text.index(needle, index + 1)
    return text[:index + len(needle)] + insertion + text[index + len(needle):]




def synthetic_arm64_elf(*, machine: int = 183, alignment: int = 16 * 1024) -> bytes:
    data = bytearray(128)
    data[:7] = b"\x7fELF\x02\x01\x01"
    struct.pack_into("<H", data, 18, machine)
    struct.pack_into("<Q", data, 32, 64)
    struct.pack_into("<H", data, 54, 56)
    struct.pack_into("<H", data, 56, 1)
    struct.pack_into("<I", data, 64, 1)
    struct.pack_into("<Q", data, 72, 0)
    struct.pack_into("<Q", data, 80, 0)
    struct.pack_into("<Q", data, 112, alignment)
    return bytes(data)


def check_toolchain_manifest_mutations(root: Path) -> None:
    content_root = root / "toolchain-content"
    content_root.mkdir()
    used_tool = content_root / "used-tool"
    used_tool.write_bytes(b"reviewed tool bytes")
    roots = {"synthetic-toolchain": content_root}
    entries = {"synthetic-toolchain": toolchain.walk_root(content_root)}
    externals = toolchain.external_entries(roots)
    manifest_path = root / "toolchain.sha256"
    manifest_path.write_text(toolchain.render_manifest(roots, entries, externals), encoding="utf-8")
    toolchain.verify_manifest(manifest_path, roots)

    used_tool.write_bytes(b"tampered tool bytes")
    must_fail(
        "tampered used tool file",
        lambda: toolchain.verify_manifest(manifest_path, roots),
        toolchain.ToolchainManifestError,
        "SHA-256 mismatch",
    )
    used_tool.write_bytes(b"reviewed tool bytes")

    missing_entries = {"synthetic-toolchain": dict(entries["synthetic-toolchain"])}
    del missing_entries["synthetic-toolchain"][("file", "used-tool")]
    manifest_path.write_text(toolchain.render_manifest(roots, missing_entries, externals), encoding="utf-8")
    must_fail(
        "missing toolchain manifest row",
        lambda: toolchain.verify_manifest(manifest_path, roots),
        toolchain.ToolchainManifestError,
        "entry set mismatch",
    )

    extra_entries = {"synthetic-toolchain": dict(entries["synthetic-toolchain"])}
    extra_entries["synthetic-toolchain"][("file", "unused-extra")] = "0" * 64
    manifest_path.write_text(toolchain.render_manifest(roots, extra_entries, externals), encoding="utf-8")
    must_fail(
        "extra toolchain manifest row",
        lambda: toolchain.verify_manifest(manifest_path, roots),
        toolchain.ToolchainManifestError,
        "entry set mismatch",
    )

    sdk = root / "alternate-analyzer-sdk"
    reviewed_analyzer = sdk / "cmdline-tools/latest/bin/apkanalyzer"
    alternate_analyzer = sdk / "cmdline-tools/99.0/bin/apkanalyzer"
    reviewed_analyzer.parent.mkdir(parents=True)
    alternate_analyzer.parent.mkdir(parents=True)
    reviewed_analyzer.write_text("#!/bin/sh\n", encoding="utf-8")
    alternate_analyzer.write_text("#!/bin/sh\n", encoding="utf-8")
    reviewed_analyzer.chmod(0o755)
    alternate_analyzer.chmod(0o755)
    old_sdk = os.environ.get("ANDROID_SDK_ROOT")
    old_home = os.environ.get("ANDROID_HOME")
    try:
        os.environ["ANDROID_SDK_ROOT"] = str(sdk)
        os.environ["ANDROID_HOME"] = str(sdk)
        if apk_policy.find_apkanalyzer() != reviewed_analyzer:
            raise AssertionError("exact reviewed apkanalyzer was not selected")
        reviewed_analyzer.unlink()
        must_fail(
            "alternate apkanalyzer selection",
            apk_policy.find_apkanalyzer,
            apk_policy.ApkPolicyError,
            "exact reviewed apkanalyzer",
        )
    finally:
        if old_sdk is None:
            os.environ.pop("ANDROID_SDK_ROOT", None)
        else:
            os.environ["ANDROID_SDK_ROOT"] = old_sdk
        if old_home is None:
            os.environ.pop("ANDROID_HOME", None)
        else:
            os.environ["ANDROID_HOME"] = old_home


LIBWEBP_ADMISSION_FILES = (
    "supply-chain", "LICENSES", "fdroid/source-inputs.yml", "src/media/build.gradle.kts", "src/media/src/main/cpp",
    "src/media/src/main/kotlin/com/mudlej/mjgallery/media/webp/WebpNative.kt",
)


def check_libwebp_admission_mutations(temporary: Path) -> None:
    def fresh(name: str) -> Path:
        target = temporary / f"libwebp-{name}"
        for relative in LIBWEBP_ADMISSION_FILES:
            source = ROOT / relative
            destination = target / relative
            destination.parent.mkdir(parents=True, exist_ok=True)
            if source.is_dir():
                shutil.copytree(source, destination, ignore=shutil.ignore_patterns(".cxx", "build"))
            else:
                shutil.copy2(source, destination)
        return target

    def component(policy_root: Path) -> dict:
        manifest = json.loads((policy_root / "supply-chain/native-sources.json").read_text(encoding="utf-8"))
        return next(item for item in manifest["components"] if item["name"] == "libwebp")

    def edit(path: Path, old: str, new: str) -> None:
        text = path.read_text(encoding="utf-8")
        if old not in text:
            raise AssertionError(f"mutation anchor missing in {path}: {old}")
        path.write_text(text.replace(old, new, 1), encoding="utf-8")

    def edit_manifest(policy_root: Path, change) -> None:
        path = policy_root / "supply-chain/native-sources.json"
        manifest = json.loads(path.read_text(encoding="utf-8"))
        change(next(item for item in manifest["components"] if item["name"] == "libwebp"))
        path.write_text(json.dumps(manifest), encoding="utf-8")

    reviewed = fresh("reviewed")
    supply.check_libwebp_source(reviewed, component(reviewed))
    supply.check_native_source(reviewed, require_generated=False)
    abi_path = "lib/x86_64/libmjwebp.so"
    mutations = (
        ("changed COPYING", lambda r: edit(r / "supply-chain/libwebp/COPYING", "Google Inc.", "Google LLC"), "differ from upstream"),
        ("notice without PATENTS", lambda r: edit(r / "supply-chain/license-texts/libwebp.txt", "Additional IP Rights Grant", "Grant"), "carry COPYING and PATENTS"),
        ("version script exports everything", lambda r: edit(r / "src/media/src/main/cpp/mjwebp.map", "local:", "global2:"), "version script"),
        ("extra JNI export", lambda r: edit(r / "src/media/src/main/cpp/mj_webp_jni.cpp", 'extern "C" JNIEXPORT void JNICALL\n',
            'extern "C" JNIEXPORT void JNICALL\nJava_com_mudlej_mjgallery_media_webp_WebpNative_peek(JNIEnv*, jclass) {}\nextern "C" JNIEXPORT void JNICALL\n'),
            "bridge exports differ"),
        ("private libwebp header", lambda r: edit(r / "src/media/src/main/cpp/mj_webp_jni.cpp", '#include "webp/encode.h"',
            '#include "webp/encode.h"\n#include "src/dec/vp8i_dec.h"'), "non-public headers"),
        ("no 16 KiB pages", lambda r: edit(r / "src/media/src/main/cpp/CMakeLists.txt", "-Wl,-z,max-page-size=16384", "-Wl,-z,max-page-size=4096"),
            "CMake build lost"),
        ("CMake download", lambda r: edit(r / "src/media/src/main/cpp/CMakeLists.txt", "add_library(mjwebp", "include(FetchContent)\nadd_library(mjwebp"),
            "must not use FetchContent"),
        ("debug information in release", lambda r: edit(r / "src/media/src/main/cpp/CMakeLists.txt", '"$<$<NOT:$<CONFIG:Debug>>:-g0>"', ""),
            "CMake build lost"),
        ("unverified source tree", lambda r: (r / "src/media/build.gradle.kts").write_text(
            (r / "src/media/build.gradle.kts").read_text(encoding="utf-8").replace("verifyLibwebpSource", "skipLibwebpSource"), encoding="utf-8"),
            "media native build lost"),
        ("other NDK", lambda r: edit(r / "src/media/build.gradle.kts", 'ndkVersion = "28.2.13676358"', 'ndkVersion = "29.0.14206865"'),
            "media native build lost"),
        ("changed library bytes", lambda r: edit(r / "supply-chain/native-runtime-allowlist.txt", component(r)["nativeLibraries"][abi_path],
            "f" * 64), "allowlist/provenance mismatch"),
        ("missing ABI", lambda r: edit_manifest(r, lambda c: c["nativeLibraries"].pop(abi_path)), "native ABI inventory mismatch"),
        ("not declared as source-built", lambda r: edit_manifest(r, lambda c: c.update(packagedFromSource=False)), "packaged from source"),
        ("a patch", lambda r: edit_manifest(r, lambda c: c.update(patches=["0001.patch"])), "patches must be empty"),
        ("patch series entry", lambda r: (r / "supply-chain/libwebp/patches/series").write_text("0001.patch\n", encoding="utf-8"),
            "patch series is not empty"),
        ("mux library compiled", lambda r: edit_manifest(r, lambda c: c["compiledLibraries"].append("libwebpmux")), "compiled library set changed"),
        ("extra needed library", lambda r: edit_manifest(r, lambda c: c["jni"]["needed"].append("liblog.so")), "JNI boundary changed"),
        ("other archive", lambda r: edit_manifest(r, lambda c: c.update(sha256="0" * 64)), "source checksum mismatch"),
        ("other NDK pin", lambda r: edit_manifest(r, lambda c: c["android"].update(ndk="29.0.14206865")), "native tool pins mismatch"),
        ("F-Droid build-time network", lambda r: edit(r / "fdroid/source-inputs.yml", "buildTimeNetwork: false", "buildTimeNetwork: true"),
            "F-Droid libwebp declaration lost"),
        ("missing rebuild contract", lambda r: (r / "supply-chain/libwebp/BUILDING.md").unlink(), "build recipe missing"),
    )
    for label, mutate, message in mutations:
        mutated = fresh(label.replace(" ", "-"))
        mutate(mutated)
        must_fail(f"libwebp admission: {label}", lambda r=mutated: supply.check_libwebp_source(r, component(r)), supply.PolicyError, message)
    archive = fresh("committed-static-archive")
    (archive / "src/media/libwebp.a").write_bytes(b"!<arch>\n")
    must_fail("libwebp admission: committed static archive", lambda: supply.check_native_source(archive, require_generated=False),
        supply.PolicyError, "unreviewed source/binary archive committed")


def main() -> None:
    parser = argparse.ArgumentParser(description="Exercise controlled supply-chain policy mutations")
    parser.add_argument("--python-only", action="store_true", help="Run Python policy controls without embedded Gradle builds")
    args = parser.parse_args()
    require_process_passed(
        "GIF admission policy controls",
        subprocess.run([sys.executable, str(ROOT / "scripts/test-gif-admission.py")],
                       check=False, capture_output=True, text=True),
    )
    require_process_passed(
        "AndroidJUnitRunner release evidence mutations",
        subprocess.run(
            ["/usr/bin/python3.11", str(ROOT / "scripts/test-android-junit-output.py")],
            check=False,
            capture_output=True,
            text=True,
        ),
    )
    with tempfile.TemporaryDirectory(prefix="mj-policy-mutations-") as temporary:
        root = Path(temporary)
        check_toolchain_manifest_mutations(root)
        check_libwebp_admission_mutations(root)
        native_header = "entry\tsha256\tcompressedBytes\tuncompressedBytes\n"
        native_row = "lib/arm64-v8a/libfixture.so\t" + ("a" * 64) + "\t128\t128\n"
        expected_native = root / "release-native.tsv"
        observed_native = root / "release-native-observed.tsv"
        expected_native.write_text(native_header + native_row, encoding="utf-8")
        observed_native.write_text(native_header + native_row, encoding="utf-8")
        expected_digest = release_verifier.sha256(expected_native)
        release_verifier.reconcile_native_inventories(
            expected_native,
            observed_native,
            expected_digest,
        )
        must_fail(
            "native inventory self-overwrite",
            lambda: release_verifier.reconcile_native_inventories(
                expected_native,
                expected_native,
                expected_digest,
            ),
            release_verifier.ReleaseProofError,
            "distinct paths",
        )
        for label, mutated_expected in (
            ("missing Gradle native row", native_header),
            (
                "wrong Gradle native row",
                native_header + native_row.replace("a" * 64, "b" * 64),
            ),
        ):
            expected_native.write_text(mutated_expected, encoding="utf-8")
            must_fail(
                label,
                lambda: release_verifier.reconcile_native_inventories(
                    expected_native,
                    observed_native,
                    release_verifier.sha256(expected_native),
                ),
                release_verifier.ReleaseProofError,
                "native inventory mismatch",
            )
        expected_native.write_text(native_header + native_row, encoding="utf-8")
        immutable_digest = release_verifier.sha256(expected_native)
        expected_native.write_text(native_header, encoding="utf-8")
        must_fail(
            "Gradle native inventory overwrite",
            lambda: release_verifier.reconcile_native_inventories(
                expected_native,
                observed_native,
                immutable_digest,
            ),
            release_verifier.ReleaseProofError,
            "changed during APK inspection",
        )

        first_build_hashes = {
            name: release_verifier.sha256(expected_native)
            for name in release_verifier.HANDOFF_FILES
        }
        second_build_hashes = dict(first_build_hashes)
        release_verifier.require_identical_builds(first_build_hashes, second_build_hashes)
        second_build_hashes["release-androidTest.apk"] = "b" * 64
        must_fail(
            "second independent build divergence",
            lambda: release_verifier.require_identical_builds(
                first_build_hashes,
                second_build_hashes,
            ),
            release_verifier.ReleaseProofError,
            "second independent build diverged",
        )

        staged_handoff = root / "staged-handoff"
        staged_handoff.mkdir(mode=0o700)
        staged_hashes = {}
        for index, name in enumerate(release_verifier.HANDOFF_FILES):
            artifact = staged_handoff / name
            artifact.write_bytes(f"proven-build-one:{index}:{name}\n".encode("ascii"))
            staged_hashes[name] = release_verifier.sha256(artifact)
        published_handoff = root / "published-handoff"
        release_verifier.publish_handoff(staged_handoff, published_handoff, staged_hashes)
        if release_verifier.verify_handoff(published_handoff) != staged_hashes:
            raise AssertionError("valid protected release handoff did not preserve exact hashes")
        substituted_apk = published_handoff / "release-unsigned.apk"
        substituted_apk.chmod(0o600)
        substituted_apk.write_bytes(b"substituted release bytes\n")
        substituted_apk.chmod(0o400)
        must_fail(
            "protected handoff APK substitution",
            lambda: release_verifier.verify_handoff(published_handoff),
            release_verifier.ReleaseProofError,
            "hash mismatch",
        )
        published_handoff.chmod(0o700)

        source_root = root / "source-manifest"
        source_root.mkdir()
        source_input = source_root / "settings.gradle.kts"
        source_input.write_bytes(b'rootProject.name = "reviewed"\n')
        signed_manifest = release_verifier.enumerate_source_manifest(source_root)
        untracked_input = source_root / "untracked.gradle.kts"
        untracked_input.write_bytes(b'rootProject.name = "unreviewed"\n')
        observed_with_untracked = release_verifier.enumerate_source_manifest(source_root)
        if observed_with_untracked.sha256 == signed_manifest.sha256:
            raise AssertionError("untracked source path did not change the canonical source manifest")
        git_metadata = source_root / ".git"
        git_metadata.mkdir()
        revision = "a" * 40
        tree = "b" * 40

        def reviewed_git_output(_root: Path, arguments: list[str], _label: str) -> bytes:
            if arguments[0] == "rev-parse":
                return f"{revision}\n".encode("ascii")
            if arguments[0] == "show" and "--format=%T" in arguments:
                return f"{tree}\n".encode("ascii")
            if arguments[0] == "show" and "--format=%ct" in arguments:
                return b"123\n"
            raise AssertionError(f"unexpected Git proof command: {arguments}")

        with (
            mock.patch.dict(
                os.environ,
                {
                    "RELEASE_SOURCE_REVISION": revision,
                    "RELEASE_SOURCE_TREE": tree,
                    "REVIEWED_WORKTREE_SOURCE": "0",
                },
            ),
            mock.patch.object(
                release_verifier,
                "require_git_output",
                side_effect=reviewed_git_output,
            ),
            mock.patch.object(
                release_verifier,
                "git_command",
                return_value=subprocess.CompletedProcess([], 0, b"", b""),
            ),
            mock.patch.object(
                release_verifier,
                "signed_git_manifest",
                return_value=signed_manifest,
            ),
        ):
            must_fail(
                "untracked source inheriting signed revision identity",
                lambda: release_verifier.verify_source_identity(
                    source_root,
                    123,
                    release_verifier.Evidence(root / "source-evidence.txt"),
                ),
                release_verifier.ReleaseProofError,
                "added=['untracked.gradle.kts']",
            )
        shutil.rmtree(git_metadata)
        untracked_input.unlink()
        source_input.write_bytes(b'rootProject.name = "changed-after-manifest"\n')
        must_fail(
            "source byte changed after manifest",
            lambda: release_verifier.copy_repository(
                source_root,
                root / "source-checkout",
                signed_manifest,
            ),
            release_verifier.ReleaseProofError,
            "changed after its manifest was bound",
        )

        catalog_root = root / "catalog-policy"
        (catalog_root / "gradle").mkdir(parents=True)
        catalog = (ROOT / "gradle/libs.versions.toml").read_text(encoding="utf-8")
        catalog_path = catalog_root / "gradle/libs.versions.toml"
        for label, replacement in (
            ("dynamic selector", 'core = "1.+"'),
            ("prerelease selector", 'core = "1.18.0-beta01"'),
            ("changed Core pin", 'core = "1.19.0"'),
        ):
            catalog_path.write_text(catalog.replace('core = "1.18.0"', replacement), encoding="utf-8")
            must_fail(label, lambda: supply.check_catalog(catalog_root), supply.PolicyError)
        catalog_path.write_text(catalog, encoding="utf-8")
        root_build = catalog_root / "build.gradle.kts"
        reviewed_root_build = (ROOT / "build.gradle.kts").read_text(encoding="utf-8")
        root_build.write_text(reviewed_root_build, encoding="utf-8")
        supply.check_catalog(catalog_root)
        direct_dependency = catalog_root / "src/app/build.gradle.kts"
        direct_dependency.parent.mkdir(parents=True)
        for label, path, text in (
            (
                "fixed direct dependency",
                direct_dependency,
                'dependencies { implementation("androidx.core:core-ktx:1.18.0") }',
            ),
            (
                "versionless direct dependency",
                direct_dependency,
                'dependencies { implementation("androidx.compose.ui:ui") }',
            ),
            (
                "root KGP coordinate mutation",
                root_build,
                reviewed_root_build.replace(
                    "org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.0",
                    "org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.1",
                ),
            ),
            (
                "KGP exception outside root buildscript",
                direct_dependency,
                'dependencies { implementation("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.0") }',
            ),
        ):
            root_build.write_text(
                text if path == root_build else reviewed_root_build,
                encoding="utf-8",
            )
            if path != root_build:
                path.write_text(text, encoding="utf-8")
            must_fail(
                label,
                lambda: supply.check_catalog(catalog_root),
                supply.PolicyError,
                "literal direct Gradle dependency coordinate is prohibited",
            )
            if direct_dependency.exists():
                direct_dependency.unlink()
        root_build.write_text(reviewed_root_build, encoding="utf-8")

        lock = root / "gradle.lockfile"
        for label, row in (
            ("runtime prerelease", "com.google.testing.platform:core:0.0.9-alpha04=debugRuntimeClasspath\n"),
            ("wrong prerelease version", "com.google.testing.platform:core:0.0.9-alpha03=_internal-unified-test-platformDebug\n"),
        ):
            lock.write_text(row, encoding="utf-8")
            must_fail(label, lambda: supply.check_locked_prerelease_scopes([lock]), supply.PolicyError)
        lock.unlink()


        repository_root = root / "repositories"
        repository_root.mkdir()
        settings = (ROOT / "settings.gradle.kts").read_text(encoding="utf-8")
        settings_path = repository_root / "settings.gradle.kts"
        settings_path.write_text(settings, encoding="utf-8")
        supply.check_repositories(repository_root)
        settings_path.write_text(settings.replace('com\\\\.google\\\\.android\\\\..*', 'com\\\\.google\\\\.android(?:\\\\..*)?'), encoding="utf-8")
        must_fail("locked annotations routed to Google", lambda: supply.check_repositories(repository_root), supply.PolicyError)
        settings_path.write_text(settings.replace("content {", 'content {\n includeGroupByRegex("com\\\\.google\\\\.dagger(?:\\\\..*)?")', 1), encoding="utf-8")
        must_fail("Hilt routed to Google", lambda: supply.check_repositories(repository_root), supply.PolicyError)
        repository_mutations = (
            ("plugin maven(url)", 1, 'maven(url = uri("https://example.invalid"))', "pluginManagement repositories"),
            ("plugin maven block", 1, 'maven { url = uri("https://example.invalid") }', "pluginManagement repositories"),
            ("plugin flatDir", 1, 'flatDir { dirs("repo") }', "pluginManagement repositories"),
            ("dependency maven(url)", 2, 'maven(url = uri("https://example.invalid"))', "dependencyResolutionManagement repositories"),
            ("dependency maven block", 2, 'maven { url = uri("https://example.invalid") }', "dependencyResolutionManagement repositories"),
            ("dependency flatDir", 2, 'flatDir { dirs("repo") }', "dependencyResolutionManagement repositories"),
        )
        for label, occurrence, declaration, error in repository_mutations:
            settings_path.write_text(
                insert_after_nth(settings, "repositories {", f"\n        {declaration}", occurrence),
                encoding="utf-8",
            )
            must_fail(label, lambda: supply.check_repositories(repository_root), supply.PolicyError, error)
        settings_path.write_text(settings, encoding="utf-8")
        project_repositories = repository_root / "build.gradle.kts"
        for label, declaration in (
            ("project generic maven", 'repositories { maven(url = uri("https://example.invalid")) }'),
            ("project maven block", 'repositories { maven { url = uri("https://example.invalid") } }'),
            ("project flatDir", 'repositories { flatDir { dirs("repo") } }'),
        ):
            project_repositories.write_text(declaration, encoding="utf-8")
            must_fail(
                label,
                lambda: supply.check_repositories(repository_root),
                supply.PolicyError,
                "project/buildscript repository declaration is prohibited",
            )
        project_repositories.unlink()



        bootstrap = root / "bootstrap"
        bootstrap.mkdir()
        shutil.copy2(ROOT / "build.gradle.kts", bootstrap / "build.gradle.kts")
        shutil.copy2(ROOT / "justfile", bootstrap / "justfile")
        supply.check_dependency_bootstrap(bootstrap)
        bootstrap_justfile = (bootstrap / "justfile").read_text(encoding="utf-8")
        (bootstrap / "justfile").write_text(
            bootstrap_justfile.replace(
                'check-android-environment.sh" build',
                'check-android-environment.sh"',
                1,
            ),
            encoding="utf-8",
        )
        must_fail(
            "development writer using release environment",
            lambda: supply.check_dependency_bootstrap(bootstrap),
            supply.PolicyError,
            "development verification writer must use basic build environment checks before mutation",
        )
        (bootstrap / "justfile").write_text(
            bootstrap_justfile.replace("verification-check: environment", "verification-check:"),
            encoding="utf-8",
        )
        must_fail(
            "release verification check without attestation",
            lambda: supply.check_dependency_bootstrap(bootstrap),
            supply.PolicyError,
            "verification-check must retain the full release environment gate",
        )
        (bootstrap / "justfile").write_text(bootstrap_justfile, encoding="utf-8")
        (bootstrap / "justfile").write_text((bootstrap / "justfile").read_text(encoding="utf-8").replace(":app:assembleDebugAndroidTest ", ""), encoding="utf-8")
        must_fail("missing connected compile input", lambda: supply.check_dependency_bootstrap(bootstrap), supply.PolicyError)

        merged = root / "AndroidManifest.xml"
        merged.write_text(valid_manifest().replace("<application", '<uses-permission android:name="android.permission.MANAGE_MEDIA"/><application', 1), encoding="utf-8")
        manifest.check_manifest(merged)
        manifest_mutations = [
            *[(f"permission {permission}", lambda text, permission=permission: text.replace("<application", f'<uses-permission android:name="{permission}"/><application', 1)) for permission in sorted(manifest.FORBIDDEN_PERMISSIONS)],
            ("backup enabled", lambda text: text.replace('allowBackup="false"', 'allowBackup="true"')),
            ("wrong backup ref", lambda text: text.replace("@xml/mj_backup_rules", "@xml/wrong")),
            ("wrong extraction ref", lambda text: text.replace("@xml/mj_data_extraction_rules", "@xml/wrong")),
            ("backup agent", lambda text: text.replace("<application ", '<application android:backupAgent=".Agent" ', 1)),
            ("exported provider", lambda text: text.replace('exported="false"', 'exported="true"', 1)),
            ("wrong authority", lambda text: text.replace('authorities="com.mudlej.mjgallery.diagnostics"', 'authorities="wrong"')),
            ("wrong provider class", lambda text: text.replace("com.mudlej.mjgallery.diagnostics.DiagnosticFileProvider", "wrong.Provider")),
            ("wrong grant", lambda text: text.replace('grantUriPermissions="true"', 'grantUriPermissions="false"')),
            ("wrong metadata", lambda text: text.replace("@xml/mj_diagnostic_file_paths", "@xml/wrong")),
            ("duplicate provider", lambda text: text.replace("</application>", PROVIDER + "</application>")),
            ("exported service", lambda text: text.replace("</application>", '<service android:name=".S" android:exported="true"/></application>')),
            ("exported receiver", lambda text: text.replace("</application>", '<receiver android:name=".R" android:exported="true"/></application>')),
            ("exported activity", lambda text: text.replace("</application>", '<activity android:name=".A" android:exported="true"/></application>')),
        ]
        for label, mutation in manifest_mutations:
            merged.write_text(mutation(valid_manifest()), encoding="utf-8")
            must_fail(label, lambda: manifest.check_manifest(merged), manifest.ManifestPolicyError)

        with_edit = valid_manifest().replace("</application>", EDIT_ENTRY + "</application>")
        merged.write_text(with_edit, encoding="utf-8")
        manifest.check_manifest(merged)
        edit_mutations = [
            ("duplicate edit entry", lambda text: text.replace("</application>", EDIT_ENTRY + "</application>")),
            ("edit entry other class", lambda text: text.replace("com.mudlej.mjgallery.EditIntentActivity", "com.mudlej.mjgallery.EditorActivity")),
            ("edit entry alias", lambda text: text.replace('<activity android:name="com.mudlej.mjgallery.EditIntentActivity"', '<activity-alias android:name="com.mudlej.mjgallery.EditIntentActivity" android:targetActivity="com.mudlej.mjgallery.EditorActivity"').replace("</intent-filter></activity></application>", "</intent-filter></activity-alias></application>")),
            ("edit entry task affinity", lambda text: text.replace('android:taskAffinity=""', "")),
            ("edit entry images only", lambda text: text.replace('<data android:mimeType="video/*"/>', "")),
            ("edit entry videos only", lambda text: text.replace('<data android:mimeType="image/*"/>', "")),
            ("edit entry images twice", lambda text: text.replace("video/*", "image/*")),
            ("edit entry any type", lambda text: text.replace("image/*", "*/*")),
            ("edit entry any type added", lambda text: text.replace('<data android:mimeType="video/*"/>', '<data android:mimeType="video/*"/><data android:mimeType="*/*"/>')),
            ("edit entry third type", lambda text: text.replace('<data android:mimeType="video/*"/>', '<data android:mimeType="video/*"/><data android:mimeType="audio/*"/>')),
            ("edit entry no type", lambda text: text.replace('<data android:mimeType="image/*"/><data android:mimeType="video/*"/>', "")),
            ("edit entry type with scheme", lambda text: text.replace('<data android:mimeType="video/*"/>', '<data android:mimeType="video/*" android:scheme="file"/>')),
            ("edit entry extra category", lambda text: text.replace('<category android:name="android.intent.category.DEFAULT"/>', '<category android:name="android.intent.category.DEFAULT"/><category android:name="android.intent.category.OPENABLE"/>')),
            ("edit entry video second filter", lambda text: text.replace('<data android:mimeType="video/*"/></intent-filter>', '</intent-filter><intent-filter><action android:name="android.intent.action.EDIT"/><category android:name="android.intent.category.DEFAULT"/><data android:scheme="content"/><data android:mimeType="video/*"/></intent-filter>')),
            ("edit entry file scheme", lambda text: text.replace('android:scheme="content"', 'android:scheme="file"')),
            ("edit entry extra scheme", lambda text: text.replace('<data android:scheme="content"/>', '<data android:scheme="content"/><data android:scheme="file"/>')),
            ("edit entry no scheme", lambda text: text.replace('<data android:scheme="content"/>', "")),
            ("edit entry extra action", lambda text: text.replace('<action android:name="android.intent.action.EDIT"/>', '<action android:name="android.intent.action.EDIT"/><action android:name="android.intent.action.SEND"/>')),
            ("edit entry other action", lambda text: text.replace("android.intent.action.EDIT", "android.intent.action.VIEW")),
            ("edit entry browsable", lambda text: text.replace('<category android:name="android.intent.category.DEFAULT"/>', '<category android:name="android.intent.category.DEFAULT"/><category android:name="android.intent.category.BROWSABLE"/>')),
            ("edit entry host", lambda text: text.replace('<data android:scheme="content"/>', '<data android:scheme="content" android:host="media"/>')),
            ("edit entry second filter", lambda text: text.replace("</intent-filter></activity></application>", '</intent-filter><intent-filter><action android:name="android.intent.action.SEND"/></intent-filter></activity></application>')),
        ]
        for label, mutation in edit_mutations:
            merged.write_text(mutation(with_edit), encoding="utf-8")
            must_fail(label, lambda: manifest.check_manifest(merged), manifest.ManifestPolicyError)

        compiled = valid_manifest().replace("@xml/mj_backup_rules", "@ref/0x7f100001").replace("@xml/mj_data_extraction_rules", "@ref/0x7f100002").replace("@xml/mj_diagnostic_file_paths", "@ref/0x7f100003")
        wrong = apk_policy.resolve_compiled_references(compiled, {"0x7f100001": "wrong", "0x7f100002": "mj_data_extraction_rules", "0x7f100003": "mj_diagnostic_file_paths"})
        merged.write_text(wrong, encoding="utf-8")
        must_fail("wrong compiled XML resolution", lambda: manifest.check_manifest(merged), manifest.ManifestPolicyError)

        affinity = 'A: http://schemas.android.com/apk/res/android:taskAffinity(0x01010012)="{}"'
        pooled = with_edit.replace('android:taskAffinity=""', 'android:taskAffinity="@string/0x24"')
        merged.write_text(apk_policy.resolve_task_affinities(pooled, affinity.format("")), encoding="utf-8")
        manifest.check_manifest(merged)
        merged.write_text(apk_policy.resolve_task_affinities(pooled, affinity.format("other.task")), encoding="utf-8")
        must_fail("compiled edit entry task affinity", lambda: manifest.check_manifest(merged), manifest.ManifestPolicyError)
        must_fail("compiled task affinity count", lambda: apk_policy.resolve_task_affinities(pooled, ""), apk_policy.ApkPolicyError)

        valid_paths = '<paths><cache-path name="diagnostic_exports" path="diagnostic-exports/"/></paths>'
        for label, xml in (
            ("root path", '<paths><root-path name="all" path="."/></paths>'),
            ("extra path", valid_paths.replace("</paths>", '<cache-path name="extra" path="."/></paths>')),
            ("broad path", valid_paths.replace('path="diagnostic-exports/"', 'path="."')),
        ):
            must_fail(label, lambda xml=xml: apk_policy.check_diagnostic_paths_xml(xml, label), apk_policy.ApkPolicyError)

        resource_root = root / "resources"
        resource = resource_root / "src/app/src/main/res/xml/mj_diagnostic_file_paths.xml"
        resource.parent.mkdir(parents=True)
        resource.write_text(valid_paths, encoding="utf-8")
        supply.check_diagnostic_paths_resource(resource_root)
        overlay = resource_root / "src/app/src/debug/res/xml/mj_diagnostic_file_paths.xml"
        overlay.parent.mkdir(parents=True)
        overlay.write_text(valid_paths, encoding="utf-8")
        must_fail("provider overlay", lambda: supply.check_diagnostic_paths_resource(resource_root), supply.PolicyError)

        backup_root = root / "backup-resources"
        backup_path = backup_root / "src/app/src/main/res/xml/mj_backup_rules.xml"
        extraction_path = backup_root / "src/app/src/main/res/xml/mj_data_extraction_rules.xml"
        backup_path.parent.mkdir(parents=True)
        backup_path.write_text(BACKUP_RULES, encoding="utf-8")
        extraction_path.write_text(EXTRACTION_RULES, encoding="utf-8")
        supply.check_backup_resources(backup_root)
        for name, source, error in (
            ("mj_backup_rules.xml", BACKUP_RULES, "mj_backup_rules.xml variant overlays are prohibited"),
            ("mj_data_extraction_rules.xml", EXTRACTION_RULES, "mj_data_extraction_rules.xml variant overlays are prohibited"),
        ):
            release_overlay = backup_root / f"src/app/src/release/res/xml/{name}"
            release_overlay.parent.mkdir(parents=True, exist_ok=True)
            release_overlay.write_text(source, encoding="utf-8")
            must_fail(
                f"release {name} overlay",
                lambda: supply.check_backup_resources(backup_root),
                supply.PolicyError,
                error,
            )
            release_overlay.unlink()
        backup_path.write_text(
            BACKUP_RULES.replace("</full-backup-content>", '<include domain="root" path="."/></full-backup-content>'),
            encoding="utf-8",
        )
        must_fail(
            "inclusive full-backup rule",
            lambda: supply.check_backup_resources(backup_root),
            supply.PolicyError,
            "full-backup rules must contain only exact deny-all exclusions",
        )
        backup_path.write_text(BACKUP_RULES, encoding="utf-8")
        extraction_path.write_text(
            EXTRACTION_RULES.replace("</cloud-backup>", '<include domain="root" path="."/></cloud-backup>'),
            encoding="utf-8",
        )
        must_fail(
            "inclusive extraction rule",
            lambda: supply.check_backup_resources(backup_root),
            supply.PolicyError,
            "cloud-backup must contain only exact deny-all exclusions",
        )
        extraction_path.write_text(EXTRACTION_RULES, encoding="utf-8")
        supply.check_backup_resources(backup_root)

        apk_policy.check_backup_rules_xml(BACKUP_RULES, "compiled backup")
        apk_policy.check_data_extraction_rules_xml(EXTRACTION_RULES, "compiled extraction")
        must_fail(
            "compiled inclusive backup rule",
            lambda: apk_policy.check_backup_rules_xml(
                BACKUP_RULES.replace("</full-backup-content>", '<include domain="root" path="."/></full-backup-content>'),
                "compiled backup",
            ),
            apk_policy.ApkPolicyError,
            "exact deny-all full-backup exclusions",
        )
        must_fail(
            "compiled inclusive extraction rule",
            lambda: apk_policy.check_data_extraction_rules_xml(
                EXTRACTION_RULES.replace("</device-transfer>", '<include domain="root" path="."/></device-transfer>'),
                "compiled extraction",
            ),
            apk_policy.ApkPolicyError,
            "exact deny-all cloud-backup and device-transfer exclusions",
        )


        apk_policy.inspect_elf("lib/arm64-v8a/libfixture.so", synthetic_arm64_elf())
        for label, elf in (("machine", synthetic_arm64_elf(machine=62)), ("alignment", synthetic_arm64_elf(alignment=4096)), ("class", b"bad")):
            must_fail(label, lambda elf=elf: apk_policy.inspect_elf("lib/arm64-v8a/libfixture.so", elf), apk_policy.ApkPolicyError)
        must_fail("debuggable release", lambda: apk_policy.check_release_security("true", 1), apk_policy.ApkPolicyError)
        must_fail("signed release", lambda: apk_policy.check_release_security("false", 0), apk_policy.ApkPolicyError)

        allowed_name = next(iter(apk_policy.native_allowlist()))
        for label, entries in (
            ("missing native", []),
            ("unsafe entry", [("../escape", b"x")]),
            ("unreviewed native", [("lib/arm64-v8a/libunreviewed.so", b"x")]),
            ("same-name changed bytes", [(allowed_name, b"mutated")]),
        ):
            apk = root / (label.replace(" ", "-") + ".apk")
            with zipfile.ZipFile(apk, "w") as archive:
                for name, data in entries:
                    archive.writestr(name, data)
            must_fail(label, lambda apk=apk: apk_policy.inspect_apk(apk), apk_policy.ApkPolicyError)
        duplicate = root / "duplicate.apk"
        with zipfile.ZipFile(duplicate, "w") as archive:
            archive.writestr("same", b"1")
            archive.writestr("same", b"2")
        must_fail("duplicate entry", lambda: apk_policy.inspect_apk(duplicate), apk_policy.ApkPolicyError)

        reviewed_name = "lib/arm64-v8a/libfixture.so"
        reviewed_data = synthetic_arm64_elf()
        reviewed_digest = apk_policy.sha256_bytes(reviewed_data)
        original_allowlist = apk_policy.native_allowlist
        original_manifest_inspection = apk_policy.inspect_manifest
        original_bundled_assets = apk_policy.bundled_assets
        try:
            apk_policy.native_allowlist = lambda: {reviewed_name: reviewed_digest}
            apk_policy.inspect_manifest = lambda _: None
            apk_policy.bundled_assets = lambda: {}
            reviewed_apk = root / "reviewed-native.apk"
            with zipfile.ZipFile(reviewed_apk, "w") as archive:
                archive.writestr("assets/plain.txt", b"not native")
                archive.writestr(reviewed_name, reviewed_data)
            rows = apk_policy.inspect_apk(reviewed_apk)
            if [row[:2] for row in rows] != [(reviewed_name, reviewed_digest)]:
                raise AssertionError(f"reviewed native inventory mismatch: {rows}")
            changed_data = bytearray(reviewed_data)
            changed_data[-1] = 1
            changed_hash_apk = root / "changed-reviewed-native.apk"
            with zipfile.ZipFile(changed_hash_apk, "w") as archive:
                archive.writestr(reviewed_name, changed_data)
            must_fail(
                "reviewed ELF hash",
                lambda: apk_policy.inspect_apk(changed_hash_apk),
                apk_policy.ApkPolicyError,
                "reviewed native APK entry checksum mismatch",
            )
            for label, name, data, error in (
                ("asset ELF", "assets/payload.dat", reviewed_data, "unreviewed ELF APK entry"),
                ("renamed ELF", "lib/arm64-v8a/renamed.bin", reviewed_data, "unreviewed ELF APK entry"),
                ("invalid native-looking asset", "assets/payload.so", b"not ELF", "native-looking APK entry is not ELF"),
                ("non-normalized ELF path", "lib/arm64-v8a//libfixture.so", reviewed_data, "unsafe or non-normalized APK entry"),
            ):
                mutated_apk = root / f"{label.replace(' ', '-')}.apk"
                with zipfile.ZipFile(mutated_apk, "w") as archive:
                    archive.writestr(reviewed_name, reviewed_data)
                    archive.writestr(name, data)
                must_fail(
                    label,
                    lambda apk=mutated_apk: apk_policy.inspect_apk(apk),
                    apk_policy.ApkPolicyError,
                    error,
                )
        finally:
            apk_policy.native_allowlist = original_allowlist
            apk_policy.inspect_manifest = original_manifest_inspection
            apk_policy.bundled_assets = original_bundled_assets

        font_data = b"reviewed font bytes"
        asset_list = root / "bundled-assets.tsv"
        asset_list.write_text(
            "f:rubik:1\tsrc/design/src/main/res/font/rubik.ttf\t"
            + apk_policy.sha256_bytes(font_data) + "\tOFL-1.1\tcopyright\thttps://example.test/font\tLICENSES/OFL-1.1.txt\n",
            encoding="utf-8",
        )
        reviewed_assets = apk_policy.bundled_assets(asset_list)
        packaged_font = "res/aB.ttf"
        analyzer = Path("/fixture/apkanalyzer")
        with (
            mock.patch.object(apk_policy, "native_allowlist", return_value={}),
            mock.patch.object(apk_policy, "inspect_manifest"),
            mock.patch.object(apk_policy, "bundled_assets", return_value=reviewed_assets),
            mock.patch.object(apk_policy, "find_apkanalyzer", return_value=analyzer),
            mock.patch.object(apk_policy, "run_tool") as resource_value,
        ):
            resource_value.return_value = subprocess.CompletedProcess([], 0, stdout=packaged_font + "\n")
            font_apk = root / "reviewed-font.apk"
            with zipfile.ZipFile(font_apk, "w") as archive:
                archive.writestr(packaged_font, font_data)
            apk_policy.inspect_apk(font_apk)
            resource_value.assert_called_once_with(
                [str(analyzer), "resources", "value", "--name", "rubik", "--type", "font", "--config", "default", str(font_apk)],
                "rubik resource resolution",
            )
            for label, entries, error in (
                ("missing packaged font", [], "reviewed bundled asset absent from APK"),
                ("changed packaged font", [(packaged_font, b"swapped font bytes")], "reviewed bundled asset checksum mismatch"),
            ):
                mutated_apk = root / f"{label.replace(' ', '-')}.apk"
                with zipfile.ZipFile(mutated_apk, "w") as archive:
                    for name, data in entries:
                        archive.writestr(name, data)
                must_fail(label, lambda apk=mutated_apk: apk_policy.inspect_apk(apk), apk_policy.ApkPolicyError, error)
            resource_value.return_value = subprocess.CompletedProcess([], 0, stdout="")
            must_fail("missing font resource", lambda: apk_policy.inspect_apk(font_apk),
                apk_policy.ApkPolicyError, "compiled rubik resource is absent")

        dependency = root / "dependencies.tsv"
        licenses = root / "licenses.tsv"
        sbom = root / "bom.json"
        dependency.write_text("coordinate\tartifactSha256\tlicense\tcopyright\tsource\ng:n:1\t\tMIT\tc\ts\n", encoding="utf-8")
        licenses.write_text("coordinate\tlicense\tcopyright\tsource\tlicenseText\ng:n:1\tMIT\tc\ts\tt\n", encoding="utf-8")
        component_ref = "pkg:maven/g/n@1"
        app_ref = "pkg:apk/com.mudlej.mjgallery@0.1.0"
        bom = {"bomFormat": "CycloneDX", "specVersion": "1.6", "version": 1, "metadata": {"component": {"bom-ref": app_ref}}, "components": [{"type": "library", "bom-ref": component_ref, "group": "g", "name": "n", "version": "1"}], "dependencies": [{"ref": app_ref, "dependsOn": [component_ref]}, {"ref": component_ref, "dependsOn": []}]}
        for label, edges in (
            ("unknown edge", [{"ref": app_ref, "dependsOn": ["unknown"]}, {"ref": component_ref, "dependsOn": []}]),
            ("self edge", [{"ref": app_ref, "dependsOn": [app_ref]}, {"ref": component_ref, "dependsOn": []}]),
            ("duplicate target", [{"ref": app_ref, "dependsOn": [component_ref, component_ref]}, {"ref": component_ref, "dependsOn": []}]),
            ("missing edge", [{"ref": app_ref, "dependsOn": [component_ref]}]),
        ):
            bom["dependencies"] = edges
            sbom.write_text(json.dumps(bom), encoding="utf-8")
            must_fail(label, lambda: apk_policy.check_reconciliation(dependency, licenses, sbom, set(), set()), apk_policy.ApkPolicyError)
        bom["dependencies"] = [{"ref": app_ref, "dependsOn": [component_ref]}, {"ref": component_ref, "dependsOn": []}]
        sbom.write_text(json.dumps(bom), encoding="utf-8")
        apk_policy.check_reconciliation(dependency, licenses, sbom, set(), set())
        must_fail("packaged native source component missing from licenses",
            lambda: apk_policy.check_reconciliation(dependency, licenses, sbom, set(), {"w:webp:1"}),
            apk_policy.ApkPolicyError, "native source components missing from license inventory")
        licenses.write_text("coordinate\tlicense\tcopyright\tsource\tlicenseText\ng:n:1\tMIT\tc\ts\tt\nw:webp:1\tBSD-3-Clause\tc\ts\tt\n", encoding="utf-8")
        must_fail("packaged native source component missing from SBOM",
            lambda: apk_policy.check_reconciliation(dependency, licenses, sbom, set(), {"w:webp:1"}),
            apk_policy.ApkPolicyError, "dependency/SBOM mismatch")
        must_fail("native source licensed as a Maven dependency",
            lambda: apk_policy.check_reconciliation(dependency, licenses, sbom, set(), set()),
            apk_policy.ApkPolicyError, "dependency/license inventory mismatch")
        native_ref = "pkg:generic/webp@1?download_url=s"
        native_bom = json.loads(json.dumps(bom))
        native_bom["components"].insert(0, {"type": "library", "bom-ref": native_ref, "group": "w", "name": "webp", "version": "1"})
        native_bom["dependencies"] = [{"ref": app_ref, "dependsOn": [native_ref, component_ref]}, {"ref": native_ref, "dependsOn": []},
            {"ref": component_ref, "dependsOn": []}]
        sbom.write_text(json.dumps(native_bom), encoding="utf-8")
        apk_policy.check_reconciliation(dependency, licenses, sbom, set(), {"w:webp:1"})
        if apk_policy.native_source_coordinates() != {"org.webmproject:libwebp:1.6.0"}:
            raise AssertionError("reviewed native source coordinates changed")
        sbom.write_text(json.dumps(bom), encoding="utf-8")
        licenses.write_text("coordinate\tlicense\tcopyright\tsource\tlicenseText\nf:font:1\tOFL-1.1\tc\ts\tt\ng:n:1\tMIT\tc\ts\tt\n", encoding="utf-8")
        must_fail("bundled asset missing from SBOM", lambda: apk_policy.check_reconciliation(dependency, licenses, sbom, {"f:font:1"}, set()),
            apk_policy.ApkPolicyError, "bundled asset/SBOM mismatch")
        must_fail("bundled asset missing from licenses", lambda: apk_policy.check_reconciliation(dependency, licenses, sbom, {"f:font:2"}, set()),
            apk_policy.ApkPolicyError, "bundled assets missing from license inventory")

        profile_root = root / "profile"
        source = profile_root / "baseline-prof.txt"
        source.parent.mkdir(parents=True)
        source.write_text("Lcom/mudlej/mjgallery/MjGalleryApplication;\nLcom/mudlej/mjgallery/MainActivity;\n", encoding="utf-8")
        for variant in ("release", "benchmark"):
            for stage in ("merged_art_profile", "combined_art_profile", "r8_art_profile"):
                path = profile_root / "intermediates" / stage / variant / "task/baseline-prof.txt"
                path.parent.mkdir(parents=True)
                path.write_text(source.read_text(encoding="utf-8"), encoding="utf-8")
            for stage, name in (("binary_art_profile", "baseline.prof"), ("binary_art_profile_metadata", "baseline.profm")):
                path = profile_root / "intermediates" / stage / variant / "task" / name
                path.parent.mkdir(parents=True)
                path.write_bytes(b"compiled")
            output_root = profile_root / "outputs/apk" / variant
            output_root.mkdir(parents=True)
            with zipfile.ZipFile(output_root / f"{variant}.apk", "w") as archive:
                archive.writestr("assets/dexopt/baseline.prof", b"compiled")
                archive.writestr("assets/dexopt/baseline.profm", b"compiled metadata")
            result = subprocess.run(
                [
                    sys.executable,
                    str(ROOT / "scripts/check-baseline-profile.py"),
                    "--source",
                    str(source),
                    "--intermediates-root",
                    str(profile_root / "intermediates"),
                    "--search-root",
                    str(output_root),
                    "--variant",
                    variant,
                ],
                check=False,
                capture_output=True,
                text=True,
            )
            require_process_passed(f"{variant} profile source/intermediate/R8/APK consumption", result)

        release_merged = profile_root / "intermediates/merged_art_profile/release/task/baseline-prof.txt"
        release_merged.unlink()
        must_fail(
            "release profile missing merged input",
            lambda: profile.check_profile_inputs(source, profile_root / "intermediates", "release"),
            ValueError,
            "committed profile did not reach merged_art_profile for release",
        )
        release_merged.write_text(source.read_text(encoding="utf-8"), encoding="utf-8")
        benchmark_r8 = profile_root / "intermediates/r8_art_profile/benchmark/task/baseline-prof.txt"
        benchmark_r8.unlink()
        must_fail(
            "benchmark profile missing R8 input",
            lambda: profile.check_profile_inputs(source, profile_root / "intermediates", "benchmark"),
            ValueError,
            "committed profile did not reach r8_art_profile for benchmark",
        )
        benchmark_r8.write_text(source.read_text(encoding="utf-8"), encoding="utf-8")

        benchmark_apk = profile_root / "outputs/apk/benchmark/benchmark.apk"
        with zipfile.ZipFile(benchmark_apk, "w") as archive:
            archive.writestr("assets/dexopt/baseline.prof", b"compiled")
        missing_benchmark_profile = subprocess.run(
            [
                sys.executable,
                str(ROOT / "scripts/check-baseline-profile.py"),
                "--source",
                str(source),
                "--intermediates-root",
                str(profile_root / "intermediates"),
                "--search-root",
                str(benchmark_apk.parent),
                "--variant",
                "benchmark",
            ],
            check=False,
            capture_output=True,
            text=True,
        )
        require_process_failed(
            "benchmark APK missing compiled profile metadata",
            missing_benchmark_profile,
            ("native AGP profile artifacts are absent", "benchmark.apk"),
        )

        if args.python_only:
            print("Python policy controls passed; embedded Gradle lifecycle checks not run (--python-only)")
            return

        resolution_root = root / "strict-lifecycle-resolution"
        copy_project_for_resolution(resolution_root)
        metadata_path = resolution_root / "gradle/verification-metadata.xml"
        buildscript_lock_path = resolution_root / "buildscript-gradle.lockfile"
        app_lock_path = resolution_root / "src/app/gradle.lockfile"
        real_metadata = (ROOT / "gradle/verification-metadata.xml").read_bytes()
        real_buildscript_lock = (ROOT / "buildscript-gradle.lockfile").read_bytes()
        real_app_lock = (ROOT / "src/app/gradle.lockfile").read_bytes()

        require_process_passed(
            "real checksum and lock metadata strict lifecycle baseline",
            run_strict_lifecycle(resolution_root),
        )
        for label, remove_hashes in (
            ("wrong real KGP SHA-256", False),
            ("missing real KGP SHA-256", True),
        ):
            metadata_path.write_bytes(real_metadata)
            buildscript_lock_path.write_bytes(real_buildscript_lock)
            app_lock_path.write_bytes(real_app_lock)
            mutate_kgp_verification_metadata(metadata_path, remove_hashes=remove_hashes)
            require_process_failed(
                label,
                run_strict_lifecycle(resolution_root),
                ("dependency verification failed", "kotlin-gradle-plugin"),
            )

        metadata_path.write_bytes(real_metadata)
        buildscript_lock_path.write_bytes(real_buildscript_lock)
        app_lock_path.write_bytes(real_app_lock)
        kgp_lock_row = "org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.0=classpath\n"
        buildscript_lock = buildscript_lock_path.read_text(encoding="utf-8")
        if buildscript_lock.count(kgp_lock_row) != 1:
            raise AssertionError("real buildscript lock lacks the exact reviewed KGP coordinate row")
        buildscript_lock_path.write_text(buildscript_lock.replace(kgp_lock_row, ""), encoding="utf-8")
        require_process_failed(
            "missing real KGP lock coordinate row",
            run_strict_lifecycle(resolution_root),
            ("dependency lock", "org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.0"),
        )

        metadata_path.write_bytes(real_metadata)
        buildscript_lock_path.write_bytes(real_buildscript_lock)
        app_lock_path.write_bytes(real_app_lock)
        app_lock = app_lock_path.read_text(encoding="utf-8")
        activity_prefix = "androidx.activity:activity-compose:1.13.0="
        activity_rows = [line for line in app_lock.splitlines() if line.startswith(activity_prefix)]
        if len(activity_rows) != 1:
            raise AssertionError("real app lock lacks the exact activity-compose coordinate row")
        activity_row = activity_rows[0]
        coordinate, scopes_text = activity_row.split("=", 1)
        scopes = scopes_text.split(",")
        if scopes.count("releaseRuntimeClasspath") != 1:
            raise AssertionError("real activity-compose lock row lacks releaseRuntimeClasspath")
        scopes.remove("releaseRuntimeClasspath")
        mutated_activity_row = f"{coordinate}={','.join(scopes)}"
        app_lock_path.write_text(app_lock.replace(activity_row, mutated_activity_row), encoding="utf-8")
        require_process_failed(
            "missing real releaseRuntimeClasspath lock row",
            run_strict_lifecycle(resolution_root),
            ("dependency lock", "androidx.activity:activity-compose:1.13.0"),
        )

    print("all controlled supply-chain policy mutations failed as required")


if __name__ == "__main__":
    main()
