#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 Mudlej
# SPDX-License-Identifier: GPL-3.0-or-later

from __future__ import annotations

from collections import deque
import ctypes
import errno
import hashlib
import os
from pathlib import Path
import re
import shutil
import signal
import socket
import stat
import struct
import subprocess
import sys
import platform
import tempfile
import time
from typing import Iterable, NamedTuple
import zipfile


GRADLE_VERSION = "9.5.0"
GRADLE_DISTRIBUTION = f"gradle-{GRADLE_VERSION}-bin"
GRADLE_DISTRIBUTION_SHA256 = "553c78f50dafcd54d65b9a444649057857469edf836431389695608536d6b746"
GRADLE_DISTRIBUTION_TREE_SHA256 = "7fd27000c7853155516834afbfb79d7ca553c4cefc8316d225a8e2f645d4e80c"
WRAPPER_JAR_SHA256 = "497c8c2a7e5031f6aa847f88104aa80a93532ec32ee17bdb8d1d2f67a194a9c7"
MAX_EVIDENCE_BYTES = 64 * 1024
MAX_LOG_BYTES = 48 * 1024
EXPECTED_SDK_PATHS = (
    "platform-tools/adb",
    "cmdline-tools/latest/bin/apkanalyzer",
    "platforms/android-37.0/android.jar",
    "build-tools/36.0.0/apksigner",
    "build-tools/36.0.0/aapt2",
    "build-tools/36.0.0/source.properties",
    "ndk/28.2.13676358/source.properties",
    "cmake/3.22.1/source.properties",
)
EXPECTED_SDK_REVISIONS = (
    ("build-tools/36.0.0/source.properties", "36.0.0"),
    ("ndk/28.2.13676358/source.properties", "28.2.13676358"),
    ("cmake/3.22.1/source.properties", "3.22.1"),
)
EXCLUDED_DIRECTORY_NAMES = {
    ".cxx",
    ".externalNativeBuild",
    ".git",
    ".gradle",
    ".idea",
    ".kotlin",
    "__pycache__",
    "build",
    "captures",
    "out",
}
EXCLUDED_FILE_SUFFIXES = {".aab", ".apk", ".class", ".o", ".pyc"}
HANDOFF_FILES = (
    "release-unsigned.apk",
    "release-androidTest.apk",
    "release-control.lockfile",
    "release-dependencies.tsv",
    "release-licenses.tsv",
    "mj-gallery.cdx.json",
    "release-native.tsv",
)
HANDOFF_HASH_MANIFEST = "SHA256SUMS"


class ReleaseProofError(RuntimeError):
    pass


class Evidence:
    def __init__(self, path: Path) -> None:
        self.path = path
        self.facts: list[str] = ["evidence_schema=mj-gallery-isolated-release-v2"]
        self.log: deque[str] = deque()
        self.log_bytes = 0

    def fact(self, name: str, value: object) -> None:
        self.facts.append(f"{name}={value}")

    def output(self, line: str) -> None:
        encoded_size = len(line.encode("utf-8", errors="replace"))
        self.log.append(line)
        self.log_bytes += encoded_size
        while self.log and self.log_bytes > MAX_LOG_BYTES:
            removed = self.log.popleft()
            self.log_bytes -= len(removed.encode("utf-8", errors="replace"))

    def write(self, status: str, error: str | None) -> None:
        lines = [
            "MJ Gallery isolated release evidence",
            f"status={status}",
            *self.facts,
        ]
        if error:
            lines.append(f"error={error}")
        lines.extend(("", "bounded_command_output_tail:", *self.log))
        payload = ("\n".join(lines).rstrip() + "\n").encode("utf-8", errors="replace")
        if len(payload) > MAX_EVIDENCE_BYTES:
            payload = payload[: MAX_EVIDENCE_BYTES - 20] + b"\n[report truncated]\n"
        self.path.write_bytes(payload)
        self.path.chmod(0o600)


def fail(message: str) -> None:
    raise ReleaseProofError(message)


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def is_relative_to(path: Path, parent: Path) -> bool:
    try:
        path.relative_to(parent)
        return True
    except ValueError:
        return False


def discover_repository_root() -> Path:
    script = Path(__file__).resolve()
    for candidate in script.parents:
        if (
            (candidate / "gradlew").is_file()
            and (candidate / "settings.gradle.kts").is_file()
            and (candidate / "gradle/wrapper/gradle-wrapper.properties").is_file()
        ):
            if script.parent != candidate / "scripts":
                fail(f"release verifier must reside directly below the repository scripts directory: {script}")
            return candidate
    fail(f"could not discover repository root from {script}")


def require_environment(root: Path, evidence: Evidence) -> tuple[Path, Path, int, Path, Path]:
    source_epoch_text = os.environ.get("SOURCE_DATE_EPOCH", "")
    if not re.fullmatch(r"[1-9][0-9]*", source_epoch_text):
        fail("SOURCE_DATE_EPOCH must be a positive deterministic source epoch")
    source_epoch = int(source_epoch_text)

    sdk_root_text = os.environ.get("ANDROID_SDK_ROOT")
    android_home_text = os.environ.get("ANDROID_HOME")
    if not sdk_root_text and not android_home_text:
        fail("ANDROID_SDK_ROOT or ANDROID_HOME must name the pinned Android SDK")
    sdk_root = Path(sdk_root_text or android_home_text or "").expanduser().resolve(strict=True)
    if sdk_root_text and android_home_text:
        android_home = Path(android_home_text).expanduser().resolve(strict=True)
        if android_home != sdk_root:
            fail("ANDROID_SDK_ROOT and ANDROID_HOME resolve to different SDKs")

    java_path = Path("/usr/lib/jvm/java-17-openjdk-amd64/bin/java")
    python_path = Path("/usr/bin/python3.11")
    if not java_path.is_file() or not python_path.is_file():
        fail("reviewed absolute Java and Python proof tools are absent")
    toolchain_check = subprocess.run(
        [str(python_path), "-I", str(root / "scripts/update-toolchain-manifest.py"), "--check"],
        check=False,
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
    )
    if toolchain_check.returncode != 0:
        fail(f"reviewed toolchain content verification failed: {toolchain_check.stdout.strip()}")
    for relative in EXPECTED_SDK_PATHS:
        required = sdk_root / relative
        if not required.is_file():
            fail(f"missing pinned Android SDK input: {required}")
    for relative, revision in EXPECTED_SDK_REVISIONS:
        normalized = re.sub(r"[ \t]+", "", (sdk_root / relative).read_text(encoding="utf-8"))
        if f"Pkg.Revision={revision}" not in normalized.splitlines():
            fail(f"Android SDK component does not match reviewed revision {revision}: {sdk_root / relative}")
    for executable in (
        sdk_root / "platform-tools/adb",
        sdk_root / "build-tools/36.0.0/aapt2",
        sdk_root / "build-tools/36.0.0/apksigner",
        sdk_root / "cmdline-tools/latest/bin/apkanalyzer",
    ):
        if not os.access(executable, os.X_OK):
            fail(f"pinned Android SDK tool is not executable: {executable}")

    java_result = subprocess.run(
        [str(java_path), "-version"],
        check=False,
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
    )
    java_banner = java_result.stdout.splitlines()[0] if java_result.stdout else ""
    if java_result.returncode != 0 or not re.search(r'\bversion "17(?:\.|\")', java_banner):
        fail(f"Java 17 is required, found: {java_banner or 'unavailable'}")

    wrapper_jar = root / "gradle/wrapper/gradle-wrapper.jar"
    wrapper_properties = root / "gradle/wrapper/gradle-wrapper.properties"
    if not wrapper_jar.is_file() or sha256(wrapper_jar) != WRAPPER_JAR_SHA256:
        fail("reviewed Gradle wrapper JAR is absent or has the wrong SHA-256")
    properties = wrapper_properties.read_text(encoding="utf-8")
    required_properties = (
        f"distributionUrl=https\\://services.gradle.org/distributions/{GRADLE_DISTRIBUTION}.zip",
        f"distributionSha256Sum={GRADLE_DISTRIBUTION_SHA256}",
        "distributionBase=GRADLE_USER_HOME",
        "zipStoreBase=GRADLE_USER_HOME",
    )
    for required in required_properties:
        if required not in properties:
            fail(f"Gradle wrapper property does not match reviewed pin: {required}")

    trusted_home_text = os.environ.get("GRADLE_USER_HOME")
    trusted_home = Path(trusted_home_text).expanduser() if trusted_home_text else Path.home() / ".gradle"
    trusted_home = trusted_home.resolve(strict=True)
    if is_relative_to(trusted_home, root) or is_relative_to(root, trusted_home):
        fail("trusted Gradle cache must be separate from the source repository")

    evidence.fact("repository_root", root)
    evidence.fact("trusted_gradle_cache", trusted_home)
    evidence.fact("android_sdk_root", sdk_root)
    evidence.fact("java", java_path)
    evidence.fact("java_version", java_banner)
    evidence.fact("python", python_path)
    evidence.fact("gradle_version", GRADLE_VERSION)
    evidence.fact("gradle_distribution_sha256", GRADLE_DISTRIBUTION_SHA256)
    evidence.fact("source_date_epoch", source_epoch)
    evidence.fact("locale", "C.UTF-8")
    evidence.fact("timezone", "UTC")
    evidence.fact("max_workers", 1)
    return sdk_root, trusted_home, source_epoch, java_path, python_path


