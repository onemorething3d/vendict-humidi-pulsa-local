#!/bin/sh
# Protocol tests need real localhost sockets, which the HA test plugin blocks,
# so the two suites run in separate pytest processes.
set -e
cd "$(dirname "$0")/.."
PY=${PY:-.venv/bin/python}
"$PY" -m pytest tests/protocol -p no:homeassistant -q "$@"
"$PY" -m pytest tests/ha -q "$@"
