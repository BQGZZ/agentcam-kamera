#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 AgentKamera Contributors
# SPDX-License-Identifier: Apache-2.0
#
# Host-build runner for the standalone C++17 color bake parity & OpenMP test.
# Usage from repo root:
#   bash app/src/test/cpp/run_color_bake_parity_test.sh
# With AddressSanitizer + UndefinedBehaviorSanitizer:
#   SANITIZE=1 bash app/src/test/cpp/run_color_bake_parity_test.sh

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/../../../.." && pwd)"
CORE_CPP="$REPO_ROOT/app/src/main/cpp/color_bake_core.cpp"
TEST_CPP="$SCRIPT_DIR/color_bake_parity_test.cpp"

CXX_BIN="${CXX:-}"
if [ -z "$CXX_BIN" ]; then
  if command -v g++ >/dev/null 2>&1; then CXX_BIN=g++; else CXX_BIN=clang++; fi
fi

FLAGS=(-std=c++17 -O2 -Wall -Wextra -Werror -fno-fast-math -ffp-contract=off)
if [ "${SANITIZE:-0}" = "1" ]; then
  FLAGS+=(-g -O1 -fsanitize=address,undefined -fno-omit-frame-pointer)
else
  # Test OpenMP parallel execution when host compiler supports -fopenmp
  if "$CXX_BIN" -fopenmp -x c++ - -o /dev/null <<<'int main(){return 0;}' 2>/dev/null; then
    FLAGS+=(-fopenmp)
  fi
fi

BUILD_DIR="$(mktemp -d)"
trap 'rm -rf "$BUILD_DIR"' EXIT

"$CXX_BIN" "${FLAGS[@]}" "$CORE_CPP" "$TEST_CPP" -o "$BUILD_DIR/color_bake_parity_test"
"$BUILD_DIR/color_bake_parity_test"
