#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 Mudlej
# SPDX-License-Identifier: GPL-3.0-or-later

from __future__ import annotations

import hashlib
import json
from pathlib import Path
import re
import sys
import tomllib
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
WRAPPER_JAR_SHA256 = "497c8c2a7e5031f6aa847f88104aa80a93532ec32ee17bdb8d1d2f67a194a9c7"
WRAPPER_DISTRIBUTION_SHA256 = "553c78f50dafcd54d65b9a444649057857469edf836431389695608536d6b746"
LIBWEBP_SHA256 = "e4ab7009bf0629fd11982d4c2aa83964cf244cffba7347ecd39019a9e38c4564"
PRERELEASE = re.compile(r"(?:^|[.\-_])(alpha|beta|rc|snapshot)(?:[.\-_0-9]|$)", re.IGNORECASE)
DYNAMIC = re.compile(r"(?:\+|latest\.(?:release|integration)|[\[(].*,.*[\])])", re.IGNORECASE)
UTP_CONFIGURATION_PREFIX = "_internal-unified-test-platform"
FORBIDDEN_COORDINATE_TEXT = re.compile(
    r"(?:com\.google\.android\.gms|com\.google\.firebase|play-services|firebase-|"
    r"analytics|appcenter|crashlytics|sentry|adjust|appsflyer|facebook\.android|"
    r"coil-gif|coil-network|okhttp-dnsoverhttps|ffmpeg-kit|ffmpegkit|com\.arthenica)",
    re.IGNORECASE,
)
REVIEWED_ROOT_KGP_COORDINATE = "org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.0"
LITERAL_DEPENDENCY_COORDINATE = re.compile(
    r"(?P<quote>[\"'])(?P<coordinate>[A-Za-z0-9_.-]+:[A-Za-z0-9_.-]+(?::[^\"'\s]+)?)(?P=quote)"
)
REVIEWED_ROOT_KGP_DECLARATION = re.compile(
    r"\bclasspath\s*\(\s*[\"']org\.jetbrains\.kotlin:kotlin-gradle-plugin:2\.4\.0[\"']\s*\)"
)

REQUIRED_CATALOG_VERSIONS = {
    "agp": "9.1.0",
    "kotlin": "2.4.0",
    "ksp": "2.3.11",
    "hilt": "2.60.1",
    "compose-bom": "2026.11.01",
    "activity-compose": "1.13.0",
    "lifecycle": "2.10.0",
    "navigation3": "1.1.6",
    "navigationevent": "1.1.2",
    "arrow": "2.2.3",
    "coroutines": "1.11.0",
    "datastore": "1.2.1",
    "window": "1.5.1",
    "room": "2.8.4",
    "paging": "3.5.0",
    "coil": "3.5.0",
    "telephoto": "0.19.0",
    "media3": "1.11.0",
    "gif": "1.2.32",
    "exifinterface": "1.4.2",
    "heifwriter": "1.2.0",
    "appcompat": "1.7.1",
    "emoji2": "1.7.0",
    "core": "1.18.0",
    "benchmark": "1.4.1",
    "serialization": "1.10.0",
    "junit-jupiter": "6.1.3",
    "androidx-test": "1.7.0",
    "androidx-test-junit": "1.3.0",
    "espresso": "3.7.0",
    "uiautomator": "2.3.0",
}

def is_reviewed_tool_prerelease(group: str, version: str) -> bool:
    return (
        (group == "com.google.testing.platform" and version == "0.0.9-alpha04")
        or (group == "com.android.tools.build.jetifier" and version == "1.0.0-beta10")
    )


def is_reviewed_tool_configuration(group: str, version: str, name: str) -> bool:
    if group == "com.android.tools.build.jetifier" and version == "1.0.0-beta10":
        return name == "classpath"
    return name.startswith(UTP_CONFIGURATION_PREFIX)



class PolicyError(RuntimeError):
    pass


def require(condition: bool, message: str) -> None:
    if not condition:
        raise PolicyError(message)


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


def production_gradle_files(root: Path) -> list[Path]:
    result: list[Path] = []
    for path in root.rglob("*"):
        if not path.is_file() or path.suffix not in {".gradle", ".kts"}:
            continue
        relative = path.relative_to(root)
        if relative.parts[0] == "archived" or "build" in relative.parts or ".gradle" in relative.parts:
            continue
        result.append(path)
    return sorted(result)

REPOSITORY_CALL = re.compile(
    r"(?<![\w`])`?(google|mavenCentral|mavenLocal|gradlePluginPortal|maven|ivy|flatDir)`?\s*(?=[({])"
)


