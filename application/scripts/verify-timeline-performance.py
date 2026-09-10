#!/usr/bin/env python3

import json
import pathlib
import re
import sys
from typing import NoReturn, cast


EXPECTED_TOP_LEVEL_KEYS = {
    "schemaVersion",
    "sourceRevision",
    "sourceDirty",
    "sourceManifestSha256",
    "targetApkSha256",
    "controllerApkSha256",
    "deviceFingerprint",
    "sdkInt",
    "deviceIsEmulator",
    "displayWidthPixels",
    "displayHeightPixels",
    "densityDpi",
    "fontScalePermille",
    "animationsDisabled",
    "externalAccessibilityServicesEnabled",
    "corpusRunToken",
    "controllerInclusiveTiming",
    "corpusPublishMillis",
    "controlRunMillis",
    "scenarioRunMillis",
    "corpusSize",
    "columns",
    "samples",
}
EXPECTED_SAMPLE_KEYS = {
    "name",
    "firstCorrectMillis",
    "twoRowsCorrectMillis",
    "wrongThumbnailCount",
    "identityMismatchCount",
    "expectedMinOrdinal",
    "expectedMaxOrdinal",
    "observedMinOrdinal",
    "observedMaxOrdinal",
}
EXPECTED_SAMPLE_NAMES = (
    "cold-deep",
    "cold-reverse",
    "warm-deep",
    "warm-reverse",
)
SCENARIO_PROGRESS_PERCENT = {
    "cold-deep": 75,
    "cold-reverse": 35,
    "warm-deep": 75,
    "warm-reverse": 35,
}
DEVELOPMENT_CORPUS_SIZE = 25_000
EXPECTED_ORDINAL_RADIUS = 60


def fail(message: str) -> NoReturn:
    raise ValueError(message)


def exact_int(value: object, field: str, minimum: int = 0) -> int:
    if type(value) is not int or value < minimum:
        fail(f"{field} must be an integer >= {minimum}")
    return cast(int, value)


def strict_object(pairs: list[tuple[str, object]]) -> dict[str, object]:
    result: dict[str, object] = {}
    for key, value in pairs:
        if key in result:
            fail(f"JSON object contains duplicate key: {key}")
        result[key] = value
    return result


def expected_ordinal_range(name: str, corpus_size: int) -> tuple[int, int]:
    center = corpus_size * SCENARIO_PROGRESS_PERCENT[name] // 100
    return (
        max(0, center - EXPECTED_ORDINAL_RADIUS),
        min(corpus_size - 1, center + EXPECTED_ORDINAL_RADIUS),
    )


