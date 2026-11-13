#!/usr/bin/env bash
# Downloads the optional on-device AI embedding model (Google MediaPipe Image Embedder,
# MobileNet-V3 small, float32) into the app assets before the Gradle build.
# The app works without it: the "AI similar" switch is simply greyed out.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
ASSET_DIR="$ROOT_DIR/app/src/main/assets"
DEST="$ASSET_DIR/mobilenet_v3_small.tflite"

URLS=(
  # Primary: official MediaPipe model bucket, "latest" alias (as linked in the MediaPipe docs).
  "https://storage.googleapis.com/mediapipe-models/image_embedder/mobilenet_v3_small/float32/latest/mobilenet_v3_small.tflite"
  # Fallback: same model, pinned version 1.
  "https://storage.googleapis.com/mediapipe-models/image_embedder/mobilenet_v3_small/float32/1/mobilenet_v3_small.tflite"
)

MIN_BYTES=$((500 * 1024))
MAX_BYTES=$((30 * 1024 * 1024))

mkdir -p "$ASSET_DIR"
TMP="$(mktemp "${TMPDIR:-/tmp}/model.XXXXXX")"
trap 'rm -f "$TMP"' EXIT

ok=false
for url in "${URLS[@]}"; do
  echo "Downloading model from: $url"
  if curl -fL --retry 3 --retry-delay 2 --connect-timeout 20 --max-time 300 -sS -o "$TMP" "$url"; then
    size=$(wc -c < "$TMP" | tr -d '[:space:]')
    if [ "$size" -gt "$MIN_BYTES" ] && [ "$size" -lt "$MAX_BYTES" ]; then
      ok=true
      break
    fi
    echo "::warning::Downloaded file has unexpected size ($size bytes), trying next URL"
  else
    echo "::warning::Download failed: $url"
  fi
done

if [ "$ok" != true ]; then
  rm -f "$DEST"
  echo "::error::Could not download the AI model from any URL. The APK will be built without AI matching."
  exit 1
fi

mv -f "$TMP" "$DEST"
trap - EXIT

size=$(wc -c < "$DEST" | tr -d '[:space:]')
echo "Model saved to $DEST"
echo "Size: $size bytes ($((size / 1024)) KB)"
if command -v sha256sum >/dev/null 2>&1; then
  sha256sum "$DEST"
else
  shasum -a 256 "$DEST"
fi