class SourceEntry(NamedTuple):
    path: str
    kind: str
    size: int
    sha256: str


class SourceManifest(NamedTuple):
    entries: tuple[SourceEntry, ...]
    sha256: str


def source_path_excluded(relative: Path, is_directory: bool) -> bool:
    if any(part in EXCLUDED_DIRECTORY_NAMES for part in relative.parts):
        return True
    if relative.parts and relative.parts[0] == "archived":
        return True
    return not is_directory and (
        relative.name == "local.properties"
        or relative.suffix.lower() in EXCLUDED_FILE_SUFFIXES
    )


def stable_file_digest(path: Path) -> tuple[int, str, bool]:
    flags = os.O_RDONLY | getattr(os, "O_CLOEXEC", 0) | getattr(os, "O_NOFOLLOW", 0)
    try:
        descriptor = os.open(path, flags)
    except OSError as caught:
        fail(f"could not open source input without following links: {path}: {caught}")
    try:
        before = os.fstat(descriptor)
        if not stat.S_ISREG(before.st_mode):
            fail(f"source input is not a regular file: {path}")
        digest = hashlib.sha256()
        size = 0
        while chunk := os.read(descriptor, 1024 * 1024):
            digest.update(chunk)
            size += len(chunk)
        after = os.fstat(descriptor)
    finally:
        os.close(descriptor)
    try:
        current = path.stat(follow_symlinks=False)
    except OSError as caught:
        fail(f"source input disappeared while it was hashed: {path}: {caught}")
    identities = {
        (
            value.st_dev,
            value.st_ino,
            value.st_mode,
            value.st_size,
            value.st_mtime_ns,
            value.st_ctime_ns,
        )
        for value in (before, after, current)
    }
    if len(identities) != 1 or size != before.st_size:
        fail(f"source input changed while its manifest was computed: {path}")
    return size, digest.hexdigest(), bool(before.st_mode & 0o111)


def source_manifest_from_entries(entries: Iterable[SourceEntry]) -> SourceManifest:
    ordered = tuple(sorted(entries, key=lambda entry: os.fsencode(entry.path)))
    if len({entry.path for entry in ordered}) != len(ordered):
        fail("source manifest contains a duplicate path")
    digest = hashlib.sha256()
    digest.update(b"mj-gallery-source-manifest-v1\0")
    for entry in ordered:
        path_bytes = os.fsencode(entry.path)
        kind_bytes = entry.kind.encode("ascii")
        digest.update(struct.pack(">Q", len(path_bytes)))
        digest.update(path_bytes)
        digest.update(struct.pack(">Q", len(kind_bytes)))
        digest.update(kind_bytes)
        digest.update(struct.pack(">Q", entry.size))
        digest.update(bytes.fromhex(entry.sha256))
    return SourceManifest(ordered, digest.hexdigest())


def enumerate_source_manifest(root: Path, apply_exclusions: bool = True) -> SourceManifest:
    if root.is_symlink() or not root.is_dir():
        fail(f"source root is not a real directory: {root}")
    entries: list[SourceEntry] = []
    empty_digest = hashlib.sha256(b"").hexdigest()

    def visit(directory: Path, relative_directory: Path) -> None:
        try:
            children = sorted(os.scandir(directory), key=lambda child: os.fsencode(child.name))
        except OSError as caught:
            fail(f"could not enumerate source directory {directory}: {caught}")
        for child in children:
            relative = relative_directory / child.name
            try:
                metadata = child.stat(follow_symlinks=False)
            except OSError as caught:
                fail(f"could not inspect source input {child.path}: {caught}")
            is_directory = stat.S_ISDIR(metadata.st_mode)
            if apply_exclusions and source_path_excluded(relative, is_directory):
                continue
            path = Path(child.path)
            if stat.S_ISLNK(metadata.st_mode):
                fail(f"repository input contains a symlink, which cannot be safely isolated: {path}")
            if is_directory:
                entries.append(SourceEntry(relative.as_posix(), "directory", 0, empty_digest))
                visit(path, relative)
            elif stat.S_ISREG(metadata.st_mode):
                size, content_digest, executable = stable_file_digest(path)
                kind = "executable" if executable else "file"
                entries.append(SourceEntry(relative.as_posix(), kind, size, content_digest))
            else:
                fail(f"repository input has an unsupported filesystem type: {path}")

    visit(root, Path())
    return source_manifest_from_entries(entries)


def require_manifest_match(expected: SourceManifest, observed: SourceManifest, subject: str) -> None:
    if expected == observed:
        return
    expected_by_path = {entry.path: entry for entry in expected.entries}
    observed_by_path = {entry.path: entry for entry in observed.entries}
    changed = sorted(
        path
        for path in expected_by_path.keys() & observed_by_path.keys()
        if expected_by_path[path] != observed_by_path[path]
    )
    missing = sorted(expected_by_path.keys() - observed_by_path.keys())
    added = sorted(observed_by_path.keys() - expected_by_path.keys())
    detail = (
        f"missing={missing[:3]}, added={added[:3]}, changed={changed[:3]}"
        if missing or added or changed
        else "canonical digest differs"
    )
    fail(f"{subject} does not match the bound source manifest ({detail})")


def git_command(root: Path, arguments: list[str]) -> subprocess.CompletedProcess[bytes]:
    git = Path("/usr/bin/git")
    gpg = Path("/usr/bin/gpg")
    if not git.is_file() or not os.access(git, os.X_OK):
        fail("content-pinned Git is required at /usr/bin/git")
    if not gpg.is_file() or not os.access(gpg, os.X_OK):
        fail("content-pinned GnuPG is required at /usr/bin/gpg")
    environment = os.environ.copy()
    environment.update(
        {
            "GIT_CONFIG_NOSYSTEM": "1",
            "GIT_CONFIG_GLOBAL": os.devnull,
            "GIT_OPTIONAL_LOCKS": "0",
            "LC_ALL": "C",
        }
    )
    for name in (
        "GIT_ALTERNATE_OBJECT_DIRECTORIES",
        "GIT_COMMON_DIR",
        "GIT_DIR",
        "GIT_INDEX_FILE",
        "GIT_OBJECT_DIRECTORY",
        "GIT_WORK_TREE",
    ):
        environment.pop(name, None)
    return subprocess.run(
        [
            str(git),
            "-c",
            "gpg.format=openpgp",
            "-c",
            f"gpg.program={gpg}",
            "-c",
            f"gpg.openpgp.program={gpg}",
            "-C",
            str(root),
            *arguments,
        ],
        check=False,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        env=environment,
    )


def require_git_output(root: Path, arguments: list[str], label: str) -> bytes:
    result = git_command(root, arguments)
    if result.returncode != 0:
        detail = result.stderr.decode("utf-8", errors="replace").strip()
        fail(f"{label} failed: {detail or f'exit status {result.returncode}'}")
    return result.stdout


