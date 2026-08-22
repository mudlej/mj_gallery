#!/usr/bin/env bash
set -euo pipefail

root="$(cd -P -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
exec "$root/application/first_time_setup.sh" "$@"