def mask_gradle_non_code(text: str) -> str:
    masked = list(text)
    index = 0
    state = "code"
    quote = ""
    while index < len(text):
        if state == "code":
            if text.startswith("//", index):
                masked[index:index + 2] = "  "
                index += 2
                state = "line-comment"
            elif text.startswith("/*", index):
                masked[index:index + 2] = "  "
                index += 2
                state = "block-comment"
            elif text.startswith('"""', index):
                masked[index:index + 3] = "   "
                index += 3
                state = "triple-string"
            elif text[index] in {'"', "'"}:
                quote = text[index]
                masked[index] = " "
                index += 1
                state = "string"
            else:
                index += 1
        elif state == "line-comment":
            if text[index] == "\n":
                state = "code"
            else:
                masked[index] = " "
            index += 1
        elif state == "block-comment":
            if text.startswith("*/", index):
                masked[index:index + 2] = "  "
                index += 2
                state = "code"
            else:
                if text[index] != "\n":
                    masked[index] = " "
                index += 1
        elif state == "triple-string":
            if text.startswith('"""', index):
                masked[index:index + 3] = "   "
                index += 3
                state = "code"
            else:
                if text[index] != "\n":
                    masked[index] = " "
                index += 1
        elif text[index] == "\\":
            masked[index] = " "
            if index + 1 < len(text):
                if text[index + 1] != "\n":
                    masked[index + 1] = " "
                index += 2
            else:
                index += 1
        elif text[index] == quote:
            masked[index] = " "
            index += 1
            state = "code"
        else:
            if text[index] != "\n":
                masked[index] = " "
            index += 1
    return "".join(masked)


def gradle_block(masked: str, pattern: str, label: str, start: int = 0, end: int | None = None) -> tuple[int, int]:
    end = len(masked) if end is None else end
    matches = list(re.finditer(pattern, masked[start:end]))
    require(len(matches) == 1, f"settings must contain exactly one {label} block")
    opening = start + matches[0].end() - 1
    depth = 0
    for index in range(opening, end):
        if masked[index] == "{":
            depth += 1
        elif masked[index] == "}":
            depth -= 1
            if depth == 0:
                return opening + 1, index
    raise PolicyError(f"unterminated {label} block")


def repository_declarations(masked: str, start: int = 0, end: int | None = None) -> list[tuple[str, int]]:
    end = len(masked) if end is None else end
    return [(match.group(1), start + match.start()) for match in REPOSITORY_CALL.finditer(masked[start:end])]

def top_level_repository_declarations(masked: str, start: int, end: int) -> list[tuple[str, int]]:
    result: list[tuple[str, int]] = []
    depth = 0
    cursor = start
    for name, position in repository_declarations(masked, start, end):
        for character in masked[cursor:position]:
            if character == "{":
                depth += 1
            elif character == "}":
                depth -= 1
        if depth == 0:
            result.append((name, position))
        cursor = position
    return result




def approved_repository_blocks(masked: str) -> list[tuple[str, int, int]]:
    plugin_start, plugin_end = gradle_block(masked, r"\bpluginManagement\s*\{", "pluginManagement")
    plugin_repositories = gradle_block(
        masked, r"\brepositories\s*\{", "pluginManagement repositories", plugin_start, plugin_end
    )
    dependency_start, dependency_end = gradle_block(
        masked, r"\bdependencyResolutionManagement\s*\{", "dependencyResolutionManagement"
    )
    dependency_repositories = gradle_block(
        masked,
        r"\brepositories\s*\{",
        "dependencyResolutionManagement repositories",
        dependency_start,
        dependency_end,
    )
    before_start, before_end = gradle_block(masked, r"\bgradle\s*\.\s*beforeProject\s*\{", "gradle.beforeProject")
    buildscript_repositories = gradle_block(
        masked,
        r"\bbuildscript\s*\.\s*repositories\s*\{",
        "gradle.beforeProject buildscript repositories",
        before_start,
        before_end,
    )
    return [
        ("pluginManagement repositories", *plugin_repositories),
        ("dependencyResolutionManagement repositories", *dependency_repositories),
        ("gradle.beforeProject buildscript repositories", *buildscript_repositories),
    ]


def require_approved_repository_declarations(path: Path, text: str) -> None:
    masked = mask_gradle_non_code(text)
    require(
        repository_declarations(text) == repository_declarations(masked),
        f"repository calls in comments or strings are prohibited in {path.name}",
    )
    blocks = approved_repository_blocks(masked)
    approved_positions: set[int] = set()
    for label, start, end in blocks:
        declarations = top_level_repository_declarations(masked, start, end)
        require(
            [name for name, _ in declarations] == ["google", "mavenCentral"],
            f"{label} must declare exactly google and mavenCentral repositories",
        )
        approved_positions.update(position for _, position in declarations)
    for name, position in repository_declarations(masked):
        require(
            position in approved_positions and name in {"google", "mavenCentral"},
            f"unapproved repository declaration {name} in {path.name}",
        )




