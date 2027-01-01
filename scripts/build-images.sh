#!/usr/bin/env bash
# SovereignTV — Build (and optionally push) reproducible Android & Flutter builder images.
# Prefers podman, falls back to docker.
#
# Usage:
#   ./scripts/build-images.sh [--push] [--tag latest]
set -euo pipefail

REGISTRY="${REGISTRY:-ghcr.io/milestones-media-group-llc}"
TAG="latest"
PUSH=false

while [[ $# -gt 0 ]]; do
  case "$1" in
    --push) PUSH=true; shift ;;
    --tag) TAG="$2"; shift 2 ;;
    *) echo "Unknown arg: $1" >&2; exit 1 ;;
  esac
done

if command -v podman >/dev/null 2>&1; then
  RUNTIME="podman"
elif command -v docker >/dev/null 2>&1; then
  RUNTIME="docker"
else
  echo "ERROR: Neither podman nor docker is installed." >&2
  exit 1
fi

TV_IMAGE="${REGISTRY}/sovereigntv-android-tv-builder:${TAG}"
COMPANION_IMAGE="${REGISTRY}/sovereigntv-companion-builder:${TAG}"

echo "[1/2] Building ${TV_IMAGE} with ${RUNTIME}..."
"${RUNTIME}" build \
  -t "${TV_IMAGE}" \
  -f docker/android-tv-builder/Dockerfile \
  docker/android-tv-builder

echo "[2/2] Building ${COMPANION_IMAGE} with ${RUNTIME}..."
"${RUNTIME}" build \
  --build-arg "BASE_IMAGE=${TV_IMAGE}" \
  -t "${COMPANION_IMAGE}" \
  -f docker/companion-builder/Dockerfile \
  docker/companion-builder

if [[ "${PUSH}" == "true" ]]; then
  echo "Pushing images to ${REGISTRY}..."
  "${RUNTIME}" push "${TV_IMAGE}"
  "${RUNTIME}" push "${COMPANION_IMAGE}"
fi

echo "Done!"
