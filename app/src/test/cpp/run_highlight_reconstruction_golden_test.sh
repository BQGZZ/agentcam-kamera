#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 AgentKamera Contributors
# SPDX-License-Identifier: Apache-2.0
#
# Host-build runner for the standalone C++17 highlight reconstruction golden test.
# Usage from repo root:
#   bash app/src/test/cpp/run_highlight_reconstruction_golden_test.sh
# With AddressSanitizer + UndefinedBehaviorSanitizer:
#   SANITIZE=1 bash app/src/test/cpp/run_highlight_reconstruction_golden_test.sh

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/../../../.." && pwd)"
GOLDEN_JSON="$REPO_ROOT/core-color/src/test/resources/golden/highlight_reconstruction_v1.json"
CORE_CPP="$REPO_ROOT/app/src/main/cpp/highlight_reconstruction_core.cpp"
TEST_CPP="$SCRIPT_DIR/highlight_reconstruction_golden_test.cpp"

CXX_BIN="${CXX:-}"
if [ -z "$CXX_BIN" ]; then
  if command -v g++ >/dev/null 2>&1; then CXX_BIN=g++; else CXX_BIN=clang++; fi
fi

FLAGS=(-std=c++17 -O2 -Wall -Wextra -Werror -fno-fast-math -ffp-contract=off)
if [ "${SANITIZE:-0}" = "1" ]; then
  FLAGS+=(-g -O1 -fsanitize=address,undefined -fno-omit-frame-pointer)
fi

BUILD_DIR="$(mktemp -d)"
trap 'rm -rf "$BUILD_DIR"' EXIT

"$CXX_BIN" "${FLAGS[@]}" "$CORE_CPP" "$TEST_CPP" -o "$BUILD_DIR/highlight_golden_test"
"$BUILD_DIR/highlight_golden_test" "$GOLDEN_JSON"