def check_repositories(root: Path) -> None:
    settings_path = root / "settings.gradle.kts"
    settings = settings_path.read_text(encoding="utf-8")
    require_approved_repository_declarations(settings_path, settings)
    require("gradlePluginPortal" not in settings and "jcenter" not in settings, "Plugin Portal/JCenter is prohibited")
    require(settings.count("google {") == 3, "settings must own exactly three filtered Google repository declarations")
    require(settings.count("mavenCentral {") == 3, "settings must own exactly three filtered Maven Central declarations")
    require(settings.count("releasesOnly()") == 6, "every repository must be releases-only")
    require("RepositoriesMode.FAIL_ON_PROJECT_REPOS" in settings, "project repositories must fail")
    google_prefixes = (
        "androidx\\\\..*",
        "com\\\\.android.*",
        "com\\\\.google\\\\.android\\\\..*",
        "com\\\\.google\\\\.testing\\\\.platform(?:\\\\..*)?",
    )
    for prefix in google_prefixes:
        require(settings.count(prefix) == 6, f"Google namespace is not complementarily filtered: {prefix}")
    require(
        "com\\\\.google\\\\.android(?:\\\\..*)?" not in settings,
        "exact com.google.android must remain on Maven Central for the locked annotations artifact",
    )
    normalized_settings = settings.replace("\\", "")
    require(
        "com.google.dagger" not in normalized_settings,
        "Hilt plugin markers/artifacts are Maven Central inputs and must not be routed exclusively to Google Maven",
    )
    for path in production_gradle_files(root):
        if path == settings_path:
            continue
        text = path.read_text(encoding="utf-8")
        masked = mask_gradle_non_code(text)
        require(
            repository_declarations(text) == repository_declarations(masked),
            f"repository calls in comments or strings are prohibited: {path.relative_to(root)}",
        )
        require(
            not repository_declarations(masked),
            f"project/buildscript repository declaration is prohibited: {path.relative_to(root)}",
        )
        require(
            not re.search(r"\brepositories\s*(?:\{|\.|\()", masked),
            f"project/buildscript repository declaration is prohibited: {path.relative_to(root)}",
        )
        require("gradlePluginPortal" not in text and "jcenter" not in text, f"forbidden repository in {path.relative_to(root)}")


def check_literal_dependency_coordinates(root: Path, path: Path, text: str) -> None:
    reviewed_spans = [
        match.span()
        for match in REVIEWED_ROOT_KGP_DECLARATION.finditer(text)
    ] if path == root / "build.gradle.kts" else []
    for match in LITERAL_DEPENDENCY_COORDINATE.finditer(text):
        is_reviewed_root_kgp = (
            match.group("coordinate") == REVIEWED_ROOT_KGP_COORDINATE
            and any(start <= match.start() and match.end() <= end for start, end in reviewed_spans)
        )
        require(
            is_reviewed_root_kgp,
            f"literal direct Gradle dependency coordinate is prohibited in "
            f"{path.relative_to(root)}: {match.group('coordinate')}",
        )


def check_catalog(root: Path) -> None:
    catalog_path = root / "gradle/libs.versions.toml"
    data = tomllib.loads(catalog_path.read_text(encoding="utf-8"))
    require(
        data.get("versions", {}) == REQUIRED_CATALOG_VERSIONS,
        f"catalog version pins differ from policy: expected {REQUIRED_CATALOG_VERSIONS}, found {data.get('versions', {})}",
    )
    for name, version in data.get("versions", {}).items():
        require(isinstance(version, str) and version.strip() == version and version, f"invalid catalog version {name}")
        require(not DYNAMIC.search(version), f"dynamic/range catalog version is prohibited: {name}={version}")
        require(not PRERELEASE.search(version), f"prerelease catalog version is prohibited: {name}={version}")
    text = catalog_path.read_text(encoding="utf-8")
    require(not FORBIDDEN_COORDINATE_TEXT.search(text), "catalog contains a prohibited non-free/network/tracking dependency")
    for path in production_gradle_files(root):
        text = path.read_text(encoding="utf-8")
        check_literal_dependency_coordinates(root, path, text)
        require(not FORBIDDEN_COORDINATE_TEXT.search(text), f"prohibited dependency text in {path.relative_to(root)}")
    root_build = root / "build.gradle.kts"
    if root_build.is_file():
        require(
            len(REVIEWED_ROOT_KGP_DECLARATION.findall(root_build.read_text(encoding="utf-8"))) == 1,
            "root buildscript must contain exactly one reviewed KGP classpath coordinate",
        )


def check_wrapper(root: Path) -> None:
    wrapper_jar = root / "gradle/wrapper/gradle-wrapper.jar"
    properties = (root / "gradle/wrapper/gradle-wrapper.properties").read_text(encoding="utf-8")
    sidecar = (root / "gradle/wrapper/gradle-wrapper.jar.sha256").read_text(encoding="utf-8").strip()
    require(sha256(wrapper_jar) == WRAPPER_JAR_SHA256, "Gradle wrapper JAR checksum mismatch")
    require(sidecar == f"{WRAPPER_JAR_SHA256}  gradle-wrapper.jar", "wrapper JAR checksum sidecar mismatch")
    require("gradle-9.5.0-bin.zip" in properties, "Gradle wrapper distribution must be 9.5.0 bin")
    require(f"distributionSha256Sum={WRAPPER_DISTRIBUTION_SHA256}" in properties, "wrapper distribution SHA-256 mismatch")
    require("validateDistributionUrl=true" in properties, "wrapper distribution URL validation must be enabled")


