#!/usr/bin/env python3
from __future__ import annotations

import argparse
import getpass
import hashlib
import os
import re
import shutil
import struct
import subprocess
import sys
import zipfile
from dataclasses import dataclass
from pathlib import Path

import zip_entries
from release_build import (ABIS, REPOSITORY_ROOT, Version, abi_apk, bundle, signed_apk_name, signed_bundle_name,
                           signed_sums_name, universal_apk)

PASSWORD_VARIABLE = "MJ_GALLERY_KEYSTORE_PASSWORD"
DEFAULT_OUT_DIRECTORY = REPOSITORY_ROOT / "signed"
BUILD_TOOLS_VERSION = "36.0.0"
PACKAGE_NAME = "com.mudlej.mjgallery"
SIGNING_BLOCK_MAGIC = b"APK Sig Block 42"
DEX = re.compile(r"classes\d*\.dex")


class SigningError(RuntimeError):
    pass


@dataclass(frozen=True)
class Apk:
    variant: str
    path: Path
    code: int


@dataclass(frozen=True)
class Unsigned:
    version: str
    apks: tuple[Apk, ...]
    bundle: Path | None


def parser() -> argparse.ArgumentParser:
    result = argparse.ArgumentParser(
        prog="sign-release.py",
        description="Sign the unsigned universal release APK from `just build release`, and the four ABI APKs and "
                    "the Play bundle when `just build release all` made them, with the release keystore. Every "
                    "signed APK is verified for its certificate, version and 16 KiB alignment, and must be the "
                    "unsigned APK plus its signature only, so F-Droid can copy the signature onto its own build. "
                    "The ABI APKs and the bundle must carry the universal APK's exact code. Writes "
                    "MJ-Gallery-v<version>-<variant>.apk, one SHA-256 list of the APKs, and MJ-Gallery-v<version>.aab "
                    "for Play. The keystore password is asked for once and never stored. Signed files of an "
                    "existing version are never replaced.",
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


def jdk_tool(name: str) -> str:
    home = os.environ.get("JAVA_HOME")
    found = Path(home) / "bin" / name if home else None
    if found is not None and found.is_file():
        return str(found)
    path = shutil.which(name)
    if path is None:
        raise SigningError(f"no {name}; install a full JDK or set JAVA_HOME")
    return path


def run(command: list[str], stdin: str = "", environment: dict | None = None) -> str:
    result = subprocess.run(command, input=stdin, text=True, capture_output=True, env=environment)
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


def is_padded_signing_block(gap: bytes) -> bool:
    if len(gap) < 32 or not gap.endswith(SIGNING_BLOCK_MAGIC):
        return False
    size, = struct.unpack("<Q", gap[-24:-16])
    start = len(gap) - size - 8
    return 0 <= start and struct.unpack("<Q", gap[start:start + 8]) == (size,) and not any(gap[:start])


def only_signature_added(unsigned_data: bytes, signed_data: bytes) -> bool:
    unsigned, signed = zip_entries.read(unsigned_data), zip_entries.read(signed_data)
    count = len(unsigned.entries)
    return (unsigned.entries_end == unsigned.directory_start
            and signed.entries[:count] == unsigned.entries
            and all(entry.name.startswith("META-INF/") for entry in signed.entries[count:])
            and is_padded_signing_block(signed_data[signed.entries_end:signed.directory_start]))


def dex_digests(archive: zipfile.ZipFile, prefix: str = "") -> dict[str, str]:
    return {name.removeprefix(prefix): hashlib.sha256(archive.read(name)).hexdigest()
            for name in archive.namelist() if DEX.fullmatch(name.removeprefix(prefix)) and name.startswith(prefix)}


def check_bundle(universal: Path, candidate: Path) -> None:
    with zipfile.ZipFile(universal) as archive:
        dex = dex_digests(archive)
    with zipfile.ZipFile(candidate) as archive:
        bundled = dex_digests(archive, "base/dex/")
        abis = {name.split("/")[2] for name in archive.namelist() if name.startswith("base/lib/")}
    if not dex or bundled != dex:
        raise SigningError(f"{candidate.name} does not carry the universal APK's code, run just build release all")
    if abis != set(ABIS):
        raise SigningError(f"{candidate.name} holds {sorted(abis)}, not all four ABIs")


def find_unsigned(tools: Path) -> Unsigned:
    universal = universal_apk()
    if not universal.is_file():
        raise SigningError(f"no {universal.relative_to(REPOSITORY_ROOT)}, run just build release first")
    name, code = badging(tools, universal)
    universal_shared, universal_abis = contents(universal)
    if universal_abis != set(ABIS):
        raise SigningError(f"the universal APK holds {sorted(universal_abis)}, not all four ABIs")
    present = [abi for abi in ABIS if abi_apk(abi).is_file()]
    if not present:
        return Unsigned(name, (Apk("universal", universal, code),), None)
    if len(present) != len(ABIS):
        raise SigningError(f"only {present} of the ABI APKs exist, run just build release all")
    version = Version(name, code)
    apks = [Apk("universal", universal, code)]
    for abi in ABIS:
        path = abi_apk(abi)
        if badging(tools, path) != (name, version.abi_code(abi)):
            raise SigningError(f"{path.name} is not version {name} ({version.abi_code(abi)}), "
                               "run just build release all")
        if contents(path) != (universal_shared, {abi}):
            raise SigningError(f"{path.name} does not match the universal APK, run just build release all")
        apks.append(Apk(abi, path, version.abi_code(abi)))
    if not bundle().is_file():
        raise SigningError(f"no {bundle().relative_to(REPOSITORY_ROOT)}, run just build release all")
    check_bundle(universal, bundle())
    return Unsigned(name, tuple(apks), bundle())


def sign_apk(tools: Path, keystore: Path, alias: str | None, password: str, apk: Apk, target: Path,
             version: str) -> str:
    run([str(tools / "zipalign"), "-c", "-P", "16", "4", str(apk.path)])
    command = [str(tools / "apksigner"), "sign", "--ks", str(keystore), "--ks-pass", "stdin",
               "--v4-signing-enabled", "false", "--alignment-preserved", "true", "--out", str(target)]
    if alias:
        command += ["--ks-key-alias", alias]
    run(command + [str(apk.path)], stdin=password + "\n")
    run([str(tools / "zipalign"), "-c", "-P", "16", "4", str(target)])
    if not only_signature_added(apk.path.read_bytes(), target.read_bytes()):
        raise SigningError(f"signing changed the {apk.variant} APK's entries, so F-Droid could not copy its signature")
    if badging(tools, target) != (version, apk.code):
        raise SigningError(f"the signed {apk.variant} APK's version differs from the unsigned one")
    return certificate(tools, target)


def key_alias(keystore: Path, alias: str | None, environment: dict) -> str:
    if alias:
        return alias
    output = run([jdk_tool("keytool"), "-list", "-keystore", str(keystore), "-storepass:env", PASSWORD_VARIABLE],
                 environment=environment)
    aliases = [line.split(",")[0] for line in output.splitlines() if "PrivateKeyEntry" in line]
    if len(aliases) != 1:
        raise SigningError(f"the keystore holds {len(aliases)} keys, choose one with --alias")
    return aliases[0]


def sign_bundle(keystore: Path, alias: str | None, password: str, source: Path, target: Path) -> str:
    environment = {**os.environ, PASSWORD_VARIABLE: password}
    run([jdk_tool("jarsigner"), "-keystore", str(keystore), "-storepass:env", PASSWORD_VARIABLE,
         "-keypass:env", PASSWORD_VARIABLE, "-signedjar", str(target), str(source),
         key_alias(keystore, alias, environment)], environment=environment)
    if "jar verified." not in run([jdk_tool("jarsigner"), "-verify", str(target)]):
        raise SigningError("jarsigner could not verify the signed bundle")
    output = run([jdk_tool("keytool"), "-printcert", "-jarfile", str(target)])
    digests = set(re.findall(r"SHA256: ([0-9A-F:]{95})", output))
    if len(digests) != 1:
        raise SigningError(f"expected one signer on the bundle, found {len(digests)}")
    return digests.pop().replace(":", "").lower()


def unverified(final: Path) -> Path:
    return final.with_name(f".{final.stem}.unverified{final.suffix}")


def sign(tools: Path, keystore: Path, alias: str | None, password: str, expected: str | None,
         out: Path) -> tuple[list[tuple[Path, str]], str]:
    unsigned = find_unsigned(tools)
    apks = {apk: out / signed_apk_name(unsigned.version, apk.variant) for apk in unsigned.apks}
    signed_bundle = out / signed_bundle_name(unsigned.version) if unsigned.bundle else None
    sums = out / signed_sums_name(unsigned.version)
    finals = [*apks.values(), *([signed_bundle] if signed_bundle else [])]
    existing = [path for path in [*finals, sums] if path.exists()]
    if existing:
        raise SigningError(f"{existing[0]} already exists; a published version is never re-signed, so delete it "
                           "yourself only if it was never published")
    out.mkdir(parents=True, exist_ok=True)
    certificates = set()
    try:
        for apk, final in apks.items():
            certificates.add(sign_apk(tools, keystore, alias, password, apk, unverified(final), unsigned.version))
        if signed_bundle:
            certificates.add(sign_bundle(keystore, alias, password, unsigned.bundle, unverified(signed_bundle)))
        if len(certificates) != 1:
            raise SigningError("the signed files carry different certificates")
        digest = next(iter(certificates))
        if expected and digest != expected.lower():
            raise SigningError(f"the key's certificate is {digest}, not the expected {expected.lower()}")
        for final in finals:
            unverified(final).replace(final)
    finally:
        for final in finals:
            unverified(final).unlink(missing_ok=True)
    sums.write_text("".join(f"{sha256(path)}  {path.name}\n" for path in apks.values()), encoding="utf-8")
    return [(path, sha256(path)) for path in finals], digest


def main(argv: list[str] | None = None) -> int:
    options = parser().parse_args(argv)
    keystore = options.keystore.expanduser().resolve()
    if not keystore.is_file():
        parser().error(f"the keystore {keystore} does not exist")
    try:
        tools = build_tools()
        find_unsigned(tools)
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
    except (SigningError, OSError, ValueError) as error:
        print(f"sign-release: {error}", file=sys.stderr)
        return 1
    for path, checksum in signed:
        print(f"Signed and verified: {path}\n  SHA-256: {checksum}")
    print(f"Certificate SHA-256: {digest}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
