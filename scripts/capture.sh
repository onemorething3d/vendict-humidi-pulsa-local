#!/bin/sh
# Capture the Vendict app's cloud traffic with mitmproxy, then run the extractor.
# Only Vendict / RainMaker hosts are intercepted (--allow-hosts); everything else
# the phone does passes through untouched and is not recorded.
set -eu
cd "$(dirname "$0")/.."
PORT="${PORT:-8888}"
MITM="${MITM:-$HOME/.local/bin/mitmweb}"
# ALLOW: regex of hosts to intercept (others pass through unrecorded)
ALLOW="${ALLOW:-(^|\\.)vendict\\.co\\.kr(:443)?$|execute-api\\.ap-northeast-2\\.amazonaws\\.com(:443)?$}"
STAMP=$(date +%Y%m%d-%H%M%S)
mkdir -p captures && chmod 700 captures
OUT="captures/vendict-$STAMP.flow"
IP=$(ipconfig getifaddr en0 2>/dev/null || ipconfig getifaddr en1 2>/dev/null || echo "?")
cat <<MSG
====================================================================
 mitmproxy  →  $IP:$PORT   (저장: $OUT)
 1) 폰 Wi-Fi(Home_WiFi) → 프록시 수동 → 서버 $IP  포트 $PORT
 2) 폰 브라우저로 http://mitm.it → 인증서 설치 (README "캡처" 참고)
 3) 벤딕트 앱 실행 → 로그인 → 기기 목록 → 펄사 화면 열기
    → 분무량·조명 한 번씩 바꾸기 → 앱 완전히 종료
 4) 여기서 Ctrl-C → 추출기가 자동으로 돌아요
 끝나면 폰 프록시를 "끔"으로 되돌리세요.
====================================================================
MSG
trap 'true' INT
"$MITM" --listen-host 0.0.0.0 --listen-port "$PORT" \
  --allow-hosts "$ALLOW" \
  --set save_stream_file="$OUT" --set web_open_browser=false || true
trap - INT
chmod 600 "$OUT" 2>/dev/null || true
echo
echo "== 추출 =="
.venv/bin/python tools/extract_rainmaker.py "$OUT" \
  --out "captures/nodes-$STAMP.json" --pulsa-config pulsa.json --token-out captures/cloud.token --cloud-login-out captures/cloud-login.json
