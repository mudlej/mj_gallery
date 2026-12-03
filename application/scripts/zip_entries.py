from __future__ import annotations

import struct
from dataclasses import dataclass

LOCAL = b"PK\x03\x04"
CENTRAL = b"PK\x01\x02"
END = b"PK\x05\x06"
DESCRIPTOR = b"PK\x07\x08"
END_SIZE = 22


@dataclass(frozen=True)
class Entry:
    name: str
    local: bytes
    central: bytes


@dataclass(frozen=True)
class Archive:
    entries: tuple[Entry, ...]
    entries_end: int
    directory_start: int
    end_record: bytes


def read(data: bytes) -> Archive:
    end = data.rfind(END)
    if end < 0 or len(data) - end < END_SIZE:
        raise ValueError("not a zip file")
    count, size, start = struct.unpack("<HII", data[end + 10:end + 20])
    if start + size != end:
        raise ValueError("the zip directory does not end at the end record")
    entries, position, expected = [], start, 0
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
            raise ValueError(f"{name} is not stored right after the entry before it")
        local_name, local_extra = struct.unpack("<HH", data[offset + 26:offset + 30])
        local_end = offset + 30 + local_name + local_extra + compressed
        if flags & 0x8:
            local_end += 16 if data[local_end:local_end + 4] == DESCRIPTOR else 12
        entries.append(Entry(name, data[offset:local_end], data[position:record_end]))
        position, expected = record_end, local_end
    return Archive(tuple(entries), expected, start, data[end:])


def write(entries: list[Entry] | tuple[Entry, ...], end_record: bytes) -> bytes:
    body, directory = bytearray(), bytearray()
    for entry in entries:
        directory += entry.central[:42] + struct.pack("<I", len(body)) + entry.central[46:]
        body += entry.local
    return bytes(body + directory + end_record[:8] + struct.pack("<HHII", len(entries), len(entries),
                                                                   len(directory), len(body)) + end_record[20:])
