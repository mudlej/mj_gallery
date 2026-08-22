#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 Mudlej
# SPDX-License-Identifier: GPL-3.0-or-later


from __future__ import annotations

from dataclasses import dataclass
import re
import sys


STATUS_PREFIX = "INSTRUMENTATION_STATUS: "
STATUS_CODE_PREFIX = "INSTRUMENTATION_STATUS_CODE: "
RESULT_PREFIX = "INSTRUMENTATION_RESULT: "
FINAL_CODE_PREFIX = "INSTRUMENTATION_CODE: "
RUNNER_ID = "AndroidJUnitRunner"
INTEGER = re.compile(r"-?[0-9]+\Z")
AUXILIARY_STATUS_CODE = 2
TEST_ACCOUNTING_FIELDS = frozenset(("class", "test", "id", "current", "numtests"))


class InstrumentationOutputError(ValueError):
    pass


@dataclass(frozen=True)
class StatusRecord:
    values: dict[str, tuple[str, ...]]
    code: int


def parse_field(line: str, prefix: str, label: str) -> tuple[str, str]:
    field = line.removeprefix(prefix)
    key, separator, value = field.partition("=")
    if not separator or not key:
        raise InstrumentationOutputError(f"malformed {label} field: {line!r}")
    return key, value


def parse_code(line: str, prefix: str, label: str) -> int:
    value = line.removeprefix(prefix)
    if not INTEGER.fullmatch(value):
        raise InstrumentationOutputError(f"malformed {label}: {line!r}")
    return int(value)


def one(record: StatusRecord, key: str) -> str:
    values = record.values.get(key, ())
    if len(values) != 1:
        raise InstrumentationOutputError(
            f"status record has {len(values)} {key!r} fields; expected exactly one"
        )
    return values[0]