def signed_git_manifest(root: Path, revision: str) -> SourceManifest:
    listing = require_git_output(
        root,
        ["ls-tree", "-rz", "--full-tree", "-r", revision],
        "signed source tree enumeration",
    )
    entries: list[SourceEntry] = []
    directories: set[str] = set()
    empty_digest = hashlib.sha256(b"").hexdigest()
    for record in listing.split(b"\0"):
        if not record:
            continue
        try:
            header, raw_path = record.split(b"\t", 1)
            raw_mode, raw_type, raw_object = header.split(b" ", 2)
        except ValueError:
            fail("Git returned a malformed signed source tree entry")
        relative = Path(os.fsdecode(raw_path))
        if relative.is_absolute() or ".." in relative.parts or relative.as_posix() in ("", "."):
            fail(f"signed source tree contains an unsafe path: {os.fsdecode(raw_path)}")
        if source_path_excluded(relative, False):
            continue
        if raw_type != b"blob" or raw_mode not in (b"100644", b"100755"):
            fail(f"signed source tree contains an unsupported input type: {relative}")
        blob = require_git_output(
            root,
            ["cat-file", "blob", raw_object.decode("ascii")],
            f"signed source blob read for {relative}",
        )
        kind = "executable" if raw_mode == b"100755" else "file"
        entries.append(
            SourceEntry(
                relative.as_posix(),
                kind,
                len(blob),
                hashlib.sha256(blob).hexdigest(),
            )
        )
        parent = relative.parent
        while parent != Path("."):
            directories.add(parent.as_posix())
            parent = parent.parent
    entries.extend(
        SourceEntry(path, "directory", 0, empty_digest)
        for path in directories
    )
    return source_manifest_from_entries(entries)


def evidence_binding(
    identity_kind: str,
    identity: str,
    tree: str,
    manifest_digest: str,
    source_epoch: int,
) -> str:
    digest = hashlib.sha256()
    for value in (
        "mj-gallery-source-evidence-v1",
        identity_kind,
        identity,
        tree,
        manifest_digest,
        str(source_epoch),
    ):
        encoded = value.encode("utf-8")
        digest.update(struct.pack(">Q", len(encoded)))
        digest.update(encoded)
    return digest.hexdigest()


def verify_source_identity(root: Path, source_epoch: int, evidence: Evidence) -> SourceManifest:
    observed = enumerate_source_manifest(root)
    git_metadata = root / ".git"
    reviewed_worktree = os.environ.get("REVIEWED_WORKTREE_SOURCE", "")
    if reviewed_worktree not in ("", "0", "1"):
        fail("REVIEWED_WORKTREE_SOURCE must be 0 or 1 when supplied")
    if (git_metadata.exists() or git_metadata.is_symlink()) and reviewed_worktree != "1":
        revision = os.environ.get("RELEASE_SOURCE_REVISION", "").lower()
        tree = os.environ.get("RELEASE_SOURCE_TREE", "").lower()
        object_pattern = r"(?:[0-9a-f]{40}|[0-9a-f]{64})"
        if not re.fullmatch(object_pattern, revision):
            fail("RELEASE_SOURCE_REVISION must name one exact full Git commit object ID")
        if not re.fullmatch(object_pattern, tree):
            fail("RELEASE_SOURCE_TREE must name the exact reviewed Git tree object ID")
        resolved = require_git_output(
            root,
            ["rev-parse", "--verify", f"{revision}^{{commit}}"],
            "exact signed source revision resolution",
        ).decode("ascii", errors="strict").strip()
        if resolved != revision:
            fail("RELEASE_SOURCE_REVISION did not resolve to that exact commit")
        resolved_tree = require_git_output(
            root,
            ["show", "-s", "--format=%T", revision],
            "signed source tree resolution",
        ).decode("ascii", errors="strict").strip()
        if resolved_tree != tree:
            fail("RELEASE_SOURCE_TREE does not match the exact source revision")
        commit_epoch_text = require_git_output(
            root,
            ["show", "-s", "--format=%ct", revision],
            "signed source commit epoch resolution",
        ).decode("ascii", errors="strict").strip()
        if commit_epoch_text != str(source_epoch):
            fail("SOURCE_DATE_EPOCH does not equal the verified source commit timestamp")
        verification = git_command(root, ["verify-commit", "--raw", revision])
        if verification.returncode != 0:
            detail = verification.stderr.decode("utf-8", errors="replace").strip()
            fail(f"exact source revision does not have a valid signature: {detail or 'verification failed'}")
        expected = signed_git_manifest(root, revision)
        require_manifest_match(expected, observed, "working source tree")
        identity_kind = "signed-git-commit"
        identity = revision
        evidence.fact("source_identity_kind", identity_kind)
        evidence.fact("source_revision", revision)
        evidence.fact("source_git_tree", tree)
        evidence.fact("source_signature_verified", "true")
        evidence.fact("source_epoch_kind", "verified-git-commit-time")
    else:
        identity = os.environ.get("REVIEWED_SOURCE_IDENTITY", "")
        reviewed_digest = os.environ.get("REVIEWED_SOURCE_MANIFEST_SHA256", "").lower()
        if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._:/@+-]{0,255}", identity):
            fail("REVIEWED_SOURCE_IDENTITY must provide a bounded externally reviewed source identity")
        if not re.fullmatch(r"[0-9a-f]{64}", reviewed_digest):
            fail("REVIEWED_SOURCE_MANIFEST_SHA256 must provide the reviewed canonical source-tree digest")
        if observed.sha256 != reviewed_digest:
            fail("copied source inputs do not match REVIEWED_SOURCE_MANIFEST_SHA256")
        identity_kind = "externally-reviewed-source"
        tree = reviewed_digest
        evidence.fact("source_identity_kind", identity_kind)
        evidence.fact("reviewed_source_identity", identity)
        evidence.fact("source_signature_verified", "false")
        evidence.fact("source_epoch_kind", "externally-supplied-deterministic-epoch")
        evidence.fact("source_reviewed_worktree_override", "true" if reviewed_worktree == "1" else "false")
    evidence.fact("source_tree_manifest_schema", "mj-gallery-source-manifest-v1")
    evidence.fact("source_tree_manifest_entries", len(observed.entries))
    evidence.fact("source_tree_manifest_sha256", observed.sha256)
    evidence.fact(
        "source_identity_epoch_binding_sha256",
        evidence_binding(identity_kind, identity, tree, observed.sha256, source_epoch),
    )
    return observed


def copy_repository(
    root: Path,
    checkout: Path,
    expected_manifest: SourceManifest | None = None,
) -> SourceManifest:
    expected = expected_manifest or enumerate_source_manifest(root)
    if checkout.exists():
        fail(f"isolated checkout already exists: {checkout}")
    checkout.mkdir(mode=0o700)
    for entry in expected.entries:
        destination = checkout / Path(entry.path)
        source = root / Path(entry.path)
        if entry.kind == "directory":
            destination.mkdir(mode=0o755)
            continue
        destination.parent.mkdir(parents=True, exist_ok=True)
        size, content_digest, executable = stable_file_digest(source)
        kind = "executable" if executable else "file"
        if (kind, size, content_digest) != (entry.kind, entry.size, entry.sha256):
            fail(f"source input changed after its manifest was bound: {source}")
        flags = os.O_RDONLY | getattr(os, "O_CLOEXEC", 0) | getattr(os, "O_NOFOLLOW", 0)
        source_descriptor = os.open(source, flags)
        copied_digest = hashlib.sha256()
        try:
            with os.fdopen(source_descriptor, "rb", closefd=True) as input_stream:
                with destination.open("xb") as output_stream:
                    for chunk in iter(lambda: input_stream.read(1024 * 1024), b""):
                        copied_digest.update(chunk)
                        output_stream.write(chunk)
        except BaseException:
            destination.unlink(missing_ok=True)
            raise
        destination.chmod(0o755 if entry.kind == "executable" else 0o644)
        if copied_digest.hexdigest() != entry.sha256:
            destination.unlink(missing_ok=True)
            fail(f"source input changed while it was copied: {source}")
    require_manifest_match(expected, enumerate_source_manifest(root), "source tree after copy")
    copied = enumerate_source_manifest(checkout, apply_exclusions=False)
    require_manifest_match(expected, copied, "isolated checkout")
    return copied


def verify_repository_unchanged(
    root: Path,
    checkout: Path,
    expected_manifest: SourceManifest,
) -> None:
    require_manifest_match(expected_manifest, enumerate_source_manifest(root), "source tree before build")
    require_manifest_match(
        expected_manifest,
        enumerate_source_manifest(checkout, apply_exclusions=False),
        "isolated checkout before build",
    )


