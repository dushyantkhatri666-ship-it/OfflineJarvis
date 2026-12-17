#!/usr/bin/env bash
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
NDK=${ANDROID_NDK_HOME:-${ANDROID_NDK:-}}
[ -n "$NDK" ] && [ -d "$NDK/toolchains/llvm/prebuilt" ] || {
  echo "Android NDK r27+ is required" >&2; exit 1; }
BIN=$(ls -d "$NDK"/toolchains/llvm/prebuilt/*/bin | head -n1)
REV=f84005f8992caf37f17b0d64a4b5b31a84ce0d2a
URL="https://huggingface.co/Cactus-Compute/needle3/resolve/$REV/android-arm64/libneedle.a"
TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT
curl -fL --retry 3 --retry-delay 2 "$URL" -o "$TMP/libneedle.a"
echo "16752fb75adea7af89bbc435a97d1cda7e71bc74d04578d551d0d3bbd5f9e633  $TMP/libneedle.a" | sha256sum -c -
DEST="$HERE/out/arm64-v8a"
mkdir -p "$DEST"
"$BIN/aarch64-linux-android24-clang++" \
  -std=c++17 -Os -fPIC -shared -fvisibility=hidden \
  -I"$HERE/include" "$HERE/akshar_jni.cpp" "$TMP/libneedle.a" \
  -static-libstdc++ -llog -lm -Wl,--no-undefined -Wl,--gc-sections \
  -Wl,--version-script="$HERE/jni.map" -Wl,-z,max-page-size=16384 \
  -o "$DEST/libwmwhistle.so"
"$BIN/llvm-strip" --strip-unneeded "$DEST/libwmwhistle.so"
"$BIN/llvm-readelf" -h "$DEST/libwmwhistle.so" | grep 'AArch64' >/dev/null
test "$(stat -c%s "$DEST/libwmwhistle.so")" -gt 100000
echo "Built Android ARM64 JNI library: $(stat -c%s "$DEST/libwmwhistle.so") bytes"
