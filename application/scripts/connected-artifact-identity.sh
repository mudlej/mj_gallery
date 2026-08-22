#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 Mudlej
# SPDX-License-Identifier: GPL-3.0-or-later

connected_resolve_sdk_tool() {
  local sdk_root=$1
  local relative=$2
  [[ $sdk_root == /* && -d $sdk_root ]] || return 2
  [[ $relative != /* && $relative != *..* && $relative != *//* ]] || return 2
  local resolved="$sdk_root/$relative"
  [[ $resolved == /* && -f $resolved && -x $resolved ]] || return 2
  printf '%s\n' "$resolved"
}


connected_valid_package_id() {
  [[ $1 =~ ^[A-Za-z][A-Za-z0-9_]*([.][A-Za-z][A-Za-z0-9_]*)+$ ]]
}

connected_parse_manifest_tree() {
  local tree=$1
  local package_output_name=$2
  local runner_output_name=$3
  local target_output_name=$4
  local -n package_output=$package_output_name
  local -n runner_output=$runner_output_name
  local -n target_output=$target_output_name
  package_output=
  runner_output=
  target_output=

  local package_count=0
  local instrumentation_count=0
  local in_instrumentation=false
  local line
  local package_pattern='^[[:space:]]*A:[[:space:]]package="([^"]+)"'
  local runner_pattern='^[[:space:]]*A:[[:space:]].*:name\([^)]*\)="([^"]+)"'
  local target_pattern='^[[:space:]]*A:[[:space:]].*:targetPackage\([^)]*\)="([^"]+)"'
  while IFS= read -r line; do
    line=${line%$'\r'}
    if [[ $line =~ $package_pattern ]]; then
      package_output=${BASH_REMATCH[1]}
      ((package_count += 1))
      continue
    fi
    if [[ $line =~ ^([[:space:]]*)E:[[:space:]]instrumentation([[:space:]]|$) ]]; then
      ((instrumentation_count += 1))
      in_instrumentation=true
      continue
    fi
    if [[ $line =~ ^[[:space:]]*E:[[:space:]] && $line != *"E: instrumentation"* ]]; then
      in_instrumentation=false
      continue
    fi
    if [[ $in_instrumentation == true && $line =~ $runner_pattern ]]; then
      [[ -z $runner_output ]] || return 2
      runner_output=${BASH_REMATCH[1]}
      continue
    fi
    if [[ $in_instrumentation == true && $line =~ $target_pattern ]]; then
      [[ -z $target_output ]] || return 2
      target_output=${BASH_REMATCH[1]}
    fi
  done <<< "$tree"

  (( package_count == 1 && instrumentation_count <= 1 )) || return 2
  connected_valid_package_id "$package_output" || return 2
  if (( instrumentation_count == 0 )); then
    [[ -z $runner_output && -z $target_output ]] || return 2
  else
    [[ -n $runner_output && -n $target_output ]] || return 2
    connected_valid_package_id "$target_output" || return 2
    [[ $runner_output =~ ^[A-Za-z][A-Za-z0-9_$]*([.][A-Za-z][A-Za-z0-9_$]*)+$ ]] || return 2
  fi
}

connected_require_manifest_contract() {
  local tree=$1
  local expected_package=$2
  local expected_runner=$3
  local expected_target=$4
  local package=
  local runner=
  local target=
  connected_parse_manifest_tree "$tree" package runner target || return 2
  [[ $package == "$expected_package" ]] || return 1
  [[ $runner == "$expected_runner" ]] || return 1
  [[ $target == "$expected_target" ]] || return 1
}

connected_parse_signer_digest() {
  local verification=$1
  local output_name=$2
  local -n output=$output_name
  output=
  local matches=0
  local line
  while IFS= read -r line; do
    line=${line%$'\r'}
    if [[ $line == "Signer #"*" certificate SHA-256 digest: "* ]]; then
      output=${line##*: }
      ((matches += 1))
    fi
  done <<< "$verification"
  (( matches == 1 )) || return 2
  [[ $output =~ ^[0-9a-fA-F]{64}$ ]] || return 2
  output=${output,,}
}
connected_require_signer_contract() {
  local verification=$1
  local expected=${2,,}
  [[ $expected =~ ^[0-9a-f]{64}$ ]] || return 2
  local actual=
  connected_parse_signer_digest "$verification" actual || return 2
  [[ $actual == "$expected" ]] || return 1
}


connected_parse_pm_path() {
  local raw=$1
  local output_name=$2
  local -n output=$output_name
  output=
  local count=0
  local line
  while IFS= read -r line; do
    line=${line%$'\r'}
    [[ -n $line ]] || continue
    [[ $line =~ ^package:(/[A-Za-z0-9._~+=/@:-]+)$ ]] || return 2
    output=${BASH_REMATCH[1]}
    ((count += 1))
  done <<< "$raw"
  (( count == 1 )) || return 2
}

connected_parse_package_list() {
  local raw=$1
  local output_name=$2
  local -n output=$output_name
  output=()
  local line
  local package
  local existing
  while IFS= read -r line; do
    line=${line%$'\r'}
    [[ -n $line ]] || continue
    [[ $line =~ ^package:([A-Za-z][A-Za-z0-9_]*([.][A-Za-z][A-Za-z0-9_]*)+)$ ]] || return 2
    package=${BASH_REMATCH[1]}
    for existing in "${output[@]}"; do
      [[ $existing != "$package" ]] || return 2
    done
    output+=("$package")
  done <<< "$raw"
}
connected_install_delta() {
  local before_raw=$1
  local after_raw=$2
  local intended=$3
  local output_name=$4
  local -n output_ref=$output_name
  output_ref=()
  connected_valid_package_id "$intended" || return 2
  local -a before_packages=()
  local -a after_packages=()
  connected_parse_package_list "$before_raw" before_packages || return 2
  connected_parse_package_list "$after_raw" after_packages || return 2

  local actual
  local prior
  local existed
  local unexpected=false
  for actual in "${after_packages[@]}"; do
    existed=false
    for prior in "${before_packages[@]}"; do
      if [[ "$prior" == "$actual" ]]; then
        existed=true
        break
      fi
    done
    if [[ "$existed" == false ]]; then
      output_ref+=("$actual")
      [[ "$actual" == "$intended" ]] || unexpected=true
    fi
  done
  [[ "$unexpected" == false ]]
}
