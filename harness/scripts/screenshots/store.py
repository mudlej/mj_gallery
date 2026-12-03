#!/usr/bin/env python3
import argparse
import sys
import tomllib
from pathlib import Path

from PIL import Image, ImageDraw, ImageEnhance, ImageFilter, ImageFont

ROOT = Path(__file__).resolve().parents[3]
FONT = ROOT / "application/src/design/src/main/res/font/rubik.ttf"
TITLE_WEIGHT = "Medium"
SUBTITLE_WEIGHT = "Regular"

TITLE_TOP = 0.05
TITLE_SIZE = 0.086
TITLE_LINE = 1.14
SUBTITLE_GAP = 0.5
SUBTITLE_SIZE = 0.039
SUBTITLE_LINE = 1.3
PHONE_GAP = 0.065
PHONE_WIDTH = 0.82
BOTTOM_MARGIN = 0.035
SIDE_MARGIN = 0.07
SHADOW_BLUR = 0.028
SHADOW_DROP = 0.02
SMALL = 8
CARD_TOP_GAP = 0.06
CARD_GAP = 0.022
CARD_RADIUS = 0.035
CARD_PADDING = 0.045
LABEL_SIZE = 0.045
DETAIL_SIZE = 0.034
BADGE = 0.07


def rgb(value):
    value = value.lstrip("#")
    return tuple(int(value[index:index + 2], 16) for index in (0, 2, 4))


def background(style):
    width, height = style["width"], style["height"]
    column = Image.linear_gradient("L").resize((width, height))
    top = Image.new("RGB", (width, height), rgb(style["background_top"]))
    bottom = Image.new("RGB", (width, height), rgb(style["background_bottom"]))
    return Image.composite(bottom, top, column)


