#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 Mudlej
# SPDX-License-Identifier: GPL-3.0-or-later

from __future__ import annotations

import os
from pathlib import Path
import re
import stat
import sys
from typing import NamedTuple, TextIO


MAX_LINES = 600
KOTLIN_SUFFIXES = {".kt", ".kts"}
PROJECT_SCOPE = re.compile(r":[A-Za-z0-9_-]+(?::[A-Za-z0-9_-]+)*")
PROJECT_MAPPING = re.compile(
    r'^\s*project\("(?P<scope>:[A-Za-z0-9_-]+(?::[A-Za-z0-9_-]+)*)"\)'
    r'\.projectDir\s*=\s*file\("(?P<path>[^"]+)"\)\s*$',
    re.MULTILINE,
)
PROJECT_MAPPING_REFERENCE = re.compile(
    r"^\s*project\s*\([^\r\n)]*\)\s*\.projectDir\b",
    re.MULTILINE,
)
INCLUDE_CALL = re.compile(r"^\s*include\(\s*(.*?)\s*\)\s*$", re.MULTILINE | re.DOTALL)
INCLUDE_START = re.compile(r"^\s*include\s*\(", re.MULTILINE)
INCLUDE_ENTRY = re.compile(r'"(:[A-Za-z0-9_-]+(?::[A-Za-z0-9_-]+)*)"\s*,?')


class KotlinSizeError(RuntimeError):
    pass


class SourceSize(NamedTuple):
    relative_path: str
    lines: int


def count_physical_lines(content: bytes) -> int:
    return content.count(b"\n") + int(bool(content) and not content.endswith(b"\n"))


def read_utf8(path: Path) -> bytes:
    try:
        mode = path.lstat().st_mode
        if stat.S_ISLNK(mode):
            raise KotlinSizeError(f"could not read {path}: symbolic-link files are unsupported")
        if not stat.S_ISREG(mode):
            raise KotlinSizeError(f"could not read {path}: source is not a regular file")
        if mode & (stat.S_IRUSR | stat.S_IRGRP | stat.S_IROTH) == 0:
            raise PermissionError("file has no read permission bits")
        content = path.read_bytes()
    except KotlinSizeError:
        raise
    except OSError as error:
        raise KotlinSizeError(f"could not read {path}: {error}") from error
    try:
        content.decode("utf-8")
    except UnicodeDecodeError as error:
        raise KotlinSizeError(f"could not decode {path} as UTF-8: {error}") from error
    return content


def project_layout(application_root: Path) -> tuple[set[str], dict[str, Path]]:
    settings_path = application_root / "settings.gradle.kts"
    settings = read_utf8(settings_path).decode("utf-8")
    include_matches = list(INCLUDE_CALL.finditer(settings))
    if not include_matches or len(include_matches) != len(INCLUDE_START.findall(settings)):
        raise KotlinSizeError("unsupported project layout: include calls must be complete and literal")
    scopes: list[str] = []
    for match in include_matches:
        include_body = match.group(1)
        call_scopes = INCLUDE_ENTRY.findall(include_body)
        remainder = INCLUDE_ENTRY.sub("", include_body)
        if not call_scopes or remainder.strip(" \t\r\n,"):
            raise KotlinSizeError("unsupported project layout: include entries must be literal module scopes")
        scopes.extend(call_scopes)
    included = set(scopes)
    if len(included) != len(scopes):
        raise KotlinSizeError("unsupported project layout: duplicate included module scope")

    mapping_matches = list(PROJECT_MAPPING.finditer(settings))
    if len(mapping_matches) != len(PROJECT_MAPPING_REFERENCE.findall(settings)):
        raise KotlinSizeError("unsupported project layout: project mappings must be complete and literal")
    mappings: dict[str, Path] = {}
    for match in mapping_matches:
        scope = match.group("scope")
        relative = Path(match.group("path"))
        if scope in mappings:
            raise KotlinSizeError(f"unsupported project layout: duplicate mapping for {scope}")
        if relative.is_absolute() or not relative.parts or any(part in {"", ".", ".."} for part in relative.parts):
            raise KotlinSizeError(f"unsupported project layout: unsafe project path for {scope}")
        mappings[scope] = relative

    supported_mappings = set(included)
    for scope in included:
        segments = scope.removeprefix(":").split(":")
        supported_mappings.update(
            ":" + ":".join(segments[:depth])
            for depth in range(1, len(segments))
        )
    unexpected = sorted(mappings.keys() - supported_mappings)
    if unexpected:
        raise KotlinSizeError(
            "unsupported project layout: mapping is not an included or implicit parent project: "
            + ", ".join(unexpected),
        )

    missing = sorted(included - mappings.keys())
    if missing:
        raise KotlinSizeError(
            "unsupported project layout: included modules lack literal project mappings: "
            + ", ".join(missing),
        )
    for scope, relative in sorted(mappings.items()):
        project_root = application_root / relative
        try:
            resolved_root = project_root.resolve(strict=True)
        except (OSError, RuntimeError) as error:
            raise KotlinSizeError(
                f"unsupported project layout: project root for {scope} is unavailable: {relative.as_posix()}",
            ) from error
        if resolved_root != project_root or not project_root.is_dir():
            raise KotlinSizeError(
                f"unsupported project layout: project root for {scope} must be a real directory: "
                f"{relative.as_posix()}",
            )
    for scope in sorted(included):
        project_root = application_root / mappings[scope]
        if not (project_root / "build.gradle.kts").is_file():
            raise KotlinSizeError(
                f"unsupported project layout: {scope} lacks {mappings[scope].as_posix()}/build.gradle.kts",
            )
    return included, mappings


