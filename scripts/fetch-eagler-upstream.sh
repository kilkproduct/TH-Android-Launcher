#!/usr/bin/env bash
# Fetch pinned native C++ sources for:
#   - Ritosa2333/eagler-touhou (MIT): TH13, TH14, TH16, TH19
#   - saekaze/th15-switch (CC0-1.0 / MIT): TH15
#   - saekaze/th17-switch (CC0-1.0 / MIT): TH17 (+ patched ports/th17 upstream)
#   - saekaze/th20-switch (CC0-1.0 / MIT): TH20 (+ upstream sources when requested)
#   - saekaze/th075-switch (CC0-1.0): TH07.5 (Issue #22 - the engine the
#     launcher finally bundles for the native TH07.5 port)
#   - N0zoM1z0/th095 (MIT): TH09.5 game reconstruction + its pinned
#     N0zoM1z0/th08 (MIT) compatibility backend export (SDL2/D3D8-over-GL)
#
# Uses shallow/sparse checkouts pinned to exact commit SHAs so CI and local
# builds are reproducible and never pull web launcher assets or game data.
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
CPP_DIR="${REPO_ROOT}/android/app/src/main/cpp"
TARGET_DIR="${1:-${CPP_DIR}/eagler-upstream}"

PINNED_EAGLER_SHA="5f6f3381d3a003490c80ef0d7e0f62db8d57cc7a"
EAGLER_URL="https://github.com/Ritosa2333/eagler-touhou.git"

PINNED_TH15_SHA="8865550470233157283e255abe674bb25ef4c380"
TH15_URL="https://github.com/saekaze/th15-switch.git"

PINNED_TH17_SHA="2b4ade94307ad5787915b1f2cfa50c707f811107"
TH17_URL="https://github.com/saekaze/th17-switch.git"

PINNED_TH20_SHA="6b4c9f545a890215e931d5cf750df80952be5c5c"
TH20_URL="https://github.com/saekaze/th20-switch.git"

PINNED_TH075_SHA="73741ed0ef13c5fb52af8ada1fb0b7295c52233a"
TH075_URL="https://github.com/saekaze/th075-switch.git"

# TH09.5 (St. Border of the Stars): reconstruction sources plus the pinned
# TH08 compatibility backend the Linux preview builds against (the backend
# export documented in platform/linux-i386/README.md pins the same commit).
PINNED_TH095_SHA="0dac44c22294bc30015d9f330937afe1d2d9806b"
TH095_URL="https://github.com/N0zoM1z0/th095.git"
PINNED_TH08_SHA="55e4aad7cb7d5707f40df86df97530ab5b3830a0"
TH08_URL="https://github.com/N0zoM1z0/th08.git"

SPARSE_PATHS=(
  'common/include/**'
  'ports/th13/web/cpp/**'
  'ports/th13/portable/**'
  'ports/th13/LICENSE*'
  'ports/th14/runtimes/th12/th12_web/cpp/**'
  'ports/th14/runtimes/th12/portable/**'
  'ports/th14/LICENSE*'
  'ports/th16/web/cpp/**'
  'ports/th16/portable/**'
  'ports/th16/LICENSE*'
  'ports/th19/web/cpp/**'
  'ports/th19/portable/**'
  'ports/th19/LICENSE*'
)

