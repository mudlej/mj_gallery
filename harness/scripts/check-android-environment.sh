#!/bin/bash
set -euo pipefail

REPOSITORY_ROOT="$(cd -P -- "$(/usr/bin/dirname -- "${BASH_SOURCE[0]}")/../.." && pwd)"
ROOT_DIR="$REPOSITORY_ROOT/application"

fail() {
  printf 'Environment check failed: %s\n' "$*" >&2
  exit 1
}

mode="${1-release-proof}"
(( $# <= 1 )) && [[ "$mode" == build || "$mode" == release-proof ]] ||
  fail "Expected build or release-proof environment checks."

sha256_file() {
  "$PYTHON_BIN" -I -c \
    'import hashlib, pathlib, sys; print(hashlib.sha256(pathlib.Path(sys.argv[1]).read_bytes()).hexdigest())' \
    "$1"
}

find_android_sdk() {
  local candidate
  if [[ -n "${ANDROID_SDK_ROOT:-}" ]]; then
    candidate="$ANDROID_SDK_ROOT"
  elif [[ -n "${ANDROID_HOME:-}" ]]; then
    candidate="$ANDROID_HOME"
  else
    for candidate in "/opt/android-sdk" "$HOME/Android/Sdk" "$HOME/Library/Android/sdk"; do
      if [[ -d "$candidate" ]]; then
        printf '%s\n' "$candidate"
        return
      fi
    done
    fail "Set ANDROID_SDK_ROOT or ANDROID_HOME to an installed Android SDK."
  fi
  [[ -d "$candidate" ]] || fail "Android SDK directory does not exist: $candidate"
  printf '%s\n' "$candidate"
}

PYTHON_BIN="/usr/bin/python3.11"
[[ -x "$PYTHON_BIN" ]] || fail "Reviewed absolute Python 3 proof tool is absent: $PYTHON_BIN"
SDK_DIR="$(find_android_sdk)"
export ANDROID_SDK_ROOT="${ANDROID_SDK_ROOT:-$SDK_DIR}"
export ANDROID_HOME="${ANDROID_HOME:-$SDK_DIR}"
if [[ "$mode" == release-proof ]]; then
  "$PYTHON_BIN" -I "$ROOT_DIR/scripts/update-toolchain-manifest.py" --check ||
    fail "Reviewed JDK, Python, or Android SDK content does not match supply-chain/toolchain.sha256."
fi

JAVA_BIN="/usr/lib/jvm/java-17-openjdk-amd64/bin/java"
[[ -x "$JAVA_BIN" ]] || fail "Reviewed absolute Java 17 proof tool is absent: $JAVA_BIN"
JAVA_VERSION_OUTPUT="$("$JAVA_BIN" -version 2>&1)" || fail "Java could not start."
case "$JAVA_VERSION_OUTPUT" in
  *'version "17.'*) ;;
  *) fail "Java 17 is required. Found: ${JAVA_VERSION_OUTPUT%%$'\n'*}" ;;
esac
REQUIRED_PATHS=(
  "$SDK_DIR/platform-tools/adb"
  "$SDK_DIR/platforms/android-37.0/android.jar"
  "$SDK_DIR/build-tools/36.0.0/aapt2"
  "$SDK_DIR/build-tools/36.0.0/apksigner"
  "$SDK_DIR/cmdline-tools/latest/bin/apkanalyzer"
  "$SDK_DIR/ndk/28.2.13676358"
  "$SDK_DIR/cmake/3.22.1"
)
for required in "${REQUIRED_PATHS[@]}"; do
  [[ -e "$required" ]] || fail "Missing Android SDK component: $required"
done
for executable in \
  "$SDK_DIR/platform-tools/adb" \
  "$SDK_DIR/build-tools/36.0.0/aapt2" \
  "$SDK_DIR/build-tools/36.0.0/apksigner" \
  "$SDK_DIR/cmdline-tools/latest/bin/apkanalyzer"; do
  [[ -x "$executable" ]] || fail "Pinned Android SDK tool is not executable: $executable"
done

GRADLE_WRAPPER="$ROOT_DIR/gradlew"
GRADLE_WRAPPER_JAR="$ROOT_DIR/gradle/wrapper/gradle-wrapper.jar"
[[ -x "$GRADLE_WRAPPER" ]] || fail "Production Gradle wrapper is missing or not executable: $GRADLE_WRAPPER"
[[ -f "$GRADLE_WRAPPER_JAR" ]] || fail "Production Gradle wrapper JAR is missing: $GRADLE_WRAPPER_JAR"
EXPECTED_WRAPPER_SHA256="497c8c2a7e5031f6aa847f88104aa80a93532ec32ee17bdb8d1d2f67a194a9c7"
[[ "$(sha256_file "$GRADLE_WRAPPER_JAR")" == "$EXPECTED_WRAPPER_SHA256" ]] || fail "Production Gradle wrapper JAR checksum mismatch."

printf 'Java: %s\n' "${JAVA_VERSION_OUTPUT%%$'\n'*}"
printf 'Android SDK: %s\n' "$SDK_DIR"
printf 'Gradle wrapper: %s\n' "$GRADLE_WRAPPER"
