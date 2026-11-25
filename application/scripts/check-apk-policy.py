#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 Mudlej
# SPDX-License-Identifier: GPL-3.0-or-later

from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import re
import subprocess
import struct
import sys
import tempfile
import xml.etree.ElementTree as ET
import zipfile

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "scripts"))
from check_merged_manifest_policy import ManifestPolicyError, check_manifest  # noqa: E402


class ApkPolicyError(RuntimeError):
    pass


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()

def is_normalized_apk_path(name: str) -> bool:
    path = PurePosixPath(name)
    return (
        bool(name)
        and not name.startswith("/")
        and "\\" not in name
        and path.as_posix() == name
        and all(part not in {"", ".", ".."} for part in path.parts)
    )




def native_allowlist() -> dict[str, str]:
    result: dict[str, str] = {}
    for line in (ROOT / "supply-chain/native-runtime-allowlist.txt").read_text(encoding="utf-8").splitlines():
        if not line.strip() or line.lstrip().startswith("#"):
            continue
        path, digest = line.split("\t") if line.count("\t") == 1 else ("", "")
        if (
            not is_normalized_apk_path(path)
            or not re.fullmatch(r"lib/(arm64-v8a|armeabi-v7a|x86|x86_64)/[^/]+\.so", path)
            or not re.fullmatch(r"[0-9a-f]{64}", digest)
        ):
            raise ApkPolicyError(f"invalid reviewed native trust row: {line}")
        if path in result:
            raise ApkPolicyError(f"duplicate reviewed native path: {path}")
        result[path] = digest
    return result


def find_apks(search_root: Path) -> list[Path]:
    result = sorted(path for path in search_root.rglob("*.apk") if path.is_file())
    if not result:
        raise ApkPolicyError(f"no APK found below {search_root}")
    return result


def sdk_root() -> Path:
    sdk_value = os.environ.get("ANDROID_SDK_ROOT")
    home_value = os.environ.get("ANDROID_HOME")
    if not sdk_value and not home_value:
        raise ApkPolicyError("ANDROID_SDK_ROOT or ANDROID_HOME is required for binary inspection")
    sdk = Path(sdk_value or home_value or "").expanduser().resolve(strict=True)
    if sdk_value and home_value and Path(home_value).expanduser().resolve(strict=True) != sdk:
        raise ApkPolicyError("ANDROID_SDK_ROOT and ANDROID_HOME resolve to different SDKs")
    return sdk


def find_apkanalyzer() -> Path:
    candidate = sdk_root() / "cmdline-tools/latest/bin/apkanalyzer"
    if candidate.is_file() and os.access(candidate, os.X_OK):
        return candidate
    raise ApkPolicyError(f"exact reviewed apkanalyzer is required: {candidate}")


def find_build_tool(name: str) -> Path:
    candidate = sdk_root() / "build-tools/36.0.0" / name
    if candidate.is_file() and os.access(candidate, os.X_OK):
        return candidate
    raise ApkPolicyError(f"pinned Android Build Tools 36.0.0 {name} is required")

def proof_environment() -> dict[str, str]:
    environment = {
        key: value
        for key, value in os.environ.items()
        if key not in {
            "APK_ANALYZER_OPTS",
            "APKANALYZER_OPTS",
            "JAVA_TOOL_OPTIONS",
            "JDK_JAVA_OPTIONS",
            "LD_AUDIT",
            "LD_LIBRARY_PATH",
            "LD_PRELOAD",
            "_JAVA_OPTIONS",
        }
    }
    java_home = Path("/usr/lib/jvm/java-17-openjdk-amd64")
    environment["JAVA_HOME"] = str(java_home)
    environment["PATH"] = f"{java_home / 'bin'}:/usr/bin:/bin"
    return environment


def verify_toolchain_manifest() -> None:
    verifier = ROOT / "scripts/update-toolchain-manifest.py"
    result = subprocess.run(
        [str(Path(sys.executable).resolve(strict=True)), "-I", str(verifier), "--check"],
        check=False,
        capture_output=True,
        text=True,
    )
    if result.returncode != 0:
        raise ApkPolicyError(f"reviewed toolchain content verification failed: {(result.stderr or result.stdout).strip()}")


