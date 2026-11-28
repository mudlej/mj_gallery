import math
import tomllib
from dataclasses import dataclass
from pathlib import Path
from typing import Callable

STORE_SLIDES = Path(__file__).with_name("store.toml")
FOLDERS = ("Pictures",)
STORY = "1 year ago"
STORY_STEPS = 2
CAPTION = "Little kitty"
CAPTION_AT = (0.3, 0.88)
TEXT_CORNER = (199, 54)
TEXT_GROWTH = (249, 72)
NOSE = (0.686, 0.375)
FACE_ACROSS = (-0.486, 0.874)
WHISKER_START = (0.045, 0.065)
WHISKER_LENGTH = 0.15
WHISKER_ROWS = (-0.028, 0.0, 0.028)
WHISKER_FAN = 2.2
HAT = ((0.215, 0.116), (0.407, 0.362), (0.513, 0.158))
HAT_STRIPES = (0.35, 0.65)
POMPOM = 0.032
HEARTS = ((0.9, 0.56, 0.05), (0.95, 0.76, 0.03))
SPARKLES = ((0.1, 0.45, 0.04), (0.2, 0.6, 0.025), (0.08, 0.08, 0.03))
LOOK = "Warm"
VIDEO_PLAY_SECONDS = 3
WHEEL_DRAG = 0.15
WHEEL_SHIFT = 238
WHEEL_ROLLS = (("Day", 2),)
WHEEL_STEP = 76
TRIM_START = 0.18
TRIM_END = 0.16


@dataclass
class Step:
    name: str
    run: Callable


STEPS = []


def scene(name):
    def register(function):
        STEPS.append(Step(name, function))
        return function
    return register


@scene("timeline")
def timeline(t):
    t.home("Timeline")
    t.shot("timeline")


@scene("albums")
def albums(t):
    t.home("Albums")
    t.shot("albums")


@scene("folders")
def folders(t):
    t.home("Folders")
    for folder in FOLDERS:
        t.d.tap(starts=f"Folder {folder},", settle=1.5)
    t.wait_settled()
    t.shot("folders")


@scene("memories")
def memories(t):
    t.home("Memories")
    t.shot("memories")


@scene("memory_story")
def memory_story(t):
    t.home("Memories")
    t.d.tap(starts=STORY, settle=2.0)
    t.d.find(id="memory-story", timeout=20)
    for _ in range(STORY_STEPS):
        t.d.tap(desc="Next", settle=1.0)
    t.d.tap(desc="Pause", settle=1.0)
    t.shot("memory_story")


@scene("date_wheel")
def date_wheel(t):
    t.home("Timeline")
    scrubber = t.d.find(desc="Timeline date scrubber")
    x = scrubber.right - 56
    top = scrubber.top + 66
    target = round(top + (scrubber.height - 240) * WHEEL_DRAG)
    steps = [f"input motionevent DOWN {x} {top}"]
    steps += [f"input motionevent MOVE {x} {top + (target - top) * k // 8}" for k in range(1, 9)]
    steps.append("sleep 0.4")
    steps += [f"input motionevent MOVE {x - shift} {target}" for shift in (60, 150, WHEEL_SHIFT)]
    steps += ["sleep 0.8", f"input motionevent UP {x - WHEEL_SHIFT} {target}"]
    t.d.shell("; ".join(steps))
    t.d.forget()
    t.d.find(desc="Close date wheels")
    for column, stops in WHEEL_ROLLS:
        wheel = t.d.find(desc=column)
        x, y = wheel.center
        end = y - stops * WHEEL_STEP
        steps = [f"input motionevent DOWN {x} {y}"]
        steps += [f"input motionevent MOVE {x} {y + (end - y) * k // 10}" for k in range(1, 11)]
        steps += [f"input motionevent MOVE {x} {end}"] * 2 + [f"input motionevent UP {x} {end}"]
        t.d.shell("; ".join(steps))
        t.d.forget()
        t.d.wait(1.5)
    t.wait_settled()
    t.shot("date_wheel")


@scene("settings")
def settings(t):
    t.settings()
    t.shot("settings")


@scene("viewer")
def viewer(t):
    t.open_photo()
    t.reveal(desc="Close viewer")
    t.shot("viewer")


@scene("details")
def details(t):
    t.open_photo()
    t.reveal(desc="Details")
    t.d.tap(desc="Details", settle=1.5)
    t.d.find(text="Details")
    t.shot("details")


@scene("video")
def video(t):
    t.open_video()
    t.d.tap(desc="Play", settle=VIDEO_PLAY_SECONDS)
    if not t.d.exists(desc="Pause"):
        t.d.tap(t.d.width / 2, t.d.height / 2, settle=0.6)
    t.d.tap(desc="Pause", settle=1.0)
    t.shot("video")


@scene("video_editor")
def video_editor(t):
    t.open_video()
    t.reveal(desc="Edit")
    t.d.tap(desc="Edit", settle=2.5)
    t.d.find(id="editor", timeout=20)
    t.wait_settled()
    width = t.d.find(id="editor-timeline-strip").width
    for tag, share in (("editor-trim-start-slider", TRIM_START), ("editor-trim-end-slider", -TRIM_END)):
        x, y = t.d.find(id=tag).center
        t.d.swipe(x, y, x + width * share, y, ms=700)
    t.shot("video_editor")


@scene("editor_looks")
def editor_looks(t):
    t.open_editor()
    t.d.tap(text="Looks", settle=1.5)
    t.d.tap(text=LOOK, settle=2.0)
    t.shot("editor_looks")