def copy_cache_file(source: Path, destination: Path) -> tuple[str, int]:
    if source.is_symlink() or not source.is_file():
        fail(f"reviewed cache input is not a regular file: {source}")
    before = source.stat()
    destination.parent.mkdir(parents=True, exist_ok=True)
    digest = hashlib.sha256()
    with source.open("rb") as input_stream, destination.open("xb") as output_stream:
        for chunk in iter(lambda: input_stream.read(1024 * 1024), b""):
            digest.update(chunk)
            output_stream.write(chunk)
    after = source.stat()
    identity_before = (before.st_dev, before.st_ino, before.st_size, before.st_mtime_ns)
    identity_after = (after.st_dev, after.st_ino, after.st_size, after.st_mtime_ns)
    if identity_before != identity_after or destination.stat().st_size != before.st_size:
        destination.unlink(missing_ok=True)
        fail(f"trusted cache input changed while it was being seeded: {source}")
    destination.chmod(stat.S_IMODE(before.st_mode) & 0o755 or 0o644)
    return digest.hexdigest(), before.st_size


def iter_cache_files(root: Path) -> Iterable[Path]:
    for directory, directory_names, file_names in os.walk(root, topdown=True, followlinks=False):
        current = Path(directory)
        for name in directory_names:
            if (current / name).is_symlink():
                fail(f"reviewed Gradle cache contains a symlink: {current / name}")
        for name in sorted(file_names):
            path = current / name
            if name.endswith(".lock") or name.endswith(".lck") or name == "gc.properties" or name.endswith(".tmp"):
                continue
            yield path


def distribution_tree_sha256(directory: Path) -> str:
    digest = hashlib.sha256()
    parent = directory.parent
    files = sorted(iter_cache_files(directory), key=lambda path: path.relative_to(parent).as_posix())
    for source in files:
        relative = source.relative_to(parent).as_posix()
        digest.update(f"{relative}\t{sha256(source)}\t{source.stat().st_size}\n".encode("utf-8"))
    return digest.hexdigest()




def seed_reviewed_cache(trusted_home: Path, isolated_home: Path, evidence: Evidence) -> None:
    distribution_root = trusted_home / "wrapper/dists" / GRADLE_DISTRIBUTION
    zip_candidates = sorted(distribution_root.glob(f"*/{GRADLE_DISTRIBUTION}.zip"))
    valid_zips = [candidate for candidate in zip_candidates if candidate.is_file() and sha256(candidate) == GRADLE_DISTRIBUTION_SHA256]

    seed_manifest = hashlib.sha256()
    seeded_files = 0
    seeded_bytes = 0

    def seed(source: Path, relative: Path) -> None:
        nonlocal seeded_files, seeded_bytes
        file_hash, size = copy_cache_file(source, isolated_home / relative)
        seed_manifest.update(f"{relative.as_posix()}\t{file_hash}\t{size}\n".encode("utf-8"))
        seeded_files += 1
        seeded_bytes += size

    if valid_zips:
        distribution_seed = valid_zips[0]
        seed(distribution_seed, distribution_seed.relative_to(trusted_home))
    else:
        tree_candidates = sorted(distribution_root.glob(f"*/gradle-{GRADLE_VERSION}"))
        valid_trees = [
            candidate
            for candidate in tree_candidates
            if candidate.is_dir()
            and (candidate.parent / f"{GRADLE_DISTRIBUTION}.zip.ok").is_file()
            and distribution_tree_sha256(candidate) == GRADLE_DISTRIBUTION_TREE_SHA256
        ]
        if not valid_trees:
            fail(
                f"trusted cache has neither the reviewed {GRADLE_DISTRIBUTION}.zip nor its exact extracted tree"
            )
        distribution_seed = valid_trees[0]
        for source in sorted(
            iter_cache_files(distribution_seed),
            key=lambda path: path.relative_to(distribution_seed.parent).as_posix(),
        ):
            seed(source, source.relative_to(trusted_home))
        marker = distribution_seed.parent / f"{GRADLE_DISTRIBUTION}.zip.ok"
        seed(marker, marker.relative_to(trusted_home))

    files_cache = trusted_home / "caches/modules-2/files-2.1"
    if not files_cache.is_dir():
        fail(f"trusted dependency artifact cache is absent: {files_cache}")
    for source in iter_cache_files(files_cache):
        seed(source, source.relative_to(trusted_home))

    metadata_roots = sorted((trusted_home / "caches/modules-2").glob("metadata-*"))
    if not metadata_roots:
        fail("trusted dependency cache has no reviewed module metadata")
    for metadata_root in metadata_roots:
        if not metadata_root.is_dir() or metadata_root.is_symlink():
            fail(f"invalid trusted module metadata cache: {metadata_root}")
        for source in iter_cache_files(metadata_root):
            seed(source, source.relative_to(trusted_home))

    evidence.fact("wrapper_distribution_seed", distribution_seed)
    evidence.fact("seeded_cache_files", seeded_files)
    evidence.fact("seeded_cache_bytes", seeded_bytes)
    evidence.fact("seed_manifest_sha256", seed_manifest.hexdigest())
    evidence.fact("excluded_cache_classes", "daemon,configuration-cache,build-cache,jars,transforms,workers,native,notifications,gradle.properties,locks")


def deterministic_environment(
    workspace: Path,
    isolated_home: Path,
    sdk_root: Path,
    source_epoch: int,
    java: Path,
    python: Path,
) -> dict[str, str]:
    home = workspace / "home"
    tmp = workspace / "tmp"
    xdg_cache = workspace / "xdg-cache"
    xdg_config = workspace / "xdg-config"
    for directory in (home, tmp, xdg_cache, xdg_config):
        directory.mkdir(mode=0o700)
    path_entries = [java.parent, python.parent, sdk_root / "platform-tools", Path("/usr/local/bin"), Path("/usr/bin"), Path("/bin")]
    path = os.pathsep.join(dict.fromkeys(str(entry) for entry in path_entries))
    return {
        "ANDROID_HOME": str(sdk_root),
        "ANDROID_SDK_ROOT": str(sdk_root),
        "GRADLE_USER_HOME": str(isolated_home),
        "HOME": str(home),
        "JAVA_HOME": str(java.parent.parent),
        "JAVA_OPTS": "-Duser.language=en -Duser.country=US -Duser.timezone=UTC -Dfile.encoding=UTF-8",
        "LANG": "C.UTF-8",
        "LC_ALL": "C.UTF-8",
        "PATH": path,
        "PYTHONHASHSEED": "0",
        "SOURCE_DATE_EPOCH": str(source_epoch),
        "TMPDIR": str(tmp),
        "TZ": "UTC",
        "XDG_CACHE_HOME": str(xdg_cache),
        "XDG_CONFIG_HOME": str(xdg_config),
    }


_AUDIT_ARCH_AND_SOCKET_SYSCALLS = {
    "aarch64": (0xC00000B7, 198, 199, 212, 243),
    "arm64": (0xC00000B7, 198, 199, 212, 243),
    "riscv64": (0xC00000F3, 198, 199, 212, 243),
    "x86_64": (0xC000003E, 41, 53, 47, 299),
    "amd64": (0xC000003E, 41, 53, 47, 299),
}


class _SockFilter(ctypes.Structure):
    _fields_ = (
        ("code", ctypes.c_ushort),
        ("jt", ctypes.c_ubyte),
        ("jf", ctypes.c_ubyte),
        ("k", ctypes.c_uint),
    )


class _SockFprog(ctypes.Structure):
    _fields_ = (
        ("length", ctypes.c_ushort),
        ("filter", ctypes.POINTER(_SockFilter)),
    )


