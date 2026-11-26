#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 Mudlej
# SPDX-License-Identifier: GPL-3.0-or-later

from __future__ import annotations

import argparse
from pathlib import Path
import sys
import xml.etree.ElementTree as ET

ANDROID = "{http://schemas.android.com/apk/res/android}"
FORBIDDEN_PERMISSIONS = {
    "android.permission.INTERNET",
    "android.permission.MANAGE_EXTERNAL_STORAGE",
    "android.permission.WRITE_EXTERNAL_STORAGE",
    "android.permission.ACCESS_FINE_LOCATION",
    "android.permission.ACCESS_COARSE_LOCATION",
    "android.permission.POST_NOTIFICATIONS",
}
PROFILE_INSTALLER_ACTIONS = {
    "androidx.profileinstaller.action.INSTALL_PROFILE",
    "androidx.profileinstaller.action.SKIP_FILE",
    "androidx.profileinstaller.action.SAVE_PROFILE",
    "androidx.profileinstaller.action.BENCHMARK_OPERATION",
}

DIAGNOSTIC_PROVIDER = "com.mudlej.mjgallery.diagnostics.DiagnosticFileProvider"
EDIT_ENTRY = "com.mudlej.mjgallery.EditIntentActivity"

class ManifestPolicyError(RuntimeError):
    pass


def attr(node: ET.Element, name: str) -> str | None:
    return node.attrib.get(ANDROID + name)


def resource_matches(value: str | None, expected: str, compiled_resources: bool) -> bool:
    return value == expected

def is_restricted_profile_installer_receiver(node: ET.Element) -> bool:
    filters = node.findall("intent-filter")
    actions = {
        attr(action, "name")
        for intent_filter in filters
        for action in intent_filter.findall("action")
    }
    return (
        attr(node, "name") == "androidx.profileinstaller.ProfileInstallReceiver"
        and attr(node, "permission") == "android.permission.DUMP"
        and len(filters) == len(PROFILE_INSTALLER_ACTIONS)
        and actions == PROFILE_INSTALLER_ACTIONS
        and all(
            len(intent_filter.findall("action")) == 1
            and not intent_filter.findall("category")
            and not intent_filter.findall("data")
            for intent_filter in filters
        )
    )


def is_edit_entry(node: ET.Element) -> bool:
    filters = node.findall("intent-filter")
    if node.tag != "activity" or attr(node, "name") != EDIT_ENTRY or attr(node, "taskAffinity") != "" or len(filters) != 1:
        return False
    children = [(child.tag, sorted(child.attrib.items())) for child in filters[0]]
    expected = [
        ("action", [(ANDROID + "name", "android.intent.action.EDIT")]),
        ("category", [(ANDROID + "name", "android.intent.category.DEFAULT")]),
        ("data", [(ANDROID + "mimeType", "image/*")]),
        ("data", [(ANDROID + "mimeType", "video/*")]),
        ("data", [(ANDROID + "scheme", "content")]),
    ]
    return sorted(children) == expected