fetch_eagler() {
  if [[ -d "${TARGET_DIR}/.git" ]]; then
    local cur
    cur="$(git -C "${TARGET_DIR}" rev-parse HEAD 2>/dev/null || true)"
    if [[ "${cur}" == "${PINNED_EAGLER_SHA}" ]] && \
       [[ -f "${TARGET_DIR}/ports/th13/web/cpp/sdl/Application.cpp" ]] && \
       [[ -f "${TARGET_DIR}/ports/th14/runtimes/th12/th12_web/cpp/sdl/Application.cpp" ]] && \
       [[ -f "${TARGET_DIR}/ports/th16/web/cpp/sdl/Application.cpp" ]] && \
       [[ -f "${TARGET_DIR}/ports/th19/web/cpp/sdl/Application.cpp" ]]; then
      echo "eagler-upstream already pinned at ${PINNED_EAGLER_SHA}"
      return 0
    fi
  fi
  rm -rf "${TARGET_DIR}"
  mkdir -p "${TARGET_DIR}"
  git -C "${TARGET_DIR}" init -q
  git -C "${TARGET_DIR}" remote add origin "${EAGLER_URL}"
  git -C "${TARGET_DIR}" config core.sparseCheckout true
  git -C "${TARGET_DIR}" sparse-checkout set --no-cone "${SPARSE_PATHS[@]}"
  git -C "${TARGET_DIR}" fetch --depth 1 --filter=blob:none origin "${PINNED_EAGLER_SHA}"
  git -C "${TARGET_DIR}" checkout -q FETCH_HEAD
  local actual
  actual="$(git -C "${TARGET_DIR}" rev-parse HEAD)"
  if [[ "${actual}" != "${PINNED_EAGLER_SHA}" ]]; then
    echo "ERROR: eagler-upstream SHA mismatch: got ${actual}, expected ${PINNED_EAGLER_SHA}" >&2
    exit 1
  fi
  echo "Fetched eagler-upstream cleanly at ${actual}"
}

fetch_repo() {
  local name="$1" url="$2" sha="$3" sentinel="$4"
  local dest="${CPP_DIR}/${name}"
  if [[ -d "${dest}/.git" ]]; then
    local cur
    cur="$(git -C "${dest}" rev-parse HEAD 2>/dev/null || true)"
    if [[ "${cur}" == "${sha}" ]] && [[ -f "${dest}/${sentinel}" ]]; then
      echo "${name} already pinned at ${sha}"
      return 0
    fi
  fi
  rm -rf "${dest}"
  mkdir -p "${dest}"
  git -C "${dest}" init -q
  git -C "${dest}" remote add origin "${url}"
  git -C "${dest}" fetch --depth 1 origin "${sha}"
  git -C "${dest}" checkout -q FETCH_HEAD
  local actual
  actual="$(git -C "${dest}" rev-parse HEAD)"
  if [[ "${actual}" != "${sha}" ]]; then
    echo "ERROR: ${name} SHA mismatch: got ${actual}, expected ${sha}" >&2
    exit 1
  fi
  echo "Fetched ${name} cleanly at ${actual}"
}

verify_pin() {
  local dir="$1" expected="$2" label="$3"
  local actual
  actual="$(git -C "${dir}" rev-parse HEAD 2>/dev/null || true)"
  if [[ "${actual}" != "${expected}" ]]; then
    echo "ERROR: ${label} SHA mismatch: got '${actual}', expected '${expected}'" >&2
    exit 1
  fi
}

# Sparse variant of fetch_repo for repositories whose full trees carry test
# fixtures and assets the native build never reads. Only the listed paths are
# checked out, still pinned to an exact commit SHA.
fetch_sparse_repo() {
  local name="$1" url="$2" sha="$3" sentinel="$4"
  shift 4
  local dest="${CPP_DIR}/${name}"
  if [[ -d "${dest}/.git" ]]; then
    local cur
    cur="$(git -C "${dest}" rev-parse HEAD 2>/dev/null || true)"
    if [[ "${cur}" == "${sha}" ]] && [[ -f "${dest}/${sentinel}" ]]; then
      echo "${name} already pinned at ${sha}"
      return 0
    fi
  fi
  rm -rf "${dest}"
  mkdir -p "${dest}"
  git -C "${dest}" init -q
  git -C "${dest}" remote add origin "${url}"
  git -C "${dest}" config core.sparseCheckout true
  git -C "${dest}" sparse-checkout set --no-cone "$@"
  git -C "${dest}" fetch --depth 1 origin "${sha}"
  git -C "${dest}" checkout -q FETCH_HEAD
  local actual
  actual="$(git -C "${dest}" rev-parse HEAD)"
  if [[ "${actual}" != "${sha}" ]]; then
    echo "ERROR: ${name} SHA mismatch: got ${actual}, expected ${sha}" >&2
    exit 1
  fi
  echo "Fetched ${name} cleanly at ${actual}"
}

