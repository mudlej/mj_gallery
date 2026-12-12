#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 Mudlej
# SPDX-License-Identifier: GPL-3.0-or-later

from __future__ import annotations

import argparse
import hashlib
import os
from pathlib import Path
import shutil
import stat
import tarfile
import tempfile
import urllib.request

URL = "https://storage.googleapis.com/downloads.webmproject.org/releases/webp/libwebp-1.6.0.tar.gz"
SHA256 = "e4ab7009bf0629fd11982d4c2aa83964cf244cffba7347ecd39019a9e38c4564"
ROOT = "libwebp-1.6.0"
SCANNER_REMOVED = frozenset({"gradle-wrapper.jar", "gradlew", "gradlew.bat", "gradle-daemon-jvm.properties"})


def digest(path: Path) -> str:
    value = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            value.update(block)
    return value.hexdigest()


def check_archive(path: Path) -> None:
    if not path.is_file():
        raise SystemExit(f"missing libwebp source archive: {path}")
    actual = digest(path)
    if actual != SHA256:
        raise SystemExit(f"libwebp archive SHA-256 mismatch: expected {SHA256}, found {actual}")


def safe_members(archive: tarfile.TarFile) -> list[tarfile.TarInfo]:
    members = archive.getmembers()
    if not members:
        raise SystemExit("libwebp archive is empty")
    for member in members:
        parts = Path(member.name).parts
        if not parts or parts[0] != ROOT or member.name.startswith("/") or ".." in parts:
            raise SystemExit(f"unsafe or unexpected archive path: {member.name}")
        if member.islnk() or member.issym() or member.isdev() or member.isfifo():
            raise SystemExit(f"unsupported archive entry type: {member.name}")
        if not (member.isdir() or member.isfile()):
            raise SystemExit(f"unsupported archive entry: {member.name}")
    return members


def extract(archive_path: Path, destination: Path) -> None:
    check_archive(archive_path)
    if destination.exists():
        raise SystemExit(f"destination already exists: {destination}")
    destination.parent.mkdir(parents=True, exist_ok=True)
    staging = destination.parent / f".{destination.name}.tmp"
    if staging.exists():
        shutil.rmtree(staging)
    staging.mkdir(mode=0o755)
    try:
        with tarfile.open(archive_path, "r:gz") as archive:
            members = safe_members(archive)
            for member in members:
                relative = Path(*Path(member.name).parts[1:])
                target = staging / relative
                if member.isdir():
                    target.mkdir(parents=True, exist_ok=True)
                    target.chmod(0o755)
                    continue
                target.parent.mkdir(parents=True, exist_ok=True)
                source = archive.extractfile(member)
                if source is None:
                    raise SystemExit(f"cannot read archive entry: {member.name}")
                with source, target.open("wb") as output:
                    shutil.copyfileobj(source, output, 1024 * 1024)
                target.chmod(0o755 if member.mode & 0o111 else 0o644)
        staging.rename(destination)
    except BaseException:
        shutil.rmtree(staging, ignore_errors=True)
        raise


def tree_entries(root: Path) -> dict[str, tuple[str, int, str]]:
    result: dict[str, tuple[str, int, str]] = {}
    for path in sorted(root.rglob("*"), key=lambda item: item.as_posix()):
        relative = path.relative_to(root).as_posix()
        mode = stat.S_IMODE(path.stat().st_mode)
        if path.is_dir():
            result[relative] = ("directory", mode, "")
        elif path.is_file():
            result[relative] = ("file", mode, digest(path))
        else:
            raise SystemExit(f"unsupported source-tree entry: {path}")
    return result


def verify(archive_path: Path, source_tree: Path) -> None:
    if not source_tree.is_dir():
        raise SystemExit(f"missing extracted libwebp source tree: {source_tree}")
    with tempfile.TemporaryDirectory(prefix="mj-libwebp-verify-") as temporary:
        pristine = Path(temporary) / ROOT
        extract(archive_path, pristine)
        actual = tree_entries(source_tree)
        expected = {
            key: entry
            for key, entry in tree_entries(pristine).items()
            if key in actual or entry[0] != "file" or Path(key).name not in SCANNER_REMOVED
        }
        if expected != actual:
            missing = sorted(expected.keys() - actual.keys())
            added = sorted(actual.keys() - expected.keys())
            changed = sorted(key for key in expected.keys() & actual.keys() if expected[key] != actual[key])
            raise SystemExit(
                "libwebp tree differs from the verified unmodified archive"
                f"; missing={missing[:10]} added={added[:10]} changed={changed[:10]}"
            )
    series = Path(__file__).resolve().parents[1] / "supply-chain/libwebp/patches/series"
    active = [line for line in series.read_text(encoding="utf-8").splitlines() if line.strip() and not line.lstrip().startswith("#")]
    if active:
        raise SystemExit(f"libwebp patch series must be empty: {active}")
    print(f"verified unmodified libwebp 1.6.0 source tree: {source_tree}")


def fetch(destination: Path) -> None:
    destination.parent.mkdir(parents=True, exist_ok=True)
    if destination.exists():
        check_archive(destination)
        print(f"verified existing libwebp source archive: {destination}")
        return
    temporary = destination.with_name(f".{destination.name}.tmp")
    temporary.unlink(missing_ok=True)
    try:
        request = urllib.request.Request(URL, headers={"User-Agent": "source-input-fetch/1"})
        with urllib.request.urlopen(request, timeout=120) as response, temporary.open("wb") as output:
            shutil.copyfileobj(response, output, 1024 * 1024)
        check_archive(temporary)
        os.replace(temporary, destination)
    finally:
        temporary.unlink(missing_ok=True)
    print(f"downloaded and verified libwebp source archive: {destination}")


def main() -> None:
    parser = argparse.ArgumentParser(description="Fetch, deterministically extract, or verify the pinned libwebp source input")
    subparsers = parser.add_subparsers(dest="command", required=True)
    fetch_parser = subparsers.add_parser("fetch")
    fetch_parser.add_argument("destination", type=Path)
    extract_parser = subparsers.add_parser("extract")
    extract_parser.add_argument("archive", type=Path)
    extract_parser.add_argument("destination", type=Path)
    verify_parser = subparsers.add_parser("verify")
    verify_parser.add_argument("archive", type=Path)
    verify_parser.add_argument("source_tree", type=Path)
    args = parser.parse_args()
    if args.command == "fetch":
        fetch(args.destination)
    elif args.command == "extract":
        extract(args.archive, args.destination)
    else:
        verify(args.archive, args.source_tree)


if __name__ == "__main__":
    main()
