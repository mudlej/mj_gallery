from __future__ import annotations

import hashlib
import struct
from dataclasses import dataclass
from pathlib import Path

from release_build import DEFAULT_LOCALE, METADATA

PLAY_LANGUAGES = frozenset("""
af am ar az-AZ be bg bn-BD ca cs-CZ da-DK de-DE el-GR en-AU en-CA en-GB en-IN en-SG en-US en-ZA es-419 es-ES
es-US et eu-ES fa fa-AE fa-AF fa-IR fi-FI fil fr-CA fr-FR gl-ES gu hi-IN hr hu-HU hy-AM id is-IS it-IT iw-IL
ja-JP ka-GE kk km-KH kn-IN ko-KR ky-KG lo-LA lt lv mk-MK ml-IN mn-MN mr-IN ms ms-MY my-MM ne-NP nl-NL no-NO pa
pl-PL pt-BR pt-PT rm ro ru-RU si-LK sk sl sq sr sv-SE sw ta-IN te-IN th tr-TR uk ur vi zh-CN zh-HK zh-TW zu
""".split())
LISTING_LIMITS = {"title.txt": 30, "short_description.txt": 80, "full_description.txt": 4000}
PHONE_SCREENSHOTS = "phoneScreenshots"
FEATURE_GRAPHIC = "featureGraphic"
FEATURE_GRAPHIC_FILES = ("featureGraphic.png", "feature_graphic.png")
ICON = "icon"
ICON_SIDE = 512
MINIMUM_COUNT = 2
MAXIMUM_COUNT = 8
MINIMUM_SIDE = 320
MAXIMUM_SIDE = 3840
PNG_SIGNATURE = b"\x89PNG\r\n\x1a\n"
PNG_ALPHA_COLOR_TYPES = (4, 6)
JPEG_FRAMES = {0xC0, 0xC1, 0xC2, 0xC3, 0xC5, 0xC6, 0xC7, 0xC9, 0xCA, 0xCB, 0xCD, 0xCE, 0xCF}


@dataclass(frozen=True)
class Listing:
    language: str
    title: str
    short: str
    full: str


def locales(metadata: Path = METADATA) -> list[Path]:
    return sorted(path for path in metadata.iterdir() if path.is_dir())


def listing_texts(directory: Path, metadata: Path) -> dict[str, str]:
    texts = {name: (directory / name).read_text(encoding="utf-8").strip()
             for name in LISTING_LIMITS if (directory / name).is_file()}
    default_title = metadata / DEFAULT_LOCALE / "title.txt"
    if "title.txt" not in texts and len(texts) == len(LISTING_LIMITS) - 1 and default_title.is_file():
        texts["title.txt"] = default_title.read_text(encoding="utf-8").strip()
    return texts


def store_listings(metadata: Path = METADATA) -> list[Listing]:
    listings = []
    for directory in locales(metadata):
        texts = listing_texts(directory, metadata)
        if len(texts) == len(LISTING_LIMITS):
            listings.append(Listing(directory.name, texts["title.txt"], texts["short_description.txt"],
                                    texts["full_description.txt"]))
    return listings


def listing_problems(metadata: Path = METADATA) -> list[str]:
    problems = []
    for directory in locales(metadata):
        if directory.name not in PLAY_LANGUAGES:
            problems.append(f"fastlane/metadata/android/{directory.name} is not a Play language code such as de-DE")
        present = [name for name in LISTING_LIMITS if (directory / name).is_file()]
        if present and len(listing_texts(directory, metadata)) != len(LISTING_LIMITS):
            problems.append(f"{directory.name} has only {', '.join(present)}, a Play listing needs "
                            f"short_description.txt and full_description.txt, and title.txt unless "
                            f"{DEFAULT_LOCALE} has one")
        for name in present:
            text = (directory / name).read_text(encoding="utf-8").strip()
            if not text or len(text) > LISTING_LIMITS[name]:
                problems.append(f"{directory.name} {name} is {len(text)} characters, Play allows 1 to "
                                f"{LISTING_LIMITS[name]}")
    listed = {listing.language for listing in store_listings(metadata)} | {DEFAULT_LOCALE}
    problems += screenshot_problems(metadata, listed)
    for path in filter(None, map(icon_path, locales(metadata))):
        problems += icon_problems(path)
    return problems


