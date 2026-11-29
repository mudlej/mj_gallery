#!/usr/bin/env python3
from __future__ import annotations

import argparse
import hashlib
import importlib.util
import json
import subprocess
import sys
import tempfile
from pathlib import Path

APPLICATION_ROOT = Path(__file__).resolve().parent.parent
REPOSITORY_ROOT = APPLICATION_ROOT.parent
APK_OUTPUTS = APPLICATION_ROOT / "src/app/build/outputs/apk"
ABIS = ("arm64-v8a", "armeabi-v7a", "x86", "x86_64")


class PublishError(RuntimeError):
    pass


def parser() -> argparse.ArgumentParser:
    result = argparse.ArgumentParser(
        prog="publish-release.py",
        description="Publish the draft GitHub release that the Release workflow made for a tag. The unsigned APKs "
                    "from `just build release all` at that tag must be byte-identical to the ones CI attached to the "
                    "draft. They are then signed here with the release keystore, uploaded in place of the unsigned "
                    "ones, and the draft is published after a last question.",
        epilog="Exit status: 0 published, 1 a check or step failed, 2 usage.",
    )
    result.add_argument("tag", help="release tag, for example v1.0.0")
    result.add_argument("--keystore", required=True, type=Path, metavar="PATH", help="release keystore")
    result.add_argument("--alias", metavar="NAME", help="key alias, needed only when the keystore holds several keys")
    result.add_argument("--expect-cert", metavar="SHA256", help="expected signing certificate SHA-256")
    return result


def run(command: list[str]) -> str:
    result = subprocess.run(command, cwd=REPOSITORY_ROOT, text=True, capture_output=True)
    if result.returncode != 0:
        raise PublishError(f"{' '.join(command[:3])} failed: {(result.stderr or result.stdout).strip()}")
    return result.stdout


def sha256(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def draft(tag: str) -> list[str]:
    release = json.loads(run(["gh", "release", "view", tag, "--json", "isDraft,assets"]))
    if not release["isDraft"]:
        raise PublishError(f"the {tag} release is already published")
    return [asset["name"] for asset in release["assets"]]


def check_source(tag: str) -> None:
    commit = run(["git", "rev-parse", f"{tag}^{{commit}}"]).strip()
    if run(["git", "rev-parse", "HEAD"]).strip() != commit:
        raise PublishError(f"check out {tag} and run just build release all there first")
    if run(["git", "status", "--porcelain"]).strip():
        raise PublishError("the working tree has changes; build the release from a clean checkout of the tag")


def local_apks(version: str) -> dict[str, Path]:
    apks = {f"MJ-Gallery-v{version}-universal-unsigned.apk": APK_OUTPUTS / "release/app-release-unsigned.apk"}
    for abi in ABIS:
        apks[f"MJ-Gallery-v{version}-{abi}-unsigned.apk"] = APK_OUTPUTS / f"release-abi/app-{abi}-release-unsigned.apk"
    missing = [path for path in apks.values() if not path.is_file()]
    if missing:
        raise PublishError(f"no {missing[0].relative_to(REPOSITORY_ROOT)}, run just build release all")
    return apks


def compare(tag: str, apks: dict[str, Path], assets: list[str]) -> None:
    absent = sorted(set(apks) - set(assets))
    if absent:
        raise PublishError(f"the draft has no {absent[0]}")
    with tempfile.TemporaryDirectory() as directory:
        run(["gh", "release", "download", tag, "--dir", directory, "--pattern", "*-unsigned.apk"])
        for name, local in apks.items():
            ours, theirs = sha256(local), sha256(Path(directory) / name)
            if ours != theirs:
                raise PublishError(f"{name} differs: this build {ours}, CI {theirs}; compare them with diffoscope")
            print(f"Identical to CI: {name}\n  SHA-256: {ours}")


def sign(options: argparse.Namespace) -> None:
    spec = importlib.util.spec_from_file_location("sign_release", APPLICATION_ROOT / "scripts/sign-release.py")
    signer = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(signer)
    argv = ["--keystore", str(options.keystore)]
    if options.alias:
        argv += ["--alias", options.alias]
    if options.expect_cert:
        argv += ["--expect-cert", options.expect_cert]
    if signer.main(argv) != 0:
        raise PublishError("signing failed")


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
    run(["gh", "release", "edit", tag, "--draft=false", "--latest"])
    print(run(["gh", "release", "view", tag, "--json", "url", "--jq", ".url"]).strip())


def main(argv: list[str] | None = None) -> int:
    options = parser().parse_args(argv)
    options.keystore = options.keystore.expanduser().resolve()
    if not options.keystore.is_file():
        parser().error(f"the keystore {options.keystore} does not exist")
    if not options.tag.startswith("v"):
        parser().error("the tag starts with v, for example v1.0.0")
    version = options.tag[1:]
    try:
        assets = draft(options.tag)
        check_source(options.tag)
        compare(options.tag, local_apks(version), assets)
        sign(options)
        publish(options.tag, version, assets)
    except (PublishError, OSError) as error:
        print(f"publish-release: {error}", file=sys.stderr)
        return 1
    except (EOFError, KeyboardInterrupt):
        print(file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
