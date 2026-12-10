#!/bin/sh
# Builds and runs the USB driver simulation on the host.
set -e
cd "$(dirname "$0")"
JNI=$(dirname "$(readlink -f "$(which javac)")")/../include
out=${TMPDIR:-/tmp}/encore_usb_sim
cc -O1 -g -fsanitize=address,undefined -Wall -Wno-unused-label -Istub -I"$JNI" -I"$JNI/linux" usb_sim.c -o "$out" -lpthread
"$out"
