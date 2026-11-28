#!/usr/bin/env python3
from __future__ import annotations

import argparse
import getpass
import hashlib
import os
import re
import subprocess
import sys
import zipfile
from pathlib import Path

APPLICATION_ROOT = Path(__file__).resolve().parent.parent
REPOSITORY_ROOT = APPLICATION_ROOT.parent
APK_OUTPUTS = APPLICATION_ROOT / "src/app/build/outputs/apk"
UNIVERSAL_APK = APK_OUTPUTS / "release/app-release-unsigned.apk"
ABI_DIRECTORY = APK_OUTPUTS / "release-abi"
ABI_OFFSETS = {"armeabi-v7a": 1, "arm64-v8a": 2, "x86": 3, "x86_64": 4}
DEFAULT_OUT_DIRECTORY = REPOSITORY_ROOT / "signed"
BUILD_TOOLS_VERSION = "36.0.0"
PACKAGE_NAME = "com.mudlej.mjgallery"


class SigningError(RuntimeError):
    pass


def parser() -> argparse.ArgumentParser:
    result = argparse.ArgumentParser(
        prog="sign-release.py",
        description="Sign the unsigned universal release APK from `just build release`, and the four ABI APKs when "
                    "`just build release all` made them, with the release keystore. Every signed APK is verified "
                    "for its certificate, version and 16 KiB alignment, and the ABI APKs must carry the universal "
                    "APK's exact code and resources. Writes MJ-Gallery-v<version>-<variant>.apk and one SHA-256 "
                    "list. The keystore password is asked for once and never stored. Signed APKs of an existing "
                    "version are never replaced.",
        epilog="Exit status: 0 signed and verified, 1 signing or verification problem, 2 usage.",
    )
    result.add_argument("--keystore", required=True, type=Path, metavar="PATH", help="release keystore")
    result.add_argument("--alias", metavar="NAME", help="key alias, needed only when the keystore holds several keys")
    result.add_argument("--expect-cert", metavar="SHA256",
                        help="expected signing certificate SHA-256; signing fails when the key does not match")
    result.add_argument("--out", type=Path, default=DEFAULT_OUT_DIRECTORY, metavar="DIR",
                        help="output directory, default signed/ in the repository")
    return result


def build_tools() -> Path:
    sdk = os.environ.get("ANDROID_SDK_ROOT") or os.environ.get("ANDROID_HOME")
    if not sdk:
        raise SigningError("set ANDROID_SDK_ROOT to the Android SDK")
    tools = Path(sdk) / "build-tools" / BUILD_TOOLS_VERSION
    for tool in ("apksigner", "zipalign", "aapt2"):
        if not (tools / tool).is_file():
            raise SigningError(f"no {tool} in {tools}")
    return tools


def run(command: list[str], stdin: str | None = None) -> str:
    result = subprocess.run(command, input=stdin, text=True, capture_output=True)
    if result.returncode != 0:
        lines = [line for line in (result.stderr or result.stdout).strip().splitlines() if not line.startswith("\t")]
        raise SigningError(f"{Path(command[0]).name} failed: {' '.join(lines[:3])}")
    return result.stdout


def badging(tools: Path, apk: Path) -> tuple[str, int]:
    output = run([str(tools / "aapt2"), "dump", "badging", str(apk)])
    match = re.search(r"package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'", output)
    if not match or match.group(1) != PACKAGE_NAME:
        raise SigningError(f"{apk.name} is not a {PACKAGE_NAME} APK")
    if "application-debuggable" in output:
        raise SigningError(f"{apk.name} is debuggable")
    return match.group(3), int(match.group(2))


def certificate(tools: Path, apk: Path) -> str:
    output = run([str(tools / "apksigner"), "verify", "--print-certs", str(apk)])
    digests = re.findall(r"Signer #\d+ certificate SHA-256 digest: ([0-9a-f]{64})", output)
    if len(digests) != 1:
        raise SigningError(f"expected one signer, found {len(digests)}")
    return digests[0]


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


def contents(apk: Path) -> tuple[dict[str, str], set[str]]:
    shared, abis = {}, set()
    with zipfile.ZipFile(apk) as archive:
        for entry in archive.infolist():
            if entry.filename.startswith("lib/"):
                abis.add(entry.filename.split("/")[1])
            elif not entry.filename.startswith("META-INF/") and entry.filename != "AndroidManifest.xml":
                shared[entry.filename] = hashlib.sha256(archive.read(entry)).hexdigest()
    return shared, abis


