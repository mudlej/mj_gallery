#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 Mudlej
# SPDX-License-Identifier: GPL-3.0-or-later

from __future__ import annotations

import argparse
import hashlib
import os
from pathlib import Path, PurePosixPath
import re
import shutil
import subprocess
import sys
from typing import Iterable
import xml.etree.ElementTree as ElementTree

ROOT = Path(__file__).resolve().parents[1]
DEFAULT_MANIFEST = ROOT / "supply-chain/toolchain.sha256"
FORMAT = "mj-gallery-toolchain-sha256-v1"
FIXED_RUNTIME_PATHS = (
    Path("/bin/bash"),
    Path("/bin/ls"),
    Path("/bin/sh"),
    Path("/usr/bin/basename"),
    Path("/usr/bin/cmp"),
    Path("/usr/bin/dirname"),
    Path("/usr/bin/env"),
    Path("/usr/bin/expr"),
    Path("/usr/bin/ldd"),
    Path("/usr/bin/git"),
    Path("/usr/bin/gpg"),
    Path("/usr/bin/keytool"),
    Path("/usr/bin/sha256sum"),
    Path("/usr/bin/java"),
    Path("/usr/bin/python3"),
    Path("/usr/bin/sed"),
    Path("/usr/bin/uname"),
    Path("/usr/bin/tr"),
    Path("/usr/bin/unshare"),
    Path("/usr/bin/which"),
    Path("/usr/bin/xargs"),
)
FORBIDDEN_RUNTIME_ENVIRONMENT = (
    "APK_ANALYZER_OPTS",
    "APKANALYZER_OPTS",
    "JAVA_TOOL_OPTIONS",
    "JDK_JAVA_OPTIONS",
    "LD_AUDIT",
    "LD_LIBRARY_PATH",
    "LD_PRELOAD",
    "PYTHONHOME",
    "PYTHONPATH",
    "_JAVA_OPTIONS",
)


class ToolchainManifestError(RuntimeError):
    pass


def fail(message: str) -> None:
    raise ToolchainManifestError(message)


def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def sha256_sdk_package(path: Path) -> str:
    namespaces: dict[str, str] = {}
    root = None
    for event, item in ElementTree.iterparse(path, events=("start-ns", "start")):
        if event == "start-ns":
            namespaces[item[0]] = item[1]
        elif root is None:
            root = item
    packages = [element for element in root.iter() if element.tag.rpartition("}")[2] == "localPackage"]
    if len(packages) != 1:
        fail(f"SDK package metadata must describe one package: {path}")
    package = packages[0]

    def local(element: ElementTree.Element) -> str:
        return element.tag.rpartition("}")[2]

    def resolved(value: str) -> str:
        prefix, _, name = value.rpartition(":")
        return f"{{{namespaces.get(prefix, prefix)}}}{name}" if prefix else name

    def describe(element: ElementTree.Element) -> list:
        attributes = sorted(
            (key.rpartition("}")[2], resolved(value) if key.rpartition("}")[2] == "type" else value)
            for key, value in element.attrib.items()
        )
        return [local(element), attributes, (element.text or "").strip(), [describe(child) for child in element]]

    licenses = {
        element.get("id"): (element.text or "").strip()
        for element in root
        if local(element) == "license"
    }
    used = sorted({element.get("ref") for element in package.iter() if local(element) == "uses-license"})
    canonical = repr((describe(package), [(ref, licenses.get(ref)) for ref in used]))
    return hashlib.sha256(canonical.encode("utf-8")).hexdigest()


def sha256_link(path: Path) -> str:
    return hashlib.sha256(os.fsencode(os.readlink(path))).hexdigest()


def require_plain_absolute_directory(path: Path, label: str) -> Path:
    if not path.is_absolute() or path.is_symlink() or not path.is_dir():
        fail(f"{label} must be an absolute, non-symlink directory: {path}")
    return path


