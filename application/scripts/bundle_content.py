from __future__ import annotations

import hashlib
import re
import subprocess
import tempfile
import zipfile
from pathlib import Path
from typing import Callable

RESOURCE_TABLE = "base/resources.pb"
MAPPING = "BUNDLE-METADATA/com.android.tools.build.obfuscation/proguard.map"
MAPPING_HASH = "# pg_map_hash:"
COMPILED_DIFFERENTLY = ("res/", "resources.arsc", "AndroidManifest.xml")
PAYLOAD = {"base/dex/": "", "base/lib/": "lib/", "base/assets/": "assets/", "base/root/": "",
           "BUNDLE-METADATA/com.android.tools.build.profiles/": "assets/dexopt/"}
RESOURCE_PATH = re.compile(r"'res/[^']+'")
RESOURCE_ORIGIN = re.compile(r" src=\S+")


def digests(archive: zipfile.ZipFile, names: dict[str, str]) -> dict[str, str]:
    return {key: hashlib.sha256(archive.read(name)).hexdigest() for name, key in names.items()}


def apk_payload(apk: Path) -> dict[str, str]:
    with zipfile.ZipFile(apk) as archive:
        return digests(archive, {name: name for name in archive.namelist() if not name.endswith("/")
                                 and not name.startswith(COMPILED_DIFFERENTLY)})


def bundle_payload(bundle: Path) -> dict[str, str]:
    with zipfile.ZipFile(bundle) as archive:
        names = {}
        for name in archive.namelist():
            prefix = next((prefix for prefix in PAYLOAD if name.startswith(prefix)), None)
            if prefix is not None and not name.endswith("/"):
                names[name] = PAYLOAD[prefix] + name.removeprefix(prefix)
        return digests(archive, names)


def payload_differences(apk: Path, bundle: Path) -> list[str]:
    expected, bundled = apk_payload(apk), bundle_payload(bundle)
    return sorted(name for name in expected.keys() | bundled.keys() if expected.get(name) != bundled.get(name))


def base_module_apk(bundle: Path, target: Path) -> Path:
    with zipfile.ZipFile(bundle) as archive, zipfile.ZipFile(target, "w") as module:
        for name in archive.namelist():
            if name.startswith("base/") and not name.endswith("/"):
                inner = name.removeprefix("base/")
                module.writestr(inner.removeprefix("manifest/") if inner.startswith("manifest/") else inner,
                                archive.read(name))
    return target


def aapt2_dump(aapt2: Path, what: str, apk: Path) -> str:
    result = subprocess.run([str(aapt2), "dump", what, str(apk)], capture_output=True, text=True)
    if result.returncode != 0:
        raise ValueError(f"aapt2 cannot read {apk.name}: {result.stderr.strip()}")
    return result.stdout


def base_dump(aapt2: Path, what: str, bundle: Path) -> str:
    with tempfile.TemporaryDirectory() as directory:
        return aapt2_dump(aapt2, what, base_module_apk(bundle, Path(directory) / "base.apk"))


def comparable_badging(output: str) -> str:
    return RESOURCE_PATH.sub("'res'", output)


def manifest_matches(aapt2: Path, apk: Path, bundle: Path) -> bool:
    bundled = comparable_badging(base_dump(aapt2, "badging", bundle))
    return bundled == comparable_badging(aapt2_dump(aapt2, "badging", apk))


def mapping_lines(data: bytes) -> list[bytes]:
    return sorted(line for line in data.split(b"\n") if not line.startswith(MAPPING_HASH.encode()))


def resource_table(aapt2: Path) -> Callable[[Path], str]:
    return lambda bundle: RESOURCE_ORIGIN.sub("", base_dump(aapt2, "resources", bundle))


def bundle_differences(first: Path, second: Path, table: Callable[[Path], str]) -> list[str]:
    with zipfile.ZipFile(first) as one, zipfile.ZipFile(second) as other:
        names, other_names = set(one.namelist()), set(other.namelist())
        differing = sorted(names ^ other_names)
        for name in sorted(names & other_names):
            mine, theirs = one.read(name), other.read(name)
            if mine == theirs or name == RESOURCE_TABLE:
                continue
            if name == MAPPING and mapping_lines(mine) == mapping_lines(theirs):
                continue
            differing.append(name)
    if table(first) != table(second):
        differing.append(RESOURCE_TABLE)
    return differing
