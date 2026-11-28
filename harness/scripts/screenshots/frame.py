from pathlib import Path

from PIL import Image, ImageDraw

FRAME = Path(__file__).with_name("frame.png")
SCREEN_LEFT = 60
SCREEN_TOP = 55
SCREEN_WIDTH = 1344
SCREEN_HEIGHT = 2992
SCREEN_RADIUS = 150
SUPERSAMPLE = 4

_frame = None
_mask = None


def _load():
    global _frame, _mask
    if _frame is None:
        _frame = Image.open(FRAME).convert("RGBA")
        width, height = _frame.size
        big = Image.new("L", (width * SUPERSAMPLE, height * SUPERSAMPLE), 0)
        ImageDraw.Draw(big).rounded_rectangle(
            [
                (SCREEN_LEFT - 1) * SUPERSAMPLE,
                (SCREEN_TOP - 1) * SUPERSAMPLE,
                (SCREEN_LEFT + SCREEN_WIDTH + 1) * SUPERSAMPLE - 1,
                (SCREEN_TOP + SCREEN_HEIGHT + 1) * SUPERSAMPLE - 1,
            ],
            radius=(SCREEN_RADIUS + 1) * SUPERSAMPLE,
            fill=255,
        )
        _mask = big.resize((width, height), Image.LANCZOS)
    return _frame, _mask


def framed(capture):
    frame, mask = _load()
    shot = Image.open(capture).convert("RGB")
    if shot.size != (SCREEN_WIDTH, SCREEN_HEIGHT):
        shot = shot.resize((SCREEN_WIDTH, SCREEN_HEIGHT), Image.LANCZOS)
    layer = Image.new("RGBA", frame.size, (0, 0, 0, 0))
    layer.paste(shot, (SCREEN_LEFT, SCREEN_TOP))
    layer.putalpha(mask)
    return Image.alpha_composite(layer, frame)


def write(capture, target, quality=88, frame=True):
    target = Path(target)
    target.parent.mkdir(parents=True, exist_ok=True)
    image = framed(capture) if frame else Image.open(capture).convert("RGB")
    if target.suffix == ".webp":
        image.save(target, "WEBP", quality=quality, method=6)
    else:
        image.save(target, optimize=True)
    return target
