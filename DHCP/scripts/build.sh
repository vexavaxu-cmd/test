#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OUT_DIR="${ROOT_DIR}/out/main"
TEST_OUT_DIR="${ROOT_DIR}/out/test"

rm -rf "${ROOT_DIR}/out"
mkdir -p "${OUT_DIR}" "${TEST_OUT_DIR}"

mapfile -t MAIN_SOURCES < <(find "${ROOT_DIR}/src/main/java" -name "*.java" | sort)
mapfile -t TEST_SOURCES < <(find "${ROOT_DIR}/src/test/java" -name "*.java" | sort)

echo "Compiling ${#MAIN_SOURCES[@]} main source file(s)..."
javac --release 17 -Xlint:all -d "${OUT_DIR}" "${MAIN_SOURCES[@]}"

echo "Compiling ${#TEST_SOURCES[@]} test source file(s)..."
javac --release 17 -Xlint:all -cp "${OUT_DIR}" -d "${TEST_OUT_DIR}" "${TEST_SOURCES[@]}"

echo "Build complete -> ${ROOT_DIR}/out"
