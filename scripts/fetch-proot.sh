#!/usr/bin/env bash
# Fetch pinned PRoot (Termux build, GPL-2.0-or-later) for arm64-v8a.
# Pins verified 2026-12-13 in termux-main stable binary-aarch64 Packages.
# Places: app/src/main/jniLibs/arm64-v8a/libproot.so (+ loader + libs).
# Corresponding source: https://github.com/termux/proot (GPL-2.0-or-later),
# talloc LGPL-3.0-or-later, libandroid-shmem BSD-2-Clause/MIT-style.
# Ship licence texts + source offer with any distributed APK.
set -euo pipefail
BASE="https://plug-mirror.rcac.purdue.edu/termux/apt/termux-main"
OUT="${1:-app/src/main/jniLibs/arm64-v8a}"
WORK="$(mktemp -d)"; trap 'rm -rf "$WORK"' EXIT
mkdir -p "$OUT"

fetch() { # path sha256
  local file="$WORK/$(basename "$1")"
  curl -fsSL "$BASE/$1" -o "$file"
  echo "$2  $file" | sha256sum -c - >/dev/null
  (cd "$WORK" && ar x "$file" && tar -xf data.tar.* )
}
fetch pool/main/p/proot/proot_5.1.107.105_aarch64.deb \
  da329490a50b9708d3be17357013cb3cd1c20b84c1849b51d437cb19ea2b1439
fetch pool/main/libt/libtalloc/libtalloc_2.5.0_aarch64.deb \
  556591f43bb773ad8777e1a29522640866a55f95dab71914418b94a8c58ad5a7
fetch pool/main/liba/libandroid-shmem/libandroid-shmem_0.7_aarch64.deb \
  0da3a24d558b93c92bcf8d611e0826a99ff96e396b148e6cdf33b47c47c57ff6

PREFIX="$WORK/data/data/com.termux/files/usr"
cp "$PREFIX/bin/proot" "$OUT/libproot.so"
# Loader name must match LinuxRuntime.findLoaderBinary()
cp "$PREFIX/libexec/proot/loader" "$OUT/libproot-loader.so" 2>/dev/null \
  || cp "$(find "$PREFIX" -name loader -path '*proot*' | head -1)" "$OUT/libproot-loader.so"
cp "$PREFIX/lib/libtalloc.so.2" "$OUT/libtalloc.so"
cp "$PREFIX/lib/libandroid-shmem.so" "$OUT/libandroid-shmem.so"
chmod +x "$OUT"/*.so
ls -l "$OUT"
echo "NOTE: libproot.so DT_NEEDED libtalloc.so.2 — verify on device;"
echo "if unresolved, patchelf --replace-needed libtalloc.so.2 libtalloc.so"
