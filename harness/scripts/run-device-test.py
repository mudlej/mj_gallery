#!/usr/bin/env python3

import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET


HELP = """Usage: just test-device <serial> <scope> [filter]
Debug instrumentation only, on an already running, explicitly selected adb serial.
Scope: exact included module with src/androidTest Java/Kotlin sources; no :benchmark.
Filter: exact fully qualified ASCII class or Class#method; no patterns or Gradle flags.
Nested classes use '$'. Parameterized tests require a whole-class filter, not #method.
This installs/runs debug test APKs through AGP; use a device with disposable app data.
:app excludes host-controlled backup/restore, process-exit, permission, accessibility,
and installed-grid phases, including explicit filters; these remain in existing orchestrated lanes.
No emulator starts, benchmarks, release proof, or physical qualification.
"""
IDENTIFIER = r"[A-Za-z_$][A-Za-z0-9_$]*"
CLASS = rf"{IDENTIFIER}(?:\.{IDENTIFIER})+"


def fail(message, status=65):
    print(f"Device test error: {message}", file=sys.stderr)
    raise SystemExit(status)


def main():
    arguments = sys.argv[1:]
    if arguments == ["--help"]:
        print(HELP, end="")
        return
    if len(arguments) not in (2, 3):
        fail(HELP, 64)
    serial, scope = arguments[:2]
    selector = arguments[2] if len(arguments) == 3 else None
    if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._:-]*", serial):
        fail("Serial must be one explicit adb serial, without whitespace or flags.", 64)
    if not re.fullmatch(r":[A-Za-z0-9_-]+(?::[A-Za-z0-9_-]+)*", scope):
        fail("Scope must be an exact included Gradle module path, such as :library.", 64)
    if selector is not None and not re.fullmatch(rf"{CLASS}(?:#{IDENTIFIER})?", selector):
        fail("Filter must be an exact fully qualified class or Class#method. "
             "Parameterized tests require whole-class selection; no patterns or flags.", 64)

    scripts = Path(__file__).resolve().parent
    application = scripts.parents[1] / "application"
    settings = re.sub(r"/\*.*?\*/|//[^\n]*", "", (application / "settings.gradle.kts").read_text(), flags=re.S)
    included = re.findall(r'"(:[A-Za-z0-9_:-]+)"', "".join(re.findall(r"\binclude\s*\((.*?)\)", settings, re.S)))
    directories = dict(re.findall(r'project\("([^"]+)"\)\.projectDir\s*=\s*file\("([^"]+)"\)', settings))
    module = (application / directories.get(scope, "")).resolve()
    if scope not in included or scope not in directories or not (module / "build.gradle.kts").is_file():
        fail(f"Unknown module: {scope}", 64)
    if not module.is_relative_to(application / "src"):
        fail(f"Scope is outside the production source graph: {scope}", 64)
    if scope == ":benchmark":
        fail(":benchmark is not part of the debug device-test command.", 64)
    if not any(p.is_file() and p.suffix in (".kt", ".java") and p.stat().st_size
               for p in (module / "src/androidTest").rglob("*")):
        fail(f"No androidTest Java/Kotlin sources in {scope}.", 64)

    sdk = subprocess.run(
        ["bash", "-euo", "pipefail", "-c", 'source "$1" build >&2; printf "%s" "$SDK_DIR"',
         "device-test-environment", str(scripts / "check-android-environment.sh")],
        check=True, text=True, stdout=subprocess.PIPE,
    ).stdout
    environment = os.environ | {"ANDROID_SDK_ROOT": sdk, "ANDROID_HOME": sdk, "ANDROID_SERIAL": serial}

    def adb(*args):
        return subprocess.run([str(Path(sdk) / "platform-tools/adb"), "-s", serial, *args],
                              env=environment, check=True, text=True, stdout=subprocess.PIPE).stdout.strip()

    if adb("get-state") != "device":
        fail(f"Device {serial} is not online; start/authorize it separately.", 69)
    if adb("get-serialno") != serial:
        fail(f"adb did not confirm the selected serial {serial}.", 69)
    if re.fullmatch(r"emulator-[0-9]+", serial):
        try:
            avd = adb("emu", "avd", "name").splitlines()
        except subprocess.CalledProcessError:
            avd = []
        device_name = avd[0] + "(AVD)" if len(avd) == 2 and avd[0] and avd[1] == "OK" else serial
    else:
        device_name = adb("shell", "getprop", "ro.product.model") or serial
    release = adb("shell", "getprop", "ro.build.version.release")
    if not release:
        fail(f"Could not identify the Android release for {serial}.", 69)
    device_name += " - " + release

    report_root = module / "build/reports/test-device"
    report_root.mkdir(parents=True, exist_ok=True)
    invocation = Path(tempfile.mkdtemp(prefix="run-", dir=report_root))
    print(f"Debug device tests: {scope} on {serial} ({device_name}); reports: {invocation}", flush=True)
    command = [str(application / "gradlew"), "-p", str(application), f"{scope}:connectedDebugAndroidTest",
               "--dependency-verification", "strict", "--no-configuration-cache", "--stacktrace",
               "--init-script", str(scripts / "device-test.init.gradle"),
               f"-PmjDeviceTestScope={scope}", f"-PmjDeviceTestOutput={invocation}",
               f"-Pandroid.injected.device.serial={serial}", "-PmjTestBuildType=debug"]
    if selector:
        command.append(f"-Pandroid.testInstrumentationRunnerArguments.class={selector}")
    exclusion_hint = ""
    if scope == ":app":
        print(":app host-control exclusions (including explicit filters):", flush=True)
        for argument, excluded in (
            ("notAnnotation", "com.mudlej.mjgallery.diagnostics.BackupRestoreDeviceControl,"
             "com.mudlej.mjgallery.TimelineGridInstalledControl"),
            ("notClass", "com.mudlej.mjgallery.diagnostics.RealProcessExitDiagnosticControlTest"),
        ):
            command.append(f"-Pandroid.testInstrumentationRunnerArguments.{argument}={excluded}")
            print(f"  {argument}: {excluded}", flush=True)
        print("Host-controlled phases remain in existing orchestrated lanes.", flush=True)
        exclusion_hint = " Check the printed host-control exclusions; use existing orchestrated lanes for those phases."
    subprocess.run(command, env=environment, check=True)

    reports = sorted((invocation / "results/connected/debug").rglob("TEST-*.xml"))
    if not reports:
        fail(f"No fresh JUnit XML for {scope} on {serial}; no runnable tests (or task skipped). See {invocation}.{exclusion_hint}")
    executed = 0
    for report in reports:
        if not report.resolve().is_relative_to(invocation):
            fail(f"JUnit report points outside this invocation: {report}")
        root = ET.parse(report).getroot()
        suites = root.findall("testsuite") if root.tag == "testsuites" else [root]
        if not suites:
            fail(f"No runnable tests matched {selector or scope} on {serial}. See {report}.{exclusion_hint}")
        if any(suite.tag != "testsuite" for suite in suites):
            fail(f"Unexpected JUnit report shape: {report}")
        if root.tag == "testsuites":
            for key in ("tests", "failures", "errors", "skipped"):
                if key in root.attrib and int(root.attrib[key]) != sum(int(suite.get(key, "0")) for suite in suites):
                    fail(f"Inconsistent JUnit aggregate {key} count: {report}")
        for suite in suites:
            for key, expected in (("project", scope), ("flavor", ""), ("device", device_name)):
                values = [p.get("value") for p in suite.findall("properties/property") if p.get("name") == key]
                if values != [expected]:
                    fail(f"JUnit {key} mismatch for {scope} on {serial}: {values!r}; expected {expected!r}: {report}")
            cases = suite.findall("testcase")
            counts = {key: int(suite.get(key, "0")) for key in ("tests", "failures", "errors")}
            if counts["tests"] != len(cases) or counts["failures"] != 0 or counts["errors"] != 0:
                fail(f"Failed/inconsistent JUnit counts {counts}: {report}")
            skipped = sum(case.find("skipped") is not None for case in cases)
            if int(suite.get("skipped", str(skipped))) != skipped:
                fail(f"Inconsistent JUnit skipped count: {report}")
            for case in cases:
                name, method = case.get("classname", ""), case.get("name", "")
                if not name or not method or case.find("failure") is not None or case.find("error") is not None:
                    fail(f"Failed or incomplete JUnit test {name}#{method}: {report}")
                if selector:
                    wanted_class, _, wanted_method = selector.partition("#")
                    if name != wanted_class or (wanted_method and method != wanted_method):
                        fail(f"JUnit test {name}#{method} does not match {selector}. "
                             f"Use whole-class selection for parameterized tests. See {report}")
                if case.get("status", "run") != "run":
                    fail(f"Non-runnable JUnit test {name}#{method}: {report}")
                executed += case.find("skipped") is None
    if not executed:
        fail(f"No runnable tests executed for {selector or scope} on {serial} (zero or skipped-only). See {invocation}.{exclusion_hint}")
    print(f"Debug device tests passed: {executed} executed for {selector or scope} on {serial}.")


if __name__ == "__main__":
    try:
        main()
    except subprocess.CalledProcessError as error:
        sys.exit(error.returncode if error.returncode > 0 else 128 - error.returncode)
    except (OSError, ValueError, ET.ParseError) as error:
        fail(str(error))
