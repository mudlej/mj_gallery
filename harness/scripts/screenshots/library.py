#!/usr/bin/env python3
import argparse
import json
import os
import subprocess
import sys
import urllib.request
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta
from pathlib import Path

from PIL import Image

SOURCE = "https://picsum.photos"
LONG_EDGE = 2400
VIDEO_SECONDS = 12
VIDEO_PHOTO = "896"
STORY_YEARS = 1

CAMERA_RECENT = [
    ("1039", 0, True), ("1015", 0, False), ("1080", 0, False),
    ("1036", 1, False), ("896", 1, False), ("152", 1, True), ("1016", 1, False), ("110", 1, False),
    ("167", 3, True), ("1043", 3, False), ("1050", 3, False), ("1051", 5, False), ("1018", 5, True), ("29", 5, False),
    ("902", 8, False), ("906", 8, True), ("916", 8, False), ("918", 11, False), ("984", 14, False), ("431", 14, True),
    ("1003", 14, True), ("433", 14, False), ("1067", 14, False), ("857", 18, False), ("575", 18, False),
    ("564", 18, True), ("49", 22, False), ("1040", 22, False),
]
CAMERA_MEMORIES = [
    ("507", 0, 1, 0), ("509", 0, 3, 1), ("870", 0, 6, 0),
    ("1057", 1, 0, 0), ("961", 1, 0, 0), ("1037", 1, 0, 0), ("1044", 1, 0, 0), ("1041", 1, 0, 0),
    ("901", 2, 0, 0), ("1022", 2, 0, 0), ("724", 2, 0, 0), ("974", 3, 0, 0),
]
CAMERA_EARLIER = [("1062", 1, 2, 14)]
ALBUMS = {
    "Animals": ["593", "582", "718", "1074", "1024", "659", "237"],
    "Autumn": ["553", "301", "776"],
    "Coast": ["397", "1065", "1061", "1056"],
    "Flowers": ["696", "701", "976", "360", "798", "306", "82", "940", "977", "704"],
    "Food": ["429", "292", "488", "493", "766", "999", "102", "835", "674"],
    "Mountains": ["434", "450", "482"],
    "Night sky": ["903", "981", "683"],
    "Old towns": ["799", "369", "419", "322", "323"],
    "Travel/Iceland": ["511", "1035"],
    "Travel/San Francisco": ["392", "693", "864"],
    "Travel/New York": ["249", "1029", "376"],
    "Wallpapers": ["1069", "905", "888"],
}
COMMONS = "https://commons.wikimedia.org/wiki/File:"
NEWEST = {
    "name": "Baby_Daisy_my_granddaughter_in_bed._Sunny_afternoon.jpg",
    "download": "https://thumb.wikimedia.org/wikipedia/commons/thumb/0/08/"
                "Baby_Daisy_my_granddaughter_in_bed._Sunny_afternoon.jpg/3840px-"
                "Baby_Daisy_my_granddaughter_in_bed._Sunny_afternoon.jpg",
    "author": "Sabalo22",
    "license": "CC0",
    "crop": (0.04, 0.0, 0.68, 1.0),
}
AGENT = "MJ-Gallery-screenshots/1.0"


def catalogue():
    items = {}
    for page in range(1, 12):
        with urllib.request.urlopen(f"{SOURCE}/v2/list?page={page}&limit=100", timeout=60) as response:
            for item in json.load(response):
                items[item["id"]] = item
    return items


def size(item, portrait):
    width, height = item["width"], item["height"]
    if portrait and width > height:
        width, height = round(height * 3 / 4), height
    scale = LONG_EDGE / max(width, height)
    return round(width * scale), round(height * scale)


def picsum(item, portrait):
    width, height = size(item, portrait)
    return f"{SOURCE}/id/{item['id']}/{width}/{height}"


def fetch(url, target, when, crop=None):
    request = urllib.request.Request(url, headers={"User-Agent": AGENT})
    with urllib.request.urlopen(request, timeout=120) as response:
        raw = response.read()
    target.parent.mkdir(parents=True, exist_ok=True)
    partial = target.with_suffix(".part")
    partial.write_bytes(raw)
    stamp = when.strftime("%Y:%m:%d %H:%M:%S")
    exif = Image.Exif()
    exif[0x0132] = stamp
    exif[0x8769] = {0x9003: stamp, 0x9004: stamp}
    with Image.open(partial) as image:
        image = image.convert("RGB")
        if crop:
            image = image.crop(tuple(round(edge * (image.width, image.height)[index % 2]) for index, edge in enumerate(crop)))
        image.thumbnail((LONG_EDGE, LONG_EDGE), Image.LANCZOS)
        image.save(target, "JPEG", quality=92, exif=exif)
    partial.unlink()
    os.utime(target, (when.timestamp(), when.timestamp()))
    return target