def update_listings(edit, metadata: Path = METADATA, apply: bool = True) -> list[str]:
    done, unlisted = [], set()
    for listing in store_listings(metadata):
        current = edit.listing(listing.language)
        if current is None and not apply:
            unlisted.add(listing.language)
        current = current or {}
        if (current.get("title"), current.get("shortDescription"), current.get("fullDescription")) != \
                (listing.title, listing.short, listing.full):
            if apply:
                edit.set_listing(listing.language, listing.title, listing.short, listing.full)
            done.append(f"{'updated' if apply else 'would update'} the {listing.language} store texts")
    for directory in locales(metadata):
        for kind, paths in ((PHONE_SCREENSHOTS, screenshot_paths(directory)),
                            (FEATURE_GRAPHIC, [path for path in [feature_graphic_path(directory)] if path]),
                            (ICON, [path for path in [icon_path(directory)] if path])):
            if not paths:
                continue
            uploaded = [] if directory.name in unlisted else edit.images(directory.name, kind)
            if changed(paths, uploaded):
                if apply:
                    edit.replace_images(directory.name, kind, paths)
                done.append(f"{'replaced' if apply else 'would replace'} the {directory.name} {kind} "
                            f"with {len(paths)} file(s)")
    return done


def screenshot_paths(directory: Path) -> list[Path]:
    folder = directory / "images" / PHONE_SCREENSHOTS
    if not folder.is_dir():
        return []
    return sorted(path for path in folder.iterdir() if path.is_file() and not path.name.startswith("."))


def image_size(data: bytes) -> tuple[str, int, int, bool]:
    if data.startswith(PNG_SIGNATURE) and data[12:16] == b"IHDR":
        width, height, _, color_type = struct.unpack(">IIBB", data[16:26])
        return "png", width, height, color_type in PNG_ALPHA_COLOR_TYPES or png_chunk(data, b"tRNS")
    if data[:2] == b"\xff\xd8":
        index = 2
        while index + 9 < len(data):
            if data[index] != 0xFF:
                index += 1
                continue
            marker = data[index + 1]
            length = struct.unpack(">H", data[index + 2:index + 4])[0]
            if marker in JPEG_FRAMES:
                height, width = struct.unpack(">HH", data[index + 5:index + 9])
                return "jpeg", width, height, False
            index += 2 + length
    raise ValueError("not a PNG or JPEG image")


def png_chunk(data: bytes, wanted: bytes) -> bool:
    index = len(PNG_SIGNATURE)
    while index + 8 <= len(data):
        length, kind = struct.unpack(">I4s", data[index:index + 8])
        if kind == wanted:
            return True
        if kind in (b"IDAT", b"IEND"):
            return False
        index += 12 + length
    return False


def image_problems(path: Path) -> list[str]:
    where = f"{path.parent.parent.parent.name} {path.name}"
    try:
        kind, width, height, alpha = image_size(path.read_bytes()[:1 << 20])
    except (ValueError, struct.error) as error:
        return [f"{where}: {error}, Play takes PNG or JPEG"]
    problems = []
    if alpha:
        problems.append(f"{where}: has transparency, Play takes PNG without an alpha channel")
    if min(width, height) < MINIMUM_SIDE or max(width, height) > MAXIMUM_SIDE:
        problems.append(f"{where}: is {width}x{height}, Play wants each side from {MINIMUM_SIDE} to {MAXIMUM_SIDE}")
    if max(width, height) > 2 * min(width, height):
        problems.append(f"{where}: is {width}x{height}, Play wants the long side at most twice the short one")
    return problems


def screenshot_problems(metadata: Path, listing_languages: set[str]) -> list[str]:
    problems = []
    for directory in locales(metadata):
        paths = screenshot_paths(directory)
        if not paths:
            continue
        if directory.name not in listing_languages:
            problems.append(f"{directory.name} has phone screenshots but no store listing to show them in")
        if not MINIMUM_COUNT <= len(paths) <= MAXIMUM_COUNT:
            problems.append(f"{directory.name} has {len(paths)} phone screenshots, Play takes {MINIMUM_COUNT} to "
                            f"{MAXIMUM_COUNT}")
        for path in paths:
            problems += image_problems(path)
    return problems


def feature_graphic_path(directory: Path) -> Path | None:
    return next((directory / "images" / name for name in FEATURE_GRAPHIC_FILES
                 if (directory / "images" / name).is_file()), None)


def icon_path(directory: Path) -> Path | None:
    path = directory / "images" / "icon.png"
    return path if path.is_file() else None


def icon_problems(path: Path) -> list[str]:
    where = f"{path.parent.parent.name} {path.name}"
    try:
        kind, width, height, alpha = image_size(path.read_bytes()[:1 << 20])
    except (ValueError, struct.error) as error:
        return [f"{where}: {error}"]
    problems = []
    if kind != "png" or (width, height) != (ICON_SIDE, ICON_SIDE):
        problems.append(f"{where}: is a {width}x{height} {kind}, Play wants a {ICON_SIDE}x{ICON_SIDE} PNG")
    if alpha:
        problems.append(f"{where}: has transparency, which Play shows as black: use a full square without an "
                        f"alpha channel, Play rounds the corners itself")
    return problems


def sha256(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def changed(paths: list[Path], uploaded: list[dict]) -> bool:
    return [sha256(path) for path in paths] != [image.get("sha256") for image in uploaded]
