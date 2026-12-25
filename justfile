# MJ Gallery repository command facade.

set shell := ["bash", "-euo", "pipefail", "-c"]

root := justfile_directory()
application_justfile := root + "/application/justfile"

default:
    @just --justfile "{{ application_justfile }}" --list

environment:
    @just --justfile "{{ application_justfile }}" environment

# Owner only, inside the reviewed build box: record its Java, Python and Android SDK files as the reviewed toolchain, then verify.
record-toolchain:
    @just --justfile "{{ application_justfile }}" record-toolchain

setup:
    @just --justfile "{{ application_justfile }}" setup

# Build debug [scope], dev (the release build as its own app, MJ Gallery (Dev)), or the complete unsigned universal release app; release all also builds one APK per ABI and the Play bundle. Mode is required.
[positional-arguments]
build mode *args:
    @just --justfile "{{ application_justfile }}" build "$@"

# Size-check, build, lint, and JVM-test debug [scope]. Release checks are unavailable.
[positional-arguments]
check mode *args:
    @just --justfile "{{ application_justfile }}" check "$@"

# Run debug Android lint: [debug] [scope].
[positional-arguments]
lint *args:
    @just --justfile "{{ application_justfile }}" lint "$@"

# Run debug JVM tests: [debug] [scope] [class-or-method-filter].
[positional-arguments]
test *args:
    @just --justfile "{{ application_justfile }}" test "$@"

# Check authored application Kotlin sources against the 600-line maximum: [scope].
[positional-arguments]
size-check *args:
    @just --justfile "{{ application_justfile }}" size-check "$@"

# Exercise the standalone Kotlin source-size checker and command adapters.
size-check-test:
    @just --justfile "{{ application_justfile }}" size-check-test

# Exercise the release scripts and the build, check, lint and test commands.
scripts-test:
    @just --justfile "{{ application_justfile }}" release-scripts-test
    @python3 "{{ root }}/application/scripts/test-libwebp-source.py"
    @python3 "{{ root }}/harness/scripts/test-gradle-commands.py"

# Debug instrumentation: <serial> <scope> [exact-class-or-Class#method].
[positional-arguments]
test-device *args:
    @just --justfile "{{ application_justfile }}" test-device "$@"

# To refresh the screenshots: <serial> --library DIR [--only a,b] [--keep-state] [--no-frame] [--pace N] [--list]. Builds and installs the debug app on one emulator, writes framed WebP files to assets/screenshots/.
[positional-arguments]
screenshots serial *options:
    @just --justfile "{{ application_justfile }}" build debug
    @python3 "{{ root }}/harness/scripts/screenshots/tour.py" --apk "{{ root }}/application/src/app/build/outputs/apk/debug/app-debug.apk" --serial "$@"

# To build the demo library shown in the screenshots: <out> [--date YYYY-MM-DD]. About 70 Unsplash photos and one video, dated around that day, with a CREDITS.txt.
[positional-arguments]
screenshots-library out *options:
    @python3 "{{ root }}/harness/scripts/screenshots/library.py" --out "$@"

# To refresh the store listing images: puts the store screenshots under a headline, writes the PNG files Play and F-Droid show to fastlane/metadata/android/en-US/images/phoneScreenshots/, and the feature graphic next to them.
[positional-arguments]
screenshots-store *options:
    @python3 "{{ root }}/harness/scripts/screenshots/store.py" "$@"
    @python3 "{{ root }}/harness/scripts/screenshots/feature.py" "$@"

clean:
    @just --justfile "{{ application_justfile }}" clean

locks-write:
    @just --justfile "{{ application_justfile }}" locks-write

verification-write:
    @just --justfile "{{ application_justfile }}" verification-write

# Development-only dependency metadata writer with strict post-generation verification.
verification-write-dev:
    @just --justfile "{{ application_justfile }}" verification-write-dev

verification-check:
    @just --justfile "{{ application_justfile }}" verification-check

release-offline:
    @just --justfile "{{ application_justfile }}" release-offline

connected-check serial:
    @just --justfile "{{ application_justfile }}" connected-check "{{ serial }}"

stage-zero serial:
    @just --justfile "{{ application_justfile }}" stage-zero "{{ serial }}"

