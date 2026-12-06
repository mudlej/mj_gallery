#!/usr/bin/env python3
from __future__ import annotations

import json
import struct
import subprocess
import sys
import tempfile
import unittest
import zlib
from datetime import datetime, timezone
from pathlib import Path

import play_api
import play_publish
import play_rollout
import play_secret
import release_build
import release_status
import store_listing
from release_build import Version

BUILD_FILE_TEXT = ('android {\n    defaultConfig {\n        versionCode = {code}\n        versionName = "{name}"\n'
                   '    }\n}\n')


def build_file(code: int, name: str) -> str:
    return BUILD_FILE_TEXT.replace("{code}", str(code)).replace("{name}", name)


def png(width: int, height: int, color_type: int = 2) -> bytes:
    header = struct.pack(">IIBBBBB", width, height, 8, color_type, 0, 0, 0)
    chunk = b"IHDR" + header
    return b"\x89PNG\r\n\x1a\n" + struct.pack(">I", 13) + chunk + struct.pack(">I", zlib.crc32(chunk))


def git(repository: Path, *arguments: str) -> None:
    subprocess.run(["git", "-C", str(repository), "-c", "user.name=t", "-c", "user.email=t@t", *arguments],
                   check=True, capture_output=True)


def repository_with(directory: str, releases: list[tuple[str, int, dict[str, str]]]) -> Path:
    repository = Path(directory)
    git(repository, "init", "-q", "-b", "main")
    for name, code, files in releases:
        target = repository / release_build.BUILD_FILE_IN_GIT
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(build_file(code, name), encoding="utf-8")
        for relative, text in files.items():
            (repository / relative).parent.mkdir(parents=True, exist_ok=True)
            (repository / relative).write_text(text, encoding="utf-8")
        git(repository, "add", "-A")
        git(repository, "commit", "-qm", name)
        git(repository, "tag", f"v{name}")
    return repository


class FakeEdit:
    def __init__(self, tracks=None, bundles=None, listings=None, images=None, uploaded_code=30):
        self.tracks = tracks or {}
        self.bundles_held = bundles or []
        self.listings = listings or {}
        self.images_held = images or {}
        self.uploaded_code = uploaded_code
        self.uploads, self.track_updates, self.listing_updates, self.image_updates = [], [], [], []
        self.committed = False

    def track(self, name):
        return self.tracks.get(name, {"track": name, "releases": []})

    def bundles(self):
        return self.bundles_held

    def upload_bundle(self, path):
        self.uploads.append(path.name)
        return {"versionCode": self.uploaded_code}

    def set_track(self, name, releases):
        self.track_updates.append((name, releases))

    def listing(self, language):
        return self.listings.get(language)

    def set_listing(self, language, title, short, full):
        self.listing_updates.append((language, title, short, full))

    def images(self, language, kind):
        return self.images_held.get((language, kind), [])

    def replace_images(self, language, kind, paths):
        self.image_updates.append((language, kind, [path.name for path in paths]))

    def commit(self):
        self.committed = True


class VersionTest(unittest.TestCase):
    def test_with_version_rewrites_only_the_version_lines(self):
        text = build_file(30, "1.1.0")
        updated = release_build.with_version(text, Version("1.2.0", 40))
        self.assertEqual(build_file(40, "1.2.0"), updated)

    def test_version_parts_need_three_numbers(self):
        self.assertEqual((1, 10, 0), release_build.version_parts("1.10.0"))
        with self.assertRaises(ValueError):
            release_build.version_parts("1.2")


class BumpTest(unittest.TestCase):
    def test_bump_adds_the_release_step_and_empty_notes(self):
        with tempfile.TemporaryDirectory() as directory:
            repository = repository_with(directory, [("1.1.0", 30, {})])
            version, changed = play_publish.bump("1.2.0", repository)
            self.assertEqual(Version("1.2.0", 40), version)
            self.assertEqual(build_file(40, "1.2.0"), changed[0].read_text(encoding="utf-8"))
            self.assertEqual("", changed[1].read_text(encoding="utf-8"))
            self.assertTrue(changed[1].as_posix().endswith("fastlane/metadata/android/en-US/changelogs/40.txt"))

    def test_bump_refuses_an_older_version_or_a_dirty_tree(self):
        with tempfile.TemporaryDirectory() as directory:
            repository = repository_with(directory, [("1.1.0", 30, {})])
            with self.assertRaisesRegex(ValueError, "not newer"):
                play_publish.bump("1.1.0", repository)
            (repository / "stray.txt").write_text("x", encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "working tree"):
                play_publish.bump("1.2.0", repository)


