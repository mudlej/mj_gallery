import re
import subprocess
import time
import xml.etree.ElementTree as ET
from dataclasses import dataclass
from pathlib import Path

PACKAGE = "com.mudlej.mjgallery.debug"
BOUNDS = re.compile(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]")


try:
    import uiautomator2
except ImportError:
    uiautomator2 = None


class NotFound(Exception):
    pass


@dataclass
class Node:
    id: str
    text: str
    desc: str
    cls: str
    checked: bool
    selected: bool
    clickable: bool
    left: int
    top: int
    right: int
    bottom: int

    @property
    def center(self):
        return (self.left + self.right) // 2, (self.top + self.bottom) // 2

    @property
    def width(self):
        return self.right - self.left

    @property
    def height(self):
        return self.bottom - self.top


class Device:
    def __init__(self, serial):
        self.serial = serial
        self._nodes = None
        self.spent = {}
        self.pace = 1.0
        self.reader = uiautomator2.connect(serial) if uiautomator2 else None
        self.width, self.height = self._physical_size()

    def wait(self, seconds):
        started = time.time()
        time.sleep(seconds * self.pace)
        self._count("fixed waits", started)

    def _count(self, kind, started):
        total, calls = self.spent.get(kind, (0.0, 0))
        self.spent[kind] = (total + time.time() - started, calls + 1)

    def forget(self):
        self._nodes = None

    def adb(self, *args, check=True, binary=False, timeout=120):
        started = time.time()
        result = subprocess.run(
            ["adb", "-s", self.serial, *args], capture_output=True, check=check, timeout=timeout
        )
        self._count("adb calls", started)
        return result.stdout if binary else result.stdout.decode(errors="replace").strip()

    def shell(self, command, check=True):
        return self.adb("shell", command, check=check)

    def _physical_size(self):
        match = re.search(r"Physical size: (\d+)x(\d+)", self.shell("wm size"))
        return int(match.group(1)), int(match.group(2))

    def nodes(self):
        if self._nodes is None:
            self._nodes = self._read_nodes()
        return self._nodes

    def _read_nodes(self):
        started = time.time()
        try:
            return self._dump()
        finally:
            self._count("screen reads", started)

    def close(self):
        if self.reader:
            self.reader.stop_uiautomator()
            self.reader = None

    def _dump(self):
        for _ in range(6):
            if self.reader:
                raw = self.reader.dump_hierarchy()
            else:
                raw = self.adb("exec-out", "uiautomator", "dump", "/dev/tty", check=False)
            start = raw.find("<?xml")
            end = raw.rfind("</hierarchy>")
            if start >= 0 and end > start:
                root = ET.fromstring(raw[start:end + len("</hierarchy>")])
                return [self._node(element) for element in root.iter("node")]
            time.sleep(0.5)
        raise NotFound("The screen could not be read")

    def _node(self, element):
        left, top, right, bottom = map(int, BOUNDS.match(element.get("bounds")).groups())
        return Node(
            id=element.get("resource-id", "").split(":id/")[-1],
            text=element.get("text", ""),
            desc=element.get("content-desc", ""),
            cls=element.get("class", ""),
            checked=element.get("checked") == "true",
            selected=element.get("selected") == "true",
            clickable=element.get("clickable") == "true",
            left=left, top=top, right=right, bottom=bottom,
        )

    def find_all(self, id=None, text=None, desc=None, contains=None, starts=None):
        def matches(node):
            if id is not None and node.id != id:
                return False
            if text is not None and node.text != text:
                return False
            if desc is not None and node.desc != desc:
                return False
            words = (node.text + " " + node.desc).lower()
            if contains is not None and contains.lower() not in words:
                return False
            if starts is not None and not (node.text.startswith(starts) or node.desc.startswith(starts)):
                return False
            return node.width > 0 and node.height > 0
        return [node for node in self.nodes() if matches(node)]

    def find(self, timeout=10, index=0, **query):
        deadline = time.time() + timeout
        while True:
            found = self.find_all(**query)
            if len(found) > index:
                return found[index]
            if time.time() > deadline:
                raise NotFound(f"Nothing on screen matches {query}")
            time.sleep(0.4)
            self.forget()

    def exists(self, **query):
        return bool(self.find_all(**query))

    def wait_gone(self, timeout=10, **query):
        deadline = time.time() + timeout
        while self.exists(**query):
            if time.time() > deadline:
                raise NotFound(f"Still on screen: {query}")
            time.sleep(0.4)
            self.forget()

    def tap(self, x=None, y=None, settle=0.8, **query):
        if query:
            x, y = self.find(**query).center
        self.shell(f"input tap {int(x)} {int(y)}")
        self.forget()
        self.wait(settle)

    def long_press(self, x, y, ms=800, settle=0.8):
        self.shell(f"input swipe {int(x)} {int(y)} {int(x)} {int(y)} {ms}")
        self.forget()
        self.wait(settle)

    def swipe(self, x1, y1, x2, y2, ms=400, settle=0.8):
        self.shell(f"input swipe {int(x1)} {int(y1)} {int(x2)} {int(y2)} {ms}")
        self.forget()
        self.wait(settle)

    def draw(self, points, settle=0.8):
        steps = [f"input motionevent DOWN {int(points[0][0])} {int(points[0][1])}"]
        steps += [f"input motionevent MOVE {int(x)} {int(y)}" for x, y in points[1:]]
        steps.append(f"input motionevent UP {int(points[-1][0])} {int(points[-1][1])}")
        self.shell("; ".join(steps))
        self.forget()
        self.wait(settle)

    def type(self, text, settle=0.5):
        escaped = text.replace("\\", "\\\\").replace(" ", "%s").replace("'", "\\'").replace('"', '\\"')
        self.shell(f'input text "{escaped}"')
        self.forget()
        self.wait(settle)

    def key(self, name, settle=0.8):
        self.shell(f"input keyevent {name}")
        self.forget()
        self.wait(settle)

    def back(self, settle=0.9):
        self.key("KEYCODE_BACK", settle)

    def screenshot(self, target):
        target = Path(target)
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(self.adb("exec-out", "screencap", "-p", binary=True))
        return target

    def push(self, source, destination):
        self.adb("push", "-a", str(source), destination, timeout=1800)

    def launch(self, settle=2.5):
        self.shell(f"monkey -p {PACKAGE} -c android.intent.category.LAUNCHER 1")
        self.forget()
        self.wait(settle)

    def stop_app(self):
        self.shell(f"am force-stop {PACKAGE}")
        self.forget()

    def describe(self):
        lines = []
        for node in self.nodes():
            label = node.id or node.cls.split(".")[-1]
            words = " | ".join(part for part in (node.text, node.desc) if part)
            if node.id or words or node.clickable:
                flags = ("C" if node.clickable else "-") + ("S" if node.selected or node.checked else "-")
                lines.append(f"{label[:34]:34} {flags} {node.left},{node.top},{node.right},{node.bottom}  {words[:80]}")
        return "\n".join(lines)
