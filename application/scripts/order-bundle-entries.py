#!/usr/bin/env python3
from __future__ import annotations

import argparse
import struct
import sys
from pathlib import Path

LOCAL = b"PK\x03\x04"
CENTRAL = b"PK\x01\x02"
END = b"PK\x05\x06"
DESCRIPTOR = b"PK\x07\x08"


def entries(data: bytes) -> tuple[list[tuple[str, bytes, bytes]], bytes]:
    end = data.rfind(END)
    if end < 0 or len(data) - end < 22:
        raise ValueError("not a zip file")
    count, size, start = struct.unpack("<HII", data[end + 10:end + 20])
    if start + size != end:
        raise ValueError("the zip holds data between its entries and its directory")
    result, position, expected = [], start, 0
    for _ in range(count):
        if data[position:position + 4] != CENTRAL:
            raise ValueError("broken zip directory")
        flags, = struct.unpack("<H", data[position + 8:position + 10])
        compressed, = struct.unpack("<I", data[position + 20:position + 24])
        name_length, extra_length, comment_length = struct.unpack("<HHH", data[position + 28:position + 34])
        offset, = struct.unpack("<I", data[position + 42:position + 46])
        record_end = position + 46 + name_length + extra_length + comment_length
        name = data[position + 46:position + 46 + name_length].decode("utf-8")
        if offset != expected or data[offset:offset + 4] != LOCAL:
            raise ValueError(f"{name} is stored in a way this script does not rewrite")
        local_name, local_extra = struct.unpack("<HH", data[offset + 26:offset + 30])
        local_end = offset + 30 + local_name + local_extra + compressed
        if flags & 0x8:
            local_end += 16 if data[local_end:local_end + 4] == DESCRIPTOR else 12
        result.append((name, data[offset:local_end], data[position:record_end]))
        position, expected = record_end, local_end
    if expected != start:
        raise ValueError("the zip holds data between its entries")
    return result, data[end:]


def ordered(data: bytes, prefix: str) -> bytes:
    found, end_record = entries(data)
    slots = [index for index, (name, _, _) in enumerate(found) if name.startswith(prefix)]
    for index, entry in zip(slots, sorted((found[index] for index in slots), key=lambda entry: entry[0])):
        found[index] = entry
    body, directory = bytearray(), bytearray()
    for _, local, central in found:
        directory += central[:42] + struct.pack("<I", len(body)) + central[46:]
        body += local
    return bytes(body + directory + end_record[:12] + struct.pack("<II", len(directory), len(body))
                 + end_record[20:])


def main() -> int:
    parser = argparse.ArgumentParser(
        description="Put the native debug symbol entries of an app bundle in name order, in place, copying every "
                    "entry's bytes unchanged. AGP adds them in directory listing order, which differs between "
                    "machines and builds.")
    parser.add_argument("bundle", type=Path)
    options = parser.parse_args()
    try:
        data = options.bundle.read_bytes()
        result = ordered(data, "BUNDLE-METADATA/com.android.tools.build.debugsymbols/")
    except (OSError, ValueError) as error:
        print(f"order-bundle-entries: {error}", file=sys.stderr)
        return 1
    if result != data:
        options.bundle.write_bytes(result)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
