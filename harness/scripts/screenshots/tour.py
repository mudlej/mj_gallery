#!/usr/bin/env python3
import argparse
import hashlib
import io
import sys
import time
import traceback
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))

import frame
import media
import scenes
from PIL import Image

from device import PACKAGE, Device, NotFound

ROOT = Path(__file__).resolve().parents[3]
SCREEN_DENSITY = 480
DEFAULT_PALETTE = "Dynamic"
SAVED_SETTINGS = (
    ("system", "accelerometer_rotation"),
    ("system", "user_rotation"),
    ("global", "sysui_demo_allowed"),
)
DEMO_COMMANDS = [
    "enter",
    "clock -e hhmm 0930",
    "battery -e level 100 -e plugged false",
    "network -e wifi show -e level 4",
    "network -e mobile hide",
    "notifications -e visible false",
]
NAVIGATION = "Main destinations"
BUSY = ("Loading", "Updating library", "Finding albums")


class Tour:
    def __init__(self, device, raw, out, with_frame, photo=None, video=None):
        self.d = device
        self.photo = photo
        self.video = video
        self.raw = raw
        self.out = out
        self.with_frame = with_frame
        self.written = []
        self.prefix = ""
        self.viewed = False

    def shot(self, name, settle=1.0):
        self.d.wait(settle)
        self.wait_still(time.time() + 10)
        capture = self.d.screenshot(self.raw / f"{self.prefix}{name}.png")
        target = frame.write(capture, self.out / f"{self.prefix}{name}.webp", frame=self.with_frame)
        self.written.append(target)
        print(f"  wrote {shown(target)}  {target.stat().st_size // 1024} KB")

    def photo_bounds(self, area):
        screen = Image.open(io.BytesIO(self.d.adb("exec-out", "screencap", "-p", binary=True))).convert("L")
        crop = screen.crop((area.left, area.top, area.right, area.bottom)).point(lambda value: 255 if value > 24 else 0)
        rows = [index for index, value in enumerate(crop.resize((1, crop.height), Image.BOX).getdata()) if value > 128]
        band = crop.crop((0, rows[0], crop.width, rows[-1] + 1))
        columns = [index for index, value in enumerate(band.resize((band.width, 1), Image.BOX).getdata()) if value > 128]
        return area.left + columns[0], area.top + rows[0], area.left + columns[-1] + 1, area.top + rows[-1] + 1

    def fresh(self):
        reset_app(self.d)
        self.viewed = False

    def home(self, tab="Timeline", nav=NAVIGATION):
        self.d.stop_app()
        self.d.launch()
        for _ in range(6):
            self.d.forget()
            if self.d.exists(desc=nav):
                break
            if self.d.exists(text="Discard"):
                self.d.tap(text="Discard")
            else:
                self.d.back(settle=1.2)
        self.d.find(desc=nav, timeout=30)
        self.d.tap(text=tab, settle=1.5)
        self.wait_settled()

    def wait_settled(self, timeout=30):
        deadline = time.time() + timeout
        while time.time() < deadline:
            self.d.forget()
            busy = [n for n in self.d.nodes() if any(
                word in (n.text + " " + n.desc) for word in BUSY)]
            if not busy:
                break
            time.sleep(0.5)
        self.wait_thumbnails(time.time() + 60)
        self.wait_still(time.time() + 10)

    def wait_thumbnails(self, deadline):
        while time.time() < deadline:
            self.d.forget()
            tiles = [n for n in self.d.nodes() if "item" in n.desc and not n.desc.startswith("Folder ")
                     and n.width > 200 and n.height > 200 and n.top >= 0 and n.bottom <= self.d.height]
            screen = Image.open(io.BytesIO(self.d.adb("exec-out", "screencap", "-p", binary=True))).convert("RGB")
            if not any(placeholder(screen, tile) for tile in tiles):
                return
            time.sleep(1.0)
        print("  some thumbnails were still loading")

    def wait_still(self, deadline):
        last = None
        while time.time() < deadline:
            current = hashlib.sha1(self.d.adb("exec-out", "screencap", binary=True)).digest()
            if current == last:
                return
            last = current
            time.sleep(0.8)

    def open_item(self, name, video):
        self.home("Timeline")
        for _ in range(12):
            tiles = [n for n in self.d.find_all(contains=", item ")
                     if n.desc and not n.clickable and n.center[1] < self.d.height * 0.85]
            if name:
                tiles = [n for n in tiles if n.desc.startswith(name + ",")]
            else:
                tiles = [n for n in tiles if (", video, " in n.desc) == video and ", GIF, " not in n.desc]
            if tiles:
                self.viewed = True
                self.d.tap(*tiles[0].center, settle=2.5)
                self.d.find(desc="Close viewer", timeout=20)
                self.wait_settled()
                return
            self.d.swipe(self.d.width / 2, self.d.height * 0.75, self.d.width / 2, self.d.height * 0.35, ms=600)
        raise NotFound(f"No {name or ('video' if video else 'photo')} in the Timeline")

    def open_photo(self):
        self.open_item(self.photo, video=False)

    def open_video(self):
        self.open_item(self.video, video=True)

    def open_editor(self):
        self.open_photo()
        self.reveal(desc="Edit")
        self.d.tap(desc="Edit", settle=2.5)
        self.d.find(id="editor", timeout=20)
        self.wait_settled()

    def reveal(self, **query):
        if not self.d.exists(**query):
            self.d.tap(self.d.width / 2, self.d.height / 2, settle=1.2)
        return self.d.find(**query)

    def tap_scrolling(self, attempts=5, **query):
        for _ in range(attempts):
            if self.d.exists(**query):
                self.d.tap(settle=1.5, **query)
                return
            self.d.swipe(self.d.width / 2, self.d.height * 0.75, self.d.width / 2, self.d.height * 0.35, ms=600)
        raise NotFound(f"Nothing named {query}")

    def settings(self, *path):
        self.home()
        self.d.tap(desc="Settings", settle=1.5)
        for title in path:
            self.tap_scrolling(text=title)

    def palette(self, name=None):
        self.settings("Appearance")
        self.tap_scrolling(text=name or DEFAULT_PALETTE)
        self.d.stop_app()