manifest-policy:
    @just --justfile "{{ application_justfile }}" manifest-policy

apk-policy:
    @just --justfile "{{ application_justfile }}" apk-policy

# Sign the release APKs into signed/: <keystore> [--alias NAME] [--expect-cert SHA256] [--out DIR]. Asks for the password.
[no-cd]
[positional-arguments]
sign-release keystore *args:
    @just --justfile "{{ application_justfile }}" sign-release "$@"

# Publish the draft release CI made for <tag>: [--alias NAME] [--expect-cert SHA256]. Builds the tag in a temporary worktree, checks it matches CI's APKs, signs here.
[no-cd]
[positional-arguments]
publish-release tag keystore *args:
    @just --justfile "{{ application_justfile }}" publish-release "$@"

# After writing a release's store notes: copies them to the ABI APK codes F-Droid and IzzyOnDroid read; --check only checks.
[positional-arguments]
store-notes *args:
    @just --justfile "{{ application_justfile }}" store-notes "$@"

# Start a release: <version>. Sets versionName, versionCode +10 and an empty en-US store notes file.
[positional-arguments]
release-bump version:
    @just --justfile "{{ application_justfile }}" release-bump "$@"

# After publish-release: <tag> [--track internal|alpha|beta|production] [--fraction 0.2] [--draft]. Uploads the signed bundle to Play.
[no-cd]
[positional-arguments]
release-play tag *args:
    @just --justfile "{{ application_justfile }}" release-play "$@"

# Update the Play store texts and images from fastlane/metadata: [--apply], a dry run without it.
[no-cd]
[positional-arguments]
release-listing *args:
    @just --justfile "{{ application_justfile }}" release-listing "$@"

# Check the Play rollout of <tag> against vitals: [--apply] rolls out to everyone when ready, [--halt] stops it.
[no-cd]
[positional-arguments]
release-rollout tag *args:
    @just --justfile "{{ application_justfile }}" release-rollout "$@"

# Show which version GitHub, F-Droid, IzzyOnDroid and Play serve: [--play] asks for the Play key passphrase.
[no-cd]
[positional-arguments]
release-status *args:
    @just --justfile "{{ application_justfile }}" release-status "$@"

# Show the Play tracks, bundles, listing languages and vitals, changing nothing.
play-probe:
    @just --justfile "{{ application_justfile }}" play-probe

# Encrypt a downloaded Play service account key: <json>. Deletes the plain file.
[no-cd]
[positional-arguments]
play-key-protect key:
    @just --justfile "{{ application_justfile }}" play-key-protect "$@"

# After changing the release control tests: regenerate the members the release APK keeps for them.
release-control-rules:
    @just --justfile "{{ application_justfile }}" release-control-rules

sbom:
    @just --justfile "{{ application_justfile }}" sbom

licenses:
    @just --justfile "{{ application_justfile }}" licenses

profile:
    @just --justfile "{{ application_justfile }}" profile

upgrade-evidence:
    @just --justfile "{{ application_justfile }}" upgrade-evidence

policy-bootstrap:
    @just --justfile "{{ application_justfile }}" policy-bootstrap

policy-mutations:
    @just --justfile "{{ application_justfile }}" policy-mutations

timeline-perf-dev serial:
    @just --justfile "{{ application_justfile }}" timeline-perf-dev "{{ serial }}"

timeline-perf-clean serial:
    @just --justfile "{{ application_justfile }}" timeline-perf-clean "{{ serial }}"

timeline-perf-verify report:
    @just --justfile "{{ application_justfile }}" timeline-perf-verify "{{ report }}"

timeline-perf-parser-test:
    @just --justfile "{{ application_justfile }}" timeline-perf-parser-test

libwebp-prepare:
    @just --justfile "{{ application_justfile }}" libwebp-prepare

libwebp-fetch destination:
    @just --justfile "{{ application_justfile }}" libwebp-fetch "{{ destination }}"

libwebp-extract archive destination:
    @just --justfile "{{ application_justfile }}" libwebp-extract "{{ archive }}" "{{ destination }}"

libwebp-verify archive source_tree:
    @just --justfile "{{ application_justfile }}" libwebp-verify "{{ archive }}" "{{ source_tree }}"