@scene("editor_markup")
def editor_markup(t):
    t.open_editor()
    t.d.tap(text="Markup", settle=1.5)
    left, top, right, bottom = t.photo_bounds(t.d.find(id="editor-markup-overlay"))
    width, height = right - left, bottom - top

    def at(fx, fy):
        return left + fx * width, top + fy * height

    t.d.tap(id="editor-mark-mode-TEXT", settle=1.5)
    t.d.tap(text="Text", settle=0.8)
    t.d.type(CAPTION)
    t.d.back(settle=1.0)
    t.d.tap(text="Script", settle=0.6)
    t.d.tap(desc="Outline", settle=0.6)
    t.d.tap(text="OK", settle=1.2)
    t.d.tap(id="editor-mark-colour-WHITE", settle=0.6)
    cx, cy = at(0.5, 0.5)
    corner = (cx + TEXT_CORNER[0], cy + TEXT_CORNER[1])
    t.d.swipe(*corner, corner[0] + TEXT_GROWTH[0], corner[1] + TEXT_GROWTH[1], ms=800)
    t.d.swipe(cx, cy + 16, *at(*CAPTION_AT), ms=900)
    across = FACE_ACROSS
    down = (across[1], -across[0])

    def face(along, outward):
        x, y = at(*NOSE)
        return (x + (down[0] * along + across[0] * outward) * width,
                y + (down[1] * along + across[1] * outward) * width)

    t.d.tap(id="editor-mark-mode-PEN", settle=0.6)
    t.d.tap(id="editor-mark-width-THICK")
    t.d.tap(id="editor-mark-colour-PURPLE")
    hat = [at(*corner) for corner in HAT]
    for start, end in rows(hat, 11):
        t.d.draw(line(start, end), settle=0.15)
    for corner, following in zip(hat, hat[1:] + hat[:1]):
        t.d.draw(line(corner, following), settle=0.15)
    t.d.tap(id="editor-mark-colour-YELLOW")
    apex, left_base, right_base = hat
    for share in HAT_STRIPES:
        t.d.draw(line(between(apex, left_base, share), between(apex, right_base, share)), settle=0.4)
    t.d.draw(filled(circle(*apex, POMPOM * width), 10), settle=0.4)
    t.d.tap(id="editor-mark-colour-BLACK")
    t.d.draw(filled([face(-0.015, 0.025), face(-0.015, -0.025), face(0.02, 0.0)], 6), settle=0.4)
    for side in (1, -1):
        for row in WHISKER_ROWS:
            start = face(WHISKER_START[0] + row, side * WHISKER_START[1])
            end = face(WHISKER_START[0] + row * WHISKER_FAN, side * (WHISKER_START[1] + WHISKER_LENGTH))
            t.d.draw(line(start, end), settle=0.3)
    t.d.tap(id="editor-mark-colour-RED")
    for fx, fy, size in HEARTS:
        x, y = at(fx, fy)
        t.d.draw([(x + hx * size * width, y - hy * size * width) for hx, hy in heart()], settle=0.5)
    t.d.tap(id="editor-mark-colour-YELLOW")
    t.d.tap(id="editor-mark-width-MEDIUM")
    for fx, fy, size in SPARKLES:
        t.d.draw(sparkle(*at(fx, fy), size * width), settle=0.5)
    t.shot("editor_markup")


@scene("settings_appearance")
def settings_appearance(t):
    t.settings("Appearance")
    t.d.find(text="Color palette")
    t.shot("settings_appearance")


@scene("store")
def store(t):
    scenes = {step.name: (index, step.run) for index, step in enumerate(STEPS)}
    slides = [slide for slide in tomllib.loads(STORE_SLIDES.read_text())["slide"] if "shot" in slide]
    slides.sort(key=lambda slide: scenes[slide["shot"]][0])
    if t.viewed:
        t.fresh()
    t.prefix = "store/"
    try:
        for slide in slides:
            t.palette(slide.get("palette"))
            scenes[slide["shot"]][1](t)
    finally:
        t.prefix = ""
        t.palette()


def heart(points=60):
    shape = []
    for index in range(points):
        a = 2 * math.pi * index / (points - 1)
        x = 16 * math.sin(a) ** 3
        y = 13 * math.cos(a) - 5 * math.cos(2 * a) - 2 * math.cos(3 * a) - math.cos(4 * a)
        shape.append((x / 16, y / 16))
    return shape


def sparkle(x, y, radius):
    points = []
    for index in range(9):
        a = math.pi / 2 + index * math.pi / 4
        reach = radius if index % 2 == 0 else radius * 0.3
        points.append((x + reach * math.cos(a), y - reach * math.sin(a)))
    return points


def line(start, end, steps=8, rest=3):
    return [between(start, end, k / steps) for k in range(steps + 1)] + [end] * rest


def between(start, end, share):
    return start[0] + (end[0] - start[0]) * share, start[1] + (end[1] - start[1]) * share


def circle(x, y, radius, points=24):
    return [(x + radius * math.cos(2 * math.pi * k / points), y + radius * math.sin(2 * math.pi * k / points))
            for k in range(points)]


def rows(polygon, step):
    path = filled(polygon, step)
    return [path[index:index + 2] for index in range(0, len(path) - 1, 2)]


def filled(polygon, step):
    top = min(y for _, y in polygon)
    bottom = max(y for _, y in polygon)
    path = []
    y = top + step / 2
    flip = False
    while y < bottom:
        crossings = []
        for (x1, y1), (x2, y2) in zip(polygon, polygon[1:] + polygon[:1]):
            if (y1 <= y < y2) or (y2 <= y < y1):
                crossings.append(x1 + (y - y1) * (x2 - x1) / (y2 - y1))
        if len(crossings) >= 2:
            row = [(min(crossings), y), (max(crossings), y)]
            path += row[::-1] if flip else row
            flip = not flip
        y += step
    return path
