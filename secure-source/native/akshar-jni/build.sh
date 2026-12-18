#!/usr/bin/env bash
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
NDK=${ANDROID_NDK_HOME:-${ANDROID_NDK:-}}
[ -n "$NDK" ] && [ -d "$NDK/toolchains/llvm/prebuilt" ] || {
  echo "Android NDK r27+ is required" >&2; exit 1; }
BIN=$(ls -d "$NDK"/toolchains/llvm/prebuilt/*/bin | head -n1)
REV=f84005f8992caf37f17b0d64a4b5b31a84ce0d2a
TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT

build_one() {
  local abi="$1"
  local target="$2"
  local compiler="$3"
  local machine="$4"
  local url="https://huggingface.co/Cactus-Compute/needle3/resolve/$REV/$abi/libneedle.a"
  local archive="$TMP/libneedle-$abi.a"
  local dest="$HERE/out/$abi"
  curl -fL --retry 3 --retry-delay 2 "$url" -o "$archive"
  test "$(stat -c%s "$archive")" -gt 500000
  mkdir -p "$dest"
  "$BIN/$compiler" -std=c++17 -Os -fPIC -shared -fvisibility=hidden \
    -I"$HERE/include" "$HERE/akshar_jni.cpp" "$archive" \
    -static-libstdc++ -llog -lm -Wl,--no-undefined -Wl,--gc-sections \
    -Wl,--version-script="$HERE/jni.map" -Wl,-z,max-page-size=16384 \
    -o "$dest/libwmwhistle.so"
  "$BIN/llvm-strip" --strip-unneeded "$dest/libwmwhistle.so"
  "$BIN/llvm-readelf" -h "$dest/libwmwhistle.so" | grep "$machine" >/dev/null
  test "$(stat -c%s "$dest/libwmwhistle.so")" -gt 100000
  echo "Built $abi JNI library: $(stat -c%s "$dest/libwmwhistle.so") bytes"
}

# Ship both 64-bit and 32-bit ARM engines. Android Go devices may expose only
# armeabi-v7a even when their CPU family can execute AArch64 instructions.
build_one android-arm64 arm64-v8a aarch64-linux-android24-clang++ AArch64
build_one android-armv7 armeabi-v7a armv7a-linux-androideabi24-clang++ ARM
