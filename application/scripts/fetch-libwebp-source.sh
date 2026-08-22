#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 Mudlej
# SPDX-License-Identifier: GPL-3.0-or-later
set -euo pipefail
[[ $# -eq 1 ]] || { printf 'usage: %s DESTINATION_ARCHIVE\n' "$0" >&2; exit 64; }
ROOT_DIR="$(cd -P -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
exec python3 "$ROOT_DIR/scripts/libwebp-source.py" fetch "$1"