def check_manifest(path: Path, *, compiled_resources: bool = False) -> None:
    root = ET.parse(path).getroot()
    package = root.attrib.get("package", "")
    if package and not package.startswith("com.mudlej.mjgallery"):
        raise ManifestPolicyError(f"unexpected package {package} in {path}")
    permissions = {attr(node, "name") for node in root.findall("uses-permission")}
    forbidden = sorted(FORBIDDEN_PERMISSIONS & permissions)
    if forbidden:
        raise ManifestPolicyError(f"forbidden permissions in {path}: {forbidden}")
    application = root.find("application")
    if application is None:
        raise ManifestPolicyError(f"missing application in {path}")
    if attr(application, "allowBackup") != "false":
        raise ManifestPolicyError(f"allowBackup must be false in {path}")
    if not resource_matches(attr(application, "fullBackupContent"), "@xml/mj_backup_rules", compiled_resources):
        raise ManifestPolicyError(f"fullBackupContent must reference deny-all mj_backup_rules in {path}")
    if not resource_matches(attr(application, "dataExtractionRules"), "@xml/mj_data_extraction_rules", compiled_resources):
        raise ManifestPolicyError(f"dataExtractionRules must reference deny-all mj_data_extraction_rules in {path}")
    if attr(application, "backupAgent") is not None:
        raise ManifestPolicyError(f"backupAgent is prohibited in {path}")
    for component_type in ("provider", "service", "receiver"):
        for component in application.findall(component_type):
            if attr(component, "exported") == "false":
                continue
            if component_type == "receiver" and is_restricted_profile_installer_receiver(component):
                continue
            raise ManifestPolicyError(f"{component_type} must be non-exported or an exact DUMP-protected Profile Installer receiver: {attr(component, 'name')} in {path}")
    edit_entries = 0
    for activity_type in ("activity", "activity-alias"):
        for activity in application.findall(activity_type):
            exported = attr(activity, "exported")
            if exported != "true":
                continue
            if is_edit_entry(activity):
                edit_entries += 1
                continue
            filters = activity.findall("intent-filter")
            launcher = any(
                {attr(action, "name") for action in intent_filter.findall("action")} == {"android.intent.action.MAIN"}
                and "android.intent.category.LAUNCHER" in {attr(category, "name") for category in intent_filter.findall("category")}
                for intent_filter in filters
            )
            if not launcher:
                raise ManifestPolicyError(f"only the launcher activity and the edit entry may be exported: {attr(activity, 'name')} in {path}")
    if edit_entries > 1:
        raise ManifestPolicyError(f"expected at most one edit entry in {path}")
    diagnostic_providers = [
        provider
        for provider in application.findall("provider")
        if attr(provider, "name") == DIAGNOSTIC_PROVIDER
    ]
    if len(diagnostic_providers) != 1:
        raise ManifestPolicyError(f"expected exactly one dedicated diagnostic provider in {path}")
    provider = diagnostic_providers[0]
    if attr(provider, "authorities") != f"{package}.diagnostics":
        raise ManifestPolicyError(f"diagnostic provider authority mismatch in {path}")
    if attr(provider, "grantUriPermissions") != "true" or attr(provider, "exported") != "false":
        raise ManifestPolicyError(f"diagnostic provider grant/export policy mismatch in {path}")
    metadata = [node for node in provider.findall("meta-data") if attr(node, "name") == "android.support.FILE_PROVIDER_PATHS"]
    if len(metadata) != 1 or not resource_matches(
        attr(metadata[0], "resource"),
        "@xml/mj_diagnostic_file_paths",
        compiled_resources,
    ):
        raise ManifestPolicyError(f"diagnostic provider paths resource mismatch in {path}")


def find_manifests(search_root: Path, variants: list[str]) -> dict[str, Path]:
    candidates = sorted(search_root.rglob("AndroidManifest.xml"))
    result: dict[str, Path] = {}
    for variant in variants:
        matches = [path for path in candidates if variant.lower() in path.as_posix().lower() and "merged" in path.as_posix().lower()]
        if not matches:
            raise ManifestPolicyError(f"no merged {variant} manifest found below {search_root}")
        result[variant] = matches[-1]
    return result


def main() -> None:
    parser = argparse.ArgumentParser(description="Check MJ Gallery merged manifest security/backup policy")
    parser.add_argument("manifest", nargs="*", type=Path)
    parser.add_argument("--search-root", type=Path)
    parser.add_argument("--variants", default="debug,benchmark,release")
    args = parser.parse_args()
    try:
        manifests = args.manifest
        if args.search_root:
            manifests += list(find_manifests(args.search_root, args.variants.split(",")).values())
        if not manifests:
            raise ManifestPolicyError("no merged manifests supplied")
        for manifest in manifests:
            check_manifest(manifest)
            print(f"manifest policy passed: {manifest}")
    except (ManifestPolicyError, ET.ParseError) as error:
        print(f"manifest policy failed: {error}", file=sys.stderr)
        raise SystemExit(1)


if __name__ == "__main__":
    main()
