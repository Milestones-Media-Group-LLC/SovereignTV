#!/usr/bin/env bash
# SovereignTV — Generate Kotlin/Java and Dart bindings from proto/sovereigntv/v1/sovereigntv.proto.
#
# Prerequisites:
#   - protoc (installed locally via Homebrew `protobuf` or inside android-tv-builder)
#   - Dart plugin: `dart pub global activate protoc_plugin` (and ~/.pub-cache/bin on PATH)
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
PROTO_DIR="${ROOT_DIR}/proto"
PROTO_FILE="${PROTO_DIR}/sovereigntv/v1/sovereigntv.proto"

JAVA_OUT="${ROOT_DIR}/android-tv/core-policy/build/generated/source/proto"
DART_OUT="${ROOT_DIR}/companion/lib/src/generated"

if ! command -v protoc >/dev/null 2>&1; then
  echo "ERROR: protoc not found. Install protobuf or run inside sovereigntv-android-tv-builder." >&2
  exit 1
fi

echo "[1/2] Checking Protobuf syntax & generating Java/Kotlin-compatible bindings..."
mkdir -p "${JAVA_OUT}"
protoc \
  -I "${PROTO_DIR}" \
  --java_out="${JAVA_OUT}" \
  "${PROTO_FILE}"
echo "      -> ${JAVA_OUT}"

if command -v protoc-gen-dart >/dev/null 2>&1; then
  echo "[2/2] Generating Dart bindings..."
  mkdir -p "${DART_OUT}"
  protoc \
    -I "${PROTO_DIR}" \
    --dart_out="${DART_OUT}" \
    "${PROTO_FILE}"
  echo "      -> ${DART_OUT}"
else
  echo "[2/2] SKIP Dart bindings (protoc-gen-dart not on PATH)."
  echo "      Install with: dart pub global activate protoc_plugin"
fi

echo "Done!"