def glow(style, centre_y):
    width, height = style["width"], style["height"]
    small = Image.new("L", (width // SMALL, height // SMALL), 0)
    radius_x, radius_y = width * 0.62 / SMALL, width * 0.75 / SMALL
    centre_x, centre_y = width / 2 / SMALL, centre_y / SMALL
    ImageDraw.Draw(small).ellipse(
        [centre_x - radius_x, centre_y - radius_y, centre_x + radius_x, centre_y + radius_y],
        fill=style.get("glow_strength", 100),
    )
    small = small.filter(ImageFilter.GaussianBlur(width * 0.2 / SMALL))
    return small.resize((width, height), Image.BICUBIC)


def fitted(text, path, weight, size, limit):
    while True:
        font = ImageFont.truetype(str(path), size)
        font.set_variation_by_name(weight)
        if max(font.getlength(line) for line in text.split("\n")) <= limit or size <= 12:
            return font
        size -= 2


def centred(draw, text, font, top, width, line_height, fill):
    for line in text.split("\n"):
        draw.text((width / 2, top), line, font=font, fill=fill, anchor="ma")
        top += line_height


def boosted(image, contrast, saturation):
    alpha = image.getchannel("A")
    colours = ImageEnhance.Contrast(image.convert("RGB")).enhance(contrast)
    colours = ImageEnhance.Color(colours).enhance(saturation)
    colours.putalpha(alpha)
    return colours


def check_badge(draw, x, y, radius, fill, mark):
    draw.ellipse([x - radius, y - radius, x + radius, y + radius], fill=fill)
    points = [(x - radius * 0.45, y + radius * 0.02), (x - radius * 0.1, y + radius * 0.36), (x + radius * 0.48, y - radius * 0.32)]
    draw.line(points, fill=mark, width=max(2, round(radius * 0.22)), joint="curve")


def feature_cards(style, canvas, top):
    width, height = style["width"], style["height"]
    items = style["features"]
    left, right = width * SIDE_MARGIN, width * (1 - SIDE_MARGIN)
    top += width * CARD_TOP_GAP
    gap = width * CARD_GAP
    card = (height * (1 - BOTTOM_MARGIN) - top - gap * (len(items) - 1)) / len(items)
    layer = Image.new("RGBA", canvas.size, (0, 0, 0, 0))
    shapes = ImageDraw.Draw(layer)
    fill = rgb(style.get("card_color", "#FFFFFF")) + (style.get("card_alpha", 190),)
    for index in range(len(items)):
        y = top + index * (card + gap)
        shapes.rounded_rectangle([left, y, right, y + card], radius=width * CARD_RADIUS, fill=fill)
    canvas = Image.alpha_composite(canvas.convert("RGBA"), layer).convert("RGB")
    draw = ImageDraw.Draw(canvas)
    padding = width * CARD_PADDING
    radius = width * BADGE / 2
    text_left = left + padding + radius * 2 + padding * 0.7
    limit = right - padding - text_left
    label_font = fitted("\n".join(item[0] for item in items), FONT, TITLE_WEIGHT, round(width * LABEL_SIZE), limit)
    detail_font = fitted("\n".join(item[1] for item in items), FONT, SUBTITLE_WEIGHT, round(width * DETAIL_SIZE), limit)
    block = label_font.size * 1.25 + detail_font.size * 1.2
    for index, (label, detail) in enumerate(items):
        y = top + index * (card + gap)
        middle = y + card / 2
        check_badge(draw, left + padding + radius, middle, radius, rgb(style["title_color"]), rgb(style.get("badge_mark", "#FFFFFF")))
        draw.text((text_left, middle - block / 2), label, font=label_font, fill=rgb(style["title_color"]))
        draw.text((text_left, middle - block / 2 + label_font.size * 1.25), detail, font=detail_font,
                  fill=rgb(style["subtitle_color"]))
    return canvas


def place_phone(canvas, phone, position, colour, strength, drop, blur):
    left, top = position
    shadow = Image.new("L", canvas.size, 0)
    shadow.paste(phone.getchannel("A").point(lambda value: value * strength // 255), (left, top + drop))
    shadow = shadow.filter(ImageFilter.GaussianBlur(blur))
    canvas = Image.composite(Image.new("RGB", canvas.size, colour), canvas, shadow)
    canvas.paste(phone, (left, top), phone)
    return canvas


def compose(style, source):
    width, height = style["width"], style["height"]
    limit = width * (1 - 2 * SIDE_MARGIN)
    canvas = background(style)

    title, subtitle = style["title"], style.get("subtitle", "")
    title_font = fitted(title, FONT, style.get("title_weight", TITLE_WEIGHT), round(width * TITLE_SIZE), limit)
    subtitle_font = fitted(subtitle, FONT, style.get("subtitle_weight", SUBTITLE_WEIGHT), round(width * SUBTITLE_SIZE), limit)
    title_top = height * TITLE_TOP
    title_line = title_font.size * TITLE_LINE
    subtitle_line = subtitle_font.size * SUBTITLE_LINE
    subtitle_top = title_top + title_line * len(title.split("\n")) + subtitle_font.size * SUBTITLE_GAP
    bottom = subtitle_top + (subtitle_line * len(subtitle.split("\n")) if subtitle else 0)

    if "features" in style:
        draw = ImageDraw.Draw(canvas)
        centred(draw, title, title_font, title_top, width, title_line, rgb(style["title_color"]))
        if subtitle:
            centred(draw, subtitle, subtitle_font, subtitle_top, width, subtitle_line, rgb(style["subtitle_color"]))
        return feature_cards(style, canvas, bottom)

    phone = boosted(Image.open(source).convert("RGBA"), style.get("contrast", 1), style.get("saturation", 1))
    top = round(bottom + width * PHONE_GAP)
    room = height * (1 - BOTTOM_MARGIN) - top
    scale = min(width * PHONE_WIDTH / phone.width, room / phone.height)
    phone = phone.resize((round(phone.width * scale), round(phone.height * scale)), Image.LANCZOS)
    left = (width - phone.width) // 2

    if style.get("glow"):
        light = Image.new("RGB", (width, height), rgb(style["glow"]))
        canvas = Image.composite(light, canvas, glow(style, top + phone.height * 0.45))
    draw = ImageDraw.Draw(canvas)
    centred(draw, title, title_font, title_top, width, title_line, rgb(style["title_color"]))
    if subtitle:
        centred(draw, subtitle, subtitle_font, subtitle_top, width, subtitle_line, rgb(style["subtitle_color"]))

    return place_phone(canvas, phone, (left, top), rgb(style.get("shadow", "#000000")),
                       style.get("shadow_strength", 110), round(width * SHADOW_DROP), width * SHADOW_BLUR)


def options(description):
    parser = argparse.ArgumentParser(description=description)
    parser.add_argument("--from", dest="source", type=Path, default=ROOT / "assets/screenshots/store",
                        help="folder of the themed screenshots that tour.py writes for the store scene")
    parser.add_argument("--out", type=Path, default=ROOT / "fastlane/metadata/android/en-US/images/phoneScreenshots",
                        help="folder the store uploads, its other PNG files are removed on a full run; the feature "
                             "graphic goes next to it")
    parser.add_argument("--slides", type=Path, default=Path(__file__).with_name("store.toml"))
    parser.add_argument("--only", help="comma separated screenshot names, feature for the feature graphic")
    return parser


def wanted_names(arguments):
    return set(arguments.only.split(",")) if arguments.only else None


def main():
    arguments = options("Composes the store screenshots from the framed screenshots.").parse_args()
    style = tomllib.loads(arguments.slides.read_text())
    wanted = wanted_names(arguments)
    arguments.out.mkdir(parents=True, exist_ok=True)
    missing = []
    written = set()
    for number, slide in enumerate(style["slide"], start=1):
        name = slide.get("shot", "features")
        if wanted and name not in wanted:
            continue
        source = arguments.source / f"{name}.webp"
        if "shot" in slide and not source.exists():
            missing.append(source.name)
            continue
        target = arguments.out / f"{number:02d}_{name}.png"
        compose({**style, **slide}, source).convert("RGB").save(target, optimize=True)
        written.add(target.name)
        print(f"wrote {target.relative_to(ROOT) if target.is_relative_to(ROOT) else target}"
              f"  {target.stat().st_size // 1024} KB")
    if missing:
        print("missing: " + ", ".join(missing))
    elif not wanted:
        for stale in arguments.out.glob("*.png"):
            if stale.name not in written:
                stale.unlink()
                print(f"removed {stale.name}")
    return 1 if missing else 0


if __name__ == "__main__":
    sys.exit(main())
