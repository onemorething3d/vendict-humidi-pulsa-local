#!/bin/sh
# Generate Python protobuf modules from the ESP-IDF .proto files in proto/.
# protoc version must not be newer than the protobuf runtime Home Assistant pins
# (HA 2026.11.3: protobuf==7.36.0  <->  protoc 36.0). See proto/VERSION.md.
set -eu
cd "$(dirname "$0")/.."
PROTOC="${PROTOC:-.tools/protoc/bin/protoc}"
OUT=custom_components/vendict_pulsa/protocomm/pb
"$PROTOC" --version
"$PROTOC" -I proto --python_out="$OUT" --pyi_out="$OUT" proto/*.proto
# protoc emits absolute imports ("import constants_pb2"); make them package-relative.
for f in "$OUT"/*_pb2.py; do
  sed -i '' -E 's/^import ([a-z0-9_]+_pb2) as /from . import \1 as /' "$f"
done
ls "$OUT"
