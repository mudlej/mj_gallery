from __future__ import annotations

import hashlib
import json
import subprocess
import tempfile
from datetime import datetime, timezone
from pathlib import Path

import store_listing
from release_build import (BUILD_FILE_IN_GIT, DEFAULT_LOCALE, GITHUB_REPOSITORY, METADATA, REPOSITORY_ROOT,
                           RELEASE_STEP, SIGNED, Version, git, parse_version, released_versions, signed_bundle_name,
                           tagged_version, version_parts, with_version)

METADATA_IN_GIT = METADATA.relative_to(REPOSITORY_ROOT).as_posix()


def bump(name: str, repository: Path = REPOSITORY_ROOT) -> tuple[Version, list[Path]]:
    if git(repository, "status", "--porcelain"):
        raise ValueError("the working tree has changes, commit or stash them before a version bump")
    build_file = repository / BUILD_FILE_IN_GIT
    text = build_file.read_text(encoding="utf-8")
    current = parse_version(text)
    if version_parts(name) <= version_parts(current.name):
        raise ValueError(f"{name} is not newer than the current version {current.name}")
    version = Version(name, current.code + RELEASE_STEP)
    build_file.write_text(with_version(text, version), encoding="utf-8")
    notes = repository / METADATA_IN_GIT / DEFAULT_LOCALE / "changelogs" / f"{version.code}.txt"
    notes.parent.mkdir(parents=True, exist_ok=True)
    notes.touch()
    return version, [build_file, notes]


def tagged_notes(tag: str, version: Version, repository: Path = REPOSITORY_ROOT) -> dict[str, str]:
    notes = {}
    for locale in git(repository, "ls-tree", "--name-only", f"{tag}:{METADATA_IN_GIT}").split():
        try:
            text = git(repository, "show", f"{tag}:{METADATA_IN_GIT}/{locale}/changelogs/{version.code}.txt")
        except ValueError:
            continue
        if text.strip():
            notes[locale] = text.strip()
    return notes


def tagged_metadata(tag: str, target: Path, repository: Path = REPOSITORY_ROOT) -> Path:
    listed = git(repository, "ls-tree", "-r", "-z", "--name-only", tag, METADATA_IN_GIT)
    for relative in filter(None, listed.split("\0")):
        result = subprocess.run(["git", "-C", str(repository), "show", f"{tag}:{relative}"], capture_output=True)
        if result.returncode != 0:
            raise ValueError(f"git show {tag}:{relative} failed: {result.stderr.decode().strip()}")
        (target / relative).parent.mkdir(parents=True, exist_ok=True)
        (target / relative).write_bytes(result.stdout)
    return target / METADATA_IN_GIT


def previous_version(tag: str, repository: Path = REPOSITORY_ROOT) -> Version | None:
    version = tagged_version(tag, repository)
    older = [other for other in released_versions(repository, besides=tag).values() if other.code < version.code]
    return max(older, key=lambda other: other.code, default=None)


def latest_tag(repository: Path = REPOSITORY_ROOT) -> str:
    versions = released_versions(repository)
    if not versions:
        raise ValueError("there is no v* release tag")
    return max(versions, key=lambda tag: versions[tag].code)


def github_release_problems(tag: str) -> list[str]:
    result = subprocess.run(["gh", "release", "view", tag, "-R", GITHUB_REPOSITORY, "--json", "isDraft"],
                            capture_output=True, text=True)
    if result.returncode != 0:
        return [f"gh cannot read the GitHub release {tag}: {result.stderr.strip()}"]
    if json.loads(result.stdout)["isDraft"]:
        return [f"the GitHub release {tag} is still a draft, run just publish-release first"]
    return []


