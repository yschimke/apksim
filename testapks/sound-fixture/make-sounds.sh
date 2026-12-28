#!/bin/bash
# Makes res/raw: a steady tone in each container and codec, each of its own pitch (scripts/sound-check.py has the list).
# Needs ffmpeg with libvorbis, libopus, libmp3lame and libx264. The files are committed.
set -euo pipefail
cd "$(dirname "$0")/res/raw"
tone() { ffmpeg -loglevel error -y -f lavfi -i "sine=frequency=$1:sample_rate=$2:duration=$3,volume=3" "${@:4}"; }
tone 500 22050 3 -ac 1 -c:a pcm_s16le -bitexact wav.wav
tone 600 44100 3 -ac 2 -c:a libmp3lame -b:a 64k -bitexact mp3.mp3
tone 700 44100 3 -ac 2 -c:a libvorbis -q:a 1 -bitexact vorbis.ogg
tone 800 48000 3 -ac 1 -c:a libopus -b:a 32k -bitexact opus.opus
tone 900 44100 3 -ac 2 -c:a aac -b:a 64k -bitexact aac.m4a
tone 1000 48000 3 -f lavfi -i "color=c=navy:s=64x64:r=10:d=3" -c:v libx264 -preset veryslow -c:a aac -b:a 48k -bitexact movie.mp4
tone 1100 22050 0.5 -ac 1 -c:a pcm_s16le -bitexact short_wav.wav
tone 1200 32000 0.8 -ac 1 -c:a libvorbis -q:a 1 -bitexact effect_ogg.ogg
tone 1300 48000 3 -ac 1 -c:a libopus -b:a 32k -bitexact webm.webm
ls -l