def run_tool(command: list[str], label: str) -> subprocess.CompletedProcess[str]:
    result = subprocess.run(command, check=False, capture_output=True, text=True, env=proof_environment())
    if result.returncode != 0:
        raise ApkPolicyError(f"{label} failed: {result.stderr.strip()}")
    return result


def check_diagnostic_paths_xml(xml_text: str, label: str) -> None:
    root = ET.fromstring(xml_text)
    children = list(root)
    expected = {"name": "diagnostic_exports", "path": "diagnostic-exports/"}
    if root.tag != "paths" or len(children) != 1 or children[0].tag != "cache-path" or children[0].attrib != expected:
        raise ApkPolicyError(
            f"{label} must contain exactly one cache-path name=diagnostic_exports path=diagnostic-exports/"
        )

BACKUP_DOMAINS = {
    "root", "file", "database", "sharedpref", "external",
    "device_root", "device_file", "device_database", "device_sharedpref",
}


def exact_deny_all_children(node: ET.Element) -> bool:
    children = list(node)
    return (
        len(children) == len(BACKUP_DOMAINS)
        and all(
            child.tag == "exclude"
            and set(child.attrib) == {"domain", "path"}
            and child.attrib["path"] == "."
            for child in children
        )
        and {child.attrib["domain"] for child in children} == BACKUP_DOMAINS
    )


def check_backup_rules_xml(xml_text: str, label: str) -> None:
    root = ET.fromstring(xml_text)
    if root.tag != "full-backup-content" or root.attrib or not exact_deny_all_children(root):
        raise ApkPolicyError(f"{label} must contain only exact deny-all full-backup exclusions")


def check_data_extraction_rules_xml(xml_text: str, label: str) -> None:
    root = ET.fromstring(xml_text)
    sections = list(root)
    if (
        root.tag != "data-extraction-rules"
        or root.attrib
        or [section.tag for section in sections] != ["cloud-backup", "device-transfer"]
        or any(section.attrib or not exact_deny_all_children(section) for section in sections)
    ):
        raise ApkPolicyError(f"{label} must contain only exact deny-all cloud-backup and device-transfer exclusions")




def compiled_xml_resources(apk: Path, analyzer: Path, aapt2: Path) -> dict[str, str]:
    table = run_tool([str(aapt2), "dump", "resources", str(apk)], "aapt2 resource-table inspection").stdout
    return {
        match.group(1).lower(): match.group(2)
        for match in re.finditer(r"resource (0x[0-9a-fA-F]{8}) xml/([A-Za-z0-9_.]+)", table)
    }

def resolve_compiled_references(manifest: str, xml_resources: dict[str, str]) -> str:
    return re.sub(
        r"@ref/(0x[0-9a-fA-F]{8})",
        lambda match: f"@xml/{xml_resources[match.group(1).lower()]}"
        if match.group(1).lower() in xml_resources
        else match.group(0),
        manifest,
    )

TASK_AFFINITY = "http://schemas.android.com/apk/res/android:taskAffinity"


def resolve_task_affinities(manifest: str, xmltree: str) -> str:
    values = re.findall(rf'A: {re.escape(TASK_AFFINITY)}\(0x[0-9a-fA-F]{{8}}\)="([^"]*)"', xmltree)
    printed = re.findall(r'android:taskAffinity="[^"]*"', manifest)
    if len(values) != len(printed):
        raise ApkPolicyError("apkanalyzer and aapt2 disagree on the task affinity attributes in the compiled manifest")
    remaining = iter(values)
    return re.sub(r'android:taskAffinity="[^"]*"', lambda _: f'android:taskAffinity="{next(remaining)}"', manifest)


def compiled_resource_path(apk: Path, analyzer: Path, resource_type: str, resource_name: str) -> str:
    resource_path = run_tool(
        [
            str(analyzer), "resources", "value", "--name", resource_name,
            "--type", resource_type, "--config", "default", str(apk),
        ],
        f"{resource_name} resource resolution",
    ).stdout.strip()
    if not resource_path:
        raise ApkPolicyError(f"compiled {resource_name} resource is absent from {apk}")
    if not is_normalized_apk_path(resource_path):
        raise ApkPolicyError(f"invalid compiled resource path for {resource_name}: {resource_path}")
    return resource_path