class Environment:
    def __init__(self, device):
        self.d = device
        self.saved = {}

    def enter(self):
        d = self.d
        size = d.shell("wm size")
        density = d.shell("wm density")
        self.saved["size"] = size.split("Override size: ")[1].split()[0] if "Override size" in size else None
        self.saved["density"] = density.split("Override density: ")[1].split()[0] if "Override density" in density else None
        self.saved["night"] = d.shell("cmd uimode night").split(":")[-1].strip().lower() or "no"
        overlays = d.shell("cmd overlay list")
        self.saved["navigation"] = next(
            (line.split()[-1] for line in overlays.splitlines()
             if line.startswith("[x]") and "systemui.navbar." in line and "transparent" not in line),
            None,
        )
        for namespace, key in SAVED_SETTINGS:
            self.saved[key] = d.shell(f"settings get {namespace} {key}").strip()
        d.shell("settings put system accelerometer_rotation 0")
        d.shell("settings put system user_rotation 0")
        d.shell(f"wm size {frame.SCREEN_WIDTH}x{frame.SCREEN_HEIGHT}")
        d.shell(f"wm density {SCREEN_DENSITY}")
        d.shell("cmd uimode night no")
        d.shell("cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.gestural")
        d.shell("settings put global sysui_demo_allowed 1")
        for command in DEMO_COMMANDS:
            d.shell(f"am broadcast -a com.android.systemui.demo -e command {command}")
        d.width, d.height = frame.SCREEN_WIDTH, frame.SCREEN_HEIGHT
        time.sleep(3)

    def exit(self):
        d = self.d
        d.shell("am broadcast -a com.android.systemui.demo -e command exit", check=False)
        for namespace, key in SAVED_SETTINGS:
            value = self.saved.get(key)
            if value is None:
                continue
            if value in ("", "null"):
                d.shell(f"settings delete {namespace} {key}", check=False)
            else:
                d.shell(f"settings put {namespace} {key} {value}", check=False)
        if self.saved.get("navigation"):
            d.shell(f"cmd overlay enable-exclusive --category {self.saved['navigation']}", check=False)
        d.shell(f"cmd uimode night {self.saved.get('night', 'no')}", check=False)
        d.shell(f"wm size {self.saved.get('size') or 'reset'}", check=False)
        d.shell(f"wm density {self.saved.get('density') or 'reset'}", check=False)