def verify(report: dict[str, object]) -> None:
    if set(report) != EXPECTED_TOP_LEVEL_KEYS:
        fail("report must contain exactly the supported top-level fields")
    if exact_int(report["schemaVersion"], "schemaVersion") != 2:
        fail("unsupported timeline performance report schema")
    source_revision = report["sourceRevision"]
    if not isinstance(source_revision, str) or not re.fullmatch(
        r"[0-9a-f]{40}",
        source_revision,
    ):
        fail("sourceRevision must be one exact lowercase commit ID")
    if type(report["sourceDirty"]) is not bool:
        fail("sourceDirty must be a Boolean")
    for field in (
        "sourceManifestSha256",
        "targetApkSha256",
        "controllerApkSha256",
    ):
        value = report[field]
        if not isinstance(value, str) or not re.fullmatch(r"[0-9a-f]{64}", value):
            fail(f"{field} must be one exact lowercase SHA-256 digest")
    fingerprint = report["deviceFingerprint"]
    if not isinstance(fingerprint, str) or not fingerprint:
        fail("deviceFingerprint must be nonempty text")
    if exact_int(report["sdkInt"], "sdkInt") != 34:
        fail("development evidence requires Android API 34")
    if report["deviceIsEmulator"] is not True:
        fail("development evidence requires an emulator")
    if exact_int(report["displayWidthPixels"], "displayWidthPixels") != 1_440:
        fail("development evidence requires a 1440-pixel display width")
    if exact_int(report["displayHeightPixels"], "displayHeightPixels") != 3_120:
        fail("development evidence requires a 3120-pixel display height")
    if exact_int(report["densityDpi"], "densityDpi") != 560:
        fail("development evidence requires 560 dpi")
    if exact_int(report["fontScalePermille"], "fontScalePermille") != 1_000:
        fail("development evidence requires the default font scale")
    if report["animationsDisabled"] is not True:
        fail("development evidence requires disabled system animations")
    if report["externalAccessibilityServicesEnabled"] is not False:
        fail("development evidence requires no external accessibility services")
    corpus_token = report["corpusRunToken"]
    if not isinstance(corpus_token, str) or not re.fullmatch(
        r"[a-z0-9]+",
        corpus_token,
    ):
        fail("corpusRunToken is malformed")
    if report["controllerInclusiveTiming"] is not True:
        fail("development timings must declare controller overhead")
    publish_millis = exact_int(report["corpusPublishMillis"], "corpusPublishMillis")
    control_millis = exact_int(report["controlRunMillis"], "controlRunMillis")
    scenario_millis = exact_int(report["scenarioRunMillis"], "scenarioRunMillis")
    if control_millis < publish_millis or control_millis < scenario_millis:
        fail("controlRunMillis must include corpus publication and scenario execution")
    corpus_size = exact_int(report["corpusSize"], "corpusSize", 1)
    if corpus_size != DEVELOPMENT_CORPUS_SIZE:
        fail(f"development corpus must contain exactly {DEVELOPMENT_CORPUS_SIZE} rows")
    columns = exact_int(report["columns"], "columns", 1)
    if columns != 2:
        fail("development evidence requires exactly two columns")

    samples = report["samples"]
    if not isinstance(samples, list) or len(samples) != len(EXPECTED_SAMPLE_NAMES):
        fail("report must contain exactly four development samples")
    typed_samples = cast(list[object], samples)
    names = []
    for index, sample_value in enumerate(typed_samples):
        sample = cast(dict[str, object], sample_value)
        if not isinstance(sample, dict) or set(sample) != EXPECTED_SAMPLE_KEYS:
            fail(f"sample {index} must contain exactly the supported fields")
        name = sample["name"]
        if not isinstance(name, str):
            fail(f"sample {index} name must be text")
        if name not in SCENARIO_PROGRESS_PERCENT:
            fail(f"sample {index} name is not supported")
        names.append(name)
        first_millis = exact_int(
            sample["firstCorrectMillis"],
            f"samples[{index}].firstCorrectMillis",
        )
        complete_millis = exact_int(
            sample["twoRowsCorrectMillis"],
            f"samples[{index}].twoRowsCorrectMillis",
        )
        wrong_count = exact_int(
            sample["wrongThumbnailCount"],
            f"samples[{index}].wrongThumbnailCount",
        )
        exact_int(
            sample["identityMismatchCount"],
            f"samples[{index}].identityMismatchCount",
        )
        expected_min = exact_int(
            sample["expectedMinOrdinal"],
            f"samples[{index}].expectedMinOrdinal",
        )
        expected_max = exact_int(
            sample["expectedMaxOrdinal"],
            f"samples[{index}].expectedMaxOrdinal",
        )
        if expected_min > expected_max or (
            expected_min,
            expected_max,
        ) != expected_ordinal_range(name, corpus_size):
            fail(f"{name} expected ordinal range does not match the scenario contract")
        observed_min = exact_int(
            sample["observedMinOrdinal"],
            f"samples[{index}].observedMinOrdinal",
            minimum=-1,
        )
        observed_max = exact_int(
            sample["observedMaxOrdinal"],
            f"samples[{index}].observedMaxOrdinal",
            minimum=-1,
        )
        if observed_min < 0 or observed_min > observed_max or observed_max >= corpus_size:
            fail(f"{name} observed ordinal bounds are invalid")
        if observed_max < expected_min or observed_min > expected_max:
            fail(f"{name} never observed its expected ordinal range")
        if first_millis > complete_millis:
            fail(f"{name} completed two rows before its first correct thumbnail")
        if first_millis > 500:
            fail(f"{name} first correct thumbnail exceeded 500 ms: {first_millis}")
        complete_limit = 500 if name.startswith("warm-") else 2_000
        if complete_millis > complete_limit:
            fail(
                f"{name} two-row completion exceeded {complete_limit} ms: "
                f"{complete_millis}"
            )
        if wrong_count != 0:
            fail(f"{name} observed {wrong_count} wrong or stale thumbnails")

    if tuple(names) != EXPECTED_SAMPLE_NAMES:
        fail("development sample names or order do not match the scenario contract")


def main() -> int:
    if len(sys.argv) != 2:
        print("usage: verify-timeline-performance.py REPORT.json", file=sys.stderr)
        return 64
    path = pathlib.Path(sys.argv[1])
    try:
        report = json.loads(
            path.read_text(encoding="utf-8"),
            object_pairs_hook=strict_object,
        )
        if not isinstance(report, dict):
            fail("report root must be an object")
        verify(cast(dict[str, object], report))
    except (OSError, UnicodeError, json.JSONDecodeError, ValueError) as failure:
        print(f"timeline performance development gate failed: {failure}", file=sys.stderr)
        return 1
    print(f"timeline performance development gate passed: {path}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