def verify_android_junit_output(output: str, expected_tests: tuple[str, ...]) -> None:
    if not expected_tests:
        raise InstrumentationOutputError("expected release test contract is empty")
    if len(set(expected_tests)) != len(expected_tests):
        raise InstrumentationOutputError("expected release test contract contains duplicates")
    for test in expected_tests:
        class_name, separator, method_name = test.partition("#")
        if not separator or not class_name or not method_name or "#" in method_name:
            raise InstrumentationOutputError(f"invalid expected class#method selector: {test!r}")

    pending: dict[str, list[str]] = {}
    records: list[StatusRecord] = []
    result_fields: dict[str, list[str]] = {}
    final_codes: list[int] = []
    final_seen = False

    for raw_line in output.splitlines():
        line = raw_line.removesuffix("\r")
        if line.startswith(STATUS_PREFIX):
            if final_seen:
                raise InstrumentationOutputError("status field appeared after final instrumentation code")
            key, value = parse_field(line, STATUS_PREFIX, "status")
            pending.setdefault(key, []).append(value)
        elif line.startswith(STATUS_CODE_PREFIX):
            if final_seen:
                raise InstrumentationOutputError("status code appeared after final instrumentation code")
            if not pending:
                raise InstrumentationOutputError("status code has no preceding status record")
            code = parse_code(line, STATUS_CODE_PREFIX, "status code")
            records.append(
                StatusRecord(
                    values={key: tuple(values) for key, values in pending.items()},
                    code=code,
                )
            )
            pending = {}
        elif line.startswith(RESULT_PREFIX):
            if final_seen:
                raise InstrumentationOutputError("result field appeared after final instrumentation code")
            if pending:
                raise InstrumentationOutputError("unterminated status record before result record")
            key, value = parse_field(line, RESULT_PREFIX, "result")
            result_fields.setdefault(key, []).append(value)
        elif line.startswith(FINAL_CODE_PREFIX):
            if pending:
                raise InstrumentationOutputError("unterminated status record before final code")
            final_codes.append(parse_code(line, FINAL_CODE_PREFIX, "final instrumentation code"))
            final_seen = True
        elif line.startswith("INSTRUMENTATION_STATUS"):
            raise InstrumentationOutputError(f"malformed status protocol line: {line!r}")
        elif line.startswith("INSTRUMENTATION_RESULT") or line.startswith("INSTRUMENTATION_CODE"):
            raise InstrumentationOutputError(f"malformed result protocol line: {line!r}")
        elif line.startswith("INSTRUMENTATION_FAILED:") or line.startswith("INSTRUMENTATION_ABORTED:"):
            raise InstrumentationOutputError(f"runner aborted: {line}")

    if pending:
        raise InstrumentationOutputError("unterminated final status record")
    if final_codes != [-1]:
        raise InstrumentationOutputError(
            f"runner final codes were {final_codes!r}; expected one successful -1 code"
        )
    if set(result_fields) != {"stream"} or len(result_fields["stream"]) != 1:
        raise InstrumentationOutputError(
            "successful runner must emit exactly one INSTRUMENTATION_RESULT stream field"
        )

    expected = set(expected_tests)
    expected_count = len(expected_tests)
    started: dict[str, int] = {}
    completed: dict[str, int] = {}

    for record in records:
        accounting_fields = TEST_ACCOUNTING_FIELDS.intersection(record.values)
        if not accounting_fields:
            if record.code != AUXILIARY_STATUS_CODE:
                raise InstrumentationOutputError(
                    f"non-test status record used unsupported code {record.code}"
                )
            continue
        if "class" not in accounting_fields or "test" not in accounting_fields:
            raise InstrumentationOutputError(
                "status record partially supplied reserved test-accounting fields"
            )

        class_name = one(record, "class")
        method_name = one(record, "test")
        runner_id = one(record, "id")
        current_text = one(record, "current")
        count_text = one(record, "numtests")
        test = f"{class_name}#{method_name}"

        if runner_id != RUNNER_ID:
            raise InstrumentationOutputError(f"unexpected runner id for {test}: {runner_id!r}")
        if not current_text.isascii() or not current_text.isdecimal():
            raise InstrumentationOutputError(f"invalid current test index for {test}: {current_text!r}")
        if not count_text.isascii() or not count_text.isdecimal():
            raise InstrumentationOutputError(f"invalid declared test count for {test}: {count_text!r}")
        current = int(current_text)
        declared_count = int(count_text)
        if declared_count != expected_count:
            raise InstrumentationOutputError(
                f"runner declared {declared_count} tests for {test}; selector contract requires {expected_count}"
            )
        if not 1 <= current <= expected_count:
            raise InstrumentationOutputError(f"test index {current} is outside 1..{expected_count} for {test}")
        if test not in expected:
            raise InstrumentationOutputError(f"unexpected release test: {test}")

        if record.code == 1:
            if test in started:
                raise InstrumentationOutputError(f"duplicate start status for release test: {test}")
            if current in started.values():
                raise InstrumentationOutputError(f"duplicate current test index {current}")
            started[test] = current
        elif record.code == 0:
            if test not in started:
                raise InstrumentationOutputError(f"completion without start for release test: {test}")
            if test in completed:
                raise InstrumentationOutputError(f"duplicate completion status for release test: {test}")
            if started[test] != current:
                raise InstrumentationOutputError(
                    f"test index changed from {started[test]} to {current} for {test}"
                )
            completed[test] = current
        else:
            raise InstrumentationOutputError(
                f"release test {test} completed with non-success status code {record.code}"
            )

    missing_starts = expected.difference(started)
    missing_completions = expected.difference(completed)
    if missing_starts:
        raise InstrumentationOutputError(
            "release tests never started: " + ", ".join(sorted(missing_starts))
        )
    if missing_completions:
        raise InstrumentationOutputError(
            "release tests did not complete successfully: " + ", ".join(sorted(missing_completions))
        )
    if len(completed) != expected_count or set(completed.values()) != set(range(1, expected_count + 1)):
        raise InstrumentationOutputError(
            f"completed test accounting does not exactly cover {expected_count} selector entries"
        )


def main(arguments: list[str]) -> int:
    if not arguments:
        print("usage: verify-android-junit-output.py CLASS#METHOD [...]", file=sys.stderr)
        return 64
    try:
        verify_android_junit_output(sys.stdin.read(), tuple(arguments))
    except InstrumentationOutputError as error:
        print(f"AndroidJUnitRunner evidence rejected: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
