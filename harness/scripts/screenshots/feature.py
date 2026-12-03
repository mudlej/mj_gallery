#!/usr/bin/env python3
import argparse
import tomllib
from pathlib import Path

from PIL import Image, ImageDraw

from store import FONT, ROOT, background, boosted, fitted, place_phone, rgb

IMAGES = ROOT / "fastlane/metadata/android/en-US/images"
LEFT = 64
ICON_SIZE = 132
ICON_TOP = 92
ICON_INSET = 8
TEXT_TOP = 250
TEXT_WIDTH = 0.43
TITLE_SIZE = 64
SUBTITLE_SIZE = 27
TITLE_GAP = 1.3
SUBTITLE_LINE = 1.35
SHADOW_DROP = 10
SHADOW_BLUR = 14


def compose(style, shots, icon):
    width, height = style["width"], style["height"]
    canvas = background(style)
    phone_width = round(width * style["phone_width"])
    for spot in sorted(style["phone"], key=lambda spot: spot["top"], reverse=True):
        phone = boosted(Image.open(shots / f"{spot['shot']}.webp").convert("RGBA"), style["contrast"],
                        style["saturation"])
        phone = phone.resize((phone_width, round(phone.height * phone_width / phone.width)), Image.LANCZOS)
        position = (round(width * spot["centre"] - phone.width / 2), round(height * spot["top"]))
        canvas = place_phone(canvas, phone, position, rgb(style["shadow"]), style["shadow_strength"], SHADOW_DROP,
                             SHADOW_BLUR)
    mark = Image.open(icon).convert("RGBA").resize((ICON_SIZE, ICON_SIZE), Image.LANCZOS)
    canvas.paste(mark, (LEFT - ICON_INSET, ICON_TOP), mark)
    draw = ImageDraw.Draw(canvas)
    limit = width * TEXT_WIDTH - LEFT
    title_font = fitted(style["title"], FONT, "SemiBold", TITLE_SIZE, limit)
    subtitle_font = fitted(style["subtitle"], FONT, "Regular", SUBTITLE_SIZE, limit)
    draw.text((LEFT, TEXT_TOP), style["title"], font=title_font, fill=rgb(style["title_color"]))
    y = TEXT_TOP + title_font.size * TITLE_GAP
    for line in style["subtitle"].split("\n"):
        draw.text((LEFT, y), line, font=subtitle_font, fill=rgb(style["subtitle_color"]))
        y += subtitle_font.size * SUBTITLE_LINE
    return canvas


def main():
    parser = argparse.ArgumentParser(description="Composes the 1024x500 store feature graphic from the framed "
                                                 "store screenshots and the app icon.")
    parser.add_argument("--from", dest="source", type=Path, default=ROOT / "assets/screenshots/store",
                        help="folder of the themed screenshots that tour.py writes for the store scene")
    parser.add_argument("--out", type=Path, default=IMAGES / "featureGraphic.png")
    parser.add_argument("--slides", type=Path, default=Path(__file__).with_name("store.toml"))
    arguments = parser.parse_args()
    style = tomllib.loads(arguments.slides.read_text())["feature"]
    image = compose(style, arguments.source, IMAGES / "icon.png")
    arguments.out.parent.mkdir(parents=True, exist_ok=True)
    image.save(arguments.out, optimize=True)
    print(f"wrote {arguments.out}  {arguments.out.stat().st_size // 1024} KB")


if __name__ == "__main__":
    main()
