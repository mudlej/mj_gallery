#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 Mudlej
# SPDX-License-Identifier: GPL-3.0-or-later
set -euo pipefail
[[ $# -eq 2 ]] || { printf 'usage: %s LIBWEBP_TREE WORK_DIRECTORY\n' "$0" >&2; exit 64; }
HERE="$(cd -P -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
TREE="$(realpath "$1")"
WORK="$(realpath -m "$2")"
CMAKE="${CMAKE:-cmake}"
mkdir -p "$WORK"
"$CMAKE" -S "$TREE" -B "$WORK/host" -DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=OFF -DWEBP_BUILD_ANIM_UTILS=OFF \
  -DWEBP_BUILD_CWEBP=ON -DWEBP_BUILD_DWEBP=OFF -DWEBP_BUILD_GIF2WEBP=OFF -DWEBP_BUILD_IMG2WEBP=ON -DWEBP_BUILD_VWEBP=OFF \
  -DWEBP_BUILD_WEBPINFO=ON -DWEBP_BUILD_LIBWEBPMUX=ON -DWEBP_BUILD_WEBPMUX=ON -DWEBP_BUILD_EXTRAS=OFF > "$WORK/host.log"
"$CMAKE" --build "$WORK/host" --parallel --target img2webp webpmux cwebp webpinfo webpdemux >> "$WORK/host.log"
cc -O2 -I "$TREE/src" "$HERE/anim_reference.c" "$WORK/host/libwebpdemux.a" "$WORK/host/libwebp.a" "$WORK/host/libsharpyuv.a" \
  -lm -lpthread -o "$WORK/host/anim_reference"
python3 -I "$HERE/make_fixtures.py" "$WORK/host" "$WORK/frames" "$HERE"
