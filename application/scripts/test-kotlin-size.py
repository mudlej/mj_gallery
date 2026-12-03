#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 Mudlej
# SPDX-License-Identifier: GPL-3.0-or-later

from __future__ import annotations

import importlib.util
import os
import io
from pathlib import Path
import tempfile
import unittest


CHECKER_PATH = Path(__file__).with_name("check-kotlin-size.py")


def load_checker():
    spec = importlib.util.spec_from_file_location("kotlin_size_checker", CHECKER_PATH)
    if spec is None or spec.loader is None:
        raise RuntimeError(f"cannot load {CHECKER_PATH}")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


checker = load_checker()


class KotlinSizeCheckerTest(unittest.TestCase):
    def setUp(self) -> None:
        temporary = tempfile.TemporaryDirectory(prefix="mj kotlin size ")
        self.addCleanup(temporary.cleanup)
        self.application = Path(temporary.name) / "application without git"
        self.application.mkdir()
        (self.application / "settings.gradle.kts").write_text(
            """
rootProject.name = "Fixture"
include(
    ":app",
    ":library",
    ":benchmark",
)
project(":app").projectDir = file("src/app")
project(":library").projectDir = file("src/library")
project(":benchmark").projectDir = file("src/benchmark")
""".lstrip(),
            encoding="utf-8",
        )
        (self.application / "build.gradle.kts").write_text("// Root build.\n", encoding="utf-8")
        for relative in ("src/app", "src/library", "src/benchmark", "buildSrc"):
            project = self.application / relative
            project.mkdir(parents=True)
            (project / "build.gradle.kts").write_text("// Project build.\n", encoding="utf-8")

    def source(self, relative: str, content: bytes) -> Path:
        path = self.application / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(content)
        return path

    def run_check(self, scope: str | None = None):
        stdout = io.StringIO()
        stderr = io.StringIO()
        status = checker.run(self.application, scope, stdout=stdout, stderr=stderr)
        return status, stdout.getvalue(), stderr.getvalue()

    def test_physical_line_boundaries_and_file_endings(self) -> None:
        cases = {
            "empty.kt": (b"", 0),
            "final-newline.kt": (b"line\n", 1),
            "unterminated.kt": (b"line", 1),
            "crlf.kt": (b"first\r\nsecond\r\n", 2),
            "comments-and-blanks.kt": (b"// comment\n\n/* comment */\n", 3),
            "exactly-600.kt": (b"line\n" * 600, 600),
            "over-600.kt": (b"line\n" * 601, 601),
        }
        for name, (content, expected) in cases.items():
            self.assertEqual(expected, checker.count_physical_lines(content), name)

        self.source("src/app/src/main/kotlin/Exact.kt", b"line\n" * 600)
        status, stdout, stderr = self.run_check(":app")
        self.assertEqual(0, status, stdout + stderr)
        self.assertIn("Kotlin source size check passed", stdout)
        self.assertEqual("", stderr)

        self.source("src/app/src/main/kotlin/Over.kt", b"line\n" * 601)
        status, stdout, stderr = self.run_check(":app")
        self.assertEqual(1, status, stdout + stderr)
        self.assertEqual("", stdout)
        self.assertIn("src/app/src/main/kotlin/Over.kt: 601 lines", stderr)
        self.assertIn("1 violation", stderr)

    def test_gitless_discovery_covers_ignored_untracked_scripts_and_every_authored_tree(self) -> None:
        expected = {
            "build.gradle.kts",
            "buildSrc/build.gradle.kts",
            "buildSrc/src/main/kotlin/Convention.kt",
            "settings.gradle.kts",
            "src/app/build.gradle.kts",
            "src/app/src/main/kotlin/IgnoredAuthored.kt",
            "src/app/src/androidTestRelease/kotlin/ReleaseControl.kt",
            "src/app/src/main/kotlin/com/example/build/LegitimatePackage.kt",
            "src/app/src/release/kotlin/Release.kt",
            "src/app/src/testFixtures/kotlin/Fixture.kt",
            "src/benchmark/build.gradle.kts",
            "src/benchmark/src/main/kotlin/Benchmark.kt",
            "src/library/build.gradle.kts",
            "src/library/src/test/kotlin/LibraryTest.kt",
        }
        for relative in expected - {
            "build.gradle.kts",
            "buildSrc/build.gradle.kts",
            "settings.gradle.kts",
            "src/app/build.gradle.kts",
            "src/benchmark/build.gradle.kts",
            "src/library/build.gradle.kts",
        }:
            self.source(relative, b"// Authored and not tracked by Git.\n")
        (self.application / ".gitignore").write_text(
            "src/app/src/main/kotlin/IgnoredAuthored.kt\n",
            encoding="utf-8",
        )

        observed = {source.relative_path for source in checker.scan(self.application)}
        self.assertEqual(expected, observed)

    def test_only_genuine_project_outputs_and_caches_are_excluded(self) -> None:
        covered = self.source(
            "src/app/src/main/kotlin/com/example/build/generated/Covered.kt",
            b"line\n" * 601,
        )
        for relative in (
            "build/generated/RootOutput.kt",
            ".gradle/caches/RootCache.kt",
            ".kotlin/sessions/RootCache.kt",
            "buildSrc/build/generated/BuildLogicOutput.kt",
            "src/app/build/generated/AppOutput.kt",
            "src/app/.gradle/caches/AppCache.kt",
            "src/library/build/generated/LibraryOutput.kt",
        ):
            self.source(relative, b"line\n" * 601)

        observed = checker.scan(self.application)
        self.assertEqual(
            {covered.relative_to(self.application).as_posix()},
            {source.relative_path for source in observed if source.lines > 600},
        )

    def test_scope_is_exact_and_isolated_while_full_scan_includes_build_logic(self) -> None:
        self.source("src/app/src/main/kotlin/App.kt", b"line\n" * 601)
        self.source("src/library/src/main/kotlin/Library.kt", b"line\n" * 602)
        self.source("buildSrc/src/main/kotlin/BuildLogic.kt", b"line\n" * 603)

        app = checker.scan(self.application, ":app")
        self.assertEqual(
            ["src/app/src/main/kotlin/App.kt"],
            [source.relative_path for source in app if source.lines > 600],
        )
        full = checker.scan(self.application)
        self.assertEqual(
            [
                "buildSrc/src/main/kotlin/BuildLogic.kt",
                "src/app/src/main/kotlin/App.kt",
                "src/library/src/main/kotlin/Library.kt",
            ],
            [source.relative_path for source in full if source.lines > 600],
        )

        status, stdout, stderr = self.run_check(":missing")
        self.assertEqual(2, status, stdout + stderr)
        self.assertEqual("", stdout)
        self.assertIn("unsupported scope: :missing", stderr)

    def test_every_literal_include_call_contributes_an_exact_scope(self) -> None:
        project = self.application / "src/release-control"
        project.mkdir(parents=True)
        (project / "build.gradle.kts").write_text("// Project build.\n", encoding="utf-8")
        self.source("src/release-control/src/test/kotlin/Control.kt", b"line\n" * 601)
        with (self.application / "settings.gradle.kts").open("a", encoding="utf-8") as settings:
            settings.write(
                'include(":release-control")\n'
                'project(":release-control").projectDir = file("src/release-control")\n',
            )

        status, stdout, stderr = self.run_check(":release-control")
        self.assertEqual(1, status, stdout + stderr)
        self.assertEqual("", stdout)
        self.assertIn("src/release-control/src/test/kotlin/Control.kt: 601 lines", stderr)

    def test_nonliteral_project_mapping_fails_instead_of_scanning_the_wrong_root(self) -> None:
        with (self.application / "settings.gradle.kts").open("a", encoding="utf-8") as settings:
            settings.write('project(":app").projectDir = rootDir.resolve("alternate-app")\n')

        status, stdout, stderr = self.run_check(":app")
        self.assertEqual(2, status, stdout + stderr)
        self.assertEqual("", stdout)
        self.assertIn("unsupported project layout", stderr)

    def test_unrelated_unincluded_project_mapping_cannot_create_an_output_exclusion(self) -> None:
        project = self.application / "src/ghost"
        project.mkdir(parents=True)
        (project / "build.gradle.kts").write_text("// Not an included project.\n", encoding="utf-8")
        self.source("src/ghost/build/Authored.kt", b"line\n" * 601)
        with (self.application / "settings.gradle.kts").open("a", encoding="utf-8") as settings:
            settings.write('project(":ghost").projectDir = file("src/ghost")\n')

        status, stdout, stderr = self.run_check()
        self.assertEqual(2, status, stdout + stderr)
        self.assertEqual("", stdout)
        self.assertIn("mapping is not an included or implicit parent project: :ghost", stderr)

    def test_nonliteral_include_fails_instead_of_omitting_a_source_root(self) -> None:
        with (self.application / "settings.gradle.kts").open("a", encoding="utf-8") as settings:
            settings.write('include(extraModule)\n')

        status, stdout, stderr = self.run_check()
        self.assertEqual(2, status, stdout + stderr)
        self.assertEqual("", stdout)
        self.assertIn("unsupported project layout", stderr)

    def test_symbolic_link_source_fails_instead_of_escaping_the_application_tree(self) -> None:
        outside = self.application.parent / "outside.kt"
        outside.write_text("line\n", encoding="utf-8")
        linked = self.application / "src/app/src/main/kotlin/Linked.kt"
        linked.parent.mkdir(parents=True)
        linked.symlink_to(outside)

        status, stdout, stderr = self.run_check(":app")
        self.assertEqual(2, status, stdout + stderr)
        self.assertEqual("", stdout)
        self.assertIn("could not read", stderr)

    def test_symbolic_link_named_like_an_output_root_is_not_silently_excluded(self) -> None:
        outside = self.application.parent / "outside build"
        outside.mkdir()
        (outside / "Escaped.kt").write_text("line\n" * 601, encoding="utf-8")
        (self.application / "src/app/build").symlink_to(outside, target_is_directory=True)

        status, stdout, stderr = self.run_check(":app")
        self.assertEqual(2, status, stdout + stderr)
        self.assertEqual("", stdout)
        self.assertIn("symbolic-link directory is unsupported", stderr)

    def test_scoped_project_root_cannot_escape_through_a_symbolic_link(self) -> None:
        outside = self.application.parent / "outside project"
        outside.mkdir()
        (outside / "build.gradle.kts").write_text("// Project build.\n", encoding="utf-8")
        (outside / "Escaped.kt").write_text("line\n" * 601, encoding="utf-8")
        (self.application / "src/linked").symlink_to(outside, target_is_directory=True)
        with (self.application / "settings.gradle.kts").open("a", encoding="utf-8") as settings:
            settings.write(
                'include(":linked")\n'
                'project(":linked").projectDir = file("src/linked")\n',
            )

        status, stdout, stderr = self.run_check(":linked")
        self.assertEqual(2, status, stdout + stderr)
        self.assertEqual("", stdout)
        self.assertIn("unsupported project layout", stderr)

    def test_violations_are_sorted_and_fail_without_a_weakened_mode(self) -> None:
        self.source("src/library/src/main/kotlin/Zed.kt", b"z\n" * 602)
        self.source("src/app/src/main/kotlin/Alpha.kt", b"a\n" * 601)
        status, stdout, stderr = self.run_check()
        self.assertEqual(1, status, stdout + stderr)
        self.assertEqual("", stdout)
        alpha = "src/app/src/main/kotlin/Alpha.kt: 601 lines"
        zed = "src/library/src/main/kotlin/Zed.kt: 602 lines"
        self.assertLess(stderr.index(alpha), stderr.index(zed))
        self.assertIn("2 violations", stderr)
        self.assertNotIn("300", stderr)
        self.assertNotIn("warning", stderr.lower())

    def test_decode_errors_fail_closed(self) -> None:
        self.source("src/app/src/main/kotlin/InvalidUtf8.kt", b"\xff\n")
        status, stdout, stderr = self.run_check()
        self.assertEqual(2, status, stdout + stderr)
        self.assertEqual("", stdout)
        self.assertIn("could not decode", stderr)
        self.assertNotIn("passed", stderr)

    @unittest.skipIf(os.geteuid() == 0, "root reads files and folders whatever their mode")
    def test_discovery_and_read_errors_fail_closed(self) -> None:
        unreadable = self.source("src/app/src/main/kotlin/Unreadable.kt", b"line\n")
        unreadable.chmod(0)
        self.addCleanup(lambda: unreadable.chmod(0o600))
        status, stdout, stderr = self.run_check()
        self.assertEqual(2, status, stdout + stderr)
        self.assertEqual("", stdout)
        self.assertIn("could not read", stderr)

        unreadable.chmod(0o600)
        unreadable_directory = self.application / "src/app/src/main/kotlin/UnreadableDirectory"
        unreadable_directory.mkdir()
        unreadable_directory.chmod(0)
        self.addCleanup(lambda: unreadable_directory.chmod(0o700))
        status, stdout, stderr = self.run_check()
        self.assertEqual(2, status, stdout + stderr)
        self.assertEqual("", stdout)
        self.assertIn("could not discover", stderr)

        unreadable_directory.chmod(0o700)
        (self.application / "settings.gradle.kts").write_text(
            'include(":app")\n',
            encoding="utf-8",
        )
        status, stdout, stderr = self.run_check()
        self.assertEqual(2, status, stdout + stderr)
        self.assertEqual("", stdout)
        self.assertIn("unsupported project layout", stderr)


if __name__ == "__main__":
    unittest.main()
