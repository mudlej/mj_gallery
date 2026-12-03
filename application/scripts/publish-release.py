#!/usr/bin/env python3
from __future__ import annotations

import argparse
import hashlib
import json
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

APPLICATION_ROOT = Path(__file__).resolve().parent.parent
REPOSITORY_ROOT = APPLICATION_ROOT.parent
ABIS = ("arm64-v8a", "armeabi-v7a", "x86", "x86_64")


class PublishError(RuntimeError):
    pass


def parser() -> argparse.ArgumentParser:
    result = argparse.ArgumentParser(
        prog="publish-release.py",
        description="Publish the draft GitHub release that the Release workflow made for a tag. The tag is checked "
                    "out in a temporary worktree and built there with `just build release all`; its unsigned APKs "
                    "and Play bundle must be byte-identical to the ones CI attached to the draft. They are then "
                    "signed here with the release keystore, the APKs are uploaded in place of the unsigned files, "
                    "and the draft is published after a last question. The signed APKs and bundle stay in signed/.",
        epilog="Exit status: 0 published, 1 a check or step failed, 2 usage.",
    )
    result.add_argument("tag", help="release tag, for example v1.0.0")
    result.add_argument("--keystore", required=True, type=Path, metavar="PATH", help="release keystore")
    result.add_argument("--alias", metavar="NAME", help="key alias, needed only when the keystore holds several keys")
    result.add_argument("--expect-cert", metavar="SHA256", help="expected signing certificate SHA-256")
    return result


def run(command: list[str]) -> str:
    try:
        result = subprocess.run(command, cwd=REPOSITORY_ROOT, text=True, capture_output=True)
    except FileNotFoundError:
        raise PublishError(f"{command[0]} is not installed")
    if result.returncode != 0:
        raise PublishError(f"{' '.join(command[:3])} failed: {(result.stderr or result.stdout).strip()}")
    return result.stdout


def run_visible(command: list[str], cwd: Path) -> None:
    if subprocess.run(command, cwd=cwd).returncode != 0:
        raise PublishError(f"{' '.join(command)} failed")


def sha256(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def draft(tag: str) -> list[str]:
    release = json.loads(run(["gh", "release", "view", tag, "--json", "isDraft,assets"]))
    if not release["isDraft"]:
        raise PublishError(f"the {tag} release is already published")
    return [asset["name"] for asset in release["assets"]]


def build(tag: str, workspace: Path) -> Path:
    try:
        commit = run(["git", "rev-parse", "--verify", f"{tag}^{{commit}}"]).strip()
    except PublishError:
        raise PublishError(f"no local tag {tag}; run git fetch origin tag {tag}")
    worktree = workspace / "mj_gallery"
    run(["git", "worktree", "add", "--detach", str(worktree), commit])
    inputs = workspace / "source-inputs"
    inputs.mkdir()
    for archive in (REPOSITORY_ROOT / "source-inputs").glob("*.tar.gz"):
        shutil.copy2(archive, inputs / archive.name)
    print(f"Building {tag} ({commit[:8]}) in {worktree}")
    run_visible(["just", "--justfile", str(worktree / "justfile"), "libwebp-prepare"], worktree)
    run_visible(["just", "--justfile", str(worktree / "justfile"), "build", "release", "all"], worktree)
    return worktree


def built_apks(worktree: Path, version: str) -> dict[str, Path]:
    outputs = worktree / "application/src/app/build/outputs/apk"
    apks = {f"MJ-Gallery-v{version}-universal-unsigned.apk": outputs / "release/app-release-unsigned.apk"}
    for abi in ABIS:
        apks[f"MJ-Gallery-v{version}-{abi}-unsigned.apk"] = outputs / f"release-abi/app-{abi}-release-unsigned.apk"
    apks[f"MJ-Gallery-v{version}-unsigned.aab"] = outputs.parent / "bundle/release/app-release.aab"
    missing = [path for path in apks.values() if not path.is_file()]
    if missing:
        raise PublishError(f"the tag's build made no {missing[0]}")
    return apks


def compare(tag: str, apks: dict[str, Path], assets: list[str]) -> None:
    absent = sorted(set(apks) - set(assets))
    if absent:
        raise PublishError(f"the draft has no {absent[0]}")
    with tempfile.TemporaryDirectory() as directory:
        run(["gh", "release", "download", tag, "--dir", directory, "--pattern", "*-unsigned.*"])
        for name, local in apks.items():
            ours, theirs = sha256(local), sha256(Path(directory) / name)
            if ours != theirs:
                raise PublishError(f"{name} differs: this build {ours}, CI {theirs}; compare them with diffoscope")
            print(f"Identical to CI: {name}\n  SHA-256: {ours}")


def sign(options: argparse.Namespace, worktree: Path) -> None:
    command = [sys.executable, str(worktree / "application/scripts/sign-release.py"), "--keystore",
               str(options.keystore), "--out", str(REPOSITORY_ROOT / "signed")]
    if options.alias:
        command += ["--alias", options.alias]
    if options.expect_cert:
        command += ["--expect-cert", options.expect_cert]
    run_visible(command, worktree)


def publish(tag: str, version: str, assets: list[str]) -> None:
    signed_directory = REPOSITORY_ROOT / "signed"
    signed = [signed_directory / f"MJ-Gallery-v{version}-{variant}.apk" for variant in ("universal", *ABIS)]
    sums = signed_directory / f"MJ-Gallery-v{version}-SHA256SUMS.txt"
    if input(f"Publish MJ Gallery {version} on GitHub? [y/N] ").strip().lower() != "y":
        raise PublishError("not published; the draft and the signed APKs are kept")
    run(["gh", "release", "upload", tag, *map(str, signed), str(sums)])
    for name in assets:
        if "unsigned" in name:
            run(["gh", "release", "delete-asset", tag, name, "--yes"])
    run(["gh", "release", "edit", tag, "--draft=false"])
    print(run(["gh", "release", "view", tag, "--json", "url", "--jq", ".url"]).strip())
    print(f"The Play bundle is {signed_directory / f'MJ-Gallery-v{version}.aab'}")


def main(argv: list[str] | None = None) -> int:
    options = parser().parse_args(argv)
    options.keystore = options.keystore.expanduser().resolve()
    if not options.keystore.is_file():
        parser().error(f"the keystore {options.keystore} does not exist")
    if not options.tag.startswith("v"):
        parser().error("the tag starts with v, for example v1.0.0")
    version = options.tag[1:]
    workspace = Path(tempfile.mkdtemp(prefix="mj-gallery-publish-"))
    worktree = None
    try:
        assets = draft(options.tag)
        worktree = build(options.tag, workspace)
        compare(options.tag, built_apks(worktree, version), assets)
        sign(options, worktree)
        publish(options.tag, version, assets)
    except (PublishError, OSError) as error:
        print(f"publish-release: {error}", file=sys.stderr)
        return 1
    except (EOFError, KeyboardInterrupt):
        print(file=sys.stderr)
        return 1
    finally:
        if worktree is not None:
            subprocess.run(["git", "worktree", "remove", "--force", str(worktree)], cwd=REPOSITORY_ROOT,
                           capture_output=True)
        shutil.rmtree(workspace, ignore_errors=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