def install_socket_seccomp_filter() -> None:
    if sys.platform != "linux" or sys.byteorder != "little":
        raise OSError(errno.ENOTSUP, "seccomp network boundary requires little-endian Linux")
    architecture = platform.machine().lower()
    syscall_details = _AUDIT_ARCH_AND_SOCKET_SYSCALLS.get(architecture)
    if syscall_details is None:
        raise OSError(errno.ENOTSUP, f"unsupported seccomp architecture: {architecture}")
    audit_arch, socket_syscall, socketpair_syscall, recvmsg_syscall, recvmmsg_syscall = syscall_details

    bpf_load_word_absolute = 0x20
    bpf_and_constant = 0x54
    bpf_jump_equal = 0x15
    bpf_return = 0x06
    seccomp_return_kill_process = 0x80000000
    seccomp_return_errno = 0x00050000 | errno.EPERM
    seccomp_return_allow = 0x7FFF0000
    filters = (_SockFilter * 16)(
        _SockFilter(bpf_load_word_absolute, 0, 0, 4),
        _SockFilter(bpf_jump_equal, 1, 0, audit_arch),
        _SockFilter(bpf_return, 0, 0, seccomp_return_kill_process),
        _SockFilter(bpf_load_word_absolute, 0, 0, 0),
        _SockFilter(bpf_and_constant, 0, 0, 0xBFFFFFFF),
        _SockFilter(bpf_jump_equal, 8, 0, 425),
        _SockFilter(bpf_jump_equal, 7, 0, 438),
        _SockFilter(bpf_jump_equal, 6, 0, recvmsg_syscall),
        _SockFilter(bpf_jump_equal, 5, 0, recvmmsg_syscall),
        _SockFilter(bpf_jump_equal, 1, 0, socket_syscall),
        _SockFilter(bpf_jump_equal, 0, 4, socketpair_syscall),
        _SockFilter(bpf_load_word_absolute, 0, 0, 16),
        _SockFilter(bpf_jump_equal, 1, 0, socket.AF_INET),
        _SockFilter(bpf_jump_equal, 0, 1, socket.AF_INET6),
        _SockFilter(bpf_return, 0, 0, seccomp_return_errno),
        _SockFilter(bpf_return, 0, 0, seccomp_return_allow),
    )

    program = _SockFprog(len(filters), filters)
    libc = ctypes.CDLL(None, use_errno=True)
    pr_set_no_new_privs = 38
    pr_set_seccomp = 22
    seccomp_mode_filter = 2
    if libc.prctl(pr_set_no_new_privs, 1, 0, 0, 0) != 0:
        error = ctypes.get_errno()
        raise OSError(error, f"PR_SET_NO_NEW_PRIVS failed: {os.strerror(error)}")
    if libc.prctl(pr_set_seccomp, seccomp_mode_filter, ctypes.byref(program), 0, 0) != 0:
        error = ctypes.get_errno()
        raise OSError(error, f"PR_SET_SECCOMP failed: {os.strerror(error)}")


NETWORK_GUARD_PYTHON = r"""#!/usr/bin/env python3
import ctypes
import fcntl
import errno
import os
from pathlib import Path
import platform
import socket
import struct
import subprocess
import sys

SYSCALLS = {
    "aarch64": (198, 203),
    "arm64": (198, 203),
    "riscv64": (198, 203),
    "x86_64": (41, 42),
    "amd64": (41, 42),
}
LIBC = ctypes.CDLL(None, use_errno=True)
LIBC.syscall.restype = ctypes.c_long

def fail(message):
    print("network denial proof failed: " + message, file=sys.stderr)
    raise SystemExit(73)

def syscall_numbers():
    result = SYSCALLS.get(platform.machine().lower())
    if result is None:
        fail("direct syscall probe does not support this architecture")
    return result

def raw_socket(family):
    socket_syscall, _ = syscall_numbers()
    ctypes.set_errno(0)
    result = LIBC.syscall(socket_syscall, family, socket.SOCK_STREAM, 0)
    return result, ctypes.get_errno()

def raw_connect(fd, address):
    _, connect_syscall = syscall_numbers()
    buffer = ctypes.create_string_buffer(address)
    ctypes.set_errno(0)
    result = LIBC.syscall(connect_syscall, fd, ctypes.byref(buffer), len(address))
    return result, ctypes.get_errno()

def prove_kernel_seccomp():
    status = {}
    for line in Path("/proc/self/status").read_text(encoding="utf-8").splitlines():
        if ":" in line:
            name, value = line.split(":", 1)
            status[name] = value.strip()
    if status.get("Seccomp") != "2" or status.get("NoNewPrivs") != "1":
        fail("seccomp filter mode and no-new-privileges are not kernel-enforced")

def prove_ordinary_ip_denial(mode):
    for family in (socket.AF_INET, socket.AF_INET6):
        try:
            probe = socket.socket(family, socket.SOCK_STREAM)
        except OSError as error:
            if mode == "seccomp" and error.errno not in (errno.EPERM, errno.EACCES):
                fail("ordinary IP socket failed for an unproven reason: %s" % error)
            continue
        if mode == "seccomp":
            probe.close()
            fail("ordinary IP socket creation escaped seccomp")
        try:
            probe.settimeout(0.25)
            target = ("203.0.113.1", 9) if family == socket.AF_INET else ("2001:db8::1", 9)
            probe.connect(target)
        except OSError:
            pass
        else:
            fail("ordinary external connect unexpectedly succeeded")
        finally:
            probe.close()

def prove_direct_syscall_denial(mode):
    for family in (socket.AF_INET, socket.AF_INET6):
        fd, error = raw_socket(family)
        if fd < 0:
            if mode == "seccomp" and error not in (errno.EPERM, errno.EACCES):
                fail("direct SYS_socket failed for an unproven reason: %s" % os.strerror(error))
            continue
        if mode == "seccomp":
            os.close(fd)
            fail("direct SYS_socket escaped seccomp")
        try:
            if family == socket.AF_INET:
                address = struct.pack("=H", family) + struct.pack("!H", 9) + socket.inet_aton("203.0.113.1") + bytes(8)
            else:
                address = struct.pack("=H", family) + struct.pack("!H", 9) + bytes(4) + socket.inet_pton(socket.AF_INET6, "2001:db8::1") + bytes(4)
            result, _ = raw_connect(fd, address)
            if result == 0:
                fail("direct SYS_connect unexpectedly reached an external address")
        finally:
            os.close(fd)

def prove_unix_allowance():
    left, right = socket.socketpair(socket.AF_UNIX, socket.SOCK_STREAM)
    try:
        left.sendall(b"unix-ok")
        if right.recv(7) != b"unix-ok":
            fail("AF_UNIX socketpair did not transfer data")
    finally:
        left.close()
        right.close()

    name = b"\0mj-release-network-" + str(os.getpid()).encode("ascii")
    server = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
    client = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
    try:
        server.bind(name)
        server.listen(1)
        address = struct.pack("=H", socket.AF_UNIX) + name
        result, error = raw_connect(client.fileno(), address)
        if result != 0:
            fail("direct AF_UNIX SYS_connect was denied: %s" % os.strerror(error))
        accepted, _ = server.accept()
        accepted.close()
    finally:
        client.close()
        server.close()

def activate_isolated_loopback():
    request = struct.pack("16sH", b"lo", 0)
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as control:
            response = fcntl.ioctl(control.fileno(), 0x8913, request)
            flags = struct.unpack("16sH", response[:18])[1]
            fcntl.ioctl(control.fileno(), 0x8914, struct.pack("16sH", b"lo", flags | 1))
    except OSError as error:
        fail("could not activate isolated loopback: %s" % error)

def prove_netns():
    expected = os.environ.get("MJ_PARENT_NET_NAMESPACE")
    current = os.readlink("/proc/self/ns/net")
    if not expected or current == expected:
        fail("process did not enter a distinct network namespace")
    interfaces = sorted(name for _, name in socket.if_nameindex())
    if interfaces != ["lo"]:
        fail("isolated network namespace exposes interfaces: %r" % interfaces)
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as control:
        response = fcntl.ioctl(control.fileno(), 0x8913, struct.pack("16sH", b"lo", 0))
    flags = struct.unpack("16sH", response[:18])[1]
    if not flags & 1:
        fail("isolated loopback interface is down")

def prove(mode):
    if mode == "seccomp":
        prove_kernel_seccomp()
    else:
        activate_isolated_loopback()
        prove_netns()
    prove_ordinary_ip_denial(mode)
    prove_direct_syscall_denial(mode)
    prove_unix_allowance()

if len(sys.argv) < 2 or sys.argv[1] not in ("seccomp", "netns"):
    fail("missing kernel denial mechanism")
mode = sys.argv[1]
if len(sys.argv) == 3 and sys.argv[2] == "--descendant-probe":
    prove(mode)
    raise SystemExit(0)
prove(mode)
descendant = subprocess.run(
    [sys.executable, __file__, mode, "--descendant-probe"],
    check=False,
    stdin=subprocess.DEVNULL,
    stdout=subprocess.PIPE,
    stderr=subprocess.STDOUT,
    text=True,
)
if descendant.returncode != 0:
    fail("descendant did not inherit kernel boundary: " + descendant.stdout.strip())
if len(sys.argv) > 2:
    if sys.argv[2] != "--" or len(sys.argv) == 3:
        fail("invalid guarded command")
    os.execvpe(sys.argv[3], sys.argv[3:], os.environ)
"""