class TaggedNotesTest(unittest.TestCase):
    def test_notes_come_from_the_tag_and_skip_empty_files(self):
        notes = "fastlane/metadata/android/{}/changelogs/30.txt"
        with tempfile.TemporaryDirectory() as directory:
            repository = repository_with(directory, [
                ("1.0.0", 10, {}),
                ("1.1.0", 30, {notes.format("en-US"): "New\n", notes.format("ar"): "جديد\n",
                               notes.format("de-DE"): "\n"}),
            ])
            (repository / notes.format("en-US")).write_text("changed after the tag", encoding="utf-8")
            found = play_publish.tagged_notes("v1.1.0", Version("1.1.0", 30), repository)
            self.assertEqual({"en-US": "New", "ar": "جديد"}, found)
            self.assertEqual(Version("1.0.0", 10), play_publish.previous_version("v1.1.0", repository))
            self.assertIsNone(play_publish.previous_version("v1.0.0", repository))
            self.assertEqual("v1.1.0", play_publish.latest_tag(repository))
            with tempfile.TemporaryDirectory() as target:
                metadata = play_publish.tagged_metadata("v1.1.0", Path(target), repository)
                self.assertEqual("New\n", (metadata / "en-US/changelogs/30.txt").read_text(encoding="utf-8"))

    def test_metadata_paths_that_git_quotes_are_copied(self):
        name = "fastlane/metadata/android/en-US/images/phoneScreenshots/écran \"1\".png"
        with tempfile.TemporaryDirectory() as directory:
            repository = repository_with(directory, [("1.1.0", 30, {name: "pixels"})])
            with tempfile.TemporaryDirectory() as target:
                metadata = play_publish.tagged_metadata("v1.1.0", Path(target), repository)
                copied = metadata / "en-US/images/phoneScreenshots/écran \"1\".png"
                self.assertEqual("pixels", copied.read_text(encoding="utf-8"))


class ReleaseToTrackTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.bundle = Path(self.directory.name) / "MJ-Gallery-v1.1.0.aab"
        self.bundle.write_bytes(b"bundle")
        self.version = Version("1.1.0", 30)
        self.metadata = Path(self.directory.name) / "metadata"
        (self.metadata / "en-US").mkdir(parents=True)
        texts = {"title.txt": "MJ Gallery", "short_description.txt": "Short", "full_description.txt": "Full"}
        for name, text in texts.items():
            (self.metadata / "en-US" / name).write_text(text, encoding="utf-8")

    def tearDown(self):
        self.directory.cleanup()

    def release(self, edit, track="production", share=0.2, draft=False):
        return play_publish.release_to_track(edit, self.version, self.bundle, self.metadata, {"en-US": "New"}, track,
                                             share, draft)

    def test_uploads_and_starts_a_staged_rollout(self):
        edit = FakeEdit()
        lines, live = self.release(edit)
        self.assertTrue(live)
        self.assertEqual(["MJ-Gallery-v1.1.0.aab"], edit.uploads)
        name, releases = edit.track_updates[0]
        self.assertEqual("production", name)
        self.assertEqual({"name": "MJ Gallery v1.1.0 (30)", "versionCodes": ["30"], "status": "inProgress",
                          "userFraction": 0.2, "releaseNotes": [{"language": "en-US", "text": "New"}]}, releases[-1])
        self.assertTrue(edit.committed)
        self.assertEqual([("en-US", "MJ Gallery", "Short", "Full")], edit.listing_updates)
        self.assertIn("updated the en-US store texts", lines)
        self.assertIn("to 20%", lines[-1])

    def test_internal_and_draft_releases(self):
        edit = FakeEdit()
        self.release(edit, track="internal", share=None)
        self.assertEqual("completed", edit.track_updates[0][1][0]["status"])
        edit = FakeEdit()
        self.assertFalse(self.release(edit, draft=True)[1])
        self.assertEqual("draft", edit.track_updates[0][1][-1]["status"])
        self.assertNotIn("userFraction", edit.track_updates[0][1][-1])

    def test_reuses_the_same_bundle_and_refuses_another_with_the_code(self):
        held = {"versionCode": 30, "sha256": play_publish.sha256(self.bundle)}
        edit = FakeEdit(bundles=[held])
        self.release(edit)
        self.assertEqual([], edit.uploads)
        with self.assertRaisesRegex(ValueError, "bump the version"):
            self.release(FakeEdit(bundles=[{**held, "sha256": "0" * 64}]))

    def existing(self, status: str, codes=("30",), sha256=None) -> FakeEdit:
        release = {"name": "MJ Gallery v1.1.0 (30)", "versionCodes": list(codes), "status": status}
        held = {"versionCode": 30, "sha256": sha256 or play_publish.sha256(self.bundle)}
        return FakeEdit(tracks={"production": {"track": "production", "releases": [release]}}, bundles=[held])

    def test_a_second_run_leaves_a_live_release_alone(self):
        edit = self.existing("inProgress")
        lines, live = self.release(edit)
        self.assertIn("already has", lines[0])
        self.assertTrue(live)
        self.assertEqual(([], [], [], False), (edit.uploads, edit.listing_updates, edit.track_updates, edit.committed))

    def test_a_draft_left_on_the_track_is_not_live(self):
        lines, live = self.release(self.existing("draft"))
        self.assertFalse(live)
        self.assertIn("roll it out in Play Console", lines[0])

    def test_an_existing_release_must_hold_this_bundle_and_only_its_code(self):
        with self.assertRaisesRegex(ValueError, "bump the version"):
            self.release(self.existing("inProgress", sha256="0" * 64))
        with self.assertRaisesRegex(ValueError, "not only 30"):
            self.release(self.existing("inProgress", codes=("20", "30")))
        with self.assertRaisesRegex(ValueError, "serves no one"):
            self.release(self.existing("superseded"))

    def test_refuses_a_bundle_with_another_version_code(self):
        with self.assertRaisesRegex(ValueError, "version code 20"):
            self.release(FakeEdit(uploaded_code=20))