def compiled_xml_resource(apk: Path, analyzer: Path, resource_name: str) -> tuple[str, str]:
    resource_path = compiled_resource_path(apk, analyzer, "xml", resource_name)
    compiled = run_tool(
        [str(analyzer), "resources", "xml", "--file", resource_path, str(apk)],
        f"compiled {resource_name} inspection",
    ).stdout
    return resource_path, compiled




def check_release_security(debuggable: str, signature_returncode: int) -> None:
    if debuggable.strip() != "false":
        raise ApkPolicyError(f"release APK must be non-debuggable: {debuggable.strip()}")
    if signature_returncode == 0:
        raise ApkPolicyError("release APK must remain unsigned")



def inspect_manifest(apk: Path) -> None:
    analyzer = find_apkanalyzer()
    aapt2 = find_build_tool("aapt2")
    result = run_tool([str(analyzer), "manifest", "print", str(apk)], "apkanalyzer manifest inspection")
    xml_resources = compiled_xml_resources(apk, analyzer, aapt2)
    xmltree = run_tool([str(aapt2), "dump", "xmltree", "--file", "AndroidManifest.xml", str(apk)], "aapt2 manifest inspection").stdout
    resolved_manifest = resolve_task_affinities(resolve_compiled_references(result.stdout, xml_resources), xmltree)
    resource_path, compiled_paths = compiled_xml_resource(apk, analyzer, "mj_diagnostic_file_paths")
    check_diagnostic_paths_xml(compiled_paths, f"compiled {resource_path} in {apk}")
    backup_path, compiled_backup = compiled_xml_resource(apk, analyzer, "mj_backup_rules")
    check_backup_rules_xml(compiled_backup, f"compiled {backup_path} in {apk}")
    extraction_path, compiled_extraction = compiled_xml_resource(apk, analyzer, "mj_data_extraction_rules")
    check_data_extraction_rules_xml(compiled_extraction, f"compiled {extraction_path} in {apk}")
    with tempfile.NamedTemporaryFile(mode="w", encoding="utf-8", suffix=".xml") as manifest:
        manifest.write(resolved_manifest)
        manifest.flush()
        try:
            check_manifest(Path(manifest.name))
        except ManifestPolicyError as error:
            raise ApkPolicyError(str(error)) from error
    package = run_tool([str(analyzer), "manifest", "application-id", str(apk)], "application ID inspection")
    if package.stdout.strip() != "com.mudlej.mjgallery":
        raise ApkPolicyError(f"release APK application ID mismatch: {package.stdout.strip()}")
    debuggable = run_tool([str(analyzer), "manifest", "debuggable", str(apk)], "debuggable inspection")
    signature = subprocess.run(
        [str(find_build_tool("apksigner")), "verify", str(apk)],
        check=False,
        capture_output=True,
        text=True,
        env=proof_environment(),
    )
    check_release_security(debuggable.stdout, signature.returncode)


