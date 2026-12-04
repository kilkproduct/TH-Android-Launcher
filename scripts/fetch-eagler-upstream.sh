#!/usr/bin/env bash
# Fetch pinned C++ sources for TH13, TH14, TH16, TH17, TH19, and TH20 from
# Ritosa2333/eagler-touhou (MIT License) using a shallow sparse checkout so CI
# and local builds never pull unrelated web launcher bundles or assets.
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
TARGET_DIR="${1:-${REPO_ROOT}/android/app/src/main/cpp/eagler-upstream}"
PINNED_SHA="5f6f3381d3a003490c80ef0d7e0f62db8d57cc7a"
REPO_URL="https://github.com/Ritosa2333/eagler-touhou.git"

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
  'ports/th17/web/cpp/**'
  'ports/th17/portable/**'
  'ports/th17/LICENSE*'
  'ports/th19/web/cpp/**'
  'ports/th19/portable/**'
  'ports/th19/LICENSE*'
  'ports/th20/src/**'
  'ports/th20/portable/**'
  'ports/th20/web/**'
  'ports/th20/LICENSE*'
)

if [[ -d "${TARGET_DIR}/.git" ]]; then
  CURRENT_SHA="$(git -C "${TARGET_DIR}" rev-parse HEAD 2>/dev/null || true)"
  if [[ "${CURRENT_SHA}" == "${PINNED_SHA}" ]] && \
     [[ -f "${TARGET_DIR}/ports/th13/web/cpp/sdl/Application.cpp" ]] && \
     [[ -f "${TARGET_DIR}/ports/th14/runtimes/th12/th12_web/cpp/sdl/Application.cpp" ]] && \
     [[ -f "${TARGET_DIR}/ports/th16/web/cpp/sdl/Application.cpp" ]] && \
     [[ -f "${TARGET_DIR}/ports/th19/web/cpp/sdl/Application.cpp" ]]; then
    echo "eagler-upstream already pinned at ${PINNED_SHA}"
    exit 0
  fi
fi

rm -rf "${TARGET_DIR}"
mkdir -p "${TARGET_DIR}"
git -C "${TARGET_DIR}" init -q
git -C "${TARGET_DIR}" remote add origin "${REPO_URL}"
git -C "${TARGET_DIR}" config core.sparseCheckout true
git -C "${TARGET_DIR}" sparse-checkout set --no-cone "${SPARSE_PATHS[@]}"
git -C "${TARGET_DIR}" fetch --depth 1 --filter=blob:none origin "${PINNED_SHA}"
git -C "${TARGET_DIR}" checkout -q FETCH_HEAD

ACTUAL_SHA="$(git -C "${TARGET_DIR}" rev-parse HEAD)"
if [[ "${ACTUAL_SHA}" != "${PINNED_SHA}" ]]; then
  echo "ERROR: eagler-upstream SHA mismatch: got ${ACTUAL_SHA}, expected ${PINNED_SHA}" >&2
  exit 1
fi
echo "Fetched eagler-upstream cleanly at ${ACTUAL_SHA}"
