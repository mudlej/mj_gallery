#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 Mudlej
# SPDX-License-Identifier: GPL-3.0-or-later
set -euo pipefail

[[ $# -eq 3 ]] || { printf 'usage: %s VERIFIED_ARCHIVE EXTRACTED_TREE OUTPUT_DIRECTORY\n' "$0" >&2; exit 64; }
ROOT_DIR="$(cd -P -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
ARCHIVE="$(realpath "$1")"
SOURCE_TREE="$(realpath "$2")"
OUTPUT_DIR="$3"
SDK_ROOT="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
[[ -n "$SDK_ROOT" ]] || { printf 'ANDROID_SDK_ROOT or ANDROID_HOME is required\n' >&2; exit 1; }
NDK="$SDK_ROOT/ndk/28.2.13676358"
CMAKE="$SDK_ROOT/cmake/3.22.1/bin/cmake"
TOOLCHAIN="$NDK/build/cmake/android.toolchain.cmake"
[[ -x "$CMAKE" && -f "$TOOLCHAIN" ]] || { printf 'Pinned NDK 28.2.13676358/CMake 3.22.1 is missing\n' >&2; exit 1; }
"$ROOT_DIR/scripts/verify-libwebp-source.sh" "$ARCHIVE" "$SOURCE_TREE"

export LC_ALL=C
export LANG=C
export TZ=UTC
export SOURCE_DATE_EPOCH="${SOURCE_DATE_EPOCH:?SOURCE_DATE_EPOCH must be the signed source commit time}"
umask 022

ABIS=(arm64-v8a armeabi-v7a x86 x86_64)
for ABI in "${ABIS[@]}"; do
  BUILD_DIR="$OUTPUT_DIR/build/$ABI"
  INSTALL_DIR="$OUTPUT_DIR/install/$ABI"
  "$CMAKE" -S "$SOURCE_TREE" -B "$BUILD_DIR" -G Ninja \
    -DCMAKE_BUILD_TYPE=Release \
    -DCMAKE_TOOLCHAIN_FILE="$TOOLCHAIN" \
    -DANDROID_ABI="$ABI" \
    -DANDROID_PLATFORM=android-30 \
    -DANDROID_STL=c++_static \
    -DCMAKE_C_STANDARD=11 \
    -DCMAKE_CXX_STANDARD=17 \
    -DCMAKE_INSTALL_PREFIX="$INSTALL_DIR" \
    -DCMAKE_C_FLAGS_RELEASE="-O2 -DNDEBUG -ffile-prefix-map=$SOURCE_TREE=/usr/src/libwebp -fdebug-prefix-map=$SOURCE_TREE=/usr/src/libwebp" \
    -DCMAKE_CXX_FLAGS_RELEASE="-O2 -DNDEBUG -ffile-prefix-map=$SOURCE_TREE=/usr/src/libwebp -fdebug-prefix-map=$SOURCE_TREE=/usr/src/libwebp" \
    -DBUILD_SHARED_LIBS=OFF \
    -DWEBP_BUILD_ANIM_UTILS=OFF \
    -DWEBP_BUILD_CWEBP=OFF \
    -DWEBP_BUILD_DWEBP=OFF \
    -DWEBP_BUILD_EXTRAS=OFF \
    -DWEBP_BUILD_GIF2WEBP=OFF \
    -DWEBP_BUILD_IMG2WEBP=OFF \
    -DWEBP_BUILD_LIBWEBPMUX=ON \
    -DWEBP_BUILD_VWEBP=OFF \
    -DWEBP_BUILD_WEBPINFO=OFF \
    -DWEBP_BUILD_WEBPMUX=OFF
  "$CMAKE" --build "$BUILD_DIR" --parallel "${MJ_NATIVE_JOBS:-1}" --target webp webpdemux webpmux
  "$CMAKE" --install "$BUILD_DIR"
done

printf 'Built unmodified libwebp 1.6.0 static source outputs for: %s\n' "${ABIS[*]}"
printf 'Stage 0 does not link or package these outputs into MJ Gallery.\n'