class Boundary:
    def __init__(
        self,
        prefix: list[str],
        guard: Path,
        mode: str,
        environment: dict[str, str],
        description: str,
        preexec_fn=None,
    ) -> None:
        self.prefix = prefix
        self.guard = guard
        self.mode = mode
        self.environment = environment
        self.description = description
        self.preexec_fn = preexec_fn

    def command(self, command: list[str] | None = None) -> list[str]:
        result = [*self.prefix, self.environment["PYTHON_EXECUTABLE"], str(self.guard), self.mode]
        if command:
            result.extend(("--", *command))
        return result


def boundary_probe(boundary: Boundary, checkout: Path) -> tuple[bool, str]:
    try:
        result = subprocess.run(
            boundary.command(),
            cwd=checkout,
            env=boundary.environment,
            check=False,
            stdin=subprocess.DEVNULL,
            close_fds=True,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            text=True,
            timeout=10,
            preexec_fn=boundary.preexec_fn,
        )
    except (OSError, subprocess.SubprocessError) as error:
        return False, str(error)
    return result.returncode == 0, result.stdout.strip()


def select_boundary(
    workspace: Path,
    checkout: Path,
    guard: Path,
    environment: dict[str, str],
    evidence: Evidence,
) -> Boundary:
    parent_net_namespace = os.readlink("/proc/self/ns/net") if Path("/proc/self/ns/net").exists() else ""
    environment["MJ_PARENT_NET_NAMESPACE"] = parent_net_namespace

    bwrap: str | None = None
    if bwrap and parent_net_namespace:
        prefix = [
            bwrap,
            "--unshare-user",
            "--unshare-net",
            "--die-with-parent",
            "--new-session",
            "--ro-bind",
            "/",
            "/",
            "--bind",
            str(workspace),
            str(workspace),
            "--dev",
            "/dev",
            "--proc",
            "/proc",
            "--chdir",
            str(checkout),
            "--",
        ]
        candidate = Boundary(prefix, guard, "netns", environment, "bubblewrap network namespace")
        passed, output = boundary_probe(candidate, checkout)
        if passed:
            evidence.fact("network_denial_mechanism", candidate.description)
            return candidate
        evidence.output(f"bubblewrap denial probe rejected: {output}")

    unshare_path = Path("/usr/bin/unshare")
    unshare = str(unshare_path) if unshare_path.is_file() and os.access(unshare_path, os.X_OK) else None
    if unshare and parent_net_namespace:
        prefix = [unshare, "--user", "--map-root-user", "--net", "--fork", "--kill-child"]
        candidate = Boundary(prefix, guard, "netns", environment, "unshare user/network namespace")
        passed, output = boundary_probe(candidate, checkout)
        if passed:
            evidence.fact("network_denial_mechanism", candidate.description)
            return candidate
        evidence.output(f"unshare denial probe rejected: {output}")

    candidate = Boundary(
        [],
        guard,
        "seccomp",
        environment,
        "inherited kernel seccomp-BPF AF_INET/AF_INET6 socket denial",
        install_socket_seccomp_filter,
    )
    passed, output = boundary_probe(candidate, checkout)
    if not passed:
        fail(f"kernel seccomp network denial probe did not prove isolation: {output}")
    evidence.fact("network_denial_mechanism", candidate.description)
    return candidate


def run_streamed(
    boundary: Boundary,
    command: list[str],
    checkout: Path,
    evidence: Evidence,
    label: str,
) -> None:
    rendered = " ".join(command)
    evidence.output(f"[{label}] $ {rendered}")
    process = subprocess.Popen(
        boundary.command(command),
        cwd=checkout,
        env=boundary.environment,
        stdin=subprocess.DEVNULL,
        close_fds=True,
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
        errors="replace",
        bufsize=1,
        start_new_session=True,
        preexec_fn=boundary.preexec_fn,
    )
    assert process.stdout is not None
    try:
        for line in process.stdout:
            print(line, end="")
            evidence.output(line.rstrip("\n"))
        return_code = process.wait()
    except BaseException:
        try:
            os.killpg(process.pid, signal.SIGTERM)
            process.wait(timeout=5)
        except (ProcessLookupError, subprocess.TimeoutExpired):
            try:
                os.killpg(process.pid, signal.SIGKILL)
            except ProcessLookupError:
                pass
        raise
    if return_code != 0:
        fail(f"{label} failed with exit status {return_code}")


def assert_unsigned_apk(apk: Path) -> None:
    with zipfile.ZipFile(apk) as archive:
        names = {name.upper() for name in archive.namelist()}
        jar_signatures = [
            name
            for name in names
            if name.startswith("META-INF/") and name.endswith((".RSA", ".DSA", ".EC", ".SF"))
        ]
        if jar_signatures:
            fail(f"release APK contains JAR signature entries: {sorted(jar_signatures)}")
        central_directory_offset = archive.start_dir
    with apk.open("rb") as stream:
        if central_directory_offset >= 24:
            stream.seek(central_directory_offset - 24)
            signing_footer = stream.read(24)
            if signing_footer[8:] == b"APK Sig Block 42":
                fail("release APK contains an APK Signing Block")
    if apk.with_suffix(apk.suffix + ".idsig").exists() or apk.with_suffix(".idsig").exists():
        fail("release APK has a v4 signing sidecar")


def reconcile_native_inventories(expected: Path, observed: Path, expected_sha256: str) -> None:
    if expected.resolve() == observed.resolve():
        fail("expected and observed native inventories must use distinct paths")
    if not expected.is_file() or expected.stat().st_size == 0:
        fail(f"Gradle release native inventory is missing or empty: {expected}")
    if not observed.is_file() or observed.stat().st_size == 0:
        fail(f"APK-observed native inventory is missing or empty: {observed}")
    if sha256(expected) != expected_sha256:
        fail(f"Gradle release native inventory changed during APK inspection: {expected}")
    if expected.read_bytes() != observed.read_bytes():
        fail(f"Gradle/APK native inventory mismatch: expected={expected}, observed={observed}")


def inventory_hashes(
    report_directory: Path,
    observed_native_inventory: Path,
    evidence: Evidence,
) -> None:
    expected = (
        "release-dependencies.tsv",
        "release-licenses.tsv",
        "mj-gallery.cdx.json",
        "release-native.tsv",
    )
    for name in expected:
        path = report_directory / name
        if not path.is_file() or path.stat().st_size == 0:
            fail(f"fresh release inventory is missing or empty: {path}")
        evidence.fact(f"inventory_{name}_path", path)
        evidence.fact(f"inventory_{name}_sha256", sha256(path))
    evidence.fact("inventory_release-native-observed.tsv_path", observed_native_inventory)
    evidence.fact("inventory_release-native-observed.tsv_sha256", sha256(observed_native_inventory))

def copy_verified_file(source: Path, destination: Path) -> str:
    if source.is_symlink() or not source.is_file():
        fail(f"release output is not a regular file: {source}")
    before = source.stat()
    digest = hashlib.sha256()
    with source.open("rb") as input_stream, destination.open("xb") as output_stream:
        for chunk in iter(lambda: input_stream.read(1024 * 1024), b""):
            digest.update(chunk)
            output_stream.write(chunk)
    after = source.stat()
    identity_before = (before.st_dev, before.st_ino, before.st_size, before.st_mtime_ns)
    identity_after = (after.st_dev, after.st_ino, after.st_size, after.st_mtime_ns)
    if identity_before != identity_after or destination.stat().st_size != before.st_size:
        destination.unlink(missing_ok=True)
        fail(f"release output changed while it was copied: {source}")
    destination.chmod(0o400)
    return digest.hexdigest()