class TrackReleasesTest(unittest.TestCase):
    def track(self):
        return {"track": "production", "releases": [
            {"name": "old", "versionCodes": ["20"], "status": "completed"},
            {"name": "rolling", "versionCodes": ["30"], "status": "inProgress", "userFraction": 0.2}]}

    def test_a_staged_release_replaces_the_one_rolling_out(self):
        new = {"name": "new", "versionCodes": ["40"], "status": "inProgress", "userFraction": 0.2}
        self.assertEqual(["old", "new"], [release["name"] for release in play_api.track_releases(self.track(), new)])

    def test_halt_and_a_full_rollout_keep_another_version_s_draft(self):
        track = self.track()
        track["releases"].append({"name": "next", "versionCodes": ["40"], "status": "draft"})
        halted = {**track["releases"][1], "status": "halted"}
        self.assertEqual(["old", "next", "rolling"],
                         [release["name"] for release in play_api.track_releases(track, halted)])
        completed = {**track["releases"][1], "status": "completed"}
        self.assertEqual(["next", "rolling"],
                         [release["name"] for release in play_api.track_releases(track, completed)])

    def test_a_draft_keeps_the_rollout_in_progress(self):
        draft = {"name": "new", "versionCodes": ["40"], "status": "draft"}
        names = [release["name"] for release in play_api.track_releases(self.track(), draft)]
        self.assertEqual(["old", "rolling", "new"], names)


class ImportTest(unittest.TestCase):
    def test_bump_and_status_load_without_the_play_modules(self):
        code = ("import sys; sys.modules.update(requests=None, cryptography=None); "
                "import release, play_publish; release.parser()")
        result = subprocess.run([sys.executable, "-c", code], cwd=Path(__file__).resolve().parent,
                                capture_output=True, text=True)
        self.assertEqual("", result.stderr)