def inspect_elf(name: str, data: bytes) -> None:
    expected = {
        "arm64-v8a": (2, 183, 64, 56),
        "armeabi-v7a": (1, 40, 52, 32),
        "x86": (1, 3, 52, 32),
        "x86_64": (2, 62, 64, 56),
    }
    parts = PurePosixPath(name).parts
    abi = parts[1] if len(parts) == 3 and parts[0] == "lib" else ""
    if (
        abi not in expected
        or data[:4] != b"\x7fELF"
        or len(data) < expected[abi][2]
        or data[5:7] != b"\x01\x01"
    ):
        raise ApkPolicyError(f"invalid reviewed ELF header or ABI path: {name}")
    elf_class, machine, _, minimum_entry_size = expected[abi]
    if data[4] != elf_class or struct.unpack_from("<H", data, 18)[0] != machine:
        raise ApkPolicyError(f"ELF class/machine does not match {abi}: {name}")
    if elf_class == 1:
        program_offset = struct.unpack_from("<I", data, 28)[0]
        entry_size = struct.unpack_from("<H", data, 42)[0]
        entry_count = struct.unpack_from("<H", data, 44)[0]
        layout = (4, 8, 28, "<I")
    else:
        program_offset = struct.unpack_from("<Q", data, 32)[0]
        entry_size = struct.unpack_from("<H", data, 54)[0]
        entry_count = struct.unpack_from("<H", data, 56)[0]
        layout = (8, 16, 48, "<Q")
    if (
        entry_size < minimum_entry_size
        or entry_count == 0
        or program_offset > len(data)
        or entry_count > (len(data) - program_offset) // entry_size
    ):
        raise ApkPolicyError(f"invalid reviewed ELF program-header table: {name}")
    load_segments = []
    for index in range(entry_count):
        offset = program_offset + index * entry_size
        if struct.unpack_from("<I", data, offset)[0] != 1:
            continue
        file_offset = struct.unpack_from(layout[3], data, offset + layout[0])[0]
        virtual_address = struct.unpack_from(layout[3], data, offset + layout[1])[0]
        alignment = struct.unpack_from(layout[3], data, offset + layout[2])[0]
        load_segments.append((file_offset, virtual_address, alignment))
    page_size = 16 * 1024
    if not load_segments or any(
        alignment < page_size
        or alignment & (alignment - 1) != 0
        or file_offset % page_size != virtual_address % page_size
        for file_offset, virtual_address, alignment in load_segments
    ):
        raise ApkPolicyError(f"ELF LOAD segments are not 16-KiB-page compatible: {name}")


def inspect_apk(apk: Path) -> list[tuple[str, str, int, int]]:
    allowed = native_allowlist()
    rows: list[tuple[str, str, int, int]] = []
    with zipfile.ZipFile(apk) as archive:
        names = [entry.filename for entry in archive.infolist()]
        if len(names) != len(set(names)):
            raise ApkPolicyError(f"duplicate ZIP entries in {apk}")
        for entry in archive.infolist():
            name = entry.filename
            normalized_name = name[:-1] if entry.is_dir() and name.endswith("/") else name
            if not is_normalized_apk_path(normalized_name):
                raise ApkPolicyError(f"unsafe or non-normalized APK entry: {name}")
            if entry.is_dir():
                continue
            with archive.open(entry) as stream:
                magic = stream.read(4)
                is_elf = magic == b"\x7fELF"
                native_looking = name.startswith("lib/") or PurePosixPath(name).suffix.lower() in {".so", ".elf"}
                if not is_elf:
                    if native_looking:
                        raise ApkPolicyError(f"native-looking APK entry is not ELF: {name}")
                    continue
                if name not in allowed:
                    raise ApkPolicyError(f"unreviewed ELF APK entry: {name}")
                data = magic + stream.read()
            digest = sha256_bytes(data)
            if digest != allowed[name]:
                raise ApkPolicyError(f"reviewed native APK entry checksum mismatch: {name}")
            inspect_elf(name, data)
            rows.append((name, digest, entry.compress_size, entry.file_size))
        missing = sorted(set(allowed) - {row[0] for row in rows})
        if missing:
            raise ApkPolicyError(f"reviewed native entries absent from APK: {missing}")
    check_bundled_assets(apk)
    inspect_manifest(apk)
    return sorted(rows)


def inventory_coordinates(path: Path) -> set[str]:
    lines = path.read_text(encoding="utf-8").splitlines()
    if not lines:
        raise ApkPolicyError(f"empty inventory: {path}")
    return {line.split("\t", 1)[0] for line in lines[1:] if line}


def check_native_reconciliation(path: Path, rows: list[tuple[str, str, int, int]]) -> None:
    lines = path.read_text(encoding="utf-8").splitlines()
    if not lines or lines[0] != "entry\tsha256\tcompressedBytes\tuncompressedBytes":
        raise ApkPolicyError(f"invalid native inventory header: {path}")
    inventory: set[tuple[str, str, int, int]] = set()
    try:
        for line in lines[1:]:
            if not line:
                continue
            fields = line.split("\t")
            if len(fields) != 4:
                raise ApkPolicyError(f"invalid native inventory row: {line}")
            inventory.add((fields[0], fields[1], int(fields[2]), int(fields[3])))
    except ValueError as error:
        raise ApkPolicyError(f"invalid native inventory row: {path}") from error
    actual = set(rows)
    if inventory != actual:
        raise ApkPolicyError(
            f"native inventory/APK mismatch: missing={sorted(actual - inventory)}, extra={sorted(inventory - actual)}"
        )