def require_identical_builds(expected: dict[str, str], observed: dict[str, str]) -> None:
    if set(expected) != set(HANDOFF_FILES) or set(observed) != set(HANDOFF_FILES):
        fail("independent builds did not produce the exact required handoff artifact set")
    divergent = [name for name in HANDOFF_FILES if observed[name] != expected[name]]
    if divergent:
        fail(f"second independent build diverged from the first: {', '.join(divergent)}")


def publish_handoff(staged: Path, destination: Path, expected: dict[str, str]) -> None:
    parent = destination.parent.resolve(strict=True)
    if destination.parent != parent or destination.exists() or destination.is_symlink():
        fail(f"handoff destination must be a new canonical path: {destination}")
    if parent.stat().st_uid != os.getuid() or stat.S_IMODE(parent.stat().st_mode) & 0o077:
        fail(f"handoff parent must be owned by this user and inaccessible to group/other: {parent}")
    try:
        destination.mkdir(mode=0o700)
        for name in HANDOFF_FILES:
            source = staged / name
            if sha256(source) != expected[name]:
                fail(f"protected first-build artifact changed before handoff publication: {name}")
            copied_hash = copy_verified_file(source, destination / name)
            if copied_hash != expected[name]:
                fail(f"handoff copy differs from the proven first-build artifact: {name}")
        manifest = "".join(f"{expected[name]}  {name}\n" for name in HANDOFF_FILES)
        manifest_path = destination / HANDOFF_HASH_MANIFEST
        manifest_path.write_text(manifest, encoding="ascii")
        manifest_path.chmod(0o400)
        destination.chmod(0o500)
        verify_handoff(destination)
    except BaseException:
        if destination.exists() and not destination.is_symlink():
            destination.chmod(0o700)
            shutil.rmtree(destination)
        raise


def verify_handoff(directory: Path) -> dict[str, str]:
    if directory.is_symlink() or not directory.is_dir():
        fail(f"release handoff is not a real directory: {directory}")
    canonical = directory.resolve(strict=True)
    if canonical != directory or canonical.stat().st_uid != os.getuid():
        fail(f"release handoff must be canonical and owned by this user: {directory}")
    if stat.S_IMODE(canonical.stat().st_mode) != 0o500:
        fail(f"release handoff directory mode must be 0500: {directory}")
    expected_names = {*HANDOFF_FILES, HANDOFF_HASH_MANIFEST}
    observed_names = {entry.name for entry in os.scandir(canonical)}
    if observed_names != expected_names:
        fail("release handoff contains missing or unexpected entries")
    for name in expected_names:
        path = canonical / name
        file_stat = path.lstat()
        if not stat.S_ISREG(file_stat.st_mode) or file_stat.st_uid != os.getuid():
            fail(f"release handoff entry is not an owned regular file: {name}")
        if stat.S_IMODE(file_stat.st_mode) != 0o400:
            fail(f"release handoff entry mode must be 0400: {name}")
    manifest_lines = (canonical / HANDOFF_HASH_MANIFEST).read_text(encoding="ascii").splitlines()
    if len(manifest_lines) != len(HANDOFF_FILES):
        fail("release handoff hash manifest has the wrong row count")
    hashes: dict[str, str] = {}
    for index, line in enumerate(manifest_lines):
        match = re.fullmatch(r"([0-9a-f]{64})  ([A-Za-z0-9._-]+)", line)
        if match is None:
            fail("release handoff hash manifest has an invalid row")
        digest, name = match.groups()
        if name != HANDOFF_FILES[index] or name in hashes:
            fail("release handoff hash manifest is not the exact ordered artifact list")
        hashes[name] = digest
    for name in HANDOFF_FILES:
        if sha256(canonical / name) != hashes[name]:
            fail(f"release handoff hash mismatch: {name}")
    return hashes


def generate_release_lock(
    workspace: Path,
    output: Path,
    root: Path,
    trusted_home: Path,
    sdk_root: Path,
    source_epoch: int,
    java: Path,
    python: Path,
    source_manifest: SourceManifest,
    evidence: Evidence,
) -> str:
    checkout = workspace / "checkout"
    isolated_home = workspace / "gradle-home"
    guard = workspace / "network-guard.py"
    generated = workspace / "generated-release-control.lockfile"
    isolated_home.mkdir(mode=0o700)
    guard.write_text(NETWORK_GUARD_PYTHON, encoding="utf-8")
    guard.chmod(0o700)
    copy_repository(root, checkout, source_manifest)
    seed_reviewed_cache(trusted_home, isolated_home, evidence)
    environment = deterministic_environment(workspace, isolated_home, sdk_root, source_epoch, java, python)
    environment["PYTHON_EXECUTABLE"] = str(python)
    boundary = select_boundary(workspace, checkout, guard, environment, evidence)
    evidence.fact("release_lock_workspace", workspace)
    evidence.fact("release_lock_gradle_user_home", isolated_home)
    run_streamed(boundary, [], checkout, evidence, "release lock network denial preflight")
    verify_repository_unchanged(root, checkout, source_manifest)
    run_streamed(
        boundary,
        [str(python), str(checkout / "scripts/generate-release-control-lock.py"), str(generated)],
        checkout,
        evidence,
        "isolated release-control lock generation",
    )
    if not generated.is_file() or generated.stat().st_size == 0:
        fail("isolated release-control dependency lock is missing or empty")
    verify_repository_unchanged(root, checkout, source_manifest)
    digest = copy_verified_file(generated, output)
    evidence.fact("release_control_lock_sha256", digest)
    return digest


def build_release_once(
    build_number: int,
    workspace: Path,
    root: Path,
    trusted_home: Path,
    sdk_root: Path,
    source_epoch: int,
    java: Path,
    python: Path,
    source_manifest: SourceManifest,
    release_lock_input: Path,
    release_lock_sha256: str,
    staged: Path | None,
    evidence: Evidence,
) -> dict[str, str]:
    checkout = workspace / "checkout"
    isolated_home = workspace / "gradle-home"
    guard = workspace / "network-guard.py"
    release_lock = workspace / "release-control.lockfile"
    isolated_home.mkdir(mode=0o700)
    guard.write_text(NETWORK_GUARD_PYTHON, encoding="utf-8")
    guard.chmod(0o700)
    copy_repository(root, checkout, source_manifest)
    seed_reviewed_cache(trusted_home, isolated_home, evidence)
    environment = deterministic_environment(workspace, isolated_home, sdk_root, source_epoch, java, python)
    environment["PYTHON_EXECUTABLE"] = str(python)
    boundary = select_boundary(workspace, checkout, guard, environment, evidence)
    evidence.fact(f"build_{build_number}_workspace", workspace)
    evidence.fact(f"build_{build_number}_gradle_user_home", isolated_home)
    evidence.fact(f"build_{build_number}_network_denial", boundary.description)

    run_streamed(boundary, [], checkout, evidence, f"build {build_number} network denial preflight")
    initial_apks = list(checkout.rglob("*.apk"))
    if initial_apks:
        fail(f"build {build_number} checkout unexpectedly contains APKs before assembly: {initial_apks}")
    copied_lock_hash = copy_verified_file(release_lock_input, release_lock)
    if copied_lock_hash != release_lock_sha256:
        fail(f"build {build_number} did not receive the exact common release-control lock")
    evidence.fact(f"build_{build_number}_release_lock_input_sha256", copied_lock_hash)
    verify_repository_unchanged(root, checkout, source_manifest)

    build_started_ns = time.time_ns()
    gradle_command = [
        str(checkout / "gradlew"),
        "-p",
        str(checkout),
        "clean",
        ":app:assembleRelease",
        ":app:assembleReleaseAndroidTest",
        "generateReleaseDependencyInventory",
        "generateReleaseLicenseInventory",
        "generateCycloneDxBom",
        "generateReleaseNativeInventory",
        "-PmjTestBuildType=release",
        f"-PmjReleaseControlLockFile={release_lock}",
        "--offline",
        "--no-daemon",
        "--no-configuration-cache",
        "--no-parallel",
        "--max-workers=1",
        "--dependency-verification",
        "strict",
        "--stacktrace",
    ]
    run_streamed(boundary, gradle_command, checkout, evidence, f"independent release build {build_number}")

    release_apk = checkout / "src/app/build/outputs/apk/release/app-release-unsigned.apk"
    test_apk = checkout / "src/app/build/outputs/apk/androidTest/release/app-release-androidTest.apk"
    for apk in (release_apk, test_apk):
        if not apk.is_file() or apk.stat().st_mtime_ns + 2_000_000_000 < build_started_ns:
            fail(f"build {build_number} did not freshly produce the exact APK: {apk}")
    assert_unsigned_apk(release_apk)
    report_directory = checkout / "build/reports/supply-chain"
    native_inventory = report_directory / "release-native.tsv"
    if not native_inventory.is_file() or native_inventory.stat().st_size == 0:
        fail(f"build {build_number} native inventory is missing or empty: {native_inventory}")
    native_inventory_sha256 = sha256(native_inventory)
    observed_native_inventory = report_directory / "release-native-observed.tsv"
    policy_command = [
        str(python),
        str(checkout / "scripts/check-apk-policy.py"),
        str(release_apk),
        "--inventory",
        str(observed_native_inventory),
        "--native-inventory",
        str(native_inventory),
        "--dependency-inventory",
        str(report_directory / "release-dependencies.tsv"),
        "--license-inventory",
        str(report_directory / "release-licenses.tsv"),
        "--sbom",
        str(report_directory / "mj-gallery.cdx.json"),
    ]
    run_streamed(boundary, policy_command, checkout, evidence, f"build {build_number} APK and inventory policy")
    reconcile_native_inventories(native_inventory, observed_native_inventory, native_inventory_sha256)
    inventory_hashes(report_directory, observed_native_inventory, evidence)

    sources = {
        "release-unsigned.apk": release_apk,
        "release-androidTest.apk": test_apk,
        "release-control.lockfile": release_lock,
        "release-dependencies.tsv": report_directory / "release-dependencies.tsv",
        "release-licenses.tsv": report_directory / "release-licenses.tsv",
        "mj-gallery.cdx.json": report_directory / "mj-gallery.cdx.json",
        "release-native.tsv": native_inventory,
    }
    hashes: dict[str, str] = {}
    for name in HANDOFF_FILES:
        source = sources[name]
        if not source.is_file() or source.stat().st_size == 0:
            fail(f"build {build_number} handoff artifact is missing or empty: {source}")
        digest = sha256(source)
        hashes[name] = digest
        evidence.fact(f"build_{build_number}_{name}_sha256", digest)
        if staged is not None:
            destination = staged / name
            if destination.exists():
                if name != "release-control.lockfile" or sha256(destination) != digest:
                    fail(f"first-build protected artifact unexpectedly pre-existed: {name}")
            else:
                copied_hash = copy_verified_file(source, destination)
                if copied_hash != digest:
                    fail(f"first-build protected copy differs: {name}")
    return hashes


