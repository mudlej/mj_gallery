#!/bin/sh
set -eu
out=${1:-$(dirname "$0")}
band='between(Y,H*2/5,H*3/5-1)'
bit='255*bitand(floor(N/pow(2,7-floor(X*8/W))),1)'
pattern="format=gbrp,geq=r='if($band,$bit,if(lt(Y,H/2),if(lt(X,W/2),255,0),if(lt(X,W/2),0,255)))'"
pattern="$pattern:g='if($band,$bit,if(lt(Y,H/2),if(lt(X,W/2),0,255),if(lt(X,W/2),0,255)))'"
pattern="$pattern:b='if($band,$bit,if(lt(Y,H/2),0,if(lt(X,W/2),255,0)))',format=yuv420p"
clip() {
  name=$1
  size=$2
  shift 2
  ffmpeg -hide_banner -loglevel error -y -bitexact \
    -f lavfi -i "color=black:s=$size:r=30:d=4" -f lavfi -i "sine=frequency=440:sample_rate=48000:duration=4" \
    -vf "$pattern" -map 0:v -map 1:a -map_metadata -1 -t 4 "$@" "$out/$name"
}
x264='-c:v libx264 -preset veryfast -crf 30 -g 30 -keyint_min 30 -sc_threshold 0'
clip ts-h264-aac.ts 320x180 $x264 -c:a aac -b:a 48k -ac 2 -f mpegts
clip ps-mpeg2-mp2.mpg 320x180 -c:v mpeg2video -q:v 8 -g 30 -c:a mp2 -b:a 64k -ac 2 -f vob
clip avi-h264-mp3.avi 320x180 $x264 -bf 0 -c:a libmp3lame -b:a 48k -ac 2 -f avi
clip avi-mjpeg-pcm.avi 160x96 -c:v mjpeg -q:v 10 -c:a pcm_s16le -ac 1 -ar 8000 -f avi
clip flv-h264-aac.flv 320x180 $x264 -c:a aac -b:a 48k -ac 2 -flvflags add_keyframe_index -f flv
clip flv-h264-aac-noindex.flv 320x180 $x264 -c:a aac -b:a 48k -ac 2 -f flv
clip m4v-h264-aac.m4v 320x180 $x264 -c:a aac -b:a 48k -ac 2 -f ipod
clip mov-h264-aac.mov 320x180 $x264 -c:a aac -b:a 48k -ac 2 -f mov
clip mkv-h264-aac.mkv 320x180 $x264 -c:a aac -b:a 48k -ac 2 -f matroska
clip mkv-h264-ac3.mkv 320x180 $x264 -c:a ac3 -b:a 96k -ac 2 -f matroska
clip webm-vp9-opus.webm 320x180 -c:v libvpx-vp9 -b:v 200k -g 30 -deadline realtime -cpu-used 8 -c:a libopus -b:a 48k -ac 2 -f webm
clip webm-vp8-vorbis.webm 320x180 -c:v libvpx -b:v 200k -g 30 -deadline realtime -cpu-used 8 -c:a libvorbis -q:a 0 -ac 2 -f webm
clip 3gp-h263-aac.3gp 176x144 -c:v h263 -q:v 8 -g 30 -c:a aac -b:a 32k -ac 1 -ar 16000 -f 3gp
clip 3gp-h264-aac.3gp 320x180 $x264 -profile:v baseline -c:a aac -b:a 32k -ac 1 -ar 16000 -f 3gp
clip mp4-hevc-hlg.mp4 320x180 -c:v libx265 -preset ultrafast -crf 32 -pix_fmt yuv420p10le -x265-params log-level=none:keyint=30 \
  -color_primaries bt2020 -color_trc arib-std-b67 -colorspace bt2020nc -tag:v hvc1 -c:a aac -b:a 48k -ac 2 -f mp4
clip webm-vp9-opus-dated.webm 320x180 -c:v libvpx-vp9 -b:v 200k -g 30 -deadline realtime -cpu-used 8 -c:a libopus -b:a 48k -ac 2 \
  -metadata creation_time=2021-03-04T05:06:07Z -f webm