def video(photo, target, when):
    subprocess.run([
        "ffmpeg", "-hide_banner", "-loglevel", "error", "-y", "-loop", "1", "-i", str(photo),
        "-f", "lavfi", "-i", f"anullsrc=r=44100:cl=stereo:d={VIDEO_SECONDS}",
        "-filter_complex",
        f"[0:v]scale=3840:-2,crop=2880:1620:'(in_w-2880)*t/{VIDEO_SECONDS}':'(in_h-1620)/2',"
        "scale=1920:1080,format=yuv420p[v]",
        "-map", "[v]", "-map", "1:a", "-t", str(VIDEO_SECONDS), "-r", "30",
        "-c:v", "libx264", "-preset", "medium", "-crf", "20", "-c:a", "aac", "-b:a", "96k",
        "-metadata", "creation_time=" + when.strftime("%Y-%m-%dT%H:%M:%S.000000Z"), str(target),
    ], check=True)
    os.utime(target, (when.timestamp(), when.timestamp()))


def plan(today):
    jobs = []
    for index, (photo, days, portrait) in enumerate(CAMERA_RECENT):
        when = today - timedelta(days=days, minutes=index * 23)
        jobs.append((photo, portrait, Path("Camera") / when.strftime("IMG_%Y%m%d_%H%M%S.jpg"), when))
    for index, (photo, years, months, days) in enumerate(CAMERA_MEMORIES):
        month = today.month - months
        year = today.year - years - (1 if month < 1 else 0)
        when = today.replace(year=year, month=(month - 1) % 12 + 1, day=min(today.day, 28)) - timedelta(days=days, minutes=index * 20)
        jobs.append((photo, years == STORY_YEARS, Path("Camera") / when.strftime("IMG_%Y%m%d_%H%M%S.jpg"), when))
    for photo, years, months, day in CAMERA_EARLIER:
        month = today.month - months
        when = today.replace(year=today.year - years - (1 if month < 1 else 0), month=(month - 1) % 12 + 1, day=day,
                             hour=16, minute=20)
        jobs.append((photo, False, Path("Camera") / when.strftime("IMG_%Y%m%d_%H%M%S.jpg"), when))
    for album_index, (album, photos) in enumerate(ALBUMS.items()):
        for index, photo in enumerate(photos):
            when = today - timedelta(days=45 + album_index * 40 + index // 3 * 4, minutes=index * 17)
            jobs.append((photo, index % 3 == 0, Path(album) / when.strftime("IMG_%Y%m%d_%H%M%S.jpg"), when))
    return jobs


def main():
    parser = argparse.ArgumentParser(description="Builds the demo library for the screenshots from Unsplash photos.")
    parser.add_argument("--out", type=Path, required=True, help="empty or missing folder for the library")
    parser.add_argument("--date", type=datetime.fromisoformat, default=datetime.now(),
                        help="the emulator's date, YYYY-MM-DD, when it differs from this computer's")
    arguments = parser.parse_args()
    if arguments.out.exists() and any(arguments.out.iterdir()):
        parser.error(f"{arguments.out} is not empty")

    items = catalogue()
    today = arguments.date.replace(hour=11, minute=0, second=0, microsecond=0)
    jobs = plan(today)
    with ThreadPoolExecutor(8) as pool:
        written = list(pool.map(lambda job: fetch(picsum(items[job[0]], job[1]), arguments.out / job[2], job[3]), jobs))
    newest = today + timedelta(minutes=45)
    written.append(fetch(NEWEST["download"], arguments.out / "Camera" / newest.strftime("IMG_%Y%m%d_%H%M%S.jpg"), newest,
                         NEWEST["crop"]))
    clip_time = today - timedelta(days=1, hours=3)
    clip = arguments.out / "Camera" / clip_time.strftime("VID_%Y%m%d_%H%M%S.mp4")
    source = next(path for job, path in zip(jobs, written) if job[0] == VIDEO_PHOTO)
    video(source, clip, clip_time)

    used = sorted({job[0] for job in jobs}, key=int)
    lines = ["Photos from Unsplash (https://unsplash.com/license), served by Lorem Picsum.", ""]
    lines += [f"- {items[photo]['author']}: {items[photo]['url']}" for photo in used]
    lines += ["", "From Wikimedia Commons:", "",
              f"- {NEWEST['author']} ({NEWEST['license']}): {COMMONS}{NEWEST['name']}"]
    (arguments.out / "CREDITS.txt").write_text("\n".join(lines) + "\n")
    print(f"{len(written)} photos and 1 video in {arguments.out}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
