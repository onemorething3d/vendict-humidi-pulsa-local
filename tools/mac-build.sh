#!/usr/bin/env bash
# Build the Android app on the M1 Max Mac (about 3-5x faster than this Ubuntu box) with the shared
# `mac-build` tool , and bring back the APKs, test results and
# screenshot-test images to android/app/build, so the usual checks/upload work unchanged.
#
#   tools/mac-build.sh                      # unit tests + release APK (default)
#   tools/mac-build.sh assembleDebug -PpulsaSyncUrl= -PpulsaSyncToken=   # any Gradle args
#
# Mac side, ~/builds/vendict-pulsa: its own captures/ (PoP, sync URL/token — same values as here, never
# sent), local.properties and .venv (Homebrew python3 + protobuf, cryptography, aiohttp for ProtocolTest).
# Same ~/.android/debug.keystore as here, so the APK signature is the same.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
ARGS=("$@"); [ ${#ARGS[@]} -eq 0 ] && ARGS=(testDebugUnitTest assembleRelease --continue)
B=android/app/build
set +e
mac-build -C "$ROOT" -x captures/ -f $B/outputs/apk -f $B/test-results -f $B/shots -- \
  "cd android && ./gradlew -q $(printf '%q ' "${ARGS[@]}")"
rc=$?
set -e
if [ $rc -eq 2 ]; then
  echo "  cd android && ./gradlew -q --no-daemon -Dorg.gradle.java.home=/usr/lib/jvm/java-21-openjdk-amd64 testDebugUnitTest assembleRelease" >&2
  exit 2
fi
if [ -d "$ROOT/$B/test-results" ]; then
  find "$ROOT/$B/test-results" -name 'TEST-*.xml' -exec grep -ho '<testsuite [^>]*' {} + \
    | awk -F'"' '{for(i=1;i<NF;i++){if($i~/ tests=$/)t+=$(i+1); if($i~/ failures=$/)f+=$(i+1)}} END{if(t) print "시험 " t "개, 실패 " f "개"}'
fi
ls -l "$ROOT"/$B/outputs/apk/*/*.apk 2>/dev/null || true
exit $rc