def bundled_assets(path: Path = ROOT / "supply-chain/bundled-assets.tsv") -> dict[str, tuple[str, str]]:
    result: dict[str, tuple[str, str]] = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        if not line.strip() or line.lstrip().startswith("#"):
            continue
        fields = line.split("\t")
        if len(fields) != 7 or not all(fields):
            raise ApkPolicyError(f"invalid reviewed bundled asset row: {line}")
        coordinate, repository_path, digest = fields[:3]
        if not is_normalized_apk_path(repository_path) or not re.fullmatch(r"[0-9a-f]{64}", digest):
            raise ApkPolicyError(f"invalid reviewed bundled asset path or checksum: {coordinate}")
        if coordinate in result:
            raise ApkPolicyError(f"duplicate reviewed bundled asset: {coordinate}")
        result[coordinate] = (repository_path, digest)
    return result


def bundled_asset_coordinates(path: Path = ROOT / "supply-chain/bundled-assets.tsv") -> set[str]:
    return set(bundled_assets(path))


def check_bundled_assets(apk: Path) -> None:
    assets = bundled_assets()
    if not assets:
        return
    analyzer = find_apkanalyzer()
    with zipfile.ZipFile(apk) as archive:
        for coordinate, (repository_path, expected_digest) in assets.items():
            resource = re.fullmatch(r".+/res/([a-z]+)/([a-z0-9_]+)\.[^/]+", repository_path)
            if resource is None:
                raise ApkPolicyError(f"unsupported bundled asset resource path: {repository_path}")
            packaged_path = compiled_resource_path(apk, analyzer, resource.group(1), resource.group(2))
            try:
                entry = archive.getinfo(packaged_path)
            except KeyError as error:
                raise ApkPolicyError(f"reviewed bundled asset absent from APK: {coordinate} ({packaged_path})") from error
            if entry.is_dir() or sha256_bytes(archive.read(entry)) != expected_digest:
                raise ApkPolicyError(f"reviewed bundled asset checksum mismatch: {coordinate} ({packaged_path})")


def native_source_coordinates(path: Path = ROOT / "supply-chain/native-sources.json") -> set[str]:
    components = json.loads(path.read_text(encoding="utf-8")).get("components", [])
    result = {component["coordinate"] for component in components if component.get("packagedFromSource") is True}
    if any(not re.fullmatch(r"[A-Za-z0-9_.-]+:[A-Za-z0-9_.-]+:[A-Za-z0-9_.-]+", coordinate) for coordinate in result):
        raise ApkPolicyError(f"invalid native source coordinate: {sorted(result)}")
    return result