def discover_roots() -> dict[str, Path]:
    sdk_text = os.environ.get("ANDROID_SDK_ROOT") or os.environ.get("ANDROID_HOME")
    if not sdk_text:
        fail("ANDROID_SDK_ROOT or ANDROID_HOME must name the reviewed Android SDK")
    sdk = Path(sdk_text).expanduser()
    if not sdk.is_absolute():
        fail("Android SDK root must be absolute")
    sdk = require_plain_absolute_directory(sdk, "Android SDK root")
    if os.environ.get("ANDROID_SDK_ROOT") and os.environ.get("ANDROID_HOME"):
        if Path(os.environ["ANDROID_SDK_ROOT"]) != Path(os.environ["ANDROID_HOME"]):
            fail("ANDROID_SDK_ROOT and ANDROID_HOME must name the same lexical path")

    java_command = shutil.which("java")
    if not java_command:
        fail("java is required to identify the reviewed JDK")
    java = Path(java_command).resolve(strict=True)
    jdk = require_plain_absolute_directory(java.parent.parent, "JDK root")
    python = Path(sys.executable).resolve(strict=True)
    python_stdlib = Path(
        subprocess.run(
            [str(python), "-I", "-c", "import sysconfig; print(sysconfig.get_path('stdlib'))"],
            check=True,
            capture_output=True,
            text=True,
            env={"PATH": "/usr/bin:/bin", "LANG": "C.UTF-8", "LC_ALL": "C.UTF-8"},
        ).stdout.strip()
    )
    return {
        "android-build-tools": require_plain_absolute_directory(sdk / "build-tools/36.0.0", "Android Build Tools root"),
        "android-cmake": require_plain_absolute_directory(sdk / "cmake/3.22.1", "Android CMake root"),
        "android-cmdline-tools": require_plain_absolute_directory(sdk / "cmdline-tools/latest", "Android command-line tools root"),
        "android-platform": require_plain_absolute_directory(sdk / "platforms/android-37.0", "Android platform root"),
        "android-ndk": require_plain_absolute_directory(sdk / "ndk/28.2.13676358", "Android NDK root"),
        "jdk": jdk,
        "python-stdlib": require_plain_absolute_directory(python_stdlib, "Python standard-library root"),
        "proof-git-core": require_plain_absolute_directory(Path("/usr/lib/git-core"), "Git proof-tool root"),
    }


def walk_root(root: Path, sdk: bool = False) -> dict[tuple[str, str], str]:
    entries: dict[tuple[str, str], str] = {}
    for directory, directory_names, file_names in os.walk(root, topdown=True, followlinks=False):
        current = Path(directory)
        directory_names.sort()
        file_names.sort()
        if sdk and "__pycache__" in directory_names:
            directory_names.remove("__pycache__")
        for name in list(directory_names):
            path = current / name
            if path.is_symlink():
                relative = path.relative_to(root).as_posix()
                entries[("link", relative)] = sha256_link(path)
                directory_names.remove(name)
        for name in file_names:
            path = current / name
            relative = path.relative_to(root).as_posix()
            if path.is_symlink():
                kind, digest = "link", sha256_link(path)
            elif path.is_file() and sdk and relative == "package.xml":
                kind, digest = "file", sha256_sdk_package(path)
            elif path.is_file():
                kind, digest = "file", sha256_file(path)
            else:
                fail(f"toolchain root contains a non-file input: {path}")
            entries[(kind, relative)] = digest
    return entries


def is_elf(path: Path) -> bool:
    try:
        if path.is_symlink() or not path.is_file():
            return False
        with path.open("rb") as stream:
            header = stream.read(18)
        if len(header) != 18 or header[:4] != b"\x7fELF":
            return False
        byte_order = "little" if header[5] == 1 else "big"
        return int.from_bytes(header[16:18], byte_order) in {2, 3}
    except OSError as error:
        fail(f"could not inspect runtime input {path}: {error}")


def linked_libraries(path: Path) -> set[Path]:
    environment = {"PATH": "/usr/bin:/bin", "LANG": "C.UTF-8", "LC_ALL": "C.UTF-8"}
    result = subprocess.run(
        ["/usr/bin/ldd", str(path)],
        check=False,
        capture_output=True,
        text=True,
        env=environment,
    )
    if result.returncode != 0:
        error = (result.stderr or result.stdout).strip()
        if "not a dynamic executable" in error or "invalid ELF header" in error:
            return set()
        fail(f"could not resolve ELF runtime closure for {path}: {error}")
    libraries: set[Path] = set()
    for line in result.stdout.splitlines():
        match = re.search(r"(?:=>\s+)?(/[^\s(]+)", line)
        if match:
            libraries.add(Path(match.group(1)))
    return libraries


def add_path_and_link_target(paths: set[Path], path: Path) -> None:
    if not path.is_absolute() or not path.exists():
        fail(f"required runtime input is absent: {path}")
    cursor = path
    seen: set[Path] = set()
    while cursor.is_symlink():
        if cursor in seen:
            fail(f"runtime input has a symlink cycle: {path}")
        seen.add(cursor)
        paths.add(cursor)
        target = Path(os.readlink(cursor))
        cursor = target if target.is_absolute() else cursor.parent / target
    paths.add(cursor.resolve(strict=True))


