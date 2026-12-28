#!/usr/bin/env bash
# Rebuilds app/src/main/jniLibs/arm64-v8a/libvibedroid-exec.so from
# app/src/main/cpp/vibedroid_exec.c. The resulting ~10 KB binary is committed to git
# because GitHub Actions does not install the NDK by default.
set -euo pipefail
ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SRC="$ROOT_DIR/app/src/main/cpp/vibedroid_exec.c"
OUT="$ROOT_DIR/app/src/main/jniLibs/arm64-v8a/libvibedroid-exec.so"
CC="${CC:-aarch64-linux-android-clang}"
if ! command -v "$CC" >/dev/null 2>&1; then
  for candidate in "$ANDROID_NDK_HOME"/toolchains/llvm/prebuilt/*/bin/aarch64-linux-android24-clang; do
    if [ -x "$candidate" ]; then CC="$candidate"; break; fi
  done
fi
command -v "$CC" >/dev/null 2>&1 || { echo "No Android aarch64 clang found (set CC=...)" >&2; exit 1; }
"$CC" -O2 -fPIE -pie -Wall -Wextra -Werror "$SRC" -o "$OUT"
chmod 0755 "$OUT"
echo "Built $OUT"
