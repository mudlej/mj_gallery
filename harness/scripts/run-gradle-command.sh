#!/bin/bash
set -euo pipefail

REPOSITORY_ROOT="$(cd -P -- "$(dirname -- "${BASH_SOURCE[0]}")/../.." && pwd)"
ROOT_DIR="$REPOSITORY_ROOT/application"

fail() {
  printf 'Command error: %s\n' "$*" >&2
  exit 64
}

operation="${1:-}"
(( $# > 0 )) && shift
mode=debug
case "$operation" in
  build|check)
    (( $# > 0 )) || fail "$operation requires an explicit mode. Use: just $operation debug"
    mode="$1"
    shift
    [[ "$mode" == debug || "$mode" == dev || "$mode" == release ]] || fail "Mode must be debug, dev or release."
    if [[ "$operation" == check && "$mode" == dev ]]; then
      fail "check dev is unavailable. Only check debug is supported."
    fi
    if [[ "$operation" == check && "$mode" == release ]]; then
      fail "check release is unavailable. Only check debug is supported."
    fi
    ;;
  test|lint)
    if [[ "${1:-}" == debug ]]; then
      shift
    fi
    ;;
  *) fail "Expected build, test, lint, or check." ;;
esac

abi_apks=false
if [[ "$mode" == release ]]; then
  if [[ "$operation" == build && "${1:-}" == all ]]; then
    abi_apks=true
    shift
  fi
  (( $# == 0 )) || fail "build release builds the complete app and accepts only all, for the four ABI APKs too."
fi
if [[ "$mode" == dev ]]; then
  (( $# == 0 )) || fail "build dev builds the complete app and accepts no scope."
fi
max_arguments=1
[[ "$operation" == test ]] && max_arguments=2
(( $# <= max_arguments )) || fail "Too many arguments for $operation."

scope=""
if (( $# > 0 )); then
  scope="$1"
  shift
  [[ "$scope" =~ ^:[a-zA-Z0-9_-]+(:[a-zA-Z0-9_-]+)*$ ]] ||
    fail "Scope must be an exact Gradle module path, such as :app or :feature:browse."
  module_path="${scope#:}"
  [[ -f "$ROOT_DIR/src/${module_path//:/\/}/build.gradle.kts" ]] &&
    grep -Fq -- "project(\"$scope\").projectDir" "$ROOT_DIR/settings.gradle.kts" ||
    fail "Unknown module: $scope"
  if [[ "$scope" == :benchmark && ( "$operation" == test || "$operation" == check ) ]]; then
    fail ":benchmark has device tests, not JVM tests; it cannot be used with $operation."
  fi
fi

prefix="${scope:+$scope:}"
case "$operation" in
  build) tasks=("${scope:-:app}:assemble${mode^}") ;;
  lint) tasks=("${prefix}lintDebug") ;;
  test)
    tasks=("${prefix}testDebugUnitTest")
    if (( $# > 0 )); then
      [[ -n "$scope" && -n "$1" && "$1" != -* ]] || fail "A test filter requires a module and a nonempty class/method pattern."
      tasks+=(--tests "$1" "-PmjFilteredTestTask=${prefix}testDebugUnitTest")
    fi
    ;;
  check) tasks=("${scope:-:app}:assembleDebug" "${prefix}lintDebug" "${prefix}testDebugUnitTest") ;;
esac

if [[ "$operation" == check ]]; then
  size_arguments=()
  [[ -n "$scope" ]] && size_arguments+=("$scope")
  python3 "$ROOT_DIR/scripts/check-kotlin-size.py" "${size_arguments[@]}"
fi
bash "$REPOSITORY_ROOT/harness/scripts/check-android-environment.sh" build
gradle=("$ROOT_DIR/gradlew" -p "$ROOT_DIR")
if [[ "$abi_apks" == true ]]; then
  abi_directory="$ROOT_DIR/src/app/build/outputs/apk/release-abi"
  "${gradle[@]}" "${tasks[@]}" -PmjAbiApks --dependency-verification strict --stacktrace
  rm -rf "$abi_directory"
  mkdir -p "$abi_directory"
  cp "$ROOT_DIR"/src/app/build/outputs/apk/release/app-*-release-unsigned.apk "$abi_directory/"
  tasks+=(":app:bundleRelease")
fi
exec "${gradle[@]}" "${tasks[@]}" --dependency-verification strict --stacktrace
