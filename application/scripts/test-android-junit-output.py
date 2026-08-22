#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 Mudlej
# SPDX-License-Identifier: GPL-3.0-or-later


from __future__ import annotations

from pathlib import Path
import subprocess


ROOT = Path(__file__).resolve().parents[1]
PARSER = ROOT / "scripts/verify-android-junit-output.py"
PINNED_PYTHON = Path("/usr/bin/python3.11")
EXPECTED = (
    "com.mudlej.mjgallery.releasecontrol.ReleaseDiagnosticControlTest"
    "#exactMinifiedReleaseSanitizesExportsAndGrantsTheSharesheetTarget",
    "com.mudlej.mjgallery.releasecontrol.ReleaseInstalledShellControlTest"
    "#minifiedProductionShellRetainsRoutesResourcesAdaptiveSemanticsAndPreferences",
)
EXTRA = "com.mudlej.mjgallery.releasecontrol.UnexpectedReleaseTest#forgedControl"


def status_record(test: str, current: int, count: int, code: int) -> str:
    class_name, method_name = test.split("#", 1)
    return "\n".join(
        (
            "INSTRUMENTATION_STATUS: id=AndroidJUnitRunner",
            f"INSTRUMENTATION_STATUS: numtests={count}",
            f"INSTRUMENTATION_STATUS: class={class_name}",
            f"INSTRUMENTATION_STATUS: test={method_name}",
            f"INSTRUMENTATION_STATUS: current={current}",
            "INSTRUMENTATION_STATUS: stream=.",
            f"INSTRUMENTATION_STATUS_CODE: {code}",
        )
    )
def receipt_status_record(*, code: int = 2, include_reserved_field: bool = False) -> str:
    fields = ["INSTRUMENTATION_STATUS: mjReceipt=durable-value"]
    if include_reserved_field:
        fields.append("INSTRUMENTATION_STATUS: current=1")
    fields.append(f"INSTRUMENTATION_STATUS_CODE: {code}")
    return "\n".join(fields)



def runner_output(
    tests: tuple[str, ...],
    *,
    declared_count: int | None = None,
    omit_completion: frozenset[str] = frozenset(),
) -> str:
    count = len(tests) if declared_count is None else declared_count
    records: list[str] = []
    for current, test in enumerate(tests, start=1):
        records.append(status_record(test, current, count, 1))
        if test not in omit_completion:
            records.append(status_record(test, current, count, 0))
    records.extend(
        (
            "INSTRUMENTATION_RESULT: stream=",
            f"OK ({len(tests)} tests)",
            "INSTRUMENTATION_CODE: -1",
        )
    )
    return "\n".join(records) + "\n"


def verify(output: str) -> subprocess.CompletedProcess[str]:
    return subprocess.run(
        [str(PINNED_PYTHON), str(PARSER), *EXPECTED],
        input=output,
        check=False,
        capture_output=True,
        text=True,
    )


def require_pass(label: str, output: str) -> None:
    result = verify(output)
    if result.returncode != 0:
        raise AssertionError(f"{label} unexpectedly failed: {result.stderr}")


def require_failure(label: str, output: str) -> None:
    result = verify(output)
    if result.returncode == 0:
        raise AssertionError(f"controlled mutation unexpectedly passed: {label}")
    if "AndroidJUnitRunner evidence rejected:" not in result.stderr:
        raise AssertionError(f"{label} failed outside the evidence parser: {result.stderr}")


def main() -> None:
    require_pass("exact intended release controls", runner_output(EXPECTED))
    exact_with_receipt = runner_output(EXPECTED).replace(
        status_record(EXPECTED[0], 1, len(EXPECTED), 0),
        receipt_status_record() + "\n" + status_record(EXPECTED[0], 1, len(EXPECTED), 0),
        1,
    )
    require_pass("exact controls with an auxiliary durable receipt", exact_with_receipt)
    require_failure(
        "auxiliary receipt with a reserved accounting field",
        exact_with_receipt.replace(
            receipt_status_record(),
            receipt_status_record(include_reserved_field=True),
            1,
        ),
    )
    require_failure(
        "auxiliary receipt with an unsupported status code",
        exact_with_receipt.replace(receipt_status_record(), receipt_status_record(code=3), 1),
    )

    require_failure(
        "English zero-test success summary",
        "INSTRUMENTATION_RESULT: stream=\nOK (0 tests)\nINSTRUMENTATION_CODE: -1\n",
    )
    require_failure(
        "dropped intended class and method",
        runner_output(EXPECTED[:1], declared_count=len(EXPECTED)),
    )
    require_failure(
        "unexpected extra test",
        runner_output((*EXPECTED, EXTRA), declared_count=len(EXPECTED)),
    )

    exact = runner_output(EXPECTED)
    duplicate_start = status_record(EXPECTED[0], 1, len(EXPECTED), 1)
    require_failure(
        "duplicate test status",
        exact.replace(duplicate_start, duplicate_start + "\n" + duplicate_start, 1),
    )
    require_failure(
        "omitted successful completion",
        runner_output(EXPECTED, omit_completion=frozenset((EXPECTED[1],))),
    )
    require_failure(
        "aborted test status",
        exact.replace(
            status_record(EXPECTED[1], 2, len(EXPECTED), 0),
            status_record(EXPECTED[1], 2, len(EXPECTED), -2),
            1,
        ),
    )
    require_failure("generic forged OK text", "OK (2 tests)\n")
    require_failure(
        "forged summary and successful final code without statuses",
        "INSTRUMENTATION_RESULT: stream=\nOK (2 tests)\nINSTRUMENTATION_CODE: -1\n",
    )

    print("all AndroidJUnitRunner evidence mutations failed as required")


if __name__ == "__main__":
    main()