def check_verification_metadata(root: Path, require_populated: bool = True) -> None:
    path = root / "gradle/verification-metadata.xml"
    require(path.is_file(), "missing strict dependency verification metadata bootstrap")
    tree = ET.parse(path)
    configuration = tree.getroot().find("{*}configuration")
    require(configuration is not None, "verification metadata has no configuration")
    require(configuration.findtext("{*}verify-metadata") == "true", "POM/module metadata verification must be enabled")
    require(configuration.findtext("{*}verify-signatures") == "false", "verification must be strict reviewed SHA-256, not opportunistic signatures")
    artifacts = tree.getroot().findall("./{*}components/{*}component/{*}artifact")
    if require_populated:
        require(bool(artifacts), "verification metadata bootstrap is empty; run the connected reviewed verification-write command")
    for component in tree.getroot().findall("./{*}components/{*}component"):
        group = component.attrib.get("group", "")
        name = component.attrib.get("name", "")
        version = component.attrib.get("version", "")
        reviewed_tool_exception = is_reviewed_tool_prerelease(group, version)
        require(not PRERELEASE.search(version) or reviewed_tool_exception, f"unreviewed prerelease in verification metadata: {group}:{name}:{version}")
        require(
            not FORBIDDEN_COORDINATE_TEXT.search(f"{group}:{name}") or group.startswith("com.android.tools"),
            f"prohibited component in verification metadata: {group}:{name}:{version}",
        )
    for artifact in artifacts:
        hashes = [child for child in artifact if child.tag.rsplit("}", 1)[-1] == "sha256"]
        require(bool(hashes), f"artifact lacks reviewed SHA-256: {artifact.attrib.get('name')}")
        require(all(re.fullmatch(r"[0-9a-f]{64}", item.attrib.get("value", "")) for item in hashes), "invalid SHA-256 value")
        require(all(child.tag.rsplit("}", 1)[-1] == "sha256" for child in artifact), f"non-SHA-256 checksum found for {artifact.attrib.get('name')}")


def check_locked_prerelease_scopes(lockfiles: list[Path]) -> None:
    for path in lockfiles:
        for line in path.read_text(encoding="utf-8").splitlines():
            coordinate, separator, scope_text = line.partition("=")
            parts = coordinate.split(":")
            if not separator or len(parts) != 3 or not PRERELEASE.search(parts[2]):
                continue
            group, name, version = parts
            require(
                is_reviewed_tool_prerelease(group, version),
                f"unreviewed prerelease in dependency lock: {group}:{name}:{version}",
            )
            scopes = [scope.strip() for scope in scope_text.split(",") if scope.strip()]
            require(
                scopes and all(is_reviewed_tool_configuration(group, version, scope) for scope in scopes),
                f"tool prerelease escaped its reviewed tool-only configurations in {path}: {line}",
            )


def check_locks(root: Path, require_populated: bool = True) -> None:
    build = (root / "build.gradle.kts").read_text(encoding="utf-8")
    require(
        "lockMode.set(LockMode.STRICT)" in build and "lockAllConfigurations()" in build,
        "all project configurations must use strict dependency locking",
    )
    if not require_populated:
        return
    buildscript_lock = root / "buildscript-gradle.lockfile"
    require(buildscript_lock.is_file(), "root buildscript dependency lock is missing")
    require("kotlin-gradle-plugin" in buildscript_lock.read_text(encoding="utf-8"), "root buildscript Kotlin Gradle Plugin classpath is not separately locked")
    projects = (root / "settings.gradle.kts").read_text(encoding="utf-8")
    lockfiles = [buildscript_lock]
    for project in sorted(set(re.findall(r'"(:[^\"]+)"', projects))):
        project_dir = root / "src"
        project_dir = project_dir.joinpath(*project.removeprefix(":").split(":"))
        if not (project_dir / "build.gradle").is_file() and not (project_dir / "build.gradle.kts").is_file():
            continue
        lockfile = project_dir / "gradle.lockfile"
        require(lockfile.is_file(), f"strict dependency lock is missing for {project}")
        lockfiles.append(lockfile)
    check_locked_prerelease_scopes(lockfiles)


def check_native_source(root: Path, require_generated: bool = True) -> None:
    manifest = json.loads((root / "supply-chain/native-sources.json").read_text(encoding="utf-8"))
    components = manifest.get("components", [])
    require(
        manifest.get("schemaVersion") == 1
        and sorted(item["name"] for item in components) == ["android-gif-drawable", "libwebp"],
        "invalid native source manifest",
    )
    check_gif_source(root, next(item for item in components if item["name"] == "android-gif-drawable"), require_generated)
    check_libwebp_source(root, next(item for item in components if item["name"] == "libwebp"))
    forbidden = []
    for path in root.rglob("*"):
        if not path.is_file() or "archived" in path.parts or "build" in path.parts or ".gradle" in path.parts or ".cxx" in path.parts:
            continue
        if path.suffix.lower() in {".so", ".aar", ".zip", ".tgz", ".gz", ".a"}:
            forbidden.append(path.relative_to(root).as_posix())
        if path.suffix.lower() == ".jar" and path != root / "gradle/wrapper/gradle-wrapper.jar":
            forbidden.append(path.relative_to(root).as_posix())
    require(not forbidden, f"unreviewed source/binary archive committed: {forbidden}")


LIBWEBP_COPYING_SHA256 = "5aec868f669e384a22372a4e8a1a6cd7d44c64cd451f960ca69cc170d1e13acf"
LIBWEBP_PATENTS_SHA256 = "cc3273e0694ea5896145e0677699b53471b03ea43021ddc50e7923fbb9f5023c"
LIBWEBP_EXPORTS = [
    f"Java_com_mudlej_mjgallery_media_webp_WebpNative_{name}" for name in ("close", "decode", "encodeLossless", "frames", "open")
]