def runtime_paths(roots: dict[str, Path]) -> set[Path]:
    paths: set[Path] = set()
    add_path_and_link_target(paths, Path(sys.executable))
    for fixed in FIXED_RUNTIME_PATHS:
        add_path_and_link_target(paths, fixed)

    root_files: list[Path] = []
    for root in roots.values():
        for directory, directory_names, file_names in os.walk(root, topdown=True, followlinks=False):
            current = Path(directory)
            directory_names[:] = sorted(name for name in directory_names if not (current / name).is_symlink())
            root_files.extend(current / name for name in sorted(file_names))
    pending = [path for path in [*root_files, *paths] if is_elf(path)]
    inspected: set[Path] = set()
    while pending:
        binary = pending.pop()
        canonical = binary.resolve(strict=True)
        if canonical in inspected:
            continue
        inspected.add(canonical)
        for library in linked_libraries(canonical):
            before = set(paths)
            add_path_and_link_target(paths, library)
            for discovered in paths - before:
                if is_elf(discovered):
                    pending.append(discovered)
    root_resolved = tuple(root.resolve(strict=True) for root in roots.values())
    return {
        path
        for path in paths
        if not any(path == root or path.is_relative_to(root) for root in root_resolved)
    }


def external_entries(roots: dict[str, Path]) -> dict[tuple[str, str], str]:
    entries: dict[tuple[str, str], str] = {}
    for path in sorted(runtime_paths(roots), key=str):
        if path.is_symlink():
            kind, digest = "external-link", sha256_link(path)
        elif path.is_file():
            kind, digest = "external-file", sha256_file(path)
        else:
            fail(f"runtime closure contains a non-file input: {path}")
        entries[(kind, str(path))] = digest
    return entries


def render_manifest(
    roots: dict[str, Path],
    root_entries: dict[str, dict[tuple[str, str], str]],
    externals: dict[tuple[str, str], str],
) -> str:
    lines = [FORMAT]
    lines.extend(f"root\t{label}\t{path}" for label, path in sorted(roots.items()))
    for label in sorted(root_entries):
        for (kind, relative), digest in sorted(root_entries[label].items()):
            lines.append(f"{kind}\t{label}\t{relative}\t{digest}")
    for (kind, path), digest in sorted(externals.items()):
        lines.append(f"{kind}\t{path}\t{digest}")
    return "\n".join(lines) + "\n"


def parse_manifest(path: Path) -> tuple[dict[str, Path], dict[str, dict[tuple[str, str], str]], dict[tuple[str, str], str]]:
    try:
        lines = path.read_text(encoding="utf-8").splitlines()
    except OSError as error:
        fail(f"could not read reviewed toolchain manifest {path}: {error}")
    if not lines or lines[0] != FORMAT:
        fail(f"toolchain manifest has the wrong format marker: {path}")
    roots: dict[str, Path] = {}
    root_entries: dict[str, dict[tuple[str, str], str]] = {}
    externals: dict[tuple[str, str], str] = {}
    digest_pattern = re.compile(r"[0-9a-f]{64}")
    for line in lines[1:]:
        fields = line.split("\t")
        if len(fields) == 3 and fields[0] == "root":
            _, label, raw_path = fields
            candidate = Path(raw_path)
            if not label or label in roots or not candidate.is_absolute():
                fail(f"invalid or duplicate toolchain root row: {line}")
            roots[label] = candidate
            root_entries[label] = {}
        elif len(fields) == 4 and fields[0] in {"file", "link"}:
            kind, label, relative, digest = fields
            normalized = PurePosixPath(relative)
            if (
                label not in roots
                or not relative
                or normalized.is_absolute()
                or normalized.as_posix() != relative
                or any(part in {"", ".", ".."} for part in normalized.parts)
                or not digest_pattern.fullmatch(digest)
                or (kind, relative) in root_entries[label]
            ):
                fail(f"invalid or duplicate toolchain content row: {line}")
            root_entries[label][(kind, relative)] = digest
        elif len(fields) == 3 and fields[0] in {"external-file", "external-link"}:
            kind, raw_path, digest = fields
            candidate = Path(raw_path)
            if not candidate.is_absolute() or not digest_pattern.fullmatch(digest) or (kind, raw_path) in externals:
                fail(f"invalid or duplicate toolchain runtime row: {line}")
            externals[(kind, raw_path)] = digest
        else:
            fail(f"unrecognized toolchain manifest row: {line}")
    if render_manifest(roots, root_entries, externals).splitlines() != lines:
        fail("toolchain manifest rows are not in canonical order")
    return roots, root_entries, externals