def placeholder(screen, tile):
    box = (tile.left + tile.width // 8, tile.top + tile.height // 8,
           tile.right - tile.width // 8, tile.bottom - tile.height // 8)
    sample = screen.crop(box).resize((24, 24), Image.NEAREST)
    colours = sample.getcolors(24 * 24)
    return max(count for count, _ in colours) > 24 * 24 * 0.6


def shown(path):
    return path.relative_to(ROOT) if path.is_relative_to(ROOT) else path


def reset_app(device):
    device.stop_app()
    device.shell(f"pm clear {PACKAGE}")
    grant_access(device)


def grant_access(device):
    for permission in ("READ_MEDIA_IMAGES", "READ_MEDIA_VIDEO", "ACCESS_MEDIA_LOCATION"):
        device.shell(f"pm grant {PACKAGE} android.permission.{permission}", check=False)
    device.shell(f"appops set --uid {PACKAGE} MANAGE_MEDIA allow", check=False)
    device.shell(f"cmd locale set-app-locales {PACKAGE} --locales ''", check=False)


def parse():
    parser = argparse.ArgumentParser(description="Takes the MJ Gallery screenshots on one emulator.")
    parser.add_argument("--serial", help="adb serial of the emulator")
    parser.add_argument("--library", type=Path, help="folder of your own photos and videos to show in the app")
    parser.add_argument("--photo", help="file name of the photo for the viewer and editor scenes")
    parser.add_argument("--video", help="file name of the video for the video scene")
    parser.add_argument("--apk", type=Path, help="APK to install before the run")
    parser.add_argument("--out", type=Path, default=ROOT / "assets/screenshots", help="folder for the framed WebP files")
    parser.add_argument("--raw", type=Path, default=ROOT / "work/screenshots/raw", help="folder for the bare captures")
    parser.add_argument("--only", help="comma separated scene names")
    parser.add_argument("--keep-state", action="store_true",
                        help="keep the app data and the library already on the emulator")
    parser.add_argument("--no-frame", action="store_true", help="write the bare screen without the phone frame")
    parser.add_argument("--leave-environment", action="store_true",
                        help="leave the library, demo status bar, gesture navigation and display size in place")
    parser.add_argument("--pace", type=float, default=0.5,
                        help="multiplies every fixed wait, raise it when screens are taken before they settle")
    parser.add_argument("--list", action="store_true", help="print the scene names and stop")
    return parser, parser.parse_args()


def main():
    parser, arguments = parse()
    if arguments.list:
        for step in scenes.STEPS:
            print(step.name)
        return 0
    if not arguments.serial:
        parser.error("--serial is required")
    if arguments.library and not arguments.library.is_dir():
        parser.error(f"{arguments.library} is not a folder")
    wanted = arguments.only.split(",") if arguments.only else None
    unknown = set(wanted or []) - {step.name for step in scenes.STEPS}
    if unknown:
        parser.error(f"unknown scenes: {', '.join(sorted(unknown))}")

    device = Device(arguments.serial)
    if not device.reader:
        print("uiautomator2 is not installed, so every screen read takes about 2 s. pip install uiautomator2")
    device.pace = arguments.pace
    library = media.Library(device)
    if not arguments.library and not (arguments.keep_state and library.present()):
        parser.error("--library is required unless --keep-state finds a library already on the emulator")

    environment = Environment(device)
    tour = Tour(device, arguments.raw, arguments.out, not arguments.no_frame, arguments.photo, arguments.video)
    failures = []
    try:
        environment.enter()
        if arguments.apk:
            device.adb("install", "-r", str(arguments.apk), timeout=600)
        if arguments.library and not (arguments.keep_state and library.present()):
            library.install(arguments.library)
        if not arguments.keep_state:
            reset_app(device)
        else:
            grant_access(device)
        library.wait_indexed()
        for step in scenes.STEPS:
            if wanted is not None and step.name not in wanted:
                continue
            print(step.name, flush=True)
            started = time.time()
            try:
                step.run(tour)
            except Exception:
                failures.append(step.name)
                traceback.print_exc()
                try:
                    device.screenshot(arguments.raw / f"FAILED-{step.name}.png")
                except Exception:
                    traceback.print_exc()
                try:
                    (arguments.raw / f"FAILED-{step.name}.txt").write_text(device.describe())
                except Exception:
                    traceback.print_exc()
            print(f"  {time.time() - started:.0f} s", flush=True)
    finally:
        try:
            device.stop_app()
            device.close()
        finally:
            if not arguments.leave_environment:
                try:
                    library.remove()
                finally:
                    environment.exit()
    for kind, (seconds, calls) in device.spent.items():
        print(f"{kind}: {calls} took {seconds:.0f} s")
    print(f"{len(tour.written)} screenshots written, {len(failures)} scenes failed")
    if failures:
        print("failed: " + ", ".join(failures))
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
