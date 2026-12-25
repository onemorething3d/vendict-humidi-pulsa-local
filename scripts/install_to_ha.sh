#!/bin/sh
# Install the integration into HAOS /config/custom_components.
#
#  --serve  : serve the tarball from this Mac and print ONE line to paste into
#             HA "Advanced SSH & Web Terminal" (no SSH key needed)
#  --ssh    : copy over SSH (needs this Mac's public key in the SSH add-on's
#             authorized_keys; HA_SSH="root@homeassistant.local -p 22" by default)
#
# A Home Assistant restart is needed afterwards (new custom integration).
set -eu
cd "$(dirname "$0")/.."
TGZ=$(./scripts/package.sh)
MODE="${1:---serve}"
case "$MODE" in
  --ssh)
    HA_SSH="${HA_SSH:-root@homeassistant.local}"
    ssh $HA_SSH 'set -e; mkdir -p /config/custom_components;
      if [ -d /config/custom_components/vendict_pulsa ]; then
        mv /config/custom_components/vendict_pulsa /config/vendict_pulsa.bak_$(date +%Y%m%d_%H%M%S); fi;
      tar xzf - -C /config/custom_components; ls /config/custom_components/vendict_pulsa | head -3' < "$TGZ"
    echo "설치 완료. HA 재시작이 필요해요."
    ;;
  --serve)
    IP=$(ipconfig getifaddr en0 2>/dev/null || ipconfig getifaddr en1)
    PORT="${PORT:-8765}"
    DIR=$(dirname "$TGZ"); NAME=$(basename "$TGZ")
    echo "HA 웹 터미널(Advanced SSH & Web Terminal)에 아래 한 줄을 붙여 넣으세요:"
    echo
    echo "  mkdir -p /config/custom_components && cd /config/custom_components && { [ -d vendict_pulsa ] && mv vendict_pulsa /config/vendict_pulsa.bak_\$(date +%Y%m%d_%H%M%S); true; } && curl -fsS http://$IP:$PORT/$NAME | tar xz && ls vendict_pulsa | head -3"
    echo
    echo "다 되면 Ctrl-C. (파일 서버: $IP:$PORT, 이 파일만 내보내요)"
    cd "$DIR" && python3 -I -m http.server "$PORT" --bind "$IP"
    ;;
  *) echo "usage: $0 [--serve|--ssh]"; exit 2;;
esac