def verify_manifest(path: Path, actual_roots: dict[str, Path] | None = None) -> None:
    forbidden = sorted(name for name in FORBIDDEN_RUNTIME_ENVIRONMENT if os.environ.get(name))
    if forbidden:
        fail(f"runtime injection environment is prohibited during proof: {', '.join(forbidden)}")
    reviewed_roots, reviewed_entries, reviewed_externals = parse_manifest(path)
    if actual_roots is None:
        sdk_text = os.environ.get("ANDROID_SDK_ROOT") or os.environ.get("ANDROID_HOME")
        if not sdk_text:
            fail("ANDROID_SDK_ROOT or ANDROID_HOME must name the reviewed Android SDK")
        sdk = Path(sdk_text).expanduser().resolve(strict=True)
        if os.environ.get("ANDROID_SDK_ROOT") and os.environ.get("ANDROID_HOME"):
            if Path(os.environ["ANDROID_HOME"]).expanduser().resolve(strict=True) != sdk:
                fail("ANDROID_SDK_ROOT and ANDROID_HOME resolve to different SDKs")
        reviewed_sdk_roots = {
            reviewed_roots["android-build-tools"].parents[1],
            reviewed_roots["android-cmake"].parents[1],
            reviewed_roots["android-cmdline-tools"].parents[1],
            reviewed_roots["android-ndk"].parents[1],
            reviewed_roots["android-platform"].parents[1],
        }
        if reviewed_sdk_roots != {sdk}:
            fail(f"Android SDK path differs from the reviewed manifest: expected {reviewed_sdk_roots}, found {sdk}")
        roots = reviewed_roots
    else:
        roots = actual_roots
        if reviewed_roots != roots:
            fail(f"toolchain roots differ from the reviewed manifest: expected {reviewed_roots}, found {roots}")
    actual_entries = {label: walk_root(root, label.startswith("android-")) for label, root in roots.items()}
    for label in sorted(roots):
        expected_keys = set(reviewed_entries[label])
        actual_keys = set(actual_entries[label])
        missing = sorted(expected_keys - actual_keys)
        extra = sorted(actual_keys - expected_keys)
        if missing or extra:
            fail(f"toolchain manifest entry set mismatch for {label}: missing={missing[:3]} extra={extra[:3]}")
        for key, expected_digest in reviewed_entries[label].items():
            actual_digest = actual_entries[label][key]
            if actual_digest != expected_digest:
                fail(f"toolchain content SHA-256 mismatch: {label}/{key[1]}")
    actual_externals = external_entries(roots)
    missing_external = sorted(set(reviewed_externals) - set(actual_externals))
    extra_external = sorted(set(actual_externals) - set(reviewed_externals))
    if missing_external or extra_external:
        fail(f"toolchain runtime entry set mismatch: missing={missing_external[:3]} extra={extra_external[:3]}")
    for key, expected_digest in reviewed_externals.items():
        if actual_externals[key] != expected_digest:
            fail(f"toolchain runtime SHA-256 mismatch: {key[1]}")


def update_manifest(path: Path) -> None:
    roots = discover_roots()
    root_entries = {label: walk_root(root, label.startswith("android-")) for label, root in roots.items()}
    externals = external_entries(roots)
    payload = render_manifest(roots, root_entries, externals)
    path.parent.mkdir(parents=True, exist_ok=True)
    temporary = path.with_name(path.name + ".new")
    temporary.write_text(payload, encoding="utf-8")
    os.replace(temporary, path)


def main() -> int:
    parser = argparse.ArgumentParser(description="Verify or explicitly update the reviewed toolchain content manifest")
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--check", action="store_true", help="fail unless every reviewed toolchain byte matches")
    mode.add_argument("--update", action="store_true", help="maintainer-only replacement of expected hashes")
    parser.add_argument("--manifest", type=Path, default=DEFAULT_MANIFEST)
    arguments = parser.parse_args()
    try:
        if arguments.update:
            update_manifest(arguments.manifest)
            print(f"updated reviewed toolchain manifest: {arguments.manifest}")
        else:
            verify_manifest(arguments.manifest)
            print(f"reviewed toolchain manifest verified: {arguments.manifest}")
    except (OSError, subprocess.SubprocessError, ToolchainManifestError) as error:
        print(f"Toolchain manifest check failed: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
