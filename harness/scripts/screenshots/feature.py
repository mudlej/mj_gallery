#!/usr/bin/env python3
import argparse
from pathlib import Path

from PIL import Image, ImageDraw, ImageFilter

from store import FONT, ROOT, boosted, fitted, rgb

WIDTH, HEIGHT = 1024, 500
TOP, BOTTOM = "#F3F8EC", "#D6EACB"
TITLE_COLOR, SUBTITLE_COLOR = "#184634", "#3C6250"
PHONES = (("timeline", 0.54, 0.24), ("albums", 0.71, 0.11), ("editor_markup", 0.88, 0.24))
PHONE_WIDTH = 0.2


def background():
    column = Image.linear_gradient("L").resize((WIDTH, HEIGHT))
    return Image.composite(Image.new("RGB", (WIDTH, HEIGHT), rgb(BOTTOM)),
                           Image.new("RGB", (WIDTH, HEIGHT), rgb(TOP)), column)


def place(canvas, phone, centre_x, top):
    left = round(WIDTH * centre_x - phone.width / 2)
    shadow = Image.new("L", canvas.size, 0)
    shadow.paste(phone.getchannel("A").point(lambda value: value * 90 // 255), (left, top + 10))
    shadow = shadow.filter(ImageFilter.GaussianBlur(14))
    canvas = Image.composite(Image.new("RGB", canvas.size, rgb("#1B3A2C")), canvas, shadow)
    canvas.paste(phone, (left, top), phone)
    return canvas


def compose(shots, icon, title, subtitle):
    canvas = background()
    width = round(WIDTH * PHONE_WIDTH)
    for name, centre_x, top in sorted(PHONES, key=lambda phone: phone[2], reverse=True):
        phone = boosted(Image.open(shots / f"{name}.webp").convert("RGBA"), 1.04, 1.06)
        phone = phone.resize((width, round(phone.height * width / phone.width)), Image.LANCZOS)
        canvas = place(canvas, phone, centre_x, round(HEIGHT * top))
    mark = Image.open(icon).convert("RGBA").resize((132, 132), Image.LANCZOS)
    left = 64
    canvas.paste(mark, (left - 8, 92), mark)
    draw = ImageDraw.Draw(canvas)
    limit = WIDTH * 0.43 - left
    title_font = fitted(title, FONT, "SemiBold", 64, limit)
    subtitle_font = fitted(subtitle, FONT, "Regular", 27, limit)
    draw.text((left, 250), title, font=title_font, fill=rgb(TITLE_COLOR))
    y = 250 + title_font.size * 1.3
    for line in subtitle.split("\n"):
        draw.text((left, y), line, font=subtitle_font, fill=rgb(SUBTITLE_COLOR))
        y += subtitle_font.size * 1.35
    return canvas


def main():
    parser = argparse.ArgumentParser(description="Composes the 1024x500 store feature graphic from the framed "
                                                 "store screenshots and the app icon.")
    parser.add_argument("--from", dest="source", type=Path, default=ROOT / "assets/screenshots/store",
                        help="folder of the themed screenshots that tour.py writes for the store scene")
    parser.add_argument("--out", type=Path,
                        default=ROOT / "fastlane/metadata/android/en-US/images/featureGraphic.png")
    parser.add_argument("--title", default="MJ Gallery")
    parser.add_argument("--subtitle", default="A private, fast gallery\nfor your photos and videos")
    arguments = parser.parse_args()
    image = compose(arguments.source, ROOT / "fastlane/metadata/android/en-US/images/icon.png",
                    arguments.title, arguments.subtitle)
    arguments.out.parent.mkdir(parents=True, exist_ok=True)
    image.save(arguments.out, optimize=True)
    print(f"wrote {arguments.out}  {arguments.out.stat().st_size // 1024} KB")


if __name__ == "__main__":
    main()
