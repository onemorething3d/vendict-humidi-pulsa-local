#!/bin/sh
# Build dist/vendict_pulsa-<version>.tgz containing custom_components/vendict_pulsa
set -eu
cd "$(dirname "$0")/.."
VER=$(python3 -c "import json;print(json.load(open('custom_components/vendict_pulsa/manifest.json'))['version'])")
mkdir -p dist
OUT="dist/vendict_pulsa-$VER.tgz"
COPYFILE_DISABLE=1 tar --exclude '__pycache__' --exclude '*.pyc' -czf "$OUT" -C custom_components vendict_pulsa
echo "$OUT"
