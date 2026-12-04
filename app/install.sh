#!/data/data/com.termux/files/usr/bin/bash
# Push the built APK to the device and install it, without touching the phone.
#
#   ./app/install.sh              build if needed, then install
#   ./app/install.sh --no-build   install the existing APK
#   ./app/install.sh --launch     install, then open the app
#
# `pm install` cannot read /sdcard: system_server runs as its own SELinux domain and the
# fuse mount is not readable from there. That is why the file is copied into
# /data/local/tmp first - it is the one place shell and system_server both reach.
#
# rish is ADB-equivalent here (Shizuku runs as uid 2000), so this needs no root and no
# cable. Without Shizuku the same two commands work over `adb`.
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/.." && pwd)
APK="$ROOT/app/build/sickdir.apk"
PKG="io.github.crashedsystem.sickdir"
REMOTE="/data/local/tmp/sickdir.apk"

BUILD=1
LAUNCH=0
for arg in "$@"; do
  case "$arg" in
    --no-build) BUILD=0 ;;
    --launch) LAUNCH=1 ;;
    *) echo "알 수 없는 옵션: $arg" >&2; exit 2 ;;
  esac
done

if [ "$BUILD" = 1 ] || [ ! -f "$APK" ]; then
  "$ROOT/app/build.sh"
fi

[ -f "$APK" ] || { echo "APK 가 없습니다: $APK" >&2; exit 1; }

# Stage through shared storage, which Termux can write and `shell` can read.
STAGE="/sdcard/Download/sickdir.apk"
cp "$APK" "$STAGE"

if ! command -v rish >/dev/null 2>&1; then
  echo "rish 가 없습니다. adb 로 설치하세요:" >&2
  echo "  adb push $APK $REMOTE && adb shell pm install -r $REMOTE" >&2
  exit 1
fi

rish -c "cp '$STAGE' '$REMOTE' && chmod 644 '$REMOTE'" >/dev/null
# -r replaces an existing install, -d allows a downgrade so rebuilding at the same
# versionCode still replaces the app instead of failing with INSTALL_FAILED_VERSION_DOWNGRADE.
OUT=$(rish -c "pm install -r -d '$REMOTE'" 2>&1)
echo "$OUT"
case "$OUT" in
  *Success*) ;;
  *)
    echo "설치 실패. /data/local/tmp 의 파일 권한과 패키지 서명을 확인하세요." >&2
    exit 1
    ;;
esac

if [ "$LAUNCH" = 1 ]; then
  rish -c "am start -n '$PKG/.MainActivity'" >/dev/null 2>&1 || true
fi

echo
echo "설치됨: $PKG"
rish -c "dumpsys package '$PKG' | grep -m1 versionName" 2>/dev/null || true