def check_libwebp_source(root: Path, component: dict) -> None:
    require(component["version"] == "1.6.0" and component["coordinate"] == "org.webmproject:libwebp:1.6.0", "libwebp must be pinned to 1.6.0")
    require(component["sha256"] == LIBWEBP_SHA256, "libwebp source checksum mismatch")
    require(component["sourceUrl"] == "https://storage.googleapis.com/downloads.webmproject.org/releases/webp/libwebp-1.6.0.tar.gz", "libwebp official URL mismatch")
    require(component["archiveRoot"] == "libwebp-1.6.0" and component["spdxLicenseExpression"] == "BSD-3-Clause", "libwebp archive/license pin mismatch")
    android = component["android"]
    require(android == {
        "ndk": "28.2.13676358", "cmake": "3.22.1", "cppStandard": "17", "stl": "none", "minSdk": 30,
        "abis": ["arm64-v8a", "armeabi-v7a", "x86", "x86_64"], "maxPageSize": 16384,
    }, "native tool pins mismatch")
    require(component["patches"] == [], "libwebp patches must be empty")
    series = root / component["patchSeries"]
    require(not [line for line in series.read_text(encoding="utf-8").splitlines() if line.strip() and not line.lstrip().startswith("#")], "libwebp patch series is not empty")
    copying = root / component["copying"]
    patents = root / component["patents"]
    require(copying.is_file() and patents.is_file(), "libwebp COPYING/PATENTS are missing")
    require(sha256(copying) == LIBWEBP_COPYING_SHA256 and sha256(patents) == LIBWEBP_PATENTS_SHA256, "libwebp COPYING/PATENTS differ from upstream")
    notice = root / component["licenseText"]
    require(component["licenseText"] == "supply-chain/license-texts/libwebp.txt" and notice.is_file(), "libwebp packaged notice is missing")
    notice_text = notice.read_text(encoding="utf-8")
    require(copying.read_text(encoding="utf-8") in notice_text and patents.read_text(encoding="utf-8") in notice_text,
            "libwebp packaged notice must carry COPYING and PATENTS in full")
    require(bool(component.get("copyright")) and bool(component.get("updateOwner")) and (root / component["buildRecipe"]).is_file(),
            "libwebp copyright/update owner/build recipe missing")
    require(component["packagedFromSource"] is True, "libwebp must be declared as packaged from source")
    require(component["compiledLibraries"] == ["sharpyuv", "webp", "webpdemux"], "libwebp compiled library set changed")
    jni = component["jni"]
    require(jni["library"] == "libmjwebp.so" and jni["needed"] == ["libc.so", "libm.so"] and jni["exports"] == LIBWEBP_EXPORTS,
            "libwebp JNI boundary changed")
    cmake = (root / jni["cmake"]).read_text(encoding="utf-8")
    for needle in (
        'add_subdirectory("${MJ_LIBWEBP_SOURCE}"', "EXCLUDE_FROM_ALL", "target_link_libraries(mjwebp PRIVATE webpdemux webp)",
        "-Wl,-z,max-page-size=16384", "-Wl,--version-script=", "-Wl,--exclude-libs,ALL", '"-ffile-prefix-map=${MJ_LIBWEBP_SOURCE}=',
        '"$<$<NOT:$<CONFIG:Debug>>:-g0>"', "WEBP_BUILD_LIBWEBPMUX", "WEBP_BUILD_EXTRAS",
    ):
        require(needle in cmake, f"libwebp CMake build lost: {needle}")
    for forbidden_text in ("FetchContent", "ExternalProject", "file(DOWNLOAD", "patch", "find_package"):
        require(forbidden_text not in cmake, f"libwebp CMake build must not use {forbidden_text}")
    version_script = (root / jni["versionScript"]).read_text(encoding="utf-8").split()
    require(version_script == ["{", "global:", "Java_com_mudlej_mjgallery_media_webp_WebpNative_*;", "local:", "*;", "};"],
            "libwebp version script must export only the MJ JNI functions")
    bridge = (root / jni["bridge"]).read_text(encoding="utf-8")
    require(sorted(set(re.findall(r"\b(Java_com_mudlej_mjgallery_media_webp_WebpNative_\w+)\(", bridge))) == LIBWEBP_EXPORTS,
            "libwebp JNI bridge exports differ from the declared boundary")
    require(not re.search(r'#include\s*"(?!webp/(decode|demux|encode)\.h)', bridge), "libwebp JNI bridge includes non-public headers")
    kotlin = (root / jni["kotlin"]).read_text(encoding="utf-8")
    require('System.loadLibrary("mjwebp")' in kotlin and kotlin.count("external fun") == len(LIBWEBP_EXPORTS), "libwebp Kotlin boundary changed")
    gradle = (root / "src/media/build.gradle.kts").read_text(encoding="utf-8")
    for needle in ('ndkVersion = "28.2.13676358"', 'version = "3.22.1"', "verifyLibwebpSource", "-DANDROID_STL=none", "scripts/libwebp-source.py"):
        require(needle in gradle, f"media native build lost: {needle}")
    libraries = component["nativeLibraries"]
    require(set(libraries) == {f"lib/{abi}/libmjwebp.so" for abi in android["abis"]}, "libwebp native ABI inventory mismatch")
    allowlist = dict(
        line.split("\t") for line in (root / "supply-chain/native-runtime-allowlist.txt").read_text().splitlines()
        if line and not line.startswith("#")
    )
    require(all(re.fullmatch(r"[0-9a-f]{64}", digest) and allowlist.get(path) == digest for path, digest in libraries.items()),
            "libwebp native allowlist/provenance mismatch")
    fdroid = (root / "fdroid/source-inputs.yml").read_text(encoding="utf-8")
    for needle in (f"sha256: {LIBWEBP_SHA256}", "packagedFromSource: true", "buildTimeNetwork: false", "ndk: 28.2.13676358", "cmake: 3.22.1"):
        require(needle in fdroid, f"F-Droid libwebp declaration lost: {needle}")