class ListingTest(unittest.TestCase):
    def metadata(self, directory: str) -> Path:
        root = Path(directory)
        for locale, short in (("en-US", "A fast gallery"), ("ar", "معرض سريع")):
            (root / locale).mkdir()
            (root / locale / "short_description.txt").write_text(short + "\n", encoding="utf-8")
            (root / locale / "full_description.txt").write_text("Full\n", encoding="utf-8")
        (root / "en-US" / "title.txt").write_text("MJ Gallery\n", encoding="utf-8")
        shots = root / "en-US" / "images" / "phoneScreenshots"
        shots.mkdir(parents=True)
        for index in (1, 2):
            (shots / f"0{index}.png").write_bytes(png(1080, 1920))
        return root

    def test_listings_take_the_default_title_and_pass_the_checks(self):
        with tempfile.TemporaryDirectory() as directory:
            root = self.metadata(directory)
            self.assertEqual([], store_listing.listing_problems(root))
            self.assertEqual(["ar", "en-US"], [listing.language for listing in store_listing.store_listings(root)])
            self.assertEqual("MJ Gallery", store_listing.store_listings(root)[0].title)

    def test_problems_for_bad_language_long_text_and_alpha_screenshots(self):
        with tempfile.TemporaryDirectory() as directory:
            root = self.metadata(directory)
            (root / "en-US" / "short_description.txt").write_text("x" * 81, encoding="utf-8")
            (root / "de").mkdir()
            (root / "en-US" / "images" / "phoneScreenshots" / "01.png").write_bytes(png(1080, 1920, 6))
            problems = "\n".join(store_listing.listing_problems(root))
            self.assertIn("de is not a Play language", problems)
            self.assertIn("81 characters", problems)
            self.assertIn("transparency", problems)

    def test_a_dry_run_does_not_read_images_of_a_language_play_lacks(self):
        with tempfile.TemporaryDirectory() as directory:
            root = self.metadata(directory)
            shots = root / "ar" / "images" / "phoneScreenshots"
            shots.mkdir(parents=True)
            for index in (1, 2):
                (shots / f"0{index}.png").write_bytes(png(1080, 1920))
            edit = FakeEdit(listings={"en-US": {}})
            edit.images = lambda language, kind: self.fail(f"read {language} {kind}") if language == "ar" else []
            lines = store_listing.update_listings(edit, root, apply=False)
            self.assertIn("would replace the ar phoneScreenshots with 2 file(s)", lines)

    def test_a_trns_chunk_is_transparency(self):
        indexed = png(512, 512, 3)
        chunk = b"tRNS" + b"\x00"
        with_trns = indexed + struct.pack(">I", 1) + chunk + struct.pack(">I", zlib.crc32(chunk))
        self.assertFalse(store_listing.image_size(indexed)[3])
        self.assertTrue(store_listing.image_size(with_trns)[3])

    def test_the_icon_must_be_a_full_square(self):
        with tempfile.TemporaryDirectory() as directory:
            root = self.metadata(directory)
            (root / "en-US" / "images" / "icon.png").write_bytes(png(512, 512))
            self.assertEqual([], store_listing.listing_problems(root))
            (root / "en-US" / "images" / "icon.png").write_bytes(png(512, 512, 6))
            self.assertIn("Play rounds the corners", "\n".join(store_listing.listing_problems(root)))
            (root / "en-US" / "images" / "icon.png").write_bytes(png(500, 500))
            self.assertIn("512x512 PNG", "\n".join(store_listing.listing_problems(root)))

    def test_update_changes_only_what_differs_and_a_dry_run_changes_nothing(self):
        with tempfile.TemporaryDirectory() as directory:
            root = self.metadata(directory)
            current = {"title": "MJ Gallery", "shortDescription": "A fast gallery", "fullDescription": "Full"}
            shots = store_listing.screenshot_paths(root / "en-US")
            held = {("en-US", "phoneScreenshots"): [{"sha256": store_listing.sha256(path)} for path in shots]}
            dry = FakeEdit(listings={"en-US": current}, images=held)
            self.assertEqual(["would update the ar store texts"], store_listing.update_listings(dry, root, apply=False))
            self.assertEqual([], dry.listing_updates)
            edit = FakeEdit(listings={"en-US": current})
            lines = store_listing.update_listings(edit, root)
            self.assertEqual(["ar"], [update[0] for update in edit.listing_updates])
            self.assertEqual([("en-US", "phoneScreenshots", ["01.png", "02.png"])], edit.image_updates)
            (root / "en-US" / "images" / "icon.png").write_bytes(png(512, 512))
            edit = FakeEdit(listings={"en-US": current, "ar": {}}, images=held)
            store_listing.update_listings(edit, root)
            self.assertIn(("en-US", "icon", ["icon.png"]), edit.image_updates)
            self.assertEqual(2, len(lines))


