from __future__ import annotations

import json
import re
import subprocess
from dataclasses import dataclass
from pathlib import Path

import requests

from release_build import GITHUB_REPOSITORY, PACKAGE_NAME, Version

FDROID_API = f"https://f-droid.org/api/v1/packages/{PACKAGE_NAME}"
IZZY_API = f"https://apt.izzysoft.de/fdroid/api/v1/packages/{PACKAGE_NAME}"
TIMEOUT_SECONDS = 30
RELEASE_VERSION = re.compile(r"v(\d+\.\d+\.\d+)")


@dataclass(frozen=True)
class Channel:
    name: str
    version: str | None
    detail: str
    checked: bool = True


def repository_channel(name: str, url: str) -> Channel:
    response = requests.get(url, timeout=TIMEOUT_SECONDS)
    if response.status_code == 404:
        return Channel(name, None, "not listed")
    response.raise_for_status()
    body = response.json()
    packages = body.get("packages", [])
    suggested = str(body.get("suggestedVersionCode"))
    current = next((package for package in packages if str(package["versionCode"]) == suggested), None)
    codes = ", ".join(str(package["versionCode"]) for package in packages)
    return Channel(name, current["versionName"] if current else None, f"version codes {codes}")


def github_channel() -> Channel:
    result = subprocess.run(["gh", "api", f"repos/{GITHUB_REPOSITORY}/releases/latest"], capture_output=True,
                            text=True)
    if result.returncode != 0:
        raise ValueError(f"gh could not read the latest GitHub release: {result.stderr.strip()}")
    release = json.loads(result.stdout)
    tag = release.get("tag_name", "")
    return Channel("GitHub release", tag.removeprefix("v"), f"{len(release.get('assets', []))} files")


def track_version(track: dict, version: Version) -> str | None:
    releases = [release for release in track.get("releases", [])
                if release.get("versionCodes") and release.get("status") != "draft"]
    if any(str(version.code) in release["versionCodes"] for release in releases):
        return version.name
    if not releases:
        return None
    newest = max(releases, key=lambda release: max(int(code) for code in release["versionCodes"]))
    match = RELEASE_VERSION.search(newest.get("name", ""))
    return match.group(1) if match else None


def play_channels(key_path: Path, version: Version) -> list[Channel]:
    import play_api
    session = play_api.session(key_path)
    session.headers()
    with play_api.Edit(session) as edit:
        tracks = {track["track"]: track for track in edit.tracks()}
    production = tracks.pop("production", {"track": "production", "releases": []})
    channels = [Channel("Play production", track_version(production, version),
                        "; ".join(play_api.describe_track(production)))]
    for name, track in sorted(tracks.items()):
        if track.get("releases"):
            channels.append(Channel(f"Play {name}", track_version(track, version),
                                    "; ".join(play_api.describe_track(track)), checked=False))
    return channels


def all_current(channels: list[Channel], version: str) -> bool:
    return all(channel.version == version for channel in channels if channel.checked)


def reachable(name: str, read) -> Channel:
    try:
        return read()
    except (requests.RequestException, ValueError) as error:
        return Channel(name, None, f"could not be read: {error}")


def status(version: Version, key_path: Path | None) -> list[Channel]:
    channels = [reachable("GitHub release", github_channel),
                reachable("F-Droid", lambda: repository_channel("F-Droid", FDROID_API)),
                reachable("IzzyOnDroid", lambda: repository_channel("IzzyOnDroid", IZZY_API))]
    if key_path is None:
        return channels + [Channel("Play", None, "not checked, run with --play in your terminal", checked=False)]
    return channels + play_channels(key_path, version)
