#!/usr/bin/env bash
# Generates a 90-second test video whose picture shows a running timer (ffmpeg testsrc)
# and a beep at 0s / 45s / 85s. Pair it with samples/sample.srt to check that clicking a
# sentence lands on the right second without needing a real recording or an ASR key.
set -euo pipefail
cd "$(dirname "$0")"
ffmpeg -y -v error \
  -f lavfi -i "testsrc=size=640x360:rate=25:duration=90" \
  -f lavfi -i "sine=frequency=880:duration=90" \
  -af "volume='if(lt(mod(t,45),0.3)+between(t,85,85.3),1,0)':eval=frame" \
  -c:v libx264 -pix_fmt yuv420p -preset veryfast -crf 30 -c:a aac -b:a 64k -shortest \
  sample.mp4
echo "wrote $(pwd)/sample.mp4"