def check_gif_source(root: Path, component: dict, require_generated: bool = True) -> None:
    revision = "4684ce7067e7b741fef43574dc165d730a6cb4f2"
    require(
        component["version"] == "1.2.32"
        and component["coordinate"] == "pl.droidsonroids.gif:android-gif-drawable:1.2.32"
        and component["sourceTag"] == "v1.2.32"
        and component["sourceRevision"] == revision
        and component["sourceUrl"] == f"https://codeload.github.com/koral--/android-gif-drawable/tar.gz/{revision}"
        and component["archiveRoot"] == f"android-gif-drawable-{revision}"
        and component["sha256"] == "5a4151d79d7b3addcac0076d9bb5221c9ee3a171d87380193800c797295bf52c",
        "GIF source pin mismatch",
    )
    require(component["patches"] == [], "GIF source patches are not admitted")
    require(component["android"] == {
        "ndk": "29.0.14206865", "cmake": "4.1.2", "cStandard": "11", "stl": "none",
        "minSdk": 21, "abis": ["arm64-v8a", "armeabi-v7a", "x86", "x86_64"], "maxPageSize": 16384,
    }, "GIF upstream native build pins mismatch")
    require((root / component["buildRecipe"]).is_file() and bool(component["updateOwner"]), "GIF build recipe/update owner missing")
    require(
        component["copying"] == "supply-chain/license-texts/android-gif-drawable.txt"
        and component["spdxLicenseExpression"] == "MIT AND BSD-3-Clause AND Apache-2.0"
        and sha256(root / component["copying"]) == "5b93748a17efd03bd8b58c1568d3309ead84a46a7558ed2dc5c211b6a238d14a",
        "GIF bundled license/notice mismatch",
    )
    rows = [line.split("\t") for line in (root / "supply-chain/license-policy.tsv").read_text().splitlines()
            if line and not line.startswith("#")]
    licenses = {row[0]: row for row in rows}
    require(
        licenses["pl.droidsonroids.gif"][1] == component["spdxLicenseExpression"]
        and licenses["pl.droidsonroids.gif"][4] == component["copying"]
        and licenses["com.getkeepsafe.relinker"][1] == "Apache-2.0"
        and licenses["com.getkeepsafe.relinker"][4] == "LICENSES/Apache-2.0.txt",
        "GIF/ReLinker packaged notice routing mismatch",
    )
    dependency = component["runtimeDependency"]
    relinker_revision = "41a5e0ce54a171b4633380404bb99dece01a6582"
    require(
        dependency["coordinate"] == "com.getkeepsafe.relinker:relinker:1.4.5"
        and dependency["sourceTag"] == "1.4.5"
        and dependency["sourceRevision"] == relinker_revision
        and dependency["sourceUrl"] == f"https://codeload.github.com/KeepSafe/ReLinker/tar.gz/{relinker_revision}"
        and dependency["sha256"] == "f44f9542c63ba50df2216071c7b22c265173d1667d21f8697b1b6540491475a5",
        "ReLinker source pin mismatch",
    )
    libraries = component["nativeLibraries"]
    require(set(libraries) == {
        f"lib/{abi}/libpl_droidsonroids_gif.so" for abi in component["android"]["abis"]
    }, "GIF native ABI inventory mismatch")
    allowlist = dict(
        line.split("\t") for line in (root / "supply-chain/native-runtime-allowlist.txt").read_text().splitlines()
        if line and not line.startswith("#")
    )
    require(all(
        re.fullmatch(r"[0-9a-f]{64}", digest) and allowlist.get(path) == digest
        for path, digest in libraries.items()
    ), "GIF native allowlist/provenance mismatch")
    if not require_generated:
        return
    metadata = ET.parse(root / "gradle/verification-metadata.xml")
    for item in (component, dependency):
        group, name, version = item["coordinate"].split(":")
        hashes = metadata.findall(
            f"./{{*}}components/{{*}}component[@group='{group}'][@name='{name}'][@version='{version}']"
            f"/{{*}}artifact[@name='{name}-{version}.aar']/{{*}}sha256"
        )
        require([value.attrib["value"] for value in hashes] == [item["artifactSha256"]], "GIF/ReLinker AAR verification mismatch")