clip mkv-h264-aac-dated.mkv 320x180 $x264 -c:a aac -b:a 48k -ac 2 -metadata creation_time=2021-03-04T05:06:07Z -f matroska
x264b='-c:v libx264 -preset veryfast -crf 30 -g 30 -keyint_min 30 -sc_threshold 0 -bf 3 -b_strategy 0'
x265='-c:v libx265 -preset ultrafast -crf 32 -tag:v hvc1'
aac='-c:a aac -b:a 48k -ac 2'
clip mp4-h264-bframes.mp4 320x180 $x264b $aac -f mp4
clip mp4-h264-bframes-noedit.mp4 320x180 $x264b $aac -use_editlist 0 -f mp4
clip mp4-h264-opengop.mp4 320x180 $x264b -x264-params open-gop=1:b-adapt=0 $aac -f mp4
clip mp4-h264-longgop.mp4 320x180 -c:v libx264 -preset veryfast -crf 30 -g 90 -keyint_min 90 -sc_threshold 0 -bf 3 -b_strategy 0 $aac -f mp4
clip mp4-h264-intra.mp4 320x180 -c:v libx264 -preset veryfast -crf 30 -g 1 $aac -f mp4
clip mp4-hevc-opengop.mp4 320x180 $x265 -x265-params log-level=none:keyint=30:min-keyint=30:scenecut=0:bframes=3:open-gop=1 $aac -f mp4
clip mp4-hevc-closed.mp4 320x180 $x265 -x265-params log-level=none:keyint=30:min-keyint=30:scenecut=0:bframes=3:open-gop=0 $aac -f mp4
clip mp4-hevc-hlg-closed.mp4 320x180 $x265 -pix_fmt yuv420p10le -x265-params log-level=none:keyint=30:min-keyint=30:scenecut=0:open-gop=0 \
  -color_primaries bt2020 -color_trc arib-std-b67 -colorspace bt2020nc $aac -f mp4
ffmpeg -hide_banner -loglevel error -y -bitexact -ss 1.5 -i "$out/mp4-h264-bframes.mp4" -c copy -map_metadata -1 "$out/mp4-h264-hidden.mp4"
ffmpeg -hide_banner -loglevel error -y -bitexact -ss 0.99 -i "$out/mp4-h264-bframes.mp4" -c copy -map_metadata -1 "$out/mp4-h264-hidden-key.mp4"
ffmpeg -hide_banner -loglevel error -y -bitexact -ss 1.5 -i "$out/3gp-h264-aac.3gp" -c copy -map_metadata -1 -f 3gp "$out/3gp-h264-hidden.3gp"
ffmpeg -hide_banner -loglevel error -y -bitexact -ss 1.5 -i "$out/mkv-h264-aac.mkv" -c copy -map_metadata -1 "$out/mkv-h264-cut.mkv"
ffmpeg -hide_banner -loglevel error -y -bitexact -ss 1.5 -i "$out/webm-vp9-opus.webm" -c copy -map_metadata -1 "$out/webm-vp9-cut.webm"
ffmpeg -hide_banner -loglevel error -y -bitexact -i "$out/mov-h264-aac.mov" -itsoffset 0.5 -i "$out/mov-h264-aac.mov" -map 1:v -map 0:a -c copy \
  -map_metadata -1 "$out/mov-h264-late.mov"
ramp="format=gbrp,geq=r='if(gt(Y,H*3/4),255*X/W,255*mod(X+4*N,W)/W)':g='if(gt(Y,H*3/4),255*X/W,255*Y/H)'"
ramp="$ramp:b='if(gt(Y,H*3/4),255*X/W,255*(1-X/W)*(1-Y/H)+64*Y/H)',format=yuv420p"
for name in mp4-h264-ramp.mp4 mp4-h264-hlg8-ramp.mp4; do
  tags='-colorspace bt709 -color_primaries bt709 -color_trc bt709'
  [ "$name" = mp4-h264-hlg8-ramp.mp4 ] && tags='-colorspace bt2020nc -color_primaries bt2020 -color_trc arib-std-b67'
  ffmpeg -hide_banner -loglevel error -y -bitexact -f lavfi -i "color=black:s=640x360:r=30:d=2" \
    -f lavfi -i "sine=frequency=440:sample_rate=48000:duration=2" -vf "$ramp" -map 0:v -map 1:a -map_metadata -1 -t 2 \
    -c:v libx264 -preset veryfast -crf 8 -g 30 -keyint_min 30 -sc_threshold 0 -color_range tv $tags -c:a aac -b:a 48k -ac 2 -f mp4 \
    "$out/$name"
done
