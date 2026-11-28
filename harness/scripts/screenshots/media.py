import shlex
import time

STORAGE = "/sdcard"
ASIDE = f"{STORAGE}/.mj-screenshots-aside"
MOVED = f"{ASIDE}/.moved"
MARKER = f"{ASIDE}/.library"
KEEP = {"Android", ".mj-screenshots-aside"}
MEDIA = {".jpg", ".jpeg", ".png", ".webp", ".heic", ".heif", ".gif", ".avif", ".dng",
         ".mp4", ".webm", ".3gp", ".mkv", ".mov"}


def q(path):
    return shlex.quote(path)


class Library:
    def __init__(self, device):
        self.d = device
        self.expected = None

    def present(self):
        return self.d.shell(f"test -f {MARKER} && echo yes", check=False) == "yes"

    def _top_level(self):
        listing = self.d.shell(f"ls -A1 {STORAGE}", check=False)
        return [name for name in listing.splitlines() if name and name not in KEEP]

    def _exists(self, path):
        return self.d.shell(f"test -e {q(path)} && echo yes", check=False) == "yes"

    def _set_aside(self):
        if self._exists(ASIDE):
            self.remove()
        names = self._top_level()
        self.d.shell(f"mkdir -p {ASIDE}")
        self.d.shell(f"echo {q(chr(10).join(names))} > {MOVED}")
        for name in names:
            self.d.shell(f"mv {q(STORAGE + '/' + name)} {q(ASIDE + '/' + name)}")
        print(f"  set {len(names)} existing storage entries aside in {ASIDE}")

    def install(self, folder):
        self._set_aside()
        files = [path for path in sorted(folder.iterdir())
                 if path.is_file() and path.suffix.lower() in MEDIA and not path.name.startswith(".")]
        folders = [path for path in sorted(folder.iterdir()) if path.is_dir() and not path.name.startswith(".")]
        self.d.shell(f"mkdir -p {STORAGE}/DCIM/Camera {STORAGE}/Pictures")
        if files:
            self.d.adb("push", "-a", *map(str, files), f"{STORAGE}/DCIM/Camera/", timeout=3600)
        for sub in folders:
            parent = f"{STORAGE}/DCIM/" if sub.name == "Camera" else f"{STORAGE}/Pictures/"
            self.d.adb("push", "-a", str(sub), parent, timeout=3600)
        count = sum(1 for path in folder.rglob("*")
                    if path.is_file() and path.suffix.lower() in MEDIA and not path.name.startswith("."))
        self.d.shell(f"echo {count} > {MARKER}")
        print(f"  pushed {count} photos and videos from {folder}")
        self.scan()

    def scan(self):
        self.d.shell("content call --uri content://media --method scan_volume --arg external_primary", check=False)

    def indexed(self):
        rows = self.d.shell(
            "content query --uri content://media/external/file --projection _id "
            "--where \"media_type IN (1,3) AND is_pending=0\"", check=False)
        return sum(1 for line in rows.splitlines() if line.startswith("Row:"))

    def wait_indexed(self, timeout=600):
        expected = int(self.d.shell(f"cat {MARKER}", check=False) or "0")
        deadline = time.time() + timeout
        while True:
            found = self.indexed()
            if found >= expected:
                print(f"  {found} items in MediaStore")
                return found
            if time.time() > deadline:
                raise TimeoutError(f"MediaStore has {found} of {expected} items")
            time.sleep(2)
            self.scan()

    def remove(self):
        if not self._exists(ASIDE):
            return
        moved = [name for name in self.d.shell(f"cat {MOVED}", check=False).splitlines() if name]
        waiting = [name for name in moved if self._exists(ASIDE + "/" + name)]
        for name in self._top_level():
            if name not in moved or name in waiting:
                self.d.shell(f"rm -rf {q(STORAGE + '/' + name)}", check=False)
        for name in waiting:
            self.d.shell(f"mv {q(ASIDE + '/' + name)} {q(STORAGE + '/' + name)}", check=False)
        self.d.shell(f"rm -f {MOVED} {MARKER}; rmdir {ASIDE}", check=False)
        if self._exists(ASIDE):
            print(f"  {ASIDE} is not empty, check it by hand")
        self.scan()
        print(f"  removed the library and put back {len(waiting)} storage entries")