class SecretTest(unittest.TestCase):
    def test_round_trip_and_wrong_passphrase(self):
        sealed = play_secret.encrypt(b"key", "a long passphrase", n=2 ** 10)
        self.assertEqual(b"key", play_secret.decrypt(sealed, "a long passphrase"))
        with self.assertRaises(play_secret.SecretError):
            play_secret.decrypt(sealed, "another passphrase")

    def test_reads_the_mj_pdf_key_format(self):
        self.assertEqual("mj-pdf-secret-1", json.loads(play_secret.encrypt(b"k", "p" * 12, n=2 ** 10))["format"])


class RolloutTest(unittest.TestCase):
    def test_decide_holds_over_the_limit_and_when_twice_as_bad(self):
        self.assertEqual([], play_rollout.decide("crash", play_rollout.Rate(0.002, 900),
                                                 play_rollout.Rate(0.002, 900), 0.0109))
        self.assertEqual(1, len(play_rollout.decide("crash", play_rollout.Rate(0.02, 900),
                                                    play_rollout.Rate(None, 0), 0.0109)))
        self.assertEqual(1, len(play_rollout.decide("crash", play_rollout.Rate(0.006, 900),
                                                    play_rollout.Rate(0.001, 900), 0.0109)))

    def test_measured_days_count_days_with_users_of_the_new_code(self):
        def row(code, day, users):
            return {"startTime": {"year": 2026, "month": 12, "day": day},
                    "dimensions": [{"dimension": "versionCode", "int64Value": str(code)}],
                    "metrics": [{"metric": "distinctUsers", "decimalValue": {"value": str(users)}}]}
        rows = [row(30, 7, 50), row(30, 7, 3), row(30, 8, 0), row(20, 9, 80), row(30, 10, 9)]
        self.assertEqual(2, play_rollout.measured_days(rows, {30}))

    def test_rollout_and_halt_touch_only_a_release_of_exactly_this_code(self):
        grouped = {"name": "MJ Gallery v1.1.0 (30)", "versionCodes": ["30", "31"], "status": "inProgress"}
        edit = FakeEdit(tracks={"production": {"track": "production", "releases": [grouped]}})
        with self.assertRaisesRegex(ValueError, "not only 30"):
            play_rollout.production_release(edit, Version("1.1.0", 30))

    def test_record_and_read_the_rollout_start(self):
        with tempfile.TemporaryDirectory() as directory:
            original = play_publish.SIGNED
            play_publish.SIGNED = Path(directory)
            try:
                started = datetime(2026, 12, 6, tzinfo=timezone.utc)
                play_publish.record_rollout_start(Version("1.1.0", 30), 0.2, started)
                self.assertEqual(started, play_publish.rollout_start(Version("1.1.0", 30)))
                with self.assertRaisesRegex(ValueError, "no record"):
                    play_publish.rollout_start(Version("1.2.0", 40))
            finally:
                play_publish.SIGNED = original


class StatusTest(unittest.TestCase):
    def test_track_version_reads_codes_then_names(self):
        version = Version("1.2.0", 40)
        track = {"releases": [{"name": "MJ Gallery v1.1.0 (30)", "versionCodes": ["30"]}]}
        self.assertEqual("1.1.0", release_status.track_version(track, version))
        track["releases"].append({"name": "x", "versionCodes": ["40"]})
        self.assertEqual("1.2.0", release_status.track_version(track, version))
        self.assertIsNone(release_status.track_version({"releases": []}, version))

    def test_a_draft_is_not_the_served_version(self):
        track = {"releases": [{"name": "MJ Gallery v1.1.0 (30)", "versionCodes": ["30"], "status": "completed"},
                              {"name": "MJ Gallery v1.2.0 (40)", "versionCodes": ["40"], "status": "draft"}]}
        self.assertEqual("1.1.0", release_status.track_version(track, Version("1.2.0", 40)))

    def test_unchecked_channels_do_not_count(self):
        channels = [release_status.Channel("GitHub", "1.1.0", ""), release_status.Channel("Play", None, "", False)]
        self.assertTrue(release_status.all_current(channels, "1.1.0"))

    def test_release_name_matches_the_status_pattern(self):
        self.assertRegex(play_api.release_name("1.1.0", 30), release_status.RELEASE_VERSION)


if __name__ == "__main__":
    unittest.main()
