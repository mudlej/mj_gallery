#!/usr/bin/env python3

import json
import pathlib
import subprocess
import sys
import tempfile
import unittest


SCRIPT = pathlib.Path(__file__).with_name("verify-timeline-performance.py")
CORPUS_SIZE = 25_000
EXPECTED_ORDINAL_RADIUS = 60


def valid_report() -> dict:
    return {
        "schemaVersion": 2,
        "sourceRevision": "52844d8cdbedeadbeefdeadbeefdeadbeefdeadb",
        "sourceDirty": True,
        "sourceManifestSha256": "1" * 64,
        "targetApkSha256": "2" * 64,
        "controllerApkSha256": "3" * 64,
        "deviceFingerprint": "google/sdk_gphone64_x86_64/test:userdebug/dev-keys",
        "sdkInt": 34,
        "deviceIsEmulator": True,
        "displayWidthPixels": 1440,
        "displayHeightPixels": 3120,
        "densityDpi": 560,
        "fontScalePermille": 1000,
        "animationsDisabled": True,
        "externalAccessibilityServicesEnabled": False,
        "corpusRunToken": "mtgfhwff",
        "controllerInclusiveTiming": True,
        "corpusPublishMillis": 120_000,
        "controlRunMillis": 130_000,
        "scenarioRunMillis": 2_000,
        "corpusSize": CORPUS_SIZE,
        "columns": 2,
        "samples": [
            {
                "name": "cold-deep",
                "firstCorrectMillis": 200,
                "twoRowsCorrectMillis": 900,
                "wrongThumbnailCount": 0,
                "identityMismatchCount": 8,
                "expectedMinOrdinal": 18_750 - EXPECTED_ORDINAL_RADIUS,
                "expectedMaxOrdinal": 18_750 + EXPECTED_ORDINAL_RADIUS,
                "observedMinOrdinal": 18_700,
                "observedMaxOrdinal": 18_711,
            },
            {
                "name": "cold-reverse",
                "firstCorrectMillis": 220,
                "twoRowsCorrectMillis": 950,
                "wrongThumbnailCount": 0,
                "identityMismatchCount": 8,
                "expectedMinOrdinal": 8_750 - EXPECTED_ORDINAL_RADIUS,
                "expectedMaxOrdinal": 8_750 + EXPECTED_ORDINAL_RADIUS,
                "observedMinOrdinal": 8_700,
                "observedMaxOrdinal": 8_711,
            },
            {
                "name": "warm-deep",
                "firstCorrectMillis": 120,
                "twoRowsCorrectMillis": 220,
                "wrongThumbnailCount": 0,
                "identityMismatchCount": 8,
                "expectedMinOrdinal": 18_750 - EXPECTED_ORDINAL_RADIUS,
                "expectedMaxOrdinal": 18_750 + EXPECTED_ORDINAL_RADIUS,
                "observedMinOrdinal": 18_700,
                "observedMaxOrdinal": 18_711,
            },
            {
                "name": "warm-reverse",
                "firstCorrectMillis": 100,
                "twoRowsCorrectMillis": 200,
                "wrongThumbnailCount": 0,
                "identityMismatchCount": 8,
                "expectedMinOrdinal": 8_750 - EXPECTED_ORDINAL_RADIUS,
                "expectedMaxOrdinal": 8_750 + EXPECTED_ORDINAL_RADIUS,
                "observedMinOrdinal": 8_700,
                "observedMaxOrdinal": 8_711,
            },
        ],
    }


