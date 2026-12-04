#!/data/data/com.termux/files/usr/bin/bash
# Install or remove the sickdird runit service.
#
#   ./runit/install.sh install   ~/.sickdir/sickdird 를 $PREFIX/var/service/sickdir 로 연결
#   ./runit/install.sh remove    서비스 중지 + 링크 제거
#   ./runit/install.sh status
#
# The service directory is a symlink, so editing run/ here takes effect on the next restart
# instead of needing a copy to be kept in sync.
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/.." && pwd)
SERVICE="$PREFIX/var/service/sickdir"
BIN="$ROOT/target/release/sickdird"
CMD=${1:-status}

die() { echo "중단: $*" >&2; exit 1; }

case "$CMD" in
  install)
    [ -x "$BIN" ] || die "$BIN 이 없습니다. 먼저 'cargo build --release' 를 실행하세요"
    [ -x "$ROOT/runit/run" ] || chmod +x "$ROOT/runit/run"
    if [ -e "$SERVICE" ] && [ ! -L "$SERVICE" ]; then
      die "$SERVICE 가 이미 있고 심링크가 아닙니다. 내용을 확인한 뒤 직접 지우세요"
    fi
    ln -sfn "$ROOT/runit" "$SERVICE"
    # runsvdir picks the new directory up on its own; `sv up` only makes the first start
    # immediate.
    sleep 1
    sv up sickdir 2>/dev/null || true
    sleep 1
    sv status sickdir || true
    echo
    echo "토큰: $("$BIN" token)"
    ;;
  remove)
    if [ -L "$SERVICE" ] || [ -d "$SERVICE" ]; then
      sv down sickdir 2>/dev/null || true
      rm -f "$SERVICE"
      echo "서비스 제거: $SERVICE"
    else
      echo "서비스가 없습니다"
    fi
    ;;
  status)
    sv status sickdir 2>/dev/null || echo "서비스가 등록되지 않았습니다 ($SERVICE 없음)"
    echo
    "$BIN" status 2>/dev/null || true
    ;;
  *)
    die "install | remove | status 중 하나"
    ;;
esac
