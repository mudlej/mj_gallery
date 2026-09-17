#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 Mudlej
# SPDX-License-Identifier: GPL-3.0-or-later

"""Offline inspection of explicitly downloaded GIF/ReLinker admission inputs, not an APK gate."""

import argparse
import importlib.util
import json
from pathlib import Path
import sys
import xml.etree.ElementTree as ET
import zipfile

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "scripts"))


def load(name: str):
    spec = importlib.util.spec_from_file_location(name, ROOT / "scripts" / f"{name}.py")
    if spec is None or spec.loader is None:
        raise RuntimeError(f"cannot load admission policy: {name}")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


supply = load("check-supply-chain-policy")
apk = load("check-apk-policy")


def inspect_payload(path: Path, component: dict) -> list[tuple]:
    expected = component.get("nativeLibraries", {})
    rows = []
    with zipfile.ZipFile(path) as archive:
        names = archive.namelist()
        supply.require(len(names) == len(set(names)), "duplicate AAR entry")
        for entry in archive.infolist():
            name = entry.filename
            supply.require(apk.is_normalized_apk_path(name.rstrip("/")), "unsafe AAR path")
            if entry.is_dir():
                continue
            data = archive.read(entry)
            if data.startswith(b"\x7fELF") or name.endswith(".so"):
                native_path = name.replace("jni/", "lib/", 1) if name.startswith("jni/") else name
                supply.require(native_path in expected, "unexpected AAR native payload")
                digest = apk.sha256_bytes(data)
                supply.require(digest == expected[native_path], "GIF native checksum mismatch")
                apk.inspect_elf(native_path, data)
                rows.append((native_path, digest, entry.compress_size, entry.file_size))
        supply.require({row[0] for row in rows} == set(expected), "missing GIF ABI payload")
        manifest = ET.fromstring(archive.read("AndroidManifest.xml"))
        supply.require([child.tag for child in manifest] == ["uses-sdk"], "unexpected AAR manifest contribution")
        if expected:
            supply.require(
                apk.sha256_bytes(archive.read("proguard.txt")) ==
                "7ae9861161573fb9737522c9ea1e1abf8777f2484d5ec3f83248c93380919e9a",
                "GIF consumer R8 rules mismatch",
            )
    return sorted(rows)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("inputs", type=Path, help="directory containing the six Maven files and two source tar.gz archives")
    args = parser.parse_args()
    components = json.loads((ROOT / "supply-chain/native-sources.json").read_text())["components"]
    gif = next(item for item in components if item["name"] == "android-gif-drawable")
    supply.check_gif_source(ROOT, gif)
    metadata = ET.parse(ROOT / "gradle/verification-metadata.xml")
    for component in (gif, gif["runtimeDependency"]):
        group, name, version = component["coordinate"].split(":")
        for extension in ("aar", "module", "pom"):
            filename = f"{name}-{version}.{extension}"
            values = metadata.findall(
                f"./{{*}}components/{{*}}component[@group='{group}'][@name='{name}'][@version='{version}']"
                f"/{{*}}artifact[@name='{filename}']/{{*}}sha256"
            )
            supply.require([item.attrib["value"] for item in values] == [supply.sha256(args.inputs / filename)],
                           f"Maven input checksum mismatch: {filename}")
        source = args.inputs / f"{name}-{version}.tar.gz"
        supply.require(supply.sha256(source) == component["sha256"], f"source archive checksum mismatch: {source}")
        rows = inspect_payload(args.inputs / f"{name}-{version}.aar", component)
        for row in rows:
            print("\t".join(map(str, row)))
        print(f"verified {component['coordinate']}: source, Maven metadata, native payloads, manifest and consumer rules")


if __name__ == "__main__":
    main()
