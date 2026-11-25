# SPDX-FileCopyrightText: 2026 Mudlej
# SPDX-License-Identifier: GPL-3.0-or-later

import hashlib
import math
import os
import re
import subprocess
import sys

HOST, FRAMES, OUT = sys.argv[1:4]
W, H = 64, 48


def tool(name, *args):
    return subprocess.run([os.path.join(HOST, name), *args], check=True, capture_output=True, text=True).stdout


def pam(name, pixels, width=W, height=H):
    path = os.path.join(FRAMES, name + ".pam")
    with open(path, "wb") as out:
        out.write(f"P7\nWIDTH {width}\nHEIGHT {height}\nDEPTH 4\nMAXVAL 255\nTUPLTYPE RGB_ALPHA\nENDHDR\n".encode())
        out.write(bytes(channel for pixel in pixels for channel in pixel))
    return path


def scene(index, alpha, width=W, height=H):
    pixels = []
    cx, cy = 8 + index * 4 % (width - 16), 10 + (index * 3) % (height - 20)
    for y in range(height):
        for x in range(width):
            if alpha:
                inside = (x - cx) ** 2 + (y - cy) ** 2 < 64
                band = abs(y - (index * 5) % height) < 3
                a = 255 if inside else (96 if band else 0)
                pixels.append(((x * 4 + index * 20) % 256, (y * 5) % 256, 200 if inside else 40, a))
            else:
                inside = cx - 6 <= x < cx + 6 and cy - 6 <= y < cy + 6
                base = (int(127 + 120 * math.sin((x + index) / 9.0)), (y * 5) % 256, (x * 3) % 256)
                pixels.append((250, 30, 30, 255) if inside else (*base, 255))
    return pixels


def still(name, pixels, width, height, *options):
    source = pam(name, pixels, width, height)
    target = os.path.join(FRAMES, name + ".webp")
    tool("cwebp", "-quiet", *options, source, "-o", target)
    return target


def references(path):
    raw_path = os.path.join(FRAMES, os.path.basename(path) + ".rgba")
    lines = tool("anim_reference", path, raw_path).split()
    width, height, count, loop = map(int, lines[:4])
    raw = bytearray(open(raw_path, "rb").read())
    size = width * height * 4
    hashes = []
    for frame in range(count):
        picture = raw[frame * size:(frame + 1) * size]
        for at in range(0, size, 4):
            if picture[at + 3] == 0:
                picture[at:at + 4] = b"\0\0\0\0"
        hashes.append(hashlib.sha256(bytes(picture)).hexdigest())
    return width, height, loop, hashes


def info(path):
    text = tool("webpmux", "-info", path)
    loop = int(re.search(r"Loop Count\s*:\s*(\d+)", text).group(1))
    durations = [int(line.split()[6]) for line in text.splitlines() if re.match(r"\s*\d+:\s", line)]
    return loop, durations


def main():
    os.makedirs(FRAMES, exist_ok=True)
    made = []

    frames = [pam(f"key{i}", scene(i, False)) for i in range(12)]
    target = os.path.join(OUT, "lossy-keyframes.webp")
    tool("img2webp", "-lossy", "-q", "60", "-kmin", "3", "-kmax", "4", "-d", "70", *frames, "-o", target)
    made.append(target)

    frames = [pam(f"alpha{i}", scene(i, True)) for i in range(10)]
    plain = os.path.join(FRAMES, "lossless-alpha-plain.webp")
    tool("img2webp", "-lossless", "-kmin", "5", "-kmax", "8", "-d", "50", *frames, "-o", plain)
    target = os.path.join(OUT, "lossless-alpha.webp")
    tool("webpmux", "-duration", "0,3", "-duration", "10,4", "-duration", "11,5", "-duration", "1,6", plain, "-o", target)
    made.append(target)

    frames = [pam(f"mixed{i}", scene(i * 2, i % 2 == 0)) for i in range(8)]
    target = os.path.join(OUT, "mixed-loop.webp")
    tool("img2webp", "-mixed", "-loop", "3", "-d", "90", *frames, "-o", target)
    made.append(target)

    full = still("hand0", scene(0, False), W, H, "-q", "70")
    square = still("hand1", [(30, 200, 90, 160)] * (32 * 24), 32, 24, "-lossless")
    bar = still("hand2", [(240, 240, 20, 90)] * (24 * 16), 24, 16, "-lossless")
    lossy_alpha = still("hand3", [(10, 10, 220, 200 if (i // 40) % 2 else 40) for i in range(40 * 20)], 40, 20, "-q", "50", "-alpha_q", "80")
    veil = still("hand4", [(255, 255, 255, 60)] * (W * H), W, H, "-lossless")
    dot = still("hand5", [(0, 0, 0, 255)] * (8 * 8), 8, 8, "-lossless")
    assembled = os.path.join(FRAMES, "handmade-frames.webp")
    tool("webpmux", "-frame", full, "+100+0+0+0-b", "-frame", square, "+80+8+8+1+b", "-frame", bar, "+0+16+12+0+b",
         "-frame", lossy_alpha, "+120+20+24+1-b", "-frame", veil, "+60+0+0+0+b", "-frame", dot, "+40+50+36+0+b",
         "-frame", square, "+70+30+20+1+b", "-loop", "2", "-bgcolor", "255,10,20,30", "-o", assembled)
    with open(os.path.join(FRAMES, "profile.icc"), "wb") as out:
        out.write(bytes(range(64)) * 4)
    with open(os.path.join(FRAMES, "exif.bin"), "wb") as out:
        out.write(b"MM\0*\0\0\0\x08\0\0\0\0\0\0")
    with open(os.path.join(FRAMES, "xmp.xml"), "wb") as out:
        out.write(b'<x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"/></x:xmpmeta>')
    step = os.path.join(FRAMES, "handmade-icc.webp")
    tool("webpmux", "-set", "icc", os.path.join(FRAMES, "profile.icc"), assembled, "-o", step)
    step2 = os.path.join(FRAMES, "handmade-exif.webp")
    tool("webpmux", "-set", "exif", os.path.join(FRAMES, "exif.bin"), step, "-o", step2)
    target = os.path.join(OUT, "handmade-metadata.webp")
    tool("webpmux", "-set", "xmp", os.path.join(FRAMES, "xmp.xml"), step2, "-o", target)
    made.append(target)

    rows = ["fixture\twidth\theight\tloop\tdurations\tpictures"]
    for path in made:
        width, height, loop, pictures = references(path)
        mux_loop, durations = info(path)
        assert mux_loop == loop and len(durations) == len(pictures)
        rows.append("\t".join([os.path.basename(path), str(width), str(height), str(loop), ",".join(map(str, durations)), ",".join(pictures)]))
    with open(os.path.join(OUT, "references.tsv"), "w") as out:
        out.write("\n".join(rows) + "\n")


main()
