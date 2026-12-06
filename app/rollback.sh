#!/data/data/com.termux/files/usr/bin/bash
# go back to the last checkpoint, in one command.
#
#   ./app/rollback.sh              put the code and the phone back to the checkpoint
#   ./app/rollback.sh --code-only  revert the working tree, leave the phone alone
#   ./app/rollback.sh --apk-only   reinstall the checkpoint APK, leave the code alone
#
# Three things have to go back together, which is why this is a script and not three
# commands to remember:
#
#   1. the working tree  - the checkpoint is a tag and a branch, both at the same commit
#   2. the build output  - a stale APK in app/build is what "rollback did not work" means
#   3. the phone         - the installed APK, pushed over rish without touching the screen
#
# The APK is kept next to this repo rather than in it: 478 KB of binary in git is a
# commit that can never be undone. ~/.local/backup/sdir survives `git clean -xdf`.
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/.." && pwd)
TAG="checkpoint-pre-glass"
BACKUP_DIR="$HOME/.local/backup/sdir"
APK="$BACKUP_DIR/sdir-0.29.0-pre-glass.apk"
PKG="io.github.crashedsystem.sdir"

CODE=1
PHONE=1
for arg in "$@"; do
  case "$arg" in
    --code-only) PHONE=0 ;;
    --apk-only) CODE=0 ;;
    *) echo "알 수 없는 옵션: $arg" >&2; exit 2 ;;
  esac
done

cd "$ROOT"

if [ "$CODE" = 1 ]; then
  if ! git rev-parse --verify --quiet "$TAG" >/dev/null; then
    echo "체크포인트 태그가 없습니다: $TAG" >&2
    exit 1
  fi
  echo "코드를 $TAG 로 되돌립니다"
  # --hard discards tracked edits; untracked files are left alone on purpose, because a
  # rollback must not delete a file the user wrote and never committed.
  git reset --hard "$TAG"
  rm -rf "$ROOT/app/build"
fi

if [ "$PHONE" = 1 ]; then
  [ -f "$APK" ] || { echo "체크포인트 APK 가 없습니다: $APK" >&2; exit 1; }
  cp "$APK" "$ROOT/app/build/sdir.apk" 2>/dev/null || {
    mkdir -p "$ROOT/app/build"
    cp "$APK" "$ROOT/app/build/sdir.apk"
  }
  echo "체크포인트 APK 를 설치합니다"
  bash "$ROOT/app/install.sh" --no-build
fi

echo "끝. $(git -C "$ROOT" describe --tags --always)"