def install_signal_handlers() -> None:
    def interrupted(signum: int, _frame: object) -> None:
        raise InterruptedError(f"interrupted by signal {signum}")

    for signum in (signal.SIGINT, signal.SIGTERM, signal.SIGHUP):
        signal.signal(signum, interrupted)


def main() -> int:
    os.umask(0o077)
    install_signal_handlers()
    if len(sys.argv) == 3 and sys.argv[1] == "--verify-handoff":
        handoff = Path(sys.argv[2])
        if not handoff.is_absolute():
            fail("release handoff path must be absolute")
        hashes = verify_handoff(handoff)
        for name in HANDOFF_FILES:
            print(f"HANDOFF_SHA256\t{name}\t{hashes[name]}")
        return 0

    report_handle, report_name = tempfile.mkstemp(
        prefix="mj-gallery-isolated-release-evidence-",
        suffix=".txt",
        dir="/tmp",
    )
    os.close(report_handle)
    report_path = Path(report_name)
    evidence = Evidence(report_path)
    evidence.fact("evidence_report", report_path)
    print(f"Evidence report: {report_path}")

    workspace_path: Path | None = None
    handoff: Path | None = None
    handoff_published = False
    error: str | None = None
    status = "FAILED"
    try:
        if len(sys.argv) != 3 or sys.argv[1] != "--handoff":
            fail("usage: verify-isolated-release.py --handoff <new-external-directory>")
        root = discover_repository_root()
        handoff = Path(sys.argv[2])
        if not handoff.is_absolute():
            fail("release handoff path must be absolute")
        if handoff.parent.resolve(strict=True) != handoff.parent:
            fail("release handoff parent path must be canonical")
        if is_relative_to(handoff, root) or is_relative_to(root, handoff):
            fail("release handoff must remain outside the repository")
        sdk_root, trusted_home, source_epoch, java, python = require_environment(root, evidence)
        source_manifest = verify_source_identity(root, source_epoch, evidence)
        print(f"Repository root: {root}")
        print(f"Trusted Gradle cache: {trusted_home}")
        print(f"Android SDK: {sdk_root}")
        print(f"Java 17: {java}")
        print(f"Python 3: {python}")
        print(f"SOURCE_DATE_EPOCH: {source_epoch}")
        print(f"External release handoff: {handoff}")
        evidence.fact("release_handoff", handoff)
        evidence.fact("independent_build_count", 2)

        with tempfile.TemporaryDirectory(prefix="mj-gallery-reproducible-release-", dir="/tmp") as proof_name:
            workspace_path = Path(proof_name)
            staged = workspace_path / "protected-first-build"
            staged.mkdir(mode=0o700)
            release_lock_input = staged / "release-control.lockfile"
            with tempfile.TemporaryDirectory(prefix="lock-input-", dir=workspace_path) as lock_name:
                release_lock_sha256 = generate_release_lock(
                    Path(lock_name),
                    release_lock_input,
                    root,
                    trusted_home,
                    sdk_root,
                    source_epoch,
                    java,
                    python,
                    source_manifest,
                    evidence,
                )
            with tempfile.TemporaryDirectory(prefix="build-1-", dir=workspace_path) as build_one_name:
                first_hashes = build_release_once(
                    1,
                    Path(build_one_name),
                    root,
                    trusted_home,
                    sdk_root,
                    source_epoch,
                    java,
                    python,
                    source_manifest,
                    release_lock_input,
                    release_lock_sha256,
                    staged,
                    evidence,
                )
            with tempfile.TemporaryDirectory(prefix="build-2-", dir=workspace_path) as build_two_name:
                second_hashes = build_release_once(
                    2,
                    Path(build_two_name),
                    root,
                    trusted_home,
                    sdk_root,
                    source_epoch,
                    java,
                    python,
                    source_manifest,
                    release_lock_input,
                    release_lock_sha256,
                    None,
                    evidence,
                )
            require_identical_builds(first_hashes, second_hashes)
            evidence.fact("byte_identical_independent_builds", "true")
            publish_handoff(staged, handoff, first_hashes)
            handoff_published = True
            evidence.fact("handoff_release_apk_sha256", first_hashes["release-unsigned.apk"])
            evidence.fact("handoff_release_test_apk_sha256", first_hashes["release-androidTest.apk"])
            evidence.fact("handoff_hash_manifest_sha256", sha256(handoff / HANDOFF_HASH_MANIFEST))
            status = "PASSED"
    except (
        OSError,
        ReleaseProofError,
        subprocess.SubprocessError,
        UnicodeError,
        zipfile.BadZipFile,
    ) as caught:
        error = str(caught)
        print(f"Isolated release proof failed: {error}", file=sys.stderr)
    finally:
        cleaned = workspace_path is None or not workspace_path.exists()
        evidence.fact("temporary_state_cleaned", str(cleaned).lower())
        if not cleaned:
            status = "FAILED"
            error = error or f"temporary workspace was not cleaned: {workspace_path}"
        if status != "PASSED" and handoff_published and handoff is not None:
            try:
                if handoff.is_symlink():
                    handoff.unlink()
                elif handoff.exists():
                    handoff.chmod(0o700)
                    shutil.rmtree(handoff)
            except OSError as cleanup_error:
                error = f"{error or 'release proof failed'}; handoff cleanup failed: {cleanup_error}"
            handoff_published = False
        evidence.fact("failed_handoff_cleaned", str(status == "PASSED" or not handoff_published).lower())
        evidence.write(status, error)
        print(f"Evidence report: {report_path}")

    if status == "PASSED":
        print("Two-build isolated offline release proof passed")
        return 0
    return 1


if __name__ == "__main__":
    raise SystemExit(main())
