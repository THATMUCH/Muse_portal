#!/usr/bin/env bash
# Copies a local second-stage wake model into the gitignored third_party tree for the next build.
# It does not download anything. Do not commit the model, and do not commit any recording used to train it.
#
#   ./tools/prepare-wake-verify.sh /path/to/model.tflite
#
# The file must be a float32 TensorFlow Lite model: 16 kHz PCM in, one probability out.
# What that means, and how to train one for a French phrase, is in docs/wake-verify.md.
set -euo pipefail
ROOT=$(cd -- "$(dirname -- "$0")/.." && pwd)
if [[ $# -ne 1 || ! -f $1 ]]; then
  echo "Usage: $0 /path/to/model.tflite" >&2
  exit 2
fi
src=$1
size=$(wc -c <"$src" | tr -d ' ')
max=$((20 * 1024 * 1024))
if (( size < 1 || size > max )); then
  echo "Model must be between 1 byte and 20 MB (got $size)." >&2
  exit 1
fi
magic=$(dd if="$src" bs=1 skip=4 count=4 2>/dev/null || true)
if [[ $magic != "TFL3" ]]; then
  echo "Not a TensorFlow Lite model (the TFL3 marker is missing)." >&2
  exit 1
fi
dest="$ROOT/third_party/wake-verify/assets/wake-verify"
mkdir -p "$dest"
cp -- "$src" "$dest/model.tflite"
echo "Copied $size bytes to $dest/model.tflite"
echo "Rebuild and install, then turn on Voice and calls > Trained check."
echo "The file is gitignored. Do not commit it."