def inputs(tools: Path) -> tuple[str, list[tuple[str, Path, int]]]:
    if not UNIVERSAL_APK.is_file():
        raise SigningError(f"no {UNIVERSAL_APK.relative_to(REPOSITORY_ROOT)}, run just build release first")
    version_name, version_code = badging(tools, UNIVERSAL_APK)
    universal_shared, universal_abis = contents(UNIVERSAL_APK)
    if universal_abis != set(ABI_OFFSETS):
        raise SigningError(f"the universal APK holds {sorted(universal_abis)}, not all four ABIs")
    found = {abi: ABI_DIRECTORY / f"app-{abi}-release-unsigned.apk" for abi in ABI_OFFSETS}
    present = {abi: path for abi, path in found.items() if path.is_file()}
    if present and len(present) != len(found):
        raise SigningError(f"only {sorted(present)} of the ABI APKs exist, run just build release all")
    chosen = [("universal", UNIVERSAL_APK, version_code)]
    for abi, path in present.items():
        expected = (version_name, version_code + ABI_OFFSETS[abi])
        if badging(tools, path) != expected:
            raise SigningError(f"{path.name} is not version {expected[0]} ({expected[1]}), run just build release all")
        shared, abis = contents(path)
        if abis != {abi} or shared != universal_shared:
            raise SigningError(f"{path.name} does not match the universal APK, run just build release all")
        chosen.append((abi, path, expected[1]))
    return version_name, chosen


def sign(tools: Path, keystore: Path, alias: str | None, password: str, expected: str | None,
         out: Path) -> tuple[list[tuple[Path, str]], str]:
    version_name, chosen = inputs(tools)
    finals = {variant: out / f"MJ-Gallery-v{version_name}-{variant}.apk" for variant, _, _ in chosen}
    sums = out / f"MJ-Gallery-v{version_name}-SHA256SUMS.txt"
    existing = [path for path in [*finals.values(), sums] if path.exists()]
    if existing:
        raise SigningError(f"{existing[0]} already exists; a published version is never re-signed, so delete it "
                           "yourself only if it was never published")
    out.mkdir(parents=True, exist_ok=True)
    temporaries = {variant: out / f".{finals[variant].stem}.unverified.apk" for variant in finals}
    digest = ""
    try:
        for variant, source, version_code in chosen:
            run([str(tools / "zipalign"), "-c", "-P", "16", "4", str(source)])
            command = [str(tools / "apksigner"), "sign", "--ks", str(keystore), "--ks-pass", "stdin",
                       "--v4-signing-enabled", "false", "--out", str(temporaries[variant])]
            if alias:
                command += ["--ks-key-alias", alias]
            run(command + [str(source)], stdin=password + "\n")
            signer = certificate(tools, temporaries[variant])
            if expected and signer != expected.lower():
                raise SigningError(f"the key's certificate is {signer}, not the expected {expected.lower()}")
            if digest and signer != digest:
                raise SigningError("the signed APKs carry different certificates")
            digest = signer
            run([str(tools / "zipalign"), "-c", "-P", "16", "4", str(temporaries[variant])])
            if badging(tools, temporaries[variant]) != (version_name, version_code):
                raise SigningError(f"the signed {variant} APK's version differs from the unsigned one")
        for variant, temporary in temporaries.items():
            temporary.replace(finals[variant])
    finally:
        for temporary in temporaries.values():
            temporary.unlink(missing_ok=True)
    signed = [(path, sha256(path)) for path in finals.values()]
    sums.write_text("".join(f"{checksum}  {path.name}\n" for path, checksum in signed), encoding="utf-8")
    return signed, digest


def main(argv: list[str] | None = None) -> int:
    options = parser().parse_args(argv)
    keystore = options.keystore.expanduser().resolve()
    if not keystore.is_file():
        parser().error(f"the keystore {keystore} does not exist")
    try:
        tools = build_tools()
        inputs(tools)
        password = getpass.getpass(f"Password for {keystore}: ")
    except SigningError as error:
        print(f"sign-release: {error}", file=sys.stderr)
        return 1
    except (EOFError, KeyboardInterrupt):
        print(file=sys.stderr)
        return 1
    try:
        signed, digest = sign(tools, keystore, options.alias, password, options.expect_cert,
                              options.out.expanduser().resolve())
    except (SigningError, OSError) as error:
        print(f"sign-release: {error}", file=sys.stderr)
        return 1
    for path, checksum in signed:
        print(f"Signed and verified: {path}\n  SHA-256: {checksum}")
    print(f"Certificate SHA-256: {digest}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