def output_roots(application_root: Path, mappings: dict[str, Path]) -> set[Path]:
    project_roots = {application_root, application_root / "buildSrc"}
    project_roots.update(application_root / relative for relative in mappings.values())
    return {
        project_root / output
        for project_root in project_roots
        for output in ("build", ".gradle", ".kotlin")
    }


def discover_paths(scan_root: Path, excluded: set[Path]) -> list[Path]:
    paths: list[Path] = []

    def walk_error(error: OSError) -> None:
        raise KotlinSizeError(f"could not discover Kotlin sources: {error}") from error

    try:
        for directory, names, files in os.walk(scan_root, topdown=True, onerror=walk_error):
            current = Path(directory)
            retained: list[str] = []
            for name in sorted(names):
                child = current / name
                if child.is_symlink():
                    raise KotlinSizeError(
                        f"could not discover Kotlin sources: symbolic-link directory is unsupported: {child}",
                    )
                if child in excluded:
                    continue
                retained.append(name)
            names[:] = retained
            for name in sorted(files):
                path = current / name
                if path.suffix in KOTLIN_SUFFIXES:
                    paths.append(path)
    except KotlinSizeError:
        raise
    except OSError as error:
        raise KotlinSizeError(f"could not discover Kotlin sources: {error}") from error
    return sorted(paths)


def scan(application_root: Path, scope: str | None = None) -> list[SourceSize]:
    application_root = application_root.absolute()
    if not application_root.is_dir():
        raise KotlinSizeError(f"application root is not a directory: {application_root}")
    included, mappings = project_layout(application_root)
    if scope is not None:
        if not PROJECT_SCOPE.fullmatch(scope) or scope not in included:
            raise KotlinSizeError(f"unsupported scope: {scope}")
        scan_root = application_root / mappings[scope]
    else:
        scan_root = application_root

    result = []
    for path in discover_paths(scan_root, output_roots(application_root, mappings)):
        content = read_utf8(path)
        result.append(
            SourceSize(
                relative_path=path.relative_to(application_root).as_posix(),
                lines=count_physical_lines(content),
            ),
        )
    return sorted(result)


def run(
    application_root: Path,
    scope: str | None,
    *,
    stdout: TextIO = sys.stdout,
    stderr: TextIO = sys.stderr,
) -> int:
    try:
        sources = scan(application_root, scope)
    except KotlinSizeError as error:
        print(f"Kotlin source size check error: {error}", file=stderr)
        return 2

    violations = [source for source in sources if source.lines > MAX_LINES]
    if violations:
        for source in violations:
            print(
                f"{source.relative_path}: {source.lines} lines (maximum {MAX_LINES})",
                file=stderr,
            )
        noun = "violation" if len(violations) == 1 else "violations"
        print(
            f"Kotlin source size check failed: {len(violations)} {noun} among "
            f"{len(sources)} files (maximum {MAX_LINES}).",
            file=stderr,
        )
        return 1

    print(
        f"Kotlin source size check passed: {len(sources)} files, maximum {MAX_LINES} lines.",
        file=stdout,
    )
    return 0


def main(arguments: list[str]) -> int:
    if len(arguments) > 1:
        print("Usage: check-kotlin-size.py [scope]", file=sys.stderr)
        return 2
    scope = arguments[0] if arguments else None
    return run(Path(__file__).resolve().parents[1], scope)


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