def check_reconciliation(dependencies: Path, licenses: Path, sbom_path: Path, assets: set[str] | None = None,
                         natives: set[str] | None = None) -> None:
    dependency_coordinates = inventory_coordinates(dependencies)
    assets = bundled_asset_coordinates() if assets is None else assets
    natives = native_source_coordinates() if natives is None else natives
    license_coordinates = inventory_coordinates(licenses)
    if not assets.issubset(license_coordinates):
        raise ApkPolicyError(f"bundled assets missing from license inventory: {sorted(assets - license_coordinates)}")
    if not natives.issubset(license_coordinates):
        raise ApkPolicyError(f"native source components missing from license inventory: {sorted(natives - license_coordinates)}")
    license_coordinates -= assets | natives
    if dependency_coordinates != license_coordinates:
        raise ApkPolicyError(
            f"dependency/license inventory mismatch: missing licenses={sorted(dependency_coordinates - license_coordinates)}, extra={sorted(license_coordinates - dependency_coordinates)}"
        )
    raw = sbom_path.read_text(encoding="utf-8")
    bom = json.loads(raw)
    if bom.get("bomFormat") != "CycloneDX" or bom.get("specVersion") != "1.6" or bom.get("version") != 1:
        raise ApkPolicyError("SBOM must be CycloneDX 1.6 with deterministic version 1")
    if "serialNumber" in raw or "timestamp" in raw or '"tools"' in raw:
        raise ApkPolicyError("SBOM contains nondeterministic serial/timestamp/build-tool fields")
    sbom_coordinates = {
        f"{component['group']}:{component['name']}:{component['version']}"
        for component in bom.get("components", [])
        if component.get("type") == "library"
    }
    if dependency_coordinates | natives != sbom_coordinates:
        expected_sbom = dependency_coordinates | natives
        raise ApkPolicyError(
            f"dependency/SBOM mismatch: missing SBOM={sorted(expected_sbom - sbom_coordinates)}, extra={sorted(sbom_coordinates - expected_sbom)}"
        )
    sbom_files = {
        f"{component['group']}:{component['name']}:{component['version']}"
        for component in bom.get("components", [])
        if component.get("type") == "file"
    }
    if sbom_files != assets:
        raise ApkPolicyError(f"bundled asset/SBOM mismatch: expected={sorted(assets)}, actual={sorted(sbom_files)}")
    refs = [component.get("bom-ref") for component in bom.get("components", [])]
    if refs != sorted(refs) or len(refs) != len(set(refs)):
        raise ApkPolicyError("SBOM components must be uniquely sorted")
    app_ref = bom.get("metadata", {}).get("component", {}).get("bom-ref")
    dependency_edges = bom.get("dependencies", [])
    edge_refs = [edge.get("ref") for edge in dependency_edges]
    expected_refs = sorted([app_ref, *refs])
    if edge_refs != expected_refs or len(edge_refs) != len(set(edge_refs)):
        raise ApkPolicyError("SBOM dependency edge refs must exactly and uniquely cover the application and components")
    known_refs = set(expected_refs)
    for edge in dependency_edges:
        depends_on = edge.get("dependsOn")
        if not isinstance(depends_on, list) or depends_on != sorted(depends_on) or len(depends_on) != len(set(depends_on)):
            raise ApkPolicyError(f"SBOM dependency targets must be uniquely sorted: {edge.get('ref')}")
        if edge["ref"] in depends_on or not set(depends_on).issubset(known_refs):
            raise ApkPolicyError(f"SBOM dependency edge has a self or unknown target: {edge.get('ref')}")


def main() -> None:
    parser = argparse.ArgumentParser(description="Check MJ Gallery release APK and supply-chain reconciliation")
    parser.add_argument("apk", nargs="*", type=Path)
    parser.add_argument("--search-root", type=Path)
    parser.add_argument("--inventory", type=Path)
    parser.add_argument("--dependency-inventory", type=Path)
    parser.add_argument("--license-inventory", type=Path)
    parser.add_argument("--native-inventory", type=Path)
    parser.add_argument("--sbom", type=Path)
    args = parser.parse_args()
    try:
        verify_toolchain_manifest()
        apks = args.apk
        if args.search_root:
            apks += find_apks(args.search_root)
        if not apks:
            raise ApkPolicyError("no APK supplied")
        all_rows: list[tuple[str, str, int, int]] = []
        for apk in apks:
            all_rows.extend(inspect_apk(apk))
            print(f"APK policy passed: {apk}")
        if args.inventory:
            args.inventory.parent.mkdir(parents=True, exist_ok=True)
            unique_rows = sorted(set(all_rows))
            lines = ["entry\tsha256\tcompressedBytes\tuncompressedBytes"] + ["\t".join(map(str, row)) for row in unique_rows]
            args.inventory.write_text("\n".join(lines) + "\n", encoding="utf-8")
        reconciliation = (args.dependency_inventory, args.license_inventory, args.sbom)
        if any(reconciliation) and not all(reconciliation):
            raise ApkPolicyError("dependency, license, and SBOM inventories must be supplied together")
        if all(reconciliation):
            if args.native_inventory is None:
                raise ApkPolicyError("native inventory is required with release reconciliation")
            check_reconciliation(*reconciliation)
            check_native_reconciliation(args.native_inventory, all_rows)
    except (ApkPolicyError, OSError, struct.error, ET.ParseError, zipfile.BadZipFile, json.JSONDecodeError) as error:
        print(f"APK policy failed: {error}", file=sys.stderr)
        raise SystemExit(1)


if __name__ == "__main__":
    main()