def check_legal(root: Path) -> None:
    for path in (
        "LICENSE", "LICENSES/GPL-3.0-or-later.txt", "LICENSES/Apache-2.0.txt", "supply-chain/license-texts/EPL-2.0.txt",
        "supply-chain/license-texts/MIT.txt", "supply-chain/license-texts/BSD-2-Clause.txt", "supply-chain/license-texts/BSD-3-Clause.txt", "AUTHORS", "COPYRIGHT",
        "REUSE.toml", "BUILDING.md", "supply-chain/project-metadata.json", "supply-chain/license-policy.tsv",
        "supply-chain/bundled-assets.tsv", "supply-chain/POLICY.md", "metadata/com.mudlej.mjgallery.yml", "fdroid/source-inputs.yml",
    ):
        require((root / path).is_file() and (root / path).stat().st_size > 0, f"missing legal/source metadata: {path}")
    license_text = (root / "LICENSE").read_text(encoding="utf-8")
    require("GNU GENERAL PUBLIC LICENSE" in license_text and "Version 3, 29 June 2007" in license_text and len(license_text.splitlines()) >= 670, "root LICENSE is not complete GPLv3 text")
    metadata = json.loads((root / "supply-chain/project-metadata.json").read_text(encoding="utf-8"))
    require(metadata["spdxLicenseExpression"] == "GPL-3.0-or-later" and metadata["authors"] == ["Mudlej"], "project SPDX/author metadata mismatch")
    rows = [line.split("\t") for line in (root / "supply-chain/license-policy.tsv").read_text(encoding="utf-8").splitlines() if line and not line.startswith("#")]
    require(rows == sorted(rows, key=lambda row: row[0]), "reviewed license policy must be sorted by group")
    for row in rows:
        require(len(row) == 5 and (root / row[4]).is_file(), f"invalid reviewed license attribution row: {row}")
    assets = [line.split("\t") for line in (root / "supply-chain/bundled-assets.tsv").read_text(encoding="utf-8").splitlines()
              if line and not line.startswith("#")]
    for asset in assets:
        require(len(asset) == 7 and len(asset[0].split(":")) == 3 and (root / asset[1]).is_file() and (root / asset[6]).is_file(),
                f"invalid bundled asset row: {asset}")
        require(hashlib.sha256((root / asset[1]).read_bytes()).hexdigest() == asset[2], f"bundled asset checksum mismatch: {asset[1]}")


def check_diagnostic_paths_resource(root: Path) -> None:
    resources = sorted(
        path
        for path in (root / "src/app/src").rglob("mj_diagnostic_file_paths.xml")
        if path.is_file()
    )
    expected = root / "src/app/src/main/res/xml/mj_diagnostic_file_paths.xml"
    require(resources == [expected], f"diagnostic FileProvider paths overlays are prohibited: {resources}")
    paths = ET.parse(expected).getroot()
    children = list(paths)
    require(
        paths.tag == "paths"
        and len(children) == 1
        and children[0].tag == "cache-path"
        and children[0].attrib == {"name": "diagnostic_exports", "path": "diagnostic-exports/"},
        "diagnostic FileProvider paths must expose only cacheDir/diagnostic-exports/",
    )




def check_backup_resources(root: Path) -> None:
    required_domains = {
        "root", "file", "database", "sharedpref", "external",
        "device_root", "device_file", "device_database", "device_sharedpref",
    }
    resource_root = root / "src/app/src"
    expected = {
        "mj_backup_rules.xml": root / "src/app/src/main/res/xml/mj_backup_rules.xml",
        "mj_data_extraction_rules.xml": root / "src/app/src/main/res/xml/mj_data_extraction_rules.xml",
    }
    for name, expected_path in expected.items():
        resources = sorted(path for path in resource_root.rglob(name) if path.is_file())
        require(resources == [expected_path], f"{name} variant overlays are prohibited: {resources}")

    backup = ET.parse(expected["mj_backup_rules.xml"]).getroot()
    backup_children = list(backup)
    require(backup.tag == "full-backup-content" and not backup.attrib, "full-backup rules root must be exact")
    require(
        len(backup_children) == len(required_domains)
        and all(child.tag == "exclude" and set(child.attrib) == {"domain", "path"} and child.attrib["path"] == "." for child in backup_children)
        and {child.attrib["domain"] for child in backup_children} == required_domains,
        "full-backup rules must contain only exact deny-all exclusions",
    )

    extraction = ET.parse(expected["mj_data_extraction_rules.xml"]).getroot()
    extraction_children = list(extraction)
    require(extraction.tag == "data-extraction-rules" and not extraction.attrib, "data-extraction rules root must be exact")
    require(
        [child.tag for child in extraction_children] == ["cloud-backup", "device-transfer"]
        and all(not child.attrib for child in extraction_children),
        "data-extraction rules must contain exactly cloud-backup and device-transfer",
    )
    for section in extraction_children:
        children = list(section)
        require(
            len(children) == len(required_domains)
            and all(child.tag == "exclude" and set(child.attrib) == {"domain", "path"} and child.attrib["path"] == "." for child in children)
            and {child.attrib["domain"] for child in children} == required_domains,
            f"{section.tag} must contain only exact deny-all exclusions",
        )