class TimelinePerformanceVerifierTest(unittest.TestCase):
    def verify_text(self, report: str) -> subprocess.CompletedProcess[str]:
        with tempfile.TemporaryDirectory() as directory:
            path = pathlib.Path(directory, "report.json")
            path.write_text(report, encoding="utf-8")
            return subprocess.run(
                [sys.executable, str(SCRIPT), str(path)],
                check=False,
                capture_output=True,
                text=True,
            )

    def verify(self, report: dict) -> subprocess.CompletedProcess[str]:
        return self.verify_text(json.dumps(report))

    def test_accepts_exact_valid_development_report(self) -> None:
        result = self.verify(valid_report())
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("timeline performance development gate passed", result.stdout)

    def test_rejects_each_hard_limit_and_wrong_thumbnail(self) -> None:
        mutations = []
        for sample_index, field, value in (
            (0, "firstCorrectMillis", 501),
            (1, "twoRowsCorrectMillis", 2_001),
            (3, "twoRowsCorrectMillis", 501),
            (2, "wrongThumbnailCount", 1),
        ):
            report = valid_report()
            report["samples"][sample_index][field] = value
            mutations.append(report)

        for report in mutations:
            with self.subTest(report=report):
                self.assertNotEqual(0, self.verify(report).returncode)

    def test_rejects_missing_duplicate_and_unknown_samples(self) -> None:
        missing = valid_report()
        missing["samples"].pop()
        duplicate = valid_report()
        duplicate["samples"][-1]["name"] = "cold-deep"
        unknown = valid_report()
        unknown["samples"][-1]["name"] = "surprise"

        for report in (missing, duplicate, unknown):
            with self.subTest(report=report):
                result = self.verify(report)
                self.assertNotEqual(0, result.returncode)
                self.assertNotIn("Traceback", result.stderr)

    def test_rejects_forged_or_malformed_values(self) -> None:
        negative = valid_report()
        negative["samples"][0]["firstCorrectMillis"] = -1
        boolean = valid_report()
        boolean["samples"][0]["wrongThumbnailCount"] = False
        extra = valid_report()
        extra["passed"] = True
        impossible = valid_report()
        impossible["samples"][0]["firstCorrectMillis"] = 300
        impossible["samples"][0]["twoRowsCorrectMillis"] = 200
        missing_observation = valid_report()
        missing_observation["samples"][0]["observedMinOrdinal"] = -1
        missing_observation["samples"][0]["observedMaxOrdinal"] = -1
        wrong_api = valid_report()
        wrong_api["sdkInt"] = 33
        physical = valid_report()
        physical["deviceIsEmulator"] = False
        wrong_profile = valid_report()
        wrong_profile["densityDpi"] = 420
        malformed_identity = valid_report()
        malformed_identity["sourceManifestSha256"] = "unknown"

        for report in (
            negative,
            boolean,
            extra,
            impossible,
            missing_observation,
            wrong_api,
            physical,
            wrong_profile,
            malformed_identity,
        ):
            with self.subTest(report=report):
                self.assertNotEqual(0, self.verify(report).returncode)

    def test_rejects_duplicate_json_object_keys(self) -> None:
        encoded = json.dumps(valid_report()).replace(
            '"schemaVersion": 2,',
            '"schemaVersion": 2, "schemaVersion": 2,',
            1,
        )
        result = self.verify_text(encoded)
        self.assertNotEqual(0, result.returncode)
        self.assertIn("duplicate key", result.stderr)

    def test_rejects_stale_corpus_ranges_and_impossible_timings(self) -> None:
        stale_corpus = valid_report()
        stale_corpus["corpusSize"] = 600
        stale_range = valid_report()
        stale_range["samples"][0]["expectedMinOrdinal"] = 15_000
        stale_range["samples"][0]["expectedMaxOrdinal"] = 22_500
        outside_corpus = valid_report()
        outside_corpus["samples"][0]["observedMaxOrdinal"] = CORPUS_SIZE
        impossible_timing = valid_report()
        impossible_timing["controlRunMillis"] = 100_000

        for report in (stale_corpus, stale_range, outside_corpus, impossible_timing):
            with self.subTest(report=report):
                self.assertNotEqual(0, self.verify(report).returncode)


if __name__ == "__main__":
    unittest.main()
