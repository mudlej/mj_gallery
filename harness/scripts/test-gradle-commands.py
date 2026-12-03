#!/usr/bin/env python3

import json
import os
import pathlib
import re
import shlex
import shutil
import subprocess
import sys
import tempfile
import unittest
import zipfile


REPOSITORY = pathlib.Path(__file__).resolve().parents[2]
FRONTENDS = ("root", "application")
STUB = """
import json
import os
import sys

program = sys.argv[1]
arguments = sys.argv[2:]
with open(os.environ["COMMAND_TEST_EVENTS"], "a", encoding="utf-8") as events:
    events.write(json.dumps({
        "program": program,
        "argv": arguments,
        "cwd": os.getcwd(),
    }) + "\\n")
if program == "java":
    print(os.environ.get("COMMAND_TEST_JAVA_VERSION", 'openjdk version "17.0.12"'), file=sys.stderr)
phase = ""
if program == "gradle":
    if "--write-verification-metadata" in arguments:
        phase = "_WRITE"
    elif "--dependency-verification" in arguments or "--dependency-verification=strict" in arguments:
        phase = "_STRICT"
status = os.environ.get(
    "COMMAND_TEST_" + program.upper() + phase + "_STATUS",
    os.environ.get("COMMAND_TEST_" + program.upper() + "_STATUS", "0"),
)
sys.exit(int(status))
"""


class GradleCommandsTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.just = shutil.which("just")
        if cls.just is None:
            raise RuntimeError("These public-command regression tests require real just.")
        dispatcher = REPOSITORY / "harness/scripts/run-gradle-command.sh"
        if not dispatcher.is_file():
            raise AssertionError(f"Command implementation not available yet: {dispatcher}")

    def setUp(self) -> None:
        temporary = tempfile.TemporaryDirectory(prefix="mj gradle commands ")
        self.addCleanup(temporary.cleanup)
        self.temporary = pathlib.Path(temporary.name)
        self.repository = self.temporary / "repository with spaces"
        self.application = self.repository / "application"
        self.scripts = self.repository / "harness/scripts"
        self.application.mkdir(parents=True)
        self.scripts.mkdir(parents=True)
        for relative in (
            "justfile",
            "application/justfile",
            "application/settings.gradle.kts",
            "application/scripts/check-kotlin-size.py",
            "application/scripts/test-kotlin-size.py",
            "harness/scripts/run-gradle-command.sh",
            "application/scripts/order-bundle-entries.py",
            "application/scripts/zip_entries.py",
        ):
            (self.repository / relative).parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(REPOSITORY / relative, self.repository / relative)
        for module in (
            "app", "domain", "preferences", "diagnostics", "library", "media", "design",
            "feature/browse", "feature/viewer", "feature/memories", "feature/editor",
            "feature/settings", "benchmark", "unlisted",
        ):
            directory = self.application / "src" / module
            directory.mkdir(parents=True)
            (directory / "build.gradle.kts").write_text("// Fixture module.\n", encoding="utf-8")
        for path, program in (
            (self.scripts / "check-android-environment.sh", "environment"),
            (self.application / "gradlew", "gradle"),
        ):
            path.write_text(
                "#!/bin/bash\nexec "
                + shlex.join([sys.executable, "-c", STUB, program])
                + ' "$@"\n',
                encoding="utf-8",
            )
            path.chmod(0o755)
        reset = self.application / "scripts/reset-verification-metadata.py"
        reset.parent.mkdir(parents=True, exist_ok=True)
        reset.write_text('import sys\nsys.argv.insert(1, "reset")\n' + STUB, encoding="utf-8")
        self.events_file = self.temporary / "events.jsonl"
        self.environment = os.environ.copy()
        for key in tuple(self.environment):
            if key.startswith(("JUST_", "COMMAND_TEST_")) or key in (
                "BASH_ENV", "ENV", "SHELLOPTS", "BASHOPTS",
            ):
                self.environment.pop(key)
        self.environment.update(
            COMMAND_TEST_EVENTS=str(self.events_file),
            COMMAND_TEST_ENVIRONMENT_STATUS="0",
            COMMAND_TEST_GRADLE_STATUS="0",
            COMMAND_TEST_LITERAL="must-not-expand",
        )

    def invoke(self, frontend, arguments, *, dry_run=False, environment=None):
        self.events_file.write_text("", encoding="utf-8")
        command = [self.just]
        if frontend == "application":
            command += ["--justfile", str(self.application / "justfile")]
        if dry_run:
            command.append("--dry-run")
        command += arguments
        result = subprocess.run(
            command,
            cwd=self.repository,
            env=self.environment | (environment or {}),
            text=True,
            capture_output=True,
            timeout=15,
            check=False,
        )
        events = [json.loads(line) for line in self.events_file.read_text().splitlines()]
        return result, events

    def instrument_size_checker(self):
        checker = self.application / "scripts/check-kotlin-size.py"
        implementation = checker.with_name("check-kotlin-size-implementation.py")
        checker.rename(implementation)
        checker.write_text(
            """#!/usr/bin/env python3
import json
import os
import pathlib
import sys

with open(os.environ["COMMAND_TEST_EVENTS"], "a", encoding="utf-8") as events:
    events.write(json.dumps({
        "program": "size",
        "argv": sys.argv[1:],
        "cwd": os.getcwd(),
    }) + "\\n")
status = os.environ.get("COMMAND_TEST_SIZE_STATUS")
if status is not None:
    raise SystemExit(int(status))
implementation = pathlib.Path(__file__).with_name("check-kotlin-size-implementation.py")
os.execv(sys.executable, [sys.executable, str(implementation), *sys.argv[1:]])
""",
            encoding="utf-8",
        )

    def assert_gradle(self, result, events, expected, *, status=0):
        self.assertEqual(status, result.returncode, result.stdout + result.stderr)
        self.assertEqual(["environment", "gradle"], [event["program"] for event in events])
        self.assertEqual(["build"], events[0]["argv"])
        arguments = events[1]["argv"].copy()
        project = pathlib.Path(events[1]["cwd"])
        for flag in ("-p", "--project-dir"):
            if flag in arguments:
                index = arguments.index(flag)
                project = pathlib.Path(arguments[index + 1])
                del arguments[index:index + 2]
        self.assertEqual(self.application, project.resolve())
        if "--dependency-verification" in arguments:
            index = arguments.index("--dependency-verification")
            self.assertEqual("strict", arguments[index + 1])
            del arguments[index:index + 2]
        else:
            self.assertIn("--dependency-verification=strict", arguments)
            arguments.remove("--dependency-verification=strict")
        if "--stacktrace" in arguments:
            arguments.remove("--stacktrace")
        if "--tests" in expected:
            required_task = "-PmjFilteredTestTask=" + expected[0]
            self.assertIn(required_task, arguments)
            arguments.remove(required_task)
        self.assertEqual(expected, arguments)

    def assert_cases(self, cases):
        for frontend in FRONTENDS:
            for arguments, expected in cases:
                with self.subTest(frontend=frontend, arguments=arguments):
                    result, events = self.invoke(frontend, arguments)
                    self.assert_gradle(result, events, expected)

    def assert_rejected(self, cases):
        for frontend in FRONTENDS:
            for arguments in cases:
                with self.subTest(frontend=frontend, arguments=arguments):
                    result, events = self.invoke(frontend, arguments)
                    self.assertEqual([], events, result.stdout + result.stderr)
                    self.assertNotEqual(0, result.returncode, result.stdout + result.stderr)

    def test_build_debug_defaults_to_app(self):
        self.assert_cases([(["build", "debug"], [":app:assembleDebug"])])

    def test_build_release_defaults_to_app(self):
        self.assert_cases([(["build", "release"], [":app:assembleRelease"])])

    def test_build_release_all_builds_abi_apks_and_an_ordered_bundle(self):
        outputs = self.application / "src/app/build/outputs"
        symbols = [f"BUNDLE-METADATA/com.android.tools.build.debugsymbols/{abi}/libx.so.sym"
                   for abi in ("x86", "arm64-v8a", "x86_64", "armeabi-v7a")]
        for frontend in FRONTENDS:
            with self.subTest(frontend=frontend):
                for abi in ("armeabi-v7a", "arm64-v8a", "x86", "x86_64"):
                    apk = outputs / f"apk/release/app-{abi}-release-unsigned.apk"
                    apk.parent.mkdir(parents=True, exist_ok=True)
                    apk.write_bytes(abi.encode())
                bundle = outputs / "bundle/release/app-release.aab"
                bundle.parent.mkdir(parents=True, exist_ok=True)
                with zipfile.ZipFile(bundle, "w") as archive:
                    for name in ["BundleConfig.pb", *symbols]:
                        archive.writestr(name, name)
                result, events = self.invoke(frontend, ["build", "release", "all"])
                self.assertEqual(0, result.returncode, result.stdout + result.stderr)
                gradle = [event["argv"] for event in events if event["program"] == "gradle"]
                self.assertEqual(2, len(gradle))
                self.assertIn("-PmjAbiApks", gradle[0])
                self.assertIn(":app:assembleRelease", gradle[0])
                self.assertNotIn(":app:bundleRelease", gradle[0])
                self.assertNotIn("-PmjAbiApks", gradle[1])
                self.assertEqual([":app:assembleRelease", ":app:bundleRelease"],
                                 [argument for argument in gradle[1] if argument.startswith(":")])
                self.assertEqual(["app-arm64-v8a-release-unsigned.apk", "app-armeabi-v7a-release-unsigned.apk",
                                  "app-x86-release-unsigned.apk", "app-x86_64-release-unsigned.apk"],
                                 sorted(path.name for path in (outputs / "apk/release-abi").iterdir()))
                with zipfile.ZipFile(bundle) as archive:
                    self.assertEqual(["BundleConfig.pb", *sorted(symbols)], archive.namelist())

    def test_build_debug_accepts_exact_module_paths(self):
        self.assert_cases([
            (["build", "debug", ":app"], [":app:assembleDebug"]),
            (["build", "debug", ":library"], [":library:assembleDebug"]),
            (["build", "debug", ":feature:browse"], [":feature:browse:assembleDebug"]),
        ])

    def test_test_defaults_to_debug_with_optional_mode_and_scope(self):
        self.assert_cases([
            (["test"], ["testDebugUnitTest"]),
            (["test", "debug"], ["testDebugUnitTest"]),
            (["test", ":domain"], [":domain:testDebugUnitTest"]),
            (["test", "debug", ":domain"], [":domain:testDebugUnitTest"]),
            (["test", ":media"], [":media:testDebugUnitTest"]),
            (["test", "debug", ":feature:browse"], [":feature:browse:testDebugUnitTest"]),
        ])

    def test_test_filter_is_one_gradle_argument_with_or_without_debug(self):
        self.assert_cases([
            (["test", ":domain", "com.example.DomainTest.*"],
             [":domain:testDebugUnitTest", "--tests", "com.example.DomainTest.*"]),
            (["test", "debug", ":feature:browse", "*BrowseTest.some method"],
             [":feature:browse:testDebugUnitTest", "--tests", "*BrowseTest.some method"]),
        ])

    def test_filter_shell_syntax_round_trips_literally(self):
        substitution = self.temporary / "command substitution executed"
        backticks = self.temporary / "backticks executed"
        test_filter = (
            "com.example.'single quoted' \"double quoted\" * $COMMAND_TEST_LITERAL "
            f'$(touch "{substitution}") `touch "{backticks}"'
        )
        for frontend in FRONTENDS:
            for mode in ([], ["debug"]):
                with self.subTest(frontend=frontend, mode=mode):
                    result, events = self.invoke(frontend, ["test", *mode, ":domain", test_filter])
                    self.assertFalse(substitution.exists(), "Filter executed command substitution")
                    self.assertFalse(backticks.exists(), "Filter executed backticks")
                    self.assert_gradle(result, events, [":domain:testDebugUnitTest", "--tests", test_filter])

    def test_lint_defaults_to_debug_with_optional_mode_and_scope(self):
        self.assert_cases([
            (["lint"], ["lintDebug"]),
            (["lint", "debug"], ["lintDebug"]),
            (["lint", ":library"], [":library:lintDebug"]),
            (["lint", "debug", ":media"], [":media:lintDebug"]),
            (["lint", ":feature:browse"], [":feature:browse:lintDebug"]),
            (["lint", "debug", ":feature:browse"], [":feature:browse:lintDebug"]),
        ])

    def test_check_debug_is_one_narrow_gradle_invocation(self):
        self.instrument_size_checker()
        cases = (
            (["check", "debug"], [], [":app:assembleDebug", "lintDebug", "testDebugUnitTest"]),
            (["check", "debug", ":app"], [":app"],
             [":app:assembleDebug", ":app:lintDebug", ":app:testDebugUnitTest"]),
            (["check", "debug", ":feature:browse"], [":feature:browse"],
             [":feature:browse:assembleDebug", ":feature:browse:lintDebug", ":feature:browse:testDebugUnitTest"]),
        )
        for frontend in FRONTENDS:
            for arguments, size_arguments, expected in cases:
                with self.subTest(frontend=frontend, arguments=arguments):
                    result, events = self.invoke(frontend, arguments)
                    self.assertEqual(
                        ["size", "environment", "gradle"],
                        [event["program"] for event in events],
                        result.stdout + result.stderr,
                    )
                    self.assertEqual(size_arguments, events[0]["argv"])
                    self.assert_gradle(result, events[1:], expected)

    def test_check_debug_invalid_requests_run_no_size_environment_or_gradle_work(self):
        self.instrument_size_checker()
        self.assert_rejected([
            ["check"],
            ["check", "release"],
            ["check", "debug", ""],
            ["check", "debug", "app"],
            ["check", "debug", ":missing"],
            ["check", "debug", ":benchmark"],
            ["check", "debug", ":app", "extra"],
            ["check", "debug", "--offline"],
        ])

    def test_check_debug_oversized_source_stops_before_environment_and_gradle(self):
        self.instrument_size_checker()
        oversized = self.application / "src/app/src/main/kotlin/Oversized.kt"
        oversized.parent.mkdir(parents=True)
        oversized.write_text("line\n" * 601, encoding="utf-8")
        for frontend in FRONTENDS:
            with self.subTest(frontend=frontend):
                result, events = self.invoke(frontend, ["check", "debug", ":app"])
                self.assertEqual(1, result.returncode, result.stdout + result.stderr)
                self.assertIn("Oversized.kt: 601 lines", result.stderr)
                self.assertEqual(["size"], [event["program"] for event in events])
                self.assertEqual([":app"], events[0]["argv"])

    def test_check_debug_size_checker_failure_propagates_without_other_work(self):
        self.instrument_size_checker()
        for frontend in FRONTENDS:
            with self.subTest(frontend=frontend):
                result, events = self.invoke(
                    frontend,
                    ["check", "debug"],
                    environment={"COMMAND_TEST_SIZE_STATUS": "43"},
                )
                self.assertEqual(43, result.returncode, result.stdout + result.stderr)
                self.assertEqual(["size"], [event["program"] for event in events])
                self.assertEqual([], events[0]["argv"])

    def test_size_check_and_its_tests_need_no_android_gradle_or_device(self):
        for frontend in FRONTENDS:
            for arguments in (["size-check"], ["size-check", ":app"], ["size-check-test"]):
                with self.subTest(frontend=frontend, arguments=arguments):
                    result, events = self.invoke(frontend, arguments)
                    self.assertEqual(0, result.returncode, result.stdout + result.stderr)
                    self.assertEqual([], events, result.stdout + result.stderr)

    def test_size_check_failure_and_invalid_arguments_propagate_without_other_work(self):
        oversized = self.application / "src/app/src/main/kotlin/Oversized.kt"
        oversized.parent.mkdir(parents=True)
        oversized.write_text("line\n" * 601, encoding="utf-8")
        for frontend in FRONTENDS:
            with self.subTest(frontend=frontend, failure="violation"):
                result, events = self.invoke(frontend, ["size-check", ":app"])
                self.assertEqual(1, result.returncode, result.stdout + result.stderr)
                self.assertIn("Oversized.kt: 601 lines", result.stderr)
                self.assertEqual([], events, result.stdout + result.stderr)
            for arguments in (
                ["size-check", ""],
                ["size-check", "app"],
                ["size-check", ":missing"],
                ["size-check", "--baseline"],
                ["size-check", ":app", "extra"],
            ):
                with self.subTest(frontend=frontend, arguments=arguments):
                    result, events = self.invoke(frontend, arguments)
                    self.assertEqual(2, result.returncode, result.stdout + result.stderr)
                    self.assertEqual([], events, result.stdout + result.stderr)

            result, events = self.invoke(frontend, ["size-check-test", "extra"])
            self.assertNotEqual(0, result.returncode, result.stdout + result.stderr)
            self.assertEqual([], events, result.stdout + result.stderr)

    def test_check_release_is_unavailable_before_environment_or_gradle(self):
        self.assert_rejected([
            ["check", "release"],
            ["check", "release", ":app"],
            ["check", "release", ":feature:browse"],
        ])

    def test_benchmark_allows_build_and_lint(self):
        self.assert_cases([
            (["build", "debug", ":benchmark"], [":benchmark:assembleDebug"]),
            (["lint", ":benchmark"], [":benchmark:lintDebug"]),
            (["lint", "debug", ":benchmark"], [":benchmark:lintDebug"]),
        ])

    def test_benchmark_rejects_jvm_test_and_check_before_work(self):
        self.assert_rejected([
            ["test", ":benchmark"],
            ["test", "debug", ":benchmark"],
            ["test", ":benchmark", "*Test"],
            ["test", "debug", ":benchmark", "*Test"],
            ["check", "debug", ":benchmark"],
        ])

    def test_build_release_rejects_any_scope_even_empty(self):
        self.assert_rejected([
            ["build", "release", ":app"],
            ["build", "release", ":library"],
            ["build", "release", ""],
        ])

    def test_build_and_check_require_explicit_valid_mode(self):
        self.assert_rejected([
            [command, *arguments]
            for command in ("build", "check")
            for arguments in ([], [""], [":app"], ["Debug"], ["benchmark"], ["unknown"])
        ])

    def test_test_and_lint_reject_release_and_bad_modes(self):
        self.assert_rejected([
            [command, *arguments]
            for command in ("test", "lint")
            for arguments in (["release"], ["release", ":app"], ["benchmark"], ["Debug"])
        ])

    def test_scopes_must_be_exact_colon_prefixed_module_paths(self):
        scopes = (
            "", "app", "src/app", ":", "::app", ":app:", ":feature::browse",
            ":feature/browse", ":../app", ":feature:..:app", ":app:assembleRelease",
            ":APP", ":app extra", ":app\n", ":missing", ":feature",
        )
        self.assert_rejected([
            [command, "debug", scope]
            for command in ("build", "check", "test", "lint")
            for scope in scopes
        ])

    def test_existing_module_must_also_be_in_settings(self):
        self.assert_rejected([
            [command, "debug", ":unlisted"] for command in ("build", "check", "test", "lint")
        ])

    def test_settings_member_must_have_a_source_module_build_file(self):
        (self.application / "src/media/build.gradle.kts").unlink()
        (self.application / "src/design/build.gradle.kts").unlink()
        self.assert_rejected([
            [command, "debug", scope]
            for command in ("build", "check", "test", "lint")
            for scope in (":media", ":design")
        ])

    def test_filter_requires_explicit_nonempty_scope(self):
        self.assert_rejected([
            ["test", "*DomainTest"],
            ["test", "debug", "*DomainTest"],
            ["test", "", "*DomainTest"],
            ["test", "debug", "", "*DomainTest"],
        ])

    def test_extra_arguments_and_generic_gradle_flags_are_rejected(self):
        self.assert_rejected([
            ["build", "debug", ":app", "extra"],
            ["build", "debug", ":app", "environment"],
            ["build", "release", "extra"],
            ["check", "debug", ":app", "extra"],
            ["test", ":domain", "*Test", "extra"],
            ["test", "debug", ":domain", "*Test", "extra"],
            ["lint", ":domain", "*Test"],
            ["lint", "debug", ":domain", "extra"],
            *[
                [command, "debug", *suffix]
                for command in ("build", "check", "test", "lint")
                for suffix in (["--offline"], [":app", "--offline"], [":app", "--dependency-verification=off"])
            ],
            ["test", "--offline"],
            ["lint", "--offline"],
            ["test", "debug", ":domain", "--tests", "*Test"],
            ["test", "debug", ":domain", "*Test", "--info"],
            ["build", "release", "--stacktrace"],
        ])

    def test_invalid_scope_shell_syntax_does_not_execute(self):
        marker = self.temporary / "scope executed"
        for frontend in FRONTENDS:
            for command in ("build", "check", "test", "lint"):
                with self.subTest(frontend=frontend, command=command):
                    result, events = self.invoke(frontend, [command, "debug", f':app$(touch "{marker}")'])
                    self.assertFalse(marker.exists(), "Invalid scope executed command substitution")
                    self.assertEqual([], events, result.stdout + result.stderr)
                    self.assertNotEqual(0, result.returncode, result.stdout + result.stderr)

    def test_environment_failure_propagates_without_running_gradle(self):
        for frontend in FRONTENDS:
            for arguments in (["build", "debug"], ["build", "release"], ["check", "debug"], ["test"], ["lint"]):
                with self.subTest(frontend=frontend, arguments=arguments):
                    result, events = self.invoke(
                        frontend, arguments, environment={"COMMAND_TEST_ENVIRONMENT_STATUS": "37"},
                    )
                    self.assertEqual(37, result.returncode, result.stdout + result.stderr)
                    self.assertEqual(["environment"], [event["program"] for event in events])
                    self.assertEqual(["build"], events[0]["argv"])

    def test_gradle_failure_propagates_without_retry(self):
        for frontend in FRONTENDS:
            for arguments, expected in (
                (["build", "debug"], [":app:assembleDebug"]),
                (["build", "release"], [":app:assembleRelease"]),
                (["check", "debug"], [":app:assembleDebug", "lintDebug", "testDebugUnitTest"]),
                (["test", ":domain", "*Test"], [":domain:testDebugUnitTest", "--tests", "*Test"]),
                (["lint", ":library"], [":library:lintDebug"]),
            ):
                with self.subTest(frontend=frontend, arguments=arguments):
                    result, events = self.invoke(
                        frontend, arguments, environment={"COMMAND_TEST_GRADLE_STATUS": "41"},
                    )
                    self.assert_gradle(result, events, expected, status=41)

    def test_verification_write_dev_generates_then_strictly_checks_the_same_lifecycle(self):
        for frontend in FRONTENDS:
            with self.subTest(frontend=frontend):
                result, events = self.invoke(frontend, ["verification-write-dev"])
                self.assertEqual(0, result.returncode, result.stdout + result.stderr)
                self.assertEqual(
                    ["environment", "reset", "gradle", "gradle"],
                    [event["program"] for event in events],
                )
                self.assertEqual(["build"], events[0]["argv"])
                self.assertEqual([], events[1]["argv"])

                writer = events[2]["argv"]
                postcheck = events[3]["argv"]
                self.assertIn("--write-locks", writer)
                self.assertIn("--write-verification-metadata", writer)
                self.assertEqual("sha256", writer[writer.index("--write-verification-metadata") + 1])
                self.assertNotIn("--dependency-verification", writer)
                self.assertIn("--dependency-verification", postcheck)
                self.assertEqual("strict", postcheck[postcheck.index("--dependency-verification") + 1])

                ignored = {
                    "-p", str(self.application), "--write-locks", "--write-verification-metadata",
                    "sha256", "--dependency-verification", "strict", "--stacktrace",
                }
                writer_tasks = [argument for argument in writer if argument not in ignored]
                postcheck_tasks = [argument for argument in postcheck if argument not in ignored]
                self.assertTrue(writer_tasks)
                self.assertEqual(writer_tasks, postcheck_tasks)

    def test_verification_write_dev_prerequisite_failure_precedes_metadata_reset(self):
        for frontend in FRONTENDS:
            with self.subTest(frontend=frontend):
                result, events = self.invoke(
                    frontend,
                    ["verification-write-dev"],
                    environment={"COMMAND_TEST_ENVIRONMENT_STATUS": "37"},
                )
                self.assertEqual(37, result.returncode, result.stdout + result.stderr)
                self.assertEqual(["environment"], [event["program"] for event in events])
                self.assertEqual(["build"], events[0]["argv"])

    def test_verification_write_dev_reset_writer_and_postcheck_errors_propagate(self):
        cases = (
            ({"COMMAND_TEST_RESET_STATUS": "39"}, 39, ["environment", "reset"]),
            ({"COMMAND_TEST_GRADLE_WRITE_STATUS": "41"}, 41, ["environment", "reset", "gradle"]),
            (
                {"COMMAND_TEST_GRADLE_STRICT_STATUS": "43"},
                43,
                ["environment", "reset", "gradle", "gradle"],
            ),
        )
        for frontend in FRONTENDS:
            for environment, status, expected_programs in cases:
                with self.subTest(frontend=frontend, status=status):
                    result, events = self.invoke(
                        frontend,
                        ["verification-write-dev"],
                        environment=environment,
                    )
                    self.assertEqual(status, result.returncode, result.stdout + result.stderr)
                    self.assertEqual(expected_programs, [event["program"] for event in events])

    def test_verification_write_dev_rejects_all_arguments_before_work(self):
        self.assert_rejected([
            ["verification-write-dev", "extra"],
            ["verification-write-dev", "--write-verification-metadata"],
            ["verification-write-dev", "--dependency-verification=off"],
        ])

    def test_release_dependency_commands_still_require_full_environment_attestation(self):
        for frontend in FRONTENDS:
            for command in ("locks-write", "verification-write", "verification-check"):
                with self.subTest(frontend=frontend, command=command):
                    result, events = self.invoke(
                        frontend,
                        [command],
                        environment={"COMMAND_TEST_ENVIRONMENT_STATUS": "47"},
                    )
                    self.assertEqual(47, result.returncode, result.stdout + result.stderr)
                    self.assertEqual(["environment"], [event["program"] for event in events])
                    self.assertEqual([], events[0]["argv"])

    def test_dispatcher_resolves_application_from_its_location_not_cwd(self):
        result = subprocess.run(
            ["bash", str(self.scripts / "run-gradle-command.sh"), "build", "debug", ":feature:browse"],
            cwd=self.temporary,
            env=self.environment,
            text=True,
            capture_output=True,
            timeout=15,
            check=False,
        )
        events = [json.loads(line) for line in self.events_file.read_text().splitlines()] if self.events_file.exists() else []
        self.assert_gradle(result, events, [":feature:browse:assembleDebug"])

    def test_stage_zero_retains_private_heavy_workstation_gate_without_running_it(self):
        result, events = self.invoke("root", ["stage-zero", "fixture-device"], dry_run=True)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual([], events)
        self.assertIn(
            ["just", "--justfile", str(self.application / "justfile"), "stage-zero", "fixture-device"],
            [shlex.split(line) for line in (result.stdout + result.stderr).splitlines() if line.strip()],
        )

        result, events = self.invoke("application", ["stage-zero", "fixture-device"], dry_run=True)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual([], events)
        calls = [
            shlex.split(line)
            for line in (result.stdout + result.stderr).splitlines()
            if "just --justfile" in line
        ]
        self.assertTrue(any("_stage-zero-workstation" in call for call in calls), calls)
        self.assertFalse(any("check" in call for call in calls), calls)

        result, events = self.invoke("application", ["_stage-zero-workstation"], dry_run=True)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual([], events)
        output = result.stdout + result.stderr
        gradle_calls = [shlex.split(line) for line in output.splitlines() if str(self.application / "gradlew") in line]
        self.assertEqual(1, len(gradle_calls), output)
        tasks = [argument for argument in gradle_calls[0][1:] if not argument.startswith("-")]
        tasks = [argument for argument in tasks if argument not in (str(self.application), "strict")]
        self.assertEqual([
            "lintDebug", "testDebugUnitTest", "assembleDebug", "assembleBenchmark", "assembleRelease",
            "releaseSupplyChainEvidence", "supplyChainPolicyMutationTests",
        ], tasks)
        result, events = self.invoke("application", ["--list"])
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual([], events)
        self.assertNotIn("_stage-zero-workstation", result.stdout)


class AndroidEnvironmentTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory(prefix="mj environment checks ")
        self.addCleanup(temporary.cleanup)
        self.repository = pathlib.Path(temporary.name)
        self.application = self.repository / "application"
        self.checker = self.repository / "harness/scripts/check-android-environment.sh"
        self.java = self.repository / "fake jdk/bin/java"
        self.sdk = self.repository / "fake android sdk"
        self.wrapper = self.application / "gradle/wrapper/gradle-wrapper.jar"
        self.checker.parent.mkdir(parents=True)
        self.wrapper.parent.mkdir(parents=True)
        shutil.copy2(REPOSITORY / "harness/scripts/check-android-environment.sh", self.checker)
        shutil.copy2(REPOSITORY / "application/gradle/wrapper/gradle-wrapper.jar", self.wrapper)
        checker = self.checker.read_text(encoding="utf-8")
        for variable, original, replacement in (
            ("PYTHON_BIN", "/usr/bin/python3.11", sys.executable),
            ("JAVA_BIN", "/usr/lib/jvm/java-17-openjdk-amd64/bin/java", self.java),
        ):
            assignment = f'{variable}="{original}"'
            self.assertEqual(1, checker.count(assignment), f"Pinned tool assignment changed: {variable}")
            checker = checker.replace(assignment, f"{variable}={shlex.quote(str(replacement))}")
        self.checker.write_text(checker, encoding="utf-8")

        self.sdk_paths = [self.sdk / relative for relative in sorted(set(re.findall(r'"\$SDK_DIR/([^"\n]+)"', checker)))]
        self.assertTrue(self.sdk_paths, "Checker must declare required SDK paths")
        executables = [(self.java, "java"), (self.application / "gradlew", "gradle")]
        for path in self.sdk_paths:
            if path.relative_to(self.sdk).parts[0] in ("ndk", "cmake"):
                path.mkdir(parents=True)
            elif path.suffix == ".jar":
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_bytes(b"fixture Android API")
            else:
                executables.append((path, "sdk"))
        for path, program in executables:
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(
                "#!/bin/bash\nexec " + shlex.join([sys.executable, "-c", STUB, program]) + ' "$@"\n',
                encoding="utf-8",
            )
            path.chmod(0o755)
        attestation = self.application / "scripts/update-toolchain-manifest.py"
        attestation.parent.mkdir(parents=True)
        attestation.write_text('import sys\nsys.argv.insert(1, "attestation")\n' + STUB, encoding="utf-8")
        self.events_file = self.repository / "events.jsonl"
        self.environment = {
            key: value for key, value in os.environ.items()
            if not key.startswith("COMMAND_TEST_") and key not in ("BASH_ENV", "ENV", "SHELLOPTS", "BASHOPTS")
        }
        self.environment.update(
            ANDROID_SDK_ROOT=str(self.sdk),
            ANDROID_HOME=str(self.sdk),
            COMMAND_TEST_EVENTS=str(self.events_file),
        )

    def assert_check(self, arguments, expected, *, environment=None, error=None):
        self.events_file.write_text("", encoding="utf-8")
        result = subprocess.run(
            ["bash", str(self.checker), *arguments],
            cwd=self.repository,
            env=self.environment | (environment or {}),
            text=True,
            capture_output=True,
            timeout=15,
            check=False,
        )
        events = [json.loads(line) for line in self.events_file.read_text().splitlines()]
        self.assertEqual(expected, [(event["program"], event["argv"]) for event in events], result.stderr)
        self.assertEqual(1 if error else 0, result.returncode, result.stdout + result.stderr)
        if error:
            self.assertIn("Environment check failed: " + error, result.stderr)
            self.assertNotIn("Gradle wrapper:", result.stdout)
        else:
            self.assertIn('Java: openjdk version "17.', result.stdout)
            self.assertIn(f"Android SDK: {self.sdk}\n", result.stdout)
            self.assertIn(f"Gradle wrapper: {self.application / 'gradlew'}\n", result.stdout)

    def test_default_and_explicit_release_proof_attest_before_java(self):
        for arguments in ([], ["release-proof"]):
            with self.subTest(arguments=arguments):
                self.assert_check(arguments, [("attestation", ["--check"]), ("java", ["-version"])])

    def test_release_proof_attestation_failure_stops_before_java(self):
        for arguments in ([], ["release-proof"]):
            with self.subTest(arguments=arguments):
                self.assert_check(
                    arguments, [("attestation", ["--check"])],
                    environment={"COMMAND_TEST_ATTESTATION_STATUS": "37"},
                    error="Reviewed JDK, Python, or Android SDK content does not match supply-chain/toolchain.sha256.",
                )

    def test_build_skips_attestation_even_when_it_would_fail(self):
        self.assert_check(
            ["build"], [("java", ["-version"])],
            environment={"COMMAND_TEST_ATTESTATION_STATUS": "37"},
        )

    def test_invalid_and_excess_mode_arguments_fail_before_tools(self):
        for arguments in (
            [""], ["debug"], ["release"], ["BUILD"], ["unknown"], ["--help"],
            ["build", "release-proof"], ["release-proof", "extra"], ["build", ""],
        ):
            with self.subTest(arguments=arguments):
                self.assert_check(arguments, [], error="Expected build or release-proof environment checks.")

    def test_build_rejects_wrong_java_version_and_java_failure(self):
        for environment, error in (
            ({"COMMAND_TEST_JAVA_VERSION": 'openjdk version "21.0.1"'}, "Java 17 is required."),
            ({"COMMAND_TEST_JAVA_STATUS": "43"}, "Java could not start."),
        ):
            with self.subTest(environment=environment):
                self.assert_check(["build"], [("java", ["-version"])], environment=environment, error=error)

    def test_build_requires_executable_java(self):
        self.java.chmod(0o644)
        self.assert_check(["build"], [], error="Reviewed absolute Java 17 proof tool is absent:")

    def test_build_rejects_missing_sdk_directory_before_java(self):
        absent = str(self.repository / "absent sdk")
        self.assert_check(
            ["build"], [], environment={"ANDROID_SDK_ROOT": absent, "ANDROID_HOME": absent},
            error=f"Android SDK directory does not exist: {absent}",
        )

    def test_build_requires_each_declared_sdk_component(self):
        for path in self.sdk_paths:
            with self.subTest(component=path.relative_to(self.sdk)):
                hidden = path.with_name(path.name + ".missing")
                path.rename(hidden)
                try:
                    self.assert_check(["build"], [("java", ["-version"])], error=f"Missing Android SDK component: {path}")
                finally:
                    hidden.rename(path)

    def test_build_requires_executable_sdk_tools(self):
        for path in self.sdk_paths:
            if not path.is_file() or path.suffix == ".jar":
                continue
            with self.subTest(tool=path.relative_to(self.sdk)):
                path.chmod(0o644)
                try:
                    self.assert_check(["build"], [("java", ["-version"])], error=f"Pinned Android SDK tool is not executable: {path}")
                finally:
                    path.chmod(0o755)

    def test_build_requires_executable_wrapper_and_wrapper_jar(self):
        gradlew = self.application / "gradlew"
        gradlew.chmod(0o644)
        self.assert_check(["build"], [("java", ["-version"])], error="Production Gradle wrapper is missing or not executable:")
        gradlew.chmod(0o755)
        self.wrapper.unlink()
        self.assert_check(["build"], [("java", ["-version"])], error="Production Gradle wrapper JAR is missing:")

    def test_build_rejects_corrupt_wrapper_jar(self):
        self.wrapper.write_bytes(b"corrupt wrapper")
        self.assert_check(["build"], [("java", ["-version"])], error="Production Gradle wrapper JAR checksum mismatch.")


if __name__ == "__main__":
    unittest.main()