def check_dependency_bootstrap(root: Path) -> None:
    build = (root / "build.gradle.kts").read_text(encoding="utf-8")
    justfile = (root / "justfile").read_text(encoding="utf-8")
    forbidden_resolvers = (
        "resolveAndLockAll",
        "resolveProjectDependenciesForLocking",
        "Configuration::isCanBeResolved",
        "incoming.artifacts.artifactFiles.files",
    )
    for marker in forbidden_resolvers:
        require(marker not in build and marker not in justfile, f"unsafe arbitrary configuration resolver remains: {marker}")
    required_tasks = (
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
    require(all(task in justfile for task in required_tasks), "dependency bootstrap does not cover every Stage 0 lifecycle input")
    require(justfile.count("{{ dependency_input_tasks }}") == 5, "dependency writers and checks must exercise one identical reviewed input set")
    require(justfile.count("--write-locks") == 3, "lock and verification writers must generate dependency locks")
    require(justfile.count("--write-verification-metadata sha256") == 2, "verification writers must generate SHA-256 metadata")
    require(justfile.count("--dependency-verification strict") == 2, "verification checks must enforce strict metadata")
    require(
        'verification-write-dev:\n    @bash "{{ root }}/../harness/scripts/check-android-environment.sh" build\n'
        in justfile,
        "development verification writer must use basic build environment checks before mutation",
    )
    for recipe in ("locks-write", "verification-write", "verification-check"):
        require(f"{recipe}: environment" in justfile, f"{recipe} must retain the full release environment gate")


def check_command_cutover(root: Path) -> None:
    justfile = (root / "justfile").read_text(encoding="utf-8")
    environment = (root.parent / "harness/scripts/check-android-environment.sh").read_text(encoding="utf-8")
    setup = (root / "first_time_setup.sh").read_text(encoding="utf-8")
    supply_chain_gradle = (root / "gradle/supply-chain.gradle").read_text(encoding="utf-8")
    require("archived/" not in justfile and "stack-probe" not in justfile, "root just commands must never touch the archived build")
    require('../harness/scripts/check-android-environment.sh' in justfile, "production commands must use the repository-root harness")
    require('gradlew := root + "/gradlew"' in justfile, "root just commands must use the production wrapper")
    for recipe in ("setup:", "build mode *args:", "lint *args:", "test *args:", "check mode *args:", "clean:", "locks-write:", "verification-write:", "verification-write-dev:", "verification-check:", "release-offline:", "connected-check serial:", "stage-zero serial:", "manifest-policy:", "apk-policy:", "sbom:", "licenses:", "profile:", "upgrade-evidence:", "policy-mutations:"):
        require(re.search(r"^" + re.escape(recipe), justfile, re.MULTILINE) is not None, f"missing production root command: {recipe.removesuffix(':')}")
    connected = (root / "scripts/run-connected-stage-zero.sh").read_text(encoding="utf-8")
    require("--no-configuration-cache" in connected, "connected instrumentation must disable incompatible configuration cache")
    require('scripts/verify-isolated-release.py' in justfile, "offline release command must use the isolated network-denied verifier")
    require("releaseSupplyChainEvidence" in justfile and "supplyChainPolicyMutationTests" in justfile, "workstation gate must own native and mutation evidence")
    require(
        '_stage-zero-workstation: environment' in justfile
        and 'just --justfile "{{ root }}/justfile" _stage-zero-workstation &&' in justfile,
        "stage-zero must retain its heavyweight workstation gate separately from check debug",
    )
    require('GRADLE_WRAPPER="$ROOT_DIR/gradlew"' in environment and "archived/" not in environment, "environment checker must use only the production wrapper")
    require('(cd "$ROOT_DIR" && just setup)' in setup, "first-time setup must finish through the unchanged production setup command")
    profile = (root / "src/app/src/main/baseline-prof.txt").read_text(encoding="utf-8")
    require("MjGalleryApplication;" in profile and "MainActivity;" in profile, "minimal native AGP baseline profile source is missing")
    for variant, task_name in (
        ("release", "verifyReleaseBaselineProfileConsumption"),
        ("benchmark", "verifyBenchmarkBaselineProfileConsumption"),
    ):
        require(
            f"tasks.register('{task_name}', Exec)" in supply_chain_gradle
            and f"dependsOn(':app:assemble{variant.capitalize()}')" in supply_chain_gradle
            and f"dir('outputs/apk/{variant}')" in supply_chain_gradle
            and f"'--variant', '{variant}'" in supply_chain_gradle,
            f"{variant} baseline profile must be verified through exact intermediates and APK consumption",
        )
    require(
        "verifyReleaseBaselineProfileConsumption," in supply_chain_gradle
        and "verifyBenchmarkBaselineProfileConsumption," in supply_chain_gradle
        and "'verifyBaselineProfileConsumption'," in supply_chain_gradle,
        "release evidence must aggregate both release and benchmark baseline profile consumption",
    )



def check_all(root: Path = ROOT, require_generated: bool = True) -> None:
    check_repositories(root)
    check_catalog(root)
    check_wrapper(root)
    check_diagnostic_paths_resource(root)
    check_verification_metadata(root, require_generated)
    check_locks(root, require_generated)
    check_native_source(root, require_generated)
    check_legal(root)
    check_backup_resources(root)
    check_command_cutover(root)
    check_dependency_bootstrap(root)


def main() -> None:
    bootstrap = "--bootstrap" in sys.argv[1:]
    try:
        check_all(ROOT, require_generated=not bootstrap)
    except (PolicyError, KeyError, ValueError, ET.ParseError) as error:
        print(f"supply-chain policy failed: {error}", file=sys.stderr)
        raise SystemExit(1)
    print("supply-chain policy passed")


if __name__ == "__main__":
    main()