def sha256(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def rollout_record(version: Version) -> Path:
    return SIGNED / f"MJ-Gallery-v{version.name}-rollout.json"


def record_rollout_start(version: Version, fraction: float, now: datetime | None = None) -> Path:
    path = rollout_record(version)
    path.parent.mkdir(parents=True, exist_ok=True)
    started = (now or datetime.now(timezone.utc)).isoformat()
    with tempfile.NamedTemporaryFile("w", encoding="utf-8", dir=path.parent, prefix=f".{path.name}.",
                                     delete=False) as partial:
        partial.write(json.dumps({"started_at": started, "fraction": fraction}, indent=2) + "\n")
    Path(partial.name).replace(path)
    return path


def rollout_start(version: Version) -> datetime:
    path = rollout_record(version)
    if not path.is_file():
        raise ValueError(f"no record of when the {version.name} Play rollout started at {path}, it is written "
                         f"when release.py play-publish starts the production rollout")
    return datetime.fromisoformat(json.loads(path.read_text(encoding="utf-8"))["started_at"])


LIVE_STATUSES = ("inProgress", "completed", "halted")


def uploaded_bundle(edit, version: Version, bundle: Path) -> bool:
    uploaded = next((item for item in edit.bundles() if int(item.get("versionCode", -1)) == version.code), None)
    if uploaded is None:
        return False
    if uploaded.get("sha256") != sha256(bundle):
        raise ValueError(f"Play already holds another bundle with version code {version.code}, which can never be "
                         f"reused: bump the version")
    return True


def existing_release(edit, version: Version, bundle: Path, track: str, release: dict) -> tuple[list[str], bool]:
    name = release.get("name")
    if not uploaded_bundle(edit, version, bundle):
        raise ValueError(f"Play {track} has {name} but holds no bundle with version code {version.code}")
    if release.get("versionCodes") != [str(version.code)]:
        raise ValueError(f"Play {track} has {name} with version codes {release.get('versionCodes')}, not only "
                         f"{version.code}, sort it out in Play Console")
    if release.get("status") == "draft":
        return [f"Play {track} has {name} as a draft, roll it out in Play Console, then run this again"], False
    if release.get("status") not in LIVE_STATUSES:
        raise ValueError(f"Play {track} has {name} as a {release.get('status')} release, which serves no one, "
                         f"remove it in Play Console first")
    return [f"Play {track} already has {name} as {release.get('status')}, left as it is"], True


def release_to_track(edit, version: Version, bundle: Path, metadata: Path, notes: dict[str, str], track: str,
                     share: float | None, draft: bool) -> tuple[list[str], bool]:
    import play_api
    name = play_api.release_name(version.name, version.code)
    current = edit.track(track)
    existing = play_api.version_release(current, name, version.code)
    if existing is not None:
        return existing_release(edit, version, bundle, track, existing)
    if uploaded_bundle(edit, version, bundle):
        done = [f"Play already holds {bundle.name}, using it"]
    else:
        code = int(edit.upload_bundle(bundle)["versionCode"])
        if code != version.code:
            raise ValueError(f"Play read version code {code} from {bundle.name}, not {version.code}")
        done = [f"uploaded {bundle.name}, version code {code}"]
    done += store_listing.update_listings(edit, metadata)
    release = play_api.release_body(name, [version.code], notes, share, draft)
    edit.set_track(track, play_api.track_releases(current, release))
    edit.commit()
    state = "as a draft" if draft else f"to {share:.0%}" if share and share < 1 else "to everyone"
    return done + [f"Play {track} now has {name} {state}, with notes in {', '.join(sorted(notes))}"], not draft


def publish(tag: str, track: str, fraction: float, draft: bool, key_path: Path) -> list[str]:
    import play_api
    version = tagged_version(tag)
    bundle = SIGNED / signed_bundle_name(version.name)
    notes = tagged_notes(tag, version)
    problems = [] if bundle.is_file() else [f"no signed bundle at {bundle}, run just publish-release {tag} first"]
    if DEFAULT_LOCALE not in notes:
        problems.append(f"{tag} has no {DEFAULT_LOCALE} store notes for version code {version.code}")
    with tempfile.TemporaryDirectory() as directory:
        metadata = tagged_metadata(tag, Path(directory))
        problems += store_listing.listing_problems(metadata)
        missing = sorted(set(notes) - {listing.language for listing in store_listing.store_listings(metadata)})
        problems += [f"{tag} has store notes in {language} but no {language} store listing" for language in missing]
        problems += github_release_problems(tag)
        if problems:
            raise ValueError("not publishing to Play:\n  " + "\n  ".join(problems))
        share = fraction if track == "production" else None
        session = play_api.session(key_path)
        session.headers()
        with play_api.Edit(session) as edit:
            done, live = release_to_track(edit, version, bundle, metadata, notes, track, share, draft)
    if track == "production" and live and not rollout_record(version).is_file():
        record_rollout_start(version, share or 1.0)
        done.append(f"the 3 day wait before a full rollout starts now, recorded in {rollout_record(version).name}")
    return done
