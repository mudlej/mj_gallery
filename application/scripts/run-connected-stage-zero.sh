#!/usr/bin/env bash
set -euo pipefail

usage() {
  printf 'usage: %s <adb-serial>\n' "${0##*/}" >&2
  exit 64
}

[[ $# -eq 1 ]] || usage
serial=$1
[[ -n "$serial" && "$serial" != *[[:space:]]* ]] || usage

repo_root=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd -P)
cd "$repo_root"

python=/usr/bin/python3.11
toolchain_checker="$repo_root/scripts/update-toolchain-manifest.py"
[[ -x "$python" && -f "$toolchain_checker" ]] || {
  printf 'the pinned Python/toolchain verifier is unavailable\n' >&2
  exit 69
}
"$python" -I "$toolchain_checker" --check || {
  printf 'connected-gate tools do not match the committed content manifest\n' >&2
  exit 69
}

sdk_root_input=${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}
[[ -n "$sdk_root_input" && -d "$sdk_root_input" ]] || {
  printf 'ANDROID_SDK_ROOT or ANDROID_HOME must name the pinned Android SDK\n' >&2
  exit 69
}
sdk_root=$(cd -- "$sdk_root_input" && pwd -P)
if [[ -n ${ANDROID_SDK_ROOT:-} && -n ${ANDROID_HOME:-} ]]; then
  android_home_root=$(cd -- "$ANDROID_HOME" && pwd -P)
  [[ "$android_home_root" == "$sdk_root" ]] || {
    printf 'ANDROID_SDK_ROOT and ANDROID_HOME resolve to different SDKs\n' >&2
    exit 69
  }
fi
# shellcheck source=connected-artifact-identity.sh
source "$repo_root/scripts/connected-artifact-identity.sh"
adb=$(connected_resolve_sdk_tool "$sdk_root" platform-tools/adb) || {
  printf 'content-pinned adb is unavailable below the reviewed SDK root\n' >&2
  exit 69
}
aapt2=$(connected_resolve_sdk_tool "$sdk_root" build-tools/36.0.0/aapt2) || {
  printf 'content-pinned aapt2 is unavailable below the reviewed SDK root\n' >&2
  exit 69
}
apksigner=$(connected_resolve_sdk_tool "$sdk_root" build-tools/36.0.0/apksigner) || {
  printf 'content-pinned apksigner is unavailable below the reviewed SDK root\n' >&2
  exit 69
}
keytool=${JAVA_HOME:-}/bin/keytool
[[ -x "$keytool" ]] || {
  printf 'the pinned Java keytool is unavailable below JAVA_HOME\n' >&2
  exit 69
}

state=$("$adb" -s "$serial" get-state 2>/dev/null || true)
[[ "$state" == "device" ]] || {
  printf 'device %q is absent or not online (state: %s)\n' "$serial" "${state:-absent}" >&2
  exit 69
}

api=$("$adb" -s "$serial" shell getprop ro.build.version.sdk)
api=${api//$'\r'/}
[[ "$api" =~ ^[0-9]+$ ]] || {
  printf 'device %q returned an invalid API level: %q\n' "$serial" "$api" >&2
  exit 65
}
(( api >= 34 )) || {
  printf 'device %q is API %s; the Stage Zero connected gate requires API 34 or newer\n' "$serial" "$api" >&2
  exit 65
}

font_scale=$("$adb" -s "$serial" shell settings get system font_scale)
animator_scale=$("$adb" -s "$serial" shell settings get global animator_duration_scale)
window_animation_scale=$("$adb" -s "$serial" shell settings get global window_animation_scale)
transition_animation_scale=$("$adb" -s "$serial" shell settings get global transition_animation_scale)
accelerometer_rotation=$("$adb" -s "$serial" shell settings get system accelerometer_rotation)
user_rotation=$("$adb" -s "$serial" shell settings get system user_rotation)
accessibility_enabled=$("$adb" -s "$serial" shell settings get secure accessibility_enabled)
enabled_accessibility_services=$("$adb" -s "$serial" shell settings get secure enabled_accessibility_services)
touch_exploration_enabled=$("$adb" -s "$serial" shell settings get secure touch_exploration_enabled)
wm_size=$("$adb" -s "$serial" shell wm size)
wm_density=$("$adb" -s "$serial" shell wm density)
font_scale=${font_scale//$'\r'/}
animator_scale=${animator_scale//$'\r'/}
window_animation_scale=${window_animation_scale//$'\r'/}
transition_animation_scale=${transition_animation_scale//$'\r'/}
accelerometer_rotation=${accelerometer_rotation//$'\r'/}
user_rotation=${user_rotation//$'\r'/}
accessibility_enabled=${accessibility_enabled//$'\r'/}
enabled_accessibility_services=${enabled_accessibility_services//$'\r'/}
touch_exploration_enabled=${touch_exploration_enabled//$'\r'/}
wm_size=${wm_size//$'\r'/}
wm_density=${wm_density//$'\r'/}
[[ "$font_scale" =~ ^[0-9]+([.][0-9]+)?$ ]] || {
  printf 'device %q does not expose a numeric system font_scale\n' "$serial" >&2
  exit 69
}
[[ "$animator_scale" =~ ^[0-9]+([.][0-9]+)?$ ]] || {
  printf 'device %q does not expose a numeric animator_duration_scale\n' "$serial" >&2
  exit 69
}
for scale in "$window_animation_scale" "$transition_animation_scale"; do
  [[ "$scale" =~ ^[0-9]+([.][0-9]+)?$ ]] || {
    printf 'device %q does not expose all numeric animation scales\n' "$serial" >&2
    exit 69
  }
done
[[ "$wm_size" == *"Physical size:"* ]] || {
  printf 'device %q does not expose wm size controls\n' "$serial" >&2
  exit 69
}
[[ "$wm_density" == *"Physical density:"* ]] || {
  printf 'device %q does not expose wm density controls\n' "$serial" >&2
  exit 69
}
size_restore=reset
density_restore=reset
if [[ "$wm_size" =~ Override\ size:\ ([0-9]+x[0-9]+) ]]; then
  size_restore=${BASH_REMATCH[1]}
fi
if [[ "$wm_density" =~ Override\ density:\ ([0-9]+) ]]; then
  density_restore=${BASH_REMATCH[1]}
fi

export ANDROID_SERIAL=$serial
common_args=(--no-configuration-cache --dependency-verification=strict --console=plain)
app_package=com.mudlej.mjgallery.debug
test_package=com.mudlej.mjgallery.debug.test
diagnostics_test_package=com.mudlej.mjgallery.diagnostics.test
benchmark_target_package=com.mudlej.mjgallery.benchmark
benchmark_test_package=com.mudlej.mjgallery.benchmark.test
instrumentation="$test_package/androidx.test.runner.AndroidJUnitRunner"
diagnostics_instrumentation="$diagnostics_test_package/androidx.test.runner.AndroidJUnitRunner"
base_apk=src/app/build/outputs/apk/debug/app-debug.apk
test_apk=src/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
diagnostics_test_apk=src/diagnostics/build/outputs/apk/androidTest/debug/diagnostics-debug-androidTest.apk
release_package=com.mudlej.mjgallery
release_test_package=com.mudlej.mjgallery.test
release_instrumentation="$release_test_package/androidx.test.runner.AndroidJUnitRunner"
release_diagnostic_class=com.mudlej.mjgallery.releasecontrol.ReleaseDiagnosticControlTest
release_shell_class=com.mudlej.mjgallery.releasecontrol.ReleaseInstalledShellControlTest
release_diagnostic_control="$release_diagnostic_class#exactMinifiedReleaseSanitizesExportsAndGrantsTheSharesheetTarget"
release_shell_control="$release_shell_class#minifiedProductionShellRetainsRoutesResourcesAdaptiveSemanticsAndPreferences"
declare -ar release_expected_tests=("$release_diagnostic_control" "$release_shell_control")
release_control_selector=$(IFS=,; printf '%s' "${release_expected_tests[*]}")
readonly release_control_selector
release_result_verifier="$repo_root/scripts/verify-android-junit-output.py"
readonly release_result_verifier
release_handoff=${MJ_GALLERY_RELEASE_HANDOFF:-}
release_handoff_verified=false
release_apk=
release_test_apk=
benchmark_unsigned_apk=src/benchmark/build/outputs/apk/benchmark/benchmark-benchmark.apk
benchmark_target_apk=src/app/build/outputs/apk/benchmark/app-benchmark.apk
benchmark_apk=
benchmark_instrumentation="$benchmark_test_package/androidx.test.runner.AndroidJUnitRunner"
release_workspace=
backup_class=com.mudlej.mjgallery.diagnostics.BackupRestoreDeviceProofTest
navigation_settings_class=com.mudlej.mjgallery.InstalledNavigationAndSettingsControlTest
adaptive_geometry_class=com.mudlej.mjgallery.InstalledAdaptiveGeometryControlTest
keyboard_class=com.mudlej.mjgallery.InstalledKeyboardControlTest
appearance_class=com.mudlej.mjgallery.InstalledAppearanceControlTest
platform_locale_class=com.mudlej.mjgallery.InstalledPlatformLocaleControlTest
accessibility_state_class=com.mudlej.mjgallery.InstalledAccessibilityStateControlTest
real_accessibility_class=com.mudlej.mjgallery.InstalledRealAccessibilityServiceControlTest
process_control_class=com.mudlej.mjgallery.InstalledProcessControlTest
media_permission_class=com.mudlej.mjgallery.InstalledMediaPermissionControlTest
timeline_grid_class=com.mudlej.mjgallery.InstalledTimelineGridControlTest
process_exit_class=com.mudlej.mjgallery.diagnostics.RealProcessExitDiagnosticControlTest
restoration_class=com.mudlej.mjgallery.benchmark.RestorationControlTest
declare -a ordinary_expected_tests=(
  "$navigation_settings_class#rootsRenderTheirInstalledFeatureTitleAndFinalStateAndSecondaryRoutesPop"
  "$navigation_settings_class#settingsHubSearchSubpagesAndGridProfilesPersistAcrossRecreation"
  "$adaptive_geometry_class#compactExpandedInsetsLocaleFontAndDisplayMatrixHasUnclippedBottomNavigation"
  "$adaptive_geometry_class#floatingStripUsesCompactPhoneHeightAndExpandedWidthCap"
  "$adaptive_geometry_class#separatingHingesKeepRootNavigationInSafeGeometry"
  "$keyboard_class#keyboardDpadFocusAndAccessibilityServicesExposeOneActionableTabPerRoot"
  "$appearance_class#installedShellActionsMeetTouchContrastAndIndependentActivationContract"
  "$appearance_class#installedAppearancePixelsProveSystemDynamicAndNamedStaticSchemes"
  "$appearance_class#diagnosticsTextAndStandardTopAppBarFollowLightAndDarkTheme"
  "$appearance_class#settingsExposeThemeAndPaletteChoicesWithoutRemovedEffectsInEnglishAndArabic"
  "$appearance_class#themeAndPaletteUpdatesDoNotMoveSettingsContent"
  "$appearance_class#backingFromSettingsSubpageHasNoOverlappingFrame"
  "$appearance_class#rtlSelectionIndicatorTracksLogicalDestinationsAtPhysicalRight"
  "$appearance_class#floatingNavigationIndicatorVisiblyAnimatesAtPlatformScale"
  "$platform_locale_class#api33PlatformAppLanguagesRecreateUiAndPersistAuthority"
  "com.mudlej.mjgallery.design.ReusableStateSurfacesTest#loadingStateExposesProgressAndCancelAction"
  "com.mudlej.mjgallery.design.ReusableStateSurfacesTest#emptyStateExposesIndependentMessageAndAction"
  "com.mudlej.mjgallery.design.ReusableStateSurfacesTest#permissionStateRequestsItsTypedScope"
  "com.mudlej.mjgallery.design.ReusableStateSurfacesTest#errorStateRetriesWithoutAProductionFakeRoot"
  "com.mudlej.mjgallery.diagnostics.DiagnosticFileProviderTest#providerIsDedicatedNonExportedReadOnlyAndChooserUsesClipData"
  "com.mudlej.mjgallery.diagnostics.DiagnosticFileProviderTest#providerDeniesExpiredAndFutureInvalidExportsWithoutWaiting"
  "com.mudlej.mjgallery.diagnostics.DiagnosticFileProviderTest#shareRequestRejectsExpiredMissingAndUnreadableArchivesBeforeLaunchingChooser"
  "com.mudlej.mjgallery.diagnostics.DiagnosticFileProviderTest#providerCannotCreateUriOutsideDiagnosticExports"
  "com.mudlej.mjgallery.feature.browse.BrowseScreenTest#authorityUnavailableMountsOnlyRootChrome"
  "com.mudlej.mjgallery.feature.browse.BrowseScreenTest#spaceTogglesSelectionAndEnterOpensAcrossGridAndListWhileFocusIsRestored"
  "com.mudlej.mjgallery.feature.browse.BrowseScreenTest#horizontalHingeKeepsHeaderCompactPermissionActionTouchSafeAndSampleBodyOnly"
  "com.mudlej.mjgallery.feature.browse.BrowseScreenTest#verticalHingeDistributesReadyContentAcrossBothSafeBodyRegions"
  "com.mudlej.mjgallery.feature.memories.MemoriesScreenTest#authorityUnavailableMountsOnlyRootHeader"
  "com.mudlej.mjgallery.feature.memories.MemoriesScreenTest#memoryCardMergesStateWithExactlyOneVisibleOpenAction"
  "com.mudlej.mjgallery.feature.memories.MemoriesScreenTest#verticalHingeKeepsCompactHeaderAndFlowsCardsThroughSafeRegions"
  "com.mudlej.mjgallery.integration.RootFeatureRouteTest#everyRootShowsItsTitleAndPermissionCtaDispatchesToTheAppCallback"
  "com.mudlej.mjgallery.integration.RootFeatureRouteTest#grantedAccessShowsRootChromeWithoutFabricatingAStageOneLibraryOutcome"
)
declare -a diagnostics_api36_expected_tests=()
if (( api >= 36 )); then
  diagnostics_api36_expected_tests=(
    "com.mudlej.mjgallery.diagnostics.AndroidProcessExitSourceTest#anrFingerprintDoesNotDependOnOptionalEvidenceAvailabilityOrReadSuccess"
    "com.mudlej.mjgallery.diagnostics.AndroidProcessExitSourceTest#traceAcquisitionIOExceptionIsUnavailableEvidenceAndDoesNotEscape"
    "com.mudlej.mjgallery.diagnostics.AndroidProcessExitSourceTest#nativeFingerprintDoesNotDependOnTombstonePresenceOrReadSuccess"
    "com.mudlej.mjgallery.diagnostics.AndroidProcessExitSourceTest#malformedNativeTombstoneIsBoundedAndDoesNotAffectFingerprint"
    "com.mudlej.mjgallery.diagnostics.AndroidProcessExitSourceTest#processSummaryPayloadDoesNotAffectScalarFingerprint"
    "com.mudlej.mjgallery.diagnostics.AndroidProcessExitSourceTest#distinctScalarExitIdentityProducesDistinctFingerprints"
  )
fi
ordinary_control_selector=$(IFS=,; printf '%s' "${ordinary_expected_tests[*]}")
readonly ordinary_control_selector
declare -ar diagnostics_expected_tests=(
  "com.mudlej.mjgallery.diagnostics.AndroidProcessExitSourceTest#platformRuntimeExceptionIsTypedAndLaterExplicitCallRetries"
  "com.mudlej.mjgallery.diagnostics.DiagnosticMetadataStoreTest#metadataRewriteReservesAtomicBackupAndRejectsOneByteOverCap"
  "com.mudlej.mjgallery.diagnostics.DiagnosticMetadataStoreTest#pendingClearMarkerSurvivesAtomicMetadataRoundTrip"
  "com.mudlej.mjgallery.diagnostics.LocalDiagnosticRecorderClearTest#clearFailsClosedAndPreservesEpochWhenExitHistoryCannotBeRead"
  "com.mudlej.mjgallery.diagnostics.LocalDiagnosticRecorderClearTest#clearFailureAtEveryDurableBoundaryCompletesWithoutDeletingPostBarrierRecords"
  "com.mudlej.mjgallery.diagnostics.LocalDiagnosticRecorderClearTest#processDeathAtEveryClearBoundaryIsCompletedOnReopen"
  "com.mudlej.mjgallery.diagnostics.LocalDiagnosticRecorderClearTest#recreatedSummaryReconstructsRetainedExitWithoutANewSourceRecord"
  "com.mudlej.mjgallery.diagnostics.LocalDiagnosticRecorderClearTest#newestOfMultipleImportedExitsRemainsTheSummaryCategory"
  "com.mudlej.mjgallery.diagnostics.LocalDiagnosticRecorderClearTest#processExitImportFailureRemainsDegradedUntilASuccessfulRetry"
  "${diagnostics_api36_expected_tests[@]}"
)
diagnostics_control_selector=$(IFS=,; printf '%s' "${diagnostics_expected_tests[*]}")
readonly diagnostics_control_selector
declare -ar benchmark_expected_tests=(
  "com.mudlej.mjgallery.benchmark.BaselineProfileProducer#produceStageZeroStartupProfile"
  "com.mudlej.mjgallery.benchmark.StageZeroMacrobenchmark#targetVariantIsExact"
  "com.mudlej.mjgallery.benchmark.StageZeroMacrobenchmark#coldStartAndConfigurationChangeRemainInteractive"
  "com.mudlej.mjgallery.benchmark.StageZeroMacrobenchmark#diagnosticExportBecomesReadyWithoutLaunchingSharesheet"
)
benchmark_control_selector=$(IFS=,; printf '%s' "${benchmark_expected_tests[*]}")
readonly benchmark_control_selector
talkback_package=com.google.android.marvin.talkback
talkback_service="$talkback_package/.TalkBackService"
talkback_notification_permission=android.permission.POST_NOTIFICATIONS
talkback_notification_was_granted=
switch_access_service=com.google.android.accessibility.switchaccess/com.android.switchaccess.SwitchAccessService
receipt_path=cache/backup-proof-receipt.txt
prior_transport=
selected_transport=
backup_was_enabled=
default_artifact_dirty=false
controller_signing_workspace=
identity_workspace=
identity_pull_index=0
debug_signer_digest=
declare -a tracked_packages=(
  "$app_package"
  "$test_package"
  "$diagnostics_test_package"
  "$release_package"
  "$release_test_package"
  "$benchmark_target_package"
  "$benchmark_test_package"
)

adb_device() {
  "$adb" -s "$serial" "$@"
}

adb_shell() {
  "$adb" -s "$serial" shell "$@"
}

package_is_absent() {
  local package=$1
  local output
  output=$(adb_shell pm list packages "$package" 2>&1) || {
    printf '%s\n' "$output" >&2
    return 1
  }
  local line
  while IFS= read -r line; do
    [[ "${line%$'\r'}" == "package:$package" ]] && return 1
  done <<< "$output"
  return 0
}

wait_for_package_absent() {
  local package=$1
  local attempt
  for (( attempt = 0; attempt < 30; attempt += 1 )); do
    package_is_absent "$package" && return 0
    sleep 1
  done
  return 1
}

log_phase() {
  printf '\n== Stage Zero connected: %s ==\n' "$1"
}

fail() {
  printf 'Stage Zero connected failure: %s\n' "$1" >&2
  exit 69
}

track_package() {
  local package=$1
  connected_valid_package_id "$package" || fail "refusing to track invalid package identity: $package"
  local tracked
  for tracked in "${tracked_packages[@]}"; do
    [[ "$tracked" != "$package" ]] || return 0
  done
  tracked_packages+=("$package")
}

snapshot_third_party_packages() {
  local output_name=$1
  local -n output_ref=$output_name
  output_ref=$(adb_shell pm list packages -3 2>&1) || {
    printf '%s\n' "$output_ref" >&2
    fail "could not snapshot installed third-party package identities"
  }
  local -a parsed=()
  connected_parse_package_list "$output_ref" parsed ||
    fail "device returned an ambiguous third-party package inventory"
}

track_new_packages() {
  local before=$1
  local after=$2
  local intended=$3
  local -a additions=()
  local delta_status=0
  connected_install_delta "$before" "$after" "$intended" additions || delta_status=$?
  local actual
  for actual in "${additions[@]}"; do
    track_package "$actual"
  done
  (( delta_status == 0 )) ||
    fail "install introduced a malformed or unintended package identity instead of $intended"
}

file_sha256() {
  "$python" -I -c 'import hashlib, pathlib, sys; print(hashlib.sha256(pathlib.Path(sys.argv[1]).read_bytes()).hexdigest())' "$1"
}

signer_digest() {
  local apk=$1
  local output
  output=$("$apksigner" verify --print-certs "$apk" 2>&1) || return 1
  local digest=
  connected_parse_signer_digest "$output" digest || return 1
  printf '%s\n' "$digest"
}

preflight_apk() {
  local apk=$1
  local expected_package=$2
  local expected_runner=$3
  local expected_target=$4
  local expected_signer=$5
  [[ -f "$apk" ]] || fail "required APK is absent: $apk"
  connected_valid_package_id "$expected_package" ||
    fail "invalid expected package identity for $apk: $expected_package"
  [[ "$expected_signer" =~ ^[0-9a-f]{64}$ ]] ||
    fail "invalid expected signer digest for $apk"

  local tree
  tree=$("$aapt2" dump xmltree "$apk" --file AndroidManifest.xml 2>&1) || {
    printf '%s\n' "$tree" >&2
    fail "could not inspect the manifest of $apk with pinned aapt2"
  }
  connected_require_manifest_contract \
    "$tree" "$expected_package" "$expected_runner" "$expected_target" ||
    fail "APK manifest identity/instrumentation contract does not match for $apk"

  local actual_signer
  actual_signer=$(signer_digest "$apk") ||
    fail "could not read exactly one verified signing certificate from $apk"
  [[ "$actual_signer" == "$expected_signer" ]] ||
    fail "APK signing certificate does not match the expected source certificate for $apk"
}

ensure_identity_workspace() {
  [[ -z "$identity_workspace" ]] || return 0
  identity_workspace=$("$python" -c 'import tempfile; print(tempfile.mkdtemp(prefix="mj-connected-identity-"))') ||
    fail "could not create installed-artifact verification workspace"
  [[ "$identity_workspace" == /* && -d "$identity_workspace" ]] ||
    fail "identity workspace was not created at an absolute path"
}

verify_installed_apk() {
  local source_apk=$1
  local package=$2
  local expected_runner=$3
  local expected_target=$4
  local expected_signer=$5
  local path_output
  path_output=$(adb_shell pm path "$package" 2>&1) || {
    printf '%s\n' "$path_output" >&2
    fail "could not query installed source path for $package"
  }
  local device_source=
  connected_parse_pm_path "$path_output" device_source ||
    fail "installed package $package did not expose exactly one authoritative base APK"

  ensure_identity_workspace
  ((identity_pull_index += 1))
  local pulled="$identity_workspace/$identity_pull_index.apk"
  local pull_output
  pull_output=$(adb_device pull "$device_source" "$pulled" 2>&1) || {
    printf '%s\n' "$pull_output" >&2
    fail "could not pull authoritative installed source for $package"
  }
  [[ -f "$pulled" ]] || fail "adb pull did not produce installed source bytes for $package"

  local source_hash
  local installed_hash
  source_hash=$(file_sha256 "$source_apk") ||
    fail "could not hash signed install input $source_apk with pinned Python"
  installed_hash=$(file_sha256 "$pulled") ||
    fail "could not hash pulled installed source for $package with pinned Python"
  [[ "$source_hash" == "$installed_hash" ]] ||
    fail "installed source bytes do not match the signed install input for $package"
  preflight_apk "$pulled" "$package" "$expected_runner" "$expected_target" "$expected_signer"
}

install_apk() {
  local apk=$1
  local package=$2
  local expected_runner=$3
  local expected_target=$4
  local expected_signer=$5
  preflight_apk "$apk" "$package" "$expected_runner" "$expected_target" "$expected_signer"
  track_package "$package"

  local before=
  local after=
  snapshot_third_party_packages before
  local output
  local install_status=0
  output=$(adb_device install -r -t "$apk" 2>&1) || install_status=$?
  snapshot_third_party_packages after
  track_new_packages "$before" "$after" "$package"
  if (( install_status != 0 )); then
    printf '%s\n' "$output" >&2
    fail "failed to install $apk"
  fi
  printf '%s\n' "$output"
  [[ "$output" == *"Success"* ]] || fail "adb did not confirm installation of $apk"
  verify_installed_apk "$apk" "$package" "$expected_runner" "$expected_target" "$expected_signer"
}

run_instrumentation() {
  local selector=$1
  shift
  local output
  output=$(adb_shell am instrument -w -r -e class "$selector" "$@" "$instrumentation" 2>&1) || {
    printf '%s\n' "$output" >&2
    fail "instrumentation command failed: $selector"
  }
  printf '%s\n' "$output"
  local verification_error
  verification_error=$(
    printf '%s\n' "$output" |
      "$python" "$release_result_verifier" "$selector" 2>&1
  ) || {
    printf '%s\n' "$verification_error" >&2
    fail "instrumentation evidence did not exactly match its selector contract: $selector"
  }
}
run_all_instrumentation() {
  local runner=$1
  local expected_name=$2
  local -n expected_tests=$expected_name
  shift 2
  local output
  output=$(adb_shell am instrument -w -r "$@" "$runner" 2>&1) || {
    printf '%s\n' "$output" >&2
    fail "full instrumentation command failed: $runner"
  }
  printf '%s\n' "$output"
  local verification_error
  verification_error=$(
    printf '%s\n' "$output" |
      "$python" "$release_result_verifier" "${expected_tests[@]}" 2>&1
  ) || {
    printf '%s\n' "$verification_error" >&2
    fail "full instrumentation evidence did not exactly match its test contract: $runner"
  }
}

instrumentation_receipt_value() {
  local output=$1
  local key=$2
  local prefix="INSTRUMENTATION_STATUS: $key="
  local value=
  local matches=0
  local line
  while IFS= read -r line; do
    line=${line%$'\r'}
    if [[ "$line" == "$prefix"* ]]; then
      value=${line#"$prefix"}
      ((matches += 1))
    fi
  done <<< "$output"
  [[ $matches -eq 1 && -n "$value" ]] || return 1
  printf '%s\n' "$value"
}

device_wall_time_floor_millis() {
  local seconds
  seconds=$(adb_shell date +%s 2>/dev/null) || return 1
  seconds=${seconds%$'\r'}
  [[ "$seconds" =~ ^[0-9]+$ ]] || return 1
  printf '%s000\n' "$seconds"
}

device_elapsed_realtime_millis() {
  local uptime
  uptime=$(adb_shell cat /proc/uptime 2>/dev/null) || return 1
  uptime=${uptime%$'\r'}
  local seconds=${uptime%% *}
  [[ "$seconds" =~ ^[0-9]+[.][0-9]+$ ]] || return 1
  local whole=${seconds%%.*}
  local fraction=${seconds#*.}000
  fraction=${fraction:0:3}
  printf '%d\n' "$((10#$whole * 1000 + 10#$fraction))"
}

run_release_instrumentation() {
  local -r selector=$1
  [[ "$selector" == "$release_control_selector" ]] ||
    fail "release instrumentation selector was not the exact release class#method allowlist"

  local output
  output=$(adb_shell am instrument -w -r -e class "$selector" "$release_instrumentation" 2>&1) || {
    printf '%s\n' "$output" >&2
    fail "release instrumentation command failed: $selector"
  }
  readonly output
  printf '%s\n' "$output"

  local verification_error
  verification_error=$(
    printf '%s\n' "$output" |
      /usr/bin/python3.11 "$release_result_verifier" "${release_expected_tests[@]}" 2>&1
  ) || {
    printf '%s\n' "$verification_error" >&2
    fail "release instrumentation evidence did not exactly match its selector contract: $selector"
  }
}

force_stop_target() {
  adb_shell am force-stop "$app_package" >/dev/null ||
    fail "could not force-stop target package before an external control"
  local remaining_pid
  remaining_pid=$(adb_shell pidof "$app_package" 2>/dev/null || true)
  [[ -z "${remaining_pid//$'\r'/}" ]] ||
    fail "target process survived external force-stop: $remaining_pid"
}
launch_target_process() {
  local output
  output=$(adb_shell am start -W \
    -a android.intent.action.MAIN \
    -c android.intent.category.LAUNCHER \
    -n "$app_package/com.mudlej.mjgallery.MainActivity" 2>&1) || {
    printf '%s\n' "$output" >&2
    fail "could not launch target process for external lifecycle control"
  }
  printf '%s\n' "$output"
  [[ "$output" == *"Status: ok"* &&
    "$output" == *"Activity: $app_package/com.mudlej.mjgallery.MainActivity"* ]] ||
    fail "target process launch did not reach the exact production activity"
}
kill_background_target_preserving_task() {
  adb_shell input keyevent KEYCODE_HOME >/dev/null ||
    fail "could not background target task before process-death control"
  sleep 1
  adb_shell am kill "$app_package" >/dev/null ||
    fail "could not kill background target process for process-death control"
  local attempt
  local remaining_pid
  for (( attempt = 0; attempt < 25; attempt += 1 )); do
    remaining_pid=$(adb_shell pidof "$app_package" 2>/dev/null || true)
    [[ -z "${remaining_pid//$'\r'/}" ]] && return
    sleep 0.2
  done
  fail "target process survived state-preserving background kill: $remaining_pid"
}
remove_target_task_preserving_data() {
  run_instrumentation "$process_control_class#finishAndRemoveTargetTaskPreservingData"
  force_stop_target
  local output
  local line
  local target_task_present
  local attempt
  for (( attempt = 0; attempt < 25; attempt += 1 )); do
    output=$(adb_shell dumpsys activity recents 2>&1) ||
      fail "could not verify target launcher-task removal"
    target_task_present=false
    while IFS= read -r line; do
      if [[ "$line" == *"* Recent #"* && "$line" == *":$app_package}"* ]]; then
        target_task_present=true
        break
      fi
    done <<< "$output"
    [[ "$target_task_present" == false ]] && return
    sleep 0.2
  done
  fail "target launcher task survived the cold-restoration precondition"
}
run_restoration_instrumentation() {
  local selector=$1
  shift
  local output
  output=$(adb_shell am instrument -w -r -e class "$selector" "$@" "$benchmark_instrumentation" 2>&1) || {
    printf '%s\n' "$output" >&2
    fail "restoration instrumentation command failed: $selector"
  }
  printf '%s\n' "$output"
  local verification_error
  verification_error=$(
    printf '%s\n' "$output" |
      "$python" "$release_result_verifier" "$selector" 2>&1
  ) || {
    printf '%s\n' "$verification_error" >&2
    fail "restoration evidence did not exactly match its selector contract: $selector"
  }
}
prepare_benchmark_controller_apk() {
  [[ -f "$benchmark_unsigned_apk" ]] ||
    fail "benchmark assembly did not produce its unsigned controller APK"
  if [[ -z "$controller_signing_workspace" ]]; then
    controller_signing_workspace=$(mktemp -d "${TMPDIR:-/tmp}/mj-gallery-controller-signing.XXXXXXXX") ||
      fail "could not create the controller signing workspace"
    "$keytool" \
      -genkeypair \
      -alias mj-stage-zero-controller \
      -keyalg RSA \
      -keysize 3072 \
      -validity 2 \
      -dname "CN=MJ Gallery Stage Zero Controller" \
      -keystore "$controller_signing_workspace/controller.p12" \
      -storetype PKCS12 \
      -storepass mj-stage-zero-controller \
      -keypass mj-stage-zero-controller \
      -noprompt >/dev/null 2>&1 ||
      fail "could not generate the ephemeral controller signing identity"
  fi
  benchmark_apk="$controller_signing_workspace/benchmark-controller.apk"
  rm -f -- "$benchmark_apk"
  "$apksigner" sign \
    --ks "$controller_signing_workspace/controller.p12" \
    --ks-type PKCS12 \
    --ks-pass pass:mj-stage-zero-controller \
    --key-pass pass:mj-stage-zero-controller \
    --out "$benchmark_apk" \
    "$benchmark_unsigned_apk" ||
    fail "could not sign the external controller APK"
  "$apksigner" verify --verbose --print-certs "$benchmark_apk" >/dev/null ||
    fail "the signed external controller APK did not verify"
}

revoke_media_permissions() {
  local permission
  for permission in \
    android.permission.READ_EXTERNAL_STORAGE \
    android.permission.READ_MEDIA_IMAGES \
    android.permission.READ_MEDIA_VIDEO \
    android.permission.READ_MEDIA_VISUAL_USER_SELECTED
  do
    adb_shell pm revoke "$app_package" "$permission" >/dev/null 2>&1 || true
  done
}

grant_full_media_permissions() {
  if (( api >= 33 )); then
    adb_shell pm grant "$app_package" android.permission.READ_MEDIA_IMAGES >/dev/null ||
      fail "could not grant full image permission outside the target process"
    adb_shell pm grant "$app_package" android.permission.READ_MEDIA_VIDEO >/dev/null ||
      fail "could not grant full video permission outside the target process"
  else
    adb_shell pm grant "$app_package" android.permission.READ_EXTERNAL_STORAGE >/dev/null ||
      fail "could not grant legacy full media permission outside the target process"
  fi
}
delete_timeline_grid_proof_rows() {
  adb_shell \
    "content delete --uri content://media/external_primary/images/media --where \"_display_name LIKE 'mj-grid-proof-%'\"" \
    >/dev/null
}


grant_selected_media_permission() {
  local output
  output=$(adb_shell pm grant "$app_package" android.permission.READ_MEDIA_VISUAL_USER_SELECTED 2>&1) || {
    printf '%s\n' "$output" >&2
    fail "could not grant selected-media permission outside the target process on API $api"
  }
}
runtime_permission_state() {
  local package=$1
  local permission=$2
  local dump
  dump=$(adb_shell dumpsys package "$package" 2>&1) || {
    printf '%s\n' "$dump" >&2
    return 1
  }
  if [[ "$dump" == *"$permission: granted=true"* ]]; then
    printf 'true'
  elif [[ "$dump" == *"$permission: granted=false"* ]]; then
    printf 'false'
  else
    printf 'runtime permission %s was absent from package %s state\n' "$permission" "$package" >&2
    return 1
  fi
}

restore_talkback_notification_permission() {
  case "$talkback_notification_was_granted" in
    true)
      adb_shell pm grant --user 0 "$talkback_package" "$talkback_notification_permission" >/dev/null
      ;;
    false)
      adb_shell pm revoke --user 0 "$talkback_package" "$talkback_notification_permission" >/dev/null
      ;;
    '')
      return 0
      ;;
    *)
      printf 'invalid saved TalkBack notification-permission state: %q\n' \
        "$talkback_notification_was_granted" >&2
      return 1
      ;;
  esac
}

restore_setting() {
  local namespace=$1
  local key=$2
  local value=$3
  if [[ -z "$value" || "$value" == null ]]; then
    adb_shell settings delete "$namespace" "$key" >/dev/null
  else
    adb_shell settings put "$namespace" "$key" "$value" >/dev/null
  fi
}

parse_accessibility_service_set() {
  local raw=$1
  local output_name=$2
  local -n output=$output_name
  output=()
  [[ -n "$raw" && "$raw" != null ]] || return 0
  [[ "$raw" != :* && "$raw" != *: && "$raw" != *::* ]] || return 2

  local component_pattern='^[A-Za-z0-9_]+([.][A-Za-z0-9_]+)*/[.]?[A-Za-z0-9_$]+([.][A-Za-z0-9_$]+)*$'
  local -a components=()
  IFS=: read -r -a components <<< "$raw"
  local component
  local existing
  for component in "${components[@]}"; do
    [[ "$component" =~ $component_pattern ]] || return 2
    for existing in "${output[@]}"; do
      [[ "$existing" != "$component" ]] || return 2
    done
    output+=("$component")
  done
}

accessibility_service_sets_equal() {
  local expected_raw=$1
  local actual_raw=$2
  local -a expected=()
  local -a actual=()
  parse_accessibility_service_set "$expected_raw" expected || return 2
  parse_accessibility_service_set "$actual_raw" actual || return 2
  (( ${#expected[@]} == ${#actual[@]} )) || return 1

  local expected_component
  local actual_component
  local found
  for expected_component in "${expected[@]}"; do
    found=false
    for actual_component in "${actual[@]}"; do
      if [[ "$actual_component" == "$expected_component" ]]; then
        found=true
        break
      fi
    done
    [[ "$found" == true ]] || return 1
  done
}

wait_for_enabled_accessibility_services() {
  local expected=$1
  local observed=
  local comparison
  local attempt
  for (( attempt = 0; attempt < 40; attempt += 1 )); do
    observed=$(adb_shell settings get secure enabled_accessibility_services 2>&1) || {
      printf '%s\n' "$observed" >&2
      return 1
    }
    observed=${observed//$'\r'/}
    if accessibility_service_sets_equal "$expected" "$observed"; then
      return 0
    else
      comparison=$?
    fi
    if (( comparison == 2 )); then
      printf 'unparseable enabled accessibility-service state: %q\n' "$observed" >&2
      return 2
    fi
    sleep 0.25
  done
  printf 'enabled accessibility services did not converge; expected %q, observed %q\n' \
    "$expected" "$observed" >&2
  return 1
}

accessibility_components_argument() {
  local components=$1
  if [[ -z "$components" || "$components" == null ]]; then
    printf '%s' '@none'
  else
    printf '%s' "$components"
  fi
}

wait_for_exact_accessibility_state() {
  local expected_enabled=$1
  local expected_bound=$2
  wait_for_enabled_accessibility_services "$expected_enabled" || return
  run_instrumentation \
    "$accessibility_state_class#verifyExactAccessibilityServiceState" \
    -e mjExpectedEnabledAccessibilityServices "$(accessibility_components_argument "$expected_enabled")" \
    -e mjExpectedBoundAccessibilityServices "$(accessibility_components_argument "$expected_bound")"
}

verify_real_accessibility_service() {
  local service=$1
  shift
  if [[ "$service" == "$talkback_service" ]]; then
    adb_shell pm grant --user 0 "$talkback_package" "$talkback_notification_permission" >/dev/null ||
      fail "could not suppress TalkBack's unrelated notification permission prompt"
    adb_shell am force-stop "$talkback_package" >/dev/null 2>&1 || true
  fi
  adb_shell settings put secure enabled_accessibility_services "$service" >/dev/null ||
    fail "could not enable installed accessibility service $service"
  adb_shell settings put secure accessibility_enabled 1 >/dev/null ||
    fail "could not enable platform accessibility for $service"
  wait_for_exact_accessibility_state "$service" "$service" ||
    fail "configured accessibility service did not become the exact enabled and bound singleton: $service"
  run_instrumentation \
    "$real_accessibility_class#verifyRealAccessibilityServiceIsActive" \
    -e mjExpectedAccessibilityService "$service" \
    "$@"
  restore_setting secure enabled_accessibility_services "$enabled_accessibility_services" ||
    fail "could not restore accessibility services after $service control"
  restore_setting secure accessibility_enabled "$accessibility_enabled" ||
    fail "could not restore accessibility state after $service control"
  restore_setting secure touch_exploration_enabled "$touch_exploration_enabled" ||
    fail "could not restore touch exploration after $service control"
  local restored_bound_services=
  if [[ "$accessibility_enabled" == 1 ]]; then
    restored_bound_services=$enabled_accessibility_services
  fi
  wait_for_exact_accessibility_state "$enabled_accessibility_services" "$restored_bound_services" ||
    fail "accessibility services did not converge to their exact pre-control state after $service"
  if [[ "$service" == "$talkback_service" ]]; then
    restore_talkback_notification_permission ||
      fail "could not restore TalkBack notification permission after its control"
  fi
}
[[ "$accessibility_enabled" == 0 || "$accessibility_enabled" == 1 ]] ||
  fail "device returned an unparseable accessibility enabled state: $accessibility_enabled"
accessibility_service_sets_equal "$enabled_accessibility_services" "$enabled_accessibility_services" ||
  fail "device returned an unparseable enabled accessibility-service set: $enabled_accessibility_services"




cleanup() {
  local status=$?
  trap - EXIT
  set +e
  printf '\n== Stage Zero connected: cleanup ==\n'
  local package
  for package in "${tracked_packages[@]}"; do
    adb_shell am force-stop "$package" >/dev/null 2>&1
  done
  restore_setting system font_scale "$font_scale" ||
    { printf 'failed to restore font scale\n' >&2; (( status == 0 )) && status=70; }
  restore_setting global window_animation_scale "$window_animation_scale" ||
    { printf 'failed to restore window animation scale\n' >&2; (( status == 0 )) && status=70; }
  restore_setting global transition_animation_scale "$transition_animation_scale" ||
    { printf 'failed to restore transition animation scale\n' >&2; (( status == 0 )) && status=70; }
  restore_setting global animator_duration_scale "$animator_scale" ||
    { printf 'failed to restore animator duration scale\n' >&2; (( status == 0 )) && status=70; }
  restore_setting secure enabled_accessibility_services "$enabled_accessibility_services" ||
    { printf 'failed to restore accessibility services\n' >&2; (( status == 0 )) && status=70; }
  restore_setting secure accessibility_enabled "$accessibility_enabled" ||
    { printf 'failed to restore accessibility enabled state\n' >&2; (( status == 0 )) && status=70; }
  restore_setting secure touch_exploration_enabled "$touch_exploration_enabled" ||
    { printf 'failed to restore touch exploration state\n' >&2; (( status == 0 )) && status=70; }
  wait_for_enabled_accessibility_services "$enabled_accessibility_services" ||
    { printf 'enabled accessibility services did not converge during cleanup\n' >&2; (( status == 0 )) && status=70; }
  restore_talkback_notification_permission ||
    { printf 'failed to restore TalkBack notification permission\n' >&2; (( status == 0 )) && status=70; }
  restore_setting system accelerometer_rotation "$accelerometer_rotation" ||
    { printf 'failed to restore accelerometer rotation state\n' >&2; (( status == 0 )) && status=70; }
  restore_setting system user_rotation "$user_rotation" ||
    { printf 'failed to restore user rotation\n' >&2; (( status == 0 )) && status=70; }
  if [[ "$accelerometer_rotation" == 1 ]]; then
    adb_shell wm user-rotation free >/dev/null 2>&1
  else
    adb_shell wm user-rotation lock "$user_rotation" >/dev/null 2>&1
  fi
  delete_timeline_grid_proof_rows ||
    { printf 'failed to delete owned Timeline grid proof rows\n' >&2; (( status == 0 )) && status=70; }
  adb_shell wm size "$size_restore" >/dev/null 2>&1 ||
    { printf 'failed to restore display size override\n' >&2; (( status == 0 )) && status=70; }
  adb_shell wm density "$density_restore" >/dev/null 2>&1 ||
    { printf 'failed to restore display density override\n' >&2; (( status == 0 )) && status=70; }
  if [[ -n "$selected_transport" ]]; then
    if ! adb_shell bmgr wipe "$selected_transport" "$app_package" >/dev/null 2>&1; then
      printf 'failed to wipe target backup data during cleanup\n' >&2
      (( status == 0 )) && status=70
    fi
  fi
  for package in "${tracked_packages[@]}"; do
    adb_device uninstall "$package" >/dev/null 2>&1
  done
  for package in "${tracked_packages[@]}"; do
    if ! wait_for_package_absent "$package"; then
      printf 'failed to remove tracked package %s during cleanup\n' "$package" >&2
      (( status == 0 )) && status=70
    fi
  done
  if [[ -n "$prior_transport" && "$selected_transport" != "$prior_transport" ]]; then
    if ! adb_shell bmgr transport "$prior_transport" >/dev/null 2>&1; then
      printf 'failed to restore prior Android backup transport %s\n' "$prior_transport" >&2
      (( status == 0 )) && status=70
    fi
  fi
  if [[ -n "$backup_was_enabled" ]]; then
    if ! adb_shell bmgr enable "$backup_was_enabled" >/dev/null 2>&1; then
      printf 'failed to restore Android Backup Manager enabled=%s state\n' "$backup_was_enabled" >&2
      (( status == 0 )) && status=70
    fi
  fi
  if [[ "$default_artifact_dirty" == true ]]; then
    if ! ./gradlew "${common_args[@]}" :app:assembleDebug; then
      printf 'failed to rebuild the default versionCode 1 debug artifact\n' >&2
      (( status == 0 )) && status=70
    fi
  fi
  if [[ -n "$release_workspace" ]]; then
    if ! rm -rf -- "$release_workspace" || [[ -e "$release_workspace" ]]; then
      printf 'failed to delete ephemeral release signing workspace %s\n' "$release_workspace" >&2
      (( status == 0 )) && status=70
    fi
  fi
  if [[ -n "$controller_signing_workspace" ]]; then
    if ! "$python" -c 'import pathlib, shutil, sys; path = pathlib.Path(sys.argv[1]); shutil.rmtree(path); assert not path.exists()' "$controller_signing_workspace"; then
      printf 'failed to delete ephemeral controller signing workspace %s\n' "$controller_signing_workspace" >&2
      (( status == 0 )) && status=70
    fi
  fi
  if [[ -n "$identity_workspace" ]]; then
    if ! "$python" -c 'import pathlib, shutil, sys; path = pathlib.Path(sys.argv[1]); shutil.rmtree(path); assert not path.exists()' "$identity_workspace"; then
      printf 'failed to delete installed-artifact verification workspace %s\n' "$identity_workspace" >&2
      (( status == 0 )) && status=70
    fi
  fi
  if [[ "$release_handoff_verified" == true ]]; then
    if ! chmod 700 -- "$release_handoff" ||
      ! "$python" -c 'import pathlib, shutil, sys; path = pathlib.Path(sys.argv[1]); shutil.rmtree(path); assert not path.exists()' "$release_handoff"; then
      printf 'failed to delete protected reproducible-release handoff %s\n' "$release_handoff" >&2
      (( status == 0 )) && status=70
    fi
  fi
  exit "$status"
}
for package in "${tracked_packages[@]}"; do
  package_query=$(adb_shell pm list packages "$package" 2>&1) || {
    printf '%s\n' "$package_query" >&2
    printf 'could not inspect pre-existing package state for %s\n' "$package" >&2
    exit 69
  }
  while IFS= read -r package_line; do
    [[ "${package_line%$'\r'}" != "package:$package" ]] || {
      printf 'tracked package %s is already installed; use a clean test device to preserve its app data\n' "$package" >&2
      exit 65
    }
  done <<< "$package_query"
done
trap cleanup EXIT

log_phase "clean absent/revoked baseline"

log_phase "ordinary app instrumentation"
./gradlew "${common_args[@]}" :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleBenchmark :benchmark:assembleBenchmark :diagnostics:assembleDebugAndroidTest
[[ -f "$base_apk" && -f "$test_apk" && -f "$diagnostics_test_apk" && -f "$benchmark_target_apk" && -f "$benchmark_unsigned_apk" ]] ||
  fail "ordinary instrumentation build did not produce the debug, diagnostics, benchmark-target, and restoration-control APKs"
prepare_benchmark_controller_apk
debug_signer_digest=$(signer_digest "$base_apk") ||
  fail "could not establish the exact debug source certificate"
benchmark_signer_digest=$(signer_digest "$benchmark_apk") ||
  fail "could not establish the exact restoration-control source certificate"
[[ "$benchmark_signer_digest" != "$debug_signer_digest" ]] ||
  fail "external controller and target unexpectedly share one signing identity"
install_apk "$base_apk" "$app_package" "" "" "$debug_signer_digest"
install_apk \
  "$test_apk" \
  "$test_package" \
  androidx.test.runner.AndroidJUnitRunner \
  "$app_package" \
  "$debug_signer_digest"
install_apk \
  "$diagnostics_test_apk" \
  "$diagnostics_test_package" \
  androidx.test.runner.AndroidJUnitRunner \
  "$diagnostics_test_package" \
  "$debug_signer_digest"
install_apk "$benchmark_target_apk" "$benchmark_target_package" "" "" "$debug_signer_digest"
install_apk \
  "$benchmark_apk" \
  "$benchmark_test_package" \
  androidx.test.runner.AndroidJUnitRunner \
  "$benchmark_test_package" \
  "$benchmark_signer_digest"
run_all_instrumentation \
  "$instrumentation" \
  ordinary_expected_tests \
  -e class "$ordinary_control_selector"
run_all_instrumentation \
  "$diagnostics_instrumentation" \
  diagnostics_expected_tests \
  -e class "$diagnostics_control_selector"

log_phase "Timeline grid seed and fresh-process decode control"
adb_shell pm clear "$app_package" >/dev/null ||
  fail "could not clear target app before Timeline grid seed"
force_stop_target
revoke_media_permissions
grant_full_media_permissions
delete_timeline_grid_proof_rows ||
  fail "could not remove stale Timeline grid proof rows before seed"
run_instrumentation "$timeline_grid_class#seedPinchAndAdaptiveGridPreferences"
force_stop_target
run_instrumentation "$timeline_grid_class#verifyFreshProcessDecodesAdaptiveGridPreferences"
talkback_notification_was_granted=$(
  runtime_permission_state "$talkback_package" "$talkback_notification_permission"
) || fail "could not snapshot TalkBack notification permission"
log_phase "real accessibility-service controls"
verify_real_accessibility_service "com.google.android.marvin.talkback/.TalkBackService"
verify_real_accessibility_service "$switch_access_service"

log_phase "revoked media-permission control"
adb_shell pm clear "$app_package" >/dev/null ||
  fail "could not clear target app into an externally revoked baseline"
force_stop_target
revoke_media_permissions
run_instrumentation "$media_permission_class#verifyRevokedMediaPermission"

log_phase "full media-permission control"
force_stop_target
revoke_media_permissions
grant_full_media_permissions
run_instrumentation "$media_permission_class#verifyFullMediaPermission"

log_phase "selected media-permission control"
force_stop_target
revoke_media_permissions
grant_selected_media_permission
run_instrumentation "$media_permission_class#verifySelectedMediaPermission"

log_phase "post-revoke media-permission control"
force_stop_target
revoke_media_permissions
run_instrumentation "$media_permission_class#verifyPostRevokeMediaPermission"
force_stop_target


log_phase "durable cold-start navigation restoration seed"
run_restoration_instrumentation \
  "$restoration_class#seedSettingsOverMemoriesAndBackgroundTask" \
  -e mjTargetPackage "$app_package"
remove_target_task_preserving_data
printf 'removed the %s launcher task and process while retaining package data\n' "$app_package"
log_phase "durable cold-start navigation restoration verify"
run_restoration_instrumentation \
  "$restoration_class#verifySettingsOverMemoriesRestored" \
  -e mjTargetPackage "$app_package"

log_phase "true process-death retained Settings state seed"
run_restoration_instrumentation \
  "$restoration_class#seedRetainedSettingsQueryAndBackgroundTask" \
  -e mjTargetPackage "$app_package"
kill_background_target_preserving_task
printf 'killed background %s process while retaining its launcher task\n' "$app_package"
log_phase "true process-death retained Settings state verify"
run_restoration_instrumentation \
  "$restoration_class#verifyRetainedSettingsQueryRestored" \
  -e mjTargetPackage "$app_package"

log_phase "true process-death diagnostic export seed"
run_restoration_instrumentation \
  "$restoration_class#seedReadyDiagnosticExportAndBackgroundTask" \
  -e mjTargetPackage "$app_package"
kill_background_target_preserving_task
printf 'killed background %s process with a ready diagnostic export\n' "$app_package"
log_phase "true process-death diagnostic export Review verify"
run_restoration_instrumentation \
  "$restoration_class#verifyDiagnosticExportRestoredToReview" \
  -e mjTargetPackage "$app_package"

process_exit_clear_output=$(adb_shell pm clear "$app_package" 2>&1) || {
  printf '%s\n' "$process_exit_clear_output" >&2
  fail "could not clear target-owned diagnostics before the real process-exit baseline"
}
[[ "${process_exit_clear_output%$'\r'}" == Success ]] ||
  fail "target-owned diagnostic baseline clear was not acknowledged"
adb_shell cmd activity clear-exit-info --user current "$app_package" >/dev/null ||
  fail "could not clear platform process-exit history before the controlled baseline"
log_phase "real process-exit diagnostic baseline"
process_exit_baseline_output=$(
  run_instrumentation "$process_exit_class#captureDurableProcessExitBaseline"
)
printf '%s\n' "$process_exit_baseline_output"
process_exit_baseline_cursor=$(
  instrumentation_receipt_value "$process_exit_baseline_output" mjProcessExitCursor
) || fail "real process-exit baseline did not return exactly one durable cursor receipt"
process_exit_baseline_count=$(
  instrumentation_receipt_value "$process_exit_baseline_output" mjProcessExitRecordCount
) || fail "real process-exit baseline did not return exactly one record-count receipt"
[[ "$process_exit_baseline_cursor" == - ]] ||
  fail "real process-exit baseline cursor was not empty after the controlled clear"
[[ "$process_exit_baseline_count" == 0 ]] ||
  fail "real process-exit baseline record count was not zero after the controlled clear"
launch_target_process
sleep 1
process_exit_pid=$(adb_shell pidof "$app_package" 2>/dev/null || true)
[[ "$process_exit_pid" =~ ^[0-9]+$ ]] ||
  fail "target process was not alive immediately before the externally controlled kill"
process_exit_wall_start=$(device_wall_time_floor_millis) ||
  fail "could not capture the device wall-clock kill-window start"
process_exit_elapsed_start=$(device_elapsed_realtime_millis) ||
  fail "could not capture the device monotonic kill-window start"
kill_background_target_preserving_task
process_exit_elapsed_end=$(device_elapsed_realtime_millis) ||
  fail "could not capture the device monotonic kill-window end"
process_exit_wall_end_floor=$(device_wall_time_floor_millis) ||
  fail "could not capture the device wall-clock kill-window end"
process_exit_wall_end=$((process_exit_wall_end_floor + 999))
(( process_exit_elapsed_end >= process_exit_elapsed_start &&
   process_exit_elapsed_end - process_exit_elapsed_start <= 30000 )) ||
  fail "external process kill exceeded its bounded monotonic window"
(( process_exit_wall_end >= process_exit_wall_start &&
   process_exit_wall_end - process_exit_wall_start <= 30000 )) ||
  fail "external process kill exceeded its bounded wall-clock window"

log_phase "real process-exit diagnostic import"
process_exit_import_output=$(
  run_instrumentation \
    "$process_exit_class#importRealProcessExit" \
    -e mjProcessExitBaselineCursor "$process_exit_baseline_cursor" \
    -e mjProcessExitKillWallStart "$process_exit_wall_start" \
    -e mjProcessExitKillWallEnd "$process_exit_wall_end" \
    -e mjProcessExitKillElapsedStart "$process_exit_elapsed_start" \
    -e mjProcessExitKillElapsedEnd "$process_exit_elapsed_end"
)
printf '%s\n' "$process_exit_import_output"
process_exit_imported_cursor=$(
  instrumentation_receipt_value "$process_exit_import_output" mjProcessExitCursor
) || fail "real process-exit import did not return exactly one durable cursor receipt"
process_exit_fingerprint=$(
  instrumentation_receipt_value "$process_exit_import_output" mjProcessExitFingerprint
) || fail "real process-exit import did not return exactly one fingerprint receipt"
process_exit_timestamp=$(
  instrumentation_receipt_value "$process_exit_import_output" mjProcessExitTimestamp
) || fail "real process-exit import did not return exactly one timestamp receipt"
[[ "$process_exit_imported_cursor" =~ ^[A-Za-z0-9_-]{43}(,[A-Za-z0-9_-]{43})*$ ]] ||
  fail "real process-exit import returned a malformed durable cursor"
[[ "$process_exit_imported_cursor" != "$process_exit_baseline_cursor" ]] ||
  fail "real process-exit import did not advance the durable cursor"
[[ "$process_exit_fingerprint" =~ ^[A-Za-z0-9_-]{43}$ &&
  ",$process_exit_imported_cursor," == *",$process_exit_fingerprint,"* ]] ||
  fail "real process-exit import receipt was not present in its durable cursor"
[[ "$process_exit_timestamp" =~ ^[0-9]+$ ]] ||
  fail "real process-exit import returned a malformed timestamp"
(( process_exit_timestamp >= process_exit_wall_start &&
   process_exit_timestamp <= process_exit_wall_end )) ||
  fail "real process-exit import receipt fell outside the external kill window"

log_phase "real process-exit diagnostic second-restart durability and export"
launch_target_process
process_exit_restart_pid=$(adb_shell pidof "$app_package" 2>/dev/null || true)
[[ "$process_exit_restart_pid" =~ ^[0-9]+$ ]] ||
  fail "the process that imported real exit evidence was absent before the second restart"
force_stop_target
run_instrumentation \
  "$process_exit_class#verifyProcessExitDurabilityAndExport" \
  -e mjExpectedProcessExitCursor "$process_exit_imported_cursor" \
  -e mjExpectedProcessExitFingerprint "$process_exit_fingerprint" \
  -e mjExpectedProcessExitTimestamp "$process_exit_timestamp"

log_phase "higher-version upgrade restoration seed"
run_restoration_instrumentation \
  "$restoration_class#seedSettingsOverMemoriesAndBackgroundTask" \
  -e mjTargetPackage "$app_package"
default_artifact_dirty=true
./gradlew "${common_args[@]}" -PmjDebugVersionCode=2 :app:assembleDebug
install_apk "$base_apk" "$app_package" "" "" "$debug_signer_digest"
log_phase "higher-version upgrade restoration verify"
run_restoration_instrumentation \
  "$restoration_class#verifySettingsOverMemoriesRestored" \
  -e mjTargetPackage "$app_package" \
  -e mjExpectedMinVersionCode 2

adb_device uninstall "$app_package" >/dev/null
./gradlew "${common_args[@]}" :app:assembleDebug
default_artifact_dirty=false
install_apk "$base_apk" "$app_package" "" "" "$debug_signer_digest"
install_apk \
  "$test_apk" \
  "$test_package" \
  androidx.test.runner.AndroidJUnitRunner \
  "$app_package" \
  "$debug_signer_digest"

log_phase "backup transport preflight"
transports=$(adb_shell bmgr list transports 2>&1) || {
  printf '%s\n' "$transports" >&2
  fail "Android Backup Manager did not list transports"
}
printf '%s\n' "$transports"
while IFS= read -r line; do
  line=${line%$'\r'}
  if [[ "$line" =~ ^[[:space:]]*\*[[:space:]]*(.+)$ ]]; then
    prior_transport=${BASH_REMATCH[1]%%[[:space:]]*}
    break
  fi
done <<< "$transports"
[[ -n "$prior_transport" ]] || fail "Android Backup Manager exposed no selected transport"

for candidate in \
  com.android.localtransport/.LocalTransport \
  android/com.android.internal.backup.LocalTransport
do
  while IFS= read -r line; do
    line=${line%$'\r'}
    if [[ "$line" == *"$candidate"* ]]; then
      selected_transport=$candidate
      break 2
    fi
  done <<< "$transports"
done
[[ -n "$selected_transport" ]] || {
  fail "device $serial exposes no supported deterministic Android backup/restore transport (need LocalTransport); uninstall-only proof is forbidden"
}

enabled_output=$(adb_shell bmgr enabled 2>&1) || {
  printf '%s\n' "$enabled_output" >&2
  fail "Android Backup Manager enabled-state query failed"
}
case "$enabled_output" in
  *"currently enabled"*) backup_was_enabled=true ;;
  *"currently disabled"*) backup_was_enabled=false ;;
  *) fail "Android Backup Manager returned an unrecognized enabled state: $enabled_output" ;;
esac
if [[ "$backup_was_enabled" == false ]]; then
  adb_shell bmgr enable true >/dev/null || fail "could not enable Android Backup Manager for the installed proof"
fi
transport_output=$(adb_shell bmgr transport "$selected_transport" 2>&1) || {
  printf '%s\n' "$transport_output" >&2
  fail "could not select supported transport $selected_transport"
}
printf '%s\n' "$transport_output"
[[ "$transport_output" == *"$selected_transport"* ]] || fail "Backup Manager did not confirm transport $selected_transport"
adb_shell bmgr wipe "$selected_transport" "$app_package" >/dev/null 2>&1 ||
  fail "could not wipe prior target backup data on supported transport $selected_transport"

log_phase "backup exclusion seed"
adb_shell pm clear "$app_package" >/dev/null || fail "could not clear target app before backup seed"
run_instrumentation "$backup_class#seedExcludedState"
receipt=$(adb_device exec-out run-as "$app_package" cat "$receipt_path" 2>&1) || {
  printf '%s\n' "$receipt" >&2
  fail "could not retrieve the app-owned backup seed receipt"
}
seeded_epoch=
seeded_key_digest=
seeded_shards=
seeded_marker=
while IFS='=' read -r key value; do
  value=${value%$'\r'}
  case "$key" in
    epoch) seeded_epoch=$value ;;
    keyDigest) seeded_key_digest=$value ;;
    shards) seeded_shards=$value ;;
    marker) seeded_marker=$value ;;
  esac
done <<< "$receipt"
[[ "$seeded_epoch" =~ ^[A-Za-z0-9_-]+$ ]] || fail "seed receipt has an invalid diagnostic token epoch"
[[ "$seeded_key_digest" =~ ^[0-9a-f]{64}$ ]] || fail "seed receipt has an invalid token-key digest"
[[ "$seeded_shards" =~ ^[A-Za-z0-9_.-]+(,[A-Za-z0-9_.-]+)*$ ]] || fail "seed receipt has no valid diagnostic shard list"
[[ "$seeded_marker" =~ ^[A-Za-z0-9_-]+$ ]] || fail "seed receipt has an invalid device-local marker"
printf 'seeded preferences, diagnostics shards=%s, token epoch=%s, token-key digest=%s, and device-local markers=%s\n' \
  "$seeded_shards" "$seeded_epoch" "$seeded_key_digest" "$seeded_marker"

log_phase "platform backup rejection"
adb_shell am force-stop "$app_package"
backup_output=$(adb_shell bmgr backupnow "$app_package" 2>&1) || {
  printf '%s\n' "$backup_output" >&2
  fail "platform backup command failed on supported transport $selected_transport"
}
printf '%s\n' "$backup_output"
[[ "$backup_output" != *"Exception"* && "$backup_output" != *"Transport error"* ]] || {
  fail "platform backup failed on supported transport $selected_transport"
}
if [[ "$backup_output" != *"Package $app_package with result: Backup is not allowed"* &&
      "$backup_output" != *"$app_package"*"not eligible for backup"* ]]; then
  fail "platform backup did not confirm the production manifest's fail-closed rejection"
fi

log_phase "reinstall after fail-closed backup rejection"
adb_shell bmgr enable false >/dev/null || fail "could not suppress install-time auto-restore"
adb_device uninstall "$app_package" >/dev/null || fail "could not uninstall seeded target app"
wait_for_package_absent "$app_package" ||
  fail "seeded target app remained installed after backup rejection"
install_apk "$base_apk" "$app_package" "" "" "$debug_signer_digest"
adb_shell bmgr enable true >/dev/null || fail "could not re-enable Backup Manager"
install_apk \
  "$test_apk" \
  "$test_package" \
  androidx.test.runner.AndroidJUnitRunner \
  "$app_package" \
  "$debug_signer_digest"

log_phase "post-reinstall absence assertions"
run_instrumentation \
  "$backup_class#verifyExcludedStateWasNotTransferred" \
  -e mjSeededEpoch "$seeded_epoch" \
  -e mjSeededKeyDigest "$seeded_key_digest" \
  -e mjSeededShards "$seeded_shards" \
  -e mjSeededMarker "$seeded_marker"
printf 'verified absent/default: DataStore preferences, seeded diagnostic shards/metadata/token key/epoch, credential/device-protected databases and preferences, root/file/external markers\n'

log_phase "exact minified production release export and Sharesheet grant"
adb_shell am force-stop "$app_package" >/dev/null 2>&1 || true
adb_device uninstall "$test_package" >/dev/null 2>&1 || true
adb_device uninstall "$app_package" >/dev/null 2>&1 || true

keytool=$("$python" -c 'import pathlib; print(pathlib.Path("/usr/bin/java").resolve(strict=True).parent / "keytool")') ||
  fail "could not resolve keytool below the content-pinned JDK"
[[ "$keytool" == /* && -x "$keytool" ]] ||
  fail "content-pinned Java keytool is unavailable"

release_workspace=$(mktemp -d "${TMPDIR:-/tmp}/mj-gallery-release-control.XXXXXXXX") ||
  fail "could not create the ephemeral release signing workspace"
canonical_release_workspace=$(cd "$release_workspace" && pwd -P) ||
  fail "could not resolve the ephemeral release signing workspace"
release_workspace=$canonical_release_workspace
[[ "$release_workspace" != "$repo_root" && "$release_workspace" != "$repo_root/"* ]] ||
  fail "ephemeral release signing workspace must be outside the repository"
chmod 700 "$release_workspace" || fail "could not restrict the ephemeral release signing workspace"
[[ -n "$release_handoff" && "$release_handoff" == /* ]] ||
  fail "MJ_GALLERY_RELEASE_HANDOFF must name the absolute protected isolated-release handoff"
handoff_verification=$(
  "$python" "$repo_root/scripts/verify-isolated-release.py" --verify-handoff "$release_handoff"
) || fail "isolated-release handoff verification failed"
declare -A handoff_expected_hashes=()
while IFS=$'\t' read -r marker name digest extra; do
  [[ "$marker" == HANDOFF_SHA256 && "$digest" =~ ^[0-9a-f]{64}$ && -z "$extra" ]] ||
    fail "isolated-release verifier emitted malformed expected evidence"
  case "$name" in
    release-unsigned.apk | release-androidTest.apk | release-control.lockfile | \
      release-dependencies.tsv | release-licenses.tsv | mj-gallery.cdx.json | release-native.tsv) ;;
    *) fail "isolated-release verifier emitted an unexpected handoff artifact: $name" ;;
  esac
  [[ -z ${handoff_expected_hashes[$name]+present} ]] ||
    fail "isolated-release verifier emitted duplicate expected evidence: $name"
  handoff_expected_hashes["$name"]=$digest
done <<< "$handoff_verification"
[[ ${#handoff_expected_hashes[@]} -eq 7 ]] ||
  fail "isolated-release verifier did not emit the exact expected artifact set"
release_expected_hash=${handoff_expected_hashes[release-unsigned.apk]}
control_expected_hash=${handoff_expected_hashes[release-androidTest.apk]}
release_handoff_verified=true
release_apk="$release_handoff/release-unsigned.apk"
release_test_apk="$release_handoff/release-androidTest.apk"
release_lock="$release_handoff/release-control.lockfile"
release_dependency_manifest="$release_handoff/release-dependencies.tsv"
release_hash_manifest="$release_handoff/SHA256SUMS"
for handoff_input in \
  "$release_apk" \
  "$release_test_apk" \
  "$release_lock" \
  "$release_dependency_manifest" \
  "$release_hash_manifest"; do
  [[ -f "$handoff_input" ]] || fail "verified release handoff input disappeared: $handoff_input"
done
if "$apksigner" verify "$release_apk" >/dev/null 2>&1; then
  fail "reproducible release handoff is unexpectedly signed"
fi

release_copy="$release_workspace/reproducible-release-unsigned.apk"
control_copy="$release_workspace/release-control-input.apk"
signed_release="$release_workspace/reproducible-release-ephemeral-signed.apk"
signed_control="$release_workspace/release-control-ephemeral-signed.apk"
keystore="$release_workspace/ephemeral-release-control.p12"
cp -- "$release_apk" "$release_copy" ||
  fail "could not copy the exact proven release APK into the signing workspace"
cp -- "$release_test_apk" "$control_copy" ||
  fail "could not copy the exact proven release control APK into the signing workspace"
release_copy_hash=$(file_sha256 "$release_copy") ||
  fail "could not hash the copied release APK"
control_copy_hash=$(file_sha256 "$control_copy") ||
  fail "could not hash the copied release control APK"
release_source_hash=$(file_sha256 "$release_apk") ||
  fail "could not hash the exact reproducible release APK"
control_source_hash=$(file_sha256 "$release_test_apk") ||
  fail "could not hash the exact reproducible release control APK"
[[ "$release_source_hash" =~ ^[0-9a-f]{64}$ && "$control_source_hash" =~ ^[0-9a-f]{64}$ ]] ||
  fail "could not hash both exact reproducible APK inputs"
[[ "$release_source_hash" == "$release_expected_hash" &&
  "$release_copy_hash" == "$release_expected_hash" ]] ||
  fail "release APK source/copy differs from the immutable isolated-proof hash"
[[ "$control_source_hash" == "$control_expected_hash" &&
  "$control_copy_hash" == "$control_expected_hash" ]] ||
  fail "release control APK source/copy differs from the immutable isolated-proof hash"

ephemeral_password=mj-stage-zero-ephemeral
"$keytool" \
  -genkeypair \
  -noprompt \
  -storetype PKCS12 \
  -keystore "$keystore" \
  -storepass "$ephemeral_password" \
  -keypass "$ephemeral_password" \
  -alias stage-zero-release \
  -keyalg RSA \
  -keysize 3072 \
  -validity 1 \
  -dname "CN=MJ Gallery Stage Zero Release Control" >/dev/null 2>&1 ||
  fail "could not generate the ephemeral release signing key"
"$apksigner" sign \
  --ks "$keystore" \
  --ks-key-alias stage-zero-release \
  --ks-pass "pass:$ephemeral_password" \
  --key-pass "pass:$ephemeral_password" \
  --out "$signed_release" \
  "$release_copy" ||
  fail "could not ephemerally sign the copied reproducible release APK"
"$apksigner" sign \
  --ks "$keystore" \
  --ks-key-alias stage-zero-release \
  --ks-pass "pass:$ephemeral_password" \
  --key-pass "pass:$ephemeral_password" \
  --out "$signed_control" \
  "$control_copy" ||
  fail "could not ephemerally sign the matching release control APK"
"$apksigner" verify --verbose "$signed_release" >/dev/null ||
  fail "ephemerally signed release APK did not verify"
"$apksigner" verify --verbose "$signed_control" >/dev/null ||
  fail "ephemerally signed release control APK did not verify"
release_digest=$(signer_digest "$signed_release") ||
  fail "could not read the sole release signing certificate"
control_digest=$(signer_digest "$signed_control") ||
  fail "could not read the sole control signing certificate"
[[ "$release_digest" == "$control_digest" ]] ||
  fail "release and control APK signing certificates do not match"
release_source_hash_after=$(file_sha256 "$release_apk") ||
  fail "could not re-hash the reproducible release handoff"
control_source_hash_after=$(file_sha256 "$release_test_apk") ||
  fail "could not re-hash the release control APK handoff"
[[ "$release_source_hash_after" == "$release_source_hash" ]] ||
  fail "ephemeral signing mutated the unsigned reproducible release handoff"
[[ "$control_source_hash_after" == "$control_source_hash" ]] ||
  fail "ephemeral signing mutated the release control APK handoff"
[[ "$(file_sha256 "$release_copy")" == "$release_source_hash" ]] ||
  fail "ephemeral signing mutated the copied unsigned release input"
[[ "$(file_sha256 "$control_copy")" == "$control_source_hash" ]] ||
  fail "ephemeral signing mutated the copied release control input"
"$python" "$repo_root/scripts/verify-isolated-release.py" --verify-handoff "$release_handoff" ||
  fail "release handoff changed between signing and installation"

install_apk "$signed_release" "$release_package" "" "" "$release_digest"
install_apk \
  "$signed_control" \
  "$release_test_package" \
  androidx.test.runner.AndroidJUnitRunner \
  "$release_package" \
  "$control_digest"
run_release_instrumentation "$release_control_selector"
printf 'validated exact unsigned release sha256=%s with ephemeral signer=%s, minified production shell/routes/resources/semantics, ZIP privacy/schema, and real Sharesheet URI grant\n' \
  "$release_source_hash" "$release_digest"

adb_device uninstall "$release_test_package" >/dev/null ||
  fail "could not uninstall the release control package after validation"
adb_device uninstall "$release_package" >/dev/null ||
  fail "could not uninstall the production release package after validation"
wait_for_package_absent "$release_test_package" ||
  fail "release control package remained installed after validation"
wait_for_package_absent "$release_package" ||
  fail "production release package remained installed after validation"
chmod 700 -- "$release_handoff" ||
  fail "could not unlock the protected release handoff for cleanup"
"$python" -c 'import pathlib, shutil, sys; path = pathlib.Path(sys.argv[1]); shutil.rmtree(path); assert not path.exists()' "$release_handoff" ||
  fail "could not delete the protected release handoff after validation"
release_handoff_verified=false
release_handoff=
rm -rf -- "$release_workspace" ||
  fail "could not delete ephemeral signed release artifacts"
[[ ! -e "$release_workspace" ]] ||
  fail "ephemeral release signing workspace remained after deletion"
release_workspace=

log_phase "benchmark instrumentation"
adb_shell am force-stop "$app_package" >/dev/null 2>&1 || true
adb_device uninstall "$test_package" >/dev/null 2>&1 || true
adb_device uninstall "$app_package" >/dev/null 2>&1 || true
./gradlew "${common_args[@]}" :app:assembleBenchmark :benchmark:assembleBenchmark
prepare_benchmark_controller_apk
benchmark_signer_digest=$(signer_digest "$benchmark_apk") ||
  fail "could not establish the exact benchmark source certificate"
[[ "$benchmark_signer_digest" != "$debug_signer_digest" ]] ||
  fail "external controller and target unexpectedly share one signing identity"
install_apk "$benchmark_target_apk" "$benchmark_target_package" "" "" "$debug_signer_digest"
install_apk \
  "$benchmark_apk" \
  "$benchmark_test_package" \
  androidx.test.runner.AndroidJUnitRunner \
  "$benchmark_test_package" \
  "$benchmark_signer_digest"
run_all_instrumentation \
  "$benchmark_instrumentation" \
  benchmark_expected_tests \
  -e class "$benchmark_control_selector"

printf 'connected Stage Zero assertions completed for source manifest %s\n' \
  "${REVIEWED_SOURCE_MANIFEST_SHA256,,}"
