#!/data/data/com.termux/files/usr/bin/bash
# One-line install of sickdird into Termux, from a GitHub release.
#
#   curl -fsSL https://raw.githubusercontent.com/CrashedSystem/sickdir/master/termux-setup.sh | bash
#
# Fetches the daemon binary, verifies its checksum against the same release, installs it to
# ~/sickdir/, and publishes the token where the app can read it. Nothing is built here: the
# binary came out of CI, and a build on the device would produce a different artifact than
# the one whose checksum is published.
set -euo pipefail

REPO="${SICKDIR_REPO:-CrashedSystem/sickdir}"
DEST="${SICKDIR_HOME:-$HOME/sickdir}"
SHARED="/sdcard/Download"

say() { printf '%s\n' "$*"; }
die() { printf '중단: %s\n' "$*" >&2; exit 1; }

arch=$(uname -m)
[ "$arch" = "aarch64" ] || die "aarch64 만 지원합니다 (지금: $arch)"

say "sickdir 설치"
say "  저장소: $REPO"
say "  위치:   $DEST"

TMP=$(mktemp -d "${TMPDIR:-/tmp}/sickdir-setup.XXXXXX")
trap 'rm -rf "$TMP"' EXIT

BASE="https://github.com/$REPO/releases/latest/download"
say "  내려받는 중: sickdird"
curl -fsSL -o "$TMP/sickdird" "$BASE/sickdird-aarch64-linux-android" \
  || die "데몬 바이너리를 받지 못했습니다. 릴리스가 있는지 확인하세요"
curl -fsSL -o "$TMP/SHA256SUMS.txt" "$BASE/SHA256SUMS.txt" \
  || die "체크섬 파일을 받지 못했습니다"

# Verify before installing. A truncated download is the failure this exists for: it still
# starts with \x7fELF and still execs far enough to print a confusing linker error.
want=$(grep ' sickdird-aarch64-linux-android$' "$TMP/SHA256SUMS.txt" | cut -d' ' -f1)
[ -n "$want" ] || die "체크섬 파일에 데몬 항목이 없습니다"
got=$(sha256sum "$TMP/sickdird" | cut -d' ' -f1)
[ "$want" = "$got" ] || die "체크섬 불일치
  기대: $want
  실제: $got"
say "  체크섬 확인: ${got:0:16}…"

mkdir -p "$DEST"
# Install to a temp name and move, so a running daemon keeps its inode and the new file
# appears atomically.
install -m 755 "$TMP/sickdird" "$DEST/sickdird.new"
mv -f "$DEST/sickdird.new" "$DEST/sickdird"
say "  설치됨: $DEST/sickdird"

# runit service, if runit is present. Not fatal when it is not: the daemon can be started by
# hand with `sickdird start --detach`.
if [ -d "$PREFIX/var/service" ]; then
  SVC="$PREFIX/var/service/sickdir"
  if [ -e "$SVC" ] && [ ! -L "$SVC" ]; then
    say "  서비스 디렉터리가 이미 있습니다: $SVC (건드리지 않음)"
  else
    mkdir -p "$DEST/runit"
    cat > "$DEST/runit/run" <<'RUN'
#!/data/data/com.termux/files/usr/bin/sh
exec "$HOME/sickdir/sickdird" start
RUN
    chmod +x "$DEST/runit/run"
    ln -sfn "$DEST/runit" "$SVC"
    sleep 1
    sv up sickdir 2>/dev/null || true
    say "  runit 서비스 등록: $SVC"
  fi
fi

# Start it now if it is not up, so the app works on first launch.
if ! "$DEST/sickdird" status >/dev/null 2>&1; then
  "$DEST/sickdird" start --detach || say "  (수동 시작 필요: $DEST/sickdird start --detach)"
fi

TOKEN=$("$DEST/sickdird" token)
# The token has to cross into the app's sandbox, and shared storage is the only place both
# uids may write. 0600 is not possible on the fuse mount; the file is a bearer credential,
# so say so plainly instead of pretending it is private.
mkdir -p "$SHARED" 2>/dev/null || true
if printf '%s\n' "$TOKEN" > "$SHARED/sickdir-token" 2>/dev/null; then
  say "  토큰 발행: $SHARED/sickdir-token"
else
  say "  토큰을 $SHARED 에 쓸 수 없습니다. 앱에서 직접 입력하세요:"
  say "    $TOKEN"
fi

PORT=$("$DEST/sickdird" status | sed -n 's/.*"port":\([0-9]*\).*/\1/p')
say ""
say "완료. 데몬이 127.0.0.1:${PORT:-8792} 에서 대기 중입니다."
say "앱을 설치하려면:  pkg install rish  (또는 adb) 후  app/install.sh"
