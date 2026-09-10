#!/usr/bin/env bash
set -euo pipefail

if [[ $# -lt 1 || $# -gt 2 ]]; then
  printf 'usage: %s SERIAL [run|cleanup]\n' "$0" >&2
  exit 64
fi

serial=$1
mode=${2:-run}
[[ "$mode" == run || "$mode" == cleanup ]] || {
  printf 'unsupported Timeline performance mode: %s\n' "$mode" >&2
  exit 64
}
[[ "$serial" =~ ^[A-Za-z0-9._:-]+$ ]] || {
  printf 'invalid Android serial: %s\n' "$serial" >&2
  exit 64
}

root=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
android_sdk=${ANDROID_SDK_ROOT:-${ANDROID_HOME:-/opt/android-sdk}}
adb="$android_sdk/platform-tools/adb"
[[ -x "$adb" ]] || {
  printf 'adb is unavailable: %s\n' "$adb" >&2
  exit 69
}
assert_active_lease() {
  if [[ -n "${EMU_AGENT:-}" ]]; then
    local lease_tool="${EMU_BIN:-/work/Scripts/android-emulator}/lease-an-emulator.sh"
    [[ -x "$lease_tool" ]] && "$lease_tool" check "$serial" >/dev/null || {
      printf 'Android emulator lease is not active for %s\n' "$serial" >&2
      return 69
    }
  fi
}
leased_adb() {
  assert_active_lease
  "$adb" -s "$serial" "$@"
}
[[ "$(leased_adb get-state 2>/dev/null)" == device ]] || {
  printf 'Android device is unavailable: %s\n' "$serial" >&2
  exit 69
}
[[ "$(leased_adb shell getprop ro.build.version.sdk 2>/dev/null | tr -d '\r')" == 34 ]] || {
  printf 'Timeline performance development evidence requires Android API 34\n' >&2
  exit 69
}
[[ "$(leased_adb shell getprop ro.kernel.qemu 2>/dev/null | tr -d '\r')" == 1 ]] || {
  printf 'Timeline performance development evidence requires an emulator\n' >&2
  exit 69
}

report_dir="$root/src/benchmark/build/reports/timeline-performance"
report="$report_dir/latest.json"
instrumentation_output="$report_dir/${mode}-instrumentation.txt"
target_apk="$root/src/app/build/outputs/apk/benchmark/app-benchmark.apk"
controller_unsigned_apk="$root/src/benchmark/build/outputs/apk/benchmark/benchmark-benchmark.apk"
target_package=com.mudlej.mjgallery.benchmark
controller_package=com.mudlej.mjgallery.benchmark.test
runner="$controller_package/androidx.test.runner.AndroidJUnitRunner"
selector=com.mudlej.mjgallery.benchmark.TimelineJumpLatencyControlTest#deepTimelineJumpsMeetDevelopmentHardLimits
cleanup_selector=com.mudlej.mjgallery.benchmark.TimelineCorpusCleanupControlTest#removeBenchmarkOwnedCorpus
python=/usr/bin/python3.11
[[ -x "$python" ]] || {
  printf 'required reviewed tool is unavailable: %s\n' "$python" >&2
  exit 69
}
mkdir -p -- "$report_dir"
rm -f -- "$instrumentation_output"
if [[ "$mode" == run ]]; then rm -f -- "$report"; fi

signing_workspace=
controller_apk=
target_installed=false
controller_installed=false
corpus_cleanup_attempted=false
corpus_cleanup_completed=false
run_corpus_cleanup() {
  local output=$1
  local instrumentation_status=0
  local junit_status=0
  corpus_cleanup_attempted=true
  rm -f -- "$output"
  leased_adb shell am instrument -w -r \
    -e class "$cleanup_selector" \
    "$runner" \
    >"$output" 2>&1 || instrumentation_status=$?
  while IFS= read -r line; do printf '%s\n' "$line"; done <"$output"
  "$python" "$root/scripts/verify-android-junit-output.py" "$cleanup_selector" \
    <"$output" || junit_status=$?
  if (( instrumentation_status != 0 || junit_status != 0 )); then
    printf 'Timeline performance corpus cleanup failed (instrumentation=%d junit=%d)\n' \
      "$instrumentation_status" "$junit_status" >&2
    return 1
  fi
  corpus_cleanup_completed=true
  printf 'Timeline performance corpus cleanup passed on %s\n' "$serial"
}
cleanup() {
  status=$?
  if [[ "$controller_installed" == true && "$corpus_cleanup_attempted" == false ]]; then
    if ! run_corpus_cleanup "$report_dir/cleanup-instrumentation.txt"; then
      status=70
    fi
  fi
  if [[ "$controller_installed" == true && "$corpus_cleanup_completed" == false ]]; then
    printf 'Cleanup was not verified; retaining both installations to preserve MediaStore ownership\n' >&2
    (( status != 0 )) || status=70
  else
    if [[ "$controller_installed" == true ]]; then
      leased_adb uninstall "$controller_package" >/dev/null 2>&1 || status=70
    fi
    if [[ "$target_installed" == true ]]; then
      leased_adb uninstall "$target_package" >/dev/null 2>&1 || status=70
    fi
  fi
  if [[ -n "$signing_workspace" ]]; then
    chmod -R u+rwX "$signing_workspace" 2>/dev/null || status=70
    rm -rf -- "$signing_workspace" || status=70
    [[ ! -e "$signing_workspace" ]] || status=70
  fi
  exit "$status"
}
trap cleanup EXIT

if [[ "$mode" == cleanup ]]; then
  if [[ -z "$(leased_adb shell pm path "$controller_package" 2>/dev/null)" ]]; then
    printf 'No interrupted Timeline performance controller installation owns the corpus\n' >&2
    exit 69
  fi
  controller_installed=true
  if [[ -z "$(leased_adb shell pm path "$target_package" 2>/dev/null)" ]]; then
    [[ -f "$target_apk" ]] || {
      printf 'Interrupted cleanup requires the previously built target APK: %s\n' "$target_apk" >&2
      exit 69
    }
    leased_adb install "$target_apk" >/dev/null
  fi
  target_installed=true
  run_corpus_cleanup "$instrumentation_output"
  exit 0
fi

source_revision=$(git -C "$root/.." rev-parse HEAD)
source_dirty=false
if [[ -n "$(git -C "$root/.." status --porcelain)" ]]; then
  source_dirty=true
fi
source_manifest_sha256=$("$python" -c '
import pathlib
import runpy
import sys

module = runpy.run_path(sys.argv[1])
print(module["enumerate_source_manifest"](pathlib.Path(sys.argv[2])).sha256)
' "$root/scripts/verify-isolated-release.py" "$root/..")
apksigner="$android_sdk/build-tools/36.0.0/apksigner"
apkanalyzer="$android_sdk/cmdline-tools/latest/bin/apkanalyzer"
debug_keystore="$HOME/.android/debug.keystore"
for tool in "$apksigner" "$apkanalyzer"; do
  [[ -x "$tool" ]] || {
    printf 'required reviewed tool is unavailable: %s\n' "$tool" >&2
    exit 69
  }
done
[[ -f "$debug_keystore" ]] || {
  printf 'standard local Android debug keystore is unavailable: %s\n' "$debug_keystore" >&2
  exit 69
}
signing_workspace=$(mktemp -d "${TMPDIR:-/tmp}/mj-gallery-timeline-performance.XXXXXXXX")
controller_apk="$signing_workspace/controller.apk"

for package in "$target_package" "$controller_package"; do
  if [[ -n "$(leased_adb shell pm path "$package" 2>/dev/null)" ]]; then
    printf 'Timeline performance requires package to be absent before the run: %s\n' "$package" >&2
    exit 69
  fi
done

ANDROID_SERIAL="$serial" "$root/gradlew" -p "$root" \
  :app:assembleBenchmark :benchmark:assembleBenchmark --stacktrace
[[ -f "$target_apk" && -f "$controller_unsigned_apk" ]] || {
  printf 'benchmark assembly did not produce both APKs\n' >&2
  exit 70
}
[[ "$("$apkanalyzer" manifest application-id "$target_apk")" == "$target_package" ]] || {
  printf 'benchmark target APK has the wrong application ID\n' >&2
  exit 70
}
[[ "$("$apkanalyzer" manifest application-id "$controller_unsigned_apk")" == "$controller_package" ]] || {
  printf 'benchmark controller APK has the wrong application ID\n' >&2
  exit 70
}
"$apksigner" verify --verbose "$target_apk" >/dev/null
"$apksigner" sign \
  --ks "$debug_keystore" \
  --ks-key-alias androiddebugkey \
  --ks-pass pass:android \
  --key-pass pass:android \
  --out "$controller_apk" \
  "$controller_unsigned_apk"
"$apksigner" verify --verbose "$controller_apk" >/dev/null
target_apk_sha256=$("$python" -c '
import hashlib
import pathlib
import sys

print(hashlib.sha256(pathlib.Path(sys.argv[1]).read_bytes()).hexdigest())
' "$target_apk")
controller_apk_sha256=$("$python" -c '
import hashlib
import pathlib
import sys

print(hashlib.sha256(pathlib.Path(sys.argv[1]).read_bytes()).hexdigest())
' "$controller_apk")

leased_adb install "$target_apk" >/dev/null
target_installed=true
leased_adb install "$controller_apk" >/dev/null
controller_installed=true

set +e
leased_adb shell am instrument -w -r \
  -e class "$selector" \
  -e sourceRevision "$source_revision" \
  -e sourceDirty "$source_dirty" \
  -e sourceManifestSha256 "$source_manifest_sha256" \
  -e targetApkSha256 "$target_apk_sha256" \
  -e controllerApkSha256 "$controller_apk_sha256" \
  "$runner" \
  >"$instrumentation_output" 2>&1
instrumentation_status=$?
set -e
while IFS= read -r line; do printf '%s\n' "$line"; done <"$instrumentation_output"

set +e
"$python" "$root/scripts/verify-android-junit-output.py" "$selector" \
  <"$instrumentation_output"
junit_status=$?
set -e

report_prefix='INSTRUMENTATION_STATUS: timelinePerformanceReport='
device_report=
report_receipts=0
while IFS= read -r line; do
  line=${line%$'\r'}
  if [[ "$line" == "$report_prefix"* ]]; then
    device_report=${line#"$report_prefix"}
    ((report_receipts += 1))
  fi
done <"$instrumentation_output"
if (( report_receipts != 1 )) || [[ "$device_report" != /storage/emulated/0/* ]]; then
  printf 'Instrumentation did not emit one valid Timeline performance report path\n' >&2
  exit 70
fi

pull_status=0
leased_adb pull "$device_report" "$report" >/dev/null || pull_status=$?
if (( pull_status != 0 )); then
  printf 'Timeline performance report was not produced at %s\n' "$device_report" >&2
  exit "$pull_status"
fi
printf 'Timeline performance report: %s\n' "$report"

set +e
"$python" "$root/scripts/verify-timeline-performance.py" "$report"
verification_status=$?
set -e

cleanup_status=0
run_corpus_cleanup "$report_dir/cleanup-instrumentation.txt" || cleanup_status=$?

if (( instrumentation_status != 0 || junit_status != 0 || verification_status != 0 || cleanup_status != 0 )); then
  printf 'Timeline performance development lane is red (instrumentation=%d junit=%d verifier=%d cleanup=%d)\n' \
    "$instrumentation_status" "$junit_status" "$verification_status" "$cleanup_status" >&2
  exit 1
fi
