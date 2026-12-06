from __future__ import annotations

import os
import re
import subprocess
from dataclasses import dataclass
from pathlib import Path

APPLICATION_ROOT = Path(__file__).resolve().parent.parent
REPOSITORY_ROOT = APPLICATION_ROOT.parent
BUILD_FILE = APPLICATION_ROOT / "src/app/build.gradle.kts"
BUILD_FILE_IN_GIT = BUILD_FILE.relative_to(REPOSITORY_ROOT).as_posix()
OUTPUTS = APPLICATION_ROOT / "src/app/build/outputs"
SIGNED = REPOSITORY_ROOT / "signed"
METADATA = REPOSITORY_ROOT / "fastlane/metadata/android"
DEFAULT_LOCALE = "en-US"
PACKAGE_NAME = "com.mudlej.mjgallery"
GITHUB_REPOSITORY = "mudlej/mj_gallery"
PLAY_KEY = Path("~/.config/mj-pdf/play-service-account.enc")
PLAY_TRACKS = ("internal", "alpha", "beta", "production")
ABIS = ("armeabi-v7a", "arm64-v8a", "x86", "x86_64")
RELEASE_STEP = 10
BUILD_TOOLS_VERSION = "36.0.0"

VERSION_NAME = re.compile(r'^\s*versionName = "([^"]+)"\s*$', re.MULTILINE)
VERSION_CODE = re.compile(r"^\s*versionCode = (\d+)\s*$", re.MULTILINE)


@dataclass(frozen=True)
class Version:
    name: str
    code: int

    @property
    def tag(self) -> str:
        return f"v{self.name}"

    def abi_code(self, abi: str) -> int:
        return self.code + ABIS.index(abi) + 1

    @property
    def abi_codes(self) -> list[int]:
        return [self.abi_code(abi) for abi in ABIS]


def parse_version(build_file_text: str) -> Version:
    names, codes = VERSION_NAME.findall(build_file_text), VERSION_CODE.findall(build_file_text)
    if len(names) != 1 or len(codes) != 1:
        raise ValueError("the app build file must hold one versionName and one versionCode line")
    return Version(names[0], int(codes[0]))


def current_version() -> Version:
    return parse_version(BUILD_FILE.read_text(encoding="utf-8"))


def with_version(build_file_text: str, version: Version) -> str:
    parse_version(build_file_text)
    text = VERSION_NAME.sub(lambda match: match.group(0).replace(match.group(1), version.name), build_file_text)
    return VERSION_CODE.sub(lambda match: match.group(0).replace(match.group(1), str(version.code)), text)


def version_parts(name: str) -> tuple[int, ...]:
    if not re.fullmatch(r"\d+\.\d+\.\d+", name):
        raise ValueError(f"the version {name!r} is not MAJOR.MINOR.PATCH")
    return tuple(int(part) for part in name.split("."))


def git(repository: Path, *arguments: str) -> str:
    result = subprocess.run(["git", "-C", str(repository), *arguments], capture_output=True, text=True)
    if result.returncode != 0:
        raise ValueError(f"git {' '.join(arguments)} failed: {result.stderr.strip()}")
    return result.stdout


def tagged_version(tag: str, repository: Path = REPOSITORY_ROOT) -> Version:
    try:
        return parse_version(git(repository, "show", f"{tag}:{BUILD_FILE_IN_GIT}"))
    except ValueError as error:
        raise ValueError(f"cannot read the version of {tag}: {error}") from error


def released_versions(repository: Path = REPOSITORY_ROOT, besides: str | None = None) -> dict[str, Version]:
    return {tag: tagged_version(tag, repository)
            for tag in git(repository, "tag", "--list", "v*").split() if tag != besides}


def build_tools_directory() -> Path:
    sdk = os.environ.get("ANDROID_SDK_ROOT") or os.environ.get("ANDROID_HOME")
    if not sdk:
        raise FileNotFoundError("set ANDROID_SDK_ROOT to the Android SDK")
    return Path(sdk) / "build-tools" / BUILD_TOOLS_VERSION


def universal_apk(outputs: Path = OUTPUTS) -> Path:
    return outputs / "apk/release/app-release-unsigned.apk"


def abi_apk(abi: str, outputs: Path = OUTPUTS) -> Path:
    return outputs / f"apk/release-abi/app-{abi}-release-unsigned.apk"


def bundle(outputs: Path = OUTPUTS) -> Path:
    return outputs / "bundle/release/app-release.aab"


def unsigned_assets(version_name: str, outputs: Path = OUTPUTS) -> dict[str, Path]:
    prefix = f"MJ-Gallery-v{version_name}"
    assets = {f"{prefix}-universal-unsigned.apk": universal_apk(outputs)}
    assets.update({f"{prefix}-{abi}-unsigned.apk": abi_apk(abi, outputs) for abi in ABIS})
    assets[f"{prefix}-unsigned.aab"] = bundle(outputs)
    return assets


def signed_apk_name(version_name: str, variant: str) -> str:
    return f"MJ-Gallery-v{version_name}-{variant}.apk"


def signed_bundle_name(version_name: str) -> str:
    return f"MJ-Gallery-v{version_name}.aab"


def signed_sums_name(version_name: str) -> str:
    return f"MJ-Gallery-v{version_name}-SHA256SUMS.txt"
