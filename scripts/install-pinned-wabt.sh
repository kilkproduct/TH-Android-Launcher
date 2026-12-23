#!/bin/bash
# Install the exact wabt the TH20 wasm pipeline was written against.
#
# th20-upstream's pinned scripts/build_wasm.sh patches wabt's generated
# runtime with exact-match assertions (e.g. "memory->data = calloc(byte_length,
# 1);" must occur exactly once). wabt 1.0.35 rewrote wasm-rt-impl.c, so
# Ubuntu's floating `wabt` package broke those assertions the moment the
# runner picked up the update (seen on CI: "Debug native build
# (compiler-error triage)" #1, fetch step). The tools are therefore built
# from the pinned wabt commit instead of apt:
#
#   - `wabt` must NOT be apt-installed alongside this script: build_wasm.sh
#     locates the runtime via `dpkg -L wabt`, and a package install would
#     shadow the pinned files with the distro's version.
#   - The runtime files land where build_wasm.sh looks when dpkg finds no
#     package: /usr/include/wasm-rt*.h and /usr/share/wabt/wasm2c/*.
#
# Override WABT_DEST_BIN / WABT_DEST_INC / WABT_DEST_RT (and WABT_NO_SUDO=1)
# to stage into a scratch prefix instead of the system paths.
set -euo pipefail

# Lightweight tag 1.0.34 — the last release whose wasm-rt-impl.c matches the
# pinned assertions (1.0.35+ no longer contains them).
WABT_COMMIT="${WABT_COMMIT:-46e554971eb593f9a071b8d9acd8229027b1c374}"
DEST_BIN="${WABT_DEST_BIN:-/usr/local/bin}"
DEST_INC="${WABT_DEST_INC:-/usr/include}"
DEST_RT="${WABT_DEST_RT:-/usr/share/wabt/wasm2c}"

as_root() {
    if [ "$(id -u)" = "0" ] || [ -n "${WABT_NO_SUDO:-}" ]; then
        "$@"
    else
        sudo "$@"
    fi
}

tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

# Same pinned-SHA fetch pattern as scripts/fetch-eagler-upstream.sh.
git init -q "$tmp/src"
git -C "$tmp/src" remote add origin https://github.com/WebAssembly/wabt.git
git -C "$tmp/src" fetch -q --depth 1 origin "$WABT_COMMIT"
git -C "$tmp/src" checkout -q FETCH_HEAD
test "$(git -C "$tmp/src" rev-parse HEAD)" = "$WABT_COMMIT"
# src/sha256.cc (part of every tool) includes picosha2.h; the other
# submodules are tests-only or gated off by the options below.
git -C "$tmp/src" submodule update -q --init --depth 1 third_party/picosha2

cmake -S "$tmp/src" -B "$tmp/build" -G Ninja \
    -DCMAKE_BUILD_TYPE=Release \
    -DBUILD_TESTS=OFF
ninja -C "$tmp/build" wasm2c
test -x "$tmp/build/wasm2c"

as_root install -d "$DEST_BIN" "$DEST_INC" "$DEST_RT"
as_root install -m 755 "$tmp/build/wasm2c" "$DEST_BIN/wasm2c"
as_root install -m 644 \
    "$tmp/src/wasm2c/wasm-rt.h" \
    "$tmp/src/wasm2c/wasm-rt-exceptions.h" \
    "$DEST_INC/"
as_root install -m 644 \
    "$tmp/src/wasm2c/wasm-rt-impl.c" \
    "$tmp/src/wasm2c/wasm-rt-impl.h" \
    "$tmp/src/wasm2c/wasm-rt-exceptions-impl.c" \
    "$DEST_RT/"

echo "pinned wabt ${WABT_COMMIT} installed:"
"$DEST_BIN/wasm2c" --version | head -n 1
