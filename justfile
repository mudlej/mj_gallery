# MJ Gallery repository command facade.

set shell := ["bash", "-euo", "pipefail", "-c"]

root := justfile_directory()
application_justfile := root + "/application/justfile"

default:
    @just --justfile "{{ application_justfile }}" --list

environment:
    @just --justfile "{{ application_justfile }}" environment

setup:
    @just --justfile "{{ application_justfile }}" setup

# Build debug [scope], or the complete unsigned release app. Mode is required.
[positional-arguments]
build mode *args:
    @just --justfile "{{ application_justfile }}" build "$@"

# Build, lint, and JVM-test debug [scope]. Release checks are unavailable.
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

# Debug instrumentation: <serial> <scope> [exact-class-or-Class#method].
[positional-arguments]
test-device *args:
    @just --justfile "{{ application_justfile }}" test-device "$@"

clean:
    @just --justfile "{{ application_justfile }}" clean

locks-write:
    @just --justfile "{{ application_justfile }}" locks-write

verification-write:
    @just --justfile "{{ application_justfile }}" verification-write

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

libwebp-fetch destination:
    @just --justfile "{{ application_justfile }}" libwebp-fetch "{{ destination }}"

libwebp-extract archive destination:
    @just --justfile "{{ application_justfile }}" libwebp-extract "{{ archive }}" "{{ destination }}"

libwebp-verify archive source_tree:
    @just --justfile "{{ application_justfile }}" libwebp-verify "{{ archive }}" "{{ source_tree }}"
