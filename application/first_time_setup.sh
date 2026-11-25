#!/usr/bin/env bash
set -euo pipefail

JUST_VERSION="1.58.0"
ROOT_DIR="$(cd -P -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
BIN_DIR="${MJ_GALLERY_BIN_DIR:-${HOME:-}/.local/bin}"
SKIP_SHELL_PERSISTENCE="${MJ_GALLERY_SKIP_SHELL_PERSISTENCE:-0}"
PERSIST_BIN="false"

fail() {
  printf 'Setup failed: %s\n' "$*" >&2
  exit 1
}

info() {
  printf '%s\n' "$*"
}

has_command() {
  command -v "$1" >/dev/null 2>&1
}

require_command() {
  has_command "$1" || fail "Required command '$1' is missing."
}

path_contains() {
  case ":$PATH:" in
    *":$1:"*) return 0 ;;
    *) return 1 ;;
  esac
}

ensure_writable_directory() {
  local directory="$1"
  local probe
  mkdir -p "$directory" || fail "Cannot create $directory."
  probe="$directory/.mj-gallery-write-test-$$"
  (umask 077 && : >"$probe") || fail "$directory is not writable."
  rm -f "$probe"
}

detect_host() {
  local kernel
  kernel="$(uname -s)"
  MACHINE="$(uname -m)"
  case "$kernel" in
    Darwin) HOST_OS="macos" ;;
    Linux) HOST_OS="linux" ;;
    MINGW*|MSYS*|CYGWIN*) HOST_OS="windows" ;;
    *) fail "Unsupported operating system kernel: $kernel" ;;
  esac
}

select_just_asset() {
  local target
  ARCHIVE_EXTENSION="tar.gz"
  case "$HOST_OS:$MACHINE" in
    linux:x86_64|linux:amd64)
      target="x86_64-unknown-linux-musl"
      JUST_SHA256="4a5cc2f53e6f0f8c59092a6cc38291eb729d46a7dd95d3ae582008881b84931d"
      ;;
    linux:aarch64|linux:arm64)
      target="aarch64-unknown-linux-musl"
      JUST_SHA256="748237128c4c40cbdabc65e841d05ceba13cc23a91eaba395495894c1d9764df"
      ;;
    macos:x86_64|macos:amd64)
      target="x86_64-apple-darwin"
      JUST_SHA256="9a09cfef66aaa79da58203970103a0684307716caaabd3e9844cacc4dc0f4023"
      ;;
    macos:arm64|macos:aarch64)
      target="aarch64-apple-darwin"
      JUST_SHA256="50ae3e996c974a0bf32ea7d10f495070df33f1b43e0616b2769e3d4821ed8f48"
      ;;
    windows:x86_64|windows:amd64)
      target="x86_64-pc-windows-msvc"
      ARCHIVE_EXTENSION="zip"
      JUST_SHA256="759f16fb7aa17c5c8b9594b6d4a8c1a6630dfd042cf2b3ff84841454d3d188dc"
      ;;
    windows:arm64|windows:aarch64)
      target="aarch64-pc-windows-msvc"
      ARCHIVE_EXTENSION="zip"
      JUST_SHA256="3a39ed629eb67678976c811a4da46f7985a2c22f4dbabe017b8b2eb5ceb5d01c"
      ;;
    *) fail "Unsupported platform and architecture: $HOST_OS $MACHINE" ;;
  esac
  JUST_ARCHIVE="just-$JUST_VERSION-$target.$ARCHIVE_EXTENSION"
  JUST_URL="https://github.com/casey/just/releases/download/$JUST_VERSION/$JUST_ARCHIVE"
}

select_downloader() {
  if has_command curl; then
    DOWNLOADER="curl"
  elif has_command wget; then
    DOWNLOADER="wget"
  else
    fail "Either curl or wget is required to download Just."
  fi
}

download_to() {
  local url="$1"
  local destination="$2"
  if [[ "$DOWNLOADER" == "curl" ]]; then
    curl -fsSL --retry 3 --connect-timeout 10 --max-time 600 -o "$destination" "$url"
  else
    wget --timeout=30 --tries=3 -q -O "$destination" "$url"
  fi
}

sha256_file() {
  local output
  if has_command sha256sum; then
    output="$(sha256sum "$1")"
  elif has_command shasum; then
    output="$(shasum -a 256 "$1")"
  elif has_command openssl; then
    output="$(openssl dgst -sha256 "$1")"
    printf '%s\n' "${output##* }"
    return
  else
    fail "A SHA-256 tool is required: sha256sum, shasum, or openssl."
  fi
  printf '%s\n' "${output%% *}"
}

