#!/usr/bin/env bash
set -euo pipefail

IMAGE_NAME="udemy-tv-builder"
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
DIST_DIR="${SCRIPT_DIR}/dist"

mkdir -p "${DIST_DIR}"

echo "[1/2] Building, testing, and packaging APK inside Docker..."
docker build --platform linux/amd64 -t "${IMAGE_NAME}" "${SCRIPT_DIR}"

echo "[2/2] Exporting APK to ${DIST_DIR}/udemy-tv.apk..."
docker run --rm --platform linux/amd64 -v "${DIST_DIR}:/out" "${IMAGE_NAME}" \
  cp /workspace/app/build/outputs/apk/release/app-release.apk /out/udemy-tv.apk

ls -lh "${DIST_DIR}/udemy-tv.apk"
echo "Done: ${DIST_DIR}/udemy-tv.apk"
