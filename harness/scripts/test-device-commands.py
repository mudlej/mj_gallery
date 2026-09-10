#!/usr/bin/env python3

import json
import os
from pathlib import Path
import shlex
import shutil
import subprocess
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET


REPOSITORY = Path(__file__).resolve().parents[2]
FRONTENDS = ("root", "application")
SERIAL = "emulator-5556"
DEVICE = "pixel9a_api37_hw(AVD) - 17"
TEST_CLASS = "com.example.DeviceTest"
APP_EXCLUSIONS = [
    "-Pandroid.testInstrumentationRunnerArguments.notAnnotation="
    "com.mudlej.mjgallery.diagnostics.BackupRestoreDeviceControl,com.mudlej.mjgallery.TimelineGridInstalledControl",
    "-Pandroid.testInstrumentationRunnerArguments.notClass="
    "com.mudlej.mjgallery.diagnostics.RealProcessExitDiagnosticControlTest",
]
STUB = r'''
import json
import os
from pathlib import Path
import sys

program = sys.argv[1]
args = sys.argv[2:]
with open(os.environ["DEVICE_TEST_EVENTS"], "a") as events:
    events.write(json.dumps({"program": program, "argv": args,
                            "serial": os.environ.get("ANDROID_SERIAL"),
                            "sdk": os.environ.get("ANDROID_SDK_ROOT"),
                            "home": os.environ.get("ANDROID_HOME")}) + "\n")
status = int(os.environ.get("DEVICE_TEST_" + program.upper() + "_STATUS", "0"))
if status:
    print(program + ": actionable original failure", file=sys.stderr)
    sys.exit(status)
if program == "adb":
    assert args[:2] == ["-s", os.environ["ANDROID_SERIAL"]], args
    if args[2:] == ["emu", "avd", "name"] and os.environ.get("DEVICE_TEST_CONSOLE_STATUS"):
        print("adb: emulator console unavailable", file=sys.stderr)
        sys.exit(int(os.environ["DEVICE_TEST_CONSOLE_STATUS"]))
    outputs = {("get-state",): "device", ("get-serialno",): args[1],
               ("emu", "avd", "name"): "pixel9a_api37_hw\nOK",
               ("shell", "getprop", "ro.product.model"): "Pixel 9a",
               ("shell", "getprop", "ro.build.version.release"): "17"}
    overrides = json.loads(os.environ.get("DEVICE_TEST_ADB_OUTPUTS", "{}"))
    print(overrides.get(" ".join(args[2:]), outputs[tuple(args[2:])]))
if program == "gradle":
    output = Path(next(arg.split("=", 1)[1] for arg in args if arg.startswith("-PmjDeviceTestOutput=")))
    for report in json.loads(os.environ["DEVICE_TEST_REPORTS"]):
        path = output / report["relative"]
        path.parent.mkdir(parents=True, exist_ok=True)
        if "symlink" in report:
            path.symlink_to(report["symlink"])
        else:
            path.write_text(report["xml"])
    print(os.environ.get("DEVICE_TEST_GRADLE_OUTPUT", "BUILD SUCCESSFUL"))
'''


def report(*, scope=":library", device=DEVICE, flavor="", cases=None, attributes=None, properties=None):
    cases = cases if cases is not None else [(TEST_CLASS, "works", None)]
    suite = ET.Element("testsuite", {
        "name": TEST_CLASS, "tests": str(len(cases)), "failures": "0", "errors": "0",
        "skipped": str(sum(status == "skipped" for _, _, status in cases)),
    } | (attributes or {}))
    props = ET.SubElement(suite, "properties")
    for key, value in (properties if properties is not None else
                       [("project", scope), ("flavor", flavor), ("device", device)]):
        ET.SubElement(props, "property", name=key, value=value)
    for classname, name, status in cases:
        case = ET.SubElement(suite, "testcase", classname=classname, name=name, time="0.01")
        if status:
            ET.SubElement(case, status)
    return ET.tostring(suite, encoding="unicode")


class DeviceCommandsTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        just = shutil.which("just")
        if just is None:
            raise RuntimeError("These public-command tests require real just.")
        cls.just = just

    def setUp(self):
        temporary = tempfile.TemporaryDirectory(prefix="mj device commands ")
        self.addCleanup(temporary.cleanup)
        self.repository = Path(temporary.name) / "repository with spaces"
        self.application = self.repository / "application"
        self.scripts = self.repository / "harness/scripts"
        self.scripts.mkdir(parents=True)
        self.application.mkdir()
        for relative in ("justfile", "application/justfile", "application/settings.gradle.kts",
                         "harness/scripts/run-device-test.py", "harness/scripts/device-test.init.gradle"):
            shutil.copy2(REPOSITORY / relative, self.repository / relative)
        self.settings = self.application / "settings.gradle.kts"
        for scope in (":app", ":library", ":media", ":domain", ":feature:browse", ":benchmark", ":unlisted"):
            module = self.application / "src" / scope[1:].replace(":", "/")
            module.mkdir(parents=True)
            (module / "build.gradle.kts").write_text("// Fixture module.\n")
            source = module / "src/androidTest/kotlin/Fixture.kt"
            source.parent.mkdir(parents=True)
            if scope != ":domain":
                source.write_text("// Fixture instrumentation source.\n")
        self.sdk = self.repository / "checker chosen sdk"
        self.sdk.mkdir()
        for path, program in ((self.scripts / "check-android-environment.sh", "environment"),
                              (self.application / "gradlew", "gradle"),
                              (self.sdk / "platform-tools/adb", "adb")):
            path.parent.mkdir(parents=True, exist_ok=True)
            command = shlex.join([sys.executable, "-c", STUB, program]) + ' "$@"\n'
            if program == "environment":
                command += 'SDK_DIR="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$DEVICE_TEST_SDK}}"\n'
            path.write_text("#!/bin/bash\n" + command)
            path.chmod(0o755)
        self.events_file = self.repository / "events.jsonl"
        self.environment = {key: value for key, value in os.environ.items()
                            if not key.startswith(("JUST_", "DEVICE_TEST_", "ANDROID_")) and key not in
                            ("BASH_ENV", "ENV", "SHELLOPTS", "BASHOPTS")}
        self.environment.update(DEVICE_TEST_EVENTS=str(self.events_file), DEVICE_TEST_SDK=str(self.sdk),
                                ANDROID_SERIAL="must-not-select-this-device")

    def invoke(self, frontend, args=None, *, reports=None, environment=None):
        self.events_file.write_text("")
        command = [self.just]
        if frontend == "application":
            command += ["--justfile", str(self.application / "justfile")]
        if reports is None:
            reports = [{"relative": "results/connected/debug/device/TEST-fixture.xml", "xml": report()}]
        result = subprocess.run(
            command + ["test-device", *(args if args is not None else [SERIAL, ":library"])],
            cwd=self.repository, env=self.environment | {"DEVICE_TEST_REPORTS": json.dumps(reports)} | (environment or {}),
            text=True, capture_output=True, timeout=15, check=False,
        )
        return result, [json.loads(line) for line in self.events_file.read_text().splitlines()]

    def assert_rejected(self, cases):
        for frontend in FRONTENDS:
            for arguments in cases:
                with self.subTest(frontend=frontend, arguments=arguments):
                    result, events = self.invoke(frontend, arguments)
                    self.assertEqual(64, result.returncode, result.stdout + result.stderr)
                    self.assertEqual([], events)
                    self.assertEqual([], list(self.application.glob("src/**/build/reports/test-device")))

    def assert_success(self, result, events, *, serial=SERIAL, scope=":library", selector=None):
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn("Debug device tests passed:", result.stdout)
        adb_calls = [["get-state"], ["get-serialno"],
                     ["emu", "avd", "name"] if serial.startswith("emulator-") else
                     ["shell", "getprop", "ro.product.model"],
                     ["shell", "getprop", "ro.build.version.release"]]
        self.assertEqual(["environment", *(["adb"] * len(adb_calls)), "gradle"], [e["program"] for e in events])
        self.assertEqual(["build"], events[0]["argv"])
        for event, call in zip(events[1:-1], adb_calls):
            self.assertEqual(["-s", serial, *call], event["argv"])
        for event in events[1:]:
            self.assertEqual(serial, event["serial"])
            self.assertEqual(str(self.sdk), event["sdk"])
            self.assertEqual(str(self.sdk), event["home"])
        args = events[-1]["argv"].copy()
        output = next(arg for arg in args if arg.startswith("-PmjDeviceTestOutput="))
        args.remove(output)
        self.assertEqual(["-p", str(self.application), scope + ":connectedDebugAndroidTest",
                          "--dependency-verification", "strict", "--no-configuration-cache", "--stacktrace",
                          "--init-script", str(self.scripts / "device-test.init.gradle"),
                          "-PmjDeviceTestScope=" + scope, "-Pandroid.injected.device.serial=" + serial,
                          "-PmjTestBuildType=debug"] +
                         (["-Pandroid.testInstrumentationRunnerArguments.class=" + selector] if selector else []) +
                         (APP_EXCLUSIONS if scope == ":app" else []), args)
        if scope == ":app":
            for exclusion in APP_EXCLUSIONS:
                self.assertIn(exclusion.split("=", 1)[1], result.stdout)
            self.assertIn("host-control exclusions", result.stdout)
            self.assertIn("existing orchestrated lanes", result.stdout)
            self.assertLess(result.stdout.index("host-control exclusions"), result.stdout.index("BUILD SUCCESSFUL"))
        else:
            self.assertNotIn("host-control exclusions", result.stdout)
        invocation = Path(output.split("=", 1)[1])
        self.assertTrue(invocation.is_dir())
        self.assertIn(str(invocation), result.stdout)
        return invocation

    def assert_bad_report(self, xml, *, args=None, message=None, relative="results/connected/debug/device/TEST-fixture.xml"):
        for frontend in FRONTENDS:
            with self.subTest(frontend=frontend, xml=xml):
                result, events = self.invoke(frontend, args, reports=[{"relative": relative, "xml": xml}])
                self.assertEqual(65, result.returncode, result.stdout + result.stderr)
                self.assertEqual("gradle", events[-1]["program"])
                self.assertNotIn("Debug device tests passed:", result.stdout)
                if message:
                    self.assertIn(message, result.stderr)

    def test_required_argument_count_and_no_extra_flags(self):
        self.assert_rejected([[], [SERIAL], [SERIAL, ":library", TEST_CLASS, "extra"],
                              [SERIAL, ":library", TEST_CLASS, "environment"],
                              [SERIAL, ":library", TEST_CLASS, "--info"]])

    def test_invalid_serials(self):
        self.assert_rejected([[serial, ":library"] for serial in
                              ("", "-d", "--serial", "a,b", "a b", "a\n", "a\tb", "*", "a/b", ":app")])

    def test_exact_included_scope_required(self):
        self.assert_rejected([[SERIAL, scope] for scope in
                              ("", "library", "debug", "release", ":", "::app", ":APP", ":app:", ":app\n",
                               ":feature", ":feature/browse", ":../app", ":app:assembleRelease", ":unlisted", ":missing")])

    def test_filter_grammar(self):
        self.assert_rejected([[SERIAL, ":library", value] for value in
                              ("", "DeviceTest", "*DeviceTest", "com.example.*", "com.example.DeviceTest.*", "--offline",
                               "--dependency-verification=off", TEST_CLASS + "#", TEST_CLASS + "#m#n",
                               TEST_CLASS + "#works[0]", TEST_CLASS + "#some method", TEST_CLASS + "\n",
                               TEST_CLASS + ",com.example.OtherTest", "com..DeviceTest", "1com.example.Test")])

    def test_all_positions_preserve_injection_literals_without_execution(self):
        marker = self.repository / "injection executed"
        for literal in (f'$(touch "{marker}")', f'`touch "{marker}"`', f'"; touch "{marker}"; #',
                        "'$DEVICE_TEST_LITERAL'", '${DEVICE_TEST_LITERAL}'):
            for index in range(3):
                arguments = [SERIAL, ":library", TEST_CLASS]
                arguments[index] = literal
                self.assert_rejected([arguments])
                self.assertFalse(marker.exists())

    def test_empty_instrumentation_and_benchmark_rejected_before_work(self):
        self.assert_rejected([[SERIAL, ":domain"], [SERIAL, ":benchmark"], [SERIAL, ":domain", TEST_CLASS]])
        source = self.application / "src/library/src/androidTest/kotlin/Fixture.kt"
        source.write_text("")
        source.with_suffix(".xml").write_text("<fixture/>")
        self.assert_rejected([[SERIAL, ":library"]])

    def test_settings_membership_and_build_file_both_required(self):
        self.settings.write_text(self.settings.read_text().replace('    ":library",', '    // ":library",'))
        (self.application / "src/media/build.gradle.kts").unlink()
        self.assert_rejected([[SERIAL, ":library"], [SERIAL, ":media"]])

    def test_scope_mapping_and_filters(self):
        for frontend in FRONTENDS:
            for scope in (":app", ":library", ":media", ":feature:browse"):
                for selector in (None, TEST_CLASS, TEST_CLASS + "#works", TEST_CLASS + "$Nested#works"):
                    with self.subTest(frontend=frontend, scope=scope, selector=selector):
                        classname = selector.split("#")[0] if selector else TEST_CLASS
                        result, events = self.invoke(frontend, [SERIAL, scope] + ([selector] if selector else []),
                                                     reports=[{"relative": "results/connected/debug/device/TEST-fixture.xml",
                                                               "xml": report(scope=scope, cases=[(classname, "works", None)])}])
                        self.assert_success(result, events, scope=scope, selector=selector)

    def test_new_settings_module_with_java_sources_needs_no_wrapper_update(self):
        self.settings.write_text(self.settings.read_text() + '\ninclude(":new:testing")\n'
                                 'project(":new:testing").projectDir = file("src/custom-tests")\n')
        module = self.application / "src/custom-tests"
        source = module / "src/androidTest/java/Fixture.java"
        source.parent.mkdir(parents=True)
        source.write_text("// Java instrumentation source.\n")
        (module / "build.gradle.kts").write_text("// Fixture module.\n")
        for frontend in FRONTENDS:
            result, events = self.invoke(frontend, [SERIAL, ":new:testing"], reports=[{
                "relative": "results/connected/debug/device/TEST-fixture.xml", "xml": report(scope=":new:testing")}])
            invocation = self.assert_success(result, events, scope=":new:testing")
            self.assertTrue(invocation.is_relative_to(module / "build/reports/test-device"))

    def test_app_excluded_selection_cannot_pass_with_zero_results(self):
        selectors = (
            "com.mudlej.mjgallery.diagnostics.BackupRestoreDeviceProofTest",
            "com.mudlej.mjgallery.diagnostics.BackupRestoreDeviceProofTest#seedExcludedState",
            "com.mudlej.mjgallery.InstalledTimelineGridControlTest",
            "com.mudlej.mjgallery.InstalledTimelineGridControlTest#seedPinchAndAdaptiveGridPreferences",
            "com.mudlej.mjgallery.diagnostics.RealProcessExitDiagnosticControlTest",
            "com.mudlej.mjgallery.diagnostics.RealProcessExitDiagnosticControlTest#importRealProcessExit",
            "com.mudlej.mjgallery.InstalledMediaPermissionControlTest#verifyFullMediaPermission",
        )
        for frontend in FRONTENDS:
            for selector in selectors:
                for reports in ([], [{"relative": "results/connected/debug/TEST-empty.xml",
                                     "xml": report(scope=":app", cases=[])}]):
                    with self.subTest(frontend=frontend, selector=selector, reports=reports):
                        result, events = self.invoke(frontend, [SERIAL, ":app", selector], reports=reports)
                        self.assertEqual(65, result.returncode, result.stdout + result.stderr)
                        self.assertNotIn("Debug device tests passed:", result.stdout)
                        for exclusion in APP_EXCLUSIONS:
                            self.assertIn(exclusion, events[-1]["argv"])
                            self.assertIn(exclusion.split("=", 1)[1], result.stdout)
                        self.assertIn("-Pandroid.testInstrumentationRunnerArguments.class=" + selector, events[-1]["argv"])
                        self.assertIn("printed host-control exclusions", result.stderr)
                        self.assertIn("existing orchestrated lanes", result.stderr)

    def test_app_exclusions_do_not_suppress_product_failures(self):
        for frontend in FRONTENDS:
            for selector in (None, TEST_CLASS, TEST_CLASS + "#works"):
                for gradle_status, expected_status in (("0", 65), ("41", 41)):
                    with self.subTest(frontend=frontend, selector=selector, gradle_status=gradle_status):
                        result, events = self.invoke(
                            frontend, [SERIAL, ":app"] + ([selector] if selector else []),
                            environment={"DEVICE_TEST_GRADLE_STATUS": gradle_status},
                            reports=[{"relative": "results/connected/debug/TEST-failed.xml",
                                      "xml": report(scope=":app", cases=[(TEST_CLASS, "works", "failure")])}],
                        )
                        self.assertEqual(expected_status, result.returncode, result.stdout + result.stderr)
                        self.assertNotIn("Debug device tests passed:", result.stdout)
                        for exclusion in APP_EXCLUSIONS:
                            self.assertIn(exclusion, events[-1]["argv"])
                        self.assertIn("Failed or incomplete JUnit test" if gradle_status == "0" else
                                      "gradle: actionable original failure", result.stderr)

    def test_explicit_physical_and_tcp_serials(self):
        for frontend in FRONTENDS:
            for serial in ("ABC123", "192.0.2.1:5555", "adb-ABC._adb-tls-connect._tcp"):
                result, events = self.invoke(frontend, [serial, ":library"], reports=[{
                    "relative": "results/connected/debug/device/TEST-fixture.xml", "xml": report(device="Pixel 9a - 17")}])
                self.assert_success(result, events, serial=serial)

    def test_unavailable_emulator_console_uses_exact_serial_label(self):
        for frontend in FRONTENDS:
            for environment in ({"DEVICE_TEST_ADB_OUTPUTS": json.dumps({"emu avd name": ""})},
                                {"DEVICE_TEST_ADB_OUTPUTS": json.dumps({"emu avd name": "KO: console unavailable"})},
                                {"DEVICE_TEST_CONSOLE_STATUS": "1"}):
                with self.subTest(frontend=frontend, environment=environment):
                    result, events = self.invoke(frontend, environment=environment, reports=[{
                        "relative": "results/connected/debug/TEST-fixture.xml", "xml": report(device=SERIAL + " - 17")}])
                    self.assert_success(result, events)
                    self.assertIn(f"({SERIAL} - 17)", result.stdout)
                    for wrong_device in ("emulator-9999 - 17", DEVICE):
                        result, _ = self.invoke(frontend, environment=environment, reports=[{
                            "relative": "results/connected/debug/TEST-fixture.xml", "xml": report(device=wrong_device)}])
                        self.assertEqual(65, result.returncode, result.stderr)
                        self.assertIn("JUnit device mismatch", result.stderr)

    def test_actual_agp_testsuites_envelope(self):
        xml = '<testsuites tests="1" failures="0" errors="0" skipped="0">' + report() + '</testsuites>'
        for frontend in FRONTENDS:
            result, events = self.invoke(frontend, reports=[{
                "relative": "results/connected/debug/TEST-fixture.xml", "xml": xml}])
            self.assert_success(result, events)
        for broken in (xml.replace('failures="0"', 'failures="1"', 1),
                       xml.replace('errors="0"', 'errors="1"', 1),
                       xml.replace('tests="1"', 'tests="2"', 1),
                       xml.replace('skipped="0"', 'skipped="1"', 1),
                       xml.replace(report(), report(device="another-device")),
                       xml.replace(report(), report(cases=[(TEST_CLASS, "works", "failure")]))):
            self.assert_bad_report(broken)

    def test_sdk_is_selected_by_sourced_checker_not_path_or_wrapper_defaults(self):
        for frontend in FRONTENDS:
            for environment in ({}, {"ANDROID_SDK_ROOT": str(self.sdk), "ANDROID_HOME": "/wrong-sdk"},
                                {"ANDROID_HOME": str(self.sdk)}):
                result, events = self.invoke(frontend, environment=environment)
                self.assert_success(result, events)

    def test_environment_and_adb_errors_preserve_original_failure(self):
        for frontend in FRONTENDS:
            for program, status, expected in (("environment", 37, ["environment"]),
                                               ("adb", 39, ["environment", "adb"])):
                result, events = self.invoke(frontend, environment={"DEVICE_TEST_" + program.upper() + "_STATUS": str(status)})
                self.assertEqual(status, result.returncode, result.stderr)
                self.assertEqual(expected, [e["program"] for e in events])
                self.assertIn(program + ": actionable original failure", result.stderr)

    def test_offline_unauthorized_or_wrong_device_cannot_build(self):
        for frontend in FRONTENDS:
            for output in ({"get-state": "offline"}, {"get-state": "unauthorized"}, {"get-state": ""},
                           {"get-serialno": "emulator-5554"},
                           {"shell getprop ro.build.version.release": ""}):
                result, events = self.invoke(frontend, environment={"DEVICE_TEST_ADB_OUTPUTS": json.dumps(output)})
                self.assertEqual(69, result.returncode, result.stderr)
                self.assertNotIn("gradle", [e["program"] for e in events])

    def test_gradle_failure_is_not_masked_by_report_verification_or_retried(self):
        for frontend in FRONTENDS:
            result, events = self.invoke(frontend, reports=[], environment={"DEVICE_TEST_GRADLE_STATUS": "41"})
            self.assertEqual(41, result.returncode, result.stderr)
            self.assertEqual(1, sum(e["program"] == "gradle" for e in events))
            self.assertIn("gradle: actionable original failure", result.stderr)
            self.assertNotIn("No fresh JUnit", result.stderr)

    def test_no_source_up_to_date_and_missing_results_fail(self):
        for frontend in FRONTENDS:
            for output in ("BUILD SUCCESSFUL", "connectedDebugAndroidTest NO-SOURCE", "connectedDebugAndroidTest UP-TO-DATE",
                           "connectedDebugAndroidTest SKIPPED", "Starting 0 tests"):
                result, _ = self.invoke(frontend, reports=[], environment={"DEVICE_TEST_GRADLE_OUTPUT": output})
                self.assertEqual(65, result.returncode, result.stderr)
                self.assertIn("No fresh JUnit XML", result.stderr)

    def test_reruns_have_unique_output_and_cannot_reuse_previous_or_default_results(self):
        stale = self.application / "src/library/build/outputs/androidTest-results/connected/debug/TEST-old.xml"
        stale.parent.mkdir(parents=True)
        stale.write_text(report())
        for frontend in FRONTENDS:
            result, events = self.invoke(frontend)
            first = self.assert_success(result, events)
            result, events = self.invoke(frontend)
            second = self.assert_success(result, events)
            self.assertNotEqual(first, second)
            result, _ = self.invoke(frontend, reports=[])
            self.assertEqual(65, result.returncode, result.stderr)
            self.assertTrue(list(first.rglob("TEST-*.xml")))
            self.assertEqual(report(), stale.read_text())

    def test_zero_and_skipped_only_fail(self):
        self.assert_bad_report(report(cases=[]), message="No runnable tests")
        self.assert_bad_report(report(cases=[(TEST_CLASS, "works", "skipped")]), message="No runnable tests")
        for selector in (TEST_CLASS, TEST_CLASS + "#works"):
            for cases in ([], [(TEST_CLASS, "works", "skipped")]):
                self.assert_bad_report(report(cases=cases), args=[SERIAL, ":library", selector], message="No runnable tests")

    def test_empty_agp_envelope_reports_unmatched_selector(self):
        self.assert_bad_report(
            '<testsuites tests="0" failures="0" errors="0" skipped="0"/>',
            args=[SERIAL, ":library", TEST_CLASS + "#missing"],
            message="No runnable tests matched " + TEST_CLASS + "#missing",
        )

    def test_symlink_to_stale_report_cannot_supply_success(self):
        stale = self.repository / "stale-report.xml"
        stale.write_text(report())
        for frontend in FRONTENDS:
            result, _ = self.invoke(frontend, reports=[{
                "relative": "results/connected/debug/device/TEST-stale.xml", "symlink": str(stale)}])
            self.assertEqual(65, result.returncode, result.stderr)
            self.assertIn("outside this invocation", result.stderr)

    def test_failures_errors_and_inconsistent_counts_fail(self):
        for attributes in ({"failures": "1"}, {"errors": "1"}, {"tests": "0"}, {"tests": "2"},
                           {"tests": "-1"}, {"tests": "oops"}, {"errors": "-1"}, {"skipped": "1"}):
            self.assert_bad_report(report(attributes=attributes))
        for outcome in ("failure", "error"):
            self.assert_bad_report(report(cases=[(TEST_CLASS, "works", outcome)]))

    def test_missing_or_malformed_test_outcomes_fail(self):
        for xml in ("<testsuite", "<testsuites/>", report(cases=[("", "works", None)]),
                    report(cases=[(TEST_CLASS, "", None)]), report().replace('<testcase ', '<testcase status="notrun" ')):
            self.assert_bad_report(xml)

    def test_wrong_module_variant_or_selected_device_fails(self):
        for xml in (report(scope=":app"), report(flavor="release"), report(device="other(AVD) - 17"),
                    report(device="pixel9a_api37_hw(AVD) - 16"), report(properties=[]),
                    report(properties=[("project", ":library"), ("project", ":app")])):
            self.assert_bad_report(xml, message="mismatch")
        self.assert_bad_report(report(), relative="results/connected/release/TEST-fixture.xml", message="No fresh JUnit")

    def test_exact_class_and_method_coverage_required(self):
        for selector, cases in ((TEST_CLASS, [(TEST_CLASS + "Extra", "works", None)]),
                                (TEST_CLASS + "#works", [(TEST_CLASS, "worksExtra", None)]),
                                (TEST_CLASS + "#works", [(TEST_CLASS, "works", "skipped"), (TEST_CLASS, "other", None)]),
                                (TEST_CLASS, [(TEST_CLASS, "works", None), ("com.other.Test", "works", None)])):
            self.assert_bad_report(report(cases=cases), args=[SERIAL, ":library", selector], message="does not match")

    def test_parameterized_classes_and_mixed_skips_are_supported(self):
        xml = report(cases=[(TEST_CLASS, "works[0: a value]", None), (TEST_CLASS, "works[1: b]", "skipped")])
        for frontend in FRONTENDS:
            result, events = self.invoke(frontend, [SERIAL, ":library", TEST_CLASS], reports=[{
                "relative": "results/connected/debug/device/TEST-fixture.xml", "xml": xml}])
            self.assert_success(result, events, selector=TEST_CLASS)
            self.assertIn("1 executed", result.stdout)
        self.assert_bad_report(xml, args=[SERIAL, ":library", TEST_CLASS + "#works"], message="whole-class")

    def test_all_fresh_reports_are_checked_not_only_first_success(self):
        for frontend in FRONTENDS:
            result, _ = self.invoke(frontend, reports=[
                {"relative": "results/connected/debug/device/TEST-1.xml", "xml": report()},
                {"relative": "results/connected/debug/other/TEST-2.xml", "xml": report(device="other")},
            ])
            self.assertEqual(65, result.returncode, result.stderr)

    def test_help_explains_scope_lease_and_parameterized_boundary_without_work(self):
        for frontend in FRONTENDS:
            result, events = self.invoke(frontend, ["--help"])
            self.assertEqual(0, result.returncode, result.stderr)
            self.assertEqual([], events)
            for expected in ("<serial> <scope> [filter]", "lease", "Parameterized", "No emulator starts",
                             "backup/restore", "process-exit", "permission", "installed-grid",
                             "existing orchestrated lanes", "including explicit filters"):
                self.assertIn(expected, result.stdout)


if __name__ == "__main__":
    unittest.main()