install_just() {
  local archive="$TEMP_DIR/$JUST_ARCHIVE"
  local extracted="$TEMP_DIR/just"
  local source_binary="$extracted/just"
  local destination="$BIN_DIR/just"
  local actual

  if has_command just && [[ "$(just --version 2>/dev/null || true)" == "just $JUST_VERSION" ]]; then
    info "Just $JUST_VERSION is already available."
    return
  fi

  info "Installing Just $JUST_VERSION."
  download_to "$JUST_URL" "$archive"
  actual="$(sha256_file "$archive")"
  [[ "$actual" == "$JUST_SHA256" ]] || fail "Checksum verification failed for $JUST_ARCHIVE."
  mkdir -p "$extracted"
  if [[ "$ARCHIVE_EXTENSION" == "zip" ]]; then
    require_command unzip
    unzip -q "$archive" -d "$extracted"
    source_binary="$source_binary.exe"
    destination="$destination.exe"
  else
    require_command tar
    tar -xzf "$archive" -C "$extracted"
  fi
  [[ -f "$source_binary" ]] || fail "The Just archive did not contain the expected binary."
  cp "$source_binary" "$destination.tmp"
  chmod +x "$destination.tmp"
  mv "$destination.tmp" "$destination"
  hash -r
  PERSIST_BIN="true"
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
        SDK_DIR="$candidate"
        return
      fi
    done
    fail "Install Android command-line tools, then set ANDROID_SDK_ROOT or ANDROID_HOME."
  fi
  [[ -d "$candidate" ]] || fail "Android SDK directory does not exist: $candidate"
  SDK_DIR="$candidate"
}

find_sdkmanager() {
  local candidate
  for candidate in \
    "$SDK_DIR/cmdline-tools/latest/bin/sdkmanager" \
    "$SDK_DIR/cmdline-tools/bin/sdkmanager" \
    "$SDK_DIR/tools/bin/sdkmanager"; do
    if [[ -x "$candidate" ]]; then
      SDKMANAGER="$candidate"
      return
    fi
  done
  for candidate in "$SDK_DIR"/cmdline-tools/*/bin/sdkmanager; do
    if [[ -x "$candidate" ]]; then
      SDKMANAGER="$candidate"
      return
    fi
  done
  SDKMANAGER=""
}

ensure_android_packages() {
  local packages=(
    "platform-tools"
    "platforms;android-37.0"
    "build-tools;36.0.0"
    "ndk;28.2.13676358"
    "cmake;3.22.1"
  )
  local paths=(
    "$SDK_DIR/platform-tools/adb"
    "$SDK_DIR/platforms/android-37.0"
    "$SDK_DIR/build-tools/36.0.0"
    "$SDK_DIR/ndk/28.2.13676358"
    "$SDK_DIR/cmake/3.22.1"
  )
  local missing=()
  local index

  for index in "${!packages[@]}"; do
    if [[ ! -e "${paths[$index]}" ]]; then
      missing+=("${packages[$index]}")
    fi
  done
  if ((${#missing[@]} == 0)); then
    info "Pinned Android SDK components are already installed."
    return
  fi

  find_sdkmanager
  [[ -n "$SDKMANAGER" ]] || fail "Missing SDK packages and no sdkmanager was found under $SDK_DIR/cmdline-tools."
  info "Installing missing Android SDK components: ${missing[*]}"
  "$SDKMANAGER" --sdk_root="$SDK_DIR" "${missing[@]}" || fail "sdkmanager failed. Check network access and Android license acceptance."

  for index in "${!packages[@]}"; do
    [[ -e "${paths[$index]}" ]] || fail "sdkmanager did not install ${packages[$index]}."
  done
}

require_java_17() {
  local output
  require_command java
  output="$(java -version 2>&1)" || fail "Java could not start."
  case "$output" in
    *'version "17.'*) info "Java 17 is available." ;;
    *) fail "Java 17 is required. Found: ${output%%$'\n'*}" ;;
  esac
}

persist_line() {
  local profile="$1"
  local entry="$2"
  local line
  if [[ -f "$profile" ]]; then
    while IFS= read -r line || [[ -n "$line" ]]; do
      [[ "$line" == "$entry" ]] && return
    done <"$profile"
  fi
  printf '\n%s\n' "$entry" >>"$profile" || fail "Cannot update $profile."
}

persist_environment() {
  local profile
  [[ "$SKIP_SHELL_PERSISTENCE" == "1" ]] && return
  case "${SHELL:-}" in
    */zsh) profile="$HOME/.zshrc" ;;
    *) profile="$HOME/.bashrc" ;;
  esac
  if [[ "$PERSIST_BIN" == "true" ]] && ! path_contains "$BIN_DIR"; then
    persist_line "$profile" "export PATH=\"$BIN_DIR:\$PATH\""
  fi
  persist_line "$profile" "export ANDROID_SDK_ROOT=\"$SDK_DIR\""
  persist_line "$profile" "export ANDROID_HOME=\"$SDK_DIR\""
  info "Persisted the MJ Gallery tool environment in $profile."
}

main() {
  [[ -n "${HOME:-}" ]] || fail "HOME is not set."
  require_command uname
  require_command mkdir
  require_command mktemp
  require_command cp
  require_command chmod
  require_command mv
  require_command rm
  require_command git
  require_command python3

  detect_host
  select_just_asset
  select_downloader
  ensure_writable_directory "$BIN_DIR"
  export PATH="$BIN_DIR:$PATH"

  TEMP_DIR="$(mktemp -d "${TMPDIR:-/tmp}/mj-gallery-setup.XXXXXX")" || fail "Cannot create a temporary directory."
  trap 'rm -rf "$TEMP_DIR"' EXIT

  install_just
  [[ "$(just --version)" == "just $JUST_VERSION" ]] || fail "Just version verification failed."
  require_java_17
  find_android_sdk
  export ANDROID_SDK_ROOT="$SDK_DIR"
  export ANDROID_HOME="$SDK_DIR"
  ensure_android_packages
  persist_environment

  info "Running project setup."
  (cd "$ROOT_DIR" && just setup)
  info "MJ Gallery is ready. Use just commands from the repository root."
}

main "$@"
