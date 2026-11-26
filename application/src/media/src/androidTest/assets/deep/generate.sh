#!/bin/sh
set -eu
out=${1:-$(dirname "$0")}
raw=$(mktemp)
trap 'rm -f "$raw"' EXIT
python3 -c '
import struct, sys
w, h = 1024, 16
y = b"".join(struct.pack("<H", x) for x in range(w)) * h
c = struct.pack("<H", 512) * (w // 2 * h // 2)
sys.stdout.buffer.write(y + c + c)
' > "$raw"
colour='-color_range pc -colorspace bt709 -color_primaries bt709 -color_trc iec61966-2-1'
ffmpeg -hide_banner -loglevel error -y -f rawvideo -pix_fmt yuv420p10le -s 1024x16 -color_range pc -i "$raw" -frames:v 1 \
  -c:v libaom-av1 -aom-params lossless=1 -still-picture 1 $colour "$out/ramp10.avif"
ffmpeg -hide_banner -loglevel error -y -f rawvideo -pix_fmt yuv420p10le -s 1024x16 -color_range pc -i "$raw" -frames:v 1 \
  -c:v libx265 -x265-params lossless=1:log-level=error -profile:v main10 $colour -tag:v hvc1 "$out/ramp10-hevc.mp4"
