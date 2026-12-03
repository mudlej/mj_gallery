#!/usr/bin/env python3
import sys
import tomllib
from pathlib import Path

from PIL import Image, ImageDraw

from store import FONT, ROOT, background, boosted, fitted, options, place_phone, rgb, wanted_names

ICON = ROOT / "fastlane/metadata/android/en-US/images/icon.png"
NAME = "feature"
FILE_NAME = "featureGraphic.png"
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
    arguments = options(f"Composes the 1024x500 store feature graphic, {FILE_NAME} next to the --out folder, from "
                        "the framed store screenshots and the app icon.").parse_args()
    wanted = wanted_names(arguments)
    if wanted and NAME not in wanted:
        return 0
    style = tomllib.loads(arguments.slides.read_text())["feature"]
    missing = [f"{spot['shot']}.webp" for spot in style["phone"]
               if not (arguments.source / f"{spot['shot']}.webp").exists()]
    if missing:
        print("missing: " + ", ".join(missing))
        return 1
    target = arguments.out.parent / FILE_NAME
    target.parent.mkdir(parents=True, exist_ok=True)
    compose(style, arguments.source, ICON).save(target, optimize=True)
    shown = target.relative_to(ROOT) if target.is_relative_to(ROOT) else target
    print(f"wrote {shown}  {target.stat().st_size // 1024} KB")
    return 0


if __name__ == "__main__":
    sys.exit(main())
