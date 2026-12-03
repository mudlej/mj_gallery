#!/usr/bin/env python3
from __future__ import annotations

import argparse
import sys
from pathlib import Path

import zip_entries

DEBUG_SYMBOLS = "BUNDLE-METADATA/com.android.tools.build.debugsymbols/"


def ordered(data: bytes, prefix: str = DEBUG_SYMBOLS) -> bytes:
    archive = zip_entries.read(data)
    if archive.entries_end != archive.directory_start:
        raise ValueError("the bundle holds data between its entries and its directory")
    entries = list(archive.entries)
    slots = [index for index, entry in enumerate(entries) if entry.name.startswith(prefix)]
    for index, entry in zip(slots, sorted((entries[index] for index in slots), key=lambda entry: entry.name)):
        entries[index] = entry
    return zip_entries.write(entries, archive.end_record)


def main() -> int:
    parser = argparse.ArgumentParser(
        prog="order-bundle-entries.py",
        description="Put the native debug symbol entries of an app bundle in name order, in place, copying every "
                    "entry's bytes unchanged. AGP adds them in directory listing order, which differs between "
                    "machines and builds.",
        epilog="Exit status: 0 ordered, 1 the bundle could not be read or written, 2 usage.",
    )
    parser.add_argument("bundle", type=Path)
    options = parser.parse_args()
    try:
        data = options.bundle.read_bytes()
        result = ordered(data)
        if result != data:
            options.bundle.write_bytes(result)
    except (OSError, ValueError) as error:
        print(f"order-bundle-entries: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