fetch_eagler
fetch_repo "th15-upstream" "${TH15_URL}" "${PINNED_TH15_SHA}" "src/Application.cpp"
fetch_repo "th17-upstream" "${TH17_URL}" "${PINNED_TH17_SHA}" "scripts/fetch_upstream.sh"

# Fetch and patch TH17's pinned eagler-touhou/ports/th17 runtime if needed,
# then verify its exact commit SHA.
if [[ ! -f "${CPP_DIR}/th17-upstream/upstream/ports/th17/web/cpp/sdl/Application.cpp" ]]; then
  bash "${CPP_DIR}/th17-upstream/scripts/fetch_upstream.sh"
fi
verify_pin "${CPP_DIR}/th17-upstream/upstream" "61b48d3882fab77fe660871da0d1d8ff04a8937b" "th17-upstream/upstream"

# Fetch TH20 (saekaze/th20-switch + pinned upstream sources) and generate
# wasm2c C files whenever `wasm2c` + `clang-18` are installed (e.g. Ubuntu 24.04 CI).
fetch_repo "th075-upstream" "${TH075_URL}" "${PINNED_TH075_SHA}" "src/main.cpp"

fetch_repo "th20-upstream" "${TH20_URL}" "${PINNED_TH20_SHA}" "scripts/fetch_upstream.sh"
if [[ ! -f "${CPP_DIR}/th20-upstream/third_party/libdeflate/libdeflate.h" ]]; then
  bash "${CPP_DIR}/th20-upstream/scripts/fetch_upstream.sh"
fi
verify_pin "${CPP_DIR}/th20-upstream/upstream" "85941f0d564cf10378d2af6b14d41a000bd27612" "th20-upstream/upstream"
verify_pin "${CPP_DIR}/th20-upstream/third_party/libdeflate" "2335c047e91cac6fd04cb0fd2769380395149f15" "th20-upstream/third_party/libdeflate"
verify_pin "${CPP_DIR}/th20-upstream/third_party/zlib" "51b7f2abdade71cd9bb0e7a373ef2610ec6f9daf" "th20-upstream/third_party/zlib"
verify_pin "${CPP_DIR}/th20-upstream/third_party/llvm" "c13b7485b87909fcf739f62cfa382b55407433c0" "th20-upstream/third_party/llvm"
verify_pin "${CPP_DIR}/th20-upstream/third_party/sdl3" "f87239e71e42da91ca317a12eefb82cfbf3393eb" "th20-upstream/third_party/sdl3"
if [[ ! -f "${CPP_DIR}/th20-upstream/generated/th20.h" ]]; then
  if command -v wasm2c >/dev/null 2>&1 && command -v clang-18 >/dev/null 2>&1; then
    bash "${CPP_DIR}/th20-upstream/scripts/build_wasm.sh"
  elif [[ "${REQUIRE_TH20_WASM:-0}" == "1" ]]; then
    echo "ERROR: wasm2c / clang-18 required to generate TH20 C sources" >&2
    exit 1
  else
    echo "Skipping TH20 wasm2c generation (clang-18/wasm2c not installed on host)"
  fi
fi

# TH09.5: game reconstruction sources + platform layer, and the pinned TH08
# compatibility backend subset it compiles against (never the backend's test
# fixtures or game data - both repositories ship no Touhou assets).
fetch_sparse_repo "th095-upstream" "${TH095_URL}" "${PINNED_TH095_SHA}" \
  "src/Main.cpp" \
  '/src/' '/platform/' '/LICENSE' '/README.md'
fetch_sparse_repo "th08-upstream" "${TH08_URL}" "${PINNED_TH08_SHA}" \
  "src/modern/linux/d3d8_compat.cpp" \
  '/src/modern/' '/LICENSE'
